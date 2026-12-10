package com.spatialmedia.data.webdav

import com.spatialmedia.data.security.RedactingDiagnosticLogger
import com.spatialmedia.domain.ServerConfig
import com.spatialmedia.domain.SourceType
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class WebDavClientTest {

    private lateinit var mockServer: MockWebServer
    private lateinit var okHttpClient: OkHttpClient
    private lateinit var logger: RedactingDiagnosticLogger

    @Before
    fun setUp() {
        mockServer = MockWebServer()
        mockServer.start()
        okHttpClient = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
        logger = RedactingDiagnosticLogger()
    }

    @After
    fun tearDown() {
        mockServer.shutdown()
    }

    private fun serverConfig(
        subPath: String = "/dav",
        username: String = "alice",
        password: String = "s3cr3t-pass",
        customUserAgent: String = "SpatialVRTest/1.0",
        customHeaders: Map<String, String> = mapOf("X-Client-Device" to "Quest3")
    ): ServerConfig = ServerConfig(
        id = "webdav-srv-1",
        name = "测试 WebDAV",
        type = SourceType.WEBDAV,
        baseUrl = mockServer.url(subPath).toString().trimEnd('/'),
        username = username,
        password = password,
        customUserAgent = customUserAgent,
        customHeaders = customHeaders
    )

    @Test
    fun `propfind parses D prefix, lowercase d prefix, and unprefixed multistatus XML with Basic auth`() = runTest {
        val xmlVariants = listOf(
            // Standard uppercase D: prefix with 200 and 404 propstats
            """
            <?xml version="1.0" encoding="utf-8"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>/dav/</D:href>
                <D:propstat>
                  <D:prop>
                    <D:resourcetype><D:collection/></D:resourcetype>
                    <D:getetag>"root-etag-1"</D:getetag>
                  </D:prop>
                  <D:status>HTTP/1.1 200 OK</D:status>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/Movies/</D:href>
                <D:propstat>
                  <D:prop>
                    <D:displayname>Movies</D:displayname>
                    <D:resourcetype><D:collection/></D:resourcetype>
                    <D:getetag>"dir-etag-1"</D:getetag>
                    <D:getlastmodified>Mon, 01 Jan 2024 12:00:00 GMT</D:getlastmodified>
                  </D:prop>
                  <D:status>HTTP/1.1 200 OK</D:status>
                </D:propstat>
                <D:propstat>
                  <D:prop><D:getcontentlength/></D:prop>
                  <D:status>HTTP/1.1 404 Not Found</D:status>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/Demo.mkv</D:href>
                <D:propstat>
                  <D:prop>
                    <D:resourcetype/>
                    <D:getcontentlength>1048576</D:getcontentlength>
                    <D:getcontenttype>video/x-matroska</D:getcontenttype>
                    <D:getetag>"file-etag-1"</D:getetag>
                  </D:prop>
                  <D:status>HTTP/1.1 200 OK</D:status>
                </D:propstat>
              </D:response>
            </D:multistatus>
            """.trimIndent(),
            // Lowercase d: prefix
            """
            <?xml version="1.0" encoding="utf-8"?>
            <d:multistatus xmlns:d="DAV:">
              <d:response>
                <d:href>/dav/</d:href>
                <d:propstat>
                  <d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop>
                  <d:status>HTTP/1.1 200 OK</d:status>
                </d:propstat>
              </d:response>
              <d:response>
                <d:href>/dav/Movies/</d:href>
                <d:propstat>
                  <d:prop>
                    <d:resourcetype><d:collection/></d:resourcetype>
                    <d:getetag>"dir-etag-1"</d:getetag>
                  </d:prop>
                  <d:status>HTTP/1.1 200 OK</d:status>
                </d:propstat>
              </d:response>
              <d:response>
                <d:href>/dav/Demo.mkv</d:href>
                <d:propstat>
                  <d:prop>
                    <d:resourcetype/>
                    <d:getcontentlength>1048576</d:getcontentlength>
                    <d:getcontenttype>video/x-matroska</d:getcontenttype>
                    <d:getetag>"file-etag-1"</d:getetag>
                  </d:prop>
                  <d:status>HTTP/1.1 200 OK</d:status>
                </d:propstat>
              </d:response>
            </d:multistatus>
            """.trimIndent(),
            // Unprefixed default namespace
            """
            <?xml version="1.0" encoding="utf-8"?>
            <multistatus xmlns="DAV:">
              <response>
                <href>/dav/</href>
                <propstat>
                  <prop><resourcetype><collection/></resourcetype></prop>
                  <status>HTTP/1.1 200 OK</status>
                </propstat>
              </response>
              <response>
                <href>/dav/Movies/</href>
                <propstat>
                  <prop>
                    <resourcetype><collection/></resourcetype>
                    <getetag>"dir-etag-1"</getetag>
                  </prop>
                  <status>HTTP/1.1 200 OK</status>
                </propstat>
              </response>
              <response>
                <href>/dav/Demo.mkv</href>
                <propstat>
                  <prop>
                    <resourcetype/>
                    <getcontentlength>1048576</getcontentlength>
                    <getcontenttype>video/x-matroska</getcontenttype>
                    <getetag>"file-etag-1"</getetag>
                  </prop>
                  <status>HTTP/1.1 200 OK</status>
                </propstat>
              </response>
            </multistatus>
            """.trimIndent()
        )

        val config = serverConfig()
        val client = WebDavClient(config, okHttpClient, logger)

        for (xml in xmlVariants) {
            mockServer.enqueue(MockResponse().setResponseCode(207).setBody(xml))
            val result = client.propfind("/")

            assertEquals("/", result.directoryPath)
            assertNotNull(result.self)
            assertEquals(2, result.children.size)

            val moviesDir = result.children.first { it.path == "/Movies" }
            assertTrue(moviesDir.isDirectory)
            assertEquals("\"dir-etag-1\"", moviesDir.etag)

            val file = result.children.first { it.path == "/Demo.mkv" }
            assertFalse(file.isDirectory)
            assertEquals(1048576L, file.contentLength)
            assertEquals("video/x-matroska", file.contentType)
            assertEquals("\"file-etag-1\"", file.etag)

            val req = mockServer.takeRequest()
            assertEquals("PROPFIND", req.method)
            assertEquals("1", req.getHeader("Depth"))
            assertEquals(Credentials.basic("alice", "s3cr3t-pass", Charsets.UTF_8), req.getHeader("Authorization"))
            assertEquals("SpatialVRTest/1.0", req.getHeader("User-Agent"))
            assertEquals("Quest3", req.getHeader("X-Client-Device"))
        }
    }

    @Test
    fun `handles Chinese characters, spaces, plus, hash, and brackets in URL encoding and decoding`() = runTest {
        val config = serverConfig(subPath = "/dav")
        val client = WebDavClient(config, okHttpClient, logger)

        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>/dav/%E7%A7%91%E5%B9%BB%E7%94%B5%E5%BD%B1/</D:href>
                <D:propstat>
                  <D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop>
                  <D:status>HTTP/1.1 200 OK</D:status>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/%E7%A7%91%E5%B9%BB%E7%94%B5%E5%BD%B1/%E6%B5%81%E6%B5%AA%E5%9C%B0%E7%90%83%202%20%5B4K%5D%20%231+2.mkv</D:href>
                <D:propstat>
                  <D:prop>
                    <D:resourcetype/>
                    <D:getcontentlength>4096</D:getcontentlength>
                  </D:prop>
                  <D:status>HTTP/1.1 200 OK</D:status>
                </D:propstat>
              </D:response>
            </D:multistatus>
        """.trimIndent()
        mockServer.enqueue(MockResponse().setResponseCode(207).setBody(xml))

        val result = client.propfind("/科幻电影")

        val recorded = mockServer.takeRequest()
        assertEquals("/dav/%E7%A7%91%E5%B9%BB%E7%94%B5%E5%BD%B1/", recorded.path)

        assertEquals(1, result.children.size)
        val item = result.children.first()
        assertEquals("/科幻电影/流浪地球 2 [4K] #1+2.mkv", item.path)
        assertEquals("流浪地球 2 [4K] #1+2.mkv", item.name)

        // Verify resource URL re-encodes special characters properly
        val resourceUrl = client.buildResourceUrl(item.path)
        assertTrue(resourceUrl.endsWith("/dav/%E7%A7%91%E5%B9%BB%E7%94%B5%E5%BD%B1/%E6%B5%81%E6%B5%AA%E5%9C%B0%E7%90%83%202%20%5B4K%5D%20%231+2.mkv"))
    }

    @Test
    fun `automatically handles 401 Digest authentication challenge and computes valid RFC 2617 response`() = runTest {
        val realm = "NAS WebDAV"
        val nonce = "dcd98b7102dd2f0e8b11d0f600bfb0c093"
        val opaque = "5ccc069c403ebaf9f0171e9517f40e41"

        mockServer.enqueue(
            MockResponse()
                .setResponseCode(401)
                .addHeader(
                    "WWW-Authenticate",
                    """Digest realm="$realm", qop="auth", nonce="$nonce", opaque="$opaque", algorithm=MD5"""
                )
        )
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(207)
                .setBody(
                    """
                    <D:multistatus xmlns:D="DAV:">
                      <D:response>
                        <D:href>/dav/</D:href>
                        <D:propstat>
                          <D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop>
                          <D:status>HTTP/1.1 200 OK</D:status>
                        </D:propstat>
                      </D:response>
                    </D:multistatus>
                    """.trimIndent()
                )
        )

        val config = serverConfig(username = "digestUser", password = "digestPassword")
        val client = WebDavClient(config, okHttpClient, logger)

        val result = client.propfind("/")
        assertEquals("/", result.directoryPath)

        val firstReq = mockServer.takeRequest()
        assertTrue(firstReq.getHeader("Authorization").orEmpty().startsWith("Basic "))

        val secondReq = mockServer.takeRequest()
        val digestHeader = secondReq.getHeader("Authorization").orEmpty()
        assertTrue(digestHeader.startsWith("Digest "))
        assertTrue(digestHeader.contains("username=\"digestUser\""))
        assertTrue(digestHeader.contains("realm=\"$realm\""))
        assertTrue(digestHeader.contains("nonce=\"$nonce\""))
        assertTrue(digestHeader.contains("opaque=\"$opaque\""))
        assertTrue(digestHeader.contains("uri=\"/dav/\""))

        // Independently verify MD5 Digest calculation
        val nc = Regex("""nc=([0-9a-fA-F]+)""").find(digestHeader)!!.groupValues[1]
        val cnonce = Regex("""cnonce="([^"]+)"""").find(digestHeader)!!.groupValues[1]
        val actualResponse = Regex("""response="([^"]+)"""").find(digestHeader)!!.groupValues[1]

        fun md5(s: String): String = MessageDigest.getInstance("MD5")
            .digest(s.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

        val ha1 = md5("digestUser:$realm:digestPassword")
        val ha2 = md5("PROPFIND:/dav/")
        val expectedResponse = md5("$ha1:$nonce:$nc:$cnonce:auth:$ha2")
        assertEquals(expectedResponse, actualResponse)

        // Ensure password never leaks into diagnostic logs
        assertFalse(logger.exportRedactedReport().contains("digestPassword"))
    }

    @Test
    fun `retries 429 and 503 with exponential backoff and respects Retry-After`() = runTest {
        val recordedDelays = mutableListOf<Long>()
        val config = serverConfig()
        val client = WebDavClient(
            server = config,
            okHttpClient = okHttpClient,
            logger = logger,
            maxRetries = 3,
            baseRetryDelayMs = 200L,
            delayFn = { ms -> recordedDelays += ms }
        )

        mockServer.enqueue(MockResponse().setResponseCode(429))
        mockServer.enqueue(MockResponse().setResponseCode(503))
        mockServer.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After", "2"))
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(207)
                .setBody(
                    """
                    <D:multistatus xmlns:D="DAV:">
                      <D:response>
                        <D:href>/dav/</D:href>
                        <D:propstat>
                          <D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop>
                          <D:status>HTTP/1.1 200 OK</D:status>
                        </D:propstat>
                      </D:response>
                    </D:multistatus>
                    """.trimIndent()
                )
        )

        val result = client.propfind("/")
        assertEquals("/", result.directoryPath)
        assertEquals(listOf(200L, 400L, 2000L), recordedDelays)
        assertEquals(4, mockServer.requestCount)
    }

    @Test
    fun `enforces maxConcurrency semaphore ceiling across parallel requests`() = runTest {
        val inFlight = AtomicInteger(0)
        val maxObservedInFlight = AtomicInteger(0)

        mockServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val active = inFlight.incrementAndGet()
                maxObservedInFlight.accumulateAndGet(active, ::maxOf)
                Thread.sleep(80)
                inFlight.decrementAndGet()
                return MockResponse()
                    .setResponseCode(207)
                    .setBody(
                        """
                        <D:multistatus xmlns:D="DAV:">
                          <D:response>
                            <D:href>${request.path}</D:href>
                            <D:propstat>
                              <D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop>
                              <D:status>HTTP/1.1 200 OK</D:status>
                            </D:propstat>
                          </D:response>
                        </D:multistatus>
                        """.trimIndent()
                    )
            }
        }

        val client = WebDavClient(
            server = serverConfig(),
            okHttpClient = okHttpClient,
            logger = logger,
            maxConcurrency = 2
        )

        val jobs = (1..6).map { idx ->
            async { client.propfind("/dir$idx") }
        }
        val results = jobs.awaitAll()
        assertEquals(6, results.size)
        assertTrue("并发数不应超过 2，实际观测峰值=${maxObservedInFlight.get()}", maxObservedInFlight.get() <= 2)
    }

    @Test
    fun `caps Digest stale=true retries and fails cleanly with 401 instead of looping forever`() = runTest {
        mockServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return MockResponse()
                    .setResponseCode(401)
                    .addHeader(
                        "WWW-Authenticate",
                        """Digest realm="BrokenNAS", qop="auth", nonce="nonce-${System.nanoTime()}", stale=true, algorithm=MD5"""
                    )
            }
        }

        val client = WebDavClient(
            server = serverConfig(username = "u", password = "p"),
            okHttpClient = okHttpClient,
            logger = logger
        )

        var thrown: WebDavException? = null
        try {
            client.propfind("/")
        } catch (e: WebDavException) {
            thrown = e
        }

        assertNotNull("持续返回 stale=true 时应终止并抛出 401 异常", thrown)
        assertEquals(401, thrown!!.statusCode)
        assertTrue(
            "Digest stale=true 重试次数必须有上限（实际请求数=${mockServer.requestCount}）",
            mockServer.requestCount in 2..4
        )
    }

    @Test
    fun `percentDecode preserves UTF-16 surrogate pairs such as emoji alongside percent-encoded bytes`() {
        assertEquals(
            "🎬 Movie 🚀+1.mkv",
            WebDavClient.percentDecode("🎬%20Movie%20🚀+1.mkv")
        )
        assertEquals(
            "/电影/🌌 星际 [4K].mkv",
            WebDavClient.percentDecode("/%E7%94%B5%E5%BD%B1/🌌%20%E6%98%9F%E9%99%85%20%5B4K%5D.mkv")
        )
    }

    @Test
    fun `preserves unescaped hash in hrefs, strips base prefix case-insensitively, and filters out-of-scope children`() = runTest {
        val config = serverConfig(subPath = "/dav")
        val client = WebDavClient(config, okHttpClient, logger)

        assertEquals(
            "/#recycle",
            client.decodeHrefToRelativePath("/DAV/#recycle/", listOf("dav"))
        )
        assertEquals(
            "/Movies/Ep #1.mkv",
            client.decodeHrefToRelativePath("http://nas.local:5244/DAV/Movies/Ep #1.mkv?sig=1#frag", listOf("dav"))
        )

        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>/DAV/Movies/</D:href>
                <D:propstat>
                  <D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop>
                  <D:status>HTTP/1.1 200 OK</D:status>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/DAV/</D:href>
                <D:propstat>
                  <D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop>
                  <D:status>HTTP/1.1 200 OK</D:status>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/DAV/Movies2/Sibling.mkv</D:href>
                <D:propstat>
                  <D:prop><D:resourcetype/></D:prop>
                  <D:status>HTTP/1.1 200 OK</D:status>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/DAV/Movies/#recycle/</D:href>
                <D:propstat>
                  <D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop>
                  <D:status>HTTP/1.1 200 OK</D:status>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/DAV/Movies/Ep #1.mkv</D:href>
                <D:propstat>
                  <D:prop><D:resourcetype/><D:getcontentlength>2048</D:getcontentlength></D:prop>
                  <D:status>HTTP/1.1 200 OK</D:status>
                </D:propstat>
              </D:response>
            </D:multistatus>
        """.trimIndent()
        mockServer.enqueue(MockResponse().setResponseCode(207).setBody(xml))

        val result = client.propfind("/Movies")
        assertNotNull(result.self)
        assertEquals("/Movies", result.self?.path)
        assertEquals(
            setOf("/Movies/#recycle", "/Movies/Ep #1.mkv"),
            result.children.map { it.path }.toSet()
        )
    }
}
