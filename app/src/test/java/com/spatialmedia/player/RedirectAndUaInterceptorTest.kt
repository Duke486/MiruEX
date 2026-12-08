package com.spatialmedia.player

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.spatialmedia.domain.DiagnosticLogger
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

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
}
