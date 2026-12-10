package com.spatialmedia.ui.state

import com.spatialmedia.data.scraper.AiTokenBudgetState
import com.spatialmedia.data.scraper.ScrapeActivityEntry
import com.spatialmedia.data.scraper.ScrapeProgress
import com.spatialmedia.data.webdav.WebDavResource
import com.spatialmedia.domain.AppSecretsConfig
import com.spatialmedia.domain.CinemaDisplayConfig
import com.spatialmedia.domain.ControllerAntiDriftConfig
import com.spatialmedia.domain.EmbyFolderCrumb
import com.spatialmedia.domain.EnvironmentMode
import com.spatialmedia.domain.Episode
import com.spatialmedia.domain.EpisodeViewMode
import com.spatialmedia.domain.LibraryLatestShelf
import com.spatialmedia.domain.LibraryViewMode
import com.spatialmedia.domain.MediaItem
import com.spatialmedia.domain.MediaLibrary
import com.spatialmedia.domain.MediaPartItem
import com.spatialmedia.domain.MediaSortBy
import com.spatialmedia.domain.MicroScrubState
import com.spatialmedia.domain.PlaybackQueueEntry
import com.spatialmedia.domain.PosterCardAspect
import com.spatialmedia.domain.Season
import com.spatialmedia.domain.ServerConfig
import com.spatialmedia.domain.ServerConnectionStatus
import com.spatialmedia.domain.SortDirection
import com.spatialmedia.domain.SubtitleTuningConfig
import com.spatialmedia.domain.VideoColorConfig
import com.spatialmedia.domain.VoiceSearchUiState
import com.spatialmedia.domain.VrAutofocusConfig
import com.spatialmedia.domain.VrStereoRuntimeSnapshot
import com.spatialmedia.domain.WebDavBrowseLayout
import com.spatialmedia.domain.WebDavEntryPreview
import com.spatialmedia.domain.WebDavLibraryCategory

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
