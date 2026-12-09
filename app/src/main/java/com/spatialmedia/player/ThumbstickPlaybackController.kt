package com.spatialmedia.player

import com.spatialmedia.domain.MicroScrubState

/**
 * 播放态摇杆状态机单帧输出的动作事件（纯 Kotlin，无 Android 依赖）。
 */
sealed interface ThumbstickPlaybackAction {
    data object None : ThumbstickPlaybackAction
    data class QuickSeek(val deltaMs: Long) : ThumbstickPlaybackAction
    data class MicroScrubPreview(val state: MicroScrubState) : ThumbstickPlaybackAction
    data class MicroScrubCommit(val targetPositionMs: Long) : ThumbstickPlaybackAction
    data object MicroScrubCancel : ThumbstickPlaybackAction
    data class VolumeStep(val deltaPercent: Int) : ThumbstickPlaybackAction
}

/**
 * 4XVR 风格摇杆快进/微进度预览 + 严格防串轴粘性轴锁状态机（纯 Kotlin，便于 90Hz 渲染循环与 JVM 单测）：
 *
 * 1. **严格防串轴（Sticky Cardinal Axis-Lock）**：
 *    - `NONE` 态下若同时收到水平与垂直方向位（斜向入场），直接拒绝；
 *    - 退出某一轴向后施加 `160ms` 正交冷却，阻止松手回弹误触另一轴（如快进松手误碰音量）；
 *    - 垂直调音需纯垂直持续按住 `45ms` 后才锁定 `VERTICAL_VOLUME` 并触发首个 ±1% 步进；
 *    - 一旦锁定 `HORIZONTAL_SEEK` 或 `VERTICAL_VOLUME`，完全忽略正交方向位，直至四向全部归零才解锁；
 * 2. **4XVR 风格水平快进/微进度物理曲线**：
 *    - 短拨松手（`< 240ms`）：单次瞬移 `±15s`（`QuickSeek`）；
 *    - 长按（`>= 240ms`）：进入 `MicroScrub` 预览态，幅度直接从 `±15s` 起计（与短拨无缝衔接），
 *      保持按住期间以 `v = min(7.5 + 34*t, max(20, duration * 0.072))` 平滑加速计算目标时间戳并约 30fps（33ms）
 *      推送悬浮预览，**绝不频繁调用解码器 seekTo**；
 *    - 松手或反向瞬间仅发射一次 `MicroScrubCommit(targetPositionMs)` 精准跳转。
 */
class ThumbstickPlaybackController(
    private val volumeRepeater: ThumbstickVolumeRepeater = ThumbstickVolumeRepeater()
) {

    enum class AxisLock {
        NONE,
        HORIZONTAL_SEEK,
        VERTICAL_VOLUME
    }

    private var axisLock: AxisLock = AxisLock.NONE
    private var awaitingFullNeutral: Boolean = false

    // 正交冷却（仅拦截切换到另一轴，允许同轴连续快点 ±15s）
    private var lastExitedAxis: AxisLock = AxisLock.NONE
    private var lastAxisExitMs: Long = Long.MIN_VALUE

    // 水平轴状态
    private var horizDirection: Int = 0
    private var horizHoldStartMs: Long = 0L
    private var lastTickMs: Long = 0L
    private var originPosMs: Long = 0L
    private var lastTargetPosMs: Long = 0L
    private var accumulatedDeltaSec: Double = 0.0
    private var inMicroScrubMode: Boolean = false
    private var hasEmittedFirstPreview: Boolean = false
    private var lastPreviewEmitMs: Long = 0L

    // 垂直调音 110ms 纯垂直确认窗口
    private var pendingVertDir: Int = 0
    private var pendingVertStartMs: Long = 0L

    val currentAxisLock: AxisLock
        get() = axisLock

    val isMicroScrubbing: Boolean
        get() = inMicroScrubMode

    /**
     * 重置全部摇杆锁定与微进度状态；若此前正处于微进度预览态则返回 `true`（提醒调用方隐藏预览 UI）。
     */
    fun reset(clearCooldown: Boolean = true): Boolean {
        val wasScrubbing = inMicroScrubMode
        axisLock = AxisLock.NONE
        awaitingFullNeutral = false
        horizDirection = 0
        horizHoldStartMs = 0L
        lastTickMs = 0L
        originPosMs = 0L
        lastTargetPosMs = 0L
        accumulatedDeltaSec = 0.0
        inMicroScrubMode = false
        hasEmittedFirstPreview = false
        lastPreviewEmitMs = 0L
        pendingVertDir = 0
        pendingVertStartMs = 0L
        volumeRepeater.reset()
        if (clearCooldown) {
            lastExitedAxis = AxisLock.NONE
            lastAxisExitMs = Long.MIN_VALUE
        }
        return wasScrubbing
    }

    fun tick(
        horizDir: Int,
        vertDir: Int,
        nowMs: Long,
        currentPositionMs: Long,
        durationMs: Long,
        allowHorizontal: Boolean = true,
        allowVertical: Boolean = true
    ): ThumbstickPlaybackAction {
        val h = horizDir.coerceIn(-1, 1)
        val v = vertDir.coerceIn(-1, 1)

        return when (axisLock) {
            AxisLock.HORIZONTAL_SEEK -> tickHorizontalLocked(
                h = h,
                v = v,
                nowMs = nowMs,
                currentPositionMs = currentPositionMs,
                durationMs = durationMs,
                allowHorizontal = allowHorizontal
            )

            AxisLock.VERTICAL_VOLUME -> tickVerticalLocked(
                h = h,
                v = v,
                nowMs = nowMs,
                allowVertical = allowVertical
            )

            AxisLock.NONE -> tickUnlocked(
                h = h,
                v = v,
                nowMs = nowMs,
                currentPositionMs = currentPositionMs,
                durationMs = durationMs,
                allowHorizontal = allowHorizontal,
                allowVertical = allowVertical
            )
        }
    }

    private fun tickUnlocked(
        h: Int,
        v: Int,
        nowMs: Long,
        currentPositionMs: Long,
        durationMs: Long,
        allowHorizontal: Boolean,
        allowVertical: Boolean
    ): ThumbstickPlaybackAction {
        // 居中归零：清空垂直确认计时
        if (h == 0 && v == 0) {
            pendingVertDir = 0
            pendingVertStartMs = 0L
            return ThumbstickPlaybackAction.None
        }

        // 斜向入场：同时含水平与垂直分量时直接拒绝，严防串轴
        if (h != 0 && v != 0) {
            pendingVertDir = 0
            pendingVertStartMs = 0L
            return ThumbstickPlaybackAction.None
        }

        // 纯水平推入：检查正交冷却后立即锁定 HORIZONTAL_SEEK
        if (h != 0) {
            pendingVertDir = 0
            pendingVertStartMs = 0L
            if (!allowHorizontal) return ThumbstickPlaybackAction.None
            if (isInOrthogonalCooldown(AxisLock.VERTICAL_VOLUME, nowMs)) {
                return ThumbstickPlaybackAction.None
            }

            val safeDuration = durationMs.coerceAtLeast(0L)
            val safeOrigin = if (safeDuration > 0L) {
                currentPositionMs.coerceIn(0L, safeDuration)
            } else {
                currentPositionMs.coerceAtLeast(0L)
            }

            axisLock = AxisLock.HORIZONTAL_SEEK
            awaitingFullNeutral = false
            horizDirection = h
            horizHoldStartMs = nowMs
            lastTickMs = nowMs
            originPosMs = safeOrigin
            lastTargetPosMs = safeOrigin
            accumulatedDeltaSec = 0.0
            inMicroScrubMode = false
            hasEmittedFirstPreview = false
            lastPreviewEmitMs = 0L
            return ThumbstickPlaybackAction.None
        }

        // 纯垂直推入：检查正交冷却，并要求连续纯垂直按住 >= 110ms 后才锁定调音
        if (!allowVertical) {
            pendingVertDir = 0
            pendingVertStartMs = 0L
            return ThumbstickPlaybackAction.None
        }
        if (isInOrthogonalCooldown(AxisLock.HORIZONTAL_SEEK, nowMs)) {
            pendingVertDir = 0
            pendingVertStartMs = 0L
            return ThumbstickPlaybackAction.None
        }

        if (pendingVertDir != v) {
            pendingVertDir = v
            pendingVertStartMs = nowMs
            return ThumbstickPlaybackAction.None
        }

        val heldVertMs = (nowMs - pendingVertStartMs).coerceAtLeast(0L)
        if (heldVertMs < VERTICAL_CONFIRM_HOLD_MS) {
            return ThumbstickPlaybackAction.None
        }

        axisLock = AxisLock.VERTICAL_VOLUME
        awaitingFullNeutral = false
        pendingVertDir = 0
        pendingVertStartMs = 0L
        volumeRepeater.reset()
        val firstStep = volumeRepeater.tick(v, nowMs)
        return if (firstStep != 0) {
            ThumbstickPlaybackAction.VolumeStep(firstStep)
        } else {
            ThumbstickPlaybackAction.None
        }
    }

    private fun tickHorizontalLocked(
        h: Int,
        v: Int,
        nowMs: Long,
        currentPositionMs: Long,
        durationMs: Long,
        allowHorizontal: Boolean
    ): ThumbstickPlaybackAction {
        // 已经松手/反向完成一次操作但仍有残留方向位（如残留垂直位）：保持锁定直至四向全部归零
        if (awaitingFullNeutral) {
            if (h == 0 && v == 0) {
                axisLock = AxisLock.NONE
                awaitingFullNeutral = false
                lastExitedAxis = AxisLock.HORIZONTAL_SEEK
                lastAxisExitMs = nowMs
            }
            return ThumbstickPlaybackAction.None
        }

        // 水平锁定期间中途不再允许水平操控（如指针移入横向队列抽屉）：取消预览并等待归零
        if (!allowHorizontal) {
            val wasScrubbing = inMicroScrubMode
            clearHorizontalActiveState(nowMs, stillHasAnyInput = (h != 0 || v != 0))
            return if (wasScrubbing) ThumbstickPlaybackAction.MicroScrubCancel else ThumbstickPlaybackAction.None
        }

        val heldMs = (nowMs - horizHoldStartMs).coerceAtLeast(0L)

        // 松手或方向翻转：一次性结算 QuickSeek 或 MicroScrubCommit
        if (h == 0 || h != horizDirection) {
            val action = if (inMicroScrubMode) {
                ThumbstickPlaybackAction.MicroScrubCommit(lastTargetPosMs)
            } else if (heldMs < MICRO_SCRUB_HOLD_THRESHOLD_MS) {
                ThumbstickPlaybackAction.QuickSeek(horizDirection * QUICK_SEEK_STEP_MS)
            } else {
                // 极端低帧率场景：跨过 240ms 阈值才收到松手帧，按一次微进度步进结算
                val targetMs = integrateScrubStep(
                    nowMs = nowMs,
                    currentPositionMs = currentPositionMs,
                    durationMs = durationMs
                )
                ThumbstickPlaybackAction.MicroScrubCommit(targetMs)
            }
            clearHorizontalActiveState(nowMs, stillHasAnyInput = (h != 0 || v != 0))
            return action
        }

        // 持续保持同一水平方向（完全忽略垂直位 v）
        if (heldMs < MICRO_SCRUB_HOLD_THRESHOLD_MS) {
            lastTickMs = nowMs
            return ThumbstickPlaybackAction.None
        }

        val targetMs = integrateScrubStep(
            nowMs = nowMs,
            currentPositionMs = currentPositionMs,
            durationMs = durationMs
        )
        val deltaMs = targetMs - originPosMs
        val safeDuration = durationMs.coerceAtLeast(0L)

        val shouldEmitPreview = !hasEmittedFirstPreview ||
            (nowMs - lastPreviewEmitMs) >= MICRO_SCRUB_PREVIEW_INTERVAL_MS

        if (shouldEmitPreview) {
            hasEmittedFirstPreview = true
            lastPreviewEmitMs = nowMs
            return ThumbstickPlaybackAction.MicroScrubPreview(
                MicroScrubState(
                    isActive = true,
                    originPositionMs = originPosMs,
                    targetPositionMs = targetMs,
                    deltaMs = deltaMs,
                    durationMs = safeDuration
                )
            )
        }
        return ThumbstickPlaybackAction.None
    }

    private fun integrateScrubStep(
        nowMs: Long,
        currentPositionMs: Long,
        durationMs: Long
    ): Long {
        val safeDuration = durationMs.coerceAtLeast(0L)
        val enteringMicroScrub = !inMicroScrubMode
        if (enteringMicroScrub) {
            inMicroScrubMode = true
            originPosMs = if (safeDuration > 0L) {
                currentPositionMs.coerceIn(0L, safeDuration)
            } else {
                currentPositionMs.coerceAtLeast(0L)
            }
            lastTargetPosMs = originPosMs
            // 跨过 240ms 阈值进入长推态时直接从 ±15s 起计，与短拨 ±15s 无缝衔接
            accumulatedDeltaSec = horizDirection * MICRO_SCRUB_INITIAL_OFFSET_SEC
        }

        val thresholdCrossMs = horizHoldStartMs + MICRO_SCRUB_HOLD_THRESHOLD_MS
        val elapsedHoldMs = (nowMs - thresholdCrossMs).coerceAtLeast(0L)
        val elapsedHoldSec = elapsedHoldMs / 1000.0
        val dtSec = if (enteringMicroScrub) {
            elapsedHoldMs.coerceIn(0L, 80L) / 1000.0
        } else {
            ((nowMs - lastTickMs).coerceIn(1L, 80L)) / 1000.0
        }
        lastTickMs = nowMs

        if (dtSec > 0.0) {
            val vAbs = BASE_SCRUB_SPEED_SEC_PER_SEC + SCRUB_ACCEL_SEC_PER_SEC2 * elapsedHoldSec
            val durationSec = (safeDuration / 1000.0).coerceAtLeast(1.0)
            val vMax = maxOf(MIN_MAX_SCRUB_SPEED_SEC_PER_SEC, durationSec * DURATION_MAX_SPEED_RATIO)
            val speed = minOf(vAbs, vMax)
            accumulatedDeltaSec += horizDirection * speed * dtSec
        }

        val rawTargetMs = originPosMs + (accumulatedDeltaSec * 1000.0).toLong()
        val clampedTargetMs = if (safeDuration > 0L) {
            rawTargetMs.coerceIn(0L, safeDuration)
        } else {
            rawTargetMs.coerceAtLeast(0L)
        }
        if (rawTargetMs != clampedTargetMs) {
            accumulatedDeltaSec = (clampedTargetMs - originPosMs) / 1000.0
        }
        lastTargetPosMs = clampedTargetMs
        return clampedTargetMs
    }

    private fun clearHorizontalActiveState(nowMs: Long, stillHasAnyInput: Boolean) {
        horizDirection = 0
        horizHoldStartMs = 0L
        lastTickMs = 0L
        originPosMs = 0L
        lastTargetPosMs = 0L
        accumulatedDeltaSec = 0.0
        inMicroScrubMode = false
        hasEmittedFirstPreview = false
        lastPreviewEmitMs = 0L
        lastExitedAxis = AxisLock.HORIZONTAL_SEEK
        lastAxisExitMs = nowMs
        if (stillHasAnyInput) {
            awaitingFullNeutral = true
        } else {
            axisLock = AxisLock.NONE
            awaitingFullNeutral = false
        }
    }

    private fun tickVerticalLocked(
        h: Int,
        v: Int,
        nowMs: Long,
        allowVertical: Boolean
    ): ThumbstickPlaybackAction {
        // 仅当四向全部归零时才解除垂直锁并开启 160ms 正交冷却
        if (h == 0 && v == 0) {
            axisLock = AxisLock.NONE
            awaitingFullNeutral = false
            volumeRepeater.reset()
            lastExitedAxis = AxisLock.VERTICAL_VOLUME
            lastAxisExitMs = nowMs
            return ThumbstickPlaybackAction.None
        }

        // 垂直锁定期间完全忽略水平位 h；若垂直归零或不再允许垂直调音，静默等待全部归零
        if (!allowVertical || v == 0) {
            volumeRepeater.reset()
            return ThumbstickPlaybackAction.None
        }

        val step = volumeRepeater.tick(v, nowMs)
        return if (step != 0) {
            ThumbstickPlaybackAction.VolumeStep(step)
        } else {
            ThumbstickPlaybackAction.None
        }
    }

    private fun isInOrthogonalCooldown(exitedAxis: AxisLock, nowMs: Long): Boolean {
        if (lastExitedAxis != exitedAxis || lastAxisExitMs == Long.MIN_VALUE) return false
        val elapsed = nowMs - lastAxisExitMs
        return elapsed in 0L until ORTHOGONAL_COOLDOWN_MS
    }

    companion object {
        const val QUICK_SEEK_STEP_MS = 15_000L
        const val MICRO_SCRUB_INITIAL_OFFSET_SEC = QUICK_SEEK_STEP_MS / 1000.0
        const val MICRO_SCRUB_HOLD_THRESHOLD_MS = 240L
        const val MICRO_SCRUB_PREVIEW_INTERVAL_MS = 33L
        const val ORTHOGONAL_COOLDOWN_MS = 160L
        const val VERTICAL_CONFIRM_HOLD_MS = 45L
        const val BASE_SCRUB_SPEED_SEC_PER_SEC = 7.5
        const val SCRUB_ACCEL_SEC_PER_SEC2 = 34.0
        const val MIN_MAX_SCRUB_SPEED_SEC_PER_SEC = 20.0
        const val DURATION_MAX_SPEED_RATIO = 0.072
    }
}
