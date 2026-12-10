package com.spatialmedia.spatial

import com.spatialmedia.domain.ControllerAntiDriftConfig
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.hypot

/**
 * Quest 3 左右手柄独立抗漂移微位移过滤器（线程安全，实时生效，零额外分配）。
 *
 * 工作机制（严格基于 Meta Spatial SDK 0.15.0 `AvatarAttachment`、`PanelInputListener` 与 `Controller` 字节码）：
 * 1. 左右手实体识别：自动登记 `AvatarAttachment.type`（`left_controller`/`left_hand` vs `right_controller`/`right_hand`）
 *    的 `Entity.id`，匹配 `MotionEvent.deviceId == entity.id.toInt()` 与播放态 `Controller` 实体；
 * 2. 模拟摇杆精确死区 + 线性重映射：
 *    - 实时采集 `InputListener.onPointerEvent` 传入的原始模拟 `scrollInfo: Vector2` 幅值（0..1）；
 *    - 若该手启用了防漂移屏蔽且幅值 <= 死区比例，则 100% 吞掉微位移漂移；
 *    - 若超过死区比例且 < 100%，按 `(mag - dz) / (1 - dz)` 线性平滑重映射，正常推动依旧跟手；
 *    - 若调至 100%，则完全关闭该手摇杆位移，同时完整保留扳机、侧键、A/B/X/Y 与光束点击操作；
 * 3. 播放态防误触守卫：结合模拟幅值与按手隔离的短抖动确认窗口 / 入场卡死漂移屏蔽，避免漂移触发误快进或误调音量；
 * 4. 点击微抖吸收：在按住扳机点击卡片/按钮期间适度放大该手允许的微小抖动容差，防止轻抖导致点击失效。
 */
object ControllerDriftFilter {

    const val DIR_LEFT = 1
    const val DIR_RIGHT = 2
    const val DIR_UP = 4
    const val DIR_DOWN = 8

    private const val ANALOG_SAMPLE_TTL_MS = 140L
    const val PLAYBACK_ANALOG_TTL_MS = 75L
    // PanelScrollState 在 90Hz 下满偏约 22.5 * 0.0111 ≈ 0.25f，用作未收到 onPointerEvent 时的兜底归一化基准
    private const val NOMINAL_FULL_SCROLL_DELTA = 0.26f

    data class AnalogStickSample(
        @Volatile var x: Float,
        @Volatile var y: Float,
        @Volatile var magnitude: Float,
        @Volatile var timestampMs: Long
    ) {
        @Volatile
        internal var active: Boolean = true
    }

    private class PlaybackHandGuard {
        var lastRawMask: Int = 0
        var activeSinceMs: Long = 0L
        var stuckUntilNeutral: Boolean = false
        var needsEntryCheck: Boolean = false

        fun reset(checkStuckOnNextTick: Boolean) {
            lastRawMask = 0
            activeSinceMs = 0L
            stuckUntilNeutral = false
            needsEntryCheck = checkStuckOnNextTick
        }
    }

    @Volatile
    private var config: ControllerAntiDriftConfig = ControllerAntiDriftConfig()

    private val monotonicOriginNs: Long = System.nanoTime()
    private val entityHandMap = ConcurrentHashMap<Int, Boolean>() // entityId.toInt() -> isLeftHand
    private val latestAnalogSamples = ConcurrentHashMap<Int, AnalogStickSample>()

    private val leftPlaybackGuard = PlaybackHandGuard()
    private val rightPlaybackGuard = PlaybackHandGuard()

    /**
     * 严格单调递增毫秒时钟（基于 `System.nanoTime()`，免疫系统 NTP 校时回跳且 100% 兼容纯 JVM 单元测试）。
     * 起始偏移 `+1_000_000L` 确保任意合法时间戳恒为正数，兼容以 `0L` 表示“未触发”的节流哨兵。
     */
    fun monotonicNowMs(): Long = (System.nanoTime() - monotonicOriginNs) / 1_000_000L + 1_000_000L

    fun updateConfig(newConfig: ControllerAntiDriftConfig) {
        config = newConfig.clamped()
    }

    fun currentConfig(): ControllerAntiDriftConfig = config

    fun registerHandEntity(entityId: Long, isLeftHand: Boolean) {
        entityHandMap[entityId.toInt()] = isLeftHand
    }

    fun isLeftHandDevice(deviceId: Int): Boolean? = entityHandMap[deviceId]

    fun recordAnalogScrollSample(
        entityId: Long,
        scrollX: Float,
        scrollY: Float,
        nowMs: Long = monotonicNowMs()
    ) {
        val sx = if (scrollX.isFinite()) scrollX.coerceIn(-1f, 1f) else 0f
        val sy = if (scrollY.isFinite()) scrollY.coerceIn(-1f, 1f) else 0f
        val mag = hypot(sx.toDouble(), sy.toDouble()).toFloat().coerceIn(0f, 1f)
        val deviceId = entityId.toInt()
        val existingSample = latestAnalogSamples[deviceId]
        if (existingSample != null) {
            synchronized(existingSample) {
                existingSample.x = sx
                existingSample.y = sy
                existingSample.magnitude = mag
                existingSample.timestampMs = nowMs
                existingSample.active = true
            }
        } else {
            val created = AnalogStickSample(
                x = sx,
                y = sy,
                magnitude = mag,
                timestampMs = nowMs
            )
            val raced = latestAnalogSamples.putIfAbsent(deviceId, created)
            if (raced != null) {
                synchronized(raced) {
                    raced.x = sx
                    raced.y = sy
                    raced.magnitude = mag
                    raced.timestampMs = nowMs
                    raced.active = true
                }
            }
        }
        val isLeft = entityHandMap[deviceId]
        if (isLeft != null) {
            val dzPercent = deadzonePercentForHand(isLeft)
            if (mag <= 0.01f || (dzPercent in 1..99 && mag <= dzPercent / 100f)) {
                notifyPlaybackStickObservedNeutral(isLeft)
            }
        }
    }

    fun clearAnalogScrollSample(entityId: Long) {
        val sample = latestAnalogSamples[entityId.toInt()] ?: return
        synchronized(sample) {
            sample.active = false
        }
    }

    /**
     * Activity 销毁 / 空间会话关闭时清理实体句柄映射、模拟样本与播放态守卫，防止跨会话残留过期实体 ID。
     */
    fun resetSessionState() {
        entityHandMap.clear()
        latestAnalogSamples.clear()
        resetPlaybackGuards(checkStuckOnEntry = false)
    }

    /**
     * 当模拟摇杆路径观测到该手摇杆处于归中/死区内状态时，立即清除入场卡死检测（`needsEntryCheck`）
     * 与卡死屏蔽（`stuckUntilNeutral`），防止随后射线离开视频面板回退至数字路径时误吞首次正常推杆。
     */
    fun notifyPlaybackStickObservedNeutral(isLeftHand: Boolean) {
        synchronized(this) {
            val guard = if (isLeftHand) leftPlaybackGuard else rightPlaybackGuard
            if (guard.needsEntryCheck || guard.stuckUntilNeutral) {
                guard.lastRawMask = 0
                guard.activeSinceMs = 0L
                guard.stuckUntilNeutral = false
                guard.needsEntryCheck = false
            }
        }
    }

    /**
     * 读取指定手柄实体最近一帧的连续模拟摇杆向量（`x`: 右正左负, `y`: 上正下负，范围 `-1..+1`）；
     * 超出 [ttlMs] 未刷新时返回 `null`，由调用方无缝回退至数字方向位。
     */
    fun readFreshAnalogStick(
        entityId: Long,
        nowMs: Long = monotonicNowMs(),
        ttlMs: Long = PLAYBACK_ANALOG_TTL_MS
    ): AnalogStickSample? {
        val sample = latestAnalogSamples[entityId.toInt()] ?: return null
        val isFresh = synchronized(sample) {
            sample.active && (nowMs - sample.timestampMs) in 0L..ttlMs
        }
        return if (isFresh) sample else null
    }

    private fun readFreshSampleMagnitude(
        deviceId: Int,
        nowMs: Long,
        ttlMs: Long
    ): Float {
        val sample = latestAnalogSamples[deviceId] ?: return -1f
        return synchronized(sample) {
            if (sample.active && (nowMs - sample.timestampMs) in 0L..ttlMs) {
                sample.magnitude
            } else {
                -1f
            }
        }
    }

    fun isHandAntiDriftActive(isLeftHand: Boolean): Boolean {
        val cfg = config
        return if (isLeftHand) {
            cfg.leftEnabled && cfg.leftDeadzonePercent > 0
        } else {
            cfg.rightEnabled && cfg.rightDeadzonePercent > 0
        }
    }

    fun deadzonePercentForHand(isLeftHand: Boolean): Int {
        val cfg = config
        return if (isLeftHand) {
            if (cfg.leftEnabled) cfg.leftDeadzonePercent.coerceIn(0, 100) else 0
        } else {
            if (cfg.rightEnabled) cfg.rightDeadzonePercent.coerceIn(0, 100) else 0
        }
    }

    /**
     * 对 Android 窗口 `MotionEvent.ACTION_SCROLL` 进行按左右手隔离的抗漂移死区过滤与线性重映射。
     */
    fun filterPanelScroll(
        deviceId: Int,
        rawH: Float,
        rawV: Float,
        nowMs: Long = monotonicNowMs()
    ): Pair<Float, Float> {
        val cfg = config
        if (!cfg.leftEnabled && !cfg.rightEnabled) return rawH to rawV

        val isLeft = entityHandMap[deviceId] ?: return rawH to rawV
        val deadzonePercent = deadzonePercentForHand(isLeft)
        if (deadzonePercent <= 0) return rawH to rawV
        if (deadzonePercent >= 100) return 0f to 0f

        val deadzone = deadzonePercent / 100f
        val sampleMag = readFreshSampleMagnitude(deviceId, nowMs, ANALOG_SAMPLE_TTL_MS)
        val mag = if (sampleMag >= 0f) {
            sampleMag
        } else {
            val rawMag = hypot(rawH.toDouble(), rawV.toDouble()).toFloat()
            (rawMag / NOMINAL_FULL_SCROLL_DELTA).coerceIn(0f, 1f)
        }

        if (mag <= deadzone) {
            return 0f to 0f
        }
        val remappedMag = ((mag - deadzone) / (1f - deadzone)).coerceIn(0f, 1f)
        val scale = (remappedMag / mag).coerceIn(0f, 1f)
        return (rawH * scale) to (rawV * scale)
    }

    /**
     * 零分配版本：将按左右手隔离抗漂移过滤后的 `(h, v)` 写入调用方复用的 `outAxes`（长度 >= 2）。
     */
    internal fun filterPanelScrollInto(
        deviceId: Int,
        rawH: Float,
        rawV: Float,
        nowMs: Long = monotonicNowMs(),
        outAxes: FloatArray
    ) {
        val cfg = config
        if (!cfg.leftEnabled && !cfg.rightEnabled) {
            outAxes[0] = rawH
            outAxes[1] = rawV
            return
        }

        val isLeft = entityHandMap[deviceId]
        if (isLeft == null) {
            outAxes[0] = rawH
            outAxes[1] = rawV
            return
        }
        val deadzonePercent = deadzonePercentForHand(isLeft)
        if (deadzonePercent <= 0) {
            outAxes[0] = rawH
            outAxes[1] = rawV
            return
        }
        if (deadzonePercent >= 100) {
            outAxes[0] = 0f
            outAxes[1] = 0f
            return
        }

        val deadzone = deadzonePercent / 100f
        val sampleMag = readFreshSampleMagnitude(deviceId, nowMs, ANALOG_SAMPLE_TTL_MS)
        val mag = if (sampleMag >= 0f) {
            sampleMag
        } else {
            val rawMag = hypot(rawH.toDouble(), rawV.toDouble()).toFloat()
            (rawMag / NOMINAL_FULL_SCROLL_DELTA).coerceIn(0f, 1f)
        }

        if (mag <= deadzone) {
            outAxes[0] = 0f
            outAxes[1] = 0f
            return
        }
        val remappedMag = ((mag - deadzone) / (1f - deadzone)).coerceIn(0f, 1f)
        val scale = (remappedMag / mag).coerceIn(0f, 1f)
        outAxes[0] = rawH * scale
        outAxes[1] = rawV * scale
    }

    /**
     * 供 `ComposeViewPanelRegistration` 面板（左导航栏、播控抽屉）在 `PointerEventPass.Initial`
     * 拦截处于防漂移死区内的滚动事件。
     */
    fun shouldSuppressComposeScroll(
        hoveredEntityIds: Collection<Long>,
        deltaX: Float,
        deltaY: Float,
        nowMs: Long = monotonicNowMs()
    ): Boolean {
        val cfg = config
        if (!cfg.leftEnabled && !cfg.rightEnabled) return false
        if (hoveredEntityIds.isEmpty()) return false

        var anyEvaluated = false
        var allSuppressed = true
        for (entityId in hoveredEntityIds) {
            val isLeft = entityHandMap[entityId.toInt()] ?: continue
            anyEvaluated = true
            val deadzonePercent = deadzonePercentForHand(isLeft)
            if (deadzonePercent <= 0) {
                allSuppressed = false
                continue
            }
            if (deadzonePercent >= 100) {
                continue
            }
            val sampleMag = readFreshSampleMagnitude(entityId.toInt(), nowMs, ANALOG_SAMPLE_TTL_MS)
            val mag = if (sampleMag >= 0f) {
                sampleMag
            } else {
                val rawMag = hypot(deltaX.toDouble(), deltaY.toDouble()).toFloat()
                (rawMag / NOMINAL_FULL_SCROLL_DELTA).coerceIn(0f, 1f)
            }
            if (mag > deadzonePercent / 100f) {
                allSuppressed = false
            }
        }
        return anyEvaluated && allSuppressed
    }

    /**
     * 点击触发期间（ACTION_DOWN -> ACTION_MOVE）吸收防漂移手柄的微小光线手抖，
     * 避免轻抖误判为拖拽取消点击；不影响正常射线瞄准与点击。
     */
    fun clickJitterTolerancePx(deviceId: Int, baseTouchSlopPx: Float): Float {
        val isLeft = entityHandMap[deviceId] ?: return baseTouchSlopPx
        val dz = deadzonePercentForHand(isLeft)
        if (dz <= 0) return baseTouchSlopPx
        return baseTouchSlopPx * (1f + (dz / 100f) * 1.4f)
    }

    /**
     * 播放状态切换时重置播放态防漂移守卫，自动识别进入播放时已持续偏斜卡死的漂移摇杆。
     */
    fun resetPlaybackGuards(checkStuckOnEntry: Boolean = true) {
        synchronized(this) {
            leftPlaybackGuard.reset(checkStuckOnEntry)
            rightPlaybackGuard.reset(checkStuckOnEntry)
        }
    }

    /**
     * 过滤播放态单只手柄的摇杆方向位掩码（`DIR_LEFT/RIGHT/UP/DOWN`）。
     * - 未开启或比例为 0%：原样透传；
     * - 100%：彻底屏蔽该手摇杆位移（该手扳机、侧键、A/B/X/Y、射线点击 100% 正常可用）；
     * - 1%–99%：优先比对精确模拟幅值；无模拟样本时通过比例化短抖动确认窗口与入场卡死守卫滤除漂移噪声。
     */
    fun filterPlaybackStickMask(
        isLeftHand: Boolean,
        entityId: Long,
        rawDirMask: Int,
        nowMs: Long = monotonicNowMs()
    ): Int {
        val deadzonePercent = deadzonePercentForHand(isLeftHand)
        if (deadzonePercent <= 0) return rawDirMask
        if (deadzonePercent >= 100) return 0

        synchronized(this) {
            val guard = if (isLeftHand) leftPlaybackGuard else rightPlaybackGuard

            if (rawDirMask == 0) {
                guard.lastRawMask = 0
                guard.activeSinceMs = 0L
                guard.stuckUntilNeutral = false
                guard.needsEntryCheck = false
                return 0
            }

            if (guard.needsEntryCheck) {
                guard.needsEntryCheck = false
                // 进入播放瞬间该已启用防漂移的手柄摇杆就处于偏斜状态 -> 判定为静止漂移，归中前持续屏蔽
                guard.stuckUntilNeutral = true
                guard.lastRawMask = rawDirMask
                return 0
            }

            if (guard.stuckUntilNeutral) {
                return 0
            }

            // 若有近期模拟摇杆幅值样本，直接用精确死区比值裁决
            val sampleMag = readFreshSampleMagnitude(entityId.toInt(), nowMs, ANALOG_SAMPLE_TTL_MS)
            if (sampleMag >= 0f && sampleMag <= deadzonePercent / 100f) {
                guard.lastRawMask = 0
                guard.activeSinceMs = 0L
                return 0
            }

            // 按屏蔽比例动态计算短抖动确认窗口（25ms .. 280ms），有效过滤瞬时微小漂移毛刺
            val confirmMs = (deadzonePercent * 2.8f).toLong().coerceIn(25L, 280L)
            if (guard.lastRawMask != rawDirMask) {
                guard.lastRawMask = rawDirMask
                guard.activeSinceMs = nowMs
                return 0
            }
            return if (nowMs - guard.activeSinceMs >= confirmMs) {
                rawDirMask
            } else {
                0
            }
        }
    }
}
