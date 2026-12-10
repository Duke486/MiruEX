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
import androidx.core.content.ContextCompat
import com.spatialmedia.SpatialCinemaApp
import com.spatialmedia.ui.components.LocalHandTrackingActive
import com.spatialmedia.ui.components.PosterWallPanel
import com.spatialmedia.ui.theme.SpatialCinemaTheme
import kotlin.math.hypot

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
                val uiState by viewModel.uiState.collectAsState()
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
                    onResetBrowserDisplay = viewModel::resetBrowserDisplaySettings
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
