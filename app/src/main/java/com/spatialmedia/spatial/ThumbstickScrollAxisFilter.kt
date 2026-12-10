package com.spatialmedia.spatial

import android.view.MotionEvent
import kotlin.math.abs

/**
 * Quest 3 手柄摇杆滚动轴向主导锁（解决 Compose 嵌套横向 `LazyRow` 抢占纵滚事件导致「下滚变横滚」）。
 *
 * 原理（已通过 Meta Spatial SDK 0.15.0 `PanelInputListener` 与 Compose `MouseWheelScrollingLogic` 字节码实证）：
 * - Quest 模拟摇杆在单次 `ACTION_SCROLL` 中同时写入 `AXIS_HSCROLL` 与 `AXIS_VSCROLL`；
 * - 向下轻推摇杆时大拇指天然伴随 5%–25% 横向偏斜，导致悬停处的横向 `LazyRow` 误判 `delta.x != 0`
 *   并调用 `consume()` 吞掉整条事件，致使外层纵向页面完全无法上下滚动；
 * - 本过滤器以尺度无关的轴向比值锁定单一主轴：
 *   - 只要处于上下 ±65.8° 扇区内（`|v| >= |h| * 0.45f`），强制清零 `AXIS_HSCROLL = 0f`，确保纵向浏览 100% 稳定；
 *   - 仅当用户明确向纯左/纯右推动（`|h| > |v| / 0.45f`）时，才清零 `AXIS_VSCROLL = 0f` 驱动横向海报架滑动。
 */
object ThumbstickScrollAxisFilter {

    internal const val AXIS_NOISE_EPSILON = 0.002f
    internal const val VERTICAL_PRIORITY_RATIO = 0.45f

    /** 主界面侧扳机拖拽期间临时屏蔽摇杆滚轮，防止拖拽时上下推摇杆调距误滚动海报墙。 */
    @Volatile
    var suppressScrollForBrowserDrag: Boolean = false

    private class SinglePointerScratch {
        val axes = FloatArray(2)
        val properties = arrayOf(MotionEvent.PointerProperties())
        val coords = arrayOf(MotionEvent.PointerCoords())
    }

    private val singlePointerScratch = object : ThreadLocal<SinglePointerScratch>() {
        override fun initialValue(): SinglePointerScratch = SinglePointerScratch()
    }

    /**
     * 纯 Kotlin 轴向裁剪算法（支持 JVM 单元测试直测，零 Android 依赖）。
     *
     * @return 净化后的 `(filteredHorizontal, filteredVertical)`，二者至多只有一个非零。
     */
    fun filterAxes(horizontal: Float, vertical: Float): Pair<Float, Float> {
        val h = if (horizontal.isFinite() && abs(horizontal) >= AXIS_NOISE_EPSILON) horizontal else 0f
        val v = if (vertical.isFinite() && abs(vertical) >= AXIS_NOISE_EPSILON) vertical else 0f

        if (h == 0f && v == 0f) return 0f to 0f
        if (h == 0f) return 0f to v
        if (v == 0f) return h to 0f

        return if (abs(v) >= abs(h) * VERTICAL_PRIORITY_RATIO) {
            0f to v
        } else {
            h to 0f
        }
    }

    private fun filterAxesInto(horizontal: Float, vertical: Float, outAxes: FloatArray) {
        val h = if (horizontal.isFinite() && abs(horizontal) >= AXIS_NOISE_EPSILON) horizontal else 0f
        val v = if (vertical.isFinite() && abs(vertical) >= AXIS_NOISE_EPSILON) vertical else 0f

        when {
            h == 0f && v == 0f -> {
                outAxes[0] = 0f
                outAxes[1] = 0f
            }
            h == 0f -> {
                outAxes[0] = 0f
                outAxes[1] = v
            }
            v == 0f -> {
                outAxes[0] = h
                outAxes[1] = 0f
            }
            abs(v) >= abs(h) * VERTICAL_PRIORITY_RATIO -> {
                outAxes[0] = 0f
                outAxes[1] = v
            }
            else -> {
                outAxes[0] = h
                outAxes[1] = 0f
            }
        }
    }

    /**
     * 对 Android `ACTION_SCROLL` 事件应用轴向主锁并转发给 [dispatch]。
     * 若原事件非 `ACTION_SCROLL` 或已为纯单轴事件，零分配直接透传；若过滤后双轴均为 0 则吞掉漂移噪声；
     * 单指针斜向摇杆滚动复用线程局部 `PointerProperties`/`PointerCoords` 缓冲实现 90Hz 零堆分配。
     */
    fun dispatchFilteredScroll(
        event: MotionEvent,
        dispatch: (MotionEvent) -> Boolean
    ): Boolean {
        if (event.actionMasked != MotionEvent.ACTION_SCROLL || event.pointerCount <= 0) {
            return dispatch(event)
        }
        if (suppressScrollForBrowserDrag) {
            return true
        }

        val rawH = event.getAxisValue(MotionEvent.AXIS_HSCROLL)
        val rawV = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
        val scratch = singlePointerScratch.get()!!
        val axes = scratch.axes
        ControllerDriftFilter.filterPanelScrollInto(
            deviceId = event.deviceId,
            rawH = rawH,
            rawV = rawV,
            nowMs = ControllerDriftFilter.monotonicNowMs(),
            outAxes = axes
        )
        filterAxesInto(axes[0], axes[1], axes)
        val cleanH = axes[0]
        val cleanV = axes[1]

        if (cleanH == 0f && cleanV == 0f) {
            return true
        }
        if (cleanH == rawH && cleanV == rawV) {
            return dispatch(event)
        }

        val pointerCount = event.pointerCount
        val properties: Array<MotionEvent.PointerProperties>
        val coords: Array<MotionEvent.PointerCoords>
        if (pointerCount == 1) {
            properties = scratch.properties
            coords = scratch.coords
            val prop0 = properties[0]
            prop0.clear()
            event.getPointerProperties(0, prop0)
            val coord0 = coords[0]
            coord0.clear()
            event.getPointerCoords(0, coord0)
            coord0.setAxisValue(MotionEvent.AXIS_HSCROLL, cleanH)
            coord0.setAxisValue(MotionEvent.AXIS_VSCROLL, cleanV)
        } else {
            properties = Array(pointerCount) { idx ->
                MotionEvent.PointerProperties().also { event.getPointerProperties(idx, it) }
            }
            coords = Array(pointerCount) { idx ->
                MotionEvent.PointerCoords().also {
                    event.getPointerCoords(idx, it)
                    if (idx == 0) {
                        it.setAxisValue(MotionEvent.AXIS_HSCROLL, cleanH)
                        it.setAxisValue(MotionEvent.AXIS_VSCROLL, cleanV)
                    }
                }
            }
        }

        val sanitized = MotionEvent.obtain(
            event.downTime,
            event.eventTime,
            event.action,
            pointerCount,
            properties,
            coords,
            event.metaState,
            event.buttonState,
            event.xPrecision,
            event.yPrecision,
            event.deviceId,
            event.edgeFlags,
            event.source,
            event.flags
        )
        return try {
            dispatch(sanitized)
        } finally {
            sanitized.recycle()
        }
    }
}
