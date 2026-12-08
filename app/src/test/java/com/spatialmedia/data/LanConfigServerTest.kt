package com.spatialmedia.data.security

import com.spatialmedia.domain.AppSecretsConfig
import com.spatialmedia.domain.ServerConfig
import com.spatialmedia.domain.SourceType
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class LanConfigServerTest {

    private class InMemoryStorage : KeyValueStorage {
        private val data = linkedMapOf<String, String>()
        override fun getString(key: String): String? = data[key]
        override fun putString(key: String, value: String) {
            data[key] = value
        }
    }

    private lateinit var store: EncryptedConfigStore
    private lateinit var logger: RedactingDiagnosticLogger
    private lateinit var server: LanConfigServer
    private lateinit var client: OkHttpClient
    private val savedCallbackConfig = AtomicReference<AppSecretsConfig?>()
    private lateinit var callbackLatch: CountDownLatch
    private var boundPort: Int = -1

    @Before
    fun setUp() {
        store = EncryptedConfigStore(InMemoryStorage())
        logger = RedactingDiagnosticLogger()
        callbackLatch = CountDownLatch(1)
        server = LanConfigServer(
            configStore = store,
            port = 0,
            logger = logger,
            onConfigSaved = { cfg ->
                savedCallbackConfig.set(cfg)
                callbackLatch.countDown()
            }
        )
        boundPort = server.start()
        assertTrue("Expected valid ephemeral port", boundPort > 0)
        client = OkHttpClient.Builder().build()
    }

    @After
    fun tearDown() {
        server.stop()
    }

    @Test
    fun `get root serves HTML5 config UI and health endpoint returns 200`() {
        val healthReq = Request.Builder()
            .url("http://127.0.0.1:$boundPort/api/health")
            .get()
            .build()
        client.newCall(healthReq).execute().use { resp ->
            assertEquals(200, resp.code)
            assertTrue(resp.body?.string().orEmpty().contains("ok"))
        }

        val pageReq = Request.Builder()
            .url("http://127.0.0.1:$boundPort/")
            .get()
            .build()
        client.newCall(pageReq).execute().use { resp ->
            assertEquals(200, resp.code)
            assertTrue(resp.header("Content-Type").orEmpty().contains("text/html"))
            val html = resp.body?.string().orEmpty()
            assertTrue(html.contains("SpatialCinemaVR"))
            assertTrue(html.contains("baseUrl"))
            assertTrue(html.contains("customUserAgent"))
            assertTrue(html.contains("tmdbApiKey"))
            assertTrue(html.contains("aiApiKey"))
        }
    }

    @Test
    fun `post json config updates AppConfigStore with server custom UA and TMDB AI keys`() {
        val jsonBody = """
            {
              "serverName": "Quest Media Vault",
              "baseUrl": "https://vault.emby.example:8920/",
              "username": "cinema_user",
              "password": "ultra-secret-password",
              "customUserAgent": "SpatialQuest/1.2 (HorizonOS)",
              "tmdbApiKey": "tmdb-key-999",
              "aiBaseUrl": "https://ai.gateway.example/v1",
              "aiModel": "gemini-2.5-flash",
              "aiApiKey": "ai-secret-key-888"
            }
        """.trimIndent()

        val request = Request.Builder()
            .url("http://127.0.0.1:$boundPort/api/config")
            .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        client.newCall(request).execute().use { resp ->
            assertEquals(200, resp.code)
            val body = resp.body?.string().orEmpty()
            assertTrue(body.contains("\"ok\":true"))
        }

        assertTrue("onConfigSaved callback should fire", callbackLatch.await(3, TimeUnit.SECONDS))
        assertNotNull(savedCallbackConfig.get())

        val loaded = store.loadConfig()
        assertEquals(1, loaded.servers.size)
        val savedServer = loaded.servers.first()
        assertEquals(savedServer.id, loaded.activeServerId)
        assertEquals("Quest Media Vault", savedServer.name)
        assertEquals("https://vault.emby.example:8920", savedServer.baseUrl)
        assertEquals("cinema_user", savedServer.username)
        assertEquals("ultra-secret-password", savedServer.password)
        assertEquals("SpatialQuest/1.2 (HorizonOS)", savedServer.customUserAgent)

        assertEquals("tmdb-key-999", loaded.tmdbApiKey)
        assertEquals("https://ai.gateway.example/v1", loaded.aiBaseUrl)
        assertEquals("gemini-2.5-flash", loaded.aiModel)
        assertEquals("ai-secret-key-888", loaded.aiApiKey)
        assertEquals("SpatialQuest/1.2 (HorizonOS)", loaded.defaultUserAgent)
    }

    @Test
    fun `post form urlencoded config updates AppConfigStore`() {
        val formBody = FormBody.Builder()
            .add("serverName", "Form Emby")
            .add("baseUrl", "http://192.168.1.99:8096")
            .add("username", "form_user")
            .add("password", "form_pass")
            .add("customUserAgent", "FormUA/3.0")
            .add("tmdbApiKey", "tmdb-form-key")
            .build()

        val request = Request.Builder()
            .url("http://127.0.0.1:$boundPort/api/config")
            .post(formBody)
            .build()

        client.newCall(request).execute().use { resp ->
            assertEquals(200, resp.code)
            assertTrue(resp.body?.string().orEmpty().contains("\"ok\":true"))
        }

        val loaded = store.loadConfig()
        assertEquals(1, loaded.servers.size)
        assertEquals("Form Emby", loaded.servers[0].name)
        assertEquals("http://192.168.1.99:8096", loaded.servers[0].baseUrl)
        assertEquals("FormUA/3.0", loaded.servers[0].customUserAgent)
        assertEquals(SourceType.EMBY, loaded.servers[0].type)
        assertEquals("tmdb-form-key", loaded.tmdbApiKey)
    }

    @Test
    fun `post json config supports WebDAV source type`() {
        val jsonBody = """
            {
              "sourceType": "WEBDAV",
              "serverName": "NAS WebDAV",
              "baseUrl": "http://192.168.1.88:5244/dav/",
              "username": "dav_user",
              "password": "dav_password",
              "customUserAgent": "SpatialWebDAV/1.0"
            }
        """.trimIndent()

        val request = Request.Builder()
            .url("http://127.0.0.1:$boundPort/api/config")
            .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        client.newCall(request).execute().use { resp ->
            assertEquals(200, resp.code)
            assertTrue(resp.body?.string().orEmpty().contains("\"ok\":true"))
        }

        val loaded = store.loadConfig()
        assertEquals(1, loaded.servers.size)
        val saved = loaded.servers.first()
        assertEquals(SourceType.WEBDAV, saved.type)
        assertEquals("NAS WebDAV", saved.name)
        assertEquals("http://192.168.1.88:5244/dav", saved.baseUrl)
        assertEquals("dav_user", saved.username)
        assertEquals("dav_password", saved.password)
    }

    @Test
    fun `resubmitting same WebDAV URL preserves existing favoriteDirs and server id`() {
        val original = ServerConfig(
            id = "webdav-existing-1",
            name = "老 NAS",
            type = SourceType.WEBDAV,
            baseUrl = "http://192.168.1.88:5244/dav",
            username = "old_user",
            password = "old_password",
            favoriteDirs = listOf("/电影", "/VR精选"),
            pinnedDirs = listOf("/临时下载", "/原盘直通"),
            webDavScanPolicy = com.spatialmedia.domain.WebDavScanPolicy.MANUAL_ONLY
        )
        store.upsertServer(original)
        store.setActiveServer(original.id)

        val resubmittedJson = """
            {
              "sourceType": "WEBDAV",
              "serverName": "升级版 NAS",
              "baseUrl": "http://192.168.1.88:5244/dav/",
              "username": "new_user",
              "password": "new_password"
            }
        """.trimIndent()

        val request = Request.Builder()
            .url("http://127.0.0.1:$boundPort/api/config")
            .post(resubmittedJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        client.newCall(request).execute().use { resp ->
            assertEquals(200, resp.code)
            val body = resp.body?.string().orEmpty()
            assertTrue(body.contains("\"ok\":true"))
            assertTrue(body.contains("当前已保存 1 个片源"))
        }

        val loaded = store.loadConfig()
        assertEquals(1, loaded.servers.size)
        val updated = loaded.servers.first()
        assertEquals("webdav-existing-1", updated.id)
        assertEquals("升级版 NAS", updated.name)
        assertEquals("new_user", updated.username)
        assertEquals("new_password", updated.password)
        assertEquals(
            "重填同一 WebDAV URL 时必须完整保留原有 favoriteDirs",
            listOf("/电影", "/VR精选"),
            updated.favoriteDirs
        )
        assertEquals(
            "重填同一 WebDAV URL 时必须完整保留原有 pinnedDirs",
            listOf("/临时下载", "/原盘直通"),
            updated.pinnedDirs
        )
        assertEquals(
            "重填同一 WebDAV URL 时必须完整保留原有 webDavScanPolicy",
            com.spatialmedia.domain.WebDavScanPolicy.MANUAL_ONLY,
            updated.webDavScanPolicy
        )
    }

    @Test
    fun `get root shows redacted summary counts without leaking any URL, credentials, or API keys`() {
        // 1. 初始空配置摘要
        val emptyPageReq = Request.Builder().url("http://127.0.0.1:$boundPort/").get().build()
        client.newCall(emptyPageReq).execute().use { resp ->
            assertEquals(200, resp.code)
            val html = resp.body?.string().orEmpty()
            assertTrue(html.contains("当前已保存 0 个片源 · TMDB 未配置 · AI 未配置"))
        }

        // 2. 写入 2 个敏感服务器 + TMDB Key（不配置 AI）
        store.upsertServer(
            ServerConfig(
                id = "srv-emby-secret",
                name = "PrivateEmbyHome",
                type = SourceType.EMBY,
                baseUrl = "https://secret-emby-host.internal:8920",
                username = "secret_emby_user",
                password = "secret_emby_password"
            )
        )
        store.upsertServer(
            ServerConfig(
                id = "srv-dav-secret",
                name = "PrivateWebDavBox",
                type = SourceType.WEBDAV,
                baseUrl = "https://secret-dav-host.internal/dav",
                username = "secret_dav_user",
                password = "secret_dav_password",
                favoriteDirs = listOf("/PrivateMovies")
            )
        )
        val cfg = store.loadConfig().copy(
            tmdbApiKey = "tmdb-super-secret-token-777",
            aiApiKey = ""
        )
        store.saveConfig(cfg)

        // 3. 验证页面顶部脱敏摘要正确，且 Zero-Leak 绝不泄露任何原文
        val populatedPageReq = Request.Builder().url("http://127.0.0.1:$boundPort/").get().build()
        client.newCall(populatedPageReq).execute().use { resp ->
            assertEquals(200, resp.code)
            val html = resp.body?.string().orEmpty()
            assertTrue(html.contains("当前已保存 2 个片源 · TMDB 已配置 · AI 未配置"))
            assertFalse(html.contains("secret-emby-host.internal"))
            assertFalse(html.contains("secret-dav-host.internal"))
            assertFalse(html.contains("PrivateEmbyHome"))
            assertFalse(html.contains("PrivateWebDavBox"))
            assertFalse(html.contains("secret_emby_user"))
            assertFalse(html.contains("secret_emby_password"))
            assertFalse(html.contains("secret_dav_user"))
            assertFalse(html.contains("secret_dav_password"))
            assertFalse(html.contains("tmdb-super-secret-token-777"))
            assertFalse(html.contains("/PrivateMovies"))
        }
    }
}
