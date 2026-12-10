package com.spatialmedia.player

import com.spatialmedia.domain.StereoLayout
import com.spatialmedia.domain.VideoFormatSpec
import com.spatialmedia.domain.VideoProjection
import org.junit.Assert.assertEquals
import org.junit.Test

class VideoProjectionDetectorTest {

    private val default2D = VideoFormatSpec(VideoProjection.CURVED_2D, StereoLayout.MONO)
    private val flat3DSbs = VideoFormatSpec(VideoProjection.FLAT_2D, StereoLayout.SIDE_BY_SIDE)
    private val flat3DTb = VideoFormatSpec(VideoProjection.FLAT_2D, StereoLayout.TOP_BOTTOM)
    private val vr180Sbs = VideoFormatSpec(VideoProjection.VR180, StereoLayout.SIDE_BY_SIDE)
    private val vr180Tb = VideoFormatSpec(VideoProjection.VR180, StereoLayout.TOP_BOTTOM)
    private val vr360Mono = VideoFormatSpec(VideoProjection.VR360, StereoLayout.MONO)
    private val vr360Sbs = VideoFormatSpec(VideoProjection.VR360, StereoLayout.SIDE_BY_SIDE)
    private val vr360Tb = VideoFormatSpec(VideoProjection.VR360, StereoLayout.TOP_BOTTOM)

    @Test
    fun `null blank and normal 2D titles return default curved 2D mono`() {
        assertEquals(default2D, VideoProjectionDetector.detect(null))
        assertEquals(default2D, VideoProjectionDetector.detect(""))
        assertEquals(default2D, VideoProjectionDetector.detect("   "))
        assertEquals(default2D, VideoProjectionDetector.detect("Interstellar (2014).mkv"))
        assertEquals(default2D, VideoProjectionDetector.detect("/movies/Blade Runner 2049.mkv"))
    }

    @Test
    fun `resolutions years and ordinary numbers do not false-positive as VR or 3D`() {
        val normalTitles = listOf(
            "Dune.Part.Two.2024.2160p.WEB-DL.H265.mkv",
            "Inception.2010.1080p.BluRay.x264.mkv",
            "Documentary.Year.1800.1080p.mp4",
            "Podcast.3600kbps.360p.mp4",
            "180 Degrees South (2010).mkv",
            "Show.E01.SBS.1080p.WEB-DL.mkv",
            "Backup_1TB_Archive.mp4",
            "YouTube_Highlights_2024.mp4"
        )

        for (title in normalTitles) {
            assertEquals("Expected default 2D for: $title", default2D, VideoProjectionDetector.detect(title))
        }
    }

    @Test
    fun `detects VR180 side-by-side variants`() {
        val samples = listOf(
            "Sample_180_180x180_3dh.mp4",
            "Beach_180_SBS.mp4",
            "Concert_180x180.mkv",
            "Tokyo_Walk_VR180.mp4",
            "VR180_Tour_Outdoors.mp4",
            "Clip_180_LR.mp4",
            "Clip_180_3dh.mp4",
            "/vr/VR180/Sunset_Demo.mp4",
            "demo_vr180_sbs.strm"
        )

        for (sample in samples) {
            assertEquals("Expected VR180 SBS for: $sample", vr180Sbs, VideoProjectionDetector.detect(sample))
        }
    }

    @Test
    fun `detects extended VR180 SBS conventions including fisheye 3dh folder and catalog codes`() {
        val samples = listOf(
            "Studio_LR_180.mp4",
            "Studio_SBS_180.mp4",
            "Clip_3DH_180.mp4",
            "Clip_F180_LR.mp4",
            "Clip_180F_SBS.mp4",
            "Demo_FISHEYE190_LR.mp4",
            "Demo_MKX200.mp4",
            "Canon_RF52_Tour.mp4",
            "Clip_3DH.mp4",
            "SAVR-001.mp4",
            "DSVR00123.mkv",
            "风景180度左右.mp4",
            "/VR/Ocean_SBS.mp4",
            "/VR视频/Dance_LR.mp4",
            "Showcase_8K_VR_SBS.mp4"
        )

        for (sample in samples) {
            assertEquals("Expected VR180 SBS for: $sample", vr180Sbs, VideoProjectionDetector.detect(sample))
        }
    }

    @Test
    fun `soft VR folder hint preserves 2D default while signaling L2`() {
        val match = VideoProjectionDetector.detectDetailed("/VR/Untitled_Clip_01.mp4")
        assertEquals(default2D, match.format)
        assertEquals(false, match.explicitMatch)
        assertEquals(true, match.hasSoftVrHint)

        val normalMovie = VideoProjectionDetector.detectDetailed("/Movies/Driver_2024_4K.mkv")
        assertEquals(default2D, normalMovie.format)
        assertEquals(false, normalMovie.explicitMatch)
        assertEquals(false, normalMovie.hasSoftVrHint)
    }

    @Test
    fun `detects VR180 top-bottom variants`() {
        val samples = listOf(
            "Clip_180_TB.mp4",
            "Clip_180_OU.mp4",
            "Clip_180_3dv.mp4",
            "VR180_Park_TB.mp4",
            "VR180_Park_OU.mp4",
            "VR180_Park_TAB.mp4",
            "VR180.4K.3DV.mkv"
        )

        for (sample in samples) {
            assertEquals("Expected VR180 TB for: $sample", vr180Tb, VideoProjectionDetector.detect(sample))
        }
    }

    @Test
    fun `detects VR360 mono side-by-side and top-bottom variants`() {
        val monoSamples = listOf(
            "Space_360.mp4",
            "Space_VR360.mp4",
            "Space_360DEG.mp4",
            "/media/VR360/Aurora.mkv"
        )
        for (sample in monoSamples) {
            assertEquals("Expected VR360 MONO for: $sample", vr360Mono, VideoProjectionDetector.detect(sample))
        }

        val sbsSamples = listOf(
            "Space_360_SBS.mp4",
            "Space_360_LR.mp4",
            "Space_360_3dh.mp4",
            "VR360_4K_SBS.mkv"
        )
        for (sample in sbsSamples) {
            assertEquals("Expected VR360 SBS for: $sample", vr360Sbs, VideoProjectionDetector.detect(sample))
        }

        val tbSamples = listOf(
            "Space_360_TB.mp4",
            "Space_360_OU.mp4",
            "Space_360_3dv.mp4",
            "VR360_4K_OU.mkv"
        )
        for (sample in tbSamples) {
            assertEquals("Expected VR360 TB for: $sample", vr360Tb, VideoProjectionDetector.detect(sample))
        }
    }

    @Test
    fun `detects flat 3D side-by-side variants`() {
        val samples = listOf(
            "Avatar.2009.3D.SBS.1080p.mkv",
            "Avatar.3D-SBS.mkv",
            "Avatar.3D_SBS.mkv",
            "Avatar.3DSBS.mkv",
            "Avatar.HSBS.1080p.mkv",
            "Avatar.FSBS.mkv",
            "Avatar.Half-SBS.mkv",
            "Avatar.Half_SBS.mkv",
            "Avatar_LR.mp4",
            "Avatar.LR.mkv",
            "Avatar-LR"
        )

        for (sample in samples) {
            assertEquals("Expected 3D SBS for: $sample", flat3DSbs, VideoProjectionDetector.detect(sample))
        }
    }

    @Test
    fun `detects flat 3D top-bottom variants`() {
        val samples = listOf(
            "Gravity.2013.3D.TAB.1080p.mkv",
            "Gravity.3D-TB.mkv",
            "Gravity.3D_TB.mkv",
            "Gravity.HTAB.mkv",
            "Gravity.Half-OU.mkv",
            "Gravity.Half_OU.mkv",
            "Gravity_OU.mp4",
            "Gravity.TB.mkv",
            "Gravity-TB"
        )

        for (sample in samples) {
            assertEquals("Expected 3D TB for: $sample", flat3DTb, VideoProjectionDetector.detect(sample))
        }
    }

    @Test
    fun `180 followed by words starting with ou or lr do not false-positive as VR180`() {
        assertEquals(default2D, VideoProjectionDetector.detect("180 Outlaw.mp4"))
        assertEquals(default2D, VideoProjectionDetector.detect("180 LRU Cache Explained.mkv"))
        assertEquals(default2D, VideoProjectionDetector.detect("Highway 180 Outback Tour.mp4"))
    }

    @Test
    fun `everyday Chinese words containing shangxia do not false-positive as top-bottom while explicit stereo tags match`() {
        // Everyday phrases must NOT flip VR180 SBS / VR360 Mono / soft-VR 2D into TOP_BOTTOM
        assertEquals(vr180Sbs, VideoProjectionDetector.detect("VR180_上下班日常.mp4"))
        assertEquals(vr180Sbs, VideoProjectionDetector.detect("VR180_上下车体验.mp4"))
        assertEquals(vr180Sbs, VideoProjectionDetector.detect("VR180_上下文分析.mp4"))
        assertEquals(vr180Sbs, VideoProjectionDetector.detect("VR180_上下游风景.mp4"))
        assertEquals(vr360Mono, VideoProjectionDetector.detect("VR360_上下班通勤.mp4"))

        val softMatch = VideoProjectionDetector.detectDetailed("/VR/上下班通勤.mp4")
        assertEquals(default2D, softMatch.format)
        assertEquals(false, softMatch.explicitMatch)
        assertEquals(true, softMatch.hasSoftVrHint)

        // Explicit standalone and compound Chinese TB cues must still detect TOP_BOTTOM
        val explicitTbSamples = listOf(
            "VR180_上下.mp4",
            "VR180_上下3D.mp4",
            "VR180_上下分屏.mp4",
            "VR180_上下立体.mp4",
            "VR180_上下格式.mp4",
            "风景180度上下.mp4"
        )
        for (sample in explicitTbSamples) {
            assertEquals("Expected VR180 TB for: $sample", vr180Tb, VideoProjectionDetector.detect(sample))
        }
    }
}
