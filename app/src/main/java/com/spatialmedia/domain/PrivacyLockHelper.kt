package com.spatialmedia.domain

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * 媒体源 4 位数字隐私锁辅助工具（Zero-Leak 规范：绝不存储或记录明文密码）。
 *
 * 存储格式：
 * - `v2:<32位十六进制随机盐>:<64位十六进制 PBKDF2WithHmacSHA256 哈希>`（新设置密码默认格式，100,000 次迭代）
 * - `v1:<32位十六进制随机盐>:<64位十六进制 SHA-256 哈希>`（历史版本向下兼容校验）
 */
object PrivacyLockHelper {

    private const val HASH_VERSION_V1 = "v1"
    private const val HASH_VERSION_V2 = "v2"
    private const val PBKDF2_ALGORITHM = "PBKDF2WithHmacSHA256"
    private const val PBKDF2_ITERATIONS = 100_000
    private const val PBKDF2_KEY_BITS = 256
    private val secureRandom = SecureRandom()

    fun isValidPin(pin: String): Boolean =
        pin.length == 4 && pin.all { it in '0'..'9' }

    fun hasConfiguredPin(storedHash: String): Boolean {
        if (storedHash.isBlank()) return false
        val parts = storedHash.split(":")
        val version = parts.firstOrNull()
        return parts.size == 3 &&
            (version == HASH_VERSION_V1 || version == HASH_VERSION_V2) &&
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
        val digestHex = pbkdf2Sha256Hex(pin = pin, salt = salt)
        return "$HASH_VERSION_V2:$saltHex:$digestHex"
    }

    fun verifyPin(pin: String, storedHash: String): Boolean {
        if (!isValidPin(pin) || !hasConfiguredPin(storedHash)) return false
        val parts = storedHash.split(":")
        val version = parts[0]
        val saltHex = parts[1]
        val expectedHex = parts[2]
        val actualHex = when (version) {
            HASH_VERSION_V2 -> pbkdf2Sha256Hex(pin = pin, salt = saltHex.hexToBytes())
            HASH_VERSION_V1 -> sha256Hex("$saltHex:$pin")
            else -> return false
        }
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

    private fun pbkdf2Sha256Hex(pin: String, salt: ByteArray): String {
        val spec = PBEKeySpec(pin.toCharArray(), salt, PBKDF2_ITERATIONS, PBKDF2_KEY_BITS)
        return try {
            val derived = SecretKeyFactory.getInstance(PBKDF2_ALGORITHM).generateSecret(spec).encoded
            derived.toHex()
        } finally {
            spec.clearPassword()
        }
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(Charsets.UTF_8))
        return digest.toHex()
    }

    private fun String.hexToBytes(): ByteArray {
        val out = ByteArray(length / 2)
        for (i in out.indices) {
            val hi = Character.digit(this[i * 2], 16)
            val lo = Character.digit(this[i * 2 + 1], 16)
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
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
