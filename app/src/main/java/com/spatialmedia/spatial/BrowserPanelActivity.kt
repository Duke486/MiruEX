package com.spatialmedia.spatial

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.core.content.ContextCompat
import com.spatialmedia.SpatialCinemaApp
import com.spatialmedia.domain.MicroScrubState
import com.spatialmedia.domain.VideoColorConfig
import com.spatialmedia.domain.VrAutofocusConfig
import com.spatialmedia.domain.VrStereoRuntimeSnapshot
import com.spatialmedia.ui.components.LocalHandTrackingActive
import com.spatialmedia.ui.components.PosterWallPanel
import com.spatialmedia.ui.state.CinemaUiState
import com.spatialmedia.ui.state.PlayerHudDrawer
import com.spatialmedia.ui.theme.SpatialCinemaTheme
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlin.math.hypot

private val DEFAULT_VIDEO_COLOR_CONFIG = VideoColorConfig()
private val DEFAULT_VR_AUTOFOCUS_CONFIG = VrAutofocusConfig()
private val DEFAULT_VR_STEREO_RUNTIME_SNAPSHOT = VrStereoRuntimeSnapshot()
private val DEFAULT_MICRO_SCRUB_STATE = MicroScrubState()

/**
 * 剥离仅用于播放器 HUD / VR180 立体遥测的高频状态字段：
 * Meta Spatial SDK 隐藏主浏览器面板时 `PanelDisplayBase.setVisible(false)` 不会暂停 Compose 重组，
 * 过滤掉浏览器 / 详情页 / 设置弹窗完全未读取的播放期高频字段，可杜绝观影期间后台 3.65MP 表面无谓重组。
 */
private fun CinemaUiState.withoutPlaybackTelemetry(): CinemaUiState = copy(
    screenDistanceMeters = CinemaUiState.DEFAULT_SCREEN_DISTANCE_METERS,
    screenScale = CinemaUiState.DEFAULT_SCREEN_SCALE,
    screenYawDeg = 0f,
    screenPitchDeg = 0f,
    isDraggingScreen = false,
    videoColorConfig = DEFAULT_VIDEO_COLOR_CONFIG,
    vrAutofocusConfig = DEFAULT_VR_AUTOFOCUS_CONFIG,
    vrStereoCompareOriginal = false,
    vrStereoRuntimeSnapshot = DEFAULT_VR_STEREO_RUNTIME_SNAPSHOT,
    playerHudVisible = true,
    playerHudDrawer = PlayerHudDrawer.NONE,
    playerHudLocked = false,
    playerQuickFeedback = null,
    recenterTrigger = 0L,
    nextEpisodeCountdownSec = null,
    nextEpisodeCandidate = null,
    playbackQueue = emptyList(),
    playbackQueueIndex = -1,
    autoPlayNextEnabled = true,
    nextQueueCandidate = null,
    microScrubState = DEFAULT_MICRO_SCRUB_STATE,
    voiceSearch = if (voiceSearch.audioLevel != 0f) voiceSearch.copy(audioLevel = 0f) else voiceSearch
)

/**
 * 承载主浏览器/海报墙/详情页/设置弹窗的独立 Android Activity 面板。
 *
 * 通过 Meta Spatial SDK 的 `ActivityPanelRegistration` 挂载为独立 Activity 窗口，
 * 从而获得完整的 Android Window 焦点与 Horizon OS 系统输入法（IME）支持，
 * 点击任意搜索框或服务器配置输入框均可原生唤起 Meta 虚拟键盘。
 * 同时拦截系统返回键防止面板 Activity 被默认销毁，统一路由至 ViewModel 的分层返回逻辑。
 */
class BrowserPanelActivity : ComponentActivity() {

    private var downX: Float = 0f
    private var downY: Float = 0f
    private var downDeviceId: Int = -1
    private var exceededJitterSlop: Boolean = false
    private val baseTouchSlopPx: Float by lazy {
        ViewConfiguration.get(this).scaledTouchSlop.toFloat()
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        return ThumbstickScrollAxisFilter.dispatchFilteredScroll(ev) { sanitized ->
            super.dispatchGenericMotionEvent(sanitized)
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.pointerCount == 1) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.x
                    downY = ev.y
                    downDeviceId = ev.deviceId
                    exceededJitterSlop = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!exceededJitterSlop && ev.deviceId == downDeviceId) {
                        val isAntiDriftActive = ControllerDriftFilter.isLeftHandDevice(ev.deviceId)
                            ?.let { ControllerDriftFilter.isHandAntiDriftActive(it) } == true
                        if (isAntiDriftActive) {
                            val dist = hypot((ev.x - downX).toDouble(), (ev.y - downY).toDouble()).toFloat()
                            val tol = ControllerDriftFilter.clickJitterTolerancePx(ev.deviceId, baseTouchSlopPx)
                            if (dist < tol) {
                                return true
                            }
                            exceededJitterSlop = true
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    exceededJitterSlop = false
                    downDeviceId = -1
                }
            }
        } else {
            exceededJitterSlop = true
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val viewModel = (application as SpatialCinemaApp).cinemaViewModel

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    viewModel.handleBackAction()
                }
            }
        )

        setContent {
            SpatialCinemaTheme {
                // 观影期间隐藏的 3.65MP 浏览器面板完全冻结状态推送（0 重组），退出播放瞬间恢复最新快照；
                // 语音录音期间 12.5Hz 音频电平通过独立 StateFlow 下发至绘制期 lambda，杜绝整页重组。
                val browserUiStateFlow = remember(viewModel) {
                    combine(
                        viewModel.uiState,
                        viewModel.playerState.map { it.isActive }.distinctUntilChanged()
                    ) { ui, isPlayerActive ->
                        if (isPlayerActive) null else ui.withoutPlaybackTelemetry()
                    }.filterNotNull().distinctUntilChanged()
                }
                val uiState by browserUiStateFlow.collectAsState(
                    initial = remember(viewModel) {
                        viewModel.uiState.value.withoutPlaybackTelemetry()
                    }
                )
                val voiceAudioLevelState = viewModel.voiceAudioLevel.collectAsState()
                CompositionLocalProvider(LocalHandTrackingActive provides uiState.isHandTrackingActive) {
                PosterWallPanel(
                    state = uiState,
                    onUpdateSearch = viewModel::updateSearch,
                    onUpdateSort = viewModel::updateSort,
                    onToggleSortDirection = viewModel::toggleSortDirection,
                    onUpdateSortDirection = viewModel::updateSortDirection,
                    onToggleVoiceSearch = {
                        if (uiState.voiceSearch.isActive) {
                            viewModel.finishVoiceSearch()
                        } else if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                            viewModel.toggleVoiceSearch()
                        } else {
                            // 严格交由主 VR 显示器宿主 MainActivity 发起系统权限窗，杜绝虚拟屏触发 BlockedAppStreamingActivity
                            viewModel.requestRecordAudioPermissionFromHost()
                        }
                    },
                    onFinishVoiceSearch = viewModel::finishVoiceSearch,
                    onCancelVoiceSearch = viewModel::cancelVoiceSearch,
                    onSaveVoiceAsrSettings = viewModel::saveVoiceAsrSettings,
                    onTestVoiceAsrConnection = viewModel::testVoiceAsrConnection,
                    onClearVoiceAsrNotice = viewModel::clearVoiceAsrNotice,
                    onSelectMovies = viewModel::selectMovies,
                    onSelectShows = viewModel::selectShows,
                    onRefreshHomeRandomPicks = viewModel::refreshHomeRandomPicks,
                    onOpenItem = viewModel::openItemDetail,
                    onCloseItem = viewModel::closeItemDetail,
                    onSelectSeason = viewModel::selectSeason,
                    onPlayItem = viewModel::playItem,
                    onPlayEpisode = viewModel::playEpisode,
                    onPlayMediaPart = viewModel::playMediaPart,
                    onOpenCollection = viewModel::openCollection,
                    onCloseCollection = viewModel::closeCollection,
                    onDismissStatus = viewModel::clearStatusMessage,
                    onCloseSettings = viewModel::closeSettings,
                    onOpenSettings = viewModel::openSettings,
                    onAddOrUpdateServer = viewModel::addOrUpdateServer,
                    onSaveServerOnly = viewModel::saveServerOnly,
                    onClearServerFormNotice = viewModel::clearServerFormNotice,
                    onSwitchServer = viewModel::switchServer,
                    onDeleteServer = viewModel::deleteServer,
                    onToggleLanImport = viewModel::toggleLanImportServer,
                    onUpdateSubtitleFontSize = viewModel::updateSubtitleFontSize,
                    onUpdateSubtitleBgAlpha = viewModel::updateSubtitleBgAlpha,
                    onUpdateSubtitleDistance = viewModel::updateSubtitleDistance,
                    onUpdateSubtitleVerticalOffset = viewModel::updateSubtitleVerticalOffset,
                    onExportRedactedLog = viewModel::exportRedactedLog,
                    onSaveScraperSettings = viewModel::saveScraperSettings,
                    onClearScraperNotice = viewModel::clearScraperNotice,
                    onTriggerWebDavRescrape = viewModel::triggerWebDavRescrape,
                    onManualRematchTmdb = viewModel::manualRematchItemByTmdbId,
                    onOpenWebDavBrowser = viewModel::openWebDavDirectoryBrowser,
                    onOpenWebDavShortcut = viewModel::openWebDavPinnedShortcut,
                    onNavigateWebDavDir = viewModel::navigateWebDavDirectory,
                    onNavigateWebDavUp = viewModel::navigateWebDavUp,
                    onToggleFavoriteWebDavDir = viewModel::toggleFavoriteWebDavDir,
                    onTogglePinnedWebDavDir = viewModel::togglePinnedWebDavDir,
                    onSelectWebDavCategoryFilter = viewModel::setWebDavCategoryFilter,
                    onSelectWebDavGenreFilter = viewModel::setWebDavGenreFilter,
                    onSelectWebDavBrowseLayout = viewModel::setWebDavBrowseLayout,
                    onPlayWebDavFileDirectly = viewModel::playWebDavFileDirectly,
                    onCloseWebDavBrowser = viewModel::closeWebDavDirectoryBrowser,
                    onRefreshLibrary = viewModel::refreshCurrentLibrary,
                    onRetryConnection = viewModel::retryActiveServerConnection,
                    onLoadMore = viewModel::loadMoreItems,
                    onSaveScrollPosition = viewModel::saveScrollPosition,
                    getSavedScrollAnchor = viewModel::getSavedScrollAnchor,
                    onSelectLibrary = viewModel::selectLibrary,
                    onSelectLibraryViewMode = viewModel::selectLibraryViewMode,
                    onUpdateEmbyPosterAspect = viewModel::updateEmbyPosterAspect,
                    onOpenEmbyFolder = viewModel::openEmbyFolder,
                    onNavigateEmbyFolderCrumb = viewModel::navigateEmbyFolderCrumb,
                    onNavigateEmbyFolderUp = viewModel::navigateEmbyFolderUp,
                    onShuffleLibrary = viewModel::shuffleCurrentLibrary,
                    onUpdateEpisodeViewMode = viewModel::updateEpisodeViewMode,
                    onUpdateWebDavScanPolicy = viewModel::updateWebDavScanPolicy,
                    onTriggerWebDavScan = viewModel::triggerWebDavScan,
                    onToggleWholeWebDavAsLibrary = viewModel::toggleWholeWebDavAsLibrary,
                    onCancelActiveTask = viewModel::cancelActiveLibraryTask,
                    onClearWebDavCache = viewModel::clearWebDavMetadataCache,
                    onSetShowScrapeDetailSheet = viewModel::setShowScrapeDetailSheet,
                    onSubmitPrivacyPin = viewModel::submitPrivacyPin,
                    onDismissPrivacyPin = viewModel::dismissPrivacyPinModal,
                    onRequestUnlockServer = viewModel::requestUnlockForServer,
                    onSetPrivacyPin = viewModel::setPrivacyPin,
                    onRemovePrivacyPin = viewModel::removePrivacyPin,
                    onRelockPrivacySession = viewModel::relockPrivacySession,
                    onToggleServerLocked = viewModel::toggleServerLocked,
                    onUpdateControllerAntiDrift = viewModel::updateControllerAntiDrift,
                    onSetHandMicrogesturesEnabled = viewModel::setHandMicrogesturesEnabled,
                    onSetHideControllersDuringPlayback = viewModel::setHideControllersDuringPlayback,
                    onUpdateBrowserDistance = viewModel::setBrowserDistance,
                    onUpdateBrowserScale = viewModel::setBrowserScale,
                    onResetBrowserDisplay = viewModel::resetBrowserDisplaySettings,
                    voiceAudioLevelProvider = { voiceAudioLevelState.value }
                )
                }
            }
        }
    }

    override fun onStop() {
        (application as? SpatialCinemaApp)?.cinemaViewModel?.flushHomeSnapshot(blocking = false)
        super.onStop()
    }
}
