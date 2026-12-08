package com.spatialmedia.spatial

import org.junit.Assert.assertEquals
import org.junit.Test

class ThumbstickScrollAxisFilterTest {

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
}
