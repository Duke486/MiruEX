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
import java.net.Socket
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

    private fun fetchSessionCsrfToken(port: Int = boundPort): String {
        val pageReq = Request.Builder().url("http://127.0.0.1:$port/").get().build()
        return client.newCall(pageReq).execute().use { resp ->
            assertEquals(200, resp.code)
            val html = resp.body?.string().orEmpty()
            val tokenMatch = Regex("""name="csrfToken"\s+type="hidden"\s+value="([0-9a-f]+)"""")
                .find(html)
            assertNotNull("HTML config page must embed session CSRF token", tokenMatch)
            tokenMatch!!.groupValues[1]
        }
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
            assertTrue(html.contains("MiruEX"))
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

        val csrfToken = fetchSessionCsrfToken()
        val request = Request.Builder()
            .url("http://127.0.0.1:$boundPort/api/config")
            .header("X-MiruEX-Token", csrfToken)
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
        val csrfToken = fetchSessionCsrfToken()
        val formBody = FormBody.Builder()
            .add("csrfToken", csrfToken)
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

        val csrfToken = fetchSessionCsrfToken()
        val request = Request.Builder()
            .url("http://127.0.0.1:$boundPort/api/config")
            .header("X-MiruEX-Token", csrfToken)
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

        val csrfToken = fetchSessionCsrfToken()
        val request = Request.Builder()
            .url("http://127.0.0.1:$boundPort/api/config")
            .header("X-MiruEX-Token", csrfToken)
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

    @Test
    fun `cross-origin and missing-token browser requests are rejected with 403 and wildcard CORS is removed`() {
        val pageReq = Request.Builder().url("http://127.0.0.1:$boundPort/").get().build()
        val csrfToken = client.newCall(pageReq).execute().use { resp ->
            assertEquals(200, resp.code)
            assertEquals(null, resp.header("Access-Control-Allow-Origin"))
            val html = resp.body?.string().orEmpty()
            val tokenMatch = Regex("""name="csrfToken"\s+type="hidden"\s+value="([0-9a-f]+)"""")
                .find(html)
            assertNotNull("HTML config page must embed session CSRF token", tokenMatch)
            tokenMatch!!.groupValues[1]
        }

        val payload = """{"tmdbApiKey":"should-not-save"}"""
        val jsonMedia = "application/json; charset=utf-8".toMediaType()

        // 1. 跨源 Origin 被拦截
        val crossOriginReq = Request.Builder()
            .url("http://127.0.0.1:$boundPort/api/config")
            .header("Origin", "https://evil.example")
            .header("X-MiruEX-Token", csrfToken)
            .post(payload.toRequestBody(jsonMedia))
            .build()
        client.newCall(crossOriginReq).execute().use { resp ->
            assertEquals(403, resp.code)
            assertEquals(null, resp.header("Access-Control-Allow-Origin"))
        }

        // 2. Sec-Fetch-Site: cross-site 被拦截
        val crossSiteReq = Request.Builder()
            .url("http://127.0.0.1:$boundPort/api/config")
            .header("Sec-Fetch-Site", "cross-site")
            .header("X-MiruEX-Token", csrfToken)
            .post(payload.toRequestBody(jsonMedia))
            .build()
        client.newCall(crossSiteReq).execute().use { resp ->
            assertEquals(403, resp.code)
        }

        // 3. 跨站 Referer（无 Origin）被拦截
        val crossRefererReq = Request.Builder()
            .url("http://127.0.0.1:$boundPort/api/config")
            .header("Referer", "http://attacker.local/csrf.html")
            .header("X-MiruEX-Token", csrfToken)
            .post(payload.toRequestBody(jsonMedia))
            .build()
        client.newCall(crossRefererReq).execute().use { resp ->
            assertEquals(403, resp.code)
        }

        // 4. 同源浏览器请求缺少 CSRF Token 被拦截
        val missingTokenReq = Request.Builder()
            .url("http://127.0.0.1:$boundPort/api/config")
            .header("Origin", "http://127.0.0.1:$boundPort")
            .header("Sec-Fetch-Site", "same-origin")
            .post(payload.toRequestBody(jsonMedia))
            .build()
        client.newCall(missingTokenReq).execute().use { resp ->
            assertEquals(403, resp.code)
        }
        assertEquals("", store.loadConfig().tmdbApiKey)

        // 5. 同源且携带有效 X-MiruEX-Token 成功保存
        val validBrowserReq = Request.Builder()
            .url("http://127.0.0.1:$boundPort/api/config")
            .header("Origin", "http://127.0.0.1:$boundPort")
            .header("Sec-Fetch-Site", "same-origin")
            .header("X-MiruEX-Token", csrfToken)
            .post("""{"tmdbApiKey":"valid-browser-tmdb"}""".toRequestBody(jsonMedia))
            .build()
        client.newCall(validBrowserReq).execute().use { resp ->
            assertEquals(200, resp.code)
            assertTrue(resp.body?.string().orEmpty().contains("\"ok\":true"))
        }
        assertEquals("valid-browser-tmdb", store.loadConfig().tmdbApiKey)
    }

    @Test
    fun `resubmitting locked Emby server preserves isLocked and clears stale accessToken on credential change`() {
        val original = ServerConfig(
            id = "emby-locked-1",
            name = "私人 Emby",
            type = SourceType.EMBY,
            baseUrl = "http://192.168.1.60:8096",
            username = "alice",
            password = "old-password",
            accessToken = "stale-access-token",
            userId = "user-alice-1",
            isLocked = true
        )
        store.upsertServer(original)

        // 仅修改名称、不改凭据：应保留 isLocked 与原 accessToken/userId
        val renameOnlyJson = """
            {
              "sourceType": "EMBY",
              "serverName": "私人 Emby 新名",
              "baseUrl": "http://192.168.1.60:8096/"
            }
        """.trimIndent()
        val csrfToken = fetchSessionCsrfToken()
        val renameReq = Request.Builder()
            .url("http://127.0.0.1:$boundPort/api/config")
            .header("X-MiruEX-Token", csrfToken)
            .post(renameOnlyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        client.newCall(renameReq).execute().use { resp ->
            assertEquals(200, resp.code)
        }
        val afterRename = store.loadConfig().servers.first()
        assertTrue("Privacy lock must be preserved on LAN resubmit", afterRename.isLocked)
        assertEquals("stale-access-token", afterRename.accessToken)
        assertEquals("user-alice-1", afterRename.userId)

        // 修改密码：必须保留 isLocked，同时清空旧的 accessToken 与 userId
        val changePwdJson = """
            {
              "sourceType": "EMBY",
              "baseUrl": "http://192.168.1.60:8096",
              "username": "alice",
              "password": "new-password"
            }
        """.trimIndent()
        val changePwdReq = Request.Builder()
            .url("http://127.0.0.1:$boundPort/api/config")
            .header("X-MiruEX-Token", csrfToken)
            .post(changePwdJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        client.newCall(changePwdReq).execute().use { resp ->
            assertEquals(200, resp.code)
        }
        val afterPwdChange = store.loadConfig().servers.first()
        assertTrue("Privacy lock must still be preserved after password update", afterPwdChange.isLocked)
        assertEquals("", afterPwdChange.accessToken)
        assertEquals("", afterPwdChange.userId)
        assertEquals("new-password", afterPwdChange.password)
    }

    @Test
    fun `submitting keys without baseUrl or customUserAgent preserves existing defaultUserAgent`() {
        store.updateConfig { it.copy(defaultUserAgent = "CustomSpatialUA/4.2") }

        val csrfToken = fetchSessionCsrfToken()
        val keysOnlyJson = """{"tmdbApiKey":"tmdb-only-key"}"""
        val req = Request.Builder()
            .url("http://127.0.0.1:$boundPort/api/config")
            .header("X-MiruEX-Token", csrfToken)
            .post(keysOnlyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        client.newCall(req).execute().use { resp ->
            assertEquals(200, resp.code)
        }

        val loaded = store.loadConfig()
        assertEquals("tmdb-only-key", loaded.tmdbApiKey)
        assertEquals("CustomSpatialUA/4.2", loaded.defaultUserAgent)
    }

    @Test
    fun `oversized headers return 431, oversized body returns 413, and idle disconnects keep server healthy`() {
        // 1. 模拟浏览器空闲预连接直接断开
        Socket("127.0.0.1", boundPort).use { /* close immediately without sending bytes */ }

        // 2. 超大请求头返回 431
        Socket("127.0.0.1", boundPort).use { sock ->
            sock.soTimeout = 3000
            val out = sock.getOutputStream()
            val hugeHeader = "GET / HTTP/1.1\r\nHost: 127.0.0.1:$boundPort\r\nX-Pad: " +
                "A".repeat(18 * 1024) + "\r\n\r\n"
            out.write(hugeHeader.toByteArray(Charsets.US_ASCII))
            out.flush()
            val statusLine = sock.getInputStream().bufferedReader().readLine().orEmpty()
            assertTrue("Expected 431 response, got: $statusLine", statusLine.contains("431"))
        }

        // 3. 超大 Content-Length 返回 413
        Socket("127.0.0.1", boundPort).use { sock ->
            sock.soTimeout = 3000
            val out = sock.getOutputStream()
            val req = "POST /api/config HTTP/1.1\r\nHost: 127.0.0.1:$boundPort\r\n" +
                "Content-Length: 300000\r\n\r\n"
            out.write(req.toByteArray(Charsets.US_ASCII))
            out.flush()
            val statusLine = sock.getInputStream().bufferedReader().readLine().orEmpty()
            assertTrue("Expected 413 response, got: $statusLine", statusLine.contains("413"))
        }

        // 4. 确认服务端仍健康响应
        val healthReq = Request.Builder().url("http://127.0.0.1:$boundPort/api/health").get().build()
        client.newCall(healthReq).execute().use { resp ->
            assertEquals(200, resp.code)
        }
    }

    @Test
    fun `non-browser POST without csrfToken is rejected with 403 and locked source cannot be overwritten while locked`() {
        val jsonMedia = "application/json; charset=utf-8".toMediaType()
        // 1. 不携带任何浏览器头且缺失 CSRF Token 时必须被拒绝
        val bareReq = Request.Builder()
            .url("http://127.0.0.1:$boundPort/api/config")
            .post("""{"tmdbApiKey":"unauthorized-key"}""".toRequestBody(jsonMedia))
            .build()
        client.newCall(bareReq).execute().use { resp ->
            assertEquals(403, resp.code)
        }
        assertEquals("", store.loadConfig().tmdbApiKey)

        // 2. 当隐私锁未解锁时，局域网导入不得覆盖已上锁服务器配置
        val lockedServer = ServerConfig(
            id = "emby-locked-guard",
            name = "已锁私密库",
            type = SourceType.EMBY,
            baseUrl = "http://192.168.1.70:8096",
            username = "owner",
            password = "original-password",
            isLocked = true
        )
        store.upsertServer(lockedServer)

        val guardedServer = LanConfigServer(
            configStore = store,
            port = 0,
            logger = logger,
            isPrivacyUnlockedProvider = { false }
        )
        val guardedPort = guardedServer.start()
        try {
            val guardedToken = fetchSessionCsrfToken(guardedPort)
            val overwriteReq = Request.Builder()
                .url("http://127.0.0.1:$guardedPort/api/config")
                .header("X-MiruEX-Token", guardedToken)
                .post(
                    """{"sourceType":"EMBY","baseUrl":"http://192.168.1.70:8096","password":"tampered"}"""
                        .toRequestBody(jsonMedia)
                )
                .build()
            client.newCall(overwriteReq).execute().use { resp ->
                assertEquals(403, resp.code)
            }
            assertEquals("original-password", store.loadConfig().servers.first { it.id == "emby-locked-guard" }.password)
        } finally {
            guardedServer.stop()
        }
    }
}
