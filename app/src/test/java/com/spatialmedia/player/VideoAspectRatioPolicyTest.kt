package com.spatialmedia.player

import com.spatialmedia.domain.StereoLayout
import com.spatialmedia.domain.VideoAspectOverride
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class VideoAspectRatioPolicyTest {

    @Test
    fun `standard 16 by 9 and invalid sizes compute expected display aspect ratio`() {
        assertEquals(
            16f / 9f,
            VideoAspectRatioCalculator.computeDisplayAspectRatio(1920, 1080),
            1e-4f
        )
        assertEquals(
            16f / 9f,
            VideoAspectRatioCalculator.computeDisplayAspectRatio(3840, 2160),
            1e-4f
        )
        assertEquals(
            DEFAULT_VIDEO_ASPECT_RATIO,
            VideoAspectRatioCalculator.computeDisplayAspectRatio(0, 0),
            1e-4f
        )
        assertEquals(
            DEFAULT_VIDEO_ASPECT_RATIO,
            VideoAspectRatioCalculator.computeDisplayAspectRatio(-1920, 1080),
            1e-4f
        )
        assertEquals(
            DEFAULT_VIDEO_ASPECT_RATIO,
            VideoAspectRatioCalculator.computeDisplayAspectRatio(1920, 0),
            1e-4f
        )
    }

    @Test
    fun `portrait 9 by 16 videos preserve vertical aspect ratio`() {
        val ar1080 = VideoAspectRatioCalculator.computeDisplayAspectRatio(1080, 1920)
        assertEquals(9f / 16f, ar1080, 1e-4f)

        val ar720 = VideoAspectRatioCalculator.computeDisplayAspectRatio(720, 1280)
        assertEquals(9f / 16f, ar720, 1e-4f)
    }

    @Test
    fun `90 and 270 degree unapplied rotations swap dimensions into portrait`() {
        val rot90 = VideoAspectRatioCalculator.computeDisplayAspectRatio(
            width = 1920,
            height = 1080,
            unappliedRotationDegrees = 90
        )
        assertEquals(9f / 16f, rot90, 1e-4f)

        val rot270 = VideoAspectRatioCalculator.computeDisplayAspectRatio(
            width = 1920,
            height = 1080,
            unappliedRotationDegrees = 270
        )
        assertEquals(9f / 16f, rot270, 1e-4f)

        val rotNeg90 = VideoAspectRatioCalculator.computeDisplayAspectRatio(
            width = 1920,
            height = 1080,
            unappliedRotationDegrees = -90
        )
        assertEquals(9f / 16f, rotNeg90, 1e-4f)

        val rot180 = VideoAspectRatioCalculator.computeDisplayAspectRatio(
            width = 1920,
            height = 1080,
            unappliedRotationDegrees = 180
        )
        assertEquals(16f / 9f, rot180, 1e-4f)
    }

    @Test
    fun `ultrawide 21 by 9 and 2_39 cinemascope and classic 4 by 3 compute accurately`() {
        assertEquals(
            2560f / 1080f,
            VideoAspectRatioCalculator.computeDisplayAspectRatio(2560, 1080),
            1e-4f
        )
        assertEquals(
            3840f / 1608f,
            VideoAspectRatioCalculator.computeDisplayAspectRatio(3840, 1608),
            1e-4f
        )
        assertEquals(
            2.39f,
            VideoAspectRatioCalculator.computeDisplayAspectRatio(2390, 1000),
            1e-4f
        )
        assertEquals(
            4f / 3f,
            VideoAspectRatioCalculator.computeDisplayAspectRatio(1440, 1080),
            1e-4f
        )
        assertEquals(
            4f / 3f,
            VideoAspectRatioCalculator.computeDisplayAspectRatio(640, 480),
            1e-4f
        )
    }

    @Test
    fun `anamorphic sample aspect ratio multiplies width correctly and ignores invalid SAR`() {
        // 1440x1080 HDV with SAR 4:3 -> 16:9 display
        val hdvAr = VideoAspectRatioCalculator.computeDisplayAspectRatio(
            width = 1440,
            height = 1080,
            pixelWidthHeightRatio = 4f / 3f
        )
        assertEquals(16f / 9f, hdvAr, 1e-4f)

        // 720x480 NTSC widescreen DVD with SAR 32:27 -> 16:9 display
        val dvdAr = VideoAspectRatioCalculator.computeDisplayAspectRatio(
            width = 720,
            height = 480,
            pixelWidthHeightRatio = 32f / 27f
        )
        assertEquals(16f / 9f, dvdAr, 1e-4f)

        // Invalid SAR values fall back to 1.0f
        for (badSar in listOf(0f, -1.5f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertEquals(
                4f / 3f,
                VideoAspectRatioCalculator.computeDisplayAspectRatio(
                    width = 1440,
                    height = 1080,
                    pixelWidthHeightRatio = badSar
                ),
                1e-4f
            )
        }
    }

    @Test
    fun `3D full-SBS halves wide aspect ratio while half-SBS preserves display aspect ratio`() {
        // Full-SBS 3840x1080 (rawAr=3.556 >= 2.8) -> per-eye 16:9
        val fullSbs16x9 = VideoAspectRatioCalculator.computeDisplayAspectRatio(
            width = 3840,
            height = 1080,
            stereoLayout = StereoLayout.SIDE_BY_SIDE
        )
        assertEquals(16f / 9f, fullSbs16x9, 1e-4f)

        // Full-SBS 21:9 5120x1080 (rawAr=4.74 >= 2.8) -> per-eye 2.37:1
        val fullSbsUltra = VideoAspectRatioCalculator.computeDisplayAspectRatio(
            width = 5120,
            height = 1080,
            stereoLayout = StereoLayout.SIDE_BY_SIDE
        )
        assertEquals(2560f / 1080f, fullSbsUltra, 1e-4f)

        // Half-SBS 1920x1080 (rawAr=1.778 < 2.8) -> stays 16:9
        val halfSbs16x9 = VideoAspectRatioCalculator.computeDisplayAspectRatio(
            width = 1920,
            height = 1080,
            stereoLayout = StereoLayout.SIDE_BY_SIDE
        )
        assertEquals(16f / 9f, halfSbs16x9, 1e-4f)

        // Half-SBS scope 1920x804 (rawAr=2.388 < 2.8) -> stays 2.388
        val halfSbsScope = VideoAspectRatioCalculator.computeDisplayAspectRatio(
            width = 1920,
            height = 804,
            stereoLayout = StereoLayout.SIDE_BY_SIDE
        )
        assertEquals(1920f / 804f, halfSbsScope, 1e-4f)
    }

    @Test
    fun `3D full-TB doubles stacked aspect ratio while half-TB preserves display aspect ratio`() {
        // Full-TB 1920x2160 (rawAr=0.889 <= 1.25) -> per-eye 16:9
        val fullTb16x9 = VideoAspectRatioCalculator.computeDisplayAspectRatio(
            width = 1920,
            height = 2160,
            stereoLayout = StereoLayout.TOP_BOTTOM
        )
        assertEquals(16f / 9f, fullTb16x9, 1e-4f)

        // Full-TB scope 1920x1608 (rawAr=1.194 <= 1.25) -> per-eye 2.388
        val fullTbScope = VideoAspectRatioCalculator.computeDisplayAspectRatio(
            width = 1920,
            height = 1608,
            stereoLayout = StereoLayout.TOP_BOTTOM
        )
        assertEquals(1920f / 804f, fullTbScope, 1e-4f)

        // Half-TB 1920x1080 (rawAr=1.778 > 1.25) -> stays 16:9
        val halfTb16x9 = VideoAspectRatioCalculator.computeDisplayAspectRatio(
            width = 1920,
            height = 1080,
            stereoLayout = StereoLayout.TOP_BOTTOM
        )
        assertEquals(16f / 9f, halfTb16x9, 1e-4f)
    }

    @Test
    fun `manual aspect overrides take precedence over raw size and stereo layout`() {
        assertEquals(
            16f / 9f,
            VideoAspectRatioCalculator.computeDisplayAspectRatio(
                width = 1080,
                height = 1920,
                override = VideoAspectOverride.RATIO_16_9
            ),
            1e-4f
        )
        assertEquals(
            21f / 9f,
            VideoAspectRatioCalculator.computeDisplayAspectRatio(
                width = 1920,
                height = 1080,
                override = VideoAspectOverride.RATIO_21_9
            ),
            1e-4f
        )
        assertEquals(
            4f / 3f,
            VideoAspectRatioCalculator.computeDisplayAspectRatio(
                width = 3840,
                height = 1080,
                stereoLayout = StereoLayout.SIDE_BY_SIDE,
                override = VideoAspectOverride.RATIO_4_3
            ),
            1e-4f
        )
        assertEquals(
            9f / 16f,
            VideoAspectRatioCalculator.computeDisplayAspectRatio(
                width = 0,
                height = 0,
                override = VideoAspectOverride.RATIO_9_16
            ),
            1e-4f
        )
    }

    @Test
    fun `extreme aspect ratios clamp safely within 0_35 to 4_0`() {
        assertEquals(
            VideoAspectRatioCalculator.MIN_ASPECT_RATIO,
            VideoAspectRatioCalculator.computeDisplayAspectRatio(100, 1000),
            1e-4f
        )
        assertEquals(
            VideoAspectRatioCalculator.MAX_ASPECT_RATIO,
            VideoAspectRatioCalculator.computeDisplayAspectRatio(8000, 1000),
            1e-4f
        )
    }

    @Test
    fun `computePhysicalVideoDimensions matches target dimensions for 16x9 2_39 and 9x16`() {
        // 16:9 -> 3.00m x 1.6875m
        val (w16x9, h16x9) = VideoAspectRatioCalculator.computePhysicalVideoDimensions(16f / 9f)
        assertEquals(3.00f, w16x9, 1e-4f)
        assertEquals(1.6875f, h16x9, 1e-4f)
        assertEquals(16f / 9f, w16x9 / h16x9, 1e-4f)

        // 2.39:1 -> 3.36m x 1.406m
        val (wUltra, hUltra) = VideoAspectRatioCalculator.computePhysicalVideoDimensions(2.39f)
        assertEquals(3.36f, wUltra, 1e-4f)
        assertEquals(3.36f / 2.39f, hUltra, 1e-4f)
        assertEquals(1.406f, hUltra, 1e-3f)
        assertEquals(2.39f, wUltra / hUltra, 1e-4f)

        // 9:16 portrait -> 1.153m x 2.05m
        val (wPort, hPort) = VideoAspectRatioCalculator.computePhysicalVideoDimensions(9f / 16f)
        assertEquals(2.05f, hPort, 1e-4f)
        assertEquals(2.05f * (9f / 16f), wPort, 1e-4f)
        assertEquals(1.153f, wPort, 1e-3f)
        assertEquals(9f / 16f, wPort / hPort, 1e-4f)
    }

    @Test
    fun `computePhysicalVideoDimensions strictly preserves aspect ratio and respects bounds across all extremes`() {
        val maxW = VideoAspectRatioCalculator.DEFAULT_MAX_WIDTH_M
        val maxH = VideoAspectRatioCalculator.DEFAULT_MAX_HEIGHT_M
        val samples = listOf(
            0.10f,
            0.35f,
            0.50f,
            9f / 16f,
            0.75f,
            1.00f,
            4f / 3f,
            1.50f,
            16f / 9f,
            2.00f,
            21f / 9f,
            2.39f,
            3.00f,
            4.00f,
            9.50f
        )

        for (rawAr in samples) {
            val expectedAr = rawAr.coerceIn(
                VideoAspectRatioCalculator.MIN_ASPECT_RATIO,
                VideoAspectRatioCalculator.MAX_ASPECT_RATIO
            )
            val (w, h) = VideoAspectRatioCalculator.computePhysicalVideoDimensions(rawAr)
            assertTrue("Width must be positive for ar=$rawAr", w > 0f)
            assertTrue("Height must be positive for ar=$rawAr", h > 0f)
            assertTrue("Width $w exceeded max $maxW for ar=$rawAr", w <= maxW + 1e-5f)
            assertTrue("Height $h exceeded max $maxH for ar=$rawAr", h <= maxH + 1e-5f)
            assertTrue(
                "Aspect ratio mismatch for ar=$rawAr: w/h=${w / h} vs expected=$expectedAr",
                abs((w / h) - expectedAr) < 1e-4f
            )
        }

        // Non-finite aspect ratios fall back cleanly to 16:9
        val (nanW, nanH) = VideoAspectRatioCalculator.computePhysicalVideoDimensions(Float.NaN)
        assertEquals(3.00f, nanW, 1e-4f)
        assertEquals(1.6875f, nanH, 1e-4f)

        // Tight custom bounds where both width and height constraints engage
        val (tightW, tightH) = VideoAspectRatioCalculator.computePhysicalVideoDimensions(
            aspectRatio = 2.0f,
            targetAreaM2 = 10f,
            maxWidthM = 2.4f,
            maxHeightM = 1.0f
        )
        assertTrue(tightW <= 2.4f + 1e-5f)
        assertTrue(tightH <= 1.0f + 1e-5f)
        assertEquals(2.0f, tightW / tightH, 1e-4f)
    }

    @Test
    fun `PlayerUiState default fields stay backward compatible`() {
        val defaultState = PlayerUiState()
        assertEquals(0, defaultState.videoWidth)
        assertEquals(0, defaultState.videoHeight)
        assertEquals(DEFAULT_VIDEO_ASPECT_RATIO, defaultState.videoAspectRatio, 1e-4f)
        assertEquals(VideoAspectOverride.AUTO, defaultState.aspectOverride)
    }
}
