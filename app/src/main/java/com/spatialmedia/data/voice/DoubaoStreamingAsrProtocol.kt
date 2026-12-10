package com.spatialmedia.data.voice

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 火山引擎豆包大模型流式语音识别（v3 `sauc/bigmodel` & `sauc/bigmodel_async`）纯 Kotlin 二进制帧编解码器。
 *
 * 严格遵循官方文档二进制帧规范：
 * `[4-byte Header][Optional 4-byte Sequence (Big-Endian)][4-byte Payload Size (Big-Endian)][Payload]`
 * - Byte 0: `(version=0x1 << 4) | (headerSizeWords=0x1)` -> `0x11`
 * - Byte 1: `(messageType << 4) | messageTypeSpecificFlags`
 * - Byte 2: `(serialization << 4) | compression`
 * - Byte 3: `0x00` (Reserved)
 */
object DoubaoStreamingAsrProtocol {

    const val PROTOCOL_VERSION_V1 = 0x1
    const val DEFAULT_HEADER_SIZE_WORDS = 0x1

    const val MSG_FULL_CLIENT_REQUEST = 0x1
    const val MSG_AUDIO_ONLY_REQUEST = 0x2
    const val MSG_FULL_SERVER_RESPONSE = 0x9
    const val MSG_SERVER_ERROR_RESPONSE = 0xF

    const val FLAG_NO_SEQUENCE = 0x0
    const val FLAG_POS_SEQUENCE = 0x1
    const val FLAG_LAST_NO_SEQUENCE = 0x2
    const val FLAG_LAST_WITH_SEQUENCE = 0x3

    const val SERIALIZATION_NONE = 0x0
    const val SERIALIZATION_JSON = 0x1

    const val COMPRESSION_NONE = 0x0
    const val COMPRESSION_GZIP = 0x1

    const val AUDIO_SAMPLE_RATE = 16_000
    const val AUDIO_BITS = 16
    const val AUDIO_CHANNELS = 1

    const val ENDPOINT_BIGMODEL_ASYNC = "wss://openspeech.bytedance.com/api/v3/sauc/bigmodel_async"
    const val ENDPOINT_BIGMODEL = "wss://openspeech.bytedance.com/api/v3/sauc/bigmodel"

    internal const val MAX_DECOMPRESSED_BYTES = 4 * 1024 * 1024

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    @Serializable
    data class FullClientRequestPayload(
        val user: UserSection = UserSection(),
        val audio: AudioSection = AudioSection(),
        val request: RequestSection = RequestSection()
    )

    @Serializable
    data class UserSection(
        val uid: String = "spatial-cinema-vr"
    )

    @Serializable
    data class AudioSection(
        val format: String = "pcm",
        val rate: Int = AUDIO_SAMPLE_RATE,
        val bits: Int = AUDIO_BITS,
        val channel: Int = AUDIO_CHANNELS,
        val codec: String = "raw"
    )

    @Serializable
    data class RequestSection(
        @SerialName("model_name")
        val modelName: String = "bigmodel",
        @SerialName("enable_itn")
        val enableItn: Boolean = true,
        @SerialName("enable_punc")
        val enablePunc: Boolean = false,
        @SerialName("enable_ddc")
        val enableDdc: Boolean = false,
        @SerialName("show_utterances")
        val showUtterances: Boolean = true,
        @SerialName("end_window_size")
        val endWindowSize: Int = 800
    )

    @Serializable
    internal data class ServerResponsePayload(
        val result: ServerResultDto? = null
    )

    @Serializable
    internal data class ServerResultDto(
        val text: String? = null,
        val utterances: List<ServerUtteranceDto> = emptyList()
    )

    @Serializable
    internal data class ServerUtteranceDto(
        val text: String? = null,
        val definite: Boolean = false
    )

    sealed interface ServerMessage {
        data class Transcript(
            val text: String,
            val isDefinite: Boolean,
            val isFinal: Boolean,
            val sequence: Int? = null
        ) : ServerMessage

        data class Error(
            val code: Int,
            val message: String
        ) : ServerMessage

        data object Unknown : ServerMessage
    }

    /**
     * 构造首包 `FULL_CLIENT_REQUEST` 二进制帧（默认 GZIP 压缩 UTF-8 JSON）。
     */
    fun buildFullClientRequestFrame(
        uid: String = "spatial-cinema-vr",
        sequence: Int? = null,
        useGzip: Boolean = true,
        endWindowSizeMs: Int = 800
    ): ByteArray {
        val payloadObj = FullClientRequestPayload(
            user = UserSection(uid = uid.ifBlank { "spatial-cinema-vr" }),
            audio = AudioSection(),
            request = RequestSection(endWindowSize = endWindowSizeMs.coerceIn(300, 3000))
        )
        val rawBytes = json.encodeToString(payloadObj).toByteArray(Charsets.UTF_8)
        val encodedBytes = if (useGzip) gzipCompress(rawBytes) else rawBytes
        val flags = if (sequence != null) FLAG_POS_SEQUENCE else FLAG_NO_SEQUENCE
        val compression = if (useGzip) COMPRESSION_GZIP else COMPRESSION_NONE

        return packFrame(
            messageType = MSG_FULL_CLIENT_REQUEST,
            flags = flags,
            serialization = SERIALIZATION_JSON,
            compression = compression,
            sequence = sequence,
            payload = encodedBytes
        )
    }

    /**
     * 构造音频分片 `AUDIO_ONLY_REQUEST` 二进制帧；[isLast] = true 表示尾包通知服务端结束识别。
     */
    fun buildAudioChunkFrame(
        pcmBytes: ByteArray,
        length: Int = pcmBytes.size,
        isLast: Boolean = false,
        sequence: Int? = null,
        useGzip: Boolean = true
    ): ByteArray {
        val safeLen = length.coerceIn(0, pcmBytes.size)
        val slice = if (safeLen == pcmBytes.size) pcmBytes else pcmBytes.copyOf(safeLen)
        val effectiveGzip = useGzip && slice.isNotEmpty()
        val encodedBytes = if (effectiveGzip) gzipCompress(slice) else slice
        val flags = when {
            sequence != null && isLast -> FLAG_LAST_WITH_SEQUENCE
            sequence != null -> FLAG_POS_SEQUENCE
            isLast -> FLAG_LAST_NO_SEQUENCE
            else -> FLAG_NO_SEQUENCE
        }
        val effectiveSeq = sequence?.let { seq ->
            if (isLast) -abs(seq) else abs(seq)
        }
        return packFrame(
            messageType = MSG_AUDIO_ONLY_REQUEST,
            flags = flags,
            serialization = SERIALIZATION_NONE,
            compression = if (effectiveGzip) COMPRESSION_GZIP else COMPRESSION_NONE,
            sequence = effectiveSeq,
            payload = encodedBytes
        )
    }

    /**
     * 解析服务端返回的二进制 WebSocket 帧（完整兼容带/不带 Sequence、GZIP/未压缩与错误帧）。
     */
    fun parseServerFrame(bytes: ByteArray): ServerMessage {
        if (bytes.size < 4) {
            return ServerMessage.Error(-1, "语音服务端返回帧过短（${bytes.size} bytes）")
        }
        val headerSizeWords = bytes[0].toInt() and 0x0F
        val headerSizeBytes = (headerSizeWords * 4).coerceAtLeast(4)
        if (bytes.size < headerSizeBytes) {
            return ServerMessage.Error(-1, "语音服务端帧头越界（header=$headerSizeBytes, total=${bytes.size}）")
        }

        val messageType = (bytes[1].toInt() ushr 4) and 0x0F
        val flags = bytes[1].toInt() and 0x0F
        val serialization = (bytes[2].toInt() ushr 4) and 0x0F
        val compression = bytes[2].toInt() and 0x0F

        return when (messageType) {
            MSG_FULL_SERVER_RESPONSE -> parseFullServerResponse(
                bytes = bytes,
                headerSizeBytes = headerSizeBytes,
                flags = flags,
                serialization = serialization,
                compression = compression
            )
            MSG_SERVER_ERROR_RESPONSE -> parseServerErrorResponse(
                bytes = bytes,
                headerSizeBytes = headerSizeBytes,
                compression = compression
            )
            else -> ServerMessage.Unknown
        }
    }

    private fun parseFullServerResponse(
        bytes: ByteArray,
        headerSizeBytes: Int,
        flags: Int,
        serialization: Int,
        compression: Int
    ): ServerMessage {
        var offset = headerSizeBytes
        val hasSequence = (flags and 0x01) != 0
        var sequence: Int? = null
        if (hasSequence) {
            if (offset + 4 > bytes.size) {
                return ServerMessage.Error(-2, "语音响应缺少序号字段")
            }
            sequence = readInt32BigEndian(bytes, offset)
            offset += 4
        }

        val isFinal = (flags and 0x02) != 0 || (sequence != null && sequence < 0)

        if (offset + 4 > bytes.size) {
            return ServerMessage.Transcript(
                text = "",
                isDefinite = isFinal,
                isFinal = isFinal,
                sequence = sequence
            )
        }
        val payloadSize = readInt32BigEndian(bytes, offset)
        offset += 4

        if (payloadSize <= 0 || offset >= bytes.size) {
            return ServerMessage.Transcript(
                text = "",
                isDefinite = isFinal,
                isFinal = isFinal,
                sequence = sequence
            )
        }

        val actualSize = payloadSize.coerceAtMost(bytes.size - offset)
        val rawPayload = bytes.copyOfRange(offset, offset + actualSize)
        val payloadBytes = if (compression == COMPRESSION_GZIP) {
            try {
                gzipDecompress(rawPayload)
            } catch (_: IllegalArgumentException) {
                return ServerMessage.Error(-3, "语音响应数据过大，已拒绝解压")
            } catch (_: Exception) {
                rawPayload
            }
        } else {
            rawPayload
        }

        if (serialization != SERIALIZATION_JSON && payloadBytes.isEmpty()) {
            return ServerMessage.Transcript(
                text = "",
                isDefinite = isFinal,
                isFinal = isFinal,
                sequence = sequence
            )
        }

        val jsonText = String(payloadBytes, Charsets.UTF_8).trim()
        if (jsonText.isEmpty()) {
            return ServerMessage.Transcript(
                text = "",
                isDefinite = isFinal,
                isFinal = isFinal,
                sequence = sequence
            )
        }

        val decoded = runCatching {
            json.decodeFromString<ServerResponsePayload>(jsonText)
        }.getOrNull()

        val result = decoded?.result
        val fullText = result?.text?.trim().orEmpty().ifEmpty {
            result?.utterances
                ?.joinToString(separator = "") { it.text.orEmpty() }
                ?.trim()
                .orEmpty()
        }
        val hasDefiniteUtterance = result?.utterances?.any { it.definite && !it.text.isNullOrBlank() } == true

        return ServerMessage.Transcript(
            text = fullText,
            isDefinite = isFinal || hasDefiniteUtterance,
            isFinal = isFinal,
            sequence = sequence
        )
    }

    private fun parseServerErrorResponse(
        bytes: ByteArray,
        headerSizeBytes: Int,
        compression: Int
    ): ServerMessage.Error {
        var offset = headerSizeBytes
        if (offset + 8 > bytes.size) {
            return ServerMessage.Error(-1, "语音服务返回错误帧")
        }
        val errorCode = readInt32BigEndian(bytes, offset)
        offset += 4
        val msgSize = readInt32BigEndian(bytes, offset).coerceAtLeast(0)
        offset += 4

        val actualSize = msgSize.coerceAtMost((bytes.size - offset).coerceAtLeast(0))
        val rawMsg = if (actualSize > 0) bytes.copyOfRange(offset, offset + actualSize) else ByteArray(0)
        val decodedMsg = if (compression == COMPRESSION_GZIP && rawMsg.isNotEmpty()) {
            try {
                gzipDecompress(rawMsg)
            } catch (_: IllegalArgumentException) {
                return ServerMessage.Error(code = errorCode, message = "错误码 $errorCode（响应数据过大）")
            } catch (_: Exception) {
                rawMsg
            }
        } else {
            rawMsg
        }
        val text = String(decodedMsg, Charsets.UTF_8).trim().ifBlank { "错误码 $errorCode" }
        return ServerMessage.Error(code = errorCode, message = text)
    }

    /**
     * 针对影库片名搜索清理识别结果：去掉首尾空白与末尾常见中英文标点（保留片名内部如「蜘蛛侠：英雄无归」的标点）。
     */
    fun sanitizeSearchTranscript(raw: String): String {
        val collapsed = raw.trim().replace(Regex("""\s+"""), " ")
        if (collapsed.isEmpty()) return ""
        return collapsed.trimEnd { ch ->
            ch in TRAILING_SEARCH_PUNCTUATION || ch.isWhitespace()
        }.trimStart { ch ->
            ch in LEADING_SEARCH_PUNCTUATION || ch.isWhitespace()
        }
    }

    /**
     * 计算 16-bit PCM 音频块的归一化语音能量（0f..1f），供搜索栏实时声波指示器驱动。
     */
    fun computeRmsLevel(pcmBytes: ByteArray, length: Int = pcmBytes.size): Float {
        val safeLen = length.coerceIn(0, pcmBytes.size)
        val sampleCount = safeLen / 2
        if (sampleCount <= 0) return 0f
        var sumSquares = 0.0
        var i = 0
        while (i + 1 < safeLen) {
            val lo = pcmBytes[i].toInt() and 0xFF
            val hi = pcmBytes[i + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort().toDouble() / 32768.0
            sumSquares += sample * sample
            i += 2
        }
        val rms = sqrt(sumSquares / sampleCount)
        // 语音人声常见 RMS 在 0.02..0.28，放大映射至顺滑可视区间 0..1
        return (rms * 4.2).toFloat().coerceIn(0f, 1f)
    }

    private fun packFrame(
        messageType: Int,
        flags: Int,
        serialization: Int,
        compression: Int,
        sequence: Int?,
        payload: ByteArray
    ): ByteArray {
        val totalLen = 4 + (if (sequence != null) 4 else 0) + 4 + payload.size
        val buffer = ByteBuffer.allocate(totalLen).order(ByteOrder.BIG_ENDIAN)
        buffer.put(((PROTOCOL_VERSION_V1 shl 4) or DEFAULT_HEADER_SIZE_WORDS).toByte())
        buffer.put((((messageType and 0x0F) shl 4) or (flags and 0x0F)).toByte())
        buffer.put((((serialization and 0x0F) shl 4) or (compression and 0x0F)).toByte())
        buffer.put(0x00)
        if (sequence != null) {
            buffer.putInt(sequence)
        }
        buffer.putInt(payload.size)
        if (payload.isNotEmpty()) {
            buffer.put(payload)
        }
        return buffer.array()
    }

    private fun readInt32BigEndian(bytes: ByteArray, offset: Int): Int {
        return ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)
    }

    internal fun gzipCompress(raw: ByteArray): ByteArray {
        val bos = ByteArrayOutputStream(raw.size.coerceAtLeast(32))
        GZIPOutputStream(bos).use { gzip ->
            gzip.write(raw)
        }
        return bos.toByteArray()
    }

    internal fun gzipDecompress(
        compressed: ByteArray,
        maxBytes: Int = MAX_DECOMPRESSED_BYTES
    ): ByteArray {
        val limit = maxBytes.coerceAtLeast(1)
        return GZIPInputStream(ByteArrayInputStream(compressed)).use { gzip ->
            val initialCap = minOf(compressed.size.toLong() * 2L, limit.toLong()).toInt().coerceAtLeast(64)
            val out = ByteArrayOutputStream(initialCap)
            val buffer = ByteArray(4096)
            var total = 0
            while (true) {
                val read = gzip.read(buffer)
                if (read == -1) break
                total += read
                if (total > limit) {
                    throw IllegalArgumentException(
                        "GZIP payload exceeds maximum allowed size ($limit bytes)"
                    )
                }
                out.write(buffer, 0, read)
            }
            out.toByteArray()
        }
    }

    private val TRAILING_SEARCH_PUNCTUATION = setOf(
        '。', '！', '？', '，', '、', '；', '：', '…',
        '.', '!', '?', ',', ';', ':', '”', '"', '’', '\''
    )

    private val LEADING_SEARCH_PUNCTUATION = setOf(
        '。', '！', '？', '，', '、', '；', '：',
        '.', '!', '?', ',', ';', ':', '“', '"', '‘', '\''
    )
}
