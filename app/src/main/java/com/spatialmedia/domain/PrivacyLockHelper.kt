package com.spatialmedia.domain

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * 媒体源 4 位数字隐私锁辅助工具（Zero-Leak 规范：绝不存储或记录明文密码）。
 *
 * 存储格式：`v1:<32位十六进制随机盐>:<64位十六进制SHA-256哈希>`
 */
object PrivacyLockHelper {

    private const val HASH_VERSION_PREFIX = "v1"
    private val secureRandom = SecureRandom()

    fun isValidPin(pin: String): Boolean =
        pin.length == 4 && pin.all { it in '0'..'9' }

    fun hasConfiguredPin(storedHash: String): Boolean {
        if (storedHash.isBlank()) return false
        val parts = storedHash.split(":")
        return parts.size == 3 &&
            parts[0] == HASH_VERSION_PREFIX &&
            parts[1].length == 32 &&
            parts[1].isHexString() &&
            parts[2].length == 64 &&
            parts[2].isHexString()
    }

    fun hashPin(pin: String): String {
        require(isValidPin(pin)) { "隐私密码必须为 4 位数字" }
        val salt = ByteArray(16)
        secureRandom.nextBytes(salt)
        val saltHex = salt.toHex()
        val digestHex = sha256Hex("$saltHex:$pin")
        return "$HASH_VERSION_PREFIX:$saltHex:$digestHex"
    }

    fun verifyPin(pin: String, storedHash: String): Boolean {
        if (!isValidPin(pin) || !hasConfiguredPin(storedHash)) return false
        val parts = storedHash.split(":")
        val saltHex = parts[1]
        val expectedHex = parts[2]
        val actualHex = sha256Hex("$saltHex:$pin")
        return constantTimeEquals(actualHex, expectedHex)
    }

    /**
     * 判断该媒体源当前是否处于锁定拦截状态。
     * 仅当已配置 4 位密码、来源开启了上锁、且本次 APP 会话尚未解锁时返回 true。
     */
    fun isServerAccessBlocked(
        server: ServerConfig?,
        hasPin: Boolean,
        isPrivacyUnlocked: Boolean
    ): Boolean = server != null && server.isLocked && hasPin && !isPrivacyUnlocked

    /**
     * 启动时挑选默认可打开的来源：
     * - 未解锁时严格跳过所有 `isLocked == true` 的来源（优先打开未锁的上次活跃来源，其次第一个未锁来源）；
     * - 若所有来源均已上锁且本次会话未解锁，返回 null（由界面弹出隐私锁门禁，绝不提前加载已锁数据）。
     */
    fun pickStartupServer(
        servers: List<ServerConfig>,
        savedActiveServerId: String?,
        hasPin: Boolean,
        isPrivacyUnlocked: Boolean
    ): ServerConfig? {
        if (servers.isEmpty()) return null
        val accessible = if (!hasPin || isPrivacyUnlocked) {
            servers
        } else {
            servers.filterNot { it.isLocked }
        }
        if (accessible.isEmpty()) return null
        return accessible.firstOrNull { it.id == savedActiveServerId } ?: accessible.first()
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(Charsets.UTF_8))
        return digest.toHex()
    }

    private fun ByteArray.toHex(): String = buildString(size * 2) {
        for (b in this@toHex) {
            val v = b.toInt() and 0xFF
            append(HEX_CHARS[v ushr 4])
            append(HEX_CHARS[v and 0x0F])
        }
    }

    private fun String.isHexString(): Boolean = all { ch ->
        ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F'
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) {
            diff = diff or (a[i].code xor b[i].code)
        }
        return diff == 0
    }

    private const val HEX_CHARS = "0123456789abcdef"
}
