package com.spatialmedia.data.emby

import com.spatialmedia.data.security.RedactingDiagnosticLogger
import com.spatialmedia.domain.CinemaDisplayConfig
import com.spatialmedia.domain.LibraryViewMode
import com.spatialmedia.domain.MediaItem
import com.spatialmedia.domain.MediaPartHelper
import com.spatialmedia.domain.MediaSortBy
import com.spatialmedia.domain.MediaType
import com.spatialmedia.domain.ServerConfig
import com.spatialmedia.domain.StereoLayout
import com.spatialmedia.domain.SubtitleTuningConfig
import com.spatialmedia.domain.VideoColorConfig
import com.spatialmedia.domain.VideoFormatSpec
import com.spatialmedia.domain.VideoProjection
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class EmbyRepositoryTest {

    private lateinit var mockServer: MockWebServer
    private lateinit var okHttpClient: OkHttpClient
    private lateinit var logger: RedactingDiagnosticLogger

    @Before
    fun setUp() {
        mockServer = MockWebServer()
        mockServer.start()
        okHttpClient = OkHttpClient.Builder().build()
        logger = RedactingDiagnosticLogger()
    }

    @After
    fun tearDown() {
        mockServer.shutdown()
    }

    private fun baseServerConfig(
        accessToken: String = "emby-token-xyz",
        userId: String = "user-001"
    ): ServerConfig = ServerConfig(
        id = "srv-test",
        name = "Test Emby",
        baseUrl = mockServer.url("/").toString().trimEnd('/'),
        username = "alice",
        password = "secret-password",
        accessToken = accessToken,
        userId = userId,
        customUserAgent = "SpatialTestUA/1.0",
        customHeaders = mapOf("X-Custom-Edge" to "quest3")
    )

    @Test
    fun `authenticate sends auth headers and updates server token and userId`() = runTest {
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "User": { "Id": "u-999", "Name": "alice" },
                      "AccessToken": "fresh-secret-token-777",
                      "ServerId": "srv-emby-1"
                    }
                    """.trimIndent()
                )
        )

        val unauthenticated = baseServerConfig(accessToken = "", userId = "")
        val repo = EmbyRepository(unauthenticated, okHttpClient, logger)

        val result = repo.authenticate(unauthenticated)
        assertTrue(result.isSuccess)
        val authed = result.getOrThrow()
        assertEquals("u-999", authed.userId)
        assertEquals("fresh-secret-token-777", authed.accessToken)

        val recorded = mockServer.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/emby/Users/AuthenticateByName", recorded.path)
        assertEquals("SpatialTestUA/1.0", recorded.getHeader("User-Agent"))
        assertEquals("quest3", recorded.getHeader("X-Custom-Edge"))
        assertTrue(recorded.getHeader("X-Emby-Authorization").orEmpty().contains("MediaBrowser Client="))
        val body = recorded.body.readUtf8()
        assertTrue(body.contains("\"Username\":\"alice\""))
        assertTrue(body.contains("\"Pw\":\"secret-password\""))
    }

    @Test
    fun `getLibraries and getItems parse Emby responses and apply bounded image widths`() = runTest {
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "Items": [
                        {
                          "Id": "lib-1",
                          "Name": "Movies",
                          "CollectionType": "movies",
                          "ImageTags": { "Primary": "tag-lib-1" }
                        }
                      ],
                      "TotalRecordCount": 1
                    }
                    """.trimIndent()
                )
        )
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "Items": [
                        {
                          "Id": "item-10",
                          "Name": "Solaris",
                          "OriginalTitle": "Solaris Orig",
                          "Type": "Movie",
                          "Overview": "Deep space mystery",
                          "ProductionYear": 2024,
                          "CommunityRating": 8.7,
                          "Genres": ["Sci-Fi", "Drama"],
                          "RunTimeTicks": 60000000000,
                          "Path": "/media/Solaris.2024.mkv",
                          "UserData": { "PlaybackPositionTicks": 15000000000, "Played": false },
                          "ImageTags": { "Primary": "p-tag" },
                          "BackdropImageTags": ["b-tag"]
                        }
                      ],
                      "TotalRecordCount": 42
                    }
                    """.trimIndent()
                )
        )

        val repo = EmbyRepository(baseServerConfig(), okHttpClient, logger)

        val libs = repo.getLibraries().getOrThrow()
        assertEquals(1, libs.size)
        assertEquals("Movies", libs[0].name)
        assertTrue(libs[0].imageUrl.orEmpty().contains("maxWidth=480"))

        val page = repo.getItems(
            libraryId = "lib-1",
            startIndex = 0,
            limit = 20,
            searchQuery = "Solaris",
            sortBy = MediaSortBy.RATING
        ).getOrThrow()

        assertEquals(42, page.totalCount)
        assertEquals(1, page.items.size)
        val movie = page.items[0]
        assertEquals("item-10", movie.id)
        assertEquals(MediaType.MOVIE, movie.type)
        assertEquals(2024, movie.year)
        assertEquals(1_500_000L, movie.positionMs)
        assertTrue(movie.primaryImageUrl.orEmpty().contains("maxWidth=480"))
        assertTrue(movie.backdropImageUrl.orEmpty().contains("maxWidth=1280"))

        val viewsReq = mockServer.takeRequest()
        assertEquals("/emby/Users/user-001/Views", viewsReq.path)
        assertEquals("emby-token-xyz", viewsReq.getHeader("X-Emby-Token"))

        val itemsReq = mockServer.takeRequest()
        assertTrue(itemsReq.path.orEmpty().startsWith("/emby/Users/user-001/Items?"))
        assertTrue(itemsReq.path.orEmpty().contains("ParentId=lib-1"))
        assertTrue(itemsReq.path.orEmpty().contains("SearchTerm=Solaris"))
        assertTrue(itemsReq.path.orEmpty().contains("SortBy=CommunityRating"))
    }

    @Test
    fun `getSeasons and getEpisodes parse TV hierarchy`() = runTest {
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "Items": [
                        {
                          "Id": "season-1",
                          "SeriesId": "series-99",
                          "Name": "Season 1",
                          "IndexNumber": 1,
                          "ChildCount": 8,
                          "ImageTags": { "Primary": "s1-tag" }
                        }
                      ],
                      "TotalRecordCount": 1
                    }
                    """.trimIndent()
                )
        )
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "Items": [
                        {
                          "Id": "ep-101",
                          "SeriesId": "series-99",
                          "SeasonId": "season-1",
                          "Name": "Pilot",
                          "Overview": "Episode one",
                          "ParentIndexNumber": 1,
                          "IndexNumber": 1,
                          "RunTimeTicks": 27000000000,
                          "Path": "/tv/Show/S01E01.mkv",
                          "UserData": { "PlaybackPositionTicks": 3000000000, "Played": false }
                        }
                      ],
                      "TotalRecordCount": 1
                    }
                    """.trimIndent()
                )
        )

        val repo = EmbyRepository(baseServerConfig(), okHttpClient, logger)
        val seasons = repo.getSeasons("series-99").getOrThrow()
        assertEquals(1, seasons.size)
        assertEquals(8, seasons[0].episodeCount)

        val episodes = repo.getEpisodes("series-99", "season-1").getOrThrow()
        assertEquals(1, episodes.size)
        assertEquals("Pilot", episodes[0].title)
        assertEquals(300_000L, episodes[0].positionMs)
        assertEquals("/tv/Show/S01E01.mkv", episodes[0].filePath)
    }

    @Test
    fun `resolvePlayback supports 302 STRM HTTP source external subtitles audio tracks and format detection`() = runTest {
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "PlaySessionId": "sess-vr-123",
                      "MediaSources": [
                        {
                          "Id": "src-strm-1",
                          "Protocol": "Http",
                          "Path": "https://cdn.example.com/direct/Kyoto_VR180_SBS.mp4?sign=abc123",
                          "RequiredHttpHeaders": { "Referer": "https://cloud.example.com/" },
                          "MediaStreams": [
                            {
                              "Type": "Audio",
                              "Index": 1,
                              "Codec": "aac",
                              "Language": "eng",
                              "DisplayTitle": "English Stereo",
                              "Channels": 2,
                              "IsDefault": true
                            },
                            {
                              "Type": "Subtitle",
                              "Index": 2,
                              "Codec": "srt",
                              "Language": "chi",
                              "DisplayTitle": "Chinese (External SRT)",
                              "IsExternal": true,
                              "IsDefault": true,
                              "DeliveryUrl": "/Videos/item-vr-1/src-strm-1/Subtitles/2/Stream.srt?api_key=emby-token-xyz"
                            },
                            {
                              "Type": "Subtitle",
                              "Index": 3,
                              "Codec": "ass",
                              "Language": "eng",
                              "DisplayTitle": "Embedded ASS",
                              "IsExternal": false
                            }
                          ]
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )

        var capturedHint: String? = null
        val repo = EmbyRepository(
            initialServer = baseServerConfig(),
            okHttpClient = okHttpClient,
            logger = logger,
            formatDetector = { hint ->
                capturedHint = hint
                if (hint?.contains("VR180", ignoreCase = true) == true) {
                    VideoFormatSpec(VideoProjection.VR180, StereoLayout.SIDE_BY_SIDE)
                } else {
                    VideoFormatSpec()
                }
            }
        )

        val item = MediaItem(
            id = "item-vr-1",
            title = "Kyoto Dawn",
            type = MediaType.VIDEO,
            runtimeTicks = 12_000_000_000L,
            playbackPositionTicks = 1_200_000_000L
        )

        val spec = repo.resolvePlayback(item).getOrThrow()

        assertEquals("https://cdn.example.com/direct/Kyoto_VR180_SBS.mp4?sign=abc123", spec.streamUrl)
        assertEquals("sess-vr-123", spec.playSessionId)
        assertEquals("src-strm-1", spec.mediaSourceId)
        assertEquals(120_000L, spec.startPositionMs)
        assertEquals("SpatialTestUA/1.0", spec.userAgent)
        assertEquals("https://cloud.example.com/", spec.requestHeaders["Referer"])
        assertEquals("quest3", spec.requestHeaders["X-Custom-Edge"])
        // Do not leak Emby server token to third-party CDN HTTP sources
        assertFalse(spec.requestHeaders.containsKey("X-Emby-Token"))

        assertEquals(VideoProjection.VR180, spec.detectedFormat.projection)
        assertEquals(StereoLayout.SIDE_BY_SIDE, spec.detectedFormat.stereoLayout)
        assertNotNull(capturedHint)

        // Only IsExternal=true supported text subtitle should be in externalSubtitles
        assertEquals(1, spec.externalSubtitles.size)
        val sub = spec.externalSubtitles[0]
        assertEquals("chi", sub.language)
        assertEquals("application/x-subrip", sub.mimeType)
        assertTrue(
            sub.url.orEmpty().endsWith("/emby/Videos/item-vr-1/src-strm-1/Subtitles/2/Stream.srt?api_key=emby-token-xyz")
        )

        assertEquals(1, spec.audioTracks.size)
        assertEquals("aac", spec.audioTracks[0].codec)
        assertEquals(2, spec.audioTracks[0].channels)

        // Verify PlaybackInfo query & body sent wildcard DirectPlay profile + IsPlayback + AutoOpenLiveStream
        val playbackReq = mockServer.takeRequest()
        assertEquals("POST", playbackReq.method)
        val reqPath = playbackReq.path.orEmpty()
        assertTrue(reqPath.startsWith("/emby/Items/item-vr-1/PlaybackInfo?"))
        assertTrue(reqPath.contains("IsPlayback=true"))
        assertTrue(reqPath.contains("AutoOpenLiveStream=true"))
        val reqBody = playbackReq.body.readUtf8()
        assertTrue(reqBody.contains("\"IsPlayback\":true"))
        assertTrue(reqBody.contains("\"EnableDirectPlay\":true"))
        assertTrue(reqBody.contains("\"EnableDirectStream\":true"))
        assertTrue(reqBody.contains("\"EnableTranscoding\":true"))
        assertTrue(reqBody.contains("\"AutoOpenLiveStream\":true"))
        assertTrue(reqBody.contains("\"DirectPlayProfiles\""))
        assertTrue(reqBody.contains("\"Container\":\"\""))
        // DirectPlayProfiles must not hardcode restrictive VideoCodec/AudioCodec lists
        assertFalse(reqBody.contains("\"AudioCodec\":\"aac,ac3"))
        assertTrue(reqBody.contains("\"TranscodingProfiles\""))
        // SubtitleProfiles must declare External delivery for standalone PGS/SUP so Emby avoids Encode
        assertTrue(reqBody.contains("\"Format\":\"pgssub\",\"Method\":\"External\""))
        assertTrue(reqBody.contains("\"Format\":\"sup\",\"Method\":\"External\""))
        assertTrue(reqBody.contains("\"Format\":\"pgs\",\"Method\":\"External\""))
    }

    @Test
    fun `resolvePlayback falls back to static stream URL and reports playback progress sync`() = runTest {
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "PlaySessionId": "sess-local-1",
                      "MediaSources": [
                        {
                          "Id": "src-local-1",
                          "Protocol": "File",
                          "Path": "/mnt/movies/Demo.mkv"
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )
        // Start, Progress, Stop responses
        repeat(3) {
            mockServer.enqueue(MockResponse().setResponseCode(204))
        }

        val server = baseServerConfig()
        val repo = EmbyRepository(server, okHttpClient, logger)
        val item = MediaItem(id = "mov-5", title = "Demo", type = MediaType.MOVIE)

        val spec = repo.resolvePlayback(item).getOrThrow()
        assertEquals(
            "${server.baseUrl}/emby/Videos/mov-5/original?MediaSourceId=src-local-1&PlaySessionId=sess-local-1&DeviceId=quest3-spatial-cinema&api_key=emby-token-xyz",
            spec.streamUrl
        )
        assertEquals(
            listOf(
                "${server.baseUrl}/emby/Videos/mov-5/stream?Static=true&MediaSourceId=src-local-1&PlaySessionId=sess-local-1&DeviceId=quest3-spatial-cinema&api_key=emby-token-xyz"
            ),
            spec.fallbackStreamUrls
        )
        assertEquals("emby-token-xyz", spec.requestHeaders["X-Emby-Token"])

        assertTrue(repo.reportPlaybackStart(spec, 0L).isSuccess)
        assertTrue(repo.reportPlaybackProgress(spec, 45_000L, isPaused = true).isSuccess)
        assertTrue(repo.reportPlaybackStopped(spec, 90_000L).isSuccess)

        mockServer.takeRequest() // PlaybackInfo
        val startReq = mockServer.takeRequest()
        assertEquals("/emby/Sessions/Playing", startReq.path)
        assertTrue(startReq.body.readUtf8().contains("\"PositionTicks\":0"))

        val progressReq = mockServer.takeRequest()
        assertEquals("/emby/Sessions/Playing/Progress", progressReq.path)
        val progressBody = progressReq.body.readUtf8()
        assertTrue(progressBody.contains("\"PositionTicks\":450000000"))
        assertTrue(progressBody.contains("\"IsPaused\":true"))

        val stopReq = mockServer.takeRequest()
        assertEquals("/emby/Sessions/Playing/Stopped", stopReq.path)
        assertTrue(stopReq.body.readUtf8().contains("\"PositionTicks\":900000000"))

        // Verify diagnostic logs never expose raw token
        val report = logger.exportRedactedReport()
        assertFalse(report.contains("emby-token-xyz"))
    }

    @Test
    fun `resolvePlayback builds container static URL and ordered fallback chain with transcoding last`() = runTest {
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "PlaySessionId": "sess-9",
                      "MediaSources": [
                        {
                          "Id": "src-9",
                          "Protocol": "File",
                          "Container": "mkv",
                          "ETag": "etag-9",
                          "Path": "/mnt/movies/Alpha.2025.mkv",
                          "DirectStreamUrl": "/Videos/mov-9/stream.mkv?Static=true&MediaSourceId=src-9",
                          "TranscodingUrl": "/videos/mov-9/master.m3u8?MediaSourceId=src-9",
                          "SupportsDirectPlay": true,
                          "SupportsDirectStream": true,
                          "SupportsTranscoding": true
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )

        val server = baseServerConfig()
        val repo = EmbyRepository(server, okHttpClient, logger)
        val item = MediaItem(id = "mov-9", title = "Alpha", type = MediaType.MOVIE)

        val spec = repo.resolvePlayback(item).getOrThrow()

        assertEquals("mkv", spec.containerHint)
        assertEquals(
            "${server.baseUrl}/emby/Videos/mov-9/stream.mkv?Static=true&MediaSourceId=src-9&api_key=emby-token-xyz&DeviceId=quest3-spatial-cinema",
            spec.streamUrl
        )
        assertEquals(
            listOf(
                "${server.baseUrl}/emby/Videos/mov-9/original?MediaSourceId=src-9&PlaySessionId=sess-9&DeviceId=quest3-spatial-cinema&api_key=emby-token-xyz",
                "${server.baseUrl}/emby/Videos/mov-9/stream.mkv?Static=true&MediaSourceId=src-9&PlaySessionId=sess-9&DeviceId=quest3-spatial-cinema&api_key=emby-token-xyz",
                "${server.baseUrl}/emby/videos/mov-9/master.m3u8?MediaSourceId=src-9&api_key=emby-token-xyz"
            ),
            spec.fallbackStreamUrls
        )
    }

    @Test
    fun `resolvePlayback mounts text and pgs external subtitles, filters vobsub and encode, and normalizes container and api key`() = runTest {
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "PlaySessionId": "sess-sub-10",
                      "MediaSources": [
                        {
                          "Id": "src-10",
                          "Protocol": "File",
                          "Container": "mov,mp4,m4a,3gp,3g2,mj2",
                          "Path": "/mnt/movies/Sample.2025.mp4",
                          "SupportsDirectPlay": false,
                          "SupportsDirectStream": false,
                          "TranscodingUrl": "/emby/videos/mov-10/master.m3u8",
                          "MediaStreams": [
                            {
                              "Type": "Subtitle",
                              "Index": 2,
                              "Codec": "srt",
                              "Language": "chi",
                              "DisplayTitle": "简体中文 SRT",
                              "IsExternal": true,
                              "IsDefault": true,
                              "DeliveryUrl": "/Videos/mov-10/src-10/Subtitles/2/0/Stream.srt"
                            },
                            {
                              "Type": "Subtitle",
                              "Index": 3,
                              "Codec": "ass",
                              "Language": "chi",
                              "DisplayTitle": "双语 ASS",
                              "IsExternal": true
                            },
                            {
                              "Type": "Subtitle",
                              "Index": 4,
                              "Codec": "webvtt",
                              "Language": "eng",
                              "IsExternal": true,
                              "DeliveryUrl": "/emby/Videos/mov-10/src-10/Subtitles/4/Stream.vtt"
                            },
                            {
                              "Type": "Subtitle",
                              "Index": 5,
                              "Codec": "ttml",
                              "Language": "jpn",
                              "IsExternal": true
                            },
                            {
                              "Type": "Subtitle",
                              "Index": 6,
                              "Codec": "pgssub",
                              "Language": "chi",
                              "IsExternal": true,
                              "DeliveryUrl": "/Videos/mov-10/src-10/Subtitles/6/Stream.sup"
                            },
                            {
                              "Type": "Subtitle",
                              "Index": 7,
                              "Codec": "dvdsub",
                              "Language": "eng",
                              "IsExternal": true
                            },
                            {
                              "Type": "Subtitle",
                              "Index": 8,
                              "Codec": "sup",
                              "Language": "eng",
                              "IsExternal": true
                            },
                            {
                              "Type": "Subtitle",
                              "Index": 9,
                              "Codec": "sub",
                              "Language": "eng",
                              "IsExternal": true
                            },
                            {
                              "Type": "Subtitle",
                              "Index": 10,
                              "Codec": "idx",
                              "Language": "eng",
                              "IsExternal": true
                            },
                            {
                              "Type": "Subtitle",
                              "Index": 11,
                              "Codec": "srt",
                              "Language": "fra",
                              "IsExternal": true,
                              "DeliveryMethod": "Encode"
                            }
                          ]
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )

        val server = baseServerConfig()
        val repo = EmbyRepository(server, okHttpClient, logger)
        val item = MediaItem(id = "mov-10", title = "Sample", type = MediaType.MOVIE)

        val spec = repo.resolvePlayback(item).getOrThrow()

        assertEquals("mp4", spec.containerHint)
        assertEquals(
            "${server.baseUrl}/emby/Videos/mov-10/original?MediaSourceId=src-10&PlaySessionId=sess-sub-10&DeviceId=quest3-spatial-cinema&api_key=emby-token-xyz",
            spec.streamUrl
        )
        assertEquals(
            "${server.baseUrl}/emby/videos/mov-10/master.m3u8?api_key=emby-token-xyz",
            spec.fallbackStreamUrls.last()
        )
        assertFalse(spec.fallbackStreamUrls.any { it.contains("/emby/emby/", ignoreCase = true) })

        // Text subtitles (srt, ass, webvtt, ttml) + standalone Blu-ray PGS (.sup/pgssub) are mounted;
        // external dvdsub/sub/idx (which require split .idx+.sub) and DeliveryMethod=Encode are skipped.
        assertEquals(6, spec.externalSubtitles.size)
        assertEquals(listOf("2", "3", "4", "5", "6", "8"), spec.externalSubtitles.map { it.id })
        assertEquals(
            "${server.baseUrl}/emby/Videos/mov-10/src-10/Subtitles/2/0/Stream.srt?api_key=emby-token-xyz",
            spec.externalSubtitles[0].url
        )
        assertEquals(
            "${server.baseUrl}/emby/Videos/mov-10/src-10/Subtitles/3/Stream.ass?api_key=emby-token-xyz",
            spec.externalSubtitles[1].url
        )
        assertEquals("text/x-ssa", spec.externalSubtitles[1].mimeType)
        assertEquals(
            "${server.baseUrl}/emby/Videos/mov-10/src-10/Subtitles/4/Stream.vtt?api_key=emby-token-xyz",
            spec.externalSubtitles[2].url
        )
        assertEquals("text/vtt", spec.externalSubtitles[2].mimeType)
        assertEquals(
            "${server.baseUrl}/emby/Videos/mov-10/src-10/Subtitles/5/Stream.ttml?api_key=emby-token-xyz",
            spec.externalSubtitles[3].url
        )
        assertEquals("application/ttml+xml", spec.externalSubtitles[3].mimeType)
        assertEquals(
            "${server.baseUrl}/emby/Videos/mov-10/src-10/Subtitles/6/Stream.sup?api_key=emby-token-xyz",
            spec.externalSubtitles[4].url
        )
        assertEquals("application/pgs", spec.externalSubtitles[4].mimeType)
        assertEquals(
            "${server.baseUrl}/emby/Videos/mov-10/src-10/Subtitles/8/Stream.sup?api_key=emby-token-xyz",
            spec.externalSubtitles[5].url
        )
        assertEquals("application/pgs", spec.externalSubtitles[5].mimeType)
        assertTrue(spec.externalSubtitles.none { it.url.orEmpty().contains("/emby/emby/", ignoreCase = true) })

        val playbackReq = mockServer.takeRequest()
        val playbackReqBody = playbackReq.body.readUtf8()
        assertTrue(playbackReqBody.contains("\"Format\":\"pgssub\",\"Method\":\"External\""))
        assertTrue(playbackReqBody.contains("\"Format\":\"sup\",\"Method\":\"External\""))
        assertTrue(playbackReqBody.contains("\"Format\":\"pgs\",\"Method\":\"External\""))
    }

    @Test
    fun `resolvePlayback avoids duplicating emby prefix when baseUrl already ends with emby`() = runTest {
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "PlaySessionId": "sess-emby-prefix",
                      "MediaSources": [
                        {
                          "Id": "src-prefix",
                          "Protocol": "File",
                          "Container": "mp4",
                          "Path": "/mnt/movies/Prefix.mp4"
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )

        val rootUrl = mockServer.url("/").toString().trimEnd('/')
        val serverWithEmby = baseServerConfig().copy(baseUrl = "$rootUrl/emby")
        val repo = EmbyRepository(serverWithEmby, okHttpClient, logger)
        val item = MediaItem(id = "mov-11", title = "Prefix", type = MediaType.MOVIE)

        val spec = repo.resolvePlayback(item).getOrThrow()
        assertEquals(
            "$rootUrl/emby/Videos/mov-11/original?MediaSourceId=src-prefix&PlaySessionId=sess-emby-prefix&DeviceId=quest3-spatial-cinema&api_key=emby-token-xyz",
            spec.streamUrl
        )
        assertEquals(
            listOf(
                "$rootUrl/emby/Videos/mov-11/stream.mp4?Static=true&MediaSourceId=src-prefix&PlaySessionId=sess-emby-prefix&DeviceId=quest3-spatial-cinema&api_key=emby-token-xyz"
            ),
            spec.fallbackStreamUrls
        )
    }

    @Test
    fun `getLatestItems parses raw JSON array response from Items Latest endpoint`() = runTest {
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    [
                      {
                        "Id": "latest-mov-1",
                        "Name": "Interstellar",
                        "OriginalTitle": "Interstellar",
                        "Type": "Movie",
                        "IsFolder": false,
                        "ProductionYear": 2014,
                        "CommunityRating": 8.8,
                        "Genres": ["Sci-Fi"],
                        "RunTimeTicks": 101400000000,
                        "ImageTags": { "Primary": "latest-p1" }
                      },
                      {
                        "Id": "latest-ser-2",
                        "Name": "Andor",
                        "Type": "Series",
                        "IsFolder": true,
                        "ProductionYear": 2022,
                        "ImageTags": { "Primary": "latest-p2" }
                      }
                    ]
                    """.trimIndent()
                )
        )

        val repo = EmbyRepository(baseServerConfig(), okHttpClient, logger)
        val items = repo.getLatestItems(libraryId = "lib-1", limit = 12).getOrThrow()

        assertEquals(2, items.size)
        assertEquals("latest-mov-1", items[0].id)
        assertEquals(MediaType.MOVIE, items[0].type)
        assertFalse(items[0].isFolder)
        assertTrue(items[0].primaryImageUrl.orEmpty().contains("maxWidth=480"))

        assertEquals("latest-ser-2", items[1].id)
        assertEquals(MediaType.SERIES, items[1].type)
        assertFalse(items[1].isFolder)

        val req = mockServer.takeRequest()
        val url = req.requestUrl!!
        assertEquals("/emby/Users/user-001/Items/Latest", url.encodedPath)
        assertEquals("lib-1", url.queryParameter("ParentId"))
        assertEquals("12", url.queryParameter("Limit"))
        assertEquals("true", url.queryParameter("EnableImages"))
        assertEquals("true", url.queryParameter("GroupItems"))
        val fields = url.queryParameter("Fields").orEmpty()
        assertTrue(fields.contains("DateCreated"))
        assertTrue(fields.contains("Overview"))
        assertFalse(fields.contains("MediaSources"))
    }

    @Test
    fun `getLatestItems falls back to sorted getItems on HTTP 404 and 405`() = runTest {
        // 404 on /emby/Users/.../Items/Latest AND on root fallback /Users/.../Items/Latest -> falls back to getItems
        mockServer.enqueue(MockResponse().setResponseCode(404))
        mockServer.enqueue(MockResponse().setResponseCode(404))
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "Items": [
                        {
                          "Id": "fallback-404",
                          "Name": "Fallback Movie 404",
                          "Type": "Movie",
                          "ProductionYear": 2025
                        }
                      ],
                      "TotalRecordCount": 1
                    }
                    """.trimIndent()
                )
        )
        // 405 on /emby/.../Latest -> immediately falls back to getItems
        mockServer.enqueue(MockResponse().setResponseCode(405))
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "Items": [
                        {
                          "Id": "fallback-405",
                          "Name": "Fallback Movie 405",
                          "Type": "Movie",
                          "ProductionYear": 2025
                        }
                      ],
                      "TotalRecordCount": 1
                    }
                    """.trimIndent()
                )
        )
        mockServer.enqueue(MockResponse().setResponseCode(500))

        val repo = EmbyRepository(baseServerConfig(), okHttpClient, logger)

        val items404 = repo.getLatestItems(libraryId = "lib-1", limit = 8).getOrThrow()
        assertEquals(1, items404.size)
        assertEquals("fallback-404", items404[0].id)

        val latestReq404 = mockServer.takeRequest()
        assertEquals("/emby/Users/user-001/Items/Latest", latestReq404.requestUrl!!.encodedPath)
        val latestAltReq404 = mockServer.takeRequest()
        assertEquals("/Users/user-001/Items/Latest", latestAltReq404.requestUrl!!.encodedPath)
        val fallbackReq404 = mockServer.takeRequest()
        val fallbackUrl404 = fallbackReq404.requestUrl!!
        assertEquals("/emby/Users/user-001/Items", fallbackUrl404.encodedPath)
        assertEquals("lib-1", fallbackUrl404.queryParameter("ParentId"))
        assertEquals("0", fallbackUrl404.queryParameter("StartIndex"))
        assertEquals("8", fallbackUrl404.queryParameter("Limit"))
        assertEquals("DateCreated,SortName", fallbackUrl404.queryParameter("SortBy"))
        assertEquals("Descending", fallbackUrl404.queryParameter("SortOrder"))

        val items405 = repo.getLatestItems(libraryId = "lib-2", limit = 6).getOrThrow()
        assertEquals(1, items405.size)
        assertEquals("fallback-405", items405[0].id)
        assertEquals("/emby/Users/user-001/Items/Latest", mockServer.takeRequest().requestUrl!!.encodedPath)
        assertEquals("/emby/Users/user-001/Items", mockServer.takeRequest().requestUrl!!.encodedPath)

        // Non-404/405 error should surface failure without fallback
        val err500 = repo.getLatestItems(libraryId = "lib-3", limit = 6)
        assertTrue(err500.isFailure)
        assertEquals("/emby/Users/user-001/Items/Latest", mockServer.takeRequest().requestUrl!!.encodedPath)
    }

    @Test
    fun `getItemsByView supports ALL SERIES EPISODES and FOLDERS modes with folder mapping and zero leak logs`() = runTest {
        // 1) ALL
        mockServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"Items":[{"Id":"all-1","Name":"Movie A","Type":"Movie"}],"TotalRecordCount":1}"""
            )
        )
        // 2) SERIES
        mockServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"Items":[{"Id":"ser-1","Name":"Show A","Type":"Series","IsFolder":true}],"TotalRecordCount":1}"""
            )
        )
        // 3) EPISODES
        mockServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "Items": [
                    {
                      "Id": "ep-1",
                      "Name": "Episode One",
                      "Type": "Episode",
                      "SeriesId": "ser-1",
                      "SeriesName": "Show A",
                      "ParentIndexNumber": 2,
                      "IndexNumber": 5,
                      "Path": "/tv/ShowA/S02E05.mkv"
                    }
                  ],
                  "TotalRecordCount": 1
                }
                """.trimIndent()
            )
        )
        // 4) FOLDERS (direct folder browse, Recursive=false)
        mockServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "Items": [
                    { "Id": "f-1", "Name": "4K Remux", "Type": "Folder", "IsFolder": true },
                    { "Id": "f-2", "Name": "Collection", "Type": "CollectionFolder", "IsFolder": true },
                    { "Id": "f-3", "Name": "Trilogy", "Type": "BoxSet", "IsFolder": true },
                    { "Id": "f-4", "Name": "View Root", "Type": "UserView", "IsFolder": true },
                    { "Id": "f-5", "Name": "Custom Dir", "Type": "ChannelFolderItem", "IsFolder": true },
                    { "Id": "ser-2", "Name": "Show In Folder", "Type": "Series", "IsFolder": true },
                    { "Id": "mov-2", "Name": "Direct Movie", "Type": "Movie", "IsFolder": false },
                    { "Id": "ep-2", "Name": "Direct Ep", "Type": "Episode", "IsFolder": false },
                    { "Id": "vid-2", "Name": "Home Clip", "Type": "Video", "IsFolder": false }
                  ],
                  "TotalRecordCount": 9
                }
                """.trimIndent()
            )
        )
        // 5) FOLDERS with SearchTerm (switches Recursive=true)
        mockServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"Items":[{"Id":"f-hit","Name":"PrivateFolder","Type":"Folder","IsFolder":true}],"TotalRecordCount":1}"""
            )
        )

        val repo = EmbyRepository(baseServerConfig(), okHttpClient, logger)

        // ALL
        val allPage = repo.getItemsByView(
            libraryId = "lib-1",
            viewMode = LibraryViewMode.ALL,
            sortBy = MediaSortBy.DATE_CREATED
        ).getOrThrow()
        assertEquals(1, allPage.items.size)
        val allUrl = mockServer.takeRequest().requestUrl!!
        assertEquals("lib-1", allUrl.queryParameter("ParentId"))
        assertEquals("true", allUrl.queryParameter("Recursive"))
        assertEquals("Movie,Series,Video", allUrl.queryParameter("IncludeItemTypes"))

        // SERIES
        val seriesPage = repo.getItemsByView(
            libraryId = "lib-1",
            viewMode = LibraryViewMode.SERIES,
            sortBy = MediaSortBy.NAME
        ).getOrThrow()
        assertEquals(1, seriesPage.items.size)
        assertEquals(MediaType.SERIES, seriesPage.items[0].type)
        assertFalse(seriesPage.items[0].isFolder)
        val seriesUrl = mockServer.takeRequest().requestUrl!!
        assertEquals("true", seriesUrl.queryParameter("Recursive"))
        assertEquals("Series", seriesUrl.queryParameter("IncludeItemTypes"))
        assertEquals("SortName", seriesUrl.queryParameter("SortBy"))

        // EPISODES
        val epPage = repo.getItemsByView(
            libraryId = "lib-1",
            viewMode = LibraryViewMode.EPISODES,
            sortBy = MediaSortBy.DATE_CREATED
        ).getOrThrow()
        assertEquals(1, epPage.items.size)
        val ep = epPage.items[0]
        assertEquals(MediaType.EPISODE, ep.type)
        assertEquals("ser-1", ep.seriesId)
        assertEquals("Show A", ep.seriesName)
        assertEquals(2, ep.seasonNumber)
        assertEquals(5, ep.episodeNumber)
        val epUrl = mockServer.takeRequest().requestUrl!!
        assertEquals("true", epUrl.queryParameter("Recursive"))
        assertEquals("Episode", epUrl.queryParameter("IncludeItemTypes"))
        val epFields = epUrl.queryParameter("Fields").orEmpty()
        assertTrue(epFields.contains("ParentIndexNumber"))
        assertTrue(epFields.contains("IndexNumber"))
        assertTrue(epFields.contains("SeriesName"))
        assertTrue(epFields.contains("SeriesId"))
        assertTrue(epFields.contains("Overview"))
        assertTrue(epFields.contains("Path"))
        assertFalse(epFields.contains("MediaSources"))
        assertTrue(epFields.contains("DateCreated"))

        // FOLDERS without search, with subfolderId
        val folderPage = repo.getItemsByView(
            libraryId = "lib-1",
            viewMode = LibraryViewMode.FOLDERS,
            folderId = "sub-folder-9",
            sortBy = MediaSortBy.NAME
        ).getOrThrow()
        assertEquals(9, folderPage.totalCount)
        assertEquals(9, folderPage.items.size)
        val byId = folderPage.items.associateBy { it.id }
        listOf("f-1", "f-2", "f-3", "f-4", "f-5").forEach { folderKey ->
            val entry = byId.getValue(folderKey)
            assertEquals("Expected $folderKey to map to FOLDER", MediaType.FOLDER, entry.type)
            assertTrue("Expected $folderKey isFolder=true", entry.isFolder)
        }
        assertEquals(MediaType.SERIES, byId.getValue("ser-2").type)
        assertFalse(byId.getValue("ser-2").isFolder)
        assertEquals(MediaType.MOVIE, byId.getValue("mov-2").type)
        assertFalse(byId.getValue("mov-2").isFolder)
        assertEquals(MediaType.EPISODE, byId.getValue("ep-2").type)
        assertFalse(byId.getValue("ep-2").isFolder)
        assertEquals(MediaType.VIDEO, byId.getValue("vid-2").type)
        assertFalse(byId.getValue("vid-2").isFolder)

        val folderUrl = mockServer.takeRequest().requestUrl!!
        assertEquals("sub-folder-9", folderUrl.queryParameter("ParentId"))
        assertEquals("false", folderUrl.queryParameter("Recursive"))
        assertNull(folderUrl.queryParameter("IncludeItemTypes"))
        assertEquals("IsFolder,SortName", folderUrl.queryParameter("SortBy"))
        assertEquals("Ascending", folderUrl.queryParameter("SortOrder"))

        // FOLDERS with SearchTerm -> Recursive=true, ParentId=lib-1, zero-leak logs
        val searchFolderPage = repo.getItemsByView(
            libraryId = "lib-1",
            viewMode = LibraryViewMode.FOLDERS,
            folderId = null,
            searchQuery = "secret-search-keyword",
            sortBy = MediaSortBy.DATE_CREATED
        ).getOrThrow()
        assertEquals(1, searchFolderPage.items.size)
        assertEquals(MediaType.FOLDER, searchFolderPage.items[0].type)
        val searchFolderUrl = mockServer.takeRequest().requestUrl!!
        assertEquals("lib-1", searchFolderUrl.queryParameter("ParentId"))
        assertEquals("true", searchFolderUrl.queryParameter("Recursive"))
        assertNull(searchFolderUrl.queryParameter("IncludeItemTypes"))
        assertEquals("IsFolder,DateCreated,SortName", searchFolderUrl.queryParameter("SortBy"))
        assertEquals("secret-search-keyword", searchFolderUrl.queryParameter("SearchTerm"))

        val redactedReport = logger.exportRedactedReport()
        assertFalse(redactedReport.contains("secret-search-keyword"))
        assertFalse(redactedReport.contains("emby-token-xyz"))
    }

    @Test
    fun `getShuffleItems queries random playable videos and filters non playable items`() = runTest {
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "Items": [
                        {
                          "Id": "shuf-mov-1",
                          "Name": "Dune",
                          "Type": "Movie",
                          "ProductionYear": 2021,
                          "CommunityRating": 8.4
                        },
                        {
                          "Id": "shuf-ep-2",
                          "Name": "Chapter 1",
                          "Type": "Episode",
                          "SeriesId": "ser-10",
                          "SeriesName": "Mandalorian",
                          "ParentIndexNumber": 1,
                          "IndexNumber": 1
                        },
                        {
                          "Id": "shuf-vid-3",
                          "Name": "Concert 4K",
                          "Type": "Video"
                        },
                        {
                          "Id": "shuf-folder-ignored",
                          "Name": "Unexpected Folder",
                          "Type": "Folder",
                          "IsFolder": true
                        },
                        {
                          "Id": "shuf-series-ignored",
                          "Name": "Unexpected Series",
                          "Type": "Series",
                          "IsFolder": true
                        }
                      ],
                      "TotalRecordCount": 5
                    }
                    """.trimIndent()
                )
        )

        val repo = EmbyRepository(baseServerConfig(), okHttpClient, logger)
        val items = repo.getShuffleItems(libraryId = "lib-mix", limit = 25).getOrThrow()

        assertEquals(listOf("shuf-mov-1", "shuf-ep-2", "shuf-vid-3"), items.map { it.id })
        assertEquals(MediaType.MOVIE, items[0].type)
        assertEquals(MediaType.EPISODE, items[1].type)
        assertEquals("Mandalorian", items[1].seriesName)
        assertEquals("ser-10", items[1].seriesId)
        assertEquals(1, items[1].seasonNumber)
        assertEquals(1, items[1].episodeNumber)
        assertEquals(MediaType.VIDEO, items[2].type)

        val req = mockServer.takeRequest()
        val url = req.requestUrl!!
        assertEquals("/emby/Users/user-001/Items", url.encodedPath)
        assertEquals("lib-mix", url.queryParameter("ParentId"))
        assertEquals("true", url.queryParameter("Recursive"))
        assertEquals("Movie,Episode,Video", url.queryParameter("IncludeItemTypes"))
        assertEquals("Random", url.queryParameter("SortBy"))
        assertEquals("25", url.queryParameter("Limit"))
        val fields = url.queryParameter("Fields").orEmpty()
        listOf(
            "Overview",
            "Genres",
            "Path",
            "OriginalTitle",
            "ProductionYear",
            "CommunityRating",
            "SeriesName",
            "SeriesId",
            "ParentIndexNumber",
            "IndexNumber"
        ).forEach { field ->
            assertTrue("Missing expected field $field in $fields", fields.contains(field))
        }
        assertFalse("List shuffle query should omit heavy MediaSources field", fields.contains("MediaSources"))
    }

    @Test
    fun `random sort maps to Emby SortBy=Random and episode shuffle queries Episode type`() = runTest {
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{ "Items": [], "TotalRecordCount": 0 }""")
        )
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "Items": [
                        {
                          "Id": "ep-rand-1",
                          "Name": "Random Episode",
                          "Type": "Episode",
                          "SeriesId": "ser-1",
                          "SeriesName": "Andor",
                          "ParentIndexNumber": 1,
                          "IndexNumber": 6
                        }
                      ],
                      "TotalRecordCount": 1
                    }
                    """.trimIndent()
                )
        )

        val repo = EmbyRepository(baseServerConfig(), okHttpClient, logger)
        repo.getItems(libraryId = "lib-vr", sortBy = MediaSortBy.RANDOM).getOrThrow()
        val randomEpisodes = repo.getGlobalPlayableShuffleItems(
            mediaTypes = setOf(MediaType.EPISODE),
            limit = 30
        ).getOrThrow()

        assertEquals(1, randomEpisodes.size)
        assertEquals("ep-rand-1", randomEpisodes.first().id)
        assertEquals(MediaType.EPISODE, randomEpisodes.first().type)

        val sortReq = mockServer.takeRequest()
        assertEquals("Random", sortReq.requestUrl!!.queryParameter("SortBy"))
        assertFalse(sortReq.requestUrl!!.queryParameter("Fields").orEmpty().contains("MediaSources"))

        val epShuffleReq = mockServer.takeRequest()
        assertEquals("Episode", epShuffleReq.requestUrl!!.queryParameter("IncludeItemTypes"))
        assertEquals("Random", epShuffleReq.requestUrl!!.queryParameter("SortBy"))
        assertEquals("true", epShuffleReq.requestUrl!!.queryParameter("Recursive"))
        assertEquals("30", epShuffleReq.requestUrl!!.queryParameter("Limit"))
    }

    @Test
    fun `getItemDetail parses full media info streams and additional parts collections similar endpoints`() = runTest {
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "Id": "vr-501",
                      "Name": "Sample VR 8K",
                      "Type": "Movie",
                      "DateCreated": "2026-12-08T20:56:00.0000000Z",
                      "PartCount": 3,
                      "Path": "http://user:secretpass@192.168.1.10:19798/VR/Sample-8k-vr-CD1.mp4",
                      "RunTimeTicks": 30000000000,
                      "MediaSources": [
                        {
                          "Id": "ms-501",
                          "Container": "mp4",
                          "Size": 7194070220,
                          "Bitrate": 24000000,
                          "Path": "http://user:secretpass@192.168.1.10:19798/VR/Sample-8k-vr-CD1.mp4",
                          "MediaStreams": [
                            {
                              "Type": "Video",
                              "Index": 0,
                              "DisplayTitle": "8K HEVC",
                              "Codec": "hevc",
                              "CodecTag": "hev1",
                              "Profile": "Main",
                              "Level": 183,
                              "Width": 8192,
                              "Height": 4096,
                              "AspectRatio": "2:1",
                              "AverageFrameRate": 60.0
                            },
                            {
                              "Type": "Audio",
                              "Index": 1,
                              "DisplayTitle": "AAC stereo",
                              "Language": "und",
                              "Codec": "aac",
                              "CodecTag": "mp4a",
                              "Profile": "LC",
                              "ChannelLayout": "stereo",
                              "Channels": 2,
                              "SampleRate": 48000
                            }
                          ]
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "Items": [
                        {
                          "Id": "vr-502",
                          "Name": "Sample-8k-vr-CD2",
                          "Type": "Movie",
                          "Path": "/VR/Sample-8k-vr-CD2.mp4",
                          "RunTimeTicks": 28000000000
                        },
                        {
                          "Id": "vr-503",
                          "Name": "Sample-8k-vr-CD3",
                          "Type": "Movie",
                          "Path": "/VR/Sample-8k-vr-CD3.mp4",
                          "RunTimeTicks": 26000000000
                        }
                      ],
                      "TotalRecordCount": 2
                    }
                    """.trimIndent()
                )
        )
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "Items": [
                        {
                          "Id": "box-1",
                          "Name": "VR Favorites",
                          "Type": "BoxSet",
                          "IsFolder": true
                        }
                      ],
                      "TotalRecordCount": 1
                    }
                    """.trimIndent()
                )
        )
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "Items": [
                        {
                          "Id": "sim-1",
                          "Name": "Similar VR Title",
                          "Type": "Movie",
                          "ProductionYear": 2025
                        }
                      ],
                      "TotalRecordCount": 1
                    }
                    """.trimIndent()
                )
        )

        val repo = EmbyRepository(baseServerConfig(), okHttpClient, logger)
        val detail = repo.getItemDetail("vr-501").getOrThrow()
        assertEquals(3, detail.partCount)
        assertEquals("2026-12-08T20:56:00.0000000Z", detail.dateCreated)
        assertEquals(1, detail.mediaSources.size)
        val src = detail.mediaSources.first()
        assertEquals("mp4", src.container)
        assertEquals(7194070220L, src.sizeBytes)
        val video = src.streams.first { it.type == "Video" }
        assertEquals("hev1", video.codecTag)
        assertEquals("183", video.level)
        assertEquals(8192, video.width)
        assertEquals(4096, video.height)
        assertEquals("2:1", video.aspectRatio)
        val audio = src.streams.first { it.type == "Audio" }
        assertEquals("stereo", audio.channelLayout)
        assertEquals(2, audio.channels)

        val sanitized = MediaPartHelper.sanitizePathForDisplay(src.path)
        assertEquals("http://192.168.1.10:19798/VR/Sample-8k-vr-CD1.mp4", sanitized)
        assertFalse(sanitized.orEmpty().contains("secretpass"))

        val additional = repo.getAdditionalParts("vr-501").getOrThrow()
        val parts = MediaPartHelper.buildEqualParts(detail, additional)
        assertEquals(3, parts.size)
        assertEquals(listOf("CD1", "CD2", "CD3"), parts.map { it.badgeLabel })
        assertEquals(listOf("vr-501", "vr-502", "vr-503"), parts.map { it.item.id })

        val collections = repo.getItemCollections("vr-501").getOrThrow()
        assertEquals(1, collections.size)
        assertTrue(collections.first().isCollection)

        val similar = repo.getSimilarItems("vr-501", limit = 12).getOrThrow()
        assertEquals(1, similar.size)
        assertEquals("sim-1", similar.first().id)

        mockServer.takeRequest() // item detail
        val partsReq = mockServer.takeRequest()
        assertEquals("/emby/Videos/vr-501/AdditionalParts", partsReq.requestUrl!!.encodedPath)
        assertEquals("user-001", partsReq.requestUrl!!.queryParameter("UserId"))
        assertTrue(partsReq.requestUrl!!.queryParameter("Fields").orEmpty().contains("MediaSources"))

        val colReq = mockServer.takeRequest()
        assertEquals("/emby/Users/user-001/Items", colReq.requestUrl!!.encodedPath)
        assertEquals("vr-501", colReq.requestUrl!!.queryParameter("ListItemIds"))
        assertEquals("BoxSet", colReq.requestUrl!!.queryParameter("IncludeItemTypes"))
        assertEquals("24", colReq.requestUrl!!.queryParameter("Limit"))

        val simReq = mockServer.takeRequest()
        assertEquals("/emby/Items/vr-501/Similar", simReq.requestUrl!!.encodedPath)
        assertEquals("user-001", simReq.requestUrl!!.queryParameter("UserId"))
        assertEquals("12", simReq.requestUrl!!.queryParameter("Limit"))
        assertFalse(simReq.requestUrl!!.queryParameter("Fields").orEmpty().contains("MediaSources"))
    }

    @Test
    fun `getCollectionItems uses lightweight fields and toDomainMediaItem guards invalid partCount and frameRate`() = runTest {
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "Items": [
                        {
                          "Id": "col-item-1",
                          "Name": "Collection Movie",
                          "Type": "Movie",
                          "PartCount": 0,
                          "MediaSources": [
                            {
                              "Id": "ms-c1",
                              "MediaStreams": [
                                {
                                  "Type": "Video",
                                  "Index": 0,
                                  "AverageFrameRate": 0.0,
                                  "RealFrameRate": 23.976
                                }
                              ]
                            }
                          ]
                        }
                      ],
                      "TotalRecordCount": 1
                    }
                    """.trimIndent()
                )
        )

        val repo = EmbyRepository(baseServerConfig(), okHttpClient, logger)
        val items = repo.getCollectionItems("box-1", limit = 50).getOrThrow()
        assertEquals(1, items.size)
        assertEquals(1, items[0].partCount)
        val videoStream = items[0].mediaSources.first().streams.first()
        assertEquals(23.976f, videoStream.frameRate!!, 0.001f)

        val req = mockServer.takeRequest()
        assertEquals("/emby/Users/user-001/Items", req.requestUrl!!.encodedPath)
        assertEquals("box-1", req.requestUrl!!.queryParameter("ParentId"))
        assertEquals("false", req.requestUrl!!.queryParameter("Recursive"))
        assertFalse(req.requestUrl!!.queryParameter("Fields").orEmpty().contains("MediaSources"))
    }

    @Test
    fun `MediaPartHelper sanitizes credentials sensitive query params plus signs and extracts badges safely`() {
        // Password containing '@' and sensitive query parameters
        assertEquals(
            "http://192.168.1.10:19798/VR/Sample HDR10+.mp4?api_key=***&token=***&sign=***&quality=85",
            MediaPartHelper.sanitizePathForDisplay(
                "http://user:p@ss@word@192.168.1.10:19798/VR/Sample%20HDR10+.mp4?api_key=secret-key&token=tok-123&sign=abc%26def&quality=85"
            )
        )
        // SMB / RTSP / DAVS credential stripping and literal '+' preservation
        assertEquals(
            "smb://192.168.1.20/share/Dune.2160p.HDR10+.mkv",
            MediaPartHelper.sanitizePathForDisplay("smb://admin:p@ss@192.168.1.20/share/Dune.2160p.HDR10+.mkv")
        )
        assertEquals(
            "rtsp://10.0.0.5:554/live?password=***&pwd=***&access_token=***",
            MediaPartHelper.sanitizePathForDisplay("rtsp://u:p@1@10.0.0.5:554/live?password=123&pwd=456&access_token=789")
        )
        // Local paths with '+' and non-percent '%' remain intact
        assertEquals(
            "/mnt/movies/Dune.2024.2160p.HDR10+.100% Real.mkv",
            MediaPartHelper.sanitizePathForDisplay("/mnt/movies/Dune.2024.2160p.HDR10+.100% Real.mkv")
        )
        // Query param containing '@' must not be mistaken for authority credentials
        assertEquals(
            "https://cdn.example.com/movie.mp4?email=user@host.com&secret=***",
            MediaPartHelper.sanitizePathForDisplay("https://cdn.example.com/movie.mp4?email=user@host.com&secret=top")
        )

        // Parent directory tag must not pollute filename; CD00 ignored; Chinese brackets supported
        assertEquals("CD1", MediaPartHelper.extractPartBadge("/Movies/CD2/MainFeature.mkv", fallbackNumber = 1))
        assertEquals("CD2", MediaPartHelper.extractPartBadge("/Movies/Movie-CD00.mkv", fallbackNumber = 2))
        assertEquals("CD2", MediaPartHelper.extractPartBadge("/Movies/流浪地球（CD2）.mp4", fallbackNumber = 1))
        assertEquals("Disc 3", MediaPartHelper.extractPartBadge("合集【Disc 3】", fallbackNumber = 1))

        val p1 = MediaItem(
            id = "p1",
            title = "主片（Part 1）",
            type = MediaType.MOVIE,
            filePath = "/Movies/CD9/MainFeature.mkv"
        )
        val p2 = MediaItem(
            id = "p2",
            title = "主片【Part 2】",
            type = MediaType.MOVIE,
            filePath = "/Movies/CD9/ExtraFeature.mkv"
        )
        val p3 = MediaItem(
            id = "p3",
            title = "无标签标题",
            type = MediaType.MOVIE,
            filePath = "/Movies/CD9/Feature-CD00.mkv"
        )
        val equalParts = MediaPartHelper.buildEqualParts(p1, listOf(p2, p3))
        assertEquals(listOf("Part 1", "Part 2", "CD3"), equalParts.map { it.badgeLabel })
    }

    @Test
    fun `display color and subtitle config clamped guards NaN and Infinity to defaults`() {
        val color = VideoColorConfig(
            hdrPeakNits = Float.NaN,
            exposure = Float.POSITIVE_INFINITY,
            contrast = Float.NEGATIVE_INFINITY,
            saturation = Float.NaN,
            gamma = Float.POSITIVE_INFINITY
        ).clamped()
        assertEquals(VideoColorConfig.DEFAULT_HDR_PEAK_NITS, color.hdrPeakNits, 0.0001f)
        assertEquals(VideoColorConfig.DEFAULT_EXPOSURE, color.exposure, 0.0001f)
        assertEquals(VideoColorConfig.DEFAULT_CONTRAST, color.contrast, 0.0001f)
        assertEquals(VideoColorConfig.DEFAULT_SATURATION, color.saturation, 0.0001f)
        assertEquals(VideoColorConfig.DEFAULT_GAMMA, color.gamma, 0.0001f)

        val subtitle = SubtitleTuningConfig(
            scaleFactor = Float.NaN,
            fontSizeSp = Float.POSITIVE_INFINITY,
            distanceMeters = Float.NEGATIVE_INFINITY,
            verticalOffsetDeg = Float.NaN,
            bgAlpha = Float.POSITIVE_INFINITY
        ).clamped()
        assertEquals(SubtitleTuningConfig.DEFAULT_SCALE_FACTOR, subtitle.scaleFactor, 0.0001f)
        assertEquals(SubtitleTuningConfig.DEFAULT_FONT_SP, subtitle.fontSizeSp, 0.0001f)
        assertEquals(SubtitleTuningConfig.DEFAULT_DISTANCE_METERS, subtitle.distanceMeters, 0.0001f)
        assertEquals(SubtitleTuningConfig.DEFAULT_VERTICAL_OFFSET_DEG, subtitle.verticalOffsetDeg, 0.0001f)
        assertEquals(SubtitleTuningConfig.DEFAULT_BG_ALPHA, subtitle.bgAlpha, 0.0001f)

        val display = CinemaDisplayConfig(
            screenDistanceMeters = Float.NaN,
            screenScale = Float.POSITIVE_INFINITY,
            browserDistanceMeters = Float.NEGATIVE_INFINITY,
            browserScale = Float.NaN
        ).clamped()
        assertEquals(CinemaDisplayConfig.DEFAULT_SCREEN_DISTANCE_METERS, display.screenDistanceMeters, 0.0001f)
        assertEquals(CinemaDisplayConfig.DEFAULT_SCREEN_SCALE, display.screenScale, 0.0001f)
        assertEquals(CinemaDisplayConfig.DEFAULT_BROWSER_DISTANCE_METERS, display.browserDistanceMeters, 0.0001f)
        assertEquals(CinemaDisplayConfig.DEFAULT_BROWSER_SCALE, display.browserScale, 0.0001f)
    }

    @Test
    fun `coerceInputValues tolerates explicit null for non-null default fields in Emby responses`() = runTest {
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "Items": [
                        {
                          "Id": "null-safe-1",
                          "Name": null,
                          "Type": null,
                          "Genres": null,
                          "ImageTags": null,
                          "BackdropImageTags": null,
                          "MediaSources": null
                        }
                      ],
                      "TotalRecordCount": 1
                    }
                    """.trimIndent()
                )
        )

        val repo = EmbyRepository(baseServerConfig(), okHttpClient, logger)
        val page = repo.getItems(libraryId = "lib-1").getOrThrow()
        assertEquals(1, page.items.size)
        assertEquals("null-safe-1", page.items[0].id)
        assertEquals("", page.items[0].title)
        assertTrue(page.items[0].genres.isEmpty())
    }

    @Test
    fun `resolvePlayback honors root API path fallback and URL-encodes query parameters`() = runTest {
        // First request to /emby/Items/.../PlaybackInfo returns 404 (Jellyfin/root-path proxy),
        // triggering fallback to /Items/.../PlaybackInfo and remembering root mode.
        mockServer.enqueue(MockResponse().setResponseCode(404))
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "PlaySessionId": "sess+1&x=2",
                      "MediaSources": [
                        {
                          "Id": "src+1&y=3",
                          "Protocol": "File",
                          "Container": "mkv",
                          "Path": "/mnt/movies/RootProxy.mkv",
                          "MediaStreams": [
                            {
                              "Type": "Subtitle",
                              "Index": 2,
                              "Codec": "srt",
                              "Language": "chi",
                              "IsExternal": true
                            }
                          ]
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )

        val server = baseServerConfig(accessToken = "tok+key&z=9")
        val repo = EmbyRepository(server, okHttpClient, logger)
        val item = MediaItem(id = "mov-root", title = "RootProxy", type = MediaType.MOVIE)

        val spec = repo.resolvePlayback(item).getOrThrow()
        assertFalse("根路径回退后主播放地址不应包含 /emby 前缀: ${spec.streamUrl}", spec.streamUrl.contains("/emby/"))
        assertTrue(spec.streamUrl.startsWith("${server.baseUrl}/Videos/mov-root/original?"))
        assertTrue(spec.streamUrl.contains("MediaSourceId=src%2B1%26y%3D3"))
        assertTrue(spec.streamUrl.contains("PlaySessionId=sess%2B1%26x%3D2"))
        assertTrue(spec.streamUrl.contains("api_key=tok%2Bkey%26z%3D9"))

        assertEquals(1, spec.fallbackStreamUrls.size)
        assertFalse(spec.fallbackStreamUrls[0].contains("/emby/"))
        assertTrue(spec.fallbackStreamUrls[0].startsWith("${server.baseUrl}/Videos/mov-root/stream.mkv?"))

        assertEquals(1, spec.externalSubtitles.size)
        val subUrl = spec.externalSubtitles[0].url.orEmpty()
        assertFalse("根路径回退后字幕地址不应包含 /emby 前缀: $subUrl", subUrl.contains("/emby/"))
        assertTrue(subUrl.contains("api_key=tok%2Bkey%26z%3D9"))
    }

    @Test
    fun `getEpisodes requests IsMissing=false and filters out missing or virtual episodes`() = runTest {
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "Items": [
                        {
                          "Id": "ep-real-1",
                          "Name": "第一集",
                          "Type": "Episode",
                          "SeriesId": "ser-1",
                          "SeasonId": "sea-1",
                          "ParentIndexNumber": 1,
                          "IndexNumber": 1,
                          "LocationType": "FileSystem",
                          "IsMissing": false
                        },
                        {
                          "Id": "ep-missing-2",
                          "Name": "远端不存在的缺失集",
                          "Type": "Episode",
                          "SeriesId": "ser-1",
                          "SeasonId": "sea-1",
                          "ParentIndexNumber": 1,
                          "IndexNumber": 2,
                          "LocationType": "Virtual",
                          "IsMissing": true
                        },
                        {
                          "Id": "ep-virtual-3",
                          "Name": "虚拟占位集",
                          "Type": "Episode",
                          "SeriesId": "ser-1",
                          "SeasonId": "sea-1",
                          "ParentIndexNumber": 1,
                          "IndexNumber": 3,
                          "LocationType": "Virtual",
                          "IsMissing": false
                        }
                      ],
                      "TotalRecordCount": 3
                    }
                    """.trimIndent()
                )
        )

        val repo = EmbyRepository(baseServerConfig(), okHttpClient, logger)
        val episodes = repo.getEpisodes("ser-1", "sea-1").getOrThrow()
        assertEquals(listOf("ep-real-1"), episodes.map { it.id })

        val req = mockServer.takeRequest()
        assertTrue(
            "getEpisodes 必须携带 IsMissing=false 参数，实际=${req.path}",
            req.path.orEmpty().contains("IsMissing=false")
        )
    }
}
