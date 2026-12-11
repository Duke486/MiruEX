package com.spatialmedia.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material.icons.rounded.Vrpano
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.spatialmedia.data.scraper.AiTokenBudgetState
import com.spatialmedia.data.scraper.MetadataSource
import com.spatialmedia.data.scraper.ScrapeActivityEntry
import com.spatialmedia.data.scraper.ScrapePhase
import com.spatialmedia.data.webdav.WebDavResource
import com.spatialmedia.domain.ControllerAntiDriftConfig
import com.spatialmedia.domain.EmbyFolderCrumb
import com.spatialmedia.domain.Episode
import com.spatialmedia.domain.EpisodeViewMode
import com.spatialmedia.domain.LibraryLatestShelf
import com.spatialmedia.domain.LibraryViewMode
import com.spatialmedia.domain.MediaItem
import com.spatialmedia.domain.MediaLibrary
import com.spatialmedia.domain.MediaPartItem
import com.spatialmedia.domain.MediaSortBy
import com.spatialmedia.domain.MediaType
import com.spatialmedia.domain.PosterCardAspect
import com.spatialmedia.domain.ServerConfig
import com.spatialmedia.domain.ServerConnectionStatus
import com.spatialmedia.domain.SortDirection
import com.spatialmedia.domain.SourceType
import com.spatialmedia.domain.StereoLayout
import com.spatialmedia.domain.VideoProjection
import com.spatialmedia.domain.VoiceSearchPhase
import com.spatialmedia.domain.VoiceSearchUiState
import com.spatialmedia.domain.WebDavBrowseLayout
import com.spatialmedia.domain.WebDavLibraryCategory
import com.spatialmedia.domain.WebDavScanPolicy
import com.spatialmedia.player.VideoProjectionDetector
import com.spatialmedia.ui.state.AppDestination
import com.spatialmedia.ui.state.CinemaUiState
import com.spatialmedia.ui.state.LibraryTaskBanner
import com.spatialmedia.ui.state.ScrollAnchor
import com.spatialmedia.ui.state.WebDavLibraryFilterPolicy
import com.spatialmedia.ui.state.WebDavPinnedShortcutPolicy
import com.spatialmedia.ui.theme.SpatialPalette
import kotlinx.coroutines.flow.distinctUntilChanged
import java.util.Locale

private const val POSTER_GRID_COLUMNS = PosterCardAspect.GRID_BASE_COLUMNS
private const val EMBY_EPISODE_GRID_COLUMNS = 4
private const val LOAD_MORE_PREFETCH_THRESHOLD = 16

private val VOICE_SEARCH_BAR_WEIGHTS = floatArrayOf(0.45f, 0.85f, 1.0f, 0.78f, 0.52f)

private val ConnectionErrorBorderBrush = Brush.verticalGradient(
    colors = listOf(
        SpatialPalette.DangerRose.copy(alpha = 0.65f),
        SpatialPalette.DangerRose.copy(alpha = 0.25f),
        SpatialPalette.GlassBorderSubtle
    )
)

private val VoiceMicActiveBorderBrush = Brush.linearGradient(
    colors = listOf(SpatialPalette.DangerRose, SpatialPalette.DangerRose.copy(alpha = 0.55f))
)

private val HeroBannerHorizontalScrimBrush = Brush.horizontalGradient(
    0.0f to Color(0xEC0C1018),
    0.36f to Color(0xC80C1018),
    0.62f to Color(0x470C1018),
    1.0f to Color(0x0D0C1018)
)

private val HeroBannerVerticalScrimBrush = Brush.verticalGradient(
    0.0f to Color(0x180C1018),
    0.50f to Color.Transparent,
    1.0f to Color(0xE80C1018)
)

private val ContinueWatchingScrimBrush = Brush.verticalGradient(
    0.0f to Color(0x200C1018),
    0.45f to Color(0x450C1018),
    1.0f to Color(0xEB0C1018)
)

private val EmbyLibraryImageScrimBrush = Brush.verticalGradient(
    0.0f to Color(0x300C1018),
    0.48f to Color(0x660C1018),
    1.0f to Color(0xEB0C1018)
)

private val EmbyLibraryFallbackBgBrush = Brush.linearGradient(
    colors = listOf(
        Color(0xD8222838),
        Color(0xE0161B27),
        Color(0xEA10141E)
    )
)

private val WebDavPinnedShortcutBgBrush = Brush.linearGradient(
    colors = listOf(
        Color(0xD8212838),
        Color(0xE0171D2A),
        Color(0xEA111620)
    )
)

private val EmbySingleEpisodeScrimBrush = Brush.verticalGradient(
    0.0f to Color(0x240C1018),
    0.55f to Color(0x200C1018),
    1.0f to Color(0xD60C1018)
)

private val EmbyFolderImageScrimBrush = Brush.verticalGradient(
    0.0f to Color(0x380C1018),
    1.0f to Color(0xCC0C1018)
)

private val EmbyFolderFallbackBgBrush = Brush.verticalGradient(
    colors = listOf(
        Color(0xD8212736),
        Color(0xE0141822)
    )
)

/**
 * 中央沉浸微曲面主画廊面板（1484dp × 1050dp @ 700 dp/m）：
 * - 极简编辑感顶栏（大胆页面标题 + 磨砂搜索胶囊 + 精简动作胶囊，彻底告别堆叠式工具按钮墙）；
 * - 全幅电影级 Hero 聚光灯（`28.dp` 圆角 + 柔和暗角渐变 + 纯白主播放胶囊 + 玻璃详情胶囊）；
 * - 通透媒体书架与 8 列紧凑 `18.dp` 悬浮海报墙（常驻挂载保留 `LazyGridState` 零回顶）；
 * - 完整集成隐私锁门禁页、显式服务器连接状态卡与 4 位数字密码解锁弹窗（零全屏 `Modifier.blur` 开销）。
 */
@Composable
fun PosterWallPanel(
    state: CinemaUiState,
    onUpdateSearch: (String) -> Unit,
    onUpdateSort: (MediaSortBy) -> Unit,
    onToggleSortDirection: () -> Unit = {},
    onUpdateSortDirection: (SortDirection) -> Unit = {},
    onToggleVoiceSearch: () -> Unit = {},
    onFinishVoiceSearch: () -> Unit = {},
    onCancelVoiceSearch: () -> Unit = {},
    onSaveVoiceAsrSettings: (appId: String, accessToken: String, resourceId: String) -> Unit = { _, _, _ -> },
    onTestVoiceAsrConnection: (appId: String, accessToken: String, resourceId: String) -> Unit = { _, _, _ -> },
    onClearVoiceAsrNotice: () -> Unit = {},
    onSelectMovies: () -> Unit = {},
    onSelectShows: () -> Unit = {},
    onRefreshHomeRandomPicks: () -> Unit = {},
    onOpenItem: (MediaItem) -> Unit,
    onCloseItem: () -> Unit,
    onSelectSeason: (String) -> Unit,
    onPlayItem: (MediaItem) -> Unit,
    onPlayEpisode: (Episode) -> Unit,
    onPlayMediaPart: (MediaPartItem, Boolean) -> Unit = { part, restart ->
        onPlayItem(if (restart) part.item.copy(playbackPositionTicks = 0L) else part.item)
    },
    onOpenCollection: (MediaItem) -> Unit = {},
    onCloseCollection: () -> Unit = onCloseItem,
    onDismissStatus: () -> Unit,
    onCloseSettings: () -> Unit,
    onOpenSettings: () -> Unit,
    onAddOrUpdateServer: (
        id: String?,
        name: String,
        baseUrl: String,
        username: String,
        password: String,
        accessToken: String,
        userId: String,
        customUserAgent: String,
        sourceType: SourceType
    ) -> Unit,
    onSaveServerOnly: (
        id: String?,
        name: String,
        baseUrl: String,
        username: String,
        password: String,
        accessToken: String,
        userId: String,
        customUserAgent: String,
        sourceType: SourceType
    ) -> Unit = { _, _, _, _, _, _, _, _, _ -> },
    onClearServerFormNotice: () -> Unit = {},
    onSwitchServer: (String) -> Unit,
    onDeleteServer: (String) -> Unit,
    onToggleLanImport: () -> Unit,
    onUpdateSubtitleFontSize: (Float) -> Unit,
    onUpdateSubtitleBgAlpha: (Float) -> Unit,
    onUpdateSubtitleDistance: (Float) -> Unit = {},
    onUpdateSubtitleVerticalOffset: (Float) -> Unit = {},
    onExportRedactedLog: () -> Unit,
    onSaveScraperSettings: (
        tmdbApiKey: String,
        aiBaseUrl: String,
        aiModel: String,
        aiApiKey: String
    ) -> Unit = { _, _, _, _ -> },
    onClearScraperNotice: () -> Unit = {},
    onTriggerWebDavRescrape: (forceRescrape: Boolean, serverId: String?, libraryId: String?) -> Unit = { _, _, _ -> },
    onManualRematchTmdb: (itemId: String, tmdbIdInput: String) -> Unit = { _, _ -> },
    onOpenWebDavBrowser: () -> Unit = {},
    onOpenWebDavShortcut: (String) -> Unit = {},
    onNavigateWebDavDir: (path: String, forceRefresh: Boolean) -> Unit = { _, _ -> },
    onNavigateWebDavUp: () -> Unit = {},
    onToggleFavoriteWebDavDir: (dirPath: String) -> Unit = {},
    onTogglePinnedWebDavDir: (dirPath: String) -> Unit = {},
    onSelectWebDavCategoryFilter: (WebDavLibraryCategory) -> Unit = {},
    onSelectWebDavGenreFilter: (String?) -> Unit = {},
    onSelectWebDavBrowseLayout: (WebDavBrowseLayout) -> Unit = {},
    onPlayWebDavFileDirectly: (WebDavResource) -> Unit = {},
    onCloseWebDavBrowser: () -> Unit = {},
    onRefreshLibrary: () -> Unit = {},
    onLoadMore: () -> Unit = {},
    onSaveScrollPosition: (routeKey: String, index: Int, offset: Int) -> Unit = { _, _, _ -> },
    onSelectLibrary: (String) -> Unit = {},
    onSelectLibraryViewMode: (LibraryViewMode) -> Unit = {},
    onOpenEmbyFolder: (MediaItem) -> Unit = {},
    onNavigateEmbyFolderCrumb: (Int) -> Unit = {},
    onNavigateEmbyFolderUp: () -> Unit = {},
    onShuffleLibrary: () -> Unit = {},
    onUpdateEpisodeViewMode: (EpisodeViewMode) -> Unit = {},
    onUpdateEmbyPosterAspect: (PosterCardAspect) -> Unit = {},
    onUpdateWebDavScanPolicy: (policy: WebDavScanPolicy, serverId: String?) -> Unit = { _, _ -> },
    onTriggerWebDavScan: (forceRefresh: Boolean, serverId: String?, libraryId: String?) -> Unit = { _, _, _ -> },
    onToggleWholeWebDavAsLibrary: (serverId: String?) -> Unit = {},
    onCancelActiveTask: () -> Unit = {},
    onClearWebDavCache: (serverId: String?) -> Unit = {},
    onSetShowScrapeDetailSheet: (Boolean) -> Unit = {},
    onSubmitPrivacyPin: (String) -> Unit = {},
    onDismissPrivacyPin: () -> Unit = {},
    onRequestUnlockServer: (String?) -> Unit = {},
    onSetPrivacyPin: (String) -> Boolean = { false },
    onRemovePrivacyPin: () -> Boolean = { false },
    onRelockPrivacySession: () -> Unit = {},
    onToggleServerLocked: (String) -> Unit = {},
    onUpdateControllerAntiDrift: (ControllerAntiDriftConfig) -> Unit = {},
    onSetHandMicrogesturesEnabled: (Boolean) -> Unit = {},
    onSetHideControllersDuringPlayback: (Boolean) -> Unit = {},
    onUpdateBrowserDistance: (Float) -> Unit = {},
    onUpdateBrowserScale: (Float) -> Unit = {},
    onResetBrowserDisplay: () -> Unit = {},
    onRetryConnection: () -> Unit = {},
    getSavedScrollAnchor: (String) -> ScrollAnchor? = { null },
    voiceAudioLevelProvider: () -> Float = { state.voiceSearch.audioLevel },
    modifier: Modifier = Modifier
) {
    val activeServer = state.activeServer
    val isWebDavSource = activeServer?.type == SourceType.WEBDAV
    val isAllServersLockedGate = activeServer == null &&
        state.servers.isNotEmpty() &&
        state.hasPrivacyPin &&
        !state.isPrivacyUnlocked
    val showOnboarding = activeServer == null &&
        !isAllServersLockedGate &&
        state.libraries.isEmpty() &&
        !state.isLoading
    val isWebDavFilesVisible = isWebDavSource &&
        (state.destination is AppDestination.WebDavFiles || state.showWebDavBrowser)
    val showConnectionStateView = activeServer != null &&
        state.libraries.isEmpty() &&
        state.items.isEmpty() &&
        !isWebDavFilesVisible &&
        (state.serverConnectionStatus == ServerConnectionStatus.CONNECTING ||
            state.isTestingServer ||
            state.serverConnectionStatus == ServerConnectionStatus.FAILED)
    val isDetailVisible = state.selectedItem != null || state.activeCollection != null
    val hasModalOverlay = state.showSettings || state.showScrapeDetailSheet || state.showPinUnlockModal
    val isCatalogCoveredByFullPage = isWebDavFilesVisible || isDetailVisible
    val isCatalogForeground = !showOnboarding &&
        !isAllServersLockedGate &&
        !showConnectionStateView &&
        !isCatalogCoveredByFullPage &&
        !hasModalOverlay

    val ambientBackdropUrl = remember(
        isAllServersLockedGate,
        showConnectionStateView,
        isWebDavSource,
        state.selectedItem?.id,
        state.selectedItem?.backdropImageUrl,
        state.continueWatching.firstOrNull()?.id,
        state.homeRandomPicks.firstOrNull()?.id,
        state.homeLatestMovies.firstOrNull()?.id,
        state.homeLatestShows.firstOrNull()?.id,
        state.items.firstOrNull()?.id,
        state.latestShelves.firstOrNull()?.items?.firstOrNull()?.id
    ) {
        if (isAllServersLockedGate || showConnectionStateView) {
            null
        } else {
            state.selectedItem?.backdropImageUrl
                ?: state.selectedItem?.primaryImageUrl
                ?: state.continueWatching.firstOrNull()?.let { it.backdropImageUrl ?: it.primaryImageUrl }
                ?: if (isWebDavSource) {
                    state.homeLatestMovies.firstOrNull()?.let { it.backdropImageUrl ?: it.primaryImageUrl }
                        ?: state.homeLatestShows.firstOrNull()?.let { it.backdropImageUrl ?: it.primaryImageUrl }
                } else {
                    null
                }
                ?: state.homeRandomPicks.firstOrNull()?.let { it.backdropImageUrl ?: it.primaryImageUrl }
                ?: state.latestShelves.firstOrNull()?.items?.firstOrNull()?.let { it.backdropImageUrl ?: it.primaryImageUrl }
                ?: state.items.firstOrNull()?.let { it.backdropImageUrl ?: it.primaryImageUrl }
        }
    }

    SpatialGlassPanel(
        modifier = modifier,
        shape = RoundedCornerShape(30.dp),
        ambientBackdropUrl = ambientBackdropUrl
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // 基础页面容器：弹窗打开时仅叠层烟熏玻璃遮罩，绝不对全屏根容器施加 GPU Modifier.blur
            Box(modifier = Modifier.fillMaxSize()) {
                when {
                    isAllServersLockedGate -> {
                        PrivacyLockGateView(
                            serverCount = state.servers.size,
                            statusMessage = state.statusMessage,
                            onUnlock = { onRequestUnlockServer(null) },
                            onOpenSettings = onOpenSettings,
                            onDismissStatus = onDismissStatus
                        )
                    }
                    showOnboarding -> {
                        EmptyServerOnboardingView(
                            state = state,
                            onToggleLanImport = onToggleLanImport,
                            onOpenSettings = onOpenSettings,
                            onDismissStatus = onDismissStatus
                        )
                    }
                    showConnectionStateView -> {
                        ServerConnectionStateView(
                            server = activeServer,
                            isConnecting = state.serverConnectionStatus == ServerConnectionStatus.CONNECTING ||
                                state.isTestingServer,
                            errorMessage = state.serverConnectionError,
                            statusMessage = state.statusMessage,
                            onRetryConnection = onRetryConnection,
                            onOpenSettings = onOpenSettings,
                            onDismissStatus = onDismissStatus
                        )
                    }
                    else -> {
                        // Layer 0：主浏览底层（常驻挂载保留 LazyGridState 零回顶；被覆盖时跳过绘制杜绝透字）
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .drawWithContent {
                                    if (!isCatalogCoveredByFullPage) {
                                        drawContent()
                                    }
                                }
                        ) {
                            CatalogBrowserView(
                                state = state,
                                isWebDavSource = isWebDavSource,
                                isForeground = isCatalogForeground,
                                onUpdateSearch = onUpdateSearch,
                                onUpdateSort = onUpdateSort,
                                onToggleSortDirection = onToggleSortDirection,
                                onUpdateSortDirection = onUpdateSortDirection,
                                onToggleVoiceSearch = onToggleVoiceSearch,
                                onFinishVoiceSearch = onFinishVoiceSearch,
                                onCancelVoiceSearch = onCancelVoiceSearch,
                                voiceAudioLevelProvider = voiceAudioLevelProvider,
                                onRefreshLibrary = onRefreshLibrary,
                                onLoadMore = onLoadMore,
                                onSaveScrollPosition = onSaveScrollPosition,
                                getSavedScrollAnchor = getSavedScrollAnchor,
                                onRetryConnection = onRetryConnection,
                                onOpenItem = onOpenItem,
                                onPlayItem = onPlayItem,
                                onOpenSettings = onOpenSettings,
                                onOpenWebDavBrowser = onOpenWebDavBrowser,
                                onOpenWebDavShortcut = onOpenWebDavShortcut,
                                onDismissStatus = onDismissStatus,
                                onSelectLibrary = onSelectLibrary,
                                onSelectMovies = onSelectMovies,
                                onSelectShows = onSelectShows,
                                onRefreshHomeRandomPicks = onRefreshHomeRandomPicks,
                                onSelectLibraryViewMode = onSelectLibraryViewMode,
                                onSelectWebDavCategoryFilter = onSelectWebDavCategoryFilter,
                                onSelectWebDavGenreFilter = onSelectWebDavGenreFilter,
                                onOpenEmbyFolder = onOpenEmbyFolder,
                                onNavigateEmbyFolderCrumb = onNavigateEmbyFolderCrumb,
                                onNavigateEmbyFolderUp = onNavigateEmbyFolderUp,
                                onShuffleLibrary = onShuffleLibrary,
                                onUpdateEmbyPosterAspect = onUpdateEmbyPosterAspect,
                                onInspectScrapeDetails = { onSetShowScrapeDetailSheet(true) },
                                onCancelActiveTask = onCancelActiveTask
                            )
                        }

                        // Layer 0.5：WebDAV 文件目录全屏视图
                        if (isWebDavFilesVisible) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .drawWithContent {
                                        if (!isDetailVisible) {
                                            drawContent()
                                        }
                                    }
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        onClick = {}
                                    )
                            ) {
                                WebDavDirectoryBrowserView(
                                    state = state,
                                    onNavigateDir = onNavigateWebDavDir,
                                    onNavigateUp = onNavigateWebDavUp,
                                    onCloseBrowser = onCloseWebDavBrowser,
                                    onToggleFavoriteDir = onToggleFavoriteWebDavDir,
                                    onTogglePinnedDir = onTogglePinnedWebDavDir,
                                    onSelectBrowseLayout = onSelectWebDavBrowseLayout,
                                    onPlayFileDirectly = onPlayWebDavFileDirectly,
                                    onDismissStatus = onDismissStatus,
                                    onInspectScrapeDetails = { onSetShowScrapeDetailSheet(true) },
                                    onCancelActiveTask = onCancelActiveTask,
                                    onRetryConnection = onRetryConnection
                                )
                            }
                        }
                    }
                }

                // Layer 1：沉浸式影片详情 / 合集全屏视图
                val detailItem = state.selectedItem
                val activeCol = state.activeCollection
                if (detailItem != null && !isAllServersLockedGate) {
                    key(detailItem.id) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = {}
                                )
                        ) {
                            ItemDetailView(
                                item = detailItem,
                                seasons = state.seasons,
                                selectedSeasonId = state.selectedSeasonId,
                                episodes = state.episodes,
                                isLoading = state.isDetailLoading,
                                onBack = onCloseItem,
                                onPlayItem = onPlayItem,
                                onSelectSeason = onSelectSeason,
                                onPlayEpisode = onPlayEpisode,
                                detailParts = state.detailParts,
                                detailCollections = state.detailCollections,
                                detailSimilarItems = state.detailSimilarItems,
                                posterAspect = if (isWebDavSource) PosterCardAspect.PORTRAIT else state.embyPosterAspect,
                                onPlayMediaPart = onPlayMediaPart,
                                onOpenCollection = onOpenCollection,
                                onOpenSimilarItem = onOpenItem,
                                focusedEpisodeId = state.focusedEpisodeId,
                                episodeViewMode = state.episodeViewMode,
                                onUpdateEpisodeViewMode = onUpdateEpisodeViewMode,
                                isWebDavSource = isWebDavSource,
                                isRematching = state.isRematchingItem,
                                onManualRematchTmdb = onManualRematchTmdb
                            )
                        }
                    }
                } else if (activeCol != null && !isAllServersLockedGate) {
                    key(activeCol.id) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = {}
                                )
                        ) {
                            CollectionDetailOverlay(
                                collection = activeCol,
                                items = state.collectionItems,
                                isLoading = state.isCollectionLoading,
                                posterAspect = if (isWebDavSource) PosterCardAspect.PORTRAIT else state.embyPosterAspect,
                                onBack = onCloseCollection,
                                onOpenItem = onOpenItem
                            )
                        }
                    }
                }
            }

            // 弹窗烟熏玻璃半透遮罩：零 GPU blur 阻塞，瞬间压暗底层并突出顶层弹窗
            if (hasModalOverlay) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xB8080C14))
                )
            }

            // Layer 2：设置弹窗遮罩叠层
            if (state.showSettings) {
                SettingsOverlayModal(
                    state = state,
                    onClose = onCloseSettings,
                    onAddOrUpdateServer = onAddOrUpdateServer,
                    onSaveServerOnly = onSaveServerOnly,
                    onClearServerFormNotice = onClearServerFormNotice,
                    onSwitchServer = onSwitchServer,
                    onDeleteServer = onDeleteServer,
                    onToggleLanImport = onToggleLanImport,
                    onUpdateSubtitleFontSize = onUpdateSubtitleFontSize,
                    onUpdateSubtitleBgAlpha = onUpdateSubtitleBgAlpha,
                    onUpdateSubtitleDistance = onUpdateSubtitleDistance,
                    onUpdateSubtitleVerticalOffset = onUpdateSubtitleVerticalOffset,
                    onExportRedactedLog = onExportRedactedLog,
                    onSaveScraperSettings = onSaveScraperSettings,
                    onClearScraperNotice = onClearScraperNotice,
                    onTriggerWebDavRescrape = onTriggerWebDavRescrape,
                    onUpdateWebDavScanPolicy = onUpdateWebDavScanPolicy,
                    onTriggerWebDavScan = onTriggerWebDavScan,
                    onToggleWholeWebDavAsLibrary = onToggleWholeWebDavAsLibrary,
                    onCancelActiveTask = onCancelActiveTask,
                    onClearWebDavCache = onClearWebDavCache,
                    onOpenScrapeDetailSheet = { onSetShowScrapeDetailSheet(true) },
                    onSetPrivacyPin = onSetPrivacyPin,
                    onRemovePrivacyPin = onRemovePrivacyPin,
                    onRelockPrivacySession = onRelockPrivacySession,
                    onToggleServerLocked = onToggleServerLocked,
                    onRequestUnlockServer = onRequestUnlockServer,
                    onUpdateControllerAntiDrift = onUpdateControllerAntiDrift,
                    onSetHandMicrogesturesEnabled = onSetHandMicrogesturesEnabled,
                    onSetHideControllersDuringPlayback = onSetHideControllersDuringPlayback,
                    onUpdateBrowserDistance = onUpdateBrowserDistance,
                    onUpdateBrowserScale = onUpdateBrowserScale,
                    onResetBrowserDisplay = onResetBrowserDisplay,
                    onSaveVoiceAsrSettings = onSaveVoiceAsrSettings,
                    onTestVoiceAsrConnection = onTestVoiceAsrConnection,
                    onClearVoiceAsrNotice = onClearVoiceAsrNotice
                )
            }

            // Layer 3：实时刮削与 AI 智能监控透明浮层
            if (state.showScrapeDetailSheet) {
                ScrapeActivityDetailOverlay(
                    state = state,
                    onCancelTask = onCancelActiveTask,
                    onClose = { onSetShowScrapeDetailSheet(false) }
                )
            }

            // Layer 4：4 位隐私密码解锁弹窗（最高层级，可在首页/片库/设置/门禁页随时平滑弹出）
            if (state.showPinUnlockModal) {
                val targetServerName = state.pendingLockedServerId?.let { targetId ->
                    state.servers.firstOrNull { it.id == targetId }?.name
                }
                PrivacyPinUnlockModal(
                    targetServerName = targetServerName,
                    errorMessage = state.pinUnlockError,
                    onSubmitPin = onSubmitPrivacyPin,
                    onDismiss = onDismissPrivacyPin
                )
            }
        }
    }
}

/**
 * 隐私锁门禁页：所有已配置媒体源均处于锁定状态且本次会话未解锁时展示。
 */
@Composable
private fun PrivacyLockGateView(
    serverCount: Int,
    statusMessage: String?,
    onUnlock: () -> Unit,
    onOpenSettings: () -> Unit,
    onDismissStatus: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 48.dp, vertical = 32.dp),
        contentAlignment = Alignment.Center
    ) {
        if (!statusMessage.isNullOrBlank()) {
            SpatialStatusBanner(
                message = statusMessage,
                onDismiss = onDismissStatus,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .widthIn(max = 820.dp)
            )
        }

        val cardShape = RoundedCornerShape(30.dp)
        Column(
            modifier = Modifier
                .widthIn(max = 580.dp)
                .clip(cardShape)
                .background(SpatialPalette.ElevatedGlass)
                .border(1.1.dp, SpatialPalette.GlassRimBrush, cardShape)
                .padding(horizontal = 44.dp, vertical = 42.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(68.dp)
                    .clip(CircleShape)
                    .background(SpatialPalette.LockAccentAmber.copy(alpha = 0.14f))
                    .border(1.2.dp, SpatialPalette.LockAccentAmber.copy(alpha = 0.55f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = "隐私锁保护中",
                    tint = SpatialPalette.LockAccentAmber,
                    modifier = Modifier.size(32.dp)
                )
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "所有媒体源均已锁定",
                    style = MaterialTheme.typography.headlineLarge,
                    color = SpatialPalette.TextPrimary,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = "输入 4 位隐私密码即可在本次会话解锁全部片源（共 $serverCount 个来源），关闭应用后自动复锁。",
                    style = MaterialTheme.typography.bodyLarge,
                    color = SpatialPalette.TextSecondary,
                    textAlign = TextAlign.Center
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SpatialPrimaryButton(
                    text = "输入密码解锁",
                    icon = Icons.Rounded.LockOpen,
                    height = 50.dp,
                    horizontalPadding = 28.dp,
                    onClick = onUnlock
                )
                SpatialSecondaryGlassButton(
                    text = "管理设置",
                    icon = Icons.Rounded.Settings,
                    height = 50.dp,
                    horizontalPadding = 22.dp,
                    onClick = onOpenSettings
                )
            }
        }
    }
}

/**
 * 显式服务器连接状态卡：
 * - 切服或启动连接媒体源时明确呈现「正在连接」与「无法连接」状态，绝不静默失败或留在旧服假象里；
 * - 连接失败时展示明确中文原因，并提供纯白「重新连接」主按钮与玻璃「检查配置」次按钮。
 */
@Composable
private fun ServerConnectionStateView(
    server: ServerConfig,
    isConnecting: Boolean,
    errorMessage: String?,
    statusMessage: String?,
    onRetryConnection: () -> Unit,
    onOpenSettings: () -> Unit,
    onDismissStatus: () -> Unit
) {
    val typeLabel = if (server.type == SourceType.WEBDAV) "WebDAV" else "Emby"
    val resolvedError = errorMessage?.takeIf { it.isNotBlank() }
        ?: statusMessage?.takeIf { it.isNotBlank() }
        ?: "服务器无响应，请检查地址与网络"
    val showTopBanner = !statusMessage.isNullOrBlank() &&
        (isConnecting || statusMessage != resolvedError)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 48.dp, vertical = 32.dp),
        contentAlignment = Alignment.Center
    ) {
        if (showTopBanner) {
            SpatialStatusBanner(
                message = statusMessage.orEmpty(),
                onDismiss = onDismissStatus,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .widthIn(max = 820.dp)
            )
        }

        val cardShape = RoundedCornerShape(30.dp)
        Column(
            modifier = Modifier
                .widthIn(max = 620.dp)
                .clip(cardShape)
                .background(SpatialPalette.ElevatedGlass)
                .border(
                    width = 1.1.dp,
                    brush = if (isConnecting) SpatialPalette.GlassRimBrush else ConnectionErrorBorderBrush,
                    shape = cardShape
                )
                .padding(horizontal = 44.dp, vertical = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            if (isConnecting) {
                Box(
                    modifier = Modifier
                        .size(68.dp)
                        .clip(CircleShape)
                        .background(SpatialPalette.SecondaryButtonBg)
                        .border(1.1.dp, SpatialPalette.GlassRimBrush, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(30.dp),
                        strokeWidth = 2.6.dp,
                        color = SpatialPalette.TextPrimary
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .size(68.dp)
                        .clip(CircleShape)
                        .background(SpatialPalette.DangerRose.copy(alpha = 0.14f))
                        .border(1.2.dp, SpatialPalette.DangerRose.copy(alpha = 0.58f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CloudOff,
                        contentDescription = "连接失败",
                        tint = SpatialPalette.DangerRose,
                        modifier = Modifier.size(32.dp)
                    )
                }
            }

            // 媒体源类型 + 当前状态微标
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = SpatialPalette.PillShape,
                    color = SpatialPalette.SecondaryButtonBg,
                    border = BorderStroke(0.75.dp, SpatialPalette.GlassBorder)
                ) {
                    Text(
                        text = typeLabel,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = SpatialPalette.TextPrimary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.5.dp)
                    )
                }
                Surface(
                    shape = SpatialPalette.PillShape,
                    color = if (isConnecting) {
                        SpatialPalette.ActiveNavGlassBg
                    } else {
                        SpatialPalette.DangerRose.copy(alpha = 0.15f)
                    },
                    border = BorderStroke(
                        0.75.dp,
                        if (isConnecting) SpatialPalette.GlassBorder else SpatialPalette.DangerRose.copy(alpha = 0.55f)
                    )
                ) {
                    Text(
                        text = if (isConnecting) "正在连接" else "连接失败",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isConnecting) SpatialPalette.TextPrimary else SpatialPalette.DangerRose,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.5.dp)
                    )
                }
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = if (isConnecting) {
                        "正在连接「${server.name}」..."
                    } else {
                        "无法连接到「${server.name}」"
                    },
                    style = MaterialTheme.typography.headlineLarge,
                    color = SpatialPalette.TextPrimary,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (isConnecting) {
                        "正在验证服务器连通性并加载媒体库目录，请稍候。"
                    } else {
                        resolvedError
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    color = SpatialPalette.TextSecondary,
                    textAlign = TextAlign.Center,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isConnecting) {
                    SpatialSecondaryGlassButton(
                        text = "打开设置",
                        icon = Icons.Rounded.Settings,
                        height = 50.dp,
                        horizontalPadding = 24.dp,
                        onClick = onOpenSettings
                    )
                } else {
                    SpatialPrimaryButton(
                        text = "重新连接",
                        icon = Icons.Rounded.Refresh,
                        height = 50.dp,
                        horizontalPadding = 28.dp,
                        onClick = onRetryConnection
                    )
                    SpatialSecondaryGlassButton(
                        text = "检查配置",
                        icon = Icons.Rounded.Settings,
                        height = 50.dp,
                        horizontalPadding = 22.dp,
                        onClick = onOpenSettings
                    )
                }
            }
        }
    }
}

/**
 * 离线缓存模式下顶部连通性告警条：明确告知当前仅显示本地缓存并提供一键「重试连接」。
 */
@Composable
private fun CachedOfflineConnectionBanner(
    serverName: String,
    errorMessage: String?,
    onRetryConnection: () -> Unit,
    modifier: Modifier = Modifier
) {
    val reason = errorMessage?.takeIf { it.isNotBlank() } ?: "服务器无响应，请检查地址与网络"
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = SpatialPalette.PillShape,
        color = SpatialPalette.DangerRose.copy(alpha = 0.14f),
        border = BorderStroke(0.95.dp, SpatialPalette.DangerRose.copy(alpha = 0.55f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.CloudOff,
                contentDescription = "连接失败",
                tint = SpatialPalette.DangerRose,
                modifier = Modifier.size(17.dp)
            )
            Text(
                text = "当前展示本地缓存 · 连接「$serverName」失败：$reason",
                fontSize = 13.5.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Medium,
                color = SpatialPalette.TextPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            SpatialSecondaryGlassButton(
                text = "重试连接",
                icon = Icons.Rounded.Refresh,
                height = 34.dp,
                horizontalPadding = 14.dp,
                containerColor = SpatialPalette.DangerRose.copy(alpha = 0.20f),
                hoverContainerColor = SpatialPalette.DangerRose.copy(alpha = 0.34f),
                onClick = onRetryConnection
            )
        }
    }
}

/**
 * 后台校验/切服期间顶部轻盈进度胶囊：让用户在已有缓存的画面上也能瞬间看到“正在连接「XXX」...”。
 */
@Composable
private fun ConnectingServerBanner(
    serverName: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = SpatialPalette.PillShape,
        color = SpatialPalette.ElevatedGlass,
        border = BorderStroke(0.95.dp, SpatialPalette.GlassRimBrush)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(15.dp),
                strokeWidth = 2.dp,
                color = SpatialPalette.TextPrimary
            )
            Text(
                text = "正在连接「$serverName」并验证最新媒体库状态...",
                fontSize = 13.5.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Medium,
                color = SpatialPalette.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun CatalogBrowserView(
    state: CinemaUiState,
    isWebDavSource: Boolean,
    isForeground: Boolean,
    onUpdateSearch: (String) -> Unit,
    onUpdateSort: (MediaSortBy) -> Unit,
    onToggleSortDirection: () -> Unit,
    onUpdateSortDirection: (SortDirection) -> Unit,
    onToggleVoiceSearch: () -> Unit,
    onFinishVoiceSearch: () -> Unit,
    onCancelVoiceSearch: () -> Unit,
    voiceAudioLevelProvider: () -> Float,
    onRefreshLibrary: () -> Unit,
    onLoadMore: () -> Unit,
    onSaveScrollPosition: (routeKey: String, index: Int, offset: Int) -> Unit,
    getSavedScrollAnchor: (String) -> ScrollAnchor?,
    onRetryConnection: () -> Unit,
    onOpenItem: (MediaItem) -> Unit,
    onPlayItem: (MediaItem) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenWebDavBrowser: () -> Unit,
    onOpenWebDavShortcut: (String) -> Unit,
    onDismissStatus: () -> Unit,
    onSelectLibrary: (String) -> Unit,
    onSelectMovies: () -> Unit,
    onSelectShows: () -> Unit,
    onRefreshHomeRandomPicks: () -> Unit,
    onSelectLibraryViewMode: (LibraryViewMode) -> Unit,
    onSelectWebDavCategoryFilter: (WebDavLibraryCategory) -> Unit,
    onSelectWebDavGenreFilter: (String?) -> Unit,
    onOpenEmbyFolder: (MediaItem) -> Unit,
    onNavigateEmbyFolderCrumb: (Int) -> Unit,
    onNavigateEmbyFolderUp: () -> Unit,
    onShuffleLibrary: () -> Unit,
    onUpdateEmbyPosterAspect: (PosterCardAspect) -> Unit,
    onInspectScrapeDetails: () -> Unit,
    onCancelActiveTask: () -> Unit
) {
    val activeLibrary = state.libraries.firstOrNull { it.id == state.selectedLibraryId }
    val isSearching = state.searchQuery.isNotBlank()
    val isHomeShelvesView = state.destination is AppDestination.Home && !isSearching
    val isMoviesView = state.destination is AppDestination.Movies && !isSearching
    val isShowsView = state.destination is AppDestination.Shows && !isSearching
    val isInLibraryView = state.destination is AppDestination.Library
    val isTypedOrLibraryView = isMoviesView || isShowsView || isInLibraryView
    val isEmbyLibraryView = !isWebDavSource && isInLibraryView
    val isEmbyFoldersView = isEmbyLibraryView && state.libraryViewMode == LibraryViewMode.FOLDERS && !isSearching
    val isEmbyEpisodesView = isEmbyLibraryView && state.libraryViewMode == LibraryViewMode.EPISODES && !isSearching
    val canShowFilterBar = isTypedOrLibraryView && !isEmbyFoldersView && !isEmbyEpisodesView && state.items.isNotEmpty()
    val effectivePosterAspect = if (!isWebDavSource) state.embyPosterAspect else PosterCardAspect.PORTRAIT
    val posterCardSpan = effectivePosterAspect.gridSpanOf24

    var sortTrayExpanded by remember(state.destination, state.activeServer?.id) { mutableStateOf(false) }

    val topBarTitle = when {
        isSearching -> "搜索结果"
        isHomeShelvesView -> "首页"
        isMoviesView -> "电影"
        isShowsView -> "剧集"
        else -> activeLibrary?.name ?: "我的影库"
    }
    val filteredItems = remember(
        canShowFilterBar,
        isSearching,
        state.items,
        state.webDavCategoryFilter,
        state.webDavGenreFilter
    ) {
        if (canShowFilterBar && !isSearching) {
            WebDavLibraryFilterPolicy.filterItems(
                items = state.items,
                category = state.webDavCategoryFilter,
                genre = state.webDavGenreFilter
            )
        } else {
            state.items
        }
    }
    val isCatalogFiltered = canShowFilterBar && !isSearching &&
        (state.webDavCategoryFilter != WebDavLibraryCategory.ALL || !state.webDavGenreFilter.isNullOrBlank())
    val displayedItems = if (canShowFilterBar && !isSearching) filteredItems else state.items
    val catalogCategoryCounts = remember(canShowFilterBar, state.items) {
        if (canShowFilterBar) WebDavLibraryFilterPolicy.computeCategoryCounts(state.items) else emptyMap()
    }
    val catalogTopGenres = remember(canShowFilterBar, state.items) {
        if (canShowFilterBar) WebDavLibraryFilterPolicy.extractTopGenres(state.items, maxGenres = 12) else emptyList()
    }
    val allowedCategories = remember(state.destination) {
        when (state.destination) {
            AppDestination.Movies -> listOf(
                WebDavLibraryCategory.ALL,
                WebDavLibraryCategory.VR_3D,
                WebDavLibraryCategory.UNWATCHED,
                WebDavLibraryCategory.WATCHED
            )
            AppDestination.Shows -> listOf(
                WebDavLibraryCategory.ALL,
                WebDavLibraryCategory.UNWATCHED,
                WebDavLibraryCategory.WATCHED
            )
            else -> WebDavLibraryCategory.entries
        }
    }
    val displayTotalCount = when {
        isCatalogFiltered -> displayedItems.size
        state.totalItemsCount > 0 -> state.totalItemsCount
        else -> displayedItems.size
    }
    val countBadgeText = when {
        isHomeShelvesView && state.libraries.isNotEmpty() -> {
            val realLibCount = state.libraries.count { !it.collectionType.equals("all", ignoreCase = true) }
            if (realLibCount > 0) "$realLibCount 个媒体库" else "$displayTotalCount 部"
        }
        isEmbyEpisodesView -> "$displayTotalCount 集"
        isEmbyFoldersView -> "${state.items.size} 项"
        else -> "$displayTotalCount 部"
    }

    val catalogRouteKey = when (val dest = state.destination) {
        AppDestination.Home -> AppDestination.Home.routeKey()
        AppDestination.Movies -> AppDestination.Movies.routeKey()
        AppDestination.Shows -> AppDestination.Shows.routeKey()
        is AppDestination.Library -> {
            if (!isWebDavSource && state.libraryViewMode != LibraryViewMode.ALL) {
                val folderSuffix = state.embyFolderStack.lastOrNull()?.id.orEmpty()
                "${dest.routeKey()}:${state.libraryViewMode.name}:$folderSuffix"
            } else {
                dest.routeKey()
            }
        }
        AppDestination.WebDavFiles -> state.selectedLibraryId
            ?.let { AppDestination.Library(it).routeKey() }
            ?: AppDestination.Home.routeKey()
    }
    val storageKey = CinemaUiState.scrollPositionKey(state.activeServer?.id, catalogRouteKey)
    val gridStateKey = if (isSearching) "$storageKey:search" else storageKey
    val latestGetSavedScrollAnchor by rememberUpdatedState(getSavedScrollAnchor)

    val initialAnchor = remember(gridStateKey) {
        if (isSearching) null else latestGetSavedScrollAnchor(storageKey)
    }
    val gridState = remember(gridStateKey) {
        LazyGridState(
            firstVisibleItemIndex = initialAnchor?.firstVisibleItemIndex ?: 0,
            firstVisibleItemScrollOffset = initialAnchor?.firstVisibleItemScrollOffset ?: 0
        )
    }
    var userHasScrolled by remember(gridStateKey) {
        mutableStateOf(
            (initialAnchor?.firstVisibleItemIndex ?: 0) > 0 ||
                (initialAnchor?.firstVisibleItemScrollOffset ?: 0) > 0
        )
    }
    val coroutineScope = rememberCoroutineScope()
    val showScrollToTop by remember(gridState) {
        derivedStateOf {
            gridState.firstVisibleItemIndex > 0 || gridState.firstVisibleItemScrollOffset > 280
        }
    }

    var restoredAnchorForKey by remember(gridStateKey) { mutableStateOf(false) }
    val hasAnyHomeShelves = state.homeRandomPicks.isNotEmpty() ||
        (isWebDavSource && (state.homeLatestMovies.isNotEmpty() || state.homeLatestShows.isNotEmpty())) ||
        (!isWebDavSource && state.latestShelves.any { it.items.isNotEmpty() })
    val hasAnyHomeContent = hasAnyHomeShelves || state.continueWatching.isNotEmpty()
    LaunchedEffect(gridStateKey, state.items.size, hasAnyHomeContent) {
        val hasContent = state.items.isNotEmpty() || hasAnyHomeContent
        if (!isSearching && !restoredAnchorForKey && hasContent) {
            val saved = latestGetSavedScrollAnchor(storageKey)
            if (saved != null &&
                saved.firstVisibleItemIndex > 0 &&
                gridState.firstVisibleItemIndex == 0 &&
                gridState.firstVisibleItemScrollOffset == 0
            ) {
                userHasScrolled = true
                gridState.scrollToItem(
                    index = saved.firstVisibleItemIndex,
                    scrollOffset = saved.firstVisibleItemScrollOffset
                )
            }
            restoredAnchorForKey = true
        }
    }

    // 防止 Emby / WebDAV 首页上方栏目（Hero / 继续观看 / 随机推荐）随加载流式插入时，
    // Compose LazyVerticalGrid 因追踪原有首项 key 自动将页面滚到中部或底部而非停在顶部！
    // 一旦用户主动滚动或恢复历史滚动锚点（userHasScrolled = true），立即退出协程不再逐像素收集。
    LaunchedEffect(gridStateKey, gridState, userHasScrolled) {
        if (userHasScrolled) return@LaunchedEffect
        snapshotFlow {
            if (gridState.isScrollInProgress) {
                -1L
            } else {
                (gridState.firstVisibleItemIndex.toLong() shl 32) or
                    (gridState.firstVisibleItemScrollOffset.toLong() and 0xFFFFFFFFL)
            }
        }
            .distinctUntilChanged()
            .collect { packed ->
                if (packed == -1L) {
                    userHasScrolled = true
                } else if (packed != 0L && !userHasScrolled) {
                    gridState.scrollToItem(0, 0)
                }
            }
    }

    val latestIsForeground by rememberUpdatedState(isForeground)
    val latestIsSearching by rememberUpdatedState(isSearching)
    val latestHasContent by rememberUpdatedState(state.items.isNotEmpty() || hasAnyHomeContent)
    val latestUserHasScrolled by rememberUpdatedState(userHasScrolled)
    val latestOnSaveScroll by rememberUpdatedState(onSaveScrollPosition)
    val latestHasMore by rememberUpdatedState(state.hasMoreItems && !isHomeShelvesView)
    val latestIsLoadingMore by rememberUpdatedState(state.isLoadingMore)
    val latestIsLoading by rememberUpdatedState(state.isLoading)
    val latestOnLoadMore by rememberUpdatedState(onLoadMore)
    val latestPrefetchThreshold by rememberUpdatedState(
        if (isEmbyEpisodesView) 3 else LOAD_MORE_PREFETCH_THRESHOLD
    )

    LaunchedEffect(gridStateKey, gridState) {
        snapshotFlow { gridState.isScrollInProgress }
            .distinctUntilChanged()
            .collect { inProgress ->
                if (!inProgress &&
                    latestIsForeground &&
                    !latestIsSearching &&
                    latestHasContent &&
                    latestUserHasScrolled &&
                    gridState.layoutInfo.totalItemsCount > 0
                ) {
                    latestOnSaveScroll(
                        catalogRouteKey,
                        gridState.firstVisibleItemIndex,
                        gridState.firstVisibleItemScrollOffset
                    )
                }
            }
    }

    DisposableEffect(gridStateKey, gridState) {
        onDispose {
            if (!latestIsSearching &&
                latestHasContent &&
                latestUserHasScrolled &&
                gridState.layoutInfo.totalItemsCount > 0
            ) {
                latestOnSaveScroll(
                    catalogRouteKey,
                    gridState.firstVisibleItemIndex,
                    gridState.firstVisibleItemScrollOffset
                )
            }
        }
    }

    LaunchedEffect(gridStateKey, gridState) {
        snapshotFlow {
            val info = gridState.layoutInfo
            val total = info.totalItemsCount
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            (lastVisible.toLong() shl 32) or (total.toLong() and 0xFFFFFFFFL)
        }
            .distinctUntilChanged()
            .collect { packed ->
                val lastVisible = (packed shr 32).toInt()
                val total = packed.toInt()
                if (latestIsForeground &&
                    total > 0 &&
                    lastVisible >= total - latestPrefetchThreshold &&
                    latestHasMore &&
                    !latestIsLoadingMore &&
                    !latestIsLoading
                ) {
                    latestOnLoadMore()
                }
            }
    }

    val heroCandidates = remember(
        isHomeShelvesView,
        isWebDavSource,
        state.continueWatching,
        state.homeLatestMovies,
        state.homeLatestShows,
        state.homeRandomPicks,
        state.latestShelves,
        state.items
    ) {
        buildList {
            val seen = HashSet<String>()
            if (isHomeShelvesView) {
                state.continueWatching.firstOrNull()?.let { cw ->
                    if (seen.add(cw.id)) add(cw)
                }
            }
            val combinedPool = buildList {
                if (isHomeShelvesView) {
                    if (isWebDavSource) {
                        addAll(state.homeLatestMovies)
                        addAll(state.homeLatestShows)
                    }
                    addAll(state.homeRandomPicks)
                    if (!isWebDavSource) {
                        state.latestShelves.forEach { addAll(it.items) }
                    }
                }
                addAll(state.items)
            }
                .filterNot { it.isFolder || it.type == MediaType.FOLDER }
                .sortedWith(
                    compareByDescending<MediaItem> { !it.backdropImageUrl.isNullOrBlank() }
                        .thenByDescending { it.rating ?: 0f }
                )
            for (candidate in combinedPool) {
                if (size >= 5) break
                if (seen.add(candidate.id)) add(candidate)
            }
        }
    }

    val activeScrapeProgress = state.scrapeProgress?.takeIf { progress ->
        progress.phase != ScrapePhase.IDLE &&
            progress.phase != ScrapePhase.COMPLETED &&
            progress.phase != ScrapePhase.FAILED
    }
    val effectiveTaskBanner: LibraryTaskBanner? = state.activeTaskBanner
        ?: activeScrapeProgress?.let { progress ->
            LibraryTaskBanner(
                title = progress.statusMessage.ifBlank { "正在智能刮削媒体库" },
                detail = if (progress.totalCount > 0) {
                    "已匹配 ${progress.matchedCount}/${progress.totalCount}"
                } else {
                    ""
                },
                fraction = if (progress.totalCount > 0) progress.fraction else null,
                isActive = true,
                canCancel = true,
                canInspectDetails = true
            )
        }

    val nonEmptyLatestShelves = remember(state.latestShelves) {
        state.latestShelves.filter { it.items.isNotEmpty() }
    }
    val webDavStarredDirs = remember(isWebDavSource, isHomeShelvesView, state.libraries) {
        if (isWebDavSource && isHomeShelvesView) {
            state.libraries.filterNot { it.collectionType.equals("all", ignoreCase = true) }
        } else {
            emptyList()
        }
    }
    val webDavPinnedShortcuts = remember(isWebDavSource, isHomeShelvesView, state.activeServer?.pinnedDirs) {
        if (isWebDavSource && isHomeShelvesView) {
            WebDavPinnedShortcutPolicy.normalizePinnedDirs(state.activeServer?.pinnedDirs.orEmpty())
        } else {
            emptyList()
        }
    }
    val embyEpisodeRows = remember(displayedItems, isEmbyEpisodesView) {
        if (isEmbyEpisodesView) displayedItems.chunked(EMBY_EPISODE_GRID_COLUMNS) else emptyList()
    }
    val isCatalogLoading = state.isLoading ||
        state.isTestingServer ||
        state.serverConnectionStatus == ServerConnectionStatus.CONNECTING ||
        (isHomeShelvesView && state.isHomeShelvesLoading) ||
        effectiveTaskBanner?.isActive == true
    val isVoiceConfigured = state.volcAsrAccessToken.isNotBlank()
    val showSortControl = !isHomeShelvesView
    val showHeroSpotlight = !isSearching &&
        !isEmbyFoldersView &&
        !isEmbyEpisodesView &&
        !isCatalogFiltered &&
        heroCandidates.isNotEmpty()

    val showFixedFolderBack = isEmbyFoldersView && state.embyFolderStack.isNotEmpty()

    Box(modifier = Modifier.fillMaxSize()) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 36.dp, vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 极简编辑感顶栏：大胆标题 + 磨砂搜索胶囊 + 豆包流式语音麦克风 + 排序/正倒序胶囊
        CatalogEditorialTopBar(
            libraryName = topBarTitle,
            countBadgeText = countBadgeText,
            reserveFixedBackSpace = showFixedFolderBack,
            isWebDavSource = isWebDavSource,
            showShuffleButton = !isSearching && (isTypedOrLibraryView || (isHomeShelvesView && state.libraries.isNotEmpty())),
            showSortControl = showSortControl,
            sortTrayExpanded = sortTrayExpanded,
            isBusy = (state.isLoading && state.items.isNotEmpty()) || effectiveTaskBanner?.isActive == true,
            activeTaskBanner = effectiveTaskBanner,
            isSearchInteractive = isForeground,
            searchQuery = state.searchQuery,
            sortBy = state.sortBy,
            sortDirection = state.sortDirection,
            voiceSearch = state.voiceSearch,
            isVoiceConfigured = isVoiceConfigured,
            onToggleSortTray = { sortTrayExpanded = !sortTrayExpanded },
            onToggleSortDirection = onToggleSortDirection,
            onToggleVoiceSearch = onToggleVoiceSearch,
            onShuffleLibrary = onShuffleLibrary,
            onUpdateSearch = onUpdateSearch,
            onOpenWebDavBrowser = onOpenWebDavBrowser,
            onRefreshLibrary = onRefreshLibrary,
            onInspectScrapeDetails = onInspectScrapeDetails
        )

        // 豆包流式中文语音搜索实时波纹条（纯 Compose 树内动画）
        AnimatedVisibility(
            visible = state.voiceSearch.isActive || !state.voiceSearch.errorMessage.isNullOrBlank(),
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            VoiceSearchLiveBanner(
                voiceSearch = state.voiceSearch,
                voiceAudioLevelProvider = voiceAudioLevelProvider,
                isVoiceConfigured = isVoiceConfigured,
                onFinish = onFinishVoiceSearch,
                onCancel = onCancelVoiceSearch,
                onOpenSettings = onOpenSettings
            )
        }

        // 展开式排序与正序/倒序托盘（点选任意排序维度或方向均保持展开不误收起，仅主动点击收起或再点排序键时关闭）
        AnimatedVisibility(
            visible = sortTrayExpanded && showSortControl,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = SpatialPalette.PillShape,
                        color = SpatialPalette.SegmentedTrackBg,
                        border = BorderStroke(0.9.dp, SpatialPalette.GlassRimBrush)
                    ) {
                        Row(
                            modifier = Modifier.padding(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            MediaSortBy.entries.forEach { option ->
                                ToolbarSegmentPill(
                                    label = sortByLabel(option),
                                    selected = state.sortBy == option,
                                    onClick = { onUpdateSort(option) }
                                )
                            }
                        }
                    }

                    if (state.sortBy == MediaSortBy.RANDOM) {
                        SpatialSecondaryGlassButton(
                            text = "重新洗牌",
                            icon = Icons.Rounded.Refresh,
                            height = 40.dp,
                            horizontalPadding = 16.dp,
                            onClick = { onUpdateSort(MediaSortBy.RANDOM) }
                        )
                    } else {
                        Surface(
                            shape = SpatialPalette.PillShape,
                            color = SpatialPalette.SegmentedTrackBg,
                            border = BorderStroke(0.9.dp, SpatialPalette.GlassRimBrush)
                        ) {
                            Row(
                                modifier = Modifier.padding(4.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                ToolbarSegmentPill(
                                    label = "↓ 倒序",
                                    selected = state.sortDirection == SortDirection.DESCENDING,
                                    onClick = { onUpdateSortDirection(SortDirection.DESCENDING) }
                                )
                                ToolbarSegmentPill(
                                    label = "↑ 正序",
                                    selected = state.sortDirection == SortDirection.ASCENDING,
                                    onClick = { onUpdateSortDirection(SortDirection.ASCENDING) }
                                )
                            }
                        }
                    }

                    val handMode = LocalHandTrackingActive.current
                    SpatialSecondaryGlassButton(
                        text = "收起",
                        icon = Icons.Rounded.Close,
                        height = if (handMode) 52.dp else 40.dp,
                        horizontalPadding = if (handMode) 22.dp else 14.dp,
                        onClick = { sortTrayExpanded = false }
                    )
                }
            }
        }

        // Emby 库内轻盈视图分段胶囊（全部 | 剧集 | 单集 | 目录）+ 海报样式切换（纵向 | 横版 | 方形）
        if (isEmbyLibraryView && !isSearching) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    shape = SpatialPalette.PillShape,
                    color = SpatialPalette.SegmentedTrackBg,
                    border = BorderStroke(0.9.dp, SpatialPalette.GlassRimBrush)
                ) {
                    Row(
                        modifier = Modifier.padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ToolbarSegmentPill(
                            label = "全部",
                            selected = state.libraryViewMode == LibraryViewMode.ALL,
                            onClick = { onSelectLibraryViewMode(LibraryViewMode.ALL) }
                        )
                        ToolbarSegmentPill(
                            label = "剧集",
                            selected = state.libraryViewMode == LibraryViewMode.SERIES,
                            onClick = { onSelectLibraryViewMode(LibraryViewMode.SERIES) }
                        )
                        ToolbarSegmentPill(
                            label = "单集",
                            selected = state.libraryViewMode == LibraryViewMode.EPISODES,
                            onClick = { onSelectLibraryViewMode(LibraryViewMode.EPISODES) }
                        )
                        ToolbarSegmentPill(
                            label = "目录",
                            selected = state.libraryViewMode == LibraryViewMode.FOLDERS,
                            onClick = { onSelectLibraryViewMode(LibraryViewMode.FOLDERS) }
                        )
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                if (!isEmbyEpisodesView) {
                    EmbyPosterAspectSegmentedControl(
                        selectedAspect = state.embyPosterAspect,
                        onSelectAspect = onUpdateEmbyPosterAspect
                    )
                }
            }
        } else if (!isWebDavSource) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End
            ) {
                EmbyPosterAspectSegmentedControl(
                    selectedAspect = state.embyPosterAspect,
                    onSelectAspect = onUpdateEmbyPosterAspect
                )
            }
        }

        // Emby 目录模式面包屑路径条
        if (isEmbyFoldersView) {
            EmbyFolderBreadcrumbBar(
                rootName = activeLibrary?.name ?: "库根目录",
                crumbs = state.embyFolderStack,
                onNavigateUp = onNavigateEmbyFolderUp,
                onSelectCrumb = onNavigateEmbyFolderCrumb
            )
        }

        // 后台扫描 / 刮削任务横幅（非 WebDAV 或用户需要停止/查看明细时展示）
        if (effectiveTaskBanner != null) {
            LibraryTaskProgressBanner(
                banner = effectiveTaskBanner,
                onInspectDetails = onInspectScrapeDetails,
                onCancel = onCancelActiveTask
            )
        }

        val failedActiveServer = state.activeServer?.takeIf {
            state.serverConnectionStatus == ServerConnectionStatus.FAILED
        }
        val connectingActiveServer = state.activeServer?.takeIf {
            state.serverConnectionStatus == ServerConnectionStatus.CONNECTING || state.isTestingServer
        }
        if (connectingActiveServer != null) {
            ConnectingServerBanner(serverName = connectingActiveServer.name)
        } else if (failedActiveServer != null) {
            CachedOfflineConnectionBanner(
                serverName = failedActiveServer.name,
                errorMessage = state.serverConnectionError,
                onRetryConnection = onRetryConnection
            )
        }

        val isRedundantConnectingNotice = connectingActiveServer != null && (
            state.statusMessage?.startsWith("正在连接") == true ||
                state.statusMessage?.startsWith("正在切换") == true ||
                state.statusMessage?.startsWith("正在重新连接") == true
            )
        if (!state.statusMessage.isNullOrBlank() &&
            !isRedundantConnectingNotice &&
            (failedActiveServer == null || state.statusMessage != state.serverConnectionError)
        ) {
            SpatialStatusBanner(
                message = state.statusMessage,
                onDismiss = onDismissStatus
            )
        }

        // 主内容画廊
        Box(modifier = Modifier.weight(1f)) {
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Fixed(POSTER_GRID_COLUMNS),
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(15.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
                contentPadding = PaddingValues(top = 6.dp, bottom = 36.dp)
            ) {
                // 1. 全幅电影级 Hero 聚光灯（`28.dp` 圆角）
                if (showHeroSpotlight) {
                    item(
                        span = { GridItemSpan(POSTER_GRID_COLUMNS) },
                        key = "hero_featured_banner",
                        contentType = "hero_banner"
                    ) {
                        HeroFeaturedBanner(
                            candidates = heroCandidates,
                            continueWatchingIds = remember(state.continueWatching) {
                                state.continueWatching.map { it.id }.toSet()
                            },
                            onPlayItem = onPlayItem,
                            onOpenItem = onOpenItem
                        )
                    }
                }

                // 2. 「继续观看」横向 16:9 悬浮卡片流
                if (isHomeShelvesView && state.continueWatching.isNotEmpty()) {
                    item(
                        span = { GridItemSpan(POSTER_GRID_COLUMNS) },
                        key = "continue_watching_section",
                        contentType = "continue_watching_strip"
                    ) {
                        ContinueWatchingStrip(
                            items = state.continueWatching,
                            onPlayItem = onPlayItem,
                            onOpenItem = onOpenItem
                        )
                    }
                }

                // 3. 首页书架：
                //    - WebDAV：随机推荐 + 最新电影 + 最新剧集 + 收藏目录；
                //    - Emby：随机推荐 + 我的媒体库 + 按媒体库分栏的最新内容（不重复展示全局「最新电影 / 最新剧集」）。
                if (isHomeShelvesView) {
                    if (state.homeRandomPicks.isNotEmpty()) {
                        item(
                            span = { GridItemSpan(POSTER_GRID_COLUMNS) },
                            key = "home_random_picks",
                            contentType = "poster_shelf_strip"
                        ) {
                            HomePosterShelfStrip(
                                title = "随机推荐",
                                items = state.homeRandomPicks,
                                posterAspect = effectivePosterAspect,
                                onOpenItem = onOpenItem,
                                actionLabel = "换一批",
                                actionIcon = Icons.Rounded.Shuffle,
                                onActionClick = onRefreshHomeRandomPicks
                            )
                        }
                    }

                    if (isWebDavSource && state.homeLatestMovies.isNotEmpty()) {
                        item(
                            span = { GridItemSpan(POSTER_GRID_COLUMNS) },
                            key = "home_latest_movies",
                            contentType = "poster_shelf_strip"
                        ) {
                            HomePosterShelfStrip(
                                title = "最新电影",
                                items = state.homeLatestMovies,
                                posterAspect = effectivePosterAspect,
                                onOpenItem = onOpenItem,
                                actionLabel = "查看全部",
                                onActionClick = onSelectMovies
                            )
                        }
                    }

                    if (isWebDavSource && state.homeLatestShows.isNotEmpty()) {
                        item(
                            span = { GridItemSpan(POSTER_GRID_COLUMNS) },
                            key = "home_latest_shows",
                            contentType = "poster_shelf_strip"
                        ) {
                            HomePosterShelfStrip(
                                title = "最新剧集",
                                items = state.homeLatestShows,
                                posterAspect = effectivePosterAspect,
                                onOpenItem = onOpenItem,
                                actionLabel = "查看全部",
                                onActionClick = onSelectShows
                            )
                        }
                    }

                    if (isWebDavSource) {
                        if (webDavStarredDirs.isNotEmpty() || webDavPinnedShortcuts.isNotEmpty()) {
                            item(
                                span = { GridItemSpan(POSTER_GRID_COLUMNS) },
                                key = "webdav_home_favorites_strip",
                                contentType = "webdav_favorites_strip"
                            ) {
                                WebDavFavoritesAndShortcutsStrip(
                                    starredLibraries = webDavStarredDirs,
                                    pinnedDirs = webDavPinnedShortcuts,
                                    onSelectLibrary = onSelectLibrary,
                                    onOpenPinnedShortcut = onOpenWebDavShortcut
                                )
                            }
                        }

                        if (!hasAnyHomeContent && state.items.isNotEmpty()) {
                            item(
                                span = { GridItemSpan(POSTER_GRID_COLUMNS) },
                                key = "webdav_home_fallback_heading",
                                contentType = "section_header"
                            ) {
                                SectionHeadingRow(
                                    title = "全部影片",
                                    countText = "$displayTotalCount 部"
                                )
                            }
                            items(
                                items = state.items,
                                key = { it.id },
                                span = { GridItemSpan(posterCardSpan) },
                                contentType = { "poster_card" }
                            ) { item ->
                                CinemaPosterCard(
                                    item = item,
                                    posterAspect = effectivePosterAspect,
                                    onClick = { onOpenItem(item) }
                                )
                            }
                        } else if (!hasAnyHomeContent && state.items.isEmpty() && isCatalogLoading) {
                            item(
                                span = { GridItemSpan(POSTER_GRID_COLUMNS) },
                                key = "loading_webdav_home",
                                contentType = "loading_notice"
                            ) {
                                CatalogLoadingNoticeCard(
                                    title = if (effectiveTaskBanner?.isActive == true) {
                                        "正在扫描并载入影库..."
                                    } else {
                                        "正在载入影库首页..."
                                    },
                                    subtitle = "首次载入完成后会自动保存首页快照，下次打开将直接秒显"
                                )
                            }
                        } else if (!hasAnyHomeContent && !isCatalogLoading && state.items.isEmpty()) {
                            item(
                                span = { GridItemSpan(POSTER_GRID_COLUMNS) },
                                key = "empty_webdav_home",
                                contentType = "empty_state"
                            ) {
                                EmptyCatalogNoticeCard(
                                    isWebDavSource = true,
                                    hasLibraries = state.libraries.isNotEmpty(),
                                    hasSearchQuery = false,
                                    isFolderView = false,
                                    onClearSearch = { onUpdateSearch("") },
                                    onOpenWebDavBrowser = onOpenWebDavBrowser,
                                    onOpenSettings = onOpenSettings
                                )
                            }
                        }
                    } else {
                        if (state.libraries.isNotEmpty()) {
                            item(
                                span = { GridItemSpan(POSTER_GRID_COLUMNS) },
                                key = "emby_my_libraries_strip",
                                contentType = "emby_libraries_strip"
                            ) {
                                EmbyMyLibrariesStrip(
                                    libraries = state.libraries,
                                    onSelectLibrary = onSelectLibrary
                                )
                            }
                        }

                        if (nonEmptyLatestShelves.isNotEmpty()) {
                            nonEmptyLatestShelves.forEach { shelf ->
                                item(
                                    span = { GridItemSpan(POSTER_GRID_COLUMNS) },
                                    key = "emby_latest_shelf_${shelf.library.id}",
                                    contentType = "emby_latest_shelf_strip"
                                ) {
                                    EmbyLatestShelfStrip(
                                        shelf = shelf,
                                        posterAspect = effectivePosterAspect,
                                        onOpenItem = onOpenItem,
                                        onViewAll = { onSelectLibrary(shelf.library.id) }
                                    )
                                }
                            }
                        } else if (isCatalogLoading && state.libraries.isNotEmpty()) {
                            item(
                                span = { GridItemSpan(POSTER_GRID_COLUMNS) },
                                key = "loading_emby_home_shelves",
                                contentType = "loading_notice"
                            ) {
                                CatalogLoadingNoticeCard(
                                    title = "正在载入各媒体库最新内容...",
                                    subtitle = "载入完成后会自动记忆首页状态，下次打开直接呈现"
                                )
                            }
                        } else if (!hasAnyHomeContent && state.items.isNotEmpty()) {
                            item(
                                span = { GridItemSpan(POSTER_GRID_COLUMNS) },
                                key = "home_fallback_heading",
                                contentType = "section_header"
                            ) {
                                SectionHeadingRow(
                                    title = activeLibrary?.name ?: "精选片库",
                                    countText = "$displayTotalCount 部"
                                )
                            }
                            items(
                                items = state.items,
                                key = { it.id },
                                span = { GridItemSpan(posterCardSpan) },
                                contentType = { "poster_card" }
                            ) { item ->
                                CinemaPosterCard(
                                    item = item,
                                    posterAspect = effectivePosterAspect,
                                    onClick = { onOpenItem(item) }
                                )
                            }
                        } else if (!hasAnyHomeContent && !isCatalogLoading && state.libraries.isEmpty()) {
                            item(
                                span = { GridItemSpan(POSTER_GRID_COLUMNS) },
                                key = "empty_emby_home",
                                contentType = "empty_state"
                            ) {
                                EmptyCatalogNoticeCard(
                                    isWebDavSource = false,
                                    hasLibraries = false,
                                    hasSearchQuery = false,
                                    isFolderView = false,
                                    onClearSearch = { onUpdateSearch("") },
                                    onOpenWebDavBrowser = onOpenWebDavBrowser,
                                    onOpenSettings = onOpenSettings
                                )
                            }
                        }
                    }
                } else {
                    // 统一页面内分类（全部 / 电影 / 剧集 / 3D VR / 未观看 / 已观看）与动态类型筛选胶囊
                    if (canShowFilterBar) {
                        item(
                            span = { GridItemSpan(POSTER_GRID_COLUMNS) },
                            key = "catalog_filter_bar",
                            contentType = "filter_bar"
                        ) {
                            WebDavCatalogFilterBar(
                                allowedCategories = allowedCategories,
                                selectedCategory = state.webDavCategoryFilter,
                                categoryCounts = catalogCategoryCounts,
                                topGenres = catalogTopGenres,
                                selectedGenre = state.webDavGenreFilter,
                                onSelectCategory = onSelectWebDavCategoryFilter,
                                onSelectGenre = onSelectWebDavGenreFilter
                            )
                        }
                    }

                    if (showHeroSpotlight &&
                        !isEmbyFoldersView &&
                        !isEmbyEpisodesView &&
                        displayedItems.isNotEmpty()
                    ) {
                        item(
                            span = { GridItemSpan(POSTER_GRID_COLUMNS) },
                            key = "library_heading",
                            contentType = "section_header"
                        ) {
                            val sectionLabel = when {
                                !state.webDavGenreFilter.isNullOrBlank() ->
                                    "$topBarTitle · ${state.webDavGenreFilter}"
                                state.webDavCategoryFilter != WebDavLibraryCategory.ALL ->
                                    "$topBarTitle · ${webDavCategoryLabel(state.webDavCategoryFilter)}"
                                isMoviesView -> "全部电影"
                                isShowsView -> "全部剧集"
                                else -> "全部片库"
                            }
                            SectionHeadingRow(
                                title = sectionLabel,
                                countText = "$displayTotalCount 部"
                            )
                        }
                    }

                    if (displayedItems.isEmpty() && !isCatalogLoading) {
                        item(
                            span = { GridItemSpan(POSTER_GRID_COLUMNS) },
                            key = "empty_catalog_state",
                            contentType = if (isCatalogFiltered) "filtered_empty_state" else "empty_state"
                        ) {
                            if (isCatalogFiltered) {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(22.dp),
                                    color = SpatialPalette.ElevatedGlass,
                                    border = BorderStroke(0.9.dp, SpatialPalette.GlassRimBrush)
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 24.dp, vertical = 22.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = "当前分类或类型筛选下暂无匹配影片",
                                            style = MaterialTheme.typography.titleMedium,
                                            color = SpatialPalette.TextSecondary
                                        )
                                        SpatialSecondaryGlassButton(
                                            text = "重置筛选",
                                            height = 40.dp,
                                            horizontalPadding = 18.dp,
                                            onClick = {
                                                onSelectWebDavCategoryFilter(WebDavLibraryCategory.ALL)
                                                onSelectWebDavGenreFilter(null)
                                            }
                                        )
                                    }
                                }
                            } else {
                                EmptyCatalogNoticeCard(
                                    isWebDavSource = isWebDavSource,
                                    hasLibraries = state.libraries.isNotEmpty(),
                                    hasSearchQuery = isSearching,
                                    isFolderView = isEmbyFoldersView,
                                    onClearSearch = { onUpdateSearch("") },
                                    onOpenWebDavBrowser = onOpenWebDavBrowser,
                                    onOpenSettings = onOpenSettings
                                )
                            }
                        }
                    } else if (isEmbyEpisodesView) {
                        items(
                            items = embyEpisodeRows,
                            span = { GridItemSpan(POSTER_GRID_COLUMNS) },
                            key = { row -> "emby_ep_row_${row.first().id}" },
                            contentType = { "emby_episode_row" }
                        ) { rowItems ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(16.dp)
                            ) {
                                rowItems.forEach { epItem ->
                                    EmbySingleEpisodeCard(
                                        item = epItem,
                                        onClick = { onPlayItem(epItem) },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                repeat(EMBY_EPISODE_GRID_COLUMNS - rowItems.size) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    } else if (isEmbyFoldersView) {
                        items(
                            items = displayedItems,
                            key = { "folder_item_${it.id}" },
                            span = { GridItemSpan(posterCardSpan) },
                            contentType = {
                                if (it.isFolder || it.type == MediaType.FOLDER) "emby_folder_card" else "poster_card"
                            }
                        ) { item ->
                            if (item.isFolder || item.type == MediaType.FOLDER) {
                                EmbyFolderGridCard(
                                    item = item,
                                    posterAspect = effectivePosterAspect,
                                    onClick = { onOpenEmbyFolder(item) }
                                )
                            } else {
                                CinemaPosterCard(
                                    item = item,
                                    posterAspect = effectivePosterAspect,
                                    directPlayOverlay = item.type != MediaType.SERIES,
                                    onClick = {
                                        if (item.type == MediaType.SERIES) {
                                            onOpenItem(item)
                                        } else {
                                            onPlayItem(item)
                                        }
                                    }
                                )
                            }
                        }
                    } else {
                        // 自适应电影级悬浮海报墙（纵向 8 列 / 方形 6 列 / 横版 4 列）
                        items(
                            items = displayedItems,
                            key = { it.id },
                            span = { GridItemSpan(posterCardSpan) },
                            contentType = { "poster_card" }
                        ) { item ->
                            CinemaPosterCard(
                                item = item,
                                posterAspect = effectivePosterAspect,
                                onClick = {
                                    if (item.isFolder || item.type == MediaType.FOLDER) {
                                        onOpenEmbyFolder(item)
                                    } else {
                                        onOpenItem(item)
                                    }
                                }
                            )
                        }
                    }

                    if (state.isLoadingMore) {
                        item(
                            span = { GridItemSpan(POSTER_GRID_COLUMNS) },
                            key = "loading_more_footer",
                            contentType = "loading_more_footer"
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 18.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = SpatialPalette.TextPrimary
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = "正在加载更多影片...",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = SpatialPalette.TextSecondary
                                )
                            }
                        }
                    }
                }
            }

            val hasVisibleContent = state.items.isNotEmpty() ||
                (isHomeShelvesView && (hasAnyHomeContent || state.libraries.isNotEmpty()))
            if (isCatalogLoading && !hasVisibleContent) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(
                            color = SpatialPalette.TextPrimary,
                            strokeWidth = 2.4.dp
                        )
                        Text(
                            text = when {
                                state.serverConnectionStatus == ServerConnectionStatus.CONNECTING || state.isTestingServer ->
                                    "正在连接媒体服务器并载入影库..."
                                effectiveTaskBanner?.isActive == true ->
                                    "正在扫描并载入影库..."
                                else -> "正在载入影库..."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = SpatialPalette.TextSecondary
                        )
                    }
                }
            }

            FloatingScrollToTopButton(
                visible = showScrollToTop,
                onClick = {
                    coroutineScope.launch {
                        gridState.animateScrollToItem(0)
                    }
                },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 28.dp, bottom = 24.dp)
            )
        }
    }

    if (showFixedFolderBack) {
        FixedTopLeftBackButton(
            onClick = onNavigateEmbyFolderUp,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = FIXED_BACK_START_PADDING, top = FIXED_BACK_TOP_PADDING)
        )
    }
    }
}

private fun sortByLabel(sortBy: MediaSortBy): String = when (sortBy) {
    MediaSortBy.DATE_CREATED -> "添加时间"
    MediaSortBy.NAME -> "片名"
    MediaSortBy.RATING -> "评分"
    MediaSortBy.YEAR -> "年份"
    MediaSortBy.DURATION -> "片长"
    MediaSortBy.RANDOM -> "随机排序"
}

@Composable
private fun SectionHeadingRow(
    title: String,
    countText: String? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            color = SpatialPalette.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (!countText.isNullOrBlank()) {
            Text(
                text = countText,
                style = tabularNumberStyle(MaterialTheme.typography.labelMedium),
                color = SpatialPalette.TextMuted
            )
        }
        Spacer(modifier = Modifier.weight(1f))
        trailing?.invoke()
    }
}

/**
 * 极简编辑感顶栏：
 * - 左：粗体页面主标题 + 克制数量副文；
 * - 右：磨砂圆胶囊搜索框 + 紧凑排序胶囊 + 随机胶囊 +（WebDAV 整合为「文件浏览」+ 单一智能「更新片库/进度」胶囊）。
 */
@Composable
private fun CatalogEditorialTopBar(
    libraryName: String,
    countBadgeText: String,
    reserveFixedBackSpace: Boolean = false,
    isWebDavSource: Boolean,
    showShuffleButton: Boolean,
    showSortControl: Boolean,
    sortTrayExpanded: Boolean,
    isBusy: Boolean,
    activeTaskBanner: LibraryTaskBanner?,
    isSearchInteractive: Boolean,
    searchQuery: String,
    sortBy: MediaSortBy,
    sortDirection: SortDirection,
    voiceSearch: VoiceSearchUiState,
    isVoiceConfigured: Boolean,
    onToggleSortTray: () -> Unit,
    onToggleSortDirection: () -> Unit,
    onToggleVoiceSearch: () -> Unit,
    onShuffleLibrary: () -> Unit,
    onUpdateSearch: (String) -> Unit,
    onOpenWebDavBrowser: () -> Unit,
    onRefreshLibrary: () -> Unit,
    onInspectScrapeDetails: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 左：编辑感粗体标题 + 克制副文计数（子目录模式下固定预留左上角返回按钮坐标）
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f)
        ) {
            if (reserveFixedBackSpace) {
                Spacer(modifier = Modifier.width(fixedBackReservedWidth(LocalHandTrackingActive.current)))
            }
            Text(
                text = libraryName,
                style = MaterialTheme.typography.headlineLarge,
                color = SpatialPalette.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            Text(
                text = countBadgeText,
                style = tabularNumberStyle(MaterialTheme.typography.labelLarge),
                color = SpatialPalette.TextMuted,
                modifier = Modifier.padding(bottom = 4.dp)
            )
        }

        // 磨砂胶囊搜索框 + 豆包流式中文语音按钮
        NativeSearchField(
            value = searchQuery,
            onValueChange = onUpdateSearch,
            placeholder = "搜索影片、剧集...",
            isInteractive = isSearchInteractive,
            modifier = Modifier.width(236.dp)
        )

        VoiceSearchMicButton(
            isActive = voiceSearch.isActive,
            isConfigured = isVoiceConfigured,
            onClick = onToggleVoiceSearch
        )

        // 精简排序胶囊 + 一键正序/倒序胶囊
        if (showSortControl) {
            SpatialSecondaryGlassButton(
                text = sortByLabel(sortBy),
                icon = Icons.AutoMirrored.Rounded.Sort,
                height = 42.dp,
                horizontalPadding = 14.dp,
                containerColor = if (sortTrayExpanded) SpatialPalette.ActiveNavGlassBg else SpatialPalette.SecondaryButtonBg,
                onClick = onToggleSortTray
            )

            SpatialSecondaryGlassButton(
                text = when {
                    sortBy == MediaSortBy.RANDOM -> "换顺序"
                    sortDirection == SortDirection.ASCENDING -> "正序"
                    else -> "倒序"
                },
                icon = when {
                    sortBy == MediaSortBy.RANDOM -> Icons.Rounded.Refresh
                    sortDirection == SortDirection.ASCENDING -> Icons.Rounded.ArrowUpward
                    else -> Icons.Rounded.ArrowDownward
                },
                height = 42.dp,
                horizontalPadding = 13.dp,
                onClick = onToggleSortDirection
            )
        }

        // 随机播放胶囊（电影随机播电影、剧集从全部单集中随机播）
        if (showShuffleButton) {
            SpatialSecondaryGlassButton(
                text = "随机播放",
                icon = Icons.Rounded.Shuffle,
                height = 42.dp,
                horizontalPadding = 15.dp,
                onClick = onShuffleLibrary
            )
        }

        if (isWebDavSource) {
            // WebDAV 精简整合：仅保留「文件浏览」+ 单一智能「更新片库 / 实时进度」胶囊
            SpatialSecondaryGlassButton(
                text = "文件浏览",
                icon = Icons.Rounded.FolderOpen,
                height = 42.dp,
                horizontalPadding = 15.dp,
                onClick = onOpenWebDavBrowser
            )

            if (activeTaskBanner?.isActive == true) {
                val pctText = activeTaskBanner.fraction?.let { " ${(it.coerceIn(0f, 1f) * 100).toInt()}%" }.orEmpty()
                ActiveProgressTopPill(
                    label = "更新中$pctText",
                    onClick = onInspectScrapeDetails
                )
            } else {
                SpatialSecondaryGlassButton(
                    text = "更新片库",
                    icon = Icons.Rounded.AutoAwesome,
                    height = 42.dp,
                    horizontalPadding = 15.dp,
                    enabled = !isBusy,
                    onClick = onRefreshLibrary
                )
            }
        } else {
            // Emby 圆形刷新胶囊
            if (isBusy) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(SpatialPalette.ElevatedGlass)
                        .border(0.9.dp, SpatialPalette.GlassRimBrush, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(17.dp),
                        strokeWidth = 2.dp,
                        color = SpatialPalette.TextPrimary
                    )
                }
            } else {
                SpatialGlassIconButton(
                    icon = Icons.Rounded.Refresh,
                    contentDescription = "刷新媒体库",
                    size = 42.dp,
                    iconSize = 19.dp,
                    shape = CircleShape,
                    onClick = onRefreshLibrary
                )
            }
        }
    }
}

@Composable
private fun VoiceSearchMicButton(
    isActive: Boolean,
    isConfigured: Boolean,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val bgColor = when {
        isActive -> SpatialPalette.DangerRose.copy(alpha = 0.28f)
        hoverState.isPressed -> SpatialPalette.SecondaryButtonPressedBg
        hoverState.isHovered -> SpatialPalette.SecondaryButtonHoverBg
        else -> SpatialPalette.SecondaryButtonBg
    }
    val borderBrush = when {
        isActive -> VoiceMicActiveBorderBrush
        hoverState.isHovered -> SpatialPalette.FocusRimBrush
        else -> SpatialPalette.GlassRimBrush
    }

    Box(
        modifier = Modifier
            .size(42.dp)
            .spatialHoverScale(
                hovered = hoverState.isHovered,
                pressed = hoverState.isPressed,
                targetScale = 1.06f,
                pressedScale = 0.94f
            )
            .clip(CircleShape)
            .background(bgColor)
            .border(if (isActive || hoverState.isHovered) 1.3.dp else 0.9.dp, borderBrush, CircleShape)
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = if (isActive) Icons.Rounded.Stop else Icons.Rounded.Mic,
            contentDescription = if (isActive) "完成语音识别" else "豆包中文语音搜索",
            tint = if (isActive) SpatialPalette.DangerRose else SpatialPalette.TextPrimary,
            modifier = Modifier.size(19.dp)
        )
        if (!isActive && isConfigured) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 7.dp, end = 7.dp)
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(SpatialPalette.SuccessMint)
            )
        }
    }
}

@Composable
private fun VoiceSearchLiveBanner(
    voiceSearch: VoiceSearchUiState,
    voiceAudioLevelProvider: () -> Float,
    isVoiceConfigured: Boolean,
    onFinish: () -> Unit,
    onCancel: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val isError = voiceSearch.phase == VoiceSearchPhase.ERROR && !voiceSearch.errorMessage.isNullOrBlank()
    val borderColor = if (isError) {
        SpatialPalette.DangerRose.copy(alpha = 0.58f)
    } else {
        SpatialPalette.SuccessMint.copy(alpha = 0.52f)
    }
    val bgColor = if (isError) {
        SpatialPalette.DangerRose.copy(alpha = 0.14f)
    } else {
        SpatialPalette.ElevatedGlass
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = SpatialPalette.PillShape,
        color = bgColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (isError) {
                Icon(
                    imageVector = Icons.Rounded.Mic,
                    contentDescription = null,
                    tint = SpatialPalette.DangerRose,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = voiceSearch.errorMessage.orEmpty(),
                    fontSize = 13.5.sp,
                    color = SpatialPalette.TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (!isVoiceConfigured) {
                    SpatialPrimaryButton(
                        text = "去设置配置",
                        height = 36.dp,
                        horizontalPadding = 16.dp,
                        onClick = {
                            onCancel()
                            onOpenSettings()
                        }
                    )
                }
                SpatialSecondaryGlassButton(
                    text = "关闭",
                    height = 36.dp,
                    horizontalPadding = 14.dp,
                    onClick = onCancel
                )
            } else {
                // 5 柱实时语音能量跳动条（在 graphicsLayer 绘制期读取 voiceAudioLevelProvider，零重组、零布局重排）
                Row(
                    modifier = Modifier.height(22.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    for (w in VOICE_SEARCH_BAR_WEIGHTS) {
                        Box(
                            modifier = Modifier
                                .width(3.5.dp)
                                .height(22.dp)
                                .graphicsLayer {
                                    val baseLevel = voiceAudioLevelProvider().coerceIn(0f, 1f)
                                    scaleY = ((5f + 17f * baseLevel * w) / 22f).coerceIn(5f / 22f, 1f)
                                    transformOrigin = TransformOrigin(0.5f, 1f)
                                }
                                .clip(CircleShape)
                                .background(SpatialPalette.SuccessMint)
                        )
                    }
                }

                val statusTitle = when (voiceSearch.phase) {
                    VoiceSearchPhase.CONNECTING -> "正在连接豆包流式语音..."
                    VoiceSearchPhase.FINALIZING -> "正在整理最终识别结果..."
                    VoiceSearchPhase.LISTENING -> "正在聆听 · 请直接说出中文片名"
                    else -> ""
                }
                val liveLine = if (voiceSearch.liveTranscript.isNotBlank()) {
                    "「${voiceSearch.liveTranscript}」"
                } else {
                    statusTitle
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(1.dp)
                ) {
                    Text(
                        text = liveLine,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = SpatialPalette.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (voiceSearch.liveTranscript.isNotBlank()) {
                        Text(
                            text = statusTitle,
                            fontSize = 11.5.sp,
                            color = SpatialPalette.TextMuted,
                            maxLines = 1
                        )
                    }
                }

                SpatialPrimaryButton(
                    text = "完成搜索",
                    height = 36.dp,
                    horizontalPadding = 16.dp,
                    onClick = onFinish
                )
                SpatialSecondaryGlassButton(
                    text = "取消",
                    height = 36.dp,
                    horizontalPadding = 14.dp,
                    onClick = onCancel
                )
            }
        }
    }
}

@Composable
private fun ActiveProgressTopPill(
    label: String,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val shape = SpatialPalette.PillShape
    Row(
        modifier = Modifier
            .height(42.dp)
            .spatialHoverScale(
                hovered = hoverState.isHovered,
                pressed = hoverState.isPressed,
                targetScale = 1.032f,
                pressedScale = 0.97f
            )
            .clip(shape)
            .background(if (hoverState.isHovered) SpatialPalette.HoverGlass else SpatialPalette.ActiveNavGlassBg)
            .border(
                width = if (hoverState.isHovered) 1.3.dp else 0.95.dp,
                brush = if (hoverState.isHovered) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
                shape = shape
            )
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(14.dp),
            strokeWidth = 1.9.dp,
            color = SpatialPalette.TextPrimary
        )
        Text(
            text = label,
            style = tabularNumberStyle(MaterialTheme.typography.labelLarge),
            fontSize = 14.sp,
            color = SpatialPalette.TextPrimary,
            maxLines = 1
        )
    }
}

@Composable
private fun ToolbarSegmentPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val bgColor = when {
        selected -> SpatialPalette.PrimaryButtonBg
        hoverState.isPressed -> SpatialPalette.PressedNavGlassBg
        hoverState.isHovered -> SpatialPalette.HoverNavGlassBg
        else -> Color.Transparent
    }
    val shape = SpatialPalette.PillShape

    Box(
        modifier = Modifier
            .height(34.dp)
            .spatialHoverScale(
                hovered = hoverState.isHovered && !selected,
                pressed = hoverState.isPressed,
                targetScale = 1.025f,
                pressedScale = 0.97f
            )
            .clip(shape)
            .background(bgColor)
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 15.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 13.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = when {
                selected -> SpatialPalette.PrimaryButtonContent
                hoverState.isHovered -> SpatialPalette.TextPrimary
                else -> SpatialPalette.TextSecondary
            },
            maxLines = 1
        )
    }
}

@Composable
private fun EmbyPosterAspectSegmentedControl(
    selectedAspect: PosterCardAspect,
    onSelectAspect: (PosterCardAspect) -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "海报样式",
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            color = SpatialPalette.TextMuted,
            maxLines = 1
        )
        Surface(
            shape = SpatialPalette.PillShape,
            color = SpatialPalette.SegmentedTrackBg,
            border = BorderStroke(0.9.dp, SpatialPalette.GlassRimBrush)
        ) {
            Row(
                modifier = Modifier.padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PosterCardAspect.entries.forEach { aspect ->
                    ToolbarSegmentPill(
                        label = aspect.shortLabel,
                        selected = selectedAspect == aspect,
                        onClick = { onSelectAspect(aspect) }
                    )
                }
            }
        }
    }
}

@Composable
private fun EmbyFolderBreadcrumbBar(
    rootName: String,
    crumbs: List<EmbyFolderCrumb>,
    onNavigateUp: () -> Unit,
    onSelectCrumb: (Int) -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = SpatialPalette.PillShape,
        color = SpatialPalette.SegmentedTrackBg,
        border = BorderStroke(0.9.dp, SpatialPalette.GlassRimBrush)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                EmbyCrumbPill(
                    label = rootName,
                    active = crumbs.isEmpty(),
                    onClick = { onSelectCrumb(-1) }
                )
                crumbs.forEachIndexed { idx, crumb ->
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        tint = SpatialPalette.TextMuted,
                        modifier = Modifier.size(16.dp)
                    )
                    EmbyCrumbPill(
                        label = crumb.name,
                        active = idx == crumbs.lastIndex,
                        onClick = { onSelectCrumb(idx) }
                    )
                }
            }
        }
    }
}

@Composable
private fun EmbyCrumbPill(
    label: String,
    active: Boolean,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    Box(
        modifier = Modifier
            .height(34.dp)
            .clip(SpatialPalette.PillShape)
            .background(
                when {
                    active -> SpatialPalette.ActiveNavGlassBg
                    hoverState.isPressed -> SpatialPalette.PressedNavGlassBg
                    hoverState.isHovered -> SpatialPalette.HoverNavGlassBg
                    else -> Color.Transparent
                }
            )
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            color = if (active) SpatialPalette.TextPrimary else SpatialPalette.TextSecondary,
            maxLines = 1
        )
    }
}

/**
 * 全幅电影感 Hero 聚光灯（`RoundedCornerShape(28.dp)`，宽银幕剧照 + 丝滑暗角渐变 + 纯白主播放胶囊）。
 */
@Composable
private fun HeroFeaturedBanner(
    candidates: List<MediaItem>,
    continueWatchingIds: Set<String>,
    onPlayItem: (MediaItem) -> Unit,
    onOpenItem: (MediaItem) -> Unit
) {
    var activeIndex by remember(candidates) { mutableIntStateOf(0) }
    val safeIndex = activeIndex.coerceIn(0, (candidates.size - 1).coerceAtLeast(0))
    val current = candidates[safeIndex]
    val bannerShape = RoundedCornerShape(28.dp)
    val isResuming = current.id in continueWatchingIds || current.positionMs > 0L
    val techBadges = remember(current.filePath, current.title, current.originalTitle) {
        detectTechBadges(current)
    }
    val artUrl = current.backdropImageUrl ?: current.primaryImageUrl
    val artModel = rememberBoundedImageRequest(artUrl, 960, 540)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(268.dp)
            .clip(bannerShape)
            .background(SpatialPalette.ElevatedGlass)
            .border(1.1.dp, SpatialPalette.GlassRimBrush, bannerShape)
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            if (artModel != null) {
                AsyncImage(
                    model = artModel,
                    contentDescription = current.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }

            // 左侧顺滑影院暗角渐变
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(HeroBannerHorizontalScrimBrush)
            )

            // 底部丝滑暗角融合
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(HeroBannerVerticalScrimBrush)
            )

            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth(0.58f)
                    .padding(horizontal = 32.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        shape = SpatialPalette.PillShape,
                        color = SpatialPalette.BadgeGlassBg,
                        border = BorderStroke(0.75.dp, SpatialPalette.BadgeGlassBorder)
                    ) {
                        Text(
                            text = if (isResuming) "继续观看" else "影院精选",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = SpatialPalette.TextPrimary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp)
                        )
                    }

                    techBadges.take(2).forEach { spec ->
                        TechSpecBadge(spec = spec)
                    }
                }

                Text(
                    text = current.title,
                    style = MaterialTheme.typography.displaySmall,
                    fontSize = 32.sp,
                    lineHeight = 38.sp,
                    color = SpatialPalette.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                // 精致元数据行：年份 · ★ 评分 · 类型
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val metaParts = buildList {
                        current.year?.let { add(it.toString()) }
                        current.genres.take(2).forEach { add(it) }
                    }
                    if (current.rating != null && current.rating > 0f) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Star,
                                contentDescription = null,
                                tint = SpatialPalette.StarGold,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = String.format(Locale.US, "%.1f", current.rating),
                                style = tabularNumberStyle(MaterialTheme.typography.labelLarge),
                                color = SpatialPalette.TextPrimary
                            )
                        }
                        if (metaParts.isNotEmpty()) {
                            Text("·", color = SpatialPalette.TextMuted, fontSize = 14.sp)
                        }
                    }
                    if (metaParts.isNotEmpty()) {
                        Text(
                            text = metaParts.joinToString(" · "),
                            style = tabularNumberStyle(MaterialTheme.typography.labelLarge),
                            fontWeight = FontWeight.Medium,
                            color = SpatialPalette.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                val summaryLine = when {
                    current.overview.isNotBlank() -> current.overview
                    isResuming -> formatContinueWatchingMeta(current)
                    else -> ""
                }
                if (summaryLine.isNotBlank()) {
                    Text(
                        text = summaryLine,
                        style = MaterialTheme.typography.bodyMedium,
                        color = SpatialPalette.TextSecondary.copy(alpha = 0.90f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    modifier = Modifier.padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SpatialPrimaryButton(
                        text = if (isResuming) "继续播放" else "立即播放",
                        icon = Icons.Rounded.PlayArrow,
                        height = 46.dp,
                        horizontalPadding = 26.dp,
                        onClick = { onPlayItem(current) }
                    )
                    SpatialSecondaryGlassButton(
                        text = "查看详情",
                        icon = Icons.Rounded.Info,
                        height = 46.dp,
                        horizontalPadding = 20.dp,
                        onClick = { onOpenItem(current) }
                    )
                }
            }
        }

        // 右下角极简轮播胶囊指示器
        if (candidates.size > 1) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 28.dp, bottom = 24.dp)
                    .clip(SpatialPalette.PillShape)
                    .background(SpatialPalette.BadgeGlassBg)
                    .border(0.75.dp, SpatialPalette.GlassBorderSubtle, SpatialPalette.PillShape)
                    .padding(horizontal = 11.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                candidates.forEachIndexed { index, _ ->
                    val selected = index == safeIndex
                    val dotWidth = if (selected) 24.dp else 8.dp
                    val dotHover = rememberSpatialHoverState()
                    Box(
                        modifier = Modifier
                            .height(8.dp)
                            .width(dotWidth)
                            .clip(CircleShape)
                            .background(
                                when {
                                    selected -> Color.White
                                    dotHover.isHovered -> Color(0xB3FFFFFF)
                                    else -> Color(0x47FFFFFF)
                                }
                            )
                            .hoverable(dotHover.interactionSource)
                            .clickable(
                                interactionSource = dotHover.interactionSource,
                                indication = null,
                                onClick = { activeIndex = index }
                            )
                    )
                }
            }
        }
    }
}

@Composable
private fun ContinueWatchingStrip(
    items: List<MediaItem>,
    onPlayItem: (MediaItem) -> Unit,
    onOpenItem: (MediaItem) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeadingRow(title = "继续观看", countText = "${items.size} 部")

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            contentPadding = PaddingValues(top = 8.dp, bottom = 10.dp, start = 4.dp, end = 12.dp)
        ) {
            items(
                items = items,
                key = { "cw_${it.id}" },
                contentType = { "continue_watching_card" }
            ) { item ->
                ContinueWatchingCard(
                    item = item,
                    onPlay = { onPlayItem(item) },
                    onOpenDetail = { onOpenItem(item) }
                )
            }
        }
    }
}

@Composable
private fun ContinueWatchingCard(
    item: MediaItem,
    onPlay: () -> Unit,
    onOpenDetail: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val hovered = hoverState.isHovered
    val primaryBadge = remember(item.filePath, item.title, item.originalTitle) {
        detectPrimaryCardBadge(item)
    }
    val metaLine = remember(item) { formatContinueWatchingMeta(item) }
    val cardShape = SpatialPalette.CardShape

    Box(
        modifier = Modifier
            .width(252.dp)
            .height(150.dp)
            .spatialHoverSurface(
                hoverState = hoverState,
                shape = cardShape,
                targetScale = 1.032f,
                pressedScale = 0.975f,
                liftDp = 5.dp,
                onClick = onOpenDetail,
                drawHoverSheen = true
            )
            .background(SpatialPalette.ElevatedGlass)
    ) {
        val cardImageModel = rememberBoundedImageRequest(
            url = item.thumbImageUrl ?: item.backdropImageUrl ?: item.primaryImageUrl,
            widthPx = 440,
            heightPx = 248
        )
        AsyncImage(
            model = cardImageModel,
            contentDescription = item.title,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(ContinueWatchingScrimBrush)
        )

        if (primaryBadge != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(horizontal = 11.dp, vertical = 10.dp)
            ) {
                TechSpecBadge(spec = primaryBadge)
            }
        }

        val playHover = rememberSpatialHoverState()
        val playHovered = playHover.isHovered
        val playPressed = playHover.isPressed
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .size(50.dp)
                .spatialHoverScale(
                    hovered = playHovered,
                    pressed = playPressed,
                    targetScale = 1.10f,
                    pressedScale = 0.92f
                )
                .clip(CircleShape)
                .background(
                    when {
                        playPressed -> SpatialPalette.PrimaryButtonBg.copy(alpha = 0.85f)
                        playHovered -> SpatialPalette.PrimaryButtonBg
                        hovered -> Color(0xCC1B2233)
                        else -> SpatialPalette.BadgeGlassBg
                    }
                )
                .border(
                    width = if (playHovered) 1.5.dp else 1.dp,
                    color = if (playHovered) Color.White else Color(0x73FFFFFF),
                    shape = CircleShape
                )
                .hoverable(playHover.interactionSource)
                .clickable(
                    interactionSource = playHover.interactionSource,
                    indication = null,
                    onClick = onPlay
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.PlayArrow,
                contentDescription = "继续播放",
                tint = if (playHovered) SpatialPalette.PrimaryButtonContent else SpatialPalette.TextPrimary,
                modifier = Modifier.size(29.dp)
            )
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(start = 13.dp, end = 13.dp, bottom = 11.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = item.title,
                fontSize = 14.5.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = SpatialPalette.TextPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (metaLine.isNotEmpty()) {
                Text(
                    text = metaLine,
                    style = tabularNumberStyle(MaterialTheme.typography.labelSmall),
                    color = SpatialPalette.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        LinearProgressIndicator(
            progress = { item.progressFraction.coerceIn(0.03f, 1f) },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(3.5.dp),
            color = SpatialPalette.ProgressActive,
            trackColor = SpatialPalette.ProgressTrack
        )
    }
}

@Composable
private fun EmbyMyLibrariesStrip(
    libraries: List<MediaLibrary>,
    onSelectLibrary: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeadingRow(title = "我的媒体库", countText = "${libraries.size} 个")

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            contentPadding = PaddingValues(top = 8.dp, bottom = 10.dp, start = 4.dp, end = 12.dp)
        ) {
            items(
                items = libraries,
                key = { "home_lib_${it.id}" },
                contentType = { "emby_library_card" }
            ) { library ->
                EmbyLibraryEntryCard(
                    library = library,
                    onClick = { onSelectLibrary(library.id) }
                )
            }
        }
    }
}

@Composable
private fun EmbyLibraryEntryCard(
    library: MediaLibrary,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val hovered = hoverState.isHovered
    val cardShape = SpatialPalette.CardShape
    val typeLabel = remember(library.collectionType) {
        when (library.collectionType.lowercase(Locale.ROOT)) {
            "movies" -> "电影库"
            "tvshows" -> "剧集库"
            "vr", "homevideos" -> "视频与空间影像"
            "boxsets" -> "合集"
            "musicvideos" -> "音乐视频"
            else -> "媒体库"
        }
    }
    val icon = remember(library.collectionType) { embyLibraryIcon(library.collectionType) }

    Box(
        modifier = Modifier
            .width(224.dp)
            .height(126.dp)
            .spatialHoverSurface(
                hoverState = hoverState,
                shape = cardShape,
                targetScale = 1.032f,
                pressedScale = 0.975f,
                liftDp = 5.dp,
                onClick = onClick,
                drawHoverSheen = true
            )
            .background(SpatialPalette.ElevatedGlass)
    ) {
        val libraryImageModel = rememberBoundedImageRequest(
            url = library.imageUrl,
            widthPx = 420,
            heightPx = 236
        )
        if (libraryImageModel != null) {
            AsyncImage(
                model = libraryImageModel,
                contentDescription = library.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(EmbyLibraryImageScrimBrush)
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(EmbyLibraryFallbackBgBrush)
            )
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color(if (hovered) 0x33FFFFFF else 0x1AFFFFFF),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(18.dp)
                    .size(62.dp)
            )
        }

        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(14.dp)
                .size(38.dp)
                .clip(CircleShape)
                .background(if (hovered) SpatialPalette.PrimaryButtonBg else SpatialPalette.BadgeGlassBg)
                .border(0.85.dp, SpatialPalette.BadgeGlassBorder, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (hovered) SpatialPalette.PrimaryButtonContent else SpatialPalette.TextPrimary,
                modifier = Modifier.size(19.dp)
            )
        }

        Row(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(horizontal = 15.dp, vertical = 14.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = library.name,
                    fontSize = 16.5.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (hovered) Color.White else SpatialPalette.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = typeLabel,
                    fontSize = 12.sp,
                    color = SpatialPalette.TextSecondary,
                    maxLines = 1
                )
            }
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = "进入媒体库",
                tint = if (hovered) Color.White else SpatialPalette.TextSecondary,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun EmbyLatestShelfStrip(
    shelf: LibraryLatestShelf,
    posterAspect: PosterCardAspect = PosterCardAspect.PORTRAIT,
    onOpenItem: (MediaItem) -> Unit,
    onViewAll: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeadingRow(
            title = "${shelf.library.name} · 最新添加",
            countText = "${shelf.items.size} 部",
            trailing = {
                ViewAllShelfButton(onClick = onViewAll)
            }
        )

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(15.dp),
            contentPadding = PaddingValues(top = 8.dp, bottom = 10.dp, start = 4.dp, end = 12.dp)
        ) {
            items(
                items = shelf.items,
                key = { "shelf_${shelf.library.id}_${it.id}" },
                contentType = { "poster_card" }
            ) { item ->
                CinemaPosterCard(
                    item = item,
                    posterAspect = posterAspect,
                    onClick = { onOpenItem(item) },
                    modifier = Modifier.width(posterAspect.shelfWidthDp.dp)
                )
            }
        }
    }
}

@Composable
private fun HomePosterShelfStrip(
    title: String,
    items: List<MediaItem>,
    posterAspect: PosterCardAspect = PosterCardAspect.PORTRAIT,
    onOpenItem: (MediaItem) -> Unit,
    actionLabel: String? = null,
    actionIcon: ImageVector? = null,
    onActionClick: (() -> Unit)? = null
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeadingRow(
            title = title,
            countText = "${items.size} 部",
            trailing = if (!actionLabel.isNullOrBlank() && onActionClick != null) {
                {
                    if (actionIcon != null) {
                        SpatialSecondaryGlassButton(
                            text = actionLabel,
                            icon = actionIcon,
                            height = 34.dp,
                            horizontalPadding = 14.dp,
                            onClick = onActionClick
                        )
                    } else {
                        ViewAllShelfButton(onClick = onActionClick)
                    }
                }
            } else {
                null
            }
        )

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(15.dp),
            contentPadding = PaddingValues(top = 8.dp, bottom = 10.dp, start = 4.dp, end = 12.dp)
        ) {
            items(
                items = items,
                key = { "home_shelf_${title}_${it.id}" },
                contentType = { "poster_card" }
            ) { item ->
                CinemaPosterCard(
                    item = item,
                    posterAspect = posterAspect,
                    onClick = { onOpenItem(item) },
                    modifier = Modifier.width(posterAspect.shelfWidthDp.dp)
                )
            }
        }
    }
}

private fun webDavCategoryLabel(category: WebDavLibraryCategory): String = when (category) {
    WebDavLibraryCategory.ALL -> "全部"
    WebDavLibraryCategory.MOVIES -> "电影"
    WebDavLibraryCategory.SERIES -> "剧集"
    WebDavLibraryCategory.VR_3D -> "3D / VR"
    WebDavLibraryCategory.UNWATCHED -> "未观看"
    WebDavLibraryCategory.WATCHED -> "已观看"
}

@Composable
private fun WebDavFavoritesAndShortcutsStrip(
    starredLibraries: List<MediaLibrary>,
    pinnedDirs: List<String>,
    onSelectLibrary: (String) -> Unit,
    onOpenPinnedShortcut: (String) -> Unit
) {
    val pinnedLabels = remember(pinnedDirs) {
        WebDavPinnedShortcutPolicy.formatShortcutLabels(pinnedDirs)
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeadingRow(
            title = "收藏库与捷径",
            countText = "${starredLibraries.size + pinnedDirs.size} 项"
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(15.dp),
            contentPadding = PaddingValues(top = 8.dp, bottom = 8.dp, start = 4.dp, end = 12.dp)
        ) {
            items(
                items = starredLibraries,
                key = { "dav_home_fav_${it.id}" },
                contentType = { "emby_library_card" }
            ) { lib ->
                EmbyLibraryEntryCard(
                    library = lib,
                    onClick = { onSelectLibrary(lib.id) }
                )
            }
            items(
                items = pinnedDirs,
                key = { "dav_home_pin_$it" },
                contentType = { "webdav_pinned_shortcut_card" }
            ) { pinPath ->
                WebDavPinnedShortcutHomeCard(
                    label = pinnedLabels[pinPath] ?: pinPath.substringAfterLast('/').ifBlank { pinPath },
                    path = pinPath,
                    onClick = { onOpenPinnedShortcut(pinPath) }
                )
            }
        }
    }
}

@Composable
private fun WebDavPinnedShortcutHomeCard(
    label: String,
    path: String,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val hovered = hoverState.isHovered
    val cardShape = SpatialPalette.CardShape

    Box(
        modifier = Modifier
            .width(224.dp)
            .height(126.dp)
            .spatialHoverSurface(
                hoverState = hoverState,
                shape = cardShape,
                targetScale = 1.032f,
                pressedScale = 0.975f,
                liftDp = 5.dp,
                onClick = onClick
            )
            .background(WebDavPinnedShortcutBgBrush)
    ) {
        Icon(
            imageVector = Icons.Rounded.PushPin,
            contentDescription = null,
            tint = Color(if (hovered) 0x26FFFFFF else 0x14FFFFFF),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(16.dp)
                .size(52.dp)
        )

        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(14.dp)
                .size(36.dp)
                .clip(CircleShape)
                .background(if (hovered) SpatialPalette.PrimaryButtonBg else SpatialPalette.BadgeGlassBg)
                .border(0.85.dp, SpatialPalette.BadgeGlassBorder, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.PushPin,
                contentDescription = null,
                tint = if (hovered) SpatialPalette.PrimaryButtonContent else SpatialPalette.TextPrimary,
                modifier = Modifier.size(17.dp)
            )
        }

        Row(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(horizontal = 15.dp, vertical = 14.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = label,
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (hovered) Color.White else SpatialPalette.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "固定捷径 · 直达浏览",
                    fontSize = 11.5.sp,
                    color = SpatialPalette.TextSecondary,
                    maxLines = 1
                )
            }
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = "打开捷径 $path",
                tint = if (hovered) Color.White else SpatialPalette.TextSecondary,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

/**
 * 呼吸感分类与类型胶囊筛选栏（已彻底移除重复的开发者按钮墙）。
 */
@Composable
private fun WebDavCatalogFilterBar(
    allowedCategories: List<WebDavLibraryCategory> = WebDavLibraryCategory.entries,
    selectedCategory: WebDavLibraryCategory,
    categoryCounts: Map<WebDavLibraryCategory, Int>,
    topGenres: List<String>,
    selectedGenre: String?,
    onSelectCategory: (WebDavLibraryCategory) -> Unit,
    onSelectGenre: (String?) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            allowedCategories.forEach { cat ->
                val count = categoryCounts[cat] ?: 0
                if (cat == WebDavLibraryCategory.ALL || count > 0 || selectedCategory == cat) {
                    CatalogFilterChip(
                        label = "${webDavCategoryLabel(cat)} · $count",
                        selected = selectedCategory == cat,
                        onClick = { onSelectCategory(cat) }
                    )
                }
            }
        }

        if (topGenres.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CatalogFilterChip(
                    label = "全部类型",
                    selected = selectedGenre.isNullOrBlank(),
                    compact = true,
                    onClick = { onSelectGenre(null) }
                )
                topGenres.forEach { genre ->
                    CatalogFilterChip(
                        label = genre,
                        selected = selectedGenre.equals(genre, ignoreCase = true),
                        compact = true,
                        onClick = { onSelectGenre(genre) }
                    )
                }
            }
        }
    }
}

@Composable
private fun CatalogFilterChip(
    label: String,
    selected: Boolean,
    compact: Boolean = false,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val shape = SpatialPalette.PillShape
    val bgColor = when {
        selected -> SpatialPalette.PrimaryButtonBg
        hoverState.isPressed -> SpatialPalette.SecondaryButtonPressedBg
        hoverState.isHovered -> SpatialPalette.SecondaryButtonHoverBg
        else -> SpatialPalette.ElevatedGlass
    }
    val contentColor = when {
        selected -> SpatialPalette.PrimaryButtonContent
        hoverState.isHovered -> SpatialPalette.TextPrimary
        else -> SpatialPalette.TextSecondary
    }

    Box(
        modifier = Modifier
            .height(if (compact) 40.dp else 44.dp)
            .spatialHoverScale(
                hovered = hoverState.isHovered && !selected,
                pressed = hoverState.isPressed,
                targetScale = 1.035f,
                pressedScale = 0.97f
            )
            .clip(shape)
            .background(bgColor)
            .border(
                width = if (selected || hoverState.isHovered) 1.25.dp else 0.9.dp,
                brush = if (selected || hoverState.isHovered) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
                shape = shape
            )
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = if (compact) 16.dp else 18.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = if (compact) 13.5.sp else 14.5.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = contentColor,
            style = tabularNumberStyle(MaterialTheme.typography.labelLarge),
            maxLines = 1
        )
    }
}

@Composable
private fun ViewAllShelfButton(onClick: () -> Unit) {
    val hoverState = rememberSpatialHoverState()
    val shape = SpatialPalette.PillShape
    val bgColor = when {
        hoverState.isPressed -> SpatialPalette.SecondaryButtonPressedBg
        hoverState.isHovered -> SpatialPalette.SecondaryButtonHoverBg
        else -> SpatialPalette.SecondaryButtonBg
    }
    Row(
        modifier = Modifier
            .height(34.dp)
            .spatialHoverScale(
                hovered = hoverState.isHovered,
                pressed = hoverState.isPressed,
                targetScale = 1.032f,
                pressedScale = 0.97f
            )
            .clip(shape)
            .background(bgColor)
            .border(
                width = if (hoverState.isHovered) 1.2.dp else 0.85.dp,
                brush = if (hoverState.isHovered) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
                shape = shape
            )
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(start = 14.dp, end = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(
            text = "查看全部",
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = if (hoverState.isHovered) Color.White else SpatialPalette.TextPrimary
        )
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = if (hoverState.isHovered) Color.White else SpatialPalette.TextSecondary,
            modifier = Modifier.size(16.dp)
        )
    }
}

@Composable
private fun EmbySingleEpisodeCard(
    item: MediaItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val hoverState = rememberSpatialHoverState()
    val hovered = hoverState.isHovered
    val cardShape = SpatialPalette.CardShape
    val epCode = remember(item.seasonNumber, item.episodeNumber) {
        when {
            item.seasonNumber != null && item.episodeNumber != null ->
                String.format(Locale.US, "S%02dE%02d", item.seasonNumber, item.episodeNumber)
            item.episodeNumber != null ->
                String.format(Locale.US, "E%02d", item.episodeNumber)
            else -> "单集"
        }
    }

    Column(
        modifier = modifier
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            ),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .spatialHoverLift(
                    hoverState = hoverState,
                    liftDp = 5.dp,
                    hoverScale = 1.032f,
                    pressedScale = 0.975f,
                    shape = cardShape
                )
                .clip(cardShape)
                .background(SpatialPalette.ElevatedGlass)
                .spatialHoverBorderAndSheen(
                    hoverState = hoverState,
                    shape = cardShape,
                    drawSheen = true,
                    normalBorderWidth = 0.9.dp,
                    focusedBorderWidth = 1.4.dp
                )
        ) {
            val imageUrl = item.primaryImageUrl ?: item.backdropImageUrl
            val episodeImageModel = rememberBoundedImageRequest(imageUrl, 420, 236)
            if (episodeImageModel != null) {
                AsyncImage(
                    model = episodeImageModel,
                    contentDescription = item.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.LiveTv,
                        contentDescription = null,
                        tint = SpatialPalette.TextMuted,
                        modifier = Modifier.size(38.dp)
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(EmbySingleEpisodeScrimBrush)
            )

            Surface(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(9.dp),
                shape = SpatialPalette.PillShape,
                color = SpatialPalette.BadgeGlassBg,
                border = BorderStroke(0.7.dp, SpatialPalette.BadgeGlassBorder)
            ) {
                Text(
                    text = epCode,
                    style = tabularNumberStyle(MaterialTheme.typography.labelSmall),
                    fontWeight = FontWeight.SemiBold,
                    color = SpatialPalette.TextPrimary,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
                )
            }

            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                if (item.durationMs > 0L) {
                    Surface(
                        shape = SpatialPalette.PillShape,
                        color = SpatialPalette.BadgeGlassBg,
                        border = BorderStroke(0.7.dp, SpatialPalette.BadgeGlassBorder)
                    ) {
                        Text(
                            text = formatChineseDuration(item.durationMs),
                            style = tabularNumberStyle(MaterialTheme.typography.labelSmall),
                            color = SpatialPalette.TextSecondary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
                if (item.played) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(SpatialPalette.BadgeGlassBg)
                            .padding(3.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = "已看完",
                            tint = SpatialPalette.SuccessMint,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(if (hovered) SpatialPalette.PrimaryButtonBg else SpatialPalette.BadgeGlassBg)
                    .border(
                        width = 1.dp,
                        color = if (hovered) Color.White else Color(0x4DFFFFFF),
                        shape = CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = "播放单集",
                    tint = if (hovered) SpatialPalette.PrimaryButtonContent else SpatialPalette.TextPrimary,
                    modifier = Modifier.size(25.dp)
                )
            }

            if (item.progressFraction > 0.01f && !item.played) {
                LinearProgressIndicator(
                    progress = { item.progressFraction },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(3.5.dp),
                    color = SpatialPalette.ProgressActive,
                    trackColor = SpatialPalette.ProgressTrack
                )
            }
        }

        Column(
            modifier = Modifier.padding(horizontal = 3.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            if (!item.seriesName.isNullOrBlank()) {
                Text(
                    text = "${item.seriesName} · $epCode",
                    style = tabularNumberStyle(MaterialTheme.typography.labelSmall),
                    color = SpatialPalette.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = item.title,
                fontSize = 14.5.sp,
                lineHeight = 19.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (hovered) Color.White else SpatialPalette.TextPrimary,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun EmbyFolderGridCard(
    item: MediaItem,
    posterAspect: PosterCardAspect = PosterCardAspect.PORTRAIT,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val hoverState = rememberSpatialHoverState()
    val cardShape = SpatialPalette.CardShape

    Column(
        modifier = modifier
            .fillMaxWidth()
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            ),
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(posterAspect.aspectRatio)
                .spatialHoverLift(
                    hoverState = hoverState,
                    liftDp = 5.dp,
                    hoverScale = 1.032f,
                    pressedScale = 0.975f,
                    shape = cardShape
                )
                .clip(cardShape)
                .background(SpatialPalette.ElevatedGlass)
                .spatialHoverBorderAndSheen(
                    hoverState = hoverState,
                    shape = cardShape,
                    drawSheen = true,
                    normalBorderWidth = 0.9.dp,
                    focusedBorderWidth = 1.4.dp
                )
        ) {
            val posterImageModel = rememberBoundedImageRequest(
                url = posterAspect.resolveImageUrl(item),
                widthPx = posterAspect.requestWidthPx,
                heightPx = posterAspect.requestHeightPx
            )
            if (posterImageModel != null) {
                AsyncImage(
                    model = posterImageModel,
                    contentDescription = item.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(EmbyFolderImageScrimBrush)
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(EmbyFolderFallbackBgBrush),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Folder,
                        contentDescription = null,
                        tint = if (hoverState.isHovered) Color.White else SpatialPalette.TextSecondary,
                        modifier = Modifier.size(54.dp)
                    )
                }
            }

            Surface(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(9.dp),
                shape = SpatialPalette.PillShape,
                color = SpatialPalette.BadgeGlassBg,
                border = BorderStroke(0.7.dp, SpatialPalette.BadgeGlassBorder)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Folder,
                        contentDescription = null,
                        tint = SpatialPalette.TextPrimary,
                        modifier = Modifier.size(12.dp)
                    )
                    Text(
                        text = "文件夹",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = SpatialPalette.TextPrimary
                    )
                }
            }
        }

        Column(
            modifier = Modifier.padding(horizontal = 2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = item.title,
                fontSize = 14.sp,
                lineHeight = 18.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = SpatialPalette.TextPrimary,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "点击进入目录",
                style = MaterialTheme.typography.labelSmall,
                color = SpatialPalette.TextMuted,
                maxLines = 1
            )
        }
    }
}

/**
 * 电影级自适应悬浮海报卡（支持纵向 2:3 / 横版 16:9 / 方形 1:1，长标题最多 3 行换行省略）：
 * - 悬停上浮、柔光高光（`CardHoverSheenBrush`）与镜面焦点描边全部下沉到 `Modifier.Node` / Draw 阶段，
 *   VR 射线快速扫过 8 列海报墙时零重组、零 Composition 树节点增删。
 */
@Composable
private fun CinemaPosterCard(
    item: MediaItem,
    posterAspect: PosterCardAspect = PosterCardAspect.PORTRAIT,
    onClick: () -> Unit,
    directPlayOverlay: Boolean = false,
    modifier: Modifier = Modifier
) {
    val hoverState = rememberSpatialHoverState()
    val primaryBadge = remember(item.filePath, item.title, item.originalTitle) {
        detectPrimaryCardBadge(item)
    }
    val metaText = remember(item.year, item.type) {
        buildString {
            if (item.year != null) {
                append(item.year)
                append(" · ")
            }
            append(formatMediaTypeChinese(item.type))
        }
    }
    val posterShape = SpatialPalette.CardShape

    Column(
        modifier = modifier
            .fillMaxWidth()
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            ),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(posterAspect.aspectRatio)
                .spatialHoverLift(
                    hoverState = hoverState,
                    liftDp = 5.dp,
                    hoverScale = 1.032f,
                    pressedScale = 0.975f,
                    shape = posterShape
                )
                .clip(posterShape)
                .background(SpatialPalette.ElevatedGlass)
                .spatialHoverBorderAndSheen(
                    hoverState = hoverState,
                    shape = posterShape,
                    drawSheen = true,
                    normalBorderWidth = 0.9.dp,
                    focusedBorderWidth = 1.4.dp
                )
        ) {
            val posterImageModel = rememberBoundedImageRequest(
                url = posterAspect.resolveImageUrl(item),
                widthPx = posterAspect.requestWidthPx,
                heightPx = posterAspect.requestHeightPx
            )
            if (posterImageModel != null) {
                AsyncImage(
                    model = posterImageModel,
                    contentDescription = item.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (primaryBadge?.kind == TechBadgeKind.SPATIAL_VR) {
                            Icons.Rounded.Vrpano
                        } else {
                            Icons.Rounded.Movie
                        },
                        contentDescription = null,
                        tint = SpatialPalette.TextMuted,
                        modifier = Modifier.size(40.dp)
                    )
                }
            }

            if (directPlayOverlay) {
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .graphicsLayer {
                            alpha = if (hoverState.isHovered) 1f else 0f
                        }
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(SpatialPalette.PrimaryButtonBg)
                        .border(1.dp, Color.White, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "直接播放",
                        tint = SpatialPalette.PrimaryButtonContent,
                        modifier = Modifier.size(26.dp)
                    )
                }
            }

            if (primaryBadge != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                ) {
                    TechSpecBadge(spec = primaryBadge)
                }
            }

            if (item.played) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .clip(CircleShape)
                        .background(SpatialPalette.BadgeGlassBg)
                        .padding(3.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "已看完",
                        tint = SpatialPalette.SuccessMint,
                        modifier = Modifier.size(16.dp)
                    )
                }
            } else if (item.rating != null && item.rating > 0f) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp),
                    shape = SpatialPalette.PillShape,
                    color = SpatialPalette.BadgeGlassBg,
                    border = BorderStroke(0.6.dp, SpatialPalette.BadgeGlassBorder)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Star,
                            contentDescription = null,
                            tint = SpatialPalette.StarGold,
                            modifier = Modifier.size(11.5.dp)
                        )
                        Text(
                            text = String.format(Locale.US, "%.1f", item.rating),
                            style = tabularNumberStyle(MaterialTheme.typography.labelSmall),
                            fontWeight = FontWeight.SemiBold,
                            color = SpatialPalette.TextPrimary
                        )
                    }
                }
            }

            if (item.progressFraction > 0.01f && !item.played) {
                LinearProgressIndicator(
                    progress = { item.progressFraction },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(3.dp),
                    color = SpatialPalette.ProgressActive,
                    trackColor = SpatialPalette.ProgressTrack
                )
            }
        }

        Column(
            modifier = Modifier.padding(horizontal = 3.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = item.title,
                fontSize = 13.5.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = SpatialPalette.TextPrimary,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = metaText,
                style = tabularNumberStyle(MaterialTheme.typography.labelSmall),
                color = SpatialPalette.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * 实时刮削与 AI 参与透明监控浮层（visionOS 烟熏磨砂玻璃卡）。
 */
@Composable
private fun ScrapeActivityDetailOverlay(
    state: CinemaUiState,
    onCancelTask: () -> Unit,
    onClose: () -> Unit
) {
    val progress = state.scrapeProgress
    val banner = state.activeTaskBanner
    val log = state.scrapeActivityLog
    val budget = state.aiTokenBudget
    val isTaskActive = banner?.isActive == true ||
        (progress != null && progress.phase != ScrapePhase.IDLE &&
            progress.phase != ScrapePhase.COMPLETED && progress.phase != ScrapePhase.FAILED)

    val phaseLabel = when {
        progress != null -> when (progress.phase) {
            ScrapePhase.IDLE -> "待命"
            ScrapePhase.LOCAL_METADATA -> "本地 NFO"
            ScrapePhase.TMDB_MATCHING -> "TMDB 匹配"
            ScrapePhase.AI_FALLBACK -> "AI 辅助解析"
            ScrapePhase.COMPLETED -> "刮削完成"
            ScrapePhase.FAILED -> "出现异常"
        }
        banner?.isActive == true -> "目录扫描"
        log.isNotEmpty() -> "最近记录"
        else -> "空闲待命"
    }

    val displayFraction: Float? = progress?.takeIf { it.totalCount > 0 }?.fraction ?: banner?.fraction
    val progressTitle = progress?.statusMessage?.takeIf { it.isNotBlank() }
        ?: banner?.title?.takeIf { it.isNotBlank() }
        ?: if (log.isNotEmpty()) "最近一次刮削任务已完成" else "当前无正在运行的扫描或刮削任务"
    val progressSubtitle = when {
        progress != null && progress.currentItemTitle.isNotBlank() ->
            "当前处理：${progress.currentItemTitle}（${progress.processedCount}/${progress.totalCount}）"
        progress != null && progress.totalCount > 0 ->
            "已处理 ${progress.processedCount} / ${progress.totalCount} 部 · 已命中 ${progress.matchedCount} 部"
        !banner?.detail.isNullOrBlank() -> banner?.detail.orEmpty()
        else -> "WebDAV 扫描与三层混合刮削（本地 NFO → TMDB → AI 辅助）的所有进度与明细都将在此实时展示。"
    }

    val logCounts = remember(log) {
        var nfo = 0
        var tmdb = 0
        var ai = 0
        var unmatched = 0
        for (entry in log) {
            if (!entry.matched) {
                unmatched++
            } else {
                when (entry.source) {
                    MetadataSource.LOCAL_NFO -> nfo++
                    MetadataSource.TMDB -> tmdb++
                    MetadataSource.AI_TMDB -> ai++
                    else -> Unit
                }
            }
        }
        intArrayOf(nfo, tmdb, ai, unmatched)
    }
    val localNfoCount = progress?.localNfoCount ?: logCounts[0]
    val tmdbCount = progress?.tmdbMatchedCount ?: logCounts[1]
    val aiCount = progress?.aiMatchedCount ?: logCounts[2]
    val unmatchedCount = progress?.failedCount ?: logCounts[3]

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}
            )
            .padding(horizontal = 48.dp, vertical = 34.dp),
        contentAlignment = Alignment.Center
    ) {
        val cardShape = RoundedCornerShape(30.dp)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 1280.dp)
                .clip(cardShape)
                .background(SpatialPalette.ModalGlassBrush)
                .border(1.15.dp, SpatialPalette.GlassRimBrush, cardShape)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(110.dp)
                    .align(Alignment.TopCenter)
                    .background(SpatialPalette.AmbientTopGlowBrush)
            )

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 32.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = SpatialPalette.TextPrimary,
                        modifier = Modifier.size(24.dp)
                    )
                    Text(
                        text = "实时刮削与 AI 监控明细",
                        style = MaterialTheme.typography.headlineMedium,
                        color = SpatialPalette.TextPrimary
                    )
                    Surface(
                        shape = SpatialPalette.PillShape,
                        color = when {
                            progress?.phase == ScrapePhase.AI_FALLBACK -> SpatialPalette.SuccessMint.copy(alpha = 0.16f)
                            progress?.phase == ScrapePhase.FAILED -> SpatialPalette.DangerRose.copy(alpha = 0.16f)
                            isTaskActive -> SpatialPalette.ActiveNavGlassBg
                            else -> SpatialPalette.ElevatedGlass
                        },
                        border = BorderStroke(
                            0.85.dp,
                            when {
                                progress?.phase == ScrapePhase.AI_FALLBACK -> SpatialPalette.SuccessMint.copy(alpha = 0.55f)
                                progress?.phase == ScrapePhase.FAILED -> SpatialPalette.DangerRose.copy(alpha = 0.55f)
                                else -> SpatialPalette.GlassBorder
                            }
                        )
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (isTaskActive) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(12.dp),
                                    strokeWidth = 1.6.dp,
                                    color = SpatialPalette.TextPrimary
                                )
                            }
                            Text(
                                text = phaseLabel,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = when {
                                    progress?.phase == ScrapePhase.AI_FALLBACK -> SpatialPalette.SuccessMint
                                    progress?.phase == ScrapePhase.FAILED -> SpatialPalette.DangerRose
                                    else -> SpatialPalette.TextPrimary
                                }
                            )
                        }
                    }

                    Spacer(modifier = Modifier.weight(1f))

                    SpatialModalCloseButton(
                        onClick = onClose,
                        label = "关闭",
                        compactSize = 42.dp,
                        compactIconSize = 20.dp,
                        handHeight = 54.dp
                    )
                }

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    color = SpatialPalette.ElevatedGlass,
                    border = BorderStroke(0.9.dp, SpatialPalette.GlassRimBrush)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 15.dp),
                        verticalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Text(
                                    text = progressTitle,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = SpatialPalette.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = progressSubtitle,
                                    style = tabularNumberStyle(MaterialTheme.typography.bodySmall),
                                    color = SpatialPalette.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (displayFraction != null) {
                                Text(
                                    text = "${(displayFraction.coerceIn(0f, 1f) * 100).toInt()}%",
                                    style = tabularNumberStyle(MaterialTheme.typography.headlineMedium),
                                    fontWeight = FontWeight.Bold,
                                    color = SpatialPalette.TextPrimary
                                )
                            }
                        }

                        if (displayFraction != null) {
                            LinearProgressIndicator(
                                progress = { displayFraction.coerceIn(0.02f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(CircleShape),
                                color = SpatialPalette.ProgressActive,
                                trackColor = SpatialPalette.ProgressTrack
                            )
                        } else if (isTaskActive) {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(CircleShape),
                                color = SpatialPalette.ProgressActive,
                                trackColor = SpatialPalette.ProgressTrack
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    ScrapeStatTile(
                        label = "本地 NFO 命中",
                        count = localNfoCount,
                        accent = SpatialPalette.TextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    ScrapeStatTile(
                        label = "TMDB 精准命中",
                        count = tmdbCount,
                        accent = SpatialPalette.TextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    ScrapeStatTile(
                        label = "AI 辅助命中",
                        count = aiCount,
                        accent = SpatialPalette.SuccessMint,
                        modifier = Modifier.weight(1f)
                    )
                    ScrapeStatTile(
                        label = "未匹配",
                        count = unmatchedCount,
                        accent = if (unmatchedCount > 0) SpatialPalette.WarningAmber else SpatialPalette.TextSecondary,
                        modifier = Modifier.weight(1f)
                    )
                }

                val aiConfigured = state.aiBaseUrl.isNotBlank() && state.aiApiKey.isNotBlank()
                val aiModelName = when {
                    state.aiModel.isNotBlank() -> state.aiModel
                    aiConfigured -> "OpenAI 兼容默认模型"
                    else -> "未配置"
                }
                val usedTokens = budget?.usedTokens ?: 0
                val limitTokens = budget?.dailyLimitTokens ?: AiTokenBudgetState.DEFAULT_DAILY_TOKEN_LIMIT
                val tokenFraction = budget?.usageFraction ?: 0f

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    color = SpatialPalette.ElevatedGlass,
                    border = BorderStroke(
                        0.95.dp,
                        if ((progress?.aiActiveCount ?: 0) > 0) {
                            SpatialPalette.SuccessMint.copy(alpha = 0.55f)
                        } else {
                            SpatialPalette.GlassBorder
                        }
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.AutoAwesome,
                                    contentDescription = null,
                                    tint = if ((progress?.aiActiveCount ?: 0) > 0) SpatialPalette.SuccessMint else SpatialPalette.TextPrimary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "AI 参与监控 · 模型：$aiModelName",
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = SpatialPalette.TextPrimary
                                )
                            }
                            Text(
                                text = when {
                                    (progress?.aiActiveCount ?: 0) > 0 -> "正在批量解析 ${progress?.aiActiveCount} 部疑难片名"
                                    budget?.isExhausted == true -> "今日配额已达上限"
                                    aiConfigured -> "AI 兜底已启用"
                                    else -> "未配置 AI 兜底"
                                },
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = when {
                                    (progress?.aiActiveCount ?: 0) > 0 -> SpatialPalette.SuccessMint
                                    budget?.isExhausted == true -> SpatialPalette.WarningAmber
                                    else -> SpatialPalette.TextSecondary
                                }
                            )
                        }

                        Text(
                            text = progress?.aiLastDetail?.takeIf { it.isNotBlank() }
                                ?: if (aiCount > 0) {
                                    "本轮 AI 已成功辅助解析 $aiCount 部疑难文件名并补全海报与简介。"
                                } else if (aiConfigured) {
                                    "仅当本地 NFO 与常规 TMDB 搜索均未命中时，自动将疑难文件名批量交由 AI 解析。"
                                } else {
                                    "当前未配置 AI 接口，可在「设置 → 刮削与扫描」中填写 OpenAI 兼容接口以启用疑难文件名智能辅助。"
                                },
                            style = MaterialTheme.typography.bodySmall,
                            color = SpatialPalette.TextSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = "今日 Token 消耗：$usedTokens / $limitTokens（调用 ${budget?.requestCount ?: 0} 批）",
                                style = tabularNumberStyle(MaterialTheme.typography.labelSmall),
                                color = SpatialPalette.TextMuted
                            )
                            LinearProgressIndicator(
                                progress = { tokenFraction.coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(4.dp)
                                    .clip(CircleShape),
                                color = if (budget?.isExhausted == true) SpatialPalette.WarningAmber else SpatialPalette.ProgressActive,
                                trackColor = SpatialPalette.ProgressTrack
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "实时刮削明细流",
                        style = MaterialTheme.typography.titleMedium,
                        color = SpatialPalette.TextPrimary
                    )
                    Text(
                        text = "最新 ${log.size} 条（仅本机内存展示，不写入导出日志）",
                        style = tabularNumberStyle(MaterialTheme.typography.labelSmall),
                        color = SpatialPalette.TextMuted
                    )
                }

                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    shape = RoundedCornerShape(18.dp),
                    color = SpatialPalette.DeepGlass,
                    border = BorderStroke(0.9.dp, SpatialPalette.GlassBorder)
                ) {
                    if (log.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "暂无刮削明细记录。在 WebDAV 媒体库触发扫描或刮削后，每部影片的匹配来源与 AI 解析细节会实时在此滚动呈现。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = SpatialPalette.TextMuted
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            itemsIndexed(
                                items = log,
                                key = { idx, entry -> "${idx}_${entry.itemId}_${entry.timestampMs}" },
                                contentType = { _, _ -> "scrape_log_row" }
                            ) { _, entry ->
                                ScrapeActivityLogRow(entry = entry)
                            }
                        }
                    }
                }

                HorizontalDivider(color = SpatialPalette.DividerHairline)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.End
                ) {
                    if (isTaskActive) {
                        SpatialSecondaryGlassButton(
                            text = "停止当前任务",
                            icon = Icons.Rounded.Stop,
                            accentColor = SpatialPalette.DangerRose,
                            containerColor = SpatialPalette.DangerRose.copy(alpha = 0.14f),
                            hoverContainerColor = SpatialPalette.DangerRose.copy(alpha = 0.24f),
                            height = 44.dp,
                            horizontalPadding = 18.dp,
                            onClick = onCancelTask
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                    }
                    SpatialPrimaryButton(
                        text = "关闭",
                        height = 44.dp,
                        horizontalPadding = 26.dp,
                        onClick = onClose
                    )
                }
            }
        }
    }
}

@Composable
private fun ScrapeStatTile(
    label: String,
    count: Int,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = SpatialPalette.ElevatedGlass,
        border = BorderStroke(0.85.dp, SpatialPalette.GlassRimBrush)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = label,
                fontSize = 12.5.sp,
                color = SpatialPalette.TextSecondary,
                maxLines = 1
            )
            Text(
                text = count.toString(),
                style = tabularNumberStyle(MaterialTheme.typography.headlineMedium),
                fontWeight = FontWeight.Bold,
                color = accent
            )
        }
    }
}

@Composable
private fun ScrapeActivityLogRow(entry: ScrapeActivityEntry) {
    val (sourceLabel, sourceTint, sourceBg) = when {
        !entry.matched -> Triple(
            "未匹配",
            SpatialPalette.WarningAmber,
            SpatialPalette.WarningAmber.copy(alpha = 0.14f)
        )
        entry.source == MetadataSource.LOCAL_NFO -> Triple(
            "本地 NFO",
            SpatialPalette.TextPrimary,
            SpatialPalette.SecondaryButtonBg
        )
        entry.source == MetadataSource.TMDB -> Triple(
            "TMDB",
            SpatialPalette.TextPrimary,
            SpatialPalette.ActiveNavGlassBg
        )
        entry.source == MetadataSource.AI_TMDB &&
            (entry.detail.contains("兜底") || entry.detail.contains("直接补全") || !entry.detail.contains("TMDB")) -> Triple(
            "AI 兜底",
            SpatialPalette.SuccessMint,
            SpatialPalette.SuccessMint.copy(alpha = 0.15f)
        )
        entry.source == MetadataSource.AI_TMDB || entry.aiInvolved -> Triple(
            "AI→TMDB",
            SpatialPalette.SuccessMint,
            SpatialPalette.SuccessMint.copy(alpha = 0.16f)
        )
        else -> Triple(
            "文件名",
            SpatialPalette.TextSecondary,
            SpatialPalette.ObsidianSurfaceSubtle
        )
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(SpatialPalette.ObsidianSurfaceSubtle)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = formatChineseClockTime(entry.timestampMs),
            style = tabularNumberStyle(MaterialTheme.typography.labelSmall),
            color = SpatialPalette.TextMuted
        )
        Surface(
            shape = SpatialPalette.PillShape,
            color = sourceBg,
            border = BorderStroke(0.65.dp, sourceTint.copy(alpha = 0.35f))
        ) {
            Text(
                text = sourceLabel,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = sourceTint,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
            )
        }
        Text(
            text = entry.displayTitle.ifBlank { entry.itemId },
            fontSize = 13.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = SpatialPalette.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 320.dp)
        )
        if (entry.detail.isNotBlank()) {
            Text(
                text = entry.detail,
                fontSize = 12.5.sp,
                color = SpatialPalette.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun CatalogLoadingNoticeCard(
    title: String,
    subtitle: String
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 20.dp),
        shape = RoundedCornerShape(24.dp),
        color = SpatialPalette.ElevatedGlass,
        border = BorderStroke(0.95.dp, SpatialPalette.GlassRimBrush)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 36.dp, horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(28.dp),
                color = SpatialPalette.TextPrimary,
                strokeWidth = 2.4.dp
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = SpatialPalette.TextPrimary
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = SpatialPalette.TextSecondary
            )
        }
    }
}

@Composable
private fun EmptyCatalogNoticeCard(
    isWebDavSource: Boolean,
    hasLibraries: Boolean,
    hasSearchQuery: Boolean,
    isFolderView: Boolean,
    onClearSearch: () -> Unit,
    onOpenWebDavBrowser: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 28.dp),
        shape = RoundedCornerShape(24.dp),
        color = SpatialPalette.ElevatedGlass,
        border = BorderStroke(0.95.dp, SpatialPalette.GlassRimBrush)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 44.dp, horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = when {
                    hasSearchQuery -> "未找到匹配的影片或剧集"
                    isFolderView -> "当前目录下暂无文件夹或可播放影片"
                    !hasLibraries && isWebDavSource -> "尚未收藏 WebDAV 媒体库目录"
                    !hasLibraries -> "尚未获取到媒体库内容"
                    else -> "当前媒体库暂无可播放内容"
                },
                style = MaterialTheme.typography.titleLarge,
                color = SpatialPalette.TextPrimary
            )
            Text(
                text = when {
                    hasSearchQuery -> "可以尝试更换关键词或清空当前搜索条件。"
                    isFolderView -> "可点击上方路径返回上级目录，或切换回「全部」视图浏览。"
                    !hasLibraries && isWebDavSource -> "请打开左侧「文件目录」浏览文件夹，并点亮星标将其挂载为媒体库。"
                    !hasLibraries -> "请检查服务器地址、网络连通性或登录账号权限。"
                    else -> "请确认服务器中该分类下已包含可识别的媒体文件。"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = SpatialPalette.TextSecondary
            )
            when {
                hasSearchQuery -> {
                    SpatialSecondaryGlassButton(
                        text = "清空搜索条件",
                        onClick = onClearSearch
                    )
                }
                !hasLibraries && isWebDavSource -> {
                    SpatialPrimaryButton(
                        text = "打开文件目录",
                        onClick = onOpenWebDavBrowser
                    )
                }
                !hasLibraries -> {
                    SpatialPrimaryButton(
                        text = "检查服务器设置",
                        onClick = onOpenSettings
                    )
                }
            }
        }
    }
}

private fun embyLibraryIcon(collectionType: String): ImageVector {
    return when (collectionType.lowercase(Locale.ROOT)) {
        "all" -> Icons.Rounded.VideoLibrary
        "movies" -> Icons.Rounded.Movie
        "tvshows" -> Icons.Rounded.LiveTv
        "vr", "homevideos", "musicvideos" -> Icons.Rounded.Vrpano
        "boxsets", "playlists" -> Icons.Rounded.VideoLibrary
        else -> Icons.Rounded.Folder
    }
}

internal fun detectVrBadge(item: MediaItem): String? {
    val detected = VideoProjectionDetector.detect(item.filePath ?: item.title)
    return when (detected.projection) {
        VideoProjection.VR180 -> when (detected.stereoLayout) {
            StereoLayout.SIDE_BY_SIDE -> "VR180 SBS"
            StereoLayout.TOP_BOTTOM -> "VR180 TB"
            StereoLayout.MONO -> "VR180"
        }
        VideoProjection.VR360 -> when (detected.stereoLayout) {
            StereoLayout.SIDE_BY_SIDE -> "VR360 SBS"
            StereoLayout.TOP_BOTTOM -> "VR360 TB"
            StereoLayout.MONO -> "VR360"
        }
        VideoProjection.FLAT_2D, VideoProjection.CURVED_2D -> when (detected.stereoLayout) {
            StereoLayout.SIDE_BY_SIDE -> "3D SBS"
            StereoLayout.TOP_BOTTOM -> "3D TB"
            StereoLayout.MONO -> null
        }
    }
}

internal fun formatTimeMs(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0L) / 1000L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}
