package com.spatialmedia.ui.state

import android.app.Application
import android.view.Surface
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.spatialmedia.BuildConfig
import com.spatialmedia.SpatialCinemaApp
import com.spatialmedia.data.HomePageSnapshot
import com.spatialmedia.data.HomePageSnapshotStore
import com.spatialmedia.data.emby.EmbyApiException
import com.spatialmedia.data.emby.EmbyRepository
import com.spatialmedia.data.scraper.AiClientConfig
import com.spatialmedia.data.scraper.AiMetadataFallbackClient
import com.spatialmedia.data.scraper.AiTokenBudgetState
import com.spatialmedia.data.scraper.HybridScraperEngine
import com.spatialmedia.data.scraper.MetadataSource
import com.spatialmedia.data.scraper.ScrapeActivityEntry
import com.spatialmedia.data.scraper.ScrapeItemResult
import com.spatialmedia.data.scraper.ScrapePhase
import com.spatialmedia.data.scraper.ScrapeProgress
import com.spatialmedia.data.scraper.TmdbApiClient
import com.spatialmedia.data.security.EncryptedConfigStore
import com.spatialmedia.data.security.EncryptedPrefsStorage
import com.spatialmedia.data.security.LanConfigServer
import com.spatialmedia.data.security.RedactingDiagnosticLogger
import com.spatialmedia.data.voice.DoubaoAsrConfig
import com.spatialmedia.data.voice.DoubaoVoiceSearchClient
import com.spatialmedia.data.webdav.FileWebDavCatalogCache
import com.spatialmedia.data.webdav.WebDavCatalogCache
import com.spatialmedia.data.webdav.WebDavLocalAssetMatcher
import com.spatialmedia.data.webdav.WebDavPathUtils
import com.spatialmedia.data.webdav.WebDavRepository
import com.spatialmedia.data.webdav.WebDavResource
import com.spatialmedia.data.webdav.WebDavScanProgress
import com.spatialmedia.domain.AppConfigStore
import com.spatialmedia.domain.AppSecretsConfig
import com.spatialmedia.domain.CinemaDisplayConfig
import com.spatialmedia.domain.ControllerAntiDriftConfig
import com.spatialmedia.domain.DiagnosticLogger
import com.spatialmedia.domain.EmbyFolderCrumb
import com.spatialmedia.domain.EnvironmentMode
import com.spatialmedia.domain.Episode
import com.spatialmedia.domain.EpisodeViewMode
import com.spatialmedia.domain.LibraryLatestShelf
import com.spatialmedia.domain.LibraryViewMode
import com.spatialmedia.domain.MediaItem
import com.spatialmedia.domain.MediaLibrary
import com.spatialmedia.domain.MediaPartHelper
import com.spatialmedia.domain.MediaPartItem
import com.spatialmedia.domain.MediaRepository
import com.spatialmedia.domain.MediaSortBy
import com.spatialmedia.domain.MediaType
import com.spatialmedia.domain.MicroScrubState
import com.spatialmedia.domain.PaginatedItems
import com.spatialmedia.domain.PlaybackQueueEntry
import com.spatialmedia.domain.PlaybackSpec
import com.spatialmedia.domain.PosterCardAspect
import com.spatialmedia.domain.PrivacyLockHelper
import com.spatialmedia.domain.Season
import com.spatialmedia.domain.ServerAddressHelper
import com.spatialmedia.domain.ServerConfig
import com.spatialmedia.domain.ServerConnectionStatus
import com.spatialmedia.domain.SortDirection
import com.spatialmedia.domain.SourceType
import com.spatialmedia.domain.VideoAspectOverride
import com.spatialmedia.domain.VideoFormatSpec
import com.spatialmedia.domain.VideoProjection
import com.spatialmedia.domain.VoiceSearchPhase
import com.spatialmedia.domain.VoiceSearchUiState
import com.spatialmedia.domain.StereoLayout
import com.spatialmedia.domain.SubtitleTuningConfig
import com.spatialmedia.domain.VideoColorConfig
import com.spatialmedia.domain.VrAutofocusConfig
import com.spatialmedia.domain.VrAutofocusStrength
import com.spatialmedia.domain.VrStereoRuntimeSnapshot
import com.spatialmedia.domain.WebDavBrowseLayout
import com.spatialmedia.domain.WebDavEntryPreview
import com.spatialmedia.domain.WebDavLibraryCategory
import com.spatialmedia.domain.WebDavScanPolicy
import com.spatialmedia.player.DetectedVideoColorInfo
import com.spatialmedia.player.FolderFormatPreferenceStore
import com.spatialmedia.player.PlayerUiState
import com.spatialmedia.player.SpatialPlaybackEngine
import com.spatialmedia.player.VideoProjectionDetector
import io.github.peerless2012.ass.media.AssHandler
import com.spatialmedia.spatial.ControllerDriftFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.random.Random

enum class PlayerHudDrawer {
    NONE,
    TRACKS,
    DISPLAY,
    EPISODES
}

data class CinemaUiState(
    val environmentMode: EnvironmentMode = EnvironmentMode.MR_PASSTHROUGH,
    val servers: List<ServerConfig> = emptyList(),
    val activeServer: ServerConfig? = null,
    val serverConnectionStatus: ServerConnectionStatus = ServerConnectionStatus.IDLE,
    val serverConnectionError: String? = null,
    val libraries: List<MediaLibrary> = emptyList(),
    val selectedLibraryId: String? = null,
    val continueWatching: List<MediaItem> = emptyList(),
    val items: List<MediaItem> = emptyList(),
    val searchQuery: String = "",
    val sortBy: MediaSortBy = MediaSortBy.DATE_CREATED,
    val sortDirection: SortDirection = SortDirection.DESCENDING,
    val isLoading: Boolean = false,
    val isHomeShelvesLoading: Boolean = false,
    val statusMessage: String? = null,
    val selectedItem: MediaItem? = null,
    val detailParts: List<MediaPartItem> = emptyList(),
    val detailCollections: List<MediaItem> = emptyList(),
    val detailSimilarItems: List<MediaItem> = emptyList(),
    val activeCollection: MediaItem? = null,
    val collectionItems: List<MediaItem> = emptyList(),
    val isCollectionLoading: Boolean = false,
    val detailBackDepth: Int = 0,
    val seasons: List<Season> = emptyList(),
    val selectedSeasonId: String? = null,
    val episodes: List<Episode> = emptyList(),
    val activeEpisodeId: String? = null,
    val focusedEpisodeId: String? = null,
    val showSettings: Boolean = false,
    val localSubnetPrefix: String = "192.168.1.",
    val serverFormNotice: String? = null,
    val serverFormIsError: Boolean = false,
    val isTestingServer: Boolean = false,
    val lanServerUrl: String? = null,
    val redactedLogPreview: String? = null,
    val tmdbApiKey: String = "",
    val aiBaseUrl: String = "",
    val aiModel: String = "",
    val aiApiKey: String = "",
    val volcAsrAppId: String = "",
    val volcAsrAccessToken: String = "",
    val volcAsrResourceId: String = AppSecretsConfig.DEFAULT_VOLC_ASR_RESOURCE_ID,
    val voiceAsrNotice: String? = null,
    val isTestingVoiceAsr: Boolean = false,
    val voiceSearch: VoiceSearchUiState = VoiceSearchUiState(),
    val scrapeProgress: ScrapeProgress? = null,
    val aiTokenBudget: AiTokenBudgetState? = null,
    val scraperNotice: String? = null,
    val isRematchingItem: Boolean = false,
    val showWebDavBrowser: Boolean = false,
    val webDavCurrentDir: String = "/",
    val webDavDirEntries: List<WebDavResource> = emptyList(),
    val webDavDirLoading: Boolean = false,
    val webDavDirError: String? = null,
    val screenDistanceMeters: Float = DEFAULT_SCREEN_DISTANCE_METERS,
    val screenScale: Float = DEFAULT_SCREEN_SCALE,
    val screenYawDeg: Float = 0f,
    val screenPitchDeg: Float = 0f,
    val isDraggingScreen: Boolean = false,
    val browserDistanceMeters: Float = DEFAULT_BROWSER_DISTANCE_METERS,
    val browserScale: Float = DEFAULT_BROWSER_SCALE,
    val browserYawDeg: Float = 0f,
    val browserPitchDeg: Float = 0f,
    val subtitleScale: Float = DEFAULT_SUBTITLE_SCALE,
    val subtitleFontSizeSp: Float = DEFAULT_SUBTITLE_FONT_SP,
    val subtitleBgAlpha: Float = DEFAULT_SUBTITLE_BG_ALPHA,
    val videoColorConfig: VideoColorConfig = VideoColorConfig(),
    val vrAutofocusConfig: VrAutofocusConfig = VrAutofocusConfig(),
    val vrStereoCompareOriginal: Boolean = false,
    val vrStereoRuntimeSnapshot: VrStereoRuntimeSnapshot = VrStereoRuntimeSnapshot(),
    val playerHudVisible: Boolean = true,
    val playerHudDrawer: PlayerHudDrawer = PlayerHudDrawer.NONE,
    val playerHudLocked: Boolean = false,
    val playerQuickFeedback: String? = null,
    val recenterTrigger: Long = 0L,
    val destination: AppDestination = AppDestination.Home,
    val totalItemsCount: Int = 0,
    val hasMoreItems: Boolean = false,
    val isLoadingMore: Boolean = false,
    val isDetailLoading: Boolean = false,
    val scrollPositions: Map<String, ScrollAnchor> = emptyMap(),
    val activeTaskBanner: LibraryTaskBanner? = null,
    val subtitleDistanceMeters: Float = DEFAULT_SUBTITLE_DISTANCE_METERS,
    val subtitleVerticalOffsetDeg: Float = DEFAULT_SUBTITLE_PITCH_OFFSET_DEG,
    val nextEpisodeCountdownSec: Int? = null,
    val nextEpisodeCandidate: Episode? = null,
    val latestShelves: List<LibraryLatestShelf> = emptyList(),
    val homeRandomPicks: List<MediaItem> = emptyList(),
    val homeLatestMovies: List<MediaItem> = emptyList(),
    val homeLatestShows: List<MediaItem> = emptyList(),
    val libraryViewMode: LibraryViewMode = LibraryViewMode.ALL,
    val embyFolderStack: List<EmbyFolderCrumb> = emptyList(),
    val episodeViewMode: EpisodeViewMode = EpisodeViewMode.GRID,
    val playbackQueue: List<PlaybackQueueEntry> = emptyList(),
    val playbackQueueIndex: Int = -1,
    val autoPlayNextEnabled: Boolean = true,
    val nextQueueCandidate: PlaybackQueueEntry? = null,
    val webDavLastScanEpochMs: Long = 0L,
    val webDavLastScanByServerId: Map<String, Long> = emptyMap(),
    val webDavCategoryFilter: WebDavLibraryCategory = WebDavLibraryCategory.ALL,
    val webDavGenreFilter: String? = null,
    val webDavBrowseLayout: WebDavBrowseLayout = WebDavBrowseLayout.LIST,
    val webDavEntryPreviews: Map<String, WebDavEntryPreview> = emptyMap(),
    val scrapeActivityLog: List<ScrapeActivityEntry> = emptyList(),
    val showScrapeDetailSheet: Boolean = false,
    val microScrubState: MicroScrubState = MicroScrubState(),
    val hasPrivacyPin: Boolean = false,
    val isPrivacyUnlocked: Boolean = false,
    val showPinUnlockModal: Boolean = false,
    val pendingLockedServerId: String? = null,
    val pinUnlockError: String? = null,
    val controllerAntiDrift: ControllerAntiDriftConfig = ControllerAntiDriftConfig(),
    val isHandTrackingActive: Boolean = false,
    val handMicrogesturesEnabled: Boolean = true,
    val hideControllersDuringPlayback: Boolean = false,
    val embyPosterAspect: PosterCardAspect = PosterCardAspect.PORTRAIT
) {
    companion object {
        const val MAX_SCRAPE_ACTIVITY_LOG_SIZE = 80
        const val MIN_SCREEN_DISTANCE_METERS = CinemaDisplayConfig.MIN_SCREEN_DISTANCE_METERS
        const val MAX_SCREEN_DISTANCE_METERS = CinemaDisplayConfig.MAX_SCREEN_DISTANCE_METERS
        const val DEFAULT_SCREEN_DISTANCE_METERS = CinemaDisplayConfig.DEFAULT_SCREEN_DISTANCE_METERS

        const val MIN_SCREEN_SCALE = CinemaDisplayConfig.MIN_SCREEN_SCALE
        const val MAX_SCREEN_SCALE = CinemaDisplayConfig.MAX_SCREEN_SCALE
        const val DEFAULT_SCREEN_SCALE = CinemaDisplayConfig.DEFAULT_SCREEN_SCALE

        const val MIN_BROWSER_DISTANCE_METERS = CinemaDisplayConfig.MIN_BROWSER_DISTANCE_METERS
        const val MAX_BROWSER_DISTANCE_METERS = CinemaDisplayConfig.MAX_BROWSER_DISTANCE_METERS
        const val DEFAULT_BROWSER_DISTANCE_METERS = CinemaDisplayConfig.DEFAULT_BROWSER_DISTANCE_METERS

        const val MIN_BROWSER_SCALE = CinemaDisplayConfig.MIN_BROWSER_SCALE
        const val MAX_BROWSER_SCALE = CinemaDisplayConfig.MAX_BROWSER_SCALE
        const val DEFAULT_BROWSER_SCALE = CinemaDisplayConfig.DEFAULT_BROWSER_SCALE

        const val MIN_SUBTITLE_SCALE = SubtitleTuningConfig.MIN_SCALE_FACTOR
        const val MAX_SUBTITLE_SCALE = SubtitleTuningConfig.MAX_SCALE_FACTOR
        const val DEFAULT_SUBTITLE_SCALE = SubtitleTuningConfig.DEFAULT_SCALE_FACTOR

        const val MIN_SUBTITLE_FONT_SP = SubtitleTuningConfig.MIN_FONT_SP
        const val MAX_SUBTITLE_FONT_SP = SubtitleTuningConfig.MAX_FONT_SP
        const val DEFAULT_SUBTITLE_FONT_SP = SubtitleTuningConfig.DEFAULT_FONT_SP

        const val DEFAULT_SUBTITLE_BG_ALPHA = SubtitleTuningConfig.DEFAULT_BG_ALPHA

        const val MIN_SUBTITLE_DISTANCE_METERS = SubtitleTuningConfig.MIN_DISTANCE_METERS
        const val MAX_SUBTITLE_DISTANCE_METERS = SubtitleTuningConfig.MAX_DISTANCE_METERS
        const val DEFAULT_SUBTITLE_DISTANCE_METERS = SubtitleTuningConfig.DEFAULT_DISTANCE_METERS

        const val MIN_SUBTITLE_PITCH_OFFSET_DEG = SubtitleTuningConfig.MIN_VERTICAL_OFFSET_DEG
        const val MAX_SUBTITLE_PITCH_OFFSET_DEG = SubtitleTuningConfig.MAX_VERTICAL_OFFSET_DEG
        const val DEFAULT_SUBTITLE_PITCH_OFFSET_DEG = SubtitleTuningConfig.DEFAULT_VERTICAL_OFFSET_DEG

        fun scrollPositionKey(serverId: String?, routeKey: String): String {
            val cleanRoute = routeKey.trim()
            val cleanServer = serverId?.trim().orEmpty()
            return when {
                cleanServer.isEmpty() -> cleanRoute
                cleanRoute.startsWith("$cleanServer:") -> cleanRoute
                else -> "$cleanServer:$cleanRoute"
            }
        }

        fun scrollPositionKey(serverId: String?, destination: AppDestination): String =
            scrollPositionKey(serverId, destination.routeKey())
    }
}

/**
 * 单个 `(libraryId, viewMode, folderId, sortBy, searchQuery)` 组合的内存分页缓存快照。
 */
data class CachedLibraryPage(
    val libraryId: String,
    val items: List<MediaItem>,
    val totalCount: Int,
    val sortBy: MediaSortBy,
    val searchQuery: String,
    val loadedAtMs: Long,
    val viewMode: LibraryViewMode = LibraryViewMode.ALL,
    val folderId: String? = null,
    val sortDirection: SortDirection = SortDirection.defaultFor(sortBy)
) {
    val hasMore: Boolean
        get() = items.size < totalCount
}

/**
 * 按服务器维度隔离的会话内存缓存：
 * - 切库、切视图、切目录、切服、进退详情、开关视频均 0ms 瞬时恢复，绝不清空侧栏或重置列表滚动位置。
 * - 全部读写操作均加内置锁保护，兼容主线程 UI 读取与 IO 线程流式扫描/刮削实时写入。
 */
class ServerSessionCache(
    val serverId: String
) {
    private val lock = Any()

    var libraries: List<MediaLibrary> = emptyList()
        get() = synchronized(lock) { field }
        set(value) = synchronized(lock) { field = value }

    var continueWatching: List<MediaItem> = emptyList()
        get() = synchronized(lock) { field }
        set(value) = synchronized(lock) { field = value }

    var latestShelves: List<LibraryLatestShelf> = emptyList()
        get() = synchronized(lock) { field }
        set(value) = synchronized(lock) { field = value }

    var homeRandomPicks: List<MediaItem> = emptyList()
        get() = synchronized(lock) { field }
        set(value) = synchronized(lock) { field = value }

    var homeLatestMovies: List<MediaItem> = emptyList()
        get() = synchronized(lock) { field }
        set(value) = synchronized(lock) { field = value }

    var homeLatestShows: List<MediaItem> = emptyList()
        get() = synchronized(lock) { field }
        set(value) = synchronized(lock) { field = value }

    var lastDestination: AppDestination? = null
        get() = synchronized(lock) { field }
        set(value) = synchronized(lock) { field = value }

    var lastSelectedLibraryId: String? = null
        get() = synchronized(lock) { field }
        set(value) = synchronized(lock) { field = value }

    var lastLibraryViewMode: LibraryViewMode = LibraryViewMode.ALL
        get() = synchronized(lock) { field }
        set(value) = synchronized(lock) { field = value }

    var embyFolderStack: List<EmbyFolderCrumb> = emptyList()
        get() = synchronized(lock) { field }
        set(value) = synchronized(lock) { field = value }

    var lastSortBy: MediaSortBy = MediaSortBy.DATE_CREATED
        get() = synchronized(lock) { field }
        set(value) = synchronized(lock) { field = value }

    var lastSortDirection: SortDirection = SortDirection.DESCENDING
        get() = synchronized(lock) { field }
        set(value) = synchronized(lock) { field = value }

    var lastSearchQuery: String = ""
        get() = synchronized(lock) { field }
        set(value) = synchronized(lock) { field = value }

    var webDavCurrentDir: String = "/"
        get() = synchronized(lock) { field }
        set(value) = synchronized(lock) { field = value }

    var webDavLastScanEpochMs: Long = 0L
        get() = synchronized(lock) { field }
        set(value) = synchronized(lock) { field = value }

    var catalogLoadedAtMs: Long = 0L
        get() = synchronized(lock) { field }
        set(value) = synchronized(lock) { field = value }

    val itemsByLibrary: MutableMap<String, CachedLibraryPage> =
        object : LinkedHashMap<String, CachedLibraryPage>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedLibraryPage>?): Boolean =
                size > MAX_CACHED_LIBRARY_PAGES
        }
    val detailByItemId: MutableMap<String, MediaItem> =
        object : LinkedHashMap<String, MediaItem>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MediaItem>?): Boolean {
                if (size > MAX_CACHED_DETAILS) {
                    eldest?.key?.let { detailLoadedAtByItemId.remove(it) }
                    return true
                }
                return false
            }
        }
    val seasonsBySeriesId: MutableMap<String, List<Season>> = LinkedHashMap()
    val episodesBySeasonKey: MutableMap<String, List<Episode>> = LinkedHashMap()
    val episodesLoadedAtBySeason: MutableMap<Pair<String, String>, Long> = LinkedHashMap()
    val detailLoadedAtByItemId: MutableMap<String, Long> = LinkedHashMap()
    val webDavDirCache: MutableMap<String, List<WebDavResource>> =
        object : LinkedHashMap<String, List<WebDavResource>>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<WebDavResource>>?): Boolean =
                size > MAX_CACHED_WEBDAV_DIRS
        }
    val scrollPositions: MutableMap<String, ScrollAnchor> = LinkedHashMap()
    private val indexedWebDavLibraries: MutableSet<String> = HashSet()

    val hasCatalogSnapshot: Boolean
        get() = synchronized(lock) {
            catalogLoadedAtMs > 0L ||
                libraries.isNotEmpty() ||
                itemsByLibrary.isNotEmpty() ||
                webDavDirCache.isNotEmpty() ||
                latestShelves.isNotEmpty()
        }

    fun getLibraryPage(
        libraryId: String,
        sortBy: MediaSortBy,
        searchQuery: String,
        viewMode: LibraryViewMode = LibraryViewMode.ALL,
        folderId: String? = null,
        sortDirection: SortDirection = SortDirection.defaultFor(sortBy)
    ): CachedLibraryPage? = synchronized(lock) {
        itemsByLibrary[CinemaSessionCacheManager.libraryCacheKey(libraryId, sortBy, searchQuery, viewMode, folderId, sortDirection)]
    }

    fun putLibraryPage(
        libraryId: String,
        sortBy: MediaSortBy,
        searchQuery: String,
        items: List<MediaItem>,
        totalCount: Int,
        loadedAtMs: Long,
        viewMode: LibraryViewMode = LibraryViewMode.ALL,
        folderId: String? = null,
        sortDirection: SortDirection = SortDirection.defaultFor(sortBy)
    ): CachedLibraryPage = synchronized(lock) {
        val deduped = deduplicateItems(items)
        val safeTotal = maxOf(totalCount, deduped.size)
        val effectiveFolderId = if (viewMode == LibraryViewMode.FOLDERS) folderId else null
        val page = CachedLibraryPage(
            libraryId = libraryId,
            items = deduped,
            totalCount = safeTotal,
            sortBy = sortBy,
            searchQuery = searchQuery,
            loadedAtMs = loadedAtMs,
            viewMode = viewMode,
            folderId = effectiveFolderId,
            sortDirection = sortDirection
        )
        itemsByLibrary[CinemaSessionCacheManager.libraryCacheKey(libraryId, sortBy, searchQuery, viewMode, effectiveFolderId, sortDirection)] = page
        page
    }

    fun appendLibraryPage(
        libraryId: String,
        sortBy: MediaSortBy,
        searchQuery: String,
        nextItems: List<MediaItem>,
        totalCount: Int,
        loadedAtMs: Long,
        viewMode: LibraryViewMode = LibraryViewMode.ALL,
        folderId: String? = null,
        sortDirection: SortDirection = SortDirection.defaultFor(sortBy)
    ): CachedLibraryPage = synchronized(lock) {
        val effectiveFolderId = if (viewMode == LibraryViewMode.FOLDERS) folderId else null
        val key = CinemaSessionCacheManager.libraryCacheKey(libraryId, sortBy, searchQuery, viewMode, effectiveFolderId, sortDirection)
        val existing = itemsByLibrary[key]?.items.orEmpty()
        val merged = deduplicateItems(existing + nextItems)
        val safeTotal = maxOf(totalCount, merged.size)
        val page = CachedLibraryPage(
            libraryId = libraryId,
            items = merged,
            totalCount = safeTotal,
            sortBy = sortBy,
            searchQuery = searchQuery,
            loadedAtMs = loadedAtMs,
            viewMode = viewMode,
            folderId = effectiveFolderId,
            sortDirection = sortDirection
        )
        itemsByLibrary[key] = page
        page
    }

    fun clearLibraryPages(libraryId: String) = synchronized(lock) {
        val prefix = "$libraryId|"
        itemsByLibrary.keys.removeAll { it.startsWith(prefix) }
        indexedWebDavLibraries.remove(libraryId)
    }

    fun clearMediaCatalogCaches() = synchronized(lock) {
        itemsByLibrary.clear()
        detailByItemId.clear()
        detailLoadedAtByItemId.clear()
        seasonsBySeriesId.clear()
        episodesBySeasonKey.clear()
        episodesLoadedAtBySeason.clear()
        webDavDirCache.clear()
        indexedWebDavLibraries.clear()
        latestShelves = emptyList()
        homeRandomPicks = emptyList()
        homeLatestMovies = emptyList()
        homeLatestShows = emptyList()
        webDavLastScanEpochMs = 0L
    }

    fun markWebDavLibraryIndexed(libraryId: String) = synchronized(lock) {
        indexedWebDavLibraries.add(libraryId)
    }

    fun isWebDavLibraryIndexed(libraryId: String): Boolean = synchronized(lock) {
        libraryId in indexedWebDavLibraries
    }

    fun getWebDavDirectory(path: String): List<WebDavResource>? = synchronized(lock) {
        webDavDirCache[path]
    }

    fun putWebDavDirectory(path: String, entries: List<WebDavResource>) = synchronized(lock) {
        webDavDirCache[path] = entries
    }

    fun getDetail(itemId: String): MediaItem? = synchronized(lock) {
        detailByItemId[itemId]
    }

    fun putDetail(item: MediaItem, loadedAtMs: Long = System.currentTimeMillis()) = synchronized(lock) {
        detailByItemId[item.id] = item
        detailLoadedAtByItemId[item.id] = loadedAtMs
    }

    fun isDetailFresh(
        itemId: String,
        ttlMs: Long = EMBY_EPISODE_CACHE_TTL_MS,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean = synchronized(lock) {
        val loadedAt = detailLoadedAtByItemId[itemId] ?: return false
        itemId in detailByItemId && (nowMs - loadedAt) in 0L until ttlMs
    }

    fun getSeasons(seriesId: String): List<Season>? = synchronized(lock) {
        seasonsBySeriesId[seriesId]
    }

    fun putSeasons(seriesId: String, seasons: List<Season>) = synchronized(lock) {
        seasonsBySeriesId[seriesId] = seasons
    }

    fun getEpisodes(seriesId: String, seasonId: String): List<Episode>? = synchronized(lock) {
        episodesBySeasonKey[CinemaSessionCacheManager.seasonCacheKey(seriesId, seasonId)]
    }

    fun putEpisodes(
        seriesId: String,
        seasonId: String,
        episodes: List<Episode>,
        loadedAtMs: Long = System.currentTimeMillis()
    ) = synchronized(lock) {
        episodesBySeasonKey[CinemaSessionCacheManager.seasonCacheKey(seriesId, seasonId)] = episodes
        episodesLoadedAtBySeason[seriesId to seasonId] = loadedAtMs
    }

    fun isEpisodesFresh(
        seriesId: String,
        seasonId: String,
        ttlMs: Long = EMBY_EPISODE_CACHE_TTL_MS,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean = synchronized(lock) {
        val key = CinemaSessionCacheManager.seasonCacheKey(seriesId, seasonId)
        val loadedAt = episodesLoadedAtBySeason[seriesId to seasonId] ?: return false
        key in episodesBySeasonKey && (nowMs - loadedAt) in 0L until ttlMs
    }

    fun invalidateSeriesEpisodes(seriesId: String) = synchronized(lock) {
        seasonsBySeriesId.remove(seriesId)
        val prefix = "$seriesId:"
        episodesBySeasonKey.keys.removeAll { it.startsWith(prefix) }
        episodesLoadedAtBySeason.keys.removeAll { it.first == seriesId }
    }

    fun saveScrollAnchor(routeKey: String, anchor: ScrollAnchor): String = synchronized(lock) {
        val fullKey = CinemaUiState.scrollPositionKey(serverId, routeKey)
        scrollPositions[fullKey] = anchor
        fullKey
    }

    fun getScrollAnchor(routeKey: String): ScrollAnchor? = synchronized(lock) {
        scrollPositions[CinemaUiState.scrollPositionKey(serverId, routeKey)]
    }

    fun snapshotScrollPositions(): Map<String, ScrollAnchor> = synchronized(lock) {
        LinkedHashMap(scrollPositions)
    }

    /**
     * 就地更新全部缓存副本中的单个影片（如刮削命中海报、TMDB 纠偏或加载详情后），不触发整库重载。
     */
    fun updateItemInPlace(updated: MediaItem) = synchronized(lock) {
        detailByItemId[updated.id] = updated
        if (continueWatching.any { it.id == updated.id }) {
            continueWatching = continueWatching.map { if (it.id == updated.id) updated else it }
        }
        if (homeRandomPicks.any { it.id == updated.id }) {
            homeRandomPicks = homeRandomPicks.map { if (it.id == updated.id) updated else it }
        }
        if (homeLatestMovies.any { it.id == updated.id }) {
            homeLatestMovies = homeLatestMovies.map { if (it.id == updated.id) updated else it }
        }
        if (homeLatestShows.any { it.id == updated.id }) {
            homeLatestShows = homeLatestShows.map { if (it.id == updated.id) updated else it }
        }
        if (latestShelves.any { shelf -> shelf.items.any { it.id == updated.id } }) {
            latestShelves = latestShelves.map { shelf ->
                if (shelf.items.any { it.id == updated.id }) {
                    shelf.copy(items = shelf.items.map { if (it.id == updated.id) updated else it })
                } else {
                    shelf
                }
            }
        }
        val keys = itemsByLibrary.keys.toList()
        for (key in keys) {
            val page = itemsByLibrary[key] ?: continue
            if (page.items.any { it.id == updated.id }) {
                itemsByLibrary[key] = page.copy(
                    items = page.items.map { if (it.id == updated.id) updated else it }
                )
            }
        }
    }

    /**
     * 关闭播放器后就地同步单条影片/单集的播放进度，彻底避免整库重载与回顶。
     */
    fun updatePlaybackProgressLocally(
        itemId: String,
        positionMs: Long,
        durationMs: Long,
        played: Boolean
    ) = synchronized(lock) {
        val posTicks = if (played) 0L else positionMs.coerceAtLeast(0L) * TICKS_PER_MS
        val runtimeTicksHint = durationMs.coerceAtLeast(0L) * TICKS_PER_MS

        fun MediaItem.withUpdatedProgress(): MediaItem {
            if (id != itemId) return this
            val resolvedRuntime = if (runtimeTicks > 0L) runtimeTicks else runtimeTicksHint
            return copy(
                runtimeTicks = resolvedRuntime,
                playbackPositionTicks = posTicks,
                played = played
            )
        }

        detailByItemId[itemId]?.let { existing ->
            detailByItemId[itemId] = existing.withUpdatedProgress()
        }

        if (continueWatching.any { it.id == itemId }) {
            continueWatching = continueWatching.map { it.withUpdatedProgress() }
        }
        if (homeRandomPicks.any { it.id == itemId }) {
            homeRandomPicks = homeRandomPicks.map { it.withUpdatedProgress() }
        }
        if (homeLatestMovies.any { it.id == itemId }) {
            homeLatestMovies = homeLatestMovies.map { it.withUpdatedProgress() }
        }
        if (homeLatestShows.any { it.id == itemId }) {
            homeLatestShows = homeLatestShows.map { it.withUpdatedProgress() }
        }

        if (latestShelves.any { shelf -> shelf.items.any { it.id == itemId } }) {
            latestShelves = latestShelves.map { shelf ->
                if (shelf.items.any { it.id == itemId }) {
                    shelf.copy(items = shelf.items.map { it.withUpdatedProgress() })
                } else {
                    shelf
                }
            }
        }

        val pageKeys = itemsByLibrary.keys.toList()
        for (key in pageKeys) {
            val page = itemsByLibrary[key] ?: continue
            if (page.items.any { it.id == itemId }) {
                itemsByLibrary[key] = page.copy(
                    items = page.items.map { it.withUpdatedProgress() }
                )
            }
        }

        val seasonKeys = episodesBySeasonKey.keys.toList()
        for (key in seasonKeys) {
            val eps = episodesBySeasonKey[key] ?: continue
            if (eps.any { it.id == itemId }) {
                episodesBySeasonKey[key] = eps.map { ep ->
                    if (ep.id != itemId) ep
                    else {
                        val resolvedRuntime = if (ep.runtimeTicks > 0L) ep.runtimeTicks else runtimeTicksHint
                        ep.copy(
                            runtimeTicks = resolvedRuntime,
                            playbackPositionTicks = posTicks,
                            played = played
                        )
                    }
                }
            }
        }
    }

    private fun deduplicateItems(items: List<MediaItem>): List<MediaItem> {
        if (items.size <= 1) return items
        val seen = LinkedHashMap<String, MediaItem>(items.size)
        for (item in items) {
            seen[item.id] = item
        }
        return seen.values.toList()
    }

    companion object {
        private const val TICKS_PER_MS = 10_000L
        const val EMBY_EPISODE_CACHE_TTL_MS = 10L * 60L * 1000L
        const val MAX_CACHED_LIBRARY_PAGES = 48
        const val MAX_CACHED_DETAILS = 160
        const val MAX_CACHED_WEBDAV_DIRS = 80
    }
}

/**
 * 多服务器会话缓存管理器，确保不同服务器、不同媒体库与不同路由的缓存与滚动锚点严格隔离。
 */
class CinemaSessionCacheManager {
    private val lock = Any()
    private val caches = LinkedHashMap<String, ServerSessionCache>()

    fun forServer(serverId: String): ServerSessionCache = synchronized(lock) {
        caches.getOrPut(serverId) { ServerSessionCache(serverId) }
    }

    fun getIfPresent(serverId: String): ServerSessionCache? = synchronized(lock) {
        caches[serverId]
    }

    fun removeServer(serverId: String) = synchronized(lock) {
        caches.remove(serverId)
    }

    fun clearAll() = synchronized(lock) {
        caches.clear()
    }

    fun allScrollPositions(): Map<String, ScrollAnchor> = synchronized(lock) {
        val merged = LinkedHashMap<String, ScrollAnchor>()
        for (cache in caches.values) {
            merged.putAll(cache.snapshotScrollPositions())
        }
        merged
    }

    companion object {
        fun libraryCacheKey(
            libraryId: String,
            sortBy: MediaSortBy,
            searchQuery: String
        ): String = libraryCacheKey(
            libraryId = libraryId,
            sortBy = sortBy,
            searchQuery = searchQuery,
            viewMode = LibraryViewMode.ALL,
            folderId = null
        )

        fun libraryCacheKey(
            libraryId: String,
            sortBy: MediaSortBy,
            searchQuery: String,
            viewMode: LibraryViewMode,
            folderId: String? = null,
            sortDirection: SortDirection = SortDirection.defaultFor(sortBy)
        ): String {
            val normalizedFolder = if (viewMode == LibraryViewMode.FOLDERS) {
                folderId?.trim().orEmpty()
            } else {
                ""
            }
            return "$libraryId|${viewMode.name}|$normalizedFolder|${sortBy.name}|${sortDirection.name}|${searchQuery.trim().lowercase(Locale.ROOT)}"
        }

        fun seasonCacheKey(seriesId: String, seasonId: String): String = "$seriesId:$seasonId"

        fun scrollKey(serverId: String?, destination: AppDestination): String =
            CinemaUiState.scrollPositionKey(serverId, destination)
    }
}

/**
 * 统一播放队列纯逻辑策略（覆盖剧集、随机播放、Emby 单集/目录、WebDAV 目录直播），
 * 保持纯 Kotlin 无 Android 依赖以便全量 JVM 单测验证。
 */
object PlaybackQueuePolicy {

    fun isDirectlyPlayable(item: MediaItem): Boolean =
        !item.isFolder && item.type != MediaType.FOLDER && item.type != MediaType.SERIES

    fun formatEntrySubtitle(item: MediaItem): String {
        if (item.type == MediaType.EPISODE && item.seasonNumber != null && item.episodeNumber != null) {
            val code = "S%02dE%02d".format(Locale.US, item.seasonNumber, item.episodeNumber)
            val prefix = item.seriesName?.takeIf { it.isNotBlank() }
            return if (prefix != null) "$prefix · $code" else code
        }
        val seriesHint = item.seriesName?.takeIf { it.isNotBlank() }
        if (seriesHint != null) return seriesHint
        return item.year?.toString().orEmpty()
    }

    fun buildFromMediaParts(
        parts: List<MediaPartItem>,
        parentItem: MediaItem?,
        startPartItemId: String
    ): Pair<List<PlaybackQueueEntry>, Int> {
        val queue = parts.map { part ->
            val enrichedItem = part.item.copy(
                title = part.item.title.ifBlank {
                    parentItem?.title?.let { "$it · ${part.badgeLabel}" } ?: part.badgeLabel
                },
                primaryImageUrl = part.item.primaryImageUrl ?: parentItem?.primaryImageUrl,
                backdropImageUrl = part.item.backdropImageUrl ?: parentItem?.backdropImageUrl,
                thumbImageUrl = part.item.thumbImageUrl ?: parentItem?.thumbImageUrl,
                overview = part.item.overview.ifBlank { parentItem?.overview.orEmpty() }
            )
            val durationMin = if (enrichedItem.durationMs > 0L) {
                "${(enrichedItem.durationMs / 60_000L).coerceAtLeast(1L)}分钟"
            } else {
                ""
            }
            val subLabel = listOf(part.badgeLabel, durationMin)
                .filter { it.isNotBlank() }
                .joinToString(" · ")
            PlaybackQueueEntry(
                item = enrichedItem,
                subtitleLabel = subLabel
            )
        }
        val startIndex = queue.indexOfFirst { it.item.id == startPartItemId }
        return queue to startIndex
    }

    fun buildFromEpisodes(
        episodes: List<Episode>,
        seriesName: String?,
        backdropUrl: String?,
        startEpisodeId: String
    ): Pair<List<PlaybackQueueEntry>, Int> {
        val queue = episodes.map { ep ->
            val mediaItem = ep.toMediaItem(backdropUrl = backdropUrl, seriesName = seriesName)
            PlaybackQueueEntry(
                item = mediaItem,
                subtitleLabel = formatEntrySubtitle(mediaItem)
            )
        }
        val startIndex = queue.indexOfFirst { it.item.id == startEpisodeId }
        return queue to startIndex
    }

    fun buildFromMediaItems(
        items: List<MediaItem>,
        startItemId: String? = null
    ): Pair<List<PlaybackQueueEntry>, Int> {
        val queue = items
            .filter(::isDirectlyPlayable)
            .map { item ->
                PlaybackQueueEntry(
                    item = item,
                    subtitleLabel = formatEntrySubtitle(item)
                )
            }
        val startIndex = when {
            queue.isEmpty() -> -1
            startItemId != null -> queue.indexOfFirst { it.item.id == startItemId }
            else -> 0
        }
        return queue to startIndex
    }

    fun buildFromWebDavResources(
        entries: List<WebDavResource>,
        startResourcePath: String,
        fallbackResource: WebDavResource? = null
    ): Pair<List<PlaybackQueueEntry>, Int> {
        val targetPath = WebDavPathUtils.normalizePath(startResourcePath)
        val videos = entries
            .filter { resource ->
                !resource.isDirectory && (
                    WebDavLocalAssetMatcher.isVideoFile(resource) ||
                        WebDavPathUtils.normalizePath(resource.path) == targetPath
                    )
            }
            .sortedWith { a, b -> compareNaturalIgnoreCase(a.name, b.name) }
        val effectiveVideos = if (videos.any { WebDavPathUtils.normalizePath(it.path) == targetPath }) {
            videos
        } else if (fallbackResource != null && !fallbackResource.isDirectory) {
            (listOf(fallbackResource) + videos)
                .sortedWith { a, b -> compareNaturalIgnoreCase(a.name, b.name) }
        } else {
            videos
        }
        val queue = effectiveVideos.map { resource ->
            val normalizedPath = WebDavPathUtils.normalizePath(resource.path)
            val parentLabel = resource.parentPath
                .takeIf { it != "/" }
                ?.substringAfterLast('/')
                .orEmpty()
            val mediaItem = MediaItem(
                id = WebDavPathUtils.stableId("item", normalizedPath),
                title = resource.baseNameWithoutExtension.ifBlank { resource.name },
                type = MediaType.VIDEO,
                filePath = normalizedPath
            )
            PlaybackQueueEntry(
                item = mediaItem,
                subtitleLabel = parentLabel
            )
        }
        val startIndex = queue.indexOfFirst { it.item.filePath == targetPath }
        return queue to startIndex
    }

    internal fun compareNaturalIgnoreCase(a: String, b: String): Int {
        var ia = 0
        var ib = 0
        val lenA = a.length
        val lenB = b.length
        while (ia < lenA && ib < lenB) {
            val ca = a[ia]
            val cb = b[ib]
            if (ca.isDigit() && cb.isDigit()) {
                var endA = ia
                while (endA < lenA && a[endA].isDigit()) endA++
                var endB = ib
                while (endB < lenB && b[endB].isDigit()) endB++
                val trimA = a.substring(ia, endA).trimStart('0')
                val trimB = b.substring(ib, endB).trimStart('0')
                if (trimA.length != trimB.length) {
                    return trimA.length.compareTo(trimB.length)
                }
                val numCmp = trimA.compareTo(trimB)
                if (numCmp != 0) return numCmp
                val rawLenCmp = (endA - ia).compareTo(endB - ib)
                if (rawLenCmp != 0) return rawLenCmp
                ia = endA
                ib = endB
            } else {
                val la = ca.lowercaseChar()
                val lb = cb.lowercaseChar()
                if (la != lb) return la.compareTo(lb)
                ia++
                ib++
            }
        }
        return (lenA - ia).compareTo(lenB - ib)
    }

    fun hasPrevious(queue: List<PlaybackQueueEntry>, currentIndex: Int): Boolean =
        queue.isNotEmpty() && currentIndex in 1 until queue.size

    fun hasNext(queue: List<PlaybackQueueEntry>, currentIndex: Int): Boolean =
        queue.isNotEmpty() && currentIndex in 0 until (queue.size - 1)

    fun previousIndex(queue: List<PlaybackQueueEntry>, currentIndex: Int): Int? =
        if (hasPrevious(queue, currentIndex)) currentIndex - 1 else null

    fun nextIndex(queue: List<PlaybackQueueEntry>, currentIndex: Int): Int? =
        if (hasNext(queue, currentIndex)) currentIndex + 1 else null

    fun nextAutoPlayCandidate(
        queue: List<PlaybackQueueEntry>,
        currentIndex: Int,
        autoPlayNextEnabled: Boolean
    ): PlaybackQueueEntry? =
        if (autoPlayNextEnabled && hasNext(queue, currentIndex)) queue[currentIndex + 1] else null

    fun shuffleRemaining(
        queue: List<PlaybackQueueEntry>,
        currentIndex: Int,
        random: Random = Random.Default
    ): List<PlaybackQueueEntry> {
        if (currentIndex < 0 || currentIndex + 2 >= queue.size) return queue
        val head = queue.subList(0, currentIndex + 1)
        val tail = queue.subList(currentIndex + 1, queue.size)
        return head + tail.shuffled(random)
    }
}

/**
 * Infuse 风格 WebDAV 自动扫库判定策略（纯 Kotlin 逻辑，便于单测验证 TTL 与手动模式免重扫契约）。
 */
object WebDavScanDecisionPolicy {

    fun maxAgeMsForPolicy(policy: WebDavScanPolicy): Long = when (policy) {
        WebDavScanPolicy.MANUAL_ONLY -> -1L
        WebDavScanPolicy.SMART_INCREMENTAL -> WebDavRepository.DEFAULT_AUTO_SCAN_TTL_MS
    }

    fun shouldRunNetworkScan(
        policy: WebDavScanPolicy,
        forceRefresh: Boolean,
        userInitiatedScan: Boolean,
        alreadyIndexedInSession: Boolean,
        hasFreshPersistedIndex: Boolean
    ): Boolean {
        if (forceRefresh || userInitiatedScan) return true
        if (alreadyIndexedInSession) return false
        if (hasFreshPersistedIndex) return false
        return true
    }
}

/**
 * 服务器切换与默认/恢复路由纯逻辑策略：
 * - 确保 Emby ↔ WebDAV 切换时立即原子清空上一服务器的媒体库、路由、搜索词与详情状态，
 *   绝不出现侧栏卡死在 Emby 状态或把 Emby 媒体库泄漏到 WebDAV 的问题。
 */
object ServerSwitchStatePolicy {

    fun resolveDefaultDestination(
        serverType: SourceType,
        libraries: List<MediaLibrary>
    ): Pair<AppDestination, String?> = when (serverType) {
        SourceType.EMBY -> AppDestination.Home to libraries.firstOrNull()?.id
        SourceType.WEBDAV -> {
            if (libraries.isEmpty()) {
                AppDestination.WebDavFiles to null
            } else {
                val aggregated = libraries.firstOrNull { it.id == WebDavRepository.AGGREGATED_LIBRARY_ID }?.id
                    ?: libraries.first().id
                AppDestination.Home to aggregated
            }
        }
    }

    fun resolveRestoredDestination(
        serverType: SourceType,
        libraries: List<MediaLibrary>,
        cachedDestination: AppDestination?,
        cachedSelectedLibraryId: String?
    ): Pair<AppDestination, String?> {
        if (cachedDestination == null) {
            return resolveDefaultDestination(serverType, libraries)
        }
        return when (serverType) {
            SourceType.EMBY -> when (cachedDestination) {
                AppDestination.Home -> AppDestination.Home to (
                    cachedSelectedLibraryId?.takeIf { id -> libraries.any { it.id == id } }
                        ?: libraries.firstOrNull()?.id
                )
                AppDestination.Movies -> AppDestination.Movies to CinemaViewModel.VIRTUAL_MOVIES_LIBRARY_ID
                AppDestination.Shows -> AppDestination.Shows to CinemaViewModel.VIRTUAL_SHOWS_LIBRARY_ID
                is AppDestination.Library -> {
                    if (libraries.any { it.id == cachedDestination.libraryId }) {
                        cachedDestination to cachedDestination.libraryId
                    } else {
                        resolveDefaultDestination(serverType, libraries)
                    }
                }
                AppDestination.WebDavFiles -> resolveDefaultDestination(serverType, libraries)
            }
            SourceType.WEBDAV -> when (cachedDestination) {
                AppDestination.WebDavFiles -> {
                    val keptLib = cachedSelectedLibraryId?.takeIf { id -> libraries.any { it.id == id } }
                        ?: libraries.firstOrNull()?.id
                    AppDestination.WebDavFiles to keptLib
                }
                AppDestination.Home -> {
                    if (libraries.isEmpty()) {
                        AppDestination.WebDavFiles to null
                    } else {
                        val aggregated = libraries.firstOrNull { it.id == WebDavRepository.AGGREGATED_LIBRARY_ID }?.id
                            ?: libraries.first().id
                        AppDestination.Home to aggregated
                    }
                }
                AppDestination.Movies -> {
                    if (libraries.isEmpty()) AppDestination.WebDavFiles to null
                    else AppDestination.Movies to CinemaViewModel.VIRTUAL_MOVIES_LIBRARY_ID
                }
                AppDestination.Shows -> {
                    if (libraries.isEmpty()) AppDestination.WebDavFiles to null
                    else AppDestination.Shows to CinemaViewModel.VIRTUAL_SHOWS_LIBRARY_ID
                }
                is AppDestination.Library -> {
                    if (libraries.any { it.id == cachedDestination.libraryId }) {
                        cachedDestination to cachedDestination.libraryId
                    } else {
                        resolveDefaultDestination(serverType, libraries)
                    }
                }
            }
        }
    }

    fun buildColdSwitchState(
        current: CinemaUiState,
        allServers: List<ServerConfig>,
        targetServer: ServerConfig,
        preloadedLibraries: List<MediaLibrary> = emptyList(),
        preloadedContinueWatching: List<MediaItem> = emptyList(),
        preloadedLatestShelves: List<LibraryLatestShelf> = emptyList(),
        preloadedHomeRandomPicks: List<MediaItem> = emptyList(),
        preloadedHomeLatestMovies: List<MediaItem> = emptyList(),
        preloadedHomeLatestShows: List<MediaItem> = emptyList(),
        preloadedWebDavLastScanMs: Long = 0L,
        isTestingServer: Boolean = false,
        statusMessage: String? = null,
        serverConnectionStatus: ServerConnectionStatus = ServerConnectionStatus.CONNECTING,
        serverConnectionError: String? = null,
        isHomeShelvesLoading: Boolean = false
    ): CinemaUiState {
        val (targetDest, targetLibId) = resolveDefaultDestination(targetServer.type, preloadedLibraries)
        val isWebDavFiles = targetDest == AppDestination.WebDavFiles
        val effectiveLatestShelves = if (targetServer.type == SourceType.EMBY) preloadedLatestShelves else emptyList()
        val effectiveHomeMovies = if (targetServer.type == SourceType.WEBDAV) preloadedHomeLatestMovies else emptyList()
        val effectiveHomeShows = if (targetServer.type == SourceType.WEBDAV) preloadedHomeLatestShows else emptyList()
        val hasPreloadedHomeContent = preloadedContinueWatching.isNotEmpty() ||
            preloadedHomeRandomPicks.isNotEmpty() ||
            effectiveHomeMovies.isNotEmpty() ||
            effectiveHomeShows.isNotEmpty() ||
            effectiveLatestShelves.any { it.items.isNotEmpty() }
        val shouldShowLoading = if (hasPreloadedHomeContent) {
            false
        } else {
            when (targetServer.type) {
                SourceType.EMBY -> true
                SourceType.WEBDAV -> targetLibId != null
            }
        }
        return current.copy(
            servers = allServers,
            activeServer = targetServer,
            serverConnectionStatus = serverConnectionStatus,
            serverConnectionError = serverConnectionError,
            libraries = preloadedLibraries,
            destination = targetDest,
            selectedLibraryId = targetLibId,
            libraryViewMode = LibraryViewMode.ALL,
            embyFolderStack = emptyList(),
            latestShelves = effectiveLatestShelves,
            homeRandomPicks = preloadedHomeRandomPicks,
            homeLatestMovies = effectiveHomeMovies,
            homeLatestShows = effectiveHomeShows,
            continueWatching = preloadedContinueWatching,
            items = emptyList(),
            totalItemsCount = 0,
            hasMoreItems = false,
            searchQuery = "",
            showWebDavBrowser = isWebDavFiles,
            webDavCurrentDir = "/",
            webDavDirEntries = emptyList(),
            webDavDirLoading = isWebDavFiles,
            webDavDirError = null,
            webDavLastScanEpochMs = preloadedWebDavLastScanMs,
            webDavCategoryFilter = WebDavLibraryCategory.ALL,
            webDavGenreFilter = null,
            webDavEntryPreviews = emptyMap(),
            selectedItem = null,
            detailParts = emptyList(),
            detailCollections = emptyList(),
            detailSimilarItems = emptyList(),
            activeCollection = null,
            collectionItems = emptyList(),
            isCollectionLoading = false,
            detailBackDepth = 0,
            seasons = emptyList(),
            selectedSeasonId = null,
            episodes = emptyList(),
            focusedEpisodeId = null,
            isLoading = shouldShowLoading,
            isHomeShelvesLoading = if (hasPreloadedHomeContent) false else isHomeShelvesLoading,
            isLoadingMore = false,
            isDetailLoading = false,
            isTestingServer = isTestingServer,
            serverFormIsError = false,
            serverFormNotice = null,
            scrapeProgress = null,
            scrapeActivityLog = emptyList(),
            showScrapeDetailSheet = false,
            activeTaskBanner = null,
            showSettings = false,
            statusMessage = statusMessage
        )
    }
}

/**
 * WebDAV 固定捷径（仅直达浏览，绝不入库、绝不参与扫描与刮削）纯逻辑策略。
 */
object WebDavPinnedShortcutPolicy {

    fun normalizePinnedDirs(dirs: List<String>): List<String> = dirs
        .map(WebDavPathUtils::normalizePath)
        .filter { it != "/" }
        .distinct()

    fun togglePinnedDir(
        existing: List<String>,
        dirPath: String
    ): Pair<List<String>, Boolean> {
        val normalizedList = normalizePinnedDirs(existing)
        val normalizedTarget = WebDavPathUtils.normalizePath(dirPath)
        if (normalizedTarget == "/") {
            return normalizedList to false
        }
        return if (normalizedTarget in normalizedList) {
            normalizedList.filterNot { it == normalizedTarget } to false
        } else {
            (normalizedList + normalizedTarget) to true
        }
    }

    /**
     * 当处于 WebDAV 文件浏览页时，计算当前路径对应的最具体固定捷径（确保嵌套捷径严格单选高亮）。
     */
    fun resolveActivePinnedDir(
        destination: AppDestination,
        currentWebDavDir: String,
        pinnedDirs: List<String>
    ): String? {
        if (destination !is AppDestination.WebDavFiles) return null
        val current = WebDavPathUtils.normalizePath(currentWebDavDir)
        return normalizePinnedDirs(pinnedDirs)
            .filter { pin -> current == pin || current.startsWith("$pin/") }
            .maxByOrNull { it.length }
    }

    /**
     * 为每个固定捷径生成清晰展示名称；当多个不同父路径下存在同名子目录时自动附带父目录名消歧。
     */
    fun formatShortcutLabels(pinnedDirs: List<String>): Map<String, String> {
        val normalized = normalizePinnedDirs(pinnedDirs)
        val baseNames = normalized.associateWith { path ->
            path.trimEnd('/').substringAfterLast('/').ifBlank { path }
        }
        val counts = baseNames.values.groupingBy { it }.eachCount()
        return normalized.associateWith { path ->
            val leaf = baseNames[path].orEmpty()
            if ((counts[leaf] ?: 0) > 1) {
                val parent = path.trimEnd('/').substringBeforeLast('/', "").substringAfterLast('/')
                if (parent.isNotBlank()) "$leaf ($parent)" else path
            } else {
                leaf
            }
        }
    }

    /**
     * 从左侧栏点击「文件目录」时的目标路径：
     * 若当前正处于某个固定捷径目录内，点击「文件目录」直接回到根目录 "/" 并切回「文件目录」高亮；
     * 否则保留当前/上次浏览路径。
     */
    fun resolveNavFileBrowserTargetPath(
        currentDestination: AppDestination,
        currentWebDavDir: String,
        pinnedDirs: List<String>
    ): String {
        val activePin = resolveActivePinnedDir(currentDestination, currentWebDavDir, pinnedDirs)
        if (activePin != null) {
            return "/"
        }
        return WebDavPathUtils.normalizePath(currentWebDavDir.ifBlank { "/" })
    }
}

/**
 * Infuse 8 风格 WebDAV 媒体库本地零延迟分类、3D/VR 识别与类型标签筛选策略（纯 Kotlin 便于 JVM 单测）。
 */
object WebDavLibraryFilterPolicy {

    fun isVrOr3D(item: MediaItem): Boolean {
        val detected = VideoProjectionDetector.detect(item.filePath ?: item.title)
        return detected.projection == VideoProjection.VR180 ||
            detected.projection == VideoProjection.VR360 ||
            detected.stereoLayout != StereoLayout.MONO
    }

    fun matchesCategory(item: MediaItem, category: WebDavLibraryCategory): Boolean = when (category) {
        WebDavLibraryCategory.ALL -> true
        WebDavLibraryCategory.MOVIES -> item.type == MediaType.MOVIE || item.type == MediaType.VIDEO
        WebDavLibraryCategory.SERIES -> item.type == MediaType.SERIES
        WebDavLibraryCategory.VR_3D -> isVrOr3D(item)
        WebDavLibraryCategory.UNWATCHED -> !item.played
        WebDavLibraryCategory.WATCHED -> item.played
    }

    fun filterItems(
        items: List<MediaItem>,
        category: WebDavLibraryCategory,
        genre: String?
    ): List<MediaItem> {
        val cleanGenre = genre?.trim()?.takeIf { it.isNotEmpty() }
        if (category == WebDavLibraryCategory.ALL && cleanGenre == null) return items
        return items.filter { item ->
            matchesCategory(item, category) && (
                cleanGenre == null ||
                    item.genres.any { it.equals(cleanGenre, ignoreCase = true) }
                )
        }
    }

    fun computeCategoryCounts(items: List<MediaItem>): Map<WebDavLibraryCategory, Int> {
        var movies = 0
        var series = 0
        var vr3d = 0
        var unwatched = 0
        var watched = 0
        for (item in items) {
            if (item.type == MediaType.MOVIE || item.type == MediaType.VIDEO) movies++
            if (item.type == MediaType.SERIES) series++
            if (isVrOr3D(item)) vr3d++
            if (item.played) watched++ else unwatched++
        }
        return mapOf(
            WebDavLibraryCategory.ALL to items.size,
            WebDavLibraryCategory.MOVIES to movies,
            WebDavLibraryCategory.SERIES to series,
            WebDavLibraryCategory.VR_3D to vr3d,
            WebDavLibraryCategory.UNWATCHED to unwatched,
            WebDavLibraryCategory.WATCHED to watched
        )
    }

    fun extractTopGenres(items: List<MediaItem>, maxGenres: Int = 10): List<String> {
        if (items.isEmpty() || maxGenres <= 0) return emptyList()
        val freq = LinkedHashMap<String, Int>()
        for (item in items) {
            for (raw in item.genres) {
                val g = raw.trim()
                if (g.isNotEmpty()) {
                    freq[g] = (freq[g] ?: 0) + 1
                }
            }
        }
        return freq.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(maxGenres)
            .map { it.key }
    }
}

internal fun buildScrapeActivityEntry(
    itemResult: ScrapeItemResult,
    timestampMs: Long = System.currentTimeMillis()
): ScrapeActivityEntry {
    val meta = itemResult.metadata
    val displayTitle = meta.title.takeIf { it.isNotBlank() }
        ?: itemResult.parsed.cleanTitle.takeIf { it.isNotBlank() }
        ?: itemResult.relativePath.substringAfterLast('/').ifBlank { "未命名影片" }
    val matched = meta.source != MetadataSource.FILENAME || meta.tmdbId != null
    val detail = itemResult.aiDetail.ifBlank {
        val yearSuffix = meta.year?.let { "（$it）" }.orEmpty()
        when (meta.source) {
            MetadataSource.LOCAL_NFO -> "本地 NFO 命中$yearSuffix"
            MetadataSource.TMDB -> "TMDB 精准命中$yearSuffix"
            MetadataSource.AI_TMDB -> if (meta.tmdbId != null) {
                "AI 解析 → TMDB 命中$yearSuffix"
            } else {
                "AI 辅助补全元数据$yearSuffix"
            }
            MetadataSource.FILENAME -> "未命中 TMDB（保留文件名）"
        }
    }
    return ScrapeActivityEntry(
        itemId = itemResult.itemId,
        displayTitle = displayTitle,
        source = meta.source,
        matched = matched,
        aiInvolved = itemResult.aiInvolved || meta.source == MetadataSource.AI_TMDB,
        detail = detail,
        timestampMs = timestampMs
    )
}

internal fun prependScrapeActivity(
    existing: List<ScrapeActivityEntry>,
    entry: ScrapeActivityEntry,
    maxSize: Int = CinemaUiState.MAX_SCRAPE_ACTIVITY_LOG_SIZE
): List<ScrapeActivityEntry> {
    if (maxSize <= 0) return emptyList()
    val updated = ArrayList<ScrapeActivityEntry>(minOf(existing.size + 1, maxSize))
    updated.add(entry)
    for (old in existing) {
        if (updated.size >= maxSize) break
        if (old.itemId != entry.itemId) {
            updated.add(old)
        }
    }
    return updated
}

internal fun filterAndSortMediaItems(
    items: List<MediaItem>,
    searchQuery: String,
    sortBy: MediaSortBy,
    sortDirection: SortDirection = SortDirection.defaultFor(sortBy)
): List<MediaItem> {
    val trimmed = searchQuery.trim()
    val filtered = if (trimmed.isEmpty()) {
        items
    } else {
        items.filter { item ->
            item.title.contains(trimmed, ignoreCase = true) ||
                (item.originalTitle?.contains(trimmed, ignoreCase = true) == true) ||
                item.overview.contains(trimmed, ignoreCase = true) ||
                item.genres.any { it.contains(trimmed, ignoreCase = true) } ||
                (item.filePath?.contains(trimmed, ignoreCase = true) == true)
        }
    }
    val asc = sortDirection == SortDirection.ASCENDING
    return when (sortBy) {
        MediaSortBy.DATE_CREATED -> if (asc) filtered.reversed() else filtered
        MediaSortBy.NAME -> filtered
            .map { it to it.title.lowercase(Locale.ROOT) }
            .sortedWith(
                if (asc) compareBy { it.second }
                else compareByDescending { it.second }
            )
            .map { it.first }
        MediaSortBy.RATING -> filtered
            .map { it to it.title.lowercase(Locale.ROOT) }
            .sortedWith(
                if (asc) {
                    compareBy<Pair<MediaItem, String>> { it.first.rating == null }
                        .thenBy { it.first.rating ?: Float.POSITIVE_INFINITY }
                        .thenBy { it.second }
                } else {
                    compareBy<Pair<MediaItem, String>> { it.first.rating == null }
                        .thenByDescending { it.first.rating ?: Float.NEGATIVE_INFINITY }
                        .thenBy { it.second }
                }
            )
            .map { it.first }
        MediaSortBy.YEAR -> filtered
            .map { it to it.title.lowercase(Locale.ROOT) }
            .sortedWith(
                if (asc) {
                    compareBy<Pair<MediaItem, String>> { it.first.year == null }
                        .thenBy { it.first.year ?: Int.MAX_VALUE }
                        .thenBy { it.second }
                } else {
                    compareBy<Pair<MediaItem, String>> { it.first.year == null }
                        .thenByDescending { it.first.year ?: Int.MIN_VALUE }
                        .thenBy { it.second }
                }
            )
            .map { it.first }
        MediaSortBy.DURATION -> filtered
            .map { it to it.title.lowercase(Locale.ROOT) }
            .sortedWith(
                if (asc) {
                    compareBy<Pair<MediaItem, String>> { it.first.runtimeTicks <= 0L }
                        .thenBy { it.first.runtimeTicks }
                        .thenBy { it.second }
                } else {
                    compareBy<Pair<MediaItem, String>> { it.first.runtimeTicks <= 0L }
                        .thenByDescending { it.first.runtimeTicks }
                        .thenBy { it.second }
                }
            )
            .map { it.first }
        MediaSortBy.RANDOM -> filtered.shuffled()
    }
}

internal fun sanitizeEmbyLibrariesForDiskCache(libraries: List<MediaLibrary>): List<MediaLibrary> =
    libraries.map { lib -> if (lib.imageUrl != null) lib.copy(imageUrl = null) else lib }

internal fun shouldClearDetailOverlayState(state: CinemaUiState): Boolean =
    state.activeCollection != null ||
        state.detailParts.isNotEmpty() ||
        state.detailCollections.isNotEmpty() ||
        state.detailSimilarItems.isNotEmpty() ||
        state.focusedEpisodeId != null ||
        state.detailBackDepth > 0

internal fun clearDetailOverlayFields(state: CinemaUiState): CinemaUiState =
    state.copy(
        detailParts = emptyList(),
        detailCollections = emptyList(),
        detailSimilarItems = emptyList(),
        activeCollection = null,
        collectionItems = emptyList(),
        isCollectionLoading = false,
        focusedEpisodeId = null,
        detailBackDepth = 0
    )

internal fun resolveTargetSeasonId(
    seasons: List<Season>,
    currentSelectedSeasonId: String?,
    targetSeasonNumber: Int?,
    userExplicitlySelectedSeason: Boolean
): String? {
    val currentValidSeasonId = currentSelectedSeasonId?.takeIf { id -> seasons.any { it.id == id } }
    if (userExplicitlySelectedSeason && currentValidSeasonId != null) {
        return currentValidSeasonId
    }
    val matchedFocusSeasonId = targetSeasonNumber?.let { sn ->
        seasons.firstOrNull { it.seasonNumber == sn }?.id
    }
    return matchedFocusSeasonId
        ?: currentValidSeasonId
        ?: seasons.firstOrNull()?.id
}

internal fun applyLocalPlaybackProgress(
    state: CinemaUiState,
    itemId: String,
    positionMs: Long,
    durationMs: Long,
    played: Boolean
): CinemaUiState {
    val posTicks = if (played) 0L else positionMs.coerceAtLeast(0L) * 10_000L
    val runtimeTicksHint = durationMs.coerceAtLeast(0L) * 10_000L

    fun MediaItem.patched(): MediaItem {
        if (id != itemId) return this
        val resolvedRuntime = if (runtimeTicks > 0L) runtimeTicks else runtimeTicksHint
        return copy(
            runtimeTicks = resolvedRuntime,
            playbackPositionTicks = posTicks,
            played = played
        )
    }

    return state.copy(
        items = if (state.items.any { it.id == itemId }) {
            state.items.map { it.patched() }
        } else {
            state.items
        },
        homeRandomPicks = if (state.homeRandomPicks.any { it.id == itemId }) {
            state.homeRandomPicks.map { it.patched() }
        } else {
            state.homeRandomPicks
        },
        homeLatestMovies = if (state.homeLatestMovies.any { it.id == itemId }) {
            state.homeLatestMovies.map { it.patched() }
        } else {
            state.homeLatestMovies
        },
        homeLatestShows = if (state.homeLatestShows.any { it.id == itemId }) {
            state.homeLatestShows.map { it.patched() }
        } else {
            state.homeLatestShows
        },
        latestShelves = if (state.latestShelves.any { shelf -> shelf.items.any { it.id == itemId } }) {
            state.latestShelves.map { shelf ->
                if (shelf.items.any { it.id == itemId }) {
                    shelf.copy(items = shelf.items.map { it.patched() })
                } else {
                    shelf
                }
            }
        } else {
            state.latestShelves
        },
        playbackQueue = if (state.playbackQueue.any { it.item.id == itemId }) {
            state.playbackQueue.map { entry ->
                if (entry.item.id == itemId) entry.copy(item = entry.item.patched()) else entry
            }
        } else {
            state.playbackQueue
        },
        selectedItem = state.selectedItem?.patched(),
        detailParts = if (state.detailParts.any { it.item.id == itemId }) {
            state.detailParts.map { part ->
                if (part.item.id == itemId) part.copy(item = part.item.patched()) else part
            }
        } else {
            state.detailParts
        },
        collectionItems = if (state.collectionItems.any { it.id == itemId }) {
            state.collectionItems.map { it.patched() }
        } else {
            state.collectionItems
        },
        detailSimilarItems = if (state.detailSimilarItems.any { it.id == itemId }) {
            state.detailSimilarItems.map { it.patched() }
        } else {
            state.detailSimilarItems
        },
        episodes = if (state.episodes.any { it.id == itemId }) {
            state.episodes.map { ep ->
                if (ep.id != itemId) ep
                else {
                    val resolvedRuntime = if (ep.runtimeTicks > 0L) ep.runtimeTicks else runtimeTicksHint
                    ep.copy(
                        runtimeTicks = resolvedRuntime,
                        playbackPositionTicks = posTicks,
                        played = played
                    )
                }
            }
        } else {
            state.episodes
        }
    )
}

/**
 * 主界面状态与媒体会话协调器。
 *
 * 【用户明确偏好与硬性约束——请勿回退】
 * 1. 严禁在正式客户端（app/src/main）中内置任何假片库/Demo 数据/占位影片。
 *    测试与联调所需的 Mock 数据只允许保留在 mock-server/ 和 app/src/test/ 中。
 * 2. 首次启动、未配置服务器、或移除全部服务器时，必须保持空片库状态并展示干净的接入引导页，
 *    引导用户直接连接自己的 Emby / WebDAV，绝不允许自动切入或回落到任何假片库。
 * 3. 连接或认证失败时，必须保留当前状态并展示明确中文错误信息，不可静默替换为演示数据。
 * 4. 面向用户的界面文案统一使用简洁中文；脱敏诊断日志等开发排错入口收纳在“设置”内，不直接暴露在主导航栏。
 */
class CinemaViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val spatialApp: SpatialCinemaApp? = application as? SpatialCinemaApp
    private val logger: DiagnosticLogger = RedactingDiagnosticLogger()
    private val configStore: AppConfigStore = EncryptedConfigStore(EncryptedPrefsStorage(appContext))
    private val okHttpClient: OkHttpClient = spatialApp?.sharedOkHttpClient ?: OkHttpClient()
    private val webDavCatalogCache: WebDavCatalogCache = FileWebDavCatalogCache(File(appContext.filesDir, "webdav_cache"))
    private val embyViewsCacheJson = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val embyViewsCacheDir: File by lazy {
        File(appContext.filesDir, "emby_views_cache").apply { mkdirs() }
    }

    private fun embyViewsCacheFile(serverId: String): File =
        File(embyViewsCacheDir, "${serverId.replace(Regex("[^A-Za-z0-9_-]"), "_")}.json")

    private val homePageSnapshotStore = HomePageSnapshotStore(appContext.filesDir)

    private fun deleteCachedEmbyLibraries(serverId: String) {
        if (serverId.isBlank()) return
        homePageSnapshotStore.delete(serverId)
        runCatching {
            val file = embyViewsCacheFile(serverId)
            if (file.exists()) {
                file.delete()
            }
        }
    }

    private fun readCachedEmbyLibraries(server: ServerConfig): List<MediaLibrary> {
        if (server.type != SourceType.EMBY) return emptyList()
        if (server.isLocked) {
            deleteCachedEmbyLibraries(server.id)
            return emptyList()
        }
        return runCatching {
            val file = embyViewsCacheFile(server.id)
            if (!file.isFile) return emptyList()
            val decoded = embyViewsCacheJson.decodeFromString<List<MediaLibrary>>(file.readText(Charsets.UTF_8))
            sanitizeEmbyLibrariesForDiskCache(decoded)
        }.getOrDefault(emptyList())
    }

    private fun writeCachedEmbyLibraries(server: ServerConfig, libraries: List<MediaLibrary>) {
        if (server.type != SourceType.EMBY) return
        if (server.isLocked) {
            deleteCachedEmbyLibraries(server.id)
            return
        }
        if (libraries.isEmpty()) return
        runCatching {
            val sanitized = sanitizeEmbyLibrariesForDiskCache(libraries)
            val file = embyViewsCacheFile(server.id)
            file.writeText(embyViewsCacheJson.encodeToString(sanitized), Charsets.UTF_8)
        }
    }

    @Volatile
    private var latestSecretsConfig: AppSecretsConfig = AppSecretsConfig()

    private val tmdbApiClient = TmdbApiClient(
        okHttpClient = okHttpClient,
        apiKeyProvider = { latestSecretsConfig.tmdbApiKey },
        logger = logger
    )
    private val aiMetadataClient = AiMetadataFallbackClient(
        okHttpClient = okHttpClient,
        configProvider = {
            AiClientConfig(
                baseUrl = latestSecretsConfig.aiBaseUrl,
                model = latestSecretsConfig.aiModel,
                apiKey = latestSecretsConfig.aiApiKey
            )
        },
        logger = logger
    )
    private val hybridScraperEngine = HybridScraperEngine(
        tmdbClient = tmdbApiClient,
        aiClient = aiMetadataClient,
        logger = logger
    )
    private val voiceSearchClient = DoubaoVoiceSearchClient(
        baseOkHttpClient = okHttpClient,
        logger = logger
    )

    private val playbackEngine = SpatialPlaybackEngine(appContext, logger)
    private val folderFormatPreferenceStore = FolderFormatPreferenceStore(appContext.filesDir)
    private val sessionCacheManager = CinemaSessionCacheManager()
    private val fallbackScrollPositions = ConcurrentHashMap<String, ScrollAnchor>()
    private val repositoryPoolLock = Any()
    private val repositoryByServerId = LinkedHashMap<String, MediaRepository>()
    private val repositoryConfigByServerId = LinkedHashMap<String, ServerConfig>()

    private var activeRepository: MediaRepository? = null
    private var lanConfigServer: LanConfigServer? = null
    private val isTogglingLanServer = AtomicBoolean(false)

    @Volatile
    private var sessionGeneration: Long = 0L

    @Volatile
    private var catalogReadyServerId: String? = null

    @Volatile
    private var activeScanServerId: String? = null

    @Volatile
    private var activeScrapeServerId: String? = null

    @Volatile
    private var lastVoiceAudioLevel: Float = 0f

    @Volatile
    private var lastVoiceAudioLevelEmitMs: Long = 0L

    @Volatile
    private var latestVrStereoRuntimeSnapshot: VrStereoRuntimeSnapshot = VrStereoRuntimeSnapshot()

    @Volatile
    private var lastVrStereoSnapshotEmitMs: Long = 0L

    @Volatile
    private var recordAudioPermissionRequester: (() -> Unit)? = null

    private var serverSwitchJob: Job? = null
    private var connectivityCheckJob: Job? = null
    private var catalogLoadJob: Job? = null
    private var latestShelvesJob: Job? = null
    private var homeShelvesJob: Job? = null
    private var voiceTestJob: Job? = null
    private var loadMoreJob: Job? = null
    private var detailLoadJob: Job? = null
    private var detailExtrasLoadJob: Job? = null
    private var collectionLoadJob: Job? = null
    private var episodeDetailHydrateJob: Job? = null
    private var webDavDirJob: Job? = null
    private var playbackStartJob: Job? = null
    private var playbackCompletedJob: Job? = null
    private val playbackLaunchToken = AtomicLong(0L)

    private sealed interface DetailOverlaySnapshot {
        data class ItemSnapshot(
            val item: MediaItem,
            val seasons: List<Season>,
            val selectedSeasonId: String?,
            val episodes: List<Episode>,
            val focusedEpisodeId: String?,
            val parts: List<MediaPartItem>,
            val collections: List<MediaItem>,
            val similarItems: List<MediaItem>
        ) : DetailOverlaySnapshot

        data class CollectionSnapshot(
            val collection: MediaItem,
            val items: List<MediaItem>
        ) : DetailOverlaySnapshot
    }

    private val detailNavStack = ArrayDeque<DetailOverlaySnapshot>()
    private var userSelectedSeasonInCurrentDetail: Boolean = false
    private var webDavScanJob: Job? = null
    private var searchDebounceJob: Job? = null
    private var progressHeartbeatJob: Job? = null
    private var hudAutoHideJob: Job? = null
    private var quickFeedbackJob: Job? = null
    private var persistVisualPrefsJob: Job? = null
    private var persistHomeSnapshotJob: Job? = null
    private var scrapeJob: Job? = null
    private var nextEpisodeCountdownJob: Job? = null
    private var lastBackHandledMs: Long = 0L
    private var activePlaybackSpec: PlaybackSpec? = null
    private var activePlaybackFolderKey: Pair<String, String>? = null

    private val _uiState = MutableStateFlow(CinemaUiState(isLoading = true))
    val uiState: StateFlow<CinemaUiState> = _uiState.asStateFlow()

    val playerState: StateFlow<PlayerUiState> = playbackEngine.state
    val assHandler: AssHandler get() = playbackEngine.assHandler

    init {
        initializeSession()
    }

    private fun initializeSession() {
        serverSwitchJob?.cancel()
        serverSwitchJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    statusMessage = null,
                    isPrivacyUnlocked = false
                )
            }
            // 后台预热子网前缀与目录格式记忆，绝不阻塞冷启动主路径
            launch(Dispatchers.IO) {
                runCatching { folderFormatPreferenceStore.get("_warmup", "/") }
                val subnet = runCatching { ServerAddressHelper.detectLocalSubnetPrefix() }.getOrNull()
                if (!subnet.isNullOrBlank()) {
                    _uiState.update { it.copy(localSubnetPrefix = subnet) }
                }
            }
            val config = withContext(Dispatchers.IO) {
                configStore.loadConfig()
            }
            applySecretsToState(config, null)
            val servers = config.servers
            val hasPin = PrivacyLockHelper.hasConfiguredPin(config.privacyPinHash)
            val targetServer = PrivacyLockHelper.pickStartupServer(
                servers = servers,
                savedActiveServerId = config.activeServerId,
                hasPin = hasPin,
                isPrivacyUnlocked = false
            )

            if (targetServer != null) {
                connectToServer(targetServer, allServers = servers)
            } else {
                // 未配置媒体源，或全部媒体源均已上锁：绝不提前连接或拉取任何已锁来源数据
                clearActiveSession(allServers = servers, notice = null)
            }
        }
    }

    private fun resolveEffectiveVolcAsrConfig(config: AppSecretsConfig = latestSecretsConfig): DoubaoAsrConfig {
        val hasUserOverride = config.volcAsrAccessToken.isNotBlank()
        if (hasUserOverride) {
            return DoubaoAsrConfig(
                appId = config.volcAsrAppId.trim(),
                accessToken = config.volcAsrAccessToken.trim(),
                resourceId = config.volcAsrResourceId.trim().ifBlank { AppSecretsConfig.DEFAULT_VOLC_ASR_RESOURCE_ID }
            )
        }
        return DoubaoAsrConfig(
            appId = BuildConfig.DEFAULT_VOLC_ASR_APP_ID.trim(),
            accessToken = BuildConfig.DEFAULT_VOLC_ASR_ACCESS_TOKEN.trim(),
            resourceId = BuildConfig.DEFAULT_VOLC_ASR_RESOURCE_ID.trim()
                .ifBlank { AppSecretsConfig.DEFAULT_VOLC_ASR_RESOURCE_ID }
        )
    }

    private fun applySecretsToState(config: AppSecretsConfig, subnet: String? = null) {
        val preservePendingPrefs = persistVisualPrefsJob?.isActive == true
        val currentSnap = _uiState.value
        val clampedAntiDrift = if (preservePendingPrefs) {
            currentSnap.controllerAntiDrift.clamped()
        } else {
            config.controllerAntiDrift.clamped()
        }
        val effectiveHandMicrogestures = if (preservePendingPrefs) {
            currentSnap.handMicrogesturesEnabled
        } else {
            config.handMicrogesturesEnabled
        }
        val effectiveHideControllersDuringPlayback = if (preservePendingPrefs) {
            currentSnap.hideControllersDuringPlayback
        } else {
            config.hideControllersDuringPlayback
        }
        val effectiveVrAutofocus = if (preservePendingPrefs) {
            currentSnap.vrAutofocusConfig
        } else {
            config.vrAutofocusConfig
        }
        val clampedSub = if (preservePendingPrefs) {
            SubtitleTuningConfig(
                scaleFactor = currentSnap.subtitleScale,
                fontSizeSp = currentSnap.subtitleFontSizeSp,
                distanceMeters = currentSnap.subtitleDistanceMeters,
                verticalOffsetDeg = currentSnap.subtitleVerticalOffsetDeg,
                bgAlpha = currentSnap.subtitleBgAlpha
            ).clamped()
        } else {
            config.subtitleTuningConfig.clamped()
        }
        val clampedDisplay = if (preservePendingPrefs) {
            CinemaDisplayConfig(
                screenDistanceMeters = currentSnap.screenDistanceMeters,
                screenScale = currentSnap.screenScale,
                browserDistanceMeters = currentSnap.browserDistanceMeters,
                browserScale = currentSnap.browserScale
            ).clamped()
        } else {
            config.cinemaDisplayConfig.clamped()
        }
        latestSecretsConfig = config.copy(
            controllerAntiDrift = clampedAntiDrift,
            handMicrogesturesEnabled = effectiveHandMicrogestures,
            hideControllersDuringPlayback = effectiveHideControllersDuringPlayback,
            videoColorConfig = VideoColorConfig(),
            vrAutofocusConfig = effectiveVrAutofocus,
            subtitleTuningConfig = clampedSub,
            cinemaDisplayConfig = clampedDisplay
        )
        ControllerDriftFilter.updateConfig(clampedAntiDrift)
        val hasPin = PrivacyLockHelper.hasConfiguredPin(config.privacyPinHash)
        val effectiveVoice = resolveEffectiveVolcAsrConfig(config)
        val preserveActiveVideoColor = playbackEngine.state.value.isActive
        _uiState.update { state ->
            state.copy(
                localSubnetPrefix = subnet ?: state.localSubnetPrefix,
                tmdbApiKey = config.tmdbApiKey,
                aiBaseUrl = config.aiBaseUrl,
                aiModel = config.aiModel,
                aiApiKey = config.aiApiKey,
                volcAsrAppId = effectiveVoice.appId,
                volcAsrAccessToken = effectiveVoice.accessToken,
                volcAsrResourceId = effectiveVoice.effectiveResourceId(),
                aiTokenBudget = aiMetadataClient.getTokenBudgetState(),
                hasPrivacyPin = hasPin,
                controllerAntiDrift = if (preservePendingPrefs) state.controllerAntiDrift else clampedAntiDrift,
                handMicrogesturesEnabled = if (preservePendingPrefs) state.handMicrogesturesEnabled else effectiveHandMicrogestures,
                hideControllersDuringPlayback = if (preservePendingPrefs) state.hideControllersDuringPlayback else effectiveHideControllersDuringPlayback,
                embyPosterAspect = config.embyPosterAspect,
                // HDR 亮度/色调映射不持久化记忆，但播放期间保存其他设置时绝不清空用户当前调校
                videoColorConfig = if (preserveActiveVideoColor) state.videoColorConfig else VideoColorConfig(),
                vrAutofocusConfig = if (preservePendingPrefs) state.vrAutofocusConfig else effectiveVrAutofocus,
                screenDistanceMeters = if (preservePendingPrefs) state.screenDistanceMeters else clampedDisplay.screenDistanceMeters,
                screenScale = if (preservePendingPrefs) state.screenScale else clampedDisplay.screenScale,
                browserDistanceMeters = if (preservePendingPrefs) state.browserDistanceMeters else clampedDisplay.browserDistanceMeters,
                browserScale = if (preservePendingPrefs) state.browserScale else clampedDisplay.browserScale,
                subtitleScale = if (preservePendingPrefs) state.subtitleScale else clampedSub.scaleFactor,
                subtitleFontSizeSp = if (preservePendingPrefs) state.subtitleFontSizeSp else clampedSub.fontSizeSp,
                subtitleDistanceMeters = if (preservePendingPrefs) state.subtitleDistanceMeters else clampedSub.distanceMeters,
                subtitleVerticalOffsetDeg = if (preservePendingPrefs) state.subtitleVerticalOffsetDeg else clampedSub.verticalOffsetDeg,
                subtitleBgAlpha = if (preservePendingPrefs) state.subtitleBgAlpha else clampedSub.bgAlpha
            )
        }
    }

    private fun createRepository(server: ServerConfig): MediaRepository = when (server.type) {
        SourceType.EMBY -> EmbyRepository(
            initialServer = server,
            okHttpClient = okHttpClient,
            logger = logger,
            formatDetector = VideoProjectionDetector::detect
        )
        SourceType.WEBDAV -> WebDavRepository(
            initialServer = server,
            okHttpClient = okHttpClient,
            logger = logger,
            catalogCache = webDavCatalogCache,
            formatDetector = VideoProjectionDetector::detect,
            strictFavoriteLibraries = true
        )
    }

    private inline fun <T> runCatchingCancellable(block: () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }

    private fun isServerPrivacyBlocked(server: ServerConfig?): Boolean {
        if (server == null || !server.isLocked) return false
        val state = _uiState.value
        val hasPin = state.hasPrivacyPin || PrivacyLockHelper.hasConfiguredPin(latestSecretsConfig.privacyPinHash)
        return PrivacyLockHelper.isServerAccessBlocked(
            server = server,
            hasPin = hasPin,
            isPrivacyUnlocked = state.isPrivacyUnlocked
        )
    }

    private fun pushDetailNavSnapshot(snapshot: DetailOverlaySnapshot) {
        while (detailNavStack.size >= MAX_DETAIL_NAV_STACK_DEPTH) {
            detailNavStack.removeFirst()
        }
        detailNavStack.addLast(snapshot)
    }

    private fun getOrCreateRepository(server: ServerConfig): MediaRepository = synchronized(repositoryPoolLock) {
        val existingConfig = repositoryConfigByServerId[server.id]
        val existingRepo = repositoryByServerId[server.id]
        if (existingRepo != null && existingConfig == server) {
            return existingRepo
        }
        val created = createRepository(server)
        repositoryByServerId[server.id] = created
        repositoryConfigByServerId[server.id] = server
        created
    }

    private fun registerRepository(server: ServerConfig, repo: MediaRepository) = synchronized(repositoryPoolLock) {
        repositoryByServerId[server.id] = repo
        repositoryConfigByServerId[server.id] = server
    }

    private fun updateCachedRepositoryConfig(server: ServerConfig) = synchronized(repositoryPoolLock) {
        repositoryConfigByServerId[server.id] = server
    }

    private fun removeCachedRepository(serverId: String) = synchronized(repositoryPoolLock) {
        repositoryByServerId.remove(serverId)
        repositoryConfigByServerId.remove(serverId)
    }

    private fun getCachedRepository(serverId: String): MediaRepository? = synchronized(repositoryPoolLock) {
        repositoryByServerId[serverId]
    }

    private fun syncActiveSourceAuth(server: ServerConfig?) {
        spatialApp?.activeWebDavServer = server?.takeIf { it.type == SourceType.WEBDAV }
    }

    private fun cancelActiveCatalogTasks() {
        connectivityCheckJob?.cancel()
        connectivityCheckJob = null
        catalogLoadJob?.cancel()
        catalogLoadJob = null
        latestShelvesJob?.cancel()
        latestShelvesJob = null
        homeShelvesJob?.cancel()
        homeShelvesJob = null
        loadMoreJob?.cancel()
        loadMoreJob = null
        detailLoadJob?.cancel()
        detailLoadJob = null
        detailExtrasLoadJob?.cancel()
        detailExtrasLoadJob = null
        collectionLoadJob?.cancel()
        collectionLoadJob = null
        detailNavStack.clear()
        episodeDetailHydrateJob?.cancel()
        episodeDetailHydrateJob = null
        webDavDirJob?.cancel()
        webDavDirJob = null
        webDavScanJob?.cancel()
        webDavScanJob = null
        activeScanServerId = null
        scrapeJob?.cancel()
        scrapeJob = null
        activeScrapeServerId = null
        searchDebounceJob?.cancel()
        searchDebounceJob = null
    }

    private fun snapshotCurrentServerIntoCache() {
        val state = _uiState.value
        val activeServer = state.activeServer ?: return
        // 严禁在服务器尚处于冷切换中/未就绪时回写缓存，防止旧服务器的媒体库或空状态污染目标服务器缓存
        if (catalogReadyServerId != activeServer.id) return
        val cache = sessionCacheManager.forServer(activeServer.id)
        cache.libraries = state.libraries
        cache.continueWatching = state.continueWatching
        cache.latestShelves = state.latestShelves
        cache.homeRandomPicks = state.homeRandomPicks
        cache.homeLatestMovies = if (activeServer.type == SourceType.WEBDAV) state.homeLatestMovies else emptyList()
        cache.homeLatestShows = if (activeServer.type == SourceType.WEBDAV) state.homeLatestShows else emptyList()
        cache.lastDestination = state.destination
        cache.lastSelectedLibraryId = state.selectedLibraryId
        cache.lastLibraryViewMode = state.libraryViewMode
        cache.embyFolderStack = state.embyFolderStack
        cache.lastSortBy = state.sortBy
        cache.lastSortDirection = state.sortDirection
        cache.lastSearchQuery = state.searchQuery
        cache.webDavCurrentDir = state.webDavCurrentDir
        cache.webDavLastScanEpochMs = state.webDavLastScanEpochMs
        flushHomeSnapshot(blocking = false)
    }

    private fun schedulePersistHomeSnapshot(targetServerId: String? = _uiState.value.activeServer?.id) {
        val serverId = targetServerId?.takeIf { it.isNotBlank() } ?: return
        persistHomeSnapshotJob?.cancel()
        persistHomeSnapshotJob = viewModelScope.launch {
            delay(350L)
            persistActiveHomeSnapshotNow(expectedServerId = serverId, blocking = false)
        }
    }

    /**
     * 在应用退到后台（`onStop`）、切服或销毁时立即落盘当前首页轻快照，确保下次冷启动 0ms 呈现上次退出时的首页状态。
     */
    fun flushHomeSnapshot(blocking: Boolean = false) {
        persistHomeSnapshotJob?.cancel()
        persistHomeSnapshotJob = null
        persistActiveHomeSnapshotNow(expectedServerId = _uiState.value.activeServer?.id, blocking = blocking)
    }

    private fun persistActiveHomeSnapshotNow(expectedServerId: String?, blocking: Boolean) {
        val state = _uiState.value
        val server = state.activeServer ?: return
        if (expectedServerId != null && server.id != expectedServerId) return
        if (catalogReadyServerId != server.id) return
        if (server.isLocked) {
            homePageSnapshotStore.delete(server.id)
            return
        }
        val cache = sessionCacheManager.forServer(server.id)
        val libs = if (state.libraries.isNotEmpty()) state.libraries else cache.libraries
        val cw = if (state.continueWatching.isNotEmpty()) state.continueWatching else cache.continueWatching
        val randomPicks = if (state.homeRandomPicks.isNotEmpty()) state.homeRandomPicks else cache.homeRandomPicks
        val latestMovies = if (server.type == SourceType.WEBDAV) {
            if (state.homeLatestMovies.isNotEmpty()) state.homeLatestMovies else cache.homeLatestMovies
        } else {
            emptyList()
        }
        val latestShows = if (server.type == SourceType.WEBDAV) {
            if (state.homeLatestShows.isNotEmpty()) state.homeLatestShows else cache.homeLatestShows
        } else {
            emptyList()
        }
        val embyShelves = if (server.type == SourceType.EMBY) {
            if (state.latestShelves.isNotEmpty()) state.latestShelves else cache.latestShelves
        } else {
            emptyList()
        }
        if (libs.isEmpty() && cw.isEmpty() && randomPicks.isEmpty() && latestMovies.isEmpty() && latestShows.isEmpty() && embyShelves.isEmpty()) {
            return
        }
        homePageSnapshotStore.save(
            server = server,
            libraries = libs,
            continueWatching = cw,
            homeRandomPicks = randomPicks,
            homeLatestMovies = latestMovies,
            homeLatestShows = latestShows,
            latestShelves = embyShelves,
            webDavLastScanEpochMs = maxOf(state.webDavLastScanEpochMs, cache.webDavLastScanEpochMs),
            blocking = blocking
        )
    }

    private fun resolveDefaultDestination(
        serverType: SourceType,
        libraries: List<MediaLibrary>
    ): Pair<AppDestination, String?> =
        ServerSwitchStatePolicy.resolveDefaultDestination(serverType, libraries)

    private fun resolveRestoredDestination(
        serverType: SourceType,
        libraries: List<MediaLibrary>,
        cachedDestination: AppDestination?,
        cachedSelectedLibraryId: String?
    ): Pair<AppDestination, String?> =
        ServerSwitchStatePolicy.resolveRestoredDestination(
            serverType = serverType,
            libraries = libraries,
            cachedDestination = cachedDestination,
            cachedSelectedLibraryId = cachedSelectedLibraryId
        )

    private fun isEmbyAuthRejectedError(error: Throwable, server: ServerConfig? = null): Boolean {
        var cur: Throwable? = error
        var depth = 0
        while (cur != null && depth < 6) {
            if (cur is EmbyApiException) {
                if (cur.statusCode == 401 || cur.statusCode == 403) return true
                // 部分 Emby 服务端在 userId 变更/失效或旧会话失活时会返回 400/404；若有账密则自动重登换取新 token/userId
                if ((cur.statusCode == 400 || cur.statusCode == 404) &&
                    server != null &&
                    (server.username.isNotBlank() || server.password.isNotEmpty())
                ) {
                    return true
                }
                return false
            }
            cur = cur.cause
            depth++
        }
        return false
    }

    private fun resetRepositoryConnections(repo: MediaRepository?) {
        when (repo) {
            is EmbyRepository -> repo.resetConnections()
            is WebDavRepository -> repo.resetConnections()
            else -> Unit
        }
    }

    private fun scheduleTransientStatusAutoClear(expectedGen: Long, messageToClear: String, delayMs: Long = 2_400L) {
        viewModelScope.launch {
            delay(delayMs)
            if (sessionGeneration != expectedGen) return@launch
            _uiState.update { state ->
                if (state.statusMessage == messageToClear) state.copy(statusMessage = null) else state
            }
        }
    }

    private fun launchWebDavConnectivityCheck(
        server: ServerConfig,
        repo: WebDavRepository,
        expectedGen: Long,
        onConnected: (() -> Unit)? = null
    ) {
        connectivityCheckJob?.cancel()
        connectivityCheckJob = viewModelScope.launch {
            val checkResult = withContext(Dispatchers.IO) {
                repo.checkConnectivity()
            }
            if (sessionGeneration != expectedGen) return@launch
            checkResult.onSuccess {
                val connectedMsg = "已连接「${server.name}」"
                _uiState.update { state ->
                    if (state.activeServer?.id != server.id) state
                    else state.copy(
                        serverConnectionStatus = ServerConnectionStatus.CONNECTED,
                        serverConnectionError = null,
                        isTestingServer = false,
                        statusMessage = if (state.statusMessage.isNullOrBlank() ||
                            state.statusMessage.startsWith("正在连接") ||
                            state.statusMessage.startsWith("正在切换") ||
                            state.statusMessage.startsWith("正在重新连接")
                        ) {
                            connectedMsg
                        } else {
                            state.statusMessage
                        }
                    )
                }
                scheduleTransientStatusAutoClear(expectedGen, connectedMsg)
                onConnected?.invoke()
            }.onFailure { error ->
                val reason = ServerAddressHelper.describeConnectionError(error)
                logger.log(TAG, "WebDAV connectivity check failed for server id=${server.id}", error)
                _uiState.update { state ->
                    if (state.activeServer?.id != server.id) state
                    else state.copy(
                        serverConnectionStatus = ServerConnectionStatus.FAILED,
                        serverConnectionError = reason,
                        isLoading = false,
                        isHomeShelvesLoading = false,
                        isTestingServer = false,
                        webDavDirLoading = false,
                        statusMessage = "无法连接「${server.name}」：$reason"
                    )
                }
            }
        }
    }

    private suspend fun enterWebDavSessionLocalFirst(
        server: ServerConfig,
        allServers: List<ServerConfig>,
        expectedGen: Long,
        persistActive: Boolean,
        notice: String? = null
    ) {
        val repo = getOrCreateRepository(server) as WebDavRepository
        repo.updateServerConfig(server)
        registerRepository(server, repo)
        activeRepository = repo
        syncActiveSourceAuth(server)

        // 先行持久化活跃服务器 ID，确保切服立即落盘且绝不静默回退
        if (persistActive && !server.isLocked) {
            withContext(Dispatchers.IO) {
                configStore.setActiveServer(server.id)
            }
            if (sessionGeneration != expectedGen) return
        }

        // 极速冷启动：优先仅读 ~40KB 轻量「上次退出首页快照」（<5ms），直接恢复上次退出时的首页状态，
        // 绝不为了渲染首页去反序列化数 MB 整库索引或全量重建目录树！
        val hydrateStartMs = System.currentTimeMillis()
        val currentSort = _uiState.value.sortBy
        val currentSortDir = _uiState.value.sortDirection
        val quickLibraries = buildList {
            val favs = server.favoriteDirs.map(WebDavPathUtils::normalizePath).distinct()
            if (favs.isNotEmpty()) {
                add(MediaLibrary(id = WebDavRepository.AGGREGATED_LIBRARY_ID, name = "全部影片", collectionType = "all"))
                favs.forEach { dir ->
                    val label = if (dir == "/") "根目录" else dir.trimEnd('/').substringAfterLast('/')
                    add(MediaLibrary(id = dir, name = label.ifBlank { dir }, collectionType = "folders"))
                }
            }
        }
        val persistedHome = if (quickLibraries.isNotEmpty()) {
            withContext(Dispatchers.IO) { homePageSnapshotStore.load(server) }
        } else {
            null
        }
        if (sessionGeneration != expectedGen) return

        val initialLibraries = persistedHome?.libraries?.takeIf { it.isNotEmpty() } ?: quickLibraries
        val (targetDest, targetLibId) = resolveDefaultDestination(SourceType.WEBDAV, initialLibraries)
        val cache = sessionCacheManager.forServer(server.id)
        cache.libraries = initialLibraries
        cache.lastDestination = targetDest
        cache.lastSelectedLibraryId = targetLibId
        cache.lastLibraryViewMode = LibraryViewMode.ALL
        cache.embyFolderStack = emptyList()
        cache.lastSortBy = currentSort
        cache.lastSortDirection = currentSortDir
        cache.lastSearchQuery = ""
        cache.webDavCurrentDir = "/"
        cache.catalogLoadedAtMs = System.currentTimeMillis()
        if (persistedHome != null && persistedHome.hasHomeContent) {
            cache.continueWatching = persistedHome.continueWatching
            cache.homeRandomPicks = persistedHome.homeRandomPicks
            cache.homeLatestMovies = persistedHome.homeLatestMovies
            cache.homeLatestShows = persistedHome.homeLatestShows
            cache.webDavLastScanEpochMs = persistedHome.webDavLastScanEpochMs
        }
        val hasInstantHomeSnapshot = targetDest == AppDestination.Home && (
            cache.homeLatestMovies.isNotEmpty() ||
                cache.homeLatestShows.isNotEmpty() ||
                cache.homeRandomPicks.isNotEmpty() ||
                cache.continueWatching.isNotEmpty()
            )
        catalogReadyServerId = server.id

        _uiState.update { state ->
            ServerSwitchStatePolicy.buildColdSwitchState(
                current = state,
                allServers = allServers,
                targetServer = server,
                preloadedLibraries = initialLibraries,
                preloadedContinueWatching = cache.continueWatching,
                preloadedHomeRandomPicks = cache.homeRandomPicks,
                preloadedHomeLatestMovies = cache.homeLatestMovies,
                preloadedHomeLatestShows = cache.homeLatestShows,
                preloadedWebDavLastScanMs = cache.webDavLastScanEpochMs,
                isTestingServer = !hasInstantHomeSnapshot,
                statusMessage = notice,
                serverConnectionStatus = if (hasInstantHomeSnapshot) ServerConnectionStatus.CONNECTED else ServerConnectionStatus.CONNECTING,
                serverConnectionError = null,
                isHomeShelvesLoading = targetDest == AppDestination.Home && !hasInstantHomeSnapshot
            ).copy(
                isLoading = false,
                isHomeShelvesLoading = targetDest == AppDestination.Home && !hasInstantHomeSnapshot
            )
        }

        if (targetDest == AppDestination.WebDavFiles) {
            loadWebDavDirectoryInternal(
                serverId = server.id,
                repo = repo,
                path = "/",
                forceRefresh = true,
                expectedGen = expectedGen
            )
            return
        }

        if (hasInstantHomeSnapshot) {
            logger.log(
                TAG,
                "WebDAV instant home snapshot restored in ${System.currentTimeMillis() - hydrateStartMs}ms " +
                    "(server=${server.id}, libs=${initialLibraries.size}, cw=${cache.continueWatching.size}, " +
                    "movies=${cache.homeLatestMovies.size}, shows=${cache.homeLatestShows.size})"
            )
            // 已 0ms 呈现上次退出时的完整首页：仅做极轻量连通探测，绝不为了显示首页去反序列化整库！
            // 用户进入具体媒体库/电影/剧集/详情/播放/刷新时再按需懒加载完整索引。
            launchWebDavConnectivityCheck(
                server = server,
                repo = repo,
                expectedGen = expectedGen,
                onConnected = null
            )
            return
        }

        // 首次启动（尚无首页轻快照）：保持明确的首页加载态（绝不误显“无内容”），一次性从本地索引或首次扫库生成并持久化轻快照
        viewModelScope.launch {
            val (localLibraries, localContinue, localScanMs) = withContext(Dispatchers.IO) {
                val libs = repo.getLibraries().getOrDefault(quickLibraries)
                val cw = repo.getContinueWatching(limit = 16).getOrDefault(emptyList())
                val scanMs = repo.getLastFullScanEpochMs()
                Triple(libs, cw, scanMs)
            }
            if (sessionGeneration != expectedGen) return@launch

            cache.libraries = localLibraries
            cache.continueWatching = localContinue
            cache.webDavLastScanEpochMs = localScanMs
            _uiState.update { state ->
                if (state.activeServer?.id != server.id) state
                else state.copy(
                    libraries = localLibraries,
                    continueWatching = localContinue,
                    webDavLastScanEpochMs = localScanMs
                )
            }
            logger.log(
                TAG,
                "WebDAV first-time local cache hydrated async in ${System.currentTimeMillis() - hydrateStartMs}ms " +
                    "(server=${server.id}, libs=${localLibraries.size}, cw=${localContinue.size})"
            )

            if (localLibraries.isNotEmpty()) {
                launchHomeShelvesFetch(
                    serverId = server.id,
                    repo = repo,
                    expectedGen = expectedGen,
                    forceRefreshRandom = false
                )
            } else {
                _uiState.update { state ->
                    if (state.activeServer?.id != server.id) state
                    else state.copy(isHomeShelvesLoading = false)
                }
            }
        }

        // 后台轻量探活（不触发全库强扫；仅当目标库完全未建立本地缓存时才按需扫库）
        launchWebDavConnectivityCheck(
            server = server,
            repo = repo,
            expectedGen = expectedGen,
            onConnected = {
                if (sessionGeneration == expectedGen && targetLibId != null) {
                    val hasAnyLocalData = _uiState.value.homeLatestMovies.isNotEmpty() ||
                        _uiState.value.homeLatestShows.isNotEmpty() ||
                        _uiState.value.continueWatching.isNotEmpty()
                    if (!hasAnyLocalData && _uiState.value.destination == AppDestination.Home) {
                        viewModelScope.launch {
                            val hasFresh = withContext(Dispatchers.IO) {
                                repo.hasFreshPersistedIndex(targetLibId, maxAgeMs = 0L)
                            }
                            if (sessionGeneration == expectedGen && !hasFresh) {
                                loadLibraryContent(
                                    server = server,
                                    repo = repo,
                                    libraryId = targetLibId,
                                    query = "",
                                    sortBy = currentSort,
                                    expectedGen = expectedGen,
                                    forceRefresh = false,
                                    preserveExistingOnScreen = false,
                                    viewMode = LibraryViewMode.ALL,
                                    folderId = null
                                )
                            }
                        }
                    }
                }
            }
        )
    }

    private suspend fun connectToServer(
        server: ServerConfig,
        allServers: List<ServerConfig>
    ) {
        sessionGeneration += 1L
        val expectedGen = sessionGeneration
        cancelActiveCatalogTasks()
        catalogReadyServerId = null
        logger.log(TAG, "Connecting to ${server.type} server id=${server.id}")

        if (server.type == SourceType.WEBDAV) {
            enterWebDavSessionLocalFirst(
                server = server,
                allServers = allServers,
                expectedGen = expectedGen,
                persistActive = false,
                notice = null
            )
            return
        }

        val cachedHomeSnapshot = if (server.type == SourceType.EMBY && server.accessToken.isNotBlank() && server.userId.isNotBlank()) {
            withContext(Dispatchers.IO) { homePageSnapshotStore.load(server) }
        } else {
            null
        }
        val cachedEmbyLibs = cachedHomeSnapshot?.libraries?.takeIf { it.isNotEmpty() }
            ?: if (server.type == SourceType.EMBY && server.accessToken.isNotBlank() && server.userId.isNotBlank()) {
                withContext(Dispatchers.IO) { readCachedEmbyLibraries(server) }
            } else {
                emptyList()
            }
        if (sessionGeneration != expectedGen) return

        val repo = getOrCreateRepository(server)
        val hasEmbyHomeSnapshot = cachedHomeSnapshot != null && cachedHomeSnapshot.hasHomeContent
        if (cachedEmbyLibs.isNotEmpty() || hasEmbyHomeSnapshot) {
            // 命中本地轻量首页退出快照：0ms 立即完整恢复上次退出时的 Emby 首页（海报直击 Coil 本地缓存），
            // 绝不卡在连接页、绝不显示「无内容」误导用户！
            registerRepository(server, repo)
            activeRepository = repo
            syncActiveSourceAuth(server)
            val cache = sessionCacheManager.forServer(server.id)
            cache.libraries = cachedEmbyLibs
            cache.lastDestination = AppDestination.Home
            cache.lastSelectedLibraryId = cachedEmbyLibs.firstOrNull()?.id
            cache.homeLatestMovies = emptyList()
            cache.homeLatestShows = emptyList()
            if (cachedHomeSnapshot != null) {
                cache.continueWatching = cachedHomeSnapshot.continueWatching
                cache.homeRandomPicks = cachedHomeSnapshot.homeRandomPicks
                cache.latestShelves = cachedHomeSnapshot.latestShelves
            }
            catalogReadyServerId = server.id
            _uiState.update { state ->
                ServerSwitchStatePolicy.buildColdSwitchState(
                    current = state,
                    allServers = allServers,
                    targetServer = server,
                    preloadedLibraries = cachedEmbyLibs,
                    preloadedContinueWatching = cache.continueWatching,
                    preloadedLatestShelves = cache.latestShelves,
                    preloadedHomeRandomPicks = cache.homeRandomPicks,
                    isTestingServer = false,
                    statusMessage = null,
                    serverConnectionStatus = ServerConnectionStatus.CONNECTED,
                    serverConnectionError = null,
                    isHomeShelvesLoading = !hasEmbyHomeSnapshot
                ).copy(
                    isLoading = false,
                    isHomeShelvesLoading = !hasEmbyHomeSnapshot
                )
            }
        } else {
            _uiState.update { state ->
                ServerSwitchStatePolicy.buildColdSwitchState(
                    current = state,
                    allServers = allServers,
                    targetServer = server,
                    isTestingServer = true,
                    statusMessage = "正在连接「${server.name}」...",
                    serverConnectionStatus = ServerConnectionStatus.CONNECTING,
                    serverConnectionError = null,
                    isHomeShelvesLoading = true
                )
            }
        }

        val needsAuth = server.accessToken.isBlank() || server.userId.isBlank()

        val readyServer: ServerConfig = if (needsAuth) {
            val authResult = withContext(Dispatchers.IO) { repo.authenticate(server) }
            if (sessionGeneration != expectedGen) return
            val authed = authResult.getOrElse { error ->
                val reason = ServerAddressHelper.describeConnectionError(error)
                logger.log(TAG, "${server.type} authentication failed for server id=${server.id}", error)
                activeRepository = repo
                syncActiveSourceAuth(null)
                _uiState.update {
                    it.copy(
                        servers = allServers,
                        activeServer = server,
                        serverConnectionStatus = ServerConnectionStatus.FAILED,
                        serverConnectionError = reason,
                        libraries = emptyList(),
                        selectedLibraryId = null,
                        continueWatching = emptyList(),
                        items = emptyList(),
                        totalItemsCount = 0,
                        hasMoreItems = false,
                        isLoading = false,
                        isHomeShelvesLoading = false,
                        isTestingServer = false,
                        statusMessage = "无法连接「${server.name}」：$reason"
                    )
                }
                return
            }
            val updatedConfig = withContext(Dispatchers.IO) {
                val upserted = configStore.upsertServer(authed)
                if (!authed.isLocked) {
                    configStore.setActiveServer(authed.id)
                } else {
                    upserted
                }
            }
            if (sessionGeneration != expectedGen) return
            latestSecretsConfig = updatedConfig
            _uiState.update { state ->
                state.copy(
                    servers = updatedConfig.servers,
                    activeServer = authed,
                    isTestingServer = false
                )
            }
            authed
        } else {
            _uiState.update { it.copy(isTestingServer = false) }
            server
        }

        syncActiveSourceAuth(readyServer)
        val readyRepo = if (readyServer == server) repo else createRepository(readyServer)
        registerRepository(readyServer, readyRepo)
        activeRepository = readyRepo
        loadCatalog(
            server = readyServer,
            repo = readyRepo,
            expectedGen = expectedGen,
            notice = null,
            allowAuthRetryOn401 = !needsAuth
        )
    }

    private fun clearActiveSession(
        allServers: List<ServerConfig>,
        notice: String?
    ) {
        serverSwitchJob?.cancel()
        serverSwitchJob = null
        sessionGeneration += 1L
        catalogReadyServerId = null
        cancelActiveCatalogTasks()
        detailNavStack.clear()
        userSelectedSeasonInCurrentDetail = false
        activeRepository = null
        activePlaybackFolderKey = null
        syncActiveSourceAuth(null)
        _uiState.update {
            clearDetailOverlayFields(it).copy(
                servers = allServers,
                activeServer = null,
                serverConnectionStatus = ServerConnectionStatus.IDLE,
                serverConnectionError = null,
                libraries = emptyList(),
                selectedLibraryId = null,
                destination = AppDestination.Home,
                continueWatching = emptyList(),
                items = emptyList(),
                totalItemsCount = 0,
                hasMoreItems = false,
                isLoadingMore = false,
                isDetailLoading = false,
                selectedItem = null,
                seasons = emptyList(),
                selectedSeasonId = null,
                episodes = emptyList(),
                latestShelves = emptyList(),
                homeRandomPicks = emptyList(),
                homeLatestMovies = emptyList(),
                homeLatestShows = emptyList(),
                libraryViewMode = LibraryViewMode.ALL,
                embyFolderStack = emptyList(),
                scrapeProgress = null,
                scrapeActivityLog = emptyList(),
                showScrapeDetailSheet = false,
                activeTaskBanner = null,
                showWebDavBrowser = false,
                webDavCurrentDir = "/",
                webDavDirEntries = emptyList(),
                webDavDirError = null,
                webDavLastScanEpochMs = 0L,
                isLoading = false,
                isHomeShelvesLoading = false,
                statusMessage = notice
            )
        }
    }

    private suspend fun loadCatalog(
        server: ServerConfig,
        repo: MediaRepository,
        expectedGen: Long,
        notice: String? = null,
        preloadedLibraries: List<MediaLibrary>? = null,
        allowAuthRetryOn401: Boolean = true
    ) {
        var effectiveServer = server
        var effectiveRepo = repo
        val cache = sessionCacheManager.forServer(effectiveServer.id)
        if (!cache.hasCatalogSnapshot) {
            _uiState.update { it.copy(isLoading = true) }
        }

        val librariesResult = if (preloadedLibraries != null) {
            Result.success(preloadedLibraries)
        } else {
            val initialResult = withContext(Dispatchers.IO) { effectiveRepo.getLibraries() }
            if (initialResult.isFailure &&
                effectiveServer.type == SourceType.EMBY &&
                allowAuthRetryOn401 &&
                isEmbyAuthRejectedError(initialResult.exceptionOrNull()!!, effectiveServer)
            ) {
                // 仅在 HTTP 401/403 令牌失效时重新登录，网络/超时/TLS 错误立即快速失败
                val reAuthResult = withContext(Dispatchers.IO) {
                    runCatchingCancellable {
                        val reAuthed = effectiveRepo.authenticate(effectiveServer).getOrThrow()
                        val updatedCfg = configStore.upsertServer(reAuthed)
                        latestSecretsConfig = updatedCfg
                        reAuthed to updatedCfg
                    }
                }
                if (sessionGeneration != expectedGen) return
                reAuthResult.fold(
                    onSuccess = { (reAuthed, updatedCfg) ->
                        effectiveServer = reAuthed
                        effectiveRepo = if (reAuthed == server) repo else createRepository(reAuthed)
                        registerRepository(reAuthed, effectiveRepo)
                        activeRepository = effectiveRepo
                        syncActiveSourceAuth(reAuthed)
                        _uiState.update { state ->
                            state.copy(
                                servers = updatedCfg.servers,
                                activeServer = reAuthed
                            )
                        }
                        withContext(Dispatchers.IO) { effectiveRepo.getLibraries() }
                    },
                    onFailure = { authErr -> Result.failure(authErr) }
                )
            } else {
                initialResult
            }
        }
        if (sessionGeneration != expectedGen) return

        val finalServer = effectiveServer
        val finalRepo = effectiveRepo
        val finalWebDavRepo = finalRepo as? WebDavRepository

        val libraries = librariesResult.getOrElse { error ->
            val reason = ServerAddressHelper.describeConnectionError(error)
            logger.log(TAG, "Failed to fetch libraries for server id=${finalServer.id}", error)
            _uiState.update {
                it.copy(
                    activeServer = finalServer,
                    serverConnectionStatus = ServerConnectionStatus.FAILED,
                    serverConnectionError = reason,
                    isLoading = false,
                    isHomeShelvesLoading = false,
                    isTestingServer = false,
                    statusMessage = "无法连接「${finalServer.name}」：$reason"
                )
            }
            return
        }

        if (finalServer.type == SourceType.EMBY && !finalServer.isLocked && libraries.isNotEmpty()) {
            viewModelScope.launch(Dispatchers.IO) {
                writeCachedEmbyLibraries(finalServer, libraries)
            }
        }

        val currentDest = _uiState.value.destination
        val userAlreadyNavigatedAway = _uiState.value.activeServer?.id == finalServer.id &&
            currentDest != AppDestination.Home &&
            currentDest != AppDestination.WebDavFiles
        val (defaultDest, defaultLibId) = resolveDefaultDestination(finalServer.type, libraries)
        val targetDest = if (userAlreadyNavigatedAway) currentDest else defaultDest
        val targetLibId = if (userAlreadyNavigatedAway) {
            _uiState.value.selectedLibraryId ?: defaultLibId
        } else {
            defaultLibId
        }

        cache.libraries = libraries
        cache.lastDestination = targetDest
        cache.lastSelectedLibraryId = targetLibId
        cache.catalogLoadedAtMs = System.currentTimeMillis()
        catalogReadyServerId = finalServer.id

        val isEmbySource = finalServer.type == SourceType.EMBY
        if (isEmbySource) {
            cache.homeLatestMovies = emptyList()
            cache.homeLatestShows = emptyList()
        }
        val hasCachedHomeOnScreen = cache.continueWatching.isNotEmpty() ||
            cache.homeRandomPicks.isNotEmpty() ||
            (isEmbySource && cache.latestShelves.any { it.items.isNotEmpty() }) ||
            (!isEmbySource && (cache.homeLatestMovies.isNotEmpty() || cache.homeLatestShows.isNotEmpty()))
        val willFetchHomeShelves = targetDest == AppDestination.Home && libraries.isNotEmpty()

        // 拿到媒体库列表后第一时间解除 isLoading 放行界面，同时在无本地首页快照时显式标明 isHomeShelvesLoading=true 防止误显「无内容」
        _uiState.update {
            it.copy(
                activeServer = finalServer,
                serverConnectionStatus = ServerConnectionStatus.CONNECTED,
                serverConnectionError = null,
                isLoading = false,
                isHomeShelvesLoading = willFetchHomeShelves && !hasCachedHomeOnScreen,
                isTestingServer = false,
                libraries = libraries,
                destination = targetDest,
                selectedLibraryId = targetLibId,
                libraryViewMode = if (userAlreadyNavigatedAway) it.libraryViewMode else LibraryViewMode.ALL,
                embyFolderStack = if (userAlreadyNavigatedAway) it.embyFolderStack else emptyList(),
                latestShelves = if (isEmbySource) cache.latestShelves else emptyList(),
                homeRandomPicks = cache.homeRandomPicks,
                homeLatestMovies = if (isEmbySource) emptyList() else cache.homeLatestMovies,
                homeLatestShows = if (isEmbySource) emptyList() else cache.homeLatestShows,
                showWebDavBrowser = targetDest == AppDestination.WebDavFiles,
                continueWatching = cache.continueWatching,
                statusMessage = notice
            )
        }
        schedulePersistHomeSnapshot(finalServer.id)

        // 「继续观看」异步独立拉取，绝不卡住侧边栏与首屏渲染
        viewModelScope.launch {
            val cw = withContext(Dispatchers.IO) {
                finalRepo.getContinueWatching(limit = 16).getOrDefault(emptyList())
            }
            if (sessionGeneration != expectedGen) return@launch
            cache.continueWatching = cw
            _uiState.update { state ->
                if (state.activeServer?.id != finalServer.id) state
                else state.copy(continueWatching = cw)
            }
            schedulePersistHomeSnapshot(finalServer.id)
        }

        // 仅当用户当前停留在首页时，流式加载首页各书架；绝不在首页偷偷全量拉首个库的 60 条分页！
        if (willFetchHomeShelves) {
            launchHomeShelvesFetch(
                serverId = finalServer.id,
                repo = finalRepo,
                expectedGen = expectedGen,
                forceRefreshRandom = false
            )
            if (isEmbySource) {
                launchEmbyLatestShelvesFetch(
                    serverId = finalServer.id,
                    repo = finalRepo,
                    libraries = libraries,
                    expectedGen = expectedGen
                )
            }
        }

        if (targetDest == AppDestination.WebDavFiles && finalWebDavRepo != null) {
            // Infuse 逻辑：首次连接 WebDAV 且尚未收藏媒体库目录时，直接进入文件目录浏览器让用户点星收藏
            _uiState.update {
                it.copy(
                    items = emptyList(),
                    totalItemsCount = 0,
                    hasMoreItems = false,
                    isLoading = false,
                    showWebDavBrowser = true,
                    destination = AppDestination.WebDavFiles,
                    webDavCurrentDir = cache.webDavCurrentDir,
                    statusMessage = notice ?: "请浏览目录并点击右侧 ☆ 星星将其收藏为媒体库（仅收藏目录会参与扫描与刮削）"
                )
            }
            loadWebDavDirectoryInternal(
                serverId = finalServer.id,
                repo = finalWebDavRepo,
                path = cache.webDavCurrentDir,
                forceRefresh = false,
                expectedGen = expectedGen
            )
        }
    }

    private fun launchEmbyLatestShelvesFetch(
        serverId: String,
        repo: MediaRepository,
        libraries: List<MediaLibrary>,
        expectedGen: Long
    ) {
        if (libraries.isEmpty()) {
            _uiState.update { state ->
                if (state.activeServer?.id != serverId) state
                else state.copy(isHomeShelvesLoading = false)
            }
            return
        }
        latestShelvesJob?.cancel()
        latestShelvesJob = viewModelScope.launch {
            val cache = sessionCacheManager.forServer(serverId)
            val hadCachedShelves = cache.latestShelves.any { it.items.isNotEmpty() }
            if (!hadCachedShelves) {
                _uiState.update { state ->
                    if (state.activeServer?.id != serverId) state
                    else state.copy(isHomeShelvesLoading = true)
                }
            }
            try {
                // 限流并发（最多 3 个并发）保护 Emby 数据库：
                // - 首次冷启动（无本地快照）：每返回一栏即流式上屏，加快首屏可见；
                // - 已有上次退出快照在屏：后台集齐后再原子平滑更新，彻底杜绝旧页面闪烁萎缩或位置跳动！
                val limiter = Semaphore(3)
                val mergeMutex = Mutex()
                val orderById = libraries.withIndex().associate { it.value.id to it.index }
                val accumulated = LinkedHashMap<String, LibraryLatestShelf>()
                coroutineScope {
                    libraries.forEach { lib ->
                        launch(Dispatchers.IO) {
                            val items = limiter.withPermit {
                                repo.getLatestItems(
                                    libraryId = lib.id,
                                    limit = LATEST_SHELF_LIMIT
                                ).getOrNull().orEmpty()
                            }
                            if (sessionGeneration != expectedGen) return@launch
                            if (items.isNotEmpty()) {
                                mergeMutex.withLock {
                                    if (sessionGeneration != expectedGen) return@withLock
                                    accumulated[lib.id] = LibraryLatestShelf(library = lib, items = items)
                                    if (!hadCachedShelves) {
                                        val ordered = accumulated.values.sortedBy { orderById[it.library.id] ?: Int.MAX_VALUE }
                                        cache.latestShelves = ordered
                                        _uiState.update { state ->
                                            if (state.activeServer?.id != serverId) state
                                            else state.copy(latestShelves = ordered)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (sessionGeneration == expectedGen) {
                    val orderedFinal = accumulated.values.sortedBy { orderById[it.library.id] ?: Int.MAX_VALUE }
                    cache.latestShelves = orderedFinal
                    _uiState.update { state ->
                        if (state.activeServer?.id != serverId) state
                        else state.copy(
                            latestShelves = orderedFinal,
                            isHomeShelvesLoading = false
                        )
                    }
                    schedulePersistHomeSnapshot(serverId)
                }
            } finally {
                if (sessionGeneration == expectedGen) {
                    _uiState.update { state ->
                        if (state.activeServer?.id != serverId) state
                        else state.copy(isHomeShelvesLoading = false)
                    }
                }
            }
        }
    }

    private fun launchHomeShelvesFetch(
        serverId: String,
        repo: MediaRepository,
        expectedGen: Long,
        forceRefreshRandom: Boolean = false
    ) {
        homeShelvesJob?.cancel()
        homeShelvesJob = viewModelScope.launch {
            val cache = sessionCacheManager.forServer(serverId)
            val isWebDav = repo is WebDavRepository
            val needRandom = forceRefreshRandom || cache.homeRandomPicks.isEmpty()

            if (!isWebDav) {
                // Emby 视频已按媒体库分栏展示，绝不拉取或展示冗余的全局「最新电影 / 最新剧集」栏目
                cache.homeLatestMovies = emptyList()
                cache.homeLatestShows = emptyList()
                _uiState.update { state ->
                    if (state.activeServer?.id != serverId) state
                    else if (state.homeLatestMovies.isEmpty() && state.homeLatestShows.isEmpty()) state
                    else state.copy(homeLatestMovies = emptyList(), homeLatestShows = emptyList())
                }
                if (!needRandom) return@launch
                val randomPicks = withContext(Dispatchers.IO) {
                    repo.getGlobalShuffleItems(limit = HOME_SHELF_LIMIT).getOrDefault(emptyList())
                }
                if (sessionGeneration != expectedGen) return@launch
                if (randomPicks.isNotEmpty()) {
                    cache.homeRandomPicks = randomPicks
                    _uiState.update { state ->
                        if (state.activeServer?.id != serverId) state
                        else state.copy(homeRandomPicks = randomPicks)
                    }
                    schedulePersistHomeSnapshot(serverId)
                }
                return@launch
            }

            val hadWebDavHome = cache.homeLatestMovies.isNotEmpty() ||
                cache.homeLatestShows.isNotEmpty() ||
                cache.homeRandomPicks.isNotEmpty() ||
                cache.continueWatching.isNotEmpty()
            if (!hadWebDavHome) {
                _uiState.update { state ->
                    if (state.activeServer?.id != serverId) state
                    else state.copy(isHomeShelvesLoading = true)
                }
            }
            try {
                // WebDAV 首页三栏并发流式上屏，完成后自动持久化轻快照供下次冷启动秒开
                coroutineScope {
                    launch {
                        val movies = withContext(Dispatchers.IO) {
                            repo.getCachedItemsByMediaTypesImmediate(
                                mediaTypes = MOVIE_MEDIA_TYPES,
                                sortBy = MediaSortBy.DATE_CREATED,
                                sortDirection = SortDirection.DESCENDING
                            ).take(HOME_SHELF_LIMIT)
                        }
                        if (sessionGeneration != expectedGen) return@launch
                        cache.homeLatestMovies = movies
                        _uiState.update { state ->
                            if (state.activeServer?.id != serverId) state
                            else state.copy(homeLatestMovies = movies)
                        }
                    }

                    launch {
                        val shows = withContext(Dispatchers.IO) {
                            repo.getCachedItemsByMediaTypesImmediate(
                                mediaTypes = SHOW_MEDIA_TYPES,
                                sortBy = MediaSortBy.DATE_CREATED,
                                sortDirection = SortDirection.DESCENDING
                            ).take(HOME_SHELF_LIMIT)
                        }
                        if (sessionGeneration != expectedGen) return@launch
                        cache.homeLatestShows = shows
                        _uiState.update { state ->
                            if (state.activeServer?.id != serverId) state
                            else state.copy(homeLatestShows = shows)
                        }
                    }

                    if (needRandom) {
                        launch {
                            val randomPicks = withContext(Dispatchers.IO) {
                                repo.getGlobalShuffleItems(limit = HOME_SHELF_LIMIT).getOrDefault(emptyList())
                            }
                            if (sessionGeneration != expectedGen) return@launch
                            if (randomPicks.isNotEmpty()) {
                                cache.homeRandomPicks = randomPicks
                                _uiState.update { state ->
                                    if (state.activeServer?.id != serverId) state
                                    else state.copy(homeRandomPicks = randomPicks)
                                }
                            }
                        }
                    }
                }
                if (sessionGeneration == expectedGen) {
                    schedulePersistHomeSnapshot(serverId)
                }
            } finally {
                if (sessionGeneration == expectedGen) {
                    _uiState.update { state ->
                        if (state.activeServer?.id != serverId) state
                        else state.copy(isHomeShelvesLoading = false)
                    }
                }
            }
        }
    }

    /**
     * 首页「随机推荐」书架一键「换一批」。
     */
    fun refreshHomeRandomPicks() {
        val server = _uiState.value.activeServer ?: return
        val repo = activeRepository ?: return
        val expectedGen = sessionGeneration
        viewModelScope.launch {
            val picks = withContext(Dispatchers.IO) {
                repo.getGlobalShuffleItems(limit = HOME_SHELF_LIMIT).getOrDefault(emptyList())
            }
            if (sessionGeneration != expectedGen) return@launch
            if (picks.isNotEmpty()) {
                sessionCacheManager.forServer(server.id).homeRandomPicks = picks
                _uiState.update { state ->
                    if (state.activeServer?.id != server.id) state
                    else state.copy(homeRandomPicks = picks)
                }
                schedulePersistHomeSnapshot(server.id)
            }
        }
    }

    private fun mediaTypesForVirtualLibrary(libraryId: String): Set<MediaType>? = when (libraryId) {
        VIRTUAL_MOVIES_LIBRARY_ID -> MOVIE_MEDIA_TYPES
        VIRTUAL_SHOWS_LIBRARY_ID -> SHOW_MEDIA_TYPES
        VIRTUAL_GLOBAL_SEARCH_ID -> GLOBAL_SEARCH_MEDIA_TYPES
        else -> null
    }

    private fun loadLibraryContent(
        server: ServerConfig,
        repo: MediaRepository,
        libraryId: String,
        query: String,
        sortBy: MediaSortBy,
        expectedGen: Long,
        forceRefresh: Boolean,
        preserveExistingOnScreen: Boolean,
        viewMode: LibraryViewMode = LibraryViewMode.ALL,
        folderId: String? = null,
        userInitiatedScan: Boolean = forceRefresh,
        sortDirection: SortDirection = _uiState.value.sortDirection,
        onScanCompleted: (() -> Unit)? = null
    ) {
        val virtualTypes = mediaTypesForVirtualLibrary(libraryId)
        val effectiveViewMode = if (repo is WebDavRepository || virtualTypes != null) LibraryViewMode.ALL else viewMode
        val effectiveFolderId = if (effectiveViewMode == LibraryViewMode.FOLDERS) folderId else null
        val cache = sessionCacheManager.forServer(server.id)
        if (!forceRefresh && !userInitiatedScan) {
            val cachedPage = cache.getLibraryPage(
                libraryId = libraryId,
                sortBy = sortBy,
                searchQuery = query,
                viewMode = effectiveViewMode,
                folderId = effectiveFolderId,
                sortDirection = sortDirection
            )
            val webDavNeedsFirstScan = repo is WebDavRepository &&
                virtualTypes == null &&
                !cache.isWebDavLibraryIndexed(libraryId)
            if (cachedPage != null && !webDavNeedsFirstScan) {
                _uiState.update {
                    it.copy(
                        items = cachedPage.items,
                        totalItemsCount = cachedPage.totalCount,
                        hasMoreItems = cachedPage.hasMore,
                        isLoading = false,
                        isLoadingMore = false
                    )
                }
                return
            }
        }

        if (virtualTypes != null) {
            launchTypedCatalogFetch(
                serverId = server.id,
                repo = repo,
                virtualLibraryId = libraryId,
                mediaTypes = virtualTypes,
                query = query,
                sortBy = sortBy,
                sortDirection = sortDirection,
                expectedGen = expectedGen,
                preserveExistingOnScreen = preserveExistingOnScreen
            )
            return
        }

        if (repo is WebDavRepository) {
            launchWebDavLibraryProgressiveLoad(
                serverId = server.id,
                repo = repo,
                libraryId = libraryId,
                query = query,
                sortBy = sortBy,
                sortDirection = sortDirection,
                expectedGen = expectedGen,
                forceRefresh = forceRefresh,
                preserveExistingOnScreen = preserveExistingOnScreen,
                userInitiatedScan = userInitiatedScan,
                onScanCompleted = onScanCompleted
            )
        } else {
            launchEmbyLibraryFetch(
                serverId = server.id,
                repo = repo,
                libraryId = libraryId,
                query = query,
                sortBy = sortBy,
                sortDirection = sortDirection,
                viewMode = effectiveViewMode,
                folderId = effectiveFolderId,
                expectedGen = expectedGen,
                preserveExistingOnScreen = preserveExistingOnScreen
            )
        }
    }

    private fun launchTypedCatalogFetch(
        serverId: String,
        repo: MediaRepository,
        virtualLibraryId: String,
        mediaTypes: Set<MediaType>,
        query: String,
        sortBy: MediaSortBy,
        sortDirection: SortDirection,
        expectedGen: Long,
        preserveExistingOnScreen: Boolean
    ) {
        catalogLoadJob?.cancel()
        loadMoreJob?.cancel()
        loadMoreJob = null

        val targetLimit = if (preserveExistingOnScreen) {
            maxOf(PAGE_SIZE, _uiState.value.items.size)
        } else {
            PAGE_SIZE
        }

        if (!preserveExistingOnScreen) {
            _uiState.update {
                it.copy(
                    items = emptyList(),
                    totalItemsCount = 0,
                    hasMoreItems = false,
                    isLoading = true,
                    isLoadingMore = false
                )
            }
        }

        catalogLoadJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                if (repo is WebDavRepository) {
                    runCatchingCancellable {
                        val all = repo.getCachedItemsByMediaTypesImmediate(
                            mediaTypes = mediaTypes,
                            searchQuery = query.takeIf { it.isNotBlank() },
                            sortBy = sortBy,
                            sortDirection = sortDirection
                        )
                        PaginatedItems(
                            items = all.take(targetLimit),
                            totalCount = all.size
                        )
                    }
                } else {
                    repo.getItemsByMediaTypes(
                        mediaTypes = mediaTypes,
                        startIndex = 0,
                        limit = targetLimit,
                        searchQuery = query.takeIf { it.isNotBlank() },
                        sortBy = sortBy,
                        sortDirection = sortDirection
                    )
                }
            }
            if (sessionGeneration != expectedGen) return@launch

            result.onSuccess { page ->
                val cache = sessionCacheManager.forServer(serverId)
                val cached = cache.putLibraryPage(
                    libraryId = virtualLibraryId,
                    sortBy = sortBy,
                    searchQuery = query,
                    items = page.items,
                    totalCount = page.totalCount,
                    loadedAtMs = System.currentTimeMillis(),
                    sortDirection = sortDirection
                )
                val reachedEnd = page.items.isEmpty() || cached.items.size >= cached.totalCount
                _uiState.update { state ->
                    val bannerCleared = if (preserveExistingOnScreen) null else state.activeTaskBanner
                    val matchesDest = when (virtualLibraryId) {
                        VIRTUAL_MOVIES_LIBRARY_ID -> state.destination is AppDestination.Movies
                        VIRTUAL_SHOWS_LIBRARY_ID -> state.destination is AppDestination.Shows
                        VIRTUAL_GLOBAL_SEARCH_ID -> state.searchQuery == query && state.destination is AppDestination.Home
                        else -> state.selectedLibraryId == virtualLibraryId
                    }
                    if (state.activeServer?.id != serverId ||
                        !matchesDest ||
                        state.sortBy != sortBy ||
                        state.sortDirection != sortDirection ||
                        state.searchQuery != query
                    ) {
                        state.copy(activeTaskBanner = bannerCleared)
                    } else {
                        state.copy(
                            items = cached.items,
                            totalItemsCount = cached.totalCount,
                            hasMoreItems = !reachedEnd,
                            isLoading = false,
                            isLoadingMore = false,
                            activeTaskBanner = bannerCleared
                        )
                    }
                }
            }.onFailure { error ->
                logger.log(TAG, "Failed to load typed catalog $virtualLibraryId", error)
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isLoadingMore = false,
                        activeTaskBanner = if (preserveExistingOnScreen) null else it.activeTaskBanner,
                        statusMessage = "加载片库列表失败：${ServerAddressHelper.describeConnectionError(error)}"
                    )
                }
            }
        }
    }

    private fun launchEmbyLibraryFetch(
        serverId: String,
        repo: MediaRepository,
        libraryId: String,
        query: String,
        sortBy: MediaSortBy,
        sortDirection: SortDirection,
        viewMode: LibraryViewMode,
        folderId: String?,
        expectedGen: Long,
        preserveExistingOnScreen: Boolean
    ) {
        catalogLoadJob?.cancel()
        loadMoreJob?.cancel()
        loadMoreJob = null

        val targetLimit = if (preserveExistingOnScreen) {
            maxOf(PAGE_SIZE, _uiState.value.items.size)
        } else {
            PAGE_SIZE
        }

        if (preserveExistingOnScreen) {
            _uiState.update {
                it.copy(
                    activeTaskBanner = LibraryTaskBanner(
                        title = "正在刷新片库",
                        detail = "正在同步最新影片与观看进度...",
                        fraction = null,
                        isActive = true
                    ),
                    isLoadingMore = false
                )
            }
        } else {
            _uiState.update {
                it.copy(
                    items = emptyList(),
                    totalItemsCount = 0,
                    hasMoreItems = false,
                    isLoading = true,
                    isLoadingMore = false
                )
            }
        }

        catalogLoadJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                repo.getItemsByView(
                    libraryId = libraryId,
                    viewMode = viewMode,
                    folderId = folderId,
                    startIndex = 0,
                    limit = targetLimit,
                    searchQuery = query.takeIf { it.isNotBlank() },
                    sortBy = sortBy,
                    sortDirection = sortDirection
                )
            }
            if (sessionGeneration != expectedGen) return@launch

            result.onSuccess { page ->
                val cache = sessionCacheManager.forServer(serverId)
                val cached = cache.putLibraryPage(
                    libraryId = libraryId,
                    sortBy = sortBy,
                    searchQuery = query,
                    items = page.items,
                    totalCount = page.totalCount,
                    loadedAtMs = System.currentTimeMillis(),
                    viewMode = viewMode,
                    folderId = folderId,
                    sortDirection = sortDirection
                )
                val reachedEnd = page.items.isEmpty() || cached.items.size >= cached.totalCount
                _uiState.update { state ->
                    val bannerCleared = if (preserveExistingOnScreen) null else state.activeTaskBanner
                    val currentFolderId = if (state.libraryViewMode == LibraryViewMode.FOLDERS) {
                        state.embyFolderStack.lastOrNull()?.id
                    } else {
                        null
                    }
                    if (state.activeServer?.id != serverId ||
                        state.selectedLibraryId != libraryId ||
                        state.sortBy != sortBy ||
                        state.sortDirection != sortDirection ||
                        state.searchQuery != query ||
                        state.libraryViewMode != viewMode ||
                        currentFolderId != folderId
                    ) {
                        state.copy(activeTaskBanner = bannerCleared)
                    } else {
                        state.copy(
                            items = cached.items,
                            totalItemsCount = cached.totalCount,
                            hasMoreItems = !reachedEnd,
                            isLoading = false,
                            isLoadingMore = false,
                            activeTaskBanner = bannerCleared
                        )
                    }
                }
            }.onFailure { error ->
                logger.log(TAG, "Failed to load items for library=${RedactingDiagnosticLogger.hashItemToken(libraryId)} view=$viewMode", error)
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isLoadingMore = false,
                        activeTaskBanner = if (preserveExistingOnScreen) null else it.activeTaskBanner,
                        statusMessage = "加载影片列表失败：${ServerAddressHelper.describeConnectionError(error)}"
                    )
                }
            }
        }
    }

    private fun launchWebDavLibraryProgressiveLoad(
        serverId: String,
        repo: WebDavRepository,
        libraryId: String,
        query: String,
        sortBy: MediaSortBy,
        sortDirection: SortDirection,
        expectedGen: Long,
        forceRefresh: Boolean,
        preserveExistingOnScreen: Boolean,
        userInitiatedScan: Boolean = forceRefresh,
        onScanCompleted: (() -> Unit)? = null
    ) {
        webDavScanJob?.cancel()
        loadMoreJob?.cancel()
        loadMoreJob = null
        activeScanServerId = serverId

        val cache = sessionCacheManager.forServer(serverId)
        val alreadyIndexedInSession = cache.isWebDavLibraryIndexed(libraryId)
        val policy = _uiState.value.activeServer
            ?.takeIf { it.id == serverId }
            ?.webDavScanPolicy
            ?: WebDavScanPolicy.SMART_INCREMENTAL

        // 仅在用户主动触发扫库/强制刷新时先立即点亮横幅，避免命中持久化新鲜索引时闪烁横幅；
        // 非保屏冷切库时立即置 isLoading = true，防止 IO 读缓存瞬间误显「暂无可播放内容」
        if (forceRefresh || userInitiatedScan) {
            _uiState.update { state ->
                state.copy(
                    activeTaskBanner = LibraryTaskBanner(
                        title = if (forceRefresh) "正在强制全量扫描 WebDAV" else "正在增量扫描 WebDAV",
                        detail = "正在读取本地缓存并准备异步扫描...",
                        fraction = null,
                        isActive = true,
                        canCancel = true,
                        canInspectDetails = true
                    ),
                    isLoading = if (!preserveExistingOnScreen && state.items.isEmpty()) true else state.isLoading,
                    isLoadingMore = false
                )
            }
        } else if (!preserveExistingOnScreen) {
            _uiState.update { state ->
                state.copy(
                    items = emptyList(),
                    totalItemsCount = 0,
                    hasMoreItems = false,
                    isLoading = true,
                    isLoadingMore = false
                )
            }
        }

        webDavScanJob = viewModelScope.launch {
            try {
            // 第一步：毫秒级校验持久化索引新鲜度（遵循 Infuse 扫库策略）并读取本地缓存立即上屏
            val maxAgeMs = WebDavScanDecisionPolicy.maxAgeMsForPolicy(policy)
            val (hasFreshPersisted, lastScanMs, immediate) = withContext(Dispatchers.IO) {
                val fresh = repo.hasFreshPersistedIndex(libraryId = libraryId, maxAgeMs = maxAgeMs)
                val scanEpoch = repo.getLastFullScanEpochMs()
                val cachedList = repo.getCachedItemsImmediate(
                    libraryId = libraryId,
                    searchQuery = query.takeIf { it.isNotBlank() },
                    sortBy = sortBy,
                    sortDirection = sortDirection
                )
                Triple(fresh, scanEpoch, cachedList)
            }
            if (sessionGeneration != expectedGen) return@launch

            cache.webDavLastScanEpochMs = lastScanMs
            val willRunProgressiveScan = WebDavScanDecisionPolicy.shouldRunNetworkScan(
                policy = policy,
                forceRefresh = forceRefresh,
                userInitiatedScan = userInitiatedScan,
                alreadyIndexedInSession = alreadyIndexedInSession,
                hasFreshPersistedIndex = hasFreshPersisted
            )

            val initialLoadedLimit = if (preserveExistingOnScreen) {
                maxOf(PAGE_SIZE, _uiState.value.items.size)
            } else {
                PAGE_SIZE
            }

            if (immediate.isNotEmpty()) {
                val visibleSlice = immediate.take(initialLoadedLimit)
                val cached = cache.putLibraryPage(
                    libraryId = libraryId,
                    sortBy = sortBy,
                    searchQuery = query,
                    items = visibleSlice,
                    totalCount = immediate.size,
                    loadedAtMs = System.currentTimeMillis(),
                    sortDirection = sortDirection
                )
                _uiState.update { state ->
                    val withScanTime = if (state.activeServer?.id == serverId) {
                        state.copy(webDavLastScanEpochMs = lastScanMs)
                    } else {
                        state
                    }
                    if (withScanTime.activeServer?.id != serverId ||
                        withScanTime.selectedLibraryId != libraryId ||
                        withScanTime.sortBy != sortBy ||
                        withScanTime.sortDirection != sortDirection ||
                        withScanTime.searchQuery != query
                    ) {
                        withScanTime
                    } else {
                        withScanTime.copy(
                            items = cached.items,
                            totalItemsCount = cached.totalCount,
                            hasMoreItems = cached.hasMore,
                            isLoading = false,
                            isLoadingMore = false
                        )
                    }
                }
            } else if (!preserveExistingOnScreen) {
                _uiState.update { state ->
                    if (state.activeServer?.id != serverId || state.selectedLibraryId != libraryId) state
                    else state.copy(
                        items = emptyList(),
                        totalItemsCount = 0,
                        hasMoreItems = false,
                        webDavLastScanEpochMs = lastScanMs,
                        // 即将联机流式扫描且当前尚无任何影片时维持 loading 态，绝不误显「暂无可播放内容」
                        isLoading = willRunProgressiveScan
                    )
                }
            } else {
                _uiState.update { state ->
                    if (state.activeServer?.id != serverId) state
                    else state.copy(webDavLastScanEpochMs = lastScanMs)
                }
            }

            // 命中新鲜持久化索引（或 MANUAL_ONLY 有缓存）且非强制/手动刷新：绝不自动重新扫库，直接结束！
            if (!willRunProgressiveScan) {
                cache.markWebDavLibraryIndexed(libraryId)
                if (libraryId == WebDavRepository.AGGREGATED_LIBRARY_ID) {
                    _uiState.value.activeServer
                        ?.takeIf { it.id == serverId }
                        ?.favoriteDirs
                        ?.forEach { favDir ->
                            cache.markWebDavLibraryIndexed(WebDavPathUtils.normalizePath(favDir))
                        }
                }
                _uiState.update { state ->
                    if (state.activeServer?.id != serverId) state
                    else state.copy(
                        isLoading = false,
                        isLoadingMore = false,
                        webDavLastScanEpochMs = lastScanMs
                    )
                }
                onScanCompleted?.invoke()
                return@launch
            }

            // 确定需要联网扫库后再点亮异步任务横幅
            _uiState.update { state ->
                if (state.activeServer?.id != serverId) state
                else state.copy(
                    activeTaskBanner = LibraryTaskBanner(
                        title = if (forceRefresh) "正在强制全量扫描 WebDAV" else "正在扫描 WebDAV 目录",
                        detail = "正在连接并同步目录索引...",
                        fraction = null,
                        isActive = true,
                        canCancel = true,
                        canInspectDetails = true
                    ),
                    isLoadingMore = false
                )
            }

            // 第二步：后台流式扫描目录，每批新发现的影片按节流间隔在计算线程排序后合入上屏
            val discoveredMap = LinkedHashMap<String, MediaItem>()
            for (item in immediate) {
                discoveredMap[item.id] = item
            }
            val batchUiFlushLock = Any()
            var lastBatchFlushMs = 0L
            var batchFlushScheduled = false
            var batchUiFlushJob: Job? = null
            val scanScope = this

            val scanResult = try {
                withContext(Dispatchers.IO) {
                    repo.indexLibraryProgressive(
                        libraryId = libraryId,
                        forceRefresh = forceRefresh,
                        onProgress = { progress ->
                            if (sessionGeneration != expectedGen) return@indexLibraryProgressive
                            val banner = buildWebDavScanBanner(progress)
                            _uiState.update { state ->
                                if (state.activeServer?.id != serverId) state
                                else state.copy(activeTaskBanner = banner)
                            }
                        },
                        onItemsBatch = { batchItems ->
                            if (sessionGeneration != expectedGen) return@indexLibraryProgressive
                            synchronized(discoveredMap) {
                                for (item in batchItems) {
                                    discoveredMap[item.id] = item
                                }
                            }
                            synchronized(batchUiFlushLock) {
                                if (!batchFlushScheduled) {
                                    batchFlushScheduled = true
                                    val nowMs = System.currentTimeMillis()
                                    val elapsed = nowMs - lastBatchFlushMs
                                    val waitMs = if (lastBatchFlushMs == 0L || elapsed >= WEBDAV_BATCH_UI_THROTTLE_MS) {
                                        0L
                                    } else {
                                        WEBDAV_BATCH_UI_THROTTLE_MS - elapsed
                                    }
                                    batchUiFlushJob = scanScope.launch(Dispatchers.Default) {
                                        if (waitMs > 0L) delay(waitMs)
                                        synchronized(batchUiFlushLock) {
                                            lastBatchFlushMs = System.currentTimeMillis()
                                            batchFlushScheduled = false
                                        }
                                        if (sessionGeneration != expectedGen) return@launch
                                        val snapshotItems = synchronized(discoveredMap) {
                                            ArrayList(discoveredMap.values)
                                        }
                                        val currentState = _uiState.value
                                        val liveQuery = currentState.searchQuery
                                        val liveSort = currentState.sortBy
                                        val liveSortDir = currentState.sortDirection
                                        val targetCount = maxOf(PAGE_SIZE, currentState.items.size)
                                        val filteredSorted = filterAndSortMediaItems(
                                            items = snapshotItems,
                                            searchQuery = liveQuery,
                                            sortBy = liveSort,
                                            sortDirection = liveSortDir
                                        )
                                        if (sessionGeneration != expectedGen) return@launch
                                        val visibleSlice = filteredSorted.take(targetCount)
                                        val cached = cache.putLibraryPage(
                                            libraryId = libraryId,
                                            sortBy = liveSort,
                                            searchQuery = liveQuery,
                                            items = visibleSlice,
                                            totalCount = filteredSorted.size,
                                            loadedAtMs = System.currentTimeMillis(),
                                            sortDirection = liveSortDir
                                        )
                                        _uiState.update { state ->
                                            if (state.activeServer?.id != serverId ||
                                                state.selectedLibraryId != libraryId ||
                                                state.sortBy != liveSort ||
                                                state.sortDirection != liveSortDir ||
                                                state.searchQuery != liveQuery
                                            ) {
                                                state
                                            } else {
                                                state.copy(
                                                    items = cached.items,
                                                    totalItemsCount = cached.totalCount,
                                                    hasMoreItems = cached.hasMore,
                                                    isLoading = false
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    )
                }
            } finally {
                val pendingFlush = synchronized(batchUiFlushLock) {
                    val j = batchUiFlushJob
                    batchUiFlushJob = null
                    batchFlushScheduled = false
                    j
                }
                pendingFlush?.cancel()
                pendingFlush?.join()
            }
            if (sessionGeneration != expectedGen) return@launch

            scanResult.onSuccess {
                cache.markWebDavLibraryIndexed(libraryId)
                if (libraryId == WebDavRepository.AGGREGATED_LIBRARY_ID) {
                    _uiState.value.activeServer
                        ?.takeIf { it.id == serverId }
                        ?.favoriteDirs
                        ?.forEach { favDir ->
                            cache.markWebDavLibraryIndexed(WebDavPathUtils.normalizePath(favDir))
                        }
                }
                val updatedLastScanMs = withContext(Dispatchers.IO) {
                    repo.getLastFullScanEpochMs()
                }
                if (sessionGeneration != expectedGen) return@launch
                cache.webDavLastScanEpochMs = updatedLastScanMs

                val currentState = _uiState.value
                val liveQuery = currentState.searchQuery
                val liveSort = currentState.sortBy
                val liveSortDir = currentState.sortDirection
                val finalLimit = maxOf(PAGE_SIZE, currentState.items.size)

                // 从内存索引取权威分页（<2ms）并同步最新继续观看
                val finalPageResult = withContext(Dispatchers.IO) {
                    repo.getItems(
                        libraryId = libraryId,
                        startIndex = 0,
                        limit = finalLimit,
                        searchQuery = liveQuery.takeIf { it.isNotBlank() },
                        sortBy = liveSort,
                        sortDirection = liveSortDir
                    )
                }
                val continueResult = withContext(Dispatchers.IO) {
                    repo.getContinueWatching(limit = 16)
                }
                if (sessionGeneration != expectedGen) return@launch

                val updatedContinue = continueResult.getOrNull()
                if (updatedContinue != null) {
                    cache.continueWatching = updatedContinue
                }

                // 同步刷新首页「最新电影 / 最新剧集 / 随机推荐」书架
                launchHomeShelvesFetch(
                    serverId = serverId,
                    repo = repo,
                    expectedGen = expectedGen,
                    forceRefreshRandom = cache.homeRandomPicks.isEmpty()
                )

                finalPageResult.onSuccess { page ->
                    val cached = cache.putLibraryPage(
                        libraryId = libraryId,
                        sortBy = liveSort,
                        searchQuery = liveQuery,
                        items = page.items,
                        totalCount = page.totalCount,
                        loadedAtMs = System.currentTimeMillis(),
                        sortDirection = liveSortDir
                    )
                    val reachedEnd = page.items.isEmpty() || cached.items.size >= cached.totalCount
                    _uiState.update { state ->
                        val base = state.copy(
                            continueWatching = updatedContinue ?: state.continueWatching,
                            webDavLastScanEpochMs = updatedLastScanMs,
                            webDavLastScanByServerId = state.webDavLastScanByServerId + (serverId to updatedLastScanMs),
                            isTestingServer = if (state.activeServer?.id == serverId) false else state.isTestingServer,
                            serverConnectionStatus = if (state.activeServer?.id == serverId) {
                                ServerConnectionStatus.CONNECTED
                            } else {
                                state.serverConnectionStatus
                            },
                            serverConnectionError = if (state.activeServer?.id == serverId) {
                                null
                            } else {
                                state.serverConnectionError
                            }
                        )
                        if (base.activeServer?.id != serverId ||
                            base.selectedLibraryId != libraryId ||
                            base.sortBy != liveSort ||
                            base.sortDirection != liveSortDir ||
                            base.searchQuery != liveQuery
                        ) {
                            base.copy(isLoading = false)
                        } else {
                            base.copy(
                                items = cached.items,
                                totalItemsCount = cached.totalCount,
                                hasMoreItems = !reachedEnd,
                                isLoading = false,
                                isLoadingMore = false
                            )
                        }
                    }
                }

                onScanCompleted?.invoke()

                if (liveQuery.isBlank() && tmdbApiClient.isConfigured()) {
                    launchWebDavScrape(
                        libraryId = libraryId,
                        forceRescrape = false,
                        silentWhenNothingNew = true
                    )
                } else {
                    delay(1_400L)
                    if (sessionGeneration != expectedGen) return@launch
                    _uiState.update { state ->
                        if (state.activeTaskBanner != null && !state.activeTaskBanner.isActive) {
                            state.copy(activeTaskBanner = null)
                        } else if (scrapeJob?.isActive != true) {
                            state.copy(activeTaskBanner = null)
                        } else {
                            state
                        }
                    }
                }
            }.onFailure { error ->
                if (error is CancellationException) return@onFailure
                val reason = ServerAddressHelper.describeConnectionError(error)
                logger.log(TAG, "Progressive WebDAV scan failed for library=${RedactingDiagnosticLogger.hashItemToken(libraryId)}", error)
                _uiState.update { state ->
                    val targetName = state.activeServer?.takeIf { it.id == serverId }?.name ?: "WebDAV"
                    state.copy(
                        isLoading = false,
                        isHomeShelvesLoading = false,
                        isTestingServer = if (state.activeServer?.id == serverId) false else state.isTestingServer,
                        webDavDirLoading = false,
                        activeTaskBanner = null,
                        serverConnectionStatus = if (state.activeServer?.id == serverId) {
                            ServerConnectionStatus.FAILED
                        } else {
                            state.serverConnectionStatus
                        },
                        serverConnectionError = if (state.activeServer?.id == serverId) {
                            reason
                        } else {
                            state.serverConnectionError
                        },
                        statusMessage = "无法连接「$targetName」：$reason"
                    )
                }
            }
            } finally {
                if (activeScanServerId == serverId) {
                    activeScanServerId = null
                }
            }
        }
    }

    private fun buildWebDavScanBanner(progress: WebDavScanProgress): LibraryTaskBanner {
        val dirHint = progress.currentDirName.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
        val pendingHint = if (!progress.isCompleted && progress.pendingDirs > 0) {
            " · 待扫 ${progress.pendingDirs} 个目录"
        } else {
            ""
        }
        val detail = when {
            progress.isCompleted -> "扫描完成 · 共扫描 ${progress.scannedDirs} 个目录 · 发现 ${progress.discoveredItems} 部影片"
            progress.scannedDirs == 0 && progress.discoveredItems == 0 -> progress.currentDirName.ifBlank { "正在准备扫描 WebDAV 目录..." }
            else -> "已扫描 ${progress.scannedDirs} 个目录$pendingHint · 发现 ${progress.discoveredItems} 部影片$dirHint"
        }
        return LibraryTaskBanner(
            title = if (progress.isCompleted) "WebDAV 目录扫描完成" else "正在扫描 WebDAV 目录",
            detail = detail,
            fraction = progress.estimatedFraction,
            isActive = !progress.isCompleted,
            canCancel = !progress.isCompleted,
            canInspectDetails = true
        )
    }

    // --- 单源严格路由、零重组滚动锚点存储与真分页 ---

    fun saveScrollPosition(routeKey: String, index: Int, offset: Int) {
        val safeIndex = index.coerceAtLeast(0)
        val safeOffset = offset.coerceAtLeast(0)
        val anchor = ScrollAnchor(
            firstVisibleItemIndex = safeIndex,
            firstVisibleItemScrollOffset = safeOffset
        )
        val serverId = _uiState.value.activeServer?.id
        if (serverId != null) {
            sessionCacheManager.forServer(serverId).saveScrollAnchor(routeKey, anchor)
        } else {
            val fullKey = CinemaUiState.scrollPositionKey(null, routeKey)
            fallbackScrollPositions[fullKey] = anchor
        }
    }

    /**
     * 直接从会话缓存 / 轻量并发映射读取已保存的滚动锚点，零 `StateFlow` 发射、零整树 Compose 重组。
     */
    fun getSavedScrollAnchor(storageKey: String): ScrollAnchor? {
        val cleanKey = storageKey.trim()
        if (cleanKey.isEmpty()) return null
        val colonIdx = cleanKey.indexOf(':')
        if (colonIdx > 0) {
            val prefixServerId = cleanKey.substring(0, colonIdx)
            sessionCacheManager.getIfPresent(prefixServerId)
                ?.getScrollAnchor(cleanKey)
                ?.let { return it }
        }
        val activeServerId = _uiState.value.activeServer?.id
        if (activeServerId != null) {
            sessionCacheManager.getIfPresent(activeServerId)
                ?.getScrollAnchor(cleanKey)
                ?.let { return it }
        }
        return fallbackScrollPositions[cleanKey]
            ?: fallbackScrollPositions[CinemaUiState.scrollPositionKey(null, cleanKey)]
    }

    private fun clearDetailOverlayStack() {
        detailLoadJob?.cancel()
        detailLoadJob = null
        detailExtrasLoadJob?.cancel()
        detailExtrasLoadJob = null
        collectionLoadJob?.cancel()
        collectionLoadJob = null
        detailNavStack.clear()
        userSelectedSeasonInCurrentDetail = false
        if (shouldClearDetailOverlayState(_uiState.value)) {
            _uiState.update { clearDetailOverlayFields(it) }
        }
    }

    fun selectHome() {
        clearDetailOverlayStack()
        val server = _uiState.value.activeServer ?: return
        val repo = activeRepository ?: return
        val expectedGen = sessionGeneration
        val libraries = _uiState.value.libraries

        if (server.type == SourceType.WEBDAV && libraries.isEmpty()) {
            openWebDavDirectoryBrowser("/")
            return
        }

        // Infuse 统一首页（WebDAV 与 Emby 一视同仁）：继续观看 + 随机推荐 + 最新电影 + 最新剧集 + 媒体库
        val cache = sessionCacheManager.forServer(server.id)
        val targetLib = if (server.type == SourceType.WEBDAV) {
            libraries.firstOrNull { it.id == WebDavRepository.AGGREGATED_LIBRARY_ID }?.id
                ?: libraries.firstOrNull()?.id
        } else {
            libraries.firstOrNull()?.id ?: _uiState.value.selectedLibraryId
        }
        val sortBy = _uiState.value.sortBy
        val sortDir = _uiState.value.sortDirection
        val cachedPage = targetLib?.let {
            cache.getLibraryPage(it, sortBy, "", viewMode = LibraryViewMode.ALL, folderId = null, sortDirection = sortDir)
        }
        val isEmby = server.type == SourceType.EMBY
        val cachedShelves = if (isEmby) cache.latestShelves else emptyList()
        val cachedMovies = if (isEmby) emptyList() else cache.homeLatestMovies
        val cachedShows = if (isEmby) emptyList() else cache.homeLatestShows
        val hasCachedHomeShelves = cachedMovies.isNotEmpty() ||
            cachedShows.isNotEmpty() ||
            cache.homeRandomPicks.isNotEmpty() ||
            cachedShelves.any { it.items.isNotEmpty() } ||
            cache.continueWatching.isNotEmpty()

        cache.lastDestination = AppDestination.Home
        cache.lastSelectedLibraryId = targetLib
        cache.lastLibraryViewMode = LibraryViewMode.ALL
        cache.embyFolderStack = emptyList()
        cache.lastSearchQuery = ""

        _uiState.update { state ->
            state.copy(
                destination = AppDestination.Home,
                selectedLibraryId = targetLib,
                libraryViewMode = LibraryViewMode.ALL,
                embyFolderStack = emptyList(),
                webDavCategoryFilter = WebDavLibraryCategory.ALL,
                webDavGenreFilter = null,
                latestShelves = if (isEmby) {
                    if (cachedShelves.isNotEmpty()) cachedShelves else state.latestShelves
                } else {
                    emptyList()
                },
                homeRandomPicks = if (cache.homeRandomPicks.isNotEmpty()) cache.homeRandomPicks else state.homeRandomPicks,
                homeLatestMovies = if (isEmby) emptyList() else if (cachedMovies.isNotEmpty()) cachedMovies else state.homeLatestMovies,
                homeLatestShows = if (isEmby) emptyList() else if (cachedShows.isNotEmpty()) cachedShows else state.homeLatestShows,
                selectedItem = null,
                seasons = emptyList(),
                selectedSeasonId = null,
                episodes = emptyList(),
                focusedEpisodeId = null,
                isDetailLoading = false,
                showSettings = false,
                showWebDavBrowser = false,
                searchQuery = "",
                items = cachedPage?.items ?: state.items,
                totalItemsCount = cachedPage?.totalCount ?: state.totalItemsCount,
                hasMoreItems = cachedPage?.hasMore ?: state.hasMoreItems,
                isLoading = false,
                isHomeShelvesLoading = !hasCachedHomeShelves && libraries.isNotEmpty(),
                isLoadingMore = false
            )
        }

        // Emby 返回首页时后台静默同步「继续观看」与各媒体库书架；
        // WebDAV 若首页快照已在屏则直接复用，绝不反复全量读库！
        if (isEmby || !hasCachedHomeShelves) {
            viewModelScope.launch {
                val continueResult = withContext(Dispatchers.IO) {
                    repo.getContinueWatching(limit = 16)
                }
                if (sessionGeneration != expectedGen) return@launch
                continueResult.onSuccess { list ->
                    cache.continueWatching = list
                    _uiState.update { current ->
                        if (current.activeServer?.id != server.id) current
                        else current.copy(continueWatching = list)
                    }
                    schedulePersistHomeSnapshot(server.id)
                }
            }
            if (libraries.isNotEmpty()) {
                launchHomeShelvesFetch(
                    serverId = server.id,
                    repo = repo,
                    expectedGen = expectedGen,
                    forceRefreshRandom = false
                )
            }
            if (isEmby && libraries.isNotEmpty()) {
                launchEmbyLatestShelvesFetch(
                    serverId = server.id,
                    repo = repo,
                    libraries = libraries,
                    expectedGen = expectedGen
                )
            }
        }
    }

    /**
     * Infuse 独立「电影」分类浏览页：支持多维排序、正序/倒序、未观看/已观看/VR筛选与类型胶囊。
     */
    fun selectMovies() {
        selectTypedDestination(
            destination = AppDestination.Movies,
            virtualLibraryId = VIRTUAL_MOVIES_LIBRARY_ID
        )
    }

    /**
     * Infuse 独立「剧集」分类浏览页：支持多维排序、正序/倒序、未观看/已观看筛选与类型胶囊。
     */
    fun selectShows() {
        selectTypedDestination(
            destination = AppDestination.Shows,
            virtualLibraryId = VIRTUAL_SHOWS_LIBRARY_ID
        )
    }

    private fun selectTypedDestination(
        destination: AppDestination,
        virtualLibraryId: String
    ) {
        clearDetailOverlayStack()
        val server = _uiState.value.activeServer ?: return
        val repo = activeRepository ?: return
        if (server.type == SourceType.WEBDAV && _uiState.value.libraries.isEmpty()) {
            openWebDavDirectoryBrowser("/")
            return
        }
        val expectedGen = sessionGeneration
        val currentState = _uiState.value
        val query = currentState.searchQuery
        val sortBy = currentState.sortBy
        val sortDir = currentState.sortDirection
        val cache = sessionCacheManager.forServer(server.id)

        cache.lastDestination = destination
        cache.lastSelectedLibraryId = virtualLibraryId
        cache.lastLibraryViewMode = LibraryViewMode.ALL
        cache.embyFolderStack = emptyList()

        val cachedPage = cache.getLibraryPage(
            libraryId = virtualLibraryId,
            sortBy = sortBy,
            searchQuery = query,
            viewMode = LibraryViewMode.ALL,
            folderId = null,
            sortDirection = sortDir
        )
        if (cachedPage != null) {
            catalogLoadJob?.cancel()
            loadMoreJob?.cancel()
            loadMoreJob = null
            _uiState.update {
                it.copy(
                    destination = destination,
                    selectedLibraryId = virtualLibraryId,
                    libraryViewMode = LibraryViewMode.ALL,
                    embyFolderStack = emptyList(),
                    webDavCategoryFilter = WebDavLibraryCategory.ALL,
                    webDavGenreFilter = null,
                    items = cachedPage.items,
                    totalItemsCount = cachedPage.totalCount,
                    hasMoreItems = cachedPage.hasMore,
                    isLoading = false,
                    isLoadingMore = false,
                    isDetailLoading = false,
                    selectedItem = null,
                    seasons = emptyList(),
                    selectedSeasonId = null,
                    episodes = emptyList(),
                    showSettings = false,
                    showWebDavBrowser = false
                )
            }
            return
        }

        _uiState.update {
            it.copy(
                destination = destination,
                selectedLibraryId = virtualLibraryId,
                libraryViewMode = LibraryViewMode.ALL,
                embyFolderStack = emptyList(),
                webDavCategoryFilter = WebDavLibraryCategory.ALL,
                webDavGenreFilter = null,
                items = emptyList(),
                totalItemsCount = 0,
                hasMoreItems = false,
                isLoading = true,
                isLoadingMore = false,
                selectedItem = null,
                seasons = emptyList(),
                selectedSeasonId = null,
                episodes = emptyList(),
                focusedEpisodeId = null,
                isDetailLoading = false,
                showSettings = false,
                showWebDavBrowser = false
            )
        }

        loadLibraryContent(
            server = server,
            repo = repo,
            libraryId = virtualLibraryId,
            query = query,
            sortBy = sortBy,
            sortDirection = sortDir,
            expectedGen = expectedGen,
            forceRefresh = false,
            preserveExistingOnScreen = false,
            viewMode = LibraryViewMode.ALL,
            folderId = null
        )
    }

    fun selectLibrary(libraryId: String) {
        clearDetailOverlayStack()
        val server = _uiState.value.activeServer ?: return
        val repo = activeRepository ?: return
        val expectedGen = sessionGeneration
        val currentState = _uiState.value
        val query = currentState.searchQuery
        val sortBy = currentState.sortBy
        val sortDir = currentState.sortDirection
        val destination = AppDestination.Library(libraryId)
        val cache = sessionCacheManager.forServer(server.id)
        val nextViewMode = LibraryViewMode.ALL

        cache.lastDestination = destination
        cache.lastSelectedLibraryId = libraryId
        cache.lastLibraryViewMode = nextViewMode
        cache.embyFolderStack = emptyList()

        val cachedPage = cache.getLibraryPage(
            libraryId = libraryId,
            sortBy = sortBy,
            searchQuery = query,
            viewMode = nextViewMode,
            folderId = null,
            sortDirection = sortDir
        )
        val webDavNeedsFirstScan = repo is WebDavRepository && !cache.isWebDavLibraryIndexed(libraryId)

        if (cachedPage != null && !webDavNeedsFirstScan) {
            // 0ms 瞬时命中缓存：绝不设 isLoading = true、绝不清空列表、绝不重置侧栏或滚动位置
            catalogLoadJob?.cancel()
            loadMoreJob?.cancel()
            loadMoreJob = null
            _uiState.update {
                it.copy(
                    destination = destination,
                    selectedLibraryId = libraryId,
                    libraryViewMode = nextViewMode,
                    embyFolderStack = emptyList(),
                    webDavCategoryFilter = WebDavLibraryCategory.ALL,
                    webDavGenreFilter = null,
                    items = cachedPage.items,
                    totalItemsCount = cachedPage.totalCount,
                    hasMoreItems = cachedPage.hasMore,
                    isLoading = false,
                    isLoadingMore = false,
                    isDetailLoading = false,
                    selectedItem = null,
                    seasons = emptyList(),
                    selectedSeasonId = null,
                    episodes = emptyList(),
                    showSettings = false,
                    showWebDavBrowser = false
                )
            }
            return
        }

        _uiState.update {
            it.copy(
                destination = destination,
                selectedLibraryId = libraryId,
                libraryViewMode = nextViewMode,
                embyFolderStack = emptyList(),
                webDavCategoryFilter = WebDavLibraryCategory.ALL,
                webDavGenreFilter = null,
                items = emptyList(),
                totalItemsCount = 0,
                hasMoreItems = false,
                isLoading = true,
                isLoadingMore = false,
                selectedItem = null,
                seasons = emptyList(),
                selectedSeasonId = null,
                episodes = emptyList(),
                focusedEpisodeId = null,
                isDetailLoading = false,
                showSettings = false,
                showWebDavBrowser = false
            )
        }

        loadLibraryContent(
            server = server,
            repo = repo,
            libraryId = libraryId,
            query = query,
            sortBy = sortBy,
            expectedGen = expectedGen,
            forceRefresh = false,
            preserveExistingOnScreen = false,
            viewMode = nextViewMode,
            folderId = null
        )
    }

    /**
     * 切换媒体库视图模式：
     * - WebDAV 星标目录库切到 [LibraryViewMode.FOLDERS] 时，直达对应收藏目录文件浏览；
     * - Emby 媒体库支持全部 / 剧集 / 单集 / 目录四视图并按视图独立缓存，命中即 0ms 秒切。
     */
    fun selectLibraryViewMode(mode: LibraryViewMode) {
        val state = _uiState.value
        val server = state.activeServer ?: return
        val repo = activeRepository ?: return

        if (server.type == SourceType.WEBDAV) {
            if (mode == LibraryViewMode.FOLDERS) {
                val targetLibId = state.selectedLibraryId
                    ?: state.libraries.firstOrNull { it.id != WebDavRepository.AGGREGATED_LIBRARY_ID }?.id
                    ?: "/"
                openWebDavBrowserAtStarredLibrary(targetLibId)
            } else if (state.destination == AppDestination.WebDavFiles) {
                closeWebDavDirectoryBrowser()
            } else {
                _uiState.update { it.copy(libraryViewMode = LibraryViewMode.ALL, embyFolderStack = emptyList()) }
            }
            return
        }

        val libraryId = state.selectedLibraryId ?: state.libraries.firstOrNull()?.id ?: return
        val expectedGen = sessionGeneration
        val destination = AppDestination.Library(libraryId)
        val cache = sessionCacheManager.forServer(server.id)

        if (state.destination == destination &&
            state.libraryViewMode == mode &&
            state.embyFolderStack.isEmpty()
        ) {
            return
        }

        cache.lastDestination = destination
        cache.lastSelectedLibraryId = libraryId
        cache.lastLibraryViewMode = mode
        cache.embyFolderStack = emptyList()

        val cachedPage = cache.getLibraryPage(
            libraryId = libraryId,
            sortBy = state.sortBy,
            searchQuery = state.searchQuery,
            viewMode = mode,
            folderId = null,
            sortDirection = state.sortDirection
        )
        if (cachedPage != null) {
            catalogLoadJob?.cancel()
            loadMoreJob?.cancel()
            loadMoreJob = null
            _uiState.update {
                it.copy(
                    destination = destination,
                    selectedLibraryId = libraryId,
                    libraryViewMode = mode,
                    embyFolderStack = emptyList(),
                    items = cachedPage.items,
                    totalItemsCount = cachedPage.totalCount,
                    hasMoreItems = cachedPage.hasMore,
                    isLoading = false,
                    isLoadingMore = false,
                    selectedItem = null,
                    seasons = emptyList(),
                    selectedSeasonId = null,
                    episodes = emptyList(),
                    showSettings = false,
                    showWebDavBrowser = false
                )
            }
            return
        }

        _uiState.update {
            it.copy(
                destination = destination,
                selectedLibraryId = libraryId,
                libraryViewMode = mode,
                embyFolderStack = emptyList(),
                selectedItem = null,
                seasons = emptyList(),
                selectedSeasonId = null,
                episodes = emptyList(),
                showSettings = false,
                showWebDavBrowser = false
            )
        }

        loadLibraryContent(
            server = server,
            repo = repo,
            libraryId = libraryId,
            query = state.searchQuery,
            sortBy = state.sortBy,
            expectedGen = expectedGen,
            forceRefresh = false,
            preserveExistingOnScreen = false,
            viewMode = mode,
            folderId = null
        )
    }

    fun openEmbyFolder(folder: MediaItem) {
        val state = _uiState.value
        val server = state.activeServer?.takeIf { it.type == SourceType.EMBY } ?: return
        val repo = activeRepository ?: return
        val libraryId = state.selectedLibraryId ?: state.libraries.firstOrNull()?.id ?: return

        if (state.embyFolderStack.lastOrNull()?.id == folder.id &&
            state.libraryViewMode == LibraryViewMode.FOLDERS
        ) {
            return
        }
        val crumb = EmbyFolderCrumb(
            id = folder.id,
            name = folder.title.ifBlank { "文件夹" }
        )
        val nextStack = state.embyFolderStack + crumb
        applyEmbyFolderStack(
            server = server,
            repo = repo,
            libraryId = libraryId,
            nextStack = nextStack
        )
    }

    fun navigateEmbyFolderCrumb(index: Int) {
        val state = _uiState.value
        val server = state.activeServer?.takeIf { it.type == SourceType.EMBY } ?: return
        val repo = activeRepository ?: return
        val libraryId = state.selectedLibraryId ?: state.libraries.firstOrNull()?.id ?: return

        val nextStack = if (index < 0) {
            emptyList()
        } else {
            state.embyFolderStack.take((index + 1).coerceAtMost(state.embyFolderStack.size))
        }
        if (nextStack == state.embyFolderStack && state.libraryViewMode == LibraryViewMode.FOLDERS) {
            return
        }
        applyEmbyFolderStack(
            server = server,
            repo = repo,
            libraryId = libraryId,
            nextStack = nextStack
        )
    }

    fun navigateEmbyFolderUp() {
        val stack = _uiState.value.embyFolderStack
        if (stack.isEmpty()) return
        navigateEmbyFolderCrumb(stack.size - 2)
    }

    private fun applyEmbyFolderStack(
        server: ServerConfig,
        repo: MediaRepository,
        libraryId: String,
        nextStack: List<EmbyFolderCrumb>
    ) {
        val state = _uiState.value
        val expectedGen = sessionGeneration
        val folderId = nextStack.lastOrNull()?.id
        val destination = AppDestination.Library(libraryId)
        val cache = sessionCacheManager.forServer(server.id)

        cache.lastDestination = destination
        cache.lastSelectedLibraryId = libraryId
        cache.lastLibraryViewMode = LibraryViewMode.FOLDERS
        cache.embyFolderStack = nextStack

        val cachedPage = cache.getLibraryPage(
            libraryId = libraryId,
            sortBy = state.sortBy,
            searchQuery = state.searchQuery,
            viewMode = LibraryViewMode.FOLDERS,
            folderId = folderId,
            sortDirection = state.sortDirection
        )
        if (cachedPage != null) {
            catalogLoadJob?.cancel()
            loadMoreJob?.cancel()
            loadMoreJob = null
            _uiState.update {
                it.copy(
                    destination = destination,
                    selectedLibraryId = libraryId,
                    libraryViewMode = LibraryViewMode.FOLDERS,
                    embyFolderStack = nextStack,
                    items = cachedPage.items,
                    totalItemsCount = cachedPage.totalCount,
                    hasMoreItems = cachedPage.hasMore,
                    isLoading = false,
                    isLoadingMore = false,
                    selectedItem = null,
                    showSettings = false,
                    showWebDavBrowser = false
                )
            }
            return
        }

        _uiState.update {
            it.copy(
                destination = destination,
                selectedLibraryId = libraryId,
                libraryViewMode = LibraryViewMode.FOLDERS,
                embyFolderStack = nextStack,
                selectedItem = null,
                showSettings = false,
                showWebDavBrowser = false
            )
        }

        loadLibraryContent(
            server = server,
            repo = repo,
            libraryId = libraryId,
            query = state.searchQuery,
            sortBy = state.sortBy,
            expectedGen = expectedGen,
            forceRefresh = false,
            preserveExistingOnScreen = false,
            viewMode = LibraryViewMode.FOLDERS,
            folderId = folderId
        )
    }

    /**
     * 随机播放（支持电影页、剧集页、首页与全部媒体库/目录）：
     * - 电影页：全库电影真随机播放；
     * - 剧集页：从所有电视剧的全部单集（Episode）中真随机抽播；
     * - 单媒体库/当前目录：电影随机播电影、剧集自动随机播单集、混合库电影与单集一起随机播；
     * - 首页：全站电影 + 电视剧单集混合随机播。
     */
    fun shuffleCurrentLibrary() {
        val state = _uiState.value
        val repo = activeRepository ?: return
        val expectedGen = sessionGeneration
        cancelNextEpisodeCountdownInternal()

        val dest = state.destination
        val activeFolderId = if (state.activeServer?.type == SourceType.EMBY &&
            dest is AppDestination.Library &&
            state.libraryViewMode == LibraryViewMode.FOLDERS
        ) {
            state.embyFolderStack.lastOrNull()?.id
        } else {
            null
        }
        val libraryId = when (dest) {
            is AppDestination.Library -> dest.libraryId
            else -> state.selectedLibraryId ?: state.libraries.firstOrNull()?.id
        }
        val modeLabel = when (dest) {
            AppDestination.Movies -> "电影随机播放"
            AppDestination.Shows -> "剧集单集随机播放"
            AppDestination.Home -> "全库随机播放"
            else -> "随机播放"
        }

        viewModelScope.launch {
            _uiState.update { it.copy(statusMessage = "正在生成${modeLabel}队列...") }
            val result = withContext(Dispatchers.IO) {
                when (dest) {
                    AppDestination.Movies -> repo.getGlobalPlayableShuffleItems(
                        mediaTypes = setOf(MediaType.MOVIE, MediaType.VIDEO),
                        limit = SHUFFLE_QUEUE_LIMIT
                    )
                    AppDestination.Shows -> repo.getGlobalPlayableShuffleItems(
                        mediaTypes = setOf(MediaType.EPISODE),
                        limit = SHUFFLE_QUEUE_LIMIT
                    )
                    AppDestination.Home -> repo.getGlobalPlayableShuffleItems(
                        mediaTypes = setOf(MediaType.MOVIE, MediaType.EPISODE, MediaType.VIDEO),
                        limit = SHUFFLE_QUEUE_LIMIT
                    )
                    else -> {
                        if (libraryId == null) {
                            Result.success(emptyList())
                        } else {
                            repo.getShuffleItems(
                                libraryId = libraryId,
                                limit = SHUFFLE_QUEUE_LIMIT,
                                folderId = activeFolderId
                            )
                        }
                    }
                }
            }
            if (sessionGeneration != expectedGen) return@launch

            val rawItems = result.getOrElse { error ->
                logger.log(TAG, "Failed to fetch shuffle items for dest=$dest", error)
                _uiState.update {
                    it.copy(statusMessage = "获取随机播放列表失败：${ServerAddressHelper.describeConnectionError(error)}")
                }
                return@launch
            }

            val (queue, startIdx) = PlaybackQueuePolicy.buildFromMediaItems(rawItems)
            if (queue.isEmpty() || startIdx < 0) {
                _uiState.update { it.copy(statusMessage = "当前范围内暂无可直接播放的影片或单集") }
                return@launch
            }

            startPlaybackForItem(
                item = queue[startIdx].item,
                queueOverride = queue,
                queueIndexOverride = startIdx,
                quickFeedback = "$modeLabel · 共 ${queue.size} 项"
            )
        }
    }

    /**
     * 刷新当前视图：保留屏幕已有海报列表不清空，使用静默/横幅方式更新最新数据。
     */
    fun refreshCurrentLibrary() {
        val state = _uiState.value
        val server = state.activeServer ?: return
        val repo = activeRepository ?: return
        val expectedGen = sessionGeneration

        if (state.destination == AppDestination.WebDavFiles && repo is WebDavRepository) {
            navigateWebDavDirectory(state.webDavCurrentDir, forceRefresh = true)
            return
        }

        val targetLibId = when (state.destination) {
            AppDestination.Movies -> VIRTUAL_MOVIES_LIBRARY_ID
            AppDestination.Shows -> VIRTUAL_SHOWS_LIBRARY_ID
            else -> state.selectedLibraryId ?: state.libraries.firstOrNull()?.id ?: return
        }

        // 同时静默刷新继续观看与首页各书架
        viewModelScope.launch {
            val cw = withContext(Dispatchers.IO) { repo.getContinueWatching(limit = 16) }.getOrNull()
            if (sessionGeneration != expectedGen || cw == null) return@launch
            sessionCacheManager.forServer(server.id).continueWatching = cw
            _uiState.update { current ->
                if (current.activeServer?.id != server.id) current
                else current.copy(continueWatching = cw)
            }
        }
        if (state.destination == AppDestination.Home && state.libraries.isNotEmpty()) {
            launchHomeShelvesFetch(
                serverId = server.id,
                repo = repo,
                expectedGen = expectedGen,
                forceRefreshRandom = true
            )
        }
        // Emby 首页手动刷新：仅刷新媒体库列表、继续观看、随机推荐与各媒体库书架，绝不额外拉取单库 60 条分页
        if (server.type == SourceType.EMBY && state.destination == AppDestination.Home) {
            viewModelScope.launch {
                val libsRes = withContext(Dispatchers.IO) { repo.getLibraries() }
                if (sessionGeneration != expectedGen) return@launch
                val refreshedLibs = libsRes.getOrNull()?.takeIf { it.isNotEmpty() } ?: state.libraries
                sessionCacheManager.forServer(server.id).libraries = refreshedLibs
                _uiState.update { current ->
                    if (current.activeServer?.id != server.id) current
                    else current.copy(libraries = refreshedLibs)
                }
                if (refreshedLibs.isNotEmpty()) {
                    launchEmbyLatestShelvesFetch(
                        serverId = server.id,
                        repo = repo,
                        libraries = refreshedLibs,
                        expectedGen = expectedGen
                    )
                }
            }
            return
        }

        val currentViewMode = if (server.type == SourceType.EMBY && state.destination is AppDestination.Library) {
            state.libraryViewMode
        } else {
            LibraryViewMode.ALL
        }
        val currentFolderId = if (currentViewMode == LibraryViewMode.FOLDERS) {
            state.embyFolderStack.lastOrNull()?.id
        } else {
            null
        }

        // WebDAV 在「电影/剧集」页点击更新片库时，先对聚合库执行增量扫描，扫描完成后再重载当前虚拟库分页
        if (repo is WebDavRepository && (targetLibId == VIRTUAL_MOVIES_LIBRARY_ID || targetLibId == VIRTUAL_SHOWS_LIBRARY_ID)) {
            val aggId = state.libraries.firstOrNull { it.id == WebDavRepository.AGGREGATED_LIBRARY_ID }?.id
                ?: state.libraries.firstOrNull()?.id
            if (aggId != null) {
                loadLibraryContent(
                    server = server,
                    repo = repo,
                    libraryId = aggId,
                    query = "",
                    sortBy = state.sortBy,
                    sortDirection = state.sortDirection,
                    expectedGen = expectedGen,
                    forceRefresh = true,
                    preserveExistingOnScreen = true,
                    viewMode = LibraryViewMode.ALL,
                    folderId = null,
                    userInitiatedScan = true,
                    onScanCompleted = {
                        if (sessionGeneration != expectedGen) return@loadLibraryContent
                        val live = _uiState.value
                        if (live.activeServer?.id != server.id) return@loadLibraryContent
                        val cache = sessionCacheManager.forServer(server.id)
                        cache.clearLibraryPages(VIRTUAL_MOVIES_LIBRARY_ID)
                        cache.clearLibraryPages(VIRTUAL_SHOWS_LIBRARY_ID)
                        val liveStillMatches = (targetLibId == VIRTUAL_MOVIES_LIBRARY_ID && live.destination is AppDestination.Movies) ||
                            (targetLibId == VIRTUAL_SHOWS_LIBRARY_ID && live.destination is AppDestination.Shows)
                        if (liveStillMatches) {
                            loadLibraryContent(
                                server = server,
                                repo = repo,
                                libraryId = targetLibId,
                                query = live.searchQuery,
                                sortBy = live.sortBy,
                                sortDirection = live.sortDirection,
                                expectedGen = expectedGen,
                                forceRefresh = true,
                                preserveExistingOnScreen = true,
                                viewMode = currentViewMode,
                                folderId = currentFolderId,
                                userInitiatedScan = true
                            )
                        }
                    }
                )
                return
            }
        }

        loadLibraryContent(
            server = server,
            repo = repo,
            libraryId = targetLibId,
            query = state.searchQuery,
            sortBy = state.sortBy,
            sortDirection = state.sortDirection,
            expectedGen = expectedGen,
            forceRefresh = true,
            preserveExistingOnScreen = true,
            viewMode = currentViewMode,
            folderId = currentFolderId,
            userInitiatedScan = true
        )
    }

    /**
     * 大库真分页无限滚动：当用户滚近底部时无缝追加下一页（每页 60 条）并同步更新会话缓存。
     */
    fun loadMoreItems() {
        val state = _uiState.value
        val server = state.activeServer ?: return
        val repo = activeRepository ?: return
        val libraryId = state.selectedLibraryId ?: return

        if (state.destination == AppDestination.WebDavFiles) return
        if (!state.hasMoreItems || state.isLoadingMore || state.isLoading) return
        if (loadMoreJob?.isActive == true) return

        val expectedGen = sessionGeneration
        val expectedQuery = state.searchQuery
        val expectedSort = state.sortBy
        val expectedSortDir = state.sortDirection
        val effectiveLibraryId = when {
            state.destination is AppDestination.Movies -> VIRTUAL_MOVIES_LIBRARY_ID
            state.destination is AppDestination.Shows -> VIRTUAL_SHOWS_LIBRARY_ID
            state.destination is AppDestination.Home && expectedQuery.isNotBlank() && server.type == SourceType.EMBY ->
                VIRTUAL_GLOBAL_SEARCH_ID
            else -> libraryId
        }
        val virtualTypes = mediaTypesForVirtualLibrary(effectiveLibraryId)
        val expectedViewMode = if (repo is WebDavRepository || virtualTypes != null) LibraryViewMode.ALL else state.libraryViewMode
        val expectedFolderId = if (expectedViewMode == LibraryViewMode.FOLDERS) {
            state.embyFolderStack.lastOrNull()?.id
        } else {
            null
        }
        val startIndex = state.items.size

        _uiState.update { it.copy(isLoadingMore = true) }

        loadMoreJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                if (virtualTypes != null) {
                    if (repo is WebDavRepository) {
                        runCatchingCancellable {
                            val allCached = repo.getCachedItemsByMediaTypesImmediate(
                                mediaTypes = virtualTypes,
                                searchQuery = expectedQuery.takeIf { it.isNotBlank() },
                                sortBy = expectedSort,
                                sortDirection = expectedSortDir
                            )
                            val slice = if (startIndex >= allCached.size) {
                                emptyList()
                            } else {
                                allCached.subList(startIndex, (startIndex + PAGE_SIZE).coerceAtMost(allCached.size))
                            }
                            PaginatedItems(items = slice, totalCount = allCached.size)
                        }
                    } else {
                        repo.getItemsByMediaTypes(
                            mediaTypes = virtualTypes,
                            startIndex = startIndex,
                            limit = PAGE_SIZE,
                            searchQuery = expectedQuery.takeIf { it.isNotBlank() },
                            sortBy = expectedSort,
                            sortDirection = expectedSortDir
                        )
                    }
                } else if (repo is WebDavRepository && webDavScanJob?.isActive == true) {
                    runCatchingCancellable {
                        val allCached = repo.getCachedItemsImmediate(
                            libraryId = effectiveLibraryId,
                            searchQuery = expectedQuery.takeIf { it.isNotBlank() },
                            sortBy = expectedSort,
                            sortDirection = expectedSortDir
                        )
                        val slice = if (startIndex >= allCached.size) {
                            emptyList()
                        } else {
                            allCached.subList(startIndex, (startIndex + PAGE_SIZE).coerceAtMost(allCached.size))
                        }
                        PaginatedItems(items = slice, totalCount = allCached.size)
                    }
                } else if (repo is WebDavRepository) {
                    repo.getItems(
                        libraryId = effectiveLibraryId,
                        startIndex = startIndex,
                        limit = PAGE_SIZE,
                        searchQuery = expectedQuery.takeIf { it.isNotBlank() },
                        sortBy = expectedSort,
                        sortDirection = expectedSortDir
                    )
                } else {
                    repo.getItemsByView(
                        libraryId = effectiveLibraryId,
                        viewMode = expectedViewMode,
                        folderId = expectedFolderId,
                        startIndex = startIndex,
                        limit = PAGE_SIZE,
                        searchQuery = expectedQuery.takeIf { it.isNotBlank() },
                        sortBy = expectedSort,
                        sortDirection = expectedSortDir
                    )
                }
            }
            if (sessionGeneration != expectedGen) return@launch

            result.onSuccess { page ->
                val cache = sessionCacheManager.forServer(server.id)
                val mergedPage = cache.appendLibraryPage(
                    libraryId = effectiveLibraryId,
                    sortBy = expectedSort,
                    searchQuery = expectedQuery,
                    nextItems = page.items,
                    totalCount = page.totalCount,
                    loadedAtMs = System.currentTimeMillis(),
                    viewMode = expectedViewMode,
                    folderId = expectedFolderId,
                    sortDirection = expectedSortDir
                )
                val reachedEnd = page.items.isEmpty() || mergedPage.items.size >= mergedPage.totalCount
                _uiState.update { current ->
                    val liveFolderId = if (current.libraryViewMode == LibraryViewMode.FOLDERS) {
                        current.embyFolderStack.lastOrNull()?.id
                    } else {
                        null
                    }
                    val liveLibMatches = when (effectiveLibraryId) {
                        VIRTUAL_MOVIES_LIBRARY_ID -> current.destination is AppDestination.Movies
                        VIRTUAL_SHOWS_LIBRARY_ID -> current.destination is AppDestination.Shows
                        VIRTUAL_GLOBAL_SEARCH_ID -> current.destination is AppDestination.Home && current.searchQuery == expectedQuery
                        else -> current.selectedLibraryId == effectiveLibraryId
                    }
                    if (current.activeServer?.id != server.id ||
                        !liveLibMatches ||
                        current.sortBy != expectedSort ||
                        current.sortDirection != expectedSortDir ||
                        current.searchQuery != expectedQuery ||
                        current.libraryViewMode != expectedViewMode ||
                        liveFolderId != expectedFolderId
                    ) {
                        current.copy(isLoadingMore = false)
                    } else {
                        current.copy(
                            items = mergedPage.items,
                            totalItemsCount = mergedPage.totalCount,
                            hasMoreItems = !reachedEnd,
                            isLoadingMore = false
                        )
                    }
                }
            }.onFailure { error ->
                logger.log(TAG, "Failed to load more items for library=${RedactingDiagnosticLogger.hashItemToken(effectiveLibraryId)} start=$startIndex", error)
                _uiState.update {
                    it.copy(
                        isLoadingMore = false,
                        statusMessage = "加载更多影片失败：${ServerAddressHelper.describeConnectionError(error)}"
                    )
                }
            }
        }
    }

    // --- Infuse 风格 WebDAV 文件目录浏览、星标收藏、固定捷径与扫库控制 ---

    fun setWebDavCategoryFilter(category: WebDavLibraryCategory) {
        _uiState.update { state ->
            if (state.webDavCategoryFilter == category) state
            else state.copy(webDavCategoryFilter = category)
        }
    }

    fun setWebDavGenreFilter(genre: String?) {
        val normalized = genre?.trim()?.takeIf { it.isNotEmpty() }
        _uiState.update { state ->
            val next = if (state.webDavGenreFilter == normalized) null else normalized
            state.copy(webDavGenreFilter = next)
        }
    }

    fun setWebDavBrowseLayout(layout: WebDavBrowseLayout) {
        _uiState.update { state ->
            if (state.webDavBrowseLayout == layout) state
            else state.copy(webDavBrowseLayout = layout)
        }
    }

    private fun refreshWebDavEntryPreviewsAsync(
        serverId: String,
        repo: WebDavRepository,
        path: String,
        entries: List<WebDavResource>,
        expectedGen: Long
    ) {
        if (entries.isEmpty()) {
            _uiState.update { state ->
                if (state.activeServer?.id != serverId || state.webDavCurrentDir != path) state
                else state.copy(webDavEntryPreviews = emptyMap())
            }
            return
        }
        viewModelScope.launch {
            val previews = withContext(Dispatchers.IO) {
                repo.getCachedDirectoryPreviews(entries)
            }
            if (sessionGeneration != expectedGen) return@launch
            _uiState.update { state ->
                if (state.activeServer?.id != serverId || state.webDavCurrentDir != path) state
                else state.copy(webDavEntryPreviews = previews)
            }
        }
    }

    fun openWebDavFilesFromNavRail() {
        val state = _uiState.value
        val server = state.activeServer?.takeIf { it.type == SourceType.WEBDAV } ?: return
        val targetPath = WebDavPinnedShortcutPolicy.resolveNavFileBrowserTargetPath(
            currentDestination = state.destination,
            currentWebDavDir = state.webDavCurrentDir,
            pinnedDirs = server.pinnedDirs
        )
        openWebDavDirectoryBrowser(targetPath)
    }

    fun openWebDavPinnedShortcut(dirPath: String) {
        val server = _uiState.value.activeServer?.takeIf { it.type == SourceType.WEBDAV } ?: return
        val normalized = WebDavPathUtils.normalizePath(dirPath)
        logger.log(TAG, "Opening WebDAV pinned shortcut server=${server.id} path=${RedactingDiagnosticLogger.hashItemToken(normalized)}")
        openWebDavDirectoryBrowser(normalized)
    }

    fun openWebDavDirectoryBrowser(path: String = _uiState.value.webDavCurrentDir) {
        clearDetailOverlayStack()
        val server = _uiState.value.activeServer?.takeIf { it.type == SourceType.WEBDAV } ?: return
        val repo = (activeRepository as? WebDavRepository)
            ?: (getOrCreateRepository(server) as? WebDavRepository)?.also { activeRepository = it }
            ?: return
        val expectedGen = sessionGeneration
        val targetPath = WebDavPathUtils.normalizePath(path.ifBlank { "/" })
        val cache = sessionCacheManager.forServer(server.id)
        val cachedEntries = cache.getWebDavDirectory(targetPath)

        cache.lastDestination = AppDestination.WebDavFiles
        cache.webDavCurrentDir = targetPath

        _uiState.update {
            it.copy(
                destination = AppDestination.WebDavFiles,
                showWebDavBrowser = true,
                showSettings = false,
                selectedItem = null,
                seasons = emptyList(),
                selectedSeasonId = null,
                episodes = emptyList(),
                focusedEpisodeId = null,
                isDetailLoading = false,
                webDavCurrentDir = targetPath,
                webDavDirEntries = cachedEntries ?: if (it.webDavCurrentDir == targetPath) it.webDavDirEntries else emptyList(),
                webDavDirLoading = cachedEntries == null,
                webDavDirError = null
            )
        }

        webDavDirJob?.cancel()
        webDavDirJob = null
        if (cachedEntries == null) {
            webDavDirJob = viewModelScope.launch {
                loadWebDavDirectoryInternal(
                    serverId = server.id,
                    repo = repo,
                    path = targetPath,
                    forceRefresh = false,
                    expectedGen = expectedGen
                )
            }
        } else {
            refreshWebDavEntryPreviewsAsync(
                serverId = server.id,
                repo = repo,
                path = targetPath,
                entries = cachedEntries,
                expectedGen = expectedGen
            )
        }
    }

    /**
     * 固定/取消固定 WebDAV 目录捷径：
     * - 仅保存为快捷目录入口（显示在左侧栏「固定捷径」与文件页「快捷直达」），点击直达文件浏览与播放；
     * - 严格独立于 `favoriteDirs`（星标媒体库），绝不挂载进媒体库、绝不触发扫库或 TMDB/AI 刮削。
     */
    fun togglePinnedWebDavDir(dirPath: String) {
        val server = _uiState.value.activeServer?.takeIf { it.type == SourceType.WEBDAV } ?: return
        val normalizedPath = WebDavPathUtils.normalizePath(dirPath)
        if (normalizedPath == "/") return
        val expectedGen = sessionGeneration

        viewModelScope.launch {
            var updatedServer: ServerConfig? = null
            var added = false
            var changed = false
            val savedConfig = withContext(Dispatchers.IO) {
                configStore.updateConfig { cfg ->
                    val latest = cfg.servers.firstOrNull { it.id == server.id } ?: return@updateConfig cfg
                    val (nextPins, wasAdded) = WebDavPinnedShortcutPolicy.togglePinnedDir(
                        existing = latest.pinnedDirs,
                        dirPath = normalizedPath
                    )
                    if (nextPins == WebDavPinnedShortcutPolicy.normalizePinnedDirs(latest.pinnedDirs)) {
                        return@updateConfig cfg
                    }
                    val patched = latest.copy(pinnedDirs = nextPins)
                    updatedServer = patched
                    added = wasAdded
                    changed = true
                    cfg.copy(servers = cfg.servers.map { if (it.id == server.id) patched else it })
                }
            }
            if (!changed) return@launch
            val finalServer = updatedServer ?: return@launch
            latestSecretsConfig = savedConfig
            updateCachedRepositoryConfig(finalServer)
            if (sessionGeneration != expectedGen) return@launch

            (activeRepository as? WebDavRepository)?.updateServerConfig(finalServer)
            syncActiveSourceAuth(finalServer)

            val dirName = normalizedPath.substringAfterLast('/').ifBlank { normalizedPath }
            _uiState.update { state ->
                if (state.activeServer?.id != finalServer.id) state
                else state.copy(
                    servers = savedConfig.servers,
                    activeServer = finalServer,
                    statusMessage = if (added) {
                        "已固定捷径「$dirName」（仅直达浏览，不入库、不刮削）"
                    } else {
                        "已取消固定捷径「$dirName」"
                    }
                )
            }
        }
    }

    /**
     * 从收藏目录库直接跳转到 WebDAV 文件浏览器对应目录路径（若为聚合库或非法路径则回落到首个收藏目录或根目录）。
     */
    fun openWebDavBrowserAtStarredLibrary(libraryId: String) {
        val server = _uiState.value.activeServer?.takeIf { it.type == SourceType.WEBDAV } ?: return
        if (activeRepository !is WebDavRepository) return
        val normalizedFavorites = server.favoriteDirs.map(WebDavPathUtils::normalizePath)
        val targetPath = when {
            libraryId.isBlank() || libraryId == WebDavRepository.AGGREGATED_LIBRARY_ID -> {
                if (normalizedFavorites.size == 1) normalizedFavorites.first() else "/"
            }
            libraryId == "/" -> "/"
            else -> {
                val normalized = WebDavPathUtils.normalizePath(libraryId)
                if (normalized in normalizedFavorites || normalized.startsWith("/")) {
                    normalized
                } else {
                    "/"
                }
            }
        }
        openWebDavDirectoryBrowser(targetPath)
    }

    private fun resolveTargetWebDavServer(serverId: String?): ServerConfig? {
        val state = _uiState.value
        if (!serverId.isNullOrBlank()) {
            return state.servers.firstOrNull { it.id == serverId && it.type == SourceType.WEBDAV }
        }
        return state.activeServer?.takeIf { it.type == SourceType.WEBDAV }
            ?: state.servers.firstOrNull { it.type == SourceType.WEBDAV }
    }

    private fun refreshAllWebDavLastScanTimestamps() {
        val webDavServers = _uiState.value.servers.filter {
            it.type == SourceType.WEBDAV && !isServerPrivacyBlocked(it)
        }
        if (webDavServers.isEmpty()) return
        viewModelScope.launch {
            val loadedMap = withContext(Dispatchers.IO) {
                val map = LinkedHashMap<String, Long>(webDavServers.size)
                for (srv in webDavServers) {
                    val repo = getOrCreateRepository(srv) as? WebDavRepository ?: continue
                    map[srv.id] = repo.getLastFullScanEpochMs()
                }
                map
            }
            _uiState.update { state ->
                state.copy(webDavLastScanByServerId = state.webDavLastScanByServerId + loadedMap)
            }
        }
    }

    fun updateWebDavScanPolicy(policy: WebDavScanPolicy, serverId: String? = null) {
        val server = resolveTargetWebDavServer(serverId) ?: return
        if (isServerPrivacyBlocked(server)) {
            val msg = "媒体源「${server.name}」已上锁，请先解锁隐私锁后再修改扫库策略"
            _uiState.update {
                it.copy(
                    scraperNotice = msg,
                    serverFormNotice = msg,
                    serverFormIsError = true,
                    statusMessage = msg
                )
            }
            return
        }
        if (server.webDavScanPolicy == policy) return

        viewModelScope.launch {
            var updatedServer: ServerConfig? = null
            val savedConfig = withContext(Dispatchers.IO) {
                configStore.updateConfig { cfg ->
                    val latest = cfg.servers.firstOrNull { it.id == server.id } ?: return@updateConfig cfg
                    val patched = latest.copy(webDavScanPolicy = policy)
                    updatedServer = patched
                    cfg.copy(servers = cfg.servers.map { if (it.id == server.id) patched else it })
                }
            }
            val finalServer = updatedServer ?: return@launch
            latestSecretsConfig = savedConfig
            updateCachedRepositoryConfig(finalServer)
            (getOrCreateRepository(finalServer) as? WebDavRepository)?.updateServerConfig(finalServer)
            val isActive = _uiState.value.activeServer?.id == finalServer.id
            if (isActive) {
                syncActiveSourceAuth(finalServer)
            }
            val policyLabel = when (policy) {
                WebDavScanPolicy.SMART_INCREMENTAL -> "智能增量（24 小时内免重扫）"
                WebDavScanPolicy.MANUAL_ONLY -> "仅手动扫描"
            }
            _uiState.update { state ->
                state.copy(
                    servers = savedConfig.servers,
                    activeServer = if (state.activeServer?.id == finalServer.id) finalServer else state.activeServer,
                    scraperNotice = "「${finalServer.name}」扫库策略已设为：$policyLabel",
                    statusMessage = "「${finalServer.name}」扫库策略已设为：$policyLabel"
                )
            }
        }
    }

    /**
     * 一键将指定 WebDAV 整盘（`/`）设为/取消设为媒体库（可在设置页或文件根目录直接调用，支持任意已保存 DAV）。
     */
    fun toggleWholeWebDavAsLibrary(serverId: String? = null) {
        val server = resolveTargetWebDavServer(serverId)
        if (isServerPrivacyBlocked(server)) {
            val msg = "媒体源「${server!!.name}」已上锁，请先解锁隐私锁后再修改媒体库目录"
            _uiState.update {
                it.copy(
                    scraperNotice = msg,
                    serverFormNotice = msg,
                    serverFormIsError = true,
                    statusMessage = msg
                )
            }
            return
        }
        toggleFavoriteWebDavDirForServer(serverId = serverId, dirPath = WebDavRepository.ROOT_VIDEOS_LIBRARY_ID)
    }

    /**
     * 手动触发指定 WebDAV（及可选目录范围）扫描：
     * - `forceRefresh = false`：增量扫描（利用 ETag / 修改时间仅拉取变化目录）；
     * - `forceRefresh = true`：强制全量重扫（忽略缓存与 TTL）；
     * - 支持从设置页直接选择任意已保存 WebDAV 与扫描范围，即使当前正在浏览 Emby 或其他 DAV 亦可独立扫描。
     */
    fun triggerWebDavScan(
        forceRefresh: Boolean = false,
        serverId: String? = null,
        libraryId: String? = null
    ) {
        val state = _uiState.value
        val server = resolveTargetWebDavServer(serverId)
        if (server == null) {
            _uiState.update {
                it.copy(
                    scraperNotice = "尚未配置任何 WebDAV 服务器，请先在「媒体源」页添加 WebDAV。",
                    statusMessage = "请先添加 WebDAV 媒体源"
                )
            }
            return
        }
        if (isServerPrivacyBlocked(server)) {
            val msg = "媒体源「${server.name}」已上锁，请先解锁隐私锁后再执行扫描"
            _uiState.update {
                it.copy(
                    scraperNotice = msg,
                    serverFormNotice = msg,
                    serverFormIsError = true,
                    statusMessage = msg
                )
            }
            return
        }

        val normalizedFavs = server.favoriteDirs.map(WebDavPathUtils::normalizePath).distinct()
        if (normalizedFavs.isEmpty()) {
            _uiState.update {
                it.copy(
                    scraperNotice = "「${server.name}」尚未设置媒体库目录：可直接点击上方「整个 DAV 设为媒体库」，或在文件目录中点星收藏目录。",
                    statusMessage = "「${server.name}」尚未设置媒体库目录"
                )
            }
            return
        }

        val repo = getOrCreateRepository(server) as? WebDavRepository ?: return
        val resolvedLibId = when {
            !libraryId.isNullOrBlank() && (
                libraryId == WebDavRepository.AGGREGATED_LIBRARY_ID ||
                    WebDavPathUtils.normalizePath(libraryId) in normalizedFavs
                ) -> {
                if (libraryId == WebDavRepository.AGGREGATED_LIBRARY_ID) {
                    WebDavRepository.AGGREGATED_LIBRARY_ID
                } else {
                    WebDavPathUtils.normalizePath(libraryId)
                }
            }
            state.activeServer?.id == server.id -> {
                state.selectedLibraryId
                    ?.takeIf { id -> state.libraries.any { it.id == id } }
                    ?: WebDavRepository.AGGREGATED_LIBRARY_ID
            }
            else -> WebDavRepository.AGGREGATED_LIBRARY_ID
        }

        if (state.activeServer?.id == server.id) {
            launchWebDavLibraryProgressiveLoad(
                serverId = server.id,
                repo = repo,
                libraryId = resolvedLibId,
                query = state.searchQuery,
                sortBy = state.sortBy,
                sortDirection = state.sortDirection,
                expectedGen = sessionGeneration,
                forceRefresh = forceRefresh,
                preserveExistingOnScreen = true,
                userInitiatedScan = true
            )
            return
        }

        // 扫描非当前活跃 WebDAV：后台独立扫描并实时在设置页展示进度，不打断当前 Emby / 其他 DAV 界面
        launchBackgroundWebDavScanForServer(
            server = server,
            repo = repo,
            libraryId = resolvedLibId,
            forceRefresh = forceRefresh
        )
    }

    private fun launchBackgroundWebDavScanForServer(
        server: ServerConfig,
        repo: WebDavRepository,
        libraryId: String,
        forceRefresh: Boolean
    ) {
        webDavScanJob?.cancel()
        activeScanServerId = server.id
        val scopeLabel = if (libraryId == WebDavRepository.AGGREGATED_LIBRARY_ID) {
            "全部已入库目录"
        } else if (libraryId == WebDavRepository.ROOT_VIDEOS_LIBRARY_ID) {
            "整盘媒体库 (/)"
        } else {
            libraryId.substringAfterLast('/').ifBlank { libraryId }
        }
        val modeLabel = if (forceRefresh) "强制全量重扫" else "增量扫描"

        _uiState.update {
            it.copy(
                activeTaskBanner = LibraryTaskBanner(
                    title = "正在$modeLabel「${server.name}」· $scopeLabel",
                    detail = "正在读取本地缓存并连接 WebDAV...",
                    fraction = null,
                    isActive = true,
                    canCancel = true,
                    canInspectDetails = true
                ),
                scraperNotice = null
            )
        }

        webDavScanJob = viewModelScope.launch {
            try {
            val scanResult = withContext(Dispatchers.IO) {
                repo.indexLibraryProgressive(
                    libraryId = libraryId,
                    forceRefresh = forceRefresh,
                    onProgress = { progress ->
                        val baseBanner = buildWebDavScanBanner(progress)
                        _uiState.update { state ->
                            state.copy(
                                activeTaskBanner = baseBanner.copy(
                                    title = "「${server.name}」${baseBanner.title}"
                                )
                            )
                        }
                    }
                )
            }

            scanResult.onSuccess { items ->
                val updatedLastScanMs = withContext(Dispatchers.IO) { repo.getLastFullScanEpochMs() }
                val cache = sessionCacheManager.forServer(server.id)
                cache.clearLibraryPages(libraryId)
                cache.clearLibraryPages(WebDavRepository.AGGREGATED_LIBRARY_ID)
                cache.webDavLastScanEpochMs = updatedLastScanMs
                cache.markWebDavLibraryIndexed(libraryId)
                if (libraryId == WebDavRepository.AGGREGATED_LIBRARY_ID) {
                    server.favoriteDirs.forEach { fav ->
                        cache.markWebDavLibraryIndexed(WebDavPathUtils.normalizePath(fav))
                    }
                }
                val summary = "「${server.name}」$modeLabel 完成：共发现 ${items.size} 部媒体（$scopeLabel）"
                _uiState.update { state ->
                    state.copy(
                        webDavLastScanByServerId = state.webDavLastScanByServerId + (server.id to updatedLastScanMs),
                        webDavLastScanEpochMs = if (state.activeServer?.id == server.id) updatedLastScanMs else state.webDavLastScanEpochMs,
                        scraperNotice = summary,
                        statusMessage = summary,
                        activeTaskBanner = LibraryTaskBanner(
                            title = "「${server.name}」扫描完成",
                            detail = "共索引 ${items.size} 部媒体（切换至该 DAV 即可秒开浏览）",
                            fraction = 1f,
                            isActive = false,
                            canCancel = false,
                            canInspectDetails = true
                        )
                    )
                }
                delay(2_400L)
                _uiState.update { state ->
                    if (state.activeTaskBanner?.isActive == false) {
                        state.copy(activeTaskBanner = null)
                    } else {
                        state
                    }
                }
            }.onFailure { error ->
                if (error is kotlinx.coroutines.CancellationException) return@onFailure
                val reason = ServerAddressHelper.describeConnectionError(error)
                logger.log(TAG, "Background WebDAV scan failed for server id=${server.id}", error)
                _uiState.update {
                    it.copy(
                        activeTaskBanner = null,
                        scraperNotice = "「${server.name}」扫描失败：$reason",
                        statusMessage = "「${server.name}」扫描失败：$reason"
                    )
                }
            }
            } finally {
                if (activeScanServerId == server.id) {
                    activeScanServerId = null
                }
            }
        }
    }

    fun rescanSingleWebDavDir(dirPath: String) {
        val state = _uiState.value
        val server = state.activeServer?.takeIf { it.type == SourceType.WEBDAV } ?: return
        val repo = activeRepository as? WebDavRepository ?: return
        val normalizedPath = WebDavPathUtils.normalizePath(dirPath)
        val cache = sessionCacheManager.forServer(server.id)
        cache.clearLibraryPages(normalizedPath)
        cache.clearLibraryPages(WebDavRepository.AGGREGATED_LIBRARY_ID)

        launchWebDavLibraryProgressiveLoad(
            serverId = server.id,
            repo = repo,
            libraryId = normalizedPath,
            query = if (state.selectedLibraryId == normalizedPath) state.searchQuery else "",
            sortBy = state.sortBy,
            sortDirection = state.sortDirection,
            expectedGen = sessionGeneration,
            forceRefresh = true,
            preserveExistingOnScreen = true,
            userInitiatedScan = true
        )
    }

    fun cancelActiveLibraryTask() {
        val hadActiveTask = webDavScanJob?.isActive == true ||
            scrapeJob?.isActive == true ||
            _uiState.value.activeTaskBanner?.isActive == true
        webDavScanJob?.cancel()
        webDavScanJob = null
        activeScanServerId = null
        scrapeJob?.cancel()
        scrapeJob = null
        activeScrapeServerId = null

        _uiState.update { state ->
            val updatedProgress = state.scrapeProgress?.let { progress ->
                if (progress.phase == ScrapePhase.COMPLETED) {
                    progress
                } else {
                    progress.copy(
                        phase = ScrapePhase.IDLE,
                        aiActiveCount = 0,
                        statusMessage = "已手动停止当前任务"
                    )
                }
            }
            state.copy(
                isLoading = false,
                activeTaskBanner = null,
                scrapeProgress = updatedProgress,
                statusMessage = if (hadActiveTask) "已停止当前任务" else state.statusMessage
            )
        }
    }

    fun clearWebDavMetadataCache(serverId: String? = null) {
        val server = resolveTargetWebDavServer(serverId)
        if (isServerPrivacyBlocked(server)) {
            val msg = "媒体源「${server!!.name}」已上锁，请先解锁隐私锁后再清除缓存"
            _uiState.update {
                it.copy(
                    scraperNotice = msg,
                    serverFormNotice = msg,
                    serverFormIsError = true,
                    statusMessage = msg
                )
            }
            return
        }
        val repo = if (server != null) getOrCreateRepository(server) as? WebDavRepository else null
        if (server == null || repo == null) {
            _uiState.update {
                it.copy(
                    scraperNotice = "未找到可清理缓存的 WebDAV 服务器",
                    statusMessage = "未找到可清理缓存的 WebDAV 服务器"
                )
            }
            return
        }
        val isActiveServer = _uiState.value.activeServer?.id == server.id
        var cancelledBackgroundTask = false
        if (isActiveServer || activeScanServerId == server.id) {
            if (webDavScanJob?.isActive == true) cancelledBackgroundTask = true
            webDavScanJob?.cancel()
            webDavScanJob = null
            if (activeScanServerId == server.id) activeScanServerId = null
        }
        if (isActiveServer || activeScrapeServerId == server.id) {
            if (scrapeJob?.isActive == true) cancelledBackgroundTask = true
            scrapeJob?.cancel()
            scrapeJob = null
            if (activeScrapeServerId == server.id) activeScrapeServerId = null
        }

        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                repo.clearMetadataAndIndexCache()
            }

            result.onSuccess {
                sessionCacheManager.forServer(server.id).clearMediaCatalogCaches()
                _uiState.update { state ->
                    val stillActive = state.activeServer?.id == server.id
                    val updatedMap = state.webDavLastScanByServerId + (server.id to 0L)
                    if (stillActive) {
                        state.copy(
                            items = emptyList(),
                            totalItemsCount = 0,
                            hasMoreItems = false,
                            isLoading = false,
                            webDavLastScanEpochMs = 0L,
                            webDavLastScanByServerId = updatedMap,
                            scrapeProgress = null,
                            scrapeActivityLog = emptyList(),
                            activeTaskBanner = null,
                            selectedItem = null,
                            seasons = emptyList(),
                            selectedSeasonId = null,
                            episodes = emptyList(),
                            scraperNotice = "已清除「${server.name}」元数据与目录索引缓存（观看进度已保留），请点击扫描重新索引。",
                            statusMessage = "已清除「${server.name}」WebDAV 缓存（观看进度已保留）"
                        )
                    } else {
                        state.copy(
                            webDavLastScanByServerId = updatedMap,
                            activeTaskBanner = if (cancelledBackgroundTask) null else state.activeTaskBanner,
                            scraperNotice = "已清除「${server.name}」元数据与目录索引缓存（观看进度已保留），请点击扫描重新索引。",
                            statusMessage = "已清除「${server.name}」WebDAV 缓存（观看进度已保留）"
                        )
                    }
                }
            }.onFailure { error ->
                logger.log(TAG, "Failed to clear WebDAV metadata cache for server id=${server.id}", error)
                _uiState.update {
                    it.copy(
                        scraperNotice = "清除「${server.name}」缓存失败：${ServerAddressHelper.describeConnectionError(error)}",
                        statusMessage = "清除缓存失败：${ServerAddressHelper.describeConnectionError(error)}"
                    )
                }
            }
        }
    }

    fun setShowScrapeDetailSheet(show: Boolean) {
        _uiState.update { it.copy(showScrapeDetailSheet = show) }
    }

    fun closeWebDavDirectoryBrowser() {
        val libs = _uiState.value.libraries
        if (libs.isEmpty()) return
        val targetLib = _uiState.value.selectedLibraryId?.takeIf { id -> libs.any { it.id == id } }
            ?: libs.firstOrNull { it.id == WebDavRepository.AGGREGATED_LIBRARY_ID }?.id
            ?: libs.first().id
        selectLibrary(targetLib)
    }

    fun navigateWebDavDirectory(path: String, forceRefresh: Boolean = false) {
        val server = _uiState.value.activeServer?.takeIf { it.type == SourceType.WEBDAV } ?: return
        val repo = (activeRepository as? WebDavRepository)
            ?: (getOrCreateRepository(server) as? WebDavRepository)?.also { activeRepository = it }
            ?: return
        val expectedGen = sessionGeneration
        val targetPath = WebDavPathUtils.normalizePath(path)
        val cache = sessionCacheManager.forServer(server.id)
        val cachedEntries = if (!forceRefresh) cache.getWebDavDirectory(targetPath) else null

        cache.lastDestination = AppDestination.WebDavFiles
        cache.webDavCurrentDir = targetPath

        _uiState.update {
            it.copy(
                destination = AppDestination.WebDavFiles,
                showWebDavBrowser = true,
                webDavCurrentDir = targetPath,
                webDavDirEntries = cachedEntries ?: if (forceRefresh) it.webDavDirEntries else emptyList(),
                webDavDirLoading = cachedEntries == null,
                webDavDirError = null
            )
        }

        webDavDirJob?.cancel()
        webDavDirJob = null
        if (cachedEntries == null || forceRefresh) {
            webDavDirJob = viewModelScope.launch {
                loadWebDavDirectoryInternal(
                    serverId = server.id,
                    repo = repo,
                    path = targetPath,
                    forceRefresh = forceRefresh,
                    expectedGen = expectedGen
                )
            }
        } else {
            refreshWebDavEntryPreviewsAsync(
                serverId = server.id,
                repo = repo,
                path = targetPath,
                entries = cachedEntries,
                expectedGen = expectedGen
            )
        }
    }

    fun navigateWebDavUp() {
        val current = WebDavPathUtils.normalizePath(_uiState.value.webDavCurrentDir)
        if (current == "/") return
        val parent = WebDavResource(path = current, isDirectory = true).parentPath
        navigateWebDavDirectory(parent, forceRefresh = false)
    }

    private suspend fun loadWebDavDirectoryInternal(
        serverId: String,
        repo: WebDavRepository,
        path: String,
        forceRefresh: Boolean,
        expectedGen: Long
    ) {
        _uiState.update { it.copy(webDavDirLoading = true, webDavDirError = null) }
        val result = withContext(Dispatchers.IO) {
            repo.browseDirectory(path = path, forceRefresh = forceRefresh)
        }
        if (sessionGeneration != expectedGen) return
        result.onSuccess { entries ->
            sessionCacheManager.forServer(serverId).putWebDavDirectory(path, entries)
            val previews = withContext(Dispatchers.IO) {
                repo.getCachedDirectoryPreviews(entries)
            }
            if (sessionGeneration != expectedGen) return@onSuccess
            var connectedToastToClear: String? = null
            _uiState.update { state ->
                if (state.activeServer?.id != serverId) {
                    state
                } else {
                    val wasConnecting = state.serverConnectionStatus != ServerConnectionStatus.CONNECTED ||
                        state.isTestingServer
                    val serverName = state.activeServer.name
                    val nextStatusMsg = if (wasConnecting) {
                        val msg = "已连接「$serverName」"
                        connectedToastToClear = msg
                        msg
                    } else if (state.statusMessage?.startsWith("无法连接") == true) {
                        null
                    } else {
                        state.statusMessage
                    }
                    if (state.webDavCurrentDir != path) {
                        state.copy(
                            isTestingServer = false,
                            serverConnectionStatus = ServerConnectionStatus.CONNECTED,
                            serverConnectionError = null,
                            statusMessage = nextStatusMsg
                        )
                    } else {
                        state.copy(
                            webDavCurrentDir = path,
                            webDavDirEntries = entries,
                            webDavEntryPreviews = previews,
                            webDavDirLoading = false,
                            webDavDirError = null,
                            isTestingServer = false,
                            serverConnectionStatus = ServerConnectionStatus.CONNECTED,
                            serverConnectionError = null,
                            statusMessage = nextStatusMsg
                        )
                    }
                }
            }
            connectedToastToClear?.let { msg ->
                scheduleTransientStatusAutoClear(expectedGen, msg)
            }
        }.onFailure { error ->
            if (error is CancellationException) return@onFailure
            val reason = ServerAddressHelper.describeConnectionError(error)
            logger.log(TAG, "Failed to browse WebDAV directory path=${RedactingDiagnosticLogger.hashItemToken(path)}", error)
            _uiState.update { state ->
                if (state.activeServer?.id != serverId || state.webDavCurrentDir != path) {
                    state
                } else {
                    val markConnectionFailed = path == "/" ||
                        state.serverConnectionStatus != ServerConnectionStatus.CONNECTED
                    val serverName = state.activeServer.name
                    val nextStatus = if (markConnectionFailed) ServerConnectionStatus.FAILED else state.serverConnectionStatus
                    val nextError = if (markConnectionFailed) reason else state.serverConnectionError
                    state.copy(
                        isLoading = false,
                        isTestingServer = false,
                        webDavDirLoading = false,
                        webDavDirError = "读取目录失败：$reason",
                        serverConnectionStatus = nextStatus,
                        serverConnectionError = nextError,
                        statusMessage = if (markConnectionFailed) "无法连接「$serverName」：$reason" else state.statusMessage
                    )
                }
            }
        }
    }

    fun toggleFavoriteWebDavDir(dirPath: String) {
        toggleFavoriteWebDavDirForServer(serverId = null, dirPath = dirPath)
    }

    fun toggleFavoriteWebDavDirForServer(serverId: String?, dirPath: String) {
        val server = resolveTargetWebDavServer(serverId) ?: return
        if (isServerPrivacyBlocked(server)) {
            val msg = "媒体源「${server.name}」已上锁，请先解锁隐私锁后再修改媒体库目录"
            _uiState.update {
                it.copy(
                    scraperNotice = msg,
                    serverFormNotice = msg,
                    serverFormIsError = true,
                    statusMessage = msg
                )
            }
            return
        }
        val repo = getOrCreateRepository(server) as? WebDavRepository ?: return
        val expectedGen = sessionGeneration
        val isActiveTarget = _uiState.value.activeServer?.id == server.id
        val normalizedPath = WebDavPathUtils.normalizePath(dirPath)

        viewModelScope.launch {
            var updatedServer: ServerConfig? = null
            var added = false
            var nextFavs: List<String> = emptyList()
            val savedConfig = withContext(Dispatchers.IO) {
                configStore.updateConfig { cfg ->
                    val latest = cfg.servers.firstOrNull { it.id == server.id } ?: return@updateConfig cfg
                    val currentFavs = latest.favoriteDirs.map(WebDavPathUtils::normalizePath).distinct()
                    val computedFavs = if (normalizedPath in currentFavs) {
                        added = false
                        currentFavs.filterNot { it == normalizedPath }
                    } else {
                        added = true
                        currentFavs + normalizedPath
                    }
                    nextFavs = computedFavs
                    val patched = latest.copy(favoriteDirs = computedFavs)
                    updatedServer = patched
                    cfg.copy(servers = cfg.servers.map { if (it.id == server.id) patched else it })
                }
            }
            val finalServer = updatedServer ?: return@launch

            latestSecretsConfig = savedConfig
            updateCachedRepositoryConfig(finalServer)
            repo.updateServerConfig(finalServer)
            if (isActiveTarget && _uiState.value.activeServer?.id == finalServer.id) {
                syncActiveSourceAuth(finalServer)
            }

            withContext(Dispatchers.IO) {
                repo.updateFavoriteDirs(nextFavs)
            }
            val newLibraries = withContext(Dispatchers.IO) {
                repo.getLibraries().getOrDefault(emptyList())
            }

            val cache = sessionCacheManager.forServer(finalServer.id)
            cache.libraries = newLibraries
            cache.clearLibraryPages(WebDavRepository.AGGREGATED_LIBRARY_ID)
            cache.clearLibraryPages(normalizedPath)

            val isWholeDav = normalizedPath == WebDavRepository.ROOT_VIDEOS_LIBRARY_ID
            val dirName = if (isWholeDav) "整个 DAV (/)" else normalizedPath.substringAfterLast('/')
            val noticeText = when {
                isWholeDav && added -> "已将「${finalServer.name}」整个 DAV 设为媒体库（将递归扫描全部目录）"
                isWholeDav && !added -> "已取消「${finalServer.name}」整盘媒体库挂载"
                added -> "已收藏「$dirName」为媒体库（共 ${nextFavs.size} 个媒体库目录）"
                else -> "已取消收藏「$dirName」"
            }

            if (!isActiveTarget || _uiState.value.activeServer?.id != finalServer.id) {
                _uiState.update { state ->
                    state.copy(
                        servers = savedConfig.servers,
                        scraperNotice = noticeText,
                        statusMessage = noticeText
                    )
                }
                return@launch
            }
            if (sessionGeneration != expectedGen) return@launch

            _uiState.update { state ->
                val keptLibId = state.selectedLibraryId?.takeIf { id -> newLibraries.any { it.id == id } }
                    ?: newLibraries.firstOrNull { it.id == WebDavRepository.AGGREGATED_LIBRARY_ID }?.id
                    ?: newLibraries.firstOrNull()?.id
                state.copy(
                    servers = savedConfig.servers,
                    activeServer = finalServer,
                    libraries = newLibraries,
                    selectedLibraryId = keptLibId,
                    items = if (newLibraries.isEmpty()) emptyList() else state.items,
                    totalItemsCount = if (newLibraries.isEmpty()) 0 else state.totalItemsCount,
                    hasMoreItems = if (newLibraries.isEmpty()) false else state.hasMoreItems,
                    scraperNotice = noticeText,
                    statusMessage = noticeText
                )
            }

            // 刚收藏目录时在后台流式预索引并增量刮削该目录（不阻塞文件目录浏览，支持随时取消）
            if (added) {
                webDavScanJob?.cancel()
                activeScanServerId = finalServer.id
                _uiState.update {
                    it.copy(
                        activeTaskBanner = LibraryTaskBanner(
                            title = "正在后台索引「$dirName」",
                            detail = "正在扫描新收藏的媒体库目录...",
                            fraction = null,
                            isActive = true,
                            canCancel = true,
                            canInspectDetails = true
                        )
                    )
                }
                webDavScanJob = viewModelScope.launch {
                    try {
                    val preScanResult = withContext(Dispatchers.IO) {
                        repo.indexLibraryProgressive(
                            libraryId = normalizedPath,
                            forceRefresh = false,
                            onProgress = { progress ->
                                if (sessionGeneration != expectedGen) return@indexLibraryProgressive
                                _uiState.update { state ->
                                    if (state.activeServer?.id != finalServer.id) state
                                    else state.copy(activeTaskBanner = buildWebDavScanBanner(progress))
                                }
                            }
                        )
                    }
                    if (sessionGeneration != expectedGen) return@launch

                    preScanResult.onSuccess {
                        cache.markWebDavLibraryIndexed(normalizedPath)
                        val updatedLastScanMs = withContext(Dispatchers.IO) { repo.getLastFullScanEpochMs() }
                        if (sessionGeneration != expectedGen) return@launch
                        cache.webDavLastScanEpochMs = updatedLastScanMs
                        _uiState.update { state ->
                            if (state.activeServer?.id != finalServer.id) state
                            else state.copy(webDavLastScanEpochMs = updatedLastScanMs)
                        }
                        if (tmdbApiClient.isConfigured()) {
                            launchWebDavScrape(
                                libraryId = normalizedPath,
                                forceRescrape = false,
                                silentWhenNothingNew = true
                            )
                        } else {
                            delay(1_200L)
                            if (sessionGeneration == expectedGen) {
                                _uiState.update { state ->
                                    if (scrapeJob?.isActive != true) state.copy(activeTaskBanner = null) else state
                                }
                            }
                        }
                    }.onFailure { error ->
                        if (error is CancellationException) return@onFailure
                        _uiState.update { it.copy(activeTaskBanner = null) }
                    }
                    } finally {
                        if (activeScanServerId == finalServer.id) {
                            activeScanServerId = null
                        }
                    }
                }
            }
        }
    }

    fun playWebDavFileDirectly(resource: WebDavResource) {
        val repo = activeRepository as? WebDavRepository ?: return
        if (resource.isDirectory) {
            navigateWebDavDirectory(resource.path)
            return
        }
        cancelNextEpisodeCountdownInternal()
        playbackStartJob?.cancel()
        playbackCompletedJob?.cancel()
        playbackCompletedJob = null
        val launchToken = playbackLaunchToken.incrementAndGet()
        val expectedGen = sessionGeneration
        val serverId = _uiState.value.activeServer?.id
        val normalizedTarget = WebDavPathUtils.normalizePath(resource.path)
        val currentDirEntries = _uiState.value.webDavDirEntries
        val siblingEntries = if (currentDirEntries.any { WebDavPathUtils.normalizePath(it.path) == normalizedTarget }) {
            currentDirEntries
        } else {
            serverId?.let { sessionCacheManager.getIfPresent(it)?.getWebDavDirectory(resource.parentPath) }
                ?: currentDirEntries
        }
        val (queue, startIdx) = PlaybackQueuePolicy.buildFromWebDavResources(
            entries = siblingEntries,
            startResourcePath = resource.path,
            fallbackResource = resource
        )
        playbackStartJob = viewModelScope.launch {
            _uiState.update { it.copy(statusMessage = "正在准备播放 ${resource.name}...") }
            val specResult = withContext(Dispatchers.IO) {
                repo.resolveDirectFilePlayback(resource)
            }
            if (sessionGeneration != expectedGen || playbackLaunchToken.get() != launchToken) return@launch
            val rawSpec = specResult.getOrElse { error ->
                _uiState.update {
                    it.copy(
                        statusMessage = "播放失败：${ServerAddressHelper.describeConnectionError(error)}"
                    )
                }
                return@launch
            }
            val (effectiveSpec, savedFolderFormat) = resolveAndApplySavedFolderFormat(
                serverId = serverId,
                spec = rawSpec,
                filePathHint = resource.path,
                fallbackDir = _uiState.value.webDavCurrentDir,
                seriesId = null
            )
            if (sessionGeneration != expectedGen || playbackLaunchToken.get() != launchToken) return@launch
            activePlaybackSpec = effectiveSpec
            latestVrStereoRuntimeSnapshot = VrStereoRuntimeSnapshot()
            lastVrStereoSnapshotEmitMs = 0L
            _uiState.update {
                it.copy(
                    statusMessage = null,
                    showSettings = false,
                    activeEpisodeId = null,
                    playbackQueue = queue,
                    playbackQueueIndex = startIdx,
                    playerHudVisible = true,
                    playerHudDrawer = PlayerHudDrawer.NONE,
                    playerHudLocked = false,
                    playerQuickFeedback = null,
                    microScrubState = MicroScrubState(),
                    nextEpisodeCountdownSec = null,
                    nextEpisodeCandidate = null,
                    nextQueueCandidate = null,
                    vrStereoCompareOriginal = false,
                    vrStereoRuntimeSnapshot = VrStereoRuntimeSnapshot()
                )
            }
            scheduleHudAutoHide()
            playbackEngine.play(
                spec = effectiveSpec,
                onRefreshExpiredSpec = {
                    logger.log(TAG, "Refreshing expired direct WebDAV/STRM stream for path=${RedactingDiagnosticLogger.hashItemToken(resource.path)}")
                    withContext(Dispatchers.IO) {
                        repo.resolveDirectFilePlayback(resource)
                    }.onSuccess { refreshed ->
                        if (playbackLaunchToken.get() == launchToken) {
                            activePlaybackSpec = refreshed
                        }
                    }
                },
                onPlaybackEnded = { onPlaybackCompleted(launchToken) },
                formatOverride = savedFolderFormat,
                onAutoDetectedFormat = { detectedFormat, reason ->
                    val label = formatVideoFormatLabel(detectedFormat)
                    showQuickFeedback("自动识别：$label（$reason）", 2_200L)
                }
            )
            if (sessionGeneration != expectedGen || playbackLaunchToken.get() != launchToken) return@launch
            withContext(Dispatchers.IO) {
                repo.reportPlaybackStart(effectiveSpec, effectiveSpec.startPositionMs)
            }
            if (sessionGeneration != expectedGen || playbackLaunchToken.get() != launchToken) return@launch
            startProgressHeartbeat()
        }
    }

    private fun resolveActiveCatalogLibraryId(state: CinemaUiState, query: String): String? = when (state.destination) {
        AppDestination.Movies -> VIRTUAL_MOVIES_LIBRARY_ID
        AppDestination.Shows -> VIRTUAL_SHOWS_LIBRARY_ID
        AppDestination.Home -> {
            if (query.isNotBlank() && state.activeServer?.type == SourceType.EMBY) {
                VIRTUAL_GLOBAL_SEARCH_ID
            } else {
                state.selectedLibraryId ?: state.libraries.firstOrNull()?.id
            }
        }
        is AppDestination.Library -> state.destination.libraryId
        AppDestination.WebDavFiles -> null
    }

    fun updateSearch(query: String) {
        val server = _uiState.value.activeServer
        val repo = activeRepository
        _uiState.update { it.copy(searchQuery = query) }
        if (server != null) {
            sessionCacheManager.forServer(server.id).lastSearchQuery = query
        }
        searchDebounceJob?.cancel()
        if (server == null || repo == null) return

        val expectedGen = sessionGeneration
        searchDebounceJob = viewModelScope.launch {
            delay(220L)
            if (sessionGeneration != expectedGen) return@launch
            val state = _uiState.value
            if (state.destination == AppDestination.WebDavFiles) return@launch
            val libId = resolveActiveCatalogLibraryId(state, query) ?: return@launch
            val activeViewMode = if (server.type == SourceType.EMBY && state.destination is AppDestination.Library) {
                state.libraryViewMode
            } else {
                LibraryViewMode.ALL
            }
            val activeFolderId = if (activeViewMode == LibraryViewMode.FOLDERS) state.embyFolderStack.lastOrNull()?.id else null
            loadLibraryContent(
                server = server,
                repo = repo,
                libraryId = libId,
                query = query,
                sortBy = state.sortBy,
                sortDirection = state.sortDirection,
                expectedGen = expectedGen,
                forceRefresh = false,
                preserveExistingOnScreen = false,
                viewMode = activeViewMode,
                folderId = activeFolderId
            )
        }
    }

    fun updateSort(sortBy: MediaSortBy) {
        val current = _uiState.value
        if (sortBy == MediaSortBy.RANDOM) {
            // 每次点击「随机排序」均强制重新洗牌拉取全新随机顺序
            applySortAndDirection(
                sortBy = MediaSortBy.RANDOM,
                sortDirection = SortDirection.DESCENDING,
                forceRefresh = true
            )
            return
        }
        val nextDirection = if (current.sortBy == sortBy) {
            current.sortDirection.toggled()
        } else {
            SortDirection.defaultFor(sortBy)
        }
        applySortAndDirection(sortBy = sortBy, sortDirection = nextDirection)
    }

    fun toggleSortDirection() {
        val current = _uiState.value
        if (current.sortBy == MediaSortBy.RANDOM) {
            applySortAndDirection(
                sortBy = MediaSortBy.RANDOM,
                sortDirection = SortDirection.DESCENDING,
                forceRefresh = true
            )
            return
        }
        applySortAndDirection(
            sortBy = current.sortBy,
            sortDirection = current.sortDirection.toggled()
        )
    }

    fun updateSortDirection(direction: SortDirection) {
        val current = _uiState.value
        if (current.sortBy == MediaSortBy.RANDOM) {
            applySortAndDirection(
                sortBy = MediaSortBy.RANDOM,
                sortDirection = SortDirection.DESCENDING,
                forceRefresh = true
            )
            return
        }
        if (current.sortDirection == direction) return
        applySortAndDirection(sortBy = current.sortBy, sortDirection = direction)
    }

    private fun applySortAndDirection(
        sortBy: MediaSortBy,
        sortDirection: SortDirection,
        forceRefresh: Boolean = false
    ) {
        val server = _uiState.value.activeServer
        val repo = activeRepository
        _uiState.update { it.copy(sortBy = sortBy, sortDirection = sortDirection) }
        if (server != null) {
            val cache = sessionCacheManager.forServer(server.id)
            cache.lastSortBy = sortBy
            cache.lastSortDirection = sortDirection
        }
        if (server == null || repo == null) return

        val state = _uiState.value
        if (state.destination == AppDestination.WebDavFiles) return
        val libId = resolveActiveCatalogLibraryId(state, state.searchQuery) ?: return
        val activeViewMode = if (server.type == SourceType.EMBY && state.destination is AppDestination.Library) {
            state.libraryViewMode
        } else {
            LibraryViewMode.ALL
        }
        val activeFolderId = if (activeViewMode == LibraryViewMode.FOLDERS) state.embyFolderStack.lastOrNull()?.id else null

        loadLibraryContent(
            server = server,
            repo = repo,
            libraryId = libId,
            query = state.searchQuery,
            sortBy = sortBy,
            sortDirection = sortDirection,
            expectedGen = sessionGeneration,
            forceRefresh = forceRefresh || sortBy == MediaSortBy.RANDOM,
            preserveExistingOnScreen = false,
            viewMode = activeViewMode,
            folderId = activeFolderId
        )
    }

    // --- 火山引擎豆包大模型流式语音搜索（零泄露本机加密凭据 + 实时中文转写） ---

    fun registerRecordAudioPermissionRequester(requester: (() -> Unit)?) {
        recordAudioPermissionRequester = requester
    }

    fun requestRecordAudioPermissionFromHost() {
        val requester = recordAudioPermissionRequester
        if (requester != null) {
            requester.invoke()
        } else {
            onVoiceSearchPermissionDenied()
        }
    }

    fun toggleVoiceSearch() {
        val currentVoice = _uiState.value.voiceSearch
        if (currentVoice.isActive) {
            finishVoiceSearch()
            return
        }
        startVoiceSearch()
    }

    fun startVoiceSearch() {
        val config = resolveEffectiveVolcAsrConfig()
        if (!config.isConfigured) {
            _uiState.update {
                it.copy(
                    voiceSearch = VoiceSearchUiState(
                        phase = VoiceSearchPhase.ERROR,
                        errorMessage = "尚未配置豆包语音密钥，请先在「设置 → 语音搜索」或「局域网网页导入」中填写 APP ID 与 Access Token"
                    ),
                    statusMessage = "请先在「设置 → 语音搜索」配置豆包 APP ID 与 Access Token"
                )
            }
            return
        }

        val expectedGen = sessionGeneration
        lastVoiceAudioLevel = 0f
        lastVoiceAudioLevelEmitMs = 0L
        voiceSearchClient.startListening(
            config = config,
            listener = object : DoubaoVoiceSearchClient.Listener {
                override fun onConnecting() {
                    lastVoiceAudioLevel = 0f
                    lastVoiceAudioLevelEmitMs = 0L
                    viewModelScope.launch(Dispatchers.Main.immediate) {
                        if (sessionGeneration != expectedGen) return@launch
                        _uiState.update {
                            it.copy(
                                voiceSearch = VoiceSearchUiState(
                                    phase = VoiceSearchPhase.CONNECTING,
                                    liveTranscript = "",
                                    audioLevel = 0f,
                                    errorMessage = null
                                )
                            )
                        }
                    }
                }

                override fun onListening() {
                    viewModelScope.launch(Dispatchers.Main.immediate) {
                        if (sessionGeneration != expectedGen) return@launch
                        _uiState.update {
                            it.copy(
                                voiceSearch = it.voiceSearch.copy(
                                    phase = VoiceSearchPhase.LISTENING,
                                    errorMessage = null
                                )
                            )
                        }
                    }
                }

                override fun onAudioLevel(level: Float) {
                    if (sessionGeneration != expectedGen) return
                    val nowMs = System.currentTimeMillis()
                    val prevLevel = lastVoiceAudioLevel
                    val isDropToZero = level <= 0.001f && prevLevel > 0.001f
                    val delta = abs(level - prevLevel)
                    val elapsed = nowMs - lastVoiceAudioLevelEmitMs
                    if (!isDropToZero && (delta < VOICE_AUDIO_LEVEL_MIN_DELTA || elapsed < VOICE_AUDIO_LEVEL_THROTTLE_MS)) {
                        return
                    }
                    lastVoiceAudioLevel = level
                    lastVoiceAudioLevelEmitMs = nowMs
                    viewModelScope.launch(Dispatchers.Main.immediate) {
                        if (sessionGeneration != expectedGen) return@launch
                        _uiState.update { state ->
                            if (state.voiceSearch.phase != VoiceSearchPhase.LISTENING) state
                            else state.copy(voiceSearch = state.voiceSearch.copy(audioLevel = level))
                        }
                    }
                }

                override fun onPartialTranscript(text: String) {
                    viewModelScope.launch(Dispatchers.Main.immediate) {
                        if (sessionGeneration != expectedGen) return@launch
                        _uiState.update { state ->
                            state.copy(
                                voiceSearch = state.voiceSearch.copy(
                                    liveTranscript = text,
                                    errorMessage = null
                                )
                            )
                        }
                        if (text.isNotBlank() && text != _uiState.value.searchQuery) {
                            updateSearch(text)
                        }
                    }
                }

                override fun onFinalizing() {
                    lastVoiceAudioLevel = 0f
                    lastVoiceAudioLevelEmitMs = 0L
                    viewModelScope.launch(Dispatchers.Main.immediate) {
                        if (sessionGeneration != expectedGen) return@launch
                        _uiState.update { state ->
                            state.copy(
                                voiceSearch = state.voiceSearch.copy(
                                    phase = VoiceSearchPhase.FINALIZING,
                                    audioLevel = 0f
                                )
                            )
                        }
                    }
                }

                override fun onCompleted(finalText: String) {
                    lastVoiceAudioLevel = 0f
                    lastVoiceAudioLevelEmitMs = 0L
                    viewModelScope.launch(Dispatchers.Main.immediate) {
                        if (sessionGeneration != expectedGen) return@launch
                        val resolved = finalText.trim()
                        _uiState.update { state ->
                            state.copy(
                                voiceSearch = VoiceSearchUiState(phase = VoiceSearchPhase.IDLE),
                                statusMessage = if (resolved.isNotEmpty()) {
                                    "语音识别完成：「$resolved」"
                                } else {
                                    "未检测到有效语音，请靠近麦克风重试"
                                }
                            )
                        }
                        if (resolved.isNotEmpty()) {
                            updateSearch(resolved)
                        }
                    }
                }

                override fun onError(message: String) {
                    lastVoiceAudioLevel = 0f
                    lastVoiceAudioLevelEmitMs = 0L
                    viewModelScope.launch(Dispatchers.Main.immediate) {
                        if (sessionGeneration != expectedGen) return@launch
                        _uiState.update { state ->
                            state.copy(
                                voiceSearch = VoiceSearchUiState(
                                    phase = VoiceSearchPhase.ERROR,
                                    liveTranscript = state.voiceSearch.liveTranscript,
                                    audioLevel = 0f,
                                    errorMessage = message
                                ),
                                statusMessage = message
                            )
                        }
                    }
                }

                override fun onWorkingResourceResolved(resourceId: String) {
                    val clean = resourceId.trim()
                    if (clean.isEmpty()) return
                    viewModelScope.launch(Dispatchers.Main.immediate) {
                        if (clean == _uiState.value.volcAsrResourceId) return@launch
                        val updated = withContext(Dispatchers.IO) {
                            configStore.updateConfig { current ->
                                current.copy(volcAsrResourceId = clean)
                            }
                        }
                        applySecretsToState(updated)
                    }
                }
            }
        )
    }

    fun finishVoiceSearch() {
        if (voiceSearchClient.isRunning()) {
            voiceSearchClient.finishListening()
        } else {
            _uiState.update { it.copy(voiceSearch = VoiceSearchUiState(phase = VoiceSearchPhase.IDLE)) }
        }
    }

    fun cancelVoiceSearch() {
        voiceSearchClient.cancel()
        _uiState.update { it.copy(voiceSearch = VoiceSearchUiState(phase = VoiceSearchPhase.IDLE)) }
    }

    fun onVoiceSearchPermissionDenied() {
        voiceSearchClient.cancel()
        _uiState.update {
            it.copy(
                voiceSearch = VoiceSearchUiState(
                    phase = VoiceSearchPhase.ERROR,
                    errorMessage = "未授予头显麦克风权限，请在系统权限弹窗中允许「录音」以使用中文语音搜索"
                ),
                statusMessage = "请允许麦克风权限后再使用语音搜索"
            )
        }
    }

    fun saveVoiceAsrSettings(
        appId: String,
        accessToken: String,
        resourceId: String
    ) {
        viewModelScope.launch {
            val cleanAppId = appId.trim()
            val cleanToken = accessToken.trim()
            val cleanResId = resourceId.trim().ifBlank { AppSecretsConfig.DEFAULT_VOLC_ASR_RESOURCE_ID }
            val updated = withContext(Dispatchers.IO) {
                configStore.updateConfig { current ->
                    current.copy(
                        volcAsrAppId = cleanAppId,
                        volcAsrAccessToken = cleanToken,
                        volcAsrResourceId = cleanResId
                    )
                }
            }
            applySecretsToState(updated)
            _uiState.update {
                it.copy(
                    voiceAsrNotice = if (cleanToken.isNotEmpty()) {
                        "已本机加密保存豆包语音配置（Resource ID：$cleanResId），点击搜索栏麦克风即可说中文搜索。"
                    } else if (BuildConfig.DEFAULT_VOLC_ASR_ACCESS_TOKEN.isNotBlank()) {
                        "已清除自定义覆盖，当前将恢复本机编译注入的默认豆包语音配置。"
                    } else {
                        "已清除本机豆包语音配置，如需语音搜索请重新填写火山引擎密钥。"
                    }
                )
            }
        }
    }

    fun testVoiceAsrConnection(
        appId: String,
        accessToken: String,
        resourceId: String
    ) {
        voiceTestJob?.cancel()
        val cleanAppId = appId.trim()
        val cleanToken = accessToken.trim()
        val cleanResId = resourceId.trim().ifBlank { AppSecretsConfig.DEFAULT_VOLC_ASR_RESOURCE_ID }
        val candidateConfig = DoubaoAsrConfig(
            appId = cleanAppId,
            accessToken = cleanToken,
            resourceId = cleanResId
        )
        if (!candidateConfig.isConfigured) {
            _uiState.update {
                it.copy(voiceAsrNotice = "请先填写火山引擎 API Key（或旧版 APP ID + Access Token）再测试连接。")
            }
            return
        }
        _uiState.update {
            it.copy(
                isTestingVoiceAsr = true,
                voiceAsrNotice = "正在校验火山引擎豆包流式 ASR 连接与鉴权..."
            )
        }
        voiceTestJob = viewModelScope.launch {
            val testResult = withContext(Dispatchers.IO) {
                voiceSearchClient.testConnection(candidateConfig)
            }
            testResult.onSuccess { workingResourceId ->
                val updated = withContext(Dispatchers.IO) {
                    configStore.updateConfig { current ->
                        current.copy(
                            volcAsrAppId = cleanAppId,
                            volcAsrAccessToken = cleanToken,
                            volcAsrResourceId = workingResourceId
                        )
                    }
                }
                applySecretsToState(updated)
                val autoNote = if (workingResourceId != cleanResId) {
                    "（已自动适配为可用版本 $workingResourceId）"
                } else {
                    ""
                }
                _uiState.update {
                    it.copy(
                        isTestingVoiceAsr = false,
                        voiceAsrNotice = "连接成功并已加密保存！当前流式模型：$workingResourceId$autoNote"
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isTestingVoiceAsr = false,
                        voiceAsrNotice = "连接测试失败：${err.message ?: "请检查网络与密钥"}"
                    )
                }
            }
        }
    }

    fun clearVoiceAsrNotice() {
        _uiState.update { it.copy(voiceAsrNotice = null) }
    }

    // --- 详情页与分季分集（独立 isDetailLoading，绝不牵连底层列表与滚动位置） ---

    fun openItemDetail(item: MediaItem) {
        if (item.isCollection) {
            openCollection(item)
            return
        }
        if (item.isFolder || item.type == MediaType.FOLDER) {
            openEmbyFolder(item)
            return
        }
        val repo = activeRepository ?: return
        val serverId = _uiState.value.activeServer?.id ?: return
        val expectedGen = sessionGeneration
        val cache = sessionCacheManager.forServer(serverId)
        val isWebDav = repo is WebDavRepository

        // 若从「继续观看」等入口点击了单集条目且带有 seriesId，先算出目标剧集 ID，避免同作品重复压入返回栈
        val isEpisodeRedirect = item.type == MediaType.EPISODE && !item.seriesId.isNullOrBlank()
        val targetItemId = if (isEpisodeRedirect) item.seriesId!! else item.id
        val targetFocusEpisodeId = if (isEpisodeRedirect) item.id else null
        val targetSeasonNumber = if (isEpisodeRedirect) item.seasonNumber else null

        // 若从另一个影片详情（如「其他类似」）或合集页跳转，推入返回栈以支持逐级原路返回
        val currentState = _uiState.value
        val currentSelected = currentState.selectedItem
        val currentCol = currentState.activeCollection
        if (currentSelected != null && currentSelected.id != targetItemId) {
            pushDetailNavSnapshot(
                DetailOverlaySnapshot.ItemSnapshot(
                    item = currentSelected,
                    seasons = currentState.seasons,
                    selectedSeasonId = currentState.selectedSeasonId,
                    episodes = currentState.episodes,
                    focusedEpisodeId = currentState.focusedEpisodeId,
                    parts = currentState.detailParts,
                    collections = currentState.detailCollections,
                    similarItems = currentState.detailSimilarItems
                )
            )
        } else if (currentSelected == null && currentCol != null) {
            pushDetailNavSnapshot(
                DetailOverlaySnapshot.CollectionSnapshot(
                    collection = currentCol,
                    items = currentState.collectionItems
                )
            )
        }

        detailLoadJob?.cancel()
        detailExtrasLoadJob?.cancel()
        detailExtrasLoadJob = null
        episodeDetailHydrateJob?.cancel()
        episodeDetailHydrateJob = null
        userSelectedSeasonInCurrentDetail = false

        val inMemorySeries = if (isEpisodeRedirect) {
            val snap = _uiState.value
            cache.getDetail(targetItemId)
                ?: snap.homeLatestShows.firstOrNull { it.id == targetItemId }
                ?: snap.items.firstOrNull { it.id == targetItemId }
                ?: snap.homeRandomPicks.firstOrNull { it.id == targetItemId }
                ?: snap.latestShelves.firstNotNullOfOrNull { shelf ->
                    shelf.items.firstOrNull { it.id == targetItemId }
                }
        } else {
            null
        }

        val cachedDetail = cache.getDetail(targetItemId) ?: inMemorySeries
        val initialDetail = cachedDetail ?: if (isEpisodeRedirect) {
            MediaItem(
                id = targetItemId,
                title = item.seriesName?.takeIf { it.isNotBlank() } ?: item.title,
                type = MediaType.SERIES,
                overview = item.overview,
                year = item.year,
                rating = item.rating,
                genres = item.genres,
                primaryImageUrl = item.primaryImageUrl,
                backdropImageUrl = item.backdropImageUrl ?: item.thumbImageUrl,
                thumbImageUrl = item.thumbImageUrl
            )
        } else {
            item
        }
        val cachedSeasons = if (initialDetail.type == MediaType.SERIES) {
            cache.getSeasons(initialDetail.id).orEmpty()
        } else {
            emptyList()
        }
        val initialSeasonId = if (targetSeasonNumber != null) {
            cachedSeasons.firstOrNull { it.seasonNumber == targetSeasonNumber }?.id
                ?: cachedSeasons.firstOrNull()?.id
        } else {
            cachedSeasons.firstOrNull()?.id
        }
        val cachedEpisodes = if (initialSeasonId != null) {
            cache.getEpisodes(initialDetail.id, initialSeasonId).orEmpty()
        } else {
            emptyList()
        }
        val showDetailSpinner = cachedDetail == null ||
            (initialDetail.type == MediaType.SERIES && cachedSeasons.isEmpty())

        // 绝不触碰全局 isLoading、items 或 scrollPositions！
        _uiState.update {
            it.copy(
                selectedItem = initialDetail,
                activeCollection = null,
                detailParts = emptyList(),
                detailCollections = emptyList(),
                detailSimilarItems = emptyList(),
                detailBackDepth = detailNavStack.size,
                seasons = cachedSeasons,
                selectedSeasonId = initialSeasonId,
                episodes = cachedEpisodes,
                focusedEpisodeId = targetFocusEpisodeId,
                showSettings = false,
                isDetailLoading = showDetailSpinner
            )
        }

        detailLoadJob = viewModelScope.launch {
            val embyDetailFresh = !isWebDav &&
                cachedDetail != null &&
                cachedDetail.mediaSources.isNotEmpty() &&
                cache.isDetailFresh(targetItemId, ServerSessionCache.EMBY_EPISODE_CACHE_TTL_MS)

            val detailed = if (embyDetailFresh) {
                null
            } else {
                withContext(Dispatchers.IO) {
                    repo.getItemDetail(targetItemId).getOrNull()
                }
            }
            if (sessionGeneration != expectedGen) return@launch

            val effectiveDetail = if (detailed != null) {
                cache.putDetail(detailed)
                cache.updateItemInPlace(detailed)
                detailed
            } else {
                initialDetail
            }

            if (_uiState.value.selectedItem?.id != targetItemId) return@launch

            _uiState.update { state ->
                state.copy(
                    selectedItem = effectiveDetail,
                    items = if (detailed != null) {
                        state.items.map { if (it.id == detailed.id) detailed else it }
                    } else {
                        state.items
                    },
                    latestShelves = if (detailed != null && state.latestShelves.any { shelf -> shelf.items.any { it.id == detailed.id } }) {
                        state.latestShelves.map { shelf ->
                            if (shelf.items.any { it.id == detailed.id }) {
                                shelf.copy(items = shelf.items.map { if (it.id == detailed.id) detailed else it })
                            } else {
                                shelf
                            }
                        }
                    } else {
                        state.latestShelves
                    },
                    isDetailLoading = if (effectiveDetail.type == MediaType.SERIES) state.isDetailLoading else false
                )
            }

            // 并发拉取多 CD 分段（AdditionalParts）、所属合集（BoxSet）与其他类似推荐（Similar）
            launchDetailExtrasLoad(
                repo = repo,
                effectiveDetail = effectiveDetail,
                expectedGen = expectedGen
            )

            if (effectiveDetail.type == MediaType.SERIES) {
                val seasons = if (embyDetailFresh && cachedSeasons.isNotEmpty()) {
                    cachedSeasons
                } else {
                    val seasonsResult = withContext(Dispatchers.IO) {
                        repo.getSeasons(effectiveDetail.id)
                    }
                    if (sessionGeneration != expectedGen || _uiState.value.selectedItem?.id != targetItemId) return@launch

                    seasonsResult.getOrElse { error ->
                        logger.log(TAG, "Failed to load seasons for item=${RedactingDiagnosticLogger.hashItemToken(effectiveDetail.id)}", error)
                        _uiState.update {
                            it.copy(
                                isDetailLoading = false,
                                statusMessage = if (cachedSeasons.isEmpty()) {
                                    "加载剧集分季失败：${ServerAddressHelper.describeConnectionError(error)}"
                                } else {
                                    it.statusMessage
                                }
                            )
                        }
                        return@launch
                    }.also { loadedSeasons ->
                        cache.putSeasons(effectiveDetail.id, loadedSeasons)
                    }
                }

                val targetSeasonId = resolveTargetSeasonId(
                    seasons = seasons,
                    currentSelectedSeasonId = _uiState.value.selectedSeasonId,
                    targetSeasonNumber = targetSeasonNumber,
                    userExplicitlySelectedSeason = userSelectedSeasonInCurrentDetail
                )
                val targetSeason = seasons.firstOrNull { it.id == targetSeasonId }
                val seasonCachedEps = targetSeasonId?.let { cache.getEpisodes(effectiveDetail.id, it) }
                val embyEpisodesFresh = !isWebDav &&
                    targetSeasonId != null &&
                    seasonCachedEps != null &&
                    cache.isEpisodesFresh(
                        effectiveDetail.id,
                        targetSeasonId,
                        ServerSessionCache.EMBY_EPISODE_CACHE_TTL_MS
                    )

                _uiState.update {
                    it.copy(
                        seasons = seasons,
                        selectedSeasonId = targetSeasonId,
                        episodes = seasonCachedEps ?: it.episodes,
                        isDetailLoading = targetSeasonId != null && seasonCachedEps == null
                    )
                }

                if (targetSeasonId != null) {
                    if (embyEpisodesFresh) {
                        _uiState.update { it.copy(isDetailLoading = false) }
                    } else {
                        loadEpisodesForSeason(
                            serverId = serverId,
                            repo = repo,
                            seriesId = effectiveDetail.id,
                            seasonId = targetSeasonId,
                            expectedGen = expectedGen,
                            silent = seasonCachedEps != null,
                            seasonNumber = targetSeason?.seasonNumber
                        )
                    }
                } else {
                    _uiState.update { it.copy(isDetailLoading = false) }
                }
            }
        }
    }

    fun selectSeason(seasonId: String) {
        val seriesId = _uiState.value.selectedItem?.id ?: return
        val serverId = _uiState.value.activeServer?.id ?: return
        val repo = activeRepository ?: return
        val expectedGen = sessionGeneration
        val cache = sessionCacheManager.forServer(serverId)
        val cachedEpisodes = cache.getEpisodes(seriesId, seasonId)
        userSelectedSeasonInCurrentDetail = true

        if (_uiState.value.selectedSeasonId == seasonId && _uiState.value.episodes.isNotEmpty()) return

        detailLoadJob?.cancel()
        episodeDetailHydrateJob?.cancel()
        episodeDetailHydrateJob = null

        _uiState.update {
            it.copy(
                selectedSeasonId = seasonId,
                episodes = cachedEpisodes.orEmpty(),
                isDetailLoading = cachedEpisodes == null
            )
        }

        val isWebDav = repo is WebDavRepository
        if (!isWebDav &&
            cachedEpisodes != null &&
            cache.isEpisodesFresh(seriesId, seasonId, ServerSessionCache.EMBY_EPISODE_CACHE_TTL_MS)
        ) {
            return
        }

        val targetSeasonNumber = _uiState.value.seasons
            .firstOrNull { it.id == seasonId }
            ?.seasonNumber
            ?: cache.getSeasons(seriesId)?.firstOrNull { it.id == seasonId }?.seasonNumber

        detailLoadJob = viewModelScope.launch {
            loadEpisodesForSeason(
                serverId = serverId,
                repo = repo,
                seriesId = seriesId,
                seasonId = seasonId,
                expectedGen = expectedGen,
                silent = cachedEpisodes != null,
                seasonNumber = targetSeasonNumber
            )
        }
    }

    private suspend fun loadEpisodesForSeason(
        serverId: String,
        repo: MediaRepository,
        seriesId: String,
        seasonId: String,
        expectedGen: Long,
        silent: Boolean,
        seasonNumber: Int? = null
    ) {
        val episodesResult = withContext(Dispatchers.IO) {
            repo.getEpisodes(seriesId, seasonId)
        }
        if (sessionGeneration != expectedGen) return

        episodesResult.onSuccess { list ->
            val cache = sessionCacheManager.forServer(serverId)
            cache.putEpisodes(seriesId, seasonId, list)
            _uiState.update { state ->
                if (state.selectedItem?.id != seriesId || state.selectedSeasonId != seasonId) {
                    state.copy(isDetailLoading = false)
                } else {
                    state.copy(episodes = list, isDetailLoading = false)
                }
            }
            if (repo is WebDavRepository) {
                val resolvedSeasonNumber = seasonNumber
                    ?: _uiState.value.seasons.firstOrNull { it.id == seasonId }?.seasonNumber
                    ?: cache.getSeasons(seriesId)?.firstOrNull { it.id == seasonId }?.seasonNumber
                    ?: list.firstOrNull()?.seasonNumber
                if (resolvedSeasonNumber != null) {
                    launchWebDavSeasonEpisodeEnrichment(
                        serverId = serverId,
                        repo = repo,
                        seriesId = seriesId,
                        seasonId = seasonId,
                        seasonNumber = resolvedSeasonNumber,
                        expectedGen = expectedGen
                    )
                }
            }
        }.onFailure { error ->
            logger.log(TAG, "Failed to load episodes for season=$seasonId", error)
            _uiState.update { state ->
                state.copy(
                    isDetailLoading = false,
                    statusMessage = if (silent) {
                        state.statusMessage
                    } else {
                        "加载分集失败：${ServerAddressHelper.describeConnectionError(error)}"
                    }
                )
            }
        }
    }

    /**
     * 后台按需加载 WebDAV 剧集当前选中分季的 TMDB 单集详情（集名、简介与 `w300` 剧照，7 天 TTL 缓存）：
     * 进入详情页或切季时已 0ms 渲染本地/缓存分集，此处仅在缺失或过期时静默补全并平滑刷新当前详情页。
     */
    private fun launchWebDavSeasonEpisodeEnrichment(
        serverId: String,
        repo: WebDavRepository,
        seriesId: String,
        seasonId: String,
        seasonNumber: Int,
        expectedGen: Long,
        forceRefresh: Boolean = false
    ) {
        episodeDetailHydrateJob?.cancel()
        episodeDetailHydrateJob = viewModelScope.launch {
            val updated = withContext(Dispatchers.IO) {
                runCatching {
                    repo.ensureSeasonEpisodesMetadataLoaded(
                        seriesId = seriesId,
                        seasonNumber = seasonNumber,
                        engine = hybridScraperEngine,
                        forceRefresh = forceRefresh
                    )
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    logger.log(
                        TAG,
                        "按需拉取 WebDAV 分季单集详情失败 series=${RedactingDiagnosticLogger.hashItemToken(seriesId)} S$seasonNumber (${err::class.java.simpleName})"
                    )
                }.getOrDefault(false)
            }
            if (!updated || sessionGeneration != expectedGen) return@launch

            val refreshedEpisodes = withContext(Dispatchers.IO) {
                repo.getEpisodes(seriesId, seasonId).getOrNull()
            }
            val refreshedSeries = withContext(Dispatchers.IO) {
                repo.getItemDetail(seriesId).getOrNull()
            }
            if (sessionGeneration != expectedGen) return@launch

            val cache = sessionCacheManager.forServer(serverId)
            if (refreshedEpisodes != null) {
                cache.putEpisodes(seriesId, seasonId, refreshedEpisodes)
            }
            if (refreshedSeries != null) {
                cache.putDetail(refreshedSeries)
                cache.updateItemInPlace(refreshedSeries)
            }

            _uiState.update { state ->
                if (state.activeServer?.id != serverId) return@update state
                val updatedItems = if (refreshedSeries != null) {
                    state.items.map { if (it.id == seriesId) refreshedSeries else it }
                } else {
                    state.items
                }
                val updatedContinue = if (refreshedSeries != null) {
                    state.continueWatching.map { if (it.id == seriesId) refreshedSeries else it }
                } else {
                    state.continueWatching
                }
                val stillViewingSeries = state.selectedItem?.id == seriesId
                val stillViewingSeason = stillViewingSeries && state.selectedSeasonId == seasonId
                state.copy(
                    items = updatedItems,
                    continueWatching = updatedContinue,
                    selectedItem = if (stillViewingSeries && refreshedSeries != null) refreshedSeries else state.selectedItem,
                    episodes = if (stillViewingSeason && refreshedEpisodes != null) refreshedEpisodes else state.episodes
                )
            }
        }
    }

    fun updateEpisodeViewMode(mode: EpisodeViewMode) {
        _uiState.update { it.copy(episodeViewMode = mode) }
    }

    private fun launchDetailExtrasLoad(
        repo: MediaRepository,
        effectiveDetail: MediaItem,
        expectedGen: Long
    ) {
        detailExtrasLoadJob?.cancel()
        val itemId = effectiveDetail.id
        detailExtrasLoadJob = viewModelScope.launch {
            coroutineScope {
                val partsDeferred: kotlinx.coroutines.Deferred<List<MediaItem>>? =
                    if (effectiveDetail.type != MediaType.SERIES && !effectiveDetail.isFolder) {
                        async(Dispatchers.IO) {
                            repo.getAdditionalParts(itemId).getOrDefault(emptyList())
                        }
                    } else {
                        null
                    }
                val collectionsDeferred = async(Dispatchers.IO) {
                    repo.getItemCollections(itemId).getOrDefault(emptyList())
                }
                val similarDeferred = async(Dispatchers.IO) {
                    repo.getSimilarItems(itemId, limit = 16).getOrDefault(emptyList())
                }

                val additionalParts = partsDeferred?.await().orEmpty()
                val collections = collectionsDeferred.await()
                val similar = similarDeferred.await()

                if (sessionGeneration != expectedGen) return@coroutineScope
                if (_uiState.value.selectedItem?.id != itemId) return@coroutineScope

                val equalParts = MediaPartHelper.buildEqualParts(effectiveDetail, additionalParts)
                _uiState.update { state ->
                    if (state.selectedItem?.id != itemId) state
                    else state.copy(
                        detailParts = equalParts,
                        detailCollections = collections,
                        detailSimilarItems = similar
                    )
                }
            }
        }
    }

    fun openCollection(collection: MediaItem) {
        val repo = activeRepository ?: return
        val expectedGen = sessionGeneration
        val currentState = _uiState.value
        val currentSelected = currentState.selectedItem
        val currentCol = currentState.activeCollection

        if (currentSelected != null) {
            pushDetailNavSnapshot(
                DetailOverlaySnapshot.ItemSnapshot(
                    item = currentSelected,
                    seasons = currentState.seasons,
                    selectedSeasonId = currentState.selectedSeasonId,
                    episodes = currentState.episodes,
                    focusedEpisodeId = currentState.focusedEpisodeId,
                    parts = currentState.detailParts,
                    collections = currentState.detailCollections,
                    similarItems = currentState.detailSimilarItems
                )
            )
        } else if (currentCol != null && currentCol.id != collection.id) {
            pushDetailNavSnapshot(
                DetailOverlaySnapshot.CollectionSnapshot(
                    collection = currentCol,
                    items = currentState.collectionItems
                )
            )
        }

        detailLoadJob?.cancel()
        detailExtrasLoadJob?.cancel()
        collectionLoadJob?.cancel()

        _uiState.update {
            it.copy(
                selectedItem = null,
                detailParts = emptyList(),
                detailCollections = emptyList(),
                detailSimilarItems = emptyList(),
                seasons = emptyList(),
                selectedSeasonId = null,
                episodes = emptyList(),
                focusedEpisodeId = null,
                isDetailLoading = false,
                activeCollection = collection,
                collectionItems = emptyList(),
                isCollectionLoading = true,
                detailBackDepth = detailNavStack.size,
                showSettings = false
            )
        }

        collectionLoadJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                repo.getCollectionItems(collection.id, limit = 120)
            }
            if (sessionGeneration != expectedGen) return@launch
            if (_uiState.value.activeCollection?.id != collection.id) return@launch

            result.onSuccess { items ->
                _uiState.update { state ->
                    if (state.activeCollection?.id != collection.id) state
                    else state.copy(
                        collectionItems = items,
                        isCollectionLoading = false
                    )
                }
            }.onFailure { error ->
                logger.log(TAG, "Failed to load collection=${RedactingDiagnosticLogger.hashItemToken(collection.id)}", error)
                _uiState.update { state ->
                    state.copy(
                        isCollectionLoading = false,
                        statusMessage = "加载合集内容失败：${ServerAddressHelper.describeConnectionError(error)}"
                    )
                }
            }
        }
    }

    fun closeCollection() {
        closeItemDetail()
    }

    fun closeItemDetail() {
        detailLoadJob?.cancel()
        detailLoadJob = null
        detailExtrasLoadJob?.cancel()
        detailExtrasLoadJob = null
        collectionLoadJob?.cancel()
        collectionLoadJob = null
        episodeDetailHydrateJob?.cancel()
        episodeDetailHydrateJob = null
        userSelectedSeasonInCurrentDetail = false

        val previous = detailNavStack.removeLastOrNull()
        val cache = _uiState.value.activeServer?.id?.let { sessionCacheManager.getIfPresent(it) }
        fun MediaItem.mergedWithLatestCache(): MediaItem {
            val cached = cache?.getDetail(id) ?: return this
            return copy(
                runtimeTicks = if (cached.runtimeTicks > 0L) cached.runtimeTicks else runtimeTicks,
                playbackPositionTicks = cached.playbackPositionTicks,
                played = cached.played
            )
        }
        when (previous) {
            is DetailOverlaySnapshot.ItemSnapshot -> {
                val mergedItem = previous.item.mergedWithLatestCache()
                val mergedEpisodes = if (cache != null && previous.selectedSeasonId != null) {
                    cache.getEpisodes(mergedItem.id, previous.selectedSeasonId) ?: previous.episodes
                } else {
                    previous.episodes
                }
                val mergedParts = if (cache != null && previous.parts.isNotEmpty()) {
                    previous.parts.map { part -> part.copy(item = part.item.mergedWithLatestCache()) }
                } else {
                    previous.parts
                }
                val mergedSimilar = if (cache != null && previous.similarItems.isNotEmpty()) {
                    previous.similarItems.map { it.mergedWithLatestCache() }
                } else {
                    previous.similarItems
                }
                _uiState.update {
                    it.copy(
                        selectedItem = mergedItem,
                        seasons = previous.seasons,
                        selectedSeasonId = previous.selectedSeasonId,
                        episodes = mergedEpisodes,
                        focusedEpisodeId = previous.focusedEpisodeId,
                        detailParts = mergedParts,
                        detailCollections = previous.collections,
                        detailSimilarItems = mergedSimilar,
                        activeCollection = null,
                        collectionItems = emptyList(),
                        isCollectionLoading = false,
                        isDetailLoading = false,
                        detailBackDepth = detailNavStack.size
                    )
                }
            }
            is DetailOverlaySnapshot.CollectionSnapshot -> {
                val mergedCollectionItems = if (cache != null && previous.items.isNotEmpty()) {
                    previous.items.map { it.mergedWithLatestCache() }
                } else {
                    previous.items
                }
                _uiState.update {
                    it.copy(
                        selectedItem = null,
                        seasons = emptyList(),
                        selectedSeasonId = null,
                        episodes = emptyList(),
                        focusedEpisodeId = null,
                        detailParts = emptyList(),
                        detailCollections = emptyList(),
                        detailSimilarItems = emptyList(),
                        activeCollection = previous.collection,
                        collectionItems = mergedCollectionItems,
                        isCollectionLoading = false,
                        isDetailLoading = false,
                        detailBackDepth = detailNavStack.size
                    )
                }
            }
            null -> {
                // 仅关闭详情/合集叠层，绝不重新加载片库、绝不修改 scrollPositions！
                _uiState.update {
                    it.copy(
                        selectedItem = null,
                        seasons = emptyList(),
                        selectedSeasonId = null,
                        episodes = emptyList(),
                        focusedEpisodeId = null,
                        detailParts = emptyList(),
                        detailCollections = emptyList(),
                        detailSimilarItems = emptyList(),
                        activeCollection = null,
                        collectionItems = emptyList(),
                        isCollectionLoading = false,
                        isDetailLoading = false,
                        detailBackDepth = 0
                    )
                }
            }
        }
    }

    fun playMediaPart(part: MediaPartItem, restartFromBeginning: Boolean = false) {
        val state = _uiState.value
        val parts = state.detailParts.takeIf { it.isNotEmpty() } ?: listOf(part)
        val (queue, startIdx) = PlaybackQueuePolicy.buildFromMediaParts(
            parts = parts,
            parentItem = state.selectedItem,
            startPartItemId = part.item.id
        )
        val resolvedIdx = startIdx.coerceAtLeast(0)
        val rawTarget = queue.getOrNull(resolvedIdx)?.item ?: part.item
        val targetItem = if (restartFromBeginning) {
            rawTarget.copy(playbackPositionTicks = 0L)
        } else {
            rawTarget
        }
        startPlaybackForItem(
            item = targetItem,
            queueOverride = queue,
            queueIndexOverride = resolvedIdx
        )
    }

    // --- 统一播放队列、随机播放与自动连播下一个 ---

    fun playEpisode(episode: Episode) {
        val state = _uiState.value
        val series = state.selectedItem
        val seasonEpisodes = if (state.episodes.any { it.id == episode.id }) {
            state.episodes
        } else {
            listOf(episode)
        }
        val (queue, startIdx) = PlaybackQueuePolicy.buildFromEpisodes(
            episodes = seasonEpisodes,
            seriesName = series?.title,
            backdropUrl = series?.backdropImageUrl,
            startEpisodeId = episode.id
        )
        val targetItem = queue.getOrNull(startIdx)?.item ?: episode.toMediaItem(
            backdropUrl = series?.backdropImageUrl,
            seriesName = series?.title
        )
        startPlaybackForItem(
            item = targetItem,
            queueOverride = queue,
            queueIndexOverride = startIdx.coerceAtLeast(0)
        )
    }

    fun playItem(item: MediaItem) {
        if (item.isFolder || item.type == MediaType.FOLDER) {
            openEmbyFolder(item)
            return
        }
        val state = _uiState.value
        var explicitQueue: List<PlaybackQueueEntry>? = null
        var explicitIndex = -1

        if (item.type == MediaType.EPISODE && state.episodes.any { it.id == item.id }) {
            val series = state.selectedItem
            val (builtQueue, idx) = PlaybackQueuePolicy.buildFromEpisodes(
                episodes = state.episodes,
                seriesName = item.seriesName ?: series?.title,
                backdropUrl = item.backdropImageUrl ?: series?.backdropImageUrl,
                startEpisodeId = item.id
            )
            if (idx >= 0 && builtQueue.isNotEmpty()) {
                explicitQueue = builtQueue
                explicitIndex = idx
            }
        } else if (state.detailParts.size >= 2 && state.detailParts.any { it.item.id == item.id }) {
            val (builtQueue, idx) = PlaybackQueuePolicy.buildFromMediaParts(
                parts = state.detailParts,
                parentItem = state.selectedItem,
                startPartItemId = item.id
            )
            if (idx >= 0 && builtQueue.isNotEmpty()) {
                explicitQueue = builtQueue
                explicitIndex = idx
            }
        } else if (PlaybackQueuePolicy.isDirectlyPlayable(item) &&
            state.items.any { it.id == item.id }
        ) {
            val (builtQueue, idx) = PlaybackQueuePolicy.buildFromMediaItems(
                items = state.items,
                startItemId = item.id
            )
            if (idx >= 0 && builtQueue.isNotEmpty()) {
                explicitQueue = builtQueue
                explicitIndex = idx
            }
        } else if (PlaybackQueuePolicy.isDirectlyPlayable(item)) {
            // 若在 WebDAV 首页/继续观看中起播视频且其父目录已缓存，自动构造同目录自然排序队列支持上一曲/下一曲
            val server = state.activeServer
            val itemPath = item.filePath?.takeIf { it.isNotBlank() }
            if (server?.type == SourceType.WEBDAV && itemPath != null) {
                val normalizedPath = WebDavPathUtils.normalizePath(itemPath)
                val parentDir = FolderFormatPreferenceStore.extractParentFolderPath(normalizedPath) ?: "/"
                val cachedDirEntries = sessionCacheManager.getIfPresent(server.id)?.getWebDavDirectory(parentDir)
                if (!cachedDirEntries.isNullOrEmpty()) {
                    val (builtQueue, idx) = PlaybackQueuePolicy.buildFromWebDavResources(
                        entries = cachedDirEntries,
                        startResourcePath = normalizedPath
                    )
                    if (idx >= 0 && builtQueue.isNotEmpty()) {
                        explicitQueue = builtQueue.mapIndexed { i, entry ->
                            if (i == idx) entry.copy(item = item) else entry
                        }
                        explicitIndex = idx
                    }
                }
            }
            if (explicitQueue == null) {
                explicitQueue = listOf(
                    PlaybackQueueEntry(
                        item = item,
                        subtitleLabel = PlaybackQueuePolicy.formatEntrySubtitle(item)
                    )
                )
                explicitIndex = 0
            }
        }

        startPlaybackForItem(
            item = item,
            queueOverride = explicitQueue,
            queueIndexOverride = explicitIndex
        )
    }

    fun playQueueIndex(index: Int) {
        val queue = _uiState.value.playbackQueue
        if (index !in queue.indices) return
        cancelNextEpisodeCountdownInternal()
        startPlaybackForItem(
            item = queue[index].item,
            queueOverride = queue,
            queueIndexOverride = index
        )
    }

    fun toggleAutoPlayNext() {
        val nextEnabled = !_uiState.value.autoPlayNextEnabled
        if (!nextEnabled && _uiState.value.nextEpisodeCountdownSec != null) {
            cancelNextEpisodeCountdownInternal()
        }
        _uiState.update { state ->
            state.copy(
                autoPlayNextEnabled = nextEnabled,
                nextEpisodeCountdownSec = if (nextEnabled) state.nextEpisodeCountdownSec else null,
                nextQueueCandidate = if (nextEnabled) state.nextQueueCandidate else null,
                nextEpisodeCandidate = if (nextEnabled) state.nextEpisodeCandidate else null
            )
        }
        showQuickFeedback(
            if (nextEnabled) "已开启自动连播下一项" else "已关闭自动连播",
            1_500L
        )
        keepPlayerHudAlive()
    }

    fun shuffleRemainingQueue() {
        val state = _uiState.value
        val remainingCount = (state.playbackQueue.size - state.playbackQueueIndex - 1).coerceAtLeast(0)
        if (remainingCount < 2) {
            showQuickFeedback("后续队列不足 2 项", 1_400L)
            keepPlayerHudAlive()
            return
        }
        val shuffled = PlaybackQueuePolicy.shuffleRemaining(
            queue = state.playbackQueue,
            currentIndex = state.playbackQueueIndex
        )
        _uiState.update { it.copy(playbackQueue = shuffled) }
        showQuickFeedback("已随机打乱后续 $remainingCount 项", 1_500L)
        keepPlayerHudAlive()
    }

    fun hasPreviousInQueue(): Boolean =
        PlaybackQueuePolicy.hasPrevious(_uiState.value.playbackQueue, _uiState.value.playbackQueueIndex)

    fun hasNextInQueue(): Boolean =
        PlaybackQueuePolicy.hasNext(_uiState.value.playbackQueue, _uiState.value.playbackQueueIndex)

    fun playPreviousInQueue() {
        val prevIdx = PlaybackQueuePolicy.previousIndex(
            _uiState.value.playbackQueue,
            _uiState.value.playbackQueueIndex
        ) ?: return
        playQueueIndex(prevIdx)
    }

    fun playNextInQueue() {
        val nextIdx = PlaybackQueuePolicy.nextIndex(
            _uiState.value.playbackQueue,
            _uiState.value.playbackQueueIndex
        ) ?: return
        playQueueIndex(nextIdx)
    }

    private fun startPlaybackForItem(
        item: MediaItem,
        queueOverride: List<PlaybackQueueEntry>? = null,
        queueIndexOverride: Int = -1,
        quickFeedback: String? = null
    ) {
        cancelNextEpisodeCountdownInternal()
        playbackStartJob?.cancel()
        playbackCompletedJob?.cancel()
        playbackCompletedJob = null
        val launchToken = playbackLaunchToken.incrementAndGet()
        playbackStartJob = viewModelScope.launch {
            val repo = activeRepository ?: return@launch
            val serverId = _uiState.value.activeServer?.id
            val expectedGen = sessionGeneration
            val hasDetailOpen = _uiState.value.selectedItem != null

            // 不触发全局 isLoading 避免底层海报墙闪动
            _uiState.update {
                it.copy(
                    isDetailLoading = hasDetailOpen,
                    statusMessage = "正在准备播放 ${item.title}..."
                )
            }

            val specResult = withContext(Dispatchers.IO) {
                repo.resolvePlayback(item)
            }
            if (sessionGeneration != expectedGen || playbackLaunchToken.get() != launchToken) return@launch

            val rawSpec = specResult.getOrElse { error ->
                logger.log(TAG, "Failed to resolve playback for item=${RedactingDiagnosticLogger.hashItemToken(item.id)}", error)
                _uiState.update {
                    it.copy(
                        isDetailLoading = false,
                        statusMessage = "播放失败：${ServerAddressHelper.describeConnectionError(error)}"
                    )
                }
                return@launch
            }

            val currentState = _uiState.value
            val fallbackDirForFormat = when (currentState.activeServer?.type) {
                SourceType.WEBDAV -> currentState.webDavCurrentDir
                SourceType.EMBY -> currentState.embyFolderStack.lastOrNull()?.id?.let { "emby_folder:$it" }
                null -> null
            }
            val seriesIdForFormat = item.seriesId ?: item.id.takeIf { item.type == MediaType.SERIES }
            val (spec, savedFolderFormat) = resolveAndApplySavedFolderFormat(
                serverId = serverId,
                spec = rawSpec,
                filePathHint = item.filePath,
                fallbackDir = fallbackDirForFormat,
                seriesId = seriesIdForFormat
            )
            if (sessionGeneration != expectedGen || playbackLaunchToken.get() != launchToken) return@launch

            val resolvedEpisodeId = when (item.type) {
                MediaType.EPISODE -> item.id
                MediaType.SERIES -> spec.itemId
                else -> null
            }

            // 解析统一播放队列（Series 详情点击播放时，若当前已加载对应季分集则立即建立完整分集队列）
            val (resolvedQueue, resolvedQueueIdx) = when {
                queueOverride != null && queueOverride.isNotEmpty() -> {
                    queueOverride to queueIndexOverride.coerceIn(0, queueOverride.lastIndex)
                }
                resolvedEpisodeId != null && currentState.episodes.any { it.id == resolvedEpisodeId } -> {
                    val series = currentState.selectedItem
                    PlaybackQueuePolicy.buildFromEpisodes(
                        episodes = currentState.episodes,
                        seriesName = series?.title ?: item.seriesName ?: item.title,
                        backdropUrl = series?.backdropImageUrl ?: item.backdropImageUrl,
                        startEpisodeId = resolvedEpisodeId
                    )
                }
                else -> {
                    val singleItem = if (item.type == MediaType.SERIES) {
                        item.copy(id = spec.itemId, title = spec.title.ifBlank { item.title }, type = MediaType.EPISODE)
                    } else {
                        item
                    }
                    listOf(
                        PlaybackQueueEntry(
                            item = singleItem,
                            subtitleLabel = PlaybackQueuePolicy.formatEntrySubtitle(singleItem)
                        )
                    ) to 0
                }
            }

            activePlaybackSpec = spec
            latestVrStereoRuntimeSnapshot = VrStereoRuntimeSnapshot()
            lastVrStereoSnapshotEmitMs = 0L
            _uiState.update {
                it.copy(
                    isDetailLoading = false,
                    statusMessage = null,
                    showSettings = false,
                    activeEpisodeId = resolvedEpisodeId,
                    playbackQueue = resolvedQueue,
                    playbackQueueIndex = resolvedQueueIdx,
                    playerHudVisible = true,
                    playerHudDrawer = PlayerHudDrawer.NONE,
                    playerHudLocked = false,
                    playerQuickFeedback = null,
                    microScrubState = MicroScrubState(),
                    nextEpisodeCountdownSec = null,
                    nextEpisodeCandidate = null,
                    nextQueueCandidate = null,
                    vrStereoCompareOriginal = false,
                    vrStereoRuntimeSnapshot = VrStereoRuntimeSnapshot()
                )
            }
            if (!quickFeedback.isNullOrBlank()) {
                showQuickFeedback(quickFeedback, 1_800L)
            }
            scheduleHudAutoHide()

            playbackEngine.play(
                spec = spec,
                onRefreshExpiredSpec = {
                    logger.log(TAG, "Refreshing expired stream URL for item=${RedactingDiagnosticLogger.hashItemToken(item.id)}")
                    withContext(Dispatchers.IO) {
                        repo.resolvePlayback(item, spec.mediaSourceId)
                    }.onSuccess { refreshed ->
                        if (playbackLaunchToken.get() == launchToken) {
                            activePlaybackSpec = refreshed
                        }
                    }
                },
                onPlaybackEnded = { onPlaybackCompleted(launchToken) },
                formatOverride = savedFolderFormat,
                onAutoDetectedFormat = { detectedFormat, reason ->
                    val label = formatVideoFormatLabel(detectedFormat)
                    showQuickFeedback("自动识别：$label（$reason）", 2_200L)
                }
            )
            if (sessionGeneration != expectedGen || playbackLaunchToken.get() != launchToken) return@launch

            // 若从首页/继续观看直接起播单集或剧集，后台静默补齐同季分集列表以支持选集队列与播完自动连播
            if (serverId != null && resolvedEpisodeId != null) {
                val seriesIdForEpisodes = when (item.type) {
                    MediaType.SERIES -> item.id
                    MediaType.EPISODE -> item.seriesId
                    else -> null
                }
                if (seriesIdForEpisodes != null &&
                    _uiState.value.episodes.none { it.id == resolvedEpisodeId }
                ) {
                    launchSilentEpisodesPreloadForPlayback(
                        serverId = serverId,
                        repo = repo,
                        seriesId = seriesIdForEpisodes,
                        seriesNameHint = item.seriesName ?: item.title.takeIf { item.type == MediaType.SERIES },
                        backdropUrlHint = item.backdropImageUrl,
                        targetEpisodeId = resolvedEpisodeId,
                        expectedGen = expectedGen
                    )
                }
            }

            withContext(Dispatchers.IO) {
                repo.reportPlaybackStart(spec, spec.startPositionMs)
            }
            if (sessionGeneration != expectedGen || playbackLaunchToken.get() != launchToken) return@launch
            startProgressHeartbeat()
        }
    }

    private fun launchSilentEpisodesPreloadForPlayback(
        serverId: String,
        repo: MediaRepository,
        seriesId: String,
        seriesNameHint: String?,
        backdropUrlHint: String?,
        targetEpisodeId: String,
        expectedGen: Long
    ) {
        viewModelScope.launch {
            val cache = sessionCacheManager.forServer(serverId)
            val seasons = cache.getSeasons(seriesId)
                ?: withContext(Dispatchers.IO) { repo.getSeasons(seriesId).getOrNull() }
                ?: return@launch
            if (sessionGeneration != expectedGen) return@launch
            cache.putSeasons(seriesId, seasons)

            for (season in seasons) {
                val cachedEps = cache.getEpisodes(seriesId, season.id)
                val eps = if (cachedEps != null &&
                    (repo is WebDavRepository || cache.isEpisodesFresh(seriesId, season.id, ServerSessionCache.EMBY_EPISODE_CACHE_TTL_MS))
                ) {
                    cachedEps
                } else {
                    val fetched = withContext(Dispatchers.IO) { repo.getEpisodes(seriesId, season.id).getOrNull() }
                    if (sessionGeneration != expectedGen) return@launch
                    if (fetched != null) {
                        cache.putEpisodes(seriesId, season.id, fetched)
                        fetched
                    } else {
                        cachedEps ?: continue
                    }
                }
                if (sessionGeneration != expectedGen) return@launch
                if (eps.any { it.id == targetEpisodeId }) {
                    _uiState.update { state ->
                        if (state.activeEpisodeId != targetEpisodeId) {
                            state
                        } else {
                            // 若当前仅单条占位队列（非随机/多集队列），自动升级为完整同季分集队列
                            val shouldUpgradeQueue = state.playbackQueue.size <= 1
                            val (upgradedQueue, upgradedIdx) = if (shouldUpgradeQueue) {
                                PlaybackQueuePolicy.buildFromEpisodes(
                                    episodes = eps,
                                    seriesName = seriesNameHint ?: state.selectedItem?.title,
                                    backdropUrl = backdropUrlHint ?: state.selectedItem?.backdropImageUrl,
                                    startEpisodeId = targetEpisodeId
                                )
                            } else {
                                state.playbackQueue to state.playbackQueueIndex
                            }
                            state.copy(
                                seasons = if (state.seasons.isEmpty()) seasons else state.seasons,
                                selectedSeasonId = state.selectedSeasonId ?: season.id,
                                episodes = eps,
                                playbackQueue = upgradedQueue,
                                playbackQueueIndex = upgradedIdx
                            )
                        }
                    }
                    break
                }
            }
        }
    }

    private fun onPlaybackCompleted(expectedLaunchToken: Long = playbackLaunchToken.get()) {
        if (playbackLaunchToken.get() != expectedLaunchToken) return
        playbackCompletedJob?.cancel()
        playbackCompletedJob = viewModelScope.launch {
            if (playbackLaunchToken.get() != expectedLaunchToken) return@launch
            progressHeartbeatJob?.cancel()
            progressHeartbeatJob = null

            val pState = playbackEngine.state.value
            val spec = pState.activeSpec ?: activePlaybackSpec
            val serverId = _uiState.value.activeServer?.id
            val repo = activeRepository

            if (spec != null) {
                val finalDuration = pState.durationMs.coerceAtLeast(pState.positionMs)
                if (serverId != null) {
                    sessionCacheManager.getIfPresent(serverId)?.updatePlaybackProgressLocally(
                        itemId = spec.itemId,
                        positionMs = finalDuration,
                        durationMs = finalDuration,
                        played = true
                    )
                }
                applyLocalPlaybackProgressToUiState(
                    itemId = spec.itemId,
                    positionMs = finalDuration,
                    durationMs = finalDuration,
                    played = true
                )
                if (repo != null) {
                    withContext(Dispatchers.IO) {
                        repo.reportPlaybackStopped(spec, finalDuration)
                    }
                }
            }
            if (playbackLaunchToken.get() != expectedLaunchToken) return@launch

            val state = _uiState.value
            val nextQueueIdx = if (state.autoPlayNextEnabled) {
                PlaybackQueuePolicy.nextIndex(state.playbackQueue, state.playbackQueueIndex)
            } else {
                null
            }

            if (nextQueueIdx != null) {
                val nextEntry = state.playbackQueue[nextQueueIdx]
                val matchingEp = state.episodes.firstOrNull { it.id == nextEntry.item.id }
                startNextQueueCountdown(
                    nextIndex = nextQueueIdx,
                    nextEntry = nextEntry,
                    matchingEpisode = matchingEp
                )
            } else if (state.autoPlayNextEnabled) {
                val legacyNextEp = findNextEpisodeCandidate()
                if (legacyNextEp != null) {
                    val series = state.selectedItem
                    val epMedia = legacyNextEp.toMediaItem(
                        backdropUrl = series?.backdropImageUrl,
                        seriesName = series?.title
                    )
                    val fallbackEntry = PlaybackQueueEntry(
                        item = epMedia,
                        subtitleLabel = PlaybackQueuePolicy.formatEntrySubtitle(epMedia)
                    )
                    startNextQueueCountdown(
                        nextIndex = -1,
                        nextEntry = fallbackEntry,
                        matchingEpisode = legacyNextEp
                    )
                } else {
                    hudAutoHideJob?.cancel()
                    _uiState.update {
                        it.copy(
                            playerHudVisible = true,
                            nextEpisodeCountdownSec = null,
                            nextEpisodeCandidate = null,
                            nextQueueCandidate = null
                        )
                    }
                }
            } else {
                // 未开启自动连播或已是最后一项：主动展开播控栏，方便重播或退出
                hudAutoHideJob?.cancel()
                _uiState.update {
                    it.copy(
                        playerHudVisible = true,
                        nextEpisodeCountdownSec = null,
                        nextEpisodeCandidate = null,
                        nextQueueCandidate = null
                    )
                }
            }
        }
    }

    private fun findNextEpisodeCandidate(): Episode? {
        val state = _uiState.value
        val currentId = state.activeEpisodeId ?: activePlaybackSpec?.itemId ?: return null
        val eps = state.episodes
        val idx = eps.indexOfFirst { it.id == currentId }
        return if (idx in 0 until (eps.size - 1)) eps[idx + 1] else null
    }

    private fun startNextQueueCountdown(
        nextIndex: Int,
        nextEntry: PlaybackQueueEntry,
        matchingEpisode: Episode?
    ) {
        cancelNextEpisodeCountdownInternal()
        hudAutoHideJob?.cancel()
        hudAutoHideJob = null

        _uiState.update {
            it.copy(
                playerHudVisible = true,
                playerHudDrawer = PlayerHudDrawer.NONE,
                nextQueueCandidate = nextEntry,
                nextEpisodeCandidate = matchingEpisode,
                nextEpisodeCountdownSec = NEXT_EPISODE_COUNTDOWN_SECONDS
            )
        }

        nextEpisodeCountdownJob = viewModelScope.launch {
            for (remaining in NEXT_EPISODE_COUNTDOWN_SECONDS downTo 1) {
                _uiState.update {
                    it.copy(
                        nextQueueCandidate = nextEntry,
                        nextEpisodeCandidate = matchingEpisode,
                        nextEpisodeCountdownSec = remaining,
                        playerHudVisible = true,
                        playerHudDrawer = PlayerHudDrawer.NONE
                    )
                }
                delay(1_000L)
            }
            _uiState.update {
                it.copy(
                    nextEpisodeCountdownSec = null,
                    nextQueueCandidate = null,
                    nextEpisodeCandidate = null
                )
            }
            if (nextIndex >= 0 && nextIndex < _uiState.value.playbackQueue.size) {
                playQueueIndex(nextIndex)
            } else if (matchingEpisode != null) {
                playEpisode(matchingEpisode)
            }
        }
    }

    fun cancelNextEpisodeAutoPlay() {
        cancelNextEpisodeCountdownInternal()
        _uiState.update {
            it.copy(
                nextEpisodeCountdownSec = null,
                nextQueueCandidate = null,
                nextEpisodeCandidate = null
            )
        }
        keepPlayerHudAlive()
    }

    fun playNextEpisodeNow() {
        val state = _uiState.value
        val nextQueueIdx = PlaybackQueuePolicy.nextIndex(state.playbackQueue, state.playbackQueueIndex)
        val candidateEpisode = state.nextEpisodeCandidate ?: findNextEpisodeCandidate()
        cancelNextEpisodeCountdownInternal()
        _uiState.update {
            it.copy(
                nextEpisodeCountdownSec = null,
                nextQueueCandidate = null,
                nextEpisodeCandidate = null
            )
        }
        when {
            nextQueueIdx != null -> playQueueIndex(nextQueueIdx)
            candidateEpisode != null -> playEpisode(candidateEpisode)
            else -> playNextEpisode()
        }
    }

    private fun cancelNextEpisodeCountdownInternal() {
        nextEpisodeCountdownJob?.cancel()
        nextEpisodeCountdownJob = null
    }

    private fun startProgressHeartbeat() {
        progressHeartbeatJob?.cancel()
        progressHeartbeatJob = viewModelScope.launch {
            while (isActive) {
                delay(PROGRESS_HEARTBEAT_INTERVAL_MS)
                val repo = activeRepository ?: continue
                val pState = playbackEngine.state.value
                val spec = pState.activeSpec ?: activePlaybackSpec
                if (!pState.isActive || spec == null) continue

                withContext(Dispatchers.IO) {
                    repo.reportPlaybackProgress(
                        spec = spec,
                        positionMs = pState.positionMs,
                        isPaused = !pState.isPlaying
                    )
                }
            }
        }
    }

    private fun applyLocalPlaybackProgressToUiState(
        itemId: String,
        positionMs: Long,
        durationMs: Long,
        played: Boolean
    ) {
        _uiState.update { state ->
            applyLocalPlaybackProgress(
                state = state,
                itemId = itemId,
                positionMs = positionMs,
                durationMs = durationMs,
                played = played
            )
        }
    }

    fun closePlayer() {
        playbackLaunchToken.incrementAndGet()
        playbackStartJob?.cancel()
        playbackStartJob = null
        playbackCompletedJob?.cancel()
        playbackCompletedJob = null
        progressHeartbeatJob?.cancel()
        progressHeartbeatJob = null
        hudAutoHideJob?.cancel()
        hudAutoHideJob = null
        quickFeedbackJob?.cancel()
        quickFeedbackJob = null
        cancelNextEpisodeCountdownInternal()
        latestVrStereoRuntimeSnapshot = VrStereoRuntimeSnapshot()
        lastVrStereoSnapshotEmitMs = 0L

        val snapshot = playbackEngine.state.value
        val spec = snapshot.activeSpec ?: activePlaybackSpec
        val finalPosMs = snapshot.positionMs
        val finalDurationMs = snapshot.durationMs
        val serverId = _uiState.value.activeServer?.id
        val expectedGen = sessionGeneration
        activePlaybackSpec = null
        activePlaybackFolderKey = null

        playbackEngine.stop()

        // 绝不重新拉全库！就地更新已播影片的本地进度并保持所有列表与滚动锚点不动
        if (spec != null) {
            val isCompleted = finalDurationMs > 0L &&
                finalPosMs >= (finalDurationMs * PLAYED_COMPLETION_RATIO).toLong()
            if (serverId != null) {
                sessionCacheManager.getIfPresent(serverId)?.updatePlaybackProgressLocally(
                    itemId = spec.itemId,
                    positionMs = finalPosMs,
                    durationMs = finalDurationMs,
                    played = isCompleted
                )
            }
            applyLocalPlaybackProgressToUiState(
                itemId = spec.itemId,
                positionMs = finalPosMs,
                durationMs = finalDurationMs,
                played = isCompleted
            )
        }

        _uiState.update {
            it.copy(
                playerHudVisible = true,
                playerHudDrawer = PlayerHudDrawer.NONE,
                playerHudLocked = false,
                playerQuickFeedback = null,
                microScrubState = MicroScrubState(),
                activeEpisodeId = null,
                playbackQueue = emptyList(),
                playbackQueueIndex = -1,
                nextEpisodeCountdownSec = null,
                nextEpisodeCandidate = null,
                nextQueueCandidate = null,
                // 退出当前视频后重置 HDR/色彩临时调校参数（不记忆 HDR 亮度映射）
                videoColorConfig = VideoColorConfig(),
                vrStereoCompareOriginal = false,
                vrStereoRuntimeSnapshot = VrStereoRuntimeSnapshot()
            )
        }

        // 仅在后台静默上报停止并刷新「继续观看」
        viewModelScope.launch {
            val repo = activeRepository ?: return@launch
            if (spec != null) {
                withContext(Dispatchers.IO) {
                    repo.reportPlaybackStopped(spec, finalPosMs)
                }
            }
            val continueResult = withContext(Dispatchers.IO) {
                repo.getContinueWatching(limit = 16)
            }
            if (sessionGeneration != expectedGen) return@launch
            continueResult.onSuccess { updated ->
                if (serverId != null) {
                    sessionCacheManager.forServer(serverId).continueWatching = updated
                }
                _uiState.update { state ->
                    if (state.activeServer?.id != serverId) state
                    else state.copy(continueWatching = updated)
                }
                if (serverId != null) {
                    schedulePersistHomeSnapshot(serverId)
                }
            }
        }
    }

    // --- Playback engine controls ---

    fun attachVideoSurface(surface: Surface?) {
        playbackEngine.attachSurface(surface)
    }

    fun clearVideoSurface(surface: Surface?) {
        playbackEngine.clearSurface(surface)
    }

    fun reportHardwareVideoColorInfo(detected: DetectedVideoColorInfo, source: String = "surfaceDataSpace") {
        playbackEngine.reportHardwareVideoColorInfo(detected, source)
    }

    fun setOnPostSeekVideoFrameListener(listener: (() -> Unit)?) {
        playbackEngine.setOnPostSeekVideoFrameListener(listener)
    }

    fun togglePlayPause() {
        if (_uiState.value.nextEpisodeCountdownSec != null) {
            cancelNextEpisodeAutoPlay()
        }
        playbackEngine.togglePlayPause()
        keepPlayerHudAlive()
    }

    fun seekTo(positionMs: Long) {
        if (_uiState.value.nextEpisodeCountdownSec != null) {
            cancelNextEpisodeAutoPlay()
        }
        playbackEngine.seekTo(positionMs)
        keepPlayerHudAlive()
    }

    fun seekBy(deltaMs: Long) {
        if (_uiState.value.nextEpisodeCountdownSec != null) {
            cancelNextEpisodeAutoPlay()
        }
        playbackEngine.seekBy(deltaMs)
        keepPlayerHudAlive()
    }

    fun selectAudioTrack(trackId: String) {
        playbackEngine.selectAudioTrack(trackId)
        keepPlayerHudAlive()
    }

    fun selectSubtitleTrack(trackId: String?) {
        playbackEngine.selectSubtitleTrack(trackId)
        keepPlayerHudAlive()
    }

    fun setVideoFormat(format: VideoFormatSpec) {
        playbackEngine.setVideoFormat(format)
        if (format.stereoLayout == StereoLayout.MONO) {
            _uiState.update {
                it.copy(
                    vrStereoCompareOriginal = false,
                    vrStereoRuntimeSnapshot = VrStereoRuntimeSnapshot()
                )
            }
        }
        val label = formatVideoFormatLabel(format)
        val folderKey = activePlaybackFolderKey
        if (folderKey != null) {
            viewModelScope.launch(Dispatchers.IO) {
                folderFormatPreferenceStore.put(folderKey.first, folderKey.second, format)
            }
            showQuickFeedback("已切换并记住同目录模式：$label", 1_800L)
        } else {
            showQuickFeedback("已切换模式：$label", 1_500L)
        }
        keepPlayerHudAlive()
    }

    private suspend fun resolveAndApplySavedFolderFormat(
        serverId: String?,
        spec: PlaybackSpec,
        filePathHint: String?,
        fallbackDir: String?,
        seriesId: String?
    ): Pair<PlaybackSpec, VideoFormatSpec?> {
        val parentFolder = FolderFormatPreferenceStore.extractParentFolderPath(
            filePath = spec.filePathHint ?: filePathHint,
            fallbackDir = fallbackDir,
            seriesId = seriesId
        )
        activePlaybackFolderKey = if (!serverId.isNullOrBlank() && !parentFolder.isNullOrBlank()) {
            serverId to parentFolder
        } else {
            null
        }
        if (serverId.isNullOrBlank() || parentFolder.isNullOrBlank()) {
            return spec to null
        }
        val saved = withContext(Dispatchers.IO) {
            folderFormatPreferenceStore.get(serverId, parentFolder)
        } ?: return spec to null
        return spec.copy(detectedFormat = saved) to saved
    }

    private fun formatVideoFormatLabel(format: VideoFormatSpec): String {
        val projLabel = when (format.projection) {
            VideoProjection.FLAT_2D -> "2D 平面"
            VideoProjection.CURVED_2D -> "2D 曲面"
            VideoProjection.VR180 -> "VR180"
            VideoProjection.VR360 -> "VR360"
        }
        val stereoLabel = when (format.stereoLayout) {
            StereoLayout.MONO -> ""
            StereoLayout.SIDE_BY_SIDE -> " · 左右 3D"
            StereoLayout.TOP_BOTTOM -> " · 上下 3D"
        }
        return "$projLabel$stereoLabel"
    }

    fun setVideoAspectOverride(override: VideoAspectOverride) {
        playbackEngine.setAspectOverride(override)
        val label = when (override) {
            VideoAspectOverride.AUTO -> "自动比例"
            VideoAspectOverride.RATIO_16_9 -> "16:9"
            VideoAspectOverride.RATIO_21_9 -> "21:9 超宽"
            VideoAspectOverride.RATIO_4_3 -> "4:3"
            VideoAspectOverride.RATIO_9_16 -> "9:16 竖屏"
        }
        showQuickFeedback("画面比例：$label", 1_400L)
        keepPlayerHudAlive()
    }

    // --- 空间播控 HUD 自动隐藏状态机、手柄 B 返回 / A 确认与选集切换 ---

    fun showPlayerHud() {
        _uiState.update { it.copy(playerHudVisible = true) }
        scheduleHudAutoHide()
    }

    fun hidePlayerHud() {
        hudAutoHideJob?.cancel()
        _uiState.update {
            it.copy(
                playerHudVisible = false,
                playerHudDrawer = PlayerHudDrawer.NONE,
                vrStereoCompareOriginal = false
            )
        }
    }

    fun togglePlayerHud() {
        val current = _uiState.value
        if (current.playerHudLocked) {
            _uiState.update { it.copy(playerHudVisible = true) }
            scheduleHudAutoHide(LOCKED_HINT_DURATION_MS)
            return
        }
        if (current.playerHudVisible) {
            hidePlayerHud()
        } else {
            showPlayerHud()
        }
    }

    fun keepPlayerHudAlive() {
        if (!playbackEngine.state.value.isActive) return
        if (_uiState.value.playerHudVisible) {
            scheduleHudAutoHide()
        }
    }

    fun setPlayerHudDrawer(drawer: PlayerHudDrawer) {
        val willOpenDrawer = _uiState.value.playerHudDrawer != drawer && drawer != PlayerHudDrawer.NONE
        if (willOpenDrawer && _uiState.value.nextEpisodeCountdownSec != null) {
            cancelNextEpisodeCountdownInternal()
        }
        _uiState.update { current ->
            val next = if (current.playerHudDrawer == drawer) PlayerHudDrawer.NONE else drawer
            val cancelCountdown = next != PlayerHudDrawer.NONE && current.nextEpisodeCountdownSec != null
            val leavingDisplay = next != PlayerHudDrawer.DISPLAY
            val enteringDisplay = next == PlayerHudDrawer.DISPLAY
            current.copy(
                playerHudVisible = true,
                playerHudDrawer = next,
                vrStereoCompareOriginal = if (leavingDisplay) false else current.vrStereoCompareOriginal,
                vrStereoRuntimeSnapshot = if (enteringDisplay) latestVrStereoRuntimeSnapshot else current.vrStereoRuntimeSnapshot,
                nextEpisodeCountdownSec = if (cancelCountdown) null else current.nextEpisodeCountdownSec,
                nextQueueCandidate = if (cancelCountdown) null else current.nextQueueCandidate,
                nextEpisodeCandidate = if (cancelCountdown) null else current.nextEpisodeCandidate
            )
        }
        scheduleHudAutoHide()
    }

    fun togglePlayerHudLock() {
        val nextLocked = !_uiState.value.playerHudLocked
        _uiState.update {
            it.copy(
                playerHudLocked = nextLocked,
                playerHudDrawer = PlayerHudDrawer.NONE,
                playerHudVisible = true
            )
        }
        if (nextLocked) {
            showQuickFeedback("已锁定播控 · 防止误触", 2_000L)
            scheduleHudAutoHide(LOCKED_HINT_DURATION_MS)
        } else {
            showQuickFeedback("已解锁播控", 1_500L)
            scheduleHudAutoHide()
        }
    }

    fun handleControllerPlayPause() {
        if (!playbackEngine.state.value.isActive) return
        if (_uiState.value.nextEpisodeCountdownSec != null) {
            cancelNextEpisodeAutoPlay()
        }
        val wasPlaying = playbackEngine.state.value.isPlaying
        playbackEngine.togglePlayPause()
        if (wasPlaying) {
            // 暂停时自动展开播控栏，对标 Apple TV / Skybox VR
            _uiState.update { it.copy(playerHudVisible = true) }
            hudAutoHideJob?.cancel()
            showQuickFeedback("已暂停", 1_400L)
        } else {
            showQuickFeedback("继续播放", 1_400L)
            if (_uiState.value.playerHudVisible) {
                scheduleHudAutoHide()
            }
        }
    }

    fun handleControllerSeekBy(deltaMs: Long) {
        if (!playbackEngine.state.value.isActive) return
        if (_uiState.value.nextEpisodeCountdownSec != null) {
            cancelNextEpisodeAutoPlay()
        }
        playbackEngine.seekBy(deltaMs)
        val sec = kotlin.math.abs(deltaMs / 1000L)
        val label = if (deltaMs >= 0L) "快进 $sec 秒" else "快退 $sec 秒"
        showQuickFeedback(label, 1_600L)
        if (_uiState.value.playerHudVisible) {
            scheduleHudAutoHide()
        }
    }

    // --- 4XVR 风格摇杆长按微进度预览与松手精准跳转 ---

    fun updateMicroScrubPreview(state: MicroScrubState) {
        if (!playbackEngine.state.value.isActive) return
        _uiState.update { it.copy(microScrubState = state) }
    }

    fun commitMicroScrub(targetPositionMs: Long) {
        _uiState.update { it.copy(microScrubState = MicroScrubState()) }
        if (!playbackEngine.state.value.isActive) return
        if (_uiState.value.nextEpisodeCountdownSec != null) {
            cancelNextEpisodeAutoPlay()
        }
        playbackEngine.seekTo(targetPositionMs)
        showQuickFeedback("跳转至 ${formatSimpleTime(targetPositionMs)}", 1_600L)
        if (_uiState.value.playerHudVisible) {
            scheduleHudAutoHide()
        }
    }

    fun cancelMicroScrub() {
        if (_uiState.value.microScrubState.isActive) {
            _uiState.update { it.copy(microScrubState = MicroScrubState()) }
        }
    }

    private fun formatSimpleTime(positionMs: Long): String {
        val totalSeconds = (positionMs / 1000L).coerceAtLeast(0L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    /**
     * 播放中未按住侧键时，上下推摇杆逐 1% 精细调节音量并展示极简百分比反馈（不强制撑开播控栏、不遮挡画面）。
     */
    fun handleControllerVolumeStep(deltaPercent: Int) {
        if (!playbackEngine.state.value.isActive || deltaPercent == 0) return
        val updatedPercent = playbackEngine.adjustVolumePercent(deltaPercent)
        val label = if (updatedPercent == 0) "音量 0%（静音）" else "音量 $updatedPercent%"
        showQuickFeedback(label, 1_400L)
        if (_uiState.value.playerHudVisible) {
            scheduleHudAutoHide()
        }
    }

    // --- Quest 3 手势追踪微手势（搓手指）快捷播控 ---

    fun handleHandMicrogestureSeek(deltaMs: Long, feedbackText: String) {
        if (!playbackEngine.state.value.isActive) return
        if (_uiState.value.nextEpisodeCountdownSec != null) {
            cancelNextEpisodeAutoPlay()
        }
        playbackEngine.seekBy(deltaMs)
        val label = feedbackText.ifBlank {
            val sec = kotlin.math.abs(deltaMs / 1000L)
            if (deltaMs >= 0L) "微手势 快进 $sec 秒" else "微手势 快退 $sec 秒"
        }
        showQuickFeedback(label, 1_600L)
        if (_uiState.value.playerHudVisible) {
            scheduleHudAutoHide()
        }
    }

    fun handleHandMicrogestureVolumeStep(deltaPercent: Int) {
        if (!playbackEngine.state.value.isActive || deltaPercent == 0) return
        val updatedPercent = playbackEngine.adjustVolumePercent(deltaPercent)
        val label = if (updatedPercent == 0) "微手势 音量 0%（静音）" else "微手势 音量 $updatedPercent%"
        showQuickFeedback(label, 1_500L)
        if (_uiState.value.playerHudVisible) {
            scheduleHudAutoHide()
        }
    }

    fun handleHandMicrogesturePlayPause(feedbackText: String = "") {
        if (!playbackEngine.state.value.isActive) return
        if (_uiState.value.nextEpisodeCountdownSec != null) {
            cancelNextEpisodeAutoPlay()
        }
        val wasPlaying = playbackEngine.state.value.isPlaying
        playbackEngine.togglePlayPause()
        val statusText = if (wasPlaying) "已暂停" else "继续播放"
        val label = when {
            feedbackText.isBlank() -> statusText
            feedbackText.contains("播放") && feedbackText.contains("暂停") -> "微手势 · $statusText"
            else -> feedbackText
        }
        if (wasPlaying) {
            _uiState.update { it.copy(playerHudVisible = true) }
            hudAutoHideJob?.cancel()
            showQuickFeedback(label, 1_400L)
        } else {
            showQuickFeedback(label, 1_400L)
            if (_uiState.value.playerHudVisible) {
                scheduleHudAutoHide()
            }
        }
    }

    fun handleBackAction() {
        val now = System.currentTimeMillis()
        if (now - lastBackHandledMs < BACK_DEBOUNCE_MS) return
        lastBackHandledMs = now

        val pState = playbackEngine.state.value
        val state = _uiState.value
        if (pState.isActive) {
            when {
                state.nextEpisodeCountdownSec != null -> {
                    cancelNextEpisodeAutoPlay()
                    showQuickFeedback("已取消自动连播", 1_600L)
                }
                state.playerHudDrawer != PlayerHudDrawer.NONE -> {
                    _uiState.update { it.copy(playerHudDrawer = PlayerHudDrawer.NONE) }
                    scheduleHudAutoHide()
                }
                state.playerHudLocked -> {
                    _uiState.update { it.copy(playerHudVisible = true) }
                    showQuickFeedback("播控已锁定 · 请先点解锁", 2_000L)
                    scheduleHudAutoHide(LOCKED_HINT_DURATION_MS)
                }
                state.playerHudVisible -> {
                    hidePlayerHud()
                    showQuickFeedback("已隐藏播控 · 再按 B 退出播放", 1_800L)
                }
                else -> {
                    closePlayer()
                }
            }
            return
        }

        when {
            state.voiceSearch.isActive -> cancelVoiceSearch()
            state.showPinUnlockModal -> dismissPrivacyPinModal()
            state.showScrapeDetailSheet -> setShowScrapeDetailSheet(false)
            state.showSettings -> closeSettings()
            state.selectedItem != null || state.activeCollection != null -> closeItemDetail()
            state.activeServer?.type == SourceType.EMBY &&
                state.libraryViewMode == LibraryViewMode.FOLDERS &&
                state.embyFolderStack.isNotEmpty() -> navigateEmbyFolderUp()
            state.destination == AppDestination.WebDavFiles && state.webDavCurrentDir != "/" -> navigateWebDavUp()
            state.destination == AppDestination.WebDavFiles && state.libraries.isNotEmpty() -> closeWebDavDirectoryBrowser()
        }
    }

    fun hasPreviousEpisode(): Boolean {
        val state = _uiState.value
        if (state.playbackQueue.isNotEmpty() && state.playbackQueueIndex >= 0) {
            return hasPreviousInQueue()
        }
        val eps = state.episodes
        val currentId = state.activeEpisodeId ?: return false
        val idx = eps.indexOfFirst { it.id == currentId }
        return idx > 0
    }

    fun hasNextEpisode(): Boolean {
        val state = _uiState.value
        if (state.playbackQueue.isNotEmpty() && state.playbackQueueIndex >= 0) {
            return hasNextInQueue()
        }
        val eps = state.episodes
        val currentId = state.activeEpisodeId ?: return false
        val idx = eps.indexOfFirst { it.id == currentId }
        return idx in 0 until (eps.size - 1)
    }

    fun playPreviousEpisode() {
        val state = _uiState.value
        if (state.playbackQueue.isNotEmpty() && state.playbackQueueIndex >= 0) {
            playPreviousInQueue()
            return
        }
        val eps = state.episodes
        val currentId = state.activeEpisodeId ?: return
        val idx = eps.indexOfFirst { it.id == currentId }
        if (idx > 0) {
            cancelNextEpisodeCountdownInternal()
            playEpisode(eps[idx - 1])
        }
    }

    fun playNextEpisode() {
        val state = _uiState.value
        if (state.playbackQueue.isNotEmpty() && state.playbackQueueIndex >= 0) {
            playNextInQueue()
            return
        }
        val eps = state.episodes
        val currentId = state.activeEpisodeId ?: return
        val idx = eps.indexOfFirst { it.id == currentId }
        if (idx in 0 until (eps.size - 1)) {
            cancelNextEpisodeCountdownInternal()
            playEpisode(eps[idx + 1])
        }
    }

    fun syncScreenOrbit(yawDeg: Float, pitchDeg: Float, isDragging: Boolean) {
        val yawInt = kotlin.math.round(yawDeg).toInt()
        val pitchInt = kotlin.math.round(pitchDeg).toInt()
        val yawText = if (yawInt >= 0) "+${yawInt}°" else "${yawInt}°"
        val pitchText = if (pitchInt >= 0) "+${pitchInt}°" else "${pitchInt}°"
        _uiState.update {
            it.copy(
                screenYawDeg = yawDeg,
                screenPitchDeg = pitchDeg,
                isDraggingScreen = isDragging
            )
        }
        if (isDragging) {
            showQuickFeedback("移动银幕 · 水平 $yawText  仰角 $pitchText（摇杆上下调距离）", 1_500L)
        } else {
            showQuickFeedback("银幕位置已固定 · 水平 $yawText  仰角 $pitchText", 1_400L)
        }
    }

    fun resetCinemaDisplaySettings() {
        playbackEngine.setAspectOverride(VideoAspectOverride.AUTO)
        _uiState.update {
            it.copy(
                screenScale = CinemaUiState.DEFAULT_SCREEN_SCALE,
                screenDistanceMeters = CinemaUiState.DEFAULT_SCREEN_DISTANCE_METERS,
                screenYawDeg = 0f,
                screenPitchDeg = 0f,
                isDraggingScreen = false
            )
        }
        schedulePersistVisualPreferences()
        showQuickFeedback("银幕位置与尺寸已恢复默认", 1_400L)
        keepPlayerHudAlive()
    }

    private fun defaultHudAutoHideMs(): Long =
        if (_uiState.value.isHandTrackingActive) HUD_AUTO_HIDE_HAND_TRACKING_MS else HUD_AUTO_HIDE_MS

    private fun scheduleHudAutoHide(timeoutMs: Long = defaultHudAutoHideMs()) {
        hudAutoHideJob?.cancel()
        hudAutoHideJob = viewModelScope.launch {
            delay(timeoutMs)
            val pState = playbackEngine.state.value
            val ui = _uiState.value
            if (!pState.isActive) return@launch
            if (ui.nextEpisodeCountdownSec != null) return@launch
            if (ui.playerHudDrawer != PlayerHudDrawer.NONE) return@launch
            if (!pState.isPlaying && !ui.playerHudLocked) return@launch
            _uiState.update { it.copy(playerHudVisible = false) }
        }
    }

    private fun showQuickFeedback(message: String, durationMs: Long = 1_600L) {
        quickFeedbackJob?.cancel()
        _uiState.update { it.copy(playerQuickFeedback = message) }
        quickFeedbackJob = viewModelScope.launch {
            delay(durationMs)
            _uiState.update {
                if (it.playerQuickFeedback == message) it.copy(playerQuickFeedback = null) else it
            }
        }
    }

    // --- Server Management ---

    fun addOrUpdateServer(
        id: String? = null,
        name: String,
        baseUrl: String,
        username: String,
        password: String,
        accessToken: String = "",
        userId: String = "",
        customUserAgent: String = ServerConfig.DEFAULT_USER_AGENT,
        sourceType: SourceType = SourceType.EMBY
    ) {
        persistAndOptionallyConnect(
            id = id,
            name = name,
            baseUrl = baseUrl,
            username = username,
            password = password,
            accessToken = accessToken,
            userId = userId,
            customUserAgent = customUserAgent,
            sourceType = sourceType,
            connectNow = true
        )
    }

    fun saveServerOnly(
        id: String? = null,
        name: String,
        baseUrl: String,
        username: String,
        password: String,
        accessToken: String = "",
        userId: String = "",
        customUserAgent: String = ServerConfig.DEFAULT_USER_AGENT,
        sourceType: SourceType = SourceType.EMBY
    ) {
        persistAndOptionallyConnect(
            id = id,
            name = name,
            baseUrl = baseUrl,
            username = username,
            password = password,
            accessToken = accessToken,
            userId = userId,
            customUserAgent = customUserAgent,
            sourceType = sourceType,
            connectNow = false
        )
    }

    private fun persistAndOptionallyConnect(
        id: String?,
        name: String,
        baseUrl: String,
        username: String,
        password: String,
        accessToken: String,
        userId: String,
        customUserAgent: String,
        sourceType: SourceType,
        connectNow: Boolean
    ) {
        val cleanUrl = baseUrl.trim().trimEnd('/')
        if (cleanUrl.isBlank()) {
            _uiState.update {
                it.copy(
                    serverFormNotice = "服务器地址不能为空，请填写主机名或 IP",
                    serverFormIsError = true
                )
            }
            return
        }

        val serverName = name.trim().ifBlank { cleanUrl.removePrefix("https://").removePrefix("http://") }
        val existingServer = id?.let { targetId ->
            latestSecretsConfig.servers.firstOrNull { it.id == targetId }
        }
        val existingFavs = existingServer?.favoriteDirs.orEmpty()
        val existingPins = existingServer?.pinnedDirs.orEmpty()
        val existingScanPolicy = existingServer?.webDavScanPolicy ?: WebDavScanPolicy.SMART_INCREMENTAL
        val existingLocked = existingServer?.isLocked ?: false
        val connectionChanged = existingServer != null && (
            existingServer.baseUrl != cleanUrl ||
                existingServer.type != sourceType ||
                existingServer.username != username.trim()
            )
        // 若服务器地址、类型或用户名变更，立即清空旧令牌/userId，避免“仅保存配置”残留失效凭据引发 404/401
        val effectiveToken = if (sourceType == SourceType.EMBY && !connectionChanged) accessToken.trim() else ""
        val effectiveUserId = if (sourceType == SourceType.EMBY && !connectionChanged) userId.trim() else ""
        val candidate = ServerConfig(
            id = id?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString(),
            name = serverName,
            type = sourceType,
            baseUrl = cleanUrl,
            username = username.trim(),
            password = password,
            accessToken = effectiveToken,
            userId = effectiveUserId,
            customUserAgent = customUserAgent.trim().ifBlank { ServerConfig.DEFAULT_USER_AGENT },
            favoriteDirs = existingFavs,
            pinnedDirs = existingPins,
            webDavScanPolicy = existingScanPolicy,
            isLocked = existingLocked
        )

        val credentialsOrTargetChanged = existingServer != null && (
            connectionChanged ||
                existingServer.password != password ||
                existingServer.accessToken != effectiveToken ||
                existingServer.userId != effectiveUserId
            )

        if (connectionChanged) {
            sessionCacheManager.removeServer(candidate.id)
            removeCachedRepository(candidate.id)
        }

        viewModelScope.launch {
            // 无论后续连接是否成功，先立刻加密保存配置，确保用户不会白填且随时可修改
            val savedConfig = withContext(Dispatchers.IO) {
                if (credentialsOrTargetChanged || candidate.isLocked || candidate.type != SourceType.EMBY) {
                    deleteCachedEmbyLibraries(candidate.id)
                }
                configStore.upsertServer(candidate)
            }
            latestSecretsConfig = savedConfig
            _uiState.update {
                it.copy(
                    servers = savedConfig.servers,
                    isTestingServer = connectNow,
                    serverFormIsError = false,
                    serverFormNotice = if (connectNow) {
                        "已保存配置，正在连接 $cleanUrl..."
                    } else {
                        "已保存${if (sourceType == SourceType.WEBDAV) " WebDAV " else "服务器"}「$serverName」，随时可点击“连接”或“修改”。"
                    }
                )
            }

            if (!connectNow) return@launch

            val candidateBlocked = candidate.isLocked && PrivacyLockHelper.isServerAccessBlocked(
                server = candidate,
                hasPin = PrivacyLockHelper.hasConfiguredPin(savedConfig.privacyPinHash),
                isPrivacyUnlocked = _uiState.value.isPrivacyUnlocked
            )
            // 先取消旧服务器的后台扫库/刮削任务，防止其持续写盘或占满线程影响当前新连接探测（目标受隐私锁拦截时不打断当前已解锁源）
            if (!candidateBlocked) {
                cancelActiveCatalogTasks()
            }

            val repo = createRepository(candidate)
            val authResult = withContext(Dispatchers.IO) { repo.authenticate(candidate) }
            val authenticated = authResult.getOrElse { error ->
                val reason = ServerAddressHelper.describeConnectionError(error)
                logger.log(TAG, "$sourceType auth failed for server id=${candidate.id}", error)
                _uiState.update { state ->
                    state.copy(
                        isLoading = false,
                        isTestingServer = false,
                        serverConnectionStatus = if (state.activeServer?.id == candidate.id) {
                            ServerConnectionStatus.FAILED
                        } else {
                            state.serverConnectionStatus
                        },
                        serverConnectionError = if (state.activeServer?.id == candidate.id) {
                            reason
                        } else {
                            state.serverConnectionError
                        },
                        serverFormIsError = true,
                        serverFormNotice = "已保存配置，但连接失败：$reason",
                        statusMessage = "连接失败：$reason"
                    )
                }
                return@launch
            }

            val hasPinNow = PrivacyLockHelper.hasConfiguredPin(savedConfig.privacyPinHash)
            if (authenticated.isLocked && PrivacyLockHelper.isServerAccessBlocked(
                    server = authenticated,
                    hasPin = hasPinNow,
                    isPrivacyUnlocked = _uiState.value.isPrivacyUnlocked
                )
            ) {
                val lockedConfig = withContext(Dispatchers.IO) {
                    configStore.upsertServer(authenticated)
                }
                latestSecretsConfig = lockedConfig
                _uiState.update { state ->
                    state.copy(
                        servers = lockedConfig.servers,
                        isTestingServer = false,
                        serverFormIsError = false,
                        serverFormNotice = "已保存加密媒体源，请先解锁隐私锁后再访问",
                        statusMessage = "已保存加密媒体源，请先解锁隐私锁后再访问"
                    )
                }
                return@launch
            }

            snapshotCurrentServerIntoCache()
            serverSwitchJob?.cancel()
            serverSwitchJob = null
            sessionGeneration += 1L
            val expectedGen = sessionGeneration
            catalogReadyServerId = null
            cancelActiveCatalogTasks()

            val updatedConfig = withContext(Dispatchers.IO) {
                val upserted = configStore.upsertServer(authenticated)
                if (!authenticated.isLocked) {
                    configStore.setActiveServer(authenticated.id)
                } else {
                    upserted
                }
            }
            latestSecretsConfig = updatedConfig

            syncActiveSourceAuth(authenticated)
            val readyRepo = if (authenticated == candidate) repo else createRepository(authenticated)
            registerRepository(authenticated, readyRepo)
            activeRepository = readyRepo

            _uiState.update { state ->
                ServerSwitchStatePolicy.buildColdSwitchState(
                    current = state,
                    allServers = updatedConfig.servers,
                    targetServer = authenticated,
                    isTestingServer = false,
                    statusMessage = "已连接 ${authenticated.name}"
                ).copy(
                    serverFormNotice = "连接成功：${authenticated.name}"
                )
            }
            loadCatalog(
                server = authenticated,
                repo = readyRepo,
                expectedGen = expectedGen,
                notice = "已连接 ${authenticated.name}"
            )
        }
    }

    /**
     * 对当前活跃服务器发起一次全新的实时重连校验（绕过 `catalogReadyServerId == serverId` 短路）。
     */
    fun retryActiveServerConnection() {
        val active = _uiState.value.activeServer ?: return
        switchServerInternal(serverId = active.id, forceReconnect = true)
    }

    /**
     * 切换媒体源（原子防并发 + 显式连通状态 + 本地优先秒切，绝不静默失败）：
     * - 立刻取消上一次未完成的切服/目录加载协程并递增 `sessionGeneration`，根治 Emby ↔ WebDAV 竞态与状态串扰；
     * - 选中任何未锁定服务器时立即更新 `activeServer`、持久化 `activeServerId`、关闭设置/下拉并进入 `CONNECTING`；
     * - Emby 网络/超时/TLS 错误立即快速失败并展示明确失败原因与重试入口，仅 401/403 才尝试重新认证；
     * - WebDAV 秒显本地缓存并异步执行 `checkConnectivity()`，成功置 `CONNECTED`，失败显式置 `FAILED` 并保留重试。
     */
    fun switchServer(serverId: String) {
        val currentActive = _uiState.value.activeServer
        // 点击当前服务器一律触发显式重连，绝不静默吞掉点击让用户误以为“点了没反应”
        val isSameServer = currentActive?.id == serverId
        switchServerInternal(serverId = serverId, forceReconnect = isSameServer)
    }

    private fun switchServerInternal(serverId: String, forceReconnect: Boolean) {
        val currentState = _uiState.value
        val knownTarget = currentState.servers.firstOrNull { it.id == serverId }
            ?: latestSecretsConfig.servers.firstOrNull { it.id == serverId }
        if (PrivacyLockHelper.isServerAccessBlocked(
                server = knownTarget,
                hasPin = currentState.hasPrivacyPin,
                isPrivacyUnlocked = currentState.isPrivacyUnlocked
            )
        ) {
            requestUnlockForServer(serverId)
            return
        }

        val currentActive = currentState.activeServer
        val isSameActive = currentActive?.id == serverId

        // 保留当前已就绪服务器会话状态（切回时秒开）
        snapshotCurrentServerIntoCache()

        // 立刻抢占：取消任何在途切换/扫库/拉取任务并递增会话代际，确保旧响应 100% 丢弃
        serverSwitchJob?.cancel()
        cancelActiveCatalogTasks()
        sessionGeneration += 1L
        val expectedGen = sessionGeneration
        catalogReadyServerId = null

        // 0ms 主线程同步反馈：不等异步磁盘解密/快照读取，立刻切入目标来源 CONNECTING 状态并关闭设置遮罩，
        // 确保左上角切换器与设置“连接”按钮点击瞬间即有明确加载态与提示，彻底消灭“点了没反应”。
        if (knownTarget != null) {
            val switchingNotice = if (isSameActive || forceReconnect) {
                "正在重新连接「${knownTarget.name}」..."
            } else {
                "正在切换到「${knownTarget.name}」..."
            }
            _uiState.update { state ->
                state.copy(
                    activeServer = knownTarget,
                    serverConnectionStatus = ServerConnectionStatus.CONNECTING,
                    serverConnectionError = null,
                    isTestingServer = true,
                    showSettings = false,
                    selectedItem = null,
                    seasons = emptyList(),
                    selectedSeasonId = null,
                    episodes = emptyList(),
                    webDavDirError = null,
                    serverFormIsError = false,
                    serverFormNotice = switchingNotice,
                    statusMessage = switchingNotice
                )
            }
        }

        serverSwitchJob = viewModelScope.launch {
            try {
            val config = withContext(Dispatchers.IO) { configStore.loadConfig() }
            if (sessionGeneration != expectedGen) return@launch
            latestSecretsConfig = config
            val server = config.servers.firstOrNull { it.id == serverId }
            if (server == null) {
                _uiState.update {
                    it.copy(
                        isTestingServer = false,
                        serverFormIsError = true,
                        serverFormNotice = "所选媒体源不存在或已被删除",
                        statusMessage = "所选媒体源不存在或已被删除"
                    )
                }
                return@launch
            }
            val hasPinNow = PrivacyLockHelper.hasConfiguredPin(config.privacyPinHash)
            if (PrivacyLockHelper.isServerAccessBlocked(
                    server = server,
                    hasPin = hasPinNow,
                    isPrivacyUnlocked = _uiState.value.isPrivacyUnlocked
                )
            ) {
                requestUnlockForServer(serverId)
                return@launch
            }

            // 显式重连或先前连接失败时，先清理陈旧连接池，保证左上角切换器与设置页手动连接拥有同等干净的全新链路
            val existingRepoBeforeSwitch = getCachedRepository(server.id)
            resetRepositoryConnections(existingRepoBeforeSwitch)

            val cachedTarget = sessionCacheManager.getIfPresent(server.id)
            if (cachedTarget != null && cachedTarget.hasCatalogSnapshot) {
                // 快速路径：0ms 瞬时恢复目标服务器缓存上屏，保持显式 CONNECTING 并在后台执行真实连通校验
                val repo = getOrCreateRepository(server)
                if (repo is WebDavRepository) {
                    repo.updateServerConfig(server)
                }
                resetRepositoryConnections(repo)
                activeRepository = repo
                syncActiveSourceAuth(server)

                val cachedLibraries = cachedTarget.libraries
                val (restoredDest, restoredLibId) = resolveRestoredDestination(
                    serverType = server.type,
                    libraries = cachedLibraries,
                    cachedDestination = cachedTarget.lastDestination,
                    cachedSelectedLibraryId = cachedTarget.lastSelectedLibraryId
                )
                val restoredSort = cachedTarget.lastSortBy
                val restoredSortDir = cachedTarget.lastSortDirection
                val restoredQuery = cachedTarget.lastSearchQuery
                val restoredViewMode = if (server.type == SourceType.EMBY && restoredDest is AppDestination.Library) {
                    cachedTarget.lastLibraryViewMode
                } else {
                    LibraryViewMode.ALL
                }
                val restoredFolderStack = if (restoredViewMode == LibraryViewMode.FOLDERS) {
                    cachedTarget.embyFolderStack
                } else {
                    emptyList()
                }
                val restoredFolderId = restoredFolderStack.lastOrNull()?.id
                val restoredPage = restoredLibId?.let {
                    cachedTarget.getLibraryPage(
                        libraryId = it,
                        sortBy = restoredSort,
                        searchQuery = restoredQuery,
                        viewMode = restoredViewMode,
                        folderId = restoredFolderId,
                        sortDirection = restoredSortDir
                    )
                }
                val restoredDir = cachedTarget.webDavCurrentDir
                val restoredDirEntries = cachedTarget.getWebDavDirectory(restoredDir).orEmpty()
                val shouldLoadWebDavDir = server.type == SourceType.WEBDAV &&
                    restoredDest == AppDestination.WebDavFiles &&
                    (restoredDirEntries.isEmpty() || forceReconnect)

                catalogReadyServerId = server.id
                val connectingNotice = if (isSameActive || forceReconnect) {
                    "正在重新连接「${server.name}」..."
                } else {
                    "正在连接「${server.name}」..."
                }

                _uiState.update {
                    it.copy(
                        servers = config.servers,
                        activeServer = server,
                        serverConnectionStatus = ServerConnectionStatus.CONNECTING,
                        serverConnectionError = null,
                        libraries = cachedLibraries,
                        destination = restoredDest,
                        selectedLibraryId = restoredLibId,
                        libraryViewMode = restoredViewMode,
                        embyFolderStack = restoredFolderStack,
                        latestShelves = if (server.type == SourceType.EMBY) cachedTarget.latestShelves else emptyList(),
                        homeRandomPicks = cachedTarget.homeRandomPicks,
                        homeLatestMovies = if (server.type == SourceType.EMBY) emptyList() else cachedTarget.homeLatestMovies,
                        homeLatestShows = if (server.type == SourceType.EMBY) emptyList() else cachedTarget.homeLatestShows,
                        continueWatching = cachedTarget.continueWatching,
                        items = restoredPage?.items.orEmpty(),
                        totalItemsCount = restoredPage?.totalCount ?: 0,
                        hasMoreItems = restoredPage?.hasMore ?: false,
                        sortBy = restoredSort,
                        sortDirection = restoredSortDir,
                        searchQuery = restoredQuery,
                        showWebDavBrowser = restoredDest == AppDestination.WebDavFiles,
                        webDavCurrentDir = restoredDir,
                        webDavDirEntries = restoredDirEntries,
                        webDavDirLoading = shouldLoadWebDavDir,
                        webDavDirError = null,
                        webDavLastScanEpochMs = cachedTarget.webDavLastScanEpochMs,
                        selectedItem = null,
                        seasons = emptyList(),
                        selectedSeasonId = null,
                        episodes = emptyList(),
                        isLoading = false,
                        isHomeShelvesLoading = false,
                        isLoadingMore = false,
                        isDetailLoading = false,
                        isTestingServer = true,
                        serverFormIsError = false,
                        serverFormNotice = connectingNotice,
                        scrapeProgress = null,
                        scrapeActivityLog = emptyList(),
                        showScrapeDetailSheet = false,
                        activeTaskBanner = null,
                        showSettings = false,
                        statusMessage = connectingNotice
                    )
                }

                // 仅持久化未上锁的活跃服务器，确保下次启动永远默认进入未上锁媒体库
                if (!server.isLocked) {
                    withContext(Dispatchers.IO) {
                        configStore.setActiveServer(server.id)
                    }
                    if (sessionGeneration != expectedGen) return@launch
                }

                if (shouldLoadWebDavDir && repo is WebDavRepository) {
                    loadWebDavDirectoryInternal(
                        serverId = server.id,
                        repo = repo,
                        path = restoredDir,
                        forceRefresh = true,
                        expectedGen = expectedGen
                    )
                    // 目录刷新已独立验证了服务器连通性并置为 CONNECTED/FAILED，无需再叠一次并发 Depth:0 探活
                    return@launch
                }

                silentValidateAndRefreshSwitchedServer(
                    server = server,
                    repo = repo,
                    restoredDest = restoredDest,
                    restoredLibId = restoredLibId,
                    restoredViewMode = restoredViewMode,
                    restoredFolderId = restoredFolderId,
                    hasCachedPage = restoredPage != null,
                    expectedGen = expectedGen
                )
                return@launch
            }

            // WebDAV 冷路径：立即切换 activeServer 并展示本地缓存，异步后台探活并明确呈现 CONNECTED/FAILED
            if (server.type == SourceType.WEBDAV) {
                enterWebDavSessionLocalFirst(
                    server = server,
                    allServers = config.servers,
                    expectedGen = expectedGen,
                    persistActive = true,
                    notice = if (isSameActive || forceReconnect) "正在重新连接「${server.name}」..." else "正在连接「${server.name}」..."
                )
                return@launch
            }

            // Emby 冷路径：先尝试 <5ms 恢复本地上次退出首页快照（绝不黑屏或误显无内容），同时保持显式 CONNECTING 校验连通
            val persistedEmbyHome = if (server.accessToken.isNotBlank() && server.userId.isNotBlank()) {
                withContext(Dispatchers.IO) { homePageSnapshotStore.load(server) }
            } else {
                null
            }
            if (sessionGeneration != expectedGen) return@launch
            val preloadedLibs = persistedEmbyHome?.libraries.orEmpty()
            val hasPreloadedEmbyHome = persistedEmbyHome != null && persistedEmbyHome.hasHomeContent
            if (persistedEmbyHome != null && (hasPreloadedEmbyHome || preloadedLibs.isNotEmpty())) {
                val coldCache = sessionCacheManager.forServer(server.id)
                coldCache.libraries = preloadedLibs
                coldCache.continueWatching = persistedEmbyHome.continueWatching
                coldCache.homeRandomPicks = persistedEmbyHome.homeRandomPicks
                coldCache.latestShelves = persistedEmbyHome.latestShelves
                coldCache.homeLatestMovies = emptyList()
                coldCache.homeLatestShows = emptyList()
                coldCache.lastDestination = AppDestination.Home
                coldCache.lastSelectedLibraryId = preloadedLibs.firstOrNull()?.id
                catalogReadyServerId = server.id
            }

            _uiState.update { state ->
                ServerSwitchStatePolicy.buildColdSwitchState(
                    current = state,
                    allServers = config.servers,
                    targetServer = server,
                    preloadedLibraries = preloadedLibs,
                    preloadedContinueWatching = persistedEmbyHome?.continueWatching.orEmpty(),
                    preloadedLatestShelves = persistedEmbyHome?.latestShelves.orEmpty(),
                    preloadedHomeRandomPicks = persistedEmbyHome?.homeRandomPicks.orEmpty(),
                    isTestingServer = true,
                    statusMessage = "正在连接「${server.name}」...",
                    serverConnectionStatus = ServerConnectionStatus.CONNECTING,
                    serverConnectionError = null,
                    isHomeShelvesLoading = !hasPreloadedEmbyHome
                ).copy(
                    serverFormNotice = "正在连接「${server.name}」..."
                )
            }

            val repo = getOrCreateRepository(server)
            resetRepositoryConnections(repo)
            activeRepository = repo
            syncActiveSourceAuth(server)

            if (!server.isLocked) {
                withContext(Dispatchers.IO) {
                    configStore.setActiveServer(server.id)
                }
                if (sessionGeneration != expectedGen) return@launch
            }

            val connectOutcome: Result<Pair<ServerConfig, List<MediaLibrary>?>> = withContext(Dispatchers.IO) {
                if (server.accessToken.isNotBlank() && server.userId.isNotBlank()) {
                    val libsRes = repo.getLibraries()
                    if (libsRes.isSuccess) {
                        Result.success(server to libsRes.getOrThrow())
                    } else {
                        val err = libsRes.exceptionOrNull()!!
                        // 令牌失效(401/403)或 userId 失效/路径变更(400/404 且有账密)自动重登并自适应 /emby 与根路径
                        if (isEmbyAuthRejectedError(err, server)) {
                            repo.authenticate(server).map { authed -> authed to null }
                        } else {
                            Result.failure(err)
                        }
                    }
                } else {
                    repo.authenticate(server).map { authed -> authed to null }
                }
            }
            if (sessionGeneration != expectedGen) return@launch

            val (readyServer, preloadedLibraries) = connectOutcome.getOrElse { error ->
                val reason = ServerAddressHelper.describeConnectionError(error)
                logger.log(TAG, "Switch server failed for server id=${server.id}", error)
                _uiState.update {
                    it.copy(
                        activeServer = server,
                        serverConnectionStatus = ServerConnectionStatus.FAILED,
                        serverConnectionError = reason,
                        isLoading = false,
                        isHomeShelvesLoading = false,
                        isTestingServer = false,
                        serverFormIsError = true,
                        serverFormNotice = "无法连接「${server.name}」：$reason",
                        statusMessage = "无法连接「${server.name}」：$reason"
                    )
                }
                return@launch
            }

            val updatedConfig = withContext(Dispatchers.IO) {
                if (readyServer != server) {
                    configStore.upsertServer(readyServer)
                }
                if (!readyServer.isLocked) {
                    configStore.setActiveServer(readyServer.id)
                } else {
                    configStore.loadConfig()
                }
            }
            if (sessionGeneration != expectedGen) return@launch
            latestSecretsConfig = updatedConfig
            syncActiveSourceAuth(readyServer)
            val readyRepo = if (readyServer == server) repo else createRepository(readyServer)
            registerRepository(readyServer, readyRepo)
            activeRepository = readyRepo

            val connectedNotice = "已连接「${readyServer.name}」"
            _uiState.update {
                it.copy(
                    servers = updatedConfig.servers,
                    activeServer = readyServer,
                    isTestingServer = false,
                    serverFormIsError = false,
                    serverFormNotice = null,
                    statusMessage = connectedNotice
                )
            }
            loadCatalog(
                server = readyServer,
                repo = readyRepo,
                expectedGen = expectedGen,
                notice = connectedNotice,
                preloadedLibraries = preloadedLibraries,
                allowAuthRetryOn401 = false
            )
            scheduleTransientStatusAutoClear(expectedGen, connectedNotice)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                if (sessionGeneration != expectedGen) return@launch
                val reason = ServerAddressHelper.describeConnectionError(t)
                logger.log(TAG, "Unexpected error during server switch id=$serverId", t)
                _uiState.update { state ->
                    val targetName = state.activeServer?.name ?: knownTarget?.name ?: "媒体源"
                    state.copy(
                        serverConnectionStatus = ServerConnectionStatus.FAILED,
                        serverConnectionError = reason,
                        isLoading = false,
                        isHomeShelvesLoading = false,
                        isTestingServer = false,
                        webDavDirLoading = false,
                        serverFormIsError = true,
                        serverFormNotice = "无法连接「$targetName」：$reason",
                        statusMessage = "无法连接「$targetName」：$reason"
                    )
                }
            }
        }
    }

    private suspend fun silentValidateAndRefreshSwitchedServer(
        server: ServerConfig,
        repo: MediaRepository,
        restoredDest: AppDestination,
        restoredLibId: String?,
        restoredViewMode: LibraryViewMode,
        restoredFolderId: String?,
        hasCachedPage: Boolean,
        expectedGen: Long
    ) {
        val cache = sessionCacheManager.forServer(server.id)
        var effectiveServer = server
        var effectiveRepo = repo
        val libsResult = when (server.type) {
            SourceType.EMBY -> {
                val initial = withContext(Dispatchers.IO) { effectiveRepo.getLibraries() }
                if (sessionGeneration != expectedGen) return
                if (initial.isSuccess) {
                    initial
                } else {
                    val err = initial.exceptionOrNull()!!
                    if (isEmbyAuthRejectedError(err, effectiveServer)) {
                        val reAuthRes = withContext(Dispatchers.IO) {
                            runCatchingCancellable {
                                val reAuthed = effectiveRepo.authenticate(effectiveServer).getOrThrow()
                                val updatedCfg = configStore.upsertServer(reAuthed)
                                latestSecretsConfig = updatedCfg
                                reAuthed to updatedCfg
                            }
                        }
                        if (sessionGeneration != expectedGen) return
                        reAuthRes.fold(
                            onSuccess = { (reAuthed, updatedCfg) ->
                                effectiveServer = reAuthed
                                effectiveRepo = if (reAuthed == server) repo else createRepository(reAuthed)
                                registerRepository(reAuthed, effectiveRepo)
                                activeRepository = effectiveRepo
                                syncActiveSourceAuth(reAuthed)
                                _uiState.update { state ->
                                    if (state.activeServer?.id != server.id) state
                                    else state.copy(servers = updatedCfg.servers, activeServer = reAuthed)
                                }
                                withContext(Dispatchers.IO) { effectiveRepo.getLibraries() }
                            },
                            onFailure = { authErr -> Result.failure(authErr) }
                        )
                    } else {
                        initial
                    }
                }
            }
            SourceType.WEBDAV -> withContext(Dispatchers.IO) {
                val webDavRepo = repo as? WebDavRepository
                if (webDavRepo != null) {
                    val ping = webDavRepo.checkConnectivity()
                    if (ping.isFailure) {
                        Result.failure(ping.exceptionOrNull() ?: IllegalStateException("WebDAV 连接校验失败"))
                    } else {
                        webDavRepo.getLibraries()
                    }
                } else {
                    repo.getLibraries()
                }
            }
        }
        if (sessionGeneration != expectedGen) return

        val finalServer = effectiveServer
        val finalRepo = effectiveRepo
        val finalWebDavRepo = finalRepo as? WebDavRepository

        libsResult.onSuccess { freshLibraries ->
            cache.libraries = freshLibraries
            val freshContinue = withContext(Dispatchers.IO) {
                finalRepo.getContinueWatching(limit = 16).getOrNull()
            }
            val freshWebDavScanMs = if (finalWebDavRepo != null) {
                withContext(Dispatchers.IO) { finalWebDavRepo.getLastFullScanEpochMs() }
            } else {
                0L
            }
            if (sessionGeneration != expectedGen) return@onSuccess
            if (freshContinue != null) {
                cache.continueWatching = freshContinue
            }
            if (finalWebDavRepo != null) {
                cache.webDavLastScanEpochMs = freshWebDavScanMs
            }

            val connectedMsg = "已连接「${finalServer.name}」"
            _uiState.update { state ->
                if (state.activeServer?.id != finalServer.id) state
                else state.copy(
                    serverConnectionStatus = ServerConnectionStatus.CONNECTED,
                    serverConnectionError = null,
                    isTestingServer = false,
                    libraries = freshLibraries,
                    continueWatching = freshContinue ?: state.continueWatching,
                    webDavLastScanEpochMs = if (finalWebDavRepo != null) freshWebDavScanMs else state.webDavLastScanEpochMs,
                    statusMessage = connectedMsg
                )
            }
            scheduleTransientStatusAutoClear(expectedGen, connectedMsg)

            val isEmby = finalServer.type == SourceType.EMBY
            if (isEmby) {
                cache.homeLatestMovies = emptyList()
                cache.homeLatestShows = emptyList()
            }
            val hasWebDavHomeCached = !isEmby && (
                cache.homeLatestMovies.isNotEmpty() ||
                    cache.homeLatestShows.isNotEmpty() ||
                    cache.homeRandomPicks.isNotEmpty()
                )
            if (freshLibraries.isNotEmpty() &&
                ((isEmby && restoredDest == AppDestination.Home) || (!isEmby && !hasWebDavHomeCached))
            ) {
                launchHomeShelvesFetch(
                    serverId = finalServer.id,
                    repo = finalRepo,
                    expectedGen = expectedGen,
                    forceRefreshRandom = cache.homeRandomPicks.isEmpty()
                )
            }
            if (isEmby &&
                freshLibraries.isNotEmpty() &&
                (restoredDest == AppDestination.Home || cache.latestShelves.isEmpty())
            ) {
                launchEmbyLatestShelvesFetch(
                    serverId = finalServer.id,
                    repo = finalRepo,
                    libraries = freshLibraries,
                    expectedGen = expectedGen
                )
            }
            schedulePersistHomeSnapshot(finalServer.id)

            if (!hasCachedPage &&
                restoredDest != AppDestination.Home &&
                restoredDest != AppDestination.WebDavFiles &&
                restoredLibId != null
            ) {
                loadLibraryContent(
                    server = finalServer,
                    repo = finalRepo,
                    libraryId = restoredLibId,
                    query = _uiState.value.searchQuery,
                    sortBy = _uiState.value.sortBy,
                    expectedGen = expectedGen,
                    forceRefresh = false,
                    preserveExistingOnScreen = false,
                    viewMode = restoredViewMode,
                    folderId = restoredFolderId
                )
            }
        }.onFailure { error ->
            val reason = ServerAddressHelper.describeConnectionError(error)
            logger.log(TAG, "Silent validation failed for server id=${finalServer.id}", error)
            _uiState.update { state ->
                if (state.activeServer?.id != finalServer.id) state
                else state.copy(
                    serverConnectionStatus = ServerConnectionStatus.FAILED,
                    serverConnectionError = reason,
                    isLoading = false,
                    isHomeShelvesLoading = false,
                    isTestingServer = false,
                    webDavDirLoading = false,
                    statusMessage = "无法连接「${finalServer.name}」：$reason"
                )
            }
        }
    }

    fun clearServerFormNotice() {
        _uiState.update { it.copy(serverFormNotice = null, serverFormIsError = false) }
    }

    fun deleteServer(serverId: String) {
        val target = _uiState.value.servers.firstOrNull { it.id == serverId }
            ?: latestSecretsConfig.servers.firstOrNull { it.id == serverId }
        if (isServerPrivacyBlocked(target)) {
            val msg = "媒体源「${target!!.name}」已上锁，请先解锁隐私锁后再删除"
            _uiState.update {
                it.copy(
                    serverFormIsError = true,
                    serverFormNotice = msg,
                    statusMessage = msg
                )
            }
            return
        }
        viewModelScope.launch {
            sessionCacheManager.removeServer(serverId)
            removeCachedRepository(serverId)

            val updatedConfig = withContext(Dispatchers.IO) {
                deleteCachedEmbyLibraries(serverId)
                configStore.removeServer(serverId)
            }
            latestSecretsConfig = updatedConfig

            fallbackScrollPositions.keys.removeAll { it.startsWith("$serverId:") }
            _uiState.update { state ->
                val filteredScroll = state.scrollPositions.filterKeys { !it.startsWith("$serverId:") }
                state.copy(scrollPositions = filteredScroll)
            }

            val remainingActive = PrivacyLockHelper.pickStartupServer(
                servers = updatedConfig.servers,
                savedActiveServerId = updatedConfig.activeServerId,
                hasPin = PrivacyLockHelper.hasConfiguredPin(updatedConfig.privacyPinHash),
                isPrivacyUnlocked = _uiState.value.isPrivacyUnlocked
            )

            if (remainingActive != null) {
                if (remainingActive.id == _uiState.value.activeServer?.id) {
                    _uiState.update { it.copy(servers = updatedConfig.servers) }
                } else {
                    switchServer(remainingActive.id)
                }
            } else {
                clearActiveSession(
                    allServers = updatedConfig.servers,
                    notice = if (updatedConfig.servers.isEmpty()) {
                        "已移除服务器，请添加新的媒体源"
                    } else {
                        null
                    }
                )
            }
        }
    }

    // --- Phase 5: TMDB + AI 智能刮削配置、实时流式进度与手动 TMDB ID 纠偏 ---

    fun saveScraperSettings(
        tmdbApiKey: String,
        aiBaseUrl: String,
        aiModel: String,
        aiApiKey: String
    ) {
        viewModelScope.launch {
            val updated = withContext(Dispatchers.IO) {
                configStore.updateConfig { current ->
                    current.copy(
                        tmdbApiKey = tmdbApiKey.trim(),
                        aiBaseUrl = aiBaseUrl.trim().trimEnd('/'),
                        aiModel = aiModel.trim(),
                        aiApiKey = aiApiKey.trim()
                    )
                }
            }
            applySecretsToState(updated)
            _uiState.update {
                it.copy(
                    scraperNotice = if (updated.tmdbApiKey.isNotBlank()) {
                        "已加密保存 TMDB / AI 刮削配置，可在 WebDAV 媒体库中立即刮削。"
                    } else {
                        "已保存配置（未填写 TMDB API Key，将仅使用本地 NFO 与文件名解析）。"
                    }
                )
            }
        }
    }

    fun clearScraperNotice() {
        _uiState.update { it.copy(scraperNotice = null) }
    }

    fun triggerWebDavRescrape(
        forceRescrape: Boolean = false,
        serverId: String? = null,
        libraryId: String? = null
    ) {
        val state = _uiState.value
        val server = resolveTargetWebDavServer(serverId)
        if (server == null) {
            _uiState.update {
                it.copy(
                    scraperNotice = "尚未配置任何 WebDAV 服务器，请先在「媒体源」页添加 WebDAV。",
                    statusMessage = "请先添加 WebDAV 媒体源后再执行刮削"
                )
            }
            return
        }
        if (isServerPrivacyBlocked(server)) {
            val msg = "媒体源「${server.name}」已上锁，请先解锁隐私锁后再执行刮削"
            _uiState.update {
                it.copy(
                    scraperNotice = msg,
                    serverFormNotice = msg,
                    serverFormIsError = true,
                    statusMessage = msg
                )
            }
            return
        }
        val normalizedFavs = server.favoriteDirs.map(WebDavPathUtils::normalizePath).distinct()
        if (normalizedFavs.isEmpty()) {
            _uiState.update {
                it.copy(
                    scraperNotice = "「${server.name}」尚未设置媒体库目录，请先点击「整个 DAV 设为媒体库」或点星收藏目录。",
                    statusMessage = "「${server.name}」尚未设置媒体库目录"
                )
            }
            return
        }
        if (!tmdbApiClient.isConfigured()) {
            _uiState.update {
                it.copy(
                    scraperNotice = "请先填写并保存 TMDB API Key（可在“智能刮削”页或局域网导入页配置）。",
                    statusMessage = "尚未配置 TMDB API Key，请在设置 → 智能刮削中填写"
                )
            }
            return
        }
        val repo = getOrCreateRepository(server) as? WebDavRepository ?: return
        val resolvedLibId = when {
            !libraryId.isNullOrBlank() && (
                libraryId == WebDavRepository.AGGREGATED_LIBRARY_ID ||
                    WebDavPathUtils.normalizePath(libraryId) in normalizedFavs
                ) -> {
                if (libraryId == WebDavRepository.AGGREGATED_LIBRARY_ID) {
                    WebDavRepository.AGGREGATED_LIBRARY_ID
                } else {
                    WebDavPathUtils.normalizePath(libraryId)
                }
            }
            state.activeServer?.id == server.id -> {
                state.selectedLibraryId?.takeIf { id -> state.libraries.any { it.id == id } }
                    ?: WebDavRepository.AGGREGATED_LIBRARY_ID
            }
            else -> WebDavRepository.AGGREGATED_LIBRARY_ID
        }
        launchWebDavScrape(
            libraryId = resolvedLibId,
            forceRescrape = forceRescrape,
            silentWhenNothingNew = false,
            targetServer = server,
            targetRepo = repo
        )
    }

    private fun launchWebDavScrape(
        libraryId: String,
        forceRescrape: Boolean,
        silentWhenNothingNew: Boolean,
        targetServer: ServerConfig? = null,
        targetRepo: WebDavRepository? = null
    ) {
        val repo = targetRepo ?: (activeRepository as? WebDavRepository) ?: return
        val server = targetServer ?: _uiState.value.activeServer?.takeIf { it.type == SourceType.WEBDAV } ?: return
        val serverId = server.id
        val isActiveAtLaunch = _uiState.value.activeServer?.id == serverId
        val expectedGen = sessionGeneration

        scrapeJob?.cancel()
        activeScrapeServerId = serverId

        // 点击刮削 50ms 内立即点亮 activeTaskBanner，彻底消除无反馈假死感
        if (!silentWhenNothingNew) {
            val initialProgress = ScrapeProgress(
                phase = ScrapePhase.LOCAL_METADATA,
                statusMessage = "正在准备智能刮削「${server.name}」..."
            )
            _uiState.update {
                it.copy(
                    scrapeProgress = initialProgress,
                    scrapeActivityLog = if (forceRescrape) emptyList() else it.scrapeActivityLog,
                    activeTaskBanner = LibraryTaskBanner(
                        title = if (forceRescrape) "正在全量重刮「${server.name}」..." else "正在智能刮削「${server.name}」...",
                        detail = "默认优先保留现有 NFO 与封面，仅对缺失项查询 TMDB...",
                        fraction = 0.02f,
                        isActive = true,
                        canCancel = true,
                        canInspectDetails = true
                    ),
                    scraperNotice = null
                )
            }
        }

        scrapeJob = viewModelScope.launch {
            try {
            if (forceRescrape) {
                _uiState.update { state ->
                    state.copy(
                        activeTaskBanner = LibraryTaskBanner(
                            title = "正在刷新「${server.name}」目录索引",
                            detail = "正在同步目录变动后再执行全量刮削...",
                            fraction = 0.04f,
                            isActive = true,
                            canCancel = true,
                            canInspectDetails = true
                        )
                    )
                }
                withContext(Dispatchers.IO) { repo.refreshLibrary(libraryId) }
                if (isActiveAtLaunch && sessionGeneration != expectedGen) return@launch
            }

            val scrapedSeriesIds = HashSet<String>()
            val result = withContext(Dispatchers.IO) {
                repo.scrapeLibraryWithEngine(
                    libraryId = libraryId,
                    engine = hybridScraperEngine,
                    forceRescrape = forceRescrape,
                    onProgress = { progress ->
                        if (isActiveAtLaunch && sessionGeneration != expectedGen) return@scrapeLibraryWithEngine
                        if (silentWhenNothingNew && progress.totalCount == 0) {
                            return@scrapeLibraryWithEngine
                        }
                        val banner = buildScrapeTaskBanner(progress)
                        _uiState.update { state ->
                            state.copy(
                                scrapeProgress = progress,
                                activeTaskBanner = banner.copy(title = "「${server.name}」${banner.title}")
                            )
                        }
                    },
                    onItemScraped = { scrapedItem ->
                        if (isActiveAtLaunch && sessionGeneration != expectedGen) return@scrapeLibraryWithEngine
                        if (scrapedItem.type == MediaType.SERIES) {
                            synchronized(scrapedSeriesIds) { scrapedSeriesIds.add(scrapedItem.id) }
                        }
                        // 每刮削好 1 部立刻实时替换会话缓存与屏幕上的海报与元数据
                        val cache = sessionCacheManager.forServer(serverId)
                        cache.updateItemInPlace(scrapedItem)
                        _uiState.update { state ->
                            if (state.activeServer?.id != serverId) state
                            else {
                                val scrapedId = scrapedItem.id
                                val hasInItems = state.items.any { it.id == scrapedId }
                                val hasInCw = state.continueWatching.any { it.id == scrapedId }
                                val hasInLatestMovies = state.homeLatestMovies.any { it.id == scrapedId }
                                val hasInLatestShows = state.homeLatestShows.any { it.id == scrapedId }
                                val hasInRandomPicks = state.homeRandomPicks.any { it.id == scrapedId }
                                val matchesSelected = state.selectedItem?.id == scrapedId
                                if (!hasInItems && !hasInCw && !hasInLatestMovies && !hasInLatestShows && !hasInRandomPicks && !matchesSelected) {
                                    state
                                } else {
                                    state.copy(
                                        items = if (hasInItems) state.items.map { if (it.id == scrapedId) scrapedItem else it } else state.items,
                                        continueWatching = if (hasInCw) state.continueWatching.map { if (it.id == scrapedId) scrapedItem else it } else state.continueWatching,
                                        homeLatestMovies = if (hasInLatestMovies) state.homeLatestMovies.map { if (it.id == scrapedId) scrapedItem else it } else state.homeLatestMovies,
                                        homeLatestShows = if (hasInLatestShows) state.homeLatestShows.map { if (it.id == scrapedId) scrapedItem else it } else state.homeLatestShows,
                                        homeRandomPicks = if (hasInRandomPicks) state.homeRandomPicks.map { if (it.id == scrapedId) scrapedItem else it } else state.homeRandomPicks,
                                        selectedItem = if (matchesSelected) scrapedItem else state.selectedItem
                                    )
                                }
                            }
                        }
                    },
                    onItemResult = { itemResult ->
                        if (isActiveAtLaunch && sessionGeneration != expectedGen) return@scrapeLibraryWithEngine
                        // 仅驻留本机内存（最新 80 条），供刮削/AI 透明监控浮层实时展示，绝不写入脱敏导出日志
                        val entry = buildScrapeActivityEntry(itemResult)
                        _uiState.update { state ->
                            state.copy(
                                scrapeActivityLog = prependScrapeActivity(state.scrapeActivityLog, entry)
                            )
                        }
                    }
                )
            }
            if (isActiveAtLaunch && sessionGeneration != expectedGen) return@launch

            result.onSuccess { batch ->
                val budget = batch.aiTokenBudget
                val cache = sessionCacheManager.forServer(serverId)
                // 清理已刮削剧集的分季/分集缓存，确保新回填的单集 TMDB 剧照与简介立即生效
                synchronized(scrapedSeriesIds) {
                    for (seriesId in scrapedSeriesIds) {
                        cache.invalidateSeriesEpisodes(seriesId)
                    }
                }

                if (batch.results.isNotEmpty()) {
                    cache.clearLibraryPages(VIRTUAL_MOVIES_LIBRARY_ID)
                    cache.clearLibraryPages(VIRTUAL_SHOWS_LIBRARY_ID)
                    launchHomeShelvesFetch(
                        serverId = serverId,
                        repo = repo,
                        expectedGen = expectedGen,
                        forceRefreshRandom = cache.homeRandomPicks.isEmpty()
                    )
                    val currentState = _uiState.value
                    val liveQuery = currentState.searchQuery
                    val liveSort = currentState.sortBy
                    val liveSortDir = currentState.sortDirection
                    val keepCount = maxOf(PAGE_SIZE, currentState.items.size)
                    val refreshedPage = withContext(Dispatchers.IO) {
                        repo.getItems(
                            libraryId = libraryId,
                            startIndex = 0,
                            limit = keepCount,
                            searchQuery = liveQuery.takeIf { it.isNotBlank() },
                            sortBy = liveSort,
                            sortDirection = liveSortDir
                        )
                    }
                    if (isActiveAtLaunch && sessionGeneration != expectedGen) return@launch

                    refreshedPage.onSuccess { page ->
                        val cached = cache.putLibraryPage(
                            libraryId = libraryId,
                            sortBy = liveSort,
                            searchQuery = liveQuery,
                            items = page.items,
                            totalCount = page.totalCount,
                            loadedAtMs = System.currentTimeMillis(),
                            sortDirection = liveSortDir
                        )
                        _uiState.update { state ->
                            val updatedSelected = state.selectedItem?.let { sel ->
                                page.items.firstOrNull { it.id == sel.id } ?: cache.getDetail(sel.id) ?: sel
                            }
                            val shouldUpdateVisibleList = state.activeServer?.id == serverId &&
                                state.selectedLibraryId == libraryId &&
                                state.sortBy == liveSort &&
                                state.sortDirection == liveSortDir &&
                                state.searchQuery == liveQuery
                            state.copy(
                                items = if (shouldUpdateVisibleList) cached.items else state.items,
                                totalItemsCount = if (shouldUpdateVisibleList) cached.totalCount else state.totalItemsCount,
                                hasMoreItems = if (shouldUpdateVisibleList) cached.hasMore else state.hasMoreItems,
                                selectedItem = updatedSelected,
                                scrapeProgress = batch.progress,
                                aiTokenBudget = budget,
                                scraperNotice = batch.progress.statusMessage.ifBlank {
                                    "智能刮削完成，已匹配 ${batch.progress.matchedCount} 部影片"
                                },
                                activeTaskBanner = LibraryTaskBanner(
                                    title = "智能刮削完成",
                                    detail = batch.progress.statusMessage.ifBlank {
                                        "已匹配 ${batch.progress.matchedCount}/${batch.progress.totalCount} 部影片"
                                    },
                                    fraction = 1f,
                                    isActive = false,
                                    canCancel = false,
                                    canInspectDetails = true
                                )
                            )
                        }
                    }.onFailure {
                        _uiState.update { state ->
                            state.copy(
                                scrapeProgress = batch.progress,
                                aiTokenBudget = budget,
                                activeTaskBanner = LibraryTaskBanner(
                                    title = "智能刮削完成",
                                    detail = batch.progress.statusMessage.ifBlank {
                                        "已匹配 ${batch.progress.matchedCount}/${batch.progress.totalCount} 部影片"
                                    },
                                    fraction = 1f,
                                    isActive = false,
                                    canCancel = false,
                                    canInspectDetails = true
                                )
                            )
                        }
                    }

                    // 若当前正停留在刚刮削完的剧集详情页，静默刷新其单集剧照
                    val openSeries = _uiState.value.selectedItem
                    val openSeasonId = _uiState.value.selectedSeasonId
                    if (openSeries != null &&
                        openSeries.type == MediaType.SERIES &&
                        openSeasonId != null &&
                        synchronized(scrapedSeriesIds) { openSeries.id in scrapedSeriesIds }
                    ) {
                        loadEpisodesForSeason(
                            serverId = serverId,
                            repo = repo,
                            seriesId = openSeries.id,
                            seasonId = openSeasonId,
                            expectedGen = expectedGen,
                            silent = true
                        )
                    }
                } else if (!silentWhenNothingNew) {
                    _uiState.update {
                        it.copy(
                            scrapeProgress = batch.progress,
                            aiTokenBudget = budget,
                            scraperNotice = "当前媒体库所有影片已刮削完成，无需重复请求 TMDB。",
                            statusMessage = "当前媒体库已是最新刮削状态",
                            activeTaskBanner = LibraryTaskBanner(
                                title = "智能刮削完成",
                                detail = "当前媒体库所有影片均为最新元数据",
                                fraction = 1f,
                                isActive = false,
                                canCancel = false,
                                canInspectDetails = true
                            )
                        )
                    }
                }

                // 完成后仅收起顶部任务横幅，保留 scrapeProgress 分项计数与 scrapeActivityLog 供用户随时展开查看
                delay(2_200L)
                if (isActiveAtLaunch && sessionGeneration != expectedGen) return@launch
                _uiState.update { state ->
                    val nextBanner = if (state.activeTaskBanner != null && !state.activeTaskBanner.isActive) {
                        null
                    } else {
                        state.activeTaskBanner
                    }
                    state.copy(activeTaskBanner = nextBanner)
                }
            }.onFailure { error ->
                if (error is CancellationException) return@onFailure
                logger.log(TAG, "WebDAV scrape failed for library=${RedactingDiagnosticLogger.hashItemToken(libraryId)}", error)
                _uiState.update {
                    it.copy(
                        scrapeProgress = it.scrapeProgress?.copy(
                            phase = ScrapePhase.FAILED,
                            aiActiveCount = 0,
                            statusMessage = "刮削失败：${ServerAddressHelper.describeConnectionError(error)}"
                        ),
                        activeTaskBanner = null,
                        scraperNotice = "刮削失败：${ServerAddressHelper.describeConnectionError(error)}"
                    )
                }
            }
            } finally {
                if (activeScrapeServerId == serverId) {
                    activeScrapeServerId = null
                }
            }
        }
    }

    private fun buildScrapeTaskBanner(progress: ScrapeProgress): LibraryTaskBanner {
        val title = when (progress.phase) {
            ScrapePhase.LOCAL_METADATA -> "正在整理媒体元数据"
            ScrapePhase.TMDB_MATCHING -> "正在 TMDB 智能刮削"
            ScrapePhase.AI_FALLBACK -> "正在 AI 语义兜底匹配"
            ScrapePhase.COMPLETED -> "智能刮削完成"
            ScrapePhase.FAILED -> "智能刮削出现异常"
            ScrapePhase.IDLE -> "正在准备智能刮削..."
        }
        val baseDetail = progress.statusMessage.ifBlank {
            if (progress.currentItemTitle.isNotBlank()) {
                "正在匹配：${progress.currentItemTitle}"
            } else {
                "正在整理待刮削影片列表..."
            }
        }
        val countSuffix = if (progress.totalCount > 0 &&
            !baseDetail.contains("${progress.processedCount}/${progress.totalCount}")
        ) {
            " · ${progress.processedCount}/${progress.totalCount}（已匹配 ${progress.matchedCount}）"
        } else {
            ""
        }
        val fraction = when {
            progress.phase == ScrapePhase.COMPLETED -> 1f
            progress.totalCount > 0 -> progress.fraction.coerceIn(0.03f, 1f)
            else -> null
        }
        val isActive = progress.phase != ScrapePhase.COMPLETED && progress.phase != ScrapePhase.FAILED
        return LibraryTaskBanner(
            title = title,
            detail = "$baseDetail$countSuffix",
            fraction = fraction,
            isActive = isActive,
            canCancel = isActive,
            canInspectDetails = true
        )
    }

    fun manualRematchItemByTmdbId(itemId: String, tmdbIdInput: String) {
        val repo = activeRepository as? WebDavRepository ?: return
        val serverId = _uiState.value.activeServer?.id ?: return
        val expectedGen = sessionGeneration
        val tmdbId = tmdbIdInput.trim().toIntOrNull()
        if (tmdbId == null || tmdbId <= 0) {
            _uiState.update { it.copy(statusMessage = "请输入有效的纯数字 TMDB ID（例如 693134）") }
            return
        }
        if (!tmdbApiClient.isConfigured()) {
            _uiState.update { it.copy(statusMessage = "尚未配置 TMDB API Key，请先在设置 → 智能刮削中填写") }
            return
        }

        val currentItem = _uiState.value.selectedItem?.takeIf { it.id == itemId }
            ?: _uiState.value.items.firstOrNull { it.id == itemId }
            ?: return

        viewModelScope.launch {
            _uiState.update { it.copy(isRematchingItem = true, statusMessage = "正在按 TMDB ID #$tmdbId 精准拉取元数据...") }
            val rematchResult = withContext(Dispatchers.IO) {
                repo.applyManualTmdbMatch(
                    itemId = itemId,
                    tmdbId = tmdbId,
                    mediaType = currentItem.type,
                    engine = hybridScraperEngine
                )
            }
            if (sessionGeneration != expectedGen) return@launch

            rematchResult.onSuccess { updatedItem ->
                val cache = sessionCacheManager.forServer(serverId)
                cache.updateItemInPlace(updatedItem)
                if (updatedItem.type == MediaType.SERIES) {
                    cache.invalidateSeriesEpisodes(updatedItem.id)
                }
                _uiState.update { state ->
                    state.copy(
                        isRematchingItem = false,
                        selectedItem = if (state.selectedItem?.id == itemId) updatedItem else state.selectedItem,
                        items = state.items.map { if (it.id == itemId) updatedItem else it },
                        continueWatching = state.continueWatching.map { if (it.id == itemId) updatedItem else it },
                        statusMessage = "已成功匹配为「${updatedItem.title}」"
                    )
                }
                // 若正在查看该剧集详情且已选中某一季，立即按需拉取该选中季的新 TMDB 单集数据刷新详情页
                if (updatedItem.type == MediaType.SERIES) {
                    val currentState = _uiState.value
                    val activeSeasonId = if (currentState.selectedItem?.id == updatedItem.id) {
                        currentState.selectedSeasonId
                    } else {
                        null
                    }
                    if (currentState.selectedItem?.id == updatedItem.id && currentState.seasons.isNotEmpty()) {
                        cache.putSeasons(updatedItem.id, currentState.seasons)
                    }
                    if (activeSeasonId != null) {
                        val baseEpisodes = withContext(Dispatchers.IO) {
                            repo.getEpisodes(updatedItem.id, activeSeasonId).getOrNull()
                        }
                        if (sessionGeneration == expectedGen && baseEpisodes != null) {
                            cache.putEpisodes(updatedItem.id, activeSeasonId, baseEpisodes)
                            _uiState.update { s ->
                                if (s.selectedItem?.id == updatedItem.id && s.selectedSeasonId == activeSeasonId) {
                                    s.copy(episodes = baseEpisodes)
                                } else {
                                    s
                                }
                            }
                        }
                        val activeSeasonNumber = currentState.seasons
                            .firstOrNull { it.id == activeSeasonId }
                            ?.seasonNumber
                            ?: baseEpisodes?.firstOrNull()?.seasonNumber
                            ?: currentState.episodes.firstOrNull()?.seasonNumber
                        if (sessionGeneration == expectedGen && activeSeasonNumber != null) {
                            launchWebDavSeasonEpisodeEnrichment(
                                serverId = serverId,
                                repo = repo,
                                seriesId = updatedItem.id,
                                seasonId = activeSeasonId,
                                seasonNumber = activeSeasonNumber,
                                expectedGen = expectedGen,
                                forceRefresh = true
                            )
                        }
                    }
                }
            }.onFailure { error ->
                logger.log(TAG, "Manual TMDB rematch failed for item=$itemId tmdbId=$tmdbId", error)
                _uiState.update {
                    it.copy(
                        isRematchingItem = false,
                        statusMessage = "TMDB 纠偏失败：${ServerAddressHelper.describeConnectionError(error)}"
                    )
                }
            }
        }
    }

    // --- LAN Config Import Server ---

    fun toggleLanImportServer() {
        if (!isTogglingLanServer.compareAndSet(false, true)) return
        val current = lanConfigServer
        if (current != null) {
            try {
                runCatching { current.stop() }
                lanConfigServer = null
                _uiState.update {
                    it.copy(
                        lanServerUrl = null,
                        statusMessage = "已关闭局域网导入服务"
                    )
                }
            } finally {
                isTogglingLanServer.set(false)
            }
            return
        }

        viewModelScope.launch {
            try {
                val startedUrl = withContext(Dispatchers.IO) {
                    var createdServer: LanConfigServer? = null
                    try {
                        val server = LanConfigServer(
                            configStore = configStore,
                            logger = logger,
                            onConfigSaved = { updatedConfig ->
                                handleLanConfigSaved(updatedConfig)
                            }
                        )
                        createdServer = server
                        val boundPort = server.start()
                        val ip = server.getLocalIpAddress()
                        lanConfigServer = server
                        Result.success("http://$ip:$boundPort")
                    } catch (ce: CancellationException) {
                        runCatching { createdServer?.stop() }
                        if (lanConfigServer === createdServer) {
                            lanConfigServer = null
                        }
                        throw ce
                    } catch (t: Throwable) {
                        runCatching { createdServer?.stop() }
                        Result.failure(t)
                    }
                }

                startedUrl.onSuccess { url ->
                    logger.log(TAG, "LAN Config Import server listening at $url")
                    _uiState.update {
                        it.copy(
                            lanServerUrl = url,
                            statusMessage = "局域网导入已开启，请在手机或电脑浏览器打开：$url"
                        )
                    }
                }.onFailure { error ->
                    if (error is CancellationException) throw error
                    logger.log(TAG, "Failed to start LAN Config Import server", error)
                    _uiState.update {
                        it.copy(
                            lanServerUrl = null,
                            statusMessage = "开启局域网导入失败：${error.message ?: "端口不可用"}"
                        )
                    }
                }
            } finally {
                isTogglingLanServer.set(false)
            }
        }
    }

    private fun handleLanConfigSaved(updatedConfig: AppSecretsConfig) {
        viewModelScope.launch {
            logger.log(TAG, "Received updated configuration via LAN Import (${updatedConfig.servers.size} servers)")
            applySecretsToState(updatedConfig)
            val currentActive = _uiState.value.activeServer
            val hasPin = PrivacyLockHelper.hasConfiguredPin(updatedConfig.privacyPinHash)
            val target = PrivacyLockHelper.pickStartupServer(
                servers = updatedConfig.servers,
                savedActiveServerId = updatedConfig.activeServerId,
                hasPin = hasPin,
                isPrivacyUnlocked = _uiState.value.isPrivacyUnlocked
            )

            if (target != null && currentActive != null && target == currentActive && activeRepository != null) {
                // 仅更新了 TMDB/AI 密钥或新增了非当前服务器，保持当前浏览会话不重载
                _uiState.update {
                    it.copy(
                        servers = updatedConfig.servers,
                        statusMessage = "局域网配置已同步保存"
                    )
                }
            } else if (target != null) {
                if (currentActive != null && currentActive.id == target.id && currentActive != target) {
                    sessionCacheManager.removeServer(target.id)
                    removeCachedRepository(target.id)
                }
                _uiState.update { it.copy(showSettings = false) }
                serverSwitchJob?.cancel()
                serverSwitchJob = viewModelScope.launch {
                    connectToServer(target, allServers = updatedConfig.servers)
                }
            } else {
                _uiState.update {
                    it.copy(
                        servers = updatedConfig.servers,
                        statusMessage = "局域网配置已保存"
                    )
                }
            }
        }
    }

    // --- Settings & Diagnostics ---

    fun openSettings() {
        _uiState.update { it.copy(showSettings = true) }
        refreshAllWebDavLastScanTimestamps()
    }

    fun closeSettings() {
        _uiState.update { it.copy(showSettings = false) }
    }

    fun toggleSettings() {
        val nextShow = !_uiState.value.showSettings
        _uiState.update { it.copy(showSettings = nextShow) }
        if (nextShow) {
            refreshAllWebDavLastScanTimestamps()
        }
    }

    fun exportRedactedLog() {
        viewModelScope.launch {
            val report = withContext(Dispatchers.IO) { logger.exportRedactedReport() }
            val savedPath = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = appContext.getExternalFilesDir(null) ?: appContext.filesDir
                    val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                    val outFile = File(dir, "spatialcinema-redacted-$stamp.log")
                    outFile.writeText(report)
                    outFile.name
                }.getOrNull()
            }

            _uiState.update {
                it.copy(
                    redactedLogPreview = report,
                    showSettings = true,
                    statusMessage = if (savedPath != null) {
                        "已导出脱敏日志：$savedPath"
                    } else {
                        "脱敏诊断日志已生成"
                    }
                )
            }
        }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    // --- Spatial Environment, Screen & Subtitle Preferences (Phase 6) ---

    fun toggleEnvironmentMode() {
        val next = _uiState.value.environmentMode.next()
        setEnvironmentMode(next)
    }

    fun setEnvironmentMode(mode: EnvironmentMode) {
        _uiState.update { it.copy(environmentMode = mode) }
        showQuickFeedback("环境：${mode.displayName}", 1_500L)
        if (playbackEngine.state.value.isActive) {
            keepPlayerHudAlive()
        }
    }

    fun updateEmbyPosterAspect(aspect: PosterCardAspect) {
        if (_uiState.value.embyPosterAspect == aspect) return
        latestSecretsConfig = latestSecretsConfig.copy(embyPosterAspect = aspect)
        _uiState.update { it.copy(embyPosterAspect = aspect) }
        viewModelScope.launch(Dispatchers.IO) {
            val updated = configStore.updateConfig { current ->
                current.copy(embyPosterAspect = aspect)
            }
            latestSecretsConfig = updated
        }
    }

    // --- 隐私锁（4 位数字密码，会话级解锁）与手柄抗漂移设置 ---

    fun requestUnlockForServer(serverId: String? = null) {
        _uiState.update {
            it.copy(
                showPinUnlockModal = true,
                pendingLockedServerId = serverId,
                pinUnlockError = null
            )
        }
    }

    fun dismissPrivacyPinModal() {
        _uiState.update {
            it.copy(
                showPinUnlockModal = false,
                pendingLockedServerId = null,
                pinUnlockError = null
            )
        }
    }

    fun submitPrivacyPin(pin: String) {
        val storedHash = latestSecretsConfig.privacyPinHash
        if (!PrivacyLockHelper.verifyPin(pin, storedHash)) {
            _uiState.update {
                it.copy(pinUnlockError = "密码错误，请重新输入 4 位数字")
            }
            return
        }
        val targetServerId = _uiState.value.pendingLockedServerId
            ?: latestSecretsConfig.activeServerId
            ?: latestSecretsConfig.servers.firstOrNull()?.id
        _uiState.update {
            it.copy(
                isPrivacyUnlocked = true,
                showPinUnlockModal = false,
                pendingLockedServerId = null,
                pinUnlockError = null
            )
        }
        if (targetServerId != null) {
            switchServer(targetServerId)
        }
    }

    fun setPrivacyPin(newPin: String): Boolean {
        if (!PrivacyLockHelper.isValidPin(newPin)) {
            _uiState.update {
                it.copy(
                    serverFormNotice = "请输入 4 位数字隐私锁密码",
                    serverFormIsError = true
                )
            }
            return false
        }
        val state = _uiState.value
        if (state.hasPrivacyPin && !state.isPrivacyUnlocked) {
            requestUnlockForServer(null)
            return false
        }
        val hashed = PrivacyLockHelper.hashPin(newPin)
        latestSecretsConfig = latestSecretsConfig.copy(privacyPinHash = hashed)
        _uiState.update {
            it.copy(
                hasPrivacyPin = true,
                isPrivacyUnlocked = true,
                serverFormIsError = false,
                serverFormNotice = "已设置 4 位隐私锁密码，可在媒体源列表中点击锁图标上锁"
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            val updated = configStore.updateConfig { current ->
                current.copy(privacyPinHash = hashed)
            }
            latestSecretsConfig = updated
        }
        return true
    }

    fun removePrivacyPin(): Boolean {
        val state = _uiState.value
        if (state.hasPrivacyPin && !state.isPrivacyUnlocked) {
            requestUnlockForServer(null)
            return false
        }
        val unlockedServers = state.servers.map { if (it.isLocked) it.copy(isLocked = false) else it }
        latestSecretsConfig = latestSecretsConfig.copy(
            privacyPinHash = "",
            servers = latestSecretsConfig.servers.map { if (it.isLocked) it.copy(isLocked = false) else it }
        )
        _uiState.update { current ->
            current.copy(
                hasPrivacyPin = false,
                isPrivacyUnlocked = false,
                showPinUnlockModal = false,
                pendingLockedServerId = null,
                pinUnlockError = null,
                servers = unlockedServers,
                activeServer = current.activeServer?.copy(isLocked = false),
                serverFormIsError = false,
                serverFormNotice = "已移除隐私锁密码，全部媒体源已解除锁定"
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            val updated = configStore.updateConfig { current ->
                current.copy(
                    privacyPinHash = "",
                    servers = current.servers.map { if (it.isLocked) it.copy(isLocked = false) else it }
                )
            }
            latestSecretsConfig = updated
        }
        return true
    }

    fun relockPrivacySession() {
        val state = _uiState.value
        val lockedActive = state.activeServer?.takeIf { it.isLocked && state.hasPrivacyPin }

        if (lockedActive != null && playbackEngine.state.value.isActive) {
            closePlayer()
        }

        _uiState.update {
            it.copy(
                isPrivacyUnlocked = false,
                showPinUnlockModal = false,
                pendingLockedServerId = null,
                pinUnlockError = null
            )
        }

        if (lockedActive != null) {
            clearDetailOverlayStack()
            sessionCacheManager.removeServer(lockedActive.id)
            val fallbackServer = PrivacyLockHelper.pickStartupServer(
                servers = state.servers,
                savedActiveServerId = null,
                hasPin = true,
                isPrivacyUnlocked = false
            )
            // 先立即清空屏幕与当前已锁媒体源的海报/列表，杜绝残留画面
            clearActiveSession(
                allServers = state.servers,
                notice = if (fallbackServer == null) "隐私媒体源已重新锁定" else null
            )
            if (fallbackServer != null) {
                switchServer(fallbackServer.id)
            }
        } else {
            _uiState.update {
                it.copy(
                    serverFormIsError = false,
                    serverFormNotice = "已重新锁定隐私会话"
                )
            }
        }
    }

    fun toggleServerLocked(serverId: String) {
        val state = _uiState.value
        if (!state.hasPrivacyPin) {
            _uiState.update {
                it.copy(
                    serverFormNotice = "请先设置 4 位隐私锁密码，再为媒体源上锁",
                    serverFormIsError = true
                )
            }
            return
        }
        val target = state.servers.firstOrNull { it.id == serverId }
            ?: latestSecretsConfig.servers.firstOrNull { it.id == serverId }
            ?: return
        if (target.isLocked && !state.isPrivacyUnlocked) {
            requestUnlockForServer(serverId)
            return
        }
        val nextLocked = !target.isLocked
        val updatedServers = state.servers.map {
            if (it.id == serverId) it.copy(isLocked = nextLocked) else it
        }
        latestSecretsConfig = latestSecretsConfig.copy(
            servers = latestSecretsConfig.servers.map {
                if (it.id == serverId) it.copy(isLocked = nextLocked) else it
            }
        )
        _uiState.update { current ->
            current.copy(
                servers = updatedServers,
                activeServer = if (current.activeServer?.id == serverId) {
                    current.activeServer.copy(isLocked = nextLocked)
                } else {
                    current.activeServer
                },
                serverFormIsError = false,
                serverFormNotice = if (nextLocked) {
                    "已为「${target.name}」开启隐私锁"
                } else {
                    "已解除「${target.name}」隐私锁"
                }
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            if (nextLocked) {
                deleteCachedEmbyLibraries(serverId)
            }
            val updated = configStore.updateConfig { current ->
                current.copy(
                    servers = current.servers.map {
                        if (it.id == serverId) it.copy(isLocked = nextLocked) else it
                    }
                )
            }
            latestSecretsConfig = updated
        }
        if (nextLocked && !state.isPrivacyUnlocked && state.activeServer?.id == serverId) {
            relockPrivacySession()
        }
    }

    fun updateControllerAntiDrift(config: ControllerAntiDriftConfig) {
        val clamped = config.clamped()
        ControllerDriftFilter.updateConfig(clamped)
        latestSecretsConfig = latestSecretsConfig.copy(controllerAntiDrift = clamped)
        _uiState.update { it.copy(controllerAntiDrift = clamped) }
        schedulePersistVisualPreferences()
    }

    fun setHandTrackingActive(active: Boolean) {
        if (_uiState.value.isHandTrackingActive == active) return
        _uiState.update { it.copy(isHandTrackingActive = active) }
        if (playbackEngine.state.value.isActive &&
            _uiState.value.playerHudVisible &&
            !_uiState.value.playerHudLocked
        ) {
            scheduleHudAutoHide()
        }
    }

    fun setHandMicrogesturesEnabled(enabled: Boolean) {
        if (_uiState.value.handMicrogesturesEnabled == enabled) return
        latestSecretsConfig = latestSecretsConfig.copy(handMicrogesturesEnabled = enabled)
        _uiState.update { it.copy(handMicrogesturesEnabled = enabled) }
        schedulePersistVisualPreferences()
    }

    fun setHideControllersDuringPlayback(enabled: Boolean) {
        if (_uiState.value.hideControllersDuringPlayback == enabled) return
        latestSecretsConfig = latestSecretsConfig.copy(hideControllersDuringPlayback = enabled)
        _uiState.update { it.copy(hideControllersDuringPlayback = enabled) }
        schedulePersistVisualPreferences()
    }

    fun adjustScreenScale(delta: Float) {
        setScreenScale(_uiState.value.screenScale + delta)
    }

    fun setScreenScale(scale: Float) {
        val next = scale.coerceIn(
            CinemaUiState.MIN_SCREEN_SCALE,
            CinemaUiState.MAX_SCREEN_SCALE
        )
        _uiState.update { it.copy(screenScale = next) }
        schedulePersistVisualPreferences()
        keepPlayerHudAlive()
    }

    fun adjustScreenDistance(deltaMeters: Float) {
        setScreenDistance(_uiState.value.screenDistanceMeters + deltaMeters)
    }

    fun setScreenDistance(distanceMeters: Float) {
        val next = distanceMeters.coerceIn(
            CinemaUiState.MIN_SCREEN_DISTANCE_METERS,
            CinemaUiState.MAX_SCREEN_DISTANCE_METERS
        )
        _uiState.update { it.copy(screenDistanceMeters = next) }
        schedulePersistVisualPreferences()
        keepPlayerHudAlive()
    }

    fun syncBrowserOrbit(yawDeg: Float, pitchDeg: Float) {
        _uiState.update {
            it.copy(
                browserYawDeg = yawDeg,
                browserPitchDeg = pitchDeg
            )
        }
    }

    fun adjustBrowserDistance(deltaMeters: Float) {
        setBrowserDistance(_uiState.value.browserDistanceMeters + deltaMeters)
    }

    fun setBrowserDistance(distanceMeters: Float) {
        val next = distanceMeters.coerceIn(
            CinemaUiState.MIN_BROWSER_DISTANCE_METERS,
            CinemaUiState.MAX_BROWSER_DISTANCE_METERS
        )
        _uiState.update { it.copy(browserDistanceMeters = next) }
        schedulePersistVisualPreferences()
    }

    fun setBrowserScale(scale: Float) {
        val next = scale.coerceIn(
            CinemaUiState.MIN_BROWSER_SCALE,
            CinemaUiState.MAX_BROWSER_SCALE
        )
        _uiState.update { it.copy(browserScale = next) }
        schedulePersistVisualPreferences()
    }

    fun resetBrowserDisplaySettings() {
        _uiState.update {
            it.copy(
                browserDistanceMeters = CinemaUiState.DEFAULT_BROWSER_DISTANCE_METERS,
                browserScale = CinemaUiState.DEFAULT_BROWSER_SCALE,
                browserYawDeg = 0f,
                browserPitchDeg = 0f
            )
        }
        schedulePersistVisualPreferences()
    }

    fun updateVideoColorConfig(config: VideoColorConfig) {
        val clamped = config.clamped()
        // HDR 亮度/色调映射仅在当前会话即时生效，不写入持久化配置
        _uiState.update { it.copy(videoColorConfig = clamped) }
        keepPlayerHudAlive()
    }

    fun resetVideoColorConfig() {
        val defaults = VideoColorConfig()
        _uiState.update { it.copy(videoColorConfig = defaults) }
        showQuickFeedback("HDR 与色彩参数已恢复默认", 1_400L)
        keepPlayerHudAlive()
    }

    // --- VR180 / 3D 近距自动对焦与对比原片 ---

    fun setVrStereoCompareOriginal(active: Boolean) {
        _uiState.update { state ->
            if (state.vrStereoCompareOriginal == active) state
            else state.copy(vrStereoCompareOriginal = active)
        }
        if (active) {
            keepPlayerHudAlive()
        }
    }

    fun setVrAutofocusEnabled(enabled: Boolean) {
        var strengthLabel = VrAutofocusStrength.STANDARD.label
        _uiState.update { state ->
            val updatedConfig = state.vrAutofocusConfig.copy(enabled = enabled)
            strengthLabel = updatedConfig.strength.label
            state.copy(
                vrAutofocusConfig = updatedConfig,
                vrStereoCompareOriginal = if (enabled) state.vrStereoCompareOriginal else false,
                vrStereoRuntimeSnapshot = if (enabled) state.vrStereoRuntimeSnapshot else VrStereoRuntimeSnapshot()
            )
        }
        schedulePersistVisualPreferences()
        showQuickFeedback(
            if (enabled) "近距自动对焦已开启（$strengthLabel）" else "近距自动对焦已关闭",
            1_600L
        )
        keepPlayerHudAlive()
    }

    fun setVrAutofocusStrength(strength: VrAutofocusStrength) {
        _uiState.update { state ->
            state.copy(vrAutofocusConfig = state.vrAutofocusConfig.copy(strength = strength))
        }
        schedulePersistVisualPreferences()
        keepPlayerHudAlive()
    }

    fun setVrAutofocusDebugOverlayEnabled(enabled: Boolean) {
        var updatedConfig = _uiState.value.vrAutofocusConfig
        _uiState.update { state ->
            updatedConfig = state.vrAutofocusConfig.copy(debugOverlayEnabled = enabled)
            state.copy(
                vrAutofocusConfig = updatedConfig,
                vrStereoRuntimeSnapshot = if (enabled) latestVrStereoRuntimeSnapshot else state.vrStereoRuntimeSnapshot
            )
        }
        latestSecretsConfig = latestSecretsConfig.copy(vrAutofocusConfig = updatedConfig)
        schedulePersistVisualPreferences()
        showQuickFeedback(
            if (enabled) "视野悬浮调试已开启" else "视野悬浮调试已关闭",
            1_400L
        )
        keepPlayerHudAlive()
    }

    fun reportVrStereoRuntimeSnapshot(snapshot: VrStereoRuntimeSnapshot) {
        latestVrStereoRuntimeSnapshot = snapshot
        val currentState = _uiState.value
        val isUiObserving = currentState.vrAutofocusConfig.debugOverlayEnabled ||
            currentState.playerHudDrawer == PlayerHudDrawer.DISPLAY
        if (!isUiObserving) return
        val current = currentState.vrStereoRuntimeSnapshot
        if (current == snapshot) return
        val nowMs = System.currentTimeMillis()
        val stateChanged = current.isReliefActive != snapshot.isReliefActive ||
            current.statusReason != snapshot.statusReason
        if (!stateChanged && (nowMs - lastVrStereoSnapshotEmitMs) < VR_STEREO_SNAPSHOT_EMIT_INTERVAL_MS) {
            return
        }
        lastVrStereoSnapshotEmitMs = nowMs
        _uiState.update { state ->
            if (state.vrStereoRuntimeSnapshot == snapshot) state
            else state.copy(vrStereoRuntimeSnapshot = snapshot)
        }
    }

    fun updateSubtitleScale(scale: Float) {
        val clamped = scale.coerceIn(
            CinemaUiState.MIN_SUBTITLE_SCALE,
            CinemaUiState.MAX_SUBTITLE_SCALE
        )
        _uiState.update { it.copy(subtitleScale = clamped) }
        schedulePersistVisualPreferences()
        keepPlayerHudAlive()
    }

    fun updateSubtitleFontSize(sizeSp: Float) {
        _uiState.update {
            it.copy(
                subtitleFontSizeSp = sizeSp.coerceIn(
                    CinemaUiState.MIN_SUBTITLE_FONT_SP,
                    CinemaUiState.MAX_SUBTITLE_FONT_SP
                )
            )
        }
        schedulePersistVisualPreferences()
        keepPlayerHudAlive()
    }

    fun updateSubtitleBgAlpha(alpha: Float) {
        _uiState.update {
            it.copy(subtitleBgAlpha = alpha.coerceIn(0f, 0.95f))
        }
        schedulePersistVisualPreferences()
        keepPlayerHudAlive()
    }

    fun updateSubtitleDistance(distanceMeters: Float) {
        val clamped = distanceMeters.coerceIn(
            CinemaUiState.MIN_SUBTITLE_DISTANCE_METERS,
            CinemaUiState.MAX_SUBTITLE_DISTANCE_METERS
        )
        _uiState.update { it.copy(subtitleDistanceMeters = clamped) }
        schedulePersistVisualPreferences()
        keepPlayerHudAlive()
    }

    fun updateSubtitleVerticalOffset(pitchOffsetDeg: Float) {
        val clamped = pitchOffsetDeg.coerceIn(
            CinemaUiState.MIN_SUBTITLE_PITCH_OFFSET_DEG,
            CinemaUiState.MAX_SUBTITLE_PITCH_OFFSET_DEG
        )
        _uiState.update { it.copy(subtitleVerticalOffsetDeg = clamped) }
        schedulePersistVisualPreferences()
        keepPlayerHudAlive()
    }

    fun resetSubtitleSettings() {
        val defaults = SubtitleTuningConfig()
        _uiState.update {
            it.copy(
                subtitleScale = defaults.scaleFactor,
                subtitleFontSizeSp = defaults.fontSizeSp,
                subtitleDistanceMeters = defaults.distanceMeters,
                subtitleVerticalOffsetDeg = defaults.verticalOffsetDeg,
                subtitleBgAlpha = defaults.bgAlpha
            )
        }
        schedulePersistVisualPreferences()
        showQuickFeedback("字幕参数已恢复默认", 1_400L)
        keepPlayerHudAlive()
    }

    private fun persistCurrentVisualAndControllerPrefsSync() {
        val snap = _uiState.value
        val displayCfg = CinemaDisplayConfig(
            screenDistanceMeters = snap.screenDistanceMeters,
            screenScale = snap.screenScale,
            browserDistanceMeters = snap.browserDistanceMeters,
            browserScale = snap.browserScale
        ).clamped()
        val subCfg = SubtitleTuningConfig(
            scaleFactor = snap.subtitleScale,
            fontSizeSp = snap.subtitleFontSizeSp,
            distanceMeters = snap.subtitleDistanceMeters,
            verticalOffsetDeg = snap.subtitleVerticalOffsetDeg,
            bgAlpha = snap.subtitleBgAlpha
        ).clamped()
        val antiDriftCfg = snap.controllerAntiDrift.clamped()
        val handMicrogestures = snap.handMicrogesturesEnabled
        val hideControllersDuringPlayback = snap.hideControllersDuringPlayback
        val vrAutofocusCfg = snap.vrAutofocusConfig
        val updated = configStore.updateConfig { current ->
            current.copy(
                // 明确不持久化 HDR 亮度/色调映射参数，保持默认干净状态
                videoColorConfig = VideoColorConfig(),
                vrAutofocusConfig = vrAutofocusCfg,
                subtitleTuningConfig = subCfg,
                cinemaDisplayConfig = displayCfg,
                controllerAntiDrift = antiDriftCfg,
                handMicrogesturesEnabled = handMicrogestures,
                hideControllersDuringPlayback = hideControllersDuringPlayback
            )
        }
        latestSecretsConfig = updated
    }

    private fun schedulePersistVisualPreferences() {
        persistVisualPrefsJob?.cancel()
        persistVisualPrefsJob = viewModelScope.launch(Dispatchers.IO) {
            delay(450L)
            persistCurrentVisualAndControllerPrefsSync()
        }
    }

    fun triggerRecenter() {
        _uiState.update { it.copy(recenterTrigger = it.recenterTrigger + 1L) }
    }

    fun dispose() {
        onCleared()
        viewModelScope.cancel()
    }

    override fun onCleared() {
        super.onCleared()
        playbackLaunchToken.incrementAndGet()
        playbackStartJob?.cancel()
        playbackStartJob = null
        playbackCompletedJob?.cancel()
        playbackCompletedJob = null
        serverSwitchJob?.cancel()
        serverSwitchJob = null
        voiceTestJob?.cancel()
        voiceTestJob = null
        voiceSearchClient.cancel()
        cancelActiveCatalogTasks()
        progressHeartbeatJob?.cancel()
        hudAutoHideJob?.cancel()
        quickFeedbackJob?.cancel()
        val hadPendingVisualPrefs = persistVisualPrefsJob?.isActive == true
        persistVisualPrefsJob?.cancel()
        persistVisualPrefsJob = null
        // 严禁在主线程阻塞等待落盘与线程池关闭：先同步入队非阻塞快照写入，再由守护线程完成收尾落盘与释放
        runCatching { flushHomeSnapshot(blocking = false) }
        cancelNextEpisodeCountdownInternal()
        syncActiveSourceAuth(null)
        val lanToStop = lanConfigServer
        lanConfigServer = null
        playbackEngine.release()
        Thread(
            {
                if (hadPendingVisualPrefs) {
                    runCatching { persistCurrentVisualAndControllerPrefsSync() }
                }
                runCatching { lanToStop?.stop() }
                runCatching { folderFormatPreferenceStore.close() }
                runCatching { homePageSnapshotStore.close() }
            },
            "cinema-vm-shutdown"
        ).apply {
            isDaemon = true
            start()
        }
    }

    companion object {
        private const val TAG = "CinemaViewModel"
        const val PAGE_SIZE = 60
        const val VIRTUAL_MOVIES_LIBRARY_ID = "__movies__"
        const val VIRTUAL_SHOWS_LIBRARY_ID = "__shows__"
        const val VIRTUAL_GLOBAL_SEARCH_ID = "__search_all__"
        private const val LATEST_SHELF_LIMIT = 12
        private const val HOME_SHELF_LIMIT = 12
        private const val SHUFFLE_QUEUE_LIMIT = 50
        private val MOVIE_MEDIA_TYPES = setOf(MediaType.MOVIE, MediaType.VIDEO)
        private val SHOW_MEDIA_TYPES = setOf(MediaType.SERIES)
        private val GLOBAL_SEARCH_MEDIA_TYPES = setOf(MediaType.MOVIE, MediaType.SERIES, MediaType.VIDEO)
        private const val PROGRESS_HEARTBEAT_INTERVAL_MS = 12_000L
        private const val HUD_AUTO_HIDE_MS = 4_500L
        private const val HUD_AUTO_HIDE_HAND_TRACKING_MS = 8_000L
        private const val LOCKED_HINT_DURATION_MS = 2_400L
        private const val BACK_DEBOUNCE_MS = 250L
        private const val NEXT_EPISODE_COUNTDOWN_SECONDS = 8
        private const val PLAYED_COMPLETION_RATIO = 0.92
        private const val MAX_DETAIL_NAV_STACK_DEPTH = 20
        private const val VOICE_AUDIO_LEVEL_MIN_DELTA = 0.04f
        private const val VOICE_AUDIO_LEVEL_THROTTLE_MS = 80L
        private const val VR_STEREO_SNAPSHOT_EMIT_INTERVAL_MS = 200L
        private const val WEBDAV_BATCH_UI_THROTTLE_MS = 250L
    }
}

data class WebDavScanScopeOption(
    val libraryId: String,
    val label: String
)

/**
 * 纯 Kotlin 设置页 WebDAV 目标服务器与扫库范围选择策略（可直接 JVM 单测）：
 * - 在多 WebDAV 或当前浏览 Emby 时，允许用户自由选择任意已保存 WebDAV 执行增量/全量扫描、刮削或整盘入库；
 * - 为所选 WebDAV 构造清晰的扫库范围胶囊列表（全部已入库 + 整盘 / 各已收藏目录）。
 */
object WebDavSettingsTargetPolicy {

    fun listWebDavServers(servers: List<ServerConfig>): List<ServerConfig> =
        servers.filter { it.type == SourceType.WEBDAV }

    fun resolveSelectedServerId(
        servers: List<ServerConfig>,
        activeServer: ServerConfig?,
        currentSelectionId: String?
    ): String? {
        val davServers = listWebDavServers(servers)
        if (davServers.isEmpty()) return null
        if (!currentSelectionId.isNullOrBlank() && davServers.any { it.id == currentSelectionId }) {
            return currentSelectionId
        }
        if (activeServer != null && activeServer.type == SourceType.WEBDAV &&
            davServers.any { it.id == activeServer.id }
        ) {
            return activeServer.id
        }
        return davServers.first().id
    }

    fun isWholeDavLibraryEnabled(server: ServerConfig?): Boolean =
        server != null && server.favoriteDirs.any {
            WebDavPathUtils.normalizePath(it) == WebDavRepository.ROOT_VIDEOS_LIBRARY_ID
        }

    fun buildScanScopeOptions(server: ServerConfig?): List<WebDavScanScopeOption> {
        if (server == null) return emptyList()
        val normalizedFavs = server.favoriteDirs
            .map(WebDavPathUtils::normalizePath)
            .distinct()
        if (normalizedFavs.isEmpty()) return emptyList()

        val result = mutableListOf<WebDavScanScopeOption>()
        if (normalizedFavs.size > 1) {
            result += WebDavScanScopeOption(
                libraryId = WebDavRepository.AGGREGATED_LIBRARY_ID,
                label = "全部已入库（${normalizedFavs.size}）"
            )
        }
        for (fav in normalizedFavs) {
            val label = if (fav == WebDavRepository.ROOT_VIDEOS_LIBRARY_ID) {
                "整盘媒体库 (/)"
            } else {
                fav.substringAfterLast('/').ifBlank { fav }
            }
            result += WebDavScanScopeOption(libraryId = fav, label = label)
        }
        return result
    }

    fun resolveSelectedScopeId(
        options: List<WebDavScanScopeOption>,
        currentScopeId: String?
    ): String? {
        if (options.isEmpty()) return null
        if (!currentScopeId.isNullOrBlank() && options.any { it.libraryId == currentScopeId }) {
            return currentScopeId
        }
        return options.first().libraryId
    }
}
