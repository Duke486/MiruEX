package com.spatialmedia.data.webdav

import com.spatialmedia.data.security.RedactingDiagnosticLogger
import com.spatialmedia.domain.DiagnosticLogger
import com.spatialmedia.domain.ServerConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.StringReader
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLException
import javax.xml.parsers.DocumentBuilderFactory

class WebDavException(
    val statusCode: Int,
    val path: String,
    message: String,
    cause: Throwable? = null
) : IOException(message, cause)

internal data class DigestChallenge(
    val realm: String,
    val nonce: String,
    val qop: String? = null,
    val opaque: String? = null,
    val algorithm: String = "MD5",
    val stale: Boolean = false
)

/**
 * Low-level WebDAV protocol client backed by OkHttp and standard JVM XML DOM parsing.
 *
 * Features:
 * - `PROPFIND` (`Depth: 1` / `Depth: 0`) over HTTP & HTTPS
 * - Automatic HTTP Basic and RFC 2617/7616 Digest authentication (handling 401 Digest challenges)
 * - Safe UTF-8 / Chinese / space / special-character URL encoding and RFC 3986 percent-decoding
 * - Custom User-Agent and custom HTTP headers
 * - Built-in concurrency throttling ([Semaphore], default 2) and 429/503 exponential backoff retry
 * - Namespace-agnostic multistatus XML parsing (`D:`, `d:`, `lp1:`, or unprefixed)
 */
class WebDavClient(
    @Volatile var server: ServerConfig,
    private val okHttpClient: OkHttpClient,
    private val logger: DiagnosticLogger,
    maxConcurrency: Int = DEFAULT_MAX_CONCURRENCY,
    private val maxRetries: Int = DEFAULT_MAX_RETRIES,
    private val baseRetryDelayMs: Long = DEFAULT_BASE_RETRY_DELAY_MS,
    private val maxRetryDelayMs: Long = DEFAULT_MAX_RETRY_DELAY_MS,
    private val delayFn: suspend (Long) -> Unit = { delay(it) }
) {
    private val semaphore = Semaphore(maxConcurrency.coerceAtLeast(1))
    private val digestNonceCounter = AtomicInteger(0)
    private val secureRandom = SecureRandom()
    private val effectiveConnectTimeoutMs: Long = okHttpClient.connectTimeoutMillis
        .takeIf { it > 0 }
        ?.toLong()
        ?.coerceAtMost(CONNECT_TIMEOUT_MS)
        ?: CONNECT_TIMEOUT_MS
    // 独立短生命周期 WebDAV 连接池（15s 空闲回收 + 35s 读超时）：
    // CloudDrive2 等内置 WebDAV 服务常在空闲后单向半关闭 Keep-Alive 套接字，
    // 短 TTL + 读超时宽容云盘挂载冷唤醒，彻底杜绝复用死连接引发的持续断连。
    private val webDavConnectionPool = ConnectionPool(8, 15, TimeUnit.SECONDS)
    private val effectiveReadTimeoutMs: Long = okHttpClient.readTimeoutMillis
        .takeIf { it > 0 }
        ?.toLong()
        ?.coerceAtLeast(READ_TIMEOUT_MS)
        ?: READ_TIMEOUT_MS
    private val manualRedirectClient: OkHttpClient = okHttpClient.newBuilder()
        .connectionPool(webDavConnectionPool)
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(effectiveConnectTimeoutMs, TimeUnit.MILLISECONDS)
        .readTimeout(effectiveReadTimeoutMs, TimeUnit.MILLISECONDS)
        .writeTimeout(WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()
    private val http1FallbackClient: OkHttpClient = manualRedirectClient.newBuilder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .build()
    private val preferHttp1ForServer = ConcurrentHashMap.newKeySet<String>()
    private val preferEmptyPropfindBodyForServer = ConcurrentHashMap.newKeySet<String>()
    private val preferAllPropBodyForServer = ConcurrentHashMap.newKeySet<String>()

    /**
     * 主动清理空闲连接与陈旧 Digest 质询缓存，用于切服重连或服务端重启后立即可用。
     */
    fun resetConnectionState() {
        cachedDigestChallenge = null
        runCatching { webDavConnectionPool.evictAll() }
    }

    @Volatile
    private var cachedDigestChallenge: Pair<String, DigestChallenge>? = null

    suspend fun testConnection(targetServer: ServerConfig = server): WebDavResource {
        val result = propfind(
            path = "/",
            depth = 1,
            targetServer = targetServer,
            priorityBypassSemaphore = true,
            readTimeoutMsOverride = FAST_PROBE_READ_TIMEOUT_MS,
            maxTransportRetriesOverride = 1
        )
        return result.self ?: WebDavResource(
            path = "/",
            isDirectory = true,
            displayName = targetServer.name.ifBlank { "/" }
        )
    }

    suspend fun propfind(
        path: String,
        depth: Int = 1,
        targetServer: ServerConfig = server,
        priorityBypassSemaphore: Boolean = false,
        readTimeoutMsOverride: Long? = null,
        maxTransportRetriesOverride: Int? = null
    ): WebDavPropfindResult {
        val normalizedPath = WebDavPathUtils.normalizePath(path)
        val url = buildHttpUrl(normalizedPath, isDirectory = true, targetServer = targetServer)
        val xmlBody = executeRequest(
            method = "PROPFIND",
            initialUrl = url,
            logicalPath = normalizedPath,
            targetServer = targetServer,
            extraHeaders = mapOf("Depth" to depth.toString()),
            bodyProvider = { PROPFIND_REQUEST_BODY.toRequestBody(XML_MEDIA_TYPE) },
            maxResponseBytes = MAX_PROPFIND_BYTES,
            priorityBypassSemaphore = priorityBypassSemaphore,
            readTimeoutMsOverride = readTimeoutMsOverride,
            maxTransportRetriesOverride = maxTransportRetriesOverride
        )
        return parseMultistatus(
            xml = xmlBody,
            requestedDirectoryPath = normalizedPath,
            targetServer = targetServer
        )
    }

    suspend fun getText(
        path: String,
        maxBytes: Long = MAX_TEXT_BYTES,
        targetServer: ServerConfig = server
    ): String {
        val normalizedPath = WebDavPathUtils.normalizePath(path)
        val url = buildHttpUrl(normalizedPath, isDirectory = false, targetServer = targetServer)
        return executeRequest(
            method = "GET",
            initialUrl = url,
            logicalPath = normalizedPath,
            targetServer = targetServer,
            extraHeaders = emptyMap(),
            bodyProvider = { null },
            maxResponseBytes = maxBytes
        )
    }

    fun buildResourceUrl(
        path: String,
        isDirectory: Boolean = false,
        targetServer: ServerConfig = server
    ): String = buildHttpUrl(path, isDirectory = isDirectory, targetServer = targetServer).toString()

    fun resolveUserAgent(targetServer: ServerConfig = server): String {
        val fromCustomHeader = targetServer.customHeaders.entries
            .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
            ?.value
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        return fromCustomHeader
            ?: targetServer.customUserAgent.trim().ifEmpty { ServerConfig.DEFAULT_USER_AGENT }
    }

    /**
     * Builds HTTP request headers (including Basic or cached Digest `Authorization` plus custom headers)
     * suitable for direct streaming via Media3/ExoPlayer or image fetching via Coil.
     */
    fun buildRequestHeaders(
        method: String = "GET",
        url: String,
        targetServer: ServerConfig = server
    ): Map<String, String> {
        val headers = linkedMapOf<String, String>()
        for ((k, v) in targetServer.customHeaders) {
            val key = k.trim()
            if (key.isNotEmpty()) {
                headers[key] = v
            }
        }
        val hasCustomAuth = headers.keys.any { it.equals("Authorization", ignoreCase = true) }
        if (!hasCustomAuth && hasCredentials(targetServer)) {
            val parsedUrl = runCatching { url.toHttpUrl() }.getOrNull()
            val authHeader = buildAuthorizationHeader(
                method = method,
                url = parsedUrl,
                targetServer = targetServer,
                explicitDigest = getCachedDigest(targetServer)
            )
            if (authHeader != null) {
                headers["Authorization"] = authHeader
            }
        }
        return headers
    }

    private suspend fun executeRequest(
        method: String,
        initialUrl: HttpUrl,
        logicalPath: String,
        targetServer: ServerConfig,
        extraHeaders: Map<String, String>,
        bodyProvider: () -> RequestBody?,
        maxResponseBytes: Long,
        priorityBypassSemaphore: Boolean = false,
        readTimeoutMsOverride: Long? = null,
        maxTransportRetriesOverride: Int? = null
    ): String {
        val block: suspend () -> String = {
            executeRequestUnlocked(
                method = method,
                initialUrl = initialUrl,
                logicalPath = logicalPath,
                targetServer = targetServer,
                extraHeaders = extraHeaders,
                bodyProvider = bodyProvider,
                maxResponseBytes = maxResponseBytes,
                readTimeoutMsOverride = readTimeoutMsOverride,
                maxTransportRetriesOverride = maxTransportRetriesOverride
            )
        }
        return if (priorityBypassSemaphore) {
            block()
        } else {
            semaphore.withPermit { block() }
        }
    }

    private suspend fun executeRequestUnlocked(
        method: String,
        initialUrl: HttpUrl,
        logicalPath: String,
        targetServer: ServerConfig,
        extraHeaders: Map<String, String>,
        bodyProvider: () -> RequestBody?,
        maxResponseBytes: Long,
        readTimeoutMsOverride: Long?,
        maxTransportRetriesOverride: Int?
    ): String = withContext(Dispatchers.IO) {
            val effectiveTransportRetries = (maxTransportRetriesOverride ?: MAX_TRANSPORT_RETRIES).coerceAtLeast(0)
            var currentUrl = initialUrl
            var digestChallenge = getCachedDigest(targetServer)
            var digestAttempted = false
            var digestRetryCount = 0
            var basicFallbackAttempted = false
            var redirectCount = 0
            var retryAttempt = 0
            var transportRetryCount = 0
            var forceConnectionClose = false
            var forceHttp1 = originCacheKey(initialUrl) in preferHttp1ForServer
            var propfindBodyMode = when {
                method != "PROPFIND" -> PropfindBodyMode.STANDARD
                originCacheKey(initialUrl) in preferEmptyPropfindBodyForServer -> PropfindBodyMode.EMPTY
                originCacheKey(initialUrl) in preferAllPropBodyForServer -> PropfindBodyMode.ALLPROP
                else -> PropfindBodyMode.STANDARD
            }
            val triedPropfindModes = HashSet<PropfindBodyMode>().apply { add(propfindBodyMode) }

            while (true) {
                val currentOriginKey = originCacheKey(currentUrl)
                if (currentOriginKey in preferHttp1ForServer) {
                    forceHttp1 = true
                }
                val isSameOrigin = currentUrl.scheme.equals(initialUrl.scheme, ignoreCase = true) &&
                    currentUrl.host.equals(initialUrl.host, ignoreCase = true) &&
                    currentUrl.port == initialUrl.port
                val effectiveBody = when {
                    method != "PROPFIND" -> bodyProvider()
                    propfindBodyMode == PropfindBodyMode.EMPTY -> ByteArray(0).toRequestBody(null)
                    propfindBodyMode == PropfindBodyMode.ALLPROP -> ALLPROP_REQUEST_BODY.toRequestBody(XML_MEDIA_TYPE)
                    else -> bodyProvider()
                }
                val effectiveHeaders = if (forceConnectionClose) {
                    extraHeaders + ("Connection" to "close")
                } else {
                    extraHeaders
                }
                val request = buildOkHttpRequest(
                    method = method,
                    url = currentUrl,
                    targetServer = targetServer,
                    extraHeaders = effectiveHeaders,
                    body = effectiveBody,
                    digestChallenge = if (isSameOrigin) digestChallenge else null,
                    isSameOrigin = isSameOrigin
                )

                val baseClient = if (forceHttp1) http1FallbackClient else manualRedirectClient
                val activeClient = if (readTimeoutMsOverride != null && readTimeoutMsOverride > 0L) {
                    baseClient.newBuilder()
                        .readTimeout(readTimeoutMsOverride, TimeUnit.MILLISECONDS)
                        .callTimeout(readTimeoutMsOverride + CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                        .build()
                } else {
                    baseClient
                }
                val call = activeClient.newCall(request)
                val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
                    if (cause != null) {
                        call.cancel()
                    }
                }

                var redirectTarget: HttpUrl? = null
                var retryDigest = false
                var retryPropfindBodyMode = false
                var retryFreshTransport = false
                var retryDelayMs: Long? = null
                var responseText: String? = null

                try {
                    call.execute().use { resp ->
                        if (forceHttp1) {
                            preferHttp1ForServer.add(currentOriginKey)
                        }
                        val code = resp.code

                        // Handle 301/302/307/308 redirects for custom WebDAV methods (e.g. PROPFIND)
                        if (code in REDIRECT_CODES && redirectCount < MAX_REDIRECTS) {
                            val location = resp.header("Location")
                            val resolved = location?.let { currentUrl.resolve(it) }
                            if (resolved != null) {
                                redirectTarget = resolved
                                return@use
                            }
                        }

                        // Handle 401 Digest challenge or stale Digest -> Basic fallback
                        if (code == 401 && isSameOrigin && hasCredentials(targetServer)) {
                            val digestHeader = resp.headers("WWW-Authenticate")
                                .firstOrNull { it.trim().startsWith("Digest ", ignoreCase = true) }
                            val parsed = digestHeader?.let(::parseDigestChallenge)
                            if (parsed != null && (!digestAttempted || (parsed.stale && digestRetryCount < MAX_DIGEST_RETRIES))) {
                                cacheDigest(targetServer, parsed)
                                digestChallenge = parsed
                                digestAttempted = true
                                digestRetryCount++
                                retryDigest = true
                                logger.log(TAG, "$method 收到 Digest 鉴权质询，正在使用 Digest 重试")
                                return@use
                            }
                            if (digestChallenge != null && !basicFallbackAttempted) {
                                cachedDigestChallenge = null
                                digestChallenge = null
                                basicFallbackAttempted = true
                                retryDigest = true
                                logger.log(TAG, "$method 旧 Digest 凭据已失效，清除缓存并回退 Basic 重试")
                                return@use
                            }
                        }

                        // Handle servers (e.g. CloudDrive2 / custom WebDAV) that reject custom XML PROPFIND bodies
                        if (method == "PROPFIND" && (code == 400 || code == 405 || code == 415 || code == 500)) {
                            val nextMode = listOf(PropfindBodyMode.EMPTY, PropfindBodyMode.ALLPROP)
                                .firstOrNull { it !in triedPropfindModes }
                            if (nextMode != null) {
                                triedPropfindModes.add(nextMode)
                                propfindBodyMode = nextMode
                                retryPropfindBodyMode = true
                                logger.log(
                                    TAG,
                                    "PROPFIND 返回 HTTP $code，切换 ${nextMode.name} 请求体重试 path=${RedactingDiagnosticLogger.hashItemToken(logicalPath)}"
                                )
                                return@use
                            }
                        }

                        // Handle 429 / 502 / 503 / 504 with exponential backoff retry (fresh socket)
                        if ((code == 429 || code == 502 || code == 503 || code == 504) && retryAttempt < maxRetries) {
                            forceConnectionClose = true
                            retryDelayMs = computeRetryDelayMs(
                                attempt = retryAttempt,
                                retryAfterHeader = resp.header("Retry-After")
                            )
                            return@use
                        }

                        if (code !in 200..299) {
                            val friendlyMsg = when (code) {
                                401 -> "WebDAV 鉴权失败（401），请检查用户名或密码"
                                403 -> "WebDAV 访问被拒绝（403），当前账号无权访问该目录"
                                404 -> "WebDAV 路径不存在（404）：$logicalPath"
                                405 -> "服务器不支持 WebDAV PROPFIND 请求（405），请确认路径指向 WebDAV 服务"
                                429 -> "WebDAV 服务器限流（429），请稍后重试"
                                503 -> "WebDAV 服务暂不可用（503），请稍后重试"
                                else -> "WebDAV 请求失败（HTTP $code）"
                            }
                            logger.log(
                                TAG,
                                "$method 失败 code=$code path=${RedactingDiagnosticLogger.hashItemToken(logicalPath)}"
                            )
                            throw WebDavException(statusCode = code, path = logicalPath, message = friendlyMsg)
                        }

                        if (method == "PROPFIND") {
                            when (propfindBodyMode) {
                                PropfindBodyMode.EMPTY -> {
                                    preferEmptyPropfindBodyForServer.add(currentOriginKey)
                                    preferAllPropBodyForServer.remove(currentOriginKey)
                                }
                                PropfindBodyMode.ALLPROP -> {
                                    preferAllPropBodyForServer.add(currentOriginKey)
                                    preferEmptyPropfindBodyForServer.remove(currentOriginKey)
                                }
                                PropfindBodyMode.STANDARD -> Unit
                            }
                        }
                        val body = resp.body
                        responseText = if (body == null) "" else readBoundedUtf8(body, maxResponseBytes, logicalPath)
                    }
                } catch (wde: WebDavException) {
                    throw wde
                } catch (io: IOException) {
                    coroutineContext.ensureActive()
                    // OkHttp 对携带请求体的自定义 PROPFIND 不会自动重试失效 Keep-Alive 套接字；
                    // 无论是否已切 HTTP/1.1，只要不是明确不可达错误，立即驱逐旧连接池并以 Connection: close 建新连接重试！
                    if (transportRetryCount < effectiveTransportRetries && !isFailFastTransportError(io)) {
                        transportRetryCount++
                        forceHttp1 = true
                        forceConnectionClose = true
                        preferHttp1ForServer.add(currentOriginKey)
                        runCatching { webDavConnectionPool.evictAll() }
                        retryFreshTransport = true
                        logger.log(
                            TAG,
                            "$method 连接抖动/半关闭(${io::class.java.simpleName})，驱逐连接池并新建 HTTP/1.1 短连接第 $transportRetryCount 次重试 path=${RedactingDiagnosticLogger.hashItemToken(logicalPath)}"
                        )
                    } else {
                        logger.log(
                            TAG,
                            "$method 网络请求异常 path=${RedactingDiagnosticLogger.hashItemToken(logicalPath)}: ${io::class.java.simpleName}"
                        )
                        throw WebDavException(
                            statusCode = -1,
                            path = logicalPath,
                            message = "无法连接 WebDAV 服务器：${io.message ?: "网络异常"}",
                            cause = io
                        )
                    }
                } finally {
                    cancelHandle?.dispose()
                }

                if (retryFreshTransport) {
                    if (transportRetryCount >= 2) {
                        delayFn(TRANSPORT_RETRY_DELAY_MS)
                    }
                    continue
                }
                if (redirectTarget != null) {
                    currentUrl = redirectTarget!!
                    redirectCount++
                    continue
                }
                if (retryDigest) {
                    continue
                }
                if (retryPropfindBodyMode) {
                    continue
                }
                if (retryDelayMs != null) {
                    retryAttempt++
                    logger.log(TAG, "$method 收到限流/暂不可用响应，第 $retryAttempt 次退避重试（${retryDelayMs}ms）")
                    delayFn(retryDelayMs!!)
                    continue
                }
                return@withContext responseText.orEmpty()
            }
            @Suppress("UNREACHABLE_CODE")
            error("Unreachable")
        }

    private fun readBoundedUtf8(
        body: okhttp3.ResponseBody,
        maxBytes: Long,
        logicalPath: String
    ): String {
        val stream = body.byteStream()
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            val read = stream.read(buffer)
            if (read == -1) break
            total += read
            if (total > maxBytes) {
                throw WebDavException(
                    statusCode = 200,
                    path = logicalPath,
                    message = "WebDAV 响应体积超出安全上限（>$maxBytes 字节）"
                )
            }
            output.write(buffer, 0, read)
        }
        return output.toString(Charsets.UTF_8.name())
    }

    private fun buildOkHttpRequest(
        method: String,
        url: HttpUrl,
        targetServer: ServerConfig,
        extraHeaders: Map<String, String>,
        body: RequestBody?,
        digestChallenge: DigestChallenge?,
        isSameOrigin: Boolean = true
    ): Request {
        val builder = Request.Builder()
            .url(url)
            .method(method, body)

        var hasCustomUserAgent = false
        var hasCustomAuth = false
        for ((k, v) in targetServer.customHeaders) {
            val key = k.trim()
            if (key.isEmpty()) continue
            if (key.equals("User-Agent", ignoreCase = true)) hasCustomUserAgent = true
            if (key.equals("Authorization", ignoreCase = true)) hasCustomAuth = true
            if (!isSameOrigin && isSensitiveHeaderName(key)) continue
            builder.header(key, v)
        }

        if (!hasCustomUserAgent) {
            builder.header("User-Agent", resolveUserAgent(targetServer))
        }

        for ((k, v) in extraHeaders) {
            builder.header(k, v)
        }

        if (isSameOrigin && (!hasCustomAuth || digestChallenge != null) && hasCredentials(targetServer)) {
            val authHeader = buildAuthorizationHeader(
                method = method,
                url = url,
                targetServer = targetServer,
                explicitDigest = digestChallenge
            )
            if (authHeader != null) {
                builder.header("Authorization", authHeader)
            }
        }

        return builder.build()
    }

    private fun isSensitiveHeaderName(name: String): Boolean = when (name.lowercase(Locale.ROOT)) {
        "authorization", "cookie", "x-emby-token", "x-mediabrowser-token", "x-emby-authorization" -> true
        else -> false
    }

    private fun buildAuthorizationHeader(
        method: String,
        url: HttpUrl?,
        targetServer: ServerConfig,
        explicitDigest: DigestChallenge?
    ): String? {
        if (!hasCredentials(targetServer)) return null
        if (explicitDigest != null && url != null) {
            return buildDigestHeader(
                challenge = explicitDigest,
                method = method,
                url = url,
                username = targetServer.username,
                password = targetServer.password
            )
        }
        return Credentials.basic(targetServer.username, targetServer.password, Charsets.UTF_8)
    }

    private fun buildDigestHeader(
        challenge: DigestChallenge,
        method: String,
        url: HttpUrl,
        username: String,
        password: String
    ): String {
        val digestUri = buildString {
            append(url.encodedPath)
            val query = url.encodedQuery
            if (!query.isNullOrEmpty()) {
                append('?').append(query)
            }
        }

        val algoUpper = challenge.algorithm.uppercase(Locale.ROOT)
        val hashAlgo = when {
            algoUpper.startsWith("SHA-256") || algoUpper.startsWith("SHA256") -> "SHA-256"
            else -> "MD5"
        }
        val isSess = algoUpper.endsWith("-SESS")

        val nc = "%08x".format(Locale.ROOT, digestNonceCounter.incrementAndGet())
        val cnonceBytes = ByteArray(8).also { secureRandom.nextBytes(it) }
        val cnonce = cnonceBytes.joinToString("") { "%02x".format(it) }

        val ha1Base = hashHex(hashAlgo, "$username:${challenge.realm}:$password")
        val ha1 = if (isSess) {
            hashHex(hashAlgo, "$ha1Base:${challenge.nonce}:$cnonce")
        } else {
            ha1Base
        }
        val ha2 = hashHex(hashAlgo, "$method:$digestUri")

        val selectedQop = challenge.qop
            ?.split(',')
            ?.map { it.trim().lowercase(Locale.ROOT) }
            ?.firstOrNull { it == "auth" }

        val responseHash = if (selectedQop != null) {
            hashHex(hashAlgo, "$ha1:${challenge.nonce}:$nc:$cnonce:$selectedQop:$ha2")
        } else {
            hashHex(hashAlgo, "$ha1:${challenge.nonce}:$ha2")
        }

        val parts = mutableListOf(
            "username=\"${escapeQuotes(username)}\"",
            "realm=\"${escapeQuotes(challenge.realm)}\"",
            "nonce=\"${escapeQuotes(challenge.nonce)}\"",
            "uri=\"${escapeQuotes(digestUri)}\"",
            "response=\"$responseHash\""
        )
        if (challenge.algorithm.isNotBlank()) {
            parts += "algorithm=${challenge.algorithm}"
        }
        if (selectedQop != null) {
            parts += "qop=$selectedQop"
            parts += "nc=$nc"
            parts += "cnonce=\"$cnonce\""
        }
        if (!challenge.opaque.isNullOrBlank()) {
            parts += "opaque=\"${escapeQuotes(challenge.opaque)}\""
        }
        return "Digest ${parts.joinToString(", ")}"
    }

    internal fun buildHttpUrl(
        relativePath: String,
        isDirectory: Boolean,
        targetServer: ServerConfig = server
    ): HttpUrl {
        val rawBase = targetServer.baseUrl.trim().trimEnd('/')
        val baseUrl = try {
            rawBase.toHttpUrl()
        } catch (e: IllegalArgumentException) {
            throw WebDavException(
                statusCode = -1,
                path = relativePath,
                message = "无效的 WebDAV 服务器地址：$rawBase",
                cause = e
            )
        }

        val normalized = WebDavPathUtils.normalizePath(relativePath)
        val builder = baseUrl.newBuilder()

        // Ensure no trailing empty segment on baseUrl before appending children
        val baseSegments = baseUrl.pathSegments.filter { it.isNotEmpty() }
        builder.encodedPath("/")
        for (segment in baseSegments) {
            builder.addEncodedPathSegment(encodePathSegmentRfc3986(segment))
        }

        val relativeSegments = normalized.split('/').filter { it.isNotEmpty() }
        for (segment in relativeSegments) {
            builder.addEncodedPathSegment(encodePathSegmentRfc3986(segment))
        }

        if (isDirectory && (baseSegments.isNotEmpty() || relativeSegments.isNotEmpty())) {
            builder.addEncodedPathSegment("")
        }
        return builder.build()
    }

    /**
     * 按 RFC 3986 pchar 规范编码单个路径段：
     * 保留安全字符（字母数字及 `-._~!$&'()*+,;=:@`），将空格、`#`、`[`、`]`、中文等转为大写 `%XX`。
     */
    private fun encodePathSegmentRfc3986(segment: String): String {
        val bytes = segment.toByteArray(Charsets.UTF_8)
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            val isSafe = (c in 'A'.code..'Z'.code) ||
                (c in 'a'.code..'z'.code) ||
                (c in '0'.code..'9'.code) ||
                c == '-'.code || c == '.'.code || c == '_'.code || c == '~'.code ||
                c == '!'.code || c == '$'.code || c == '&'.code || c == '\''.code ||
                c == '('.code || c == ')'.code || c == '*'.code || c == '+'.code ||
                c == ','.code || c == ';'.code || c == '='.code || c == ':'.code ||
                c == '@'.code
            if (isSafe) {
                sb.append(c.toChar())
            } else {
                sb.append('%')
                sb.append(HEX_DIGITS[(c ushr 4) and 0x0F])
                sb.append(HEX_DIGITS[c and 0x0F])
            }
        }
        return sb.toString()
    }

    internal fun parseMultistatus(
        xml: String,
        requestedDirectoryPath: String,
        targetServer: ServerConfig = server
    ): WebDavPropfindResult {
        val trimmed = xml.removePrefix("\uFEFF").trim()
        if (trimmed.isEmpty()) {
            return WebDavPropfindResult(
                directoryPath = requestedDirectoryPath,
                self = null,
                children = emptyList()
            )
        }

        val doc = try {
            requireNotNull(DOCUMENT_BUILDER_FACTORY.get()).newDocumentBuilder().parse(InputSource(StringReader(trimmed)))
        } catch (e: Throwable) {
            throw WebDavException(
                statusCode = 207,
                path = requestedDirectoryPath,
                message = "解析 WebDAV 目录 XML 响应失败：${e.message ?: "格式异常"}",
                cause = e
            )
        }

        val basePrefixSegments = extractBasePathSegments(targetServer)
        val normalizedRequested = WebDavPathUtils.normalizePath(requestedDirectoryPath)

        var selfEntry: WebDavResource? = null
        val children = mutableListOf<WebDavResource>()
        val seenChildPaths = HashSet<String>()

        val responseElements = findDescendantElementsByLocalName(doc.documentElement, "response")
        for (responseEl in responseElements) {
            val rawHref = findDirectChildText(responseEl, "href") ?: continue
            val decodedRelativePath = decodeHrefToRelativePath(rawHref, basePrefixSegments) ?: continue

            val propElement = selectPreferredPropElement(responseEl)
            val resourceTypeEl = propElement?.let { findDirectChildElement(it, "resourcetype") }
            val hasCollectionTag = resourceTypeEl?.let {
                findDirectChildElement(it, "collection") != null
            } ?: false

            val contentType = propElement?.let { findDirectChildText(it, "getcontenttype") }
            val isDirectory = hasCollectionTag ||
                contentType.equals("httpd/unix-directory", ignoreCase = true) ||
                (resourceTypeEl == null && rawHref.trim().endsWith("/"))

            val contentLength = propElement
                ?.let { findDirectChildText(it, "getcontentlength") }
                ?.trim()
                ?.toLongOrNull()
                ?: 0L

            val etag = propElement
                ?.let { findDirectChildText(it, "getetag") }
                ?.trim()
                ?.takeIf { it.isNotEmpty() }

            val lastModified = propElement
                ?.let { findDirectChildText(it, "getlastmodified") }
                ?.trim()
                ?.takeIf { it.isNotEmpty() }

            val displayName = propElement
                ?.let { findDirectChildText(it, "displayname") }
                ?.trim()
                ?.takeIf { it.isNotEmpty() }

            val resource = WebDavResource(
                path = decodedRelativePath,
                isDirectory = isDirectory,
                contentLength = if (isDirectory) 0L else contentLength,
                etag = etag,
                lastModified = lastModified,
                lastModifiedEpochMs = parseWebDavDateEpochMs(lastModified),
                contentType = contentType,
                displayName = displayName
            )

            if (decodedRelativePath == normalizedRequested) {
                selfEntry = resource.copy(isDirectory = true)
            } else if (isDescendantPath(decodedRelativePath, normalizedRequested) && seenChildPaths.add(decodedRelativePath)) {
                children += resource
            }
        }

        return WebDavPropfindResult(
            directoryPath = normalizedRequested,
            self = selfEntry,
            children = children
        )
    }

    private fun selectPreferredPropElement(responseEl: Element): Element? {
        val propstats = findDirectChildElements(responseEl, "propstat")
        if (propstats.isEmpty()) {
            return findDirectChildElement(responseEl, "prop")
        }
        val okPropstat = propstats.firstOrNull { ps ->
            val status = findDirectChildText(ps, "status").orEmpty()
            status.contains(" 200") || status.endsWith("200")
        } ?: propstats.first()
        return findDirectChildElement(okPropstat, "prop")
    }

    private fun extractBasePathSegments(targetServer: ServerConfig): List<String> {
        val baseUrl = runCatching { targetServer.baseUrl.trim().trimEnd('/').toHttpUrl() }.getOrNull()
            ?: return emptyList()
        return baseUrl.pathSegments.filter { it.isNotEmpty() }
    }

    internal fun decodeHrefToRelativePath(
        rawHref: String,
        basePrefixSegments: List<String>
    ): String? {
        val trimmed = rawHref.trim()
        if (trimmed.isEmpty()) return null

        val rawPath = when {
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) -> {
                val schemeIdx = trimmed.indexOf("://")
                val afterScheme = schemeIdx + 3
                val slashIdx = trimmed.indexOf('/', afterScheme)
                val queryIdx = trimmed.indexOf('?', afterScheme)
                if (slashIdx >= 0 && (queryIdx < 0 || slashIdx < queryIdx)) {
                    trimmed.substring(slashIdx).substringBefore('?')
                } else {
                    "/"
                }
            }
            else -> trimmed.substringBefore('?')
        }

        val rawSegments = rawPath.split('/').filter { it.isNotEmpty() }
        val decodedSegments = rawSegments.map(::percentDecode)

        val strippedSegments = if (
            basePrefixSegments.isNotEmpty() &&
            decodedSegments.size >= basePrefixSegments.size &&
            basePrefixSegments.indices.all { index ->
                decodedSegments[index].equals(basePrefixSegments[index], ignoreCase = true)
            }
        ) {
            decodedSegments.drop(basePrefixSegments.size)
        } else {
            decodedSegments
        }

        return if (strippedSegments.isEmpty()) {
            "/"
        } else {
            WebDavPathUtils.normalizePath("/" + strippedSegments.joinToString("/"))
        }
    }

    private fun computeRetryDelayMs(attempt: Int, retryAfterHeader: String?): Long {
        val retryAfterSeconds = retryAfterHeader?.trim()?.toLongOrNull()
        if (retryAfterSeconds != null && retryAfterSeconds >= 0L) {
            return (retryAfterSeconds * 1000L).coerceAtMost(maxRetryDelayMs)
        }
        val shift = attempt.coerceIn(0, 10)
        return (baseRetryDelayMs * (1L shl shift)).coerceAtMost(maxRetryDelayMs)
    }

    private fun hasCredentials(targetServer: ServerConfig): Boolean =
        targetServer.username.isNotBlank() || targetServer.password.isNotBlank()

    private fun getCachedDigest(targetServer: ServerConfig): DigestChallenge? {
        val cached = cachedDigestChallenge ?: return null
        return if (cached.first == digestCacheKey(targetServer)) cached.second else null
    }

    private fun cacheDigest(targetServer: ServerConfig, challenge: DigestChallenge) {
        cachedDigestChallenge = digestCacheKey(targetServer) to challenge
    }

    private fun originCacheKey(url: HttpUrl): String =
        "${url.scheme.lowercase(Locale.ROOT)}://${url.host.lowercase(Locale.ROOT)}:${url.port}"

    private fun isFailFastTransportError(io: IOException): Boolean {
        var cur: Throwable? = io
        var depth = 0
        while (cur != null && depth < 6) {
            if (cur is UnknownHostException ||
                cur is ConnectException ||
                cur is NoRouteToHostException ||
                cur is SSLException
            ) {
                return true
            }
            if (cur is SocketTimeoutException &&
                cur.message?.contains("connect", ignoreCase = true) == true
            ) {
                return true
            }
            cur = cur.cause
            depth++
        }
        return false
    }

    private fun digestCacheKey(targetServer: ServerConfig): String =
        "${targetServer.id}|${targetServer.baseUrl.trim().trimEnd('/')}|${targetServer.username}"

    private fun hashHex(algorithm: String, input: String): String {
        val digest = MessageDigest.getInstance(algorithm).digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun escapeQuotes(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")

    private enum class PropfindBodyMode {
        STANDARD,
        EMPTY,
        ALLPROP
    }

    companion object {
        private const val TAG = "WebDavClient"
        const val DEFAULT_MAX_CONCURRENCY = 3
        const val DEFAULT_MAX_RETRIES = 3
        const val DEFAULT_BASE_RETRY_DELAY_MS = 400L
        const val DEFAULT_MAX_RETRY_DELAY_MS = 10_000L
        private const val CONNECT_TIMEOUT_MS = 10_000L
        private const val FAST_PROBE_READ_TIMEOUT_MS = 12_000L
        private const val READ_TIMEOUT_MS = 25_000L
        private const val WRITE_TIMEOUT_MS = 15_000L
        private const val MAX_TRANSPORT_RETRIES = 1
        private const val MAX_DIGEST_RETRIES = 2
        private const val TRANSPORT_RETRY_DELAY_MS = 250L
        private const val MAX_REDIRECTS = 3
        private const val MAX_PROPFIND_BYTES = 16L * 1024L * 1024L
        private const val MAX_TEXT_BYTES = 2L * 1024L * 1024L
        private val REDIRECT_CODES = setOf(301, 302, 307, 308)
        private val XML_MEDIA_TYPE = "application/xml; charset=utf-8".toMediaType()

        private val ALLPROP_REQUEST_BODY = """
            <?xml version="1.0" encoding="utf-8"?>
            <D:propfind xmlns:D="DAV:">
              <D:allprop/>
            </D:propfind>
        """.trimIndent()

        private val PROPFIND_REQUEST_BODY = """
            <?xml version="1.0" encoding="utf-8"?>
            <D:propfind xmlns:D="DAV:">
              <D:prop>
                <D:displayname/>
                <D:resourcetype/>
                <D:getcontentlength/>
                <D:getcontenttype/>
                <D:getetag/>
                <D:getlastmodified/>
              </D:prop>
            </D:propfind>
        """.trimIndent()

        private val HEX_DIGITS = "0123456789ABCDEF".toCharArray()

        private val DOCUMENT_BUILDER_FACTORY: ThreadLocal<DocumentBuilderFactory> =
            ThreadLocal.withInitial {
                DocumentBuilderFactory.newInstance().apply {
                    isNamespaceAware = true
                    isCoalescing = true
                    isIgnoringComments = true
                    runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
                    runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
                    runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
                    runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
                    runCatching { isXIncludeAware = false }
                    runCatching { isExpandEntityReferences = false }
                }
            }

        private fun isDescendantPath(candidatePath: String, parentDirPath: String): Boolean {
            if (parentDirPath == "/") {
                return candidatePath.length > 1 && candidatePath.startsWith("/")
            }
            return candidatePath.startsWith("$parentDirPath/")
        }

        /**
         * RFC 3986 percent-decoder that decodes `%XX` UTF-8 byte sequences while preserving
         * literal `+` characters (unlike `URLDecoder`, which mangles `+` into spaces).
         */
        fun percentDecode(input: String): String {
            if (!input.contains('%')) return input
            val out = ByteArrayOutputStream(input.length)
            var i = 0
            while (i < input.length) {
                val c = input[i]
                if (c == '%' && i + 2 < input.length) {
                    val hi = Character.digit(input[i + 1], 16)
                    val lo = Character.digit(input[i + 2], 16)
                    if (hi >= 0 && lo >= 0) {
                        out.write((hi shl 4) or lo)
                        i += 3
                        continue
                    }
                }
                if (c.code < 0x80) {
                    out.write(c.code)
                    i++
                } else {
                    val codePoint = Character.codePointAt(input, i)
                    val charCount = Character.charCount(codePoint)
                    out.write(String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8))
                    i += charCount
                }
            }
            return out.toString(Charsets.UTF_8.name())
        }

        internal fun parseDigestChallenge(headerValue: String): DigestChallenge? {
            val trimmed = headerValue.trim()
            if (!trimmed.startsWith("Digest ", ignoreCase = true)) return null
            val paramsPart = trimmed.substring(7)
            val params = LinkedHashMap<String, String>()
            var idx = 0
            while (idx < paramsPart.length) {
                while (idx < paramsPart.length && (paramsPart[idx] == ' ' || paramsPart[idx] == ',')) {
                    idx++
                }
                if (idx >= paramsPart.length) break
                val eq = paramsPart.indexOf('=', idx)
                if (eq <= idx) break
                val key = paramsPart.substring(idx, eq).trim().lowercase(Locale.ROOT)
                idx = eq + 1
                while (idx < paramsPart.length && paramsPart[idx] == ' ') idx++
                val value = if (idx < paramsPart.length && paramsPart[idx] == '"') {
                    idx++
                    val sb = StringBuilder()
                    while (idx < paramsPart.length) {
                        val ch = paramsPart[idx]
                        if (ch == '\\' && idx + 1 < paramsPart.length) {
                            sb.append(paramsPart[idx + 1])
                            idx += 2
                        } else if (ch == '"') {
                            idx++
                            break
                        } else {
                            sb.append(ch)
                            idx++
                        }
                    }
                    sb.toString()
                } else {
                    val comma = paramsPart.indexOf(',', idx).let { if (it < 0) paramsPart.length else it }
                    val token = paramsPart.substring(idx, comma).trim()
                    idx = comma
                    token
                }
                params[key] = value
            }

            val realm = params["realm"] ?: return null
            val nonce = params["nonce"] ?: return null
            return DigestChallenge(
                realm = realm,
                nonce = nonce,
                qop = params["qop"],
                opaque = params["opaque"],
                algorithm = params["algorithm"]?.ifBlank { "MD5" } ?: "MD5",
                stale = params["stale"].equals("true", ignoreCase = true)
            )
        }

        internal fun parseWebDavDateEpochMs(rawDate: String?): Long {
            if (rawDate.isNullOrBlank()) return 0L
            val trimmed = rawDate.trim()
            runCatching {
                return ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME)
                    .toInstant()
                    .toEpochMilli()
            }
            runCatching {
                return Instant.parse(trimmed).toEpochMilli()
            }
            runCatching {
                return ZonedDateTime.parse(trimmed, DateTimeFormatter.ISO_DATE_TIME)
                    .toInstant()
                    .toEpochMilli()
            }
            return 0L
        }

        private fun elementLocalName(el: Element): String {
            val local = el.localName
            if (!local.isNullOrBlank()) return local.lowercase(Locale.ROOT)
            val nodeName = el.nodeName.orEmpty()
            return nodeName.substringAfter(':').lowercase(Locale.ROOT)
        }

        private fun findDirectChildElements(parent: Element, localName: String): List<Element> {
            val target = localName.lowercase(Locale.ROOT)
            val result = mutableListOf<Element>()
            val nodes = parent.childNodes
            for (i in 0 until nodes.length) {
                val node = nodes.item(i)
                if (node.nodeType == Node.ELEMENT_NODE && node is Element) {
                    if (elementLocalName(node) == target) {
                        result += node
                    }
                }
            }
            return result
        }

        private fun findDirectChildElement(parent: Element, localName: String): Element? =
            findDirectChildElements(parent, localName).firstOrNull()

        private fun findDirectChildText(parent: Element, localName: String): String? =
            findDirectChildElement(parent, localName)?.textContent?.trim()?.takeIf { it.isNotEmpty() }

        private fun findDescendantElementsByLocalName(root: Element?, localName: String): List<Element> {
            if (root == null) return emptyList()
            val target = localName.lowercase(Locale.ROOT)
            val result = mutableListOf<Element>()
            fun walk(node: Node) {
                if (node.nodeType == Node.ELEMENT_NODE && node is Element) {
                    if (elementLocalName(node) == target) {
                        result += node
                    }
                }
                val children = node.childNodes
                for (i in 0 until children.length) {
                    walk(children.item(i))
                }
            }
            walk(root)
            return result
        }
    }
}
