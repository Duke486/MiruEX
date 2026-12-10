package com.spatialmedia.player

import org.junit.Assert.assertEquals
import org.junit.Test

class HandMicrogestureControllerTest {

    @Test
    fun `maps all five Quest 3 microgestures to expected playback actions and Chinese feedback`() {
        val controller = HandMicrogestureController()

        assertEquals(
            HandMicrogestureAction.QuickSeek(-15_000L, "微手势 快退 15 秒"),
            controller.onMicrogesture(
                gesture = HandMicrogestureType.SWIPE_LEFT,
                isActive = true,
                nowMs = 1_000L,
                enabled = true,
                isPlaying = true
            )
        )

        assertEquals(
            HandMicrogestureAction.QuickSeek(15_000L, "微手势 快进 15 秒"),
            controller.onMicrogesture(
                gesture = HandMicrogestureType.SWIPE_RIGHT,
                isActive = true,
                nowMs = 1_000L,
                enabled = true,
                isPlaying = true
            )
        )

        assertEquals(
            HandMicrogestureAction.VolumeStep(5, "微手势 音量 +5%"),
            controller.onMicrogesture(
                gesture = HandMicrogestureType.SWIPE_FORWARD,
                isActive = true,
                nowMs = 1_000L,
                enabled = true,
                isPlaying = true
            )
        )

        assertEquals(
            HandMicrogestureAction.VolumeStep(-5, "微手势 音量 -5%"),
            controller.onMicrogesture(
                gesture = HandMicrogestureType.SWIPE_BACK,
                isActive = true,
                nowMs = 1_000L,
                enabled = true,
                isPlaying = true
            )
        )

        assertEquals(
            HandMicrogestureAction.PlayPause("微手势 播放/暂停"),
            controller.onMicrogesture(
                gesture = HandMicrogestureType.TAP_THUMB,
                isActive = true,
                nowMs = 1_000L,
                enabled = true,
                isPlaying = true
            )
        )
    }

    @Test
    fun `enforces independent per-action debounce cooldowns of 220ms for swipes and 350ms for thumb tap`() {
        val controller = HandMicrogestureController()

        // 1. 滑动手势 220ms 防抖冷却
        assertEquals(
            HandMicrogestureAction.QuickSeek(15_000L, "微手势 快进 15 秒"),
            controller.onMicrogesture(HandMicrogestureType.SWIPE_RIGHT, true, 1_000L, enabled = true, isPlaying = true)
        )
        assertEquals(
            HandMicrogestureAction.None,
            controller.onMicrogesture(HandMicrogestureType.SWIPE_RIGHT, true, 1_100L, enabled = true, isPlaying = true)
        )
        assertEquals(
            HandMicrogestureAction.None,
            controller.onMicrogesture(HandMicrogestureType.SWIPE_RIGHT, true, 1_219L, enabled = true, isPlaying = true)
        )
        // 不同手势不受 SWIPE_RIGHT 冷却阻塞
        assertEquals(
            HandMicrogestureAction.VolumeStep(5, "微手势 音量 +5%"),
            controller.onMicrogesture(HandMicrogestureType.SWIPE_FORWARD, true, 1_120L, enabled = true, isPlaying = true)
        )
        // 到达 220ms 后可再次触发
        assertEquals(
            HandMicrogestureAction.QuickSeek(15_000L, "微手势 快进 15 秒"),
            controller.onMicrogesture(HandMicrogestureType.SWIPE_RIGHT, true, 1_220L, enabled = true, isPlaying = true)
        )

        // 2. 拇指轻点 350ms 防抖冷却
        assertEquals(
            HandMicrogestureAction.PlayPause("微手势 播放/暂停"),
            controller.onMicrogesture(HandMicrogestureType.TAP_THUMB, true, 2_000L, enabled = true, isPlaying = true)
        )
        assertEquals(
            HandMicrogestureAction.None,
            controller.onMicrogesture(HandMicrogestureType.TAP_THUMB, true, 2_250L, enabled = true, isPlaying = true)
        )
        assertEquals(
            HandMicrogestureAction.None,
            controller.onMicrogesture(HandMicrogestureType.TAP_THUMB, true, 2_349L, enabled = true, isPlaying = true)
        )
        assertEquals(
            HandMicrogestureAction.PlayPause("微手势 播放/暂停"),
            controller.onMicrogesture(HandMicrogestureType.TAP_THUMB, true, 2_350L, enabled = true, isPlaying = true)
        )

        // 3. reset 清空全部冷却记录后立即恢复响应
        controller.reset()
        assertEquals(
            HandMicrogestureAction.PlayPause("微手势 播放/暂停"),
            controller.onMicrogesture(HandMicrogestureType.TAP_THUMB, true, 2_360L, enabled = true, isPlaying = true)
        )
    }

    @Test
    fun `respects enabled, isPlaying, and isSuppressed flags without starting phantom cooldowns`() {
        val controller = HandMicrogestureController()

        // 开关关闭时静默忽略
        assertEquals(
            HandMicrogestureAction.None,
            controller.onMicrogesture(
                gesture = HandMicrogestureType.SWIPE_LEFT,
                isActive = true,
                nowMs = 1_000L,
                enabled = false,
                isPlaying = true
            )
        )

        // 非播放态静默忽略
        assertEquals(
            HandMicrogestureAction.None,
            controller.onMicrogesture(
                gesture = HandMicrogestureType.SWIPE_LEFT,
                isActive = true,
                nowMs = 1_050L,
                enabled = true,
                isPlaying = false
            )
        )

        // 捏合拖拽/锁屏抑制态静默忽略
        assertEquals(
            HandMicrogestureAction.None,
            controller.onMicrogesture(
                gesture = HandMicrogestureType.SWIPE_LEFT,
                isActive = true,
                nowMs = 1_080L,
                enabled = true,
                isPlaying = true,
                isSuppressed = true
            )
        )

        // 上述被拦截的事件未写入冷却时间戳，条件恢复后应立即响应
        assertEquals(
            HandMicrogestureAction.QuickSeek(-15_000L, "微手势 快退 15 秒"),
            controller.onMicrogesture(
                gesture = HandMicrogestureType.SWIPE_LEFT,
                isActive = true,
                nowMs = 1_090L,
                enabled = true,
                isPlaying = true,
                isSuppressed = false
            )
        )
    }

    @Test
    fun `ignores falling edge events and does not trigger cooldown`() {
        val controller = HandMicrogestureController()

        for (gesture in HandMicrogestureType.entries) {
            assertEquals(
                HandMicrogestureAction.None,
                controller.onMicrogesture(
                    gesture = gesture,
                    isActive = false,
                    nowMs = 500L,
                    enabled = true,
                    isPlaying = true
                )
            )
        }

        // 紧随下降沿之后的上升沿应立即正常响应
        assertEquals(
            HandMicrogestureAction.VolumeStep(-5, "微手势 音量 -5%"),
            controller.onMicrogesture(
                gesture = HandMicrogestureType.SWIPE_BACK,
                isActive = true,
                nowMs = 510L,
                enabled = true,
                isPlaying = true
            )
        )
    }
}
