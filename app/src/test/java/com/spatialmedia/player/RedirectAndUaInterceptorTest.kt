package com.spatialmedia.player

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.spatialmedia.domain.DiagnosticLogger
import com.spatialmedia.player.RedirectAndUaOkHttpFactory.toAuthority
import okhttp3.Call
import okhttp3.Connection
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class RedirectAndUaInterceptorTest {

    private lateinit var originServer: MockWebServer
    private lateinit var cdnServer: MockWebServer

    private class RecordingLogger : DiagnosticLogger {
        val entries = mutableListOf<String>()

        override fun log(tag: String, message: String, throwable: Throwable?) {
            entries.add("[$tag] $message")
        }

        override fun exportRedactedReport(): String = entries.joinToString("\n")

        override fun clear() {
            entries.clear()
        }
    }

    @Before
    fun setUp() {
        originServer = MockWebServer()
        cdnServer = MockWebServer()
        originServer.start()
        cdnServer.start()
    }

    @After
    fun tearDown() {
        originServer.shutdown()
        cdnServer.shutdown()
    }

    @Test
    fun `cross-origin 302 strips sensitive auth headers while preserving User-Agent Range and Referer`() {
        val customUa = "Custom115Player/2.5 (Quest3)"
        val secretEmbyToken = "emby-secret-token-xyz"
        val secretAuth = "Bearer top-secret-bearer"
        val secretMediaBrowserToken = "mb-secret-token"
        val secretEmbyAuth = "MediaBrowser Client=\"Spatial\", Token=\"emby-secret\""
        val secretCookie = "session=supersecret"
        val customReferer = "https://referer.example.test/player"
        val logger = RecordingLogger()

        val cdnUrl = cdnServer.url("/cdn/video.mp4").toString()
        val originUrl = originServer.url("/Videos/42/stream?static=true").toString()

        originServer.enqueue(
            MockResponse()
                .setResponseCode(302)
                .addHeader("Location", cdnUrl)
        )
        cdnServer.enqueue(
            MockResponse()
                .setResponseCode(206)
                .addHeader("Content-Range", "bytes 0-15/1024")
                .setBody("0123456789abcdef")
        )

        val client = RedirectAndUaOkHttpFactory.createClient(
            originUrl = originUrl,
            userAgent = customUa,
            customHeaders = mapOf(
                "X-Emby-Token" to secretEmbyToken,
                "X-MediaBrowser-Token" to secretMediaBrowserToken,
                "X-Emby-Authorization" to secretEmbyAuth,
                "Cookie" to secretCookie,
                "Referer" to customReferer
            ),
            logger = logger
        )

        val request = Request.Builder()
            .url(originUrl)
            .header("Authorization", secretAuth)
            .header("Range", "bytes=0-15")
            .build()

        client.newCall(request).execute().use { response ->
            assertEquals(206, response.code)
            assertEquals("0123456789abcdef", response.body?.string())
        }

        // Hop 1: Origin Emby server MUST receive all auth headers, UA, Range, and Referer
        val originRecorded = originServer.takeRequest()
        assertEquals(customUa, originRecorded.getHeader("User-Agent"))
        assertEquals("bytes=0-15", originRecorded.getHeader("Range"))
        assertEquals(customReferer, originRecorded.getHeader("Referer"))
        assertEquals(secretEmbyToken, originRecorded.getHeader("X-Emby-Token"))
        assertEquals(secretAuth, originRecorded.getHeader("Authorization"))
        assertEquals(secretMediaBrowserToken, originRecorded.getHeader("X-MediaBrowser-Token"))
        assertEquals(secretEmbyAuth, originRecorded.getHeader("X-Emby-Authorization"))
        assertEquals(secretCookie, originRecorded.getHeader("Cookie"))

        // Hop 2: Cross-origin CDN server MUST NOT receive any sensitive auth headers
        val cdnRecorded = cdnServer.takeRequest()
        assertNull("X-Emby-Token must be stripped on cross-origin redirect", cdnRecorded.getHeader("X-Emby-Token"))
        assertNull("Authorization must be stripped on cross-origin redirect", cdnRecorded.getHeader("Authorization"))
        assertNull("X-MediaBrowser-Token must be stripped on cross-origin redirect", cdnRecorded.getHeader("X-MediaBrowser-Token"))
        assertNull("X-Emby-Authorization must be stripped on cross-origin redirect", cdnRecorded.getHeader("X-Emby-Authorization"))
        assertNull("Cookie must be stripped on cross-origin redirect", cdnRecorded.getHeader("Cookie"))

        // Hop 2: CDN MUST still receive custom User-Agent, Range, and non-sensitive custom headers
        assertEquals(customUa, cdnRecorded.getHeader("User-Agent"))
        assertEquals("bytes=0-15", cdnRecorded.getHeader("Range"))
        assertEquals(customReferer, cdnRecorded.getHeader("Referer"))

        // Logs must record the 302 redirect and never contain raw secret values
        val report = logger.exportRedactedReport()
        assertTrue("Expected 302 redirect log", report.contains("HTTP 302 redirect"))
        assertFalse("Logs must never leak token value", report.contains(secretEmbyToken))
        assertFalse("Logs must never leak auth value", report.contains(secretAuth))
        assertFalse("Logs must never leak cookie value", report.contains(secretCookie))
    }

    @Test
    fun `cross-origin 307 redirect also strips sensitive headers and keeps User-Agent and Range`() {
        val customUa = "QuestSpatialUA/1.0"
        val cdnUrl = cdnServer.url("/storage/clip.mkv").toString()
        val originUrl = originServer.url("/webdav/clip.mkv").toString()

        originServer.enqueue(
            MockResponse()
                .setResponseCode(307)
                .addHeader("Location", cdnUrl)
        )
        cdnServer.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setBody("chunk")
        )

        val client = RedirectAndUaOkHttpFactory.createClient(
            originUrl = originUrl,
            userAgent = customUa,
            customHeaders = mapOf("X-Emby-Token" to "token-307")
        )

        val request = Request.Builder()
            .url(originUrl)
            .header("Authorization", "Basic dXNlcjpwYXNz")
            .header("Range", "bytes=100-104")
            .build()

        client.newCall(request).execute().use { response ->
            assertEquals(206, response.code)
            assertEquals("chunk", response.body?.string())
        }

        val originReq = originServer.takeRequest()
        assertEquals("token-307", originReq.getHeader("X-Emby-Token"))
        assertEquals("Basic dXNlcjpwYXNz", originReq.getHeader("Authorization"))

        val cdnReq = cdnServer.takeRequest()
        assertNull(cdnReq.getHeader("X-Emby-Token"))
        assertNull(cdnReq.getHeader("Authorization"))
        assertEquals(customUa, cdnReq.getHeader("User-Agent"))
        assertEquals("bytes=100-104", cdnReq.getHeader("Range"))
    }

    @Test
    fun `same-origin 302 redirect preserves auth headers and User-Agent`() {
        val customUa = "SameOriginUA/1.0"
        val originUrl = originServer.url("/Videos/1/stream").toString()
        val sameOriginTarget = originServer.url("/Videos/1/direct.mp4").toString()

        originServer.enqueue(
            MockResponse()
                .setResponseCode(302)
                .addHeader("Location", sameOriginTarget)
        )
        originServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("ok")
        )

        val client = RedirectAndUaOkHttpFactory.createClient(
            originUrl = originUrl,
            userAgent = customUa,
            customHeaders = mapOf("X-Emby-Token" to "same-origin-token")
        )

        val request = Request.Builder()
            .url(originUrl)
            .header("Authorization", "Bearer same-origin-auth")
            .build()

        client.newCall(request).execute().use { response ->
            assertEquals(200, response.code)
            assertEquals("ok", response.body?.string())
        }

        val firstHop = originServer.takeRequest()
        val secondHop = originServer.takeRequest()
        assertEquals("same-origin-token", firstHop.getHeader("X-Emby-Token"))
        assertEquals("same-origin-token", secondHop.getHeader("X-Emby-Token"))
        assertEquals("Bearer same-origin-auth", secondHop.getHeader("Authorization"))
        assertEquals(customUa, secondHop.getHeader("User-Agent"))
    }

    @Test
    fun `4xx error responses are logged to DiagnosticLogger`() {
        val logger = RecordingLogger()
        val originUrl = originServer.url("/expired").toString()

        originServer.enqueue(MockResponse().setResponseCode(403))

        val client = RedirectAndUaOkHttpFactory.createClient(
            originUrl = originUrl,
            userAgent = "TestUA/1.0",
            logger = logger
        )

        client.newCall(Request.Builder().url(originUrl).build()).execute().use { response ->
            assertEquals(403, response.code)
        }

        val report = logger.exportRedactedReport()
        assertTrue("Expected 403 error log entry", report.contains("HTTP 403 error"))
        assertFalse("Logs must never leak raw host", report.contains(originServer.hostName))
        assertFalse("Logs must never leak raw path", report.contains("/expired"))
    }

    @Test
    fun `createClient reuses shared OkHttpClient connection pool and dispatcher`() {
        val urlA = originServer.url("/emby/Videos/1/stream.mkv").toString()
        val urlB = originServer.url("/emby/Videos/2/stream.mp4").toString()

        val clientA = RedirectAndUaOkHttpFactory.createClient(
            originUrl = urlA,
            userAgent = "PoolTestUA/1.0"
        )
        val clientB = RedirectAndUaOkHttpFactory.createClient(
            originUrl = urlB,
            userAgent = "PoolTestUA/2.0"
        )

        assertSame("Clients must share the same ConnectionPool", clientA.connectionPool, clientB.connectionPool)
        assertSame("Clients must share the same Dispatcher", clientA.dispatcher, clientB.dispatcher)
    }

    @Test
    fun `onHttpStatus callback reports redirect and final hop while logs redact URL host and filename`() {
        val logger = RecordingLogger()
        val recordedStatuses = mutableListOf<Triple<Int, Boolean, Boolean>>()

        val cdnUrl = cdnServer.url("/private_folder/SecretMovieTitle.2025.mkv?sign=secret-sig-999").toString()
        val originUrl = originServer.url("/emby/Videos/99/stream.mkv?Static=true&api_key=raw-token-999").toString()

        originServer.enqueue(
            MockResponse()
                .setResponseCode(302)
                .addHeader("Location", cdnUrl)
        )
        cdnServer.enqueue(
            MockResponse()
                .setResponseCode(206)
                .addHeader("Content-Range", "bytes 0-3/100")
                .setBody("abcd")
        )

        val client = RedirectAndUaOkHttpFactory.createClient(
            originUrl = originUrl,
            userAgent = "StatusCallbackUA/1.0",
            customHeaders = mapOf("X-Emby-Token" to "raw-token-999"),
            logger = logger,
            onHttpStatus = { statusCode, isRedirect, sameOrigin ->
                recordedStatuses.add(Triple(statusCode, isRedirect, sameOrigin))
            }
        )

        client.newCall(Request.Builder().url(originUrl).header("Range", "bytes=0-3").build()).execute().use { res ->
            assertEquals(206, res.code)
            assertEquals("abcd", res.body?.string())
        }

        assertEquals(
            listOf(
                Triple(302, true, true),
                Triple(206, false, false)
            ),
            recordedStatuses
        )

        val report = logger.exportRedactedReport()
        assertTrue(report.contains("HTTP 302 redirect"))
        assertTrue(report.contains("HTTP 206 ok"))
        assertFalse("Logs must never expose origin host", report.contains(originServer.hostName))
        assertFalse("Logs must never expose CDN host", report.contains(cdnServer.hostName))
        assertFalse("Logs must never expose movie filename", report.contains("SecretMovieTitle"))
        assertFalse("Logs must never expose folder path", report.contains("private_folder"))
        assertFalse("Logs must never expose signed query", report.contains("secret-sig-999"))
        assertFalse("Logs must never expose token", report.contains("raw-token-999"))
    }

    @OptIn(UnstableApi::class)
    @Test
    fun `createDataSourceFactory accepts optional transferListener and onHttpStatus`() {
        val originUrl = originServer.url("/emby/Videos/7/stream.mp4").toString()
        val noopListener = object : TransferListener {
            override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
            override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
            override fun onBytesTransferred(
                source: DataSource,
                dataSpec: DataSpec,
                isNetwork: Boolean,
                bytesTransferred: Int
            ) = Unit
            override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
        }

        val factory = RedirectAndUaOkHttpFactory.createDataSourceFactory(
            originUrl = originUrl,
            userAgent = "FactoryTestUA/1.0",
            transferListener = noopListener,
            onHttpStatus = { _, _, _ -> }
        )

        assertNotNull(factory)
    }

    @Test
    fun `toAuthority includes scheme so https and http on same host and port are isolated origins`() {
        val httpsUrl = "https://media.example.test:8096/Videos/1/stream".toHttpUrl()
        val httpUrl = "http://media.example.test:8096/Videos/1/stream".toHttpUrl()
        assertEquals("https://media.example.test:8096", httpsUrl.toAuthority())
        assertEquals("http://media.example.test:8096", httpUrl.toAuthority())
        assertNotEquals(httpsUrl.toAuthority(), httpUrl.toAuthority())
    }

    @Test
    fun `https to http downgrade redirect strips Authorization X-Emby-Token Cookie and embedded credentials`() {
        val originHttpsWithCreds = "https://alice:topsecret@media.example.test:8096/Videos/7/stream"
        val downgradedHttpTarget = "http://media.example.test:8096/Videos/7/direct.mkv"
        val customUa = "DowngradeGuardUA/1.0"
        val observedRequests = mutableListOf<Request>()

        val interceptor = RedirectAndUaOkHttpFactory.UrlCredentialAndRedirectInterceptor(
            initialOriginAuthority = "https://media.example.test:8096",
            userAgent = customUa,
            customHeaders = mapOf(
                "X-Emby-Token" to "emby-secret-token",
                "Cookie" to "sid=secret-cookie",
                "Referer" to "https://referer.example.test/watch"
            ),
            logger = RecordingLogger()
        )

        val initialRequest = Request.Builder()
            .url(originHttpsWithCreds)
            .header("Authorization", "Bearer bearer-secret")
            .header("Range", "bytes=0-1023")
            .build()
        val dummyCall = OkHttpClient().newCall(initialRequest)

        val fakeChain = object : Interceptor.Chain {
            override fun request(): Request = initialRequest
            override fun call(): Call = dummyCall
            override fun connection(): Connection? = null
            override fun connectTimeoutMillis(): Int = 10_000
            override fun withConnectTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
            override fun readTimeoutMillis(): Int = 10_000
            override fun withReadTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
            override fun writeTimeoutMillis(): Int = 10_000
            override fun withWriteTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this

            override fun proceed(request: Request): Response {
                observedRequests += request
                return if (observedRequests.size == 1) {
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(302)
                        .message("Found")
                        .header("Location", downgradedHttpTarget)
                        .body("".toResponseBody(null))
                        .build()
                } else {
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(206)
                        .message("Partial Content")
                        .body("ok".toResponseBody(null))
                        .build()
                }
            }
        }

        interceptor.intercept(fakeChain).use { resp ->
            assertEquals(206, resp.code)
            assertEquals("ok", resp.body?.string())
        }

        assertEquals(2, observedRequests.size)
        val httpsHop = observedRequests[0]
        assertEquals("https", httpsHop.url.scheme)
        assertNotNull("HTTPS origin should receive Authorization", httpsHop.header("Authorization"))
        assertEquals("emby-secret-token", httpsHop.header("X-Emby-Token"))
        assertEquals("sid=secret-cookie", httpsHop.header("Cookie"))

        val httpDowngradeHop = observedRequests[1]
        assertEquals("http", httpDowngradeHop.url.scheme)
        assertNull("HTTPS->HTTP downgrade must strip Authorization", httpDowngradeHop.header("Authorization"))
        assertNull("HTTPS->HTTP downgrade must strip X-Emby-Token", httpDowngradeHop.header("X-Emby-Token"))
        assertNull("HTTPS->HTTP downgrade must strip Cookie", httpDowngradeHop.header("Cookie"))
        assertEquals(customUa, httpDowngradeHop.header("User-Agent"))
        assertEquals("bytes=0-1023", httpDowngradeHop.header("Range"))
        assertEquals("https://referer.example.test/watch", httpDowngradeHop.header("Referer"))
    }

    @Test
    fun `canceled request on cached 302 target rethrows IOException without evicting cache or retrying entry`() {
        val cdnUrl = cdnServer.url("/cdn/movie.mkv").toString()
        val originUrl = originServer.url("/Videos/88/stream?static=true").toString()

        originServer.enqueue(
            MockResponse()
                .setResponseCode(302)
                .addHeader("Location", cdnUrl)
        )

        val cdnHits = AtomicInteger(0)
        val secondHitStarted = CountDownLatch(1)
        val releaseSecondHit = CountDownLatch(1)
        cdnServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (cdnHits.incrementAndGet()) {
                    1 -> MockResponse().setResponseCode(200).setBody("hit-1")
                    2 -> {
                        secondHitStarted.countDown()
                        releaseSecondHit.await(3, TimeUnit.SECONDS)
                        MockResponse().setResponseCode(200).setBody("hit-2-aborted")
                    }
                    else -> MockResponse().setResponseCode(200).setBody("hit-3-cached")
                }
            }
        }

        val client = RedirectAndUaOkHttpFactory.createClient(
            originUrl = originUrl,
            userAgent = "SeekCancelUA/1.0"
        )

        // 1. 首次请求走 302 入口并写入缓存
        client.newCall(Request.Builder().url(originUrl).build()).execute().use { resp ->
            assertEquals(200, resp.code)
            assertEquals("hit-1", resp.body?.string())
        }
        assertEquals(1, originServer.requestCount)
        assertEquals(1, cdnHits.get())

        // 2. 第二次请求直连缓存 CDN，模拟快速拖动 seek 触发 Call.cancel()
        val callToCancel = client.newCall(Request.Builder().url(originUrl).header("Range", "bytes=1024-2047").build())
        val cancelThread = Thread {
            if (secondHitStarted.await(3, TimeUnit.SECONDS)) {
                callToCancel.cancel()
            }
        }
        cancelThread.start()
        try {
            callToCancel.execute().use {
                fail("Expected IOException when canceled during cached 302 request")
            }
        } catch (_: IOException) {
            assertTrue("Call should report canceled", callToCancel.isCanceled())
        } finally {
            releaseSecondHit.countDown()
            cancelThread.join(3_000L)
        }

        // 取消绝不可触发回退重走 originServer 302，也不可驱逐缓存
        assertEquals("Canceled seek must not retry origin entry", 1, originServer.requestCount)

        // 3. 第三次请求仍直接命中缓存 CDN，originServer 计数保持 1
        client.newCall(Request.Builder().url(originUrl).header("Range", "bytes=4096-8191").build()).execute().use { resp ->
            assertEquals(200, resp.code)
            assertEquals("hit-3-cached", resp.body?.string())
        }
        assertEquals("Cached 302 target must remain valid after cancel", 1, originServer.requestCount)
        assertEquals(3, cdnHits.get())
    }

    @OptIn(UnstableApi::class)
    @Test
    fun `createDataSourceFactory falls back to customHeaders User-Agent when userAgent is blank and allocates read buffer lazily`() {
        val headerUa = "CustomHeaderFallbackUA/4.2"
        val originUrl = originServer.url("/emby/Videos/12/stream.mkv").toString()
        originServer.enqueue(MockResponse().setResponseCode(200).setBody("ok"))

        assertEquals(
            headerUa,
            RedirectAndUaOkHttpFactory.resolveEffectiveUserAgent(
                userAgent = "   ",
                customHeaders = mapOf("user-agent" to headerUa)
            )
        )

        val factory = RedirectAndUaOkHttpFactory.createDataSourceFactory(
            originUrl = originUrl,
            userAgent = "",
            customHeaders = mapOf("User-Agent" to headerUa)
        )
        val dataSource = factory.createDataSource()

        // Verify 256KB read-ahead buffer is NOT eagerly allocated in constructor
        val bufferField = dataSource.javaClass.getDeclaredField("buffer").apply { isAccessible = true }
        assertNull("BufferedReadDataSource must allocate buffer lazily on open()", bufferField.get(dataSource))

        // Verify OkHttpDataSource and underlying OkHttpClient both received customHeaders["User-Agent"]
        val upstreamField = dataSource.javaClass.getDeclaredField("upstream").apply { isAccessible = true }
        val okDataSource = upstreamField.get(dataSource)!!
        val uaField = okDataSource.javaClass.getDeclaredField("userAgent").apply { isAccessible = true }
        assertEquals(headerUa, uaField.get(okDataSource))

        val callFactoryField = okDataSource.javaClass.getDeclaredField("callFactory").apply { isAccessible = true }
        val client = callFactoryField.get(okDataSource) as OkHttpClient
        client.newCall(Request.Builder().url(originUrl).build()).execute().use { resp ->
            assertEquals(200, resp.code)
        }
        val recorded = originServer.takeRequest()
        assertEquals(headerUa, recorded.getHeader("User-Agent"))
    }
}
