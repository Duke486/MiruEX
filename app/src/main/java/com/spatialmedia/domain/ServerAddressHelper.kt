package com.spatialmedia.domain

import java.net.ConnectException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import javax.net.ssl.SSLException

data class ParsedServerAddress(
    val scheme: String = "http",
    val host: String = "",
    val port: String = DEFAULT_EMBY_PORT
) {
    companion object {
        const val DEFAULT_EMBY_PORT = "8096"
    }
}

object ServerAddressHelper {

    private val MULTI_DOT_REGEX = Regex("\\.{2,}")

    internal fun isPrivateRfc1918Ipv4(ip: String): Boolean {
        if (ip.startsWith("192.168.") || ip.startsWith("10.")) return true
        if (ip.startsWith("172.")) {
            val secondOctet = ip.substring(4).substringBefore('.').toIntOrNull() ?: return false
            return secondOctet in 16..31
        }
        return false
    }

    /**
     * 探测设备当前 Wi-Fi/局域网 IPv4 子网前三段前缀（例如 "192.168.5."），
     * 便于用户在 VR 键盘里只需输入 IP 末尾数字。
     */
    fun detectLocalSubnetPrefix(): String {
        val fallback = "192.168.1."
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return fallback
            val candidates = mutableListOf<String>()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (isPrivateRfc1918Ipv4(ip)) {
                            candidates.add(ip)
                        }
                    }
                }
            }
            val best = candidates.firstOrNull { it.startsWith("192.168.") } ?: candidates.firstOrNull()
            if (best != null) {
                val lastDot = best.lastIndexOf('.')
                if (lastDot > 0) best.substring(0, lastDot + 1) else fallback
            } else {
                fallback
            }
        }.getOrDefault(fallback)
    }

    /**
     * 将已保存的完整 URL 拆解回 协议 + 主机名(+可选子路径) + 端口号，便于编辑修改。
     */
    fun parseBaseUrl(rawUrl: String): ParsedServerAddress {
        val trimmed = rawUrl.trim()
        if (trimmed.isBlank()) {
            return ParsedServerAddress()
        }
        val withScheme = when {
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            trimmed.startsWith("davs://", ignoreCase = true) -> "https://${trimmed.substring(7)}"
            trimmed.startsWith("dav://", ignoreCase = true) -> "http://${trimmed.substring(6)}"
            else -> "http://$trimmed"
        }

        return runCatching {
            val uri = URI(withScheme)
            val scheme = (uri.scheme ?: "http").lowercase().let { if (it == "https") "https" else "http" }
            val rawHost = uri.host ?: ""
            val path = uri.rawPath?.trimEnd('/')?.takeIf { it.isNotBlank() && it != "/" } ?: ""
            val portStr = if (uri.port > 0) uri.port.toString() else ""
            if (rawHost.isNotBlank()) {
                ParsedServerAddress(
                    scheme = scheme,
                    host = rawHost + path,
                    port = portStr
                )
            } else {
                fallbackParse(withScheme)
            }
        }.getOrElse {
            fallbackParse(withScheme)
        }
    }

    private fun fallbackParse(withScheme: String): ParsedServerAddress {
        val isHttps = withScheme.startsWith("https://", ignoreCase = true)
        val scheme = if (isHttps) "https" else "http"
        val withoutScheme = withScheme.substringAfter("://").trimEnd('/')
        val slashIdx = withoutScheme.indexOf('/')
        val authority = if (slashIdx >= 0) withoutScheme.substring(0, slashIdx) else withoutScheme
        val path = if (slashIdx >= 0) withoutScheme.substring(slashIdx) else ""
        val colonIdx = authority.lastIndexOf(':')
        return if (colonIdx > 0 && authority.substring(colonIdx + 1).all { it.isDigit() }) {
            ParsedServerAddress(
                scheme = scheme,
                host = authority.substring(0, colonIdx) + path,
                port = authority.substring(colonIdx + 1)
            )
        } else {
            ParsedServerAddress(
                scheme = scheme,
                host = authority + path,
                port = ""
            )
        }
    }

    /**
     * 将用户选择的协议 + 主机名(允许子网拼接/容错多余点号) + 独立端口号规范化拼装为完整 baseUrl。
     */
    fun composeBaseUrl(
        scheme: String,
        hostInput: String,
        portInput: String
    ): Result<String> {
        var normalizedScheme = if (scheme.equals("https", ignoreCase = true)) "https" else "http"
        var hostRaw = hostInput.trim()

        if (hostRaw.isBlank()) {
            return Result.failure(IllegalArgumentException("请输入服务器主机名或 IP 地址"))
        }

        // 如果用户直接粘贴了带协议的完整地址，自动提取协议避免重复拼接
        when {
            hostRaw.startsWith("https://", ignoreCase = true) -> {
                normalizedScheme = "https"
                hostRaw = hostRaw.substring(8)
            }
            hostRaw.startsWith("http://", ignoreCase = true) -> {
                normalizedScheme = "http"
                hostRaw = hostRaw.substring(7)
            }
            hostRaw.startsWith("davs://", ignoreCase = true) -> {
                normalizedScheme = "https"
                hostRaw = hostRaw.substring(7)
            }
            hostRaw.startsWith("dav://", ignoreCase = true) -> {
                normalizedScheme = "http"
                hostRaw = hostRaw.substring(6)
            }
        }

        hostRaw = hostRaw.trim().trimEnd('/')
        if (hostRaw.isBlank()) {
            return Result.failure(IllegalArgumentException("主机名不能为空"))
        }

        // 拆分主机与可选子路径（如 example.com/emby 或 example.com/dav）
        // 同时清理误粘贴的浏览器尾部 fragment/query（如 #!... 或 ?...）以及 Emby 网页入口后缀（/web/index.html、/web）
        val cleanedHostRaw = hostRaw
            .substringBefore('#')
            .substringBefore('?')
            .trim()
            .trimEnd('/')
        val slashIdx = cleanedHostRaw.indexOf('/')
        var authorityPart = if (slashIdx >= 0) cleanedHostRaw.substring(0, slashIdx) else cleanedHostRaw
        var pathPart = if (slashIdx >= 0) cleanedHostRaw.substring(slashIdx).trimEnd('/') else ""
        pathPart = sanitizeUrlSubpath(pathPart)

        if (authorityPart.isBlank()) {
            return Result.failure(IllegalArgumentException("主机名格式无效，请补全 IP 末尾或域名"))
        }

        // 先分离 userInfo（如 user.name:p..ss@），避免点号容错替换破坏账号/密码
        val atIdx = authorityPart.lastIndexOf('@')
        val userInfoPrefix = if (atIdx >= 0) authorityPart.substring(0, atIdx + 1) else ""
        val hostPortSection = if (atIdx >= 0) authorityPart.substring(atIdx + 1) else authorityPart
        if (hostPortSection.isBlank()) {
            return Result.failure(IllegalArgumentException("主机名格式无效，请补全 IP 末尾或域名"))
        }

        // 若主机名中显式包含 :端口（如粘贴 https://example.com:5244/dav/），
        // 显式内嵌端口必须优先覆盖表单预填端口（例如默认 5244 / 8096）
        var portClean = portInput.trim()
        var hostOnly: String
        if (hostPortSection.startsWith("[")) {
            val closingBracket = hostPortSection.indexOf(']')
            if (closingBracket <= 1) {
                return Result.failure(IllegalArgumentException("IPv6 主机地址格式无效，缺少右括号 ]"))
            }
            val afterBracket = hostPortSection.substring(closingBracket + 1)
            if (afterBracket.isNotEmpty()) {
                if (!afterBracket.startsWith(":")) {
                    return Result.failure(IllegalArgumentException("主机名格式无效"))
                }
                val embeddedPort = afterBracket.substring(1)
                if (embeddedPort.isEmpty() || !embeddedPort.all { it.isDigit() }) {
                    return Result.failure(IllegalArgumentException("端口号必须为纯数字（例如 8096）"))
                }
                portClean = embeddedPort
            }
            hostOnly = hostPortSection.substring(0, closingBracket + 1)
        } else if (hostPortSection.count { it == ':' } > 1) {
            // 裸 IPv6 地址（未加方括号），自动包裹方括号以生成合法 URL
            hostOnly = "[$hostPortSection]"
        } else {
            val embeddedColon = hostPortSection.lastIndexOf(':')
            if (embeddedColon == 0) {
                return Result.failure(IllegalArgumentException("主机名不能为空"))
            } else if (embeddedColon > 0) {
                val embeddedPort = hostPortSection.substring(embeddedColon + 1)
                if (embeddedPort.isEmpty() || !embeddedPort.all { it.isDigit() }) {
                    return Result.failure(IllegalArgumentException("端口号必须为纯数字（例如 8096）"))
                }
                portClean = embeddedPort
                hostOnly = hostPortSection.substring(0, embeddedColon)
            } else {
                hostOnly = hostPortSection
            }
            // 容错纠正 VR 键盘容易误敲的连续点号（如 192.168..1.10 -> 192.168.1.10）
            hostOnly = MULTI_DOT_REGEX.replace(hostOnly, ".").trim('.')
            if (hostOnly.isBlank()) {
                return Result.failure(IllegalArgumentException("主机名格式无效，请补全 IP 末尾或域名"))
            }
        }

        if (userInfoPrefix.contains(' ') || hostOnly.contains(' ')) {
            return Result.failure(IllegalArgumentException("主机名中不能包含空格"))
        }

        // 检查 IPv4 完整性与各段合法范围（0..255）
        if (!hostOnly.startsWith("[")) {
            val segments = hostOnly.split('.')
            if (segments.size == 3 && segments.all { it.isNotEmpty() && it.all(Char::isDigit) }) {
                return Result.failure(IllegalArgumentException("IP 地址不完整（$hostOnly），请补全最后一段数字"))
            }
            if (segments.size == 4 && segments.all { it.isNotEmpty() && it.all(Char::isDigit) }) {
                if (segments.any { (it.toIntOrNull() ?: -1) !in 0..255 }) {
                    return Result.failure(IllegalArgumentException("IPv4 地址格式无效（$hostOnly），每段数字必须在 0～255 之间"))
                }
            }
        }

        authorityPart = userInfoPrefix + hostOnly

        val portSuffix = if (portClean.isNotBlank()) {
            val portNum = portClean.toIntOrNull()
                ?: return Result.failure(IllegalArgumentException("端口号必须为纯数字（例如 8096）"))
            if (portNum !in 1..65535) {
                return Result.failure(IllegalArgumentException("端口号必须在 1～65535 之间"))
            }
            ":$portNum"
        } else {
            ""
        }

        return Result.success("$normalizedScheme://$authorityPart$portSuffix$pathPart")
    }

    /**
     * 清理用户从浏览器地址栏误粘贴的 Web 入口尾部路径（例如 `/web/index.html`、`/web`、`/emby/web`），
     * 避免拼出 `.../web/emby/Users/...` 导致 Emby 持续返回 HTTP 404。
     */
    fun sanitizeUrlSubpath(rawPath: String): String {
        var path = rawPath.trim().trimEnd('/')
        if (path.isEmpty()) return ""
        val lower = path.lowercase()
        val suffixes = listOf("/web/index.html", "/web/index.htm", "/index.html", "/web")
        for (suffix in suffixes) {
            if (lower.endsWith(suffix)) {
                path = path.substring(0, path.length - suffix.length).trimEnd('/')
                break
            }
        }
        return path
    }

    /**
     * 将底层网络/HTTP 异常翻译为面向用户的清晰中文失败原因。
     */
    fun describeConnectionError(error: Throwable): String {
        val causes = generateSequence(error) { it.cause }.take(6).toList()
        val raw = error.message.orEmpty()
        val combinedLower = causes.joinToString(" ") { it.message.orEmpty() }.lowercase()
        return when {
            causes.any { it is UnknownHostException } || combinedLower.contains("unable to resolve host") ->
                "无法解析服务器域名或主机名，请检查拼写与网络连通性"
            causes.any { it is ConnectException } || combinedLower.contains("failed to connect") || combinedLower.contains("connection refused") ->
                "连接被拒绝，请检查服务器 IP、端口号是否正确，以及服务是否已启动/防火墙已放行"
            causes.any { it is NoRouteToHostException } || combinedLower.contains("no route to host") ->
                "无法路由到该主机，请确认 Quest 3 与服务器在同一局域网或网络可达"
            causes.any { it is SocketTimeoutException } || combinedLower.contains("timeout") || combinedLower.contains("timed out") ->
                "连接超时无响应，请检查 IP/端口是否正确、协议（http/https）是否匹配"
            causes.any { it is SSLException } || combinedLower.contains("ssl") || combinedLower.contains("handshake") || combinedLower.contains("certificate") ->
                "HTTPS / SSL 握手失败（可能是证书无效，或该端口实际为 http:// 协议）"
            combinedLower.contains("401") || combinedLower.contains("unauthorized") ->
                "认证失败（HTTP 401）：用户名或密码不正确"
            combinedLower.contains("403") || combinedLower.contains("forbidden") ->
                "拒绝访问（HTTP 403）：账号无权限或服务器/反代拦截了当前 User-Agent"
            combinedLower.contains("404") || combinedLower.contains("not found") ->
                "接口不存在（HTTP 404）：请检查端口号或是否需要填写子路径（如 /emby）"
            combinedLower.contains("500") || combinedLower.contains("502") || combinedLower.contains("503") ->
                "服务器内部异常或网关不可用（$raw）"
            raw.isNotBlank() -> raw
            else -> "网络连接异常，请检查协议、地址、端口和账号密码"
        }
    }
}
