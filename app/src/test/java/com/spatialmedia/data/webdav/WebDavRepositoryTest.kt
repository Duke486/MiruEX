package com.spatialmedia.data.webdav

import com.spatialmedia.data.scraper.AiMetadataFallbackClient
import com.spatialmedia.data.scraper.HybridScraperEngine
import com.spatialmedia.data.scraper.ScrapeItemResult
import com.spatialmedia.data.scraper.ScrapePhase
import com.spatialmedia.data.scraper.ScrapeProgress
import com.spatialmedia.data.scraper.TmdbApiClient
import com.spatialmedia.data.security.RedactingDiagnosticLogger
import com.spatialmedia.domain.MediaItem
import com.spatialmedia.domain.MediaSortBy
import com.spatialmedia.domain.MediaType
import com.spatialmedia.domain.ServerConfig
import com.spatialmedia.domain.SourceType
import com.spatialmedia.domain.StereoLayout
import com.spatialmedia.domain.VideoProjection
import com.spatialmedia.player.VideoProjectionDetector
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.URLEncoder
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class WebDavRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var mockServer: MockWebServer
    private lateinit var okHttpClient: OkHttpClient
    private lateinit var logger: RedactingDiagnosticLogger

    private data class FakeEntry(
        val name: String,
        val isDirectory: Boolean,
        val size: Long = 0L,
        val etag: String? = null,
        val lastModified: String = "Mon, 01 Jan 2024 12:00:00 GMT",
        val contentType: String? = null
    )

    private val fakeDirs = ConcurrentHashMap<String, Pair<String?, List<FakeEntry>>>()
    private val fakeFiles = ConcurrentHashMap<String, String>()
    private val propfindCounts = ConcurrentHashMap<String, AtomicInteger>()
    private val getCounts = ConcurrentHashMap<String, AtomicInteger>()

    @Before
    fun setUp() {
        fakeDirs.clear()
        fakeFiles.clear()
        propfindCounts.clear()
        getCounts.clear()

        mockServer = MockWebServer()
        mockServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val rawPath = request.path.orEmpty().substringBefore('?')
                val decoded = rawPath
                    .split('/')
                    .filter { it.isNotEmpty() }
                    .map(WebDavClient::percentDecode)
                val stripped = if (decoded.firstOrNull() == "dav") decoded.drop(1) else decoded
                val normalized = if (stripped.isEmpty()) "/" else "/" + stripped.joinToString("/")

                return when (request.method) {
                    "PROPFIND" -> {
                        propfindCounts.computeIfAbsent(normalized) { AtomicInteger(0) }.incrementAndGet()
                        val dirRecord = fakeDirs[normalized]
                            ?: return MockResponse().setResponseCode(404)
                        val xml = buildMultistatusXml("/dav", normalized, dirRecord.first, dirRecord.second)
                        MockResponse().setResponseCode(207).setBody(xml)
                    }
                    "GET" -> {
                        getCounts.computeIfAbsent(normalized) { AtomicInteger(0) }.incrementAndGet()
                        val content = fakeFiles[normalized]
                            ?: return MockResponse().setResponseCode(404)
                        MockResponse().setResponseCode(200).setBody(content)
                    }
                    else -> MockResponse().setResponseCode(405)
                }
            }
        }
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

    private fun serverConfig(): ServerConfig = ServerConfig(
        id = "srv-webdav-nas",
        name = "家庭 NAS",
        type = SourceType.WEBDAV,
        baseUrl = mockServer.url("/dav").toString().trimEnd('/'),
        username = "demo_user",
        password = "nas-secret-password",
        customUserAgent = "SpatialCinemaVR/Test",
        customHeaders = mapOf("X-NAS-Client" to "Quest3")
    )

    private fun registerVirtualLibraryFixture() {
        fakeDirs["/"] = "\"root-v1\"" to listOf(
            FakeEntry("电影", isDirectory = true, etag = "\"lib-movies-v1\""),
            FakeEntry("剧集", isDirectory = true, etag = "\"lib-tv-v1\""),
            FakeEntry("VR全景", isDirectory = true, etag = "\"lib-vr-v1\""),
            FakeEntry("根目录测试片.mp4", isDirectory = false, size = 2048L, etag = "\"root-vid-1\""),
            FakeEntry(".DS_Store", isDirectory = false, size = 128L)
        )

        // Movies library with NFO, poster, fanart, same-name subtitles, excluded .iso, and hidden file
        fakeDirs["/电影"] = "\"lib-movies-v1\"" to listOf(
            FakeEntry("流浪地球2 (2023)", isDirectory = true, etag = "\"movie-ldq-v1\""),
            FakeEntry("阿凡达 2 (2022)", isDirectory = true, etag = "\"movie-avatar-v1\""),
            FakeEntry("蓝光原盘.iso", isDirectory = false, size = 50_000_000L)
        )

        fakeDirs["/电影/流浪地球2 (2023)"] = "\"movie-ldq-v1\"" to listOf(
            FakeEntry(
                name = "流浪地球2.2023.2160p.mkv",
                isDirectory = false,
                size = 8_000_000L,
                etag = "\"ldq-mkv-1\"",
                lastModified = "Wed, 10 Jan 2024 10:00:00 GMT"
            ),
            FakeEntry("._流浪地球2.2023.2160p.mkv", isDirectory = false, size = 4096L),
            FakeEntry("movie.nfo", isDirectory = false, size = 512L, etag = "\"ldq-nfo-1\""),
            FakeEntry("poster.jpg", isDirectory = false, size = 2000L),
            FakeEntry("fanart.jpg", isDirectory = false, size = 4000L),
            FakeEntry("流浪地球2.2023.2160p.chs.ass", isDirectory = false, size = 1000L),
            FakeEntry("流浪地球2.2023.2160p.en.vtt", isDirectory = false, size = 900L),
            FakeEntry("流浪地球2.2023.2160p.zh.srt", isDirectory = false, size = 1100L)
        )
        fakeFiles["/电影/流浪地球2 (2023)/movie.nfo"] = """
            <movie>
              <title>流浪地球2</title>
              <originaltitle>The Wandering Earth II</originaltitle>
              <plot>人类启动移山计划与数字生命计划。</plot>
              <year>2023</year>
              <rating>8.5</rating>
              <runtime>173</runtime>
              <genre>科幻</genre>
              <genre>灾难</genre>
              <tmdbid>842675</tmdbid>
            </movie>
        """.trimIndent()

        fakeDirs["/电影/阿凡达 2 (2022)"] = "\"movie-avatar-v1\"" to listOf(
            FakeEntry(
                name = "Avatar.The.Way.of.Water.2022.3D.SBS.mkv",
                isDirectory = false,
                size = 9_000_000L,
                etag = "\"av2-mkv-1\"",
                lastModified = "Mon, 01 Jan 2024 08:00:00 GMT"
            ),
            FakeEntry("folder.png", isDirectory = false, size = 1500L),
            FakeEntry("backdrop.jpg", isDirectory = false, size = 3500L),
            FakeEntry("Avatar.The.Way.of.Water.2022.3D.SBS.srt", isDirectory = false, size = 800L)
        )

        // TV library with Show/Season 01/Show.S01E01.mkv structure
        fakeDirs["/剧集"] = "\"lib-tv-v1\"" to listOf(
            FakeEntry("三体 (2023)", isDirectory = true, etag = "\"show-3body-v1\"")
        )
        fakeDirs["/剧集/三体 (2023)"] = "\"show-3body-v1\"" to listOf(
            FakeEntry("tvshow.nfo", isDirectory = false, size = 400L, etag = "\"3body-nfo-1\""),
            FakeEntry("poster.jpg", isDirectory = false, size = 1200L),
            FakeEntry("fanart.jpg", isDirectory = false, size = 2400L),
            FakeEntry("season01-poster.jpg", isDirectory = false, size = 1100L),
            FakeEntry("Season 01", isDirectory = true, etag = "\"3body-s1-v1\"")
        )
        fakeFiles["/剧集/三体 (2023)/tvshow.nfo"] = """
            <tvshow>
              <title>三体</title>
              <plot>地球往事。</plot>
              <year>2023</year>
              <rating>8.8</rating>
              <genre>科幻</genre>
            </tvshow>
        """.trimIndent()

        fakeDirs["/剧集/三体 (2023)/Season 01"] = "\"3body-s1-v1\"" to listOf(
            FakeEntry("ThreeBody.S01E01.mkv", isDirectory = false, size = 5000L, etag = "\"ep1-1\""),
            FakeEntry("ThreeBody.S01E01.nfo", isDirectory = false, size = 300L, etag = "\"ep1-nfo-1\""),
            FakeEntry("ThreeBody.S01E01.zh.srt", isDirectory = false, size = 500L),
            FakeEntry("ThreeBody.S01E02.mkv", isDirectory = false, size = 5200L, etag = "\"ep2-1\"")
        )
        fakeFiles["/剧集/三体 (2023)/Season 01/ThreeBody.S01E01.nfo"] = """
            <episodedetails>
              <title>科学边界</title>
              <season>1</season>
              <episode>1</episode>
              <plot>物理规律不再存在。</plot>
              <runtime>46</runtime>
            </episodedetails>
        """.trimIndent()

        // VR library
        fakeDirs["/VR全景"] = "\"lib-vr-v1\"" to listOf(
            FakeEntry("Tokyo_Walk_VR180_SBS.mp4", isDirectory = false, size = 6000L, etag = "\"vr-1\"")
        )
    }

    @Test
    fun `authenticate and getLibraries map top-level directories plus root videos library`() = runTest {
        registerVirtualLibraryFixture()
        val cache = FileWebDavCatalogCache(tempFolder.newFolder("cache-libs"))
        val repo = WebDavRepository(
            initialServer = serverConfig(),
            okHttpClient = okHttpClient,
            logger = logger,
            catalogCache = cache,
            formatDetector = VideoProjectionDetector::detect
        )

        val authResult = repo.authenticate(serverConfig())
        assertTrue(authResult.isSuccess)

        val libs = repo.getLibraries().getOrThrow()
        assertEquals(4, libs.size)
        assertEquals(WebDavRepository.ROOT_VIDEOS_LIBRARY_NAME, libs[0].name)
        assertEquals("/", libs[0].id)

        val names = libs.map { it.name }
        assertTrue(names.containsAll(listOf("全部视频", "电影", "剧集", "VR全景")))

        val tvLib = libs.first { it.name == "剧集" }
        assertEquals("tvshows", tvLib.collectionType)

        // Root direct videos library should only contain the direct root video
        val rootItems = repo.getItems("/").getOrThrow()
        assertEquals(1, rootItems.totalCount)
        assertEquals("根目录测试片", rootItems.items[0].title)
    }

    @Test
    fun `movies index applies NFO metadata, matches artwork and subtitles, excludes iso, and supports search and sort`() = runTest {
        registerVirtualLibraryFixture()
        val repo = WebDavRepository(
            initialServer = serverConfig(),
            okHttpClient = okHttpClient,
            logger = logger,
            formatDetector = VideoProjectionDetector::detect,
            progressEmitThrottleMs = 0L
        )

        val page = repo.getItems(libraryId = "/电影", sortBy = MediaSortBy.YEAR).getOrThrow()
        assertEquals(2, page.totalCount)

        // First by YEAR descending: 流浪地球2 (2023)
        val ldq = page.items[0]
        assertEquals("流浪地球2", ldq.title)
        assertEquals("The Wandering Earth II", ldq.originalTitle)
        assertEquals(MediaType.MOVIE, ldq.type)
        assertEquals(2023, ldq.year)
        assertEquals(8.5f, ldq.rating!!, 0.01f)
        assertEquals(listOf("科幻", "灾难"), ldq.genres)
        assertTrue(ldq.primaryImageUrl.orEmpty().endsWith("/poster.jpg"))
        assertTrue(ldq.backdropImageUrl.orEmpty().endsWith("/fanart.jpg"))

        // Second: 阿凡达 2 (2022) without NFO, using folder title/year + folder.png / backdrop.jpg
        val avatar = page.items[1]
        assertEquals("阿凡达 2", avatar.title)
        assertEquals(2022, avatar.year)
        assertTrue(avatar.primaryImageUrl.orEmpty().endsWith("/folder.png"))
        assertTrue(avatar.backdropImageUrl.orEmpty().endsWith("/backdrop.jpg"))

        // Search filter
        val searched = repo.getItems(libraryId = "/电影", searchQuery = "移山计划").getOrThrow()
        assertEquals(1, searched.totalCount)
        assertEquals("流浪地球2", searched.items[0].title)

        // Resolve playback for 流浪地球2 -> verifies auth headers, UA, encoded URL, and sorted subtitles
        val ldqSpec = repo.resolvePlayback(ldq).getOrThrow()
        assertEquals("SpatialCinemaVR/Test", ldqSpec.userAgent)
        assertEquals("Quest3", ldqSpec.requestHeaders["X-NAS-Client"])
        assertEquals(
            Credentials.basic("demo_user", "nas-secret-password", Charsets.UTF_8),
            ldqSpec.requestHeaders["Authorization"]
        )
        assertEquals(VideoProjection.CURVED_2D, ldqSpec.detectedFormat.projection)
        assertEquals(StereoLayout.MONO, ldqSpec.detectedFormat.stereoLayout)
        assertEquals(3, ldqSpec.externalSubtitles.size)
        // Highest priority Chinese subtitle (.chs.ass) comes first and is marked default
        assertEquals("zh-Hans", ldqSpec.externalSubtitles[0].language)
        assertEquals("简体中文", ldqSpec.externalSubtitles[0].title)
        assertEquals("text/x-ssa", ldqSpec.externalSubtitles[0].mimeType)
        assertTrue(ldqSpec.externalSubtitles[0].isDefault)
        assertEquals("zh", ldqSpec.externalSubtitles[1].language)
        assertEquals("application/x-subrip", ldqSpec.externalSubtitles[1].mimeType)
        assertEquals("en", ldqSpec.externalSubtitles[2].language)
        assertEquals("text/vtt", ldqSpec.externalSubtitles[2].mimeType)

        // Resolve playback for Avatar 3D SBS -> verifies automatic 3D SBS detection
        val avatarSpec = repo.resolvePlayback(avatar).getOrThrow()
        assertEquals(VideoProjection.FLAT_2D, avatarSpec.detectedFormat.projection)
        assertEquals(StereoLayout.SIDE_BY_SIDE, avatarSpec.detectedFormat.stereoLayout)
        assertEquals(1, avatarSpec.externalSubtitles.size)

        // Resolve playback for VR180 SBS
        val vrItems = repo.getItems("/VR全景").getOrThrow()
        assertEquals(1, vrItems.totalCount)
        val vrSpec = repo.resolvePlayback(vrItems.items[0]).getOrThrow()
        assertEquals(VideoProjection.VR180, vrSpec.detectedFormat.projection)
        assertEquals(StereoLayout.SIDE_BY_SIDE, vrSpec.detectedFormat.stereoLayout)
    }

    @Test
    fun `tv series structure exposes seasons, episodes, episode NFO, and subtitle mounting`() = runTest {
        registerVirtualLibraryFixture()
        val repo = WebDavRepository(
            initialServer = serverConfig(),
            okHttpClient = okHttpClient,
            logger = logger,
            formatDetector = VideoProjectionDetector::detect,
            progressEmitThrottleMs = 0L
        )

        val tvPage = repo.getItems("/剧集").getOrThrow()
        assertEquals(1, tvPage.totalCount)
        val series = tvPage.items[0]
        assertEquals(MediaType.SERIES, series.type)
        assertEquals("三体", series.title)
        assertEquals(8.8f, series.rating!!, 0.01f)

        val seasons = repo.getSeasons(series.id).getOrThrow()
        assertEquals(1, seasons.size)
        assertEquals(1, seasons[0].seasonNumber)
        assertEquals("第 1 季", seasons[0].name)
        assertEquals(2, seasons[0].episodeCount)
        assertTrue(seasons[0].primaryImageUrl.orEmpty().endsWith("/season01-poster.jpg"))

        val episodes = repo.getEpisodes(series.id, seasons[0].id).getOrThrow()
        assertEquals(2, episodes.size)
        assertEquals(1, episodes[0].episodeNumber)
        assertEquals("科学边界", episodes[0].title)
        assertEquals("物理规律不再存在。", episodes[0].overview)
        assertEquals(2, episodes[1].episodeNumber)
        assertEquals("第 2 集", episodes[1].title)

        val ep1Detail = repo.getItemDetail(episodes[0].id).getOrThrow()
        assertEquals(MediaType.EPISODE, ep1Detail.type)
        assertEquals("三体", ep1Detail.seriesName)

        val ep1Spec = repo.resolvePlayback(ep1Detail).getOrThrow()
        assertEquals(1, ep1Spec.externalSubtitles.size)
        assertEquals("zh", ep1Spec.externalSubtitles[0].language)
    }

    @Test
    fun `incremental cache skips unchanged directories and NFOs across repository restarts and persists playback progress`() = runTest {
        registerVirtualLibraryFixture()
        val cacheDir = tempFolder.newFolder("cache-incremental")
        val fileCache = FileWebDavCatalogCache(cacheDir)
        val fakeClock = AtomicLong(1_700_000_000_000L)

        // First cold scan
        val repo1 = WebDavRepository(
            initialServer = serverConfig(),
            okHttpClient = okHttpClient,
            logger = logger,
            catalogCache = fileCache,
            formatDetector = VideoProjectionDetector::detect,
            clock = { fakeClock.incrementAndGet() }
        )

        repo1.getLibraries().getOrThrow()
        val moviesFirst = repo1.getItems("/电影").getOrThrow()
        assertEquals(2, moviesFirst.totalCount)
        val ldq = moviesFirst.items.first { it.title == "流浪地球2" }

        assertEquals(1, propfindCounts["/电影/流浪地球2 (2023)"]?.get())
        assertEquals(1, getCounts["/电影/流浪地球2 (2023)/movie.nfo"]?.get())

        // Report watch progress and persist to disk cache
        val spec = repo1.resolvePlayback(ldq).getOrThrow()
        repo1.reportPlaybackStart(spec, positionMs = 10_000L).getOrThrow()
        repo1.reportPlaybackProgress(spec, positionMs = 120_000L, isPaused = false).getOrThrow()
        repo1.reportPlaybackStopped(spec, positionMs = 180_000L).getOrThrow()

        // Second repository instance sharing persisted FileWebDavCatalogCache
        val repo2 = WebDavRepository(
            initialServer = serverConfig(),
            okHttpClient = okHttpClient,
            logger = logger,
            catalogCache = fileCache,
            formatDetector = VideoProjectionDetector::detect,
            clock = { fakeClock.incrementAndGet() }
        )

        // Continue watching works immediately from persisted cache without rescanning
        val continueWatching = repo2.getContinueWatching().getOrThrow()
        assertEquals(1, continueWatching.size)
        assertEquals("流浪地球2", continueWatching[0].title)
        assertEquals(180_000L, continueWatching[0].positionMs)

        // Trigger library scan on repo2: parent "/电影" is checked, unchanged child dirs & NFOs are SKIPPED!
        val moviesSecond = repo2.getItems("/电影").getOrThrow()
        assertEquals(2, moviesSecond.totalCount)
        assertEquals(
            "目录 ETag 未变化时应跳过子目录重复 PROPFIND",
            1,
            propfindCounts["/电影/流浪地球2 (2023)"]?.get()
        )
        assertEquals(
            "NFO ETag 未变化时应跳过重复下载",
            1,
            getCounts["/电影/流浪地球2 (2023)/movie.nfo"]?.get()
        )

        // Resolve playback on repo2 automatically resumes at persisted 180_000ms
        val resumedSpec = repo2.resolvePlayback(moviesSecond.items.first { it.title == "流浪地球2" }).getOrThrow()
        assertEquals(180_000L, resumedSpec.startPositionMs)

        // Completing >= 92% of runtime marks item played and removes from continue watching
        val nearEndMs = (ldq.durationMs * 0.95).toLong()
        assertTrue(nearEndMs > 0L)
        repo2.reportPlaybackStopped(resumedSpec, positionMs = nearEndMs).getOrThrow()
        val afterFinish = repo2.getContinueWatching().getOrThrow()
        assertTrue(afterFinish.isEmpty())
    }

    @Test
    fun `scrapes WebDAV library with HybridScraperEngine, persists across restarts with zero repeat TMDB calls, and supports manual rematch`() = runTest {
        fakeDirs["/"] = "\"root-scrape\"" to listOf(
            FakeEntry("未刮削电影", isDirectory = true, etag = "\"lib-unscraped\"")
        )
        fakeDirs["/未刮削电影"] = "\"lib-unscraped\"" to listOf(
            FakeEntry("Dune.Part.Two.2024.2160p.WEB-DL.HDR.mkv", isDirectory = false, size = 10_000_000L, etag = "\"dune-file\"")
        )

        val tmdbRequests = AtomicInteger(0)
        val tmdbServer = MockWebServer()
        tmdbServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                tmdbRequests.incrementAndGet()
                val path = request.requestUrl?.encodedPath.orEmpty()
                return when {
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
                              "overview": "保罗·厄崔迪与弗雷曼人联手踏上复仇之路。",
                              "release_date": "2024-02-27",
                              "vote_average": 8.4,
                              "poster_path": "/dune2_poster.jpg",
                              "backdrop_path": "/dune2_bg.jpg"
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
                          "overview": "保罗·厄崔迪与弗雷曼人联手踏上复仇之路。",
                          "release_date": "2024-02-27",
                          "vote_average": 8.4,
                          "poster_path": "/dune2_poster.jpg",
                          "backdrop_path": "/dune2_bg.jpg",
                          "genres": [{"id": 878, "name": "科幻"}]
                        }
                        """.trimIndent()
                    )
                    path.endsWith("/movie/157336") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "id": 157336,
                          "title": "星际穿越",
                          "original_title": "Interstellar",
                          "overview": "穿越虫洞寻找人类新家园。",
                          "release_date": "2014-11-05",
                          "vote_average": 8.7,
                          "poster_path": "/interstellar_poster.jpg",
                          "backdrop_path": "/interstellar_bg.jpg",
                          "genres": [{"id": 878, "name": "科幻"}, {"id": 18, "name": "剧情"}]
                        }
                        """.trimIndent()
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        tmdbServer.start()

        try {
            val cache = FileWebDavCatalogCache(tempFolder.newFolder("scrape-cache"))
            val tmdbClient = TmdbApiClient(
                okHttpClient = okHttpClient,
                apiKey = "test-tmdb-key",
                baseUrl = tmdbServer.url("/3").toString().trimEnd('/'),
                logger = logger
            )
            val engine = HybridScraperEngine(tmdbClient = tmdbClient, logger = logger)

            val repo1 = WebDavRepository(
                initialServer = serverConfig(),
                okHttpClient = okHttpClient,
                logger = logger,
                catalogCache = cache
            )
            repo1.authenticate(serverConfig()).getOrThrow()
            val batch1 = repo1.scrapeLibraryWithEngine("/未刮削电影", engine, forceRescrape = false).getOrThrow()
            assertEquals(1, batch1.progress.matchedCount)
            assertTrue(tmdbRequests.get() >= 1)

            val scrapedItems1 = repo1.getItems("/未刮削电影").getOrThrow().items
            assertEquals(1, scrapedItems1.size)
            val dune = scrapedItems1.first()
            assertEquals("沙丘2", dune.title)
            assertEquals(2024, dune.year)
            assertEquals("https://image.tmdb.org/t/p/w342/dune2_poster.jpg", dune.primaryImageUrl)
            assertEquals("https://image.tmdb.org/t/p/w1280/dune2_bg.jpg", dune.backdropImageUrl)

            // Cold restart with fresh repository instance sharing disk cache
            val requestsBeforeSecondRun = tmdbRequests.get()
            val repo2 = WebDavRepository(
                initialServer = serverConfig(),
                okHttpClient = okHttpClient,
                logger = logger,
                catalogCache = cache
            )
            val batch2 = repo2.scrapeLibraryWithEngine("/未刮削电影", engine, forceRescrape = false).getOrThrow()
            assertEquals(0, batch2.results.size)
            assertEquals("Second incremental scrape must consume zero TMDB requests", requestsBeforeSecondRun, tmdbRequests.get())

            val persistedDune = repo2.getItemDetail(dune.id).getOrThrow()
            assertEquals("沙丘2", persistedDune.title)
            assertEquals("https://image.tmdb.org/t/p/w342/dune2_poster.jpg", persistedDune.primaryImageUrl)

            // Manual TMDB ID rematch override
            val rematched = repo2.applyManualTmdbMatch(
                itemId = dune.id,
                tmdbId = 157336,
                mediaType = MediaType.MOVIE,
                engine = engine
            ).getOrThrow()
            assertEquals("星际穿越", rematched.title)
            assertEquals(2014, rematched.year)
            assertEquals("https://image.tmdb.org/t/p/w342/interstellar_poster.jpg", rematched.primaryImageUrl)
        } finally {
            tmdbServer.shutdown()
        }
    }

    @Test
    fun `strict favorite-library mode mounts only starred dirs, aggregates them, preserves per-dir browsing, and skips unstarred dirs`() = runTest {
        fakeDirs["/"] = "\"root-starred\"" to listOf(
            FakeEntry("电影", isDirectory = true, etag = "\"d-movies\""),
            FakeEntry("VR精选", isDirectory = true, etag = "\"d-vr\""),
            FakeEntry("私密备份", isDirectory = true, etag = "\"d-backup\"")
        )
        fakeDirs["/电影"] = "\"d-movies\"" to listOf(
            FakeEntry("Inception.2010.2160p.mkv", isDirectory = false, size = 4_000_000L, etag = "\"m1\"")
        )
        fakeDirs["/VR精选"] = "\"d-vr\"" to listOf(
            FakeEntry("Tokyo.Walk.VR180.SBS.mp4", isDirectory = false, size = 8_000_000L, etag = "\"v1\"")
        )
        fakeDirs["/私密备份"] = "\"d-backup\"" to listOf(
            FakeEntry("DoNotScan.mp4", isDirectory = false, size = 1_000_000L, etag = "\"b1\"")
        )

        val repo = WebDavRepository(
            initialServer = serverConfig(),
            okHttpClient = okHttpClient,
            logger = logger,
            strictFavoriteLibraries = true
        )
        repo.authenticate(serverConfig()).getOrThrow()

        // 未收藏任何目录时：严格只挂媒体库目录 -> getLibraries 为空，但可以浏览目录树
        assertTrue(repo.getLibraries().getOrThrow().isEmpty())
        val rootEntries = repo.browseDirectory("/").getOrThrow()
        assertEquals(3, rootEntries.size)
        assertTrue(rootEntries.all { it.isDirectory })

        // 用户在目录右侧点星收藏 /电影 与 /VR精选（未收藏 /私密备份）
        repo.updateFavoriteDirs(listOf("/电影", "/VR精选"))

        val libs = repo.getLibraries().getOrThrow()
        assertEquals(3, libs.size)
        assertEquals(WebDavRepository.AGGREGATED_LIBRARY_ID, libs[0].id)
        assertEquals("全部影片", libs[0].name)
        assertEquals("/电影", libs[1].id)
        assertEquals("/VR精选", libs[2].id)

        // 聚合视图包含两个收藏目录的全部作品，且绝不扫描未收藏的 /私密备份
        val aggregated = repo.getItems(WebDavRepository.AGGREGATED_LIBRARY_ID).getOrThrow().items
        assertEquals(2, aggregated.size)
        assertEquals(0, propfindCounts["/私密备份"]?.get() ?: 0)

        // 同时保留按单个收藏目录浏览的能力
        val moviesOnly = repo.getItems("/电影").getOrThrow().items
        assertEquals(1, moviesOnly.size)
        assertEquals("Inception", moviesOnly.first().title)

        val vrOnly = repo.getItems("/VR精选").getOrThrow().items
        assertEquals(1, vrOnly.size)
        assertTrue(vrOnly.first().filePath!!.contains("VR180"))
    }

    @Test
    fun `indexLibraryProgressive streams BFS progress and item batches in order, persists checkpoints, and getCachedItemsImmediate serves disk cache with zero network calls`() = runTest {
        fakeDirs["/"] = "\"root-prog\"" to listOf(
            FakeEntry("大片库", isDirectory = true, etag = "\"lib-big\"")
        )
        fakeDirs["/大片库"] = "\"lib-big\"" to (1..7).map { idx ->
            FakeEntry("Movie$idx (202$idx)", isDirectory = true, etag = "\"dir-m$idx\"")
        }
        for (idx in 1..7) {
            fakeDirs["/大片库/Movie$idx (202$idx)"] = "\"dir-m$idx\"" to listOf(
                FakeEntry(
                    name = "Movie$idx.202$idx.2160p.mkv",
                    isDirectory = false,
                    size = idx * 1_000_000L,
                    etag = "\"file-m$idx\"",
                    lastModified = "Mon, 01 Jan 2024 10:0$idx:00 GMT"
                )
            )
        }

        val backingCache = FileWebDavCatalogCache(tempFolder.newFolder("progressive-cache"))
        val saveCalls = AtomicInteger(0)
        val countingCache = object : WebDavCatalogCache {
            override suspend fun load(serverId: String): WebDavCatalogSnapshot? = backingCache.load(serverId)
            override suspend fun save(snapshot: WebDavCatalogSnapshot) {
                saveCalls.incrementAndGet()
                backingCache.save(snapshot)
            }
            override suspend fun clear(serverId: String) = backingCache.clear(serverId)
        }

        val repo1 = WebDavRepository(
            initialServer = serverConfig(),
            okHttpClient = okHttpClient,
            logger = logger,
            catalogCache = countingCache,
            formatDetector = VideoProjectionDetector::detect,
            progressEmitThrottleMs = 0L
        )

        val progressEvents = Collections.synchronizedList(mutableListOf<WebDavScanProgress>())
        val itemBatches = Collections.synchronizedList(mutableListOf<List<MediaItem>>())

        val result = repo1.indexLibraryProgressive(
            libraryId = "/大片库",
            forceRefresh = false,
            onProgress = { progressEvents += it },
            onItemsBatch = { itemBatches += it }
        ).getOrThrow()

        assertEquals(7, result.size)

        // 1. 第一条进度必须立即发射「准备扫描...」且 scannedDirs == 0, isCompleted == false
        assertTrue("应至少发射初始、中间及完成进度", progressEvents.size >= 9)
        assertEquals(0, progressEvents.first().scannedDirs)
        assertEquals("准备扫描...", progressEvents.first().currentDirName)
        assertFalse(progressEvents.first().isCompleted)

        // 2. 进度中的 scannedDirs 必须严格单调不减，且最终完成态 isCompleted == true
        for (i in 1 until progressEvents.size) {
            assertTrue(
                "scannedDirs 应单调递增，实际 idx=$i prev=${progressEvents[i - 1].scannedDirs} curr=${progressEvents[i].scannedDirs}",
                progressEvents[i].scannedDirs >= progressEvents[i - 1].scannedDirs
            )
        }
        assertTrue(progressEvents.last().isCompleted)
        assertEquals(7, progressEvents.last().discoveredItems)
        assertEquals(8, progressEvents.last().scannedDirs) // 根目录 1 + 7 个子目录

        // 3. 流式批次逐步增长上屏，绝非最后一次性返回
        assertTrue("应收到多次流式批次回调，实际=${itemBatches.size}", itemBatches.size >= 2)
        assertTrue("首批推送数量应小于总数以证明流式推送", itemBatches.first().size < 7)
        assertEquals(7, itemBatches.last().size)
        for (i in 1 until itemBatches.size) {
            assertTrue(itemBatches[i].size >= itemBatches[i - 1].size)
        }

        // 4. 扫描完成后必须落盘持久化快照 => 至少 1 次 save
        assertTrue("8 个目录扫描完成应至少触发 1 次磁盘落盘，实际=${saveCalls.get()}", saveCalls.get() >= 1)

        // 5. 冷启动新实例调用 getCachedItemsImmediate：0ms 从磁盘快照秒出全部 7 部影片，0 次网络请求
        val propfindTotalBefore = propfindCounts.values.sumOf { it.get() }
        val repo2 = WebDavRepository(
            initialServer = serverConfig(),
            okHttpClient = okHttpClient,
            logger = logger,
            catalogCache = backingCache,
            formatDetector = VideoProjectionDetector::detect
        )
        val immediateItems = repo2.getCachedItemsImmediate(
            libraryId = "/大片库",
            sortBy = MediaSortBy.NAME
        )
        val propfindTotalAfter = propfindCounts.values.sumOf { it.get() }
        assertEquals(7, immediateItems.size)
        assertEquals("getCachedItemsImmediate 绝不能发起网络 PROPFIND", propfindTotalBefore, propfindTotalAfter)

        // 支持搜索过滤
        val immediateSearched = repo2.getCachedItemsImmediate(
            libraryId = "/大片库",
            searchQuery = "Movie3"
        )
        assertEquals(1, immediateSearched.size)
        assertEquals("Movie3", immediateSearched.first().title)
    }

    @Test
    fun `scrapeLibraryWithEngine emits immediate feedback, streams onItemScraped, backfills TMDB TV episode stills and persists across restarts`() = runTest {
        fakeDirs["/"] = "\"root-tv-scrape\"" to listOf(
            FakeEntry("剧集", isDirectory = true, etag = "\"lib-tv-unscraped\"")
        )
        fakeDirs["/剧集"] = "\"lib-tv-unscraped\"" to listOf(
            FakeEntry("The Last of Us (2023)", isDirectory = true, etag = "\"show-tlou\"")
        )
        fakeDirs["/剧集/The Last of Us (2023)"] = "\"show-tlou\"" to listOf(
            FakeEntry("Season 01", isDirectory = true, etag = "\"tlou-s1\"")
        )
        fakeDirs["/剧集/The Last of Us (2023)/Season 01"] = "\"tlou-s1\"" to listOf(
            FakeEntry("The.Last.of.Us.S01E01.2160p.mkv", isDirectory = false, size = 5_000_000L, etag = "\"tlou-e1\""),
            FakeEntry("The.Last.of.Us.S01E02.2160p.mkv", isDirectory = false, size = 5_200_000L, etag = "\"tlou-e2\"")
        )

        val tmdbRequests = AtomicInteger(0)
        val seasonDetailRequests = AtomicInteger(0)
        val tmdbServer = MockWebServer()
        tmdbServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                tmdbRequests.incrementAndGet()
                val path = request.requestUrl?.encodedPath.orEmpty()
                return when {
                    path.endsWith("/search/tv") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "page": 1,
                          "total_results": 1,
                          "results": [
                            {
                              "id": 100088,
                              "name": "最后生还者",
                              "original_name": "The Last of Us",
                              "overview": "现代文明崩塌二十年后的求生之旅。",
                              "first_air_date": "2023-01-15",
                              "vote_average": 8.6,
                              "popularity": 200.0,
                              "poster_path": "/tlou_poster.jpg",
                              "backdrop_path": "/tlou_bg.jpg"
                            }
                          ]
                        }
                        """.trimIndent()
                    )
                    path.endsWith("/tv/100088/season/1") -> {
                        seasonDetailRequests.incrementAndGet()
                        MockResponse().setResponseCode(200).setBody(
                            """
                            {
                              "id": 2001,
                              "name": "第 1 季",
                              "season_number": 1,
                              "episodes": [
                                {
                                  "id": 3001,
                                  "name": "当你迷失在黑暗中",
                                  "overview": "乔尔与艾莉的命运交汇。",
                                  "season_number": 1,
                                  "episode_number": 1,
                                  "still_path": "/ep1_still.jpg"
                                },
                                {
                                  "id": 3002,
                                  "name": "感染者",
                                  "overview": "穿越危机四伏的博物馆废墟。",
                                  "season_number": 1,
                                  "episode_number": 2,
                                  "still_path": "/ep2_still.jpg"
                                }
                              ]
                            }
                            """.trimIndent()
                        )
                    }
                    path.endsWith("/tv/100088") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "id": 100088,
                          "name": "最后生还者",
                          "original_name": "The Last of Us",
                          "overview": "现代文明崩塌二十年后的求生之旅。",
                          "first_air_date": "2023-01-15",
                          "vote_average": 8.6,
                          "genres": [{"id": 18, "name": "剧情"}],
                          "poster_path": "/tlou_poster.jpg",
                          "backdrop_path": "/tlou_bg.jpg"
                        }
                        """.trimIndent()
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        tmdbServer.start()

        try {
            val cache = FileWebDavCatalogCache(tempFolder.newFolder("tv-episode-scrape-cache"))
            val tmdbClient = TmdbApiClient(
                okHttpClient = okHttpClient,
                apiKey = "test-tmdb-key",
                baseUrl = tmdbServer.url("/3").toString().trimEnd('/'),
                logger = logger
            )
            val engine = HybridScraperEngine(tmdbClient = tmdbClient, logger = logger)

            val repo1 = WebDavRepository(
                initialServer = serverConfig(),
                okHttpClient = okHttpClient,
                logger = logger,
                catalogCache = cache
            )

            val progressEvents = Collections.synchronizedList(mutableListOf<ScrapeProgress>())
            val scrapedItems = Collections.synchronizedList(mutableListOf<MediaItem>())
            val scrapedItemResults = Collections.synchronizedList(mutableListOf<ScrapeItemResult>())

            // 未提前调用 getItems，直接触发刮削 -> 应立即给出初始提示、流式扫描并刮削 + 回填单集 TMDB 剧照
            val batch1 = repo1.scrapeLibraryWithEngine(
                libraryId = "/剧集",
                engine = engine,
                forceRescrape = false,
                onProgress = { progressEvents += it },
                onItemScraped = { scrapedItems += it },
                onItemResult = { scrapedItemResults += it }
            ).getOrThrow()

            assertEquals(1, batch1.progress.matchedCount)
            assertEquals(1, scrapedItemResults.size)
            assertFalse(scrapedItemResults.first().aiInvolved)
            assertEquals("TMDB 精准命中", scrapedItemResults.first().aiDetail)
            assertTrue(progressEvents.isNotEmpty())
            assertEquals(ScrapePhase.LOCAL_METADATA, progressEvents.first().phase)
            assertEquals("正在整理待刮削影片列表...", progressEvents.first().statusMessage)
            assertEquals(ScrapePhase.COMPLETED, progressEvents.last().phase)

            assertEquals(1, scrapedItems.size)
            val scrapedSeries = scrapedItems.first()
            assertEquals("最后生还者", scrapedSeries.title)
            assertEquals(100088, scrapedSeries.tmdbId)
            assertEquals("https://image.tmdb.org/t/p/w342/tlou_poster.jpg", scrapedSeries.primaryImageUrl)
            // 批量刮削不再全库预拉分季详情，改为进入剧集详情页时按需加载
            assertEquals(0, seasonDetailRequests.get())

            val seasons1 = repo1.getSeasons(scrapedSeries.id).getOrThrow()
            assertEquals(1, seasons1.size)
            val loadedSeasonMeta = repo1.ensureSeasonEpisodesMetadataLoaded(
                seriesId = scrapedSeries.id,
                seasonNumber = 1,
                engine = engine
            )
            assertTrue(loadedSeasonMeta)
            assertEquals(1, seasonDetailRequests.get())

            // 验证 getEpisodes() 叠加了 TMDB 单集标题、简介与 w300 剧照
            val episodes1 = repo1.getEpisodes(scrapedSeries.id, seasons1[0].id).getOrThrow()
            assertEquals(2, episodes1.size)
            assertEquals("当你迷失在黑暗中", episodes1[0].title)
            assertEquals("乔尔与艾莉的命运交汇。", episodes1[0].overview)
            assertEquals("https://image.tmdb.org/t/p/w300/ep1_still.jpg", episodes1[0].primaryImageUrl)
            assertEquals("感染者", episodes1[1].title)
            assertEquals("穿越危机四伏的博物馆废墟。", episodes1[1].overview)
            assertEquals("https://image.tmdb.org/t/p/w300/ep2_still.jpg", episodes1[1].primaryImageUrl)

            // 冷重启验证：从磁盘缓存直接秒出剧集与单集 TMDB 剧照，二次增量刮削零 TMDB 请求
            val tmdbBeforeRestart = tmdbRequests.get()
            val propfindBeforeRestart = propfindCounts.values.sumOf { it.get() }
            val repo2 = WebDavRepository(
                initialServer = serverConfig(),
                okHttpClient = okHttpClient,
                logger = logger,
                catalogCache = cache
            )

            val cachedSeriesList = repo2.getCachedItemsImmediate("/剧集")
            assertEquals(1, cachedSeriesList.size)
            assertEquals("最后生还者", cachedSeriesList.first().title)
            assertEquals(propfindBeforeRestart, propfindCounts.values.sumOf { it.get() })

            val persistedEpisodes = repo2.getEpisodes(scrapedSeries.id, seasons1[0].id).getOrThrow()
            assertEquals(2, persistedEpisodes.size)
            assertEquals("当你迷失在黑暗中", persistedEpisodes[0].title)
            assertEquals("https://image.tmdb.org/t/p/w300/ep1_still.jpg", persistedEpisodes[0].primaryImageUrl)
            assertEquals("感染者", persistedEpisodes[1].title)
            assertEquals("https://image.tmdb.org/t/p/w300/ep2_still.jpg", persistedEpisodes[1].primaryImageUrl)

            val batch2 = repo2.scrapeLibraryWithEngine("/剧集", engine, forceRescrape = false).getOrThrow()
            assertEquals(0, batch2.results.size)
            assertEquals(
                "二次增量刮削剧集（已含单集剧照缓存）不应再消耗 TMDB 请求",
                tmdbBeforeRestart,
                tmdbRequests.get()
            )
        } finally {
            tmdbServer.shutdown()
        }
    }

    @Test
    fun `hasFreshPersistedIndex honors TTL and MANUAL_ONLY across restarts and invalidates when a new favorite dir is added`() = runTest {
        registerVirtualLibraryFixture()
        val cache = FileWebDavCatalogCache(tempFolder.newFolder("fresh-index-cache"))
        val baseTimeMs = 1_700_000_000_000L
        val fakeNow = AtomicLong(baseTimeMs)

        val initialConfig = serverConfig().copy(favoriteDirs = listOf("/电影"))
        val repo1 = WebDavRepository(
            initialServer = initialConfig,
            okHttpClient = okHttpClient,
            logger = logger,
            catalogCache = cache,
            formatDetector = VideoProjectionDetector::detect,
            strictFavoriteLibraries = true,
            clock = { fakeNow.get() }
        )

        // 尚未扫描过：TTL 与 MANUAL_ONLY 均应返回 false
        assertEquals(0L, repo1.getLastFullScanEpochMs())
        assertFalse(repo1.hasFreshPersistedIndex("/电影"))
        assertFalse(repo1.hasFreshPersistedIndex(WebDavRepository.AGGREGATED_LIBRARY_ID))
        assertFalse(repo1.hasFreshPersistedIndex(WebDavRepository.AGGREGATED_LIBRARY_ID, maxAgeMs = -1L))

        // 完成一次全量索引后应持久化 lastFullScanEpochMs
        val scanned = repo1.indexLibraryProgressive(WebDavRepository.AGGREGATED_LIBRARY_ID).getOrThrow()
        assertEquals(2, scanned.size)
        assertEquals(baseTimeMs, repo1.getLastFullScanEpochMs())

        // 冷启动新仓库实例，2 小时后仍在 24h TTL 内 -> 免重扫且零 PROPFIND
        fakeNow.set(baseTimeMs + 2L * 60L * 60L * 1000L)
        val propfindBeforeRestart = propfindCounts.values.sumOf { it.get() }
        val repo2 = WebDavRepository(
            initialServer = initialConfig,
            okHttpClient = okHttpClient,
            logger = logger,
            catalogCache = cache,
            formatDetector = VideoProjectionDetector::detect,
            strictFavoriteLibraries = true,
            clock = { fakeNow.get() }
        )

        assertEquals(baseTimeMs, repo2.getLastFullScanEpochMs())
        assertTrue(repo2.hasFreshPersistedIndex(WebDavRepository.AGGREGATED_LIBRARY_ID, WebDavRepository.DEFAULT_AUTO_SCAN_TTL_MS))
        assertTrue(repo2.hasFreshPersistedIndex("/电影", WebDavRepository.DEFAULT_AUTO_SCAN_TTL_MS))
        assertEquals(2, repo2.getCachedItemsImmediate(WebDavRepository.AGGREGATED_LIBRARY_ID).size)
        assertEquals("TTL 内秒开不得发起网络 PROPFIND", propfindBeforeRestart, propfindCounts.values.sumOf { it.get() })

        // 超过 24h TTL（25 小时后）：SMART_INCREMENTAL 失效，但 MANUAL_ONLY（maxAgeMs <= 0）仍免重扫
        fakeNow.set(baseTimeMs + 25L * 60L * 60L * 1000L)
        assertFalse(repo2.hasFreshPersistedIndex(WebDavRepository.AGGREGATED_LIBRARY_ID, WebDavRepository.DEFAULT_AUTO_SCAN_TTL_MS))
        assertTrue(repo2.hasFreshPersistedIndex(WebDavRepository.AGGREGATED_LIBRARY_ID, maxAgeMs = -1L))
        assertTrue(repo2.hasFreshPersistedIndex("/电影", maxAgeMs = 0L))

        // 回到 TTL 内，但新增尚未扫描的收藏目录 /剧集 -> 聚合库必须返回 false，已扫单库仍为 true
        fakeNow.set(baseTimeMs + 3L * 60L * 60L * 1000L)
        repo2.updateFavoriteDirs(listOf("/电影", "/剧集"))
        assertFalse(repo2.hasFreshPersistedIndex(WebDavRepository.AGGREGATED_LIBRARY_ID, WebDavRepository.DEFAULT_AUTO_SCAN_TTL_MS))
        assertFalse(repo2.hasFreshPersistedIndex(WebDavRepository.AGGREGATED_LIBRARY_ID, maxAgeMs = -1L))
        assertTrue(repo2.hasFreshPersistedIndex("/电影", WebDavRepository.DEFAULT_AUTO_SCAN_TTL_MS))
    }

    @Test
    fun `clearMetadataAndIndexCache wipes catalog snapshots and scan timestamp while preserving playback progress across restarts`() = runTest {
        registerVirtualLibraryFixture()
        val cache = FileWebDavCatalogCache(tempFolder.newFolder("clear-meta-keep-progress"))
        val fakeNow = AtomicLong(1_700_000_100_000L)

        val repo1 = WebDavRepository(
            initialServer = serverConfig(),
            okHttpClient = okHttpClient,
            logger = logger,
            catalogCache = cache,
            formatDetector = VideoProjectionDetector::detect,
            clock = { fakeNow.incrementAndGet() }
        )

        val movies1 = repo1.getItems("/电影").getOrThrow().items
        val ldq = movies1.first { it.title == "流浪地球2" }
        val spec = repo1.resolvePlayback(ldq).getOrThrow()
        repo1.reportPlaybackStopped(spec, positionMs = 180_000L).getOrThrow()

        assertTrue(repo1.hasFreshPersistedIndex("/电影"))
        assertTrue(repo1.getLastFullScanEpochMs() > 0L)
        val movieDirPropfindBeforeClear = propfindCounts["/电影/流浪地球2 (2023)"]?.get() ?: 0
        assertEquals(1, movieDirPropfindBeforeClear)

        // 清空索引与元数据缓存（保留观看进度）
        repo1.clearMetadataAndIndexCache().getOrThrow()

        assertEquals(0L, repo1.getLastFullScanEpochMs())
        assertFalse(repo1.hasFreshPersistedIndex("/电影"))
        assertFalse(repo1.hasFreshPersistedIndex("/电影", maxAgeMs = -1L))
        assertTrue(repo1.getCachedItemsImmediate("/电影").isEmpty())

        // 冷启动新仓库实例验证磁盘快照已清、观看进度仍在
        val repo2 = WebDavRepository(
            initialServer = serverConfig(),
            okHttpClient = okHttpClient,
            logger = logger,
            catalogCache = cache,
            formatDetector = VideoProjectionDetector::detect,
            clock = { fakeNow.incrementAndGet() }
        )
        assertEquals(0L, repo2.getLastFullScanEpochMs())
        assertFalse(repo2.hasFreshPersistedIndex("/电影"))
        assertTrue(repo2.getCachedItemsImmediate("/电影").isEmpty())

        // 重新扫描 /电影：应触发真实重新扫库，并自动恢复 180_000ms 观看进度
        val movies2 = repo2.getItems("/电影").getOrThrow().items
        assertEquals(2, movies2.size)
        assertEquals(
            "清除索引缓存后应重新向服务端 PROPFIND",
            movieDirPropfindBeforeClear + 1,
            propfindCounts["/电影/流浪地球2 (2023)"]?.get()
        )
        val restoredLdq = movies2.first { it.title == "流浪地球2" }
        assertEquals(180_000L, restoredLdq.positionMs)

        val continueWatching = repo2.getContinueWatching().getOrThrow()
        assertEquals(1, continueWatching.size)
        assertEquals("流浪地球2", continueWatching.first().title)
        assertEquals(180_000L, continueWatching.first().positionMs)
        assertEquals(180_000L, repo2.resolvePlayback(restoredLdq).getOrThrow().startPositionMs)
    }

    @Test
    fun `indexLibraryProgressive reports accurate BFS pendingDirs and estimatedFraction`() = runTest {
        fakeDirs["/"] = "\"root-pending\"" to listOf(
            FakeEntry("大片库", isDirectory = true, etag = "\"lib-big-p\"")
        )
        fakeDirs["/大片库"] = "\"lib-big-p\"" to (1..7).map { idx ->
            FakeEntry("Movie$idx (202$idx)", isDirectory = true, etag = "\"dir-p$idx\"")
        }
        for (idx in 1..7) {
            fakeDirs["/大片库/Movie$idx (202$idx)"] = "\"dir-p$idx\"" to listOf(
                FakeEntry("Movie$idx.202$idx.mkv", isDirectory = false, size = 1_000_000L, etag = "\"fp-$idx\"")
            )
        }

        val repo = WebDavRepository(
            initialServer = serverConfig(),
            okHttpClient = okHttpClient,
            logger = logger,
            formatDetector = VideoProjectionDetector::detect,
            progressEmitThrottleMs = 0L
        )
        val events = Collections.synchronizedList(mutableListOf<WebDavScanProgress>())

        repo.indexLibraryProgressive(
            libraryId = "/大片库",
            onProgress = { events += it }
        ).getOrThrow()

        // 初始事件：scannedDirs=0, pendingDirs=1, estimatedFraction=null
        assertEquals(0, events.first().scannedDirs)
        assertEquals(1, events.first().pendingDirs)
        assertNull(events.first().estimatedFraction)

        // 扫完根目录 /大片库 后立刻发现 7 个待扫子目录：scannedDirs=1, pendingDirs=7
        val afterRoot = events.first { it.scannedDirs == 1 && !it.isCompleted }
        assertEquals(7, afterRoot.pendingDirs)
        assertNotNull(afterRoot.estimatedFraction)
        assertEquals(1f / 8f, afterRoot.estimatedFraction!!, 0.01f)

        // 中间各步 pendingDirs 严格反映剩余待扫数且进度百分比单调不减
        val activeEvents = events.filter { !it.isCompleted && it.scannedDirs > 0 }
        assertEquals(8, activeEvents.size)
        for (i in activeEvents.indices) {
            assertEquals(8, activeEvents[i].scannedDirs + activeEvents[i].pendingDirs)
            if (i > 0) {
                assertTrue(activeEvents[i].pendingDirs <= activeEvents[i - 1].pendingDirs)
                assertTrue(activeEvents[i].estimatedFraction!! >= activeEvents[i - 1].estimatedFraction!!)
            }
        }

        // 最终完成事件：pendingDirs=0, estimatedFraction=1f
        assertTrue(events.last().isCompleted)
        assertEquals(0, events.last().pendingDirs)
        assertEquals(1f, events.last().estimatedFraction!!, 0.0001f)
    }

    @Test
    fun `getShuffleItems expands cached movies and TV episodes into directly playable items and honors limit`() = runTest {
        registerVirtualLibraryFixture()
        val cache = FileWebDavCatalogCache(tempFolder.newFolder("shuffle-cache"))
        val favConfig = serverConfig().copy(favoriteDirs = listOf("/电影", "/剧集", "/VR全景"))

        val repo1 = WebDavRepository(
            initialServer = favConfig,
            okHttpClient = okHttpClient,
            logger = logger,
            catalogCache = cache,
            formatDetector = VideoProjectionDetector::detect,
            strictFavoriteLibraries = true
        )
        repo1.indexLibraryProgressive(WebDavRepository.AGGREGATED_LIBRARY_ID).getOrThrow()

        // 冷启动新仓库实例直接调用 getShuffleItems -> 优先从磁盘缓存展开全部直接可播项，零网络请求
        val propfindBefore = propfindCounts.values.sumOf { it.get() }
        val repo2 = WebDavRepository(
            initialServer = favConfig,
            okHttpClient = okHttpClient,
            logger = logger,
            catalogCache = cache,
            formatDetector = VideoProjectionDetector::detect,
            strictFavoriteLibraries = true
        )

        val shuffledAll = repo2.getShuffleItems(WebDavRepository.AGGREGATED_LIBRARY_ID, limit = 20).getOrThrow()
        assertEquals("缓存命中时随机展开不应发起网络 PROPFIND", propfindBefore, propfindCounts.values.sumOf { it.get() })

        // 2 部电影 + 三体 2 集单集 + 1 部 VR 视频 = 5 条直接可播项（无 SERIES / FOLDER 容器）
        assertEquals(5, shuffledAll.size)
        assertTrue(shuffledAll.none { it.type == MediaType.SERIES || it.type == MediaType.FOLDER || it.isFolder })
        val titles = shuffledAll.map { it.title }.toSet()
        assertTrue(titles.containsAll(listOf("流浪地球2", "阿凡达 2", "科学边界", "第 2 集")))
        val episodes = shuffledAll.filter { it.type == MediaType.EPISODE }
        assertEquals(2, episodes.size)
        assertTrue(episodes.all { it.seriesName == "三体" })

        // 限制返回条数与边界值
        val limited = repo2.getShuffleItems(WebDavRepository.AGGREGATED_LIBRARY_ID, limit = 2).getOrThrow()
        assertEquals(2, limited.size)
        assertTrue(repo2.getShuffleItems(WebDavRepository.AGGREGATED_LIBRARY_ID, limit = 0).getOrThrow().isEmpty())

        // 支持按 folderId 目录前缀过滤；未匹配时回退原候选列表
        val filteredByFolder = repo2.getShuffleItems(
            libraryId = WebDavRepository.AGGREGATED_LIBRARY_ID,
            limit = 20,
            folderId = "/电影/流浪地球2 (2023)"
        ).getOrThrow()
        assertEquals(1, filteredByFolder.size)
        assertEquals("流浪地球2", filteredByFolder.single().title)

        val unmatchedFolderFallback = repo2.getShuffleItems(
            libraryId = WebDavRepository.AGGREGATED_LIBRARY_ID,
            limit = 20,
            folderId = "/不存在目录"
        ).getOrThrow()
        assertEquals(5, unmatchedFolderFallback.size)
    }

    @Test
    fun `getGlobalPlayableShuffleItems treats empty mediaTypes as all playable types matching Emby contract`() = runTest {
        registerVirtualLibraryFixture()
        val cache = FileWebDavCatalogCache(tempFolder.newFolder("global-shuffle-cache"))
        val favConfig = serverConfig().copy(favoriteDirs = listOf("/电影", "/剧集", "/VR全景"))

        val repo1 = WebDavRepository(
            initialServer = favConfig,
            okHttpClient = okHttpClient,
            logger = logger,
            catalogCache = cache,
            formatDetector = VideoProjectionDetector::detect,
            strictFavoriteLibraries = true
        )
        repo1.indexLibraryProgressive(WebDavRepository.AGGREGATED_LIBRARY_ID).getOrThrow()

        val repo2 = WebDavRepository(
            initialServer = favConfig,
            okHttpClient = okHttpClient,
            logger = logger,
            catalogCache = cache,
            formatDetector = VideoProjectionDetector::detect,
            strictFavoriteLibraries = true
        )

        val allDefault = repo2.getGlobalPlayableShuffleItems(mediaTypes = emptySet(), limit = 20).getOrThrow()
        assertEquals(5, allDefault.size)
        assertEquals(2, allDefault.count { it.type == MediaType.EPISODE })
        assertEquals(3, allDefault.count { it.type == MediaType.MOVIE || it.type == MediaType.VIDEO })

        val episodesOnly = repo2.getGlobalPlayableShuffleItems(
            mediaTypes = setOf(MediaType.EPISODE),
            limit = 20
        ).getOrThrow()
        assertEquals(2, episodesOnly.size)
        assertTrue(episodesOnly.all { it.type == MediaType.EPISODE })

        val moviesOnly = repo2.getGlobalPlayableShuffleItems(
            mediaTypes = setOf(MediaType.MOVIE),
            limit = 20
        ).getOrThrow()
        assertEquals(3, moviesOnly.size)
        assertTrue(moviesOnly.none { it.type == MediaType.EPISODE })
    }

    @Test
    fun `rebuiltFromCacheLibraries does not permanently lock out library before snapshots arrive`() = runTest {
        registerVirtualLibraryFixture()
        val favConfig = serverConfig().copy(favoriteDirs = listOf("/电影"))
        val repo = WebDavRepository(
            initialServer = favConfig,
            okHttpClient = okHttpClient,
            logger = logger,
            formatDetector = VideoProjectionDetector::detect,
            strictFavoriteLibraries = true
        )

        // 快照尚未落入 directorySnapshots 时触发一次即时读取：应返回空但绝不能永久锁死该库
        assertTrue(repo.getCachedItemsImmediate("/电影").isEmpty())

        // 随后通过目录浏览延迟填充目录快照（未调用 indexLibraryProgressive）
        repo.browseDirectory("/电影").getOrThrow()
        repo.browseDirectory("/电影/流浪地球2 (2023)").getOrThrow()

        // 再次调用即时缓存读取：必须从新写入的快照成功重建出影片条目
        val rebuiltAfterBrowse = repo.getCachedItemsImmediate("/电影")
        assertEquals(1, rebuiltAfterBrowse.size)
        assertEquals("流浪地球2", rebuiltAfterBrowse.single().title)

        // 新增收藏目录后 updateFavoriteDirs 清理缓存重建标记，延迟加载新库快照后同样能重建
        repo.updateFavoriteDirs(listOf("/电影", "/VR全景"))
        assertTrue(repo.getCachedItemsImmediate("/VR全景").isEmpty())
        repo.browseDirectory("/VR全景").getOrThrow()
        val rebuiltVr = repo.getCachedItemsImmediate("/VR全景")
        assertEquals(1, rebuiltVr.size)
        assertTrue(rebuiltVr.single().filePath!!.contains("Tokyo_Walk_VR180_SBS.mp4"))
    }

    @Test
    fun `pinnedDirs are strictly excluded from WebDAV media libraries, scanning, and aggregation`() = runTest {
        registerVirtualLibraryFixture()
        // 仅固定捷径 /剧集 与 /VR全景，仅收藏 /电影 入库
        val configWithPins = serverConfig().copy(
            favoriteDirs = listOf("/电影"),
            pinnedDirs = listOf("/剧集", "/VR全景")
        )
        val repo = WebDavRepository(
            initialServer = configWithPins,
            okHttpClient = okHttpClient,
            logger = logger,
            formatDetector = VideoProjectionDetector::detect,
            strictFavoriteLibraries = true
        )

        val libraries = repo.getLibraries().getOrThrow()
        assertEquals(
            "固定捷径绝不能被挂载为媒体库",
            listOf(WebDavRepository.AGGREGATED_LIBRARY_ID, "/电影"),
            libraries.map { it.id }
        )

        val aggregatedItems = repo.indexLibraryProgressive(WebDavRepository.AGGREGATED_LIBRARY_ID).getOrThrow()
        assertEquals(2, aggregatedItems.size)
        assertEquals(setOf("流浪地球2", "阿凡达 2"), aggregatedItems.map { it.title }.toSet())
        assertEquals(
            "仅固定为捷径的目录绝不能被扫库访问",
            0,
            propfindCounts["/剧集"]?.get() ?: 0
        )
        assertEquals(
            "仅固定为捷径的目录绝不能被扫库访问",
            0,
            propfindCounts["/VR全景"]?.get() ?: 0
        )

        // 即使 0 收藏目录且有固定捷径，getLibraries 仍必须返回空列表（绝不入库）
        val pinOnlyConfig = serverConfig().copy(
            favoriteDirs = emptyList(),
            pinnedDirs = listOf("/电影", "/剧集")
        )
        val pinOnlyRepo = WebDavRepository(
            initialServer = pinOnlyConfig,
            okHttpClient = okHttpClient,
            logger = logger,
            formatDetector = VideoProjectionDetector::detect,
            strictFavoriteLibraries = true
        )
        assertTrue(
            "只有固定捷径而无星标收藏时，媒体库必须为空",
            pinOnlyRepo.getLibraries().getOrThrow().isEmpty()
        )
        // 但仍可直接通过 browseDirectory 直达浏览该捷径目录
        val browsed = pinOnlyRepo.browseDirectory("/VR全景").getOrThrow()
        assertEquals(1, browsed.size)
        assertEquals("Tokyo_Walk_VR180_SBS.mp4", browsed.single().name)
    }

    @Test
    fun `refreshLibrary on root favorite clears scannedInSession so modified subdirectories are rescanned`() = runTest {
        fakeDirs["/"] = "\"root-v1\"" to listOf(
            FakeEntry("电影", isDirectory = true, etag = "\"movies-v1\"")
        )
        fakeDirs["/电影"] = "\"movies-v1\"" to listOf(
            FakeEntry("First.2023.mkv", isDirectory = false, size = 1_000_000L, etag = "\"f1\"")
        )

        val wholeDavConfig = serverConfig().copy(favoriteDirs = listOf("/"))
        val repo = WebDavRepository(
            initialServer = wholeDavConfig,
            okHttpClient = okHttpClient,
            logger = logger,
            formatDetector = VideoProjectionDetector::detect,
            strictFavoriteLibraries = true,
            progressEmitThrottleMs = 0L
        )

        val firstScan = repo.getItems("/").getOrThrow().items
        assertEquals(1, firstScan.size)
        assertEquals(1, propfindCounts["/电影"]?.get())

        // 服务端在子目录 /电影 中新增文件并更新目录 ETag
        fakeDirs["/"] = "\"root-v2\"" to listOf(
            FakeEntry("电影", isDirectory = true, etag = "\"movies-v2\"")
        )
        fakeDirs["/电影"] = "\"movies-v2\"" to listOf(
            FakeEntry("First.2023.mkv", isDirectory = false, size = 1_000_000L, etag = "\"f1\""),
            FakeEntry("Second.2024.mkv", isDirectory = false, size = 2_000_000L, etag = "\"f2\"")
        )

        repo.refreshLibrary("/").getOrThrow()

        val afterRefresh = repo.getItems("/").getOrThrow().items
        assertEquals(2, afterRefresh.size)
        assertEquals("refreshLibrary(\"/\") 必须重扫发生变更的子目录", 2, propfindCounts["/电影"]?.get())
    }

    @Test
    fun `playback progress updates persist via lightweight sidecar without re-saving full catalog snapshot`() = runTest {
        registerVirtualLibraryFixture()
        val backingCache = FileWebDavCatalogCache(tempFolder.newFolder("progress-sidecar-cache"))
        val fullSaveCalls = AtomicInteger(0)
        val progressSaveCalls = AtomicInteger(0)
        val spyCache = object : WebDavCatalogCache {
            override suspend fun load(serverId: String): WebDavCatalogSnapshot? = backingCache.load(serverId)
            override suspend fun save(snapshot: WebDavCatalogSnapshot) {
                fullSaveCalls.incrementAndGet()
                backingCache.save(snapshot)
            }
            override suspend fun clear(serverId: String) = backingCache.clear(serverId)
            override suspend fun loadProgress(serverId: String): Map<String, WebDavPlaybackProgress>? =
                backingCache.loadProgress(serverId)
            override suspend fun saveProgress(serverId: String, progress: Map<String, WebDavPlaybackProgress>) {
                progressSaveCalls.incrementAndGet()
                backingCache.saveProgress(serverId, progress)
            }
        }
        val fakeClock = AtomicLong(1_700_000_500_000L)
        val favConfig = serverConfig().copy(favoriteDirs = listOf("/电影"))

        val repo1 = WebDavRepository(
            initialServer = favConfig,
            okHttpClient = okHttpClient,
            logger = logger,
            catalogCache = spyCache,
            formatDetector = VideoProjectionDetector::detect,
            clock = { fakeClock.incrementAndGet() }
        )
        val ldq = repo1.getItems("/电影").getOrThrow().items.first { it.title == "流浪地球2" }
        val fullSavesBeforePlayback = fullSaveCalls.get()

        val spec = repo1.resolvePlayback(ldq).getOrThrow()
        repo1.reportPlaybackStart(spec, positionMs = 15_000L).getOrThrow()
        repo1.reportPlaybackProgress(spec, positionMs = 95_000L, isPaused = false).getOrThrow()
        repo1.reportPlaybackStopped(spec, positionMs = 210_000L).getOrThrow()

        assertEquals(
            "播放进度上报不应触发全量目录快照写盘",
            fullSavesBeforePlayback,
            fullSaveCalls.get()
        )
        assertEquals(3, progressSaveCalls.get())

        // 重启新仓库实例：合并 sidecar 进度并精准恢复 210_000ms
        val repo2 = WebDavRepository(
            initialServer = favConfig,
            okHttpClient = okHttpClient,
            logger = logger,
            catalogCache = backingCache,
            formatDetector = VideoProjectionDetector::detect,
            clock = { fakeClock.incrementAndGet() }
        )
        val cw = repo2.getContinueWatching().getOrThrow()
        assertEquals(1, cw.size)
        assertEquals(210_000L, cw.first().positionMs)
    }

    @Test
    fun `orphan GC prunes deleted subdirectories and dropped favorites while negative NFO cache avoids repeated 404 fetches`() = runTest {
        fakeDirs["/"] = "\"root-gc\"" to listOf(
            FakeEntry("电影", isDirectory = true, etag = "\"m-v1\""),
            FakeEntry("旧库", isDirectory = true, etag = "\"old-v1\"")
        )
        fakeDirs["/电影"] = "\"m-v1\"" to listOf(
            FakeEntry("KeepMovie (2023)", isDirectory = true, etag = "\"keep-v1\""),
            FakeEntry("DeletedMovie (2022)", isDirectory = true, etag = "\"del-v1\"")
        )
        fakeDirs["/电影/KeepMovie (2023)"] = "\"keep-v1\"" to listOf(
            FakeEntry("KeepMovie.2023.mkv", isDirectory = false, size = 4_000_000L, etag = "\"kf1\""),
            // 故意不注册 fakeFiles 模拟 404 损坏同名 NFO，验证会话负缓存
            FakeEntry("KeepMovie.2023.nfo", isDirectory = false, size = 128L, etag = "\"broken-nfo\"")
        )
        fakeDirs["/电影/DeletedMovie (2022)"] = "\"del-v1\"" to listOf(
            FakeEntry("DeletedMovie.2022.mkv", isDirectory = false, size = 4_000_000L, etag = "\"df1\""),
            FakeEntry("movie.nfo", isDirectory = false, size = 200L, etag = "\"del-nfo\"")
        )
        fakeFiles["/电影/DeletedMovie (2022)/movie.nfo"] = "<movie><title>待删影片</title><year>2022</year></movie>"

        fakeDirs["/旧库"] = "\"old-v1\"" to listOf(
            FakeEntry("OldFilm.2020.mkv", isDirectory = false, size = 3_000_000L, etag = "\"of1\""),
            FakeEntry("OldFilm.2020.nfo", isDirectory = false, size = 200L, etag = "\"of-nfo\"")
        )
        fakeFiles["/旧库/OldFilm.2020.nfo"] = "<movie><title>旧库影片</title><year>2020</year></movie>"

        val cache = InMemoryWebDavCatalogCache()
        val favConfig = serverConfig().copy(favoriteDirs = listOf("/电影", "/旧库"))
        val repo = WebDavRepository(
            initialServer = favConfig,
            okHttpClient = okHttpClient,
            logger = logger,
            catalogCache = cache,
            formatDetector = VideoProjectionDetector::detect,
            strictFavoriteLibraries = true,
            progressEmitThrottleMs = 0L
        )

        val initial = repo.indexLibraryProgressive(WebDavRepository.AGGREGATED_LIBRARY_ID).getOrThrow()
        assertEquals(3, initial.size)
        assertEquals(1, getCounts["/电影/KeepMovie (2023)/KeepMovie.2023.nfo"]?.get())

        // 验证同会话 NFO 负缓存：再次经过 KeepMovie (2023) 时不重复 GET 已 404 的同名 NFO
        repo.indexLibraryProgressive(libraryId = "/电影/KeepMovie (2023)", forceRefresh = false).getOrThrow()
        assertEquals(
            "同会话内已失败的 404 NFO 应命中负缓存，不重复发起 GET",
            1,
            getCounts["/电影/KeepMovie (2023)/KeepMovie.2023.nfo"]?.get()
        )

        // 1. 取消收藏 /旧库 -> 应保守清理 /旧库 的目录快照与 NFO 缓存，同时保留 /电影
        repo.updateFavoriteDirs(listOf("/电影"))
        val afterDropSnap = cache.load(favConfig.id)!!
        assertFalse("/旧库" in afterDropSnap.directories)
        assertFalse("/旧库/OldFilm.2020.nfo" in afterDropSnap.nfoByPath)
        assertTrue("/电影" in afterDropSnap.directories)

        // 2. 服务端删除 /电影/DeletedMovie (2022)，并重新触发增量扫描
        fakeDirs["/电影"] = "\"m-v2\"" to listOf(
            FakeEntry("KeepMovie (2023)", isDirectory = true, etag = "\"keep-v1\"")
        )
        fakeDirs.remove("/电影/DeletedMovie (2022)")
        fakeFiles.remove("/电影/DeletedMovie (2022)/movie.nfo")

        // 通过 refreshLibrary 触发重扫 -> 应清理已删除子目录与 NFO，同时清除负缓存以重试损坏 NFO
        repo.refreshLibrary("/电影").getOrThrow()
        val afterDeleteSnap = cache.load(favConfig.id)!!
        assertFalse("/电影/DeletedMovie (2022)" in afterDeleteSnap.directories)
        assertFalse("/电影/DeletedMovie (2022)/movie.nfo" in afterDeleteSnap.nfoByPath)
        assertTrue("/电影/KeepMovie (2023)" in afterDeleteSnap.directories)
        assertEquals(2, getCounts["/电影/KeepMovie (2023)/KeepMovie.2023.nfo"]?.get())
    }

    @Test
    fun `concurrent ensureSeasonEpisodesMetadataLoaded deduplicates in-flight TMDB season request`() = runTest {
        fakeDirs["/"] = "\"root-dedup\"" to listOf(
            FakeEntry("剧集", isDirectory = true, etag = "\"tv-dedup\"")
        )
        fakeDirs["/剧集"] = "\"tv-dedup\"" to listOf(
            FakeEntry("三体 (2023)", isDirectory = true, etag = "\"s-3b\"")
        )
        fakeDirs["/剧集/三体 (2023)"] = "\"s-3b\"" to listOf(
            FakeEntry("tvshow.nfo", isDirectory = false, size = 200L, etag = "\"n-3b\""),
            FakeEntry("Season 01", isDirectory = true, etag = "\"s1-3b\"")
        )
        fakeFiles["/剧集/三体 (2023)/tvshow.nfo"] = "<tvshow><title>三体</title><tmdbid>108545</tmdbid></tvshow>"
        fakeDirs["/剧集/三体 (2023)/Season 01"] = "\"s1-3b\"" to listOf(
            FakeEntry("ThreeBody.S01E01.mkv", isDirectory = false, size = 5000L, etag = "\"e1\"")
        )

        val seasonCalls = AtomicInteger(0)
        val tmdbServer = MockWebServer()
        tmdbServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath.orEmpty()
                if (path.endsWith("/tv/108545/season/1")) {
                    seasonCalls.incrementAndGet()
                    Thread.sleep(100)
                    return MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "id": 9001,
                          "name": "第 1 季",
                          "season_number": 1,
                          "episodes": [
                            {
                              "id": 9101,
                              "name": "科学边界",
                              "overview": "第一集简介",
                              "season_number": 1,
                              "episode_number": 1,
                              "still_path": "/still1.jpg"
                            }
                          ]
                        }
                        """.trimIndent()
                    )
                }
                return MockResponse().setResponseCode(404)
            }
        }
        tmdbServer.start()

        try {
            val tmdbClient = TmdbApiClient(
                okHttpClient = okHttpClient,
                apiKey = "test-key",
                baseUrl = tmdbServer.url("/3").toString().trimEnd('/'),
                logger = logger
            )
            val engine = HybridScraperEngine(tmdbClient = tmdbClient, logger = logger)
            val repo = WebDavRepository(
                initialServer = serverConfig(),
                okHttpClient = okHttpClient,
                logger = logger
            )
            val series = repo.getItems("/剧集").getOrThrow().items.single()

            val outcomes = listOf(
                async { repo.ensureSeasonEpisodesMetadataLoaded(series.id, 1, engine) },
                async { repo.ensureSeasonEpisodesMetadataLoaded(series.id, 1, engine) },
                async { repo.ensureSeasonEpisodesMetadataLoaded(series.id, 1, engine) }
            ).awaitAll()

            assertTrue(outcomes.all { it })
            assertEquals("并发加载同一分季应合并为 1 次 TMDB 请求", 1, seasonCalls.get())
        } finally {
            tmdbServer.shutdown()
        }
    }

    @Test
    fun `incremental scrape persists AI evaluation so unmatched items never repeat AI calls across rescans and restarts`() = runTest {
        fakeDirs["/"] = "\"root-ai\"" to listOf(
            FakeEntry("私人视频", isDirectory = true, etag = "\"lib-priv-v1\"")
        )
        fakeDirs["/私人视频"] = "\"lib-priv-v1\"" to listOf(
            FakeEntry("私人旅行录像_XYZ9988.mkv", isDirectory = false, size = 4_000_000L, etag = "\"p1\"")
        )

        val tmdbCalls = AtomicInteger(0)
        val aiCalls = AtomicInteger(0)
        var aiShouldFailWith500 = true
        val tmdbServer = MockWebServer()
        val aiServer = MockWebServer()

        tmdbServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                tmdbCalls.incrementAndGet()
                return MockResponse().setResponseCode(200).setBody("""{"page":1,"total_results":0,"results":[]}""")
            }
        }
        aiServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                aiCalls.incrementAndGet()
                return if (aiShouldFailWith500) {
                    MockResponse().setResponseCode(500).setBody("""{"error":"upstream"}""")
                } else {
                    MockResponse().setResponseCode(200).setBody(
                        """{"choices":[{"message":{"role":"assistant","content":"[]"}}],"usage":{"total_tokens":42}}"""
                    )
                }
            }
        }
        tmdbServer.start()
        aiServer.start()

        try {
            val cache = FileWebDavCatalogCache(tempFolder.newFolder("ai-dedup-cache"))
            val favConfig = serverConfig().copy(favoriteDirs = listOf("/私人视频"))
            val tmdbClient = TmdbApiClient(
                okHttpClient = okHttpClient,
                apiKey = "test-tmdb-key",
                baseUrl = tmdbServer.url("/3").toString().trimEnd('/'),
                logger = logger
            )
            val aiClient = AiMetadataFallbackClient(
                okHttpClient = okHttpClient,
                baseUrl = aiServer.url("/v1").toString().trimEnd('/'),
                model = "gpt-4o-mini",
                apiKey = "sk-test-ai-key",
                logger = logger
            )
            val engineWithAi = HybridScraperEngine(tmdbClient = tmdbClient, aiClient = aiClient, logger = logger)
            val repo1 = WebDavRepository(
                initialServer = favConfig,
                okHttpClient = okHttpClient,
                logger = logger,
                catalogCache = cache,
                strictFavoriteLibraries = true
            )

            // 1. 首次刮削遇到 AI 500 故障：不应误标 aiAttempted=true，允许后续补判
            repo1.scrapeLibraryWithEngine("/私人视频", engineWithAi, forceRescrape = false).getOrThrow()
            assertEquals(1, aiCalls.get())
            val tmdbAfterFirstRun = tmdbCalls.get()
            assertTrue(tmdbAfterFirstRun >= 1)

            // 2. AI 恢复正常后增量刮削：跳过已评估的 L2 TMDB 直接补判一次 L3 AI，并永久落盘 aiAttempted=true
            aiShouldFailWith500 = false
            repo1.scrapeLibraryWithEngine("/私人视频", engineWithAi, forceRescrape = false).getOrThrow()
            assertEquals("AI 恢复后应补判 1 次", 2, aiCalls.get())
            assertEquals("已确认 L2 TMDB 未命中的旧片补判 AI 时不应重查 TMDB", tmdbAfterFirstRun, tmdbCalls.get())

            // 3. 同会话再次增量扫库 + 增量刮削：0 次 AI、0 次 TMDB！
            repo1.indexLibraryProgressive(
                libraryId = "/私人视频",
                forceRefresh = false,
                resetSessionScanState = true,
                verifyAllDirectories = true
            ).getOrThrow()
            val repeatBatch = repo1.scrapeLibraryWithEngine("/私人视频", engineWithAi, forceRescrape = false).getOrThrow()
            assertEquals("已由 AI 评估过的片绝不能再次刮削", 0, repeatBatch.results.size)
            assertEquals(2, aiCalls.get())
            assertEquals(tmdbAfterFirstRun, tmdbCalls.get())

            // 4. 冷重启新仓库实例后再次增量刮削：仍 0 次 AI、0 次 TMDB！
            val repo2 = WebDavRepository(
                initialServer = favConfig,
                okHttpClient = okHttpClient,
                logger = logger,
                catalogCache = cache,
                strictFavoriteLibraries = true
            )
            val afterRestartBatch = repo2.scrapeLibraryWithEngine("/私人视频", engineWithAi, forceRescrape = false).getOrThrow()
            assertEquals(0, afterRestartBatch.results.size)
            assertEquals(2, aiCalls.get())
            assertEquals(tmdbAfterFirstRun, tmdbCalls.get())

            // 5. 远端新增 1 部新片后增量扫描 + 增量刮削：仅新片调用 AI，旧片绝不重复判断
            fakeDirs["/私人视频"] = "\"lib-priv-v2\"" to listOf(
                FakeEntry("私人旅行录像_XYZ9988.mkv", isDirectory = false, size = 4_000_000L, etag = "\"p1\""),
                FakeEntry("未知新片_ABC7766.mkv", isDirectory = false, size = 5_000_000L, etag = "\"p2\"")
            )
            repo2.indexLibraryProgressive(
                libraryId = "/私人视频",
                forceRefresh = false,
                resetSessionScanState = true,
                verifyAllDirectories = true
            ).getOrThrow()
            val newItemBatch = repo2.scrapeLibraryWithEngine("/私人视频", engineWithAi, forceRescrape = false).getOrThrow()
            assertEquals("仅新增的 1 部影片进入刮削队列", 1, newItemBatch.results.size)
            assertEquals(3, aiCalls.get())

            // 6. 显式 forceRescrape=true 时允许强制重刮全部 2 部
            val forcedBatch = repo2.scrapeLibraryWithEngine("/私人视频", engineWithAi, forceRescrape = true).getOrThrow()
            assertEquals(2, forcedBatch.results.size)
            assertEquals(4, aiCalls.get())
        } finally {
            tmdbServer.shutdown()
            aiServer.shutdown()
        }
    }

    @Test
    fun `incremental scan reflects deep remote additions, deletions, NFO edits, and TV season or episode changes even when ancestor ETag is unchanged`() = runTest {
        // 模拟真实 POSIX / NAS / AList / CD2：修改深层目录内容时，父目录 /电影 和 /电影/动作片 的 ETag 与 Last-Modified 不变！
        fakeDirs["/"] = "\"root-sync\"" to listOf(
            FakeEntry("电影", isDirectory = true, etag = "\"dir-movies-static\""),
            FakeEntry("剧集", isDirectory = true, etag = "\"dir-tv-static\"")
        )
        fakeDirs["/电影"] = "\"dir-movies-static\"" to listOf(
            FakeEntry("动作片", isDirectory = true, etag = "\"dir-action-static\"")
        )
        fakeDirs["/电影/动作片"] = "\"dir-action-static\"" to listOf(
            FakeEntry("旧电影 (2022)", isDirectory = true, etag = "\"m-old\""),
            FakeEntry("保留电影 (2023)", isDirectory = true, etag = "\"m-keep\"")
        )
        fakeDirs["/电影/动作片/旧电影 (2022)"] = "\"m-old\"" to listOf(
            FakeEntry("OldMovie.2022.mkv", isDirectory = false, size = 3_000_000L, etag = "\"old-mkv\"")
        )
        fakeDirs["/电影/动作片/保留电影 (2023)"] = "\"m-keep\"" to listOf(
            FakeEntry("KeepMovie.2023.mkv", isDirectory = false, size = 4_000_000L, etag = "\"keep-mkv\""),
            FakeEntry("movie.nfo", isDirectory = false, size = 120L, etag = "\"keep-nfo-v1\"")
        )
        fakeFiles["/电影/动作片/保留电影 (2023)/movie.nfo"] = "<movie><title>旧版片名</title><year>2023</year></movie>"

        fakeDirs["/剧集"] = "\"dir-tv-static\"" to listOf(
            FakeEntry("三体 (2023)", isDirectory = true, etag = "\"show-static\"")
        )
        fakeDirs["/剧集/三体 (2023)"] = "\"show-static\"" to listOf(
            FakeEntry("tvshow.nfo", isDirectory = false, size = 100L, etag = "\"show-nfo-v1\""),
            FakeEntry("Season 01", isDirectory = true, etag = "\"s1-static\""),
            FakeEntry("Season 02", isDirectory = true, etag = "\"s2-static\"")
        )
        fakeFiles["/剧集/三体 (2023)/tvshow.nfo"] = "<tvshow><title>三体</title><year>2023</year></tvshow>"
        fakeDirs["/剧集/三体 (2023)/Season 01"] = "\"s1-static\"" to listOf(
            FakeEntry("ThreeBody.S01E01.mkv", isDirectory = false, size = 1_000L, etag = "\"e1\""),
            FakeEntry("ThreeBody.S01E02.mkv", isDirectory = false, size = 1_000L, etag = "\"e2\"")
        )
        fakeDirs["/剧集/三体 (2023)/Season 02"] = "\"s2-static\"" to listOf(
            FakeEntry("ThreeBody.S02E01.mkv", isDirectory = false, size = 1_000L, etag = "\"s2e1\"")
        )

        val cache = FileWebDavCatalogCache(tempFolder.newFolder("deep-sync-cache"))
        val favConfig = serverConfig().copy(favoriteDirs = listOf("/电影", "/剧集"))
        val repo = WebDavRepository(
            initialServer = favConfig,
            okHttpClient = okHttpClient,
            logger = logger,
            catalogCache = cache,
            strictFavoriteLibraries = true,
            progressEmitThrottleMs = 0L
        )

        // 1. 初次全量扫描，并给即将删除的旧电影写入播放进度
        val initialAll = repo.indexLibraryProgressive(WebDavRepository.AGGREGATED_LIBRARY_ID).getOrThrow()
        assertEquals(3, initialAll.size)
        val oldMovie = initialAll.first { it.title == "旧电影" }
        val oldSpec = repo.resolvePlayback(oldMovie).getOrThrow()
        repo.reportPlaybackStopped(oldSpec, positionMs = 60_000L).getOrThrow()
        assertEquals(1, repo.getContinueWatching().getOrThrow().size)
        assertEquals(1, getCounts["/剧集/三体 (2023)/tvshow.nfo"]?.get())

        val seriesInitial = initialAll.first { it.type == MediaType.SERIES }
        val initialSeasons = repo.getSeasons(seriesInitial.id).getOrThrow()
        assertEquals(2, initialSeasons.size)
        val initialSeason1 = initialSeasons.first { it.seasonNumber == 1 }
        val initialSeason2 = initialSeasons.first { it.seasonNumber == 2 }
        val deletedEp2 = repo.getEpisodes(seriesInitial.id, initialSeason1.id).getOrThrow()
            .first { it.episodeNumber == 2 }
        val deletedSeason2Ep1 = repo.getEpisodes(seriesInitial.id, initialSeason2.id).getOrThrow()
            .first { it.episodeNumber == 1 }
        // 给即将被远端删除的第 2 集也写入播放进度，验证删集后不会在继续观看/随机播放/详情中幽灵残留
        val ep2Spec = repo.resolvePlayback(deletedEp2.toMediaItem(null, "三体")).getOrThrow()
        repo.reportPlaybackStopped(ep2Spec, positionMs = 45_000L).getOrThrow()
        assertEquals(2, repo.getContinueWatching().getOrThrow().size)

        // 2. 远端发生增删改，同时故意保持 /电影、/电影/动作片、/剧集、/剧集/三体 (2023) 的 ETag 与 Last-Modified 不变！
        fakeDirs["/电影/动作片"] = "\"dir-action-static\"" to listOf(
            FakeEntry("保留电影 (2023)", isDirectory = true, etag = "\"m-keep\""),
            FakeEntry("新电影 (2026)", isDirectory = true, etag = "\"m-new\"")
        )
        fakeDirs.remove("/电影/动作片/旧电影 (2022)")
        fakeDirs["/电影/动作片/新电影 (2026)"] = "\"m-new\"" to listOf(
            FakeEntry("NewMovie.2026.mkv", isDirectory = false, size = 5_000_000L, etag = "\"new-mkv\"")
        )
        fakeDirs["/电影/动作片/保留电影 (2023)"] = "\"m-keep\"" to listOf(
            FakeEntry("KeepMovie.2023.mkv", isDirectory = false, size = 4_000_000L, etag = "\"keep-mkv\""),
            FakeEntry("movie.nfo", isDirectory = false, size = 140L, etag = "\"keep-nfo-v2\"")
        )
        fakeFiles["/电影/动作片/保留电影 (2023)/movie.nfo"] = "<movie><title>新版修订片名</title><year>2023</year></movie>"

        // 剧集删掉 Season 02，并在 Season 01 删除 E02、新增 E03
        fakeDirs["/剧集/三体 (2023)"] = "\"show-static\"" to listOf(
            FakeEntry("tvshow.nfo", isDirectory = false, size = 100L, etag = "\"show-nfo-v1\""),
            FakeEntry("Season 01", isDirectory = true, etag = "\"s1-static\"")
        )
        fakeDirs.remove("/剧集/三体 (2023)/Season 02")
        fakeDirs["/剧集/三体 (2023)/Season 01"] = "\"s1-static\"" to listOf(
            FakeEntry("ThreeBody.S01E01.mkv", isDirectory = false, size = 1_000L, etag = "\"e1\""),
            FakeEntry("ThreeBody.S01E03.mkv", isDirectory = false, size = 1_000L, etag = "\"e3\"")
        )

        // 3. 同会话内触发用户主动增量扫描（resetSessionScanState=true, verifyAllDirectories=true）
        val updatedAll = repo.indexLibraryProgressive(
            libraryId = WebDavRepository.AGGREGATED_LIBRARY_ID,
            forceRefresh = false,
            resetSessionScanState = true,
            verifyAllDirectories = true
        ).getOrThrow()

        val titles = updatedAll.map { it.title }.toSet()
        assertEquals(setOf("新版修订片名", "新电影", "三体"), titles)
        assertFalse("远端已删除影片不得继续留在库中", "旧电影" in titles)
        assertTrue("远端已删除影片应自动从继续观看移除", repo.getContinueWatching().getOrThrow().isEmpty())

        // 未变更的 tvshow.nfo 不应重复下载，修改过的 movie.nfo 应重新下载
        assertEquals("未变更 NFO 应复用缓存 0 次重下", 1, getCounts["/剧集/三体 (2023)/tvshow.nfo"]?.get())
        assertEquals("修改过的 NFO 应重新下载解析", 2, getCounts["/电影/动作片/保留电影 (2023)/movie.nfo"]?.get())

        // 剧集分季与单集增删精确同步：已删分季、已删单集必须从 episodesBySeriesAndSeason / episodesById / 继续观看 / 随机播放中彻底消失
        val seasonsAfter = repo.getSeasons(seriesInitial.id).getOrThrow()
        assertEquals("已删除的 Season 02 必须清除", 1, seasonsAfter.size)
        assertEquals(1, seasonsAfter.single().seasonNumber)
        val epsAfter = repo.getEpisodes(seriesInitial.id, seasonsAfter.single().id).getOrThrow()
        assertEquals(listOf(1, 3), epsAfter.map { it.episodeNumber })
        assertTrue(
            "已删除的 Season 02 单集列表必须彻底清除",
            repo.getEpisodes(seriesInitial.id, initialSeason2.id).getOrThrow().isEmpty()
        )
        assertTrue(
            "已删除的 S01E02 必须从 episodesById 彻底清除",
            repo.getItemDetail(deletedEp2.id).isFailure
        )
        assertTrue(
            "已删除的 S02E01 必须从 episodesById 彻底清除",
            repo.getItemDetail(deletedSeason2Ep1.id).isFailure
        )
        val shuffleAfter = repo.getShuffleItems(WebDavRepository.AGGREGATED_LIBRARY_ID, limit = 50).getOrThrow()
        assertFalse("随机播放候选中绝不能残留已删除的 S01E02", shuffleAfter.any { it.id == deletedEp2.id })
        assertFalse("随机播放候选中绝不能残留已删除的 S02E01", shuffleAfter.any { it.id == deletedSeason2Ep1.id })

        // 冷重启新仓库实例读取持久化磁盘快照：已删除分季与单集同样绝不复活
        val repoReloaded = WebDavRepository(
            initialServer = favConfig,
            okHttpClient = okHttpClient,
            logger = logger,
            catalogCache = cache,
            strictFavoriteLibraries = true
        )
        val reloadedSeasons = repoReloaded.getSeasons(seriesInitial.id).getOrThrow()
        assertEquals(1, reloadedSeasons.size)
        val reloadedEps = repoReloaded.getEpisodes(seriesInitial.id, reloadedSeasons.single().id).getOrThrow()
        assertEquals(listOf(1, 3), reloadedEps.map { it.episodeNumber })
        assertTrue(repoReloaded.getContinueWatching().getOrThrow().isEmpty())
    }

    @Test
    fun `sha256 hex table helper matches MessageDigest format byte-for-byte`() {
        val samples = listOf(
            "",
            "/",
            "/电影/流浪地球2 (2023)/流浪地球2.2023.2160p.mkv",
            "srv-webdav-nas-0123456789-中文路径"
        )
        for (sample in samples) {
            val expectedFull = java.security.MessageDigest.getInstance("SHA-256")
                .digest(sample.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
            assertEquals(expectedFull, WebDavPathUtils.sha256Hex(sample))
            assertEquals("item_${expectedFull.take(16)}", WebDavPathUtils.stableId("item", sample))
        }
        val entries = listOf(
            WebDavResource(path = "/b.mkv", isDirectory = false, contentLength = 200L, etag = "\"e2\""),
            WebDavResource(path = "/a.mkv", isDirectory = false, contentLength = 100L, etag = "\"e1\"")
        )
        val canonical = "/a.mkv|false|100|\"e1\"|\n/b.mkv|false|200|\"e2\"|"
        val expectedFp = java.security.MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(32)
        assertEquals(expectedFp, WebDavPathUtils.computeDirectoryFingerprint(entries))
    }

    @Test
    fun `reportPlaybackProgress skips redundant disk writes for tiny deltas and repeated pauses while persisting meaningful changes`() = runTest {
        registerVirtualLibraryFixture()
        val backingCache = FileWebDavCatalogCache(tempFolder.newFolder("progress-dedup-cache"))
        val progressSaveCalls = AtomicInteger(0)
        val spyCache = object : WebDavCatalogCache {
            override suspend fun load(serverId: String): WebDavCatalogSnapshot? = backingCache.load(serverId)
            override suspend fun save(snapshot: WebDavCatalogSnapshot) = backingCache.save(snapshot)
            override suspend fun clear(serverId: String) = backingCache.clear(serverId)
            override suspend fun loadProgress(serverId: String): Map<String, WebDavPlaybackProgress>? =
                backingCache.loadProgress(serverId)
            override suspend fun saveProgress(serverId: String, progress: Map<String, WebDavPlaybackProgress>) {
                progressSaveCalls.incrementAndGet()
                backingCache.saveProgress(serverId, progress)
            }
        }
        val fakeClock = AtomicLong(1_700_000_900_000L)
        val repo = WebDavRepository(
            initialServer = serverConfig().copy(favoriteDirs = listOf("/电影")),
            okHttpClient = okHttpClient,
            logger = logger,
            catalogCache = spyCache,
            formatDetector = VideoProjectionDetector::detect,
            clock = { fakeClock.incrementAndGet() }
        )
        val ldq = repo.getItems("/电影").getOrThrow().items.first { it.title == "流浪地球2" }
        val spec = repo.resolvePlayback(ldq).getOrThrow()

        // 1. 开始播放：写盘 #1 (10s)
        repo.reportPlaybackStart(spec, positionMs = 10_000L).getOrThrow()
        assertEquals(1, progressSaveCalls.get())

        // 2. 位置未变或微小漂移 (< 5s)：跳过冗余写盘
        repo.reportPlaybackProgress(spec, positionMs = 10_000L, isPaused = false).getOrThrow()
        repo.reportPlaybackProgress(spec, positionMs = 12_500L, isPaused = false).getOrThrow()
        assertEquals(1, progressSaveCalls.get())

        // 3. 累计推进达到 >= 5s (16s vs 10s)：触发写盘 #2
        repo.reportPlaybackProgress(spec, positionMs = 16_000L, isPaused = false).getOrThrow()
        assertEquals(2, progressSaveCalls.get())

        // 4. 首次切入暂停且位置有变动 (18s vs 16s)：立即落盘 #3；之后持续暂停重复心跳全部跳过
        repo.reportPlaybackProgress(spec, positionMs = 18_000L, isPaused = true).getOrThrow()
        assertEquals(3, progressSaveCalls.get())
        repo.reportPlaybackProgress(spec, positionMs = 18_000L, isPaused = true).getOrThrow()
        repo.reportPlaybackProgress(spec, positionMs = 18_000L, isPaused = true).getOrThrow()
        assertEquals(3, progressSaveCalls.get())

        // 5. 暂停中大幅 seek (>= 5s)：触发写盘 #4
        repo.reportPlaybackProgress(spec, positionMs = 180_000L, isPaused = true).getOrThrow()
        assertEquals(4, progressSaveCalls.get())

        // 6. 跨越 92% 完成线：即使位移极小也必须立刻落盘 #5
        val justBeforeEnd = (ldq.durationMs * 0.92).toLong() - 1_000L
        repo.reportPlaybackProgress(spec, positionMs = justBeforeEnd, isPaused = false).getOrThrow()
        assertEquals(5, progressSaveCalls.get())
        val justAfterEnd = (ldq.durationMs * 0.92).toLong() + 500L
        repo.reportPlaybackProgress(spec, positionMs = justAfterEnd, isPaused = false).getOrThrow()
        assertEquals(6, progressSaveCalls.get())
    }

    private fun buildMultistatusXml(
        basePrefix: String,
        dirPath: String,
        dirEtag: String?,
        entries: List<FakeEntry>
    ): String {
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="utf-8"?><D:multistatus xmlns:D="DAV:">""")

        val selfHref = encodeHref(basePrefix, dirPath, isDirectory = true)
        sb.append("<D:response><D:href>").append(selfHref).append("</D:href><D:propstat><D:prop>")
        sb.append("<D:resourcetype><D:collection/></D:resourcetype>")
        if (dirEtag != null) {
            sb.append("<D:getetag>").append(dirEtag).append("</D:getetag>")
        }
        sb.append("</D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>")

        for (entry in entries) {
            val childPath = WebDavPathUtils.joinPath(dirPath, entry.name)
            val href = encodeHref(basePrefix, childPath, isDirectory = entry.isDirectory)
            sb.append("<D:response><D:href>").append(href).append("</D:href><D:propstat><D:prop>")
            if (entry.isDirectory) {
                sb.append("<D:resourcetype><D:collection/></D:resourcetype>")
            } else {
                sb.append("<D:resourcetype/>")
                sb.append("<D:getcontentlength>").append(entry.size).append("</D:getcontentlength>")
            }
            if (entry.etag != null) {
                sb.append("<D:getetag>").append(entry.etag).append("</D:getetag>")
            }
            sb.append("<D:getlastmodified>").append(entry.lastModified).append("</D:getlastmodified>")
            if (entry.contentType != null) {
                sb.append("<D:getcontenttype>").append(entry.contentType).append("</D:getcontenttype>")
            }
            sb.append("</D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>")
        }

        sb.append("</D:multistatus>")
        return sb.toString()
    }

    private fun encodeHref(basePrefix: String, relativePath: String, isDirectory: Boolean): String {
        val full = if (relativePath == "/") basePrefix else "$basePrefix$relativePath"
        val encoded = full.split('/')
            .filter { it.isNotEmpty() }
            .joinToString("/") { segment ->
                URLEncoder.encode(segment, "UTF-8").replace("+", "%20")
            }
        return if (isDirectory) "/$encoded/" else "/$encoded"
    }
}
