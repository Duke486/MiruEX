package com.spatialmedia.data.security

import com.spatialmedia.domain.AppSecretsConfig
import com.spatialmedia.domain.ServerConfig
import com.spatialmedia.domain.VrAutofocusConfig
import com.spatialmedia.domain.VrAutofocusStrength
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator

class EncryptedConfigStoreTest {

    private class InMemoryKeyValueStorage : KeyValueStorage {
        private val map = linkedMapOf<String, String>()
        override fun getString(key: String): String? = map[key]
        override fun putString(key: String, value: String) {
            map[key] = value
        }
    }

    @Test
    fun `loadConfig returns empty defaults when storage is empty or corrupted`() {
        val storage = InMemoryKeyValueStorage()
        val store = EncryptedConfigStore(storage)

        val empty = store.loadConfig()
        assertTrue(empty.servers.isEmpty())
        assertNull(empty.activeServerId)
        assertEquals("", empty.tmdbApiKey)

        storage.putString(EncryptedConfigStore.CONFIG_STORAGE_KEY, "{not-valid-json")
        val recovered = store.loadConfig()
        assertTrue(recovered.servers.isEmpty())
        assertNull(recovered.activeServerId)
    }

    @Test
    fun `saveConfig and loadConfig preserve servers and optional secrets`() {
        val storage = InMemoryKeyValueStorage()
        val store = EncryptedConfigStore(storage)

        val config = AppSecretsConfig(
            servers = listOf(
                ServerConfig(
                    id = "srv-1",
                    name = "Home Emby",
                    baseUrl = "https://home.emby.local:8920",
                    username = "demo_user",
                    password = "s3cr3t-password",
                    accessToken = "tok-abc",
                    userId = "user-42",
                    customUserAgent = "CustomPlayer/2.0",
                    customHeaders = mapOf("X-Custom" to "val1")
                )
            ),
            activeServerId = "srv-1",
            tmdbApiKey = "tmdb-secret-key",
            aiBaseUrl = "https://api.example.ai/v1",
            aiModel = "gpt-4o-mini",
            aiApiKey = "sk-test-ai-key",
            defaultUserAgent = "CustomPlayer/2.0"
        )

        store.saveConfig(config)
        val loaded = store.loadConfig()

        assertEquals(config, loaded)
    }

    @Test
    fun `handMicrogesturesEnabled defaults to true including legacy json and roundtrips updates`() {
        val storage = InMemoryKeyValueStorage()
        val store = EncryptedConfigStore(storage)

        // Fresh default is true
        assertTrue(store.loadConfig().handMicrogesturesEnabled)

        // Legacy JSON missing handMicrogesturesEnabled still defaults to true
        storage.putString(EncryptedConfigStore.CONFIG_STORAGE_KEY, """{"servers":[]}""")
        assertTrue(store.loadConfig().handMicrogesturesEnabled)

        // Persist false and verify roundtrip
        val disabled = store.updateConfig { it.copy(handMicrogesturesEnabled = false) }
        assertEquals(false, disabled.handMicrogesturesEnabled)
        assertEquals(false, store.loadConfig().handMicrogesturesEnabled)

        // Re-enable and verify roundtrip
        val enabled = store.updateConfig { it.copy(handMicrogesturesEnabled = true) }
        assertEquals(true, enabled.handMicrogesturesEnabled)
        assertEquals(true, store.loadConfig().handMicrogesturesEnabled)
    }

    @Test
    fun `hideControllersDuringPlayback defaults to false including legacy json and roundtrips updates`() {
        val storage = InMemoryKeyValueStorage()
        val store = EncryptedConfigStore(storage)

        // Fresh default is false
        assertEquals(false, store.loadConfig().hideControllersDuringPlayback)

        // Legacy JSON missing hideControllersDuringPlayback still defaults to false
        storage.putString(EncryptedConfigStore.CONFIG_STORAGE_KEY, """{"servers":[]}""")
        assertEquals(false, store.loadConfig().hideControllersDuringPlayback)

        // Persist true and verify roundtrip
        val enabled = store.updateConfig { it.copy(hideControllersDuringPlayback = true) }
        assertEquals(true, enabled.hideControllersDuringPlayback)
        assertEquals(true, store.loadConfig().hideControllersDuringPlayback)

        // Disable again and verify roundtrip
        val disabled = store.updateConfig { it.copy(hideControllersDuringPlayback = false) }
        assertEquals(false, disabled.hideControllersDuringPlayback)
        assertEquals(false, store.loadConfig().hideControllersDuringPlayback)
    }

    @Test
    fun `vrAutofocusConfig defaults to disabled standard including legacy json and roundtrips updates`() {
        val storage = InMemoryKeyValueStorage()
        val store = EncryptedConfigStore(storage)

        // Fresh default is disabled + STANDARD + debugOverlayEnabled=false
        assertEquals(
            VrAutofocusConfig(
                enabled = false,
                strength = VrAutofocusStrength.STANDARD,
                debugOverlayEnabled = false
            ),
            store.loadConfig().vrAutofocusConfig
        )

        // Legacy JSON missing vrAutofocusConfig still defaults cleanly
        storage.putString(EncryptedConfigStore.CONFIG_STORAGE_KEY, """{"servers":[]}""")
        assertEquals(
            VrAutofocusConfig(
                enabled = false,
                strength = VrAutofocusStrength.STANDARD,
                debugOverlayEnabled = false
            ),
            store.loadConfig().vrAutofocusConfig
        )

        // Legacy v1 JSON containing vrAutofocusConfig without debugOverlayEnabled defaults debugOverlayEnabled to false
        storage.putString(
            EncryptedConfigStore.CONFIG_STORAGE_KEY,
            """{"servers":[],"vrAutofocusConfig":{"enabled":true,"strength":"STRONG"}}"""
        )
        assertEquals(
            VrAutofocusConfig(
                enabled = true,
                strength = VrAutofocusStrength.STRONG,
                debugOverlayEnabled = false
            ),
            store.loadConfig().vrAutofocusConfig
        )

        // Persist enabled + STRONG + debugOverlayEnabled=true and verify roundtrip
        val strongCfg = VrAutofocusConfig(
            enabled = true,
            strength = VrAutofocusStrength.STRONG,
            debugOverlayEnabled = true
        )
        val savedStrong = store.updateConfig { it.copy(vrAutofocusConfig = strongCfg) }
        assertEquals(strongCfg, savedStrong.vrAutofocusConfig)
        assertEquals(strongCfg, store.loadConfig().vrAutofocusConfig)

        // Switch strength to SOFT while keeping debugOverlayEnabled=true and verify roundtrip
        val softCfg = VrAutofocusConfig(
            enabled = true,
            strength = VrAutofocusStrength.SOFT,
            debugOverlayEnabled = true
        )
        val savedSoft = store.updateConfig { it.copy(vrAutofocusConfig = softCfg) }
        assertEquals(softCfg, savedSoft.vrAutofocusConfig)
        assertEquals(softCfg, store.loadConfig().vrAutofocusConfig)

        // Disable autofocus and debug overlay while retaining selected strength
        val disabledSoft = VrAutofocusConfig(
            enabled = false,
            strength = VrAutofocusStrength.SOFT,
            debugOverlayEnabled = false
        )
        val savedDisabled = store.updateConfig { it.copy(vrAutofocusConfig = disabledSoft) }
        assertEquals(disabledSoft, savedDisabled.vrAutofocusConfig)
        assertEquals(disabledSoft, store.loadConfig().vrAutofocusConfig)
    }

    @Test
    fun `upsertServer setActiveServer and removeServer manage active selection cleanly`() {
        val store = EncryptedConfigStore(InMemoryKeyValueStorage())

        val srv1 = ServerConfig(
            id = "srv-1",
            name = "Primary",
            baseUrl = "https://one.example.com:8096",
            username = "alice"
        )
        val srv2 = ServerConfig(
            id = "srv-2",
            name = "Backup",
            baseUrl = "https://two.example.com:8096",
            username = "bob"
        )

        val afterFirst = store.upsertServer(srv1)
        assertEquals(1, afterFirst.servers.size)
        assertEquals("srv-1", afterFirst.activeServerId)

        val afterSecond = store.upsertServer(srv2)
        assertEquals(2, afterSecond.servers.size)
        assertEquals("srv-1", afterSecond.activeServerId)

        // Update existing server in place
        val updatedSrv1 = srv1.copy(name = "Primary Updated", accessToken = "new-token")
        val afterUpdate = store.upsertServer(updatedSrv1)
        assertEquals(2, afterUpdate.servers.size)
        assertEquals("Primary Updated", afterUpdate.servers.first { it.id == "srv-1" }.name)
        assertEquals("new-token", afterUpdate.servers.first { it.id == "srv-1" }.accessToken)

        // Switch active server
        val afterSwitch = store.setActiveServer("srv-2")
        assertEquals("srv-2", afterSwitch.activeServerId)

        // Remove active server -> falls back to remaining server
        val afterRemoveActive = store.removeServer("srv-2")
        assertEquals(1, afterRemoveActive.servers.size)
        assertEquals("srv-1", afterRemoveActive.activeServerId)

        // Remove last server -> activeServerId becomes null
        val afterRemoveLast = store.removeServer("srv-1")
        assertTrue(afterRemoveLast.servers.isEmpty())
        assertNull(afterRemoveLast.activeServerId)
    }

    @Test
    fun `aes gcm cipher encrypts with random 12-byte IV and roundtrips UTF-8 secrets`() {
        val keyGen = KeyGenerator.getInstance("AES").apply { init(256) }
        val secretKey = keyGen.generateKey()
        val plaintext = """{"password":"p@ssw0rd-中文","token":"abc123"}"""

        val cipher1 = AndroidKeystoreCipher.encryptWithKey(plaintext, secretKey)
        val cipher2 = AndroidKeystoreCipher.encryptWithKey(plaintext, secretKey)

        // Random IV ensures distinct ciphertexts for identical plaintext
        assertNotEquals(cipher1, cipher2)

        val decodedBytes = Base64.getDecoder().decode(cipher1)
        assertTrue(decodedBytes.size > AndroidKeystoreCipher.IV_LENGTH_BYTES + 16)

        assertEquals(plaintext, AndroidKeystoreCipher.decryptWithKey(cipher1, secretKey))
        assertEquals(plaintext, AndroidKeystoreCipher.decryptWithKey(cipher2, secretKey))
    }

    @Test
    fun `updateConfig atomically transforms config under lock without losing concurrent updates`() {
        val store = EncryptedConfigStore(InMemoryKeyValueStorage())
        val initial = store.updateConfig { current ->
            current.copy(tmdbApiKey = "initial-tmdb-key")
        }
        assertEquals("initial-tmdb-key", initial.tmdbApiKey)
        assertEquals("initial-tmdb-key", store.loadConfig().tmdbApiKey)

        val workerCount = 12
        val executor = Executors.newFixedThreadPool(workerCount)
        val startGate = CountDownLatch(1)
        val doneGate = CountDownLatch(workerCount)
        try {
            for (idx in 1..workerCount) {
                executor.submit {
                    try {
                        startGate.await(5, TimeUnit.SECONDS)
                        store.updateConfig { cfg ->
                            Thread.yield()
                            val srv = ServerConfig(
                                id = "srv-$idx",
                                name = "Server $idx",
                                baseUrl = "https://srv$idx.example.com:8096"
                            )
                            cfg.copy(servers = cfg.servers + srv)
                        }
                    } finally {
                        doneGate.countDown()
                    }
                }
            }
            startGate.countDown()
            assertTrue("Concurrent updateConfig tasks timed out", doneGate.await(10, TimeUnit.SECONDS))
        } finally {
            executor.shutdownNow()
        }

        val finalConfig = store.loadConfig()
        assertEquals("initial-tmdb-key", finalConfig.tmdbApiKey)
        assertEquals(workerCount, finalConfig.servers.size)
        assertEquals(
            (1..workerCount).map { "srv-$it" }.toSet(),
            finalConfig.servers.map { it.id }.toSet()
        )
    }

    @Test
    fun `transient decrypt failure protects existing stored config from being overwritten`() {
        val backing = linkedMapOf<String, String>()
        var failDecrypt = false
        val storage = object : KeyValueStorage {
            override fun getString(key: String): String? {
                val raw = backing[key] ?: return null
                if (failDecrypt) {
                    throw StorageDecryptException("Simulated transient AndroidKeyStore failure")
                }
                return raw
            }

            override fun putString(key: String, value: String) {
                backing[key] = value
            }
        }

        val initialStore = EncryptedConfigStore(storage)
        initialStore.saveConfig(
            AppSecretsConfig(
                servers = listOf(
                    ServerConfig(
                        id = "srv-intact",
                        name = "家庭 Emby",
                        baseUrl = "http://192.168.1.50:8096",
                        username = "owner"
                    )
                ),
                activeServerId = "srv-intact",
                tmdbApiKey = "keep-this-tmdb-key"
            )
        )

        // 模拟冷启动遇到瞬时 Keystore 解密失败
        failDecrypt = true
        val coldStore = EncryptedConfigStore(storage)
        val duringOutage = coldStore.loadConfig()
        assertTrue(duringOutage.servers.isEmpty())
        assertTrue(coldStore.isDecryptFailureActive)

        // 解密失败期间触发局部更新与空白保存，均不得覆盖原有密文
        coldStore.updateConfig { it.copy(hideControllersDuringPlayback = true) }
        coldStore.setActiveServer("")
        coldStore.saveConfig(AppSecretsConfig())

        // Keystore 恢复后应能完整读取原有服务器与密钥
        failDecrypt = false
        val recovered = coldStore.loadConfig()
        assertFalse(coldStore.isDecryptFailureActive)
        assertEquals(1, recovered.servers.size)
        assertEquals("srv-intact", recovered.activeServerId)
        assertEquals("keep-this-tmdb-key", recovered.tmdbApiKey)

        // 已成功加载后再发生瞬时解密失败，应返回最近一次有效配置缓存
        failDecrypt = true
        val cachedFallback = coldStore.loadConfig()
        assertEquals("srv-intact", cachedFallback.activeServerId)
        assertEquals("keep-this-tmdb-key", cachedFallback.tmdbApiKey)
    }

    @Test
    fun `updateConfig and loadConfig reuse in-memory cache when raw ciphertext snapshot is unchanged and invalidate on external edit`() {
        val rawCipherMap = linkedMapOf<String, String>()
        val decryptCount = intArrayOf(0)
        var version = 0
        val encryptedLikeStorage = object : KeyValueStorage {
            override fun peekRawValue(key: String): String? = rawCipherMap[key]

            override fun getString(key: String): String? {
                val raw = rawCipherMap[key] ?: return null
                decryptCount[0]++
                return raw.substringAfter("::")
            }

            override fun putString(key: String, value: String) {
                version++
                rawCipherMap[key] = "iv$version::$value"
            }
        }

        val store = EncryptedConfigStore(encryptedLikeStorage)
        store.saveConfig(AppSecretsConfig(tmdbApiKey = "k-1"))
        assertEquals(0, decryptCount[0])

        // 连续读取与更新在密文未遭外部修改时应直接命中内存缓存，0 次 Keystore 解密
        assertEquals("k-1", store.loadConfig().tmdbApiKey)
        assertEquals(0, decryptCount[0])

        store.updateConfig { it.copy(aiModel = "gpt-4o-mini") }
        store.updateConfig { it.copy(hideControllersDuringPlayback = true) }
        assertEquals(0, decryptCount[0])
        assertEquals(true, store.loadConfig().hideControllersDuringPlayback)
        assertEquals(0, decryptCount[0])

        // 模拟外部进程/备份恢复直接替换底层密文：缓存必须自动失效并重新解密加载
        rawCipherMap[EncryptedConfigStore.CONFIG_STORAGE_KEY] =
            """iv999::{"servers":[],"tmdbApiKey":"external-key"}"""
        val reloaded = store.loadConfig()
        assertEquals(1, decryptCount[0])
        assertEquals("external-key", reloaded.tmdbApiKey)

        // 重新加载后再次命中缓存，不再重复解密
        val updatedAfterReload = store.updateConfig { it.copy(aiApiKey = "ai-key-2") }
        assertEquals(1, decryptCount[0])
        assertEquals("external-key", updatedAfterReload.tmdbApiKey)
        assertEquals("ai-key-2", updatedAfterReload.aiApiKey)
    }
}
