package com.spatialmedia.player

import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * 1% 级精细混合音量映射结果：
 * - [systemStep]：写入 Android `STREAM_MUSIC` 的向上取整硬件档位；
 * - [playerGain]：写入 ExoPlayer 的子档位浮点增益（`0f..1f`）；
 * 二者乘积 `(systemStep / maxSystemSteps) * playerGain == volumePercent / 100f`，
 * 突破 Quest 3 仅 15 级系统音量的粗糙步进，实现 0%–100% 逐 1% 平滑调节。
 */
data class PlaybackVolumeMapping(
    val clampedPercent: Int,
    val systemStep: Int,
    val playerGain: Float
)

object PlaybackVolumeMapper {

    fun mapPercentToSteps(
        volumePercent: Int,
        maxSystemSteps: Int
    ): PlaybackVolumeMapping {
        val clamped = volumePercent.coerceIn(0, 100)
        if (maxSystemSteps <= 0) {
            return PlaybackVolumeMapping(
                clampedPercent = clamped,
                systemStep = 0,
                playerGain = clamped / 100f
            )
        }
        if (clamped == 0) {
            return PlaybackVolumeMapping(
                clampedPercent = 0,
                systemStep = 0,
                playerGain = 0f
            )
        }
        val targetRatio = clamped / 100f
        val ceilStep = ceil((targetRatio * maxSystemSteps).toDouble())
            .toInt()
            .coerceIn(1, maxSystemSteps)
        val stepRatio = ceilStep.toFloat() / maxSystemSteps.toFloat()
        val gain = (targetRatio / stepRatio).coerceIn(0f, 1f)
        return PlaybackVolumeMapping(
            clampedPercent = clamped,
            systemStep = ceilStep,
            playerGain = gain
        )
    }

    fun percentFromSystemStep(
        currentStep: Int,
        maxSystemSteps: Int
    ): Int {
        if (maxSystemSteps <= 0) return 100
        val clampedStep = currentStep.coerceIn(0, maxSystemSteps)
        return ((clampedStep.toFloat() / maxSystemSteps.toFloat()) * 100f)
            .roundToInt()
            .coerceIn(0, 100)
    }

    fun systemStepForRestore(
        volumePercent: Int,
        maxSystemSteps: Int
    ): Int {
        if (maxSystemSteps <= 0) return 0
        val clamped = volumePercent.coerceIn(0, 100)
        return ((clamped / 100f) * maxSystemSteps)
            .roundToInt()
            .coerceIn(0, maxSystemSteps)
    }
}

/**
 * 90Hz 手柄摇杆上下缓慢精细调音节拍器（纯 Kotlin 无 Android 依赖，便于 JVM 单测验证）：
 * - 刚拨动摇杆瞬间：立即微调 ±1%（支持轻点单步微调）；
 * - 保持按住前 130ms：防连跳停顿；
 * - 130ms–750ms：缓慢精细步进（每 60ms 变化 1%，约 17%/s）；
 * - 持续按住超过 750ms：平滑匀速步进（每 36ms 变化 1%，约 28%/s，从 0% 到 100% 约 3.6 秒）。
 */
class ThumbstickVolumeRepeater(
    private val initialRepeatDelayMs: Long = DEFAULT_INITIAL_REPEAT_DELAY_MS,
    private val slowIntervalMs: Long = DEFAULT_SLOW_INTERVAL_MS,
    private val steadyIntervalMs: Long = DEFAULT_STEADY_INTERVAL_MS,
    private val rampThresholdMs: Long = DEFAULT_RAMP_THRESHOLD_MS
) {
    private var activeDirection: Int = 0
    private var holdStartMs: Long = 0L
    private var lastStepMs: Long = 0L
    private var hasEnteredRepeat: Boolean = false

    fun reset() {
        activeDirection = 0
        holdStartMs = 0L
        lastStepMs = 0L
        hasEnteredRepeat = false
    }

    /**
     * 每帧传入当前摇杆垂直方向（`+1` 上推加音量、`-1` 下拉减音量、`0` 居中）与当前毫秒时间戳，
     * 返回本帧应执行的音量增量（`-1` / `0` / `+1`）。
     */
    fun tick(direction: Int, nowMs: Long): Int {
        val normalized = direction.coerceIn(-1, 1)
        if (normalized == 0) {
            reset()
            return 0
        }
        if (normalized != activeDirection) {
            activeDirection = normalized
            holdStartMs = nowMs
            lastStepMs = nowMs
            hasEnteredRepeat = false
            return normalized
        }

        val heldMs = (nowMs - holdStartMs).coerceAtLeast(0L)
        if (!hasEnteredRepeat) {
            if (heldMs < initialRepeatDelayMs) return 0
            hasEnteredRepeat = true
            lastStepMs = nowMs
            return normalized
        }

        val intervalMs = if (heldMs >= rampThresholdMs) steadyIntervalMs else slowIntervalMs
        if (nowMs - lastStepMs >= intervalMs) {
            lastStepMs = nowMs
            return normalized
        }
        return 0
    }

    companion object {
        const val DEFAULT_INITIAL_REPEAT_DELAY_MS = 130L
        const val DEFAULT_SLOW_INTERVAL_MS = 60L
        const val DEFAULT_STEADY_INTERVAL_MS = 36L
        const val DEFAULT_RAMP_THRESHOLD_MS = 750L
    }
}
