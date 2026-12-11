package com.spatialmedia.spatial

import com.spatialmedia.domain.ControllerAntiDriftConfig
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThumbstickScrollAxisFilterTest {

    @After
    fun tearDown() {
        ControllerDriftFilter.resetSessionState()
        ControllerDriftFilter.updateConfig(ControllerAntiDriftConfig())
    }

    @Test
    fun `downward thumbstick with typical lateral thumb drift locks strictly vertical`() {
        val (h1, v1) = ThumbstickScrollAxisFilter.filterAxes(horizontal = 0.08f, vertical = -0.25f)
        assertEquals(0f, h1, 1e-6f)
        assertEquals(-0.25f, v1, 1e-6f)

        // 即使伴随明显 45° 斜推（|h| == |v|），依然优先纵向浏览不被 LazyRow 抢占
        val (h2, v2) = ThumbstickScrollAxisFilter.filterAxes(horizontal = -0.20f, vertical = -0.20f)
        assertEquals(0f, h2, 1e-6f)
        assertEquals(-0.20f, v2, 1e-6f)

        // 甚至横向略大于纵向（例如 1.8 倍以内）仍保持纵向优先
        val (h3, v3) = ThumbstickScrollAxisFilter.filterAxes(horizontal = 0.18f, vertical = 0.10f)
        assertEquals(0f, h3, 1e-6f)
        assertEquals(0.10f, v3, 1e-6f)
    }

    @Test
    fun `deliberate horizontal push locks strictly horizontal without vertical jitter`() {
        val (h1, v1) = ThumbstickScrollAxisFilter.filterAxes(horizontal = 0.25f, vertical = -0.05f)
        assertEquals(0.25f, h1, 1e-6f)
        assertEquals(0f, v1, 1e-6f)

        val (h2, v2) = ThumbstickScrollAxisFilter.filterAxes(horizontal = -0.30f, vertical = 0.08f)
        assertEquals(-0.30f, h2, 1e-6f)
        assertEquals(0f, v2, 1e-6f)
    }

    @Test
    fun `pure single-axis inputs pass through unchanged`() {
        val (h1, v1) = ThumbstickScrollAxisFilter.filterAxes(horizontal = 0f, vertical = -0.25f)
        assertEquals(0f, h1, 1e-6f)
        assertEquals(-0.25f, v1, 1e-6f)

        val (h2, v2) = ThumbstickScrollAxisFilter.filterAxes(horizontal = 0.25f, vertical = 0f)
        assertEquals(0.25f, h2, 1e-6f)
        assertEquals(0f, v2, 1e-6f)
    }

    @Test
    fun `tiny drift noise and non-finite values are suppressed to zero`() {
        val (h1, v1) = ThumbstickScrollAxisFilter.filterAxes(horizontal = 0.001f, vertical = -0.001f)
        assertEquals(0f, h1, 1e-6f)
        assertEquals(0f, v1, 1e-6f)

        val (h2, v2) = ThumbstickScrollAxisFilter.filterAxes(horizontal = Float.NaN, vertical = Float.POSITIVE_INFINITY)
        assertEquals(0f, h2, 1e-6f)
        assertEquals(0f, v2, 1e-6f)
    }

    @Test
    fun `analog neutral observation clears needsEntryCheck so digital fallback accepts first push`() {
        val entityId = 42L
        ControllerDriftFilter.updateConfig(
            ControllerAntiDriftConfig(leftEnabled = true, leftDeadzonePercent = 30)
        )
        ControllerDriftFilter.registerHandEntity(entityId, isLeftHand = true)
        ControllerDriftFilter.resetPlaybackGuards(checkStuckOnEntry = true)

        // 模拟射线指向视频面板期间观测到处于死区内的归中模拟样本
        ControllerDriftFilter.recordAnalogScrollSample(entityId, scrollX = 0.04f, scrollY = 0.02f, nowMs = 1_000L)
        // 随后射线移出视频面板，模拟样本被清理，回退至数字路径
        ControllerDriftFilter.clearAnalogScrollSample(entityId)

        // 用户首次正常推杆（数字掩码 DIR_RIGHT）：应进入正常短确认窗口并在确认后透传，绝不可误判为入场卡死漂移
        val initial = ControllerDriftFilter.filterPlaybackStickMask(
            isLeftHand = true,
            entityId = entityId,
            rawDirMask = ControllerDriftFilter.DIR_RIGHT,
            nowMs = 1_100L
        )
        assertEquals(0, initial)
        val confirmed = ControllerDriftFilter.filterPlaybackStickMask(
            isLeftHand = true,
            entityId = entityId,
            rawDirMask = ControllerDriftFilter.DIR_RIGHT,
            nowMs = 1_250L
        )
        assertEquals(ControllerDriftFilter.DIR_RIGHT, confirmed)
    }

    @Test
    fun `stuck stick on playback entry remains blocked until neutral is observed`() {
        val entityId = 99L
        ControllerDriftFilter.updateConfig(
            ControllerAntiDriftConfig(rightEnabled = true, rightDeadzonePercent = 30)
        )
        ControllerDriftFilter.registerHandEntity(entityId, isLeftHand = false)
        ControllerDriftFilter.resetPlaybackGuards(checkStuckOnEntry = true)

        // 未观测到归中直接收到数字偏斜 -> 判定为入场卡死，持续屏蔽
        assertEquals(
            0,
            ControllerDriftFilter.filterPlaybackStickMask(
                isLeftHand = false,
                entityId = entityId,
                rawDirMask = ControllerDriftFilter.DIR_UP,
                nowMs = 2_000L
            )
        )
        assertEquals(
            0,
            ControllerDriftFilter.filterPlaybackStickMask(
                isLeftHand = false,
                entityId = entityId,
                rawDirMask = ControllerDriftFilter.DIR_UP,
                nowMs = 2_500L
            )
        )

        // 归中后恢复正常推杆
        assertEquals(
            0,
            ControllerDriftFilter.filterPlaybackStickMask(
                isLeftHand = false,
                entityId = entityId,
                rawDirMask = 0,
                nowMs = 2_600L
            )
        )
        assertEquals(
            0,
            ControllerDriftFilter.filterPlaybackStickMask(
                isLeftHand = false,
                entityId = entityId,
                rawDirMask = ControllerDriftFilter.DIR_UP,
                nowMs = 2_700L
            )
        )
        assertEquals(
            ControllerDriftFilter.DIR_UP,
            ControllerDriftFilter.filterPlaybackStickMask(
                isLeftHand = false,
                entityId = entityId,
                rawDirMask = ControllerDriftFilter.DIR_UP,
                nowMs = 2_900L
            )
        )
    }

    @Test
    fun `resetSessionState clears entity mappings and analog samples while monotonic clock stays positive`() {
        val t1 = ControllerDriftFilter.monotonicNowMs()
        val t2 = ControllerDriftFilter.monotonicNowMs()
        assertTrue("monotonicNowMs should be strictly positive", t1 > 0L)
        assertTrue("monotonicNowMs should be monotonic", t2 >= t1)

        ControllerDriftFilter.registerHandEntity(77L, isLeftHand = true)
        ControllerDriftFilter.recordAnalogScrollSample(77L, 0.5f, 0f, nowMs = t2)
        assertEquals(true, ControllerDriftFilter.isLeftHandDevice(77))
        assertNotNull(ControllerDriftFilter.readFreshAnalogStick(77L, nowMs = t2))

        ControllerDriftFilter.resetSessionState()
        assertNull(ControllerDriftFilter.isLeftHandDevice(77))
        assertNull(ControllerDriftFilter.readFreshAnalogStick(77L, nowMs = t2))
    }

    @Test
    fun `lock-free analog stick snapshots remain immutable across subsequent writes and concurrent reads`() {
        val entityId = 123L
        ControllerDriftFilter.registerHandEntity(entityId, isLeftHand = false)
        ControllerDriftFilter.updateConfig(
            ControllerAntiDriftConfig(rightEnabled = true, rightDeadzonePercent = 20)
        )

        ControllerDriftFilter.recordAnalogScrollSample(entityId, scrollX = 0.6f, scrollY = -0.3f, nowMs = 5_000L)
        val firstSnapshot = ControllerDriftFilter.readFreshAnalogStick(entityId, nowMs = 5_010L)
        assertNotNull(firstSnapshot)

        // 写入新样本后，先前读取的快照引用必须保持不可变（零字段撕裂）
        ControllerDriftFilter.recordAnalogScrollSample(entityId, scrollX = -0.2f, scrollY = 0.8f, nowMs = 5_020L)
        assertEquals(0.6f, firstSnapshot!!.x, 1e-6f)
        assertEquals(-0.3f, firstSnapshot.y, 1e-6f)
        assertEquals(5_000L, firstSnapshot.timestampMs)

        val secondSnapshot = ControllerDriftFilter.readFreshAnalogStick(entityId, nowMs = 5_025L)
        assertNotNull(secondSnapshot)
        assertEquals(-0.2f, secondSnapshot!!.x, 1e-6f)
        assertEquals(0.8f, secondSnapshot.y, 1e-6f)

        // 清空后立刻不可读，过期后也返回 null
        ControllerDriftFilter.clearAnalogScrollSample(entityId)
        assertNull(ControllerDriftFilter.readFreshAnalogStick(entityId, nowMs = 5_025L))

        ControllerDriftFilter.recordAnalogScrollSample(entityId, scrollX = 0.5f, scrollY = 0f, nowMs = 6_000L)
        assertNull(
            ControllerDriftFilter.readFreshAnalogStick(
                entityId,
                nowMs = 6_000L + ControllerDriftFilter.PLAYBACK_ANALOG_TTL_MS + 1L
            )
        )

        // 多线程并发写入 + 90Hz 读取一致性校验（无锁无撕裂）
        val errors = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()
        val running = java.util.concurrent.atomic.AtomicBoolean(true)
        val writer = Thread {
            runCatching {
                for (i in 1..2_000) {
                    val v = (i % 100) / 100f
                    ControllerDriftFilter.recordAnalogScrollSample(entityId, v, v, nowMs = 10_000L + i)
                }
            }.onFailure { errors.add(it) }
            running.set(false)
        }
        val reader = Thread {
            runCatching {
                while (running.get()) {
                    val snap = ControllerDriftFilter.readFreshAnalogStick(
                        entityId,
                        nowMs = 12_000L,
                        ttlMs = 5_000L
                    )
                    if (snap != null && snap.x != snap.y) {
                        throw AssertionError("Torn snapshot detected: x=${snap.x} y=${snap.y}")
                    }
                }
            }.onFailure { errors.add(it) }
        }
        writer.start()
        reader.start()
        writer.join(5_000L)
        reader.join(5_000L)
        assertTrue("Expected zero concurrency errors: $errors", errors.isEmpty())
    }
}
