package com.spatialmedia.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.spatialmedia.data.webdav.StrmFileParser
import com.spatialmedia.domain.DiagnosticLogger
import com.spatialmedia.domain.ServerConfig
import okhttp3.ConnectionPool
import okhttp3.Credentials
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ProtocolException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * 为 Emby 302 STRM、CloudDrive2 与 WebDAV 播放构建共享连接池的 OkHttpClient 与 Media3 DataSource.Factory：
 * - 复用共享基础 OkHttpClient 连接池（20 空闲连接 / 5 分钟保活）、5 分钟 TTL 内存 DNS 缓存与调度器，
 *   让 8K VR 短拖（±15s）与 Range 请求零 DNS 延迟复用热 Socket；
 * - 通过应用层拦截器统一接管 301/302/303/307/308 重定向、回环地址重写、`dav://`/`davs://` 规范化、
 *   URL 内嵌 `user:pass@` 剥离与按 authority 隔离的 Basic / RFC 2617/7616 Digest 自动鉴权；
 * - 会话级 302 目标直连缓存（TTL 10 分钟，最多 64 条，仅 GET），在 Range 拖动时跳过重复 302 往返，
 *   并在遇到 401/403/404/410/5xx 或 IOException 时自动清缓存并从原始入口透明重试；
 * - 跨域跳转严格剥离敏感鉴权头，同时保留 User-Agent、Range、If-Range 与非敏感自定义头；
 * - 严格脱敏日志输出（绝不记录真实 URL、主机名、路径、账号、密码或 Token）。
 */
object RedirectAndUaOkHttpFactory {

    private const val TAG = "RedirectAndUaHttp"
    private const val CONNECT_TIMEOUT_SEC = 12L
    private const val READ_TIMEOUT_SEC = 30L
    private const val WRITE_TIMEOUT_SEC = 15L
    private const val SHARED_POOL_MAX_IDLE = 20
    private const val SHARED_POOL_KEEP_ALIVE_MIN = 5L
    private const val DNS_CACHE_TTL_MS = 5L * 60L * 1000L
    private const val DNS_CACHE_MAX_ENTRIES = 256
    private const val MAX_REDIRECTS = 10
    private const val REDIRECT_CACHE_TTL_MS = 10L * 60L * 1000L
    private const val REDIRECT_CACHE_MAX_ENTRIES = 64

    val SENSITIVE_HEADERS: Set<String> = setOf(
        "authorization",
        "x-emby-token",
        "x-mediabrowser-token",
        "x-emby-authorization",
        "cookie"
    )

    private val CANONICAL_SENSITIVE_HEADERS: List<String> = listOf(
        "Authorization",
        "X-Emby-Token",
        "X-MediaBrowser-Token",
        "X-Emby-Authorization",
        "Cookie"
    )

    private val REDIRECT_STATUS_CODES: Set<Int> = setOf(301, 302, 303, 307, 308)
    private val CACHE_INVALIDATING_STATUS_CODES: Set<Int> = setOf(401, 403, 404, 410)
    private val DIGEST_PARAM_REGEX = Regex("""([a-zA-Z0-9_-]+)=(?:"((?:[^"\\]|\\.)*)"|([^\s,]*))""")
    private val secureRandom = SecureRandom()

    private fun monotonicNowMs(): Long = System.nanoTime() / 1_000_000L

    internal fun resolveEffectiveUserAgent(
        userAgent: String,
        customHeaders: Map<String, String>
    ): String = userAgent.ifBlank {
        customHeaders.entries
            .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
            ?.value
            ?.takeIf { it.isNotBlank() }
            ?: ServerConfig.DEFAULT_USER_AGENT
    }

    internal data class UrlCredentials(
        val username: String,
        val password: String
    )

    internal data class ExtractedUrlCredentials(
        val cleanUrl: HttpUrl,
        val credentials: UrlCredentials?
    )

    internal data class DigestChallenge(
        val realm: String,
        val nonce: String,
        val qop: String,
        val opaque: String?,
        val algorithm: String,
        val rawAlgorithmParam: String?
    )

    internal data class CachedRedirectTarget(
        val finalUrl: HttpUrl,
        val cachedAtMs: Long
    )

    /**
     * 轻量级线程安全内存 DNS 缓存（默认 5 分钟 TTL）：
     * - 命中有效缓存时 0ms 直接返回已解析 IP 列表，大幅消除高码率 VR 流 HTTP Range 重建连接的 DNS 解析开销；
     * - 缓存未命中或过期时自动回退至 `Dns.SYSTEM`（或注入的委托解析器）。
     */
    internal class CachingDns(
        private val delegate: Dns = Dns.SYSTEM,
        private val ttlMs: Long = DNS_CACHE_TTL_MS,
        private val clockMs: () -> Long = ::monotonicNowMs
    ) : Dns {

        private val cache = ConcurrentHashMap<String, Pair<Long, List<InetAddress>>>()

        override fun lookup(hostname: String): List<InetAddress> {
            val key = hostname.trim().lowercase(Locale.US)
            if (key.isEmpty()) return delegate.lookup(hostname)

            val now = clockMs()
            val cached = cache[key]
            if (cached != null && now - cached.first in 0L until ttlMs && cached.second.isNotEmpty()) {
                return cached.second
            }

            val resolved = delegate.lookup(hostname)
            if (resolved.isNotEmpty()) {
                if (cache.size >= DNS_CACHE_MAX_ENTRIES) {
                    val iterator = cache.entries.iterator()
                    while (iterator.hasNext()) {
                        val entry = iterator.next()
                        if (now - entry.value.first !in 0L until ttlMs) {
                            iterator.remove()
                        }
                    }
                    if (cache.size >= DNS_CACHE_MAX_ENTRIES) {
                        cache.clear()
                    }
                }
                cache[key] = now to resolved
            }
            return resolved
        }

        fun clear() {
            cache.clear()
        }
    }

    internal val sharedCachingDns = CachingDns()

    /**
     * 进程级共享基础客户端：统一承载 ConnectionPool（20 连接 / 5 分钟保活）、CachingDns（5 分钟 TTL）与 Dispatcher，
     * 每次播放仅通过 `newBuilder()` 派生轻量客户端挂载当次播放的拦截器。
     */
    internal val sharedBaseClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(sharedCachingDns)
            .connectionPool(ConnectionPool(SHARED_POOL_MAX_IDLE, SHARED_POOL_KEEP_ALIVE_MIN, TimeUnit.MINUTES))
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(true)
            .connectTimeout(CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SEC, TimeUnit.SECONDS)
            .writeTimeout(WRITE_TIMEOUT_SEC, TimeUnit.SECONDS)
            .build()
    }

    fun createClient(
        originUrl: String,
        userAgent: String,
        customHeaders: Map<String, String> = emptyMap(),
        auxiliaryOriginHeaders: Map<String, Map<String, String>> = emptyMap(),
        logger: DiagnosticLogger? = null,
        onHttpStatus: ((statusCode: Int, isRedirect: Boolean, sameOrigin: Boolean) -> Unit)? = null,
        baseClient: OkHttpClient = sharedBaseClient,
        loopbackRewriteHost: String? = null
    ): OkHttpClient {
        val effectiveUserAgent = resolveEffectiveUserAgent(userAgent, customHeaders)
        val safeLoopbackHost = sanitizeLoopbackRewriteHost(loopbackRewriteHost)
        val parsedOrigin = originUrl
            .takeIf { it.isNotBlank() }
            ?.let { normalizeSchemeAndEncodeUrl(it).toHttpUrlOrNull() }
            ?.let { rewriteLoopbackHost(it, safeLoopbackHost) }
        val extractedOrigin = parsedOrigin?.let { extractAndStripCredentials(it) }
        val initialAuthority = extractedOrigin?.cleanUrl?.toAuthority()
        val initialSeedCredentials = if (extractedOrigin?.credentials != null && initialAuthority != null) {
            mapOf(initialAuthority to extractedOrigin.credentials)
        } else {
            emptyMap()
        }
        val normalizedAuxOrigins = auxiliaryOriginHeaders.entries
            .associate { (k, v) -> k.trim().lowercase(Locale.US) to v }

        return baseClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(true)
            .connectTimeout(CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SEC, TimeUnit.SECONDS)
            .writeTimeout(WRITE_TIMEOUT_SEC, TimeUnit.SECONDS)
            .addInterceptor(
                UrlCredentialAndRedirectInterceptor(
                    initialOriginAuthority = initialAuthority,
                    userAgent = effectiveUserAgent,
                    customHeaders = customHeaders,
                    auxiliaryOriginHeaders = normalizedAuxOrigins,
                    loopbackRewriteHost = safeLoopbackHost,
                    initialSeedCredentials = initialSeedCredentials,
                    logger = logger,
                    onHttpStatus = onHttpStatus
                )
            )
            .build()
    }

    @OptIn(UnstableApi::class)
    fun createDataSourceFactory(
        originUrl: String,
        userAgent: String,
        customHeaders: Map<String, String> = emptyMap(),
        auxiliaryOriginHeaders: Map<String, Map<String, String>> = emptyMap(),
        logger: DiagnosticLogger? = null,
        transferListener: TransferListener? = null,
        onHttpStatus: ((statusCode: Int, isRedirect: Boolean, sameOrigin: Boolean) -> Unit)? = null,
        baseClient: OkHttpClient = sharedBaseClient,
        loopbackRewriteHost: String? = null
    ): DataSource.Factory {
        val effectiveUserAgent = resolveEffectiveUserAgent(userAgent, customHeaders)
        val client = createClient(
            originUrl = originUrl,
            userAgent = userAgent,
            customHeaders = customHeaders,
            auxiliaryOriginHeaders = auxiliaryOriginHeaders,
            logger = logger,
            onHttpStatus = onHttpStatus,
            baseClient = baseClient,
            loopbackRewriteHost = loopbackRewriteHost
        )
        val okFactory = OkHttpDataSource.Factory(client)
            .setUserAgent(effectiveUserAgent)
            .apply {
                if (transferListener != null) {
                    setTransferListener(transferListener)
                }
            }
        return DataSource.Factory {
            BufferedReadDataSource(
                upstream = okFactory.createDataSource(),
                bufferSizeBytes = READ_AHEAD_BUFFER_BYTES
            )
        }
    }

    private const val READ_AHEAD_BUFFER_BYTES = 256 * 1024

    /**
     * 256 KB 顺序预读吞吐缓冲区（包装 `OkHttpDataSource`）：
     * - Matroska/MP4 解封装器在解析高码率 4K/8K 视频帧时会发出大量 1–16 KB 小块 `read()` 调用，
     *   直接穿行 OkHttp/Okio/TLS 会引发高频锁竞争与小包吞吐瓶颈；
     * - 本封装在底层每次以 256 KB 整块从 TCP/TLS 窗口批量拉取，内存零拷贝切片喂给解封装器，
     *   在 `open()` / `close()` 拖动瞬间立即清零，兼顾 50+ MB/s 满速吞吐与毫秒级拖动响应。
     */
    @OptIn(UnstableApi::class)
    internal class BufferedReadDataSource(
        private val upstream: DataSource,
        bufferSizeBytes: Int = READ_AHEAD_BUFFER_BYTES
    ) : DataSource {
        private val effectiveBufferSize: Int = bufferSizeBytes.coerceAtLeast(32 * 1024)
        private var buffer: ByteArray? = null
        private var bufPos: Int = 0
        private var bufLimit: Int = 0
        private var upstreamEof: Boolean = false

        override fun addTransferListener(transferListener: TransferListener) {
            upstream.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            bufPos = 0
            bufLimit = 0
            upstreamEof = false
            val bytesToRead = upstream.open(dataSpec)
            if (buffer == null) {
                buffer = ByteArray(effectiveBufferSize)
            }
            return bytesToRead
        }

        override fun read(target: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            val activeBuffer = buffer ?: ByteArray(effectiveBufferSize).also { buffer = it }
            var available = bufLimit - bufPos
            if (available > 0) {
                val toCopy = minOf(available, length)
                System.arraycopy(activeBuffer, bufPos, target, offset, toCopy)
                bufPos += toCopy
                return toCopy
            }
            if (upstreamEof) return C.RESULT_END_OF_INPUT

            // 若单次请求本身已达到整块缓冲规模，直接读取目标数组减少一次拷贝
            if (length >= activeBuffer.size) {
                val directRead = upstream.read(target, offset, length)
                if (directRead == C.RESULT_END_OF_INPUT) {
                    upstreamEof = true
                }
                return directRead
            }

            // 以大块顺序排空底层 Socket / Okio 缓冲，大幅抬高高码率流吞吐
            val filled = upstream.read(activeBuffer, 0, activeBuffer.size)
            if (filled == C.RESULT_END_OF_INPUT) {
                upstreamEof = true
                return C.RESULT_END_OF_INPUT
            }
            if (filled <= 0) return filled
            bufPos = 0
            bufLimit = filled
            available = filled
            val toCopy = minOf(available, length)
            System.arraycopy(activeBuffer, 0, target, offset, toCopy)
            bufPos = toCopy
            return toCopy
        }

        override fun getUri(): Uri? = upstream.uri

        override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

        override fun close() {
            bufPos = 0
            bufLimit = 0
            upstreamEof = false
            buffer = null
            upstream.close()
        }
    }

    internal fun HttpUrl.toAuthority(): String =
        "${scheme.lowercase(Locale.US)}://${host.lowercase(Locale.US)}:$port"

    private fun HttpUrl.toHostPort(): String =
        "${host.lowercase(Locale.US)}:$port"

    internal fun isSensitiveHeader(name: String): Boolean =
        name.trim().lowercase(Locale.US) in SENSITIVE_HEADERS

    internal fun isLoopbackHost(host: String?): Boolean {
        val normalized = host?.trim()?.lowercase(Locale.US)?.removeSurrounding("[", "]") ?: return false
        if (normalized.isEmpty()) return false
        return normalized == "localhost" ||
            normalized == "127.0.0.1" ||
            normalized == "::1" ||
            normalized == "0:0:0:0:0:0:0:1" ||
            normalized == "0.0.0.0" ||
            normalized.startsWith("127.")
    }

    internal fun sanitizeLoopbackRewriteHost(host: String?): String? {
        val cleaned = host?.trim()?.removeSurrounding("[", "]")?.takeIf { it.isNotEmpty() } ?: return null
        return cleaned.takeUnless { isLoopbackHost(it) }
    }

    internal fun normalizeSchemeAndEncodeUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        val withHttpScheme = when {
            trimmed.startsWith("davs://", ignoreCase = true) -> "https://" + trimmed.substring(7)
            trimmed.startsWith("dav://", ignoreCase = true) -> "http://" + trimmed.substring(6)
            else -> trimmed
        }
        return StrmFileParser.normalizeHttpStreamUrl(withHttpScheme)
    }

    internal fun rewriteLoopbackHost(url: HttpUrl, loopbackRewriteHost: String?): HttpUrl {
        val targetHost = sanitizeLoopbackRewriteHost(loopbackRewriteHost) ?: return url
        if (!isLoopbackHost(url.host)) return url
        return runCatching {
            url.newBuilder().host(targetHost).build()
        }.getOrDefault(url)
    }

    /**
     * 解码 URL 内嵌凭据组件：还原 `%XX` UTF-8 字节序列，严格保留字面 `+` 不转为空格。
     */
    internal fun decodeCredentialComponent(raw: String): String {
        if (raw.isEmpty() || !raw.contains('%')) return raw
        val out = ByteArrayOutputStream(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '%' && i + 2 < raw.length) {
                val hi = hexDigitValue(raw[i + 1])
                val lo = hexDigitValue(raw[i + 2])
                if (hi >= 0 && lo >= 0) {
                    out.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            val codePoint = raw.codePointAt(i)
            val charCount = Character.charCount(codePoint)
            val bytes = String(Character.toChars(codePoint)).toByteArray(StandardCharsets.UTF_8)
            out.write(bytes)
            i += charCount
        }
        return out.toString(StandardCharsets.UTF_8.name())
    }

    internal fun extractAndStripCredentials(url: HttpUrl): ExtractedUrlCredentials {
        if (url.encodedUsername.isEmpty() && url.encodedPassword.isEmpty()) {
            return ExtractedUrlCredentials(cleanUrl = url, credentials = null)
        }
        val user = decodeCredentialComponent(url.encodedUsername)
        val pass = decodeCredentialComponent(url.encodedPassword)
        val cleanUrl = url.newBuilder()
            .username("")
            .password("")
            .build()
        return ExtractedUrlCredentials(
            cleanUrl = cleanUrl,
            credentials = UrlCredentials(username = user, password = pass)
        )
    }

    internal fun normalizePlayableUrl(rawUrl: String, loopbackRewriteHost: String? = null): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return trimmed
        val normalized = normalizeSchemeAndEncodeUrl(trimmed)
        val parsed = normalized.toHttpUrlOrNull() ?: return normalized
        return rewriteLoopbackHost(parsed, loopbackRewriteHost).toString()
    }

    internal fun resolveRedirectLocation(
        currentUrl: HttpUrl,
        rawLocation: String,
        loopbackRewriteHost: String?
    ): HttpUrl? {
        val normalizedLocation = normalizeSchemeAndEncodeUrl(rawLocation)
        if (normalizedLocation.isEmpty()) return null
        val resolved = currentUrl.resolve(normalizedLocation) ?: return null
        return rewriteLoopbackHost(resolved, loopbackRewriteHost)
    }

    internal fun parseDigestChallenge(wwwAuthenticate: String): DigestChallenge? {
        val trimmed = wwwAuthenticate.trim()
        if (!trimmed.startsWith("Digest ", ignoreCase = true)) return null
        val paramPart = trimmed.substring(7)
        val params = LinkedHashMap<String, String>()
        for (match in DIGEST_PARAM_REGEX.findAll(paramPart)) {
            val key = match.groupValues[1].lowercase(Locale.US)
            val quoted = match.groups[2]?.value
            val unquoted = match.groups[3]?.value
            val value = if (quoted != null) {
                quoted.replace("\\\"", "\"").replace("\\\\", "\\")
            } else {
                unquoted.orEmpty()
            }
            params[key] = value
        }
        val nonce = params["nonce"]?.takeIf { it.isNotEmpty() } ?: return null
        val realm = params["realm"].orEmpty()
        val opaque = params["opaque"]?.takeIf { it.isNotEmpty() }
        val rawAlg = params["algorithm"]?.takeIf { it.isNotBlank() }
        val algUpper = (rawAlg ?: "MD5").uppercase(Locale.US)
        val qopCandidates = params["qop"]
            .orEmpty()
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val selectedQop = when {
            qopCandidates.any { it.equals("auth", ignoreCase = true) } -> "auth"
            else -> qopCandidates.firstOrNull().orEmpty()
        }
        return DigestChallenge(
            realm = realm,
            nonce = nonce,
            qop = selectedQop,
            opaque = opaque,
            algorithm = algUpper,
            rawAlgorithmParam = rawAlg
        )
    }

    internal fun buildDigestAuthorizationHeader(
        method: String,
        requestUri: String,
        creds: UrlCredentials,
        challenge: DigestChallenge,
        ncCounter: AtomicInteger
    ): String {
        val algUpper = challenge.algorithm.uppercase(Locale.US)
        val hashAlgo = when {
            algUpper.startsWith("SHA-256") || algUpper.startsWith("SHA256") -> "SHA-256"
            else -> "MD5"
        }

        fun hashHex(input: String): String {
            val digest = MessageDigest.getInstance(hashAlgo)
                .digest(input.toByteArray(StandardCharsets.UTF_8))
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                val v = b.toInt() and 0xFF
                sb.append(LOWER_HEX[v ushr 4])
                sb.append(LOWER_HEX[v and 0x0F])
            }
            return sb.toString()
        }

        val cnonceBytes = ByteArray(8)
        secureRandom.nextBytes(cnonceBytes)
        val cnonce = buildString(16) {
            for (b in cnonceBytes) {
                val v = b.toInt() and 0xFF
                append(LOWER_HEX[v ushr 4])
                append(LOWER_HEX[v and 0x0F])
            }
        }

        val nextNc = ncCounter.incrementAndGet() and 0x7FFFFFFF
        val ncHex = String.format(Locale.US, "%08x", if (nextNc == 0) 1 else nextNc)

        var ha1 = hashHex("${creds.username}:${challenge.realm}:${creds.password}")
        if (algUpper.endsWith("-SESS")) {
            ha1 = hashHex("$ha1:${challenge.nonce}:$cnonce")
        }
        val ha2 = hashHex("$method:$requestUri")

        val responseHash = if (challenge.qop.isNotEmpty()) {
            hashHex("$ha1:${challenge.nonce}:$ncHex:$cnonce:${challenge.qop}:$ha2")
        } else {
            hashHex("$ha1:${challenge.nonce}:$ha2")
        }

        fun escapeQuoted(s: String): String = s.replace("\\", "\\\\").replace("\"", "\\\"")

        val parts = mutableListOf(
            "username=\"${escapeQuoted(creds.username)}\"",
            "realm=\"${escapeQuoted(challenge.realm)}\"",
            "nonce=\"${escapeQuoted(challenge.nonce)}\"",
            "uri=\"${escapeQuoted(requestUri)}\"",
            "response=\"$responseHash\""
        )
        if (!challenge.opaque.isNullOrEmpty()) {
            parts += "opaque=\"${escapeQuoted(challenge.opaque)}\""
        }
        if (!challenge.rawAlgorithmParam.isNullOrEmpty()) {
            parts += "algorithm=${challenge.rawAlgorithmParam}"
        }
        if (challenge.qop.isNotEmpty()) {
            parts += "qop=${challenge.qop}"
            parts += "nc=$ncHex"
            parts += "cnonce=\"$cnonce\""
        }
        return "Digest ${parts.joinToString(", ")}"
    }

    internal fun extractBasicCredentials(authorizationHeader: String?): UrlCredentials? {
        val header = authorizationHeader?.trim() ?: return null
        if (!header.startsWith("Basic ", ignoreCase = true)) return null
        val encoded = header.substring(6).trim()
        if (encoded.isEmpty()) return null
        return runCatching {
            val decoded = String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8)
            val colonIdx = decoded.indexOf(':')
            if (colonIdx < 0) return null
            UrlCredentials(
                username = decoded.substring(0, colonIdx),
                password = decoded.substring(colonIdx + 1)
            )
        }.getOrNull()
    }

    private fun HttpUrl.requestUri(): String {
        val query = encodedQuery
        return if (query != null) "$encodedPath?$query" else encodedPath
    }

    private fun hexDigitValue(ch: Char): Int = when (ch) {
        in '0'..'9' -> ch - '0'
        in 'a'..'f' -> ch - 'a' + 10
        in 'A'..'F' -> ch - 'A' + 10
        else -> -1
    }

    private val LOWER_HEX = charArrayOf(
        '0', '1', '2', '3', '4', '5', '6', '7',
        '8', '9', 'a', 'b', 'c', 'd', 'e', 'f'
    )

    /**
     * 应用层拦截器：统一处理回环重写、URL 内嵌凭据剥离、作用域隔离鉴权、401 Digest 挑战重试、
     * 301/302/303/307/308 多跳重定向与会话级 302 直连目标缓存。
     * 所有日志均严格脱敏，绝不输出真实 URL、主机名、路径、账号、密码或 Token。
     */
    internal class UrlCredentialAndRedirectInterceptor(
        initialOriginAuthority: String?,
        private val userAgent: String,
        private val customHeaders: Map<String, String>,
        private val auxiliaryOriginHeaders: Map<String, Map<String, String>> = emptyMap(),
        private val loopbackRewriteHost: String? = null,
        initialSeedCredentials: Map<String, UrlCredentials> = emptyMap(),
        private val logger: DiagnosticLogger?,
        private val onHttpStatus: ((statusCode: Int, isRedirect: Boolean, sameOrigin: Boolean) -> Unit)? = null
    ) : Interceptor {

        private val originAuthorityRef = AtomicReference<String?>(initialOriginAuthority)
        private val credentialsByAuthority = ConcurrentHashMap<String, UrlCredentials>().apply {
            putAll(initialSeedCredentials)
        }
        private val digestByAuthority = ConcurrentHashMap<String, DigestChallenge>()
        private val digestNcCounter = AtomicInteger(0)
        private val resolvedRedirects = ConcurrentHashMap<String, CachedRedirectTarget>()

        override fun intercept(chain: Interceptor.Chain): Response {
            val incoming = chain.request()
            val rewrittenInitial = rewriteLoopbackHost(incoming.url, loopbackRewriteHost)
            val extractedInitial = extractAndStripCredentials(rewrittenInitial)
            val initialCleanUrl = extractedInitial.cleanUrl
            val initialAuthority = initialCleanUrl.toAuthority()

            if (extractedInitial.credentials != null) {
                storeCredentials(initialAuthority, extractedInitial.credentials)
            }

            originAuthorityRef.compareAndSet(null, initialAuthority)
            val originAuthority = originAuthorityRef.get()
            val isGet = incoming.method.equals("GET", ignoreCase = true)
            val cacheKey = initialCleanUrl.toString()

            if (isGet) {
                val cached = resolvedRedirects[cacheKey]
                if (cached != null) {
                    val now = monotonicNowMs()
                    if (now - cached.cachedAtMs !in 0L..REDIRECT_CACHE_TTL_MS) {
                        resolvedRedirects.remove(cacheKey, cached)
                    } else {
                        val cachedResponse = tryExecuteCachedTarget(
                            chain = chain,
                            incoming = incoming,
                            cached = cached,
                            cacheKey = cacheKey,
                            initialCleanUrl = initialCleanUrl,
                            originAuthority = originAuthority
                        )
                        if (cachedResponse != null) {
                            return cachedResponse
                        }
                    }
                }
            }

            return executeLoop(
                chain = chain,
                incoming = incoming,
                startUrl = initialCleanUrl,
                initialCleanUrl = initialCleanUrl,
                originAuthority = originAuthority,
                allowCacheStore = isGet,
                isCachedAttempt = false
            )
        }

        private fun tryExecuteCachedTarget(
            chain: Interceptor.Chain,
            incoming: Request,
            cached: CachedRedirectTarget,
            cacheKey: String,
            initialCleanUrl: HttpUrl,
            originAuthority: String?
        ): Response? {
            return try {
                val response = executeLoop(
                    chain = chain,
                    incoming = incoming,
                    startUrl = cached.finalUrl,
                    initialCleanUrl = initialCleanUrl,
                    originAuthority = originAuthority,
                    allowCacheStore = true,
                    isCachedAttempt = true
                )
                if (response.code in CACHE_INVALIDATING_STATUS_CODES || response.code >= 500) {
                    val code = response.code
                    response.close()
                    resolvedRedirects.remove(cacheKey, cached)
                    logger?.log(
                        TAG,
                        "Cached redirect target returned HTTP $code; evicted cache and retrying from entry"
                    )
                    null
                } else {
                    response
                }
            } catch (io: IOException) {
                if (chain.call().isCanceled()) {
                    throw io
                }
                resolvedRedirects.remove(cacheKey, cached)
                logger?.log(
                    TAG,
                    "Cached redirect target failed with I/O error; evicted cache and retrying from entry"
                )
                null
            }
        }

        private fun executeLoop(
            chain: Interceptor.Chain,
            incoming: Request,
            startUrl: HttpUrl,
            initialCleanUrl: HttpUrl,
            originAuthority: String?,
            allowCacheStore: Boolean,
            isCachedAttempt: Boolean
        ): Response {
            var currentUrl = startUrl
            var currentMethod = incoming.method
            var currentBody: RequestBody? = incoming.body
            var redirectCount = 0
            var digestRetriedForCurrentHop = false

            while (true) {
                val rewritten = rewriteLoopbackHost(currentUrl, loopbackRewriteHost)
                val extracted = extractAndStripCredentials(rewritten)
                currentUrl = extracted.cleanUrl
                val targetAuthority = currentUrl.toAuthority()

                if (extracted.credentials != null) {
                    storeCredentials(targetAuthority, extracted.credentials)
                }

                val isSameOrigin = originAuthority == null || targetAuthority == originAuthority
                val wireRequest = buildWireRequest(
                    incoming = incoming,
                    targetUrl = currentUrl,
                    method = currentMethod,
                    body = currentBody,
                    targetAuthority = targetAuthority,
                    isSameOrigin = isSameOrigin
                )

                val response = chain.proceed(wireRequest)

                // 401 Digest 挑战：自动解析 RFC 2617/7616 Digest、按 authority 缓存并立即重试一次
                if (response.code == 401 && !digestRetriedForCurrentHop) {
                    val digestHeader = response.headers("WWW-Authenticate")
                        .firstOrNull { it.trimStart().startsWith("Digest ", ignoreCase = true) }
                    val creds = credentialsByAuthority[targetAuthority]
                        ?: extractBasicCredentials(wireRequest.header("Authorization"))?.also {
                            storeCredentials(targetAuthority, it)
                        }
                    val challenge = digestHeader?.let { parseDigestChallenge(it) }
                    if (challenge != null && creds != null) {
                        digestByAuthority[targetAuthority] = challenge
                        digestRetriedForCurrentHop = true
                        response.close()
                        logger?.log(
                            TAG,
                            "HTTP 401 Digest challenge received (sameOrigin=$isSameOrigin); retrying with Digest auth"
                        )
                        continue
                    }
                }

                // 301/302/303/307/308 重定向：手动跟随、重写回环/协议并按源隔离鉴权头
                if (response.code in REDIRECT_STATUS_CODES) {
                    val rawLocation = response.header("Location")?.trim()
                    if (!isCachedAttempt) {
                        runCatching {
                            onHttpStatus?.invoke(response.code, true, isSameOrigin)
                        }
                    }
                    logger?.log(
                        TAG,
                        "HTTP ${response.code} redirect (sameOrigin=$isSameOrigin, hasLocation=${!rawLocation.isNullOrEmpty()})"
                    )
                    if (rawLocation.isNullOrEmpty()) {
                        return response
                    }
                    if (redirectCount >= MAX_REDIRECTS) {
                        response.close()
                        throw ProtocolException("Too many redirects (>$MAX_REDIRECTS)")
                    }
                    val nextUrl = resolveRedirectLocation(currentUrl, rawLocation, loopbackRewriteHost)
                        ?: return response

                    val statusCode = response.code
                    response.close()
                    if (statusCode == 303 && !currentMethod.equals("HEAD", ignoreCase = true)) {
                        currentMethod = "GET"
                        currentBody = null
                    } else if ((statusCode == 301 || statusCode == 302) &&
                        currentMethod.equals("POST", ignoreCase = true)
                    ) {
                        currentMethod = "GET"
                        currentBody = null
                    }
                    currentUrl = nextUrl
                    redirectCount += 1
                    digestRetriedForCurrentHop = false
                    continue
                }

                // 若当前是缓存直连探测且命中需失效重走入口的状态码，交由上层立刻回退原始入口，不误报状态回调
                if (isCachedAttempt && (response.code in CACHE_INVALIDATING_STATUS_CODES || response.code >= 500)) {
                    return response
                }

                runCatching {
                    onHttpStatus?.invoke(response.code, response.isRedirect, isSameOrigin)
                }

                when {
                    response.code >= 400 -> {
                        logger?.log(
                            TAG,
                            "HTTP ${response.code} error (sameOrigin=$isSameOrigin)"
                        )
                    }
                    else -> {
                        val contentLength = response.body?.contentLength() ?: -1L
                        logger?.log(
                            TAG,
                            "HTTP ${response.code} ok (sameOrigin=$isSameOrigin, contentLength=$contentLength)"
                        )
                    }
                }

                // GET 请求经至少一次重定向并成功返回 200/206 时，缓存最终落地 URL 供后续 Range 拖动直连
                if (allowCacheStore &&
                    currentMethod.equals("GET", ignoreCase = true) &&
                    (response.code == 200 || response.code == 206) &&
                    (redirectCount > 0 || (isCachedAttempt && currentUrl != startUrl))
                ) {
                    putResolvedRedirect(
                        key = initialCleanUrl.toString(),
                        target = currentUrl,
                        nowMs = monotonicNowMs()
                    )
                }

                return response
            }
        }

        private fun buildWireRequest(
            incoming: Request,
            targetUrl: HttpUrl,
            method: String,
            body: RequestBody?,
            targetAuthority: String,
            isSameOrigin: Boolean
        ): Request {
            val builder = incoming.newBuilder()
                .url(targetUrl)
                .method(method, body)

            if (body == null && incoming.body != null) {
                builder.removeHeader("Transfer-Encoding")
                builder.removeHeader("Content-Length")
                builder.removeHeader("Content-Type")
            }

            // 每跳强制维持一致的服务器自定义 User-Agent
            if (userAgent.isNotBlank()) {
                builder.header("User-Agent", userAgent)
            }

            // 未显式指定 Accept-Encoding 时固定使用 identity，避免透明 gzip 破坏 Content-Range 与拖动定位
            if (incoming.header("Accept-Encoding") == null) {
                builder.header("Accept-Encoding", "identity")
            }

            val credsForTarget = credentialsByAuthority[targetAuthority]
            val auxHeadersForTarget = auxiliaryOriginHeaders[targetAuthority]
                ?: auxiliaryOriginHeaders[targetUrl.toHostPort()]

            // 跨域跳先彻底剥离所有入站敏感鉴权头，再按目标 authority 精确注入可信头
            if (!isSameOrigin) {
                val strippedNames = mutableListOf<String>()
                for (headerName in CANONICAL_SENSITIVE_HEADERS) {
                    if (incoming.header(headerName) != null) {
                        strippedNames.add(headerName)
                    }
                    builder.removeHeader(headerName)
                }
                for (existingName in incoming.headers.names()) {
                    if (isSensitiveHeader(existingName)) {
                        builder.removeHeader(existingName)
                    }
                }
                if (strippedNames.isNotEmpty()) {
                    logger?.log(
                        TAG,
                        "Cross-origin hop: stripped sensitive headers=${strippedNames.joinToString(",")}"
                    )
                }
            }

            // 注入自定义头（跨域跳仅允许非敏感自定义头，如 Referer）
            for ((rawKey, value) in customHeaders) {
                val key = rawKey.trim()
                if (key.isEmpty() || key.equals("User-Agent", ignoreCase = true)) continue
                if (!isSameOrigin && isSensitiveHeader(key)) continue
                if (incoming.header(key) == null) {
                    builder.header(key, value)
                }
            }

            // 若目标 authority 命中受信任辅助源（例如 Emby 字幕/回退流、WebDAV 字幕源或剥离凭据后的 CD2 源），注入专属头
            if (!auxHeadersForTarget.isNullOrEmpty()) {
                for ((rawKey, value) in auxHeadersForTarget) {
                    val key = rawKey.trim()
                    if (key.isEmpty() || key.equals("User-Agent", ignoreCase = true)) continue
                    builder.header(key, value)
                }
            }

            // 若当前 authority 持有内嵌 URL 凭据（或已升级为 Digest 会话），严格仅向该 authority 发送 Basic / Digest
            if (credsForTarget != null) {
                val cachedDigest = digestByAuthority[targetAuthority]
                val authValue = if (cachedDigest != null) {
                    buildDigestAuthorizationHeader(
                        method = method,
                        requestUri = targetUrl.requestUri(),
                        creds = credsForTarget,
                        challenge = cachedDigest,
                        ncCounter = digestNcCounter
                    )
                } else {
                    Credentials.basic(credsForTarget.username, credsForTarget.password, StandardCharsets.UTF_8)
                }
                builder.header("Authorization", authValue)
            }

            return builder.build()
        }

        private fun storeCredentials(authority: String, creds: UrlCredentials) {
            val previous = credentialsByAuthority.put(authority, creds)
            if (previous != null && previous != creds) {
                digestByAuthority.remove(authority)
            }
        }

        private fun putResolvedRedirect(key: String, target: HttpUrl, nowMs: Long) {
            resolvedRedirects[key] = CachedRedirectTarget(finalUrl = target, cachedAtMs = nowMs)
            if (resolvedRedirects.size <= REDIRECT_CACHE_MAX_ENTRIES) return

            val iterator = resolvedRedirects.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (nowMs - entry.value.cachedAtMs !in 0L..REDIRECT_CACHE_TTL_MS) {
                    iterator.remove()
                }
            }
            while (resolvedRedirects.size > REDIRECT_CACHE_MAX_ENTRIES) {
                val oldestKey = resolvedRedirects.entries
                    .maxByOrNull { nowMs - it.value.cachedAtMs }
                    ?.key ?: break
                resolvedRedirects.remove(oldestKey)
            }
        }
    }
}
