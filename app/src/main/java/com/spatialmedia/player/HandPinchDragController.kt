package com.spatialmedia.player

import com.spatialmedia.domain.MicroScrubState
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sign

/**
 * 手势追踪“捏住拖拽”虚拟播放摇杆状态机单帧输出的动作事件（纯 Kotlin，无 Android / Meta SDK 依赖）。
 */
sealed interface HandPinchDragAction {
    data object None : HandPinchDragAction
    data object ToggleHud : HandPinchDragAction
    data class MicroScrubPreview(val state: MicroScrubState) : HandPinchDragAction
    data class MicroScrubCommit(val targetPositionMs: Long) : HandPinchDragAction
    data object MicroScrubCancel : HandPinchDragAction
    data class VolumeStep(val deltaPercent: Int) : HandPinchDragAction
}

/**
 * Quest 3 手势追踪播放态虚拟摇杆控制器（纯 Kotlin，90Hz 热路径零多余分配，便于 JVM 单测）：
 *
 * 在未悬停可见播控/抽屉面板时，用户在视频画面或空间空白处捏合食指与大拇指即可操控播放：
 * 1. **短捏松手（`< 320ms` 且最大偏转 `< 2.6°` 未进入轴锁）**：
 *    - 触发 [HandPinchDragAction.ToggleHud]，一键显隐播控栏；
 *    - 若捏合起始时射线悬停在可见 UI 上（`canStartNewPinch == false`），本次捏合全程静默忽略，绝不劫持按钮/进度条点击。
 * 2. **严格防串轴粘性主轴锁定（Sticky Cardinal Axis-Lock）**：
 *    - 偏航/俯仰角变化量跨越 `2.6°` 死区后，要求主轴严格占优（`|主轴| >= |副轴| * 1.35f`）才进入锁定；
 *    - 模糊斜向移动保持观望直至某一主轴明确胜出；一旦锁定水平或垂直轴，松手前完全屏蔽正交轴，彻底杜绝串轴。
 * 3. **水平进度直控（`HORIZONTAL_SEEK`）**：
 *    - 向右拖拽（`dYaw > 0`）快进、向左拖拽（`dYaw < 0`）快退，支持松手前反复来回微调至目标秒数；
 *    - 采用小角度精细（约 2.5–4 秒/度，短片更细、长片平滑加速）+ 合理上限的直接比例映射，静止悬停不漂移，
 *      预览以约 30fps（`33ms`）节流推送，松手瞬间仅发射一次 [HandPinchDragAction.MicroScrubCommit]。
 * 4. **垂直精细音量（`VERTICAL_VOLUME`）**：
 *    - 向上拖拽（`dPitch > 0`）增大音量、向下拖拽（`dPitch < 0`）降低音量；
 *    - 锁定瞬间立即响应 `±1%`，此后相对锚点每累计 `1.15°` 步进 `±1%`，抗手部微颤无抖动。
 */
class HandPinchDragController {

    enum class AxisLock {
        NONE,
        HORIZONTAL_SEEK,
        VERTICAL_VOLUME
    }

    private var pinchActive: Boolean = false
    private var trackedPointerId: Long = NO_POINTER_ID
    private var ignoredPointerId: Long = NO_POINTER_ID
    private var axisLock: AxisLock = AxisLock.NONE

    private var pinchStartMs: Long = 0L
    private var startAimPitchDeg: Float = 0f
    private var lastAimYawDeg: Float = 0f
    private var accumulatedYawDeg: Float = 0f
    private var maxAngularMovementDeg: Float = 0f

    // 水平拖拽进度状态
    private var seekAnchorYawDeg: Float = 0f
    private var originPositionMs: Long = 0L
    private var lastTargetPositionMs: Long = 0L
    private var hasEmittedFirstPreview: Boolean = false
    private var lastPreviewEmitMs: Long = 0L
    private var lastPreviewTargetMs: Long = Long.MIN_VALUE

    // 垂直拖拽音量锚点
    private var volumeAnchorPitchDeg: Float = 0f

    val currentAxisLock: AxisLock
        get() = axisLock

    val isPinchActive: Boolean
        get() = pinchActive

    val isDragging: Boolean
        get() = pinchActive && axisLock != AxisLock.NONE

    val isMicroScrubbing: Boolean
        get() = pinchActive && axisLock == AxisLock.HORIZONTAL_SEEK

    val activePointerId: Long?
        get() = if (pinchActive) trackedPointerId else null

    /**
     * 重置全部捏合拖拽状态；若重置前正处于水平微进度预览态则返回 `true`（提醒调用方取消预览 UI）。
     */
    fun reset(): Boolean {
        val wasScrubbing = pinchActive && axisLock == AxisLock.HORIZONTAL_SEEK
        clearPinchState()
        ignoredPointerId = NO_POINTER_ID
        return wasScrubbing
    }

    /**
     * 播放态每帧驱动入口（通常由 90Hz 空间输入系统调用）。
     *
     * @param isPinching 当前是否处于捏合态。
     * @param pointerId 当前捏合指针（手实体）ID；未捏合时可传上一次 ID 或占位值。
     * @param aimYawDeg 射线水平偏航角（度，自动安全处理 ±180° 跨越）。
     * @param aimPitchDeg 射线垂直俯仰角（度，上仰为正、下俯为负）。
     * @param nowMs 当前单调或系统毫秒时间戳。
     * @param currentPositionMs 当前播放进度（毫秒）。
     * @param durationMs 当前影片总时长（毫秒，未知或直播可传 `0L`）。
     * @param canStartNewPinch 是否允许开启新捏合（射线悬停可见 HUD/抽屉时必须为 `false`）。
     */
    fun tick(
        isPinching: Boolean,
        pointerId: Long,
        aimYawDeg: Float,
        aimPitchDeg: Float,
        nowMs: Long,
        currentPositionMs: Long,
        durationMs: Long,
        canStartNewPinch: Boolean
    ): HandPinchDragAction {
        if (!pinchActive) {
            if (!isPinching) {
                ignoredPointerId = NO_POINTER_ID
                return HandPinchDragAction.None
            }
            // 在 UI 上开始的捏合即使拖出 UI 边界，松手前也全程忽略，避免误劫持进度条/按钮拖拽
            if (ignoredPointerId == pointerId) {
                return HandPinchDragAction.None
            }
            if (!canStartNewPinch) {
                ignoredPointerId = pointerId
                return HandPinchDragAction.None
            }
            if (!aimYawDeg.isFinite() || !aimPitchDeg.isFinite()) {
                return HandPinchDragAction.None
            }
            beginPinch(
                pointerId = pointerId,
                aimYawDeg = aimYawDeg,
                aimPitchDeg = aimPitchDeg,
                nowMs = nowMs
            )
            return HandPinchDragAction.None
        }

        // 已处于活跃捏合态：松手结算
        if (!isPinching) {
            return finishPinchOnRelease(nowMs = nowMs)
        }

        // 活跃期间指针意外切换（例如原手丢失、另一只手同时捏合）：安全取消旧状态防误跳
        if (pointerId != trackedPointerId) {
            val wasScrubbing = axisLock == AxisLock.HORIZONTAL_SEEK
            clearPinchState()
            return if (wasScrubbing) HandPinchDragAction.MicroScrubCancel else HandPinchDragAction.None
        }

        if (!aimYawDeg.isFinite() || !aimPitchDeg.isFinite()) {
            return HandPinchDragAction.None
        }

        // 逐帧安全累加偏航变化量，彻底避免 ±180° 跳变与大角度回绕
        val stepYawDeg = normalizeDeltaAngleDeg(aimYawDeg - lastAimYawDeg)
        lastAimYawDeg = aimYawDeg
        accumulatedYawDeg += stepYawDeg

        val dYawDeg = accumulatedYawDeg
        val dPitchDeg = aimPitchDeg - startAimPitchDeg

        return when (axisLock) {
            AxisLock.NONE -> tickUnlocked(
                dYawDeg = dYawDeg,
                dPitchDeg = dPitchDeg,
                aimPitchDeg = aimPitchDeg,
                nowMs = nowMs,
                currentPositionMs = currentPositionMs,
                durationMs = durationMs
            )

            AxisLock.HORIZONTAL_SEEK -> tickHorizontalLocked(
                dYawDeg = dYawDeg,
                nowMs = nowMs,
                durationMs = durationMs
            )

            AxisLock.VERTICAL_VOLUME -> tickVerticalLocked(
                aimPitchDeg = aimPitchDeg
            )
        }
    }

    private fun beginPinch(
        pointerId: Long,
        aimYawDeg: Float,
        aimPitchDeg: Float,
        nowMs: Long
    ) {
        pinchActive = true
        trackedPointerId = pointerId
        ignoredPointerId = NO_POINTER_ID
        axisLock = AxisLock.NONE
        pinchStartMs = nowMs
        startAimPitchDeg = aimPitchDeg
        lastAimYawDeg = aimYawDeg
        accumulatedYawDeg = 0f
        maxAngularMovementDeg = 0f
        seekAnchorYawDeg = 0f
        originPositionMs = 0L
        lastTargetPositionMs = 0L
        hasEmittedFirstPreview = false
        lastPreviewEmitMs = 0L
        lastPreviewTargetMs = Long.MIN_VALUE
        volumeAnchorPitchDeg = aimPitchDeg
    }

    private fun finishPinchOnRelease(nowMs: Long): HandPinchDragAction {
        val action = when (axisLock) {
            AxisLock.HORIZONTAL_SEEK -> HandPinchDragAction.MicroScrubCommit(lastTargetPositionMs)
            AxisLock.VERTICAL_VOLUME -> HandPinchDragAction.None
            AxisLock.NONE -> {
                val heldMs = (nowMs - pinchStartMs).coerceAtLeast(0L)
                if (heldMs < SHORT_TAP_MAX_DURATION_MS &&
                    maxAngularMovementDeg < DRAG_ACTIVATION_THRESHOLD_DEG
                ) {
                    HandPinchDragAction.ToggleHud
                } else {
                    HandPinchDragAction.None
                }
            }
        }
        clearPinchState()
        ignoredPointerId = NO_POINTER_ID
        return action
    }

    private fun tickUnlocked(
        dYawDeg: Float,
        dPitchDeg: Float,
        aimPitchDeg: Float,
        nowMs: Long,
        currentPositionMs: Long,
        durationMs: Long
    ): HandPinchDragAction {
        val absYaw = abs(dYawDeg)
        val absPitch = abs(dPitchDeg)
        val radialMovementDeg = hypot(absYaw.toDouble(), absPitch.toDouble()).toFloat()
        if (radialMovementDeg > maxAngularMovementDeg) {
            maxAngularMovementDeg = radialMovementDeg
        }

        // 1. 水平主轴明确占优且越过死区 -> 锁定水平进度微调
        if (absYaw >= DRAG_ACTIVATION_THRESHOLD_DEG && absYaw >= absPitch * AXIS_DOMINANCE_RATIO) {
            val safeDuration = durationMs.coerceAtLeast(0L)
            val safeOrigin = clampPositionMs(currentPositionMs, safeDuration)
            axisLock = AxisLock.HORIZONTAL_SEEK
            originPositionMs = safeOrigin
            lastTargetPositionMs = safeOrigin
            seekAnchorYawDeg = sign(dYawDeg) * DRAG_ACTIVATION_THRESHOLD_DEG
            hasEmittedFirstPreview = false
            lastPreviewEmitMs = 0L
            lastPreviewTargetMs = Long.MIN_VALUE
            return tickHorizontalLocked(
                dYawDeg = dYawDeg,
                nowMs = nowMs,
                durationMs = safeDuration
            )
        }

        // 2. 垂直主轴明确占优且越过死区 -> 锁定垂直精细音量调节
        if (absPitch >= DRAG_ACTIVATION_THRESHOLD_DEG && absPitch >= absYaw * AXIS_DOMINANCE_RATIO) {
            val dir = if (dPitchDeg > 0f) 1 else -1
            axisLock = AxisLock.VERTICAL_VOLUME
            volumeAnchorPitchDeg = startAimPitchDeg + dir * DRAG_ACTIVATION_THRESHOLD_DEG
            val extraDeltaDeg = aimPitchDeg - volumeAnchorPitchDeg
            val extraSteps = computePitchSteps(extraDeltaDeg)
            volumeAnchorPitchDeg += extraSteps * VOLUME_STEP_DEG
            val totalSteps = (dir + extraSteps).coerceIn(-MAX_VOLUME_STEPS_PER_FRAME, MAX_VOLUME_STEPS_PER_FRAME)
            return if (totalSteps != 0) {
                HandPinchDragAction.VolumeStep(totalSteps * VOLUME_STEP_PERCENT)
            } else {
                HandPinchDragAction.None
            }
        }

        // 仍在死区内或斜向模糊区：继续观望
        return HandPinchDragAction.None
    }

    private fun tickHorizontalLocked(
        dYawDeg: Float,
        nowMs: Long,
        durationMs: Long
    ): HandPinchDragAction {
        val safeDuration = durationMs.coerceAtLeast(0L)
        val effectiveYawDeg = dYawDeg - seekAnchorYawDeg
        val deltaMs = computeHorizontalSeekDeltaMs(effectiveYawDeg, safeDuration)
        val targetMs = clampPositionMs(originPositionMs + deltaMs, safeDuration)
        lastTargetPositionMs = targetMs

        val shouldEmitPreview = !hasEmittedFirstPreview ||
            (targetMs != lastPreviewTargetMs && (nowMs - lastPreviewEmitMs) >= MICRO_SCRUB_PREVIEW_INTERVAL_MS)

        if (shouldEmitPreview) {
            hasEmittedFirstPreview = true
            lastPreviewEmitMs = nowMs
            lastPreviewTargetMs = targetMs
            return HandPinchDragAction.MicroScrubPreview(
                MicroScrubState(
                    isActive = true,
                    originPositionMs = originPositionMs,
                    targetPositionMs = targetMs,
                    deltaMs = targetMs - originPositionMs,
                    durationMs = safeDuration
                )
            )
        }
        return HandPinchDragAction.None
    }

    private fun tickVerticalLocked(aimPitchDeg: Float): HandPinchDragAction {
        val deltaPitchDeg = aimPitchDeg - volumeAnchorPitchDeg
        val steps = computePitchSteps(deltaPitchDeg)
        if (steps == 0) return HandPinchDragAction.None

        val clampedSteps = steps.coerceIn(-MAX_VOLUME_STEPS_PER_FRAME, MAX_VOLUME_STEPS_PER_FRAME)
        volumeAnchorPitchDeg = if (clampedSteps == steps) {
            volumeAnchorPitchDeg + steps * VOLUME_STEP_DEG
        } else {
            aimPitchDeg
        }
        return HandPinchDragAction.VolumeStep(clampedSteps * VOLUME_STEP_PERCENT)
    }

    private fun clearPinchState() {
        pinchActive = false
        trackedPointerId = NO_POINTER_ID
        axisLock = AxisLock.NONE
        pinchStartMs = 0L
        startAimPitchDeg = 0f
        lastAimYawDeg = 0f
        accumulatedYawDeg = 0f
        maxAngularMovementDeg = 0f
        seekAnchorYawDeg = 0f
        originPositionMs = 0L
        lastTargetPositionMs = 0L
        hasEmittedFirstPreview = false
        lastPreviewEmitMs = 0L
        lastPreviewTargetMs = Long.MIN_VALUE
        volumeAnchorPitchDeg = 0f
    }

    private fun computePitchSteps(deltaPitchDeg: Float): Int {
        val absDelta = abs(deltaPitchDeg)
        if (absDelta + FLOAT_STEP_EPSILON < VOLUME_STEP_DEG) return 0
        val count = ((absDelta + FLOAT_STEP_EPSILON) / VOLUME_STEP_DEG).toInt()
        return if (deltaPitchDeg > 0f) count else -count
    }

    /**
     * 直接比例 + 温和超线性加速的水平拖拽时间映射：
     * - 小角度（`1°–5°`）保持约 `1.2s–4.0s/度` 精细微调（短片更细、2h+ 长片顺滑放大）；
     * - 大角度（`15°–45°`）温和加速以单手扫动跨越数分钟，同时限制最大等效速率防失控；
     * - 严格奇对称且单调递增，手部静止时输出恒定不漂移。
     */
    private fun computeHorizontalSeekDeltaMs(effectiveYawDeg: Float, durationMs: Long): Long {
        val absDeg = abs(effectiveYawDeg).toDouble()
        if (absDeg < 1e-4) return 0L

        val baseSecPerDeg: Double
        val accelBoost: Double
        if (durationMs > 0L) {
            val durationSec = durationMs / 1000.0
            baseSecPerDeg = if (durationSec < SHORT_CLIP_DURATION_SEC) {
                (durationSec / 48.0).coerceIn(MIN_SHORT_CLIP_SEC_PER_DEG, BASE_SEEK_SEC_PER_DEG)
            } else {
                (BASE_SEEK_SEC_PER_DEG + (durationSec - SHORT_CLIP_DURATION_SEC) / 4800.0)
                    .coerceIn(BASE_SEEK_SEC_PER_DEG, MAX_BASE_SEEK_SEC_PER_DEG)
            }
            accelBoost = (0.7 + durationSec / 9000.0).coerceIn(0.7, 1.8)
        } else {
            baseSecPerDeg = UNKNOWN_DURATION_SEEK_SEC_PER_DEG
            accelBoost = 1.0
        }

        val accelMultiplier = 1.0 + (absDeg / ACCEL_KNEE_DEG).pow(ACCEL_EXPONENT) * accelBoost
        val effectiveSecPerDeg = (baseSecPerDeg * accelMultiplier).coerceAtMost(MAX_EFFECTIVE_SEC_PER_DEG)
        val deltaMsAbs = (absDeg * effectiveSecPerDeg * 1000.0).roundToLong()
        return if (effectiveYawDeg > 0f) deltaMsAbs else -deltaMsAbs
    }

    private fun clampPositionMs(positionMs: Long, durationMs: Long): Long =
        if (durationMs > 0L) {
            positionMs.coerceIn(0L, durationMs)
        } else {
            positionMs.coerceAtLeast(0L)
        }

    private fun normalizeDeltaAngleDeg(delta: Float): Float {
        var d = delta % 360f
        if (d > 180f) d -= 360f
        if (d < -180f) d += 360f
        return d
    }

    companion object {
        private const val NO_POINTER_ID = Long.MIN_VALUE
        private const val FLOAT_STEP_EPSILON = 1e-4f

        const val DRAG_ACTIVATION_THRESHOLD_DEG = 2.6f
        const val AXIS_DOMINANCE_RATIO = 1.35f
        const val SHORT_TAP_MAX_DURATION_MS = 320L
        const val MICRO_SCRUB_PREVIEW_INTERVAL_MS = 33L

        const val VOLUME_STEP_DEG = 1.15f
        const val VOLUME_STEP_PERCENT = 1
        const val MAX_VOLUME_STEPS_PER_FRAME = 20

        private const val SHORT_CLIP_DURATION_SEC = 120.0
        private const val MIN_SHORT_CLIP_SEC_PER_DEG = 1.0
        private const val BASE_SEEK_SEC_PER_DEG = 2.5
        private const val MAX_BASE_SEEK_SEC_PER_DEG = 4.5
        private const val UNKNOWN_DURATION_SEEK_SEC_PER_DEG = 3.0
        private const val ACCEL_KNEE_DEG = 22.0
        private const val ACCEL_EXPONENT = 1.35
        private const val MAX_EFFECTIVE_SEC_PER_DEG = 30.0
    }
}
