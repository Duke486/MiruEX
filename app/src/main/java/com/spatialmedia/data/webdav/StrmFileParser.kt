package com.spatialmedia.data.webdav

import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * `.strm` 文件解析结果：
 * - [primaryUrl] 为首个有效流媒体地址（通常是 AList / OpenList / CloudDrive2 / 网盘 302 入口或直链）；
 * - [fallbackUrls] 为多行 `.strm` 中其余备用地址；
 * - [inlineHeaders] 为 Kodi / Infuse 风格 `url|User-Agent=...&Referer=...` 管道尾缀声明的请求头；
 * - [userAgentOverride] 为管道头中显式指定的 `User-Agent`（若存在则优先覆盖服务器默认 UA）。
 */
data class ParsedStrmTarget(
    val primaryUrl: String,
    val fallbackUrls: List<String> = emptyList(),
    val inlineHeaders: Map<String, String> = emptyMap(),
    val userAgentOverride: String? = null,
    val fallbackHeadersByUrl: Map<String, Map<String, String>> = emptyMap(),
    val fallbackUserAgentByUrl: Map<String, String> = emptyMap()
)

/**
 * 工业级 `.strm` 文本解析器（零 Android 原生依赖，纯 Kotlin 可直测）：
 * - 自动剥离 UTF-8 BOM、空行与 `#` / `;` 注释行（兼容 `#EXTM3U` / `#EXTINF`）；
 * - 兼容绝对 `http://` / `https://` URL 与 WebDAV 相对路径（`/path/video.mkv`、`../video.mkv`、`video.mkv`）；
 * - 兼容 Kodi/Infuse 管道头语法 `https://host/file.mkv|User-Agent=MyUA&Referer=https://ref.example/`；
 * - 安全百分号编码原始未转义空格与中文/Unicode 字符，绝不二次转义既有 `%XX` 序列或破坏查询参数。
 */
object StrmFileParser {

    fun parse(
        rawContent: String?,
        strmPath: String,
        webDavUrlBuilder: (normalizedPath: String) -> String
    ): ParsedStrmTarget? {
        if (rawContent.isNullOrBlank()) return null

        val cleanedContent = rawContent.removePrefix("\uFEFF")
        val resolvedEntries = mutableListOf<Pair<String, Map<String, String>>>()

        for (rawLine in cleanedContent.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue
            if (trimmed.startsWith("#") || trimmed.startsWith(";")) continue

            val (rawTarget, pipeHeaders) = splitPipeHeaders(trimmed)
            if (rawTarget.isBlank()) continue

            val resolvedUrl = resolveTargetUrl(
                rawTarget = rawTarget,
                strmPath = strmPath,
                webDavUrlBuilder = webDavUrlBuilder
            ) ?: continue

            resolvedEntries += resolvedUrl to pipeHeaders
        }

        if (resolvedEntries.isEmpty()) return null

        val first = resolvedEntries.first()
        val seenUrls = LinkedHashSet<String>().apply { add(first.first) }
        val fallbacks = mutableListOf<String>()
        val fallbackHeadersByUrl = LinkedHashMap<String, Map<String, String>>()
        val fallbackUserAgentByUrl = LinkedHashMap<String, String>()

        for ((fbUrl, fbRawHeaders) in resolvedEntries.drop(1)) {
            if (!seenUrls.add(fbUrl)) continue
            fallbacks += fbUrl
            if (fbRawHeaders.isNotEmpty()) {
                val fbHeaders = LinkedHashMap<String, String>()
                var fbUa: String? = null
                for ((key, value) in fbRawHeaders) {
                    if (key.equals("User-Agent", ignoreCase = true)) {
                        fbUa = value
                    } else {
                        fbHeaders[key] = value
                    }
                }
                if (fbHeaders.isNotEmpty()) {
                    fallbackHeadersByUrl[fbUrl] = fbHeaders
                }
                if (!fbUa.isNullOrBlank()) {
                    fallbackUserAgentByUrl[fbUrl] = fbUa
                }
            }
        }

        val mergedHeaders = LinkedHashMap<String, String>()
        var uaOverride: String? = null
        for ((key, value) in first.second) {
            if (key.equals("User-Agent", ignoreCase = true)) {
                uaOverride = value
            } else {
                mergedHeaders[key] = value
            }
        }

        return ParsedStrmTarget(
            primaryUrl = first.first,
            fallbackUrls = fallbacks,
            inlineHeaders = mergedHeaders,
            userAgentOverride = uaOverride,
            fallbackHeadersByUrl = fallbackHeadersByUrl,
            fallbackUserAgentByUrl = fallbackUserAgentByUrl
        )
    }

    internal fun splitPipeHeaders(line: String): Pair<String, Map<String, String>> {
        val pipeIndex = line.indexOf('|')
        if (pipeIndex < 0) return line.trim() to emptyMap()

        val urlPart = line.substring(0, pipeIndex).trim()
        val headerPart = line.substring(pipeIndex + 1).trim()
        if (headerPart.isEmpty()) return urlPart to emptyMap()

        val headers = LinkedHashMap<String, String>()
        for (pair in headerPart.split('&')) {
            val eqIdx = pair.indexOf('=')
            if (eqIdx <= 0) continue
            val rawKey = pair.substring(0, eqIdx).trim()
            val rawVal = pair.substring(eqIdx + 1).trim()
            val key = decodeHeaderComponent(rawKey)
            val value = decodeHeaderComponent(rawVal)
            if (key.isNotEmpty() && value.isNotEmpty()) {
                headers[key] = value
            }
        }
        return urlPart to headers
    }

    private fun decodeHeaderComponent(raw: String): String {
        if (!raw.contains('%') && !raw.contains('+')) return raw
        return runCatching {
            // 仅将 %XX 还原，保留字面 '+'（避免破坏 Base64 Token / User-Agent 中的 '+'）
            URLDecoder.decode(raw.replace("+", "%2B"), StandardCharsets.UTF_8.name())
        }.getOrDefault(raw)
    }

    private fun resolveTargetUrl(
        rawTarget: String,
        strmPath: String,
        webDavUrlBuilder: (String) -> String
    ): String? {
        val target = rawTarget.trim()
        if (target.isEmpty()) return null

        val lower = target.lowercase()
        return when {
            lower.startsWith("http://") || lower.startsWith("https://") -> {
                normalizeHttpStreamUrl(target)
            }
            lower.startsWith("davs://") -> {
                normalizeHttpStreamUrl("https://" + target.substring(7))
            }
            lower.startsWith("dav://") -> {
                normalizeHttpStreamUrl("http://" + target.substring(6))
            }
            // 跳过本地盘符或不可在 Quest 上直接打开的 SMB/NFS/本地文件路径
            lower.contains("://") || (target.length >= 2 && target[1] == ':' && target[0].isLetter()) -> {
                null
            }
            else -> {
                val resolvedPath = resolveRelativeWebDavPath(target, strmPath)
                webDavUrlBuilder(resolvedPath)
            }
        }
    }

    internal fun resolveRelativeWebDavPath(relativeOrAbsolutePath: String, strmPath: String): String {
        val cleaned = relativeOrAbsolutePath.replace('\\', '/')
        val stack = ArrayDeque<String>()
        if (!cleaned.startsWith("/")) {
            val parent = WebDavResource(path = WebDavPathUtils.normalizePath(strmPath), isDirectory = false).parentPath
            for (segment in parent.split('/')) {
                if (segment.isNotEmpty()) {
                    stack.addLast(segment)
                }
            }
        }
        for (rawSegment in cleaned.split('/')) {
            val segment = WebDavClient.percentDecode(rawSegment)
            when {
                segment.isEmpty() || segment == "." -> continue
                segment == ".." -> if (stack.isNotEmpty()) stack.removeLast()
                else -> stack.addLast(segment)
            }
        }
        return if (stack.isEmpty()) "/" else "/" + stack.joinToString("/")
    }

    /**
     * 按 RFC 3986 分段安全规范化 HTTP(S) STRM / CloudDrive2 / 重定向 URL：
     * - 严格拆分 `scheme://` + `authority` + `path` + optional `?query`；
     * - `authority` 内保留 `[IPv6]` 字面量方括号，并在最后一个 `@` 处拆分可选 `userinfo@`，
     *   对 `userinfo` 中的 `#`、`[`、`]`、多余 `@`、空格及非 ASCII 做编码同时保留 `%XX` 与 `:`；
     * - `path` 内对 `#`（`%23`）、`[`（`%5B`）、`]`（`%5D`）、空格、控制字符与中文/Unicode 做编码，
     *   避免 `#1`/`Vol.#2` 被误截断为 URL fragment 或 `[4K]`/`[VR180]` 违反 RFC 3986 路径语法；
     * - `query` 内保留 `&`、`=`、`+` 与合法 `%XX`，同时编码空格、`#`、`[`、`]` 与非 ASCII；
     * - 绝不二次转义既有的合法 `%XX` 序列。
     */
    internal fun normalizeHttpStreamUrl(rawUrl: String): String {
        if (rawUrl.isEmpty()) return rawUrl

        val schemeEnd = rawUrl.indexOf("://")
        val schemePrefix: String
        val authority: String
        val pathAndQuery: String

        if (schemeEnd > 0) {
            schemePrefix = rawUrl.substring(0, schemeEnd + 3)
            val rest = rawUrl.substring(schemeEnd + 3)
            val slashIdx = rest.indexOf('/')
            val queryIdx = rest.indexOf('?')
            val authorityEnd = when {
                slashIdx >= 0 && queryIdx >= 0 -> minOf(slashIdx, queryIdx)
                slashIdx >= 0 -> slashIdx
                queryIdx >= 0 -> queryIdx
                else -> rest.length
            }
            authority = rest.substring(0, authorityEnd)
            pathAndQuery = rest.substring(authorityEnd)
        } else {
            schemePrefix = ""
            authority = ""
            pathAndQuery = rawUrl
        }

        val querySplitIdx = pathAndQuery.indexOf('?')
        val rawPath = if (querySplitIdx >= 0) pathAndQuery.substring(0, querySplitIdx) else pathAndQuery
        val rawQuery = if (querySplitIdx >= 0) pathAndQuery.substring(querySplitIdx + 1) else null

        val sb = StringBuilder(rawUrl.length + 24)
        sb.append(schemePrefix)
        if (authority.isNotEmpty()) {
            appendNormalizedAuthority(sb, authority)
        }
        if (rawPath.isNotEmpty()) {
            appendPercentEncoded(sb, rawPath, ::isSafePathChar)
        }
        if (rawQuery != null) {
            sb.append('?')
            appendPercentEncoded(sb, rawQuery, ::isSafeQueryChar)
        }
        return sb.toString()
    }

    private fun appendNormalizedAuthority(sb: StringBuilder, authority: String) {
        val atIdx = authority.lastIndexOf('@')
        val hostPort = if (atIdx >= 0) {
            val rawUserInfo = authority.substring(0, atIdx)
            appendPercentEncoded(sb, rawUserInfo, ::isSafeUserInfoChar)
            sb.append('@')
            authority.substring(atIdx + 1)
        } else {
            authority
        }

        if (hostPort.startsWith('[')) {
            val closeBracket = hostPort.indexOf(']')
            if (closeBracket > 0) {
                // 保留 IPv6 字面量方括号与后续可选 :port
                sb.append(hostPort, 0, closeBracket + 1)
                val portTail = hostPort.substring(closeBracket + 1)
                if (portTail.isNotEmpty()) {
                    appendPercentEncoded(sb, portTail, ::isSafeHostPortChar)
                }
                return
            }
        }
        appendPercentEncoded(sb, hostPort, ::isSafeHostPortChar)
    }

    private inline fun appendPercentEncoded(
        sb: StringBuilder,
        input: String,
        isSafe: (Char) -> Boolean
    ) {
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            if (ch == '%' && i + 2 < input.length &&
                isHexDigit(input[i + 1]) && isHexDigit(input[i + 2])
            ) {
                sb.append(input, i, i + 3)
                i += 3
                continue
            }
            if (isSafe(ch)) {
                sb.append(ch)
                i++
                continue
            }
            val codePoint = input.codePointAt(i)
            val charCount = Character.charCount(codePoint)
            val bytes = String(Character.toChars(codePoint)).toByteArray(StandardCharsets.UTF_8)
            for (b in bytes) {
                val unsigned = b.toInt() and 0xFF
                sb.append('%')
                sb.append(HEX_CHARS[unsigned ushr 4])
                sb.append(HEX_CHARS[unsigned and 0x0F])
            }
            i += charCount
        }
    }

    private fun isSafeUserInfoChar(ch: Char): Boolean {
        if (ch.code <= 0x20 || ch.code >= 0x7F) return false
        return ch in 'A'..'Z' ||
            ch in 'a'..'z' ||
            ch in '0'..'9' ||
            ch in "-_.~!$'()*+,;=:"
    }

    private fun isSafeHostPortChar(ch: Char): Boolean {
        if (ch.code <= 0x20 || ch.code >= 0x7F) return false
        return ch in 'A'..'Z' ||
            ch in 'a'..'z' ||
            ch in '0'..'9' ||
            ch in "-_.~:"
    }

    private fun isSafePathChar(ch: Char): Boolean {
        if (ch.code <= 0x20 || ch.code >= 0x7F) return false
        return ch in 'A'..'Z' ||
            ch in 'a'..'z' ||
            ch in '0'..'9' ||
            ch in "-_.~!$'()*+,;=:@&/"
    }

    private fun isSafeQueryChar(ch: Char): Boolean {
        if (ch.code <= 0x20 || ch.code >= 0x7F) return false
        return ch in 'A'..'Z' ||
            ch in 'a'..'z' ||
            ch in '0'..'9' ||
            ch in "-_.~!$'()*+,;=:@&/?"
    }

    private fun isHexDigit(ch: Char): Boolean =
        ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F'

    private val HEX_CHARS = charArrayOf(
        '0', '1', '2', '3', '4', '5', '6', '7',
        '8', '9', 'A', 'B', 'C', 'D', 'E', 'F'
    )
}
