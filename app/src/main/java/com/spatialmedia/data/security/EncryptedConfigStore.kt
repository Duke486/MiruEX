package com.spatialmedia.data.security

import android.content.Context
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
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface KeyValueStorage {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
}

/**
 * AES-256-GCM cipher backed by AndroidKeyStore.
 * Encodes ciphertext as Base64(12-byte IV || ciphertext+GCM tag).
 */
class AndroidKeystoreCipher(
    private val keyAlias: String = DEFAULT_KEY_ALIAS
) {
    fun encrypt(plaintext: String): String {
        val secretKey = getOrCreateKey()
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

    fun decrypt(encoded: String): String {
        val secretKey = getOrCreateKey()
        return decryptWithKey(encoded, secretKey)
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(keyAlias, null) as? SecretKey
        if (existing != null) return existing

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
        return keyGenerator.generateKey()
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

    private val prefs = context.applicationContext.getSharedPreferences(
        prefsName,
        Context.MODE_PRIVATE
    )

    override fun getString(key: String): String? {
        val encrypted = prefs.getString(key, null) ?: return null
        return runCatching { cipher.decrypt(encrypted) }.getOrNull()
    }

    override fun putString(key: String, value: String) {
        val encrypted = cipher.encrypt(value)
        prefs.edit().putString(key, encrypted).apply()
    }

    companion object {
        const val DEFAULT_PREFS_NAME = "spatial_cinema_encrypted_config"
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

    override fun loadConfig(): AppSecretsConfig = synchronized(lock) {
        val raw = storage.getString(CONFIG_STORAGE_KEY) ?: return@synchronized AppSecretsConfig()
        runCatching {
            json.decodeFromString<AppSecretsConfig>(raw)
        }.getOrElse {
            AppSecretsConfig()
        }
    }

    override fun saveConfig(config: AppSecretsConfig) {
        synchronized(lock) {
            val encoded = json.encodeToString(config)
            storage.putString(CONFIG_STORAGE_KEY, encoded)
        }
    }

    override fun updateConfig(transform: (AppSecretsConfig) -> AppSecretsConfig): AppSecretsConfig =
        synchronized(lock) {
            val updated = transform(loadConfig())
            saveConfig(updated)
            updated
        }

    override fun upsertServer(server: ServerConfig): AppSecretsConfig = synchronized(lock) {
        val current = loadConfig()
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
        val updated = current.copy(
            servers = updatedServers,
            activeServerId = activeId
        )
        saveConfig(updated)
        updated
    }

    override fun setActiveServer(serverId: String): AppSecretsConfig = synchronized(lock) {
        val current = loadConfig()
        val newActiveId = when {
            serverId.isBlank() -> null
            current.servers.any { it.id == serverId } -> serverId
            else -> current.activeServerId
        }
        val updated = current.copy(activeServerId = newActiveId)
        saveConfig(updated)
        updated
    }

    override fun removeServer(serverId: String): AppSecretsConfig = synchronized(lock) {
        val current = loadConfig()
        val remaining = current.servers.filterNot { it.id == serverId }
        val newActiveId = if (current.activeServerId == serverId) {
            remaining.firstOrNull()?.id
        } else {
            current.activeServerId?.takeIf { id -> remaining.any { it.id == id } }
        }
        val updated = current.copy(
            servers = remaining,
            activeServerId = newActiveId
        )
        saveConfig(updated)
        updated
    }

    companion object {
        internal const val CONFIG_STORAGE_KEY = "app_secrets_config_v1"
    }
}
