package com.spatialmedia.data.security

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.spatialmedia.domain.AppConfigStore
import com.spatialmedia.domain.AppSecretsConfig
import com.spatialmedia.domain.ServerConfig
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface KeyValueStorage {
    fun getString(key: String): String?
    fun putString(key: String, value: String)

    /**
     * 返回底层存储条目的原始快照标记（对于加密实现为密文，明文实现默认返回 null），
     * 用于在不触发 Keystore 解密的前提下校验外部是否篡改了持久化内容。
     */
    fun peekRawValue(key: String): String? = null
}

/**
 * Thrown when non-empty encrypted storage cannot be decrypted (e.g. transient AndroidKeyStore error),
 * distinguishing decryption failure from an empty/uninitialized store so callers never silently
 * overwrite intact ciphertext with an empty default configuration.
 */
class StorageDecryptException(
    message: String,
    cause: Throwable? = null
) : RuntimeException(message, cause)

/**
 * AES-256-GCM cipher backed by AndroidKeyStore.
 * Encodes ciphertext as Base64(12-byte IV || ciphertext+GCM tag).
 */
class AndroidKeystoreCipher(
    private val keyAlias: String = DEFAULT_KEY_ALIAS
) {
    private val keyLock = Any()

    @Volatile
    private var cachedKey: SecretKey? = null

    fun encrypt(plaintext: String): String {
        return try {
            encryptWithAndroidKey(plaintext, getOrCreateKey())
        } catch (_: Exception) {
            invalidateCachedKey()
            encryptWithAndroidKey(plaintext, getOrCreateKey())
        }
    }

    fun decrypt(encoded: String): String {
        return try {
            decryptWithKey(encoded, getOrCreateKey())
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (_: Exception) {
            invalidateCachedKey()
            decryptWithKey(encoded, getOrCreateKey())
        }
    }

    private fun encryptWithAndroidKey(plaintext: String, secretKey: SecretKey): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        // AndroidKeyStore enforces randomized encryption; let Cipher generate the 12-byte GCM IV.
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        require(iv != null && iv.size == IV_LENGTH_BYTES) {
            "Expected $IV_LENGTH_BYTES-byte GCM IV"
        }
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + ciphertext.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(ciphertext, 0, combined, iv.size, ciphertext.size)
        return Base64.getEncoder().encodeToString(combined)
    }

    private fun invalidateCachedKey() {
        synchronized(keyLock) {
            cachedKey = null
        }
    }

    private fun getOrCreateKey(): SecretKey {
        cachedKey?.let { return it }
        return synchronized(keyLock) {
            cachedKey?.let { return@synchronized it }
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = keyStore.getKey(keyAlias, null) as? SecretKey
            val resolved = if (existing != null) {
                existing
            } else {
                val keyGenerator = KeyGenerator.getInstance(
                    KeyProperties.KEY_ALGORITHM_AES,
                    ANDROID_KEYSTORE
                )
                val spec = KeyGenParameterSpec.Builder(
                    keyAlias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setKeySize(KEY_SIZE_BITS)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build()
                keyGenerator.init(spec)
                keyGenerator.generateKey()
            }
            cachedKey = resolved
            resolved
        }
    }

    companion object {
        const val DEFAULT_KEY_ALIAS = "spatial_cinema_config_aes_gcm_key"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_SIZE_BITS = 256
        internal const val IV_LENGTH_BYTES = 12
        private const val GCM_TAG_BITS = 128

        private val secureRandom = SecureRandom()

        /**
         * Pure-JVM AES-256-GCM helper using an explicit random 12-byte IV.
         * Produces the exact same Base64(iv || ciphertext) wire format as [encrypt].
         */
        fun encryptWithKey(plaintext: String, secretKey: SecretKey): String {
            val iv = ByteArray(IV_LENGTH_BYTES).also { secureRandom.nextBytes(it) }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(iv.size + ciphertext.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(ciphertext, 0, combined, iv.size, ciphertext.size)
            return Base64.getEncoder().encodeToString(combined)
        }

        fun decryptWithKey(encoded: String, secretKey: SecretKey): String {
            val combined = Base64.getDecoder().decode(encoded)
            require(combined.size > IV_LENGTH_BYTES) { "Encrypted payload is too short" }
            val iv = combined.copyOfRange(0, IV_LENGTH_BYTES)
            val ciphertext = combined.copyOfRange(IV_LENGTH_BYTES, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            val plainBytes = cipher.doFinal(ciphertext)
            return String(plainBytes, Charsets.UTF_8)
        }
    }
}

/**
 * SharedPreferences-backed [KeyValueStorage] encrypting every value with [AndroidKeystoreCipher].
 */
class EncryptedPrefsStorage(
    context: Context,
    prefsName: String = DEFAULT_PREFS_NAME,
    private val cipher: AndroidKeystoreCipher = AndroidKeystoreCipher()
) : KeyValueStorage {

    private val appContext: Context = context.applicationContext
    private val prefs: SharedPreferences by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        appContext.getSharedPreferences(
            prefsName,
            Context.MODE_PRIVATE
        )
    }
    private val decryptFailedKeys = ConcurrentHashMap.newKeySet<String>()

    fun hasDecryptFailure(key: String): Boolean = decryptFailedKeys.contains(key)

    override fun peekRawValue(key: String): String? = prefs.getString(key, null)

    override fun getString(key: String): String? {
        val encrypted = prefs.getString(key, null)
        if (encrypted.isNullOrBlank()) {
            decryptFailedKeys.remove(key)
            return null
        }
        return try {
            val decrypted = cipher.decrypt(encrypted)
            decryptFailedKeys.remove(key)
            decrypted
        } catch (e: Exception) {
            decryptFailedKeys.add(key)
            logKeystoreWarning("Failed to decrypt stored preferences entry; preserving ciphertext", e)
            throw StorageDecryptException("Failed to decrypt stored preferences entry", e)
        }
    }

    override fun putString(key: String, value: String) {
        try {
            val encrypted = cipher.encrypt(value)
            prefs.edit().putString(key, encrypted).apply()
            decryptFailedKeys.remove(key)
        } catch (e: Exception) {
            logKeystoreWarning("Failed to encrypt or persist preferences entry", e)
        }
    }

    private fun logKeystoreWarning(message: String, throwable: Throwable) {
        val redactedError = RedactingDiagnosticLogger.redact(
            "${throwable::class.java.simpleName}: ${throwable.message.orEmpty()}"
        )
        runCatching {
            android.util.Log.w(TAG, "$message ($redactedError)")
        }
    }

    companion object {
        const val DEFAULT_PREFS_NAME = "spatial_cinema_encrypted_config"
        private const val TAG = "EncryptedPrefsStorage"
    }
}

/**
 * Persistent secret configuration store backed by [KeyValueStorage].
 * Never logs raw secrets, tokens, passwords, or URLs.
 */
class EncryptedConfigStore(
    private val storage: KeyValueStorage
) : AppConfigStore {

    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Volatile
    private var lastKnownGoodConfig: AppSecretsConfig? = null

    @Volatile
    private var lastKnownGoodRawSnapshot: String? = null

    @Volatile
    private var lastKnownGoodPlaintext: String? = null

    @Volatile
    private var decryptFailureActive: Boolean = false

    val isDecryptFailureActive: Boolean
        get() = decryptFailureActive

    override fun loadConfig(): AppSecretsConfig = synchronized(lock) {
        when (val result = loadConfigInternalLocked()) {
            is LoadResult.Ok -> result.config
            is LoadResult.DecryptFailed -> lastKnownGoodConfig ?: AppSecretsConfig()
        }
    }

    override fun saveConfig(config: AppSecretsConfig) {
        synchronized(lock) {
            if (decryptFailureActive && lastKnownGoodConfig == null && isEffectivelyEmpty(config)) {
                return
            }
            val encoded = json.encodeToString(config)
            val rawBeforeSave = storage.peekRawValue(CONFIG_STORAGE_KEY)
            storage.putString(CONFIG_STORAGE_KEY, encoded)
            val rawAfterSave = storage.peekRawValue(CONFIG_STORAGE_KEY)
            lastKnownGoodConfig = config
            lastKnownGoodPlaintext = encoded
            // 仅当密文快照确实发生更新（或明文未变）时记录密文指纹，防止底层加密异常静默失败后将旧密文误绑定到新配置
            lastKnownGoodRawSnapshot = if (rawAfterSave != null && rawAfterSave != rawBeforeSave) {
                rawAfterSave
            } else {
                null
            }
            decryptFailureActive = false
        }
    }

    override fun updateConfig(transform: (AppSecretsConfig) -> AppSecretsConfig): AppSecretsConfig =
        synchronized(lock) {
            val base = when (val result = loadConfigInternalLocked()) {
                is LoadResult.Ok -> result.config
                is LoadResult.DecryptFailed -> {
                    val cached = lastKnownGoodConfig
                    if (cached == null) {
                        // 拒绝在无法解密现有密文时用空白默认配置覆盖磁盘，防止瞬时 Keystore 异常抹掉全部片源
                        return@synchronized transform(AppSecretsConfig())
                    }
                    cached
                }
            }
            val updated = transform(base)
            saveConfig(updated)
            updated
        }

    override fun upsertServer(server: ServerConfig): AppSecretsConfig = updateConfig { current ->
        val updatedServers = current.servers.toMutableList()
        val existingIndex = updatedServers.indexOfFirst { it.id == server.id }
        if (existingIndex >= 0) {
            updatedServers[existingIndex] = server
        } else {
            updatedServers.add(server)
        }
        val activeId = current.activeServerId?.takeIf { id ->
            updatedServers.any { it.id == id }
        } ?: server.id
        current.copy(
            servers = updatedServers,
            activeServerId = activeId
        )
    }

    override fun setActiveServer(serverId: String): AppSecretsConfig = updateConfig { current ->
        val newActiveId = when {
            serverId.isBlank() -> null
            current.servers.any { it.id == serverId } -> serverId
            else -> current.activeServerId
        }
        current.copy(activeServerId = newActiveId)
    }

    override fun removeServer(serverId: String): AppSecretsConfig = updateConfig { current ->
        val remaining = current.servers.filterNot { it.id == serverId }
        val newActiveId = if (current.activeServerId == serverId) {
            remaining.firstOrNull()?.id
        } else {
            current.activeServerId?.takeIf { id -> remaining.any { it.id == id } }
        }
        current.copy(
            servers = remaining,
            activeServerId = newActiveId
        )
    }

    private fun loadConfigInternalLocked(): LoadResult {
        val cachedConfig = lastKnownGoodConfig
        val cachedRawSnapshot = lastKnownGoodRawSnapshot
        if (cachedConfig != null && cachedRawSnapshot != null && !decryptFailureActive) {
            val currentRawSnapshot = storage.peekRawValue(CONFIG_STORAGE_KEY)
            if (currentRawSnapshot != null && currentRawSnapshot == cachedRawSnapshot) {
                return LoadResult.Ok(cachedConfig)
            }
        }
        val raw = try {
            storage.getString(CONFIG_STORAGE_KEY)
        } catch (_: StorageDecryptException) {
            decryptFailureActive = true
            lastKnownGoodRawSnapshot = null
            return LoadResult.DecryptFailed
        }
        if (raw == null) {
            decryptFailureActive = false
            lastKnownGoodRawSnapshot = null
            lastKnownGoodPlaintext = null
            return LoadResult.Ok(AppSecretsConfig())
        }
        val decoded = if (cachedConfig != null && raw == lastKnownGoodPlaintext) {
            cachedConfig
        } else {
            runCatching {
                json.decodeFromString<AppSecretsConfig>(raw)
            }.getOrElse {
                AppSecretsConfig()
            }
        }
        decryptFailureActive = false
        lastKnownGoodConfig = decoded
        lastKnownGoodPlaintext = raw
        lastKnownGoodRawSnapshot = storage.peekRawValue(CONFIG_STORAGE_KEY)
        return LoadResult.Ok(decoded)
    }

    private fun isEffectivelyEmpty(config: AppSecretsConfig): Boolean =
        config.servers.isEmpty() &&
            config.tmdbApiKey.isBlank() &&
            config.aiApiKey.isBlank() &&
            config.volcAsrAccessToken.isBlank() &&
            config.privacyPinHash.isBlank()

    private sealed interface LoadResult {
        data class Ok(val config: AppSecretsConfig) : LoadResult
        data object DecryptFailed : LoadResult
    }

    companion object {
        internal const val CONFIG_STORAGE_KEY = "app_secrets_config_v1"
    }
}
