package com.spatialmedia.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HandPinchDragControllerTest {

    @Test
    fun `short pinch tap within duration and angular threshold emits ToggleHud on release`() {
        val controller = HandPinchDragController()
        val pointerId = 42L

        // 开始捏合
        assertEquals(
            HandPinchDragAction.None,
            controller.tick(
                isPinching = true,
                pointerId = pointerId,
                aimYawDeg = 10f,
                aimPitchDeg = -5f,
                nowMs = 1_000L,
                currentPositionMs = 120_000L,
                durationMs = 3_600_000L,
                canStartNewPinch = true
            )
        )
        assertTrue(controller.isPinchActive)
        assertFalse(controller.isDragging)
        assertEquals(pointerId, controller.activePointerId)

        // 手部轻微自然晃动（< 2.6°），时长 < 320ms
        assertEquals(
            HandPinchDragAction.None,
            controller.tick(
                isPinching = true,
                pointerId = pointerId,
                aimYawDeg = 11.2f,
                aimPitchDeg = -4.1f,
                nowMs = 1_180L,
                currentPositionMs = 120_180L,
                durationMs = 3_600_000L,
                canStartNewPinch = true
            )
        )
        assertFalse(controller.isDragging)

        // 松手触发 ToggleHud
        assertEquals(
            HandPinchDragAction.ToggleHud,
            controller.tick(
                isPinching = false,
                pointerId = pointerId,
                aimYawDeg = 11.2f,
                aimPitchDeg = -4.1f,
                nowMs = 1_240L,
                currentPositionMs = 120_240L,
                durationMs = 3_600_000L,
                canStartNewPinch = true
            )
        )
        assertFalse(controller.isPinchActive)
        assertFalse(controller.isDragging)
        assertNull(controller.activePointerId)
    }

    @Test
    fun `long stationary pinch does not trigger ToggleHud on release`() {
        val controller = HandPinchDragController()
        val pointerId = 7L

        controller.tick(
            isPinching = true,
            pointerId = pointerId,
            aimYawDeg = 0f,
            aimPitchDeg = 0f,
            nowMs = 2_000L,
            currentPositionMs = 60_000L,
            durationMs = 1_800_000L,
            canStartNewPinch = true
        )
        controller.tick(
            isPinching = true,
            pointerId = pointerId,
            aimYawDeg = 0.5f,
            aimPitchDeg = 0.2f,
            nowMs = 2_320L,
            currentPositionMs = 60_320L,
            durationMs = 1_800_000L,
            canStartNewPinch = true
        )

        val releaseAction = controller.tick(
            isPinching = false,
            pointerId = pointerId,
            aimYawDeg = 0.5f,
            aimPitchDeg = 0.2f,
            nowMs = 2_350L,
            currentPositionMs = 60_350L,
            durationMs = 1_800_000L,
            canStartNewPinch = true
        )
        assertEquals(HandPinchDragAction.None, releaseAction)
        assertFalse(controller.isPinchActive)
    }

    @Test
    fun `pinch starting while hovering UI is completely ignored even if ray drifts off UI before release`() {
        val controller = HandPinchDragController()
        val pointerId = 101L

        // 在可见 HUD/抽屉上捏合（canStartNewPinch = false）
        assertEquals(
            HandPinchDragAction.None,
            controller.tick(
                isPinching = true,
                pointerId = pointerId,
                aimYawDeg = 0f,
                aimPitchDeg = 0f,
                nowMs = 100L,
                currentPositionMs = 300_000L,
                durationMs = 3_600_000L,
                canStartNewPinch = false
            )
        )
        assertFalse(controller.isPinchActive)
        assertNull(controller.activePointerId)

        // 拖拽进度条滑块期间射线偏出 HUD（canStartNewPinch 翻为 true）也绝不劫持
        assertEquals(
            HandPinchDragAction.None,
            controller.tick(
                isPinching = true,
                pointerId = pointerId,
                aimYawDeg = 18f,
                aimPitchDeg = 0f,
                nowMs = 160L,
                currentPositionMs = 300_060L,
                durationMs = 3_600_000L,
                canStartNewPinch = true
            )
        )
        assertFalse(controller.isPinchActive)
        assertFalse(controller.isDragging)

        // 松手亦不触发 ToggleHud 或 Commit
        assertEquals(
            HandPinchDragAction.None,
            controller.tick(
                isPinching = false,
                pointerId = pointerId,
                aimYawDeg = 18f,
                aimPitchDeg = 0f,
                nowMs = 200L,
                currentPositionMs = 300_100L,
                durationMs = 3_600_000L,
                canStartNewPinch = true
            )
        )

        // 松手后在空白处新发起短捏即可正常触发 ToggleHud
        controller.tick(
            isPinching = true,
            pointerId = pointerId,
            aimYawDeg = 0f,
            aimPitchDeg = 0f,
            nowMs = 300L,
            currentPositionMs = 300_200L,
            durationMs = 3_600_000L,
            canStartNewPinch = true
        )
        assertEquals(
            HandPinchDragAction.ToggleHud,
            controller.tick(
                isPinching = false,
                pointerId = pointerId,
                aimYawDeg = 0.2f,
                aimPitchDeg = 0f,
                nowMs = 420L,
                currentPositionMs = 300_320L,
                durationMs = 3_600_000L,
                canStartNewPinch = true
            )
        )
    }

    @Test
    fun `horizontal drag right and left supports back-and-forth scrubbing, steady hold, throttling, and single commit`() {
        val controller = HandPinchDragController()
        val pointerId = 9L
        val originMs = 600_000L
        val durationMs = 7_200_000L // 2 小时影片

        // 捏合起点
        assertEquals(
            HandPinchDragAction.None,
            controller.tick(true, pointerId, 0f, 0f, 1_000L, originMs, durationMs, true)
        )

        // 右拖至 +12.6°（有效角度 +10°）-> 立即锁定水平轴并输出首帧预览
        val firstPreview = controller.tick(
            isPinching = true,
            pointerId = pointerId,
            aimYawDeg = 12.6f,
            aimPitchDeg = 0.5f,
            nowMs = 1_040L,
            currentPositionMs = originMs,
            durationMs = durationMs,
            canStartNewPinch = true
        ) as HandPinchDragAction.MicroScrubPreview

        assertTrue(controller.isDragging)
        assertTrue(controller.isMicroScrubbing)
        assertEquals(HandPinchDragController.AxisLock.HORIZONTAL_SEEK, controller.currentAxisLock)
        assertTrue(firstPreview.state.isActive)
        assertEquals(originMs, firstPreview.state.originPositionMs)
        assertEquals(durationMs, firstPreview.state.durationMs)
        assertTrue("Dragging right must seek forward", firstPreview.state.targetPositionMs > originMs)
        assertEquals(firstPreview.state.targetPositionMs - originMs, firstPreview.state.deltaMs)

        // 33ms 节流窗口内继续右拖：不重复推送预览，但仍实时记录最新目标位置
        val throttled = controller.tick(
            isPinching = true,
            pointerId = pointerId,
            aimYawDeg = 16.6f,
            aimPitchDeg = 0f,
            nowMs = 1_055L, // 仅过 15ms < 33ms
            currentPositionMs = originMs + 500L,
            durationMs = durationMs,
            canStartNewPinch = true
        )
        assertEquals(HandPinchDragAction.None, throttled)

        // 超过 33ms 后输出更新后的预览（比首帧更靠前）
        val furtherPreview = controller.tick(
            isPinching = true,
            pointerId = pointerId,
            aimYawDeg = 16.6f,
            aimPitchDeg = 0f,
            nowMs = 1_080L,
            currentPositionMs = originMs + 1_000L,
            durationMs = durationMs,
            canStartNewPinch = true
        ) as HandPinchDragAction.MicroScrubPreview
        assertTrue(furtherPreview.state.targetPositionMs > firstPreview.state.targetPositionMs)
        assertEquals(originMs, furtherPreview.state.originPositionMs)

        // 手部静止保持不动，即使播放时钟前进也不应跳动或漂移
        for (step in 1..5) {
            val steadyAction = controller.tick(
                isPinching = true,
                pointerId = pointerId,
                aimYawDeg = 16.6f,
                aimPitchDeg = 0f,
                nowMs = 1_080L + step * 50L,
                currentPositionMs = originMs + 1_000L + step * 500L,
                durationMs = durationMs,
                canStartNewPinch = true
            )
            assertEquals(HandPinchDragAction.None, steadyAction)
        }

        // 往回拉过锚点（有效角度 -5°）：可连续反拉至起点之前精准定位
        val pulledBackPreview = controller.tick(
            isPinching = true,
            pointerId = pointerId,
            aimYawDeg = -2.4f, // 相对 +2.6° 锚点为 -5.0°
            aimPitchDeg = 0f,
            nowMs = 1_400L,
            currentPositionMs = originMs + 5_000L,
            durationMs = durationMs,
            canStartNewPinch = true
        ) as HandPinchDragAction.MicroScrubPreview
        assertTrue("Pulling back past anchor must seek before origin", pulledBackPreview.state.targetPositionMs < originMs)
        assertTrue(pulledBackPreview.state.deltaMs < 0L)

        // 松手仅发射一次 MicroScrubCommit，精准提交回拉后的目标位置
        val commit = controller.tick(
            isPinching = false,
            pointerId = pointerId,
            aimYawDeg = -2.4f,
            aimPitchDeg = 0f,
            nowMs = 1_420L,
            currentPositionMs = originMs + 5_000L,
            durationMs = durationMs,
            canStartNewPinch = true
        ) as HandPinchDragAction.MicroScrubCommit
        assertEquals(pulledBackPreview.state.targetPositionMs, commit.targetPositionMs)
        assertFalse(controller.isPinchActive)
        assertFalse(controller.isDragging)

        // 后续持续未捏合帧不再重复提交
        assertEquals(
            HandPinchDragAction.None,
            controller.tick(false, pointerId, -2.4f, 0f, 1_440L, originMs, durationMs, true)
        )
    }

    @Test
    fun `horizontal drag handles yaw wrap-around cleanly across +-180 degrees in both directions`() {
        val controller = HandPinchDragController()
        val pointerId = 15L
        val originMs = 900_000L
        val durationMs = 3_600_000L

        // 1. 从 +178° 向右跨过 +180°/-180° 边界到 -175°（真实增量 +7° -> 快进）
        controller.tick(true, pointerId, 178f, 0f, 100L, originMs, durationMs, true)
        val forwardWrap = controller.tick(
            isPinching = true,
            pointerId = pointerId,
            aimYawDeg = -175f,
            aimPitchDeg = 0f,
            nowMs = 150L,
            currentPositionMs = originMs,
            durationMs = durationMs,
            canStartNewPinch = true
        ) as HandPinchDragAction.MicroScrubPreview
        assertTrue("Crossing +180 to -175 must seek forward", forwardWrap.state.targetPositionMs > originMs)

        // 反向拉回跨过边界到 +172°（累计增量 -6°，相对 +2.6° 锚点为 -8.6° -> 快退）
        val backwardWrap = controller.tick(
            isPinching = true,
            pointerId = pointerId,
            aimYawDeg = 172f,
            aimPitchDeg = 0f,
            nowMs = 200L,
            currentPositionMs = originMs,
            durationMs = durationMs,
            canStartNewPinch = true
        ) as HandPinchDragAction.MicroScrubPreview
        assertTrue("Pulling back across boundary to +172 must seek backward", backwardWrap.state.targetPositionMs < originMs)

        val commit1 = controller.tick(false, pointerId, 172f, 0f, 230L, originMs, durationMs, true)
            as HandPinchDragAction.MicroScrubCommit
        assertEquals(backwardWrap.state.targetPositionMs, commit1.targetPositionMs)

        // 2. 从 -178° 向左跨过 -180°/+180° 边界到 +175°（真实增量 -7° -> 快退）
        controller.tick(true, pointerId, -178f, 0f, 500L, originMs, durationMs, true)
        val leftWrap = controller.tick(
            isPinching = true,
            pointerId = pointerId,
            aimYawDeg = 175f,
            aimPitchDeg = 0f,
            nowMs = 550L,
            currentPositionMs = originMs,
            durationMs = durationMs,
            canStartNewPinch = true
        ) as HandPinchDragAction.MicroScrubPreview
        assertTrue("Crossing -180 to +175 must seek backward", leftWrap.state.targetPositionMs < originMs)
    }

    @Test
    fun `horizontal drag clamps strictly at 0 and durationMs and handles unknown duration`() {
        val controller = HandPinchDragController()
        val pointerId = 20L
        val durationMs = 3_600_000L

        // 靠近片头（4s）大幅左拖 -> 夹紧至 0ms
        controller.tick(true, pointerId, 0f, 0f, 100L, 4_000L, durationMs, true)
        val clampedStart = controller.tick(
            isPinching = true,
            pointerId = pointerId,
            aimYawDeg = -35f,
            aimPitchDeg = 0f,
            nowMs = 150L,
            currentPositionMs = 4_000L,
            durationMs = durationMs,
            canStartNewPinch = true
        ) as HandPinchDragAction.MicroScrubPreview
        assertEquals(0L, clampedStart.state.targetPositionMs)
        assertEquals(-4_000L, clampedStart.state.deltaMs)
        assertEquals(
            HandPinchDragAction.MicroScrubCommit(0L),
            controller.tick(false, pointerId, -35f, 0f, 180L, 4_000L, durationMs, true)
        )

        // 靠近片尾（距结束 3s）大幅右拖 -> 夹紧至 durationMs
        val nearEndMs = durationMs - 3_000L
        controller.tick(true, pointerId, 0f, 0f, 300L, nearEndMs, durationMs, true)
        val clampedEnd = controller.tick(
            isPinching = true,
            pointerId = pointerId,
            aimYawDeg = 35f,
            aimPitchDeg = 0f,
            nowMs = 350L,
            currentPositionMs = nearEndMs,
            durationMs = durationMs,
            canStartNewPinch = true
        ) as HandPinchDragAction.MicroScrubPreview
        assertEquals(durationMs, clampedEnd.state.targetPositionMs)
        assertEquals(3_000L, clampedEnd.state.deltaMs)
        assertEquals(
            HandPinchDragAction.MicroScrubCommit(durationMs),
            controller.tick(false, pointerId, 35f, 0f, 380L, nearEndMs, durationMs, true)
        )

        // 未知时长（durationMs = 0）：左拖仍夹紧至 >= 0
        controller.tick(true, pointerId, 0f, 0f, 500L, 2_000L, 0L, true)
        val unknownDurationPreview = controller.tick(
            isPinching = true,
            pointerId = pointerId,
            aimYawDeg = -20f,
            aimPitchDeg = 0f,
            nowMs = 550L,
            currentPositionMs = 2_000L,
            durationMs = 0L,
            canStartNewPinch = true
        ) as HandPinchDragAction.MicroScrubPreview
        assertEquals(0L, unknownDurationPreview.state.targetPositionMs)
    }

    @Test
    fun `reset returns true only when horizontal micro-scrub was active and pointer switch cancels scrub`() {
        val controller = HandPinchDragController()
        val pointerId = 30L
        val durationMs = 1_800_000L

        // 空闲态 reset 返回 false
        assertFalse(controller.reset())

        // 仅捏合未锁定轴时 reset 返回 false
        controller.tick(true, pointerId, 0f, 0f, 100L, 100_000L, durationMs, true)
        assertFalse(controller.reset())
        assertFalse(controller.isPinchActive)

        // 进入垂直调音时 reset 返回 false
        controller.tick(true, pointerId, 0f, 0f, 200L, 100_000L, durationMs, true)
        assertTrue(
            controller.tick(true, pointerId, 0f, 3.0f, 250L, 100_000L, durationMs, true)
                is HandPinchDragAction.VolumeStep
        )
        assertFalse(controller.reset())
        assertFalse(controller.isDragging)

        // 进入水平微进度后 reset 返回 true 并清空状态
        controller.tick(true, pointerId, 0f, 0f, 400L, 100_000L, durationMs, true)
        assertTrue(
            controller.tick(true, pointerId, 6.0f, 0f, 450L, 100_000L, durationMs, true)
                is HandPinchDragAction.MicroScrubPreview
        )
        assertTrue(controller.reset())
        assertFalse(controller.reset())
        assertFalse(controller.isPinchActive)
        assertFalse(controller.isDragging)
        assertNull(controller.activePointerId)

        // 水平拖拽期间活跃指针意外切换 -> 发射 MicroScrubCancel 防误跳转
        controller.tick(true, pointerId, 0f, 0f, 600L, 100_000L, durationMs, true)
        assertTrue(
            controller.tick(true, pointerId, 8.0f, 0f, 650L, 100_000L, durationMs, true)
                is HandPinchDragAction.MicroScrubPreview
        )
        assertEquals(
            HandPinchDragAction.MicroScrubCancel,
            controller.tick(true, pointerId + 1L, 8.0f, 0f, 680L, 100_000L, durationMs, true)
        )
        assertFalse(controller.isPinchActive)
    }

    @Test
    fun `vertical drag emits smooth volume steps up and down while ignoring small jitter`() {
        val controller = HandPinchDragController()
        val pointerId = 55L
        val durationMs = 3_600_000L

        // 捏合起点
        controller.tick(true, pointerId, 0f, 0f, 1_000L, 50_000L, durationMs, true)

        // 刚越过 +2.6° 死区 -> 锁定垂直轴并立即触发首步 +1%
        assertEquals(
            HandPinchDragAction.VolumeStep(1),
            controller.tick(true, pointerId, 0.2f, 2.6f, 1_040L, 50_000L, durationMs, true)
        )
        assertEquals(HandPinchDragController.AxisLock.VERTICAL_VOLUME, controller.currentAxisLock)
        assertTrue(controller.isDragging)

        // 小幅抖动（< 1.15°）不产生抖动步进
        assertEquals(
            HandPinchDragAction.None,
            controller.tick(true, pointerId, 0.2f, 3.2f, 1_070L, 50_000L, durationMs, true)
        )
        assertEquals(
            HandPinchDragAction.None,
            controller.tick(true, pointerId, 0.2f, 2.1f, 1_100L, 50_000L, durationMs, true)
        )

        // 相对锚点 2.6° 向上累计 1.15°（至 3.75°）-> +1%
        assertEquals(
            HandPinchDragAction.VolumeStep(1),
            controller.tick(true, pointerId, 0f, 3.75f, 1_130L, 50_000L, durationMs, true)
        )

        // 一次向上拉动 2.30°（至 6.05°）-> +2%
        assertEquals(
            HandPinchDragAction.VolumeStep(2),
            controller.tick(true, pointerId, 0f, 6.05f, 1_160L, 50_000L, durationMs, true)
        )

        // 向下回调 1.15°（至 4.90°）-> -1%
        assertEquals(
            HandPinchDragAction.VolumeStep(-1),
            controller.tick(true, pointerId, 0f, 4.90f, 1_190L, 50_000L, durationMs, true)
        )

        // 松手返回 None（不误触 ToggleHud）
        assertEquals(
            HandPinchDragAction.None,
            controller.tick(false, pointerId, 0f, 4.90f, 1_210L, 50_000L, durationMs, true)
        )
        assertFalse(controller.isPinchActive)
    }

    @Test
    fun `sticky axis lock strictly blocks orthogonal crosstalk in both horizontal and vertical modes`() {
        val controller = HandPinchDragController()
        val pointerId = 77L
        val originMs = 500_000L
        val durationMs = 3_600_000L

        // 1. 锁定水平轴后剧烈上下挥动 -> 绝不发射任何 VolumeStep
        controller.tick(true, pointerId, 0f, 0f, 100L, originMs, durationMs, true)
        assertTrue(
            controller.tick(true, pointerId, 5.0f, 0.5f, 140L, originMs, durationMs, true)
                is HandPinchDragAction.MicroScrubPreview
        )
        val verticalSwings = floatArrayOf(10f, 25f, -20f, 40f, -35f)
        for ((idx, pitch) in verticalSwings.withIndex()) {
            val action = controller.tick(
                isPinching = true,
                pointerId = pointerId,
                aimYawDeg = 5.0f + idx * 1.0f,
                aimPitchDeg = pitch,
                nowMs = 180L + idx * 40L,
                currentPositionMs = originMs,
                durationMs = durationMs,
                canStartNewPinch = true
            )
            assertFalse("Horizontal lock must never emit VolumeStep", action is HandPinchDragAction.VolumeStep)
        }
        assertTrue(
            controller.tick(false, pointerId, 10f, -35f, 420L, originMs, durationMs, true)
                is HandPinchDragAction.MicroScrubCommit
        )

        // 2. 锁定垂直轴后剧烈左右甩动 -> 绝不发射任何 MicroScrubPreview 或 Commit
        controller.tick(true, pointerId, 0f, 0f, 1_000L, originMs, durationMs, true)
        assertEquals(
            HandPinchDragAction.VolumeStep(-1),
            controller.tick(true, pointerId, 0.3f, -2.8f, 1_040L, originMs, durationMs, true)
        )
        val horizontalSwings = floatArrayOf(15f, -30f, 45f, -60f, 179f, -179f)
        for ((idx, yaw) in horizontalSwings.withIndex()) {
            val action = controller.tick(
                isPinching = true,
                pointerId = pointerId,
                aimYawDeg = yaw,
                aimPitchDeg = -2.8f,
                nowMs = 1_080L + idx * 40L,
                currentPositionMs = originMs,
                durationMs = durationMs,
                canStartNewPinch = true
            )
            assertFalse("Vertical lock must never emit MicroScrubPreview", action is HandPinchDragAction.MicroScrubPreview)
            assertFalse("Vertical lock must never emit MicroScrubCommit", action is HandPinchDragAction.MicroScrubCommit)
        }
        assertEquals(
            HandPinchDragAction.None,
            controller.tick(false, pointerId, -179f, -2.8f, 1_400L, originMs, durationMs, true)
        )
    }

    @Test
    fun `ambiguous diagonal drag stays unlocked until one axis dominates by 1_35x and never misfires ToggleHud`() {
        val controller = HandPinchDragController()
        val pointerId = 88L
        val durationMs = 3_600_000L

        // 1. 斜向拖动后直接松手 -> 不锁定也不误触 ToggleHud
        controller.tick(true, pointerId, 0f, 0f, 100L, 100_000L, durationMs, true)
        assertEquals(
            HandPinchDragAction.None,
            controller.tick(true, pointerId, 3.0f, 3.0f, 140L, 100_000L, durationMs, true)
        )
        assertFalse(controller.isDragging)
        assertEquals(HandPinchDragController.AxisLock.NONE, controller.currentAxisLock)

        assertEquals(
            HandPinchDragAction.None,
            controller.tick(false, pointerId, 3.0f, 3.0f, 180L, 100_000L, durationMs, true)
        )

        // 2. 斜向拖动后水平最终占优（|4.5| >= |3.0| * 1.35 = 4.05）-> 锁定 HORIZONTAL_SEEK
        controller.tick(true, pointerId, 0f, 0f, 300L, 100_000L, durationMs, true)
        assertEquals(
            HandPinchDragAction.None,
            controller.tick(true, pointerId, 3.0f, 3.0f, 340L, 100_000L, durationMs, true)
        )
        assertEquals(
            HandPinchDragAction.None,
            controller.tick(true, pointerId, 4.0f, 3.0f, 380L, 100_000L, durationMs, true)
        )
        val horizLocked = controller.tick(true, pointerId, 4.5f, 3.0f, 420L, 100_000L, durationMs, true)
        assertTrue(horizLocked is HandPinchDragAction.MicroScrubPreview)
        assertEquals(HandPinchDragController.AxisLock.HORIZONTAL_SEEK, controller.currentAxisLock)
        controller.reset()

        // 3. 斜向拖动后垂直最终占优（|4.2| >= |3.0| * 1.35 = 4.05）-> 锁定 VERTICAL_VOLUME
        controller.tick(true, pointerId, 0f, 0f, 600L, 100_000L, durationMs, true)
        assertEquals(
            HandPinchDragAction.None,
            controller.tick(true, pointerId, 3.0f, 3.0f, 640L, 100_000L, durationMs, true)
        )
        val vertLocked = controller.tick(true, pointerId, 3.0f, 4.2f, 680L, 100_000L, durationMs, true)
        assertTrue(vertLocked is HandPinchDragAction.VolumeStep)
        assertEquals(HandPinchDragController.AxisLock.VERTICAL_VOLUME, controller.currentAxisLock)
    }

    @Test
    fun `horizontal sensitivity stays fine on short clips and scales smoothly on long movies`() {
        val pointerId = 99L

        // 1 分钟短视频拖动 5°（有效 5°）：应保持精细（约 5–10 秒），不会一下拖穿全片
        val shortController = HandPinchDragController()
        shortController.tick(true, pointerId, 0f, 0f, 0L, 20_000L, 60_000L, true)
        val shortPreview = shortController.tick(true, pointerId, 7.6f, 0f, 40L, 20_000L, 60_000L, true)
            as HandPinchDragAction.MicroScrubPreview
        assertTrue(
            "Short clip 5deg drag should stay fine (5s..12s), got ${shortPreview.state.deltaMs}ms",
            shortPreview.state.deltaMs in 5_000L..12_000L
        )

        // 2 小时电影拖动 5°（有效 5°）：比短视频更快但仍可控（约 15–30 秒）
        val longController = HandPinchDragController()
        longController.tick(true, pointerId, 0f, 0f, 0L, 1_800_000L, 7_200_000L, true)
        val longPreview = longController.tick(true, pointerId, 7.6f, 0f, 40L, 1_800_000L, 7_200_000L, true)
            as HandPinchDragAction.MicroScrubPreview
        assertTrue(
            "Long movie 5deg drag should scale smoothly (15s..30s), got ${longPreview.state.deltaMs}ms",
            longPreview.state.deltaMs in 15_000L..30_000L
        )
        assertTrue(longPreview.state.deltaMs > shortPreview.state.deltaMs)
    }
}
