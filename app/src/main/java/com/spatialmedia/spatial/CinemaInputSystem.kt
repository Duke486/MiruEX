package com.spatialmedia.spatial

import com.meta.spatial.core.Entity
import com.meta.spatial.core.Query
import com.meta.spatial.core.SystemBase
import com.meta.spatial.runtime.ButtonBits
import com.meta.spatial.toolkit.AvatarAttachment
import com.meta.spatial.toolkit.Controller
import com.meta.spatial.toolkit.ControllerType
import com.meta.spatial.toolkit.Transform
import com.spatialmedia.domain.MicroScrubState
import com.spatialmedia.player.HandPinchDragAction
import com.spatialmedia.player.HandPinchDragController
import com.spatialmedia.player.ThumbstickPlaybackAction
import com.spatialmedia.player.ThumbstickPlaybackController
import java.util.Locale
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2

/**
 * Meta Quest 手柄空间交互系统（严格基于 Meta Spatial SDK 0.15.0 字节码实证 API）。
 *
 * 完整交互映射（播放中无论播控栏是否开启均可靠响应）：
 * - **左右手独立防漂移**：通过 `AvatarAttachment.type`（`left_controller`/`left_hand` vs `right_controller`/`right_hand`）
 *   自动登记左右手实体 ID 至 `ControllerDriftFilter`，所有播放态摇杆快进、调音与侧键调距均先经过按手隔离的防漂移过滤；
 * - **侧扳机（`ButtonSqueezeL / ButtonSqueezeR` 按住拖拽）**：
 *   播放中按住任一手柄侧扳机即可在空间中上下左右 360° 球面环绕移动银幕（含躺姿拉至头顶仰看），
 *   以 90Hz 原生渲染帧率直驱空间实体；按住侧扳机同时上下推摇杆可实时拉远/拉近银幕距离。
 * - **B 键（`ButtonB`）**：全局分层返回（关抽屉 → 隐藏播控 → 退出播放 / 关弹窗 → 关设置 → 退详情 / 退子目录）。
 * - **A 键（`ButtonA`）**：播放中未悬停可见播控/抽屉面板时一键切换播放/暂停（悬停面板时由 SDK 原生点击，绝不双触发）。
 * - **X 键（`ButtonX`）**：播放中未悬停可见播控/抽屉面板时一键显隐播控栏。
 * - **手势追踪（`ControllerType.HAND`，与手柄 `ControllerType.CONTROLLER` 严格隔离）**：
 *   - 自动感知手追激活态并回调 `onHandTrackingActiveChanged`；
 *   - 播放中食指大拇指捏合（`HandsHSR::update` 映射为左 `ButtonX` / 右 `ButtonA`）：悬停 HUD/抽屉时由 SDK 原生点击与拖进度条；
 *     未悬停时驱动 [HandPinchDragController]（短捏显隐播控、水平捏拖微进度预览、垂直捏拖 1% 精细音量）；
 *   - 屏蔽无名指捏合（`ButtonB`）与小指捏合（`ButtonSqueezeL/R`），避免误触发返回或拖屏，且不向手柄防漂移或摇杆状态机注入数据。
 * - **食指扳机（`ButtonTriggerL / ButtonTriggerR`）**：
 *   - 射线悬停播控或抽屉面板时：由 SDK 原生点击按钮；
 *   - 未悬停播控或抽屉面板时：点击画面/空白处一键显隐播控栏。
 * - **摇杆快进/微进度预览 + 粘性轴锁防串轴调音（`ThumbstickPlaybackController`）**：
 *   - 左右短拨（`< 240ms`）：瞬移 `±15 秒`；
 *   - 左右长按（`>= 240ms`）：进入微进度悬浮预览，平滑加速推演目标时间、松手瞬间单次精准跳转；
 *   - 上下长按（`>= 110ms` 纯垂直确认）：1% 级精细音量调节（0%–100%），水平/垂直严格轴锁 + 160ms 正交冷却零串轴。
 * - **悬停保活**：任一指针悬停在可见播控/抽屉面板上时节流刷新隐藏倒计时。
 */
class CinemaInputSystem(
    private val isPlayerActive: () -> Boolean,
    private val isHudVisible: () -> Boolean,
    private val isPointerHoveringHud: (controllerEntityId: Long) -> Boolean,
    private val isPointerHoveringDrawer: (controllerEntityId: Long) -> Boolean,
    private val isPointerHoveringHorizontalDrawer: (controllerEntityId: Long) -> Boolean,
    private val isAnyPointerHoveringHudOrDrawer: () -> Boolean,
    private val getCurrentScreenOrbit: () -> Pair<Float, Float>,
    private val getCurrentBrowserOrbit: () -> Pair<Float, Float> = { 0f to 0f },
    private val getPlaybackClock: () -> Pair<Long, Long>,
    private val onScreenOrbitStart: () -> Unit,
    private val onScreenOrbitFrame: (yawDeg: Float, pitchDeg: Float) -> Unit,
    private val onScreenOrbitEnd: (yawDeg: Float, pitchDeg: Float) -> Unit,
    private val onGripDistanceStep: (deltaMeters: Float) -> Unit,
    private val onBrowserOrbitStart: () -> Unit = {},
    private val onBrowserOrbitFrame: (yawDeg: Float, pitchDeg: Float) -> Unit = { _, _ -> },
    private val onBrowserOrbitEnd: (yawDeg: Float, pitchDeg: Float) -> Unit = { _, _ -> },
    private val onBrowserGripDistanceStep: (deltaMeters: Float) -> Unit = {},
    private val onVolumeStep: (deltaPercent: Int) -> Unit,
    private val onBackPressed: () -> Unit,
    private val onPlayPause: () -> Unit,
    private val onToggleHud: () -> Unit,
    private val onSeekStep: (deltaMs: Long) -> Unit,
    private val onMicroScrubUpdate: (MicroScrubState) -> Unit,
    private val onMicroScrubCommit: (targetPositionMs: Long) -> Unit,
    private val onMicroScrubCancel: () -> Unit,
    private val onHudHoverKeepAlive: () -> Unit,
    private val onHandTrackingActiveChanged: (Boolean) -> Unit = {}
) : SystemBase() {

    private val controllerQuery = Query.where { has(Controller.id) }
    private val localControllers = ArrayList<Entity>(4)
    private val localControllerComponents = ArrayList<Controller>(4)
    private val handCache = HashMap<Long, Boolean>(4)
    private val yawPitchScratch = FloatArray(2)

    private val thumbstickController = ThumbstickPlaybackController()
    private val handPinchDragController = HandPinchDragController()
    private var hasHandTrackingState: Boolean = false
    private var lastHandTrackingActive: Boolean = false
    private var wasPlaying: Boolean = false
    private var lastHoverPingMs: Long = 0L
    private var lastGripDistanceTimeMs: Long = 0L

    fun isHandPinchDragging(): Boolean = handPinchDragController.isDragging

    // 侧扳机环绕拖拽状态（同时支持观影银幕与主界面面板，90Hz 渲染循环内零分配计算）
    private var draggingControllerId: Long = NO_ENTITY_ID
    private var draggingTargetIsPlayer: Boolean = false
    private var dragStartAimYawDeg: Float = 0f
    private var dragStartAimPitchDeg: Float = 0f
    private var dragStartScreenYawDeg: Float = 0f
    private var dragStartScreenPitchDeg: Float = 0f
    private var lastDragScreenYawDeg: Float = 0f
    private var lastDragScreenPitchDeg: Float = 0f

    override fun execute() {
        // 每帧仅查 1 次 entity.tryGetComponent<Controller>() 并缓存复用，彻底消除 90Hz 热路径上的重复 JNI 桥接查找
        localControllers.clear()
        localControllerComponents.clear()
        var anyLocalHandActive = false
        var anyLocalControllerActive = false
        for (entity in controllerQuery.eval()) {
            if (!entity.isLocal()) continue
            val ctrl = entity.tryGetComponent<Controller>() ?: continue
            localControllers.add(entity)
            localControllerComponents.add(ctrl)
            if (ctrl.type == ControllerType.CONTROLLER && !handCache.containsKey(entity.id)) {
                resolveAndRegisterIsLeftHand(entity, ctrl)
            }
            if (ctrl.isActive) {
                when (ctrl.type) {
                    ControllerType.HAND -> anyLocalHandActive = true
                    ControllerType.CONTROLLER -> anyLocalControllerActive = true
                    else -> Unit
                }
            }
        }
        val controllerCount = localControllers.size
        val now = ControllerDriftFilter.monotonicNowMs()
        val playing = isPlayerActive()
        val hudVisible = isHudVisible()

        val handModeActive = anyLocalHandActive && !anyLocalControllerActive
        if (!hasHandTrackingState || lastHandTrackingActive != handModeActive) {
            hasHandTrackingState = true
            lastHandTrackingActive = handModeActive
            onHandTrackingActiveChanged(handModeActive)
        }

        // 播放状态切换边界：入场重置防漂移守卫（拦截卡死漂移摇杆），并安全结束跨模式拖拽与微进度状态
        if (playing && !wasPlaying) {
            ControllerDriftFilter.resetPlaybackGuards(checkStuckOnEntry = true)
            if (draggingControllerId != NO_ENTITY_ID && !draggingTargetIsPlayer) {
                draggingControllerId = NO_ENTITY_ID
                onBrowserOrbitEnd(lastDragScreenYawDeg, lastDragScreenPitchDeg)
            }
            resetThumbstickAndCancelScrub()
            resetHandPinchAndCancelScrub()
        } else if (!playing && wasPlaying) {
            ControllerDriftFilter.resetPlaybackGuards(checkStuckOnEntry = false)
            if (draggingControllerId != NO_ENTITY_ID && draggingTargetIsPlayer) {
                draggingControllerId = NO_ENTITY_ID
                onScreenOrbitEnd(lastDragScreenYawDeg, lastDragScreenPitchDeg)
            }
            resetThumbstickAndCancelScrub()
            resetHandPinchAndCancelScrub()
        }
        wasPlaying = playing

        if (!playing || !handModeActive) {
            resetHandPinchAndCancelScrub()
        }
        if (!playing || handModeActive) {
            resetThumbstickAndCancelScrub()
        }

        // 1. 优先处理正在进行的侧扳机环绕拖拽（仅限物理手柄，播放态拖银幕，非播放态拖主界面与左侧导航栏；拖拽期间上下摇杆调距）
        val activeDragId = draggingControllerId
        if (activeDragId != NO_ENTITY_ID && draggingTargetIsPlayer == playing) {
            if (playing) {
                resetThumbstickAndCancelScrub()
                resetHandPinchAndCancelScrub()
            }
            var dragEntity: Entity? = null
            var dragCtrl: Controller? = null
            for (i in 0 until controllerCount) {
                val candidate = localControllers[i]
                if (candidate.id == activeDragId) {
                    dragEntity = candidate
                    dragCtrl = localControllerComponents[i]
                    break
                }
            }
            val stillHolding = dragCtrl != null &&
                dragCtrl.isActive &&
                dragCtrl.type == ControllerType.CONTROLLER &&
                dragCtrl.isDown(GRIP_BITS)

            if (stillHolding) {
                val pose = dragEntity!!.tryGetComponent<Transform>()?.transform
                if (pose != null) {
                    val aim = pose.forward()
                    directionToYawPitchDeg(aim.x, aim.y, aim.z, yawPitchScratch)
                    val currAimYaw = yawPitchScratch[0]
                    val currAimPitch = yawPitchScratch[1]
                    val deltaYaw = normalizeDeltaAngleDeg(currAimYaw - dragStartAimYawDeg)
                    val deltaPitch = currAimPitch - dragStartAimPitchDeg

                    val minYaw = if (draggingTargetIsPlayer) MIN_ORBIT_YAW_DEG else MIN_BROWSER_ORBIT_YAW_DEG
                    val maxYaw = if (draggingTargetIsPlayer) MAX_ORBIT_YAW_DEG else MAX_BROWSER_ORBIT_YAW_DEG
                    val minPitch = if (draggingTargetIsPlayer) MIN_ORBIT_PITCH_DEG else MIN_BROWSER_ORBIT_PITCH_DEG
                    val maxPitch = if (draggingTargetIsPlayer) MAX_ORBIT_PITCH_DEG else MAX_BROWSER_ORBIT_PITCH_DEG

                    val nextYaw = normalizeAngleDeg(dragStartScreenYawDeg + deltaYaw)
                        .coerceIn(minYaw, maxYaw)
                    val nextPitch = (dragStartScreenPitchDeg + deltaPitch)
                        .coerceIn(minPitch, maxPitch)

                    lastDragScreenYawDeg = nextYaw
                    lastDragScreenPitchDeg = nextPitch
                    if (draggingTargetIsPlayer) {
                        onScreenOrbitFrame(nextYaw, nextPitch)
                    } else {
                        onBrowserOrbitFrame(nextYaw, nextPitch)
                    }
                }

                // 按住侧扳机时配合过滤后的摇杆上下可实时拉远/拉近银幕或主界面距离
                val dragIsLeft = resolveAndRegisterIsLeftHand(dragEntity, dragCtrl!!)
                val filteredDragMask = resolveEffectiveThumbMask(dragCtrl, dragIsLeft, dragEntity.id, now)
                if (now - lastGripDistanceTimeMs >= GRIP_DISTANCE_THROTTLE_MS) {
                    val up = (filteredDragMask and ControllerDriftFilter.DIR_UP) != 0
                    val down = (filteredDragMask and ControllerDriftFilter.DIR_DOWN) != 0
                    val step = if (draggingTargetIsPlayer) GRIP_DISTANCE_STEP_M else BROWSER_GRIP_DISTANCE_STEP_M
                    when {
                        up && !down -> {
                            lastGripDistanceTimeMs = now
                            if (draggingTargetIsPlayer) {
                                onGripDistanceStep(+step)
                            } else {
                                onBrowserGripDistanceStep(+step)
                            }
                        }
                        down && !up -> {
                            lastGripDistanceTimeMs = now
                            if (draggingTargetIsPlayer) {
                                onGripDistanceStep(-step)
                            } else {
                                onBrowserGripDistanceStep(-step)
                            }
                        }
                    }
                }
                return
            } else {
                draggingControllerId = NO_ENTITY_ID
                if (draggingTargetIsPlayer) {
                    onScreenOrbitEnd(lastDragScreenYawDeg, lastDragScreenPitchDeg)
                } else {
                    onBrowserOrbitEnd(lastDragScreenYawDeg, lastDragScreenPitchDeg)
                }
            }
        }

        var combinedHorizDir = 0
        var combinedVertDir = 0
        var anyControllerHasActiveStick = false
        var allowHorizCombined = true
        var allowVertCombined = true

        // 手势追踪捏合候选实体：严格与物理手柄分支隔离
        val trackedPinchPointerId = handPinchDragController.activePointerId
        var trackedHandEntity: Entity? = null
        var trackedHandCtrl: Controller? = null
        var trackedHandHoveringAnyPanel = false
        var pinchingHandEntity: Entity? = null
        var pinchingHandCtrl: Controller? = null
        var pinchingHandHoveringAnyPanel = false
        var fallbackHandEntity: Entity? = null
        var fallbackHandCtrl: Controller? = null
        var fallbackHandHoveringAnyPanel = false

        for (i in 0 until controllerCount) {
            val entity = localControllers[i]
            val controller = localControllerComponents[i]
            if (!controller.isActive) continue

            val pointerId = entity.id
            val hoveringHud = playing && hudVisible && isPointerHoveringHud(pointerId)
            val hoveringDrawer = playing && isPointerHoveringDrawer(pointerId)
            val hoveringAnyPlayerPanel = hoveringHud || hoveringDrawer

            if (controller.type == ControllerType.HAND) {
                // 手势追踪分支：绝不触发侧键拖屏（小指捏合）、B 键返回（无名指捏合）或手柄防漂移/摇杆状态机
                if (playing && handModeActive) {
                    if (trackedPinchPointerId != null && pointerId == trackedPinchPointerId) {
                        trackedHandEntity = entity
                        trackedHandCtrl = controller
                        trackedHandHoveringAnyPanel = hoveringAnyPlayerPanel
                    } else if (controller.isDown(HAND_INDEX_PINCH_BITS) && pinchingHandEntity == null) {
                        pinchingHandEntity = entity
                        pinchingHandCtrl = controller
                        pinchingHandHoveringAnyPanel = hoveringAnyPlayerPanel
                    } else if (fallbackHandEntity == null) {
                        fallbackHandEntity = entity
                        fallbackHandCtrl = controller
                        fallbackHandHoveringAnyPanel = hoveringAnyPlayerPanel
                    }
                }
                continue
            }

            if (controller.type != ControllerType.CONTROLLER) continue

            val isLeftHand = resolveAndRegisterIsLeftHand(entity, controller)

            // 2. 侧扳机按下瞬间：播放态拖动银幕，主界面态拖动主浏览器+左侧导航栏
            if (controller.isPressed(GRIP_BITS)) {
                val pose = entity.tryGetComponent<Transform>()?.transform
                if (pose != null) {
                    val aim = pose.forward()
                    directionToYawPitchDeg(aim.x, aim.y, aim.z, yawPitchScratch)
                    val aimYaw = yawPitchScratch[0]
                    val aimPitch = yawPitchScratch[1]
                    val (targetYaw, targetPitch) = if (playing) {
                        getCurrentScreenOrbit()
                    } else {
                        getCurrentBrowserOrbit()
                    }
                    draggingControllerId = entity.id
                    draggingTargetIsPlayer = playing
                    dragStartAimYawDeg = aimYaw
                    dragStartAimPitchDeg = aimPitch
                    dragStartScreenYawDeg = targetYaw
                    dragStartScreenPitchDeg = targetPitch
                    lastDragScreenYawDeg = targetYaw
                    lastDragScreenPitchDeg = targetPitch
                    if (playing) {
                        resetThumbstickAndCancelScrub()
                        resetHandPinchAndCancelScrub()
                        onScreenOrbitStart()
                    } else {
                        onBrowserOrbitStart()
                    }
                    return
                }
            }

            // 3. B 键：全局分层返回（PanelInputListener 不消费 ButtonB，安全无冲突）
            if (controller.isPressed(ButtonBits.ButtonB)) {
                resetThumbstickAndCancelScrub()
                onBackPressed()
                return
            }

            if (!playing) continue

            // 4. 播放态下未悬停可见播控/抽屉面板时按钮即时生效（悬停面板时交由 SDK 默认 clickButtons 原生点击，绝不双触发）
            if (!hoveringAnyPlayerPanel && controller.isPressed(ButtonBits.ButtonA)) {
                onPlayPause()
                return
            }

            if (!hoveringAnyPlayerPanel && controller.isPressed(ButtonBits.ButtonX)) {
                onToggleHud()
                return
            }

            // 食指扳机键：悬停播控或抽屉面板时交给 SDK 原生点击控件；未悬停面板时一键显隐播控栏
            if (!hoveringAnyPlayerPanel &&
                controller.isPressed(ButtonBits.ButtonTriggerR or ButtonBits.ButtonTriggerL)
            ) {
                onToggleHud()
                return
            }

            // 5. 采集连续模拟摇杆（轻推即生效，无需顶死极限）并按左右手独立应用防漂移过滤，无模拟样本时无缝回退数字方向位
            if (!controller.isDown(GRIP_BITS)) {
                val filteredMask = resolveEffectiveThumbMask(controller, isLeftHand, pointerId, now)

                val left = (filteredMask and ControllerDriftFilter.DIR_LEFT) != 0
                val right = (filteredMask and ControllerDriftFilter.DIR_RIGHT) != 0
                val up = (filteredMask and ControllerDriftFilter.DIR_UP) != 0
                val down = (filteredMask and ControllerDriftFilter.DIR_DOWN) != 0

                val handH = when {
                    right && !left -> 1
                    left && !right -> -1
                    else -> 0
                }
                val handV = when {
                    up && !down -> 1
                    down && !up -> -1
                    else -> 0
                }

                val hoveringHorizontalDrawer = hoveringDrawer && isPointerHoveringHorizontalDrawer(pointerId)
                // 悬停含横向滑块/分段标签的抽屉时让出左右摇杆；悬停任意可滚动抽屉时让出上下摇杆（且上下滚动抽屉时一并屏蔽同手斜偏左右）
                val effectiveH = when {
                    hoveringHorizontalDrawer -> 0
                    hoveringDrawer && handV != 0 -> 0
                    else -> handH
                }
                val effectiveV = if (hoveringDrawer) 0 else handV

                if (handH != 0 && hoveringHorizontalDrawer) {
                    allowHorizCombined = false
                }
                if (handV != 0 && hoveringDrawer) {
                    allowVertCombined = false
                }

                if (effectiveH != 0 || effectiveV != 0) {
                    anyControllerHasActiveStick = true
                    if (effectiveH != 0) combinedHorizDir = effectiveH
                    if (effectiveV != 0) combinedVertDir = effectiveV
                }
            }
        }

        // 6. 播放态连续输入状态机：手追模式驱动捏合虚拟摇杆，手柄模式驱动模拟摇杆微进度预览
        if (playing) {
            if (handModeActive) {
                if (trackedPinchPointerId != null && trackedHandEntity == null) {
                    // 捏合中手势丢失追踪或触发系统手势（isActive 变为 false）：立即安全重置防微进度浮层卡死
                    resetHandPinchAndCancelScrub()
                } else {
                    val selectedEntity = trackedHandEntity ?: pinchingHandEntity ?: fallbackHandEntity
                    val selectedCtrl = trackedHandCtrl ?: pinchingHandCtrl ?: fallbackHandCtrl
                    val selectedHoveringPanel = when {
                        trackedHandEntity != null -> trackedHandHoveringAnyPanel
                        pinchingHandEntity != null -> pinchingHandHoveringAnyPanel
                        else -> fallbackHandHoveringAnyPanel
                    }
                    if (selectedEntity != null && selectedCtrl != null) {
                        val isPinching = selectedCtrl.isDown(HAND_INDEX_PINCH_BITS)
                        val aimYawDeg: Float
                        val aimPitchDeg: Float
                        // 仅在捏合态查询手部 Transform 与偏航/俯仰角，空闲手追 90Hz 零查询零分配
                        if (isPinching) {
                            val aim = selectedEntity.tryGetComponent<Transform>()?.transform?.forward()
                            if (aim != null) {
                                directionToYawPitchDeg(aim.x, aim.y, aim.z, yawPitchScratch)
                                aimYawDeg = yawPitchScratch[0]
                                aimPitchDeg = yawPitchScratch[1]
                            } else {
                                aimYawDeg = Float.NaN
                                aimPitchDeg = Float.NaN
                            }
                        } else {
                            aimYawDeg = Float.NaN
                            aimPitchDeg = Float.NaN
                        }
                        // 仅在已激活捏合且可能需要进度时钟时查询 getPlaybackClock()，避免 90Hz Pair<Long, Long> 装箱
                        val needsClock = isPinching &&
                            handPinchDragController.isPinchActive &&
                            handPinchDragController.currentAxisLock != HandPinchDragController.AxisLock.VERTICAL_VOLUME
                        val posMs: Long
                        val durMs: Long
                        if (needsClock) {
                            val clock = getPlaybackClock()
                            posMs = clock.first
                            durMs = clock.second
                        } else {
                            posMs = 0L
                            durMs = 0L
                        }
                        val action = handPinchDragController.tick(
                            isPinching = isPinching,
                            pointerId = selectedEntity.id,
                            aimYawDeg = aimYawDeg,
                            aimPitchDeg = aimPitchDeg,
                            nowMs = now,
                            currentPositionMs = posMs,
                            durationMs = durMs,
                            canStartNewPinch = !selectedHoveringPanel
                        )
                        when (action) {
                            HandPinchDragAction.None -> Unit
                            HandPinchDragAction.ToggleHud -> onToggleHud()
                            is HandPinchDragAction.MicroScrubPreview -> onMicroScrubUpdate(action.state)
                            is HandPinchDragAction.MicroScrubCommit -> onMicroScrubCommit(action.targetPositionMs)
                            HandPinchDragAction.MicroScrubCancel -> onMicroScrubCancel()
                            is HandPinchDragAction.VolumeStep -> onVolumeStep(action.deltaPercent)
                        }
                    }
                }
            } else {
                val activeHorizDir = if (anyControllerHasActiveStick) combinedHorizDir else 0
                val activeVertDir = if (anyControllerHasActiveStick) combinedVertDir else 0
                val needsClock = activeHorizDir != 0 ||
                    thumbstickController.currentAxisLock == ThumbstickPlaybackController.AxisLock.HORIZONTAL_SEEK
                val posMs: Long
                val durMs: Long
                if (needsClock) {
                    val clock = getPlaybackClock()
                    posMs = clock.first
                    durMs = clock.second
                } else {
                    posMs = 0L
                    durMs = 0L
                }
                val action = thumbstickController.tick(
                    horizDir = activeHorizDir,
                    vertDir = activeVertDir,
                    nowMs = now,
                    currentPositionMs = posMs,
                    durationMs = durMs,
                    allowHorizontal = allowHorizCombined,
                    allowVertical = allowVertCombined
                )
                when (action) {
                    ThumbstickPlaybackAction.None -> Unit
                    is ThumbstickPlaybackAction.QuickSeek -> onSeekStep(action.deltaMs)
                    is ThumbstickPlaybackAction.MicroScrubPreview -> onMicroScrubUpdate(action.state)
                    is ThumbstickPlaybackAction.MicroScrubCommit -> onMicroScrubCommit(action.targetPositionMs)
                    ThumbstickPlaybackAction.MicroScrubCancel -> onMicroScrubCancel()
                    is ThumbstickPlaybackAction.VolumeStep -> onVolumeStep(action.deltaPercent)
                }
            }
        }

        // 任一手柄或手势射线悬停在可见播控/抽屉面板上时节流刷新保活计时
        if (playing && isAnyPointerHoveringHudOrDrawer() && now - lastHoverPingMs >= HOVER_KEEP_ALIVE_PING_MS) {
            lastHoverPingMs = now
            onHudHoverKeepAlive()
        }
    }

    private fun resetThumbstickAndCancelScrub() {
        if (thumbstickController.reset()) {
            onMicroScrubCancel()
        }
    }

    private fun resetHandPinchAndCancelScrub() {
        if (handPinchDragController.reset()) {
            onMicroScrubCancel()
        }
    }

    private fun resolveAndRegisterIsLeftHand(entity: Entity, controller: Controller): Boolean? {
        val entityId = entity.id
        handCache[entityId]?.let { return it }

        val attachmentType = entity.tryGetComponent<AvatarAttachment>()
            ?.type
            ?.trim()
            ?.lowercase(Locale.US)
        val fromAttachment = when {
            attachmentType == null -> null
            attachmentType == "left_controller" ||
                attachmentType == "left_hand" ||
                attachmentType.contains("left") -> true
            attachmentType == "right_controller" ||
                attachmentType == "right_hand" ||
                attachmentType.contains("right") -> false
            else -> null
        }
        if (fromAttachment != null) {
            handCache[entityId] = fromAttachment
            ControllerDriftFilter.registerHandEntity(entityId, fromAttachment)
            return fromAttachment
        }

        ControllerDriftFilter.isLeftHandDevice(entityId.toInt())?.let { known ->
            handCache[entityId] = known
            return known
        }

        return when {
            controller.isDown(LEFT_ONLY_BITS) -> {
                handCache[entityId] = true
                ControllerDriftFilter.registerHandEntity(entityId, true)
                true
            }
            controller.isDown(RIGHT_ONLY_BITS) -> {
                handCache[entityId] = false
                ControllerDriftFilter.registerHandEntity(entityId, false)
                false
            }
            else -> null
        }
    }

    /**
     * 优先解析 `onPointerEvent` 捕获的连续模拟摇杆向量（垂直调音仅需 ~22% 轻推即响应，彻底摆脱
     * Quest 数字方向位需推至 ~80% 极限的沉重手感），并施加严格主轴扇区隔离（防串轴）与左右手独立防漂移死区；
     * 若当前射线未指向任意面板（无近期模拟样本），则自动回退至数字 `ButtonBits` 方向位。
     */
    private fun resolveEffectiveThumbMask(
        controller: Controller,
        isLeftHand: Boolean?,
        pointerId: Long,
        nowMs: Long
    ): Int {
        val digitalRaw = readRawThumbMask(controller)
        val deadzonePercent = if (isLeftHand != null) {
            ControllerDriftFilter.deadzonePercentForHand(isLeftHand)
        } else {
            0
        }
        if (deadzonePercent >= 100) return 0

        val analog = ControllerDriftFilter.readFreshAnalogStick(pointerId, nowMs)
        if (analog != null) {
            val dz = deadzonePercent / 100f
            val ax = analog.x
            val ay = analog.y
            val absX = abs(ax)
            val absY = abs(ay)
            val vertThreshold = maxOf(ANALOG_VOLUME_THRESHOLD, dz + 0.04f).coerceAtMost(0.92f)
            val horizThreshold = maxOf(ANALOG_SEEK_THRESHOLD, dz + 0.05f).coerceAtMost(0.92f)

            var analogMask = 0
            // 严格主轴锥角隔离（|主轴| >= |副轴| * 1.35f），轻推调音灵敏的同时绝不误触左右快进
            if (absY >= vertThreshold && absY >= absX * ANALOG_CARDINAL_DOMINANCE) {
                analogMask = if (ay > 0f) ControllerDriftFilter.DIR_UP else ControllerDriftFilter.DIR_DOWN
            } else if (absX >= horizThreshold && absX >= absY * ANALOG_CARDINAL_DOMINANCE) {
                analogMask = if (ax > 0f) ControllerDriftFilter.DIR_RIGHT else ControllerDriftFilter.DIR_LEFT
            }

            if (analogMask != 0) {
                // 模拟量已通过精确死区裁决，直接透传（零额外确认延迟）
                return analogMask
            }
            if (isLeftHand != null && analog.magnitude <= maxOf(dz, 0.01f)) {
                // 模拟路径已观测到摇杆归中/死区内：同步清除入场卡死标记，避免射线离开面板回退数字路径时误吞首次推杆
                ControllerDriftFilter.notifyPlaybackStickObservedNeutral(isLeftHand)
            }
            // 若模拟量仍在中心死区内，而数字位意外触发，则优先尊重精确模拟量（拦截漂移毛刺）；
            // 仅当模拟量为零且数字位有效时（例如部分系统版本仅发数字位）才交给数字回退。
            if (analog.magnitude > 0.01f) {
                return 0
            }
        }

        return if (isLeftHand != null) {
            ControllerDriftFilter.filterPlaybackStickMask(isLeftHand, pointerId, digitalRaw, nowMs)
        } else {
            digitalRaw
        }
    }

    private fun readRawThumbMask(controller: Controller): Int {
        var mask = 0
        if (controller.isDown(THUMB_LEFT_BITS)) mask = mask or ControllerDriftFilter.DIR_LEFT
        if (controller.isDown(THUMB_RIGHT_BITS)) mask = mask or ControllerDriftFilter.DIR_RIGHT
        if (controller.isDown(THUMB_UP_BITS)) mask = mask or ControllerDriftFilter.DIR_UP
        if (controller.isDown(THUMB_DOWN_BITS)) mask = mask or ControllerDriftFilter.DIR_DOWN
        return mask
    }

    private fun directionToYawPitchDeg(
        x: Float,
        y: Float,
        z: Float,
        outYawPitch: FloatArray
    ) {
        val len = kotlin.math.sqrt((x * x + y * y + z * z).toDouble()).toFloat()
        if (len < 1e-4f) {
            outYawPitch[0] = 0f
            outYawPitch[1] = 0f
            return
        }
        val nx = x / len
        val ny = (y / len).coerceIn(-0.995f, 0.995f)
        val nz = z / len
        outYawPitch[0] = Math.toDegrees(atan2(nx.toDouble(), nz.toDouble())).toFloat()
        outYawPitch[1] = Math.toDegrees(asin(ny.toDouble())).toFloat()
    }

    private fun normalizeDeltaAngleDeg(delta: Float): Float {
        var d = delta % 360f
        if (d > 180f) d -= 360f
        if (d < -180f) d += 360f
        return d
    }

    private fun normalizeAngleDeg(angle: Float): Float = normalizeDeltaAngleDeg(angle)

    companion object {
        private val GRIP_BITS = ButtonBits.ButtonSqueezeL or ButtonBits.ButtonSqueezeR
        // SDK 0.15.0 HandsHSR::update 将左手食指捏合映射为 ButtonX、右手食指捏合映射为 ButtonA
        private val HAND_INDEX_PINCH_BITS = ButtonBits.ButtonA or ButtonBits.ButtonX
        private val THUMB_UP_BITS = ButtonBits.ButtonThumbLU or ButtonBits.ButtonThumbRU
        private val THUMB_DOWN_BITS = ButtonBits.ButtonThumbLD or ButtonBits.ButtonThumbRD
        private val THUMB_LEFT_BITS = ButtonBits.ButtonThumbLL or ButtonBits.ButtonThumbRL
        private val THUMB_RIGHT_BITS = ButtonBits.ButtonThumbLR or ButtonBits.ButtonThumbRR

        private val LEFT_ONLY_BITS = ButtonBits.ButtonSqueezeL or
            ButtonBits.ButtonTriggerL or
            ButtonBits.ButtonThumbLU or
            ButtonBits.ButtonThumbLD or
            ButtonBits.ButtonThumbLL or
            ButtonBits.ButtonThumbLR or
            ButtonBits.ButtonX

        private val RIGHT_ONLY_BITS = ButtonBits.ButtonSqueezeR or
            ButtonBits.ButtonTriggerR or
            ButtonBits.ButtonThumbRU or
            ButtonBits.ButtonThumbRD or
            ButtonBits.ButtonThumbRL or
            ButtonBits.ButtonThumbRR or
            ButtonBits.ButtonA or
            ButtonBits.ButtonB

        private const val MIN_ORBIT_YAW_DEG = -155f
        private const val MAX_ORBIT_YAW_DEG = 155f
        private const val MIN_ORBIT_PITCH_DEG = -55f
        private const val MAX_ORBIT_PITCH_DEG = 78f

        private const val MIN_BROWSER_ORBIT_YAW_DEG = -120f
        private const val MAX_BROWSER_ORBIT_YAW_DEG = 120f
        private const val MIN_BROWSER_ORBIT_PITCH_DEG = -45f
        private const val MAX_BROWSER_ORBIT_PITCH_DEG = 55f

        private const val HOVER_KEEP_ALIVE_PING_MS = 400L
        private const val GRIP_DISTANCE_THROTTLE_MS = 120L
        private const val GRIP_DISTANCE_STEP_M = 0.12f
        private const val BROWSER_GRIP_DISTANCE_STEP_M = 0.08f
        private const val ANALOG_VOLUME_THRESHOLD = 0.22f
        private const val ANALOG_SEEK_THRESHOLD = 0.30f
        private const val ANALOG_CARDINAL_DOMINANCE = 1.35f
        private const val NO_ENTITY_ID = Long.MIN_VALUE
    }
}
