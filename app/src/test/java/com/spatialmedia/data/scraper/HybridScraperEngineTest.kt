package com.spatialmedia.data.scraper

import com.spatialmedia.data.security.RedactingDiagnosticLogger
import com.spatialmedia.domain.MediaType
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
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
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

class HybridScraperEngineTest {

    private lateinit var tmdbServer: MockWebServer
    private lateinit var aiServer: MockWebServer
    private lateinit var okHttpClient: OkHttpClient
    private lateinit var logger: RedactingDiagnosticLogger

    @Before
    fun setUp() {
        tmdbServer = MockWebServer().apply { start() }
        aiServer = MockWebServer().apply { start() }
        okHttpClient = OkHttpClient.Builder().build()
        logger = RedactingDiagnosticLogger()
    }

    @After
    fun tearDown() {
        tmdbServer.shutdown()
        aiServer.shutdown()
    }

    private fun createTmdbClient(apiKey: String = "test-tmdb-key-123"): TmdbApiClient =
        TmdbApiClient(
            okHttpClient = okHttpClient,
            apiKey = apiKey,
            baseUrl = tmdbServer.url("/3").toString().trimEnd('/'),
            logger = logger
        )

    private fun createAiClient(
        dailyTokenLimit: Int = AiTokenBudgetState.DEFAULT_DAILY_TOKEN_LIMIT,
        maxBatchSize: Int = AiMetadataFallbackClient.DEFAULT_MAX_BATCH_SIZE,
        clock: Clock = Clock.fixed(Instant.parse("2026-05-01T10:00:00Z"), ZoneOffset.UTC)
    ): AiMetadataFallbackClient =
        AiMetadataFallbackClient(
            okHttpClient = okHttpClient,
            baseUrl = aiServer.url("/v1").toString().trimEnd('/'),
            model = "gpt-4o-mini",
            apiKey = "sk-test-dummy-key",
            maxBatchSize = maxBatchSize,
            dailyTokenLimit = dailyTokenLimit,
            clock = clock,
            logger = logger
        )

    @Test
    fun `L1 local metadata passes straight through with zero network calls`() = runTest {
        val engine = HybridScraperEngine(
            tmdbClient = createTmdbClient(),
            aiClient = createAiClient(),
            logger = logger
        )

        val target = ScrapeTarget(
            itemId = "local-1",
            relativePath = "Movies/Interstellar.2014.2160p.HDR.DV.mkv",
            localMetadata = LocalMetadataHint(
                tmdbId = 157336,
                mediaType = MediaType.MOVIE,
                title = "星际穿越",
                originalTitle = "Interstellar",
                overview = "本地 NFO 简介内容",
                year = 2014,
                rating = 8.7f,
                genres = listOf("科幻", "冒险"),
                posterUrl = "https://local.nas/poster.jpg",
                backdropUrl = "https://local.nas/fanart.jpg"
            )
        )

        val result = engine.scrapeSingle(target)
        assertEquals(MetadataSource.LOCAL_NFO, result.metadata.source)
        assertEquals("星际穿越", result.metadata.title)
        assertEquals("本地 NFO 简介内容", result.metadata.overview)
        assertEquals(1.0f, result.metadata.confidence, 0.001f)
        assertTrue("4K" in result.metadata.mediaBadges)
        assertTrue("DV" in result.metadata.mediaBadges)
        assertEquals(0, tmdbServer.requestCount)
        assertEquals(0, aiServer.requestCount)
    }

    @Test
    fun `TMDB zh-CN missing overview falls back to en-US and enforces Quest 3 thumbnail sizes`() = runTest {
        tmdbServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/3/search/movie") && path.contains("language=zh-CN") -> {
                        MockResponse().setResponseCode(200).setBody(
                            """
                            {
                              "page": 1,
                              "results": [
                                {
                                  "id": 841,
                                  "title": "沙丘",
                                  "original_title": "Dune",
                                  "overview": "1984 版沙丘",
                                  "release_date": "1984-12-14",
                                  "vote_average": 6.2,
                                  "popularity": 30.0,
                                  "poster_path": "/old_dune.jpg",
                                  "backdrop_path": "/old_dune_bg.jpg"
                                },
                                {
                                  "id": 693134,
                                  "title": "沙丘2",
                                  "original_title": "Dune: Part Two",
                                  "overview": "",
                                  "release_date": "2024-02-27",
                                  "vote_average": 8.3,
                                  "popularity": 220.0,
                                  "poster_path": "/dune2_zh.jpg",
                                  "backdrop_path": "/dune2_bg.jpg"
                                }
                              ],
                              "total_results": 2
                            }
                            """.trimIndent()
                        )
                    }
                    path.startsWith("/3/search/movie") && path.contains("language=en-US") -> {
                        MockResponse().setResponseCode(200).setBody(
                            """
                            {
                              "page": 1,
                              "results": [
                                {
                                  "id": 693134,
                                  "title": "Dune: Part Two",
                                  "original_title": "Dune: Part Two",
                                  "overview": "Follow the mythic journey of Paul Atreides.",
                                  "release_date": "2024-02-27",
                                  "vote_average": 8.3,
                                  "popularity": 220.0,
                                  "poster_path": "/dune2_en.jpg",
                                  "backdrop_path": "/dune2_bg.jpg"
                                }
                              ],
                              "total_results": 1
                            }
                            """.trimIndent()
                        )
                    }
                    path.startsWith("/3/movie/693134") && path.contains("language=zh-CN") -> {
                        MockResponse().setResponseCode(200).setBody(
                            """
                            {
                              "id": 693134,
                              "title": "沙丘2",
                              "original_title": "Dune: Part Two",
                              "overview": "",
                              "release_date": "2024-02-27",
                              "vote_average": 8.3,
                              "genres": [{ "id": 878, "name": "科幻" }, { "id": 12, "name": "冒险" }],
                              "poster_path": "/dune2_zh.jpg",
                              "backdrop_path": "/dune2_bg.jpg"
                            }
                            """.trimIndent()
                        )
                    }
                    path.startsWith("/3/movie/693134") && path.contains("language=en-US") -> {
                        MockResponse().setResponseCode(200).setBody(
                            """
                            {
                              "id": 693134,
                              "title": "Dune: Part Two",
                              "original_title": "Dune: Part Two",
                              "overview": "Follow the mythic journey of Paul Atreides.",
                              "release_date": "2024-02-27",
                              "vote_average": 8.3,
                              "genres": [{ "id": 878, "name": "Science Fiction" }],
                              "poster_path": "/dune2_en.jpg",
                              "backdrop_path": "/dune2_bg.jpg"
                            }
                            """.trimIndent()
                        )
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val engine = HybridScraperEngine(
            tmdbClient = createTmdbClient(),
            aiClient = createAiClient(),
            logger = logger
        )

        val result = engine.scrapeSingle(
            ScrapeTarget(
                itemId = "m-dune2",
                relativePath = "Movies/Dune.Part.Two.2024.2160p.WEB-DL.DDP5.1.Atmos.DV.HDR.H.265-FLUX.mkv"
            )
        )

        val meta = result.metadata
        assertEquals(MetadataSource.TMDB, meta.source)
        assertEquals(693134, meta.tmdbId)
        assertEquals("沙丘2", meta.title) // 保留中文标题
        assertEquals("Follow the mythic journey of Paul Atreides.", meta.overview) // 自动回退英文简介
        assertEquals(2024, meta.year)
        assertEquals(listOf("科幻", "冒险"), meta.genres)
        // 强制验证 Quest 3 OOM 保护缩略图尺寸
        assertEquals("https://image.tmdb.org/t/p/w342/dune2_zh.jpg", meta.posterUrl)
        assertEquals("https://image.tmdb.org/t/p/w1280/dune2_bg.jpg", meta.backdropUrl)
        assertEquals(0, aiServer.requestCount)
    }

    @Test
    fun `L2 TV episode matching hydrates season detail and caches repeated season calls`() = runTest {
        val seasonDetailCalls = AtomicInteger(0)
        val tvDetailCalls = AtomicInteger(0)

        tmdbServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/3/search/tv") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "page": 1,
                          "results": [
                            {
                              "id": 100088,
                              "name": "最后生还者",
                              "original_name": "The Last of Us",
                              "overview": "末日求生故事",
                              "first_air_date": "2023-01-15",
                              "vote_average": 8.6,
                              "popularity": 180.0,
                              "poster_path": "/tlou_poster.jpg",
                              "backdrop_path": "/tlou_bg.jpg"
                            }
                          ],
                          "total_results": 1
                        }
                        """.trimIndent()
                    )
                    path.startsWith("/3/tv/100088/season/1") -> {
                        seasonDetailCalls.incrementAndGet()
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
                                  "overview": "第一集简介",
                                  "season_number": 1,
                                  "episode_number": 1,
                                  "still_path": "/ep1_still.jpg"
                                },
                                {
                                  "id": 3003,
                                  "name": "很久很久",
                                  "overview": "第三集简介",
                                  "season_number": 1,
                                  "episode_number": 3,
                                  "still_path": "/ep3_still.jpg"
                                }
                              ]
                            }
                            """.trimIndent()
                        )
                    }
                    path.startsWith("/3/tv/100088") -> {
                        tvDetailCalls.incrementAndGet()
                        MockResponse().setResponseCode(200).setBody(
                            """
                            {
                              "id": 100088,
                              "name": "最后生还者",
                              "original_name": "The Last of Us",
                              "overview": "末日求生故事",
                              "first_air_date": "2023-01-15",
                              "vote_average": 8.6,
                              "genres": [{ "id": 18, "name": "剧情" }],
                              "poster_path": "/tlou_poster.jpg",
                              "backdrop_path": "/tlou_bg.jpg"
                            }
                            """.trimIndent()
                        )
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val engine = HybridScraperEngine(tmdbClient = createTmdbClient(), logger = logger)
        val batch = engine.scrapeBatch(
            listOf(
                ScrapeTarget("ep1", "TV/The.Last.of.Us.S01E01.2160p.HDR.mkv"),
                ScrapeTarget("ep3", "TV/The.Last.of.Us.S01E03.2160p.HDR.mkv")
            )
        )

        val ep3 = batch.results.getValue("ep3").metadata
        assertEquals(MetadataSource.TMDB, ep3.source)
        assertEquals(MediaType.EPISODE, ep3.mediaType)
        assertEquals(100088, ep3.tmdbId)
        assertEquals("最后生还者", ep3.title)
        assertEquals(1, ep3.seasonNumber)
        assertEquals(3, ep3.episodeNumber)
        assertEquals("很久很久", ep3.episodeTitle)
        assertEquals("第三集简介", ep3.overview)
        assertEquals("https://image.tmdb.org/t/p/w300/ep3_still.jpg", ep3.episodeStillUrl)
        // 批量缓存生效：同一剧集同一季仅请求 1 次剧集详情与 1 次季详情
        assertEquals(1, tvDetailCalls.get())
        assertEquals(1, seasonDetailCalls.get())
    }

    @Test
    fun `L3 AI batch fallback strips markdown fences, retries TMDB, and tracks token budget`() = runTest {
        tmdbServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/3/search/movie") && path.contains("Spirited") -> {
                        MockResponse().setResponseCode(200).setBody(
                            """
                            {
                              "page": 1,
                              "results": [
                                {
                                  "id": 129,
                                  "title": "千与千寻",
                                  "original_title": "千と千尋の神隠し",
                                  "overview": "少女千寻在神秘世界的成长冒险。",
                                  "release_date": "2001-07-20",
                                  "vote_average": 8.5,
                                  "popularity": 150.0,
                                  "poster_path": "/spirited.jpg",
                                  "backdrop_path": "/spirited_bg.jpg"
                                }
                              ],
                              "total_results": 1
                            }
                            """.trimIndent()
                        )
                    }
                    path.startsWith("/3/search/movie") || path.startsWith("/3/search/tv") -> {
                        MockResponse().setResponseCode(200).setBody("""{"page":1,"results":[],"total_results":0}""")
                    }
                    path.startsWith("/3/movie/129") -> {
                        MockResponse().setResponseCode(200).setBody(
                            """
                            {
                              "id": 129,
                              "title": "千与千寻",
                              "original_title": "千と千尋の神隠し",
                              "overview": "少女千寻在神秘世界的成长冒险。",
                              "release_date": "2001-07-20",
                              "vote_average": 8.5,
                              "genres": [{ "id": 16, "name": "动画" }, { "id": 14, "name": "奇幻" }],
                              "poster_path": "/spirited.jpg",
                              "backdrop_path": "/spirited_bg.jpg"
                            }
                            """.trimIndent()
                        )
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        // 模拟 AI 响应包裹在 ```json Markdown 围栏内
        val aiPayload = """
            {
              "choices": [
                {
                  "message": {
                    "role": "assistant",
                    "content": "```json\n[{\"id\":\"cryptic-1\",\"title\":\"千与千寻\",\"original_title\":\"Spirited Away\",\"year\":2001,\"media_type\":\"movie\",\"season\":null,\"episode\":null,\"confidence\":0.96}]\n```"
                  }
                }
              ],
              "usage": {
                "prompt_tokens": 220,
                "completion_tokens": 80,
                "total_tokens": 300
              }
            }
        """.trimIndent()
        aiServer.enqueue(MockResponse().setResponseCode(200).setBody(aiPayload))

        val aiClient = createAiClient(dailyTokenLimit = 10_000)
        val engine = HybridScraperEngine(
            tmdbClient = createTmdbClient(),
            aiClient = aiClient,
            logger = logger
        )

        val progressEvents = mutableListOf<ScrapeProgress>()
        val batch = engine.scrapeBatch(
            targets = listOf(
                ScrapeTarget("cryptic-1", "Ghibli_Archive/GHB_01_Chihiro_raw_rip.mkv")
            ),
            onProgress = { progressEvents.add(it) }
        )

        val item = batch.results.getValue("cryptic-1")
        assertEquals(MetadataSource.AI_TMDB, item.metadata.source)
        assertEquals(129, item.metadata.tmdbId)
        assertEquals("千与千寻", item.metadata.title)
        assertEquals(2001, item.metadata.year)
        assertEquals("https://image.tmdb.org/t/p/w342/spirited.jpg", item.metadata.posterUrl)
        assertEquals(1, batch.progress.aiFallbackCount)
        assertEquals(ScrapePhase.COMPLETED, batch.progress.phase)
        assertTrue(progressEvents.any { it.phase == ScrapePhase.AI_FALLBACK })

        // 验证 Bearer 鉴权头与 Token 统计
        val aiReq = aiServer.takeRequest()
        assertEquals("/v1/chat/completions", aiReq.path)
        assertEquals("Bearer sk-test-dummy-key", aiReq.getHeader("Authorization"))
        assertEquals(300, batch.aiTokenBudget.usedTokens)
        assertEquals(1, batch.aiTokenBudget.requestCount)
        assertEquals(0, batch.aiTokenBudget.skippedBatchCount)
    }

    @Test
    fun `AI daily token budget limit skips requests silently without error`() = runTest {
        tmdbServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(200).setBody("""{"page":1,"results":[],"total_results":0}""")
        }

        // 设置极低上限（100 token），单批估算必然超限
        val aiClient = createAiClient(dailyTokenLimit = 100)
        val engine = HybridScraperEngine(
            tmdbClient = createTmdbClient(),
            aiClient = aiClient,
            logger = logger
        )

        val batch = engine.scrapeBatch(
            listOf(ScrapeTarget("u-1", "Misc/unknown_clip_9981.mkv"))
        )

        val meta = batch.results.getValue("u-1").metadata
        assertEquals(MetadataSource.FILENAME, meta.source)
        assertNull(meta.tmdbId)
        assertEquals(0, aiServer.requestCount) // 未发出任何 AI 请求
        assertEquals(1, batch.aiTokenBudget.skippedBatchCount)
        assertEquals(0, batch.aiTokenBudget.usedTokens)
    }

    @Test
    fun `AI client chunks requests by maxBatchSize 15 and degrades cleanly on server error`() = runTest {
        // 18 条输入应拆为 2 批（15 + 3）；第一批成功，第二批返回 500 自动降级
        aiServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "choices": [
                    {
                      "message": {
                        "role": "assistant",
                        "content": "[{\"id\":\"id-1\",\"title\":\"盗梦空间\",\"original_title\":\"Inception\",\"year\":2010,\"media_type\":\"movie\",\"confidence\":0.92}]"
                      }
                    }
                  ],
                  "usage": { "total_tokens": 450 }
                }
                """.trimIndent()
            )
        )
        aiServer.enqueue(MockResponse().setResponseCode(500).setBody("internal error"))

        val aiClient = createAiClient(dailyTokenLimit = 50_000, maxBatchSize = 15)
        val inputs = (1..18).map { i ->
            AiFallbackInput(id = "id-$i", relativePath = "Unsorted/file_$i.mkv")
        }

        val suggestions = aiClient.inferMetadataBatch(inputs)
        assertEquals(2, aiServer.requestCount)
        assertEquals(1, suggestions.size)
        assertEquals("盗梦空间", suggestions["id-1"]?.title)

        val firstReqBody = aiServer.takeRequest().body.readUtf8()
        val secondReqBody = aiServer.takeRequest().body.readUtf8()
        assertTrue(firstReqBody.contains("id-15"))
        assertTrue(!firstReqBody.contains("id-16"))
        assertTrue(secondReqBody.contains("id-16"))
        assertTrue(secondReqBody.contains("id-18"))
    }

    @Test
    fun `manualMatchByTmdbId resolves movie and TV episode accurately and rejects invalid inputs`() = runTest {
        tmdbServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/3/movie/27205") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "id": 27205,
                          "title": "盗梦空间",
                          "original_title": "Inception",
                          "overview": "进入他人梦境窃取机密的盗梦团队。",
                          "release_date": "2010-07-15",
                          "vote_average": 8.4,
                          "genres": [{ "id": 28, "name": "动作" }, { "id": 878, "name": "科幻" }],
                          "poster_path": "/inception.jpg",
                          "backdrop_path": "/inception_bg.jpg"
                        }
                        """.trimIndent()
                    )
                    path.startsWith("/3/tv/1396/season/2") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "id": 3573,
                          "name": "第 2 季",
                          "season_number": 2,
                          "episodes": [
                            {
                              "id": 62090,
                              "name": "破损",
                              "overview": "老白与杰西面临新危机。",
                              "season_number": 2,
                              "episode_number": 5,
                              "still_path": "/bb_s2e5.jpg"
                            }
                          ]
                        }
                        """.trimIndent()
                    )
                    path.startsWith("/3/tv/1396") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "id": 1396,
                          "name": "绝命毒师",
                          "original_name": "Breaking Bad",
                          "overview": "化学教师误入歧途。",
                          "first_air_date": "2008-01-20",
                          "vote_average": 8.9,
                          "genres": [{ "id": 18, "name": "剧情" }, { "id": 80, "name": "犯罪" }],
                          "poster_path": "/bb_poster.jpg",
                          "backdrop_path": "/bb_bg.jpg"
                        }
                        """.trimIndent()
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val engine = HybridScraperEngine(tmdbClient = createTmdbClient(), logger = logger)

        // 1. 电影手动纠偏
        val movieResult = engine.manualMatchByTmdbId(
            tmdbId = 27205,
            mediaType = MediaType.MOVIE,
            mediaBadges = listOf("4K", "HDR")
        )
        assertTrue(movieResult.isSuccess)
        val movieMeta = movieResult.getOrThrow()
        assertEquals(27205, movieMeta.tmdbId)
        assertEquals("盗梦空间", movieMeta.title)
        assertEquals(2010, movieMeta.year)
        assertEquals(MetadataSource.TMDB, movieMeta.source)
        assertEquals(1.0f, movieMeta.confidence, 0.001f)
        assertEquals("https://image.tmdb.org/t/p/w342/inception.jpg", movieMeta.posterUrl)
        assertEquals("https://image.tmdb.org/t/p/w1280/inception_bg.jpg", movieMeta.backdropUrl)

        // 2. 剧集分集手动纠偏
        val epResult = engine.manualMatchByTmdbId(
            tmdbId = 1396,
            mediaType = MediaType.EPISODE,
            seasonNumber = 2,
            episodeNumber = 5
        )
        assertTrue(epResult.isSuccess)
        val epMeta = epResult.getOrThrow()
        assertEquals(1396, epMeta.tmdbId)
        assertEquals("绝命毒师", epMeta.title)
        assertEquals(2, epMeta.seasonNumber)
        assertEquals(5, epMeta.episodeNumber)
        assertEquals("破损", epMeta.episodeTitle)
        assertEquals("老白与杰西面临新危机。", epMeta.overview)
        assertEquals("https://image.tmdb.org/t/p/w300/bb_s2e5.jpg", epMeta.episodeStillUrl)

        // 3. 无效 ID 拒绝
        val invalid = engine.manualMatchByTmdbId(tmdbId = -1, mediaType = MediaType.MOVIE)
        assertTrue(invalid.isFailure)
        assertNotNull(invalid.exceptionOrNull()?.message)
    }

    private data class ConcurrentFakeMovie(
        val id: Int,
        val queryKey: String,
        val zhTitle: String,
        val enTitle: String,
        val year: Int
    )

    @Test
    fun `scrapeBatch runs L2 TMDB queries concurrently within semaphore ceiling, streams onItemResult, and keeps progress monotonic`() = runTest {
        val movies = listOf(
            ConcurrentFakeMovie(101, "Inception", "盗梦空间", "Inception", 2010),
            ConcurrentFakeMovie(102, "Interstellar", "星际穿越", "Interstellar", 2014),
            ConcurrentFakeMovie(103, "Arrival", "降临", "Arrival", 2016),
            ConcurrentFakeMovie(104, "Gravity", "地心引力", "Gravity", 2013),
            ConcurrentFakeMovie(105, "Tenet", "信条", "Tenet", 2020),
            ConcurrentFakeMovie(106, "Oppenheimer", "奥本海默", "Oppenheimer", 2023),
            ConcurrentFakeMovie(107, "Dunkirk", "敦刻尔克", "Dunkirk", 2017),
            ConcurrentFakeMovie(108, "Memento", "记忆碎片", "Memento", 2000)
        )

        val inFlight = AtomicInteger(0)
        val maxObservedInFlight = AtomicInteger(0)

        tmdbServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val active = inFlight.incrementAndGet()
                maxObservedInFlight.accumulateAndGet(active, ::maxOf)
                try {
                    Thread.sleep(70)
                    val path = request.requestUrl?.encodedPath.orEmpty()
                    val query = request.requestUrl?.queryParameter("query").orEmpty()
                    if (path.endsWith("/search/movie")) {
                        val hit = movies.firstOrNull { query.equals(it.queryKey, ignoreCase = true) }
                        return if (hit != null) {
                            MockResponse().setResponseCode(200).setBody(
                                """
                                {
                                  "page": 1,
                                  "total_results": 1,
                                  "results": [
                                    {
                                      "id": ${hit.id},
                                      "title": "${hit.zhTitle}",
                                      "original_title": "${hit.enTitle}",
                                      "overview": "${hit.zhTitle}剧情简介",
                                      "release_date": "${hit.year}-07-01",
                                      "vote_average": 8.5,
                                      "popularity": 120.0,
                                      "poster_path": "/p_${hit.id}.jpg",
                                      "backdrop_path": "/b_${hit.id}.jpg"
                                    }
                                  ]
                                }
                                """.trimIndent()
                            )
                        } else {
                            MockResponse().setResponseCode(200).setBody("""{"page":1,"results":[],"total_results":0}""")
                        }
                    }
                    val detailMovie = movies.firstOrNull { path.endsWith("/movie/${it.id}") }
                    return if (detailMovie != null) {
                        MockResponse().setResponseCode(200).setBody(
                            """
                            {
                              "id": ${detailMovie.id},
                              "title": "${detailMovie.zhTitle}",
                              "original_title": "${detailMovie.enTitle}",
                              "overview": "${detailMovie.zhTitle}剧情简介",
                              "release_date": "${detailMovie.year}-07-01",
                              "vote_average": 8.5,
                              "genres": [{"id": 878, "name": "科幻"}],
                              "poster_path": "/p_${detailMovie.id}.jpg",
                              "backdrop_path": "/b_${detailMovie.id}.jpg"
                            }
                            """.trimIndent()
                        )
                    } else {
                        MockResponse().setResponseCode(404)
                    }
                } finally {
                    inFlight.decrementAndGet()
                }
            }
        }

        val engine = HybridScraperEngine(
            tmdbClient = createTmdbClient(),
            logger = logger,
            maxTmdbConcurrency = 4
        )

        val targets = movies.map { m ->
            ScrapeTarget(
                itemId = "item-${m.id}",
                relativePath = "Movies/${m.enTitle}.${m.year}.2160p.mkv"
            )
        }

        val progressEvents = Collections.synchronizedList(mutableListOf<ScrapeProgress>())
        val streamedItems = Collections.synchronizedList(mutableListOf<ScrapeItemResult>())

        val batch = engine.scrapeBatch(
            targets = targets,
            onProgress = { progressEvents += it },
            onItemResult = { streamedItems += it }
        )

        assertEquals(8, batch.results.size)
        assertEquals(8, batch.progress.matchedCount)
        assertEquals(8, batch.progress.processedCount)
        assertEquals(ScrapePhase.COMPLETED, batch.progress.phase)

        // 1. 验证真正并发且未超过 Semaphore(4) 上限
        assertTrue(
            "L2 应并发请求 TMDB（期望峰值 >= 2），实际峰值=${maxObservedInFlight.get()}",
            maxObservedInFlight.get() >= 2
        )
        assertTrue(
            "L2 并发不应超过 Semaphore(4) 上限，实际峰值=${maxObservedInFlight.get()}",
            maxObservedInFlight.get() <= 4
        )

        // 2. 验证流式回调 onItemResult 逐条回报全部 8 条
        assertEquals(8, streamedItems.size)
        assertEquals(targets.map { it.itemId }.toSet(), streamedItems.map { it.itemId }.toSet())

        // 3. 验证进度 processedCount 严格单调递增，最终以 COMPLETED 收尾
        assertTrue(progressEvents.size >= 9)
        for (i in 1 until progressEvents.size) {
            assertTrue(
                "进度应单调递增，idx=$i prev=${progressEvents[i - 1].processedCount} curr=${progressEvents[i].processedCount}",
                progressEvents[i].processedCount >= progressEvents[i - 1].processedCount
            )
        }
        assertEquals(ScrapePhase.COMPLETED, progressEvents.last().phase)

        // 4. 返回结果保留输入顺序且内容完整
        assertEquals(targets.map { it.itemId }, batch.results.keys.toList())
        assertEquals("盗梦空间", batch.results.getValue("item-101").metadata.title)
        assertEquals("记忆碎片", batch.results.getValue("item-108").metadata.title)
    }

    @Test
    fun `scrapeBatch emits transparent breakdown counters, AI active status, and ScrapeItemResult aiInvolved details`() = runTest {
        tmdbServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                val query = request.requestUrl?.queryParameter("query").orEmpty()
                return when {
                    path.startsWith("/3/search/movie") && query.contains("Dune", ignoreCase = true) -> {
                        MockResponse().setResponseCode(200).setBody(
                            """
                            {
                              "page": 1,
                              "total_results": 1,
                              "results": [
                                {
                                  "id": 693134,
                                  "title": "沙丘2",
                                  "original_title": "Dune: Part Two",
                                  "overview": "保罗·厄崔迪的沙漠征程。",
                                  "release_date": "2024-02-27",
                                  "vote_average": 8.4,
                                  "popularity": 200.0,
                                  "poster_path": "/dune2.jpg",
                                  "backdrop_path": "/dune2_bg.jpg"
                                }
                              ]
                            }
                            """.trimIndent()
                        )
                    }
                    path.startsWith("/3/movie/693134") -> {
                        MockResponse().setResponseCode(200).setBody(
                            """
                            {
                              "id": 693134,
                              "title": "沙丘2",
                              "original_title": "Dune: Part Two",
                              "overview": "保罗·厄崔迪的沙漠征程。",
                              "release_date": "2024-02-27",
                              "vote_average": 8.4,
                              "genres": [{ "id": 878, "name": "科幻" }],
                              "poster_path": "/dune2.jpg",
                              "backdrop_path": "/dune2_bg.jpg"
                            }
                            """.trimIndent()
                        )
                    }
                    path.startsWith("/3/search/movie") &&
                        (query.contains("Spirited", ignoreCase = true) || query.contains("千与千寻")) -> {
                        MockResponse().setResponseCode(200).setBody(
                            """
                            {
                              "page": 1,
                              "total_results": 1,
                              "results": [
                                {
                                  "id": 129,
                                  "title": "千与千寻",
                                  "original_title": "Spirited Away",
                                  "overview": "少女千寻在神秘世界的成长冒险。",
                                  "release_date": "2001-07-20",
                                  "vote_average": 8.5,
                                  "popularity": 160.0,
                                  "poster_path": "/spirited.jpg",
                                  "backdrop_path": "/spirited_bg.jpg"
                                }
                              ]
                            }
                            """.trimIndent()
                        )
                    }
                    path.startsWith("/3/movie/129") -> {
                        MockResponse().setResponseCode(200).setBody(
                            """
                            {
                              "id": 129,
                              "title": "千与千寻",
                              "original_title": "Spirited Away",
                              "overview": "少女千寻在神秘世界的成长冒险。",
                              "release_date": "2001-07-20",
                              "vote_average": 8.5,
                              "genres": [{ "id": 16, "name": "动画" }],
                              "poster_path": "/spirited.jpg",
                              "backdrop_path": "/spirited_bg.jpg"
                            }
                            """.trimIndent()
                        )
                    }
                    path.startsWith("/3/search/movie") || path.startsWith("/3/search/tv") -> {
                        MockResponse().setResponseCode(200).setBody("""{"page":1,"results":[],"total_results":0}""")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        // AI 返回两条建议：一条命中 TMDB，一条 TMDB 未命中但由 AI 直接补全；第三条无建议回退文件名
        val aiPayload = """
            {
              "choices": [
                {
                  "message": {
                    "role": "assistant",
                    "content": "[{\"id\":\"t-ai-tmdb\",\"title\":\"千与千寻\",\"original_title\":\"Spirited Away\",\"year\":2001,\"media_type\":\"movie\",\"confidence\":0.96},{\"id\":\"t-ai-direct\",\"title\":\"独立微电影\",\"original_title\":\"Indie Short\",\"year\":2025,\"media_type\":\"movie\",\"confidence\":0.88}]"
                  }
                }
              ],
              "usage": { "total_tokens": 280 }
            }
        """.trimIndent()
        aiServer.enqueue(MockResponse().setResponseCode(200).setBody(aiPayload))

        val aiClient = createAiClient(dailyTokenLimit = 20_000)
        assertEquals("gpt-4o-mini", aiClient.getActiveModelLabel())

        val unconfiguredAi = AiMetadataFallbackClient(
            okHttpClient = okHttpClient,
            baseUrl = "",
            model = "",
            apiKey = "",
            logger = logger
        )
        assertEquals("未配置", unconfiguredAi.getActiveModelLabel())

        val namespacedAi = AiMetadataFallbackClient(
            okHttpClient = okHttpClient,
            baseUrl = aiServer.url("/v1").toString().trimEnd('/'),
            model = "openai/gpt-4o-mini",
            apiKey = "sk-test-dummy-key",
            logger = logger
        )
        assertEquals("gpt-4o-mini", namespacedAi.getActiveModelLabel())

        val sensitiveModelAi = AiMetadataFallbackClient(
            okHttpClient = okHttpClient,
            baseUrl = aiServer.url("/v1").toString().trimEnd('/'),
            model = "sk-accidental-secret-key",
            apiKey = "sk-test-dummy-key",
            logger = logger
        )
        assertEquals("自定义模型", sensitiveModelAi.getActiveModelLabel())

        val engine = HybridScraperEngine(
            tmdbClient = createTmdbClient(),
            aiClient = aiClient,
            logger = logger
        )

        val targets = listOf(
            ScrapeTarget(
                itemId = "t-nfo",
                relativePath = "Movies/LocalHit.2023.mkv",
                localMetadata = LocalMetadataHint(title = "本地电影", year = 2023, mediaType = MediaType.MOVIE)
            ),
            ScrapeTarget("t-tmdb", "Movies/Dune.Part.Two.2024.2160p.mkv"),
            ScrapeTarget("t-ai-tmdb", "Archive/GHB_01_Chihiro_raw_rip.mkv"),
            ScrapeTarget("t-ai-direct", "Archive/Mystery_Indie_Film_09.mkv"),
            ScrapeTarget("t-unmatched", "Archive/CAM_20250101_001.mkv")
        )

        val progressEvents = Collections.synchronizedList(mutableListOf<ScrapeProgress>())
        val streamedResults = Collections.synchronizedList(mutableListOf<ScrapeItemResult>())

        val batch = engine.scrapeBatch(
            targets = targets,
            onProgress = { progressEvents += it },
            onItemResult = { streamedResults += it }
        )

        // 1. 验证 AI 介入前立刻发射了带 aiActiveCount 与模型名的 AI_FALLBACK 进度
        val aiStartEvent = progressEvents.firstOrNull {
            it.phase == ScrapePhase.AI_FALLBACK && it.aiActiveCount == 3
        }
        assertNotNull("进入 L3 AI 阶段前必须发射 aiActiveCount=3 的透明进度", aiStartEvent)
        assertTrue(aiStartEvent!!.aiLastDetail.contains("gpt-4o-mini"))
        assertTrue(aiStartEvent.aiLastDetail.contains("正在批量解析 3 部疑难文件名"))
        assertTrue(aiStartEvent.statusMessage.contains("AI"))

        // 2. 验证最终分项计数全部精确匹配
        val done = batch.progress
        assertEquals(ScrapePhase.COMPLETED, done.phase)
        assertEquals(5, done.totalCount)
        assertEquals(5, done.processedCount)
        assertEquals(1, done.localNfoCount)
        assertEquals(1, done.tmdbMatchedCount)
        assertEquals(1, done.aiMatchedCount)
        assertEquals(1, done.aiFallbackCount)
        assertEquals(3, done.matchedCount)
        assertEquals(2, done.failedCount)
        assertEquals(0, done.aiActiveCount)
        assertTrue(done.aiLastDetail.contains("gpt-4o-mini"))

        // 3. 验证逐条 ScrapeItemResult 的 aiInvolved 与中文 aiDetail
        assertEquals(5, streamedResults.size)
        val nfoRes = batch.results.getValue("t-nfo")
        assertFalse(nfoRes.aiInvolved)
        assertEquals("本地 NFO 命中", nfoRes.aiDetail)

        val tmdbRes = batch.results.getValue("t-tmdb")
        assertFalse(tmdbRes.aiInvolved)
        assertEquals("TMDB 精准命中", tmdbRes.aiDetail)

        val aiTmdbRes = batch.results.getValue("t-ai-tmdb")
        assertTrue(aiTmdbRes.aiInvolved)
        assertEquals(MetadataSource.AI_TMDB, aiTmdbRes.metadata.source)
        assertEquals("AI 解析「千与千寻 (2001)」→ TMDB 命中", aiTmdbRes.aiDetail)

        val aiDirectRes = batch.results.getValue("t-ai-direct")
        assertTrue(aiDirectRes.aiInvolved)
        assertEquals("独立微电影", aiDirectRes.metadata.title)
        assertEquals("AI 直接补全元数据（TMDB 未命中）", aiDirectRes.aiDetail)

        val unmatchedRes = batch.results.getValue("t-unmatched")
        assertTrue(unmatchedRes.aiInvolved)
        assertTrue(unmatchedRes.aiDetail.contains("未能匹配"))

        // 4. 零泄露日志验证：不记录原始文件名与 API Key
        val report = logger.exportRedactedReport()
        assertFalse(report.contains("sk-test-dummy-key"))
        assertFalse(report.contains("GHB_01_Chihiro_raw_rip.mkv"))
        assertFalse(report.contains("CAM_20250101_001.mkv"))
    }

    @Test
    fun `scrapeBatch explains missing AI config and exhausted AI quota clearly in aiLastDetail`() = runTest {
        tmdbServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(200).setBody("""{"page":1,"results":[],"total_results":0}""")
        }

        // 场景 A：未配置 AI 兜底，但存在 2 部疑难片名未命中 TMDB
        val engineNoAi = HybridScraperEngine(
            tmdbClient = createTmdbClient(),
            aiClient = null,
            logger = logger
        )
        val noAiBatch = engineNoAi.scrapeBatch(
            listOf(
                ScrapeTarget("miss-1", "Misc/raw_clip_001.mkv"),
                ScrapeTarget("miss-2", "Misc/raw_clip_002.mkv")
            )
        )
        assertEquals(2, noAiBatch.progress.failedCount)
        assertEquals(0, noAiBatch.progress.aiMatchedCount)
        assertEquals(0, noAiBatch.progress.aiActiveCount)
        assertEquals(
            "存在 2 部疑难片名未命中 TMDB（未配置 AI 兜底，可在设置中配置后开启智能辅助）",
            noAiBatch.progress.aiLastDetail
        )
        assertFalse(noAiBatch.results.getValue("miss-1").aiInvolved)
        assertEquals("未能匹配（保留文件名）", noAiBatch.results.getValue("miss-1").aiDetail)

        // 场景 B：AI 今日 Token 配额已达上限，跳过 AI 解析并明确展示原因
        val exhaustedClient = createAiClient(dailyTokenLimit = 50)
        val engineQuota = HybridScraperEngine(
            tmdbClient = createTmdbClient(),
            aiClient = exhaustedClient,
            logger = logger
        )
        val quotaEvents = Collections.synchronizedList(mutableListOf<ScrapeProgress>())
        val quotaBatch = engineQuota.scrapeBatch(
            targets = listOf(ScrapeTarget("q-1", "Misc/unknown_clip_7788.mkv")),
            onProgress = { quotaEvents += it }
        )

        assertEquals(0, aiServer.requestCount)
        assertEquals(1, quotaBatch.progress.failedCount)
        assertEquals(0, quotaBatch.progress.aiActiveCount)
        assertEquals("今日 AI Token 配额已达上限，已跳过 AI 解析", quotaBatch.progress.aiLastDetail)
        assertTrue(
            quotaEvents.any {
                it.phase == ScrapePhase.AI_FALLBACK &&
                    it.aiLastDetail == "今日 AI Token 配额已达上限，已跳过 AI 解析"
            }
        )
        assertFalse(quotaBatch.results.getValue("q-1").aiInvolved)
        assertEquals("未能匹配（保留文件名）", quotaBatch.results.getValue("q-1").aiDetail)
    }

    @Test
    fun `TmdbApiClient retries 429 honoring capped Retry-After and skips en-US fallback when top match is complete`() = runTest {
        val recordedDelays = mutableListOf<Long>()
        val client = TmdbApiClient(
            okHttpClient = okHttpClient,
            apiKey = "test-tmdb-key-123",
            baseUrl = tmdbServer.url("/3").toString().trimEnd('/'),
            logger = logger,
            delayFn = { ms -> recordedDelays += ms }
        )

        tmdbServer.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After", "10"))
        tmdbServer.enqueue(MockResponse().setResponseCode(429))
        tmdbServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "page": 1,
                  "total_results": 2,
                  "results": [
                    {
                      "id": 27205,
                      "title": "盗梦空间",
                      "original_title": "Inception",
                      "overview": "完整的中文简介",
                      "release_date": "2010-07-15",
                      "vote_average": 8.4,
                      "popularity": 150.0,
                      "poster_path": "/inception.jpg"
                    },
                    {
                      "id": 99999,
                      "title": "冷门条目",
                      "original_title": "Obscure Entry",
                      "overview": "",
                      "release_date": "2010-01-01",
                      "popularity": 1.0
                    }
                  ]
                }
                """.trimIndent()
            )
        )

        val results = client.searchMovie("Inception", year = 2010)
        assertEquals(2, results.size)
        assertEquals("盗梦空间", results.first().title)
        assertEquals(listOf(3000L, 1000L), recordedDelays)
        // 2 次 429 + 1 次成功，且首条已有完整标题与简介，不得触发冗余 en-US 回退请求
        assertEquals(3, tmdbServer.requestCount)
    }

    @Test
    fun `AiMetadataFallbackClient prevents concurrent token budget TOCTOU overrun via atomic reservation`() = runTest {
        val handledRequests = AtomicInteger(0)
        aiServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                handledRequests.incrementAndGet()
                Thread.sleep(120)
                return MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "choices": [
                        {
                          "message": {
                            "role": "assistant",
                            "content": "[{\"id\":\"c-1\",\"title\":\"盗梦空间\",\"year\":2010,\"media_type\":\"movie\",\"confidence\":0.95}]"
                          }
                        }
                      ],
                      "usage": { "total_tokens": 350 }
                    }
                    """.trimIndent()
                )
            }
        }

        // 预算仅足够 1 批估算（约 550 tokens），不足以并发放行 2 批
        val aiClient = createAiClient(dailyTokenLimit = 800)
        val input = listOf(AiFallbackInput(id = "c-1", relativePath = "Unsorted/mystery_01.mkv"))

        val results = listOf(
            async { aiClient.inferMetadataBatch(input) },
            async { aiClient.inferMetadataBatch(input) }
        ).awaitAll()

        assertEquals(1, handledRequests.get())
        assertEquals(1, results.count { it.isNotEmpty() })
        val budget = aiClient.getTokenBudgetState()
        assertEquals(350, budget.usedTokens)
        assertEquals(1, budget.requestCount)
        assertEquals(1, budget.skippedBatchCount)
    }
}
