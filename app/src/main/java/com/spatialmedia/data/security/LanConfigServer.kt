package com.spatialmedia.data.security

import com.spatialmedia.domain.AppConfigStore
import com.spatialmedia.domain.AppSecretsConfig
import com.spatialmedia.domain.DiagnosticLogger
import com.spatialmedia.domain.ServerConfig
import com.spatialmedia.domain.SourceType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID

/**
 * Lightweight pure-Java HTTP server for configuring Emby server credentials,
 * custom User-Agent, and optional TMDB/AI keys from a phone or PC browser on the same LAN.
 */
class LanConfigServer(
    private val configStore: AppConfigStore,
    private val port: Int = DEFAULT_PORT,
    private val logger: DiagnosticLogger? = null,
    private val isPrivacyUnlockedProvider: () -> Boolean = { true },
    private val onConfigSaved: (AppSecretsConfig) -> Unit = {}
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val lifecycleLock = Any()
    @Volatile
    private var serverSocket: ServerSocket? = null
    private var scope: CoroutineScope? = null

    @Volatile
    private var boundPort: Int = -1

    @Volatile
    private var sessionCsrfToken: String = generateCsrfToken()

    fun start(): Int = synchronized(lifecycleLock) {
        val existing = serverSocket
        if (existing != null && !existing.isClosed) {
            return@synchronized boundPort
        }

        val socket = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(port))
        }
        serverSocket = socket
        boundPort = socket.localPort
        sessionCsrfToken = generateCsrfToken()

        val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
            if (throwable !is CancellationException) {
                logger?.log(TAG, "LAN config server background error", throwable)
            }
        }
        val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)
        scope = serverScope

        serverScope.launch {
            while (isActive && !socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: SocketException) {
                    break
                } catch (_: IOException) {
                    break
                }
                launch {
                    try {
                        handleClient(client)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: SocketTimeoutException) {
                        // 浏览器空闲预连接超时属于正常现象，静默关闭避免影响监听循环
                    } catch (_: IOException) {
                        // 客户端主动断开连接，静默忽略
                    } catch (e: Exception) {
                        logger?.log(TAG, "Unexpected error while handling LAN config client", e)
                    }
                }
            }
        }

        logger?.log(TAG, "LAN config server started on port $boundPort")
        boundPort
    }

    fun stop() {
        synchronized(lifecycleLock) {
            val socket = serverSocket
            serverSocket = null
            boundPort = -1
            try {
                socket?.close()
            } catch (_: IOException) {
                // ignore close errors
            }
            scope?.cancel()
            scope = null
        }
        logger?.log(TAG, "LAN config server stopped")
    }

    fun getLocalIpAddress(): String {
        return try {
            var fallbackIp: String? = null
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return "127.0.0.1"
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                val addresses = iface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val addr = addresses.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val hostAddress = addr.hostAddress ?: continue
                        if (addr.isSiteLocalAddress) {
                            return hostAddress
                        }
                        if (fallbackIp == null) {
                            fallbackIp = hostAddress
                        }
                    }
                }
            }
            fallbackIp ?: "127.0.0.1"
        } catch (_: Exception) {
            "127.0.0.1"
        }
    }

    private fun handleClient(client: Socket) {
        client.use { socket ->
            socket.soTimeout = CLIENT_TIMEOUT_MS
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()

            val request = when (val readResult = readHttpRequest(input)) {
                ReadRequestResult.Empty -> return
                ReadRequestResult.HeaderTooLarge -> {
                    writeResponse(
                        output = output,
                        statusCode = 431,
                        statusText = "Request Header Fields Too Large",
                        contentType = "application/json; charset=utf-8",
                        body = """{"ok":false,"error":"请求头过大，已拒绝处理"}"""
                    )
                    return
                }
                ReadRequestResult.PayloadTooLarge -> {
                    writeResponse(
                        output = output,
                        statusCode = 413,
                        statusText = "Payload Too Large",
                        contentType = "application/json; charset=utf-8",
                        body = """{"ok":false,"error":"请求体过大，已拒绝处理"}"""
                    )
                    return
                }
                ReadRequestResult.BadRequest -> {
                    writeResponse(
                        output = output,
                        statusCode = 400,
                        statusText = "Bad Request",
                        contentType = "application/json; charset=utf-8",
                        body = """{"ok":false,"error":"请求格式无效，请检查后重试"}"""
                    )
                    return
                }
                is ReadRequestResult.Ok -> readResult.request
            }
            val path = request.path.substringBefore('?')

            when {
                request.method.equals("GET", ignoreCase = true) && path == "/" -> {
                    writeResponse(
                        output = output,
                        statusCode = 200,
                        statusText = "OK",
                        contentType = "text/html; charset=utf-8",
                        body = buildConfigHtmlPage()
                    )
                }

                request.method.equals("GET", ignoreCase = true) && path == "/api/health" -> {
                    writeResponse(
                        output = output,
                        statusCode = 200,
                        statusText = "OK",
                        contentType = "application/json; charset=utf-8",
                        body = """{"status":"ok"}"""
                    )
                }

                request.method.equals("POST", ignoreCase = true) && path == "/api/config" -> {
                    handleSaveConfig(request, output)
                }

                request.method.equals("OPTIONS", ignoreCase = true) -> {
                    writeResponse(
                        output = output,
                        statusCode = 204,
                        statusText = "No Content",
                        contentType = "text/plain; charset=utf-8",
                        body = ""
                    )
                }

                else -> {
                    writeResponse(
                        output = output,
                        statusCode = 404,
                        statusText = "Not Found",
                        contentType = "application/json; charset=utf-8",
                        body = """{"ok":false,"error":"请求的接口不存在"}"""
                    )
                }
            }
        }
    }

    private fun handleSaveConfig(
        request: HttpRequest,
        output: java.io.OutputStream
    ) {
        val originError = validateSameOriginHeaders(request.headers)
        if (originError != null) {
            logger?.log(TAG, "Rejected cross-site LAN config request")
            writeResponse(
                output = output,
                statusCode = 403,
                statusText = "Forbidden",
                contentType = "application/json; charset=utf-8",
                body = """{"ok":false,"error":"${escapeJsonString(originError)}"}"""
            )
            return
        }

        val payload = try {
            parsePayload(request)
        } catch (e: Exception) {
            logger?.log(TAG, "Rejected invalid LAN config payload", e)
            writeResponse(
                output = output,
                statusCode = 400,
                statusText = "Bad Request",
                contentType = "application/json; charset=utf-8",
                body = """{"ok":false,"error":"请求参数格式无效，请检查填写内容后重试"}"""
            )
            return
        }

        val csrfError = validateCsrfToken(request.headers, payload.csrfToken)
        if (csrfError != null) {
            logger?.log(TAG, "Rejected LAN config request with invalid CSRF token")
            writeResponse(
                output = output,
                statusCode = 403,
                statusText = "Forbidden",
                contentType = "application/json; charset=utf-8",
                body = """{"ok":false,"error":"${escapeJsonString(csrfError)}"}"""
            )
            return
        }

        val normalizedUrl = (payload.baseUrl ?: payload.serverUrl ?: "").trim().trimEnd('/')
        val submittedUserAgent = (payload.customUserAgent ?: payload.userAgent)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

        var lockedConflictError: String? = null
        val updatedConfig = configStore.updateConfig { current ->
            var servers = current.servers
            var activeServerId = current.activeServerId

            if (normalizedUrl.isNotEmpty()) {
                val resolvedType = when (payload.sourceType?.trim()?.uppercase()) {
                    "WEBDAV" -> SourceType.WEBDAV
                    else -> SourceType.EMBY
                }
                val existing = servers.firstOrNull {
                    (payload.serverId != null && it.id == payload.serverId) ||
                        (it.baseUrl.trim().trimEnd('/').equals(normalizedUrl, ignoreCase = true) && it.type == resolvedType)
                }
                if (existing?.isLocked == true && !isPrivacyUnlockedProvider()) {
                    lockedConflictError = "该媒体源处于隐私锁保护状态，请先在头显端解锁隐私锁后再修改"
                    return@updateConfig current
                }
                val idPrefix = if (resolvedType == SourceType.WEBDAV) "webdav" else "emby"
                val serverId = payload.serverId?.takeIf { it.isNotBlank() }
                    ?: existing?.id
                    ?: "$idPrefix-${UUID.randomUUID().toString().take(8)}"

                val defaultLabel = if (resolvedType == SourceType.WEBDAV) "我的 WebDAV" else "我的 Emby 服务器"
                val serverName = (payload.name ?: payload.serverName ?: "")
                    .trim()
                    .ifBlank { existing?.name ?: defaultLabel }

                val resolvedUsername = (payload.username ?: existing?.username ?: "").trim()
                val submittedPassword = payload.password?.takeIf { it.isNotEmpty() }
                val resolvedPassword = submittedPassword ?: existing?.password ?: ""
                val credentialsChanged = existing != null && (
                    resolvedUsername != existing.username ||
                        (submittedPassword != null && submittedPassword != existing.password)
                    )
                val resolvedServerUa = submittedUserAgent
                    ?: existing?.customUserAgent?.takeIf { it.isNotBlank() }
                    ?: current.defaultUserAgent.ifBlank { ServerConfig.DEFAULT_USER_AGENT }

                val serverConfig = ServerConfig(
                    id = serverId,
                    name = serverName,
                    type = resolvedType,
                    baseUrl = normalizedUrl,
                    username = resolvedUsername,
                    password = resolvedPassword,
                    accessToken = if (resolvedType == SourceType.EMBY && !credentialsChanged) existing?.accessToken ?: "" else "",
                    userId = if (resolvedType == SourceType.EMBY && !credentialsChanged) existing?.userId ?: "" else "",
                    customUserAgent = resolvedServerUa,
                    customHeaders = payload.customHeaders ?: existing?.customHeaders ?: emptyMap(),
                    favoriteDirs = existing?.favoriteDirs ?: emptyList(),
                    pinnedDirs = existing?.pinnedDirs ?: emptyList(),
                    webDavScanPolicy = existing?.webDavScanPolicy ?: com.spatialmedia.domain.WebDavScanPolicy.SMART_INCREMENTAL,
                    isLocked = existing?.isLocked ?: false
                )

                val mutableServers = servers.toMutableList()
                val existingIdx = mutableServers.indexOfFirst { it.id == serverConfig.id }
                if (existingIdx >= 0) {
                    mutableServers[existingIdx] = serverConfig
                } else {
                    mutableServers.add(serverConfig)
                }
                servers = mutableServers
                activeServerId = serverConfig.id
            }

            current.copy(
                servers = servers,
                activeServerId = activeServerId,
                tmdbApiKey = payload.tmdbApiKey?.trim()?.takeIf { it.isNotEmpty() } ?: current.tmdbApiKey,
                aiBaseUrl = payload.aiBaseUrl?.trim()?.takeIf { it.isNotEmpty() } ?: current.aiBaseUrl,
                aiModel = payload.aiModel?.trim()?.takeIf { it.isNotEmpty() } ?: current.aiModel,
                aiApiKey = payload.aiApiKey?.trim()?.takeIf { it.isNotEmpty() } ?: current.aiApiKey,
                volcAsrAppId = payload.volcAsrAppId?.trim()?.takeIf { it.isNotEmpty() } ?: current.volcAsrAppId,
                volcAsrAccessToken = payload.volcAsrAccessToken?.trim()?.takeIf { it.isNotEmpty() } ?: current.volcAsrAccessToken,
                volcAsrResourceId = payload.volcAsrResourceId?.trim()?.takeIf { it.isNotEmpty() }
                    ?: current.volcAsrResourceId.ifBlank { AppSecretsConfig.DEFAULT_VOLC_ASR_RESOURCE_ID },
                defaultUserAgent = submittedUserAgent
                    ?: current.defaultUserAgent.ifBlank { ServerConfig.DEFAULT_USER_AGENT }
            )
        }

        if (lockedConflictError != null) {
            logger?.log(TAG, "Rejected LAN config overwrite on locked media source while privacy lock is active")
            writeResponse(
                output = output,
                statusCode = 403,
                statusText = "Forbidden",
                contentType = "application/json; charset=utf-8",
                body = """{"ok":false,"error":"${escapeJsonString(lockedConflictError!!)}"}"""
            )
            return
        }

        logger?.log(TAG, "LAN configuration saved (servers=${updatedConfig.servers.size})")
        onConfigSaved(updatedConfig)

        val redactedSummary = buildRedactedConfigSummary(updatedConfig)
        writeResponse(
            output = output,
            statusCode = 200,
            statusText = "OK",
            contentType = "application/json; charset=utf-8",
            body = """{"ok":true,"summary":"${escapeJsonString(redactedSummary)}"}"""
        )
    }

    private fun validateSameOriginHeaders(headers: Map<String, String>): String? {
        val secFetchSite = headers["sec-fetch-site"]?.trim()?.lowercase()
        if (!secFetchSite.isNullOrEmpty() && secFetchSite != "same-origin" && secFetchSite != "none") {
            return "已拒绝跨站请求，请直接打开头显局域网配置页面提交"
        }

        val hostHeader = headers["host"]?.trim().orEmpty()
        val originHeader = headers["origin"]?.trim()
        if (!originHeader.isNullOrEmpty()) {
            if (originHeader.equals("null", ignoreCase = true) ||
                !isOriginMatchingHost(originHeader, hostHeader)
            ) {
                return "已拒绝跨源请求，请从头显配置页面提交"
            }
        } else {
            val refererHeader = headers["referer"]?.trim()
            if (!refererHeader.isNullOrEmpty() && !isOriginMatchingHost(refererHeader, hostHeader)) {
                return "已拒绝跨站来源请求，请从头显配置页面提交"
            }
        }
        return null
    }

    private fun validateCsrfToken(headers: Map<String, String>, payloadToken: String?): String? {
        val headerToken = headers["x-miruex-token"]?.trim()?.takeIf { it.isNotEmpty() }
        val bodyToken = payloadToken?.trim()?.takeIf { it.isNotEmpty() }
        val suppliedToken = headerToken ?: bodyToken

        if (suppliedToken == null) {
            return "安全校验令牌缺失，请刷新配置页面后重试"
        }

        val expectedBytes = sessionCsrfToken.toByteArray(Charsets.UTF_8)
        val actualBytes = suppliedToken.toByteArray(Charsets.UTF_8)
        if (!MessageDigest.isEqual(expectedBytes, actualBytes)) {
            return "安全校验令牌无效或已过期，请刷新配置页面后重试"
        }
        return null
    }

    private fun isOriginMatchingHost(originOrReferer: String, hostHeader: String): Boolean {
        if (hostHeader.isBlank()) return false
        val originAuthority = parseUrlAuthority(originOrReferer) ?: return false
        val hostAuthority = parseUrlAuthority("http://$hostHeader") ?: return false
        return originAuthority.first == hostAuthority.first && originAuthority.second == hostAuthority.second
    }

    private fun parseUrlAuthority(rawUrl: String): Pair<String, Int>? {
        val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
        val port = when {
            uri.port > 0 -> uri.port
            scheme == "https" -> 443
            else -> 80
        }
        return host to port
    }

    private fun parsePayload(request: HttpRequest): LanConfigPayload {
        val contentType = request.headers["content-type"].orEmpty().lowercase()
        val body = request.body.trim()
        if (body.isEmpty()) {
            throw IllegalArgumentException("Empty body")
        }

        return if (contentType.contains("application/x-www-form-urlencoded")) {
            val fields = parseFormUrlEncoded(body)
            LanConfigPayload(
                serverId = fields["serverId"] ?: fields["id"],
                sourceType = fields["sourceType"] ?: fields["type"],
                name = fields["name"] ?: fields["serverName"],
                baseUrl = fields["baseUrl"] ?: fields["serverUrl"] ?: fields["url"],
                username = fields["username"],
                password = fields["password"],
                customUserAgent = fields["customUserAgent"] ?: fields["userAgent"],
                tmdbApiKey = fields["tmdbApiKey"],
                aiBaseUrl = fields["aiBaseUrl"],
                aiModel = fields["aiModel"],
                aiApiKey = fields["aiApiKey"],
                volcAsrAppId = fields["volcAsrAppId"],
                volcAsrAccessToken = fields["volcAsrAccessToken"],
                volcAsrResourceId = fields["volcAsrResourceId"],
                csrfToken = fields["csrfToken"]
            )
        } else {
            json.decodeFromString<LanConfigPayload>(body)
        }
    }

    private fun parseFormUrlEncoded(body: String): Map<String, String> {
        val result = linkedMapOf<String, String>()
        for (pair in body.split('&')) {
            if (pair.isBlank()) continue
            val eqIdx = pair.indexOf('=')
            val rawKey = if (eqIdx >= 0) pair.substring(0, eqIdx) else pair
            val rawValue = if (eqIdx >= 0) pair.substring(eqIdx + 1) else ""
            val key = URLDecoder.decode(rawKey, Charsets.UTF_8.name())
            val value = URLDecoder.decode(rawValue, Charsets.UTF_8.name())
            result[key] = value
        }
        return result
    }

    private fun readHttpRequest(input: BufferedInputStream): ReadRequestResult {
        val headerBytes = ByteArrayOutputStream()
        var state = 0
        var totalHeaderBytes = 0

        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (totalHeaderBytes == 0) ReadRequestResult.Empty else ReadRequestResult.BadRequest
            }
            totalHeaderBytes++
            if (totalHeaderBytes > MAX_HEADER_BYTES) {
                return ReadRequestResult.HeaderTooLarge
            }
            headerBytes.write(b)

            // Detect \r\n\r\n or \n\n
            state = when {
                state == 0 && b == '\r'.code -> 1
                state == 1 && b == '\n'.code -> 2
                state == 2 && b == '\r'.code -> 3
                state == 3 && b == '\n'.code -> 4
                b == '\n'.code && (state == 2 || state == 5) -> 4
                b == '\n'.code -> 5
                else -> 0
            }
            if (state == 4) break
        }

        val headerText = headerBytes.toString(Charsets.UTF_8.name())
        val lines = headerText.split("\r\n", "\n").filter { it.isNotEmpty() }
        if (lines.isEmpty()) return ReadRequestResult.Empty

        val requestLineParts = lines.first().trim().split(' ')
        if (requestLineParts.size < 2) return ReadRequestResult.BadRequest

        val method = requestLineParts[0]
        val path = requestLineParts[1]
        val headers = linkedMapOf<String, String>()
        for (i in 1 until lines.size) {
            val colonIdx = lines[i].indexOf(':')
            if (colonIdx > 0) {
                val key = lines[i].substring(0, colonIdx).trim().lowercase()
                val value = lines[i].substring(colonIdx + 1).trim()
                headers[key] = value
            }
        }

        val rawContentLength = headers["content-length"]
        val contentLength = if (rawContentLength != null) {
            val parsedLength = rawContentLength.toLongOrNull() ?: return ReadRequestResult.BadRequest
            if (parsedLength < 0L) return ReadRequestResult.BadRequest
            if (parsedLength > MAX_BODY_BYTES) return ReadRequestResult.PayloadTooLarge
            parsedLength.toInt()
        } else {
            0
        }

        val body = if (contentLength > 0) {
            val bodyBuf = ByteArray(contentLength)
            var offset = 0
            while (offset < contentLength) {
                val read = input.read(bodyBuf, offset, contentLength - offset)
                if (read == -1) break
                offset += read
            }
            String(bodyBuf, 0, offset, Charsets.UTF_8)
        } else {
            ""
        }

        return ReadRequestResult.Ok(
            HttpRequest(method = method, path = path, headers = headers, body = body)
        )
    }

    private fun writeResponse(
        output: java.io.OutputStream,
        statusCode: Int,
        statusText: String,
        contentType: String,
        body: String
    ) {
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 $statusCode $statusText\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${bodyBytes.size}\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("X-Frame-Options: DENY\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }
        output.write(headers.toByteArray(Charsets.US_ASCII))
        if (bodyBytes.isNotEmpty()) {
            output.write(bodyBytes)
        }
        output.flush()
    }

    /**
     * 生成严格脱敏的已保存配置摘要（Zero-Leak：仅包含片源数量与密钥已配状态，绝不回显任何地址、账号、密码或密钥原文）。
     */
    internal fun buildRedactedConfigSummary(
        config: AppSecretsConfig = runCatching { configStore.loadConfig() }.getOrDefault(AppSecretsConfig())
    ): String {
        val serverCount = config.servers.size
        val tmdbStatus = if (config.tmdbApiKey.isNotBlank()) "已配置" else "未配置"
        val aiConfigured = config.aiApiKey.isNotBlank() &&
            config.aiBaseUrl.isNotBlank() &&
            config.aiModel.isNotBlank()
        val aiStatus = if (aiConfigured) "已配置" else "未配置"
        val voiceConfigured = config.volcAsrAccessToken.isNotBlank()
        val voiceStatus = if (voiceConfigured) "已配置" else "未配置"
        return "当前已保存 $serverCount 个片源 · TMDB $tmdbStatus · AI $aiStatus · 豆包语音 $voiceStatus"
    }

    private fun escapeJsonString(raw: String): String =
        raw.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")

    private fun buildConfigHtmlPage(): String {
        val redactedSummary = buildRedactedConfigSummary()
        val csrfToken = sessionCsrfToken
        return """
        <!DOCTYPE html>
        <html lang="zh-CN">
        <head>
          <meta charset="UTF-8" />
          <meta name="viewport" content="width=device-width, initial-scale=1.0" />
          <title>MiruEX — 局域网配置</title>
          <style>
            :root { color-scheme: dark; }
            body {
              margin: 0; padding: 24px;
              font-family: -apple-system, BlinkMacSystemFont, "PingFang SC", "Microsoft YaHei", "Segoe UI", Roboto, sans-serif;
              background: radial-gradient(circle at top, #182238 0%, #0b0f19 65%);
              color: #e6edf7; min-height: 100vh;
            }
            .card {
              max-width: 560px; margin: 0 auto; padding: 28px;
              background: rgba(18, 25, 42, 0.92);
              border: 1px solid rgba(110, 168, 254, 0.22);
              border-radius: 18px; box-shadow: 0 20px 50px rgba(0,0,0,0.45);
            }
            h1 { margin: 0 0 6px; font-size: 1.45rem; letter-spacing: 0.02em; }
            p.sub { margin: 0 0 16px; color: #94a3b8; font-size: 0.92rem; line-height: 1.5; }
            .summary-banner {
              margin: 0 0 20px; padding: 10px 14px;
              border-radius: 10px;
              background: rgba(255, 255, 255, 0.06);
              border: 1px solid rgba(255, 255, 255, 0.14);
              color: #e2e8f0; font-size: 0.86rem; line-height: 1.45;
            }
            h2 {
              margin: 22px 0 10px; font-size: 0.88rem;
              letter-spacing: 0.06em; color: #7dd3fc;
            }
            label { display: block; margin: 12px 0 5px; font-size: 0.88rem; color: #cbd5e1; }
            input, select {
              width: 100%; box-sizing: border-box; padding: 11px 13px;
              border-radius: 10px; border: 1px solid #334155;
              background: #0f172a; color: #f8fafc; font-size: 0.95rem;
            }
            input:focus, select:focus { outline: none; border-color: #38bdf8; box-shadow: 0 0 0 2px rgba(56,189,248,0.2); }
            button {
              margin-top: 22px; width: 100%; padding: 13px;
              border: none; border-radius: 12px; font-size: 1rem; font-weight: 600;
              background: linear-gradient(135deg, #0284c7, #6366f1); color: #fff; cursor: pointer;
            }
            button:hover { filter: brightness(1.08); }
            #status { margin-top: 14px; font-size: 0.92rem; min-height: 1.2em; }
            .ok { color: #4ade80; }
            .err { color: #f87171; }
          </style>
        </head>
        <body>
          <div class="card">
            <h1>MiruEX · 局域网配置</h1>
            <p class="sub">请仅在可信家庭 Wi-Fi 下使用本临时页面，配置完成后及时在头显端关闭服务。所有凭据均仅加密保存在头显本机 Keystore 中。</p>
            <div id="summaryBanner" class="summary-banner">$redactedSummary</div>
            <form id="cfgForm" method="POST" action="/api/config">
              <input id="csrfToken" name="csrfToken" type="hidden" value="$csrfToken" />
              <h2>媒体服务器配置</h2>
              <label for="sourceType">媒体源类型</label>
              <select id="sourceType" name="sourceType">
                <option value="EMBY">Emby 媒体服务器</option>
                <option value="WEBDAV">WebDAV 存储 / NAS（支持标准媒体库刮削）</option>
              </select>

              <label for="serverName">服务器名称</label>
              <input id="serverName" name="serverName" type="text" placeholder="家庭影院 / NAS WebDAV" />

              <label for="baseUrl">服务器地址（留空则仅保存下方 TMDB / AI 密钥）</label>
              <input id="baseUrl" name="baseUrl" type="url" placeholder="http://192.168.1.10:8096" />

              <label for="username">用户名</label>
              <input id="username" name="username" type="text" autocomplete="username" placeholder="请输入用户名" />

              <label for="password">密码</label>
              <input id="password" name="password" type="password" autocomplete="current-password" placeholder="请输入密码" />

              <label for="customUserAgent">自定义 User-Agent（留空保持当前配置）</label>
              <input id="customUserAgent" name="customUserAgent" type="text" placeholder="${ServerConfig.DEFAULT_USER_AGENT}" />

              <h2>可选元数据与 AI 密钥</h2>
              <label for="tmdbApiKey">TMDB API 密钥</label>
              <input id="tmdbApiKey" name="tmdbApiKey" type="password" placeholder="选填" />

              <label for="aiBaseUrl">AI 接口地址 (Base URL)</label>
              <input id="aiBaseUrl" name="aiBaseUrl" type="url" placeholder="https://api.openai.com/v1" />

              <label for="aiModel">AI 模型名称</label>
              <input id="aiModel" name="aiModel" type="text" placeholder="gpt-4o-mini" />

              <label for="aiApiKey">AI API 密钥</label>
              <input id="aiApiKey" name="aiApiKey" type="password" placeholder="选填" />

              <h2>豆包流式语音搜索（火山引擎，选填）</h2>
              <label for="volcAsrAppId">火山引擎 APP ID（新版 API Key 模式选填）</label>
              <input id="volcAsrAppId" name="volcAsrAppId" type="text" placeholder="选填，旧版 Access Token 模式需填写" />

              <label for="volcAsrAccessToken">API Key / Access Token</label>
              <input id="volcAsrAccessToken" name="volcAsrAccessToken" type="password" placeholder="填写新版 UUID API Key 或旧版 Access Token" />

              <label for="volcAsrResourceId">流式模型 Resource ID</label>
              <select id="volcAsrResourceId" name="volcAsrResourceId">
                <option value="volc.seedasr.sauc.duration">豆包流式 2.0（volc.seedasr.sauc.duration，默认）</option>
                <option value="volc.bigasr.sauc.duration">豆包流式 1.0（volc.bigasr.sauc.duration，旧版）</option>
              </select>

              <button type="submit">保存并同步到头显</button>
              <div id="status"></div>
            </form>
          </div>
          <script>
            const sourceTypeEl = document.getElementById('sourceType');
            const baseUrlEl = document.getElementById('baseUrl');
            const summaryBannerEl = document.getElementById('summaryBanner');
            sourceTypeEl.addEventListener('change', () => {
              baseUrlEl.placeholder = sourceTypeEl.value === 'WEBDAV'
                ? 'http://192.168.1.10:5244/dav'
                : 'http://192.168.1.10:8096';
            });
            document.getElementById('cfgForm').addEventListener('submit', async (e) => {
              e.preventDefault();
              const status = document.getElementById('status');
              status.className = '';
              status.textContent = '正在保存配置...';
              const data = Object.fromEntries(new FormData(e.target).entries());
              try {
                const res = await fetch('/api/config', {
                  method: 'POST',
                  headers: {
                    'Content-Type': 'application/json',
                    'X-MiruEX-Token': data.csrfToken || ''
                  },
                  body: JSON.stringify(data)
                });
                const body = await res.json();
                if (res.ok && body.ok) {
                  status.className = 'ok';
                  status.textContent = '保存成功！现在可以返回 Quest 3 继续使用。';
                  if (body.summary && summaryBannerEl) {
                    summaryBannerEl.textContent = body.summary;
                  }
                } else {
                  status.className = 'err';
                  status.textContent = body.error || '配置保存失败，请检查填写内容。';
                }
              } catch (err) {
                status.className = 'err';
                status.textContent = '连接头显失败：' + err.message;
              }
            });
          </script>
        </body>
        </html>
    """.trimIndent()
    }

    private sealed interface ReadRequestResult {
        data object Empty : ReadRequestResult
        data object HeaderTooLarge : ReadRequestResult
        data object PayloadTooLarge : ReadRequestResult
        data object BadRequest : ReadRequestResult
        data class Ok(val request: HttpRequest) : ReadRequestResult
    }

    private data class HttpRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: String
    )

    @Serializable
    private data class LanConfigPayload(
        val serverId: String? = null,
        val sourceType: String? = null,
        val name: String? = null,
        val serverName: String? = null,
        val baseUrl: String? = null,
        val serverUrl: String? = null,
        val username: String? = null,
        val password: String? = null,
        val customUserAgent: String? = null,
        val userAgent: String? = null,
        val customHeaders: Map<String, String>? = null,
        val tmdbApiKey: String? = null,
        val aiBaseUrl: String? = null,
        val aiModel: String? = null,
        val aiApiKey: String? = null,
        val volcAsrAppId: String? = null,
        val volcAsrAccessToken: String? = null,
        val volcAsrResourceId: String? = null,
        val csrfToken: String? = null
    )

    companion object {
        const val DEFAULT_PORT = 8765
        private const val TAG = "LanConfigServer"
        private const val CLIENT_TIMEOUT_MS = 10_000
        private const val MAX_HEADER_BYTES = 16 * 1024
        private const val MAX_BODY_BYTES = 256 * 1024
        private val CSRF_RANDOM = SecureRandom()
        private val HEX_CHARS = charArrayOf(
            '0', '1', '2', '3', '4', '5', '6', '7',
            '8', '9', 'a', 'b', 'c', 'd', 'e', 'f'
        )

        private fun generateCsrfToken(): String {
            val bytes = ByteArray(24)
            CSRF_RANDOM.nextBytes(bytes)
            return buildString(bytes.size * 2) {
                for (b in bytes) {
                    val v = b.toInt() and 0xFF
                    append(HEX_CHARS[v ushr 4])
                    append(HEX_CHARS[v and 0x0F])
                }
            }
        }
    }
}
