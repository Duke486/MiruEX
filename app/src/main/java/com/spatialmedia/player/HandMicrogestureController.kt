package com.spatialmedia.player

/**
 * Quest 3 拇指搓食指微手势类型（纯 Kotlin 枚举，与 Meta SDK `MicrogestureBits` 解耦便于 JVM 单测）。
 */
enum class HandMicrogestureType {
    SWIPE_LEFT,
    SWIPE_RIGHT,
    SWIPE_FORWARD,
    SWIPE_BACK,
    TAP_THUMB
}

/**
 * 微手势控制器单次触发输出的播控动作（纯 Kotlin，无 Android / Meta SDK 依赖）。
 */
sealed interface HandMicrogestureAction {
    data object None : HandMicrogestureAction
    data class QuickSeek(val deltaMs: Long, val feedbackText: String) : HandMicrogestureAction
    data class VolumeStep(val deltaPercent: Int, val feedbackText: String) : HandMicrogestureAction
    data class PlayPause(val feedbackText: String) : HandMicrogestureAction
}

/**
 * Quest 3 手势追踪微手势播控映射与防抖控制器（纯 Kotlin，热路径零分配）：
 * - [HandMicrogestureType.SWIPE_LEFT] → 快退 15 秒（`"微手势 快退 15 秒"`）
 * - [HandMicrogestureType.SWIPE_RIGHT] → 快进 15 秒（`"微手势 快进 15 秒"`）
 * - [HandMicrogestureType.SWIPE_FORWARD] → 音量 +5%（`"微手势 音量 +5%"`）
 * - [HandMicrogestureType.SWIPE_BACK] → 音量 -5%（`"微手势 音量 -5%"`）
 * - [HandMicrogestureType.TAP_THUMB] → 播放/暂停（`"微手势 播放/暂停"`）
 *
 * 仅响应上升沿（`isActive == true`），遵守总开关、播放态、抑制态（如正在捏合拖拽或播控锁屏）以及
 * 按手势独立的防连触冷却（滑动 `220ms`，拇指轻点 `350ms`）。
 */
class HandMicrogestureController(
    private val swipeCooldownMs: Long = SWIPE_COOLDOWN_MS,
    private val tapCooldownMs: Long = TAP_COOLDOWN_MS
) {
    private val lastTriggerMsByType = LongArray(HandMicrogestureType.entries.size) { Long.MIN_VALUE }

    /**
     * 清空全部手势防抖冷却记录（例如切换进入/退出播放态时调用）。
     */
    fun reset() {
        lastTriggerMsByType.fill(Long.MIN_VALUE)
    }

    /**
     * 处理一次微手势状态回调。
     *
     * @param gesture 微手势类型。
     * @param isActive 是否为激活上升沿（`false` 下降沿一律忽略并返回 [HandMicrogestureAction.None]）。
     * @param nowMs 当前毫秒时间戳。
     * @param enabled 用户是否在设置中开启微手势开关。
     * @param isPlaying 当前是否处于视频播放界面。
     * @param isSuppressed 当前是否被抑制（例如正在捏合拖拽、侧键拖屏或播控栏锁定）。
     */
    fun onMicrogesture(
        gesture: HandMicrogestureType,
        isActive: Boolean,
        nowMs: Long,
        enabled: Boolean,
        isPlaying: Boolean,
        isSuppressed: Boolean = false
    ): HandMicrogestureAction {
        if (!isActive || !enabled || !isPlaying || isSuppressed) {
            return HandMicrogestureAction.None
        }

        val index = gesture.ordinal
        val cooldownMs = if (gesture == HandMicrogestureType.TAP_THUMB) tapCooldownMs else swipeCooldownMs
        val lastMs = lastTriggerMsByType[index]
        if (lastMs != Long.MIN_VALUE) {
            val elapsed = nowMs - lastMs
            if (elapsed in 0L until cooldownMs) {
                return HandMicrogestureAction.None
            }
        }

        lastTriggerMsByType[index] = nowMs
        return when (gesture) {
            HandMicrogestureType.SWIPE_LEFT -> ACTION_SEEK_BACKWARD
            HandMicrogestureType.SWIPE_RIGHT -> ACTION_SEEK_FORWARD
            HandMicrogestureType.SWIPE_FORWARD -> ACTION_VOLUME_UP
            HandMicrogestureType.SWIPE_BACK -> ACTION_VOLUME_DOWN
            HandMicrogestureType.TAP_THUMB -> ACTION_PLAY_PAUSE
        }
    }

    companion object {
        const val QUICK_SEEK_STEP_MS = 15_000L
        const val VOLUME_STEP_PERCENT = 5
        const val SWIPE_COOLDOWN_MS = 220L
        const val TAP_COOLDOWN_MS = 350L

        const val FEEDBACK_SEEK_BACKWARD = "微手势 快退 15 秒"
        const val FEEDBACK_SEEK_FORWARD = "微手势 快进 15 秒"
        const val FEEDBACK_VOLUME_UP = "微手势 音量 +5%"
        const val FEEDBACK_VOLUME_DOWN = "微手势 音量 -5%"
        const val FEEDBACK_PLAY_PAUSE = "微手势 播放/暂停"

        private val ACTION_SEEK_BACKWARD = HandMicrogestureAction.QuickSeek(
            deltaMs = -QUICK_SEEK_STEP_MS,
            feedbackText = FEEDBACK_SEEK_BACKWARD
        )
        private val ACTION_SEEK_FORWARD = HandMicrogestureAction.QuickSeek(
            deltaMs = QUICK_SEEK_STEP_MS,
            feedbackText = FEEDBACK_SEEK_FORWARD
        )
        private val ACTION_VOLUME_UP = HandMicrogestureAction.VolumeStep(
            deltaPercent = VOLUME_STEP_PERCENT,
            feedbackText = FEEDBACK_VOLUME_UP
        )
        private val ACTION_VOLUME_DOWN = HandMicrogestureAction.VolumeStep(
            deltaPercent = -VOLUME_STEP_PERCENT,
            feedbackText = FEEDBACK_VOLUME_DOWN
        )
        private val ACTION_PLAY_PAUSE = HandMicrogestureAction.PlayPause(
            feedbackText = FEEDBACK_PLAY_PAUSE
        )
    }
}
