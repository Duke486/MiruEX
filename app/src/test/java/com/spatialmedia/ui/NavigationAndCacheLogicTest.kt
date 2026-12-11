package com.spatialmedia.ui

import com.spatialmedia.data.scraper.MetadataSource
import com.spatialmedia.data.scraper.ParsedMediaFilename
import com.spatialmedia.data.scraper.ScrapeActivityEntry
import com.spatialmedia.data.scraper.ScrapeItemResult
import com.spatialmedia.data.scraper.ScrapedMetadata
import com.spatialmedia.data.webdav.WebDavRepository
import com.spatialmedia.data.webdav.WebDavResource
import com.spatialmedia.domain.EmbyFolderCrumb
import com.spatialmedia.domain.Episode
import com.spatialmedia.domain.LibraryLatestShelf
import com.spatialmedia.domain.LibraryViewMode
import com.spatialmedia.domain.MediaItem
import com.spatialmedia.domain.MediaLibrary
import com.spatialmedia.domain.MediaPartItem
import com.spatialmedia.domain.MediaSortBy
import com.spatialmedia.domain.MediaType
import com.spatialmedia.domain.PlaybackQueueEntry
import com.spatialmedia.domain.Season
import com.spatialmedia.domain.ServerConfig
import com.spatialmedia.domain.SortDirection
import com.spatialmedia.domain.SourceType
import com.spatialmedia.domain.WebDavLibraryCategory
import com.spatialmedia.domain.WebDavScanPolicy
import com.spatialmedia.spatial.SpatialOverlayPolicy
import com.spatialmedia.ui.state.AppDestination
import com.spatialmedia.ui.state.CinemaSessionCacheManager
import com.spatialmedia.ui.state.CinemaUiState
import com.spatialmedia.ui.state.PlaybackQueuePolicy
import com.spatialmedia.ui.state.PlayerHudDrawer
import com.spatialmedia.ui.state.ScrollAnchor
import com.spatialmedia.ui.state.ServerSwitchStatePolicy
import com.spatialmedia.ui.state.WebDavLibraryFilterPolicy
import com.spatialmedia.ui.state.WebDavPinnedShortcutPolicy
import com.spatialmedia.ui.state.WebDavScanDecisionPolicy
import com.spatialmedia.ui.state.WebDavSettingsTargetPolicy
import com.spatialmedia.ui.state.applyLocalPlaybackProgress
import com.spatialmedia.ui.state.buildScrapeActivityEntry
import com.spatialmedia.ui.state.clearDetailOverlayFields
import com.spatialmedia.ui.state.filterAndSortMediaItems
import com.spatialmedia.ui.state.prependScrapeActivity
import com.spatialmedia.ui.state.resolveTargetSeasonId
import com.spatialmedia.ui.state.sanitizeEmbyLibrariesForDiskCache
import com.spatialmedia.ui.state.shouldClearDetailOverlayState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt
import kotlin.random.Random

class NavigationAndCacheLogicTest {

    private fun sampleItem(
        id: String,
        title: String,
        type: MediaType = MediaType.MOVIE,
        runtimeTicks: Long = 72_000_000_000L, // 2 hours
        playbackPositionTicks: Long = 0L,
        played: Boolean = false
    ) = MediaItem(
        id = id,
        title = title,
        type = type,
        runtimeTicks = runtimeTicks,
        playbackPositionTicks = playbackPositionTicks,
        played = played
    )

    private fun sampleEpisode(
        id: String,
        seriesId: String,
        seasonId: String,
        episodeNumber: Int
    ) = Episode(
        id = id,
        seriesId = seriesId,
        seasonId = seasonId,
        title = "第${episodeNumber}集",
        seasonNumber = 1,
        episodeNumber = episodeNumber,
        runtimeTicks = 27_000_000_000L // 45 min
    )

    // -------------------------------------------------------------------------
    // 1. AppDestination.routeKey() 唯一性与互斥语义
    // -------------------------------------------------------------------------

    @Test
    fun `AppDestination routeKey is unique and collision-free across all destinations`() {
        val destinations: List<AppDestination> = listOf(
            AppDestination.Home,
            AppDestination.WebDavFiles,
            AppDestination.Library("home"),
            AppDestination.Library("webdav_files"),
            AppDestination.Library("__all__"),
            AppDestination.Library("movies"),
            AppDestination.Library("tvshows"),
            AppDestination.Library("/Movies"),
            AppDestination.Library("/TV Shows")
        )

        val keys = destinations.map { it.routeKey() }
        assertEquals(
            "Every distinct destination must produce a unique routeKey",
            destinations.size,
            keys.toSet().size
        )

        assertEquals("home", AppDestination.Home.routeKey())
        assertEquals("webdav_files", AppDestination.WebDavFiles.routeKey())
        assertEquals("lib:home", AppDestination.Library("home").routeKey())
        assertEquals("lib:webdav_files", AppDestination.Library("webdav_files").routeKey())
        assertEquals("lib:/Movies", AppDestination.Library("/Movies").routeKey())
    }

    @Test
    fun `AppDestination enforces strict mutual exclusion for navigation highlighting`() {
        val navItems = listOf(
            AppDestination.Home,
            AppDestination.Library("movies"),
            AppDestination.Library("series"),
            AppDestination.WebDavFiles
        )

        for (active in navItems) {
            val highlighted = navItems.filter { it == active }
            assertEquals("Exactly one destination should be active for $active", 1, highlighted.size)
            assertEquals(active, highlighted.single())
        }

        assertEquals(AppDestination.Library("movies"), AppDestination.Library("movies"))
        assertNotEquals(AppDestination.Library("movies"), AppDestination.Library("series"))
        assertNotEquals(AppDestination.Home, AppDestination.WebDavFiles)
        assertNotEquals(AppDestination.Home, AppDestination.Library("home"))
    }

    // -------------------------------------------------------------------------
    // 2. ScrollAnchor 保存/恢复逻辑与零回顶契约
    // -------------------------------------------------------------------------

    @Test
    fun `scrollPositionKey normalizes server prefix idempotently and isolates servers`() {
        val homeDest = AppDestination.Home
        val libDest = AppDestination.Library("movies")

        val keyFromDest = CinemaUiState.scrollPositionKey("srv-emby", homeDest)
        val keyFromRaw = CinemaUiState.scrollPositionKey("srv-emby", "home")
        val keyAlreadyPrefixed = CinemaUiState.scrollPositionKey("srv-emby", "srv-emby:home")

        assertEquals("srv-emby:home", keyFromDest)
        assertEquals(keyFromDest, keyFromRaw)
        assertEquals("Pre-prefixed routeKey must not be double-prefixed", keyFromDest, keyAlreadyPrefixed)

        // Same destination on two different servers must have distinct keys
        val embyMoviesKey = CinemaUiState.scrollPositionKey("srv-emby", libDest)
        val webdavMoviesKey = CinemaUiState.scrollPositionKey("srv-webdav", libDest)
        assertNotEquals(embyMoviesKey, webdavMoviesKey)

        // Null or blank serverId falls back cleanly to trimmed routeKey
        assertEquals("lib:movies", CinemaUiState.scrollPositionKey(null, "  lib:movies  "))
        assertEquals("home", CinemaUiState.scrollPositionKey("   ", homeDest))
    }

    @Test
    fun `ScrollAnchor survives detail navigation, in-place metadata updates, and playback progress sync`() {
        val manager = CinemaSessionCacheManager()
        val cache = manager.forServer("srv-emby")

        val moviesDest = AppDestination.Library("movies")
        val seriesDest = AppDestination.Library("series")

        // Populate library and save scrolled grid position
        val movies = (1..40).map { idx -> sampleItem("m-$idx", "电影 #$idx") }
        cache.putLibraryPage(
            libraryId = "movies",
            sortBy = MediaSortBy.DATE_CREATED,
            searchQuery = "",
            items = movies,
            totalCount = 120,
            loadedAtMs = 1_000L
        )
        val expectedMoviesAnchor = ScrollAnchor(firstVisibleItemIndex = 24, firstVisibleItemScrollOffset = 136)
        val expectedSeriesAnchor = ScrollAnchor(firstVisibleItemIndex = 8, firstVisibleItemScrollOffset = 42)

        cache.saveScrollAnchor(moviesDest.routeKey(), expectedMoviesAnchor)
        cache.saveScrollAnchor(seriesDest.routeKey(), expectedSeriesAnchor)

        // Simulate entering detail view -> caching detail, seasons, episodes
        val detailedMovie = movies[24].copy(overview = "完整简介", tmdbId = 693134)
        cache.putDetail(detailedMovie)
        cache.putSeasons("series-1", listOf(Season("s1", "series-1", "第 1 季", 1, episodeCount = 2)))
        cache.putEpisodes(
            seriesId = "series-1",
            seasonId = "s1",
            episodes = listOf(sampleEpisode("ep-1", "series-1", "s1", 1))
        )

        // Simulate scraper/rematch in-place update & closing player with local progress update
        cache.updateItemInPlace(detailedMovie.copy(primaryImageUrl = "https://img.example/poster.jpg"))
        cache.updatePlaybackProgressLocally(
            itemId = "m-25",
            positionMs = 1_800_000L, // 30 min
            durationMs = 7_200_000L,
            played = false
        )

        // Zero-reset-to-top contract: saved anchors must remain untouched
        assertEquals(expectedMoviesAnchor, cache.getScrollAnchor(moviesDest.routeKey()))
        assertEquals(expectedSeriesAnchor, cache.getScrollAnchor(seriesDest.routeKey()))

        // Cached library page must still be present and reflect in-place progress update without reload
        val cachedPage = cache.getLibraryPage("movies", MediaSortBy.DATE_CREATED, "")
        assertNotNull(cachedPage)
        assertEquals(40, cachedPage!!.items.size)
        assertEquals(120, cachedPage.totalCount)
        assertTrue(cachedPage.hasMore)
        val updatedMovie = cachedPage.items.first { it.id == "m-25" }
        assertEquals(1_800_000L, updatedMovie.positionMs)
        assertFalse(updatedMovie.played)
        assertEquals("https://img.example/poster.jpg", updatedMovie.primaryImageUrl)
    }

    @Test
    fun `ScrollAnchor is preserved per server across server switches and cleaned up on server removal`() {
        val manager = CinemaSessionCacheManager()
        val embyCache = manager.forServer("srv-emby")
        val webdavCache = manager.forServer("srv-webdav")

        val embyHomeAnchor = ScrollAnchor(firstVisibleItemIndex = 12, firstVisibleItemScrollOffset = 64)
        val embyLibAnchor = ScrollAnchor(firstVisibleItemIndex = 30, firstVisibleItemScrollOffset = 18)
        val webdavAllAnchor = ScrollAnchor(firstVisibleItemIndex = 19, firstVisibleItemScrollOffset = 95)

        embyCache.saveScrollAnchor(AppDestination.Home.routeKey(), embyHomeAnchor)
        embyCache.saveScrollAnchor(AppDestination.Library("movies").routeKey(), embyLibAnchor)
        webdavCache.saveScrollAnchor(AppDestination.Library("movies").routeKey(), webdavAllAnchor)

        val merged = manager.allScrollPositions()
        assertEquals(3, merged.size)
        assertEquals(embyHomeAnchor, merged[CinemaSessionCacheManager.scrollKey("srv-emby", AppDestination.Home)])
        assertEquals(embyLibAnchor, merged[CinemaSessionCacheManager.scrollKey("srv-emby", AppDestination.Library("movies"))])
        assertEquals(webdavAllAnchor, merged[CinemaSessionCacheManager.scrollKey("srv-webdav", AppDestination.Library("movies"))])

        // Removing WebDAV server must not affect Emby anchors
        manager.removeServer("srv-webdav")
        assertNull(manager.getIfPresent("srv-webdav"))
        val remaining = manager.allScrollPositions()
        assertEquals(2, remaining.size)
        assertEquals(embyHomeAnchor, remaining[CinemaSessionCacheManager.scrollKey("srv-emby", AppDestination.Home)])
        assertEquals(embyLibAnchor, remaining[CinemaSessionCacheManager.scrollKey("srv-emby", AppDestination.Library("movies"))])
    }

    // -------------------------------------------------------------------------
    // 3. 多服务器 / 多媒体库缓存键隔离、分页去重与进退详情零串扰
    // -------------------------------------------------------------------------

    @Test
    fun `libraryCacheKey separates library, sort order, and normalized search query`() {
        val base = CinemaSessionCacheManager.libraryCacheKey("lib-1", MediaSortBy.DATE_CREATED, "")
        val byName = CinemaSessionCacheManager.libraryCacheKey("lib-1", MediaSortBy.NAME, "")
        val byRating = CinemaSessionCacheManager.libraryCacheKey("lib-1", MediaSortBy.RATING, "")
        val otherLib = CinemaSessionCacheManager.libraryCacheKey("lib-2", MediaSortBy.DATE_CREATED, "")
        val queryLower = CinemaSessionCacheManager.libraryCacheKey("lib-1", MediaSortBy.DATE_CREATED, "dune")
        val queryMixedPadded = CinemaSessionCacheManager.libraryCacheKey("lib-1", MediaSortBy.DATE_CREATED, "  DuNe  ")

        assertEquals(
            "Distinct (library, sortBy, query) combinations must produce unique cache keys",
            5,
            setOf(base, byName, byRating, otherLib, queryLower).size
        )
        assertEquals("Trimmed case-insensitive search query should share cache key", queryLower, queryMixedPadded)
    }

    @Test
    fun `multi-server caches remain completely isolated even when IDs overlap`() {
        val manager = CinemaSessionCacheManager()
        val serverA = manager.forServer("srv-a")
        val serverB = manager.forServer("srv-b")

        serverA.libraries = listOf(MediaLibrary(id = "lib-shared", name = "Emby 电影"))
        serverB.libraries = listOf(MediaLibrary(id = "lib-shared", name = "WebDAV 收藏"))
        serverA.lastDestination = AppDestination.Home
        serverB.lastDestination = AppDestination.Library("lib-shared")

        serverA.putLibraryPage(
            libraryId = "lib-shared",
            sortBy = MediaSortBy.DATE_CREATED,
            searchQuery = "",
            items = listOf(sampleItem("id-1", "服务器 A 的影片")),
            totalCount = 1,
            loadedAtMs = 100L
        )
        serverB.putLibraryPage(
            libraryId = "lib-shared",
            sortBy = MediaSortBy.DATE_CREATED,
            searchQuery = "",
            items = listOf(sampleItem("id-1", "服务器 B 的影片")),
            totalCount = 1,
            loadedAtMs = 200L
        )
        serverA.putDetail(sampleItem("id-1", "服务器 A 详情"))
        serverB.putDetail(sampleItem("id-1", "服务器 B 详情"))
        serverA.putEpisodes("ser-1", "s1", listOf(sampleEpisode("ep-1", "ser-1", "s1", 1)))
        serverB.putEpisodes("ser-1", "s1", listOf(sampleEpisode("ep-1", "ser-1", "s1", 99)))

        // Mutating and clearing Server A must have zero side effect on Server B
        serverA.updatePlaybackProgressLocally("id-1", positionMs = 600_000L, durationMs = 7_200_000L, played = false)
        serverA.clearLibraryPages("lib-shared")
        serverA.invalidateSeriesEpisodes("ser-1")

        assertNull(serverA.getLibraryPage("lib-shared", MediaSortBy.DATE_CREATED, ""))
        assertNull(serverA.getEpisodes("ser-1", "s1"))

        val serverBPage = serverB.getLibraryPage("lib-shared", MediaSortBy.DATE_CREATED, "")
        assertNotNull(serverBPage)
        assertEquals("服务器 B 的影片", serverBPage!!.items.single().title)
        assertEquals(0L, serverBPage.items.single().positionMs)
        assertEquals("服务器 B 详情", serverB.getDetail("id-1")?.title)
        assertEquals(99, serverB.getEpisodes("ser-1", "s1")?.single()?.episodeNumber)
        assertEquals(AppDestination.Library("lib-shared"), serverB.lastDestination)
    }

    @Test
    fun `clearLibraryPages only evicts exact libraryId without prefix collision`() {
        val cache = CinemaSessionCacheManager().forServer("srv-emby")

        cache.putLibraryPage("movies", MediaSortBy.DATE_CREATED, "", listOf(sampleItem("m1", "普通电影")), 1, 100L)
        cache.putLibraryPage("movies", MediaSortBy.RATING, "sci-fi", listOf(sampleItem("m2", "高分科幻")), 1, 100L)
        cache.putLibraryPage("movies-4k", MediaSortBy.DATE_CREATED, "", listOf(sampleItem("u1", "4K 电影")), 1, 100L)
        cache.putLibraryPage("series", MediaSortBy.DATE_CREATED, "", listOf(sampleItem("s1", "剧集", MediaType.SERIES)), 1, 100L)
        cache.markWebDavLibraryIndexed("movies")
        cache.markWebDavLibraryIndexed("movies-4k")

        cache.clearLibraryPages("movies")

        assertNull(cache.getLibraryPage("movies", MediaSortBy.DATE_CREATED, ""))
        assertNull(cache.getLibraryPage("movies", MediaSortBy.RATING, "sci-fi"))
        assertFalse(cache.isWebDavLibraryIndexed("movies"))

        // Libraries sharing string prefix ("movies-4k") or other libraries ("series") stay untouched
        assertNotNull(cache.getLibraryPage("movies-4k", MediaSortBy.DATE_CREATED, ""))
        assertTrue(cache.isWebDavLibraryIndexed("movies-4k"))
        assertNotNull(cache.getLibraryPage("series", MediaSortBy.DATE_CREATED, ""))
    }

    @Test
    fun `appendLibraryPage deduplicates overlapping items and updates hasMore accurately`() {
        val cache = CinemaSessionCacheManager().forServer("srv-emby")

        val page1 = cache.putLibraryPage(
            libraryId = "movies",
            sortBy = MediaSortBy.DATE_CREATED,
            searchQuery = "",
            items = listOf(sampleItem("a", "A"), sampleItem("b", "B")),
            totalCount = 4,
            loadedAtMs = 100L
        )
        assertTrue(page1.hasMore)
        assertEquals(2, page1.items.size)

        // Append page 2 with one overlapping item ("b" updated) and two new items ("c", "d")
        val page2 = cache.appendLibraryPage(
            libraryId = "movies",
            sortBy = MediaSortBy.DATE_CREATED,
            searchQuery = "",
            nextItems = listOf(sampleItem("b", "B-updated"), sampleItem("c", "C"), sampleItem("d", "D")),
            totalCount = 4,
            loadedAtMs = 200L
        )
        assertFalse(page2.hasMore)
        assertEquals(listOf("a", "b", "c", "d"), page2.items.map { it.id })
        assertEquals("B-updated", page2.items.first { it.id == "b" }.title)
    }

    @Test
    fun `updatePlaybackProgressLocally syncs completed episode in place without dropping cache`() {
        val cache = CinemaSessionCacheManager().forServer("srv-emby")
        val ep1 = sampleEpisode("ep-1", "ser-1", "s1", 1)
        val ep2 = sampleEpisode("ep-2", "ser-1", "s1", 2)
        cache.putEpisodes("ser-1", "s1", listOf(ep1, ep2))
        cache.continueWatching = listOf(ep1.toMediaItem())

        // Mark ep-1 as completed (played = true -> positionTicks resets to 0)
        cache.updatePlaybackProgressLocally(
            itemId = "ep-1",
            positionMs = 2_600_000L,
            durationMs = 2_700_000L,
            played = true
        )

        val updatedEps = cache.getEpisodes("ser-1", "s1")!!
        assertTrue(updatedEps[0].played)
        assertEquals(0L, updatedEps[0].positionMs)
        assertFalse(updatedEps[1].played)
        assertTrue(cache.continueWatching.single().played)
    }

    // -------------------------------------------------------------------------
    // 4. Phase 6 空间字幕景深/垂直高度球面位姿与下一集倒计时 HUD 可见性策略
    // -------------------------------------------------------------------------

    @Test
    fun `HUD entity stays visible and interactive during next episode countdown even when HUD auto-hid`() {
        // Auto-hidden HUD with active countdown -> MUST stay visible and interactive for click buttons
        assertTrue(
            SpatialOverlayPolicy.shouldShowHudEntity(
                isPlaying = true,
                playerHudVisible = false,
                playerQuickFeedback = null,
                nextEpisodeCountdownSec = 8
            )
        )
        assertTrue(
            SpatialOverlayPolicy.isHudInteractive(
                playerHudVisible = false,
                nextEpisodeCountdownSec = 8
            )
        )

        // Auto-hidden HUD with only quick feedback -> visible, but non-interactive capsule
        assertTrue(
            SpatialOverlayPolicy.shouldShowHudEntity(
                isPlaying = true,
                playerHudVisible = false,
                playerQuickFeedback = "快进 +10 秒 »",
                nextEpisodeCountdownSec = null
            )
        )
        assertFalse(
            SpatialOverlayPolicy.isHudInteractive(
                playerHudVisible = false,
                nextEpisodeCountdownSec = null
            )
        )

        // Not playing -> HUD entity must remain hidden regardless of stale flags
        assertFalse(
            SpatialOverlayPolicy.shouldShowHudEntity(
                isPlaying = false,
                playerHudVisible = true,
                playerQuickFeedback = "已暂停",
                nextEpisodeCountdownSec = 5
            )
        )
    }

    @Test
    fun `subtitle spherical placement clamps depth and pitch offset and orbits with live screen pose`() {
        val defaultPose = SpatialOverlayPolicy.computeSubtitlePlacement()
        assertEquals(CinemaUiState.DEFAULT_SUBTITLE_DISTANCE_METERS, defaultPose.clampedDistanceMeters, 1e-4f)
        assertEquals(CinemaUiState.DEFAULT_SUBTITLE_PITCH_OFFSET_DEG, defaultPose.clampedVerticalOffsetDeg, 1e-4f)
        assertEquals(0f, defaultPose.posX, 1e-4f)
        assertTrue("Default -7.5° offset should place subtitles slightly below eye height", defaultPose.posY < 0f)
        assertTrue("Default subtitles should be in front (+Z)", defaultPose.posZ > 0f)

        // Out-of-bounds inputs clamp strictly to [1.4m..2.6m] and [-16°..+4°]
        val clampedLow = SpatialOverlayPolicy.computeSubtitlePlacement(
            subtitleDistanceMeters = 0.5f,
            subtitleVerticalOffsetDeg = -45f
        )
        assertEquals(1.4f, clampedLow.clampedDistanceMeters, 1e-4f)
        assertEquals(-16f, clampedLow.clampedVerticalOffsetDeg, 1e-4f)

        val clampedHigh = SpatialOverlayPolicy.computeSubtitlePlacement(
            subtitleDistanceMeters = 5.0f,
            subtitleVerticalOffsetDeg = 20f
        )
        assertEquals(2.6f, clampedHigh.clampedDistanceMeters, 1e-4f)
        assertEquals(4f, clampedHigh.clampedVerticalOffsetDeg, 1e-4f)
        assertTrue("Positive +4° vertical offset must place subtitles above horizontal eye line", clampedHigh.posY > 0f)

        // Spherical orbit: follows liveScreenYawDeg & liveScreenPitchDeg while preserving exact radial depth
        val orbited = SpatialOverlayPolicy.computeSubtitlePlacement(
            screenYawDeg = 35f,
            screenPitchDeg = 40f,
            subtitleDistanceMeters = 2.25f,
            subtitleVerticalOffsetDeg = -10f
        )
        assertEquals(30f, orbited.effectivePitchDeg, 1e-4f)
        val radialLen = sqrt(
            orbited.posX * orbited.posX +
                orbited.posY * orbited.posY +
                orbited.posZ * orbited.posZ
        )
        assertEquals("Orbited subtitle must lie on exact depth sphere", 2.25f, radialLen, 1e-4f)
        assertTrue("Positive yaw should shift subtitle right (+X)", orbited.posX > 0f)
        assertTrue("Net +30° pitch should lift subtitle upward (+Y)", orbited.posY > 0f)
    }

    // -------------------------------------------------------------------------
    // 5. Emby 多视图与目录缓存隔离（ALL / SERIES / EPISODES / FOLDERS + folderId）
    // -------------------------------------------------------------------------

    @Test
    fun `libraryCacheKey isolates ALL, SERIES, EPISODES, FOLDERS and folderId with 3-arg compatibility`() {
        val legacyAll = CinemaSessionCacheManager.libraryCacheKey("lib-tv", MediaSortBy.DATE_CREATED, "")
        val explicitAll = CinemaSessionCacheManager.libraryCacheKey(
            libraryId = "lib-tv",
            sortBy = MediaSortBy.DATE_CREATED,
            searchQuery = "",
            viewMode = LibraryViewMode.ALL,
            folderId = null
        )
        assertEquals("3-arg overload must match 5-arg ALL default key", legacyAll, explicitAll)

        // Stray folderId on non-FOLDERS modes must not pollute or fragment cache keys
        val allWithIgnoredFolder = CinemaSessionCacheManager.libraryCacheKey(
            libraryId = "lib-tv",
            sortBy = MediaSortBy.DATE_CREATED,
            searchQuery = "",
            viewMode = LibraryViewMode.ALL,
            folderId = "stale-folder"
        )
        assertEquals(explicitAll, allWithIgnoredFolder)

        val seriesKey = CinemaSessionCacheManager.libraryCacheKey(
            "lib-tv", MediaSortBy.DATE_CREATED, "", LibraryViewMode.SERIES
        )
        val episodesKey = CinemaSessionCacheManager.libraryCacheKey(
            "lib-tv", MediaSortBy.DATE_CREATED, "", LibraryViewMode.EPISODES
        )
        val foldersRootKey = CinemaSessionCacheManager.libraryCacheKey(
            "lib-tv", MediaSortBy.DATE_CREATED, "", LibraryViewMode.FOLDERS, null
        )
        val folderAKey = CinemaSessionCacheManager.libraryCacheKey(
            "lib-tv", MediaSortBy.DATE_CREATED, "", LibraryViewMode.FOLDERS, "folder-a"
        )
        val folderBKey = CinemaSessionCacheManager.libraryCacheKey(
            "lib-tv", MediaSortBy.DATE_CREATED, "", LibraryViewMode.FOLDERS, "folder-b"
        )

        val allKeys = setOf(explicitAll, seriesKey, episodesKey, foldersRootKey, folderAKey, folderBKey)
        assertEquals("All 6 (viewMode, folderId) combinations must be strictly isolated", 6, allKeys.size)
    }

    @Test
    fun `ServerSessionCache isolates viewMode and folder pages, caches latestShelves, and syncs in place`() {
        val cache = CinemaSessionCacheManager().forServer("srv-emby")
        val libMovies = MediaLibrary(id = "movies", name = "电影")
        val movie1 = sampleItem("m-1", "沙丘")
        val series1 = sampleItem("s-1", "三体", MediaType.SERIES)
        val ep1 = sampleItem("e-1", "第一集", MediaType.EPISODE)
        val folderRoot = sampleItem("f-1", "4K 专区", MediaType.FOLDER).copy(isFolder = true)
        val folderChild = sampleItem("m-4k", "沙丘 4K")

        cache.putLibraryPage("movies", MediaSortBy.DATE_CREATED, "", listOf(movie1), 1, 100L, LibraryViewMode.ALL)
        cache.putLibraryPage("movies", MediaSortBy.DATE_CREATED, "", listOf(series1), 1, 100L, LibraryViewMode.SERIES)
        cache.putLibraryPage("movies", MediaSortBy.DATE_CREATED, "", listOf(ep1), 1, 100L, LibraryViewMode.EPISODES)
        cache.putLibraryPage("movies", MediaSortBy.DATE_CREATED, "", listOf(folderRoot), 1, 100L, LibraryViewMode.FOLDERS, null)
        cache.putLibraryPage("movies", MediaSortBy.DATE_CREATED, "", listOf(folderChild), 1, 100L, LibraryViewMode.FOLDERS, "f-1")
        cache.putLibraryPage("movies-4k", MediaSortBy.DATE_CREATED, "", listOf(folderChild), 1, 100L, LibraryViewMode.ALL)

        cache.latestShelves = listOf(LibraryLatestShelf(library = libMovies, items = listOf(movie1)))
        cache.lastLibraryViewMode = LibraryViewMode.FOLDERS
        cache.embyFolderStack = listOf(EmbyFolderCrumb(id = "f-1", name = "4K 专区"))

        // Every view mode & folder level retrieves its own exact snapshot in 0ms
        assertEquals("m-1", cache.getLibraryPage("movies", MediaSortBy.DATE_CREATED, "", LibraryViewMode.ALL)?.items?.single()?.id)
        assertEquals("s-1", cache.getLibraryPage("movies", MediaSortBy.DATE_CREATED, "", LibraryViewMode.SERIES)?.items?.single()?.id)
        assertEquals("e-1", cache.getLibraryPage("movies", MediaSortBy.DATE_CREATED, "", LibraryViewMode.EPISODES)?.items?.single()?.id)
        assertEquals("f-1", cache.getLibraryPage("movies", MediaSortBy.DATE_CREATED, "", LibraryViewMode.FOLDERS, null)?.items?.single()?.id)
        assertEquals("m-4k", cache.getLibraryPage("movies", MediaSortBy.DATE_CREATED, "", LibraryViewMode.FOLDERS, "f-1")?.items?.single()?.id)

        // In-place playback progress sync propagates to latestShelves as well
        cache.updatePlaybackProgressLocally("m-1", positionMs = 900_000L, durationMs = 7_200_000L, played = false)
        assertEquals(900_000L, cache.latestShelves.single().items.single().positionMs)

        // Evicting "movies" clears all viewMode/folderId pages of "movies" without affecting "movies-4k"
        cache.clearLibraryPages("movies")
        assertNull(cache.getLibraryPage("movies", MediaSortBy.DATE_CREATED, "", LibraryViewMode.ALL))
        assertNull(cache.getLibraryPage("movies", MediaSortBy.DATE_CREATED, "", LibraryViewMode.FOLDERS, "f-1"))
        assertNotNull(cache.getLibraryPage("movies-4k", MediaSortBy.DATE_CREATED, "", LibraryViewMode.ALL))

        // Clearing full catalog caches resets latestShelves, pages, and WebDAV scan timestamp
        cache.webDavLastScanEpochMs = 1_700_000_000_000L
        cache.markWebDavLibraryIndexed("movies-4k")
        cache.clearMediaCatalogCaches()
        assertTrue(cache.latestShelves.isEmpty())
        assertEquals(0L, cache.webDavLastScanEpochMs)
        assertFalse(cache.isWebDavLibraryIndexed("movies-4k"))
        assertNull(cache.getLibraryPage("movies-4k", MediaSortBy.DATE_CREATED, "", LibraryViewMode.ALL))
    }

    // -------------------------------------------------------------------------
    // 6. 统一播放队列：建队、前后切、自动连播候选与剩余随机打乱
    // -------------------------------------------------------------------------

    @Test
    fun `PlaybackQueuePolicy builds playable queues for episodes, Emby mixed folders, and WebDAV directories`() {
        // 1) Episodes queue
        val eps = (1..3).map { sampleEpisode("ep-$it", "ser-1", "s1", it) }
        val (epQueue, epIdx) = PlaybackQueuePolicy.buildFromEpisodes(
            episodes = eps,
            seriesName = "漫长的季节",
            backdropUrl = null,
            startEpisodeId = "ep-2"
        )
        assertEquals(3, epQueue.size)
        assertEquals(1, epIdx)
        assertEquals("漫长的季节 · S01E02", epQueue[1].subtitleLabel)

        // 2) Emby FOLDERS view mixes folders, series, and playable videos -> only directly playable enter queue
        val folder = sampleItem("dir-1", "子目录", MediaType.FOLDER).copy(isFolder = true)
        val series = sampleItem("ser-1", "某剧集", MediaType.SERIES)
        val movie = sampleItem("mov-1", "星际穿越", MediaType.MOVIE).copy(year = 2014)
        val video = sampleItem("vid-1", "测试视频", MediaType.VIDEO)
        val (mediaQueue, mediaIdx) = PlaybackQueuePolicy.buildFromMediaItems(
            items = listOf(folder, series, movie, video),
            startItemId = "vid-1"
        )
        assertEquals(listOf("mov-1", "vid-1"), mediaQueue.map { it.item.id })
        assertEquals(1, mediaIdx)
        assertEquals("2014", mediaQueue[0].subtitleLabel)

        // 3) WebDAV directory entries filter out subdirectories and queue sibling video files
        val davEntries = listOf(
            WebDavResource(path = "/Movies/Subdir", isDirectory = true),
            WebDavResource(path = "/Movies/A.mkv", isDirectory = false),
            WebDavResource(path = "/Movies/B.mp4", isDirectory = false)
        )
        val (davQueue, davIdx) = PlaybackQueuePolicy.buildFromWebDavResources(
            entries = davEntries,
            startResourcePath = "/Movies/B.mp4"
        )
        assertEquals(2, davQueue.size)
        assertEquals(1, davIdx)
        assertEquals("/Movies/A.mkv", davQueue[0].item.filePath)
        assertEquals("Movies", davQueue[1].subtitleLabel)
    }

    @Test
    fun `PlaybackQueuePolicy handles prev, next, autoPlayNext toggle, and shuffleRemaining accurately`() {
        val entries = (1..8).map { idx ->
            PlaybackQueueEntry(item = sampleItem("item-$idx", "影片 $idx"))
        }

        // Boundaries: start, middle, end
        assertFalse(PlaybackQueuePolicy.hasPrevious(entries, 0))
        assertTrue(PlaybackQueuePolicy.hasNext(entries, 0))
        assertNull(PlaybackQueuePolicy.previousIndex(entries, 0))
        assertEquals(1, PlaybackQueuePolicy.nextIndex(entries, 0))

        assertTrue(PlaybackQueuePolicy.hasPrevious(entries, 3))
        assertTrue(PlaybackQueuePolicy.hasNext(entries, 3))
        assertEquals(2, PlaybackQueuePolicy.previousIndex(entries, 3))
        assertEquals(4, PlaybackQueuePolicy.nextIndex(entries, 3))

        assertTrue(PlaybackQueuePolicy.hasPrevious(entries, 7))
        assertFalse(PlaybackQueuePolicy.hasNext(entries, 7))
        assertNull(PlaybackQueuePolicy.nextIndex(entries, 7))

        // Auto-play candidate honors autoPlayNextEnabled flag
        assertEquals(
            "item-5",
            PlaybackQueuePolicy.nextAutoPlayCandidate(entries, 3, autoPlayNextEnabled = true)?.item?.id
        )
        assertNull(PlaybackQueuePolicy.nextAutoPlayCandidate(entries, 3, autoPlayNextEnabled = false))
        assertNull(PlaybackQueuePolicy.nextAutoPlayCandidate(entries, 7, autoPlayNextEnabled = true))

        // shuffleRemaining preserves already-played & current items [0..2], shuffles only [3..7]
        val shuffled = PlaybackQueuePolicy.shuffleRemaining(entries, currentIndex = 2, random = Random(2026))
        assertEquals(entries.size, shuffled.size)
        assertEquals(
            "Prefix [0..currentIndex] must remain strictly untouched",
            entries.subList(0, 3).map { it.item.id },
            shuffled.subList(0, 3).map { it.item.id }
        )
        assertEquals(
            "Remaining elements must be an exact permutation",
            entries.subList(3, 8).map { it.item.id }.toSet(),
            shuffled.subList(3, 8).map { it.item.id }.toSet()
        )
        assertNotEquals(
            "Seeded shuffle over 5 remaining entries should change order",
            entries.subList(3, 8).map { it.item.id },
            shuffled.subList(3, 8).map { it.item.id }
        )

        // Tail with <= 1 item returns queue unchanged
        assertEquals(entries, PlaybackQueuePolicy.shuffleRemaining(entries, currentIndex = 6, random = Random(1)))
        assertEquals(entries, PlaybackQueuePolicy.shuffleRemaining(entries, currentIndex = 7, random = Random(1)))
    }

    // -------------------------------------------------------------------------
    // 7. WebDAV 扫库策略判断与实时刮削明细 RingBuffer 逻辑
    // -------------------------------------------------------------------------

    @Test
    fun `WebDavScanDecisionPolicy honors SMART_INCREMENTAL TTL, MANUAL_ONLY, and explicit user triggers`() {
        assertEquals(
            WebDavRepository.DEFAULT_AUTO_SCAN_TTL_MS,
            WebDavScanDecisionPolicy.maxAgeMsForPolicy(WebDavScanPolicy.SMART_INCREMENTAL)
        )
        assertEquals(
            -1L,
            WebDavScanDecisionPolicy.maxAgeMsForPolicy(WebDavScanPolicy.MANUAL_ONLY)
        )

        // Fresh persisted index -> skip auto-scan for both SMART_INCREMENTAL and MANUAL_ONLY
        assertFalse(
            WebDavScanDecisionPolicy.shouldRunNetworkScan(
                policy = WebDavScanPolicy.SMART_INCREMENTAL,
                forceRefresh = false,
                userInitiatedScan = false,
                alreadyIndexedInSession = false,
                hasFreshPersistedIndex = true
            )
        )
        assertFalse(
            WebDavScanDecisionPolicy.shouldRunNetworkScan(
                policy = WebDavScanPolicy.MANUAL_ONLY,
                forceRefresh = false,
                userInitiatedScan = false,
                alreadyIndexedInSession = false,
                hasFreshPersistedIndex = true
            )
        )

        // Already indexed in current session -> never re-scan automatically
        assertFalse(
            WebDavScanDecisionPolicy.shouldRunNetworkScan(
                policy = WebDavScanPolicy.SMART_INCREMENTAL,
                forceRefresh = false,
                userInitiatedScan = false,
                alreadyIndexedInSession = true,
                hasFreshPersistedIndex = false
            )
        )

        // Expired or missing persisted index on cold start -> run scan
        assertTrue(
            WebDavScanDecisionPolicy.shouldRunNetworkScan(
                policy = WebDavScanPolicy.SMART_INCREMENTAL,
                forceRefresh = false,
                userInitiatedScan = false,
                alreadyIndexedInSession = false,
                hasFreshPersistedIndex = false
            )
        )

        // User-initiated incremental scan or force full rescan always runs even under MANUAL_ONLY + fresh cache
        assertTrue(
            WebDavScanDecisionPolicy.shouldRunNetworkScan(
                policy = WebDavScanPolicy.MANUAL_ONLY,
                forceRefresh = false,
                userInitiatedScan = true,
                alreadyIndexedInSession = true,
                hasFreshPersistedIndex = true
            )
        )
        assertTrue(
            WebDavScanDecisionPolicy.shouldRunNetworkScan(
                policy = WebDavScanPolicy.MANUAL_ONLY,
                forceRefresh = true,
                userInitiatedScan = false,
                alreadyIndexedInSession = true,
                hasFreshPersistedIndex = true
            )
        )
    }

    @Test
    fun `scrapeActivityLog prepends newest, deduplicates by itemId, caps at 80, and classifies AI involvement`() {
        var log: List<ScrapeActivityEntry> = emptyList()
        for (i in 1..95) {
            val result = ScrapeItemResult(
                itemId = "item-$i",
                relativePath = "/Movies/Film_$i.mkv",
                parsed = ParsedMediaFilename(cleanTitle = "Film $i", rawFilename = "Film_$i.mkv"),
                metadata = ScrapedMetadata(
                    tmdbId = if (i % 3 == 0) null else 10_000 + i,
                    mediaType = MediaType.MOVIE,
                    title = "影片 $i",
                    year = 2024,
                    source = when {
                        i % 4 == 0 -> MetadataSource.AI_TMDB
                        i % 3 == 0 -> MetadataSource.FILENAME
                        i % 2 == 0 -> MetadataSource.LOCAL_NFO
                        else -> MetadataSource.TMDB
                    }
                ),
                aiInvolved = i % 4 == 0,
                aiDetail = if (i % 4 == 0) "AI 解析 → TMDB 命中" else ""
            )
            log = prependScrapeActivity(log, buildScrapeActivityEntry(result, timestampMs = i.toLong()))
        }

        assertEquals(CinemaUiState.MAX_SCRAPE_ACTIVITY_LOG_SIZE, log.size)
        assertEquals("item-95", log.first().itemId)
        assertEquals("item-16", log.last().itemId)

        // Re-processing an existing item promotes it to top without duplicating
        val upgraded = ScrapeItemResult(
            itemId = "item-60",
            relativePath = "/Movies/Film_60.mkv",
            parsed = ParsedMediaFilename(cleanTitle = "Film 60", rawFilename = "Film_60.mkv"),
            metadata = ScrapedMetadata(
                tmdbId = 99999,
                mediaType = MediaType.MOVIE,
                title = "影片 60（AI 补全）",
                source = MetadataSource.AI_TMDB
            ),
            aiInvolved = true,
            aiDetail = "AI 解析「影片 60」→ TMDB 命中"
        )
        val afterUpdate = prependScrapeActivity(log, buildScrapeActivityEntry(upgraded, timestampMs = 999L))
        assertEquals(CinemaUiState.MAX_SCRAPE_ACTIVITY_LOG_SIZE, afterUpdate.size)
        assertEquals("item-60", afterUpdate.first().itemId)
        assertTrue(afterUpdate.first().aiInvolved)
        assertTrue(afterUpdate.first().matched)
        assertEquals(1, afterUpdate.count { it.itemId == "item-60" })
    }

    // -------------------------------------------------------------------------
    // 7. Emby ↔ WebDAV 切换原子清空隔离 & 0-收藏 WebDAV 会话缓存命中
    // -------------------------------------------------------------------------

    @Test
    fun `buildColdSwitchState clears all stale Emby state immediately when switching to WebDAV`() {
        val embyServer = ServerConfig(
            id = "srv-emby",
            name = "家庭 Emby",
            type = SourceType.EMBY,
            baseUrl = "http://192.168.1.10:8096"
        )
        val webDavNoFavs = ServerConfig(
            id = "srv-dav-empty",
            name = "云盘 WebDAV",
            type = SourceType.WEBDAV,
            baseUrl = "http://192.168.1.20:5244/dav",
            pinnedDirs = listOf("/临时下载")
        )
        val embyMovie = sampleItem("emby-m1", "Emby 影片")
        val embyLib = MediaLibrary("emby-lib-movies", "Emby 电影", "movies")
        val embyUiState = CinemaUiState(
            servers = listOf(embyServer, webDavNoFavs),
            activeServer = embyServer,
            libraries = listOf(embyLib),
            selectedLibraryId = embyLib.id,
            destination = AppDestination.Library(embyLib.id),
            libraryViewMode = LibraryViewMode.FOLDERS,
            embyFolderStack = listOf(EmbyFolderCrumb("f1", "动作片")),
            latestShelves = listOf(LibraryLatestShelf(embyLib, listOf(embyMovie))),
            continueWatching = listOf(embyMovie),
            items = listOf(embyMovie),
            totalItemsCount = 1,
            hasMoreItems = true,
            searchQuery = "沙丘",
            selectedItem = embyMovie,
            showSettings = true,
            showWebDavBrowser = false
        )

        // 切到 0 收藏 WebDAV：必须立刻切到 WebDAV 文件浏览页并彻底清空所有 Emby 媒体库/影片/筛选状态
        val switchedToEmptyDav = ServerSwitchStatePolicy.buildColdSwitchState(
            current = embyUiState,
            allServers = listOf(embyServer, webDavNoFavs),
            targetServer = webDavNoFavs,
            preloadedLibraries = emptyList(),
            preloadedContinueWatching = emptyList(),
            statusMessage = "已切换到 云盘 WebDAV"
        )
        assertEquals(webDavNoFavs, switchedToEmptyDav.activeServer)
        assertTrue(switchedToEmptyDav.libraries.isEmpty())
        assertEquals(AppDestination.WebDavFiles, switchedToEmptyDav.destination)
        assertNull(switchedToEmptyDav.selectedLibraryId)
        assertTrue(switchedToEmptyDav.showWebDavBrowser)
        assertTrue(switchedToEmptyDav.webDavDirLoading)
        assertEquals("/", switchedToEmptyDav.webDavCurrentDir)
        assertTrue(switchedToEmptyDav.items.isEmpty())
        assertTrue(switchedToEmptyDav.latestShelves.isEmpty())
        assertTrue(switchedToEmptyDav.continueWatching.isEmpty())
        assertTrue(switchedToEmptyDav.embyFolderStack.isEmpty())
        assertEquals(LibraryViewMode.ALL, switchedToEmptyDav.libraryViewMode)
        assertEquals("", switchedToEmptyDav.searchQuery)
        assertNull(switchedToEmptyDav.selectedItem)
        assertFalse(switchedToEmptyDav.showSettings)

        // 切到已有星标收藏库的 WebDAV：必须立刻切到全部影片聚合库而非停留 Emby
        val davAllLib = MediaLibrary(WebDavRepository.AGGREGATED_LIBRARY_ID, "全部影片", "all")
        val davMoviesLib = MediaLibrary("/Movies", "Movies", "movies")
        val switchedToFavDav = ServerSwitchStatePolicy.buildColdSwitchState(
            current = embyUiState,
            allServers = listOf(embyServer, webDavNoFavs),
            targetServer = webDavNoFavs.copy(favoriteDirs = listOf("/Movies")),
            preloadedLibraries = listOf(davAllLib, davMoviesLib)
        )
        assertEquals(listOf(davAllLib, davMoviesLib), switchedToFavDav.libraries)
        assertEquals(AppDestination.Home, switchedToFavDav.destination)
        assertEquals(WebDavRepository.AGGREGATED_LIBRARY_ID, switchedToFavDav.selectedLibraryId)
        assertFalse(switchedToFavDav.showWebDavBrowser)
        assertTrue(switchedToFavDav.isLoading)

        // 从 WebDAV 切回 Emby：必须立刻关闭文件浏览器并进入 Emby 首页
        val switchedBackToEmby = ServerSwitchStatePolicy.buildColdSwitchState(
            current = switchedToEmptyDav,
            allServers = listOf(embyServer, webDavNoFavs),
            targetServer = embyServer,
            isTestingServer = true
        )
        assertEquals(embyServer, switchedBackToEmby.activeServer)
        assertEquals(AppDestination.Home, switchedBackToEmby.destination)
        assertFalse(switchedBackToEmby.showWebDavBrowser)
        assertTrue(switchedBackToEmby.isTestingServer)
        assertTrue(switchedBackToEmby.libraries.isEmpty())
    }

    @Test
    fun `ServerSessionCache marks zero-favorite WebDAV as having snapshot once catalogLoadedAtMs is set`() {
        val manager = CinemaSessionCacheManager()
        val davCache = manager.forServer("srv-dav-zero")
        assertFalse(davCache.hasCatalogSnapshot)

        davCache.libraries = emptyList()
        davCache.lastDestination = AppDestination.WebDavFiles
        davCache.webDavCurrentDir = "/临时目录"
        davCache.catalogLoadedAtMs = 1_700_000_000_000L

        assertTrue(
            "访问过的 0 收藏 WebDAV 服务器在设置 catalogLoadedAtMs 后应命中会话缓存快切路径",
            davCache.hasCatalogSnapshot
        )
    }

    // -------------------------------------------------------------------------
    // 8. WebDAV 固定捷径（仅直达浏览，不入库、不刮削）纯逻辑策略
    // -------------------------------------------------------------------------

    @Test
    fun `WebDavPinnedShortcutPolicy normalizes, toggles, highlights deepest nested pin, and disambiguates duplicate names`() {
        // 规范化与根目录过滤
        val normalized = WebDavPinnedShortcutPolicy.normalizePinnedDirs(
            listOf("/", "/Temp/", "/Temp", "/CloudA/临时", "/CloudB/临时/")
        )
        assertEquals(listOf("/Temp", "/CloudA/临时", "/CloudB/临时"), normalized)

        // 根目录不允许固定为捷径
        val (unchanged, rootAdded) = WebDavPinnedShortcutPolicy.togglePinnedDir(normalized, "/")
        assertFalse(rootAdded)
        assertEquals(normalized, unchanged)

        // 添加与取消固定
        val (afterAdd, added) = WebDavPinnedShortcutPolicy.togglePinnedDir(normalized, "/CloudA/临时/4K影像/")
        assertTrue(added)
        assertTrue("/CloudA/临时/4K影像" in afterAdd)

        val (afterRemove, removedFlag) = WebDavPinnedShortcutPolicy.togglePinnedDir(afterAdd, "/Temp")
        assertFalse(removedFlag)
        assertFalse("/Temp" in afterRemove)

        // 嵌套固定捷径严格单选最深匹配项，非文件浏览页返回 null
        val nestedPins = listOf("/CloudA/临时", "/CloudA/临时/4K影像")
        assertEquals(
            "/CloudA/临时/4K影像",
            WebDavPinnedShortcutPolicy.resolveActivePinnedDir(
                destination = AppDestination.WebDavFiles,
                currentWebDavDir = "/CloudA/临时/4K影像/2026",
                pinnedDirs = nestedPins
            )
        )
        assertEquals(
            "/CloudA/临时",
            WebDavPinnedShortcutPolicy.resolveActivePinnedDir(
                destination = AppDestination.WebDavFiles,
                currentWebDavDir = "/CloudA/临时/其他",
                pinnedDirs = nestedPins
            )
        )
        assertNull(
            WebDavPinnedShortcutPolicy.resolveActivePinnedDir(
                destination = AppDestination.Library(WebDavRepository.AGGREGATED_LIBRARY_ID),
                currentWebDavDir = "/CloudA/临时",
                pinnedDirs = nestedPins
            )
        )
        assertNull(
            WebDavPinnedShortcutPolicy.resolveActivePinnedDir(
                destination = AppDestination.WebDavFiles,
                currentWebDavDir = "/其他目录",
                pinnedDirs = nestedPins
            )
        )

        // 同名不同父路径自动消歧
        val labels = WebDavPinnedShortcutPolicy.formatShortcutLabels(
            listOf("/CloudA/临时", "/CloudB/临时", "/下载")
        )
        assertEquals("临时 (CloudA)", labels["/CloudA/临时"])
        assertEquals("临时 (CloudB)", labels["/CloudB/临时"])
        assertEquals("下载", labels["/下载"])

        // 左侧栏点击「文件目录」：正处于固定捷径内时回根目录，非捷径时保留当前浏览路径
        assertEquals(
            "/",
            WebDavPinnedShortcutPolicy.resolveNavFileBrowserTargetPath(
                currentDestination = AppDestination.WebDavFiles,
                currentWebDavDir = "/CloudA/临时/4K影像",
                pinnedDirs = nestedPins
            )
        )
        assertEquals(
            "/其他目录/子目录",
            WebDavPinnedShortcutPolicy.resolveNavFileBrowserTargetPath(
                currentDestination = AppDestination.WebDavFiles,
                currentWebDavDir = "/其他目录/子目录",
                pinnedDirs = nestedPins
            )
        )
    }

    // -------------------------------------------------------------------------
    // 9. 独立播控抽屉可见性（零透明死区）& WebDAV 本地分类/类型筛选
    // -------------------------------------------------------------------------

    @Test
    fun `SpatialOverlayPolicy hides drawer entity completely when no drawer or countdown is open`() {
        // 播放中仅展开底栏且无抽屉/无倒计时：抽屉实体必须完全隐藏（NoCollision，绝不挡上方射线）
        assertFalse(
            SpatialOverlayPolicy.shouldShowDrawerEntity(
                isPlaying = true,
                playerHudVisible = true,
                playerHudLocked = false,
                playerHudDrawer = PlayerHudDrawer.NONE,
                nextEpisodeCountdownSec = null
            )
        )
        // 打开音轨抽屉 -> 抽屉实体显示
        assertTrue(
            SpatialOverlayPolicy.shouldShowDrawerEntity(
                isPlaying = true,
                playerHudVisible = true,
                playerHudLocked = false,
                playerHudDrawer = PlayerHudDrawer.TRACKS,
                nextEpisodeCountdownSec = null
            )
        )
        // 锁屏态且无倒计时 -> 抽屉实体隐藏
        assertFalse(
            SpatialOverlayPolicy.shouldShowDrawerEntity(
                isPlaying = true,
                playerHudVisible = true,
                playerHudLocked = true,
                playerHudDrawer = PlayerHudDrawer.TRACKS,
                nextEpisodeCountdownSec = null
            )
        )
        // 下一集倒计时出现时即使 HUD 隐藏也要显示倒计时抽屉
        assertTrue(
            SpatialOverlayPolicy.shouldShowDrawerEntity(
                isPlaying = true,
                playerHudVisible = false,
                playerHudLocked = false,
                playerHudDrawer = PlayerHudDrawer.NONE,
                nextEpisodeCountdownSec = 6
            )
        )
        // 仅快显音量反馈时底栏实体显示以承载浮卡（且在 MainActivity 中置 NoCollision）
        assertTrue(
            SpatialOverlayPolicy.shouldShowHudBarEntity(
                isPlaying = true,
                playerHudVisible = false,
                playerQuickFeedback = "音量 62%"
            )
        )
    }

    @Test
    fun `WebDavLibraryFilterPolicy filters movies, series, 3D-VR, unwatched, and top genres cleanly`() {
        val m1 = sampleItem("m1", "沙丘2", MediaType.MOVIE, played = false)
            .copy(genres = listOf("科幻", "冒险"), filePath = "/Movies/Dune.2024.4K.mkv")
        val m2 = sampleItem("m2", "阿凡达 3D", MediaType.MOVIE, played = true)
            .copy(genres = listOf("科幻", "动作"), filePath = "/Movies/Avatar.3D.SBS.mkv")
        val s1 = sampleItem("s1", "三体", MediaType.SERIES, played = false)
            .copy(genres = listOf("科幻", "悬疑"), filePath = "/TV/ThreeBody")
        val vr1 = sampleItem("v1", "东京漫步 VR180", MediaType.VIDEO, played = false)
            .copy(genres = listOf("纪录片"), filePath = "/VR/Tokyo_VR180_SBS.mp4")

        val pool = listOf(m1, m2, s1, vr1)

        val counts = WebDavLibraryFilterPolicy.computeCategoryCounts(pool)
        assertEquals(4, counts[WebDavLibraryCategory.ALL])
        assertEquals(3, counts[WebDavLibraryCategory.MOVIES])
        assertEquals(1, counts[WebDavLibraryCategory.SERIES])
        assertEquals(2, counts[WebDavLibraryCategory.VR_3D])
        assertEquals(3, counts[WebDavLibraryCategory.UNWATCHED])

        assertEquals(
            listOf("s1"),
            WebDavLibraryFilterPolicy.filterItems(pool, WebDavLibraryCategory.SERIES, null).map { it.id }
        )
        assertEquals(
            listOf("m2", "v1"),
            WebDavLibraryFilterPolicy.filterItems(pool, WebDavLibraryCategory.VR_3D, null).map { it.id }
        )
        assertEquals(
            listOf("m1", "s1"),
            WebDavLibraryFilterPolicy.filterItems(pool, WebDavLibraryCategory.UNWATCHED, "科幻").map { it.id }
        )

        val topGenres = WebDavLibraryFilterPolicy.extractTopGenres(pool, maxGenres = 3)
        assertEquals("科幻", topGenres.first())
        assertEquals(3, topGenres.size)
    }

    @Test
    fun `WebDavSettingsTargetPolicy supports multi-DAV selection from Emby, whole-DAV detection, and scan scope options`() {
        val emby = ServerConfig(
            id = "emby-1",
            name = "主 Emby",
            type = SourceType.EMBY,
            baseUrl = "http://emby.local:8096"
        )
        val dav1 = ServerConfig(
            id = "dav-1",
            name = "CloudA STRM",
            type = SourceType.WEBDAV,
            baseUrl = "http://dav1.local:5244/dav",
            favoriteDirs = listOf("/")
        )
        val dav2 = ServerConfig(
            id = "dav-2",
            name = "家庭 NAS",
            type = SourceType.WEBDAV,
            baseUrl = "http://dav2.local:5005/dav",
            favoriteDirs = listOf("/电影", "/STRM/剧集")
        )
        val davEmpty = ServerConfig(
            id = "dav-3",
            name = "空 DAV",
            type = SourceType.WEBDAV,
            baseUrl = "http://dav3.local:5005/dav",
            favoriteDirs = emptyList()
        )
        val servers = listOf(emby, dav1, dav2, davEmpty)

        // 当前活跃在 Emby 时，默认可选中首个 WebDAV，并允许用户手动切换到 dav-2
        assertEquals(
            "dav-1",
            WebDavSettingsTargetPolicy.resolveSelectedServerId(servers, activeServer = emby, currentSelectionId = null)
        )
        assertEquals(
            "dav-2",
            WebDavSettingsTargetPolicy.resolveSelectedServerId(servers, activeServer = emby, currentSelectionId = "dav-2")
        )
        // 当前选中 DAV 被删除时自动回落到活跃 DAV 或首个 DAV
        assertEquals(
            "dav-2",
            WebDavSettingsTargetPolicy.resolveSelectedServerId(servers, activeServer = dav2, currentSelectionId = "deleted-id")
        )

        // 整盘媒体库识别与扫库范围构建
        assertTrue(WebDavSettingsTargetPolicy.isWholeDavLibraryEnabled(dav1))
        assertFalse(WebDavSettingsTargetPolicy.isWholeDavLibraryEnabled(dav2))

        val scopesDav1 = WebDavSettingsTargetPolicy.buildScanScopeOptions(dav1)
        assertEquals(1, scopesDav1.size)
        assertEquals("/", scopesDav1[0].libraryId)
        assertEquals("整盘媒体库 (/)", scopesDav1[0].label)

        val scopesDav2 = WebDavSettingsTargetPolicy.buildScanScopeOptions(dav2)
        assertEquals(3, scopesDav2.size)
        assertEquals(WebDavRepository.AGGREGATED_LIBRARY_ID, scopesDav2[0].libraryId)
        assertEquals("/电影", scopesDav2[1].libraryId)
        assertEquals("/STRM/剧集", scopesDav2[2].libraryId)
        assertEquals("/STRM/剧集", WebDavSettingsTargetPolicy.resolveSelectedScopeId(scopesDav2, "/STRM/剧集"))
        assertEquals(
            WebDavRepository.AGGREGATED_LIBRARY_ID,
            WebDavSettingsTargetPolicy.resolveSelectedScopeId(scopesDav2, "/removed")
        )

        assertTrue(WebDavSettingsTargetPolicy.buildScanScopeOptions(davEmpty).isEmpty())
        assertNull(WebDavSettingsTargetPolicy.resolveSelectedScopeId(emptyList(), "/"))
    }

    @Test
    fun `WebDAV Movies and Shows destinations, SortDirection cache keys, and asc-desc multi-sort behave accurately`() {
        val allDests: List<AppDestination> = listOf(
            AppDestination.Home,
            AppDestination.Movies,
            AppDestination.Shows,
            AppDestination.Library("movies"),
            AppDestination.Library("shows"),
            AppDestination.WebDavFiles
        )
        assertEquals(allDests.size, allDests.map { it.routeKey() }.toSet().size)
        assertEquals("movies", AppDestination.Movies.routeKey())
        assertEquals("shows", AppDestination.Shows.routeKey())

        assertEquals(SortDirection.ASCENDING, SortDirection.defaultFor(MediaSortBy.NAME))
        assertEquals(SortDirection.DESCENDING, SortDirection.defaultFor(MediaSortBy.DATE_CREATED))
        assertEquals(SortDirection.DESCENDING, SortDirection.defaultFor(MediaSortBy.RATING))
        assertEquals(SortDirection.DESCENDING, SortDirection.defaultFor(MediaSortBy.YEAR))
        assertEquals(SortDirection.DESCENDING, SortDirection.defaultFor(MediaSortBy.DURATION))
        assertEquals(SortDirection.ASCENDING, SortDirection.DESCENDING.toggled())
        assertEquals(SortDirection.DESCENDING, SortDirection.ASCENDING.toggled())

        val descKey = CinemaSessionCacheManager.libraryCacheKey(
            libraryId = "__movies__",
            sortBy = MediaSortBy.RATING,
            searchQuery = "",
            viewMode = LibraryViewMode.ALL,
            sortDirection = SortDirection.DESCENDING
        )
        val ascKey = CinemaSessionCacheManager.libraryCacheKey(
            libraryId = "__movies__",
            sortBy = MediaSortBy.RATING,
            searchQuery = "",
            viewMode = LibraryViewMode.ALL,
            sortDirection = SortDirection.ASCENDING
        )
        assertNotEquals("Ascending and descending cache keys must stay isolated", descKey, ascKey)

        val a = sampleItem("a", "阿凡达", MediaType.MOVIE, runtimeTicks = 96_000_000_000L, played = true)
            .copy(year = 2009, rating = 8.8f)
        val b = sampleItem("b", "星际穿越", MediaType.MOVIE, runtimeTicks = 101_400_000_000L, played = false)
            .copy(year = 2014, rating = 9.4f)
        val c = sampleItem("c", "无评分短片", MediaType.MOVIE, runtimeTicks = 0L, played = false)
            .copy(year = null, rating = null)
        val items = listOf(a, b, c)

        // 评分：倒序 9.4 -> 8.8 -> null；正序 8.8 -> 9.4 -> null（缺省元数据始终垫底）
        assertEquals(
            listOf("b", "a", "c"),
            filterAndSortMediaItems(items, "", MediaSortBy.RATING, SortDirection.DESCENDING).map { it.id }
        )
        assertEquals(
            listOf("a", "b", "c"),
            filterAndSortMediaItems(items, "", MediaSortBy.RATING, SortDirection.ASCENDING).map { it.id }
        )

        // 年份：倒序 2014 -> 2009 -> null；正序 2009 -> 2014 -> null
        assertEquals(
            listOf("b", "a", "c"),
            filterAndSortMediaItems(items, "", MediaSortBy.YEAR, SortDirection.DESCENDING).map { it.id }
        )
        assertEquals(
            listOf("a", "b", "c"),
            filterAndSortMediaItems(items, "", MediaSortBy.YEAR, SortDirection.ASCENDING).map { it.id }
        )

        // 片长：倒序 169m -> 160m -> 0；正序 160m -> 169m -> 0
        assertEquals(
            listOf("b", "a", "c"),
            filterAndSortMediaItems(items, "", MediaSortBy.DURATION, SortDirection.DESCENDING).map { it.id }
        )
        assertEquals(
            listOf("a", "b", "c"),
            filterAndSortMediaItems(items, "", MediaSortBy.DURATION, SortDirection.ASCENDING).map { it.id }
        )

        // 已观看筛选
        val counts = WebDavLibraryFilterPolicy.computeCategoryCounts(items)
        assertEquals(1, counts[WebDavLibraryCategory.WATCHED])
        assertEquals(2, counts[WebDavLibraryCategory.UNWATCHED])
        assertEquals(
            listOf("a"),
            WebDavLibraryFilterPolicy.filterItems(items, WebDavLibraryCategory.WATCHED, null).map { it.id }
        )
    }

    // -------------------------------------------------------------------------
    // 10. Zero-Leak Emby 视图缓存脱敏、隐私锁详情清理、多盘进度同步与选季防拉回
    // -------------------------------------------------------------------------

    @Test
    fun `sanitizeEmbyLibrariesForDiskCache strips imageUrl to prevent server URL and api_key leakage`() {
        val raw = listOf(
            MediaLibrary(
                id = "lib-movies",
                name = "电影",
                collectionType = "movies",
                imageUrl = "https://private.emby.local:8920/emby/Items/lib-movies/Images/Primary?api_key=SECRET_TOKEN"
            ),
            MediaLibrary(
                id = "lib-tv",
                name = "剧集",
                collectionType = "tvshows",
                imageUrl = null
            )
        )

        val sanitized = sanitizeEmbyLibrariesForDiskCache(raw)
        assertEquals(2, sanitized.size)
        assertEquals("lib-movies", sanitized[0].id)
        assertEquals("电影", sanitized[0].name)
        assertEquals("movies", sanitized[0].collectionType)
        assertNull("Disk-cached MediaLibrary must never retain imageUrl with api_key", sanitized[0].imageUrl)
        assertNull(sanitized[1].imageUrl)
    }

    @Test
    fun `detail overlay cleanup detects collections, similar items, and focusedEpisodeId and clears all fields`() {
        val simItem = sampleItem("sim-1", "关联推荐影片")
        val colItem = sampleItem("col-1", "漫威合集", MediaType.FOLDER).copy(isCollection = true)
        val partItem = MediaPartItem(partNumber = 1, badgeLabel = "CD1", item = sampleItem("part-1", "影片 CD1"))

        assertFalse(shouldClearDetailOverlayState(CinemaUiState()))
        assertTrue(shouldClearDetailOverlayState(CinemaUiState(detailCollections = listOf(colItem))))
        assertTrue(shouldClearDetailOverlayState(CinemaUiState(detailSimilarItems = listOf(simItem))))
        assertTrue(shouldClearDetailOverlayState(CinemaUiState(focusedEpisodeId = "ep-9")))
        assertTrue(shouldClearDetailOverlayState(CinemaUiState(detailParts = listOf(partItem))))

        val dirtyState = CinemaUiState(
            detailParts = listOf(partItem),
            detailCollections = listOf(colItem),
            detailSimilarItems = listOf(simItem),
            activeCollection = colItem,
            collectionItems = listOf(simItem),
            isCollectionLoading = true,
            focusedEpisodeId = "ep-9",
            detailBackDepth = 2
        )
        val cleared = clearDetailOverlayFields(dirtyState)
        assertTrue(cleared.detailParts.isEmpty())
        assertTrue(cleared.detailCollections.isEmpty())
        assertTrue(cleared.detailSimilarItems.isEmpty())
        assertNull(cleared.activeCollection)
        assertTrue(cleared.collectionItems.isEmpty())
        assertFalse(cleared.isCollectionLoading)
        assertNull(cleared.focusedEpisodeId)
        assertEquals(0, cleared.detailBackDepth)

        // buildColdSwitchState 也必须一并清空所有详情叠加层隐私状态
        val targetServer = ServerConfig(
            id = "srv-public",
            name = "公开服务器",
            type = SourceType.EMBY,
            baseUrl = "http://192.168.1.10:8096"
        )
        val switched = ServerSwitchStatePolicy.buildColdSwitchState(
            current = dirtyState,
            allServers = listOf(targetServer),
            targetServer = targetServer
        )
        assertTrue(switched.detailParts.isEmpty())
        assertTrue(switched.detailCollections.isEmpty())
        assertTrue(switched.detailSimilarItems.isEmpty())
        assertNull(switched.activeCollection)
        assertTrue(switched.collectionItems.isEmpty())
        assertNull(switched.focusedEpisodeId)
        assertEquals(0, switched.detailBackDepth)
    }

    @Test
    fun `applyLocalPlaybackProgress refreshes multi-part detailParts, collectionItems, and detailSimilarItems`() {
        val cd1 = sampleItem("part-cd1", "指环王 CD1")
        val cd2 = sampleItem("part-cd2", "指环王 CD2")
        val sim = sampleItem("sim-1", "霍比特人")
        val initial = CinemaUiState(
            selectedItem = cd1,
            detailParts = listOf(
                MediaPartItem(1, "CD1", cd1),
                MediaPartItem(2, "CD2", cd2)
            ),
            collectionItems = listOf(cd2, sim),
            detailSimilarItems = listOf(cd2, sim)
        )

        val midPlayback = applyLocalPlaybackProgress(
            state = initial,
            itemId = "part-cd2",
            positionMs = 1_500_000L,
            durationMs = 7_200_000L,
            played = false
        )
        assertEquals(0L, midPlayback.detailParts[0].item.positionMs)
        assertEquals(1_500_000L, midPlayback.detailParts[1].item.positionMs)
        assertFalse(midPlayback.detailParts[1].item.played)
        assertEquals(1_500_000L, midPlayback.collectionItems.first { it.id == "part-cd2" }.positionMs)
        assertEquals(1_500_000L, midPlayback.detailSimilarItems.first { it.id == "part-cd2" }.positionMs)

        val completed = applyLocalPlaybackProgress(
            state = midPlayback,
            itemId = "part-cd2",
            positionMs = 7_100_000L,
            durationMs = 7_200_000L,
            played = true
        )
        assertTrue(completed.detailParts[1].item.played)
        assertEquals(0L, completed.detailParts[1].item.positionMs)
        assertTrue(completed.collectionItems.first { it.id == "part-cd2" }.played)
        assertTrue(completed.detailSimilarItems.first { it.id == "part-cd2" }.played)
    }

    @Test
    fun `resolveTargetSeasonId preserves user explicit season selection against late focus season`() {
        val seasons = listOf(
            Season("s1", "series-1", "第 1 季", 1),
            Season("s2", "series-1", "第 2 季", 2),
            Season("s3", "series-1", "第 3 季", 3)
        )

        // 用户未显式切季时：优先定位到目标聚焦季（例如从继续观看进入第 2 季）
        assertEquals(
            "s2",
            resolveTargetSeasonId(
                seasons = seasons,
                currentSelectedSeasonId = "s1",
                targetSeasonNumber = 2,
                userExplicitlySelectedSeason = false
            )
        )

        // 用户已显式选中有效季（第 3 季）时：延迟到达的 targetSeasonNumber=2 不得将其强行拉回
        assertEquals(
            "s3",
            resolveTargetSeasonId(
                seasons = seasons,
                currentSelectedSeasonId = "s3",
                targetSeasonNumber = 2,
                userExplicitlySelectedSeason = true
            )
        )

        // 若旧选中季已不在有效列表中，则安全回落到目标季或首季
        assertEquals(
            "s2",
            resolveTargetSeasonId(
                seasons = seasons,
                currentSelectedSeasonId = "s-stale",
                targetSeasonNumber = 2,
                userExplicitlySelectedSeason = true
            )
        )
    }

    // -------------------------------------------------------------------------
    // 11. ServerSessionCache LRU 容量上限与首页三书架就地进度同步（零冗余分配）
    // -------------------------------------------------------------------------

    @Test
    fun `ServerSessionCache enforces LRU size bounds for library pages, details, and webDavDirCache`() {
        val cache = CinemaSessionCacheManager().forServer("srv-lru")

        // 1) itemsByLibrary LRU bound (max 48)
        for (i in 1..60) {
            cache.putLibraryPage(
                libraryId = "lib-$i",
                sortBy = MediaSortBy.DATE_CREATED,
                searchQuery = "",
                items = listOf(sampleItem("m-$i", "影片 $i")),
                totalCount = 1,
                loadedAtMs = i.toLong()
            )
            // Touch lib-1 right before it would be evicted so LRU keeps it alive
            if (i == 40) {
                assertNotNull(cache.getLibraryPage("lib-1", MediaSortBy.DATE_CREATED, ""))
            }
        }
        assertEquals(com.spatialmedia.ui.state.ServerSessionCache.MAX_CACHED_LIBRARY_PAGES, cache.itemsByLibrary.size)
        assertNotNull("Recently accessed lib-1 should survive LRU eviction", cache.getLibraryPage("lib-1", MediaSortBy.DATE_CREATED, ""))
        assertNull("Oldest untouched lib-2 should be evicted", cache.getLibraryPage("lib-2", MediaSortBy.DATE_CREATED, ""))

        // 2) detailByItemId LRU bound (max 160) also cleans detailLoadedAtByItemId
        for (i in 1..180) {
            cache.putDetail(sampleItem("d-$i", "详情 $i"), loadedAtMs = 1_000L + i)
        }
        assertEquals(com.spatialmedia.ui.state.ServerSessionCache.MAX_CACHED_DETAILS, cache.detailByItemId.size)
        assertEquals(com.spatialmedia.ui.state.ServerSessionCache.MAX_CACHED_DETAILS, cache.detailLoadedAtByItemId.size)
        assertNull(cache.getDetail("d-1"))
        assertNotNull(cache.getDetail("d-180"))

        // 3) webDavDirCache LRU bound (max 80)
        for (i in 1..95) {
            cache.putWebDavDirectory("/dir-$i", listOf(WebDavResource(path = "/dir-$i/a.mkv", isDirectory = false)))
        }
        assertEquals(com.spatialmedia.ui.state.ServerSessionCache.MAX_CACHED_WEBDAV_DIRS, cache.webDavDirCache.size)
        assertNull(cache.getWebDavDirectory("/dir-1"))
        assertNotNull(cache.getWebDavDirectory("/dir-95"))
    }

    @Test
    fun `homeRandomPicks, homeLatestMovies, and homeLatestShows sync in place without reallocating unrelated lists`() {
        val cache = CinemaSessionCacheManager().forServer("srv-home-sync")
        val pick = sampleItem("pick-1", "随机推荐片")
        val movie = sampleItem("mov-1", "最新电影")
        val show = sampleItem("show-1", "最新剧集", MediaType.SERIES)

        val picksList = listOf(pick)
        val moviesList = listOf(movie)
        val showsList = listOf(show)
        cache.homeRandomPicks = picksList
        cache.homeLatestMovies = moviesList
        cache.homeLatestShows = showsList

        // Updating movie only patches homeLatestMovies; unrelated shelves retain exact list reference
        cache.updatePlaybackProgressLocally("mov-1", positionMs = 900_000L, durationMs = 7_200_000L, played = false)
        assertEquals(900_000L, cache.homeLatestMovies.single().positionMs)
        assertSame(picksList, cache.homeRandomPicks)
        assertSame(showsList, cache.homeLatestShows)

        // updateItemInPlace patches matching home shelf and leaves unrelated shelves untouched
        cache.updateItemInPlace(pick.copy(primaryImageUrl = "https://img.example/pick.jpg"))
        assertEquals("https://img.example/pick.jpg", cache.homeRandomPicks.single().primaryImageUrl)
        assertSame(showsList, cache.homeLatestShows)

        // applyLocalPlaybackProgress on CinemaUiState behaves identically
        val uiState = CinemaUiState(
            homeRandomPicks = picksList,
            homeLatestMovies = moviesList,
            homeLatestShows = showsList
        )
        val patchedState = applyLocalPlaybackProgress(
            state = uiState,
            itemId = "pick-1",
            positionMs = 1_200_000L,
            durationMs = 7_200_000L,
            played = false
        )
        assertEquals(1_200_000L, patchedState.homeRandomPicks.single().positionMs)
        assertSame(moviesList, patchedState.homeLatestMovies)
        assertSame(showsList, patchedState.homeLatestShows)
    }

    @Test
    fun `invalidateAfterWebDavCatalogChange clears affected library pages, virtual shelves, details, episodes, and dir cache while preserving scroll anchors`() {
        val cache = CinemaSessionCacheManager().forServer("srv-webdav-sync")
        val virtualIds = setOf("__movies__", "__shows__", "__search_all__")

        cache.putLibraryPage(WebDavRepository.AGGREGATED_LIBRARY_ID, MediaSortBy.DATE_CREATED, "", listOf(sampleItem("a", "A")), 1, 100L)
        cache.putLibraryPage("/Movies", MediaSortBy.DATE_CREATED, "", listOf(sampleItem("a", "A")), 1, 100L)
        cache.putLibraryPage("/Anime", MediaSortBy.DATE_CREATED, "", listOf(sampleItem("b", "B")), 1, 100L)
        cache.putLibraryPage("__movies__", MediaSortBy.DATE_CREATED, "", listOf(sampleItem("a", "A")), 1, 100L)
        cache.putLibraryPage("__shows__", MediaSortBy.DATE_CREATED, "", listOf(sampleItem("s", "S", MediaType.SERIES)), 1, 100L)
        cache.putDetail(sampleItem("a", "A"))
        cache.putSeasons("s", listOf(Season("s1", "s", "第 1 季", 1, episodeCount = 1)))
        cache.putEpisodes("s", "s1", listOf(sampleEpisode("e1", "s", "s1", 1)))
        cache.putWebDavDirectory("/Movies", listOf(WebDavResource("/Movies/A.mkv", isDirectory = false)))
        val anchor = ScrollAnchor(firstVisibleItemIndex = 10, firstVisibleItemScrollOffset = 50)
        cache.saveScrollAnchor(AppDestination.Library("/Movies").routeKey(), anchor)

        // 单库 /Movies 扫描完成：清空 /Movies、聚合库、虚拟电影/剧集库、详情、分季/单集与目录浏览缓存，但保留无关库 /Anime 与滚动锚点
        cache.invalidateAfterWebDavCatalogChange("/Movies", virtualIds)
        assertNull(cache.getLibraryPage("/Movies", MediaSortBy.DATE_CREATED, ""))
        assertNull(cache.getLibraryPage(WebDavRepository.AGGREGATED_LIBRARY_ID, MediaSortBy.DATE_CREATED, ""))
        assertNull(cache.getLibraryPage("__movies__", MediaSortBy.DATE_CREATED, ""))
        assertNull(cache.getLibraryPage("__shows__", MediaSortBy.DATE_CREATED, ""))
        assertNotNull("无关收藏库分页缓存应保留", cache.getLibraryPage("/Anime", MediaSortBy.DATE_CREATED, ""))
        assertNull(cache.getDetail("a"))
        assertNull(cache.getSeasons("s"))
        assertNull(cache.getEpisodes("s", "s1"))
        assertNull(cache.getWebDavDirectory("/Movies"))
        assertEquals(anchor, cache.getScrollAnchor(AppDestination.Library("/Movies").routeKey()))

        // 聚合扫描完成：清空全部列表分页缓存
        cache.invalidateAfterWebDavCatalogChange(WebDavRepository.AGGREGATED_LIBRARY_ID, virtualIds)
        assertNull(cache.getLibraryPage("/Anime", MediaSortBy.DATE_CREATED, ""))
    }
}
