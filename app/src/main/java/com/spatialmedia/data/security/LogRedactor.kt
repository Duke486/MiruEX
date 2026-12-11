package com.spatialmedia.data.security

import com.spatialmedia.BuildConfig
import com.spatialmedia.domain.DiagnosticLogger
import java.security.MessageDigest
import java.time.Instant

/**
 * Thread-safe diagnostic logger with a bounded ring buffer that redacts
 * hostnames, IP addresses, authentication tokens, sensitive query parameters,
 * headers, JSON secret fields, API keys, and media file paths/titles before storing or exporting logs.
 */
class RedactingDiagnosticLogger(
    private val maxEntries: Int = 500
) : DiagnosticLogger {

    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
    }

    private val entriesLock = Any()
    private val aliasLock = Any()
    private val entries = ArrayDeque<String>(maxEntries)
    private val hostAliases: MutableMap<String, String> = createBoundedHostAliasMap()
    private val hostAliasCounter = IntArray(1)

    override fun log(tag: String, message: String, throwable: Throwable?) {
        val timestamp = Instant.now().toString()
        val redactedMessage = redactWithHostResolver(message, ::resolveHostAlias)
        val throwablePart = if (throwable != null) {
            val errMsg = throwable.message?.let { redactWithHostResolver(it, ::resolveHostAlias) } ?: "no message"
            " | ${throwable::class.java.simpleName}: $errMsg"
        } else {
            ""
        }
        val line = "$timestamp [$tag] $redactedMessage$throwablePart"
        synchronized(entriesLock) {
            if (entries.size >= maxEntries) {
                entries.removeFirst()
            }
            entries.addLast(line)
        }
        if (BuildConfig.DEBUG) {
            runCatching { android.util.Log.i("SpatialDiag", "[$tag] $redactedMessage$throwablePart") }
        }
    }

    fun redact(input: String): String =
        redactWithHostResolver(input, ::resolveHostAlias)

    fun entryCount(): Int = synchronized(entriesLock) { entries.size }

    internal fun hostAliasCount(): Int = synchronized(aliasLock) { hostAliases.size }

    override fun exportRedactedReport(): String = synchronized(entriesLock) {
        if (entries.isEmpty()) {
            return@synchronized "# MiruEX Redacted Diagnostic Report\n(no entries)"
        }
        buildString {
            appendLine("# MiruEX Redacted Diagnostic Report")
            appendLine("# Entries: ${entries.size}")
            entries.forEach { appendLine(it) }
        }.trimEnd()
    }

    override fun clear() {
        synchronized(entriesLock) {
            entries.clear()
        }
        synchronized(aliasLock) {
            hostAliases.clear()
            hostAliasCounter[0] = 0
        }
    }

    private fun resolveHostAlias(rawHost: String): String {
        val normalized = rawHost.trim().lowercase()
        return synchronized(aliasLock) {
            hostAliases.getOrPut(normalized) {
                val index = hostAliasCounter[0]++
                "[HOST_${indexToAlphaLabel(index)}]"
            }
        }
    }

    companion object {
        internal const val MAX_HOST_ALIASES = 256

        private fun createBoundedHostAliasMap(): MutableMap<String, String> =
            object : LinkedHashMap<String, String>(64, 0.75f, false) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean {
                    return size > MAX_HOST_ALIASES
                }
            }

        private val X_EMBY_AUTH_TOKEN_REGEX = Regex(
            pattern = """(?i)(\bToken\s*=\s*")([^"]*)(")"""
        )

        private val X_EMBY_AUTH_UNQUOTED_TOKEN_REGEX = Regex(
            pattern = """(?i)(\bToken\s*=\s*)(?!\[REDACTED]|")([^,\s;&\r\n"']+)"""
        )

        private val JSON_SECRET_FIELD_REGEX = Regex(
            pattern = """(?i)("(?:password|accessToken|apiKey|aiApiKey|tmdbApiKey|volcAsrAccessToken|token)"\s*:\s*")((?:\\.|[^"\\])+)(")"""
        )

        private val SENSITIVE_HEADER_REGEX = Regex(
            pattern = """(?im)(?<![A-Za-z0-9-])(Authorization|Proxy-Authorization|X-Emby-Token|X-MediaBrowser-Token|X-Api-Access-Key|X-Api-App-Key|X-Api-Key|X-Auth-Token|Api-Key|Cookie|Set-Cookie)\s*:\s*[^\r\n]+"""
        )

        private val BEARER_TOKEN_REGEX = Regex(
            pattern = """(?i)\b(Bearer)\s+(?!\[REDACTED])([A-Za-z0-9._~+/=-]{4,})"""
        )

        private val BASIC_TOKEN_REGEX = Regex(
            pattern = """\b([Bb]asic|BASIC)\s+(?!\[REDACTED])(?=[A-Za-z0-9+/=]*[A-Z0-9+/=])([A-Za-z0-9+/]{4,}={0,2})(?![A-Za-z0-9._~+/=-])"""
        )

        private val SK_API_KEY_REGEX = Regex(
            pattern = """\bsk-[A-Za-z0-9_-]{12,}\b"""
        )

        private val SENSITIVE_QUERY_PARAM_REGEX = Regex(
            pattern = """(?i)([?&;\s]|^)(api_key|apikey|token|access_token|refresh_token|password|passwd|pwd|auth|key|x-emby-token|client_secret|sign|signature|secret|searchterm|query|q)=([^&\s\r\n"']+)"""
        )

        private val QUOTED_PATH_REGEX = Regex(
            pattern = """(?i)\b(path|library)=(["'])([^"'\r\n]+)\2"""
        )

        private val UNQUOTED_PATH_REGEX = Regex(
            pattern = """(?i)\b(path|library)=(?!\[ITEM_)([^\s,;&\r\n]+)"""
        )

        private val QUOTED_MEDIA_FILE_REGEX = Regex(
            pattern = """(?i)(["'])([^"'\r\n]+?\.(?:mkv|mp4|strm|avi|mov|m4v|ts|m2ts|webm|iso))\1"""
        )

        private val URL_HOST_REGEX = Regex(
            pattern = """(?i)\b(https?|rtsp|wss?|ftp)://(?:([^/@\s]+)@)?(\[[0-9a-fA-F:]+\]|[^/:?\s#]+)(:\d+)?"""
        )

        private val BARE_IPV4_REGEX = Regex(
            pattern = """(?<![.\d])(?:(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)\.){3}(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)(?![.\d])"""
        )

        private val BARE_DOMAIN_REGEX = Regex(
            pattern = """(?i)\b(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+(?:com|net|org|io|tv|me|cn|uk|de|fr|jp|kr|ru|au|ca|app|dev|xyz|top|cc|co|info|biz|example|local|lan|internal|home|cloud|site|online|vip|pro|live|stream|media|emby|plex|edu|gov|gg|ai|sh|to|im|in|us|eu)\b"""
        )

        /**
         * Stateless redaction helper with deterministic per-call host aliasing.
         */
        fun redact(input: String): String =
            redactInternal(input, createBoundedHostAliasMap(), IntArray(1))

        internal fun redactInternal(
            input: String,
            hostAliases: MutableMap<String, String>,
            nextAliasIndex: IntArray = intArrayOf(hostAliases.size)
        ): String = redactWithHostResolver(input) { rawHost ->
            aliasForHost(rawHost, hostAliases, nextAliasIndex)
        }

        private fun redactWithHostResolver(
            input: String,
            resolveHost: (String) -> String
        ): String {
            if (input.isEmpty()) return input

            // 单次 O(N) 扫描收集必要字面特征，避免普通状态日志触发 14 组全量正则引擎；
            // 所有替换产物 ([REDACTED] / [ITEM_*] / [HOST_*]) 均不含以下特征字符，确保零漏网。
            var hasEquals = false
            var hasColon = false
            var hasDoubleQuote = false
            var hasSingleQuote = false
            var hasDot = false
            for (i in 0 until input.length) {
                when (input[i]) {
                    '=' -> hasEquals = true
                    ':' -> hasColon = true
                    '"' -> hasDoubleQuote = true
                    '\'' -> hasSingleQuote = true
                    '.' -> hasDot = true
                }
            }

            var result = input

            // 1. Scrub Token="..." and unquoted Token=... inside X-Emby-Authorization headers first
            if (hasEquals) {
                if (hasDoubleQuote) {
                    result = X_EMBY_AUTH_TOKEN_REGEX.replace(result) { match ->
                        "${match.groupValues[1]}[REDACTED]${match.groupValues[3]}"
                    }
                }
                result = X_EMBY_AUTH_UNQUOTED_TOKEN_REGEX.replace(result) { match ->
                    "${match.groupValues[1]}[REDACTED]"
                }
            }

            // 2. Scrub sensitive HTTP headers while preserving the header name
            if (hasColon) {
                result = SENSITIVE_HEADER_REGEX.replace(result) { match ->
                    "${match.groupValues[1]}: [REDACTED]"
                }
            }

            // 3. Scrub JSON secret fields, bare Bearer/Basic tokens, and sk-... API keys
            if (hasColon && hasDoubleQuote) {
                result = JSON_SECRET_FIELD_REGEX.replace(result) { match ->
                    "${match.groupValues[1]}[REDACTED]${match.groupValues[3]}"
                }
            }
            if (result.contains("bearer", ignoreCase = true)) {
                result = BEARER_TOKEN_REGEX.replace(result) { match ->
                    "${match.groupValues[1]} [REDACTED]"
                }
            }
            if (result.contains("basic", ignoreCase = true)) {
                result = BASIC_TOKEN_REGEX.replace(result) { match ->
                    "${match.groupValues[1]} [REDACTED]"
                }
            }
            if (result.contains("sk-")) {
                result = SK_API_KEY_REGEX.replace(result) { "[REDACTED]" }
            }

            // 4. Mask explicit path=... / library=... values and quoted media filenames
            if (hasEquals) {
                if (hasDoubleQuote || hasSingleQuote) {
                    result = QUOTED_PATH_REGEX.replace(result) { match ->
                        "${match.groupValues[1]}=${hashItemToken(match.groupValues[3])}"
                    }
                }
                result = UNQUOTED_PATH_REGEX.replace(result) { match ->
                    "${match.groupValues[1]}=${hashItemToken(match.groupValues[2])}"
                }
            }
            if (hasDot && (hasDoubleQuote || hasSingleQuote)) {
                result = QUOTED_MEDIA_FILE_REGEX.replace(result) { match ->
                    hashItemToken(match.groupValues[2])
                }
            }

            // 5. Scrub sensitive query parameters
            if (hasEquals) {
                result = SENSITIVE_QUERY_PARAM_REGEX.replace(result) { match ->
                    "${match.groupValues[1]}${match.groupValues[2]}=[REDACTED]"
                }
            }

            // 6. Replace hostnames / IPs inside URLs (and scrub any userinfo@)
            if (hasColon && result.contains("://")) {
                result = URL_HOST_REGEX.replace(result) { match ->
                    val scheme = match.groupValues[1]
                    val userInfo = match.groupValues[2]
                    val host = match.groupValues[3]
                    val port = match.groupValues[4]
                    val alias = resolveHost(host)
                    val userPart = if (userInfo.isNotEmpty()) "[REDACTED]@" else ""
                    "$scheme://$userPart$alias$port"
                }
            }

            // 7. Replace standalone IPv4 addresses
            // 8. Replace standalone hostnames (e.g. cdn.example.com)
            if (hasDot) {
                result = BARE_IPV4_REGEX.replace(result) { match ->
                    resolveHost(match.value)
                }
                result = BARE_DOMAIN_REGEX.replace(result) { match ->
                    resolveHost(match.value)
                }
            }

            return result
        }

        private fun aliasForHost(
            rawHost: String,
            hostAliases: MutableMap<String, String>,
            nextAliasIndex: IntArray
        ): String {
            val normalized = rawHost.trim().lowercase()
            return hostAliases.getOrPut(normalized) {
                val index = nextAliasIndex[0]++
                "[HOST_${indexToAlphaLabel(index)}]"
            }
        }

        private fun indexToAlphaLabel(index: Int): String {
            var n = index
            val sb = StringBuilder()
            do {
                sb.append(('A'.code + (n % 26)).toChar())
                n = (n / 26) - 1
            } while (n >= 0)
            return sb.reverse().toString()
        }

        internal fun hashItemToken(value: String): String {
            val digest = SHA256_DIGEST.get()!!.apply { reset() }
                .digest(value.toByteArray(Charsets.UTF_8))
            val chars = CharArray(8)
            for (i in 0 until 4) {
                val b = digest[i].toInt() and 0xFF
                chars[i * 2] = HEX_CHARS[b ushr 4]
                chars[i * 2 + 1] = HEX_CHARS[b and 0x0F]
            }
            return "[ITEM_${String(chars)}]"
        }

        private val SHA256_DIGEST: ThreadLocal<MessageDigest> =
            ThreadLocal.withInitial { MessageDigest.getInstance("SHA-256") }

        private val HEX_CHARS = charArrayOf(
            '0', '1', '2', '3', '4', '5', '6', '7',
            '8', '9', 'a', 'b', 'c', 'd', 'e', 'f'
        )
    }
}
