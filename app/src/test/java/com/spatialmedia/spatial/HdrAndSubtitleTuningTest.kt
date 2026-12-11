package com.spatialmedia.spatial

import android.media.MediaFormat
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.MimeTypes
import com.spatialmedia.domain.CinemaDisplayConfig
import com.spatialmedia.domain.HdrToneMapMode
import com.spatialmedia.domain.MicroScrubState
import com.spatialmedia.domain.SubtitleTuningConfig
import com.spatialmedia.domain.VideoColorConfig
import com.spatialmedia.domain.VideoProjection
import com.spatialmedia.domain.VoiceSearchPhase
import com.spatialmedia.domain.VoiceSearchUiState
import com.spatialmedia.domain.VrAutofocusConfig
import com.spatialmedia.domain.VrStereoRuntimeSnapshot
import com.spatialmedia.player.DetectedVideoColorInfo
import com.spatialmedia.player.PlayerUiState
import com.spatialmedia.player.VideoAspectRatioCalculator
import com.spatialmedia.player.VideoColorDetector
import com.spatialmedia.ui.state.AppDestination
import com.spatialmedia.ui.state.CinemaUiState
import com.spatialmedia.ui.state.PlayerHudDrawer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HdrAndSubtitleTuningTest {

    @Test
    fun `detects HDR10 PQ BT2020 and preserves native passthrough in MR while upgrading ambient tee`() {
        val hdr10Color = ColorInfo.Builder()
            .setColorSpace(C.COLOR_SPACE_BT2020)
            .setColorRange(C.COLOR_RANGE_LIMITED)
            .setColorTransfer(C.COLOR_TRANSFER_ST2084)
            .setLumaBitdepth(10)
            .setChromaBitdepth(10)
            .build()

        val detected = VideoColorDetector.detect(
            colorInfo = hdr10Color,
            sampleMimeType = MimeTypes.VIDEO_H265,
            codecs = "hvc1.2.4.L153.B0"
        )
        assertTrue(detected.isHdr)
        assertEquals("HDR10", detected.badge)
        assertEquals(C.COLOR_TRANSFER_ST2084, detected.colorTransfer)

        // 透视模式 + 默认参数：保持零拷贝直出原始 OpenXR Surface（100% 原生 HDR）
        assertFalse(
            VideoColorPipelinePolicy.needsGpuVideoTee(
                isAmbient2DActive = false,
                detected = detected,
                userConfig = VideoColorConfig()
            )
        )
        // 只要用户拖动峰值映射或亮度/对比度/饱和度滑块，透视下立即切入 GPU 实时调校
        assertTrue(
            VideoColorPipelinePolicy.needsGpuVideoTee(
                isAmbient2DActive = false,
                detected = detected,
                userConfig = VideoColorConfig(hdrPeakNits = 600f)
            )
        )
        // 氛围模式：必须启用 Tee，且优先协商 10-bit PQ 原生 HDR 输出，同时氛围采色 FBO 走 SDR 色调映射
        assertTrue(
            VideoColorPipelinePolicy.needsGpuVideoTee(
                isAmbient2DActive = true,
                detected = detected,
                userConfig = VideoColorConfig()
            )
        )
        assertEquals(
            VideoColorRenderParams.OUTPUT_NATIVE_PQ,
            VideoColorPipelinePolicy.desiredEglOutputMode(detected, VideoColorConfig())
        )
        val nativeScreenParams = VideoColorPipelinePolicy.resolveRenderParams(
            detected = detected,
            userConfig = VideoColorConfig(),
            activeOutputMode = VideoColorRenderParams.OUTPUT_NATIVE_PQ
        )
        assertEquals(VideoColorRenderParams.OUTPUT_NATIVE_PQ, nativeScreenParams.outputMode)
        assertTrue("Default native PQ pass should be lossless 1:1", nativeScreenParams.bypassColorPipeline)

        val fallbackSdrScreenParams = VideoColorPipelinePolicy.resolveRenderParams(
            detected = detected,
            userConfig = VideoColorConfig(),
            activeOutputMode = VideoColorRenderParams.OUTPUT_SDR_SRGB
        )
        assertEquals(VideoColorRenderParams.TRANSFER_PQ, fallbackSdrScreenParams.transferMode)
        assertTrue(fallbackSdrScreenParams.isBt2020)
        assertFalse(fallbackSdrScreenParams.bypassColorPipeline)

        val ambientParams = VideoColorPipelinePolicy.resolveAmbientSampleParams(detected, VideoColorConfig())
        assertEquals(VideoColorRenderParams.OUTPUT_SDR_SRGB, ambientParams.outputMode)
        assertEquals(VideoColorRenderParams.TRANSFER_PQ, ambientParams.transferMode)
        assertTrue(ambientParams.isBt2020)
        assertFalse("Ambient FBO must always tone-map HDR to Rec.709 sRGB", ambientParams.bypassColorPipeline)
    }

    @Test
    fun `parses MediaCodec output MediaFormat and Android DataSpace for container-less HDR streams`() {
        // 模拟 MKV 容器未写入 ColorInfo，仅由 MediaCodec 解码 HEVC VUI 上报 HDR10
        val fromCodec = VideoColorDetector.fromMediaFormatValues(
            colorTransfer = MediaFormat.COLOR_TRANSFER_ST2084,
            colorStandard = MediaFormat.COLOR_STANDARD_BT2020,
            colorRange = MediaFormat.COLOR_RANGE_LIMITED
        )
        assertNotNull(fromCodec)
        assertTrue(fromCodec!!.isHdr)
        assertEquals("HDR10", fromCodec.badge)
        assertEquals(C.COLOR_TRANSFER_ST2084, fromCodec.colorTransfer)
        assertEquals(C.COLOR_SPACE_BT2020, fromCodec.colorSpace)

        // 模拟 SurfaceTexture.getDataSpace() 返回 DATASPACE_BT2020_PQ (163971072) 与 DATASPACE_BT2020_HLG (168165376)
        val pqDs = VideoColorDetector.DS_STANDARD_BT2020 or
            VideoColorDetector.DS_TRANSFER_ST2084 or
            VideoColorDetector.DS_RANGE_LIMITED
        val parsedPq = VideoColorDetector.fromAndroidDataSpace(pqDs)
        assertNotNull(parsedPq)
        assertTrue(parsedPq!!.isHdr)
        assertEquals("HDR10", parsedPq.badge)

        val hlgDs = VideoColorDetector.DS_STANDARD_BT2020 or
            VideoColorDetector.DS_TRANSFER_HLG or
            VideoColorDetector.DS_RANGE_LIMITED
        val parsedHlg = VideoColorDetector.fromAndroidDataSpace(hlgDs)
        assertNotNull(parsedHlg)
        assertTrue(parsedHlg!!.isHdr)
        assertEquals("HLG", parsedHlg.badge)
        assertEquals(
            VideoColorRenderParams.OUTPUT_NATIVE_HLG,
            VideoColorPipelinePolicy.desiredEglOutputMode(parsedHlg, VideoColorConfig())
        )

        // 融合测试：容器缺省 SDR + 帧级 DataSpace 检出 HDR10 -> 合并结果必须为 HDR10
        val merged = VideoColorDetector.merge(DetectedVideoColorInfo(), parsedPq)
        assertTrue(merged.isHdr)
        assertEquals("HDR10", merged.badge)
        assertEquals(C.COLOR_TRANSFER_ST2084, merged.colorTransfer)
    }

    @Test
    fun `detects HLG BT2020 and Dolby Vision accurately`() {
        val hlgColor = ColorInfo.Builder()
            .setColorSpace(C.COLOR_SPACE_BT2020)
            .setColorTransfer(C.COLOR_TRANSFER_HLG)
            .setLumaBitdepth(10)
            .build()
        val hlg = VideoColorDetector.detect(hlgColor, MimeTypes.VIDEO_H265, "hev1")
        assertTrue(hlg.isHdr)
        assertEquals("HLG", hlg.badge)
        assertEquals(
            VideoColorRenderParams.TRANSFER_HLG,
            VideoColorPipelinePolicy.resolveRenderParams(hlg, VideoColorConfig()).transferMode
        )

        val dv = VideoColorDetector.detect(null, MimeTypes.VIDEO_DOLBY_VISION, "dvhe.08.06")
        assertTrue(dv.isHdr)
        assertTrue(dv.isDolbyVision)
        assertFalse(dv.isHardwareToneMapped)
        assertEquals("Dolby Vision", dv.badge)
        assertEquals(
            VideoColorRenderParams.TRANSFER_PQ,
            VideoColorPipelinePolicy.resolveRenderParams(dv, VideoColorConfig()).transferMode
        )

        // 当 Quest 3 硬件杜比视界解码器 c2.dolby.decoder.hevc 接管后，片内 DM 4.0 已映射为 Rec.709 SDR，
        // 必须避免二次 PQ/BT.2020 拉伸导致局部过饱和
        assertTrue(VideoColorDetector.isDolbyVisionHardwareDecoder("c2.dolby.decoder.hevc"))
        assertFalse(VideoColorDetector.isDolbyVisionHardwareDecoder("c2.qti.hevc.decoder"))
        val hwDv = VideoColorDetector.withHardwareToneMapped(dv, true)
        assertTrue(hwDv.isHardwareToneMapped)
        assertEquals("Dolby Vision · 硬件映射", hwDv.badge)
        assertEquals(
            VideoColorRenderParams.OUTPUT_SDR_SRGB,
            VideoColorPipelinePolicy.desiredEglOutputMode(hwDv, VideoColorConfig())
        )
        val hwScreenParams = VideoColorPipelinePolicy.resolveRenderParams(hwDv, VideoColorConfig())
        assertEquals(VideoColorRenderParams.TRANSFER_SDR, hwScreenParams.transferMode)
        assertFalse(hwScreenParams.isBt2020)
        assertTrue(hwScreenParams.bypassColorPipeline)
        val hwAmbientParams = VideoColorPipelinePolicy.resolveAmbientSampleParams(
            hwDv,
            VideoColorConfig(hdrMode = HdrToneMapMode.FORCE_PQ)
        )
        assertEquals(VideoColorRenderParams.TRANSFER_SDR, hwAmbientParams.transferMode)
        assertFalse(hwAmbientParams.isBt2020)
        assertTrue(hwAmbientParams.bypassColorPipeline)
    }

    @Test
    fun `10-bit BT709 SDR anime stays SDR and bypasses GPU tee outside ambient mode`() {
        val anime10BitSdr = ColorInfo.Builder()
            .setColorSpace(C.COLOR_SPACE_BT709)
            .setColorRange(C.COLOR_RANGE_LIMITED)
            .setColorTransfer(C.COLOR_TRANSFER_SDR)
            .setLumaBitdepth(10)
            .setChromaBitdepth(10)
            .build()

        val detected = VideoColorDetector.detect(anime10BitSdr, MimeTypes.VIDEO_H265, "hev1.2.4.L150")
        assertFalse("10-bit BT.709 SDR must not be misclassified as HDR", detected.isHdr)
        assertEquals("10-bit SDR", detected.badge)

        val defaultParams = VideoColorPipelinePolicy.resolveRenderParams(detected, VideoColorConfig())
        assertTrue(defaultParams.bypassColorPipeline)
        assertFalse(
            VideoColorPipelinePolicy.needsGpuVideoTee(
                isAmbient2DActive = false,
                detected = detected,
                userConfig = VideoColorConfig()
            )
        )

        // Enabling VR_AMBIENT or custom grading activates the GPU tee cleanly
        assertTrue(
            VideoColorPipelinePolicy.needsGpuVideoTee(
                isAmbient2DActive = true,
                detected = detected,
                userConfig = VideoColorConfig()
            )
        )
        assertTrue(
            VideoColorPipelinePolicy.needsGpuVideoTee(
                isAmbient2DActive = false,
                detected = detected,
                userConfig = VideoColorConfig(saturation = 1.15f)
            )
        )
    }

    @Test
    fun `HDR mode OFF disables tone mapping while FORCE_PQ enables it on SDR streams`() {
        val hdr10 = VideoColorDetector.detect(
            ColorInfo.Builder()
                .setColorSpace(C.COLOR_SPACE_BT2020)
                .setColorTransfer(C.COLOR_TRANSFER_ST2084)
                .build(),
            MimeTypes.VIDEO_H265,
            null
        )
        val offParams = VideoColorPipelinePolicy.resolveRenderParams(
            hdr10,
            VideoColorConfig(hdrMode = HdrToneMapMode.OFF)
        )
        assertEquals(VideoColorRenderParams.TRANSFER_SDR, offParams.transferMode)
        assertFalse(offParams.isBt2020)
        assertTrue(offParams.bypassColorPipeline)

        // Even when screen HDR mode is OFF, ambient FBO still tone-maps detected HDR to keep ambient colors accurate
        val ambientWithOff = VideoColorPipelinePolicy.resolveAmbientSampleParams(
            hdr10,
            VideoColorConfig(hdrMode = HdrToneMapMode.OFF)
        )
        assertEquals(VideoColorRenderParams.TRANSFER_PQ, ambientWithOff.transferMode)
        assertFalse(ambientWithOff.bypassColorPipeline)

        val sdr = VideoColorDetector.detect(null, MimeTypes.VIDEO_H264, null)
        val forcedParams = VideoColorPipelinePolicy.resolveRenderParams(
            sdr,
            VideoColorConfig(hdrMode = HdrToneMapMode.FORCE_PQ)
        )
        assertEquals(VideoColorRenderParams.TRANSFER_PQ, forcedParams.transferMode)
        assertTrue(forcedParams.isBt2020)
        assertFalse(forcedParams.bypassColorPipeline)
    }

    @Test
    fun `default subtitle layer is strictly slightly smaller than video layer in both flat and curved 2D`() {
        val screenDist = 2.6f
        val screenScale = 1.0f
        val subDist = 1.85f
        val aspect = 16f / 9f
        val (_, baseVideoH) = VideoAspectRatioCalculator.computePhysicalVideoDimensions(aspect)
        val projRatio = subDist / screenDist
        val fullMatchedHeight = baseVideoH * screenScale * projRatio

        for (proj in listOf(VideoProjection.FLAT_2D, VideoProjection.CURVED_2D)) {
            val placement = SpatialOverlayPolicy.computeScreenMatchedSubtitlePlacement(
                screenYawDeg = 0f,
                screenPitchDeg = 0f,
                subtitleDistanceMeters = subDist,
                subtitleVerticalOffsetDeg = CinemaUiState.DEFAULT_SUBTITLE_PITCH_OFFSET_DEG,
                screenDistanceMeters = screenDist,
                screenScale = screenScale,
                videoAspectRatio = aspect,
                projection = proj
            )
            val subPanelH = 0.88f * placement.uniformScale
            assertTrue(
                "Subtitle height ($subPanelH) should be slightly smaller than projected video height ($fullMatchedHeight) for $proj",
                subPanelH < fullMatchedHeight * 0.96f && subPanelH > fullMatchedHeight * 0.82f
            )
            assertTrue("Subtitle must remain strictly in front of video", placement.clampedDistanceMeters <= screenDist - 0.14f)
            if (proj == VideoProjection.CURVED_2D) {
                assertTrue(placement.isCurved)
                val worldRadius = placement.baseCylinderRadiusMeters * placement.uniformScale
                assertEquals(placement.clampedDistanceMeters, placement.posZ + worldRadius, 0.005f)
            }
        }

        val smaller = SpatialOverlayPolicy.computeScreenMatchedSubtitlePlacement(
            screenYawDeg = 0f,
            screenPitchDeg = 0f,
            subtitleDistanceMeters = subDist,
            subtitleVerticalOffsetDeg = -7.5f,
            screenDistanceMeters = screenDist,
            screenScale = screenScale,
            videoAspectRatio = aspect,
            projection = VideoProjection.CURVED_2D,
            subtitleScaleFactor = 0.75f
        )
        val larger = SpatialOverlayPolicy.computeScreenMatchedSubtitlePlacement(
            screenYawDeg = 0f,
            screenPitchDeg = 0f,
            subtitleDistanceMeters = subDist,
            subtitleVerticalOffsetDeg = -7.5f,
            screenDistanceMeters = screenDist,
            screenScale = screenScale,
            videoAspectRatio = aspect,
            projection = VideoProjection.CURVED_2D,
            subtitleScaleFactor = 1.00f
        )
        assertTrue(smaller.uniformScale < larger.uniformScale)
        assertEquals(0.90f, SubtitleTuningConfig().scaleFactor, 0.0001f)
    }

    @Test
    fun `video color and subtitle tuning configs clamp out-of-range values safely`() {
        val clampedColor = VideoColorConfig(
            hdrPeakNits = 99999f,
            exposure = -2f,
            contrast = 5f,
            saturation = 0f,
            gamma = 9f
        ).clamped()
        assertEquals(VideoColorConfig.MAX_HDR_PEAK_NITS, clampedColor.hdrPeakNits, 0.001f)
        assertEquals(VideoColorConfig.MIN_EXPOSURE, clampedColor.exposure, 0.001f)
        assertEquals(VideoColorConfig.MAX_CONTRAST, clampedColor.contrast, 0.001f)
        assertEquals(VideoColorConfig.MIN_SATURATION, clampedColor.saturation, 0.001f)
        assertEquals(VideoColorConfig.MAX_GAMMA, clampedColor.gamma, 0.001f)

        val clampedSub = SubtitleTuningConfig(
            scaleFactor = 2.0f,
            fontSizeSp = 100f,
            distanceMeters = 0.2f,
            verticalOffsetDeg = 40f,
            bgAlpha = -1f
        ).clamped()
        assertEquals(SubtitleTuningConfig.MAX_SCALE_FACTOR, clampedSub.scaleFactor, 0.001f)
        assertEquals(SubtitleTuningConfig.MAX_FONT_SP, clampedSub.fontSizeSp, 0.001f)
        assertEquals(SubtitleTuningConfig.MIN_DISTANCE_METERS, clampedSub.distanceMeters, 0.001f)
        assertEquals(SubtitleTuningConfig.MAX_VERTICAL_OFFSET_DEG, clampedSub.verticalOffsetDeg, 0.001f)
        assertEquals(0f, clampedSub.bgAlpha, 0.001f)
    }

    @Test
    fun `cinema display config clamps persisted screen and browser dimensions safely`() {
        val defaults = CinemaDisplayConfig()
        assertEquals(CinemaDisplayConfig.DEFAULT_SCREEN_DISTANCE_METERS, defaults.screenDistanceMeters, 0.001f)
        assertEquals(CinemaDisplayConfig.DEFAULT_SCREEN_SCALE, defaults.screenScale, 0.001f)
        assertEquals(CinemaDisplayConfig.DEFAULT_BROWSER_DISTANCE_METERS, defaults.browserDistanceMeters, 0.001f)
        assertEquals(CinemaDisplayConfig.DEFAULT_BROWSER_SCALE, defaults.browserScale, 0.001f)

        val clampedLow = CinemaDisplayConfig(
            screenDistanceMeters = 0.2f,
            screenScale = 0.1f,
            browserDistanceMeters = 0.3f,
            browserScale = 0.1f
        ).clamped()
        assertEquals(CinemaDisplayConfig.MIN_SCREEN_DISTANCE_METERS, clampedLow.screenDistanceMeters, 0.001f)
        assertEquals(CinemaDisplayConfig.MIN_SCREEN_SCALE, clampedLow.screenScale, 0.001f)
        assertEquals(CinemaDisplayConfig.MIN_BROWSER_DISTANCE_METERS, clampedLow.browserDistanceMeters, 0.001f)
        assertEquals(CinemaDisplayConfig.MIN_BROWSER_SCALE, clampedLow.browserScale, 0.001f)

        val clampedHigh = CinemaDisplayConfig(
            screenDistanceMeters = 20f,
            screenScale = 10f,
            browserDistanceMeters = 10f,
            browserScale = 5f
        ).clamped()
        assertEquals(CinemaDisplayConfig.MAX_SCREEN_DISTANCE_METERS, clampedHigh.screenDistanceMeters, 0.001f)
        assertEquals(CinemaDisplayConfig.MAX_SCREEN_SCALE, clampedHigh.screenScale, 0.001f)
        assertEquals(CinemaDisplayConfig.MAX_BROWSER_DISTANCE_METERS, clampedHigh.browserDistanceMeters, 0.001f)
        assertEquals(CinemaDisplayConfig.MAX_BROWSER_SCALE, clampedHigh.browserScale, 0.001f)
    }

    @Test
    fun `browser and nav rail stay rigidly co-circular across orbit drag, distance, and scale`() {
        // 默认零偏角、1.85m 视距、1.0 缩放：与历史固定布局坐标严格一致
        val defaultPose = SpatialOverlayPolicy.computeBrowserAndNavRailPlacement(
            yawDeg = 0f,
            pitchDeg = 0f,
            distanceMeters = 1.85f,
            scale = 1.0f
        )
        assertEquals(0.14f, defaultPose.browserOriginX, 0.0001f)
        assertEquals(-0.02f, defaultPose.browserOriginY, 0.0001f)
        assertEquals(1.85f - 2.15f, defaultPose.browserOriginZ, 0.0001f)
        assertEquals(0f, defaultPose.upX, 0.0001f)
        assertEquals(1f, defaultPose.upY, 0.0001f)
        assertEquals(0f, defaultPose.upZ, 0.0001f)
        assertTrue("Nav rail must sit strictly to the left of browser", defaultPose.navPosX < defaultPose.browserOriginX)

        // 任意环绕角、视距与缩放下：左导航栏到主屏圆柱中心的距离必须严格等于 scaledRadius = 2.15 * scale，且局部上向量正交
        val scale = 1.25f
        val dragged = SpatialOverlayPolicy.computeBrowserAndNavRailPlacement(
            yawDeg = 35f,
            pitchDeg = 20f,
            distanceMeters = 2.40f,
            scale = scale
        )
        val dx = dragged.navPosX - dragged.browserOriginX
        val dy = dragged.navPosY - dragged.browserOriginY
        val dz = dragged.navPosZ - dragged.browserOriginZ
        val navRadius = kotlin.math.sqrt((dx * dx + dy * dy + dz * dz).toDouble()).toFloat()
        assertEquals(2.15f * scale, navRadius, 0.0005f)

        val dotBrowserUp = dragged.browserDirX * dragged.upX +
            dragged.browserDirY * dragged.upY +
            dragged.browserDirZ * dragged.upZ
        val dotNavUp = dragged.navDirX * dragged.upX +
            dragged.navDirY * dragged.upY +
            dragged.navDirZ * dragged.upZ
        assertEquals(0f, dotBrowserUp, 0.0005f)
        assertEquals(0f, dotNavUp, 0.0005f)
    }

    @Test
    fun `resolveRenderParams strictly matches active native HDR EGL surface even when peak nits or force mode changes`() {
        val hdr10 = VideoColorDetector.detect(
            ColorInfo.Builder()
                .setColorSpace(C.COLOR_SPACE_BT2020)
                .setColorTransfer(C.COLOR_TRANSFER_ST2084)
                .setLumaBitdepth(10)
                .build(),
            MimeTypes.VIDEO_H265,
            null
        )
        // 若 SurfaceTexture.detachFromGLContext 失败导致窗口仍停留在 10-bit PQ 原生表面，
        // 即使自定义了 hdrPeakNits 或切换 FORCE_PQ，着色器输出模式也必须严格保持 OUTPUT_NATIVE_PQ，避免 sRGB/PQ 错配
        val pqStuckParams = VideoColorPipelinePolicy.resolveRenderParams(
            detected = hdr10,
            userConfig = VideoColorConfig(hdrMode = HdrToneMapMode.AUTO, hdrPeakNits = 600f),
            activeOutputMode = VideoColorRenderParams.OUTPUT_NATIVE_PQ
        )
        assertEquals(VideoColorRenderParams.OUTPUT_NATIVE_PQ, pqStuckParams.outputMode)

        val hlg = VideoColorDetector.detect(
            ColorInfo.Builder()
                .setColorSpace(C.COLOR_SPACE_BT2020)
                .setColorTransfer(C.COLOR_TRANSFER_HLG)
                .setLumaBitdepth(10)
                .build(),
            MimeTypes.VIDEO_H265,
            null
        )
        val hlgStuckParams = VideoColorPipelinePolicy.resolveRenderParams(
            detected = hlg,
            userConfig = VideoColorConfig(hdrMode = HdrToneMapMode.FORCE_HLG, hdrPeakNits = 800f),
            activeOutputMode = VideoColorRenderParams.OUTPUT_NATIVE_HLG
        )
        assertEquals(VideoColorRenderParams.OUTPUT_NATIVE_HLG, hlgStuckParams.outputMode)
    }

    @Test
    fun `resolveAvatarVisibility hides controllers and hands only during controller playback when enabled`() {
        // Browsing mode always shows controllers & hands regardless of toggle or hand tracking
        assertEquals(
            AvatarVisibilityDecision(showControllers = true, showHands = true),
            SpatialOverlayPolicy.resolveAvatarVisibility(
                isPlaying = false,
                hideControllersDuringPlayback = false,
                isHandTrackingActive = false
            )
        )
        assertEquals(
            AvatarVisibilityDecision(showControllers = true, showHands = true),
            SpatialOverlayPolicy.resolveAvatarVisibility(
                isPlaying = false,
                hideControllersDuringPlayback = true,
                isHandTrackingActive = false
            )
        )
        assertEquals(
            AvatarVisibilityDecision(showControllers = true, showHands = true),
            SpatialOverlayPolicy.resolveAvatarVisibility(
                isPlaying = false,
                hideControllersDuringPlayback = true,
                isHandTrackingActive = true
            )
        )

        // Playing with toggle disabled keeps controllers & hands visible
        assertEquals(
            AvatarVisibilityDecision(showControllers = true, showHands = true),
            SpatialOverlayPolicy.resolveAvatarVisibility(
                isPlaying = true,
                hideControllersDuringPlayback = false,
                isHandTrackingActive = false
            )
        )

        // Playing with toggle enabled in controller mode hides BOTH controllers and hands (rays stay visible in ISDK)
        assertEquals(
            AvatarVisibilityDecision(showControllers = false, showHands = false),
            SpatialOverlayPolicy.resolveAvatarVisibility(
                isPlaying = true,
                hideControllersDuringPlayback = true,
                isHandTrackingActive = false
            )
        )

        // Playing with toggle enabled after switching to hand tracking keeps hands visible while controllers stay hidden
        assertEquals(
            AvatarVisibilityDecision(showControllers = false, showHands = true),
            SpatialOverlayPolicy.resolveAvatarVisibility(
                isPlaying = true,
                hideControllersDuringPlayback = true,
                isHandTrackingActive = true
            )
        )
    }

    @Test
    fun `needsGpuVideoTee stays zero-copy by default for VR180 and activates when stereo processing is active`() {
        val sdr = VideoColorDetector.detect(null, MimeTypes.VIDEO_H265, null)
        val hdr10 = VideoColorDetector.detect(
            ColorInfo.Builder()
                .setColorSpace(C.COLOR_SPACE_BT2020)
                .setColorRange(C.COLOR_RANGE_LIMITED)
                .setColorTransfer(C.COLOR_TRANSFER_ST2084)
                .setLumaBitdepth(10)
                .setChromaBitdepth(10)
                .build(),
            MimeTypes.VIDEO_H265,
            "hvc1.2.4.L153.B0"
        )

        // Default SDR VR180 with stereo calibration/guide/autofocus OFF stays 0-copy direct passthrough
        assertFalse(
            VideoColorPipelinePolicy.needsGpuVideoTee(
                isAmbient2DActive = false,
                detected = sdr,
                userConfig = VideoColorConfig(),
                is2DProjection = false,
                isStereoProcessingActive = false
            )
        )
        // Turning on any stereo calibration/guide/autofocus/tab prewarm activates GPU Tee
        assertTrue(
            VideoColorPipelinePolicy.needsGpuVideoTee(
                isAmbient2DActive = false,
                detected = sdr,
                userConfig = VideoColorConfig(),
                is2DProjection = false,
                isStereoProcessingActive = true
            )
        )

        // Default HDR10 VR180 stays 0-copy native HDR until stereo processing is active;
        // once active, Tee engages while preserving 10-bit PQ native EGL negotiation
        assertFalse(
            VideoColorPipelinePolicy.needsGpuVideoTee(
                isAmbient2DActive = false,
                detected = hdr10,
                userConfig = VideoColorConfig(),
                is2DProjection = false,
                isStereoProcessingActive = false
            )
        )
        assertTrue(
            VideoColorPipelinePolicy.needsGpuVideoTee(
                isAmbient2DActive = false,
                detected = hdr10,
                userConfig = VideoColorConfig(),
                is2DProjection = false,
                isStereoProcessingActive = true
            )
        )
        assertEquals(
            VideoColorRenderParams.OUTPUT_NATIVE_PQ,
            VideoColorPipelinePolicy.desiredEglOutputMode(hdr10, VideoColorConfig())
        )

        // 2D/Curved 3D SBS/TB also engages GPU Tee only when stereo processing is active
        assertFalse(
            VideoColorPipelinePolicy.needsGpuVideoTee(
                isAmbient2DActive = false,
                detected = sdr,
                userConfig = VideoColorConfig(),
                is2DProjection = true,
                isStereoProcessingActive = false
            )
        )
        assertTrue(
            VideoColorPipelinePolicy.needsGpuVideoTee(
                isAmbient2DActive = false,
                detected = sdr,
                userConfig = VideoColorConfig(),
                is2DProjection = true,
                isStereoProcessingActive = true
            )
        )
    }

    @Test
    fun `spatial state normalizers and panel equivalence filters suppress high-frequency playback churn`() {
        // 1. 空间同步层裁剪 500ms 播放时钟与缓冲速率，保留播放与视频格式状态
        val p1 = PlayerUiState(
            isActive = true,
            isPlaying = true,
            positionMs = 12_000L,
            durationMs = 7_200_000L,
            bufferingSpeedBytesPerSec = 5_000_000L,
            currentSubtitleText = "Hello"
        )
        val p2 = p1.copy(
            positionMs = 12_500L,
            durationMs = 7_200_500L,
            bufferingSpeedBytesPerSec = 8_200_000L
        )
        assertEquals(
            SpatialOverlayPolicy.normalizeSpatialPlayerState(p1),
            SpatialOverlayPolicy.normalizeSpatialPlayerState(p2)
        )

        // 2. NavRail 忽略播放态、VR 立体遥测与语音音量波形变化，但响应导航目标变化
        val baseUi = CinemaUiState()
        val noisyUi = baseUi.copy(
            playerHudVisible = false,
            vrStereoRuntimeSnapshot = VrStereoRuntimeSnapshot(autofocusOffsetDeg = 1.4f, isReliefActive = true),
            voiceSearch = VoiceSearchUiState(phase = VoiceSearchPhase.IDLE, audioLevel = 0.72f),
            microScrubState = MicroScrubState(isActive = true, targetPositionMs = 30_000L)
        )
        assertTrue(SpatialOverlayPolicy.navRailUiStateEquivalent(baseUi, noisyUi))
        assertFalse(
            SpatialOverlayPolicy.navRailUiStateEquivalent(
                baseUi,
                baseUi.copy(destination = AppDestination.Movies)
            )
        )

        // 3. HUD 隐藏且无快捷反馈时剥离 positionMs，避免 2Hz 无效重组；可见或有反馈时保留真实 positionMs
        val hiddenHudUi = baseUi.copy(playerHudVisible = false, playerQuickFeedback = null)
        assertEquals(
            SpatialOverlayPolicy.normalizeHudPlayerState(hiddenHudUi, p1),
            SpatialOverlayPolicy.normalizeHudPlayerState(hiddenHudUi, p2)
        )
        val visibleHudUi = baseUi.copy(playerHudVisible = true, playerHudLocked = false)
        assertEquals(12_000L, SpatialOverlayPolicy.normalizeHudPlayerState(visibleHudUi, p1).positionMs)
        assertEquals(12_500L, SpatialOverlayPolicy.normalizeHudPlayerState(visibleHudUi, p2).positionMs)
        val quickFeedbackUi = baseUi.copy(playerHudVisible = false, playerQuickFeedback = "音量 80%")
        assertEquals(12_500L, SpatialOverlayPolicy.normalizeHudPlayerState(quickFeedbackUi, p2).positionMs)

        // 4. 抽屉关闭或不在 DISPLAY 页时忽略 5Hz VR 遥测；打开 DISPLAY 抽屉时响应遥测更新
        val closedDrawerA = baseUi.copy(playerHudVisible = false, playerHudDrawer = PlayerHudDrawer.NONE)
        val closedDrawerB = closedDrawerA.copy(
            vrStereoRuntimeSnapshot = VrStereoRuntimeSnapshot(autofocusOffsetDeg = 2.1f),
            screenScale = 1.4f
        )
        assertTrue(SpatialOverlayPolicy.playerDrawerUiStateEquivalent(closedDrawerA, closedDrawerB))

        val displayDrawerA = baseUi.copy(
            playerHudVisible = true,
            playerHudLocked = false,
            playerHudDrawer = PlayerHudDrawer.DISPLAY
        )
        val displayDrawerB = displayDrawerA.copy(
            vrStereoRuntimeSnapshot = VrStereoRuntimeSnapshot(autofocusOffsetDeg = 2.1f)
        )
        assertFalse(SpatialOverlayPolicy.playerDrawerUiStateEquivalent(displayDrawerA, displayDrawerB))

        // 5. 字幕面板在关闭 VR 调试浮层时完全免疫 5Hz VR 遥测更新，开启调试浮层时实时响应
        val subNormalA = baseUi.copy(vrAutofocusConfig = VrAutofocusConfig(enabled = true, debugOverlayEnabled = false))
        val subNormalB = subNormalA.copy(
            vrStereoRuntimeSnapshot = VrStereoRuntimeSnapshot(autofocusOffsetDeg = 1.8f, confidence = 0.9f),
            microScrubState = MicroScrubState(isActive = true, deltaMs = 5_000L)
        )
        assertTrue(SpatialOverlayPolicy.subtitlesUiStateEquivalent(subNormalA, subNormalB))

        val subDebugA = baseUi.copy(vrAutofocusConfig = VrAutofocusConfig(enabled = true, debugOverlayEnabled = true))
        val subDebugB = subDebugA.copy(
            vrStereoRuntimeSnapshot = VrStereoRuntimeSnapshot(autofocusOffsetDeg = 1.8f, confidence = 0.9f)
        )
        assertFalse(SpatialOverlayPolicy.subtitlesUiStateEquivalent(subDebugA, subDebugB))
    }

    @Test
    fun `precomputed shader color scales match exact HDR tone-map and gamma formulas`() {
        val peakCases = floatArrayOf(100f, 300f, 600f, 1000f, 2000f, 4000f, 10000f)
        for (peakNits in peakCases) {
            val peakNorm = (peakNits / 1000f).coerceIn(0.30f, 4.00f)
            val expectedInvPeak = (1.0 / Math.pow(peakNorm.toDouble(), 0.35)).toFloat()
            assertEquals(
                "computeInvPeakScale mismatch for peakNits=$peakNits",
                expectedInvPeak,
                VideoColorPipelinePolicy.computeInvPeakScale(peakNits),
                1e-6f
            )
        }

        val gammaCases = floatArrayOf(-1f, 0f, 0.05f, 0.1f, 0.8f, 1.0f, 1.4f, 2.2f)
        for (gamma in gammaCases) {
            val expectedInvGamma = 1.0f / maxOf(gamma, 0.1f)
            assertEquals(
                "computeInvOutputGamma mismatch for gamma=$gamma",
                expectedInvGamma,
                VideoColorPipelinePolicy.computeInvOutputGamma(gamma),
                1e-6f
            )
        }

        val exposureCases = floatArrayOf(-0.5f, 0f, 0.02f, 0.05f, 1.0f, 1.6f)
        for (exposure in exposureCases) {
            assertEquals(
                "computeSafeExposure mismatch for exposure=$exposure",
                maxOf(exposure, 0.05f),
                VideoColorPipelinePolicy.computeSafeExposure(exposure),
                1e-6f
            )
        }
    }
}
