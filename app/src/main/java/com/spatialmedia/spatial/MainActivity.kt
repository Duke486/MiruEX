package com.spatialmedia.spatial

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Looper
import android.view.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.ComposeView
import com.spatialmedia.ui.components.LocalHandTrackingActive
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.meta.spatial.compose.ComposeFeature
import com.meta.spatial.compose.ComposeViewPanelRegistration
import com.meta.spatial.core.Entity
import com.meta.spatial.core.Pose
import com.meta.spatial.core.Quaternion
import com.meta.spatial.core.SpatialFeature
import com.meta.spatial.core.SpatialSDKExperimentalAPI
import com.meta.spatial.core.SystemBase
import com.meta.spatial.core.Vector2
import com.meta.spatial.core.Vector3
import com.meta.spatial.runtime.HitInfo
import com.meta.spatial.runtime.InputListener
import com.meta.spatial.runtime.MicrogestureBits
import com.meta.spatial.runtime.PanelSceneObject
import com.meta.spatial.runtime.PanelShapeLayerBlendType
import com.meta.spatial.runtime.ReferenceSpace
import com.meta.spatial.runtime.SceneObject
import com.meta.spatial.runtime.SemanticType
import com.meta.spatial.runtime.SessionState
import com.meta.spatial.runtime.StereoMode
import com.meta.spatial.toolkit.ActivityPanelRegistration
import com.meta.spatial.toolkit.AppSystemActivity
import com.meta.spatial.toolkit.AvatarAttachment
import com.meta.spatial.toolkit.AvatarSystem
import com.meta.spatial.toolkit.CylinderShapeOptions
import com.meta.spatial.toolkit.DpPerMeterDisplayOptions
import com.meta.spatial.toolkit.Equirect180ShapeOptions
import com.meta.spatial.toolkit.Equirect360ShapeOptions
import com.meta.spatial.toolkit.Hittable
import com.meta.spatial.toolkit.MediaPanelRenderOptions
import com.meta.spatial.toolkit.MediaPanelSettings
import com.meta.spatial.toolkit.MeshCollision
import com.meta.spatial.toolkit.MicrogestureListenerHandle
import com.meta.spatial.toolkit.MicrogesturesSystem
import com.meta.spatial.toolkit.Panel
import com.meta.spatial.toolkit.PanelInputOptions
import com.meta.spatial.toolkit.PanelRegistration
import com.meta.spatial.toolkit.PanelRenderMode
import com.meta.spatial.toolkit.PanelStyleOptions
import com.meta.spatial.toolkit.PixelDisplayOptions
import com.meta.spatial.toolkit.QuadShapeOptions
import com.meta.spatial.toolkit.Scale
import com.meta.spatial.toolkit.Transform
import com.meta.spatial.toolkit.UIPanelRenderOptions
import com.meta.spatial.toolkit.UIPanelSettings
import com.meta.spatial.toolkit.VideoSurfacePanelRegistration
import com.meta.spatial.toolkit.Visible
import com.meta.spatial.vr.LocomotionSystem
import com.meta.spatial.vr.VRFeature
import com.spatialmedia.R
import com.spatialmedia.SpatialCinemaApp
import com.spatialmedia.domain.EnvironmentMode
import com.spatialmedia.domain.StereoLayout
import com.spatialmedia.domain.VideoFormatSpec
import com.spatialmedia.domain.VideoProjection
import com.spatialmedia.domain.VrStereoRuntimeSnapshot
import com.spatialmedia.player.DEFAULT_VIDEO_ASPECT_RATIO
import com.spatialmedia.player.HandMicrogestureAction
import com.spatialmedia.player.HandMicrogestureController
import com.spatialmedia.player.HandMicrogestureType
import com.spatialmedia.player.PlayerUiState
import com.spatialmedia.player.VideoAspectRatioCalculator
import com.spatialmedia.player.VideoStereoShaderMath
import com.spatialmedia.ui.components.NavRailPanel
import com.spatialmedia.ui.components.PlayerHudDrawerPanel
import com.spatialmedia.ui.components.PlayerHudPanel
import com.spatialmedia.ui.components.SubtitleOverlayPanel
import com.spatialmedia.ui.state.CinemaUiState
import com.spatialmedia.ui.state.CinemaViewModel
import com.spatialmedia.ui.state.PlayerHudDrawer
import com.spatialmedia.ui.theme.SpatialCinemaTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Meta Quest 3 空间主入口（Meta Spatial SDK 0.15.0）。
 *
 * 空间布局与交互原则：
 * - 使用 `ReferenceSpace.LOCAL` 坐标系（x=0, y=0 为实时眼高，forward=+Z），不私自偏移/跳变视角；
 *   用户长按右手柄 Meta 键即可由 Horizon OS 原生重置整个空间视角。
 * - 主浏览器面板使用 ActivityPanelRegistration（BrowserPanelActivity），确保点击搜索框与
 *   服务器输入框时可原生唤起 Meta Quest 系统虚拟输入法（IME）。
 * - 主屏位于 Vision Pro 级宏阔微曲面默认视距 1.85m（2.12m × 1.50m，曲率半径 2.15m，700 dp/m，
 *   逻辑视口 1484dp × 1050dp / 2271×1607px），左翼导航栏（0.40m × 1.50m）同弧紧贴。
 */
class MainActivity : AppSystemActivity() {

    private lateinit var viewModel: CinemaViewModel
    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var mainBrowserEntity: Entity? = null
    private var navRailEntity: Entity? = null
    private var playerHudEntity: Entity? = null
    private var playerDrawerEntity: Entity? = null
    private var subtitlesEntity: Entity? = null
    private var subtitlesPanelSceneObject: PanelSceneObject? = null

    private var environment3DManager: SpatialEnvironment3DManager? = null
    @Volatile
    private var videoAmbientTee: VideoAmbientSurfaceTee? = null
    private var videoAmbientTeeFailedForSurface: Surface? = null
    private var videoAmbientTeeJob: Job? = null
    private var videoAmbientTeePendingSurface: Surface? = null
    private var videoAmbientTeeGeneration: Long = 0L

    private var activeVideoEntity: Entity? = null
    private var activeVideoPanelSceneObject: PanelSceneObject? = null
    private var activeVideoSurface: Surface? = null
    @Volatile
    private var activeVideoFormat: VideoFormatSpec? = null
    private var activeVideoSpecKey: String? = null

    // VR180/3D 近距自动对焦实时注视坐标、物理瞳距与暂停态静态帧唤醒状态
    @Volatile
    private var lastGazeRoiU: Float = 0.5f
    @Volatile
    private var lastGazeRoiV: Float = 0.5f
    @Volatile
    private var lastMeasuredUserIpdMeters: Float = VideoStereoShaderMath.DEFAULT_USER_IPD_METERS
    private var pausedTeeWakeupJob: Job? = null
    @Volatile
    private var desiredVideoAspectRatio: Float = DEFAULT_VIDEO_ASPECT_RATIO
    private var appliedVideoAspectRatio: Float = DEFAULT_VIDEO_ASPECT_RATIO

    // 空间实体状态缓存：仅当目标可见性/碰撞态/变换实际改变时才触发 JNI setComponent，彻底消除全局卡顿
    private var cachedMainBrowserVisible: Boolean? = null
    private var cachedNavRailVisible: Boolean? = null
    private var cachedHudVisible: Boolean? = null
    private var cachedHudInteractive: Boolean? = null
    private var cachedHudScale: Float = Float.NaN
    private var cachedDrawerVisible: Boolean? = null
    private var cachedSubtitlesVisible: Boolean? = null
    private var cachedShowControllers: Boolean? = null
    private var cachedShowHands: Boolean? = null

    private var lastAppliedVideoProjection: VideoProjection? = null
    private var lastAppliedVideoDistanceMeters: Float = Float.NaN
    private var lastAppliedVideoScale: Float = Float.NaN
    private var lastAppliedVideoYawDeg: Float = Float.NaN
    private var lastAppliedVideoPitchDeg: Float = Float.NaN

    private var lastAppliedOrbitYawDeg: Float = Float.NaN
    private var lastAppliedOrbitPitchDeg: Float = Float.NaN
    private var lastAppliedOrbitHandMode: Boolean? = null

    private var lastAppliedBrowserYawDeg: Float = Float.NaN
    private var lastAppliedBrowserPitchDeg: Float = Float.NaN
    private var lastAppliedBrowserDistanceMeters: Float = Float.NaN
    private var lastAppliedBrowserScale: Float = Float.NaN

    private var lastAppliedSubYawDeg: Float = Float.NaN
    private var lastAppliedSubPitchDeg: Float = Float.NaN
    private var lastAppliedSubDistanceMeters: Float = Float.NaN
    private var lastAppliedSubVerticalOffsetDeg: Float = Float.NaN
    private var lastAppliedSubScaleFactor: Float = Float.NaN
    private var lastAppliedSubScreenDistanceMeters: Float = Float.NaN
    private var lastAppliedSubScreenScale: Float = Float.NaN
    private var lastAppliedSubVideoAspectRatio: Float = Float.NaN
    private var lastAppliedSubProjection: VideoProjection? = null
    private var lastAppliedSubIsCurved: Boolean = false
    private var lastAppliedSubBaseCylinderRadiusM: Float = Float.NaN

    @Volatile
    private var desiredStereoMode: StereoMode = StereoMode.None

    private var lastSampledAmbientUrl: String? = null
    private var ambientPaletteJob: Job? = null
    private var wasPlayingBeforeMenu: Boolean = false
    private var wasPausedBySystemMenu: Boolean = false
    private var spatialResourcesTornDown: Boolean = false

    // Quest 3 手势追踪微手势与空间输入系统句柄（随生命周期注册与释放）
    private val handMicrogestureController = HandMicrogestureController()
    private var microgestureListenerHandle: MicrogestureListenerHandle? = null
    private var cinemaInputSystem: CinemaInputSystem? = null

    // 由 Meta SDK 原生 PanelSceneObject.addInputListener 维护的指针悬停集合（同时兼容手柄与手势追踪）
    private val hoveredBrowserPointers = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
    private val hoveredNavRailPointers = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
    private val hoveredHudPointers = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
    private val hoveredDrawerPointers = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()

    // 90Hz 渲染循环实时银幕环绕角（侧扳机拖拽期间直驱 Spatial 实体，松开或复位时与 ViewModel 同步）
    @Volatile
    private var liveScreenYawDeg: Float = 0f
    @Volatile
    private var liveScreenPitchDeg: Float = 0f
    @Volatile
    private var isGripDraggingScreen: Boolean = false
    private var lastOrbitUiSyncMs: Long = 0L

    // 90Hz 渲染循环实时主界面环绕角（主界面侧扳机拖拽期间直驱主屏与左翼导航栏协同环绕）
    @Volatile
    private var liveBrowserYawDeg: Float = 0f
    @Volatile
    private var liveBrowserPitchDeg: Float = 0f
    @Volatile
    private var isGripDraggingBrowser: Boolean = false

    override fun registerFeatures(): List<SpatialFeature> {
        return listOf(
            // 显式关闭 handMicrogestureLocomotion：SDK 0.15.0 默认开启会注册 HandMicrogestureLocomotionSystem，
            // 导致搓手指微手势移动视角并让 ISDK 射线冻结；本应用自定义微手势播控。
            VRFeature(this, handMicrogestureLocomotion = false),
            ComposeFeature()
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        viewModel = (application as SpatialCinemaApp).cinemaViewModel
        super.onCreate(savedInstanceState)
        // 按 Meta 官方 PremiumMediaSample / UISetSample 规范注销 LocomotionSystem，
        // 避免摇杆误触导致镜头在空间里漂移
        runCatching { systemManager.unregisterSystem<LocomotionSystem>() }
        // 运行时权限（如 RECORD_AUDIO）必须由运行在主 VR 显示器的 MainActivity 发起，
        // 严禁在 ActivityPanelRegistration 虚拟屏（BrowserPanelActivity）调用，否则会被 Horizon OS 拦截为品红 BlockedAppStreamingActivity
        viewModel.registerRecordAudioPermissionRequester {
            runOnUiThread {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    viewModel.startVoiceSearch()
                } else {
                    ActivityCompat.requestPermissions(
                        this,
                        arrayOf(Manifest.permission.RECORD_AUDIO),
                        REQUEST_CODE_RECORD_AUDIO
                    )
                }
            }
        }
        // 监听 ExoPlayer 权威跳进度首帧信号，驱动 VideoAmbientSurfaceTee 在第 0 帧即瞬时对齐近距对焦减压
        viewModel.setOnPostSeekVideoFrameListener {
            videoAmbientTee?.notifyPostSeekFrameIncoming()
        }
    }

    @Suppress("DEPRECATION")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CODE_RECORD_AUDIO) {
            val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
            if (granted) {
                viewModel.startVoiceSearch()
            } else {
                viewModel.onVoiceSearchPermissionDenied()
            }
        }
    }

    override fun onSessionStateChanged(state: SessionState) {
        super.onSessionStateChanged(state)
        when (state) {
            SessionState.VISIBLE,
            SessionState.SYNCHRONIZED -> {
                if (!wasPausedBySystemMenu) {
                    val playing = viewModel.playerState.value.isPlaying
                    wasPlayingBeforeMenu = playing
                    if (playing) {
                        wasPausedBySystemMenu = true
                        viewModel.togglePlayPause()
                    }
                }
            }
            SessionState.STOPPING,
            SessionState.EXITING,
            SessionState.LOSS_PENDING -> {
                if (viewModel.playerState.value.isPlaying) {
                    viewModel.togglePlayPause()
                }
                wasPlayingBeforeMenu = false
                wasPausedBySystemMenu = false
            }
            SessionState.FOCUSED -> {
                syncAvatarVisibility(
                    viewModel.uiState.value,
                    viewModel.playerState.value,
                    forceApply = true
                )
                if (viewModel.playerState.value.isActive) {
                    val surface = activeVideoSurface
                    if (surface != null) {
                        if (surface.isValid) {
                            // 严格经由 syncVideoSurfaceRouting 重绑，绝不绕过 GPU HDR 映射与氛围光分流器
                            syncVideoSurfaceRouting(viewModel.uiState.value, viewModel.playerState.value)
                        } else {
                            spawnVideoEntityForFormat(
                                viewModel.playerState.value.activeFormat,
                                viewModel.uiState.value,
                                viewModel.playerState.value.videoAspectRatio
                            )
                        }
                    }
                }
                val shouldResume = wasPlayingBeforeMenu
                wasPlayingBeforeMenu = false
                wasPausedBySystemMenu = false
                if (shouldResume && !viewModel.playerState.value.isPlaying && viewModel.playerState.value.isActive) {
                    viewModel.togglePlayPause()
                }
            }
            else -> Unit
        }
    }

    override fun registerPanels(): List<PanelRegistration> {
        val transparentStyle = PanelStyleOptions(themeResourceId = R.style.PanelAppThemeTransparent)
        val alphaBlendRendering = UIPanelRenderOptions(
            renderMode = PanelRenderMode.Layer(
                layerBlendType = PanelShapeLayerBlendType.ALPHA_BLEND
            )
        )
        // 播控与抽屉面板使用 SDK 默认 clickButtons（ButtonA | ButtonX | ButtonTriggerL | ButtonTriggerR）：
        // SDK 0.15.0 HandsHSR::update 将手追食指捏合映射为 ButtonX（左）/ ButtonA（右），绝不产生 Trigger，
        // 物理手柄悬停播控/抽屉时由 CinemaInputSystem 抑制全局 A/X 防止双触发。
        val defaultPanelInput = PanelInputOptions()
        // 字幕与全景视频面板纯展示不消费任何点击按钮，配合 Hittable(NoCollision) 彻底穿透射线
        val nonInteractiveInput = PanelInputOptions(clickButtons = 0)

        return listOf(
            // 1. 中央大曲率沉浸式主面板（ActivityPanelRegistration：支持原生 Meta 系统虚拟键盘 IME + ALPHA_BLEND 真半透混合）
            ActivityPanelRegistration(
                R.id.panel_main_browser,
                { BrowserPanelActivity::class.java },
                {
                    UIPanelSettings(
                        shape = CylinderShapeOptions(
                            radius = BROWSER_CYLINDER_RADIUS_M,
                            width = BROWSER_WIDTH_M,
                            height = BROWSER_HEIGHT_M
                        ),
                        rendering = alphaBlendRendering,
                        style = transparentStyle,
                        display = DpPerMeterDisplayOptions(
                            dpPerMeter = UI_DP_PER_METER,
                            resolutionScale = UI_RESOLUTION_SCALE
                        )
                    )
                },
                { panelSceneObject, _ ->
                    panelSceneObject.addInputListener(createHoverTracker(hoveredBrowserPointers))
                }
            ),

            // 2. 左翼导航栏（与主屏同高度、同 DPI、同圆弧曲面衔接）
            ComposeViewPanelRegistration(
                R.id.panel_nav_rail,
                { _, context ->
                    ComposeView(context).apply {
                        setContent {
                            SpatialCinemaTheme {
                                val initialNavUiState = remember { viewModel.uiState.value }
                                val uiState by remember {
                                    viewModel.uiState.distinctUntilChanged(SpatialOverlayPolicy::navRailUiStateEquivalent)
                                }.collectAsState(initial = initialNavUiState)
                                CompositionLocalProvider(LocalHandTrackingActive provides uiState.isHandTrackingActive) {
                                    NavRailPanel(
                                        state = uiState,
                                        onToggleEnvironment = viewModel::toggleEnvironmentMode,
                                        onSelectEnvironment = viewModel::setEnvironmentMode,
                                        onSelectHome = viewModel::selectHome,
                                        onSelectMovies = viewModel::selectMovies,
                                        onSelectShows = viewModel::selectShows,
                                        onSelectLibrary = viewModel::selectLibrary,
                                        onSwitchServer = viewModel::switchServer,
                                        onOpenSettings = viewModel::toggleSettings,
                                        onOpenWebDavBrowser = viewModel::openWebDavFilesFromNavRail,
                                        onOpenWebDavShortcut = viewModel::openWebDavPinnedShortcut,
                                        onNavigateBack = viewModel::handleBackAction,
                                        hoveredEntityIds = hoveredNavRailPointers
                                    )
                                }
                            }
                        }
                    }
                },
                {
                    UIPanelSettings(
                        shape = QuadShapeOptions(
                            width = NAV_RAIL_WIDTH_M,
                            height = NAV_RAIL_HEIGHT_M
                        ),
                        rendering = alphaBlendRendering,
                        style = transparentStyle,
                        display = DpPerMeterDisplayOptions(
                            dpPerMeter = UI_DP_PER_METER,
                            resolutionScale = UI_RESOLUTION_SCALE
                        )
                    )
                },
                { _, panelSceneObject, _ ->
                    panelSceneObject.addInputListener(createHoverTracker(hoveredNavRailPointers))
                }
            ),

            // 3. 底部紧凑主控栏（1.22m × 0.275m @ 800 dp/m -> 976dp × 220dp，兼容手柄与手追大控件 + 微进度浮囊；zIndex = 2）
            ComposeViewPanelRegistration(
                R.id.panel_player_hud,
                { _, context ->
                    ComposeView(context).apply {
                        setContent {
                            SpatialCinemaTheme {
                                val initialHudStaticPair = remember {
                                    val initUi = viewModel.uiState.value
                                    val initPlayer = viewModel.playerState.value
                                    initUi to SpatialOverlayPolicy.normalizeHudStaticPlayerState(initUi, initPlayer)
                                }
                                val hudStaticPair by remember {
                                    combine(
                                        viewModel.uiState.distinctUntilChanged(SpatialOverlayPolicy::playerHudUiStateEquivalent),
                                        viewModel.playerState
                                    ) { ui, player ->
                                        ui to SpatialOverlayPolicy.normalizeHudStaticPlayerState(ui, player)
                                    }.distinctUntilChanged { (uiA, playerA), (uiB, playerB) ->
                                        SpatialOverlayPolicy.playerHudUiStateEquivalent(uiA, uiB) && playerA == playerB
                                    }
                                }.collectAsState(initial = initialHudStaticPair)
                                val initialHudClock = remember {
                                    val normalized = SpatialOverlayPolicy.normalizeHudPlayerState(
                                        viewModel.uiState.value,
                                        viewModel.playerState.value
                                    )
                                    normalized.positionMs to normalized.durationMs
                                }
                                val hudLiveClockState = remember {
                                    combine(
                                        viewModel.uiState.distinctUntilChanged(SpatialOverlayPolicy::playerHudUiStateEquivalent),
                                        viewModel.playerState
                                    ) { ui, player ->
                                        val normalized = SpatialOverlayPolicy.normalizeHudPlayerState(ui, player)
                                        normalized.positionMs to normalized.durationMs
                                    }.distinctUntilChanged()
                                }.collectAsState(initial = initialHudClock)
                                val (uiState, playerState) = hudStaticPair
                                val hasPreviousEpisode = remember(
                                    uiState.playbackQueue,
                                    uiState.playbackQueueIndex,
                                    uiState.episodes,
                                    uiState.activeEpisodeId
                                ) { viewModel.hasPreviousEpisode() }
                                val hasNextEpisode = remember(
                                    uiState.playbackQueue,
                                    uiState.playbackQueueIndex,
                                    uiState.episodes,
                                    uiState.activeEpisodeId
                                ) { viewModel.hasNextEpisode() }
                                CompositionLocalProvider(LocalHandTrackingActive provides uiState.isHandTrackingActive) {
                                    PlayerHudPanel(
                                        cinemaState = uiState,
                                        playerState = playerState,
                                        onTogglePlayPause = viewModel::togglePlayPause,
                                        onSeekTo = viewModel::seekTo,
                                        onSeekBy = viewModel::seekBy,
                                        onToggleEnvironment = viewModel::toggleEnvironmentMode,
                                        onSelectEnvironment = viewModel::setEnvironmentMode,
                                        onSelectDrawer = viewModel::setPlayerHudDrawer,
                                        onToggleLock = viewModel::togglePlayerHudLock,
                                        onUserInteract = viewModel::keepPlayerHudAlive,
                                        onPlayPreviousEpisode = viewModel::playPreviousEpisode,
                                        onPlayNextEpisode = viewModel::playNextEpisode,
                                        hasPreviousEpisode = hasPreviousEpisode,
                                        hasNextEpisode = hasNextEpisode,
                                        onExitPlayer = viewModel::closePlayer,
                                        positionMsProvider = { hudLiveClockState.value.first },
                                        durationMsProvider = { hudLiveClockState.value.second }
                                    )
                                }
                            }
                        }
                    }
                },
                {
                    UIPanelSettings(
                        shape = QuadShapeOptions(
                            width = HUD_WIDTH_M,
                            height = HUD_HEIGHT_M
                        ),
                        rendering = alphaBlendRendering,
                        style = transparentStyle,
                        input = defaultPanelInput,
                        display = DpPerMeterDisplayOptions(
                            dpPerMeter = HUD_DP_PER_METER,
                            resolutionScale = UI_RESOLUTION_SCALE
                        )
                    )
                },
                { _, panelSceneObject, _ ->
                    runCatching { panelSceneObject.layer?.setZIndex(2) }
                    panelSceneObject.addInputListener(
                        createHoverTracker(
                            targetSet = hoveredHudPointers,
                            onEnter = { activityScope.launch { viewModel.keepPlayerHudAlive() } }
                        )
                    )
                }
            ),

            // 3.5 独立播控抽屉与连播倒计时面板（仅抽屉/倒计时开启时 Visible + LineTest，收起后完全透明穿透不挡光线）
            ComposeViewPanelRegistration(
                R.id.panel_player_drawer,
                { _, context ->
                    ComposeView(context).apply {
                        setContent {
                            SpatialCinemaTheme {
                                val initialDrawerUiState = remember { viewModel.uiState.value }
                                val uiState by remember {
                                    viewModel.uiState.distinctUntilChanged(SpatialOverlayPolicy::playerDrawerUiStateEquivalent)
                                }.collectAsState(initial = initialDrawerUiState)
                                val initialDrawerPlayerState = remember {
                                    viewModel.playerState.value.copy(
                                        positionMs = 0L,
                                        durationMs = 0L,
                                        bufferingSpeedBytesPerSec = 0L,
                                        currentSubtitleText = "",
                                        subtitleCues = emptyList()
                                    )
                                }
                                val playerState by remember {
                                    viewModel.playerState
                                        .map {
                                            it.copy(
                                                positionMs = 0L,
                                                durationMs = 0L,
                                                bufferingSpeedBytesPerSec = 0L,
                                                currentSubtitleText = "",
                                                subtitleCues = emptyList()
                                            )
                                        }
                                        .distinctUntilChanged()
                                }.collectAsState(initial = initialDrawerPlayerState)
                                CompositionLocalProvider(LocalHandTrackingActive provides uiState.isHandTrackingActive) {
                                    PlayerHudDrawerPanel(
                                        cinemaState = uiState,
                                        playerState = playerState,
                                        onSelectAudioTrack = viewModel::selectAudioTrack,
                                        onSelectSubtitleTrack = viewModel::selectSubtitleTrack,
                                        onSelectFormat = viewModel::setVideoFormat,
                                        onSelectAspectOverride = viewModel::setVideoAspectOverride,
                                        onAdjustScale = viewModel::adjustScreenScale,
                                        onSetScale = viewModel::setScreenScale,
                                        onAdjustDistance = viewModel::adjustScreenDistance,
                                        onSetDistance = viewModel::setScreenDistance,
                                        onResetDisplay = viewModel::resetCinemaDisplaySettings,
                                        onToggleEnvironment = viewModel::toggleEnvironmentMode,
                                        onSelectEnvironment = viewModel::setEnvironmentMode,
                                        onUpdateSubtitleFontSize = viewModel::updateSubtitleFontSize,
                                        onUpdateSubtitleDistance = viewModel::updateSubtitleDistance,
                                        onUpdateSubtitleVerticalOffset = viewModel::updateSubtitleVerticalOffset,
                                        onUpdateSubtitleScale = viewModel::updateSubtitleScale,
                                        onUpdateSubtitleBgAlpha = viewModel::updateSubtitleBgAlpha,
                                        onResetSubtitleSettings = viewModel::resetSubtitleSettings,
                                        onUpdateVideoColorConfig = viewModel::updateVideoColorConfig,
                                        onResetVideoColorConfig = viewModel::resetVideoColorConfig,
                                        onSetVrStereoCompareOriginal = viewModel::setVrStereoCompareOriginal,
                                        onSetVrAutofocusEnabled = viewModel::setVrAutofocusEnabled,
                                        onSetVrAutofocusStrength = viewModel::setVrAutofocusStrength,
                                        onSetVrAutofocusDebugOverlayEnabled = viewModel::setVrAutofocusDebugOverlayEnabled,
                                        onSelectDrawer = viewModel::setPlayerHudDrawer,
                                        onUserInteract = viewModel::keepPlayerHudAlive,
                                        onPlayEpisode = viewModel::playEpisode,
                                        onPlayQueueIndex = viewModel::playQueueIndex,
                                        onToggleAutoPlayNext = viewModel::toggleAutoPlayNext,
                                        onShuffleRemainingQueue = viewModel::shuffleRemainingQueue,
                                        onCancelNextEpisode = viewModel::cancelNextEpisodeAutoPlay,
                                        onPlayNextEpisodeNow = viewModel::playNextEpisodeNow,
                                        hoveredEntityIds = hoveredDrawerPointers
                                    )
                                }
                            }
                        }
                    }
                },
                {
                    UIPanelSettings(
                        shape = QuadShapeOptions(
                            width = HUD_DRAWER_WIDTH_M,
                            height = HUD_DRAWER_HEIGHT_M
                        ),
                        rendering = alphaBlendRendering,
                        style = transparentStyle,
                        input = defaultPanelInput,
                        display = DpPerMeterDisplayOptions(
                            dpPerMeter = HUD_DP_PER_METER,
                            resolutionScale = UI_RESOLUTION_SCALE
                        )
                    )
                },
                { _, panelSceneObject, _ ->
                    runCatching { panelSceneObject.layer?.setZIndex(2) }
                    panelSceneObject.addInputListener(
                        createHoverTracker(
                            targetSet = hoveredDrawerPointers,
                            onEnter = { activityScope.launch { viewModel.keepPlayerHudAlive() } }
                        )
                    )
                }
            ),

            // 4. 独立悬浮透明全画幅 ASS/SRT 字幕面板（zIndex = 1，配合 Hittable(NoCollision) 永不拦截手柄射线）
            ComposeViewPanelRegistration(
                R.id.panel_subtitles,
                { _, context ->
                    ComposeView(context).apply {
                        setContent {
                            SpatialCinemaTheme {
                                val initialSubUiState = remember { viewModel.uiState.value }
                                val uiState by remember {
                                    viewModel.uiState.distinctUntilChanged(SpatialOverlayPolicy::subtitlesUiStateEquivalent)
                                }.collectAsState(initial = initialSubUiState)
                                val initialSubPlayerState = remember {
                                    viewModel.playerState.value.copy(
                                        positionMs = 0L,
                                        durationMs = 0L,
                                        bufferingSpeedBytesPerSec = 0L
                                    )
                                }
                                val playerState by remember {
                                    viewModel.playerState
                                        .map {
                                            it.copy(
                                                positionMs = 0L,
                                                durationMs = 0L,
                                                bufferingSpeedBytesPerSec = 0L
                                            )
                                        }
                                        .distinctUntilChanged()
                                }.collectAsState(initial = initialSubPlayerState)
                                SubtitleOverlayPanel(
                                    cinemaState = uiState,
                                    playerState = playerState,
                                    assHandler = viewModel.assHandler
                                )
                            }
                        }
                    }
                },
                {
                    buildSubtitlesPanelSettings(
                        isCurved = false,
                        baseCylinderRadiusMeters = VIDEO_CYLINDER_RADIUS_M
                    )
                },
                { _, panelSceneObject, _ ->
                    subtitlesPanelSceneObject = panelSceneObject
                    lastAppliedSubIsCurved = false
                    lastAppliedSubBaseCylinderRadiusM = Float.NaN
                    runCatching { panelSceneObject.layer?.setZIndex(1) }
                    updateSubtitlesTransform(viewModel.uiState.value, forceUpdate = true)
                }
            ),

            // 5. 硬件直出视频面板：2D / 3D 平面（zIndex = -1 彻底防止 OpenXR Compositor 遮挡播控和字幕）
            VideoSurfacePanelRegistration(
                registrationId = R.id.panel_video_quad,
                surfaceConsumer = { entity, surface ->
                    onVideoSurfaceReady(entity, surface)
                },
                settingsCreator = {
                    val format = activeVideoFormat?.takeIf { it.projection == VideoProjection.FLAT_2D }
                        ?: VideoFormatSpec(VideoProjection.FLAT_2D, activeVideoFormat?.stereoLayout ?: StereoLayout.MONO)
                    buildVideoMediaPanelSettings(format, desiredVideoAspectRatio)
                },
                panelSetup = { panelSceneObject, entity ->
                    onVideoPanelObjectReady(entity, panelSceneObject)
                }
            ),

            // 6. 硬件直出视频面板：2D / 3D 微曲面影院屏（zIndex = -1 彻底防止圆柱原点更近导致的遮挡）
            VideoSurfacePanelRegistration(
                registrationId = R.id.panel_video_cylinder,
                surfaceConsumer = { entity, surface ->
                    onVideoSurfaceReady(entity, surface)
                },
                settingsCreator = {
                    val format = activeVideoFormat?.takeIf { it.projection == VideoProjection.CURVED_2D }
                        ?: VideoFormatSpec(VideoProjection.CURVED_2D, activeVideoFormat?.stereoLayout ?: StereoLayout.MONO)
                    buildVideoMediaPanelSettings(format, desiredVideoAspectRatio)
                },
                panelSetup = { panelSceneObject, entity ->
                    onVideoPanelObjectReady(entity, panelSceneObject)
                }
            ),

            // 7. 硬件直出视频面板：VR180 半球（挂载纯模拟摇杆监听以支持轻推调音，不消费按钮点击）
            VideoSurfacePanelRegistration(
                registrationId = R.id.panel_video_vr180,
                surfaceConsumer = { entity, surface ->
                    onVideoSurfaceReady(entity, surface)
                },
                settingsCreator = {
                    MediaPanelSettings(
                        shape = Equirect180ShapeOptions(radius = 12.0f),
                        display = PixelDisplayOptions(width = 4096, height = 2048),
                        rendering = MediaPanelRenderOptions(
                            stereoMode = desiredStereoMode,
                            zIndex = -2
                        ),
                        input = nonInteractiveInput
                    )
                },
                panelSetup = { panelSceneObject, _ ->
                    panelSceneObject.addInputListener(createVideoAnalogStickListener())
                }
            ),

            // 8. 硬件直出视频面板：VR360 全景球（挂载纯模拟摇杆监听以支持轻推调音，不消费按钮点击）
            VideoSurfacePanelRegistration(
                registrationId = R.id.panel_video_vr360,
                surfaceConsumer = { entity, surface ->
                    onVideoSurfaceReady(entity, surface)
                },
                settingsCreator = {
                    MediaPanelSettings(
                        shape = Equirect360ShapeOptions(radius = 12.0f),
                        display = PixelDisplayOptions(width = 4096, height = 2048),
                        rendering = MediaPanelRenderOptions(
                            stereoMode = desiredStereoMode,
                            zIndex = -2
                        ),
                        input = nonInteractiveInput
                    )
                },
                panelSetup = { panelSceneObject, _ ->
                    panelSceneObject.addInputListener(createVideoAnalogStickListener())
                }
            )
        )
    }

    override fun onSceneReady() {
        super.onSceneReady()

        // 必须显式使用 ReferenceSpace.LOCAL：
        // 1. y = 0 即当前实时眼高（坐/站/躺都不偏高）；
        // 2. 长按右手柄 Meta 键即可由 Horizon OS 原生重置正前方与高度。
        runCatching { scene.setReferenceSpace(ReferenceSpace.LOCAL) }
        runCatching { scene.setViewOrigin(0f, 0f, 0f, 0f) }

        environment3DManager = SpatialEnvironment3DManager(scene)
        val initialUiState = viewModel.uiState.value
        val initialPlayerState = viewModel.playerState.value
        // 依据当前播放态与设置同步官方虚拟手与手柄模型可见性（ToolkitFeature 已自动注册 AvatarSystem）
        syncAvatarVisibility(initialUiState, initialPlayerState, forceApply = true)
        liveBrowserYawDeg = initialUiState.browserYawDeg
        liveBrowserPitchDeg = initialUiState.browserPitchDeg
        sync3DEnvironment(initialUiState, initialPlayerState)

        val initialBrowserPlacement = computeBrowserSpatialPlacement(initialUiState)
        val initialBrowserScale = initialBrowserPlacement.clampedScale
        mainBrowserEntity = Entity.create(
            Panel(R.id.panel_main_browser),
            Transform(initialBrowserPlacement.toBrowserPose()),
            Scale(Vector3(initialBrowserScale, initialBrowserScale, initialBrowserScale)),
            Visible(true)
        )
        cachedMainBrowserVisible = true

        navRailEntity = Entity.create(
            Panel(R.id.panel_nav_rail),
            Transform(initialBrowserPlacement.toNavRailPose()),
            Scale(Vector3(initialBrowserScale, initialBrowserScale, 1f)),
            Visible(true)
        )
        cachedNavRailVisible = true
        lastAppliedBrowserYawDeg = liveBrowserYawDeg
        lastAppliedBrowserPitchDeg = liveBrowserPitchDeg
        lastAppliedBrowserDistanceMeters = initialBrowserPlacement.clampedDistanceMeters
        lastAppliedBrowserScale = initialBrowserScale

        val initialHandMode = initialUiState.isHandTrackingActive
        val initialHudScale = if (initialHandMode) HUD_HAND_MODE_SCALE else HUD_CONTROLLER_MODE_SCALE
        playerHudEntity = Entity.create(
            Panel(R.id.panel_player_hud),
            Transform(computeHudPose()),
            Scale(Vector3(initialHudScale, initialHudScale, 1f)),
            Hittable(MeshCollision.NoCollision),
            Visible(false)
        )
        cachedHudVisible = false
        cachedHudInteractive = false
        cachedHudScale = initialHudScale

        playerDrawerEntity = Entity.create(
            Panel(R.id.panel_player_drawer),
            Transform(computeHudDrawerPose(isHandMode = initialHandMode)),
            Hittable(MeshCollision.NoCollision),
            Visible(false)
        )
        cachedDrawerVisible = false
        lastAppliedOrbitYawDeg = 0f
        lastAppliedOrbitPitchDeg = 0f
        lastAppliedOrbitHandMode = initialHandMode

        subtitlesEntity = Entity.create(
            Panel(R.id.panel_subtitles),
            Transform(
                computeSubtitlesPose(
                    subtitleDistanceMeters = initialUiState.subtitleDistanceMeters,
                    subtitleVerticalOffsetDeg = initialUiState.subtitleVerticalOffsetDeg
                )
            ),
            Scale(Vector3(1f, 1f, 1f)),
            Hittable(MeshCollision.NoCollision),
            Visible(false)
        )
        cachedSubtitlesVisible = false
        lastAppliedSubYawDeg = Float.NaN
        lastAppliedSubPitchDeg = Float.NaN
        lastAppliedSubDistanceMeters = Float.NaN
        lastAppliedSubVerticalOffsetDeg = Float.NaN
        lastAppliedSubScaleFactor = Float.NaN
        lastAppliedSubScreenDistanceMeters = Float.NaN
        lastAppliedSubScreenScale = Float.NaN
        lastAppliedSubVideoAspectRatio = Float.NaN
        lastAppliedSubProjection = null

        systemManager.registerSystem(
            AmbientTextureUploadSystem { environment3DManager }
        )
        systemManager.registerSystem(VrStereoGazeSystem())

        val inputSystem = CinemaInputSystem(
            isPlayerActive = { viewModel.playerState.value.isActive },
            isHudVisible = { viewModel.uiState.value.playerHudVisible },
            isPointerHoveringHud = { pointerId ->
                viewModel.uiState.value.playerHudVisible && hoveredHudPointers.contains(pointerId)
            },
            isPointerHoveringDrawer = { pointerId ->
                val ui = viewModel.uiState.value
                SpatialOverlayPolicy.shouldShowDrawerEntity(
                    isPlaying = viewModel.playerState.value.isActive,
                    playerHudVisible = ui.playerHudVisible,
                    playerHudLocked = ui.playerHudLocked,
                    playerHudDrawer = ui.playerHudDrawer,
                    nextEpisodeCountdownSec = ui.nextEpisodeCountdownSec
                ) && hoveredDrawerPointers.contains(pointerId)
            },
            // 仅对含横向滑块/分段标签的抽屉（TRACKS 字幕样式滑块、DISPLAY 画面与色彩滑块）让出左右摇杆；
            // EPISODES 为纯竖向双列 LazyVerticalGrid（无横向滚动与滑块），竖向滚动期间仍由 isPointerHoveringDrawer 屏蔽斜偏左右
            isPointerHoveringHorizontalDrawer = { pointerId ->
                val ui = viewModel.uiState.value
                ui.playerHudVisible &&
                    !ui.playerHudLocked &&
                    (ui.playerHudDrawer == PlayerHudDrawer.TRACKS ||
                        ui.playerHudDrawer == PlayerHudDrawer.DISPLAY) &&
                    hoveredDrawerPointers.contains(pointerId)
            },
            isAnyPointerHoveringHudOrDrawer = {
                val ui = viewModel.uiState.value
                (ui.playerHudVisible && hoveredHudPointers.isNotEmpty()) ||
                    (SpatialOverlayPolicy.shouldShowDrawerEntity(
                        isPlaying = viewModel.playerState.value.isActive,
                        playerHudVisible = ui.playerHudVisible,
                        playerHudLocked = ui.playerHudLocked,
                        playerHudDrawer = ui.playerHudDrawer,
                        nextEpisodeCountdownSec = ui.nextEpisodeCountdownSec
                    ) && hoveredDrawerPointers.isNotEmpty())
            },
            getCurrentScreenOrbit = {
                liveScreenYawDeg to liveScreenPitchDeg
            },
            getCurrentBrowserOrbit = {
                liveBrowserYawDeg to liveBrowserPitchDeg
            },
            onScreenOrbitStart = {
                isGripDraggingScreen = true
                lastOrbitUiSyncMs = 0L
                activityScope.launch {
                    viewModel.syncScreenOrbit(liveScreenYawDeg, liveScreenPitchDeg, isDragging = true)
                }
            },
            onScreenOrbitFrame = { yawDeg, pitchDeg ->
                liveScreenYawDeg = yawDeg
                liveScreenPitchDeg = pitchDeg
                applyLiveCinemaOrbitTransforms()
                val now = ControllerDriftFilter.monotonicNowMs()
                if (now - lastOrbitUiSyncMs >= ORBIT_UI_FEEDBACK_INTERVAL_MS) {
                    lastOrbitUiSyncMs = now
                    activityScope.launch {
                        viewModel.syncScreenOrbit(yawDeg, pitchDeg, isDragging = true)
                    }
                }
            },
            onScreenOrbitEnd = { yawDeg, pitchDeg ->
                isGripDraggingScreen = false
                liveScreenYawDeg = yawDeg
                liveScreenPitchDeg = pitchDeg
                applyLiveCinemaOrbitTransforms()
                activityScope.launch {
                    viewModel.syncScreenOrbit(yawDeg, pitchDeg, isDragging = false)
                }
            },
            onGripDistanceStep = { deltaMeters ->
                activityScope.launch { viewModel.adjustScreenDistance(deltaMeters) }
            },
            onBrowserOrbitStart = {
                isGripDraggingBrowser = true
                ThumbstickScrollAxisFilter.suppressScrollForBrowserDrag = true
            },
            onBrowserOrbitFrame = { yawDeg, pitchDeg ->
                liveBrowserYawDeg = yawDeg
                liveBrowserPitchDeg = pitchDeg
                applyLiveBrowserOrbitTransforms()
            },
            onBrowserOrbitEnd = { yawDeg, pitchDeg ->
                isGripDraggingBrowser = false
                ThumbstickScrollAxisFilter.suppressScrollForBrowserDrag = false
                liveBrowserYawDeg = yawDeg
                liveBrowserPitchDeg = pitchDeg
                applyLiveBrowserOrbitTransforms()
                activityScope.launch {
                    viewModel.syncBrowserOrbit(yawDeg, pitchDeg)
                }
            },
            onBrowserGripDistanceStep = { deltaMeters ->
                activityScope.launch { viewModel.adjustBrowserDistance(deltaMeters) }
            },
            onVolumeStep = { deltaPercent ->
                activityScope.launch { viewModel.handleControllerVolumeStep(deltaPercent) }
            },
            onBackPressed = { activityScope.launch { viewModel.handleBackAction() } },
            onPlayPause = { activityScope.launch { viewModel.handleControllerPlayPause() } },
            onToggleHud = { activityScope.launch { viewModel.togglePlayerHud() } },
            onSeekStep = { deltaMs -> activityScope.launch { viewModel.handleControllerSeekBy(deltaMs) } },
            getPlaybackClock = {
                viewModel.playerState.value.positionMs to viewModel.playerState.value.durationMs
            },
            onMicroScrubUpdate = { scrub ->
                activityScope.launch { viewModel.updateMicroScrubPreview(scrub) }
            },
            onMicroScrubCommit = { targetMs ->
                activityScope.launch { viewModel.commitMicroScrub(targetMs) }
            },
            onMicroScrubCancel = {
                activityScope.launch { viewModel.cancelMicroScrub() }
            },
            onHudHoverKeepAlive = { activityScope.launch { viewModel.keepPlayerHudAlive() } },
            onHandTrackingActiveChanged = { active ->
                activityScope.launch { viewModel.setHandTrackingActive(active) }
            }
        )
        cinemaInputSystem = inputSystem
        systemManager.registerSystem(inputSystem)

        // 复用 ToolkitFeature 已自动注册的 MicrogesturesSystem（严禁重复注册）
        runCatching {
            microgestureListenerHandle = systemManager.tryFindSystem<MicrogesturesSystem>()
                ?.addListener { bit, isActive ->
                    val gesture = mapMicrogestureBit(bit) ?: return@addListener
                    val ui = viewModel.uiState.value
                    val player = viewModel.playerState.value
                    val action = handMicrogestureController.onMicrogesture(
                        gesture = gesture,
                        isActive = isActive,
                        nowMs = ControllerDriftFilter.monotonicNowMs(),
                        enabled = ui.handMicrogesturesEnabled,
                        isPlaying = player.isActive,
                        isSuppressed = !ui.isHandTrackingActive ||
                            (cinemaInputSystem?.isHandPinchDragging() == true) ||
                            ui.playerHudLocked
                    )
                    when (action) {
                        HandMicrogestureAction.None -> Unit
                        is HandMicrogestureAction.QuickSeek -> {
                            activityScope.launch {
                                viewModel.handleHandMicrogestureSeek(action.deltaMs, action.feedbackText)
                            }
                        }
                        is HandMicrogestureAction.VolumeStep -> {
                            activityScope.launch {
                                viewModel.handleHandMicrogestureVolumeStep(action.deltaPercent)
                            }
                        }
                        is HandMicrogestureAction.PlayPause -> {
                            activityScope.launch {
                                viewModel.handleHandMicrogesturePlayPause(action.feedbackText)
                            }
                        }
                    }
                }
        }

        observeSpatialState()

        // 后台预热 3D 氛围辉光与暗化透视 LUT，避免首次切换环境模式时主线程冷初始化卡顿
        activityScope.launch(Dispatchers.IO) {
            SpatialEnvironment3DManager.warmupBackground()
        }
        // 首帧与空间场景初始化空闲后懒预热 ExoPlayer / AudioManager 步进缓存，兼顾冷启动零阻塞与首播秒开
        Looper.myQueue().addIdleHandler {
            if (!spatialResourcesTornDown && !isFinishing && !isDestroyed) {
                viewModel.warmupPlaybackEngine()
            }
            false
        }
    }

    private fun observeSpatialState() {
        activityScope.launch {
            val spatialUiFlow = viewModel.uiState
                .map(SpatialOverlayPolicy::normalizeSpatialUiState)
                .distinctUntilChanged()
            val spatialPlayerFlow = viewModel.playerState
                .map(SpatialOverlayPolicy::normalizeSpatialPlayerState)
                .distinctUntilChanged()
            combine(spatialUiFlow, spatialPlayerFlow) { cinema, player ->
                cinema to player
            }.collect { (cinemaState, playerState) ->
                syncSceneWithState(cinemaState, playerState)
            }
        }
    }

    private fun syncSceneWithState(
        cinemaState: CinemaUiState,
        playerState: PlayerUiState
    ) {
        val isPlaying = playerState.isActive
        val showBrowser = !isPlaying
        val hudBarInteractive = isPlaying && cinemaState.playerHudVisible
        val showHudEntity = SpatialOverlayPolicy.shouldShowHudBarEntity(
            isPlaying = isPlaying,
            playerHudVisible = cinemaState.playerHudVisible,
            playerQuickFeedback = cinemaState.playerQuickFeedback,
            microScrubActive = cinemaState.microScrubState.isActive
        )
        val showDrawerEntity = SpatialOverlayPolicy.shouldShowDrawerEntity(
            isPlaying = isPlaying,
            playerHudVisible = cinemaState.playerHudVisible,
            playerHudLocked = cinemaState.playerHudLocked,
            playerHudDrawer = cinemaState.playerHudDrawer,
            nextEpisodeCountdownSec = cinemaState.nextEpisodeCountdownSec
        )
        if (!hudBarInteractive && hoveredHudPointers.isNotEmpty()) {
            hoveredHudPointers.clear()
        }
        if (!showDrawerEntity && hoveredDrawerPointers.isNotEmpty()) {
            hoveredDrawerPointers.clear()
        }
        if (isPlaying) {
            if (isGripDraggingBrowser) {
                isGripDraggingBrowser = false
            }
            ThumbstickScrollAxisFilter.suppressScrollForBrowserDrag = false
            if (hoveredBrowserPointers.isNotEmpty()) hoveredBrowserPointers.clear()
            if (hoveredNavRailPointers.isNotEmpty()) hoveredNavRailPointers.clear()
        }

        if (cachedMainBrowserVisible != showBrowser) {
            cachedMainBrowserVisible = showBrowser
            mainBrowserEntity?.setComponent(Visible(showBrowser))
        }
        if (cachedNavRailVisible != showBrowser) {
            cachedNavRailVisible = showBrowser
            navRailEntity?.setComponent(Visible(showBrowser))
        }
        if (cachedHudVisible != showHudEntity) {
            cachedHudVisible = showHudEntity
            playerHudEntity?.setComponent(Visible(showHudEntity))
        }
        if (cachedHudInteractive != hudBarInteractive) {
            cachedHudInteractive = hudBarInteractive
            playerHudEntity?.setComponent(
                Hittable(if (hudBarInteractive) MeshCollision.LineTest else MeshCollision.NoCollision)
            )
        }
        val targetHudScale = if (cinemaState.isHandTrackingActive) {
            HUD_HAND_MODE_SCALE
        } else {
            HUD_CONTROLLER_MODE_SCALE
        }
        if (cachedHudScale != targetHudScale) {
            cachedHudScale = targetHudScale
            playerHudEntity?.setComponent(Scale(Vector3(targetHudScale, targetHudScale, 1f)))
        }
        if (cachedDrawerVisible != showDrawerEntity) {
            cachedDrawerVisible = showDrawerEntity
            playerDrawerEntity?.setComponent(Visible(showDrawerEntity))
            playerDrawerEntity?.setComponent(
                Hittable(if (showDrawerEntity) MeshCollision.LineTest else MeshCollision.NoCollision)
            )
        }

        val showAfDebugOverlay = playerState.activeFormat.stereoLayout != StereoLayout.MONO &&
            cinemaState.vrAutofocusConfig.debugOverlayEnabled
        val showSubtitles = isPlaying && (
            showAfDebugOverlay ||
                playerState.hasActiveLibassTrack ||
                playerState.subtitleCues.isNotEmpty() ||
                playerState.currentSubtitleText.isNotBlank()
            )
        val subtitlesBecameVisible = cachedSubtitlesVisible != showSubtitles && showSubtitles
        if (cachedSubtitlesVisible != showSubtitles) {
            cachedSubtitlesVisible = showSubtitles
            subtitlesEntity?.setComponent(Visible(showSubtitles))
        }

        var mediaSpecChanged = false
        if (isPlaying) {
            if (!isGripDraggingScreen) {
                liveScreenYawDeg = cinemaState.screenYawDeg
                liveScreenPitchDeg = cinemaState.screenPitchDeg
            }
            val targetFormat = playerState.activeFormat
            val targetAspectRatio = playerState.videoAspectRatio
            val existingSurface = activeVideoSurface
            val currentSpecKey = buildVideoSpecKey(playerState)
            if (activeVideoEntity == null ||
                activeVideoFormat != targetFormat ||
                (existingSurface != null && !existingSurface.isValid)
            ) {
                spawnVideoEntityForFormat(targetFormat, cinemaState, targetAspectRatio)
                activeVideoSpecKey = currentSpecKey
            } else {
                if (isReshapable2DProjection(targetFormat.projection) &&
                    activeVideoPanelSceneObject != null &&
                    abs(targetAspectRatio - appliedVideoAspectRatio) > VIDEO_ASPECT_RATIO_EPSILON
                ) {
                    reshapeActiveVideoPanel(targetFormat, targetAspectRatio)
                }
                updateActiveVideoTransform(targetFormat, cinemaState)
                // 切集/换片或 closePlayer() 后快速起播同格式影片时，activeVideoEntity 与 activeVideoSurface 已存在：
                // 确保通知复用中的 Tee 清空上一片色彩状态并重绑有效 Surface，防止 HDR 残留偏色或黑屏缓冲。
                if (existingSurface != null && existingSurface.isValid) {
                    if (currentSpecKey != activeVideoSpecKey) {
                        activeVideoSpecKey = currentSpecKey
                        mediaSpecChanged = true
                    }
                }
            }
            updateOrbitingOverlays(cinemaState, forceSubtitlesUpdate = subtitlesBecameVisible)
        } else {
            isGripDraggingScreen = false
            teardownActiveVideoEntity()
            if (!isGripDraggingBrowser) {
                liveBrowserYawDeg = cinemaState.browserYawDeg
                liveBrowserPitchDeg = cinemaState.browserPitchDeg
            }
            updateBrowserTransforms(cinemaState)
            updateSubtitlesTransform(cinemaState)
        }
        // 先同步 3D 氛围环境状态（保证 ambientVisible 就绪），再协调 GPU HDR/氛围/近距对焦分流器与视频 Surface 路由
        syncAvatarVisibility(cinemaState, playerState)
        sync3DEnvironment(cinemaState, playerState)
        if (isPlaying && activeVideoSurface?.isValid == true) {
            syncVideoSurfaceRouting(cinemaState, playerState, mediaSpecChanged = mediaSpecChanged)
        }
    }

    private fun syncAvatarVisibility(
        cinemaState: CinemaUiState,
        playerState: PlayerUiState,
        forceApply: Boolean = false
    ) {
        val desired = SpatialOverlayPolicy.resolveAvatarVisibility(
            isPlaying = playerState.isActive,
            hideControllersDuringPlayback = cinemaState.hideControllersDuringPlayback,
            isHandTrackingActive = cinemaState.isHandTrackingActive
        )
        if (!forceApply &&
            cachedShowControllers == desired.showControllers &&
            cachedShowHands == desired.showHands
        ) {
            return
        }
        cachedShowControllers = desired.showControllers
        cachedShowHands = desired.showHands
        runCatching {
            systemManager.tryFindSystem<AvatarSystem>()?.apply {
                setShowControllers(desired.showControllers)
                setShowHands(desired.showHands)
            }
        }
    }

    private fun sync3DEnvironment(
        cinemaState: CinemaUiState,
        playerState: PlayerUiState
    ) {
        val manager = environment3DManager ?: return
        val isVrVideoPlaying = playerState.isActive &&
            (playerState.activeFormat.projection == VideoProjection.VR180 ||
                playerState.activeFormat.projection == VideoProjection.VR360)
        manager.updateScreenFrame(computeAmbientScreenFrame(cinemaState, playerState))
        manager.syncEnvironment(
            mode = cinemaState.environmentMode,
            isVrVideoPlaying = isVrVideoPlaying
        )
        if (cinemaState.environmentMode == EnvironmentMode.VR_AMBIENT && !isVrVideoPlaying) {
            syncAmbientArtworkPalette(cinemaState, playerState)
        }
    }

    private fun computeAmbientScreenFrame(
        cinemaState: CinemaUiState,
        playerState: PlayerUiState
    ): AmbientScreenFrame {
        if (playerState.isActive && isReshapable2DProjection(playerState.activeFormat.projection)) {
            val (physW, physH) = VideoAspectRatioCalculator.computePhysicalVideoDimensions(
                playerState.videoAspectRatio
            )
            val clampedScale = cinemaState.screenScale.coerceIn(
                CinemaUiState.MIN_SCREEN_SCALE,
                CinemaUiState.MAX_SCREEN_SCALE
            )
            val clampedDist = cinemaState.screenDistanceMeters.coerceIn(
                CinemaUiState.MIN_SCREEN_DISTANCE_METERS,
                CinemaUiState.MAX_SCREEN_DISTANCE_METERS
            )
            return AmbientScreenFrame(
                yawDeg = liveScreenYawDeg,
                pitchDeg = liveScreenPitchDeg,
                distanceMeters = clampedDist,
                widthMeters = physW * clampedScale,
                heightMeters = physH * clampedScale,
                offsetRightMeters = 0f,
                offsetUpMeters = 0f,
                isVideoMode = true
            )
        }
        val clampedBrowserScale = cinemaState.browserScale.coerceIn(
            CinemaUiState.MIN_BROWSER_SCALE,
            CinemaUiState.MAX_BROWSER_SCALE
        )
        val clampedBrowserDist = cinemaState.browserDistanceMeters.coerceIn(
            CinemaUiState.MIN_BROWSER_DISTANCE_METERS,
            CinemaUiState.MAX_BROWSER_DISTANCE_METERS
        )
        return AmbientScreenFrame(
            yawDeg = liveBrowserYawDeg,
            pitchDeg = liveBrowserPitchDeg,
            distanceMeters = clampedBrowserDist,
            widthMeters = (BROWSER_WIDTH_M + NAV_RAIL_WIDTH_M + NAV_RAIL_GAP_M) * clampedBrowserScale,
            heightMeters = BROWSER_HEIGHT_M * clampedBrowserScale,
            offsetRightMeters = (BROWSER_RIGHT_OFFSET_M - (NAV_RAIL_WIDTH_M + NAV_RAIL_GAP_M) * 0.5f) * clampedBrowserScale,
            offsetUpMeters = BROWSER_UP_OFFSET_M * clampedBrowserScale,
            isVideoMode = false
        )
    }

    private fun resolveAmbientArtworkUrl(
        cinemaState: CinemaUiState,
        playerState: PlayerUiState
    ): String? {
        if (playerState.isActive) {
            val playingId = playerState.activeSpec?.itemId
            if (!playingId.isNullOrBlank()) {
                val matchedEpisode = cinemaState.episodes.firstOrNull { it.id == playingId }
                if (matchedEpisode != null) {
                    return matchedEpisode.primaryImageUrl
                        ?: cinemaState.selectedItem?.backdropImageUrl
                        ?: cinemaState.selectedItem?.thumbImageUrl
                        ?: cinemaState.selectedItem?.primaryImageUrl
                }
                val matchedItem = cinemaState.selectedItem?.takeIf { it.id == playingId }
                    ?: cinemaState.continueWatching.firstOrNull { it.id == playingId }
                    ?: cinemaState.items.firstOrNull { it.id == playingId }
                    ?: cinemaState.homeLatestMovies.firstOrNull { it.id == playingId }
                    ?: cinemaState.homeLatestShows.firstOrNull { it.id == playingId }
                    ?: cinemaState.homeRandomPicks.firstOrNull { it.id == playingId }
                    ?: cinemaState.latestShelves.firstNotNullOfOrNull { shelf ->
                        shelf.items.firstOrNull { it.id == playingId }
                    }
                if (matchedItem != null) {
                    return matchedItem.backdropImageUrl
                        ?: matchedItem.thumbImageUrl
                        ?: matchedItem.primaryImageUrl
                }
            }
            return cinemaState.selectedItem?.let {
                it.backdropImageUrl ?: it.thumbImageUrl ?: it.primaryImageUrl
            }
        }

        val isAllLocked = cinemaState.activeServer == null &&
            cinemaState.servers.isNotEmpty() &&
            cinemaState.hasPrivacyPin &&
            !cinemaState.isPrivacyUnlocked
        if (isAllLocked) return null

        val candidate = cinemaState.selectedItem
            ?: cinemaState.continueWatching.firstOrNull()
            ?: cinemaState.homeLatestMovies.firstOrNull()
            ?: cinemaState.homeLatestShows.firstOrNull()
            ?: cinemaState.homeRandomPicks.firstOrNull()
            ?: cinemaState.latestShelves.firstOrNull()?.items?.firstOrNull()
            ?: cinemaState.items.firstOrNull()
        return candidate?.let { it.backdropImageUrl ?: it.thumbImageUrl ?: it.primaryImageUrl }
    }

    private fun syncAmbientArtworkPalette(
        cinemaState: CinemaUiState,
        playerState: PlayerUiState
    ) {
        val artworkUrl = resolveAmbientArtworkUrl(cinemaState, playerState)
        if (artworkUrl == lastSampledAmbientUrl) return
        lastSampledAmbientUrl = artworkUrl

        ambientPaletteJob?.cancel()
        if (artworkUrl.isNullOrBlank()) {
            environment3DManager?.updatePosterPalette(AmbientGlowPalette.DEFAULT_CINEMA)
            return
        }

        val appContext = applicationContext
        ambientPaletteJob = activityScope.launch {
            val extracted = withContext(Dispatchers.IO) {
                runCatching {
                    val loader = SingletonImageLoader.get(appContext)
                    val request = ImageRequest.Builder(appContext)
                        .data(artworkUrl)
                        .size(AMBIENT_SAMPLE_SIZE_PX, AMBIENT_SAMPLE_SIZE_PX)
                        .allowHardware(false)
                        .build()
                    val result = loader.execute(request)
                    val bitmap = (result as? SuccessResult)?.image?.toBitmap(
                        AMBIENT_SAMPLE_SIZE_PX,
                        AMBIENT_SAMPLE_SIZE_PX
                    )
                    if (bitmap != null && bitmap.width > 0 && bitmap.height > 0) {
                        val pixels = IntArray(bitmap.width * bitmap.height)
                        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                        AmbientColorExtractor.extractFromPixels(pixels, bitmap.width, bitmap.height)
                    } else {
                        AmbientGlowPalette.DEFAULT_CINEMA
                    }
                }.getOrDefault(AmbientGlowPalette.DEFAULT_CINEMA)
            }
            environment3DManager?.updatePosterPalette(extracted)
        }
    }

    private fun spawnVideoEntityForFormat(
        format: VideoFormatSpec,
        cinemaState: CinemaUiState,
        initialAspectRatio: Float = DEFAULT_VIDEO_ASPECT_RATIO
    ) {
        teardownActiveVideoEntity()

        val clampedAspect = initialAspectRatio.coerceIn(
            VideoAspectRatioCalculator.MIN_ASPECT_RATIO,
            VideoAspectRatioCalculator.MAX_ASPECT_RATIO
        )
        desiredStereoMode = format.stereoLayout.toSpatialStereoMode()
        desiredVideoAspectRatio = clampedAspect
        appliedVideoAspectRatio = clampedAspect
        activeVideoFormat = format

        val registrationId = when (format.projection) {
            VideoProjection.FLAT_2D -> R.id.panel_video_quad
            VideoProjection.CURVED_2D -> R.id.panel_video_cylinder
            VideoProjection.VR180 -> R.id.panel_video_vr180
            VideoProjection.VR360 -> R.id.panel_video_vr360
        }

        val pose = computeVideoPose(
            projection = format.projection,
            screenDistanceMeters = cinemaState.screenDistanceMeters,
            screenScale = cinemaState.screenScale
        )
        val scale = computeVideoScale(format.projection, cinemaState.screenScale)

        activeVideoEntity = Entity.create(
            Panel(registrationId),
            Transform(pose),
            Scale(scale),
            Visible(true)
        )
        lastAppliedVideoProjection = format.projection
        lastAppliedVideoDistanceMeters = cinemaState.screenDistanceMeters
        lastAppliedVideoScale = cinemaState.screenScale
        lastAppliedVideoYawDeg = liveScreenYawDeg
        lastAppliedVideoPitchDeg = liveScreenPitchDeg
    }

    private fun buildVideoMediaPanelSettings(
        format: VideoFormatSpec,
        aspectRatio: Float
    ): MediaPanelSettings {
        val stereoMode = format.stereoLayout.toSpatialStereoMode()
        val (physWidth, physHeight) = VideoAspectRatioCalculator.computePhysicalVideoDimensions(aspectRatio)
        return when (format.projection) {
            VideoProjection.FLAT_2D -> MediaPanelSettings(
                shape = QuadShapeOptions(
                    width = physWidth,
                    height = physHeight
                ),
                display = PixelDisplayOptions(width = 3840, height = 2160),
                rendering = MediaPanelRenderOptions(
                    stereoMode = stereoMode,
                    zIndex = -1
                ),
                input = PanelInputOptions(clickButtons = 0)
            )

            VideoProjection.CURVED_2D -> MediaPanelSettings(
                shape = CylinderShapeOptions(
                    radius = VIDEO_CYLINDER_RADIUS_M,
                    width = physWidth,
                    height = physHeight
                ),
                display = PixelDisplayOptions(width = 3840, height = 2160),
                rendering = MediaPanelRenderOptions(
                    stereoMode = stereoMode,
                    zIndex = -1
                ),
                input = PanelInputOptions(clickButtons = 0)
            )

            VideoProjection.VR180 -> MediaPanelSettings(
                shape = Equirect180ShapeOptions(radius = 12.0f),
                display = PixelDisplayOptions(width = 4096, height = 2048),
                rendering = MediaPanelRenderOptions(
                    stereoMode = stereoMode,
                    zIndex = -2
                ),
                input = PanelInputOptions(clickButtons = 0)
            )

            VideoProjection.VR360 -> MediaPanelSettings(
                shape = Equirect360ShapeOptions(radius = 12.0f),
                display = PixelDisplayOptions(width = 4096, height = 2048),
                rendering = MediaPanelRenderOptions(
                    stereoMode = stereoMode,
                    zIndex = -2
                ),
                input = PanelInputOptions(clickButtons = 0)
            )
        }
    }

    private fun isReshapable2DProjection(projection: VideoProjection): Boolean =
        projection == VideoProjection.FLAT_2D || projection == VideoProjection.CURVED_2D

    /**
     * 利用 Meta Spatial SDK 0.15.0 `PanelSceneObject.reshape` 复用原 `PanelSurface` 重建 OpenXR 图层几何体，
     * 不销毁 ExoPlayer Surface（零黑屏闪断），并完整保留 `zIndex = -1`、`stereoMode` 与缩放比例。
     */
    private fun reshapeActiveVideoPanel(
        format: VideoFormatSpec,
        targetAspectRatio: Float
    ) {
        if (!isReshapable2DProjection(format.projection)) return
        val panelSceneObject = activeVideoPanelSceneObject ?: return
        val clampedAspect = targetAspectRatio.coerceIn(
            VideoAspectRatioCalculator.MIN_ASPECT_RATIO,
            VideoAspectRatioCalculator.MAX_ASPECT_RATIO
        )
        desiredStereoMode = format.stereoLayout.toSpatialStereoMode()
        desiredVideoAspectRatio = clampedAspect
        val reshaped = runCatching {
            panelSceneObject.reshape(
                buildVideoMediaPanelSettings(format, clampedAspect).toPanelConfigOptions()
            )
        }.isSuccess
        if (reshaped) {
            appliedVideoAspectRatio = clampedAspect
        }
    }

    private fun onVideoPanelObjectReady(entity: Entity, panelSceneObject: PanelSceneObject) {
        val expectedEntity = activeVideoEntity
        if (expectedEntity == null || expectedEntity.id != entity.id) return
        activeVideoPanelSceneObject = panelSceneObject
        panelSceneObject.addInputListener(createVideoAnalogStickListener())

        val shapeConfig = panelSceneObject.panelShapeConfig
        if (shapeConfig != null && shapeConfig.width > 0f && shapeConfig.height > 0f) {
            appliedVideoAspectRatio = shapeConfig.width / shapeConfig.height
        }

        val currentPlayer = viewModel.playerState.value
        val format = activeVideoFormat ?: currentPlayer.activeFormat
        if (currentPlayer.isActive &&
            isReshapable2DProjection(format.projection) &&
            abs(currentPlayer.videoAspectRatio - appliedVideoAspectRatio) > VIDEO_ASPECT_RATIO_EPSILON
        ) {
            reshapeActiveVideoPanel(format, currentPlayer.videoAspectRatio)
        }
    }

    private fun updateActiveVideoTransform(
        format: VideoFormatSpec,
        cinemaState: CinemaUiState
    ) {
        val entity = activeVideoEntity ?: return
        val dist = cinemaState.screenDistanceMeters
        val scaleVal = cinemaState.screenScale
        val yaw = liveScreenYawDeg
        val pitch = liveScreenPitchDeg
        val projection = format.projection

        val projectionChanged = projection != lastAppliedVideoProjection
        val scaleChanged = scaleVal != lastAppliedVideoScale
        val poseChanged = projectionChanged ||
            dist != lastAppliedVideoDistanceMeters ||
            scaleChanged ||
            yaw != lastAppliedVideoYawDeg ||
            pitch != lastAppliedVideoPitchDeg

        if (!poseChanged) return

        lastAppliedVideoProjection = projection
        lastAppliedVideoDistanceMeters = dist
        lastAppliedVideoScale = scaleVal
        lastAppliedVideoYawDeg = yaw
        lastAppliedVideoPitchDeg = pitch

        entity.setComponent(
            Transform(
                computeVideoPose(
                    projection = projection,
                    screenDistanceMeters = dist,
                    screenScale = scaleVal
                )
            )
        )
        if (projectionChanged || scaleChanged) {
            entity.setComponent(
                Scale(computeVideoScale(projection, scaleVal))
            )
        }
    }

    private fun teardownActiveVideoEntity() {
        resetVrStereoSpatialState()
        releaseVideoAmbientTee(detachFromPlayer = true)
        videoAmbientTeeFailedForSurface = null
        val oldSurface = activeVideoSurface
        if (oldSurface != null) {
            viewModel.clearVideoSurface(oldSurface)
            activeVideoSurface = null
        }
        activeVideoPanelSceneObject = null
        val oldEntity = activeVideoEntity
        if (oldEntity != null) {
            runCatching { oldEntity.destroy() }
            activeVideoEntity = null
        }
        activeVideoFormat = null
        activeVideoSpecKey = null
        appliedVideoAspectRatio = DEFAULT_VIDEO_ASPECT_RATIO
        desiredVideoAspectRatio = DEFAULT_VIDEO_ASPECT_RATIO
        lastAppliedVideoProjection = null
        lastAppliedVideoDistanceMeters = Float.NaN
        lastAppliedVideoScale = Float.NaN
        lastAppliedVideoYawDeg = Float.NaN
        lastAppliedVideoPitchDeg = Float.NaN
    }

    private fun onVideoSurfaceReady(entity: Entity, surface: Surface) {
        val expectedEntity = activeVideoEntity
        if (expectedEntity == null || expectedEntity.id != entity.id) return
        if (!surface.isValid) return
        activeVideoSurface = surface
        videoAmbientTeeFailedForSurface = null
        syncVideoSurfaceRouting(viewModel.uiState.value, viewModel.playerState.value)
    }

    /**
     * 安全协调 ExoPlayer 与 OpenXR `MediaPanel` `Surface` 的生产者切换：
     * - 在 `VR_AMBIENT` 2D/曲面氛围模式、真 HDR 片源（自动/强制 HDR10/HLG）、用户自定义色彩调节，
     *   或 3D/VR180 近距自动对焦开启时启用 `VideoAmbientSurfaceTee`；
     * - 纯 SDR 默认参数且非氛围、未开启近距自动对焦时彻底释放 Tee，让 MediaCodec 零开销直出原始 OpenXR `Surface`；
     * - 在 Tee 已存活状态下切换氛围开关或拖动 HDR/色彩/对焦参数仅原子刷新着色器 uniform，0 闪断、0 重建 EGL。
     */
    private fun syncVideoSurfaceRouting(
        cinemaState: CinemaUiState,
        playerState: PlayerUiState,
        mediaSpecChanged: Boolean = false
    ) {
        val rawSurface = activeVideoSurface?.takeIf { it.isValid } ?: return
        val format = activeVideoFormat ?: playerState.activeFormat
        if (mediaSpecChanged) {
            pausedTeeWakeupJob?.cancel()
            pausedTeeWakeupJob = null
        }

        val is2DProjection = isReshapable2DProjection(format.projection)
        val isAmbient2D = cinemaState.environmentMode == EnvironmentMode.VR_AMBIENT && is2DProjection
        val isStereoProcessingActive = format.stereoLayout != StereoLayout.MONO &&
            cinemaState.vrAutofocusConfig.enabled
        val shouldUseTee = playerState.isActive &&
            VideoColorPipelinePolicy.needsGpuVideoTee(
                isAmbient2DActive = isAmbient2D,
                detected = playerState.videoColorInfo,
                userConfig = cinemaState.videoColorConfig,
                is2DProjection = is2DProjection,
                isStereoProcessingActive = isStereoProcessingActive
            ) &&
            videoAmbientTeeFailedForSurface !== rawSurface

        if (shouldUseTee) {
            val existingTee = videoAmbientTee
            val existingInput = existingTee?.inputSurface
            if (existingTee != null && existingTee.rawOutputSurface === rawSurface && existingInput?.isValid == true) {
                if (mediaSpecChanged) {
                    existingTee.resetForNewMedia(playerState.videoColorInfo)
                    environment3DManager?.clearLiveVideoFeed()
                }
                existingTee.updateStereoLayout(format.stereoLayout)
                existingTee.setAmbientSamplingEnabled(isAmbient2D)
                existingTee.updateColorInputs(
                    detectedColor = playerState.videoColorInfo,
                    userConfig = cinemaState.videoColorConfig
                )
                existingTee.updateStereoRenderState(
                    compareOriginal = cinemaState.vrStereoCompareOriginal,
                    projection = format.projection
                )
                existingTee.updateAutofocusConfig(cinemaState.vrAutofocusConfig)
                if (!isAmbient2D) {
                    environment3DManager?.clearLiveVideoFeed()
                }
                viewModel.attachVideoSurface(existingInput)
                return
            }

            // 已有同一 rawSurface 的异步 Tee 初始化在途：避免重复取消重建，待其就绪后自动同步最新全量状态
            if (videoAmbientTeeJob?.isActive == true && videoAmbientTeePendingSurface === rawSurface) {
                return
            }

            val generation = ++videoAmbientTeeGeneration
            videoAmbientTeeJob?.cancel()
            videoAmbientTeeJob = null
            videoAmbientTeePendingSurface = rawSurface

            val previousTee = detachVideoAmbientTeeHandle(detachFromPlayer = true)
            // 先从原始 OpenXR Surface 解绑 ExoPlayer（Media3 同步解绑），再异步建立 EGL WindowSurface
            viewModel.clearVideoSurface(rawSurface)

            val teeToWaitBeforeReuse = previousTee?.takeIf { it.rawOutputSurface === rawSurface }
            if (previousTee != null && teeToWaitBeforeReuse == null) {
                previousTee.releaseAsync()
            }

            videoAmbientTeeJob = activityScope.launch {
                try {
                    if (teeToWaitBeforeReuse != null) {
                        // 在 IO 线程等待同一 ANativeWindow 的旧 EGL 窗口解绑完成，主线程 0 阻塞且零 BufferQueue 冲突
                        withContext(Dispatchers.IO) {
                            teeToWaitBeforeReuse.releaseBlocking()
                        }
                    }
                    if (generation != videoAmbientTeeGeneration ||
                        activeVideoSurface !== rawSurface ||
                        !rawSurface.isValid ||
                        !viewModel.playerState.value.isActive
                    ) {
                        return@launch
                    }
                    val latestUiBeforeCreate = viewModel.uiState.value
                    val latestPlayerBeforeCreate = viewModel.playerState.value
                    val latestFormatBeforeCreate = activeVideoFormat ?: latestPlayerBeforeCreate.activeFormat
                    val latestIsAmbient2D = latestUiBeforeCreate.environmentMode == EnvironmentMode.VR_AMBIENT &&
                        isReshapable2DProjection(latestFormatBeforeCreate.projection)

                    val createdTee = VideoAmbientSurfaceTee.createSuspending(
                        rawOutputSurface = rawSurface,
                        initialStereoLayout = latestFormatBeforeCreate.stereoLayout,
                        initialDetectedColor = latestPlayerBeforeCreate.videoColorInfo,
                        initialUserConfig = latestUiBeforeCreate.videoColorConfig,
                        initialAmbientSamplingEnabled = latestIsAmbient2D,
                        onSampledRgbaFrame = { rgbaBottomUp, width, height ->
                            environment3DManager?.submitLiveVideoRgbaFrame(rgbaBottomUp, width, height)
                        },
                        onFrameDataSpaceDetected = { detected ->
                            viewModel.reportHardwareVideoColorInfo(detected, source = "surfaceDataSpace")
                        },
                        onFatalGlError = {
                            activityScope.launch {
                                val currentTee = videoAmbientTee
                                if (currentTee != null && currentTee.rawOutputSurface === rawSurface) {
                                    videoAmbientTeeFailedForSurface = rawSurface
                                    val failedTee = detachVideoAmbientTeeHandle(detachFromPlayer = true)
                                    val fallbackGen = ++videoAmbientTeeGeneration
                                    if (failedTee != null) {
                                        withContext(Dispatchers.IO) { failedTee.releaseBlocking() }
                                    }
                                    if (fallbackGen == videoAmbientTeeGeneration &&
                                        activeVideoSurface === rawSurface &&
                                        viewModel.playerState.value.isActive &&
                                        rawSurface.isValid
                                    ) {
                                        viewModel.attachVideoSurface(rawSurface)
                                        val latestPlayer = viewModel.playerState.value
                                        if (!latestPlayer.isPlaying) {
                                            viewModel.seekTo(latestPlayer.positionMs)
                                        }
                                    }
                                }
                            }
                        },
                        onStereoRuntimeSnapshot = { snapshot ->
                            activityScope.launch {
                                if (viewModel.playerState.value.isActive) {
                                    viewModel.reportVrStereoRuntimeSnapshot(snapshot)
                                }
                            }
                        }
                    )

                    if (generation != videoAmbientTeeGeneration ||
                        activeVideoSurface !== rawSurface ||
                        !rawSurface.isValid ||
                        !viewModel.playerState.value.isActive
                    ) {
                        createdTee?.releaseAsync()
                        return@launch
                    }

                    val teeInput = createdTee?.inputSurface
                    if (createdTee != null && teeInput != null && teeInput.isValid) {
                        val liveUi = viewModel.uiState.value
                        val livePlayer = viewModel.playerState.value
                        val liveFormat = activeVideoFormat ?: livePlayer.activeFormat
                        val liveAmbient2D = liveUi.environmentMode == EnvironmentMode.VR_AMBIENT &&
                            isReshapable2DProjection(liveFormat.projection)
                        videoAmbientTee = createdTee
                        createdTee.updateStereoLayout(liveFormat.stereoLayout)
                        createdTee.setAmbientSamplingEnabled(liveAmbient2D)
                        createdTee.updateColorInputs(
                            detectedColor = livePlayer.videoColorInfo,
                            userConfig = liveUi.videoColorConfig
                        )
                        createdTee.updateHeadGazeAndIpd(
                            gazeEyeU = lastGazeRoiU,
                            gazeEyeV = lastGazeRoiV,
                            userIpdMeters = lastMeasuredUserIpdMeters
                        )
                        createdTee.updateStereoRenderState(
                            compareOriginal = liveUi.vrStereoCompareOriginal,
                            projection = liveFormat.projection
                        )
                        createdTee.updateAutofocusConfig(liveUi.vrAutofocusConfig)
                        if (!liveAmbient2D) {
                            environment3DManager?.clearLiveVideoFeed()
                        }
                        viewModel.attachVideoSurface(teeInput)
                        // 暂停态首次挂 Tee 时 MediaCodec.setOutputSurface 不会主动重绘旧帧，160ms 未锁存则轻寻当前位点唤醒静态帧
                        if (!livePlayer.isPlaying) {
                            schedulePausedTeeWakeup(createdTee)
                        }
                    } else {
                        createdTee?.releaseAsync()
                        videoAmbientTeeFailedForSurface = rawSurface
                        viewModel.attachVideoSurface(rawSurface)
                    }
                } finally {
                    if (videoAmbientTeePendingSurface === rawSurface && generation == videoAmbientTeeGeneration) {
                        videoAmbientTeePendingSurface = null
                    }
                }
            }
        } else {
            val generation = ++videoAmbientTeeGeneration
            videoAmbientTeeJob?.cancel()
            videoAmbientTeeJob = null
            videoAmbientTeePendingSurface = null

            val oldTee = detachVideoAmbientTeeHandle(detachFromPlayer = true)
            if (oldTee != null) {
                if (playerState.isActive && oldTee.rawOutputSurface === rawSurface) {
                    // 动态从 Tee 退回同一 OpenXR Surface 直出：先在 IO 线程等待 EGL 解绑 ANativeWindow，
                    // 主线程 0 阻塞且避免 MediaCodec 抢占已连接 BufferQueue
                    videoAmbientTeeJob = activityScope.launch {
                        withContext(Dispatchers.IO) {
                            oldTee.releaseBlocking()
                        }
                        if (generation == videoAmbientTeeGeneration &&
                            activeVideoSurface === rawSurface &&
                            rawSurface.isValid &&
                            viewModel.playerState.value.isActive
                        ) {
                            viewModel.attachVideoSurface(rawSurface)
                            // 暂停态从 GPU Tee 退回原始 OpenXR Surface 时，MediaCodec.setOutputSurface 不会主动重绘，
                            // 立即轻寻当前真实位点刷新原画，防止关闭自动对焦后仍残留旧减压帧
                            val latestPlayer = viewModel.playerState.value
                            if (!latestPlayer.isPlaying) {
                                viewModel.seekTo(latestPlayer.positionMs)
                            }
                        }
                    }
                } else {
                    oldTee.releaseAsync()
                    if (playerState.isActive) {
                        viewModel.attachVideoSurface(rawSurface)
                    }
                }
            } else if (playerState.isActive) {
                viewModel.attachVideoSurface(rawSurface)
            }
        }
    }

    private fun schedulePausedTeeWakeup(createdTee: VideoAmbientSurfaceTee) {
        pausedTeeWakeupJob?.cancel()
        pausedTeeWakeupJob = activityScope.launch {
            delay(PAUSED_TEE_WAKEUP_DELAY_MS)
            val latestPlayer = viewModel.playerState.value
            if (videoAmbientTee === createdTee &&
                !createdTee.hasLatchedVideoFrame() &&
                latestPlayer.isActive &&
                !latestPlayer.isPlaying
            ) {
                viewModel.seekTo(latestPlayer.positionMs)
            }
        }
    }

    private fun resetVrStereoSpatialState() {
        pausedTeeWakeupJob?.cancel()
        pausedTeeWakeupJob = null
        lastGazeRoiU = 0.5f
        lastGazeRoiV = 0.5f
        lastMeasuredUserIpdMeters = VideoStereoShaderMath.DEFAULT_USER_IPD_METERS
    }

    private fun detachVideoAmbientTeeHandle(detachFromPlayer: Boolean): VideoAmbientSurfaceTee? {
        pausedTeeWakeupJob?.cancel()
        pausedTeeWakeupJob = null
        val tee = videoAmbientTee ?: return null
        videoAmbientTee = null
        if (detachFromPlayer) {
            val teeInput = tee.inputSurface
            if (teeInput != null) {
                viewModel.clearVideoSurface(teeInput)
            }
        }
        environment3DManager?.clearLiveVideoFeed()
        return tee
    }

    private fun releaseVideoAmbientTee(detachFromPlayer: Boolean) {
        videoAmbientTeeGeneration++
        videoAmbientTeeJob?.cancel()
        videoAmbientTeeJob = null
        videoAmbientTeePendingSurface = null
        val tee = detachVideoAmbientTeeHandle(detachFromPlayer = detachFromPlayer) ?: return
        tee.releaseAsync()
    }

    private fun buildVideoSpecKey(playerState: PlayerUiState): String? {
        val spec = playerState.activeSpec ?: return null
        return "${spec.itemId}|${spec.mediaSourceId}|${spec.playSessionId}|${spec.streamUrl}"
    }

    private fun computeBrowserSpatialPlacement(cinemaState: CinemaUiState): BrowserSpatialPlacement {
        return SpatialOverlayPolicy.computeBrowserAndNavRailPlacement(
            yawDeg = liveBrowserYawDeg,
            pitchDeg = liveBrowserPitchDeg,
            distanceMeters = cinemaState.browserDistanceMeters,
            scale = cinemaState.browserScale,
            baseCylinderRadiusMeters = BROWSER_CYLINDER_RADIUS_M,
            browserWidthMeters = BROWSER_WIDTH_M,
            navRailWidthMeters = NAV_RAIL_WIDTH_M,
            navRailGapMeters = NAV_RAIL_GAP_M,
            rightOffsetMeters = BROWSER_RIGHT_OFFSET_M,
            upOffsetMeters = BROWSER_UP_OFFSET_M
        )
    }

    private fun BrowserSpatialPlacement.toBrowserPose(): Pose {
        val fwd = Vector3(browserDirX, browserDirY, browserDirZ)
        val up = Vector3(upX, upY, upZ)
        return Pose(
            Vector3(browserOriginX, browserOriginY, browserOriginZ),
            Quaternion.lookRotation(fwd, up)
        )
    }

    private fun BrowserSpatialPlacement.toNavRailPose(): Pose {
        val navDir = Vector3(navDirX, navDirY, navDirZ)
        val up = Vector3(upX, upY, upZ)
        return Pose(
            Vector3(navPosX, navPosY, navPosZ),
            Quaternion.lookRotation(navDir, up)
        )
    }

    private fun updateBrowserTransforms(
        cinemaState: CinemaUiState,
        forceUpdate: Boolean = false
    ) {
        val yaw = liveBrowserYawDeg
        val pitch = liveBrowserPitchDeg
        val dist = cinemaState.browserDistanceMeters.coerceIn(
            CinemaUiState.MIN_BROWSER_DISTANCE_METERS,
            CinemaUiState.MAX_BROWSER_DISTANCE_METERS
        )
        val scale = cinemaState.browserScale.coerceIn(
            CinemaUiState.MIN_BROWSER_SCALE,
            CinemaUiState.MAX_BROWSER_SCALE
        )
        val scaleChanged = scale != lastAppliedBrowserScale
        val poseChanged = forceUpdate ||
            yaw != lastAppliedBrowserYawDeg ||
            pitch != lastAppliedBrowserPitchDeg ||
            dist != lastAppliedBrowserDistanceMeters ||
            scaleChanged
        if (!poseChanged) return

        lastAppliedBrowserYawDeg = yaw
        lastAppliedBrowserPitchDeg = pitch
        lastAppliedBrowserDistanceMeters = dist
        lastAppliedBrowserScale = scale

        val placement = computeBrowserSpatialPlacement(cinemaState)
        mainBrowserEntity?.setComponent(Transform(placement.toBrowserPose()))
        navRailEntity?.setComponent(Transform(placement.toNavRailPose()))
        if (forceUpdate || scaleChanged) {
            mainBrowserEntity?.setComponent(Scale(Vector3(scale, scale, scale)))
            navRailEntity?.setComponent(Scale(Vector3(scale, scale, 1f)))
        }
    }

    private fun applyLiveBrowserOrbitTransforms() {
        val cinemaState = viewModel.uiState.value
        val playerState = viewModel.playerState.value
        updateBrowserTransforms(cinemaState)
        environment3DManager?.updateScreenFrame(computeAmbientScreenFrame(cinemaState, playerState))
    }

    private fun applyLiveCinemaOrbitTransforms() {
        val format = activeVideoFormat ?: return
        val cinemaState = viewModel.uiState.value
        val playerState = viewModel.playerState.value
        updateActiveVideoTransform(format, cinemaState)
        updateOrbitingOverlays(cinemaState)
        environment3DManager?.updateScreenFrame(computeAmbientScreenFrame(cinemaState, playerState))
    }

    private fun updateOrbitingOverlays(
        cinemaState: CinemaUiState = viewModel.uiState.value,
        forceSubtitlesUpdate: Boolean = false
    ) {
        val yaw = liveScreenYawDeg
        val pitch = liveScreenPitchDeg
        val handMode = cinemaState.isHandTrackingActive
        val orbitChanged = yaw != lastAppliedOrbitYawDeg || pitch != lastAppliedOrbitPitchDeg
        val handModeChanged = handMode != lastAppliedOrbitHandMode
        if (orbitChanged || handModeChanged) {
            lastAppliedOrbitYawDeg = yaw
            lastAppliedOrbitPitchDeg = pitch
            lastAppliedOrbitHandMode = handMode
            if (orbitChanged) {
                playerHudEntity?.setComponent(Transform(computeHudPose(yaw, pitch)))
            }
            playerDrawerEntity?.setComponent(
                Transform(computeHudDrawerPose(yaw, pitch, isHandMode = handMode))
            )
        }
        updateSubtitlesTransform(cinemaState, forceUpdate = forceSubtitlesUpdate)
    }

    private fun buildSubtitlesPanelSettings(
        isCurved: Boolean,
        baseCylinderRadiusMeters: Float
    ): UIPanelSettings {
        val shape = if (isCurved) {
            CylinderShapeOptions(
                radius = baseCylinderRadiusMeters.coerceAtLeast(SUBTITLES_MIN_BASE_CYLINDER_RADIUS_M),
                width = SUBTITLES_WIDTH_M,
                height = SUBTITLES_HEIGHT_M
            )
        } else {
            QuadShapeOptions(
                width = SUBTITLES_WIDTH_M,
                height = SUBTITLES_HEIGHT_M
            )
        }
        return UIPanelSettings(
            shape = shape,
            rendering = UIPanelRenderOptions(
                renderMode = PanelRenderMode.Layer(
                    layerBlendType = PanelShapeLayerBlendType.ALPHA_BLEND
                )
            ),
            style = PanelStyleOptions(themeResourceId = R.style.PanelAppThemeTransparent),
            input = PanelInputOptions(clickButtons = 0),
            display = DpPerMeterDisplayOptions(
                dpPerMeter = SUBTITLES_DP_PER_METER,
                resolutionScale = UI_RESOLUTION_SCALE
            )
        )
    }

    private fun updateSubtitlesTransform(
        cinemaState: CinemaUiState,
        forceUpdate: Boolean = false
    ) {
        val playerState = viewModel.playerState.value
        val yaw = liveScreenYawDeg
        val pitch = liveScreenPitchDeg
        val dist = cinemaState.subtitleDistanceMeters
        val offset = cinemaState.subtitleVerticalOffsetDeg
        val subScale = cinemaState.subtitleScale
        val screenDist = cinemaState.screenDistanceMeters
        val screenScale = cinemaState.screenScale
        val videoAspect = playerState.videoAspectRatio
        val projection = activeVideoFormat?.projection ?: playerState.activeFormat.projection

        val expectedCurved = projection == VideoProjection.CURVED_2D
        val pendingCurvatureReshape = subtitlesPanelSceneObject != null &&
            expectedCurved != lastAppliedSubIsCurved

        if (!forceUpdate &&
            !pendingCurvatureReshape &&
            yaw == lastAppliedSubYawDeg &&
            pitch == lastAppliedSubPitchDeg &&
            dist == lastAppliedSubDistanceMeters &&
            offset == lastAppliedSubVerticalOffsetDeg &&
            subScale == lastAppliedSubScaleFactor &&
            screenDist == lastAppliedSubScreenDistanceMeters &&
            screenScale == lastAppliedSubScreenScale &&
            abs(videoAspect - lastAppliedSubVideoAspectRatio) <= VIDEO_ASPECT_RATIO_EPSILON &&
            projection == lastAppliedSubProjection
        ) {
            return
        }
        lastAppliedSubYawDeg = yaw
        lastAppliedSubPitchDeg = pitch
        lastAppliedSubDistanceMeters = dist
        lastAppliedSubVerticalOffsetDeg = offset
        lastAppliedSubScaleFactor = subScale
        lastAppliedSubScreenDistanceMeters = screenDist
        lastAppliedSubScreenScale = screenScale
        lastAppliedSubVideoAspectRatio = videoAspect
        lastAppliedSubProjection = projection

        val placement = SpatialOverlayPolicy.computeScreenMatchedSubtitlePlacement(
            screenYawDeg = yaw,
            screenPitchDeg = pitch,
            subtitleDistanceMeters = dist,
            subtitleVerticalOffsetDeg = offset,
            subtitleScaleFactor = subScale,
            screenDistanceMeters = screenDist,
            screenScale = screenScale,
            videoAspectRatio = videoAspect,
            projection = projection,
            videoCylinderRadiusMeters = VIDEO_CYLINDER_RADIUS_M,
            baseSubtitleWidthMeters = SUBTITLES_WIDTH_M,
            baseSubtitleHeightMeters = SUBTITLES_HEIGHT_M
        )

        // CURVED_2D 下动态将字幕 Compositor 层重塑为与曲面银幕严格同心同弧度的 SceneCylinderLayer，
        // 切回 FLAT_2D / VR180 / VR360 时自动恢复平面 SceneQuadLayer；仅在曲率显著变化且 reshape 成功后更新缓存。
        val panelObj = subtitlesPanelSceneObject
        if (panelObj != null) {
            val needReshape = placement.isCurved != lastAppliedSubIsCurved ||
                (placement.isCurved && (
                    lastAppliedSubBaseCylinderRadiusM.isNaN() ||
                        abs(placement.baseCylinderRadiusMeters - lastAppliedSubBaseCylinderRadiusM) > SUBTITLE_CYLINDER_RADIUS_RESHAPE_EPSILON_M
                    ))
            if (needReshape) {
                val reshaped = runCatching {
                    val config = buildSubtitlesPanelSettings(
                        isCurved = placement.isCurved,
                        baseCylinderRadiusMeters = placement.baseCylinderRadiusMeters
                    ).toPanelConfigOptions()
                    panelObj.reshape(config)
                    panelObj.layer?.setZIndex(1)
                }.isSuccess
                if (reshaped) {
                    lastAppliedSubIsCurved = placement.isCurved
                    lastAppliedSubBaseCylinderRadiusM = if (placement.isCurved) placement.baseCylinderRadiusMeters else Float.NaN
                }
            }
        }

        val radialDir = Vector3(placement.dirX, placement.dirY, placement.dirZ)
        val pos = Vector3(placement.posX, placement.posY, placement.posZ)
        subtitlesEntity?.setComponent(Transform(Pose(pos, Quaternion.lookRotation(radialDir))))
        val scaleZ = if (placement.isCurved) placement.uniformScale else 1f
        subtitlesEntity?.setComponent(
            Scale(Vector3(placement.uniformScale, placement.uniformScale, scaleZ))
        )
    }

    private fun sphericalDirection(yawDeg: Float, pitchDeg: Float): Vector3 =
        SpatialOverlayPolicy.withSphericalDirection(yawDeg, pitchDeg) { x, y, z ->
            Vector3(x, y, z)
        }

    private fun computeHudPose(
        yawDeg: Float = 0f,
        pitchDeg: Float = 0f
    ): Pose {
        val hudPitchDeg = (pitchDeg + HUD_RELATIVE_PITCH_DEG).coerceIn(-72f, 72f)
        val radialDir = sphericalDirection(yawDeg, hudPitchDeg)
        val pos = Vector3(
            radialDir.x * HUD_DISTANCE_M,
            radialDir.y * HUD_DISTANCE_M,
            radialDir.z * HUD_DISTANCE_M
        )
        // radialDir 本身已从眼部原点指向播控球面位置，其正面 -Z 精准面向人眼；
        // 额外微调 -2° 使触控面略微上仰，平视与躺姿仰看均自然对准视线
        val tiltPitchDeg = (hudPitchDeg - 2.0f).coerceIn(-78f, 76f)
        val tiltedForward = sphericalDirection(yawDeg, tiltPitchDeg)
        return Pose(pos, Quaternion.lookRotation(tiltedForward))
    }

    private fun computeHudDrawerPose(
        yawDeg: Float = 0f,
        pitchDeg: Float = 0f,
        isHandMode: Boolean = false
    ): Pose {
        val baseRelativePitch = if (isHandMode) {
            HUD_DRAWER_RELATIVE_PITCH_DEG + HUD_DRAWER_HAND_MODE_PITCH_OFFSET_DEG
        } else {
            HUD_DRAWER_RELATIVE_PITCH_DEG
        }
        val drawerPitchDeg = (pitchDeg + baseRelativePitch).coerceIn(-68f, 74f)
        val radialDir = sphericalDirection(yawDeg, drawerPitchDeg)
        val pos = Vector3(
            radialDir.x * HUD_DISTANCE_M,
            radialDir.y * HUD_DISTANCE_M,
            radialDir.z * HUD_DISTANCE_M
        )
        val tiltPitchDeg = (drawerPitchDeg - 1.5f).coerceIn(-74f, 76f)
        val tiltedForward = sphericalDirection(yawDeg, tiltPitchDeg)
        return Pose(pos, Quaternion.lookRotation(tiltedForward))
    }

    private fun computeSubtitlesPose(
        yawDeg: Float = 0f,
        pitchDeg: Float = 0f,
        subtitleDistanceMeters: Float = CinemaUiState.DEFAULT_SUBTITLE_DISTANCE_METERS,
        subtitleVerticalOffsetDeg: Float = CinemaUiState.DEFAULT_SUBTITLE_PITCH_OFFSET_DEG
    ): Pose {
        val placement = SpatialOverlayPolicy.computeSubtitlePlacement(
            screenYawDeg = yawDeg,
            screenPitchDeg = pitchDeg,
            subtitleDistanceMeters = subtitleDistanceMeters,
            subtitleVerticalOffsetDeg = subtitleVerticalOffsetDeg
        )
        val radialDir = Vector3(placement.dirX, placement.dirY, placement.dirZ)
        val pos = Vector3(placement.posX, placement.posY, placement.posZ)
        return Pose(pos, Quaternion.lookRotation(radialDir))
    }

    private fun computeVideoPose(
        projection: VideoProjection,
        screenDistanceMeters: Float,
        screenScale: Float
    ): Pose {
        val clampedDistance = screenDistanceMeters.coerceIn(
            CinemaUiState.MIN_SCREEN_DISTANCE_METERS,
            CinemaUiState.MAX_SCREEN_DISTANCE_METERS
        )
        val clampedScale = screenScale.coerceIn(
            CinemaUiState.MIN_SCREEN_SCALE,
            CinemaUiState.MAX_SCREEN_SCALE
        )
        val dir = sphericalDirection(liveScreenYawDeg, liveScreenPitchDeg)
        val rot = Quaternion.lookRotation(dir)
        return when (projection) {
            VideoProjection.VR180, VideoProjection.VR360 -> {
                Pose(Vector3(0f, 0f, 0f), rot)
            }
            VideoProjection.CURVED_2D -> {
                val centerRadiusOffset = clampedDistance - (VIDEO_CYLINDER_RADIUS_M * clampedScale)
                Pose(
                    Vector3(
                        dir.x * centerRadiusOffset,
                        dir.y * centerRadiusOffset,
                        dir.z * centerRadiusOffset
                    ),
                    rot
                )
            }
            VideoProjection.FLAT_2D -> {
                Pose(
                    Vector3(
                        dir.x * clampedDistance,
                        dir.y * clampedDistance,
                        dir.z * clampedDistance
                    ),
                    rot
                )
            }
        }
    }

    private fun computeVideoScale(
        projection: VideoProjection,
        screenScale: Float
    ): Vector3 {
        return when (projection) {
            VideoProjection.VR180, VideoProjection.VR360 -> Vector3(1f, 1f, 1f)
            VideoProjection.FLAT_2D, VideoProjection.CURVED_2D -> {
                val s = screenScale.coerceIn(
                    CinemaUiState.MIN_SCREEN_SCALE,
                    CinemaUiState.MAX_SCREEN_SCALE
                )
                Vector3(s, s, s)
            }
        }
    }

    private fun registerPointerHand(sourceOfInput: Entity) {
        val attachmentType = sourceOfInput.tryGetComponent<AvatarAttachment>()?.type ?: return
        when (attachmentType) {
            "left_controller", "left_hand" ->
                ControllerDriftFilter.registerHandEntity(sourceOfInput.id, isLeftHand = true)
            "right_controller", "right_hand" ->
                ControllerDriftFilter.registerHandEntity(sourceOfInput.id, isLeftHand = false)
        }
    }

    private fun createHoverTracker(
        targetSet: MutableSet<Long>,
        onEnter: (() -> Unit)? = null
    ): InputListener = object : InputListener {
        override fun onHoverStart(receiver: SceneObject, sourceOfInput: Entity) {
            registerPointerHand(sourceOfInput)
            targetSet.add(sourceOfInput.id)
            onEnter?.invoke()
        }

        override fun onHoverStop(receiver: SceneObject, sourceOfInput: Entity) {
            targetSet.remove(sourceOfInput.id)
            ControllerDriftFilter.clearAnalogScrollSample(sourceOfInput.id)
        }

        override fun onPointerEvent(
            receiver: SceneObject,
            hitInfo: HitInfo,
            type: Int,
            sourceOfInput: Entity,
            scrollInfo: Vector2,
            semanticType: Int
        ) {
            if (ControllerDriftFilter.isLeftHandDevice(sourceOfInput.id.toInt()) == null) {
                registerPointerHand(sourceOfInput)
            }
            if (semanticType == SemanticType.Scroll.id || scrollInfo.x != 0f || scrollInfo.y != 0f) {
                ControllerDriftFilter.recordAnalogScrollSample(
                    entityId = sourceOfInput.id,
                    scrollX = scrollInfo.x,
                    scrollY = scrollInfo.y
                )
            }
        }
    }

    /**
     * 挂载于 2D/曲面/VR180/VR360 视频面板的轻量模拟摇杆监听器：
     * 不消费点击、不拦截 HUD 开关，仅采集手柄指向银幕期间的连续模拟 `scrollInfo`（`-1..+1`），
     * 让播放中轻推右手摇杆上下即可细腻调音，彻底告别必须推至极限才生效的困扰。
     */
    private fun createVideoAnalogStickListener(): InputListener = object : InputListener {
        override fun onHoverStart(receiver: SceneObject, sourceOfInput: Entity) {
            registerPointerHand(sourceOfInput)
        }

        override fun onHoverStop(receiver: SceneObject, sourceOfInput: Entity) {
            ControllerDriftFilter.clearAnalogScrollSample(sourceOfInput.id)
        }

        override fun onPointerEvent(
            receiver: SceneObject,
            hitInfo: HitInfo,
            type: Int,
            sourceOfInput: Entity,
            scrollInfo: Vector2,
            semanticType: Int
        ) {
            if (ControllerDriftFilter.isLeftHandDevice(sourceOfInput.id.toInt()) == null) {
                registerPointerHand(sourceOfInput)
            }
            if (semanticType == SemanticType.Scroll.id || scrollInfo.x != 0f || scrollInfo.y != 0f) {
                ControllerDriftFilter.recordAnalogScrollSample(
                    entityId = sourceOfInput.id,
                    scrollX = scrollInfo.x,
                    scrollY = scrollInfo.y
                )
            }
        }
    }

    private fun mapMicrogestureBit(bit: Int): HandMicrogestureType? = when (bit) {
        MicrogestureBits.LeftMicrogestureSwipeLeft,
        MicrogestureBits.RightMicrogestureSwipeLeft -> HandMicrogestureType.SWIPE_LEFT
        MicrogestureBits.LeftMicrogestureSwipeRight,
        MicrogestureBits.RightMicrogestureSwipeRight -> HandMicrogestureType.SWIPE_RIGHT
        MicrogestureBits.LeftMicrogestureSwipeForward,
        MicrogestureBits.RightMicrogestureSwipeForward -> HandMicrogestureType.SWIPE_FORWARD
        MicrogestureBits.LeftMicrogestureSwipeBack,
        MicrogestureBits.RightMicrogestureSwipeBack -> HandMicrogestureType.SWIPE_BACK
        MicrogestureBits.LeftMicrogestureTapThumb,
        MicrogestureBits.RightMicrogestureTapThumb -> HandMicrogestureType.TAP_THUMB
        else -> null
    }

    private fun StereoLayout.toSpatialStereoMode(): StereoMode {
        return when (this) {
            StereoLayout.MONO -> StereoMode.None
            StereoLayout.SIDE_BY_SIDE -> StereoMode.LeftRight
            StereoLayout.TOP_BOTTOM -> StereoMode.UpDown
        }
    }

    override fun onStop() {
        viewModel.flushHomeSnapshot(blocking = false)
        super.onStop()
    }

    /**
     * 幂等释放所有空间/原生/GPU 资源：
     * Meta Spatial SDK 0.15.0 `VrActivity.onPause()` 在 Activity 退出时会先于 `onDestroy()` 触发 `onSpatialShutdown()`
     * 并销毁底层 OpenXR/Scene 原生对象；提前在此释放视频实体、EGL Tee、3D 氛围球幕、协程与微手势监听，
     * 并在 `onDestroy()` 保留幂等兜底，彻底杜绝原生 Use-After-Free。
     */
    private fun teardownSpatialResources() {
        if (spatialResourcesTornDown) return
        spatialResourcesTornDown = true

        viewModel.flushHomeSnapshot(blocking = false)
        if (isFinishing && viewModel.playerState.value.isActive && viewModel.playerState.value.isPlaying) {
            viewModel.togglePlayPause()
        }
        wasPlayingBeforeMenu = false
        wasPausedBySystemMenu = false
        isGripDraggingBrowser = false
        isGripDraggingScreen = false
        cachedShowControllers = null
        cachedShowHands = null
        ThumbstickScrollAxisFilter.suppressScrollForBrowserDrag = false
        hoveredBrowserPointers.clear()
        hoveredNavRailPointers.clear()
        hoveredHudPointers.clear()
        hoveredDrawerPointers.clear()
        subtitlesPanelSceneObject = null
        microgestureListenerHandle?.let { handle ->
            runCatching { systemManager.tryFindSystem<MicrogesturesSystem>()?.removeListener(handle) }
        }
        microgestureListenerHandle = null
        handMicrogestureController.reset()
        cinemaInputSystem = null
        viewModel.registerRecordAudioPermissionRequester(null)
        viewModel.setOnPostSeekVideoFrameListener(null)
        ambientPaletteJob?.cancel()
        ambientPaletteJob = null
        resetVrStereoSpatialState()
        activityScope.cancel()
        teardownActiveVideoEntity()
        environment3DManager?.destroy()
        environment3DManager = null
        ControllerDriftFilter.resetSessionState()
    }

    override fun onSpatialShutdown() {
        teardownSpatialResources()
        super.onSpatialShutdown()
    }

    override fun onDestroy() {
        teardownSpatialResources()
        super.onDestroy()
    }

    /**
     * 极轻 YouTube 风格氛围长缓动上传系统：颜色收敛时 1 次 volatile 判断即返回（0 开销）；
     * 过渡期间以 ~24Hz 按 `tau = 1.45s` 丝滑原地刷新单张 16KB 纹理，柔和不剧变、零分配零闪烁。
     */
    private class AmbientTextureUploadSystem(
        private val managerProvider: () -> SpatialEnvironment3DManager?
    ) : SystemBase() {
        override fun execute() {
            managerProvider()?.tickSmoothTransition()
        }
    }

    /**
     * 轻量 ~15Hz VR180/3D 近距自动对焦注视点与物理瞳距（IPD）同步系统（热路径零堆分配）：
     * - 仅在播放 3D/VR 立体视频、开启近距自动对焦且 `VideoAmbientSurfaceTee` 存活时工作，其余状态直接返回；
     * - 在 Spatial 帧循环安全读取 `scene.getViewerPose()` 与 `scene.getEyeOffsets()`（采用 try/catch 避免 Result<Float> 装箱）；
     * - 按 `126° × 72°` 非对称 ROI 区间（水平 `[0.35, 0.65]`、垂直 `[0.20, 0.80]`）将 `(roiU, roiV)` 与 `ipdMeters` 无锁写入 Tee。
     */
    @OptIn(SpatialSDKExperimentalAPI::class)
    private inner class VrStereoGazeSystem : SystemBase() {
        private var lastTickNs: Long = 0L
        private val uvScratch = FloatArray(2)

        override fun execute() {
            val tee = videoAmbientTee ?: return
            if (!viewModel.playerState.value.isActive) return
            if (!viewModel.uiState.value.vrAutofocusConfig.enabled) return
            val format = activeVideoFormat ?: return
            if (format.stereoLayout == StereoLayout.MONO) return

            val nowNs = System.nanoTime()
            if (lastTickNs != 0L && (nowNs - lastTickNs) < GAZE_SYNC_INTERVAL_NS) return
            lastTickNs = nowNs

            val ipdMeters = try {
                val offsets = scene.getEyeOffsets()
                val dx = offsets.second.x - offsets.first.x
                val dy = offsets.second.y - offsets.first.y
                val dz = offsets.second.z - offsets.first.z
                val distSq = dx * dx + dy * dy + dz * dz
                if (distSq.isFinite() && distSq > 0.0001f) {
                    VideoStereoShaderMath.sanitizeIpdMeters(sqrt(distSq))
                } else {
                    VideoStereoShaderMath.DEFAULT_USER_IPD_METERS
                }
            } catch (_: Throwable) {
                VideoStereoShaderMath.DEFAULT_USER_IPD_METERS
            }

            var roiU = 0.5f
            var roiV = 0.5f

            if (format.projection == VideoProjection.VR180 || format.projection == VideoProjection.VR360) {
                val headFwd = try {
                    scene.getViewerPose().forward()
                } catch (_: Throwable) {
                    null
                }
                if (headFwd != null) {
                    val yawDeg = liveScreenYawDeg
                    val pitchDeg = liveScreenPitchDeg
                    if (format.projection == VideoProjection.VR180) {
                        VideoStereoShaderMath.computeVr180GazeEyeUvInto(
                            headFwdX = headFwd.x,
                            headFwdY = headFwd.y,
                            headFwdZ = headFwd.z,
                            screenYawDeg = yawDeg,
                            screenPitchDeg = pitchDeg,
                            outUv = uvScratch,
                            clampMinU = VideoStereoShaderMath.ROI_CENTER_CLAMP_U_MIN,
                            clampMaxU = VideoStereoShaderMath.ROI_CENTER_CLAMP_U_MAX,
                            clampMinV = VideoStereoShaderMath.ROI_CENTER_CLAMP_V_MIN,
                            clampMaxV = VideoStereoShaderMath.ROI_CENTER_CLAMP_V_MAX
                        )
                        roiU = uvScratch[0]
                        roiV = uvScratch[1]
                    } else {
                        // VR360 水平跨度 360°（VR180 的 2 倍）、垂直 180°，先不截断再按 0.5 映射到 [0, 1]
                        VideoStereoShaderMath.computeVr180GazeEyeUvInto(
                            headFwdX = headFwd.x,
                            headFwdY = headFwd.y,
                            headFwdZ = headFwd.z,
                            screenYawDeg = yawDeg,
                            screenPitchDeg = pitchDeg,
                            outUv = uvScratch,
                            clampMin = -1f,
                            clampMax = 2f
                        )
                        roiU = (0.5f + (uvScratch[0] - 0.5f) * 0.5f).coerceIn(
                            VideoStereoShaderMath.ROI_CENTER_CLAMP_U_MIN,
                            VideoStereoShaderMath.ROI_CENTER_CLAMP_U_MAX
                        )
                        roiV = uvScratch[1].coerceIn(
                            VideoStereoShaderMath.ROI_CENTER_CLAMP_V_MIN,
                            VideoStereoShaderMath.ROI_CENTER_CLAMP_V_MAX
                        )
                    }
                }
            }

            lastGazeRoiU = roiU
            lastGazeRoiV = roiV
            lastMeasuredUserIpdMeters = ipdMeters
            tee.updateHeadGazeAndIpd(
                gazeEyeU = roiU,
                gazeEyeV = roiV,
                userIpdMeters = ipdMeters
            )
        }
    }

    companion object {
        private const val REQUEST_CODE_RECORD_AUDIO = 7101
        private const val GAZE_SYNC_INTERVAL_NS = 66_000_000L
        private const val PAUSED_TEE_WAKEUP_DELAY_MS = 160L
        private const val AMBIENT_SAMPLE_SIZE_PX = 32

        // 均衡视野与高挑竖向空间的环绕微曲面主视口：
        // - 保持 UI_DP_PER_METER = 700f（交互控件物理尺寸维持最佳舒适手感）；
        // - 微收窄主宽 2.36m -> 2.12m、拔高主高 1.32m -> 1.50m（逻辑视口 1484dp × 1050dp，
        //   纹理 2271×1607px = 3.65MP，90Hz 轻负载高清晰，水平 ~64°、垂直 ~44° 视野更从容）。
        private const val UI_DP_PER_METER = 700f
        private const val UI_RESOLUTION_SCALE = 0.85f
        private const val HUD_DP_PER_METER = 800f
        private const val SUBTITLES_DP_PER_METER = 800f

        // 宏阔高挑微曲面：默认视距 1.85m（由 CinemaUiState.browserDistanceMeters 驱动），曲率半径 2.15m
        private const val BROWSER_CYLINDER_RADIUS_M = 2.15f
        private const val BROWSER_WIDTH_M = 2.12f
        private const val BROWSER_HEIGHT_M = 1.50f
        private const val BROWSER_RIGHT_OFFSET_M = 0.14f
        // ReferenceSpace.LOCAL 下 y=0 即实时眼高，微降 2cm 匹配高挑视口黄金平视线
        private const val BROWSER_UP_OFFSET_M = -0.02f

        // 左翼导航栏与主屏严格等高同弧：280dp × 1050dp
        private const val NAV_RAIL_WIDTH_M = 0.40f
        private const val NAV_RAIL_HEIGHT_M = 1.50f
        private const val NAV_RAIL_GAP_M = 0.06f

        // 底部紧凑播控栏（1.22m × 0.275m @ 800 dp/m -> 976dp × 220dp，充裕容纳手追大号返回胶囊、上下集胶囊与悬停放大余量；
        // 手柄模式缩放 1.0x（顶沿 -16.81°），手追模式放大 1.14x（顶沿 -16.02°），均与上方抽屉保留清晰安全间距）
        private const val HUD_WIDTH_M = 1.22f
        private const val HUD_HEIGHT_M = 0.275f
        private const val HUD_DISTANCE_M = 1.38f
        private const val HUD_RELATIVE_PITCH_DEG = -22.5f
        private const val HUD_CONTROLLER_MODE_SCALE = 1.0f
        private const val HUD_HAND_MODE_SCALE = 1.14f

        // 独立播控悬浮面板（1.22m × 0.54m @ 800 dp/m -> 976dp × 432dp，与播控栏齐宽；仅打开面板或连播倒计时时显现并启用碰撞）
        // 手柄模式俯角 -4.8°（底沿 -15.87°，距 HUD 顶沿 0.94° / ~2.3cm），手追模式上移至 -3.2°（底沿 -14.27°，距放大后 HUD 顶沿 1.75° / ~4.2cm）
        private const val HUD_DRAWER_WIDTH_M = 1.22f
        private const val HUD_DRAWER_HEIGHT_M = 0.54f
        private const val HUD_DRAWER_RELATIVE_PITCH_DEG = -4.8f
        private const val HUD_DRAWER_HAND_MODE_PITCH_OFFSET_DEG = 1.6f

        // 全画幅非碰撞 ASS/SRT 空间字幕画布（1.64m × 0.88m @ 800 dp/m -> 1312dp × 704dp，支持顶部/中部/底部与 \pos）
        private const val SUBTITLES_WIDTH_M = 1.64f
        private const val SUBTITLES_HEIGHT_M = 0.88f
        private const val SUBTITLES_MIN_BASE_CYLINDER_RADIUS_M = 0.60f
        private const val SUBTITLE_CYLINDER_RADIUS_RESHAPE_EPSILON_M = 0.05f

        private const val VIDEO_CYLINDER_RADIUS_M = 3.20f
        private const val VIDEO_ASPECT_RATIO_EPSILON = 0.01f
        private const val ORBIT_UI_FEEDBACK_INTERVAL_MS = 140L
    }
}

/**
 * 纯 Kotlin 空间字幕位姿与 HUD 可见性策略（零 Android/OpenXR 原生依赖，支持 JVM 单元测试直测）。
 */
internal data class SubtitleSphericalPlacement(
    val clampedDistanceMeters: Float,
    val clampedVerticalOffsetDeg: Float,
    val effectivePitchDeg: Float,
    val dirX: Float,
    val dirY: Float,
    val dirZ: Float,
    val posX: Float,
    val posY: Float,
    val posZ: Float,
    val uniformScale: Float = 1f,
    val isCurved: Boolean = false,
    val baseCylinderRadiusMeters: Float = 0f
)

internal data class BrowserSpatialPlacement(
    val clampedDistanceMeters: Float,
    val clampedScale: Float,
    val browserOriginX: Float,
    val browserOriginY: Float,
    val browserOriginZ: Float,
    val browserDirX: Float,
    val browserDirY: Float,
    val browserDirZ: Float,
    val navPosX: Float,
    val navPosY: Float,
    val navPosZ: Float,
    val navDirX: Float,
    val navDirY: Float,
    val navDirZ: Float,
    val upX: Float,
    val upY: Float,
    val upZ: Float
)

internal data class AvatarVisibilityDecision(
    val showControllers: Boolean,
    val showHands: Boolean
)

internal object SpatialOverlayPolicy {

    /**
     * 依据播放态、「播放时不显示手柄」设置与手追激活态决定 `AvatarSystem` 的手柄与虚拟手模型可见性：
     * - 非播放态或关闭该开关时：手柄与虚拟手均保持可见；
     * - 播放态且开启该开关、处于手柄模式（`!isHandTrackingActive`）时：
     *   同时关闭 `showControllers` 与 `showHands`（Meta Spatial SDK 0.15.0 仅关闭手柄时会回退渲染空手虚拟手模型），
     *   而 `IsdkDefaultCursorSystem` 的激光射线完全独立绘制，交互与射线 100% 保留；
     * - 播放态且开启该开关、切入手势追踪（`isHandTrackingActive == true`）时：
     *   保持隐藏手柄（防止重新拿起手柄时闪烁），同时恢复虚拟手模型以确保手追操作可见。
     */
    fun resolveAvatarVisibility(
        isPlaying: Boolean,
        hideControllersDuringPlayback: Boolean,
        isHandTrackingActive: Boolean
    ): AvatarVisibilityDecision {
        if (!isPlaying || !hideControllersDuringPlayback) {
            return AvatarVisibilityDecision(showControllers = true, showHands = true)
        }
        return AvatarVisibilityDecision(
            showControllers = false,
            showHands = isHandTrackingActive
        )
    }

    private const val MIN_EFFECTIVE_SUBTITLE_PITCH_DEG = -68f
    private const val MAX_EFFECTIVE_SUBTITLE_PITCH_DEG = 75f
    private const val SUBTITLE_MIN_IN_FRONT_GAP_M = 0.14f
    private const val MIN_SAFE_SUBTITLE_DISTANCE_M = 1.05f
    private const val VR_SPHERE_RADIUS_M = 12.0f
    private val DEFAULT_VR_STEREO_SNAPSHOT = VrStereoRuntimeSnapshot()

    /**
     * 90Hz 空间同步层专用的 `PlayerUiState` 裁剪：剥离每 500ms 跳动的播放时钟与缓冲速率，
     * 避免 `syncSceneWithState()` 在稳态播放期间每秒空转。
     */
    fun normalizeSpatialPlayerState(state: PlayerUiState): PlayerUiState = state.copy(
        positionMs = 0L,
        durationMs = 0L,
        bufferingSpeedBytesPerSec = 0L
    )

    /**
     * 90Hz 空间同步层专用的 `CinemaUiState` 裁剪：剥离高频语音音量波形与 5Hz VR 立体对焦遥测快照。
     */
    fun normalizeSpatialUiState(state: CinemaUiState): CinemaUiState = state.copy(
        voiceSearch = if (state.voiceSearch.audioLevel != 0f) {
            state.voiceSearch.copy(audioLevel = 0f)
        } else {
            state.voiceSearch
        },
        vrStereoRuntimeSnapshot = DEFAULT_VR_STEREO_SNAPSHOT
    )

    /**
     * 左侧导航栏 Compose 订阅等价判断：仅追踪导航栏实际渲染字段，
     * 彻底避免播放态、VR 对焦遥测或语音波形变化触发隐藏导航栏重组。
     */
    fun navRailUiStateEquivalent(a: CinemaUiState, b: CinemaUiState): Boolean =
        a.activeCollection == b.activeCollection &&
            a.activeServer == b.activeServer &&
            a.destination == b.destination &&
            a.embyFolderStack == b.embyFolderStack &&
            a.environmentMode == b.environmentMode &&
            a.hasPrivacyPin == b.hasPrivacyPin &&
            a.isHandTrackingActive == b.isHandTrackingActive &&
            a.isPrivacyUnlocked == b.isPrivacyUnlocked &&
            a.isTestingServer == b.isTestingServer &&
            a.lanServerUrl == b.lanServerUrl &&
            a.libraries == b.libraries &&
            a.libraryViewMode == b.libraryViewMode &&
            a.selectedItem == b.selectedItem &&
            a.serverConnectionStatus == b.serverConnectionStatus &&
            a.servers == b.servers &&
            a.showPinUnlockModal == b.showPinUnlockModal &&
            a.showScrapeDetailSheet == b.showScrapeDetailSheet &&
            a.showSettings == b.showSettings &&
            a.voiceSearch.isActive == b.voiceSearch.isActive &&
            a.webDavCurrentDir == b.webDavCurrentDir

    /**
     * 底部播控栏 Compose 订阅等价判断：剥离 VR 遥测、语音状态与浏览态字段。
     */
    fun playerHudUiStateEquivalent(a: CinemaUiState, b: CinemaUiState): Boolean =
        a.activeEpisodeId == b.activeEpisodeId &&
            a.detailParts == b.detailParts &&
            a.environmentMode == b.environmentMode &&
            a.episodes == b.episodes &&
            a.isHandTrackingActive == b.isHandTrackingActive &&
            a.microScrubState == b.microScrubState &&
            a.playbackQueue == b.playbackQueue &&
            a.playbackQueueIndex == b.playbackQueueIndex &&
            a.playerHudDrawer == b.playerHudDrawer &&
            a.playerHudLocked == b.playerHudLocked &&
            a.playerHudVisible == b.playerHudVisible &&
            a.playerQuickFeedback == b.playerQuickFeedback

    /**
     * 底部播控栏 `PlayerUiState` 裁剪：
     * - 播控栏隐藏且无快捷反馈（或处于锁屏/微进度预览）时剥离 `positionMs` 与 `bufferingSpeedBytesPerSec`，
     *   消除隐藏状态下每秒 2 次的无效 Compose 重组；
     * - 始终剥离字幕 Cue 文本，避免每句字幕切换触发播控栏重组。
     */
    fun normalizeHudPlayerState(cinemaState: CinemaUiState, playerState: PlayerUiState): PlayerUiState {
        val needsLiveClock = playerState.isActive &&
            !cinemaState.microScrubState.isActive &&
            ((cinemaState.playerHudVisible && !cinemaState.playerHudLocked) ||
                !cinemaState.playerQuickFeedback.isNullOrBlank())
        return if (needsLiveClock) {
            playerState.copy(
                currentSubtitleText = "",
                subtitleCues = emptyList()
            )
        } else {
            playerState.copy(
                positionMs = 0L,
                durationMs = 0L,
                bufferingSpeedBytesPerSec = 0L,
                currentSubtitleText = "",
                subtitleCues = emptyList()
            )
        }
    }

    /**
     * 底部播控栏外层静态状态裁剪：在 `normalizeHudPlayerState` 基础上剥离 `positionMs` 与 `durationMs`，
     * 使 500ms 播放时钟仅通过 `positionMsProvider` / `durationMsProvider` 驱动进度条与时间文本，
     * 避免顶行/底行静态按钮、徽章与胶囊以 2Hz 整树重组。
     */
    fun normalizeHudStaticPlayerState(cinemaState: CinemaUiState, playerState: PlayerUiState): PlayerUiState =
        normalizeHudPlayerState(cinemaState, playerState).copy(
            positionMs = 0L,
            durationMs = 0L
        )

    /**
     * 独立播控抽屉面板 Compose 订阅等价判断：
     * - 抽屉与连播倒计时均关闭时零重组；
     * - 忽略语音搜索波形与微进度预览；仅在打开「画面设置」抽屉时追踪 `vrStereoRuntimeSnapshot`。
     */
    fun playerDrawerUiStateEquivalent(a: CinemaUiState, b: CinemaUiState): Boolean {
        if (a.isHandTrackingActive != b.isHandTrackingActive ||
            a.playerHudVisible != b.playerHudVisible ||
            a.playerHudLocked != b.playerHudLocked ||
            a.playerHudDrawer != b.playerHudDrawer ||
            a.nextEpisodeCountdownSec != b.nextEpisodeCountdownSec
        ) {
            return false
        }
        val drawerVisible = a.nextEpisodeCountdownSec != null ||
            (a.playerHudVisible && !a.playerHudLocked && a.playerHudDrawer != PlayerHudDrawer.NONE)
        if (!drawerVisible) {
            return true
        }
        val needVrSnapshot = a.playerHudVisible &&
            !a.playerHudLocked &&
            a.playerHudDrawer == PlayerHudDrawer.DISPLAY
        return a.activeEpisodeId == b.activeEpisodeId &&
            a.autoPlayNextEnabled == b.autoPlayNextEnabled &&
            a.environmentMode == b.environmentMode &&
            a.episodes == b.episodes &&
            a.nextEpisodeCandidate == b.nextEpisodeCandidate &&
            a.nextQueueCandidate == b.nextQueueCandidate &&
            a.playbackQueue == b.playbackQueue &&
            a.playbackQueueIndex == b.playbackQueueIndex &&
            a.screenDistanceMeters == b.screenDistanceMeters &&
            a.screenPitchDeg == b.screenPitchDeg &&
            a.screenScale == b.screenScale &&
            a.screenYawDeg == b.screenYawDeg &&
            a.subtitleBgAlpha == b.subtitleBgAlpha &&
            a.subtitleDistanceMeters == b.subtitleDistanceMeters &&
            a.subtitleFontSizeSp == b.subtitleFontSizeSp &&
            a.subtitleScale == b.subtitleScale &&
            a.subtitleVerticalOffsetDeg == b.subtitleVerticalOffsetDeg &&
            a.videoColorConfig == b.videoColorConfig &&
            a.vrAutofocusConfig == b.vrAutofocusConfig &&
            a.vrStereoCompareOriginal == b.vrStereoCompareOriginal &&
            (!needVrSnapshot || a.vrStereoRuntimeSnapshot == b.vrStereoRuntimeSnapshot)
    }

    /**
     * 独立字幕面板 Compose 订阅等价判断：
     * 剥离语音波形、微进度与 HUD 状态；仅在开启 VR 自动对焦调试浮层时响应 `vrStereoRuntimeSnapshot`，
     * 彻底杜绝 VR180 播放期间字幕面板 5Hz 无效重组。
     */
    fun subtitlesUiStateEquivalent(a: CinemaUiState, b: CinemaUiState): Boolean {
        if (a.subtitleBgAlpha != b.subtitleBgAlpha ||
            a.subtitleFontSizeSp != b.subtitleFontSizeSp ||
            a.subtitleVerticalOffsetDeg != b.subtitleVerticalOffsetDeg ||
            a.vrAutofocusConfig.debugOverlayEnabled != b.vrAutofocusConfig.debugOverlayEnabled
        ) {
            return false
        }
        return if (a.vrAutofocusConfig.debugOverlayEnabled) {
            a.vrStereoRuntimeSnapshot == b.vrStereoRuntimeSnapshot
        } else {
            true
        }
    }

    /**
     * 计算主界面曲面屏与左翼导航栏在任意球面环绕角 `(yawDeg, pitchDeg)`、视距与缩放比例下的严格共弧刚体位姿：
     * - 当 `(yaw=0, pitch=0, dist=1.85m, scale=1.0)` 时与历史默认坐标完全一致；
     * - 缩放 `scale` 同时按比例缩放主屏宽度、高度、圆柱半径、导航栏宽高及呼吸间隙，确保拖拽或调大调小永不错位、永不穿模。
     */
    fun computeBrowserAndNavRailPlacement(
        yawDeg: Float = 0f,
        pitchDeg: Float = 0f,
        distanceMeters: Float = CinemaUiState.DEFAULT_BROWSER_DISTANCE_METERS,
        scale: Float = CinemaUiState.DEFAULT_BROWSER_SCALE,
        baseCylinderRadiusMeters: Float = 2.15f,
        browserWidthMeters: Float = 2.12f,
        navRailWidthMeters: Float = 0.40f,
        navRailGapMeters: Float = 0.06f,
        rightOffsetMeters: Float = 0.14f,
        upOffsetMeters: Float = -0.02f
    ): BrowserSpatialPlacement {
        val clampedDist = distanceMeters.coerceIn(
            CinemaUiState.MIN_BROWSER_DISTANCE_METERS,
            CinemaUiState.MAX_BROWSER_DISTANCE_METERS
        )
        val clampedScale = scale.coerceIn(
            CinemaUiState.MIN_BROWSER_SCALE,
            CinemaUiState.MAX_BROWSER_SCALE
        )
        val yawRad = Math.toRadians(yawDeg.toDouble())
        val pitchRad = Math.toRadians(pitchDeg.toDouble())
        val sinY = sin(yawRad).toFloat()
        val cosY = cos(yawRad).toFloat()
        val sinP = sin(pitchRad).toFloat()
        val cosP = cos(pitchRad).toFloat()

        // 左手系 (+X 右, +Y 上, +Z 前) 正交局部基
        val fwdX = sinY * cosP
        val fwdY = sinP
        val fwdZ = cosY * cosP

        val rightX = cosY
        val rightY = 0f
        val rightZ = -sinY

        val upX = -sinY * sinP
        val upY = cosP
        val upZ = -cosY * sinP

        val scaledRadius = baseCylinderRadiusMeters * clampedScale
        val rOff = rightOffsetMeters * clampedScale
        val uOff = upOffsetMeters * clampedScale

        val surfaceX = fwdX * clampedDist + rightX * rOff + upX * uOff
        val surfaceY = fwdY * clampedDist + rightY * rOff + upY * uOff
        val surfaceZ = fwdZ * clampedDist + rightZ * rOff + upZ * uOff

        val originX = surfaceX - fwdX * scaledRadius
        val originY = surfaceY - fwdY * scaledRadius
        val originZ = surfaceZ - fwdZ * scaledRadius

        val navAngleRad = -(((browserWidthMeters / 2f) + navRailGapMeters + (navRailWidthMeters / 2f)) /
            baseCylinderRadiusMeters).toDouble()
        val sinN = sin(navAngleRad).toFloat()
        val cosN = cos(navAngleRad).toFloat()

        val navDirX = rightX * sinN + fwdX * cosN
        val navDirY = rightY * sinN + fwdY * cosN
        val navDirZ = rightZ * sinN + fwdZ * cosN

        val navPosX = originX + navDirX * scaledRadius
        val navPosY = originY + navDirY * scaledRadius
        val navPosZ = originZ + navDirZ * scaledRadius

        return BrowserSpatialPlacement(
            clampedDistanceMeters = clampedDist,
            clampedScale = clampedScale,
            browserOriginX = originX,
            browserOriginY = originY,
            browserOriginZ = originZ,
            browserDirX = fwdX,
            browserDirY = fwdY,
            browserDirZ = fwdZ,
            navPosX = navPosX,
            navPosY = navPosY,
            navPosZ = navPosZ,
            navDirX = navDirX,
            navDirY = navDirY,
            navDirZ = navDirZ,
            upX = upX,
            upY = upY,
            upZ = upZ
        )
    }

    fun isHudInteractive(
        playerHudVisible: Boolean,
        nextEpisodeCountdownSec: Int?
    ): Boolean = playerHudVisible || nextEpisodeCountdownSec != null

    fun shouldShowHudEntity(
        isPlaying: Boolean,
        playerHudVisible: Boolean,
        playerQuickFeedback: String?,
        nextEpisodeCountdownSec: Int?
    ): Boolean = isPlaying && (
        playerHudVisible ||
            !playerQuickFeedback.isNullOrBlank() ||
            nextEpisodeCountdownSec != null
        )

    fun shouldShowHudBarEntity(
        isPlaying: Boolean,
        playerHudVisible: Boolean,
        playerQuickFeedback: String?,
        microScrubActive: Boolean = false
    ): Boolean = isPlaying && (
        playerHudVisible || !playerQuickFeedback.isNullOrBlank() || microScrubActive
        )

    fun shouldShowDrawerEntity(
        isPlaying: Boolean,
        playerHudVisible: Boolean,
        playerHudLocked: Boolean,
        playerHudDrawer: PlayerHudDrawer,
        nextEpisodeCountdownSec: Int?
    ): Boolean = isPlaying && (
        nextEpisodeCountdownSec != null ||
            (playerHudVisible && !playerHudLocked && playerHudDrawer != PlayerHudDrawer.NONE)
        )

    inline fun <R> withSphericalDirection(
        yawDeg: Float,
        pitchDeg: Float,
        block: (x: Float, y: Float, z: Float) -> R
    ): R {
        val yawRad = Math.toRadians(yawDeg.toDouble())
        val pitchRad = Math.toRadians(pitchDeg.toDouble())
        val cosPitch = cos(pitchRad)
        return block(
            (sin(yawRad) * cosPitch).toFloat(),
            sin(pitchRad).toFloat(),
            (cos(yawRad) * cosPitch).toFloat()
        )
    }

    fun computeSubtitlePlacement(
        screenYawDeg: Float = 0f,
        screenPitchDeg: Float = 0f,
        subtitleDistanceMeters: Float = CinemaUiState.DEFAULT_SUBTITLE_DISTANCE_METERS,
        subtitleVerticalOffsetDeg: Float = CinemaUiState.DEFAULT_SUBTITLE_PITCH_OFFSET_DEG
    ): SubtitleSphericalPlacement {
        val clampedDistance = subtitleDistanceMeters.coerceIn(
            CinemaUiState.MIN_SUBTITLE_DISTANCE_METERS,
            CinemaUiState.MAX_SUBTITLE_DISTANCE_METERS
        )
        val clampedVerticalOffset = subtitleVerticalOffsetDeg.coerceIn(
            CinemaUiState.MIN_SUBTITLE_PITCH_OFFSET_DEG,
            CinemaUiState.MAX_SUBTITLE_PITCH_OFFSET_DEG
        )
        val effectivePitchDeg = (screenPitchDeg + clampedVerticalOffset).coerceIn(
            MIN_EFFECTIVE_SUBTITLE_PITCH_DEG,
            MAX_EFFECTIVE_SUBTITLE_PITCH_DEG
        )
        return withSphericalDirection(screenYawDeg, effectivePitchDeg) { dx, dy, dz ->
            SubtitleSphericalPlacement(
                clampedDistanceMeters = clampedDistance,
                clampedVerticalOffsetDeg = clampedVerticalOffset,
                effectivePitchDeg = effectivePitchDeg,
                dirX = dx,
                dirY = dy,
                dirZ = dz,
                posX = dx * clampedDistance,
                posY = dy * clampedDistance,
                posZ = dz * clampedDistance,
                uniformScale = 1f
            )
        }
    }

    /**
     * 银幕精确对齐 + 景深强制前置 + 立体视差内收字幕位姿计算：
     * 1. **永不落于视频后方**：将字幕距离严格限幅在 `screenDist - 0.14m` 以内；
     * 2. **视差与弧度内收**：因字幕层恒定位于视频前方，双目 IPD 立体视差与曲面弧度会使 100% 投影角显得略大于视频层；
     *    引入 `subtitleScaleFactor`（默认 `0.90f`，用户可调 `0.65..1.05`）将字幕层张角温和内收至视频层内侧，
     *    同时在 `CURVED_2D` 下维持与银幕严格同心的曲率半径 `R_s = R_v * (d_sub / d_screen)`，绝不外溢或穿模！
     */
    fun computeScreenMatchedSubtitlePlacement(
        screenYawDeg: Float,
        screenPitchDeg: Float,
        subtitleDistanceMeters: Float,
        subtitleVerticalOffsetDeg: Float,
        screenDistanceMeters: Float,
        screenScale: Float,
        videoAspectRatio: Float,
        projection: VideoProjection,
        videoCylinderRadiusMeters: Float = 3.20f,
        baseSubtitleWidthMeters: Float = 1.64f,
        baseSubtitleHeightMeters: Float = 0.88f,
        subtitleScaleFactor: Float = CinemaUiState.DEFAULT_SUBTITLE_SCALE
    ): SubtitleSphericalPlacement {
        val clampedUserSubDist = subtitleDistanceMeters.coerceIn(
            CinemaUiState.MIN_SUBTITLE_DISTANCE_METERS,
            CinemaUiState.MAX_SUBTITLE_DISTANCE_METERS
        )
        val clampedVerticalOffset = subtitleVerticalOffsetDeg.coerceIn(
            CinemaUiState.MIN_SUBTITLE_PITCH_OFFSET_DEG,
            CinemaUiState.MAX_SUBTITLE_PITCH_OFFSET_DEG
        )
        val clampedSubScale = subtitleScaleFactor.coerceIn(
            CinemaUiState.MIN_SUBTITLE_SCALE,
            CinemaUiState.MAX_SUBTITLE_SCALE
        )

        if (projection == VideoProjection.VR180 || projection == VideoProjection.VR360) {
            val maxAllowed = (VR_SPHERE_RADIUS_M - SUBTITLE_MIN_IN_FRONT_GAP_M)
                .coerceAtLeast(MIN_SAFE_SUBTITLE_DISTANCE_M)
            val safeDist = minOf(clampedUserSubDist, maxAllowed).coerceAtLeast(MIN_SAFE_SUBTITLE_DISTANCE_M)
            val effectivePitchDeg = (screenPitchDeg + clampedVerticalOffset).coerceIn(
                MIN_EFFECTIVE_SUBTITLE_PITCH_DEG,
                MAX_EFFECTIVE_SUBTITLE_PITCH_DEG
            )
            return withSphericalDirection(screenYawDeg, effectivePitchDeg) { dx, dy, dz ->
                SubtitleSphericalPlacement(
                    clampedDistanceMeters = safeDist,
                    clampedVerticalOffsetDeg = clampedVerticalOffset,
                    effectivePitchDeg = effectivePitchDeg,
                    dirX = dx,
                    dirY = dy,
                    dirZ = dz,
                    posX = dx * safeDist,
                    posY = dy * safeDist,
                    posZ = dz * safeDist,
                    uniformScale = clampedSubScale
                )
            }
        }

        val clampedScreenDist = screenDistanceMeters.coerceIn(
            CinemaUiState.MIN_SCREEN_DISTANCE_METERS,
            CinemaUiState.MAX_SCREEN_DISTANCE_METERS
        )
        val clampedScreenScale = screenScale.coerceIn(
            CinemaUiState.MIN_SCREEN_SCALE,
            CinemaUiState.MAX_SCREEN_SCALE
        )
        val (baseVideoW, baseVideoH) = VideoAspectRatioCalculator.computePhysicalVideoDimensions(videoAspectRatio)
        val videoW = baseVideoW * clampedScreenScale
        val videoH = baseVideoH * clampedScreenScale

        val isCurved = projection == VideoProjection.CURVED_2D
        // 曲面模式下字幕与银幕采用同心视角等比曲面贴合（P_s = k * P_v），全弧面每一度都恒定悬于银幕正前方 >= 14cm；
        // 平面模式下同样严格限幅在银幕前方 >= 14cm，杜绝字幕落于视频后方。
        val maxAllowedSubDist = (clampedScreenDist - SUBTITLE_MIN_IN_FRONT_GAP_M)
            .coerceAtLeast(MIN_SAFE_SUBTITLE_DISTANCE_M)
        val effectiveSubDist = minOf(clampedUserSubDist, maxAllowedSubDist)
            .coerceAtLeast(MIN_SAFE_SUBTITLE_DISTANCE_M)

        // 将银幕物理宽高按视距角投影到字幕距离，再乘以立体视差与弧度内收系数（默认 0.90），
        // 使更靠前的字幕层在双目视角下略小于视频层、边界干净内收且字形零拉伸
        val projRatio = (effectiveSubDist / clampedScreenDist).coerceIn(0.25f, 1.0f)
        val effectiveRatio = projRatio * clampedSubScale
        val targetSubW = (videoW * effectiveRatio).coerceIn(0.55f, 3.40f)
        val targetSubH = (videoH * effectiveRatio).coerceIn(0.38f, 2.30f)
        val uniformScale = maxOf(
            targetSubW / baseSubtitleWidthMeters.coerceAtLeast(0.2f),
            targetSubH / baseSubtitleHeightMeters.coerceAtLeast(0.2f)
        ).coerceIn(0.42f, 2.40f)

        val effectivePitchDeg = screenPitchDeg.coerceIn(
            MIN_EFFECTIVE_SUBTITLE_PITCH_DEG,
            MAX_EFFECTIVE_SUBTITLE_PITCH_DEG
        )
        return withSphericalDirection(screenYawDeg, effectivePitchDeg) { dx, dy, dz ->
            if (isCurved) {
                // 同心视角等比曲面半径：R_s = (R_v * screenScale) * (effectiveSubDist / screenDist)
                // 由于 Entity 同时挂载 uniform 3D Scale(s, s, s)，CylinderShapeOptions 传入基半径 r0 = R_s / s；
                // Cylinder 实体原点置于 dir * (effectiveSubDist - r0 * s)，保证实际曲面中心严格落在 effectiveSubDist 处且与视频弧面处处同心贴合！
                val worldVideoRadius = (videoCylinderRadiusMeters * clampedScreenScale).coerceAtLeast(0.5f)
                val desiredWorldSubRadius = worldVideoRadius * projRatio
                val minSafeBaseRadius = (baseSubtitleWidthMeters / Math.PI.toFloat()) + 0.08f
                val baseCylinderRadius = (desiredWorldSubRadius / uniformScale).coerceAtLeast(minSafeBaseRadius)
                val actualWorldSubRadius = baseCylinderRadius * uniformScale
                val cylinderCenterOffset = effectiveSubDist - actualWorldSubRadius
                SubtitleSphericalPlacement(
                    clampedDistanceMeters = effectiveSubDist,
                    clampedVerticalOffsetDeg = clampedVerticalOffset,
                    effectivePitchDeg = effectivePitchDeg,
                    dirX = dx,
                    dirY = dy,
                    dirZ = dz,
                    posX = dx * cylinderCenterOffset,
                    posY = dy * cylinderCenterOffset,
                    posZ = dz * cylinderCenterOffset,
                    uniformScale = uniformScale,
                    isCurved = true,
                    baseCylinderRadiusMeters = baseCylinderRadius
                )
            } else {
                SubtitleSphericalPlacement(
                    clampedDistanceMeters = effectiveSubDist,
                    clampedVerticalOffsetDeg = clampedVerticalOffset,
                    effectivePitchDeg = effectivePitchDeg,
                    dirX = dx,
                    dirY = dy,
                    dirZ = dz,
                    posX = dx * effectiveSubDist,
                    posY = dy * effectiveSubDist,
                    posZ = dz * effectiveSubDist,
                    uniformScale = uniformScale,
                    isCurved = false,
                    baseCylinderRadiusMeters = 0f
                )
            }
        }
    }
}
