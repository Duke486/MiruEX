package com.spatialmedia.player

import com.spatialmedia.domain.AppSecretsConfig
import com.spatialmedia.domain.StereoLayout
import com.spatialmedia.domain.VideoProjection
import com.spatialmedia.domain.VrAutofocusConfig
import com.spatialmedia.domain.VrAutofocusStrength
import com.spatialmedia.domain.VrStereoRuntimeSnapshot
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

class StereoDisparityAnalyzerTest {

    // =========================================================================
    // 1. Domain Models & Serialization (v4 Eye-Safe Caps & Legacy JSON Compat)
    // =========================================================================

    @Test
    fun `AppSecretsConfig deserializes legacy json and exposes balanced v4 VrAutofocusStrength caps`() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val legacy = json.decodeFromString<AppSecretsConfig>("""{"activeServerId":"srv-1"}""")
        assertFalse(legacy.vrAutofocusConfig.enabled)
        assertEquals(VrAutofocusStrength.STANDARD, legacy.vrAutofocusConfig.strength)
        assertFalse(legacy.vrAutofocusConfig.debugOverlayEnabled)

        assertEquals("柔和", VrAutofocusStrength.SOFT.label)
        assertEquals(0.50f, VrAutofocusStrength.SOFT.comfortDistanceMeters, 1e-5f)
        assertEquals(0.60f, VrAutofocusStrength.SOFT.reliefFactor, 1e-5f)
        assertEquals(4.0f, VrAutofocusStrength.SOFT.maxReliefDeg, 1e-5f)

        assertEquals("标准", VrAutofocusStrength.STANDARD.label)
        assertEquals(0.62f, VrAutofocusStrength.STANDARD.comfortDistanceMeters, 1e-5f)
        assertEquals(0.70f, VrAutofocusStrength.STANDARD.reliefFactor, 1e-5f)
        assertEquals(6.0f, VrAutofocusStrength.STANDARD.maxReliefDeg, 1e-5f)

        assertEquals("强力", VrAutofocusStrength.STRONG.label)
        assertEquals(0.75f, VrAutofocusStrength.STRONG.comfortDistanceMeters, 1e-5f)
        assertEquals(0.80f, VrAutofocusStrength.STRONG.reliefFactor, 1e-5f)
        assertEquals(7.5f, VrAutofocusStrength.STRONG.maxReliefDeg, 1e-5f)

        // 旧版仅含 enabled/strength 的 JSON 反序列化时 debugOverlayEnabled 安全默认 false
        val legacyV1 = json.decodeFromString<AppSecretsConfig>(
            """{"vrAutofocusConfig":{"enabled":true,"strength":"STRONG"}}"""
        )
        assertTrue(legacyV1.vrAutofocusConfig.enabled)
        assertEquals(VrAutofocusStrength.STRONG, legacyV1.vrAutofocusConfig.strength)
        assertFalse(legacyV1.vrAutofocusConfig.debugOverlayEnabled)

        // 新版含 debugOverlayEnabled = true 完整往返序列化
        val encoded = json.encodeToString(
            AppSecretsConfig(
                vrAutofocusConfig = VrAutofocusConfig(
                    enabled = true,
                    strength = VrAutofocusStrength.SOFT,
                    debugOverlayEnabled = true
                )
            )
        )
        val decoded = json.decodeFromString<AppSecretsConfig>(encoded)
        assertTrue(decoded.vrAutofocusConfig.enabled)
        assertEquals(VrAutofocusStrength.SOFT, decoded.vrAutofocusConfig.strength)
        assertTrue(decoded.vrAutofocusConfig.debugOverlayEnabled)
    }

    @Test
    fun `VrStereoRuntimeSnapshot defaults match v4 telemetry contract`() {
        val defaultSnap = VrStereoRuntimeSnapshot()
        assertEquals(0f, defaultSnap.autofocusOffsetDeg, 1e-6f)
        assertNull(defaultSnap.rawDisparityDeg)
        assertNull(defaultSnap.residualDisparityDeg)
        assertNull(defaultSnap.estimatedDistanceMeters)
        assertEquals(0f, defaultSnap.confidence, 1e-6f)
        assertEquals(0, defaultSnap.matchedPatchCount)
        assertEquals(0, defaultSnap.totalPatchCount)
        assertFalse(defaultSnap.isReliefActive)
        assertEquals("未开启", defaultSnap.statusReason)
        assertEquals("", defaultSnap.activeZone)
    }

    // =========================================================================
    // 2. VideoStereoShaderMath Geometry & Sign Verification
    // =========================================================================

    @Test
    fun `computeUvShift enforces MONO zero, 0 to 8 deg autofocus clamp, and projection scaling`() {
        val monoShift = VideoStereoShaderMath.computeUvShift(
            projection = VideoProjection.VR180,
            stereoLayout = StereoLayout.MONO,
            effectiveHorizontalDeg = 6.0f
        )
        assertEquals(0f, monoShift.deltaU, 1e-6f)
        assertEquals(0f, monoShift.deltaV, 1e-6f)

        // VR180 单边推远减压（默认 deltaV = 0）
        val vr180 = VideoStereoShaderMath.computeUvShift(
            projection = VideoProjection.VR180,
            stereoLayout = StereoLayout.SIDE_BY_SIDE,
            effectiveHorizontalDeg = 5.4f
        )
        assertEquals(5.4f / 180f, vr180.deltaU, 1e-6f)
        assertEquals(0f, vr180.deltaV, 1e-6f)

        // 模拟着色器采样：左眼 (eu + deltaU)，右眼 (eu - deltaU) -> 总视差减少 2 * 5.4° = 10.8°
        val outLeftU = 0.56f - vr180.deltaU
        val outRightU = 0.44f + vr180.deltaU
        assertEquals(10.8f, (outLeftU - outRightU) * 180f, 1e-4f)

        // 超限与负值限幅于 [0°, 8.0°]
        val clampedHigh = VideoStereoShaderMath.computeUvShift(
            projection = VideoProjection.VR180,
            stereoLayout = StereoLayout.SIDE_BY_SIDE,
            effectiveHorizontalDeg = 14.0f
        )
        assertEquals(VideoStereoShaderMath.MAX_AUTOFOCUS_HORIZONTAL_DEG / 180f, clampedHigh.deltaU, 1e-6f)

        val clampedNeg = VideoStereoShaderMath.computeUvShift(
            projection = VideoProjection.VR180,
            stereoLayout = StereoLayout.SIDE_BY_SIDE,
            effectiveHorizontalDeg = -2.5f
        )
        assertEquals(0f, clampedNeg.deltaU, 1e-6f)

        // VR360 水平除以 360
        val vr360 = VideoStereoShaderMath.computeUvShift(
            projection = VideoProjection.VR360,
            stereoLayout = StereoLayout.TOP_BOTTOM,
            effectiveHorizontalDeg = 7.2f
        )
        assertEquals(7.2f / 360f, vr360.deltaU, 1e-6f)
        assertEquals(0f, vr360.deltaV, 1e-6f)

        // FLAT_2D / CURVED_2D 水平除以 180
        val flat3d = VideoStereoShaderMath.computeUvShift(
            projection = VideoProjection.FLAT_2D,
            stereoLayout = StereoLayout.SIDE_BY_SIDE,
            effectiveHorizontalDeg = 3.6f,
            effectiveVerticalDeg = 0f
        )
        assertEquals(3.6f / 180f, flat3d.deltaU, 1e-6f)
        assertEquals(0f, flat3d.deltaV, 1e-6f)
    }

    @Test
    fun `computeVr180GazeEyeUv projects head forward and applies 126x72 asymmetric ROI clamps`() {
        val (u0, v0) = VideoStereoShaderMath.computeVr180GazeEyeUv(0f, 0f, 1f, 0f, 0f)
        assertEquals(0.5f, u0, 1e-4f)
        assertEquals(0.5f, v0, 1e-4f)

        val pitch45 = Math.toRadians(45.0)
        val (uLie, vLie) = VideoStereoShaderMath.computeVr180GazeEyeUv(
            headFwdX = 0f,
            headFwdY = sin(pitch45).toFloat(),
            headFwdZ = cos(pitch45).toFloat(),
            screenYawDeg = 0f,
            screenPitchDeg = 45f
        )
        assertEquals(0.5f, uLie, 1e-4f)
        assertEquals(0.5f, vLie, 1e-4f)

        val yaw30 = Math.toRadians(30.0)
        val (uRight, vRight) = VideoStereoShaderMath.computeVr180GazeEyeUv(
            headFwdX = sin(yaw30).toFloat(),
            headFwdY = 0f,
            headFwdZ = cos(yaw30).toFloat(),
            screenYawDeg = 10f,
            screenPitchDeg = 0f
        )
        assertEquals(0.5f + 20f / 180f, uRight, 1e-4f)
        assertEquals(0.5f, vRight, 1e-4f)

        // 极端偏转 65°：126°×72° ROI 水平限幅 [0.35, 0.65]、垂直限幅 [0.20, 0.80]
        val ang65 = Math.toRadians(65.0)
        val (roiU, _) = VideoStereoShaderMath.computeVr180GazeEyeUv(
            sin(ang65).toFloat(), 0f, cos(ang65).toFloat(), 0f, 0f
        )
        val (_, roiV) = VideoStereoShaderMath.computeVr180GazeEyeUv(
            0f, sin(ang65).toFloat(), cos(ang65).toFloat(), 0f, 0f
        )
        assertEquals(0.65f, roiU, 1e-4f)
        assertEquals(0.80f, roiV, 1e-4f)

        // 兼容对称限幅重载
        val uvScratch = FloatArray(2)
        VideoStereoShaderMath.computeVr180GazeEyeUvInto(
            headFwdX = sin(ang65).toFloat(),
            headFwdY = 0f,
            headFwdZ = cos(ang65).toFloat(),
            screenYawDeg = 0f,
            screenPitchDeg = 0f,
            outUv = uvScratch,
            clampMin = 0f,
            clampMax = 1f
        )
        assertEquals(0.5f + 65f / 180f, uvScratch[0], 1e-4f)

        val (nanU, nanV) = VideoStereoShaderMath.computeVr180GazeEyeUv(Float.NaN, 0f, 0f, 0f, 0f)
        assertEquals(0.5f, nanU, 1e-4f)
        assertEquals(0.5f, nanV, 1e-4f)
    }

    @Test
    fun `disparity and distance conversion round-trips accurately for Quest 3 IPD`() {
        val ipd = 0.063f
        val disp062 = VideoStereoShaderMath.disparityDegFromDistance(0.62f, ipd)
        assertEquals(5.817f, disp062, 0.03f)

        val disp150 = VideoStereoShaderMath.disparityDegFromDistance(1.50f, ipd)
        assertEquals(2.406f, disp150, 0.02f)

        val recovered = VideoStereoShaderMath.distanceMetersFromDisparityDeg(disp150, ipd)
        assertNotNull(recovered)
        assertEquals(1.50f, recovered!!, 0.01f)

        assertNull(VideoStereoShaderMath.distanceMetersFromDisparityDeg(0f, ipd))
        assertNull(VideoStereoShaderMath.distanceMetersFromDisparityDeg(-1.5f, ipd))
    }

    // =========================================================================
    // 3. StereoDisparityAnalyzer: Center-Corridor Priority & Edge-Intrusion Immunity
    // =========================================================================

    @Test
    fun `left-edge and right-edge ear-whisper with far center are ignored with zero relief`() {
        val analyzer = StereoDisparityAnalyzer()
        val controller = CloseUpAutofocusController()
        val cfg = VrAutofocusConfig(enabled = true, strength = VrAutofocusStrength.STANDARD)

        // 左侧边缘贴耳入画（仅覆盖 cx=54 中间两行，d = 42 px ≈ 41.3°），中心走廊与对侧看远处房间墙（d = 4 px ≈ 3.94°）
        val leftEarRgba = renderSideEdgeEarWhisperScene(
            bgDispPx = 4.0f,
            earDispPx = 42.0f,
            earCenterX = 53f
        )
        val afLeft = analyzer.analyzeAutofocusFrame(leftEarRgba)
        assertTrue("Expected valid background lock on left ear-whisper scene", afLeft.lrcOk)
        assertEquals(StereoDisparityAnalyzer.AUTOFOCUS_PATCH_COUNT, afLeft.totalPatchCount)
        assertEquals(4.0f * StereoDisparityAnalyzer.DEG_PER_PX_X, afLeft.rawCenterDispDeg, 1.25f)
        assertTrue(
            "Left 41.3° ear-whisper must be excluded below comfort threshold, got ${afLeft.rawCenterDispDeg}°",
            afLeft.rawCenterDispDeg < 5.5f
        )

        var nowMs = 1_000L
        repeat(10) {
            controller.onStereoFrameMeasured(afLeft, userIpdMeters = 0.063f, config = cfg, nowMs = nowMs)
            nowMs += 85L
            repeat(5) { controller.tickSmooth(1f / 60f) }
        }
        assertEquals("Left ear-whisper must produce 0 relief", 0f, controller.currentAutofocusOffsetDeg, 1e-5f)
        assertFalse(controller.snapshot().isReliefActive)

        // 右侧边缘贴耳入画（对称镜像，覆盖 cx=74 中间两行，d = 42 px ≈ 41.3°）
        val rightEarRgba = renderSideEdgeEarWhisperScene(
            bgDispPx = 4.0f,
            earDispPx = 42.0f,
            earCenterX = 75f
        )
        val afRight = analyzer.analyzeAutofocusFrame(rightEarRgba)
        assertTrue("Expected valid background lock on right ear-whisper scene", afRight.lrcOk)
        assertEquals(4.0f * StereoDisparityAnalyzer.DEG_PER_PX_X, afRight.rawCenterDispDeg, 1.25f)
        assertTrue(
            "Right 41.3° ear-whisper must be excluded below comfort threshold, got ${afRight.rawCenterDispDeg}°",
            afRight.rawCenterDispDeg < 5.5f
        )

        repeat(10) {
            controller.onStereoFrameMeasured(afRight, userIpdMeters = 0.063f, config = cfg, nowMs = nowMs)
            nowMs += 85L
            repeat(5) { controller.tickSmooth(1f / 60f) }
        }
        assertEquals("Right ear-whisper must produce 0 relief", 0f, controller.currentAutofocusOffsetDeg, 1e-5f)
    }

    @Test
    fun `unilateral-only edge close-up with textureless center and opposite side is rejected`() {
        val analyzer = StereoDisparityAnalyzer()
        // 仅左边缘 x_cyc ∈ [36..54] 存在 d = 40 px 近距纹理，中心列 cx=64 与右列 cx=74 均为纯平灰墙
        val unilateralRgba = renderUnilateralOnlyEdgeScene(
            edgeDispPx = 40.0f,
            edgeMinX = 36f,
            edgeMaxX = 54f
        )

        val af = analyzer.analyzeAutofocusFrame(unilateralRgba)
        assertFalse("Unilateral-only edge intrusion must be rejected (lrcOk=false)", af.lrcOk)
        assertEquals(0f, af.rawCenterDispDeg, 1e-5f)
        assertEquals(0, af.matchedPatchCount)
        assertEquals(StereoDisparityAnalyzer.AUTOFOCUS_PATCH_COUNT, af.totalPatchCount)
        assertEquals("", af.activeZone)
    }

    @Test
    fun `bilateral smooth-center kissing with textureless center still locks cleanly`() {
        val analyzer = StereoDisparityAnalyzer()
        // 模拟极近距正脸额头/眉心居中（x_cyc ∈ [55..72] 纯平滑无纹理肤色），但左右两颊/鬓角
        // 均处于 d = 38 px (37.4°) -> 双侧同时验证通过，必须稳稳锁定近距！
        val bilateralRgba = renderBilateralSmoothCenterKissingScene(dispPx = 38.0f)

        val af = analyzer.analyzeAutofocusFrame(bilateralRgba)
        assertTrue("Bilateral kissing with smooth center must still lock cleanly", af.lrcOk)
        assertTrue("Expected >= 4 bilateral patches matched, got ${af.matchedPatchCount}", af.matchedPatchCount >= 4)
        assertEquals(StereoDisparityAnalyzer.AUTOFOCUS_PATCH_COUNT, af.totalPatchCount)
        assertEquals(38.0f * StereoDisparityAnalyzer.DEG_PER_PX_X, af.rawCenterDispDeg, 1.0f)
    }

    @Test
    fun `bottom-center under-10cm kissing with +3px fisheye vertical shear locks and caps at 6_0 deg`() {
        val analyzer = StereoDisparityAnalyzer()
        // 底部居中 <10cm 接吻（cx=54..74, cy=14, d=40 px ≈ 39.4°, 局部鱼眼垂直切变 +3 px ≈ +3.4°），
        // 上方房间背景墙为 2° 且垂直 0 px
        val targetDispPx = 40.0f
        val rgba = renderBottomCenterExtremeKissingScene(
            kissDispPx = targetDispPx,
            bgDispPx = 2.0f,
            kissCenterY = 14f,
            verticalDyPx = 3.0f,
            bgVerticalDyPx = 0f
        )

        val af = analyzer.analyzeAutofocusFrame(rgba)
        assertTrue("Expected sufficient texture on bottom-center kissing", af.hasSufficientTexture)
        assertTrue("Expected LRC pass despite +3px fisheye shear", af.lrcOk)
        assertTrue("Expected strong confidence >= 0.55, got ${af.confidence}", af.confidence >= 0.55f)
        assertTrue("Expected >= 7/12 matched patches, got ${af.matchedPatchCount}", af.matchedPatchCount >= 7)
        assertEquals(StereoDisparityAnalyzer.AUTOFOCUS_PATCH_COUNT, af.totalPatchCount)
        assertEquals(StereoDisparityAnalyzer.ZONE_LOWER, af.activeZone)
        assertEquals(
            targetDispPx * StereoDisparityAnalyzer.DEG_PER_PX_X,
            af.rawCenterDispDeg,
            1.4f
        )

        val controller = CloseUpAutofocusController()
        val cfg = VrAutofocusConfig(enabled = true, strength = VrAutofocusStrength.STANDARD)
        var nowMs = 1_000L
        repeat(45) {
            controller.onStereoFrameMeasured(af, userIpdMeters = 0.063f, config = cfg, nowMs = nowMs)
            nowMs += 85L
            repeat(5) { controller.tickSmooth(1f / 60f) }
        }
        val snap = controller.snapshot()
        assertTrue("Expected relief active on sheared bottom-center face", snap.isReliefActive)
        assertEquals(CloseUpAutofocusController.STATUS_RELIEF_ACTIVE, snap.statusReason)
        assertEquals(StereoDisparityAnalyzer.ZONE_LOWER, snap.activeZone)
        assertEquals(VrAutofocusStrength.STANDARD.maxReliefDeg, snap.autofocusOffsetDeg, 0.25f)
    }

    @Test
    fun `3x4 multi-patch autofocus locks onto curved close-up face over room background`() {
        val analyzer = StereoDisparityAnalyzer()
        val rgba = renderCurvedApproachingFace(
            faceCenterX = 68f,
            faceCenterY = 38f,
            peakDispPx = 22.0f,
            edgeDispPx = 15.0f,
            bgDispPx = 2.0f
        )

        val af = analyzer.analyzeAutofocusFrame(rgba)
        assertTrue("Expected sufficient texture on curved face", af.hasSufficientTexture)
        assertTrue("Expected LRC pass on curved close-up face", af.lrcOk)
        assertTrue("Expected confidence >= 0.42, got ${af.confidence}", af.confidence >= StereoDisparityAnalyzer.PATCH_MIN_CONFIDENCE)
        assertTrue("Expected >= 6/12 matched patches, got ${af.matchedPatchCount}", af.matchedPatchCount >= 6)
        assertEquals(StereoDisparityAnalyzer.AUTOFOCUS_PATCH_COUNT, af.totalPatchCount)
        assertTrue("Expected non-empty activeZone", af.activeZone.isNotEmpty())
        assertTrue(
            "Expected lock on approaching curved face (>= 14°), got ${af.rawCenterDispDeg}°",
            af.rawCenterDispDeg in 14.0f..23.0f
        )
    }

    @Test
    fun `defeats Cyclops wrong-eye aliasing on close-up face`() {
        val analyzer = StereoDisparityAnalyzer()
        val trueDispPx = 15.0f
        val rgba = renderCloseUpFaceWithTwoEyes(dispPx = trueDispPx, verticalDyPx = 0f)

        val af = analyzer.analyzeAutofocusFrame(rgba)
        assertTrue("Expected sufficient texture", af.hasSufficientTexture)
        assertTrue("Expected LRC pass on true face peak", af.lrcOk)
        assertTrue("Expected strong confidence, got ${af.confidence}", af.confidence >= 0.75f)
        assertTrue("Expected multiple patches matched, got ${af.matchedPatchCount}", af.matchedPatchCount >= 3)
        assertEquals(12, af.totalPatchCount)
        assertEquals(
            trueDispPx * StereoDisparityAnalyzer.DEG_PER_PX_X,
            af.rawCenterDispDeg,
            0.70f
        )
    }

    @Test
    fun `sub-pixel parabolic refinement recovers fractional disparity within 0_35 deg`() {
        val analyzer = StereoDisparityAnalyzer()
        val fractionalDispPx = 6.35f
        val rgba = renderUniformStereoPlane(dispPx = fractionalDispPx, verticalDyPx = 0f)

        val af = analyzer.analyzeAutofocusFrame(rgba)
        assertTrue(af.lrcOk)
        assertTrue(af.confidence >= 0.85f)
        assertEquals(12, af.matchedPatchCount)
        assertEquals(12, af.totalPatchCount)
        assertEquals(
            fractionalDispPx * StereoDisparityAnalyzer.DEG_PER_PX_X,
            af.rawCenterDispDeg,
            0.35f
        )
    }

    @Test
    fun `3x4 autofocus rejects single-patch outlier spike and invalid flat or noise frames`() {
        val analyzer = StereoDisparityAnalyzer()

        // 1. 单块异常毛刺
        val outlierRgba = renderSceneWithSinglePatchOutlier(
            baseDispPx = 2.5f,
            outlierDispPx = 18.0f,
            outlierCenterX = 80f,
            outlierCenterY = 52f
        )
        val af = analyzer.analyzeAutofocusFrame(outlierRgba)
        assertTrue(af.lrcOk)
        assertTrue("Expected >= 9/12 matched patches, got ${af.matchedPatchCount}", af.matchedPatchCount >= 9)
        assertEquals(2.5f * StereoDisparityAnalyzer.DEG_PER_PX_X, af.rawCenterDispDeg, 0.50f)

        // 2. 全黑帧 / 纯灰墙 / 纯横条纹 / 左右互不相关噪声均被安全拒绝
        val black = ByteArray(StereoDisparityAnalyzer.ROI_RGBA_BYTES)
        val blackAf = analyzer.analyzeAutofocusFrame(black)
        assertFalse(blackAf.lrcOk)
        assertEquals(0, blackAf.matchedPatchCount)

        val gray = ByteArray(StereoDisparityAnalyzer.ROI_RGBA_BYTES) { 128.toByte() }
        assertFalse(analyzer.analyzeAutofocusFrame(gray).lrcOk)

        val horizStripes = ByteArray(StereoDisparityAnalyzer.ROI_RGBA_BYTES)
        for (y in 0 until StereoDisparityAnalyzer.ROI_EYE_HEIGHT) {
            val v = if ((y / 4) % 2 == 0) 220 else 35
            for (x in 0 until StereoDisparityAnalyzer.ROI_TOTAL_WIDTH) {
                setRgbaPixel(horizStripes, x, y, v, v, v)
            }
        }
        assertFalse(analyzer.analyzeAutofocusFrame(horizStripes).lrcOk)

        val uncorrelated = ByteArray(StereoDisparityAnalyzer.ROI_RGBA_BYTES)
        for (y in 0 until StereoDisparityAnalyzer.ROI_EYE_HEIGHT) {
            for (x in 0 until StereoDisparityAnalyzer.ROI_EYE_WIDTH) {
                val l = ((x * 73 + y * 137 + (x xor y) * 29) and 0xFF)
                val r = ((x * 191 + y * 43 + ((x + 17) * (y + 11))) and 0xFF)
                setRgbaPixel(uncorrelated, x, y, l, l, l)
                setRgbaPixel(uncorrelated, x + 128, y, r, r, r)
            }
        }
        assertFalse(analyzer.analyzeAutofocusFrame(uncorrelated).lrcOk)
    }

    // =========================================================================
    // 4. CloseUpAutofocusController: Instant Post-Seek Snap & Cinema Damping
    // =========================================================================

    @Test
    fun `snapImmediatelyAfterSeek jumps instantly on far, close-up, and dark post-seek frames`() {
        val controller = CloseUpAutofocusController()
        val cfg = VrAutofocusConfig(enabled = true, strength = VrAutofocusStrength.STANDARD)
        val ipd = 0.063f

        // 1. 先平滑建立近距减压（~+5.5°）
        var nowMs = 1_000L
        repeat(45) {
            controller.onStereoFrameMeasured(
                rawCenterDispDeg = 22.0f,
                confidence = 0.90f,
                lrcOk = true,
                userIpdMeters = ipd,
                config = cfg,
                nowMs = nowMs,
                matchedPatchCount = 10,
                totalPatchCount = 12,
                activeZone = StereoDisparityAnalyzer.ZONE_LOWER
            )
            nowMs += 85L
            repeat(5) { controller.tickSmooth(1f / 60f) }
        }
        assertTrue("Expected established close-up relief >= 5.0°", controller.currentAutofocusOffsetDeg >= 5.0f)

        // 2. 跳转至远景（2.4°）：0 tick 瞬时归 0.0°，绝不等待 900ms 峰值保持或 1.8°/s 缓降
        val farMeasurement = AutofocusFrameMeasurement(
            rawCenterDispDeg = 2.4f,
            confidence = 0.92f,
            lrcOk = true,
            hasSufficientTexture = true,
            matchedPatchCount = 11,
            totalPatchCount = 12,
            activeZone = StereoDisparityAnalyzer.ZONE_CENTER
        )
        val snappedFar = controller.snapImmediatelyAfterSeek(farMeasurement, ipd, cfg, nowMs)
        assertEquals(0f, snappedFar, 1e-6f)
        assertEquals(0f, controller.currentAutofocusOffsetDeg, 1e-6f)
        val farSnap = controller.snapshot()
        assertFalse(farSnap.isReliefActive)
        assertEquals(CloseUpAutofocusController.STATUS_STANDBY_FAR, farSnap.statusReason)
        assertEquals(2.4f, farSnap.rawDisparityDeg!!, 1e-5f)

        // 3. 从 0.0° 跳转至极近距（30.0°）：0 tick 瞬时切入 STANDARD 上限 +6.0°
        nowMs += 500L
        val closeMeasurement = AutofocusFrameMeasurement(
            rawCenterDispDeg = 30.0f,
            confidence = 0.88f,
            lrcOk = true,
            hasSufficientTexture = true,
            matchedPatchCount = 9,
            totalPatchCount = 12,
            activeZone = StereoDisparityAnalyzer.ZONE_LOWER
        )
        val snappedClose = controller.snapImmediatelyAfterSeek(closeMeasurement, ipd, cfg, nowMs)
        assertEquals(VrAutofocusStrength.STANDARD.maxReliefDeg, snappedClose, 1e-5f)
        assertEquals(VrAutofocusStrength.STANDARD.maxReliefDeg, controller.currentAutofocusOffsetDeg, 1e-5f)
        val closeSnap = controller.snapshot()
        assertTrue(closeSnap.isReliefActive)
        assertEquals(CloseUpAutofocusController.STATUS_RELIEF_ACTIVE, closeSnap.statusReason)
        assertEquals(StereoDisparityAnalyzer.ZONE_LOWER, closeSnap.activeZone)

        // 4. 跳转至黑场/无特征过渡帧：立即清零旧的 +6.0° 残留，并在 800ms 瞬时窗内对首个有效近距帧一步到位
        nowMs += 500L
        val darkMeasurement = AutofocusFrameMeasurement(
            rawCenterDispDeg = 0f,
            confidence = 0f,
            lrcOk = false,
            hasSufficientTexture = false,
            matchedPatchCount = 0,
            totalPatchCount = 12,
            activeZone = ""
        )
        val snappedDark = controller.snapImmediatelyAfterSeek(darkMeasurement, ipd, cfg, nowMs)
        assertEquals(0f, snappedDark, 1e-6f)
        assertEquals(0f, controller.currentAutofocusOffsetDeg, 1e-6f)
        assertEquals(CloseUpAutofocusController.STATUS_WEAK_SIGNAL_DECAY, controller.snapshot().statusReason)
        assertNull(controller.snapshot().rawDisparityDeg)

        // 黑场后 350ms（<= 800ms 瞬时窗）首个有效近距帧到达 -> 立即一步切入 +6.0°
        nowMs += 350L
        controller.onStereoFrameMeasured(closeMeasurement, ipd, cfg, nowMs)
        assertEquals(VrAutofocusStrength.STANDARD.maxReliefDeg, controller.currentAutofocusOffsetDeg, 1e-5f)
        assertEquals(CloseUpAutofocusController.STATUS_RELIEF_ACTIVE, controller.snapshot().statusReason)

        // 瞬时窗已消费：紧接着的正常播放帧（即使读到远景）走电影级 900ms 峰值保持 + 缓降，绝不突变！
        nowMs += 85L
        controller.onStereoFrameMeasured(farMeasurement, ipd, cfg, nowMs)
        controller.tickSmooth(1f / 60f)
        assertEquals(VrAutofocusStrength.STANDARD.maxReliefDeg, controller.currentAutofocusOffsetDeg, 0.05f)

        // 5. 若黑场后超过 800ms 才出现首个有效帧：瞬时窗已过期，恢复正常 4.0°/s 平滑爬坡而非跳变
        nowMs += 1_000L
        controller.snapImmediatelyAfterSeek(darkMeasurement, ipd, cfg, nowMs)
        assertEquals(0f, controller.currentAutofocusOffsetDeg, 1e-6f)
        nowMs += CloseUpAutofocusController.POST_SEEK_INSTANT_WINDOW_MS + 150L
        controller.onStereoFrameMeasured(closeMeasurement, ipd, cfg, nowMs)
        assertEquals("Expired post-seek window must not snap instantaneously", 0f, controller.currentAutofocusOffsetDeg, 1e-6f)
        val afterOneFrame = controller.tickSmooth(1f / 60f)
        assertTrue("Expected smooth attack <= 4.0 deg/s after window expiry, got $afterOneFrame", afterOneFrame > 0f && afterOneFrame <= 4.05f / 60f)
    }

    @Test
    fun `autofocus stays completely silent at normal and far distances and reports standby telemetry`() {
        val controller = CloseUpAutofocusController()
        assertEquals(CloseUpAutofocusController.STATUS_DISABLED, controller.snapshot().statusReason)
        assertEquals("", controller.snapshot().activeZone)

        val cfg = VrAutofocusConfig(enabled = true, strength = VrAutofocusStrength.STANDARD)
        val ipd = 0.063f

        // 连续 30 帧在 0.7m–3.0m 之间波动（均小于标准档 0.62m 的 5.82° 舒适门限）
        val normalDisps = floatArrayOf(1.2f, 2.4f, 3.8f, 4.5f, 2.9f, 5.4f)
        for (i in 0 until 30) {
            val d = normalDisps[i % normalDisps.size]
            controller.onStereoFrameMeasured(
                rawCenterDispDeg = d,
                confidence = 0.90f,
                lrcOk = true,
                userIpdMeters = ipd,
                config = cfg,
                nowMs = 1_000L + i * 100L,
                matchedPatchCount = 11,
                totalPatchCount = 12,
                activeZone = StereoDisparityAnalyzer.ZONE_CENTER
            )
            repeat(6) {
                assertEquals(0f, controller.tickSmooth(1f / 60f), 1e-6f)
            }
        }
        val snap = controller.snapshot()
        assertFalse(snap.isReliefActive)
        assertEquals(CloseUpAutofocusController.STATUS_STANDBY_FAR, snap.statusReason)
        assertEquals(StereoDisparityAnalyzer.ZONE_CENTER, snap.activeZone)
        assertEquals(5.4f, snap.rawDisparityDeg!!, 1e-5f)
        assertEquals(5.4f, snap.residualDisparityDeg!!, 1e-5f)
        assertEquals(11, snap.matchedPatchCount)
        assertEquals(12, snap.totalPatchCount)
        assertNotNull(snap.estimatedDistanceMeters)
    }

    @Test
    fun `autofocus cinema damping enforces 4_0 attack, 900ms downward peak-hold anti-pumping, 6_0 cap, and 1_8 release`() {
        val controller = CloseUpAutofocusController()
        val cfg = VrAutofocusConfig(enabled = true, strength = VrAutofocusStrength.STANDARD)
        val ipd = 0.063f
        val comfortDeg = VideoStereoShaderMath.disparityDegFromDistance(cfg.strength.comfortDistanceMeters, ipd)
        val closeUpDisp = 18.0f // ~20cm 贴脸
        val expectedTarget = ((closeUpDisp - comfortDeg) * cfg.strength.reliefFactor * 0.5f)
            .coerceIn(0f, cfg.strength.maxReliefDeg)

        // 1. Attack 阶段：验证 0.45 柔焦置信度生效，角速度严格 <= 4.0°/s，丝滑收敛至目标值
        var nowMs = 1_000L
        var prev = 0f
        var maxAttackRate = 0f
        for (step in 0 until 40) {
            controller.onStereoFrameMeasured(
                rawCenterDispDeg = closeUpDisp,
                confidence = 0.45f,
                lrcOk = true,
                userIpdMeters = ipd,
                config = cfg,
                nowMs = nowMs,
                matchedPatchCount = 8,
                totalPatchCount = 12,
                activeZone = StereoDisparityAnalyzer.ZONE_LOWER
            )
            nowMs += 85L
            repeat(5) {
                val next = controller.tickSmooth(1f / 60f)
                val rate = (next - prev) / (1f / 60f)
                if (rate > maxAttackRate) maxAttackRate = rate
                assertTrue("Attack slew rate exceeded 4.0 deg/s: $rate", rate <= 4.05f)
                assertTrue("Attack should be non-decreasing", next >= prev - 1e-5f)
                prev = next
            }
        }
        assertTrue("Expected smooth cinema attack rate in 2.5..4.0 deg/s, got $maxAttackRate", maxAttackRate in 2.5f..4.05f)
        assertEquals(expectedTarget, controller.currentAutofocusOffsetDeg, 0.20f)
        val settledAt20cm = controller.currentAutofocusOffsetDeg
        assertEquals(StereoDisparityAnalyzer.ZONE_LOWER, controller.snapshot().activeZone)

        // 2. 下调峰值保持（900ms）防拉风箱验证：短暂连续 700ms 跳回背景 2.4° 时，减压量绝不可掉头骤降
        for (dipStep in 0 until 7) {
            controller.onStereoFrameMeasured(2.4f, 0.90f, true, ipd, cfg, nowMs, 10, 12, StereoDisparityAnalyzer.ZONE_UPPER)
            nowMs += 100L
            repeat(6) { controller.tickSmooth(1f / 60f) }
        }
        assertEquals(
            "900ms peak-hold must prevent pumping dip during brief background reading",
            settledAt20cm,
            controller.currentAutofocusOffsetDeg,
            0.08f
        )

        // 近距帧重新出现 -> 重置下调峰值保持计时器
        repeat(5) {
            controller.onStereoFrameMeasured(closeUpDisp, 0.90f, true, ipd, cfg, nowMs, 9, 12, StereoDisparityAnalyzer.ZONE_LOWER)
            nowMs += 85L
            repeat(5) { controller.tickSmooth(1f / 60f) }
        }
        assertEquals(settledAt20cm, controller.currentAutofocusOffsetDeg, 0.08f)

        // 3. 极近距触顶验证（STANDARD v4 6.0° 护眼上限）
        for (step in 0 until 35) {
            controller.onStereoFrameMeasured(45.0f, 0.92f, true, ipd, cfg, nowMs, 9, 12, StereoDisparityAnalyzer.ZONE_LOWER)
            nowMs += 85L
            repeat(5) { controller.tickSmooth(1f / 60f) }
        }
        assertEquals(cfg.strength.maxReliefDeg, controller.currentAutofocusOffsetDeg, 0.20f)

        // 4. 持续回到正常中景 1.5m (2.4°)：超过 900ms 保持后平滑释放，角速度严格 <= 1.8°/s 且最终干净归 0°
        prev = controller.currentAutofocusOffsetDeg
        var maxReleaseRate = 0f
        for (step in 0 until 170) {
            controller.onStereoFrameMeasured(2.4f, 0.92f, true, ipd, cfg, nowMs, 11, 12, StereoDisparityAnalyzer.ZONE_CENTER)
            nowMs += 85L
            repeat(5) {
                val next = controller.tickSmooth(1f / 60f)
                val releaseRate = (prev - next) / (1f / 60f)
                if (releaseRate > maxReleaseRate) maxReleaseRate = releaseRate
                assertTrue("Release slew rate exceeded 1.8 deg/s: $releaseRate", releaseRate <= 1.85f)
                prev = next
            }
        }
        assertTrue("Expected smooth release rate <= 1.8 deg/s, got $maxReleaseRate", maxReleaseRate in 1.0f..1.85f)
        assertEquals(0f, controller.currentAutofocusOffsetDeg, 0.01f)
        val settledSnap = controller.snapshot()
        assertFalse(settledSnap.isReliefActive)
        assertEquals(CloseUpAutofocusController.STATUS_STANDBY_FAR, settledSnap.statusReason)
    }

    @Test
    fun `autofocus 5-sample median blocks 2-frame spikes and 0_65 deg deadband blocks micro jitter`() {
        val controller = CloseUpAutofocusController()
        val cfg = VrAutofocusConfig(enabled = true, strength = VrAutofocusStrength.STANDARD)

        // 单帧与双帧异常尖峰必须被 5 帧滑动中值完全滤除
        val spikeSeq = floatArrayOf(2.4f, 22.0f, 2.4f, 22.0f, 2.4f)
        for (i in spikeSeq.indices) {
            controller.onStereoFrameMeasured(spikeSeq[i], 0.9f, true, 0.063f, cfg, 1_000L + i * 85L)
            repeat(5) { controller.tickSmooth(1f / 60f) }
        }
        assertEquals(0f, controller.currentAutofocusOffsetDeg, 1e-5f)

        // 稳定进入近距减压态后，施加小幅抖动（对应目标变化 < ±0.65°），验证迟滞死区锁死目标零呼吸感
        var nowMs = 2_000L
        repeat(40) {
            controller.onStereoFrameMeasured(17.0f, 0.9f, true, 0.063f, cfg, nowMs)
            nowMs += 85L
            repeat(5) { controller.tickSmooth(1f / 60f) }
        }
        val settled = controller.currentAutofocusOffsetDeg
        assertTrue("Expected settled relief > 3.5°, got $settled", settled > 3.5f)

        // 17.0° ± 1.4° 抖动 => rawTarget 变化仅 ±0.49° < 0.65° 死区，必须丝毫不动
        val jitterValues = floatArrayOf(18.4f, 15.6f, 18.2f, 15.8f, 18.4f, 15.6f)
        for (j in jitterValues) {
            controller.onStereoFrameMeasured(j, 0.9f, true, 0.063f, cfg, nowMs)
            nowMs += 85L
            repeat(5) { controller.tickSmooth(1f / 60f) }
            assertEquals("Deadband should hold steady without breathing", settled, controller.currentAutofocusOffsetDeg, 0.06f)
        }
    }

    @Test
    fun `autofocus holds 1500ms in deep close-up and 1000ms normally then decays gently at 1_2 deg per sec`() {
        val controller = CloseUpAutofocusController()
        val cfg = VrAutofocusConfig(enabled = true, strength = VrAutofocusStrength.STANDARD)

        // 场景 A：深度贴脸（offset >= 2.5° -> ~+4.3°）启用 1500ms 加强保护
        var nowMs = 1_000L
        repeat(40) {
            controller.onStereoFrameMeasured(18.0f, 0.92f, true, 0.063f, cfg, nowMs, 9, 12, StereoDisparityAnalyzer.ZONE_LOWER)
            nowMs += 85L
            repeat(5) { controller.tickSmooth(1f / 60f) }
        }
        val activeLevel = controller.currentAutofocusOffsetDeg
        assertTrue("Expected deep close-up offset >= 3.8°, got $activeLevel", activeLevel >= 3.8f)
        assertEquals(CloseUpAutofocusController.STATUS_RELIEF_ACTIVE, controller.snapshot().statusReason)

        // 丢失置信度 1350ms（超过常规 1000ms，但仍在深度贴脸 1500ms 保护期内）：纹丝不动并上报「保持缓冲」
        val lossStartMs = nowMs
        for (step in 1..13) {
            controller.onStereoFrameMeasured(0f, 0.20f, false, 0.063f, cfg, lossStartMs + step * 100L, 0, 12)
            repeat(6) { controller.tickSmooth(1f / 60f) }
        }
        controller.onStereoFrameMeasured(0f, 0.20f, false, 0.063f, cfg, lossStartMs + 1_350L, 0, 12)
        repeat(3) { controller.tickSmooth(1f / 60f) }
        assertEquals(activeLevel, controller.currentAutofocusOffsetDeg, 0.10f)
        val holdSnap = controller.snapshot()
        assertEquals(CloseUpAutofocusController.STATUS_HOLD_BUFFER, holdSnap.statusReason)
        assertEquals(0, holdSnap.matchedPatchCount)
        assertEquals(12, holdSnap.totalPatchCount)

        // 持续丢失超过 1500ms 后进入 τ = 2.50s / max 1.2°/s 慢阻尼回落并上报「信号弱回落」
        controller.onStereoFrameMeasured(0f, 0.20f, false, 0.063f, cfg, lossStartMs + 1_600L, 0, 12)
        var prev = controller.currentAutofocusOffsetDeg
        repeat(60) {
            val next = controller.tickSmooth(1f / 60f)
            val decayRate = (prev - next) / (1f / 60f)
            assertTrue("Decay slew rate exceeded 1.2 deg/s: $decayRate", decayRate <= 1.25f)
            prev = next
        }
        val after1SecDecay = controller.currentAutofocusOffsetDeg
        assertTrue(
            "Expected ultra-gentle decay after 1s (~68-82% remaining), got $after1SecDecay vs $activeLevel",
            after1SecDecay < activeLevel * 0.85f && after1SecDecay > activeLevel * 0.65f
        )
        val decaySnap = controller.snapshot()
        assertEquals(CloseUpAutofocusController.STATUS_WEAK_SIGNAL_DECAY, decaySnap.statusReason)
        assertEquals("", decaySnap.activeZone)
        assertNull(decaySnap.rawDisparityDeg)
        assertNull(decaySnap.residualDisparityDeg)
        assertNull(decaySnap.estimatedDistanceMeters)

        // 场景 B：轻度近距（offset < 2.5° -> ~1.5°）采用常规 1000ms 失锁保持
        controller.reset()
        var mildMs = 10_000L
        repeat(35) {
            controller.onStereoFrameMeasured(10.0f, 0.92f, true, 0.063f, cfg, mildMs, 9, 12, StereoDisparityAnalyzer.ZONE_CENTER)
            mildMs += 85L
            repeat(5) { controller.tickSmooth(1f / 60f) }
        }
        val mildLevel = controller.currentAutofocusOffsetDeg
        assertTrue("Expected mild close-up offset in 1.1..2.1°, got $mildLevel", mildLevel in 1.1f..2.1f)
        controller.onStereoFrameMeasured(0f, 0.15f, false, 0.063f, cfg, mildMs + 800L, 0, 12)
        assertEquals(CloseUpAutofocusController.STATUS_HOLD_BUFFER, controller.snapshot().statusReason)
        controller.onStereoFrameMeasured(0f, 0.15f, false, 0.063f, cfg, mildMs + 1_100L, 0, 12)
        assertEquals(CloseUpAutofocusController.STATUS_WEAK_SIGNAL_DECAY, controller.snapshot().statusReason)

        // 关闭开关立即复位归零并上报「未开启」
        controller.onStereoFrameMeasured(18.0f, 0.92f, true, 0.063f, cfg.copy(enabled = false), mildMs + 2_000L, 9, 12)
        assertEquals(0f, controller.currentAutofocusOffsetDeg, 1e-6f)
        val offSnap = controller.snapshot()
        assertFalse(offSnap.isReliefActive)
        assertEquals(CloseUpAutofocusController.STATUS_DISABLED, offSnap.statusReason)
        assertEquals("", offSnap.activeZone)
        assertEquals(0, offSnap.matchedPatchCount)
        assertEquals(0, offSnap.totalPatchCount)
    }

    @Test
    fun `reused StereoDisparityAnalyzer integral tables produce identical results across alternating scenes`() {
        val analyzer = StereoDisparityAnalyzer()
        val closeScene = renderUniformStereoPlane(dispPx = 14.25f, verticalDyPx = 0f)
        val flatBlack = ByteArray(StereoDisparityAnalyzer.ROI_RGBA_BYTES)
        val farScene = renderUniformStereoPlane(dispPx = 3.60f, verticalDyPx = 0f)

        val close1 = analyzer.analyzeAutofocusFrame(closeScene)
        val dark = analyzer.analyzeAutofocusFrame(flatBlack)
        val far1 = analyzer.analyzeAutofocusFrame(farScene)
        val close2 = analyzer.analyzeAutofocusFrame(closeScene)
        val far2 = analyzer.analyzeAutofocusFrame(farScene)

        assertTrue(close1.lrcOk)
        assertFalse(dark.lrcOk)
        assertEquals(0, dark.matchedPatchCount)
        assertTrue(far1.lrcOk)

        assertEquals(14.25f * StereoDisparityAnalyzer.DEG_PER_PX_X, close1.rawCenterDispDeg, 0.35f)
        assertEquals(3.60f * StereoDisparityAnalyzer.DEG_PER_PX_X, far1.rawCenterDispDeg, 0.35f)
        assertEquals(close1.rawCenterDispDeg, close2.rawCenterDispDeg, 1e-6f)
        assertEquals(close1.confidence, close2.confidence, 1e-6f)
        assertEquals(far1.rawCenterDispDeg, far2.rawCenterDispDeg, 1e-6f)
        assertEquals(far1.confidence, far2.confidence, 1e-6f)
    }

    // =========================================================================
    // Synthetic Binocular Image Generators (GL bottom-up, 256×64 RGBA)
    // =========================================================================

    private fun renderUniformStereoPlane(
        dispPx: Float,
        verticalDyPx: Float
    ): ByteArray {
        val rgba = ByteArray(StereoDisparityAnalyzer.ROI_RGBA_BYTES)
        for (y in 0 until StereoDisparityAnalyzer.ROI_EYE_HEIGHT) {
            for (x in 0 until StereoDisparityAnalyzer.ROI_EYE_WIDTH) {
                val lumaL = sampleRichPattern(x - dispPx * 0.5f, y + verticalDyPx * 0.5f, seed = 11f)
                val lumaR = sampleRichPattern(x + dispPx * 0.5f, y - verticalDyPx * 0.5f, seed = 11f)
                setRgbaPixel(rgba, x, y, lumaL, lumaL, lumaL)
                setRgbaPixel(rgba, x + 128, y, lumaR, lumaR, lumaR)
            }
        }
        return rgba
    }

    /**
     * 合成单侧贴耳耳语场景：
     * - 仅在侧边 `earCenterX`（左 `53` 对应 `cx=54`，右 `75` 对应 `cx=74`）的中部两行（`y ∈ [20..44]`）出现高视差 `earDispPx` 贴耳前景；
     * - 上下房间墙（`cy=14, cy=50`）与中心走廊呈现远处房间背景 `bgDispPx`（`~4 px`）。
     */
    private fun renderSideEdgeEarWhisperScene(
        bgDispPx: Float,
        earDispPx: Float,
        earCenterX: Float
    ): ByteArray {
        val rgba = ByteArray(StereoDisparityAnalyzer.ROI_RGBA_BYTES)
        val halfW = 9f
        val halfH = 12f
        val earCenterY = 32f
        for (y in 0 until StereoDisparityAnalyzer.ROI_EYE_HEIGHT) {
            for (x in 0 until StereoDisparityAnalyzer.ROI_EYE_WIDTH) {
                val lEarX = x - (earCenterX + earDispPx * 0.5f)
                val lEarY = y - earCenterY
                val lumaL = if (abs(lEarX) <= halfW && abs(lEarY) <= halfH) {
                    sampleRichPattern(lEarX + 40f, lEarY + 40f, seed = 83f)
                } else {
                    sampleRichPattern(x - bgDispPx * 0.5f, y.toFloat(), seed = 17f)
                }
                setRgbaPixel(rgba, x, y, lumaL, lumaL, lumaL)

                val rEarX = x - (earCenterX - earDispPx * 0.5f)
                val rEarY = y - earCenterY
                val lumaR = if (abs(rEarX) <= halfW && abs(rEarY) <= halfH) {
                    sampleRichPattern(rEarX + 40f, rEarY + 40f, seed = 83f)
                } else {
                    sampleRichPattern(x + bgDispPx * 0.5f, y.toFloat(), seed = 17f)
                }
                setRgbaPixel(rgba, x + 128, y, lumaR, lumaR, lumaR)
            }
        }
        return rgba
    }

    /**
     * 合成纯单侧边缘近距入侵画面：背景全平灰（42），仅 `x_cyc ∈ [edgeMinX..edgeMaxX]` 具备高视差纹理，
     * 中心列 `cx=64` 与对侧列均无任何纹理。
     */
    private fun renderUnilateralOnlyEdgeScene(
        edgeDispPx: Float,
        edgeMinX: Float,
        edgeMaxX: Float
    ): ByteArray {
        val rgba = ByteArray(StereoDisparityAnalyzer.ROI_RGBA_BYTES)
        for (y in 0 until StereoDisparityAnalyzer.ROI_EYE_HEIGHT) {
            for (x in 0 until StereoDisparityAnalyzer.ROI_EYE_WIDTH) {
                val lCycX = x - edgeDispPx * 0.5f
                val lumaL = if (lCycX in edgeMinX..edgeMaxX && y in 16..48) {
                    sampleRichPattern(lCycX, y.toFloat(), seed = 67f)
                } else {
                    42
                }
                setRgbaPixel(rgba, x, y, lumaL, lumaL, lumaL)

                val rCycX = x + edgeDispPx * 0.5f
                val lumaR = if (rCycX in edgeMinX..edgeMaxX && y in 16..48) {
                    sampleRichPattern(rCycX, y.toFloat(), seed = 67f)
                } else {
                    42
                }
                setRgbaPixel(rgba, x + 128, y, lumaR, lumaR, lumaR)
            }
        }
        return rgba
    }

    /**
     * 合成双侧贴脸平滑中心画面：中心列 `x_cyc ∈ [55..72]` 为无纹理光滑肤色（190），
     * 左右两颊/鬓角（`[38..54]` 与 `[73..89]`）以相同近距视差 `dispPx` 同步入画。
     */
    private fun renderBilateralSmoothCenterKissingScene(dispPx: Float): ByteArray {
        val rgba = ByteArray(StereoDisparityAnalyzer.ROI_RGBA_BYTES)
        for (y in 0 until StereoDisparityAnalyzer.ROI_EYE_HEIGHT) {
            for (x in 0 until StereoDisparityAnalyzer.ROI_EYE_WIDTH) {
                val lCycX = x - dispPx * 0.5f
                val lumaL = when {
                    lCycX in 38f..54f -> sampleRichPattern(lCycX, y.toFloat(), seed = 11f)
                    lCycX in 73f..89f -> sampleRichPattern(lCycX, y.toFloat(), seed = 73f)
                    else -> 190
                }
                setRgbaPixel(rgba, x, y, lumaL, lumaL, lumaL)

                val rCycX = x + dispPx * 0.5f
                val lumaR = when {
                    rCycX in 38f..54f -> sampleRichPattern(rCycX, y.toFloat(), seed = 11f)
                    rCycX in 73f..89f -> sampleRichPattern(rCycX, y.toFloat(), seed = 73f)
                    else -> 190
                }
                setRgbaPixel(rgba, x + 128, y, lumaR, lumaR, lumaR)
            }
        }
        return rgba
    }

    /**
     * 合成「左眼右下、右眼左下」的 `<10cm` 极近距贴脸接吻画面（支持独立设置人脸鱼眼垂直切变与背景垂直偏移）。
     */
    private fun renderBottomCenterExtremeKissingScene(
        kissDispPx: Float,
        bgDispPx: Float,
        kissCenterY: Float,
        verticalDyPx: Float,
        bgVerticalDyPx: Float = verticalDyPx
    ): ByteArray {
        val rgba = ByteArray(StereoDisparityAnalyzer.ROI_RGBA_BYTES)
        val halfW = 28f
        val halfH = 11f

        for (y in 0 until StereoDisparityAnalyzer.ROI_EYE_HEIGHT) {
            for (x in 0 until StereoDisparityAnalyzer.ROI_EYE_WIDTH) {
                val lFx = x - (64f + kissDispPx * 0.5f)
                val lFy = y - (kissCenterY - verticalDyPx * 0.5f)
                val lumaL = if (abs(lFx) <= halfW && abs(lFy) <= halfH) {
                    sampleRichPattern(lFx + 64f, lFy + 20f, seed = 71f)
                } else {
                    sampleRichPattern(x - bgDispPx * 0.5f, y + bgVerticalDyPx * 0.5f, seed = 29f)
                }
                setRgbaPixel(rgba, x, y, lumaL, lumaL, lumaL)

                val rFx = x - (64f - kissDispPx * 0.5f)
                val rFy = y - (kissCenterY + verticalDyPx * 0.5f)
                val lumaR = if (abs(rFx) <= halfW && abs(rFy) <= halfH) {
                    sampleRichPattern(rFx + 64f, rFy + 20f, seed = 71f)
                } else {
                    sampleRichPattern(x + bgDispPx * 0.5f, y - bgVerticalDyPx * 0.5f, seed = 29f)
                }
                setRgbaPixel(rgba, x + 128, y, lumaR, lumaR, lumaR)
            }
        }
        return rgba
    }

    private fun renderSceneWithSinglePatchOutlier(
        baseDispPx: Float,
        outlierDispPx: Float,
        outlierCenterX: Float,
        outlierCenterY: Float
    ): ByteArray {
        val rgba = ByteArray(StereoDisparityAnalyzer.ROI_RGBA_BYTES)
        val halfW = 7f
        val halfH = 6f
        for (y in 0 until StereoDisparityAnalyzer.ROI_EYE_HEIGHT) {
            for (x in 0 until StereoDisparityAnalyzer.ROI_EYE_WIDTH) {
                val lOutX = x - (outlierCenterX + outlierDispPx * 0.5f)
                val lOutY = y - outlierCenterY
                val lumaL = if (abs(lOutX) <= halfW && abs(lOutY) <= halfH) {
                    sampleRichPattern(lOutX + 30f, lOutY + 30f, seed = 91f)
                } else {
                    sampleRichPattern(x - baseDispPx * 0.5f, y.toFloat(), seed = 23f)
                }
                setRgbaPixel(rgba, x, y, lumaL, lumaL, lumaL)

                val rOutX = x - (outlierCenterX - outlierDispPx * 0.5f)
                val rOutY = y - outlierCenterY
                val lumaR = if (abs(rOutX) <= halfW && abs(rOutY) <= halfH) {
                    sampleRichPattern(rOutX + 30f, rOutY + 30f, seed = 91f)
                } else {
                    sampleRichPattern(x + baseDispPx * 0.5f, y.toFloat(), seed = 23f)
                }
                setRgbaPixel(rgba, x + 128, y, lumaR, lumaR, lumaR)
            }
        }
        return rgba
    }

    private fun renderCurvedApproachingFace(
        faceCenterX: Float,
        faceCenterY: Float,
        peakDispPx: Float,
        edgeDispPx: Float,
        bgDispPx: Float
    ): ByteArray {
        val w = StereoDisparityAnalyzer.ROI_EYE_WIDTH
        val h = StereoDisparityAnalyzer.ROI_EYE_HEIGHT
        val leftBuf = IntArray(w * h)
        val rightBuf = IntArray(w * h)
        val leftDepth = FloatArray(w * h) { Float.NEGATIVE_INFINITY }
        val rightDepth = FloatArray(w * h) { Float.NEGATIVE_INFINITY }

        for (y in 0 until h) {
            for (x in 0 until w) {
                leftBuf[y * w + x] = sampleRichPattern(x - bgDispPx * 0.5f, y.toFloat(), seed = 53f)
                rightBuf[y * w + x] = sampleRichPattern(x + bgDispPx * 0.5f, y.toFloat(), seed = 53f)
            }
        }

        val rx = 18f
        val ry = 20f
        val subSteps = 3
        for (sy in -20 * subSteps..20 * subSteps) {
            val fy = sy.toFloat() / subSteps
            for (sx in -18 * subSteps..18 * subSteps) {
                val fx = sx.toFloat() / subSteps
                val ell = (fx / rx) * (fx / rx) + (fy / ry) * (fy / ry)
                if (ell > 1.0f) continue

                val dome = sqrt((1.0f - ell).coerceAtLeast(0f).toDouble()).toFloat()
                val localDisp = edgeDispPx + (peakDispPx - edgeDispPx) * dome
                val intensity = sampleFaceIntensity(fx * (20f / rx), fy * (23f / ry))

                val lx = (faceCenterX + fx + localDisp * 0.5f).toInt()
                val ly = (faceCenterY + fy).toInt()
                if (lx in 0 until w && ly in 0 until h) {
                    val idx = ly * w + lx
                    if (localDisp >= leftDepth[idx]) {
                        leftDepth[idx] = localDisp
                        leftBuf[idx] = intensity
                    }
                }

                val rxPx = (faceCenterX + fx - localDisp * 0.5f).toInt()
                val ryPx = (faceCenterY + fy).toInt()
                if (rxPx in 0 until w && ryPx in 0 until h) {
                    val idx = ryPx * w + rxPx
                    if (localDisp >= rightDepth[idx]) {
                        rightDepth[idx] = localDisp
                        rightBuf[idx] = intensity
                    }
                }
            }
        }

        val rgba = ByteArray(StereoDisparityAnalyzer.ROI_RGBA_BYTES)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val l = leftBuf[y * w + x]
                val r = rightBuf[y * w + x]
                setRgbaPixel(rgba, x, y, l, l, l)
                setRgbaPixel(rgba, x + w, y, r, r, r)
            }
        }
        return rgba
    }

    private fun renderCloseUpFaceWithTwoEyes(
        dispPx: Float,
        verticalDyPx: Float
    ): ByteArray {
        val rgba = ByteArray(StereoDisparityAnalyzer.ROI_RGBA_BYTES)
        for (y in 0 until StereoDisparityAnalyzer.ROI_EYE_HEIGHT) {
            for (x in 0 until StereoDisparityAnalyzer.ROI_EYE_WIDTH) {
                val lx = x - (64f + dispPx * 0.5f)
                val ly = y - (32f - verticalDyPx * 0.5f)
                val lumaL = sampleFaceIntensity(lx, ly)
                setRgbaPixel(rgba, x, y, lumaL, lumaL, lumaL)

                val rx = x - (64f - dispPx * 0.5f)
                val ry = y - (32f + verticalDyPx * 0.5f)
                val lumaR = sampleFaceIntensity(rx, ry)
                setRgbaPixel(rgba, x + 128, y, lumaR, lumaR, lumaR)
            }
        }
        return rgba
    }

    private fun sampleFaceIntensity(fx: Float, fy: Float): Int {
        val ell = (fx / 20f) * (fx / 20f) + (fy / 23f) * (fy / 23f)
        if (ell > 1.0f) return 32

        var v = 185f - 28f * ell
        val leftEyeDist = hypot((fx + 7f).toDouble(), (fy - 5f).toDouble()).toFloat()
        val rightEyeDist = hypot((fx - 7f).toDouble(), (fy - 5f).toDouble()).toFloat()
        if (leftEyeDist < 3.2f) v = if (leftEyeDist < 1.6f) 20f else 235f
        if (rightEyeDist < 3.2f) v = if (rightEyeDist < 1.6f) 20f else 235f

        if (fy in 9.5f..11.5f && (fx in -11f..-3f || fx in 3f..11f)) v = 45f
        if (abs(fx) < 1.8f && fy in -4f..6f) v = 225f
        if (abs(fx - 2.6f) < 1.2f && fy in -4f..4f) v = 120f
        if (abs(fx) < 6.5f && fy in -12.5f..-9.0f) v = 78f
        v += 12f * sin(fx * 0.55f + 0.3f) * cos(fy * 0.42f)
        return v.toInt().coerceIn(0, 255)
    }

    private fun sampleRichPattern(u: Float, v: Float, seed: Float): Int {
        val w1 = sin((u * 0.27f + seed * 0.13f).toDouble()) * cos((v * 0.19f + seed * 0.07f).toDouble())
        val w2 = sin((u * 0.61f - v * 0.31f + seed).toDouble())
        val w3 = cos((u * 0.11f * u * 0.015f + v * 0.43f + seed * 0.3f).toDouble())
        val bar = if (sin((u * 0.17f + v * 0.05f + seed * 0.5f).toDouble()) > 0.35) 0.5 else -0.3
        val value = 128.0 + 48.0 * w1 + 36.0 * w2 + 28.0 * w3 + 32.0 * bar
        return value.toInt().coerceIn(0, 255)
    }

    private fun setRgbaPixel(buf: ByteArray, x: Int, y: Int, r: Int, g: Int, b: Int) {
        val idx = (y * StereoDisparityAnalyzer.ROI_TOTAL_WIDTH + x) * 4
        buf[idx] = r.toByte()
        buf[idx + 1] = g.toByte()
        buf[idx + 2] = b.toByte()
        buf[idx + 3] = 255.toByte()
    }
}
