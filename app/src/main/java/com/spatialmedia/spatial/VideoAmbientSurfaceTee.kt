package com.spatialmedia.spatial

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLES30
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import android.view.Surface
import androidx.media3.common.C
import com.spatialmedia.domain.HdrToneMapMode
import com.spatialmedia.domain.StereoLayout
import com.spatialmedia.domain.VideoColorConfig
import com.spatialmedia.domain.VideoProjection
import com.spatialmedia.domain.VrAutofocusConfig
import com.spatialmedia.domain.VrStereoRuntimeSnapshot
import com.spatialmedia.player.CloseUpAutofocusController
import com.spatialmedia.player.DetectedVideoColorInfo
import com.spatialmedia.player.StereoDisparityAnalyzer
import com.spatialmedia.player.StereoUvShift
import com.spatialmedia.player.VideoColorDetector
import com.spatialmedia.player.VideoStereoShaderMath
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.pow

/**
 * 传入 GLES 3.0 实时视频着色器的解析后色彩管线参数（纯 Kotlin，可直接 JVM 单测）。
 */
data class VideoColorRenderParams(
    val transferMode: Int = TRANSFER_SDR,
    val isBt2020: Boolean = false,
    val outputMode: Int = OUTPUT_SDR_SRGB,
    val hdrPeakNits: Float = VideoColorConfig.DEFAULT_HDR_PEAK_NITS,
    val exposure: Float = VideoColorConfig.DEFAULT_EXPOSURE,
    val contrast: Float = VideoColorConfig.DEFAULT_CONTRAST,
    val saturation: Float = VideoColorConfig.DEFAULT_SATURATION,
    val gamma: Float = VideoColorConfig.DEFAULT_GAMMA,
    val bypassColorPipeline: Boolean = true
) {
    companion object {
        const val TRANSFER_SDR = 0
        const val TRANSFER_PQ = 1
        const val TRANSFER_HLG = 2

        /** 输出至 8-bit sRGB Rec.709（含完整 HDR→SDR 色调映射） */
        const val OUTPUT_SDR_SRGB = 0
        /** 输出至 10-bit BT.2020 ST.2084 PQ 原生 HDR EGL 表面 */
        const val OUTPUT_NATIVE_PQ = 1
        /** 输出至 10-bit BT.2020 HLG 原生 HDR EGL 表面 */
        const val OUTPUT_NATIVE_HLG = 2
    }
}

/**
 * 纯 Kotlin 视频 HDR 色调映射与 GPU 管线启用决策器（可供 `MainActivity`、`VideoAmbientSurfaceTee` 与 JVM 单测共用）。
 */
object VideoColorPipelinePolicy {

    /**
     * 决定主视频 EGL 窗口是否应优先协商 10-bit 原生 HDR 色彩空间（保留 Horizon OS 合成器原生 HDR 表现）。
     * - 当 `hdrMode == AUTO` 且用户未自定义 `hdrPeakNits` 时，若输入为 PQ / HLG 则优先协商对应 10-bit 原生 HDR 窗口；
     * - 若用户调整了 `hdrPeakNits` 或强制指定 HDR10/HLG，则使用 8-bit sRGB 窗口配合高精度 GPU 实时映射以完整响应滑块。
     */
    fun desiredEglOutputMode(
        detected: DetectedVideoColorInfo,
        userConfig: VideoColorConfig
    ): Int {
        val cfg = userConfig.clamped()
        // Quest 3 硬件杜比视界解码器（c2.dolby.decoder.hevc）已按 dolby_vision.cfg 将帧片内映射为 Rec.709 SDR，
        // 绝不可再套 10-bit BT.2020 PQ EGL 表面，否则会错误拉伸色域与对比度导致局部过饱和
        if (detected.isHardwareToneMapped) {
            return VideoColorRenderParams.OUTPUT_SDR_SRGB
        }
        if (cfg.hdrMode != HdrToneMapMode.AUTO || cfg.hasCustomHdrPeakNits) {
            return VideoColorRenderParams.OUTPUT_SDR_SRGB
        }
        return when {
            detected.colorTransfer == C.COLOR_TRANSFER_ST2084 || detected.isDolbyVision ->
                VideoColorRenderParams.OUTPUT_NATIVE_PQ
            detected.colorTransfer == C.COLOR_TRANSFER_HLG ->
                VideoColorRenderParams.OUTPUT_NATIVE_HLG
            else -> VideoColorRenderParams.OUTPUT_SDR_SRGB
        }
    }

    fun resolveRenderParams(
        detected: DetectedVideoColorInfo,
        userConfig: VideoColorConfig,
        activeOutputMode: Int = VideoColorRenderParams.OUTPUT_SDR_SRGB
    ): VideoColorRenderParams {
        val cfg = userConfig.clamped()
        val effectiveTransfer = when (cfg.hdrMode) {
            HdrToneMapMode.AUTO -> when {
                detected.isHardwareToneMapped -> VideoColorRenderParams.TRANSFER_SDR
                detected.colorTransfer == C.COLOR_TRANSFER_ST2084 || detected.isDolbyVision ->
                    VideoColorRenderParams.TRANSFER_PQ
                detected.colorTransfer == C.COLOR_TRANSFER_HLG ->
                    VideoColorRenderParams.TRANSFER_HLG
                else -> VideoColorRenderParams.TRANSFER_SDR
            }
            HdrToneMapMode.FORCE_PQ -> VideoColorRenderParams.TRANSFER_PQ
            HdrToneMapMode.FORCE_HLG -> VideoColorRenderParams.TRANSFER_HLG
            HdrToneMapMode.OFF -> VideoColorRenderParams.TRANSFER_SDR
        }

        val isBt2020 = when (cfg.hdrMode) {
            HdrToneMapMode.FORCE_PQ, HdrToneMapMode.FORCE_HLG -> true
            HdrToneMapMode.OFF -> false
            HdrToneMapMode.AUTO ->
                !detected.isHardwareToneMapped && (
                    effectiveTransfer != VideoColorRenderParams.TRANSFER_SDR ||
                        detected.colorSpace == C.COLOR_SPACE_BT2020
                    )
        }

        val effectiveOutputMode = when (activeOutputMode) {
            VideoColorRenderParams.OUTPUT_NATIVE_PQ ->
                if (effectiveTransfer == VideoColorRenderParams.TRANSFER_PQ) {
                    VideoColorRenderParams.OUTPUT_NATIVE_PQ
                } else {
                    VideoColorRenderParams.OUTPUT_SDR_SRGB
                }
            VideoColorRenderParams.OUTPUT_NATIVE_HLG ->
                if (effectiveTransfer == VideoColorRenderParams.TRANSFER_HLG) {
                    VideoColorRenderParams.OUTPUT_NATIVE_HLG
                } else {
                    VideoColorRenderParams.OUTPUT_SDR_SRGB
                }
            else -> VideoColorRenderParams.OUTPUT_SDR_SRGB
        }

        val hasGrading = cfg.hasCustomGrading
        val bypass = when (effectiveOutputMode) {
            VideoColorRenderParams.OUTPUT_NATIVE_PQ,
            VideoColorRenderParams.OUTPUT_NATIVE_HLG -> !hasGrading
            else -> effectiveTransfer == VideoColorRenderParams.TRANSFER_SDR &&
                !isBt2020 &&
                !hasGrading
        }

        return VideoColorRenderParams(
            transferMode = effectiveTransfer,
            isBt2020 = isBt2020,
            outputMode = effectiveOutputMode,
            hdrPeakNits = cfg.hdrPeakNits,
            exposure = cfg.exposure,
            contrast = cfg.contrast,
            saturation = cfg.saturation,
            gamma = cfg.gamma,
            bypassColorPipeline = bypass
        )
    }

    /**
     * 氛围光 16×10 FBO 专用参数：
     * 无论主屏是否走原生 10-bit HDR 直出，氛围采色 FBO 为 8-bit sRGB，必须始终应用完整的 PQ/HLG → BT.709 sRGB 色调映射，
     * 彻底避免未映射的 PQ/HLG 像素导致氛围光发灰偏色！
     */
    fun resolveAmbientSampleParams(
        detected: DetectedVideoColorInfo,
        userConfig: VideoColorConfig
    ): VideoColorRenderParams {
        val cfg = userConfig.clamped()
        val effectiveConfig = when {
            // 硬件杜比视界解码器已片内映射为 Rec.709 SDR，氛围采色直接复用其 Rec.709 帧，严禁二次 PQ/HLG 过饱和
            detected.isHardwareToneMapped -> cfg.copy(hdrMode = HdrToneMapMode.AUTO)
            cfg.hdrMode == HdrToneMapMode.OFF && detected.isHdr -> cfg.copy(hdrMode = HdrToneMapMode.AUTO)
            else -> cfg
        }
        return resolveRenderParams(
            detected = detected,
            userConfig = effectiveConfig,
            activeOutputMode = VideoColorRenderParams.OUTPUT_SDR_SRGB
        )
    }

    /**
     * 判断当前播放是否需要经过 GPU 色彩/氛围/近距对焦分流管线：
     * - 开启 `VR_AMBIENT` 2D/曲面氛围模式时必须启用以实时采色；
     * - 开启 3D/VR180 近距自动对焦时必须启用；
     * - 2D/曲面播放且由 Quest 硬件杜比视界解码器（`isHardwareToneMapped`）输出时启用 sRGB 零损直通，
     *   消除厂商解码器可能残留的错误 PQ DataSpace 标签对 OpenXR 合成器的误导；
     * - 其余透视 / 暗化透视 / VR180 / VR360 下，若用户保持默认 HDR 自动且关闭近距自动对焦，保持 MediaCodec 零拷贝直出原始 OpenXR Surface；
     * - 一旦用户调整任一 HDR/色彩滑块或强制切换 HDR10/HLG 模式，立即切入 GPU 管线实时响应调校。
     */
    fun needsGpuVideoTee(
        isAmbient2DActive: Boolean,
        detected: DetectedVideoColorInfo,
        userConfig: VideoColorConfig,
        is2DProjection: Boolean = true,
        isStereoProcessingActive: Boolean = false
    ): Boolean {
        if (isAmbient2DActive) return true
        if (isStereoProcessingActive) return true
        if (is2DProjection && detected.isHardwareToneMapped) return true
        val cfg = userConfig.clamped()
        if (cfg.hasCustomGrading) return true
        if (cfg.hdrMode == HdrToneMapMode.FORCE_PQ || cfg.hdrMode == HdrToneMapMode.FORCE_HLG) {
            return true
        }
        if (cfg.hdrMode == HdrToneMapMode.AUTO && cfg.hasCustomHdrPeakNits && detected.isHdr && !detected.isHardwareToneMapped) {
            return true
        }
        return false
    }

    /**
     * 预计算 HDR 峰值映射亮度缩放倒数 `1 / pow(clamp(hdrPeakNits / 1000, 0.30, 4.00), 0.35)`：
     * CPU 每帧仅计算 1 次并通过 `uInvPeakScale` 送入片段着色器，消除 4K/8K 画面每像素重复 `pow()` 与除法。
     */
    fun computeInvPeakScale(hdrPeakNits: Float): Float {
        val peakNorm = (hdrPeakNits / 1000f).coerceIn(0.30f, 4.00f)
        return (1.0 / peakNorm.toDouble().pow(0.35)).toFloat()
    }

    /**
     * 预计算输出 Gamma 倒数 `1 / max(gamma, 0.1)`，消除 4K/8K 片段着色器逐像素重复除法。
     */
    fun computeInvOutputGamma(gamma: Float): Float =
        1.0f / maxOf(gamma, 0.1f)

    /**
     * 预计算安全曝光增益 `max(exposure, 0.05)`，消除 4K/8K 片段着色器逐像素 `max()`。
     */
    fun computeSafeExposure(exposure: Float): Float =
        maxOf(exposure, 0.05f)
}

/**
 * 面向 Meta Quest 3（Adreno 740 / GLES 3.0）的双通道 HDR 渲染 + 实时调色 + VR180 近距自动对焦 + 边缘采色分流器：
 *
 * - 帧级权威检测（API 33+）：每帧 `st.updateTexImage()` 后立即读取 `SurfaceTexture.getDataSpace()`，
 *   并与 `MediaCodec` 解码输出 / 容器 `ColorInfo` 融合，彻底杜绝无容器头标签的 HDR10/HLG 片源被误当 SDR；
 * - Pass 1（主视频屏）：
 *   1. 默认 HDR 自动模式下优先协商 10-bit `RGB10_A2` + `EGL_GL_COLORSPACE_BT2020_PQ_EXT` / `HLG_EXT`，
 *      开氛围模式或近距自动对焦后依然直出真 10-bit HDR 给 OpenXR 合成器（零画质回退）；
 *   2. 若目标表面不支持 10-bit HDR EGL 或用户调整了 HDR 峰值映射 / 强制模式，自动无缝回落 8-bit sRGB +
 *      高精度 `highp float` ST.2084 PQ / HLG → BT.2020→BT.709 → BT.2390 平滑膝点色调映射（绝不发灰）；
 *   3. 3D/VR180 开启近距自动对焦减压时，在 `uTexMatrix` 前拆眼施加对称水平汇聚减压、越界纯黑与中缝半纹素防串色限幅；
 * - Pass 2A（氛围光 16×10 异步双 PBO FBO）：**始终**渲染色调映射后的 Rec.709 sRGB，保证 HDR 视频下氛围光色彩鲜艳准确；
 * - Pass 2B（立体视差注视 ROI 256×64 宽视角 `126°×72°` 3×3 抗混叠 FBO + 异步双 PBO）：采自**原始未偏移**双目画面，
 *   正常播放时以 ~12Hz 异步双 PBO 驱动电影级平滑阻尼自动对焦，跳进度首帧与开关切档时于 Pass 1 前同步直读瞬间归位。
 */
class VideoAmbientSurfaceTee private constructor(
    val rawOutputSurface: Surface,
    private val workerThread: HandlerThread,
    private val workerHandler: Handler,
    private val stereoLayoutRef: AtomicReference<StereoLayout>,
    private val engineColorRef: AtomicReference<DetectedVideoColorInfo>,
    private val userConfigRef: AtomicReference<VideoColorConfig>,
    private val ambientSamplingEnabled: AtomicBoolean,
    private val onSampledRgbaFrame: (rgbaBottomUp: ByteArray, width: Int, height: Int) -> Unit,
    private val onFrameDataSpaceDetected: ((DetectedVideoColorInfo) -> Unit)?,
    private val onFatalGlError: (() -> Unit)?,
    private val onStereoRuntimeSnapshot: ((VrStereoRuntimeSnapshot) -> Unit)?
) {
    private data class StereoRenderConfig(
        val compareOriginal: Boolean = false,
        val projection: VideoProjection = VideoProjection.VR180
    )

    @Volatile
    var inputSurface: Surface? = null
        private set

    private val released = AtomicBoolean(false)
    private val releaseLock = Any()
    private val teardownLatch = CountDownLatch(1)
    private var teardownCompleted: Boolean = false
    private var pendingReleaseCallbacks: MutableList<() -> Unit>? = null
    private val fatalErrorNotified = AtomicBoolean(false)
    private val mediaResetGeneration = AtomicLong(0L)
    private var appliedResetGeneration: Long = 0L
    private var consecutiveSwapFailures: Int = 0
    @Volatile
    private var hasLatchedFrame: Boolean = false
    @Volatile
    private var frameDetectedColor: DetectedVideoColorInfo? = null
    private var lastRawDataSpace: Int = 0

    private val stereoRenderConfigRef = AtomicReference(StereoRenderConfig())
    private val autofocusConfigRef = AtomicReference(VrAutofocusConfig())
    private val pendingPostSeekInstantSnap = AtomicBoolean(false)
    @Volatile
    private var liveGazeEyeU: Float = 0.5f
    @Volatile
    private var liveGazeEyeV: Float = 0.5f
    @Volatile
    private var liveUserIpdMeters: Float = VideoStereoShaderMath.DEFAULT_USER_IPD_METERS

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglInitialized: Boolean = false
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglWindowSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var eglConfig: EGLConfig? = null

    private var supportsPqColorspace: Boolean = false
    private var supportsHlgColorspace: Boolean = false
    private var nativeHdrWindowBlocked: Boolean = false
    private var eglReconfigureLocked: Boolean = false
    private var activeEglOutputMode: Int = VideoColorRenderParams.OUTPUT_SDR_SRGB

    private var programId: Int = 0
    private var aPosLoc: Int = -1
    private var aUvLoc: Int = -1
    private var uTexMatrixLoc: Int = -1
    private var uUvCropLoc: Int = -1
    private var uTexLoc: Int = -1
    private var uTransferModeLoc: Int = -1
    private var uIsBt2020Loc: Int = -1
    private var uOutputModeLoc: Int = -1
    private var uHdrParamsLoc: Int = -1
    private var uGammaLoc: Int = -1
    private var uInvPeakScaleLoc: Int = -1
    private var uInvGammaLoc: Int = -1
    private var uBypassColorLoc: Int = -1
    private var uStereoLayoutLoc: Int = -1
    private var uStereoShiftLoc: Int = -1
    private var uEyeHalfTexelLoc: Int = -1
    private var uRoiBoxTapStepLoc: Int = -1
    private var uRoiClampBoundsLoc: Int = -1

    private var quadVboId: Int = 0
    private var oesTexId: Int = 0
    private var surfaceTexture: SurfaceTexture? = null

    private var fboId: Int = 0
    private var fboTexId: Int = 0
    private val pboIds = IntArray(2)
    private var pboWriteSlot: Int = 0
    private var pboPrimed: Boolean = false
    @Volatile
    private var lastSampleNs: Long = 0L

    private var stereoFboId: Int = 0
    private var stereoFboTexId: Int = 0
    private val stereoPboIds = IntArray(2)
    private var stereoPboWriteSlot: Int = 0
    private var stereoPboPrimed: Boolean = false
    private var lastStereoSampleNs: Long = 0L
    private var lastRenderFrameNs: Long = 0L
    private var lastSnapshotEmitNs: Long = 0L
    private var lastEmittedSnapshot: VrStereoRuntimeSnapshot = VrStereoRuntimeSnapshot()

    private val stereoDisparityAnalyzer = StereoDisparityAnalyzer()
    private val autofocusController = CloseUpAutofocusController()

    private val stMatrix = FloatArray(16)
    private val queryBuf = IntArray(1)
    private val rgbaScratch = ByteArray(SAMPLE_BYTES)
    private val stereoRgbaScratch = ByteArray(STEREO_ROI_BYTES)
    private val stereoSyncReadBuffer: ByteBuffer = ByteBuffer
        .allocateDirect(STEREO_ROI_BYTES)
        .order(ByteOrder.nativeOrder())
    private val redrawPending = AtomicBoolean(false)

    private val quadVertices: FloatBuffer = ByteBuffer
        .allocateDirect(QUAD_VERTEX_DATA.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(QUAD_VERTEX_DATA)
            position(0)
        }

    fun hasLatchedVideoFrame(): Boolean = hasLatchedFrame

    /**
     * 供 `SpatialPlaybackEngine` 的 `VideoFrameMetadataListener` 在跳转进度后的首帧送显前原子标记，
     * 让 `VideoAmbientSurfaceTee` 在该帧 Pass 1 渲染前同步采样并瞬间归位近距对焦减压量。
     */
    fun notifyPostSeekFrameIncoming() {
        if (!released.get()) {
            pendingPostSeekInstantSnap.set(true)
        }
    }

    fun updateStereoLayout(layout: StereoLayout) {
        val prev = stereoLayoutRef.getAndSet(layout)
        if (prev == layout || released.get()) return
        if (layout == StereoLayout.MONO) {
            pendingPostSeekInstantSnap.set(false)
            workerHandler.post {
                if (released.get()) return@post
                applyPendingMediaResetIfNeededLocked()
                autofocusController.reset()
                stereoPboPrimed = false
                stereoPboWriteSlot = 0
                lastStereoSampleNs = 0L
                emitStereoRuntimeSnapshotIfChanged(force = true)
                if (hasLatchedFrame) {
                    renderCurrentTexToOutput(forceAmbientSample = ambientSamplingEnabled.get())
                }
            }
        } else if (hasLatchedFrame) {
            scheduleRedrawCurrentFrame()
        }
    }

    fun updateStereoRenderState(
        compareOriginal: Boolean,
        projection: VideoProjection
    ) {
        val next = StereoRenderConfig(
            compareOriginal = compareOriginal,
            projection = projection
        )
        val prev = stereoRenderConfigRef.getAndSet(next)
        if (prev != next && hasLatchedFrame && !released.get()) {
            scheduleRedrawCurrentFrame()
        }
    }

    fun updateAutofocusConfig(config: VrAutofocusConfig) {
        val prev = autofocusConfigRef.getAndSet(config)
        if (prev == config || released.get()) return
        if (!config.enabled) {
            pendingPostSeekInstantSnap.set(false)
            workerHandler.post {
                if (released.get()) return@post
                applyPendingMediaResetIfNeededLocked()
                autofocusController.reset()
                stereoPboPrimed = false
                stereoPboWriteSlot = 0
                lastStereoSampleNs = 0L
                emitStereoRuntimeSnapshotIfChanged(force = true)
                if (hasLatchedFrame) {
                    renderCurrentTexToOutput(
                        forceAmbientSample = false,
                        forceInstantAutofocusSnap = false
                    )
                }
            }
        } else {
            // 仅在首次开启近距自动对焦时同步瞬时归位；强度滑块切换走异步 PBO，彻底消除滑块每步同步 glReadPixels 导致的 GPU 管线停顿
            val shouldInstantSnap = !prev.enabled
            val needsResample = shouldInstantSnap || prev.strength != config.strength
            workerHandler.post {
                if (released.get()) return@post
                applyPendingMediaResetIfNeededLocked()
                if (needsResample) {
                    lastStereoSampleNs = 0L
                    if (shouldInstantSnap) {
                        stereoPboPrimed = false
                        stereoPboWriteSlot = 0
                    }
                }
                if (hasLatchedFrame && needsResample) {
                    renderCurrentTexToOutput(
                        forceAmbientSample = false,
                        forceInstantAutofocusSnap = shouldInstantSnap
                    )
                } else if (shouldInstantSnap) {
                    pendingPostSeekInstantSnap.set(true)
                } else if (prev.debugOverlayEnabled != config.debugOverlayEnabled) {
                    emitStereoRuntimeSnapshotIfChanged(force = true)
                }
            }
        }
    }

    fun updateHeadGazeAndIpd(
        gazeEyeU: Float,
        gazeEyeV: Float,
        userIpdMeters: Float
    ) {
        liveGazeEyeU = if (gazeEyeU.isFinite()) {
            gazeEyeU.coerceIn(
                VideoStereoShaderMath.ROI_CENTER_CLAMP_U_MIN,
                VideoStereoShaderMath.ROI_CENTER_CLAMP_U_MAX
            )
        } else {
            0.5f
        }
        liveGazeEyeV = if (gazeEyeV.isFinite()) {
            gazeEyeV.coerceIn(
                VideoStereoShaderMath.ROI_CENTER_CLAMP_V_MIN,
                VideoStereoShaderMath.ROI_CENTER_CLAMP_V_MAX
            )
        } else {
            0.5f
        }
        liveUserIpdMeters = VideoStereoShaderMath.sanitizeIpdMeters(userIpdMeters)
    }

    fun setAmbientSamplingEnabled(enabled: Boolean) {
        val prev = ambientSamplingEnabled.getAndSet(enabled)
        if (!prev && enabled && hasLatchedFrame && !released.get()) {
            lastSampleNs = 0L
            scheduleRedrawCurrentFrame()
        }
    }

    /**
     * 同投影换片/切集复用现有 Tee 时立即清理上一片的帧级 DataSpace、锁存状态与自动对焦滤波器，
     * 并置位首帧瞬时归位标记，确保新播影片首帧立即对齐合理减压量、不受上一片残留状态污染。
     * 通过递增 `mediaResetGeneration` 代次号保证：即便新视频首帧 `onVideoFrameAvailable()` 先于延迟 Runnable 到达，
     * 也会在锁存新帧前先完成清理，后续延迟 Runnable 自动判为已应用并直接跳过，绝不反擦新片首帧状态。
     */
    fun resetForNewMedia(initialDetectedColor: DetectedVideoColorInfo) {
        engineColorRef.set(initialDetectedColor)
        val targetGen = mediaResetGeneration.incrementAndGet()
        frameDetectedColor = null
        hasLatchedFrame = false
        lastSampleNs = 0L
        pendingPostSeekInstantSnap.set(true)
        if (released.get()) return
        workerHandler.post {
            if (released.get()) return@post
            if (appliedResetGeneration < targetGen) {
                applyPendingMediaResetIfNeededLocked()
            }
        }
    }

    private fun applyPendingMediaResetIfNeededLocked() {
        val targetGen = mediaResetGeneration.get()
        if (appliedResetGeneration == targetGen) return
        appliedResetGeneration = targetGen
        frameDetectedColor = null
        lastRawDataSpace = 0
        hasLatchedFrame = false
        lastSampleNs = 0L
        pboPrimed = false
        pboWriteSlot = 0
        lastStereoSampleNs = 0L
        lastRenderFrameNs = 0L
        stereoPboPrimed = false
        stereoPboWriteSlot = 0
        consecutiveSwapFailures = 0
        autofocusController.reset()
        pendingPostSeekInstantSnap.set(true)
        emitStereoRuntimeSnapshotIfChanged(force = true)
    }

    fun updateColorInputs(
        detectedColor: DetectedVideoColorInfo,
        userConfig: VideoColorConfig
    ) {
        val prevColor = engineColorRef.getAndSet(detectedColor)
        val clampedCfg = userConfig.clamped()
        val prevCfg = userConfigRef.getAndSet(clampedCfg)
        if ((prevColor != detectedColor || prevCfg != clampedCfg) && hasLatchedFrame && !released.get()) {
            lastSampleNs = 0L
            scheduleRedrawCurrentFrame()
        }
    }

    private fun scheduleRedrawCurrentFrame() {
        if (!redrawPending.compareAndSet(false, true)) return
        workerHandler.post {
            redrawPending.set(false)
            if (released.get()) return@post
            applyPendingMediaResetIfNeededLocked()
            if (hasLatchedFrame) {
                renderCurrentTexToOutput(forceAmbientSample = ambientSamplingEnabled.get())
            }
        }
    }

    /**
     * 非阻塞异步释放 EGL WindowSurface、GL 对象与工作线程：
     * - 立即向 worker 线程队列头部投递销毁信号并返回，绝不阻塞调用线程（如主线程）；
     * - 幂等且与 [releaseBlocking] 互斥安全：重复调用不会二次销毁，销毁完成后会在 worker 线程（或已完成时立即）触发 [onReleased]。
     */
    fun releaseAsync(onReleased: (() -> Unit)? = null) {
        if (onReleased != null) {
            val alreadyDone: Boolean
            synchronized(releaseLock) {
                if (teardownCompleted) {
                    alreadyDone = true
                } else {
                    alreadyDone = false
                    val list = pendingReleaseCallbacks ?: ArrayList<() -> Unit>(2).also {
                        pendingReleaseCallbacks = it
                    }
                    list.add(onReleased)
                }
            }
            if (alreadyDone) {
                runCatching { onReleased() }
                return
            }
        }
        if (!released.compareAndSet(false, true)) return
        val posted = workerHandler.postAtFrontOfQueue {
            try {
                teardownGlLocked(releaseSurfaceTexture = true)
            } finally {
                finishReleaseOnWorkerOrFallback()
            }
        }
        if (!posted) {
            Log.w(TAG, "releaseAsync failed to enqueue GL teardown on worker thread")
            finishReleaseOnWorkerOrFallback()
        }
    }

    private fun finishReleaseOnWorkerOrFallback() {
        val callbacks: List<() -> Unit>?
        synchronized(releaseLock) {
            if (teardownCompleted) {
                callbacks = null
            } else {
                teardownCompleted = true
                callbacks = pendingReleaseCallbacks
                pendingReleaseCallbacks = null
            }
        }
        teardownLatch.countDown()
        runCatching { workerThread.quitSafely() }
        callbacks?.forEach { cb -> runCatching { cb() } }
    }

    /**
     * 同步安全释放 EGL WindowSurface 与工作线程：
     * 必须先于 ExoPlayer 重新绑定原始 OpenXR `Surface` 调用，确保底层 `ANativeWindow` 生产者干净解绑。
     * 通过 [releaseAsync] 抢占队列头部并在 [teardownLatch] 上等待销毁完成（即使先前已调用过 [releaseAsync] 也会等到解绑结束）。
     */
    fun releaseBlocking(timeoutMs: Long = 1_200L) {
        releaseAsync()
        val completed = runCatching { teardownLatch.await(timeoutMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (!completed) {
            Log.w(TAG, "releaseBlocking timed out after ${timeoutMs}ms waiting for GL teardown")
        }
        runCatching { workerThread.quitSafely() }
    }

    private fun currentEffectiveDetectedColor(): DetectedVideoColorInfo =
        VideoColorDetector.merge(engineColorRef.get(), frameDetectedColor)

    private fun resolveDesiredEglOutputMode(effectiveColor: DetectedVideoColorInfo): Int {
        if (nativeHdrWindowBlocked) return VideoColorRenderParams.OUTPUT_SDR_SRGB
        val desired = VideoColorPipelinePolicy.desiredEglOutputMode(effectiveColor, userConfigRef.get())
        return when (desired) {
            VideoColorRenderParams.OUTPUT_NATIVE_PQ ->
                if (supportsPqColorspace) VideoColorRenderParams.OUTPUT_NATIVE_PQ else VideoColorRenderParams.OUTPUT_SDR_SRGB
            VideoColorRenderParams.OUTPUT_NATIVE_HLG ->
                if (supportsHlgColorspace) VideoColorRenderParams.OUTPUT_NATIVE_HLG else VideoColorRenderParams.OUTPUT_SDR_SRGB
            else -> VideoColorRenderParams.OUTPUT_SDR_SRGB
        }
    }

    private fun initOnWorkerThread(): Boolean {
        if (released.get()) {
            return false
        }
        if (!rawOutputSurface.isValid) {
            Log.w(TAG, "initOnWorkerThread aborted: rawOutputSurface is invalid")
            return false
        }
        return runCatching {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (eglDisplay === EGL14.EGL_NO_DISPLAY) {
                Log.e(TAG, "eglGetDisplay failed: ${eglErrHex()}")
                return false
            }
            val versions = IntArray(2)
            if (!EGL14.eglInitialize(eglDisplay, versions, 0, versions, 1)) {
                Log.e(TAG, "eglInitialize failed: ${eglErrHex()}")
                return false
            }
            eglInitialized = true

            val extensions = EGL14.eglQueryString(eglDisplay, EGL14.EGL_EXTENSIONS).orEmpty()
            supportsPqColorspace = extensions.contains("EGL_EXT_gl_colorspace_bt2020_pq")
            supportsHlgColorspace = extensions.contains("EGL_EXT_gl_colorspace_bt2020_hlg")

            val initialDesired = resolveDesiredEglOutputMode(currentEffectiveDetectedColor())
            if (!buildGlPipelineLocked(initialDesired)) {
                return false
            }
            if (released.get()) {
                teardownGlLocked(releaseSurfaceTexture = true)
                return false
            }

            val st = SurfaceTexture(oesTexId).apply {
                setDefaultBufferSize(1920, 1080)
                setOnFrameAvailableListener({ onVideoFrameAvailable() }, workerHandler)
            }
            surfaceTexture = st
            inputSurface = Surface(st)
            if (released.get()) {
                teardownGlLocked(releaseSurfaceTexture = true)
                return false
            }
            Log.i(
                TAG,
                "VideoAmbientSurfaceTee ready (ambient=${ambientSamplingEnabled.get()}, " +
                    "eglOutputMode=$activeEglOutputMode, pqExt=$supportsPqColorspace, hlgExt=$supportsHlgColorspace)"
            )
            true
        }.getOrElse { err ->
            Log.e(TAG, "initOnWorkerThread exception", err)
            teardownGlLocked(releaseSurfaceTexture = true)
            false
        }
    }

    /**
     * 在已有 `eglDisplay` 上按目标输出色彩模式（10-bit PQ/HLG 或 8-bit SDR）创建 Context/WindowSurface/Program/FBO/PBO。
     * 若 10-bit HDR 窗口不被 OpenXR Surface 接受，自动置位 `nativeHdrWindowBlocked = true` 并无缝回退 8-bit SDR + GPU 色调映射。
     */
    private fun buildGlPipelineLocked(requestedEglMode: Int): Boolean {
        var targetMode = requestedEglMode
        if (targetMode != VideoColorRenderParams.OUTPUT_SDR_SRGB) {
            if (!tryCreateContextAndWindowLocked(targetMode)) {
                Log.w(
                    TAG,
                    "Native 10-bit HDR EGL window (mode=$targetMode) unavailable on OpenXR surface; " +
                        "falling back to 8-bit sRGB + GPU HDR->SDR tone mapping"
                )
                nativeHdrWindowBlocked = true
                targetMode = VideoColorRenderParams.OUTPUT_SDR_SRGB
                destroyContextAndWindowLocked()
            }
        }
        if (targetMode == VideoColorRenderParams.OUTPUT_SDR_SRGB) {
            if (!tryCreateContextAndWindowLocked(VideoColorRenderParams.OUTPUT_SDR_SRGB)) {
                return false
            }
        }
        EGL14.eglSwapInterval(eglDisplay, 0)

        programId = createProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        if (programId == 0) {
            Log.e(TAG, "Shader program creation failed")
            return false
        }
        aPosLoc = GLES20.glGetAttribLocation(programId, "aPos")
        aUvLoc = GLES20.glGetAttribLocation(programId, "aUv")
        uTexMatrixLoc = GLES20.glGetUniformLocation(programId, "uTexMatrix")
        uUvCropLoc = GLES20.glGetUniformLocation(programId, "uUvCrop")
        uTexLoc = GLES20.glGetUniformLocation(programId, "uTex")
        uTransferModeLoc = GLES20.glGetUniformLocation(programId, "uTransferMode")
        uIsBt2020Loc = GLES20.glGetUniformLocation(programId, "uIsBt2020")
        uOutputModeLoc = GLES20.glGetUniformLocation(programId, "uOutputMode")
        uHdrParamsLoc = GLES20.glGetUniformLocation(programId, "uHdrParams")
        uGammaLoc = GLES20.glGetUniformLocation(programId, "uGamma")
        uInvPeakScaleLoc = GLES20.glGetUniformLocation(programId, "uInvPeakScale")
        uInvGammaLoc = GLES20.glGetUniformLocation(programId, "uInvGamma")
        uBypassColorLoc = GLES20.glGetUniformLocation(programId, "uBypassColor")
        uStereoLayoutLoc = GLES20.glGetUniformLocation(programId, "uStereoLayout")
        uStereoShiftLoc = GLES20.glGetUniformLocation(programId, "uStereoShift")
        uEyeHalfTexelLoc = GLES20.glGetUniformLocation(programId, "uEyeHalfTexel")
        uRoiBoxTapStepLoc = GLES20.glGetUniformLocation(programId, "uRoiBoxTapStep")
        uRoiClampBoundsLoc = GLES20.glGetUniformLocation(programId, "uRoiClampBounds")

        // 静态全屏 Quad VBO（GL_STATIC_DRAW）：避免每帧从客户端内存重复上传顶点数组
        val vboOut = IntArray(1)
        GLES20.glGenBuffers(1, vboOut, 0)
        quadVboId = vboOut[0]
        if (quadVboId == 0) {
            Log.e(TAG, "Quad VBO creation failed")
            return false
        }
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, quadVboId)
        quadVertices.position(0)
        GLES20.glBufferData(
            GLES20.GL_ARRAY_BUFFER,
            QUAD_VERTEX_DATA.size * 4,
            quadVertices,
            GLES20.GL_STATIC_DRAW
        )
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)

        val texOut = IntArray(1)
        GLES20.glGenTextures(1, texOut, 0)
        oesTexId = texOut[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        // 16×10 8-bit sRGB 氛围光下采样 FBO
        GLES20.glGenTextures(1, texOut, 0)
        fboTexId = texOut[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTexId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D,
            0,
            GLES20.GL_RGBA,
            SAMPLE_WIDTH,
            SAMPLE_HEIGHT,
            0,
            GLES20.GL_RGBA,
            GLES20.GL_UNSIGNED_BYTE,
            null
        )

        val fboOut = IntArray(1)
        GLES20.glGenFramebuffers(1, fboOut, 0)
        fboId = fboOut[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboId)
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER,
            GLES20.GL_COLOR_ATTACHMENT0,
            GLES20.GL_TEXTURE_2D,
            fboTexId,
            0
        )
        val fboStatus = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
        if (fboStatus != GLES20.GL_FRAMEBUFFER_COMPLETE) {
            Log.e(TAG, "FBO incomplete: 0x${Integer.toHexString(fboStatus)}")
            return false
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)

        GLES30.glGenBuffers(2, pboIds, 0)
        for (i in 0..1) {
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, pboIds[i])
            GLES30.glBufferData(GLES30.GL_PIXEL_PACK_BUFFER, SAMPLE_BYTES, null, GLES30.GL_STREAM_READ)
        }
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
        pboWriteSlot = 0
        pboPrimed = false

        // 256×64 8-bit sRGB 立体注视 ROI FBO（左眼 0..127 + 右眼 128..255）及异步双 PBO
        GLES20.glGenTextures(1, texOut, 0)
        stereoFboTexId = texOut[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, stereoFboTexId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D,
            0,
            GLES20.GL_RGBA,
            STEREO_ROI_WIDTH,
            STEREO_ROI_HEIGHT,
            0,
            GLES20.GL_RGBA,
            GLES20.GL_UNSIGNED_BYTE,
            null
        )

        GLES20.glGenFramebuffers(1, fboOut, 0)
        stereoFboId = fboOut[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, stereoFboId)
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER,
            GLES20.GL_COLOR_ATTACHMENT0,
            GLES20.GL_TEXTURE_2D,
            stereoFboTexId,
            0
        )
        val stereoFboStatus = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
        if (stereoFboStatus != GLES20.GL_FRAMEBUFFER_COMPLETE) {
            Log.e(TAG, "Stereo ROI FBO incomplete: 0x${Integer.toHexString(stereoFboStatus)}")
            return false
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)

        GLES30.glGenBuffers(2, stereoPboIds, 0)
        for (i in 0..1) {
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, stereoPboIds[i])
            GLES30.glBufferData(GLES30.GL_PIXEL_PACK_BUFFER, STEREO_ROI_BYTES, null, GLES30.GL_STREAM_READ)
        }
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
        stereoPboWriteSlot = 0
        stereoPboPrimed = false
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        activeEglOutputMode = targetMode
        consecutiveSwapFailures = 0
        return true
    }

    private fun tryCreateContextAndWindowLocked(eglMode: Int): Boolean {
        val isHdr10Bit = eglMode == VideoColorRenderParams.OUTPUT_NATIVE_PQ ||
            eglMode == VideoColorRenderParams.OUTPUT_NATIVE_HLG
        val configAttribs = if (isHdr10Bit) {
            intArrayOf(
                EGL14.EGL_RED_SIZE, 10,
                EGL14.EGL_GREEN_SIZE, 10,
                EGL14.EGL_BLUE_SIZE, 10,
                EGL14.EGL_ALPHA_SIZE, 2,
                EGL14.EGL_DEPTH_SIZE, 0,
                EGL14.EGL_STENCIL_SIZE, 0,
                EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_NONE
            )
        } else {
            intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_DEPTH_SIZE, 0,
                EGL14.EGL_STENCIL_SIZE, 0,
                EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_NONE
            )
        }

        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        if (!EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0) ||
            numConfigs[0] <= 0 || configs[0] == null
        ) {
            Log.w(TAG, "eglChooseConfig(hdr10=$isHdr10Bit) failed: ${eglErrHex()}")
            return false
        }
        eglConfig = configs[0]

        val contextAttribs = intArrayOf(
            EGL14.EGL_CONTEXT_CLIENT_VERSION, 3,
            EGL14.EGL_NONE
        )
        eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT, contextAttribs, 0)
        if (eglContext === EGL14.EGL_NO_CONTEXT) {
            Log.w(TAG, "eglCreateContext(hdr10=$isHdr10Bit) failed: ${eglErrHex()}")
            return false
        }

        val windowAttribs = when (eglMode) {
            VideoColorRenderParams.OUTPUT_NATIVE_PQ ->
                intArrayOf(EGL_GL_COLORSPACE_KHR, EGL_GL_COLORSPACE_BT2020_PQ_EXT, EGL14.EGL_NONE)
            VideoColorRenderParams.OUTPUT_NATIVE_HLG ->
                intArrayOf(EGL_GL_COLORSPACE_KHR, EGL_GL_COLORSPACE_BT2020_HLG_EXT, EGL14.EGL_NONE)
            else -> intArrayOf(EGL14.EGL_NONE)
        }

        val maxAttempts = if (isHdr10Bit) 1 else EGL_WINDOW_ATTACH_MAX_ATTEMPTS
        var createdSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        for (attempt in 1..maxAttempts) {
            if (released.get() || !rawOutputSurface.isValid) break
            createdSurface = EGL14.eglCreateWindowSurface(
                eglDisplay,
                eglConfig,
                rawOutputSurface,
                windowAttribs,
                0
            )
            if (createdSurface !== EGL14.EGL_NO_SURFACE) break
            Log.w(
                TAG,
                "eglCreateWindowSurface(mode=$eglMode) attempt $attempt/$maxAttempts failed: ${eglErrHex()}"
            )
            if (attempt < maxAttempts && !released.get()) {
                val backoffMs = EGL_WINDOW_ATTACH_RETRY_DELAYS_MS[
                    (attempt - 1).coerceAtMost(EGL_WINDOW_ATTACH_RETRY_DELAYS_MS.lastIndex)
                ]
                runCatching { Thread.sleep(backoffMs) }
            }
        }
        eglWindowSurface = createdSurface
        if (eglWindowSurface === EGL14.EGL_NO_SURFACE) {
            return false
        }
        if (!EGL14.eglMakeCurrent(eglDisplay, eglWindowSurface, eglWindowSurface, eglContext)) {
            Log.w(TAG, "eglMakeCurrent(mode=$eglMode) failed: ${eglErrHex()}")
            return false
        }
        return true
    }

    /**
     * 当首帧 `SurfaceTexture.getDataSpace()` 或用户修改 `HDR 峰值映射` 导致目标输出模式改变时，
     * 原地通过 `detachFromGLContext` / `attachToGLContext` 切换 10-bit 原生 HDR ↔ 8-bit sRGB EGL 窗口，
     * 完全不中断 ExoPlayer 解码与 `SurfaceTexture` 生产者。
     */
    private fun reconfigureEglOutputModeIfNeeded(desiredMode: Int) {
        if (eglReconfigureLocked || desiredMode == activeEglOutputMode) return
        val st = surfaceTexture ?: return
        if (!rawOutputSurface.isValid) return

        val detached = runCatching { st.detachFromGLContext() }.isSuccess
        if (!detached) {
            Log.w(TAG, "SurfaceTexture.detachFromGLContext failed; staying in mode=$activeEglOutputMode")
            eglReconfigureLocked = true
            if (activeEglOutputMode == VideoColorRenderParams.OUTPUT_SDR_SRGB) {
                nativeHdrWindowBlocked = true
            }
            return
        }
        destroyGlObjectsLocked()
        destroyContextAndWindowLocked()

        var rebuilt = buildGlPipelineLocked(desiredMode)
        if (!rebuilt) {
            Log.e(TAG, "Failed to rebuild GL pipeline for mode=$desiredMode; attempting SDR recovery")
            nativeHdrWindowBlocked = true
            destroyGlObjectsLocked()
            destroyContextAndWindowLocked()
            rebuilt = buildGlPipelineLocked(VideoColorRenderParams.OUTPUT_SDR_SRGB)
        }
        if (!rebuilt || eglWindowSurface === EGL14.EGL_NO_SURFACE || oesTexId == 0) {
            Log.e(TAG, "GL pipeline rebuild and SDR fallback both failed; triggering direct surface fallback")
            destroyGlObjectsLocked()
            destroyContextAndWindowLocked()
            notifyFatalGlError()
            return
        }
        val attached = runCatching { st.attachToGLContext(oesTexId) }.onFailure { err ->
            Log.e(TAG, "SurfaceTexture.attachToGLContext failed after reconfigure", err)
        }.isSuccess
        if (!attached) {
            destroyGlObjectsLocked()
            destroyContextAndWindowLocked()
            notifyFatalGlError()
            return
        }
        Log.i(TAG, "Reconfigured EGL output surface to mode=$activeEglOutputMode (requested=$desiredMode)")
    }

    private fun notifyFatalGlError() {
        if (fatalErrorNotified.compareAndSet(false, true)) {
            onFatalGlError?.invoke()
        }
    }

    private fun handleFatalEglErrorLocked(stage: String, eglErr: Int) {
        Log.e(
            TAG,
            "Fatal EGL error at $stage (err=0x${Integer.toHexString(eglErr)}); tearing down GL context for direct surface fallback"
        )
        destroyGlObjectsLocked()
        destroyContextAndWindowLocked()
        notifyFatalGlError()
    }

    private fun onVideoFrameAvailable() {
        if (released.get()) return
        applyPendingMediaResetIfNeededLocked()
        val st = surfaceTexture ?: return
        if (eglDisplay === EGL14.EGL_NO_DISPLAY || eglWindowSurface === EGL14.EGL_NO_SURFACE) return

        runCatching {
            st.updateTexImage()
            st.getTransformMatrix(stMatrix)
            hasLatchedFrame = true

            // Android 13+ (Quest 3 = Android 14 / API 34)：读取本帧真实硬件 HAL_DATASPACE，零延迟捕获无容器头的 HDR10/HLG
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val ds = st.dataSpace
                if (ds != 0 && ds != lastRawDataSpace) {
                    lastRawDataSpace = ds
                    val parsed = VideoColorDetector.fromAndroidDataSpace(ds)
                    frameDetectedColor = parsed
                    Log.i(
                        TAG,
                        "SurfaceTexture frame DataSpace=0x${Integer.toHexString(ds)} -> " +
                            "badge=${parsed?.badge ?: "SDR"} isHdr=${parsed?.isHdr ?: false} " +
                            "transfer=${parsed?.colorTransfer} space=${parsed?.colorSpace}"
                    )
                    if (parsed != null) {
                        onFrameDataSpaceDetected?.invoke(parsed)
                    }
                    // 色彩空间变化时立即刷新氛围光采样
                    lastSampleNs = 0L
                }
            }

            val instantSnap = pendingPostSeekInstantSnap.getAndSet(false)
            renderCurrentTexToOutput(
                forceAmbientSample = false,
                forceInstantAutofocusSnap = instantSnap
            )
        }.onFailure { err ->
            Log.w(TAG, "onVideoFrameAvailable error: ${err.message}")
        }
    }

    private fun renderCurrentTexToOutput(
        forceAmbientSample: Boolean,
        forceInstantAutofocusSnap: Boolean = false
    ) {
        if (released.get()) return
        if (eglDisplay === EGL14.EGL_NO_DISPLAY || eglWindowSurface === EGL14.EGL_NO_SURFACE) return

        val effectiveColor = currentEffectiveDetectedColor()
        val userConfig = userConfigRef.get()
        val desiredEglMode = resolveDesiredEglOutputMode(effectiveColor)
        if (desiredEglMode != activeEglOutputMode) {
            reconfigureEglOutputModeIfNeeded(desiredEglMode)
            if (eglWindowSurface === EGL14.EGL_NO_SURFACE) return
        }

        // 查询 OpenXR MediaPanel Swapchain 精确像素宽高并校验 EGL 表面有效性
        val widthOk = EGL14.eglQuerySurface(eglDisplay, eglWindowSurface, EGL14.EGL_WIDTH, queryBuf, 0)
        val rawSurfaceW = queryBuf[0]
        val heightOk = widthOk && EGL14.eglQuerySurface(eglDisplay, eglWindowSurface, EGL14.EGL_HEIGHT, queryBuf, 0)
        val rawSurfaceH = queryBuf[0]
        if (!heightOk || rawSurfaceW <= 0 || rawSurfaceH <= 0) {
            val err = EGL14.eglGetError()
            Log.w(
                TAG,
                "eglQuerySurface invalid/failed (ok=$heightOk, w=$rawSurfaceW, h=$rawSurfaceH, err=0x${Integer.toHexString(err)})"
            )
            if (err == EGL14.EGL_BAD_SURFACE || err == EGL14.EGL_CONTEXT_LOST) {
                handleFatalEglErrorLocked("eglQuerySurface", err)
            }
            return
        }
        val surfaceW = rawSurfaceW
        val surfaceH = rawSurfaceH

        val screenParams = VideoColorPipelinePolicy.resolveRenderParams(
            detected = effectiveColor,
            userConfig = userConfig,
            activeOutputMode = activeEglOutputMode
        )

        val nowNs = System.nanoTime()
        val dtSec = if (lastRenderFrameNs == 0L) {
            0f
        } else {
            ((nowNs - lastRenderFrameNs).coerceAtLeast(0L) / 1_000_000_000.0).toFloat().coerceAtMost(0.10f)
        }
        lastRenderFrameNs = nowNs

        val stereoLayout = stereoLayoutRef.get()
        val stereoCfg = stereoRenderConfigRef.get()
        val autofocusCfg = autofocusConfigRef.get()
        val isStereoLayout = stereoLayout != StereoLayout.MONO

        var ranSyncAutofocusSnap = false
        val liveAutofocusDeg = if (isStereoLayout && autofocusCfg.enabled) {
            if (forceInstantAutofocusSnap && stereoFboId != 0) {
                ranSyncAutofocusSnap = true
                stereoPboPrimed = false
                stereoPboWriteSlot = 0
                lastStereoSampleNs = nowNs
                val roiParams = resolveStereoRoiColorParams(effectiveColor, userConfig)
                sampleStereoRoiSyncForInstantSnap(
                    stereoLayout = stereoLayout,
                    roiColorParams = roiParams,
                    autofocusCfg = autofocusCfg,
                    nowMs = nowNs / 1_000_000L
                )
            } else {
                autofocusController.tickSmooth(dtSec)
            }
        } else {
            0f
        }

        val effectiveShift = if (!isStereoLayout || stereoCfg.compareOriginal) {
            ZERO_STEREO_SHIFT
        } else {
            VideoStereoShaderMath.computeUvShift(
                projection = stereoCfg.projection,
                stereoLayout = stereoLayout,
                effectiveHorizontalDeg = liveAutofocusDeg
            )
        }

        val hasActiveStereoPass = isStereoLayout && (
            abs(effectiveShift.deltaU) > 1e-6f ||
                abs(effectiveShift.deltaV) > 1e-6f
            )
        val pass1StereoLayoutInt = if (!hasActiveStereoPass) {
            STEREO_LAYOUT_NONE
        } else {
            when (stereoLayout) {
                StereoLayout.SIDE_BY_SIDE -> STEREO_LAYOUT_SBS
                StereoLayout.TOP_BOTTOM -> STEREO_LAYOUT_TB
                StereoLayout.MONO -> STEREO_LAYOUT_NONE
            }
        }

        val eyeHalfTexelX: Float
        val eyeHalfTexelY: Float
        when (pass1StereoLayoutInt) {
            STEREO_LAYOUT_SBS -> {
                val eyeW = (surfaceW * 0.5f).coerceAtLeast(1f)
                val eyeH = surfaceH.coerceAtLeast(1).toFloat()
                // 按 1 个亮度像素（等于 YUV 4:2:0 的半个色度纹素）限幅，彻底杜绝 SBS 中缝亮度与色度双线性串色
                eyeHalfTexelX = (1.0f / eyeW).coerceIn(0.00025f, 0.004f)
                eyeHalfTexelY = (1.0f / eyeH).coerceIn(0.00025f, 0.004f)
            }
            STEREO_LAYOUT_TB -> {
                val eyeW = surfaceW.coerceAtLeast(1).toFloat()
                val eyeH = (surfaceH * 0.5f).coerceAtLeast(1f)
                eyeHalfTexelX = (1.0f / eyeW).coerceIn(0.00025f, 0.004f)
                eyeHalfTexelY = (1.0f / eyeH).coerceIn(0.00025f, 0.004f)
            }
            else -> {
                eyeHalfTexelX = 0f
                eyeHalfTexelY = 0f
            }
        }

        // Pass 1：全分辨率 1:1 输出至 OpenXR MediaPanel Surface（原生 10-bit HDR 或高精度 GPU HDR→SDR + 近距自动对焦汇聚减压）
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, surfaceW, surfaceH)
        drawOesQuad(
            cropX = 0f,
            cropY = 0f,
            cropW = 1f,
            cropH = 1f,
            colorParams = screenParams,
            stereoLayoutMode = pass1StereoLayoutInt,
            stereoShiftU = effectiveShift.deltaU,
            stereoShiftV = effectiveShift.deltaV,
            eyeHalfTexelX = eyeHalfTexelX,
            eyeHalfTexelY = eyeHalfTexelY
        )
        if (!EGL14.eglSwapBuffers(eglDisplay, eglWindowSurface)) {
            val err = EGL14.eglGetError()
            consecutiveSwapFailures++
            Log.e(
                TAG,
                "eglSwapBuffers failed (#$consecutiveSwapFailures, err=0x${Integer.toHexString(err)})"
            )
            if (err == EGL14.EGL_BAD_SURFACE ||
                err == EGL14.EGL_CONTEXT_LOST ||
                consecutiveSwapFailures >= MAX_CONSECUTIVE_SWAP_FAILURES
            ) {
                handleFatalEglErrorLocked("eglSwapBuffers", err)
            }
            return
        }
        consecutiveSwapFailures = 0

        // Pass 2A：仅在氛围模式下按 ~4Hz（每 250ms）采样 16×10 FBO，始终走 Rec.709 sRGB 色调映射，保证氛围光颜色鲜艳准确
        if (ambientSamplingEnabled.get()) {
            if (forceAmbientSample || lastSampleNs == 0L || nowNs - lastSampleNs >= SAMPLE_INTERVAL_NS) {
                lastSampleNs = nowNs
                val ambientParams = VideoColorPipelinePolicy.resolveAmbientSampleParams(
                    detected = effectiveColor,
                    userConfig = userConfig
                )
                sampleDownscaledEdgeFrame(ambientParams)
            }
        }

        // Pass 2B：仅在 3D 立体且开启「近距自动对焦」时按 ~12Hz（每 85ms）异步双 PBO 采集 256×64 原始未偏移注视 ROI
        if (isStereoLayout && autofocusCfg.enabled && stereoFboId != 0) {
            if (ranSyncAutofocusSnap) {
                emitStereoRuntimeSnapshotIfChanged(force = true)
            } else {
                if (lastStereoSampleNs == 0L || nowNs - lastStereoSampleNs >= STEREO_AUTOFOCUS_INTERVAL_NS) {
                    lastStereoSampleNs = nowNs
                    val roiParams = resolveStereoRoiColorParams(effectiveColor, userConfig)
                    sampleStereoRoiAsyncForAutofocus(
                        stereoLayout = stereoLayout,
                        roiColorParams = roiParams,
                        autofocusCfg = autofocusCfg
                    )
                }
                emitStereoRuntimeSnapshotIfChanged(force = false)
            }
        }
    }

    private fun resolveStereoRoiColorParams(
        detected: DetectedVideoColorInfo,
        userConfig: VideoColorConfig
    ): VideoColorRenderParams {
        // 仅保留 HDR 传输模式覆盖，隔离用户曝光/对比度/饱和度滑块，保证视差分析恒定获得清晰稳健的 Rec.709 sRGB 亮度对比
        val neutralGradingConfig = userConfig.clamped().copy(
            exposure = VideoColorConfig.DEFAULT_EXPOSURE,
            contrast = VideoColorConfig.DEFAULT_CONTRAST,
            saturation = VideoColorConfig.DEFAULT_SATURATION,
            gamma = VideoColorConfig.DEFAULT_GAMMA
        )
        return VideoColorPipelinePolicy.resolveAmbientSampleParams(
            detected = detected,
            userConfig = neutralGradingConfig
        )
    }

    private fun drawStereoRoiToFboLocked(
        stereoLayout: StereoLayout,
        roiColorParams: VideoColorRenderParams
    ) {
        val gU = liveGazeEyeU.coerceIn(
            VideoStereoShaderMath.ROI_CENTER_CLAMP_U_MIN,
            VideoStereoShaderMath.ROI_CENTER_CLAMP_U_MAX
        )
        val gV = liveGazeEyeV.coerceIn(
            VideoStereoShaderMath.ROI_CENTER_CLAMP_V_MIN,
            VideoStereoShaderMath.ROI_CENTER_CLAMP_V_MAX
        )
        // 126° H × 72° V 宽视角 ROI（单眼 UV 0.70 × 0.40），确保 4.8cm 贴脸与偏下视野完整落入 256×64 缓冲
        val roiU0 = (gU - 0.35f).coerceIn(0f, 0.30f)
        val roiV0 = (gV - 0.20f).coerceIn(0f, 0.60f)

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, stereoFboId)
        GLES30.glReadBuffer(GLES30.GL_COLOR_ATTACHMENT0)

        when (stereoLayout) {
            StereoLayout.SIDE_BY_SIDE -> {
                val stepX = (0.35f / STEREO_ROI_EYE_WIDTH) * ROI_BOX_TAP_SCALE
                val stepY = (0.40f / STEREO_ROI_HEIGHT) * ROI_BOX_TAP_SCALE
                // 左眼原始未偏移宽视角 ROI（[gU-0.35, gU+0.35] × [gV-0.20, gV+0.20]）+ 3×3 抗混叠盒式预滤波 -> 左半幅 [0, 0, 128, 64]
                GLES20.glViewport(0, 0, STEREO_ROI_EYE_WIDTH, STEREO_ROI_HEIGHT)
                drawOesQuad(
                    cropX = roiU0 * 0.5f,
                    cropY = roiV0,
                    cropW = 0.35f,
                    cropH = 0.40f,
                    colorParams = roiColorParams,
                    roiBoxTapStepX = stepX,
                    roiBoxTapStepY = stepY,
                    roiClampMinU = 0.0005f,
                    roiClampMinV = 0.0005f,
                    roiClampMaxU = 0.4995f,
                    roiClampMaxV = 0.9995f
                )
                // 右眼原始未偏移宽视角 ROI + 3×3 抗混叠盒式预滤波 -> 右半幅 [128, 0, 128, 64]
                GLES20.glViewport(STEREO_ROI_EYE_WIDTH, 0, STEREO_ROI_EYE_WIDTH, STEREO_ROI_HEIGHT)
                drawOesQuad(
                    cropX = 0.5f + roiU0 * 0.5f,
                    cropY = roiV0,
                    cropW = 0.35f,
                    cropH = 0.40f,
                    colorParams = roiColorParams,
                    roiBoxTapStepX = stepX,
                    roiBoxTapStepY = stepY,
                    roiClampMinU = 0.5005f,
                    roiClampMinV = 0.0005f,
                    roiClampMaxU = 0.9995f,
                    roiClampMaxV = 0.9995f
                )
            }
            StereoLayout.TOP_BOTTOM -> {
                val stepX = (0.70f / STEREO_ROI_EYE_WIDTH) * ROI_BOX_TAP_SCALE
                val stepY = (0.20f / STEREO_ROI_HEIGHT) * ROI_BOX_TAP_SCALE
                // GL 底向上坐标：左眼在 TOP [0.5, 1.0]，右眼在 BOTTOM [0.0, 0.5]，严格限幅防跨中缝
                GLES20.glViewport(0, 0, STEREO_ROI_EYE_WIDTH, STEREO_ROI_HEIGHT)
                drawOesQuad(
                    cropX = roiU0,
                    cropY = 0.5f + roiV0 * 0.5f,
                    cropW = 0.70f,
                    cropH = 0.20f,
                    colorParams = roiColorParams,
                    roiBoxTapStepX = stepX,
                    roiBoxTapStepY = stepY,
                    roiClampMinU = 0.0005f,
                    roiClampMinV = 0.5005f,
                    roiClampMaxU = 0.9995f,
                    roiClampMaxV = 0.9995f
                )
                GLES20.glViewport(STEREO_ROI_EYE_WIDTH, 0, STEREO_ROI_EYE_WIDTH, STEREO_ROI_HEIGHT)
                drawOesQuad(
                    cropX = roiU0,
                    cropY = roiV0 * 0.5f,
                    cropW = 0.70f,
                    cropH = 0.20f,
                    colorParams = roiColorParams,
                    roiBoxTapStepX = stepX,
                    roiBoxTapStepY = stepY,
                    roiClampMinU = 0.0005f,
                    roiClampMinV = 0.0005f,
                    roiClampMaxU = 0.9995f,
                    roiClampMaxV = 0.4995f
                )
            }
            StereoLayout.MONO -> Unit
        }
    }

    private fun sampleStereoRoiSyncForInstantSnap(
        stereoLayout: StereoLayout,
        roiColorParams: VideoColorRenderParams,
        autofocusCfg: VrAutofocusConfig,
        nowMs: Long
    ): Float {
        val readOk = runCatching {
            drawStereoRoiToFboLocked(stereoLayout, roiColorParams)
            // 跳进度首帧 / 开关切档必须解绑 PBO 同步直读当前锁存帧，确保 Pass 1 首帧零延迟对齐
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            GLES30.glReadBuffer(GLES30.GL_COLOR_ATTACHMENT0)
            stereoSyncReadBuffer.clear()
            GLES20.glReadPixels(
                0,
                0,
                STEREO_ROI_WIDTH,
                STEREO_ROI_HEIGHT,
                GLES20.GL_RGBA,
                GLES20.GL_UNSIGNED_BYTE,
                stereoSyncReadBuffer
            )
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)

            stereoSyncReadBuffer.position(0)
            stereoSyncReadBuffer.get(stereoRgbaScratch, 0, STEREO_ROI_BYTES)
            true
        }.getOrElse { err ->
            Log.w(TAG, "sampleStereoRoiSyncForInstantSnap error: ${err.message}")
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            false
        }
        if (!readOk) {
            return autofocusController.currentAutofocusOffsetDeg
        }
        val measurement = stereoDisparityAnalyzer.analyzeAutofocusFrame(
            rgba256x64 = stereoRgbaScratch
        )
        return autofocusController.snapImmediatelyAfterSeek(
            measurement = measurement,
            userIpdMeters = liveUserIpdMeters,
            config = autofocusCfg,
            nowMs = nowMs
        )
    }

    private fun sampleStereoRoiAsyncForAutofocus(
        stereoLayout: StereoLayout,
        roiColorParams: VideoColorRenderParams,
        autofocusCfg: VrAutofocusConfig
    ) {
        drawStereoRoiToFboLocked(stereoLayout, roiColorParams)

        val writeSlot = stereoPboWriteSlot
        val readSlot = 1 - writeSlot

        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, stereoPboIds[writeSlot])
        GLES30.glReadPixels(
            0,
            0,
            STEREO_ROI_WIDTH,
            STEREO_ROI_HEIGHT,
            GLES30.GL_RGBA,
            GLES30.GL_UNSIGNED_BYTE,
            0
        )

        var readReady = false
        if (stereoPboPrimed) {
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, stereoPboIds[readSlot])
            val mapped = GLES30.glMapBufferRange(
                GLES30.GL_PIXEL_PACK_BUFFER,
                0,
                STEREO_ROI_BYTES,
                GLES30.GL_MAP_READ_BIT
            ) as? ByteBuffer
            if (mapped != null) {
                mapped.position(0)
                mapped.get(stereoRgbaScratch, 0, STEREO_ROI_BYTES)
                GLES30.glUnmapBuffer(GLES30.GL_PIXEL_PACK_BUFFER)
                readReady = true
            }
        }

        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        stereoPboWriteSlot = readSlot
        stereoPboPrimed = true

        if (readReady) {
            val measurement = stereoDisparityAnalyzer.analyzeAutofocusFrame(
                rgba256x64 = stereoRgbaScratch
            )
            autofocusController.onStereoFrameMeasured(
                measurement = measurement,
                userIpdMeters = liveUserIpdMeters,
                config = autofocusCfg,
                nowMs = System.nanoTime() / 1_000_000L
            )
        }
    }

    private fun emitStereoRuntimeSnapshotIfChanged(force: Boolean) {
        val listener = onStereoRuntimeSnapshot ?: return
        val nowNs = System.nanoTime()
        if (!force && lastSnapshotEmitNs != 0L && nowNs - lastSnapshotEmitNs < STEREO_SNAPSHOT_INTERVAL_NS) {
            return
        }
        val current = autofocusController.snapshot()
        val prev = lastEmittedSnapshot
        val meaningfulChange = if (force) {
            current != prev
        } else {
            current.isReliefActive != prev.isReliefActive ||
                current.statusReason != prev.statusReason ||
                current.activeZone != prev.activeZone ||
                current.matchedPatchCount != prev.matchedPatchCount ||
                current.totalPatchCount != prev.totalPatchCount ||
                abs(current.autofocusOffsetDeg - prev.autofocusOffsetDeg) >= 0.05f ||
                nullableFloatChanged(current.rawDisparityDeg, prev.rawDisparityDeg, 0.08f) ||
                nullableFloatChanged(current.residualDisparityDeg, prev.residualDisparityDeg, 0.08f) ||
                nullableFloatChanged(current.estimatedDistanceMeters, prev.estimatedDistanceMeters, 0.05f) ||
                abs(current.confidence - prev.confidence) >= 0.04f
        }
        if (!meaningfulChange) return
        lastEmittedSnapshot = current
        lastSnapshotEmitNs = nowNs
        listener(current)
    }

    private fun nullableFloatChanged(a: Float?, b: Float?, epsilon: Float): Boolean = when {
        a == null && b == null -> false
        a == null || b == null -> true
        else -> abs(a - b) >= epsilon
    }

    private fun sampleDownscaledEdgeFrame(ambientParams: VideoColorRenderParams) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboId)
        GLES30.glReadBuffer(GLES30.GL_COLOR_ATTACHMENT0)
        GLES20.glViewport(0, 0, SAMPLE_WIDTH, SAMPLE_HEIGHT)

        when (stereoLayoutRef.get()) {
            StereoLayout.SIDE_BY_SIDE -> drawOesQuad(0f, 0f, 0.5f, 1f, ambientParams)
            StereoLayout.TOP_BOTTOM -> drawOesQuad(0f, 0.5f, 1f, 0.5f, ambientParams)
            else -> drawOesQuad(0f, 0f, 1f, 1f, ambientParams)
        }

        val writeSlot = pboWriteSlot
        val readSlot = 1 - writeSlot

        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, pboIds[writeSlot])
        GLES30.glReadPixels(
            0,
            0,
            SAMPLE_WIDTH,
            SAMPLE_HEIGHT,
            GLES30.GL_RGBA,
            GLES30.GL_UNSIGNED_BYTE,
            0
        )

        if (pboPrimed) {
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, pboIds[readSlot])
            val mapped = GLES30.glMapBufferRange(
                GLES30.GL_PIXEL_PACK_BUFFER,
                0,
                SAMPLE_BYTES,
                GLES30.GL_MAP_READ_BIT
            ) as? ByteBuffer
            if (mapped != null) {
                mapped.position(0)
                mapped.get(rgbaScratch, 0, SAMPLE_BYTES)
                GLES30.glUnmapBuffer(GLES30.GL_PIXEL_PACK_BUFFER)
                onSampledRgbaFrame(rgbaScratch, SAMPLE_WIDTH, SAMPLE_HEIGHT)
            }
        }

        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        pboWriteSlot = readSlot
        pboPrimed = true
    }

    private fun drawOesQuad(
        cropX: Float,
        cropY: Float,
        cropW: Float,
        cropH: Float,
        colorParams: VideoColorRenderParams,
        stereoLayoutMode: Int = STEREO_LAYOUT_NONE,
        stereoShiftU: Float = 0f,
        stereoShiftV: Float = 0f,
        eyeHalfTexelX: Float = 0f,
        eyeHalfTexelY: Float = 0f,
        roiBoxTapStepX: Float = 0f,
        roiBoxTapStepY: Float = 0f,
        roiClampMinU: Float = 0f,
        roiClampMinV: Float = 0f,
        roiClampMaxU: Float = 1f,
        roiClampMaxV: Float = 1f
    ) {
        GLES20.glUseProgram(programId)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
        GLES20.glUniform1i(uTexLoc, 0)
        GLES20.glUniformMatrix4fv(uTexMatrixLoc, 1, false, stMatrix, 0)
        GLES20.glUniform4f(uUvCropLoc, cropX, cropY, cropW, cropH)

        GLES20.glUniform1i(uTransferModeLoc, colorParams.transferMode)
        GLES20.glUniform1f(uIsBt2020Loc, if (colorParams.isBt2020) 1f else 0f)
        GLES20.glUniform1i(uOutputModeLoc, colorParams.outputMode)
        GLES20.glUniform4f(
            uHdrParamsLoc,
            colorParams.hdrPeakNits,
            VideoColorPipelinePolicy.computeSafeExposure(colorParams.exposure),
            colorParams.contrast,
            colorParams.saturation
        )
        GLES20.glUniform1f(uGammaLoc, colorParams.gamma)
        GLES20.glUniform1f(uInvPeakScaleLoc, VideoColorPipelinePolicy.computeInvPeakScale(colorParams.hdrPeakNits))
        GLES20.glUniform1f(uInvGammaLoc, VideoColorPipelinePolicy.computeInvOutputGamma(colorParams.gamma))
        GLES20.glUniform1i(uBypassColorLoc, if (colorParams.bypassColorPipeline) 1 else 0)

        GLES20.glUniform1i(uStereoLayoutLoc, stereoLayoutMode)
        GLES20.glUniform2f(uStereoShiftLoc, stereoShiftU, stereoShiftV)
        GLES20.glUniform2f(uEyeHalfTexelLoc, eyeHalfTexelX, eyeHalfTexelY)
        GLES20.glUniform2f(uRoiBoxTapStepLoc, roiBoxTapStepX, roiBoxTapStepY)
        GLES20.glUniform4f(uRoiClampBoundsLoc, roiClampMinU, roiClampMinV, roiClampMaxU, roiClampMaxV)

        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, quadVboId)
        GLES20.glEnableVertexAttribArray(aPosLoc)
        GLES20.glVertexAttribPointer(aPosLoc, 2, GLES20.GL_FLOAT, false, 16, 0)

        GLES20.glEnableVertexAttribArray(aUvLoc)
        GLES20.glVertexAttribPointer(aUvLoc, 2, GLES20.GL_FLOAT, false, 16, 8)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(aPosLoc)
        GLES20.glDisableVertexAttribArray(aUvLoc)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
    }

    private fun destroyGlObjectsLocked() {
        if (eglDisplay === EGL14.EGL_NO_DISPLAY || eglContext === EGL14.EGL_NO_CONTEXT) return
        runCatching {
            if (eglWindowSurface !== EGL14.EGL_NO_SURFACE) {
                EGL14.eglMakeCurrent(eglDisplay, eglWindowSurface, eglWindowSurface, eglContext)
            }
            if (stereoPboIds[0] != 0 || stereoPboIds[1] != 0) {
                GLES30.glDeleteBuffers(2, stereoPboIds, 0)
                stereoPboIds[0] = 0
                stereoPboIds[1] = 0
            }
            stereoPboPrimed = false
            stereoPboWriteSlot = 0
            if (stereoFboId != 0) {
                GLES20.glDeleteFramebuffers(1, intArrayOf(stereoFboId), 0)
                stereoFboId = 0
            }
            if (stereoFboTexId != 0) {
                GLES20.glDeleteTextures(1, intArrayOf(stereoFboTexId), 0)
                stereoFboTexId = 0
            }
            if (pboIds[0] != 0 || pboIds[1] != 0) {
                GLES30.glDeleteBuffers(2, pboIds, 0)
                pboIds[0] = 0
                pboIds[1] = 0
            }
            if (fboId != 0) {
                GLES20.glDeleteFramebuffers(1, intArrayOf(fboId), 0)
                fboId = 0
            }
            if (fboTexId != 0) {
                GLES20.glDeleteTextures(1, intArrayOf(fboTexId), 0)
                fboTexId = 0
            }
            if (oesTexId != 0) {
                GLES20.glDeleteTextures(1, intArrayOf(oesTexId), 0)
                oesTexId = 0
            }
            if (quadVboId != 0) {
                GLES20.glDeleteBuffers(1, intArrayOf(quadVboId), 0)
                quadVboId = 0
            }
            if (programId != 0) {
                GLES20.glDeleteProgram(programId)
                programId = 0
            }
        }
    }

    private fun destroyContextAndWindowLocked() {
        if (eglDisplay === EGL14.EGL_NO_DISPLAY) return
        runCatching {
            EGL14.eglMakeCurrent(
                eglDisplay,
                EGL14.EGL_NO_SURFACE,
                EGL14.EGL_NO_SURFACE,
                EGL14.EGL_NO_CONTEXT
            )
        }
        if (eglWindowSurface !== EGL14.EGL_NO_SURFACE) {
            runCatching { EGL14.eglDestroySurface(eglDisplay, eglWindowSurface) }
            eglWindowSurface = EGL14.EGL_NO_SURFACE
        }
        if (eglContext !== EGL14.EGL_NO_CONTEXT) {
            runCatching { EGL14.eglDestroyContext(eglDisplay, eglContext) }
            eglContext = EGL14.EGL_NO_CONTEXT
        }
    }

    private fun teardownGlLocked(releaseSurfaceTexture: Boolean) {
        if (releaseSurfaceTexture) {
            pendingPostSeekInstantSnap.set(false)
            autofocusController.reset()
            hasLatchedFrame = false
            runCatching { surfaceTexture?.setOnFrameAvailableListener(null) }
            runCatching { inputSurface?.release() }
            inputSurface = null
            runCatching { surfaceTexture?.release() }
            surfaceTexture = null
        }

        destroyGlObjectsLocked()
        destroyContextAndWindowLocked()

        if (releaseSurfaceTexture) {
            if (eglDisplay !== EGL14.EGL_NO_DISPLAY) {
                if (eglInitialized) {
                    runCatching { EGL14.eglTerminate(eglDisplay) }
                    eglInitialized = false
                }
                eglDisplay = EGL14.EGL_NO_DISPLAY
            }
            runCatching { EGL14.eglReleaseThread() }
        }
    }

    private fun createProgram(vertexSrc: String, fragmentSrc: String): Int {
        val vShader = compileShader(GLES20.GL_VERTEX_SHADER, vertexSrc)
        if (vShader == 0) return 0
        val fShader = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSrc)
        if (fShader == 0) {
            GLES20.glDeleteShader(vShader)
            return 0
        }
        val prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, vShader)
        GLES20.glAttachShader(prog, fShader)
        GLES20.glLinkProgram(prog)
        val linkStatus = IntArray(1)
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, linkStatus, 0)
        GLES20.glDeleteShader(vShader)
        GLES20.glDeleteShader(fShader)
        if (linkStatus[0] == 0) {
            val info = GLES20.glGetProgramInfoLog(prog)
            Log.e(TAG, "Program link failed: $info")
            GLES20.glDeleteProgram(prog)
            return 0
        }
        return prog
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val info = GLES20.glGetShaderInfoLog(shader)
            Log.e(TAG, "Shader compile failed (type=$type): $info")
            GLES20.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    private fun eglErrHex(): String = "0x${Integer.toHexString(EGL14.eglGetError())}"

    companion object {
        private const val TAG = "VideoAmbientTee"
        private const val EGL_GL_COLORSPACE_KHR = 0x309D
        private const val EGL_GL_COLORSPACE_BT2020_PQ_EXT = 0x3340
        private const val EGL_GL_COLORSPACE_BT2020_HLG_EXT = 0x3540

        const val SAMPLE_WIDTH = 16
        const val SAMPLE_HEIGHT = 10
        const val SAMPLE_BYTES = SAMPLE_WIDTH * SAMPLE_HEIGHT * 4
        const val STEREO_ROI_WIDTH = StereoDisparityAnalyzer.ROI_TOTAL_WIDTH
        const val STEREO_ROI_HEIGHT = StereoDisparityAnalyzer.ROI_TOTAL_HEIGHT
        const val STEREO_ROI_EYE_WIDTH = StereoDisparityAnalyzer.ROI_EYE_WIDTH
        const val STEREO_ROI_BYTES = StereoDisparityAnalyzer.ROI_RGBA_BYTES
        private const val EGL_WINDOW_ATTACH_MAX_ATTEMPTS = 4
        private val EGL_WINDOW_ATTACH_RETRY_DELAYS_MS = longArrayOf(10L, 20L, 35L)
        private const val CREATE_TIMEOUT_MS = 1_600L
        private const val MAX_CONSECUTIVE_SWAP_FAILURES = 3
        private const val SAMPLE_INTERVAL_NS = 250_000_000L
        private const val STEREO_AUTOFOCUS_INTERVAL_NS = 85_000_000L
        private const val STEREO_SNAPSHOT_INTERVAL_NS = 200_000_000L
        private const val ROI_BOX_TAP_SCALE = 0.35f

        private const val STEREO_LAYOUT_NONE = 0
        private const val STEREO_LAYOUT_SBS = 1
        private const val STEREO_LAYOUT_TB = 2

        private val ZERO_STEREO_SHIFT = StereoUvShift(0f, 0f)

        private val QUAD_VERTEX_DATA = floatArrayOf(
            -1f, -1f, 0f, 0f,
            1f, -1f, 1f, 0f,
            -1f, 1f, 0f, 1f,
            1f, 1f, 1f, 1f
        )

        private const val VERTEX_SHADER = """
            precision highp float;
            attribute vec2 aPos;
            attribute vec2 aUv;
            uniform mat4 uTexMatrix;
            uniform vec4 uUvCrop;
            varying vec2 vTexCoord;
            varying vec2 vRawUv;
            varying vec2 vCroppedUv;
            void main() {
                vRawUv = aUv;
                vec2 croppedUv = uUvCrop.xy + aUv * uUvCrop.zw;
                vCroppedUv = croppedUv;
                vTexCoord = (uTexMatrix * vec4(croppedUv, 0.0, 1.0)).xy;
                gl_Position = vec4(aPos, 0.0, 1.0);
            }
        """

        // 高精度 highp float 双输出 + VR180 近距自动对焦汇聚减压 / 3×3 抗混叠宽视角 ROI 预滤波着色器：
        // - uStereoLayout == 0 且 uRoiBoxTapStep.x <= 0（2D / Mono / 氛围 16×10 FBO）：与原路径 100% 一致；
        // - uStereoLayout == 0 且 uRoiBoxTapStep.x > 0（Pass 2B 256×64 宽视角 126°×72° 原始 ROI FBO）：3×3 盒式抗混叠预滤波，严守单眼裁剪边界不跨缝；
        // - uStereoLayout == 1 (SBS) / 2 (TB)：在 uTexMatrix 变换前拆眼，施加对称水平汇聚减压、越界纯黑与中缝防串色限幅；
        // - uOutputMode == 1/2（原生 10-bit PQ/HLG EGL 表面）：无调色时零损直出，调色时在线性 BT.2020 调整后精准重编 PQ/HLG；
        // - uOutputMode == 0（8-bit sRGB 主屏或采样 FBO）：ST.2084 PQ / HLG EOTF -> BT.2020->BT.709 -> BT.2390 膝点映射 -> sRGB。
        private const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision highp float;
            uniform samplerExternalOES uTex;
            uniform mat4 uTexMatrix;
            uniform int uTransferMode;
            uniform float uIsBt2020;
            uniform int uOutputMode;
            uniform vec4 uHdrParams;
            uniform float uGamma;
            uniform float uInvPeakScale;
            uniform float uInvGamma;
            uniform int uBypassColor;
            uniform int uStereoLayout;
            uniform vec2 uStereoShift;
            uniform vec2 uEyeHalfTexel;
            uniform vec2 uRoiBoxTapStep;
            uniform vec4 uRoiClampBounds;
            varying vec2 vTexCoord;
            varying vec2 vRawUv;
            varying vec2 vCroppedUv;

            const mat3 BT2020_TO_709 = mat3(
                 1.6604910, -0.1245505, -0.0181508,
                -0.5876411,  1.1328999, -0.1005789,
                -0.0728499, -0.0083494,  1.1187297
            );

            vec3 pqEotfToNits(vec3 e) {
                const float invM1 = 1.0 / 0.1593017578125;
                const float invM2 = 1.0 / 78.84375;
                const float c1 = 0.8359375;
                const float c2 = 18.8515625;
                const float c3 = 18.6875;
                vec3 p = pow(max(e, vec3(1e-7)), vec3(invM2));
                vec3 num = max(p - vec3(c1), vec3(0.0));
                vec3 den = max(vec3(c2) - vec3(c3) * p, vec3(1e-6));
                return 10000.0 * pow(max(num / den, vec3(1e-7)), vec3(invM1));
            }

            vec3 nitsToPqOetf(vec3 nits) {
                const float m1 = 0.1593017578125;
                const float m2 = 78.84375;
                const float c1 = 0.8359375;
                const float c2 = 18.8515625;
                const float c3 = 18.6875;
                vec3 y = clamp(nits * 0.0001, 0.0, 1.0);
                vec3 ym = pow(max(y, vec3(1e-7)), vec3(m1));
                vec3 num = vec3(c1) + vec3(c2) * ym;
                vec3 den = vec3(1.0) + vec3(c3) * ym;
                return pow(max(num / max(den, vec3(1e-6)), vec3(1e-7)), vec3(m2));
            }

            vec3 hlgInverseOetf(vec3 e) {
                const float invA = 1.0 / 0.17883277;
                const float b = 0.28466892;
                const float c = 0.55991073;
                vec3 low = (e * e) * (1.0 / 3.0);
                vec3 high = (exp((e - vec3(c)) * invA) + vec3(b)) * (1.0 / 12.0);
                return mix(low, high, step(vec3(0.5), e));
            }

            vec3 hlgOetf(vec3 scene) {
                const float a = 0.17883277;
                const float b = 0.28466892;
                const float c = 0.55991073;
                vec3 s = clamp(scene, 0.0, 1.0);
                vec3 low = sqrt(3.0 * s);
                vec3 high = a * log(max(12.0 * s - vec3(b), vec3(1e-6))) + vec3(c);
                return clamp(mix(low, high, step(vec3(1.0 / 12.0), s)), 0.0, 1.0);
            }

            vec3 linearToSrgb(vec3 lin) {
                const float invSrgbGamma = 1.0 / 2.4;
                vec3 c = clamp(lin, 0.0, 1.0);
                vec3 low = c * 12.92;
                vec3 high = 1.055 * pow(max(c, vec3(1e-7)), vec3(invSrgbGamma)) - 0.055;
                return mix(low, high, step(vec3(0.0031308), c));
            }

            vec4 applyColorPipeline(vec4 texel) {
                vec3 rgb = clamp(texel.rgb, 0.0, 1.0);

                // 分支 A：原生 10-bit PQ HDR 表面上的实时调色（不降级为 SDR）
                if (uOutputMode == 1) {
                    vec3 nits = pqEotfToNits(rgb) * uHdrParams.y;
                    if (abs(uGamma - 1.0) > 0.002) {
                        vec3 normNits = max(nits * (1.0 / 203.0), vec3(1e-7));
                        nits = pow(normNits, vec3(uInvGamma)) * 203.0;
                    }
                    if (abs(uHdrParams.z - 1.0) > 0.002) {
                        vec3 normNits = max(nits * (1.0 / 36.0), vec3(1e-5));
                        nits = pow(normNits, vec3(uHdrParams.z)) * 36.0;
                    }
                    if (abs(uHdrParams.w - 1.0) > 0.002) {
                        float luma2020 = dot(nits, vec3(0.2627, 0.6780, 0.0593));
                        nits = max(mix(vec3(luma2020), nits, uHdrParams.w), vec3(0.0));
                    }
                    return vec4(nitsToPqOetf(nits), texel.a);
                }

                // 分支 B：原生 10-bit HLG HDR 表面上的实时调色
                if (uOutputMode == 2) {
                    vec3 scene = hlgInverseOetf(rgb) * uHdrParams.y;
                    if (abs(uGamma - 1.0) > 0.002) {
                        scene = pow(max(scene, vec3(1e-7)), vec3(uInvGamma));
                    }
                    if (abs(uHdrParams.z - 1.0) > 0.002) {
                        scene = pow(max(scene * (1.0 / 0.18), vec3(1e-5)), vec3(uHdrParams.z)) * 0.18;
                    }
                    if (abs(uHdrParams.w - 1.0) > 0.002) {
                        float luma2020 = dot(scene, vec3(0.2627, 0.6780, 0.0593));
                        scene = max(mix(vec3(luma2020), scene, uHdrParams.w), vec3(0.0));
                    }
                    return vec4(hlgOetf(scene), texel.a);
                }

                // 分支 C：8-bit sRGB 主屏或 16×10 / 256×64 采样 FBO —— 完整 HDR -> Rec.709 sRGB 色调映射
                vec3 lin;
                if (uTransferMode == 1) {
                    lin = pqEotfToNits(rgb) * (1.0 / 160.0);
                } else if (uTransferMode == 2) {
                    vec3 scene = hlgInverseOetf(rgb);
                    float ys = dot(scene, vec3(0.2627, 0.6780, 0.0593));
                    lin = scene * pow(max(ys, 1e-6), 0.2) * (1000.0 / 160.0);
                } else {
                    lin = pow(max(rgb, vec3(1e-7)), vec3(2.2));
                }

                if (uIsBt2020 > 0.5) {
                    float luma2020 = max(dot(lin, vec3(0.2627, 0.6780, 0.0593)), 0.0);
                    vec3 lin709 = BT2020_TO_709 * lin;
                    float minCh = min(lin709.r, min(lin709.g, lin709.b));
                    if (minCh < 0.0) {
                        float t = luma2020 / max(luma2020 - minCh, 1e-5);
                        lin709 = mix(vec3(luma2020), lin709, clamp(t, 0.0, 1.0));
                    }
                    lin = max(lin709, vec3(0.0));
                }

                lin *= uHdrParams.y;

                if (uTransferMode != 0) {
                    float luma = dot(lin, vec3(0.2126, 0.7152, 0.0722));
                    if (luma > 1e-6) {
                        float adjLuma = luma * uInvPeakScale;
                        float ks = 0.55;
                        float mappedLuma = adjLuma;
                        if (adjLuma > ks) {
                            float h = 1.0 - ks;
                            float d = adjLuma - ks;
                            mappedLuma = ks + h * (d / (d + h));
                        }
                        vec3 scaled = lin * (mappedLuma / luma);
                        float maxCh = max(scaled.r, max(scaled.g, scaled.b));
                        if (maxCh > 1.0) {
                            float overflow = (maxCh - 1.0) / (maxCh + 0.5);
                            scaled = mix(scaled / maxCh, vec3(mappedLuma), overflow * 0.55);
                        }
                        lin = clamp(scaled, 0.0, 1.0);
                    } else {
                        lin = vec3(0.0);
                    }
                }

                vec3 srgb = linearToSrgb(lin);

                if (abs(uGamma - 1.0) > 0.002) {
                    srgb = pow(max(srgb, vec3(1e-7)), vec3(uInvGamma));
                }
                if (abs(uHdrParams.z - 1.0) > 0.002) {
                    srgb = clamp((srgb - vec3(0.5)) * uHdrParams.z + vec3(0.5), 0.0, 1.0);
                }
                if (abs(uHdrParams.w - 1.0) > 0.002) {
                    float gLuma = dot(srgb, vec3(0.2126, 0.7152, 0.0722));
                    srgb = clamp(mix(vec3(gLuma), srgb, uHdrParams.w), 0.0, 1.0);
                }

                return vec4(clamp(srgb, 0.0, 1.0), texel.a);
            }

            void main() {
                if (uStereoLayout == 0) {
                    vec4 texel;
                    if (uRoiBoxTapStep.x > 0.0) {
                        vec3 accum = vec3(0.0);
                        for (int iy = -1; iy <= 1; iy++) {
                            for (int ix = -1; ix <= 1; ix++) {
                                vec2 uv = clamp(
                                    vCroppedUv + vec2(float(ix), float(iy)) * uRoiBoxTapStep,
                                    uRoiClampBounds.xy,
                                    uRoiClampBounds.zw
                                );
                                vec2 tapUv = (uTexMatrix * vec4(uv, 0.0, 1.0)).xy;
                                accum += texture2D(uTex, tapUv).rgb;
                            }
                        }
                        texel = vec4(accum * (1.0 / 9.0), 1.0);
                    } else {
                        texel = texture2D(uTex, vTexCoord);
                    }
                    if (uBypassColor == 1) {
                        gl_FragColor = texel;
                        return;
                    }
                    gl_FragColor = applyColorPipeline(texel);
                    return;
                }

                int eyeIndex = 0;
                vec2 eyeUv = vRawUv;
                if (uStereoLayout == 1) {
                    if (vRawUv.x < 0.5) {
                        eyeIndex = 0;
                        eyeUv = vec2(vRawUv.x * 2.0, vRawUv.y);
                    } else {
                        eyeIndex = 1;
                        eyeUv = vec2((vRawUv.x - 0.5) * 2.0, vRawUv.y);
                    }
                } else {
                    if (vRawUv.y >= 0.5) {
                        eyeIndex = 0;
                        eyeUv = vec2(vRawUv.x, (vRawUv.y - 0.5) * 2.0);
                    } else {
                        eyeIndex = 1;
                        eyeUv = vec2(vRawUv.x, vRawUv.y * 2.0);
                    }
                }

                vec2 srcEye = (eyeIndex == 0)
                    ? vec2(eyeUv.x + uStereoShift.x, eyeUv.y - uStereoShift.y)
                    : vec2(eyeUv.x - uStereoShift.x, eyeUv.y + uStereoShift.y);

                vec4 outColor;
                if (srcEye.x < 0.0 || srcEye.x > 1.0 || srcEye.y < 0.0 || srcEye.y > 1.0) {
                    outColor = vec4(0.0, 0.0, 0.0, 1.0);
                } else {
                    vec2 clampedEye = clamp(srcEye, uEyeHalfTexel, vec2(1.0) - uEyeHalfTexel);
                    vec2 fullUv;
                    if (uStereoLayout == 1) {
                        fullUv = (eyeIndex == 0)
                            ? vec2(clampedEye.x * 0.5, clampedEye.y)
                            : vec2(0.5 + clampedEye.x * 0.5, clampedEye.y);
                    } else {
                        fullUv = (eyeIndex == 0)
                            ? vec2(clampedEye.x, 0.5 + clampedEye.y * 0.5)
                            : vec2(clampedEye.x, clampedEye.y * 0.5);
                    }
                    vec2 sampleUv = (uTexMatrix * vec4(fullUv, 0.0, 1.0)).xy;
                    vec4 texel = texture2D(uTex, sampleUv);
                    outColor = (uBypassColor == 1) ? texel : applyColorPipeline(texel);
                }

                gl_FragColor = outColor;
            }
        """

        fun create(
            rawOutputSurface: Surface,
            initialStereoLayout: StereoLayout,
            initialDetectedColor: DetectedVideoColorInfo = DetectedVideoColorInfo(),
            initialUserConfig: VideoColorConfig = VideoColorConfig(),
            initialAmbientSamplingEnabled: Boolean = true,
            onSampledRgbaFrame: (rgbaBottomUp: ByteArray, width: Int, height: Int) -> Unit,
            onFrameDataSpaceDetected: ((DetectedVideoColorInfo) -> Unit)? = null,
            onFatalGlError: (() -> Unit)? = null,
            onStereoRuntimeSnapshot: ((VrStereoRuntimeSnapshot) -> Unit)? = null
        ): VideoAmbientSurfaceTee? {
            if (!rawOutputSurface.isValid) return null
            val thread = HandlerThread("VideoAmbientTee", Process.THREAD_PRIORITY_DISPLAY).apply {
                start()
            }
            val handler = Handler(thread.looper)
            val tee = VideoAmbientSurfaceTee(
                rawOutputSurface = rawOutputSurface,
                workerThread = thread,
                workerHandler = handler,
                stereoLayoutRef = AtomicReference(initialStereoLayout),
                engineColorRef = AtomicReference(initialDetectedColor),
                userConfigRef = AtomicReference(initialUserConfig.clamped()),
                ambientSamplingEnabled = AtomicBoolean(initialAmbientSamplingEnabled),
                onSampledRgbaFrame = onSampledRgbaFrame,
                onFrameDataSpaceDetected = onFrameDataSpaceDetected,
                onFatalGlError = onFatalGlError,
                onStereoRuntimeSnapshot = onStereoRuntimeSnapshot
            )
            var ok = false
            val latch = CountDownLatch(1)
            handler.post {
                try {
                    ok = tee.initOnWorkerThread()
                } finally {
                    latch.countDown()
                }
            }
            val finished = runCatching { latch.await(CREATE_TIMEOUT_MS, TimeUnit.MILLISECONDS) }.getOrDefault(false)
            if (!finished || !ok || tee.inputSurface?.isValid != true) {
                Log.w(TAG, "create() failed: finished=$finished ok=$ok")
                tee.releaseBlocking()
                return null
            }
            return tee
        }

        /**
         * 非阻塞回调创建接口：在专用 GL 工作线程完成 EGL/Shader/VBO/FBO 初始化后通过 [onReady] 回调返回；
         * 初始化失败时自动异步释放资源并回调 `onReady(null)`。
         */
        fun createAsync(
            rawOutputSurface: Surface,
            initialStereoLayout: StereoLayout,
            initialDetectedColor: DetectedVideoColorInfo = DetectedVideoColorInfo(),
            initialUserConfig: VideoColorConfig = VideoColorConfig(),
            initialAmbientSamplingEnabled: Boolean = true,
            onSampledRgbaFrame: (rgbaBottomUp: ByteArray, width: Int, height: Int) -> Unit,
            onFrameDataSpaceDetected: ((DetectedVideoColorInfo) -> Unit)? = null,
            onFatalGlError: (() -> Unit)? = null,
            onStereoRuntimeSnapshot: ((VrStereoRuntimeSnapshot) -> Unit)? = null,
            onReady: (VideoAmbientSurfaceTee?) -> Unit
        ) {
            if (!rawOutputSurface.isValid) {
                onReady(null)
                return
            }
            val thread = HandlerThread("VideoAmbientTee", Process.THREAD_PRIORITY_DISPLAY).apply {
                start()
            }
            val handler = Handler(thread.looper)
            val tee = VideoAmbientSurfaceTee(
                rawOutputSurface = rawOutputSurface,
                workerThread = thread,
                workerHandler = handler,
                stereoLayoutRef = AtomicReference(initialStereoLayout),
                engineColorRef = AtomicReference(initialDetectedColor),
                userConfigRef = AtomicReference(initialUserConfig.clamped()),
                ambientSamplingEnabled = AtomicBoolean(initialAmbientSamplingEnabled),
                onSampledRgbaFrame = onSampledRgbaFrame,
                onFrameDataSpaceDetected = onFrameDataSpaceDetected,
                onFatalGlError = onFatalGlError,
                onStereoRuntimeSnapshot = onStereoRuntimeSnapshot
            )
            val posted = handler.post {
                val ok = tee.initOnWorkerThread()
                val valid = ok && tee.inputSurface?.isValid == true && !tee.released.get()
                if (valid) {
                    onReady(tee)
                } else {
                    Log.w(TAG, "createAsync() failed: ok=$ok")
                    tee.releaseAsync()
                    onReady(null)
                }
            }
            if (!posted) {
                Log.w(TAG, "createAsync() failed to post init task")
                tee.releaseAsync()
                onReady(null)
            }
        }

        /**
         * 协程挂起式异步创建接口（在 `Dispatchers.IO` 启动工作线程并挂起等待 GL 线程初始化，主线程 0 阻塞）：
         * - 若协程在初始化完成前被取消或超出 [timeoutMs] 超时，立即自动触发 [releaseAsync] 销毁刚创建的 EGL/Surface，绝不泄漏。
         */
        suspend fun createSuspending(
            rawOutputSurface: Surface,
            initialStereoLayout: StereoLayout,
            initialDetectedColor: DetectedVideoColorInfo = DetectedVideoColorInfo(),
            initialUserConfig: VideoColorConfig = VideoColorConfig(),
            initialAmbientSamplingEnabled: Boolean = true,
            onSampledRgbaFrame: (rgbaBottomUp: ByteArray, width: Int, height: Int) -> Unit,
            onFrameDataSpaceDetected: ((DetectedVideoColorInfo) -> Unit)? = null,
            onFatalGlError: (() -> Unit)? = null,
            onStereoRuntimeSnapshot: ((VrStereoRuntimeSnapshot) -> Unit)? = null,
            timeoutMs: Long = CREATE_TIMEOUT_MS
        ): VideoAmbientSurfaceTee? = withContext(Dispatchers.IO) {
            if (!rawOutputSurface.isValid) return@withContext null
            var createdTee: VideoAmbientSurfaceTee? = null
            try {
                createdTee = withTimeoutOrNull(timeoutMs) {
                    suspendCancellableCoroutine<VideoAmbientSurfaceTee?> { cont ->
                        val delivered = AtomicBoolean(false)
                        val thread = HandlerThread("VideoAmbientTee", Process.THREAD_PRIORITY_DISPLAY).apply {
                            start()
                        }
                        val handler = Handler(thread.looper)
                        val tee = VideoAmbientSurfaceTee(
                            rawOutputSurface = rawOutputSurface,
                            workerThread = thread,
                            workerHandler = handler,
                            stereoLayoutRef = AtomicReference(initialStereoLayout),
                            engineColorRef = AtomicReference(initialDetectedColor),
                            userConfigRef = AtomicReference(initialUserConfig.clamped()),
                            ambientSamplingEnabled = AtomicBoolean(initialAmbientSamplingEnabled),
                            onSampledRgbaFrame = onSampledRgbaFrame,
                            onFrameDataSpaceDetected = onFrameDataSpaceDetected,
                            onFatalGlError = onFatalGlError,
                            onStereoRuntimeSnapshot = onStereoRuntimeSnapshot
                        )
                        cont.invokeOnCancellation {
                            if (delivered.compareAndSet(false, true)) {
                                tee.releaseAsync()
                            }
                        }
                        val posted = handler.post {
                            if (tee.released.get() || delivered.get()) {
                                tee.releaseAsync()
                                return@post
                            }
                            val ok = tee.initOnWorkerThread()
                            val valid = ok && tee.inputSurface?.isValid == true && !tee.released.get()
                            if (valid && delivered.compareAndSet(false, true)) {
                                cont.resume(tee) { _, valueToRelease, _ ->
                                    valueToRelease.releaseAsync()
                                }
                            } else {
                                if (!valid) {
                                    Log.w(TAG, "createSuspending() failed: ok=$ok")
                                }
                                tee.releaseAsync()
                                if (delivered.compareAndSet(false, true)) {
                                    cont.resume(null)
                                }
                            }
                        }
                        if (!posted) {
                            Log.w(TAG, "createSuspending() failed to post init task")
                            tee.releaseAsync()
                            if (delivered.compareAndSet(false, true)) {
                                cont.resume(null)
                            }
                        }
                    }
                }
                if (createdTee != null && !currentCoroutineContext().isActive) {
                    createdTee.releaseAsync()
                    return@withContext null
                }
                createdTee
            } catch (cancel: CancellationException) {
                createdTee?.releaseAsync()
                throw cancel
            }
        }
    }
}
