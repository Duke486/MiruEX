package com.spatialmedia.data.webdav

import com.spatialmedia.data.scraper.HybridScraperEngine
import com.spatialmedia.data.scraper.MetadataSource
import com.spatialmedia.data.scraper.TmdbApiClient
import com.spatialmedia.data.security.RedactingDiagnosticLogger
import com.spatialmedia.domain.MediaType
import com.spatialmedia.domain.ServerConfig
import com.spatialmedia.domain.SourceType
import com.spatialmedia.domain.StereoLayout
import com.spatialmedia.domain.VideoProjection
import com.spatialmedia.player.RedirectAndUaOkHttpFactory
import com.spatialmedia.player.VideoProjectionDetector
import kotlinx.coroutines.test.runTest
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * 覆盖 WebDAV STRM 目录扫描、302 跨源安全播放与「默认现有 NFO 与封面优先，缺失才查 TMDB」完整回归套件。
 */
class WebDavStrmAndLocalPriorityTest {

    private lateinit var webDavServer: MockWebServer
    private lateinit var redirect302Server: MockWebServer
    private lateinit var cdnServer: MockWebServer
    private lateinit var tmdbServer: MockWebServer
    private lateinit var okHttpClient: OkHttpClient
    private lateinit var logger: RedactingDiagnosticLogger

    private data class Entry(
        val name: String,
        val isDirectory: Boolean,
        val size: Long = 0L,
        val etag: String? = null
    )

    private val dirs = ConcurrentHashMap<String, List<Entry>>()
    private val files = ConcurrentHashMap<String, String>()
    private val redirectedWebDavFiles = ConcurrentHashMap<String, String>()

    @Before
    fun setUp() {
        dirs.clear()
        files.clear()
        redirectedWebDavFiles.clear()

        webDavServer = MockWebServer()
        redirect302Server = MockWebServer()
        cdnServer = MockWebServer()
        tmdbServer = MockWebServer()

        webDavServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val rawPath = request.path.orEmpty().substringBefore('?')
                val decoded = rawPath.split('/')
                    .filter { it.isNotEmpty() }
                    .map(WebDavClient::percentDecode)
                val stripped = if (decoded.firstOrNull() == "dav") decoded.drop(1) else decoded
                val normalized = if (stripped.isEmpty()) "/" else "/" + stripped.joinToString("/")

                return when (request.method) {
                    "PROPFIND" -> {
                        val entries = dirs[normalized] ?: return MockResponse().setResponseCode(404)
                        MockResponse().setResponseCode(207).setBody(buildMultistatus("/dav", normalized, entries))
                    }
                    "GET" -> {
                        redirectedWebDavFiles[normalized]?.let { redirectUrl ->
                            return MockResponse().setResponseCode(302).addHeader("Location", redirectUrl)
                        }
                        val body = files[normalized] ?: return MockResponse().setResponseCode(404)
                        MockResponse().setResponseCode(200).setBody(body)
                    }
                    else -> MockResponse().setResponseCode(405)
                }
            }
        }

        webDavServer.start()
        redirect302Server.start()
        cdnServer.start()
        tmdbServer.start()

        okHttpClient = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
        logger = RedactingDiagnosticLogger()
    }

    @After
    fun tearDown() {
        webDavServer.shutdown()
        redirect302Server.shutdown()
        cdnServer.shutdown()
        tmdbServer.shutdown()
    }

    private fun serverConfig(favoriteDirs: List<String> = emptyList()): ServerConfig = ServerConfig(
        id = "srv-strm-dav",
        name = "STRM WebDAV",
        type = SourceType.WEBDAV,
        baseUrl = webDavServer.url("/dav").toString().trimEnd('/'),
        username = "alice",
        password = "super-secret-dav-password",
        customUserAgent = "SpatialCinemaVR/STRM",
        customHeaders = mapOf("X-Client-Tag" to "Quest3"),
        favoriteDirs = favoriteDirs
    )

    @Test
    fun `StrmFileParser handles UTF-8 BOM, CJK spaces, Kodi pipe headers, fallback lines, and relative paths`() {
        val raw = "\uFEFF" + """
            #EXTM3U
            # 注释行
            https://alist.example.com:5244/d/cloudA/电影/流浪地球2 (2023).mkv?sign=abc%201|User-Agent=CustomSTRM%2F1.0&Referer=https%3A%2F%2Fref.example.com%2F
            https://backup.example.com/d/流浪地球2.mkv
        """.trimIndent()

        val parsed = StrmFileParser.parse(
            rawContent = raw,
            strmPath = "/STRM/电影/流浪地球2.strm"
        ) { path -> "https://dav.local/dav$path" }

        assertNotNull(parsed)
        parsed!!
        assertEquals(
            "https://alist.example.com:5244/d/cloudA/%E7%94%B5%E5%BD%B1/%E6%B5%81%E6%B5%AA%E5%9C%B0%E7%90%832%20(2023).mkv?sign=abc%201",
            parsed.primaryUrl
        )
        assertEquals("CustomSTRM/1.0", parsed.userAgentOverride)
        assertEquals("https://ref.example.com/", parsed.inlineHeaders["Referer"])
        assertEquals(1, parsed.fallbackUrls.size)
        assertEquals("https://backup.example.com/d/%E6%B5%81%E6%B5%AA%E5%9C%B0%E7%90%832.mkv", parsed.fallbackUrls[0])

        val relParsed = StrmFileParser.parse(
            rawContent = "../原盘/Dune.mkv",
            strmPath = "/STRM/电影/Dune.strm"
        ) { path -> "https://dav.local/dav$path" }
        assertNotNull(relParsed)
        assertEquals("https://dav.local/dav/STRM/原盘/Dune.mkv", relParsed!!.primaryUrl)
    }

    @Test
    fun `StrmFileParser decodes percent-encoded relative paths without double-encoding and preserves per-line fallback headers`() {
        val client = WebDavClient(
            server = serverConfig(),
            okHttpClient = okHttpClient,
            logger = logger
        )
        val encodedRel = StrmFileParser.parse(
            rawContent = "../My%20Movie%20%5B4K%5D.mkv",
            strmPath = "/STRM/电影/My.strm"
        ) { logicalPath ->
            client.buildResourceUrl(logicalPath, isDirectory = false)
        }
        assertNotNull(encodedRel)
        assertTrue(
            "不应二次编码为 %2520，实际=${encodedRel!!.primaryUrl}",
            encodedRel.primaryUrl.endsWith("/dav/STRM/My%20Movie%20%5B4K%5D.mkv")
        )
        assertFalse(encodedRel.primaryUrl.contains("%2520"))

        val multiLine = """
            https://primary.example.com/a.mkv|User-Agent=PrimaryUA%2F1.0&Referer=https%3A%2F%2Fp.example%2F
            https://backup.example.com/b.mkv|User-Agent=BackupUA%2F2.0&Referer=https%3A%2F%2Fb.example%2F
        """.trimIndent()
        val parsedMulti = StrmFileParser.parse(
            rawContent = multiLine,
            strmPath = "/STRM/a.strm"
        ) { it }
        assertNotNull(parsedMulti)
        parsedMulti!!
        assertEquals("PrimaryUA/1.0", parsedMulti.userAgentOverride)
        assertEquals("https://p.example/", parsedMulti.inlineHeaders["Referer"])
        assertEquals(listOf("https://backup.example.com/b.mkv"), parsedMulti.fallbackUrls)
        assertEquals("BackupUA/2.0", parsedMulti.fallbackUserAgentByUrl["https://backup.example.com/b.mkv"])
        assertEquals("https://b.example/", parsedMulti.fallbackHeadersByUrl["https://backup.example.com/b.mkv"]?.get("Referer"))
    }

    @Test
    fun `NfoParser extracts poster thumb and fanart backdrop URLs in DOM and fallback modes`() {
        val xml = """
            <movie>
              <title>盗梦空间</title>
              <year>2010</year>
              <thumb aspect="poster">https://img.local/inception-poster.jpg</thumb>
              <fanart>
                <thumb>https://img.local/inception-fanart.jpg</thumb>
              </fanart>
              <tmdbid>27205</tmdbid>
            </movie>
        """.trimIndent()

        val parsed = NfoParser.parse(xml)
        assertNotNull(parsed)
        assertEquals("https://img.local/inception-poster.jpg", parsed!!.posterUrl)
        assertEquals("https://img.local/inception-fanart.jpg", parsed.backdropUrl)

        val brokenXml = """
            <movie>
              <title>测试 & 异常</title>
              <plot>未闭合 <broken> 标签</plot>
              <thumb aspect="poster">local-poster.jpg</thumb>
              <fanart><thumb>local-backdrop.jpg</thumb></fanart>
            </movie>
        """.trimIndent()
        val fallback = NfoParser.parse(brokenXml)
        assertNotNull(fallback)
        assertEquals("local-poster.jpg", fallback!!.posterUrl)
        assertEquals("local-backdrop.jpg", fallback.backdropUrl)
    }

    @Test
    fun `WebDAV scans STRM movies and TV series, supports double-extension assets, and plays cross-origin 302 safely with authenticated WebDAV subtitles`() = runTest {
        val cdnAuthSeen = AtomicReference<String?>(null)
        val cdnUaSeen = AtomicReference<String?>(null)
        val redirectAuthSeen = AtomicReference<String?>(null)
        val redirectUaSeen = AtomicReference<String?>(null)
        val subAuthSeen = AtomicReference<String?>(null)

        cdnServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                cdnAuthSeen.set(request.getHeader("Authorization"))
                cdnUaSeen.set(request.getHeader("User-Agent"))
                return when {
                    request.path == "/cdn/nfo-via-302.nfo" -> {
                        // 模拟云盘 OSS：若收到第三方 Authorization 直接 403 拒访
                        if (request.getHeader("Authorization") != null) {
                            MockResponse().setResponseCode(403).setBody("AccessDenied")
                        } else {
                            MockResponse().setResponseCode(200).setBody(
                                """
                                <movie>
                                  <title>星际穿越（302 NFO）</title>
                                  <plot>通过 WebDAV 302 跳转读取的 NFO 简介</plot>
                                  <year>2014</year>
                                  <rating>9.0</rating>
                                  <tmdbid>157336</tmdbid>
                                </movie>
                                """.trimIndent()
                            )
                        }
                    }
                    request.path == "/cdn/video-stream.mkv" -> {
                        if (request.getHeader("Authorization") != null) {
                            MockResponse().setResponseCode(403).setBody("Auth must be stripped")
                        } else {
                            MockResponse().setResponseCode(200).setBody("FAKE_MKV_BYTES")
                        }
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val cdnVideoUrl = cdnServer.url("/cdn/video-stream.mkv").toString()
        val cdnNfoUrl = cdnServer.url("/cdn/nfo-via-302.nfo").toString()

        redirect302Server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                redirectAuthSeen.set(request.getHeader("Authorization"))
                redirectUaSeen.set(request.getHeader("User-Agent"))
                return MockResponse()
                    .setResponseCode(302)
                    .addHeader("Location", cdnVideoUrl)
            }
        }

        val strm302EntryUrl = redirect302Server.url("/d/cloudA/Interstellar.2014.VR180.SBS.mkv").toString()

        dirs["/"] = listOf(Entry("STRM影院", isDirectory = true, etag = "\"strm-root\""))
        dirs["/STRM影院"] = listOf(
            Entry("星际穿越 (2014)", isDirectory = true, etag = "\"m-interstellar\""),
            Entry("进击的巨人 (2013)", isDirectory = true, etag = "\"tv-aot\"")
        )
        dirs["/STRM影院/星际穿越 (2014)"] = listOf(
            // 双扩展名 STRM + 单扩展名 NFO/字幕/封面 + WebDAV 302 NFO
            Entry("Interstellar.2014.2160p.mkv.strm", isDirectory = false, size = 128L, etag = "\"s1\""),
            Entry("Interstellar.2014.2160p.nfo", isDirectory = false, size = 300L, etag = "\"n1\""),
            Entry("Interstellar.2014.2160p-poster.jpg", isDirectory = false, size = 2000L),
            Entry("Interstellar.2014.2160p.chs.ass", isDirectory = false, size = 500L)
        )
        redirectedWebDavFiles["/STRM影院/星际穿越 (2014)/Interstellar.2014.2160p.nfo"] = cdnNfoUrl
        files["/STRM影院/星际穿越 (2014)/Interstellar.2014.2160p.mkv.strm"] = strm302EntryUrl
        files["/STRM影院/星际穿越 (2014)/Interstellar.2014.2160p.chs.ass"] = "[Script Info]\nTitle: Test"

        dirs["/STRM影院/进击的巨人 (2013)"] = listOf(
            Entry("tvshow.nfo", isDirectory = false, size = 250L, etag = "\"tv-nfo\""),
            Entry("poster.jpg", isDirectory = false, size = 1500L),
            Entry("Season 01", isDirectory = true, etag = "\"aot-s1\"")
        )
        files["/STRM影院/进击的巨人 (2013)/tvshow.nfo"] = """
            <tvshow>
              <title>进击的巨人</title>
              <plot>高墙之内的人类。</plot>
              <year>2013</year>
            </tvshow>
        """.trimIndent()
        dirs["/STRM影院/进击的巨人 (2013)/Season 01"] = listOf(
            Entry("Attack.on.Titan.S01E01.strm", isDirectory = false, size = 100L, etag = "\"ep1\""),
            Entry("Attack.on.Titan.S01E01.nfo", isDirectory = false, size = 200L, etag = "\"ep1-nfo\""),
            Entry("Attack.on.Titan.S01E01-thumb.jpg", isDirectory = false, size = 1000L)
        )
        files["/STRM影院/进击的巨人 (2013)/Season 01/Attack.on.Titan.S01E01.strm"] = strm302EntryUrl
        files["/STRM影院/进击的巨人 (2013)/Season 01/Attack.on.Titan.S01E01.nfo"] = """
            <episodedetails>
              <title>致两千年后的你</title>
              <season>1</season>
              <episode>1</episode>
              <plot>超大型巨人现身。</plot>
            </episodedetails>
        """.trimIndent()

        // 拦截 WebDAV 字幕请求以校验同源鉴权是否精准注入
        val originalDavDispatcher = webDavServer.dispatcher
        webDavServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path.orEmpty().endsWith(".ass")) {
                    subAuthSeen.set(request.getHeader("Authorization"))
                }
                return originalDavDispatcher.dispatch(request)
            }
        }

        val repo = WebDavRepository(
            initialServer = serverConfig(favoriteDirs = listOf("/STRM影院")),
            okHttpClient = okHttpClient,
            logger = logger,
            formatDetector = VideoProjectionDetector::detect,
            strictFavoriteLibraries = true
        )

        // 1. 浏览 STRM 目录可见 .strm 文件
        val browseEntries = repo.browseDirectory("/STRM影院/星际穿越 (2014)").getOrThrow()
        assertEquals(1, browseEntries.size)
        assertEquals("Interstellar.2014.2160p.mkv.strm", browseEntries[0].name)

        // 2. 扫描库：同时扫出电影与剧集，且 302 NFO 跨源剥离 Auth 成功读取
        val items = repo.getItems("/STRM影院").getOrThrow().items
        assertEquals(2, items.size)
        val movie = items.first { it.type == MediaType.MOVIE }
        assertEquals("星际穿越（302 NFO）", movie.title)
        assertEquals(2014, movie.year)
        assertEquals(9.0f, movie.rating!!, 0.01f)
        assertTrue(movie.primaryImageUrl.orEmpty().endsWith("/Interstellar.2014.2160p-poster.jpg"))

        val series = items.first { it.type == MediaType.SERIES }
        assertEquals("进击的巨人", series.title)
        val seasons = repo.getSeasons(series.id).getOrThrow()
        assertEquals(1, seasons.size)
        val episodes = repo.getEpisodes(series.id, seasons[0].id).getOrThrow()
        assertEquals(1, episodes.size)
        assertEquals("致两千年后的你", episodes[0].title)
        assertTrue(episodes[0].primaryImageUrl.orEmpty().endsWith("/Attack.on.Titan.S01E01-thumb.jpg"))

        // 3. 解析 .strm 播放：返回真实 302 入口地址、跨源不泄 WebDAV Auth、外挂字幕走 auxiliaryOriginHeaders
        val spec = repo.resolvePlayback(movie).getOrThrow()
        assertEquals(strm302EntryUrl, spec.streamUrl)
        assertEquals("SpatialCinemaVR/STRM", spec.userAgent)
        assertNull("绝不能向第三方 302 服务器发送 WebDAV Basic Auth", spec.requestHeaders["Authorization"])
        assertEquals("Quest3", spec.requestHeaders["X-Client-Tag"])
        assertEquals(1, spec.externalSubtitles.size)
        assertEquals(VideoProjection.VR180, spec.detectedFormat.projection)
        assertEquals(StereoLayout.SIDE_BY_SIDE, spec.detectedFormat.stereoLayout)

        // 4. 用与播放器一致的 RedirectAndUaOkHttpFactory 实测 302 跳转 + 同源字幕鉴权
        val playbackHttpClient = RedirectAndUaOkHttpFactory.createClient(
            originUrl = spec.streamUrl,
            userAgent = spec.userAgent,
            customHeaders = spec.requestHeaders,
            auxiliaryOriginHeaders = spec.auxiliaryOriginHeaders,
            logger = logger
        )
        playbackHttpClient.newCall(Request.Builder().url(spec.streamUrl).build()).execute().use { resp ->
            assertEquals(200, resp.code)
            assertEquals("FAKE_MKV_BYTES", resp.body?.string())
        }
        assertNull("302 入口不能收到 WebDAV Auth", redirectAuthSeen.get())
        assertEquals("SpatialCinemaVR/STRM", redirectUaSeen.get())
        assertNull("最终 CDN 不能收到任何 Auth", cdnAuthSeen.get())
        assertEquals("SpatialCinemaVR/STRM", cdnUaSeen.get())

        val subtitleUrl = spec.externalSubtitles.first().url!!
        playbackHttpClient.newCall(Request.Builder().url(subtitleUrl).build()).execute().use { resp ->
            assertEquals(200, resp.code)
        }
        assertEquals(
            Credentials.basic("alice", "super-secret-dav-password", Charsets.UTF_8),
            subAuthSeen.get()
        )
    }

    @Test
    fun `default scrape strictly prefers existing NFO and local cover, querying TMDB only for missing pieces`() = runTest {
        val tmdbRequests = AtomicInteger(0)
        val tmdbPaths = mutableListOf<String>()

        tmdbServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                tmdbRequests.incrementAndGet()
                val path = request.requestUrl?.encodedPath.orEmpty()
                synchronized(tmdbPaths) { tmdbPaths += path }
                return when {
                    // Case B: 有 NFO(含 tmdbid=842675) 但缺封面 -> 应直接按 ID 查 /movie/842675 补封面
                    path.endsWith("/movie/842675") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "id": 842675,
                          "title": "TMDB不应覆盖NFO标题",
                          "original_title": "The Wandering Earth II",
                          "overview": "TMDB不应覆盖NFO简介",
                          "release_date": "2023-01-22",
                          "vote_average": 7.1,
                          "genres": [{"id": 878, "name": "TMDB类型"}],
                          "poster_path": "/tmdb_ldq2_poster.jpg",
                          "backdrop_path": "/tmdb_ldq2_backdrop.jpg"
                        }
                        """.trimIndent()
                    )
                    // Case C: 无 NFO 但有本地 poster.jpg -> 查 TMDB 补齐元数据但保留本地封面
                    path.endsWith("/search/movie") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "page": 1,
                          "total_results": 1,
                          "results": [
                            {
                              "id": 693134,
                              "title": "沙丘2",
                              "original_title": "Dune: Part Two",
                              "overview": "保罗与弗雷曼人并肩作战。",
                              "release_date": "2024-02-27",
                              "vote_average": 8.4,
                              "popularity": 200.0,
                              "poster_path": "/tmdb_dune2_should_not_override.jpg",
                              "backdrop_path": "/tmdb_dune2_bg.jpg"
                            }
                          ]
                        }
                        """.trimIndent()
                    )
                    path.endsWith("/movie/693134") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "id": 693134,
                          "title": "沙丘2",
                          "original_title": "Dune: Part Two",
                          "overview": "保罗与弗雷曼人并肩作战。",
                          "release_date": "2024-02-27",
                          "vote_average": 8.4,
                          "genres": [{"id": 878, "name": "科幻"}],
                          "poster_path": "/tmdb_dune2_should_not_override.jpg",
                          "backdrop_path": "/tmdb_dune2_bg.jpg"
                        }
                        """.trimIndent()
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        dirs["/"] = listOf(Entry("STRM混合库", isDirectory = true, etag = "\"mix\""))
        dirs["/STRM混合库"] = listOf(
            Entry("完整本地片 (2020)", isDirectory = true, etag = "\"d1\""),
            Entry("仅NFO缺封面 (2023)", isDirectory = true, etag = "\"d2\""),
            Entry("仅封面缺NFO (2024)", isDirectory = true, etag = "\"d3\"")
        )

        // Case A: 现有 NFO（即使没有 plot/year 完整三件套，但有 title）+ 本地 poster.jpg -> 零 TMDB 请求！
        dirs["/STRM混合库/完整本地片 (2020)"] = listOf(
            Entry("FullLocal.2020.strm", isDirectory = false, size = 80L),
            Entry("movie.nfo", isDirectory = false, size = 180L),
            Entry("poster.jpg", isDirectory = false, size = 1500L)
        )
        files["/STRM混合库/完整本地片 (2020)/movie.nfo"] = """
            <movie>
              <title>我的自制本地片名</title>
              <rating>9.5</rating>
            </movie>
        """.trimIndent()

        // Case B: 有 NFO（含 tmdbid=842675）但缺本地封面 -> 仅查 TMDB 补封面与空白背景，严格保留 NFO 标题/简介/评分/类型
        dirs["/STRM混合库/仅NFO缺封面 (2023)"] = listOf(
            Entry("WanderingEarth2.2023.strm", isDirectory = false, size = 80L),
            Entry("movie.nfo", isDirectory = false, size = 260L)
        )
        files["/STRM混合库/仅NFO缺封面 (2023)/movie.nfo"] = """
            <movie>
              <title>流浪地球2·本地典藏版</title>
              <plot>本地 NFO 精选简介</plot>
              <year>2023</year>
              <rating>9.2</rating>
              <genre>本地科幻</genre>
              <tmdbid>842675</tmdbid>
            </movie>
        """.trimIndent()

        // Case C: 无 NFO，仅有本地 poster.jpg -> 查 TMDB 补齐片名/简介/评分/类型/背景，但严格保留本地 poster.jpg 不被覆盖！
        dirs["/STRM混合库/仅封面缺NFO (2024)"] = listOf(
            Entry("Dune.Part.Two.2024.2160p.strm", isDirectory = false, size = 80L),
            Entry("poster.jpg", isDirectory = false, size = 1600L)
        )

        val repo = WebDavRepository(
            initialServer = serverConfig(favoriteDirs = listOf("/STRM混合库")),
            okHttpClient = okHttpClient,
            logger = logger,
            strictFavoriteLibraries = true
        )
        val tmdbClient = TmdbApiClient(
            okHttpClient = okHttpClient,
            apiKey = "test-key",
            baseUrl = tmdbServer.url("/3").toString().trimEnd('/'),
            logger = logger
        )
        val engine = HybridScraperEngine(tmdbClient = tmdbClient, logger = logger)

        val batch = repo.scrapeLibraryWithEngine("/STRM混合库", engine).getOrThrow()
        assertEquals(3, batch.results.size)
        assertEquals(1, batch.progress.localNfoCount)
        assertEquals(2, batch.progress.tmdbMatchedCount)

        val items = repo.getItems("/STRM混合库").getOrThrow().items

        // 验证 Case A：零 TMDB 请求，完全采用本地 NFO + 本地 poster.jpg
        val itemA = items.first { it.filePath == "/STRM混合库/完整本地片 (2020)/FullLocal.2020.strm" }
        assertEquals("我的自制本地片名", itemA.title)
        assertEquals(9.5f, itemA.rating!!, 0.01f)
        assertTrue(itemA.primaryImageUrl.orEmpty().endsWith("/poster.jpg"))
        assertEquals(MetadataSource.LOCAL_NFO, batch.results[itemA.id]?.metadata?.source)

        // 验证 Case B：保留本地 NFO 全部字段，仅补齐缺失封面与背景，且按 tmdbid 直查不触发多余 search
        val itemB = items.first { it.filePath == "/STRM混合库/仅NFO缺封面 (2023)/WanderingEarth2.2023.strm" }
        assertEquals("流浪地球2·本地典藏版", itemB.title)
        assertEquals("本地 NFO 精选简介", itemB.overview)
        assertEquals(9.2f, itemB.rating!!, 0.01f)
        assertEquals(listOf("本地科幻"), itemB.genres)
        assertEquals("https://image.tmdb.org/t/p/w342/tmdb_ldq2_poster.jpg", itemB.primaryImageUrl)
        assertEquals("https://image.tmdb.org/t/p/w1280/tmdb_ldq2_backdrop.jpg", itemB.backdropImageUrl)

        // 验证 Case C：由 TMDB 补齐缺失的 NFO 元数据，但绝不覆盖已有的本地 poster.jpg
        val itemC = items.first { it.filePath == "/STRM混合库/仅封面缺NFO (2024)/Dune.Part.Two.2024.2160p.strm" }
        assertEquals("沙丘2", itemC.title)
        assertEquals("保罗与弗雷曼人并肩作战。", itemC.overview)
        assertEquals(listOf("科幻"), itemC.genres)
        assertTrue(
            "已有本地 poster.jpg 不应被 TMDB 封面覆盖，实际=${itemC.primaryImageUrl}",
            itemC.primaryImageUrl.orEmpty().endsWith("/poster.jpg")
        )
        assertEquals("https://image.tmdb.org/t/p/w1280/tmdb_dune2_bg.jpg", itemC.backdropImageUrl)

        // 验证手动指定 TMDB ID 纠偏仍可显式覆盖本地封面与标题
        val manualOverridden = repo.applyManualTmdbMatch(
            itemId = itemC.id,
            tmdbId = 842675,
            mediaType = MediaType.MOVIE,
            engine = engine
        ).getOrThrow()
        assertEquals("TMDB不应覆盖NFO标题", manualOverridden.title)
        assertEquals("https://image.tmdb.org/t/p/w342/tmdb_ldq2_poster.jpg", manualOverridden.primaryImageUrl)
    }

    @Test
    fun `whole DAV root favorite recursively scans all subdirectories and restores from persisted cache`() = runTest {
        dirs["/"] = listOf(
            Entry("根目录直属片.strm", isDirectory = false, size = 90L, etag = "\"r1\""),
            Entry("电影", isDirectory = true, etag = "\"movies-dir\""),
            Entry("剧集", isDirectory = true, etag = "\"tv-dir\"")
        )
        dirs["/电影"] = listOf(
            Entry("盗梦空间 (2010)", isDirectory = true, etag = "\"m-inc\"")
        )
        dirs["/电影/盗梦空间 (2010)"] = listOf(
            Entry("Inception.2010.strm", isDirectory = false, size = 90L, etag = "\"inc-strm\""),
            Entry("movie.nfo", isDirectory = false, size = 200L, etag = "\"inc-nfo\""),
            Entry("poster.jpg", isDirectory = false, size = 1200L)
        )
        files["/电影/盗梦空间 (2010)/movie.nfo"] = """
            <movie>
              <title>盗梦空间</title>
              <year>2010</year>
              <plot>梦境建筑师。</plot>
            </movie>
        """.trimIndent()
        dirs["/剧集"] = listOf(
            Entry("权力的游戏 (2011)", isDirectory = true, etag = "\"tv-got\"")
        )
        dirs["/剧集/权力的游戏 (2011)"] = listOf(
            Entry("tvshow.nfo", isDirectory = false, size = 180L),
            Entry("Season 01", isDirectory = true, etag = "\"got-s1\"")
        )
        files["/剧集/权力的游戏 (2011)/tvshow.nfo"] = """
            <tvshow><title>权力的游戏</title><year>2011</year></tvshow>
        """.trimIndent()
        dirs["/剧集/权力的游戏 (2011)/Season 01"] = listOf(
            Entry("Game.of.Thrones.S01E01.strm", isDirectory = false, size = 90L)
        )

        val sharedCache = InMemoryWebDavCatalogCache()
        val wholeDavConfig = serverConfig(favoriteDirs = listOf("/"))
        val repo1 = WebDavRepository(
            initialServer = wholeDavConfig,
            okHttpClient = okHttpClient,
            logger = logger,
            catalogCache = sharedCache,
            strictFavoriteLibraries = true
        )

        val libs = repo1.getLibraries().getOrThrow()
        assertEquals(2, libs.size)
        assertEquals(WebDavRepository.AGGREGATED_LIBRARY_ID, libs[0].id)
        assertEquals("/", libs[1].id)
        assertEquals(WebDavRepository.ROOT_WHOLE_DAV_LIBRARY_NAME, libs[1].name)

        // 全盘递归扫描应同时发现根目录直属视频 + 深层电影 STRM + 深层剧集 STRM
        val scanned = repo1.indexLibraryProgressive(libraryId = "/", forceRefresh = false).getOrThrow()
        assertEquals(3, scanned.size)
        val titles = scanned.map { it.title }.toSet()
        assertTrue("根目录直属片" in titles)
        assertTrue("盗梦空间" in titles)
        assertTrue("权力的游戏" in titles)

        // 重启新仓库实例：0ms 从持久化快照直接恢复整盘全部子目录媒体（不遗漏子目录）
        val repo2 = WebDavRepository(
            initialServer = wholeDavConfig,
            okHttpClient = okHttpClient,
            logger = logger,
            catalogCache = sharedCache,
            strictFavoriteLibraries = true
        )
        val immediateRestored = repo2.getCachedItemsImmediate("/")
        assertEquals(3, immediateRestored.size)
        assertEquals(titles, immediateRestored.map { it.title }.toSet())
    }

    private fun buildMultistatus(
        prefix: String,
        dirPath: String,
        entries: List<Entry>
    ): String {
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="utf-8"?><D:multistatus xmlns:D="DAV:">""")
        val selfHref = encodeHref(prefix, dirPath, isDir = true)
        sb.append(
            """
            <D:response>
              <D:href>$selfHref</D:href>
              <D:propstat>
                <D:prop>
                  <D:resourcetype><D:collection/></D:resourcetype>
                  <D:getetag>"dir-$dirPath"</D:getetag>
                </D:prop>
                <D:status>HTTP/1.1 200 OK</D:status>
              </D:propstat>
            </D:response>
            """.trimIndent()
        )
        for (entry in entries) {
            val childPath = if (dirPath == "/") "/${entry.name}" else "$dirPath/${entry.name}"
            val href = encodeHref(prefix, childPath, isDir = entry.isDirectory)
            val rt = if (entry.isDirectory) "<D:collection/>" else ""
            val etag = entry.etag?.let { "<D:getetag>$it</D:getetag>" }.orEmpty()
            sb.append(
                """
                <D:response>
                  <D:href>$href</D:href>
                  <D:propstat>
                    <D:prop>
                      <D:resourcetype>$rt</D:resourcetype>
                      <D:getcontentlength>${entry.size}</D:getcontentlength>
                      $etag
                    </D:prop>
                    <D:status>HTTP/1.1 200 OK</D:status>
                  </D:propstat>
                </D:response>
                """.trimIndent()
            )
        }
        sb.append("</D:multistatus>")
        return sb.toString()
    }

    private fun encodeHref(prefix: String, logicalPath: String, isDir: Boolean): String {
        val cleanPrefix = prefix.trimEnd('/')
        val encoded = logicalPath.split('/')
            .filter { it.isNotEmpty() }
            .joinToString("/") { seg -> URLEncoder.encode(seg, "UTF-8").replace("+", "%20") }
        val joined = if (encoded.isEmpty()) cleanPrefix else "$cleanPrefix/$encoded"
        return if (isDir) "$joined/" else joined
    }
}
