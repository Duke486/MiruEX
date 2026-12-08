package com.spatialmedia.data.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.spatialmedia.domain.AppSecretsConfig
import com.spatialmedia.domain.DiagnosticLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

enum class DoubaoAuthMode {
    /** 新版火山引擎控制台单密钥鉴权（UUID API Key -> 请求头 `x-api-key`） */
    API_KEY,
    /** 旧版控制台双密钥鉴权（`X-Api-App-Key` + `X-Api-Access-Key`） */
    APP_AND_ACCESS_TOKEN
}

data class DoubaoAsrConfig(
    val appId: String,
    val accessToken: String,
    val resourceId: String = AppSecretsConfig.DEFAULT_VOLC_ASR_RESOURCE_ID
) {
    val isConfigured: Boolean
        get() = accessToken.isNotBlank() && (prefersApiKeyAuth() || appId.isNotBlank())

    fun effectiveResourceId(): String =
        resourceId.trim().ifBlank { AppSecretsConfig.DEFAULT_VOLC_ASR_RESOURCE_ID }

    fun alternateResourceId(): String {
        val primary = effectiveResourceId()
        return if (primary == AppSecretsConfig.SEED_VOLC_ASR_RESOURCE_ID) {
            AppSecretsConfig.LEGACY_VOLC_ASR_RESOURCE_ID
        } else {
            AppSecretsConfig.SEED_VOLC_ASR_RESOURCE_ID
        }
    }

    /**
     * 新版控制台生成的 API Key 为标准 UUID（36 位含 4 个连字符），或未填 APP ID 时直接走 `x-api-key` 单头鉴权；
     * 否则优先走旧版 `X-Api-App-Key` + `X-Api-Access-Key` 双头鉴权。
     */
    fun prefersApiKeyAuth(): Boolean {
        val token = accessToken.trim()
        return appId.isBlank() || UUID_API_KEY_REGEX.matches(token)
    }

    fun preferredAuthMode(): DoubaoAuthMode =
        if (prefersApiKeyAuth()) DoubaoAuthMode.API_KEY else DoubaoAuthMode.APP_AND_ACCESS_TOKEN

    fun alternateAuthMode(): DoubaoAuthMode? = when (preferredAuthMode()) {
        DoubaoAuthMode.API_KEY -> if (appId.isNotBlank()) DoubaoAuthMode.APP_AND_ACCESS_TOKEN else null
        DoubaoAuthMode.APP_AND_ACCESS_TOKEN -> DoubaoAuthMode.API_KEY
    }

    companion object {
        private val UUID_API_KEY_REGEX = Regex(
            pattern = """^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"""
        )
    }
}

/**
 * 火山引擎豆包大模型流式语音识别客户端：
 * - 通过 Quest 3 麦克风实时采集 16kHz / 16-bit / 单声道 PCM，以 200ms 分片低延迟推流；
 * - 支持实时增量中文转写回显、自动句末停顿收敛、一键手动结束与资源 ID（1.0 / 2.0）自动容错切换；
 * - 严格 Zero-Leak：所有日志仅输出脱敏状态与错误码，绝不打印 APP ID 或 Access Token。
 */
class DoubaoVoiceSearchClient(
    baseOkHttpClient: OkHttpClient,
    private val logger: DiagnosticLogger
) {
    interface Listener {
        fun onConnecting()
        fun onListening()
        fun onAudioLevel(level: Float)
        fun onPartialTranscript(text: String)
        fun onFinalizing()
        fun onCompleted(finalText: String)
        fun onError(message: String)
        fun onWorkingResourceResolved(resourceId: String) {}
    }

    private val wsClient: OkHttpClient = baseOkHttpClient.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .pingInterval(15, TimeUnit.SECONDS)
        .build()

    private val sessionLock = Any()
    private var activeSession: ActiveSession? = null

    fun isRunning(): Boolean = synchronized(sessionLock) { activeSession != null }

    fun startListening(
        config: DoubaoAsrConfig,
        listener: Listener
    ) {
        if (!config.isConfigured) {
            listener.onError("请先在「设置 → 语音搜索」或「局域网网页导入」配置豆包 API Key / Access Token")
            return
        }
        cancel()
        val session = ActiveSession(config = config, listener = listener)
        synchronized(sessionLock) {
            activeSession = session
        }
        session.start()
    }

    /**
     * 结束收音并等待服务端返回最终精准转写结果（最多等待 1.8 秒）。
     */
    fun finishListening() {
        val session = synchronized(sessionLock) { activeSession } ?: return
        session.finishAndAwaitFinal()
    }

    /**
     * 立即中断录音并关闭 WebSocket，不再触发完成回调。
     */
    fun cancel() {
        val previous = synchronized(sessionLock) {
            val s = activeSession
            activeSession = null
            s
        }
        previous?.abort()
    }

    /**
     * 设置页专用一键连通测试：无需麦克风权限，直接校验 APP ID / Access Token / Resource ID 握手与协议响应，
     * 若首选资源 ID 未开通则自动回落尝试另一版本（1.0 ↔ 2.0）。
     */
    suspend fun testConnection(config: DoubaoAsrConfig): Result<String> {
        if (!config.isConfigured) {
            return Result.failure(IllegalArgumentException("请先填写 API Key（或 APP ID + Access Token）"))
        }
        val authModes = listOfNotNull(config.preferredAuthMode(), config.alternateAuthMode()).distinct()
        val resources = listOf(config.effectiveResourceId(), config.alternateResourceId()).distinct()

        var lastError = "无法连接火山引擎语音服务"
        for (authMode in authModes) {
            for (resId in resources) {
                val attempt = probeSingleAttempt(config, resId, authMode)
                if (attempt.isSuccess) {
                    return Result.success(resId)
                }
                val errMsg = attempt.exceptionOrNull()?.message.orEmpty()
                lastError = errMsg.ifBlank { lastError }
                if (!isResourceAuthFallbackCandidate(errMsg)) {
                    break
                }
            }
        }
        return Result.failure(IllegalStateException(lastError))
    }

    private suspend fun probeSingleAttempt(
        config: DoubaoAsrConfig,
        resourceId: String,
        authMode: DoubaoAuthMode
    ): Result<Unit> {
        val resultDeferred = CompletableDeferred<Result<Unit>>()
        val request = buildWebSocketRequest(
            endpoint = DoubaoStreamingAsrProtocol.ENDPOINT_BIGMODEL_ASYNC,
            appId = config.appId,
            accessToken = config.accessToken,
            resourceId = resourceId,
            authMode = authMode
        )
        val ws = wsClient.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    val initFrame = DoubaoStreamingAsrProtocol.buildFullClientRequestFrame(useGzip = true)
                    val emptyFinalAudio = DoubaoStreamingAsrProtocol.buildAudioChunkFrame(
                        pcmBytes = ByteArray(0),
                        isLast = true,
                        useGzip = false
                    )
                    webSocket.send(ByteString.of(*initFrame))
                    webSocket.send(ByteString.of(*emptyFinalAudio))
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    when (val parsed = DoubaoStreamingAsrProtocol.parseServerFrame(bytes.toByteArray())) {
                        is DoubaoStreamingAsrProtocol.ServerMessage.Transcript -> {
                            resultDeferred.complete(Result.success(Unit))
                            webSocket.close(1000, "probe ok")
                        }
                        is DoubaoStreamingAsrProtocol.ServerMessage.Error -> {
                            resultDeferred.complete(
                                Result.failure(IllegalStateException(describeServerError(parsed.code, parsed.message)))
                            )
                            webSocket.close(1000, "probe error")
                        }
                        DoubaoStreamingAsrProtocol.ServerMessage.Unknown -> Unit
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    resultDeferred.complete(
                        Result.failure(IllegalStateException(describeHandshakeFailure(response, t)))
                    )
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (!resultDeferred.isCompleted) {
                        resultDeferred.complete(Result.success(Unit))
                    }
                }
            }
        )

        val outcome = withTimeoutOrNull(PROBE_TIMEOUT_MS) {
            resultDeferred.await()
        }
        if (outcome == null) {
            ws.cancel()
            return Result.failure(IllegalStateException("连接火山引擎语音服务超时（${PROBE_TIMEOUT_MS / 1000} 秒），请检查网络"))
        }
        return outcome
    }

    private inner class ActiveSession(
        private val config: DoubaoAsrConfig,
        private val listener: Listener
    ) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val closed = AtomicBoolean(false)
        private val finalizing = AtomicBoolean(false)
        private val recordingActive = AtomicBoolean(false)

        @Volatile
        private var webSocket: WebSocket? = null

        @Volatile
        private var audioRecord: AudioRecord? = null

        @Volatile
        private var recordJob: Job? = null

        @Volatile
        private var latestTranscript: String = ""

        @Volatile
        private var hasReceivedAnySpeech: Boolean = false

        private val fallbackQueue: ArrayDeque<Triple<String, String, DoubaoAuthMode>> = ArrayDeque()

        fun start() {
            listener.onConnecting()
            val primaryAuth = config.preferredAuthMode()
            val primaryRes = config.effectiveResourceId()
            val altRes = config.alternateResourceId()
            val altAuth = config.alternateAuthMode()

            fallbackQueue.clear()
            fallbackQueue.addLast(Triple(DoubaoStreamingAsrProtocol.ENDPOINT_BIGMODEL_ASYNC, primaryRes, primaryAuth))
            if (altRes != primaryRes) {
                fallbackQueue.addLast(Triple(DoubaoStreamingAsrProtocol.ENDPOINT_BIGMODEL_ASYNC, altRes, primaryAuth))
            }
            if (altAuth != null) {
                fallbackQueue.addLast(Triple(DoubaoStreamingAsrProtocol.ENDPOINT_BIGMODEL_ASYNC, primaryRes, altAuth))
                if (altRes != primaryRes) {
                    fallbackQueue.addLast(Triple(DoubaoStreamingAsrProtocol.ENDPOINT_BIGMODEL, altRes, altAuth))
                }
            }
            tryNextConnection()
        }

        private fun tryNextConnection(): Boolean {
            val next = fallbackQueue.removeFirstOrNull() ?: return false
            openConnection(endpoint = next.first, resourceId = next.second, authMode = next.third)
            return true
        }

        private fun openConnection(endpoint: String, resourceId: String, authMode: DoubaoAuthMode) {
            if (closed.get()) return
            logger.log(TAG, "Opening Doubao streaming ASR WebSocket (resource=$resourceId, auth=$authMode)")
            val request = buildWebSocketRequest(
                endpoint = endpoint,
                appId = config.appId,
                accessToken = config.accessToken,
                resourceId = resourceId,
                authMode = authMode
            )
            webSocket = wsClient.newWebSocket(
                request,
                object : WebSocketListener() {
                    override fun onOpen(ws: WebSocket, response: Response) {
                        if (closed.get()) {
                            ws.close(1000, "cancelled")
                            return
                        }
                        listener.onWorkingResourceResolved(resourceId)
                        val fullReq = DoubaoStreamingAsrProtocol.buildFullClientRequestFrame(
                            uid = "quest3-spatial-cinema",
                            useGzip = true,
                            endWindowSizeMs = 800
                        )
                        val sent = ws.send(ByteString.of(*fullReq))
                        if (!sent) {
                            failSession("发送语音识别初始化请求失败")
                            return
                        }
                        startAudioCapture(ws)
                    }

                    override fun onMessage(ws: WebSocket, bytes: ByteString) {
                        if (closed.get()) return
                        when (val msg = DoubaoStreamingAsrProtocol.parseServerFrame(bytes.toByteArray())) {
                            is DoubaoStreamingAsrProtocol.ServerMessage.Transcript -> {
                                val cleaned = DoubaoStreamingAsrProtocol.sanitizeSearchTranscript(msg.text)
                                if (cleaned.isNotEmpty()) {
                                    hasReceivedAnySpeech = true
                                    latestTranscript = cleaned
                                    listener.onPartialTranscript(cleaned)
                                }
                                if (msg.isFinal || (finalizing.get() && msg.isDefinite)) {
                                    completeSession(latestTranscript)
                                } else if (msg.isDefinite && cleaned.isNotEmpty() && !finalizing.get()) {
                                    // 豆包端侧 VAD 判定当前整句说完（end_window_size=800ms），自动结束收音并确认搜索
                                    finishAndAwaitFinal()
                                }
                            }
                            is DoubaoStreamingAsrProtocol.ServerMessage.Error -> {
                                val errDesc = describeServerError(msg.code, msg.message)
                                if (!hasReceivedAnySpeech &&
                                    isResourceAuthFallbackCandidate(errDesc) &&
                                    fallbackQueue.isNotEmpty()
                                ) {
                                    stopAudioCaptureOnly()
                                    ws.close(1000, "fallback attempt")
                                    logger.log(TAG, "Doubao ASR retrying fallback route after server error=${msg.code}")
                                    tryNextConnection()
                                } else {
                                    failSession(errDesc)
                                }
                            }
                            DoubaoStreamingAsrProtocol.ServerMessage.Unknown -> Unit
                        }
                    }

                    override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                        if (closed.get()) return
                        val errDesc = describeHandshakeFailure(response, t)
                        if (!hasReceivedAnySpeech &&
                            isResourceAuthFallbackCandidate(errDesc) &&
                            fallbackQueue.isNotEmpty()
                        ) {
                            stopAudioCaptureOnly()
                            logger.log(TAG, "Doubao ASR handshake retrying fallback route")
                            tryNextConnection()
                            return
                        }
                        if (finalizing.get() && latestTranscript.isNotBlank()) {
                            completeSession(latestTranscript)
                        } else {
                            failSession(errDesc)
                        }
                    }

                    override fun onClosing(ws: WebSocket, code: Int, reason: String) {
                        ws.close(1000, null)
                        if (!closed.get() && (finalizing.get() || latestTranscript.isNotBlank())) {
                            completeSession(latestTranscript)
                        }
                    }

                    override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                        if (!closed.get()) {
                            completeSession(latestTranscript)
                        }
                    }
                }
            )
        }

        @SuppressLint("MissingPermission")
        private fun startAudioCapture(ws: WebSocket) {
            if (closed.get()) return
            val minBufBytes = AudioRecord.getMinBufferSize(
                DoubaoStreamingAsrProtocol.AUDIO_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBufBytes <= 0) {
                failSession("当前设备无法初始化 16kHz 麦克风录音")
                return
            }
            val bufferSize = maxOf(minBufBytes * 2, AUDIO_CHUNK_BYTES * 2)
            val recorder = createAudioRecord(bufferSize)
            if (recorder == null) {
                failSession("无法启动头显麦克风，请确认已授予录音权限")
                return
            }
            audioRecord = recorder
            recordingActive.set(true)

            try {
                recorder.startRecording()
            } catch (e: Exception) {
                logger.log(TAG, "AudioRecord.startRecording failed", e)
                stopAudioCaptureOnly()
                failSession("启动麦克风失败：${e.message ?: "请检查麦克风权限"}")
                return
            }

            listener.onListening()

            recordJob = scope.launch {
                val readBuffer = ByteArray(AUDIO_CHUNK_BYTES)
                val startedAtMs = System.currentTimeMillis()
                try {
                    while (isActive && recordingActive.get() && !closed.get()) {
                        val read = recorder.read(readBuffer, 0, readBuffer.size)
                        if (read > 0) {
                            val level = DoubaoStreamingAsrProtocol.computeRmsLevel(readBuffer, read)
                            listener.onAudioLevel(level)
                            val frame = DoubaoStreamingAsrProtocol.buildAudioChunkFrame(
                                pcmBytes = readBuffer,
                                length = read,
                                isLast = false,
                                useGzip = true
                            )
                            val ok = ws.send(ByteString.of(*frame))
                            if (!ok) break
                        } else if (read < 0) {
                            logger.log(TAG, "AudioRecord.read returned error code=$read")
                            break
                        }

                        if (System.currentTimeMillis() - startedAtMs >= MAX_RECORDING_DURATION_MS) {
                            finishAndAwaitFinal()
                            break
                        }
                    }
                } catch (_: CancellationException) {
                    // normal cancellation
                } catch (e: Exception) {
                    logger.log(TAG, "Audio capture loop failed", e)
                    if (!closed.get() && !finalizing.get()) {
                        failSession("录音采集异常中断")
                    }
                } finally {
                    releaseAudioRecord(recorder)
                }
            }
        }

        @SuppressLint("MissingPermission")
        private fun createAudioRecord(bufferSize: Int): AudioRecord? {
            val sources = listOf(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.MIC
            )
            for (source in sources) {
                val candidate = runCatching {
                    AudioRecord(
                        source,
                        DoubaoStreamingAsrProtocol.AUDIO_SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        bufferSize
                    )
                }.getOrNull()
                if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                    return candidate
                }
                candidate?.release()
            }
            return null
        }

        fun finishAndAwaitFinal() {
            if (closed.get() || !finalizing.compareAndSet(false, true)) return
            recordingActive.set(false)
            listener.onAudioLevel(0f)
            listener.onFinalizing()

            scope.launch {
                val job = recordJob
                job?.cancel()
                stopAudioCaptureOnly()

                val ws = webSocket
                if (ws != null) {
                    val lastFrame = DoubaoStreamingAsrProtocol.buildAudioChunkFrame(
                        pcmBytes = ByteArray(0),
                        isLast = true,
                        useGzip = false
                    )
                    ws.send(ByteString.of(*lastFrame))
                }

                // 等待服务端返回最终结果，最长 1.8 秒后直接采用当前最新增量转写
                delay(FINALIZE_WAIT_MS)
                if (!closed.get()) {
                    completeSession(latestTranscript)
                }
            }
        }

        fun abort() {
            if (!closed.compareAndSet(false, true)) return
            recordingActive.set(false)
            recordJob?.cancel()
            stopAudioCaptureOnly()
            webSocket?.cancel()
            webSocket = null
            scope.cancel()
        }

        private fun completeSession(finalText: String) {
            if (!closed.compareAndSet(false, true)) return
            recordingActive.set(false)
            recordJob?.cancel()
            stopAudioCaptureOnly()
            webSocket?.close(1000, "done")
            webSocket = null
            clearIfCurrent(this)
            scope.cancel()
            listener.onAudioLevel(0f)
            listener.onCompleted(DoubaoStreamingAsrProtocol.sanitizeSearchTranscript(finalText))
        }

        private fun failSession(message: String) {
            if (!closed.compareAndSet(false, true)) return
            recordingActive.set(false)
            recordJob?.cancel()
            stopAudioCaptureOnly()
            webSocket?.cancel()
            webSocket = null
            clearIfCurrent(this)
            scope.cancel()
            listener.onAudioLevel(0f)
            listener.onError(message)
        }

        private fun stopAudioCaptureOnly() {
            recordingActive.set(false)
            val rec = audioRecord
            audioRecord = null
            if (rec != null) {
                releaseAudioRecord(rec)
            }
        }

        private fun releaseAudioRecord(rec: AudioRecord) {
            runCatching {
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    rec.stop()
                }
            }
            runCatching { rec.release() }
        }
    }

    private fun clearIfCurrent(session: ActiveSession) {
        synchronized(sessionLock) {
            if (activeSession === session) {
                activeSession = null
            }
        }
    }

    private fun buildWebSocketRequest(
        endpoint: String,
        appId: String,
        accessToken: String,
        resourceId: String,
        authMode: DoubaoAuthMode
    ): Request {
        val builder = Request.Builder()
            .url(endpoint)
            .header("X-Api-Resource-Id", resourceId.trim())
            .header("X-Api-Connect-Id", UUID.randomUUID().toString())
        when (authMode) {
            DoubaoAuthMode.API_KEY -> {
                builder.header("x-api-key", accessToken.trim())
            }
            DoubaoAuthMode.APP_AND_ACCESS_TOKEN -> {
                builder.header("X-Api-App-Key", appId.trim())
                builder.header("X-Api-Access-Key", accessToken.trim())
            }
        }
        return builder.build()
    }

    private fun isResourceAuthFallbackCandidate(message: String): Boolean {
        val lower = message.lowercase()
        return lower.contains("401") ||
            lower.contains("403") ||
            lower.contains("resource") ||
            lower.contains("not granted") ||
            lower.contains("unauthorized") ||
            lower.contains("未开通") ||
            lower.contains("45000030") ||
            lower.contains("45000010")
    }

    private fun describeHandshakeFailure(response: Response?, throwable: Throwable): String {
        val httpCode = response?.code
        val apiCode = response?.header("X-Api-Status-Code")?.trim().orEmpty()
        val apiMessage = response?.header("X-Api-Message")?.trim().orEmpty()
        val apiLogId = response?.header("X-Tt-Logid")?.take(12).orEmpty()
        logger.log(
            TAG,
            "Doubao ASR handshake failed http=$httpCode apiCode=$apiCode apiMsg=${apiMessage.take(64)} logId=$apiLogId",
            throwable
        )
        val extraHint = buildString {
            if (apiCode.isNotEmpty()) append(" [$apiCode]")
            if (apiMessage.isNotEmpty()) append(" ${apiMessage.take(64)}")
        }
        return when (httpCode) {
            401 -> "豆包语音鉴权失败（HTTP 401$extraHint）：请核对 APP ID 与 Access Token 是否正确"
            403 -> "豆包语音权限不足（HTTP 403$extraHint）：请确认火山引擎控制台已开通流式语音识别 1.0/2.0 资源"
            404 -> "豆包语音接口路径不可用（HTTP 404$extraHint），请检查资源配置"
            429 -> "豆包语音请求过于频繁（HTTP 429），请稍后再试"
            else -> {
                val base = apiMessage.takeIf { it.isNotBlank() }
                    ?: throwable.message?.take(80)?.takeIf { it.isNotBlank() }
                    ?: "网络不可达或握手超时"
                if (httpCode != null) "连接豆包语音失败（HTTP $httpCode$extraHint）：$base" else "连接豆包语音失败：$base"
            }
        }
    }

    private fun describeServerError(code: Int, rawMessage: String): String {
        return when (code) {
            45000001 -> "语音请求参数异常（$code）"
            45000002 -> "音频数据为空，未检测到语音输入"
            45000010, 45000030 -> "该资源 ID 未开通或鉴权失败（$code），请检查 APP ID / Access Token 与模型版本"
            45000081 -> "长时间未检测到有效语音，已自动结束"
            else -> "豆包语音识别异常（$code）：${rawMessage.take(80)}"
        }
    }

    companion object {
        private const val TAG = "DoubaoVoiceSearch"
        // 16kHz * 2 bytes/sample * 0.2s = 6400 bytes per 200ms PCM chunk
        private const val AUDIO_CHUNK_BYTES = 6400
        private const val MAX_RECORDING_DURATION_MS = 25_000L
        private const val FINALIZE_WAIT_MS = 1_800L
        private const val PROBE_TIMEOUT_MS = 8_000L
    }
}
