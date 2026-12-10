package com.spatialmedia.player

import com.spatialmedia.domain.StereoLayout
import com.spatialmedia.domain.VideoProjection
import com.spatialmedia.domain.VrAutofocusConfig
import com.spatialmedia.domain.VrStereoRuntimeSnapshot
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * 传入 GLES 3.0 片段着色器的单眼归一化 UV 偏移量：
 * - 左眼采样：`eu_L = eu + deltaU`, `ev_L = ev - deltaV`
 * - 右眼采样：`eu_R = eu - deltaU`, `ev_R = ev + deltaV`
 *
 * 符号约定（经 VR180 `Equirect180ShapeOptions` 与 GL 底向上坐标实证）：
 * - `deltaU > 0`：左眼画面左移、右眼画面右移，总收敛视差减小 `2 * effectiveHorizontalDeg`（推远减压、缓解近距斗鸡眼）。
 */
data class StereoUvShift(
    val deltaU: Float,
    val deltaV: Float
)

/**
 * 实时近距自动对焦单帧中心走廊多区视差测量结果。
 */
data class AutofocusFrameMeasurement(
    val rawCenterDispDeg: Float,
    val confidence: Float,
    val lrcOk: Boolean,
    val hasSufficientTexture: Boolean,
    val matchedPatchCount: Int = 0,
    val totalPatchCount: Int = 0,
    val activeZone: String = ""
)

/**
 * 纯 Kotlin 立体视差光学几何与着色器坐标换算工具（零 Android/GL 依赖，100% JVM 可测）。
 */
object VideoStereoShaderMath {
    const val DEFAULT_USER_IPD_METERS = 0.063f
    const val MIN_USER_IPD_METERS = 0.050f
    const val MAX_USER_IPD_METERS = 0.078f

    const val MIN_AUTOFOCUS_HORIZONTAL_DEG = 0f
    const val MAX_AUTOFOCUS_HORIZONTAL_DEG = 8.0f

    // 126° H × 72° V 宽视角 ROI 中心限幅：水平半宽 63°/180° = 0.35，垂直半高 36°/180° = 0.20
    const val ROI_CENTER_CLAMP_U_MIN = 0.35f
    const val ROI_CENTER_CLAMP_U_MAX = 0.65f
    const val ROI_CENTER_CLAMP_V_MIN = 0.20f
    const val ROI_CENTER_CLAMP_V_MAX = 0.80f
    const val ROI_CENTER_CLAMP_MIN = ROI_CENTER_CLAMP_U_MIN
    const val ROI_CENTER_CLAMP_MAX = ROI_CENTER_CLAMP_U_MAX

    private const val MAX_ABS_VERTICAL_DEG = 3.0f

    fun sanitizeIpdMeters(ipdMeters: Float): Float =
        if (ipdMeters.isFinite() && ipdMeters > 0f) {
            ipdMeters.coerceIn(MIN_USER_IPD_METERS, MAX_USER_IPD_METERS)
        } else {
            DEFAULT_USER_IPD_METERS
        }

    /**
     * 将自动对焦单眼水平角度偏移换算为着色器单眼归一化 UV 偏移量 [StereoUvShift]：
     * - `StereoLayout.MONO` 强制归零；
     * - `effectiveHorizontalDeg` 严格限幅于 `[0°, 8.0°]`（仅单边推远减压，严防反向拉近或背景过推发散）；
     * - `effectiveVerticalDeg == 0f` 时 `deltaV = 0f`；
     * - `VR180` / `FLAT_2D` / `CURVED_2D` 水平除以 `180°`，`VR360` 水平除以 `360°`。
     */
    fun computeUvShift(
        projection: VideoProjection,
        stereoLayout: StereoLayout,
        effectiveHorizontalDeg: Float,
        effectiveVerticalDeg: Float = 0f
    ): StereoUvShift {
        if (stereoLayout == StereoLayout.MONO) {
            return StereoUvShift(0f, 0f)
        }
        val hDeg = if (effectiveHorizontalDeg.isFinite()) {
            effectiveHorizontalDeg.coerceIn(
                MIN_AUTOFOCUS_HORIZONTAL_DEG,
                MAX_AUTOFOCUS_HORIZONTAL_DEG
            )
        } else {
            0f
        }
        val vDeg = if (effectiveVerticalDeg.isFinite() && effectiveVerticalDeg != 0f) {
            effectiveVerticalDeg.coerceIn(-MAX_ABS_VERTICAL_DEG, MAX_ABS_VERTICAL_DEG)
        } else {
            0f
        }
        val fovH = when (projection) {
            VideoProjection.VR360 -> 360f
            VideoProjection.VR180,
            VideoProjection.FLAT_2D,
            VideoProjection.CURVED_2D -> 180f
        }
        val fovV = 180f
        return StereoUvShift(
            deltaU = hDeg / fovH,
            deltaV = if (vDeg == 0f) 0f else vDeg / fovV
        )
    }

    /**
     * 将 Meta Spatial SDK `ReferenceSpace.LOCAL` 左手系（`+X` 右、`+Y` 上、`+Z` 前）下的实时头部前向向量
     * 投影到 VR180 球面单眼纹理坐标 `(eu, ev)`（GL 底向上：`eu=0` 最左、`eu=1` 最右、`ev=0` 最底、`ev=1` 最顶），
     * 并限幅至水平 `[0.35f, 0.65f]`、垂直 `[0.20f, 0.80f]` 以保证 `126° × 72°` 宽视角 ROI 采样绝不越界。
     */
    fun computeVr180GazeEyeUv(
        headFwdX: Float,
        headFwdY: Float,
        headFwdZ: Float,
        screenYawDeg: Float = 0f,
        screenPitchDeg: Float = 0f
    ): Pair<Float, Float> {
        val uv = FloatArray(2)
        computeVr180GazeEyeUvInto(
            headFwdX = headFwdX,
            headFwdY = headFwdY,
            headFwdZ = headFwdZ,
            screenYawDeg = screenYawDeg,
            screenPitchDeg = screenPitchDeg,
            outUv = uv,
            clampMinU = ROI_CENTER_CLAMP_U_MIN,
            clampMaxU = ROI_CENTER_CLAMP_U_MAX,
            clampMinV = ROI_CENTER_CLAMP_V_MIN,
            clampMaxV = ROI_CENTER_CLAMP_V_MAX
        )
        return uv[0] to uv[1]
    }

    /**
     * 零堆分配兼容重载（水平与垂直共用对称限幅区间 `[clampMin, clampMax]`）。
     */
    fun computeVr180GazeEyeUvInto(
        headFwdX: Float,
        headFwdY: Float,
        headFwdZ: Float,
        screenYawDeg: Float = 0f,
        screenPitchDeg: Float = 0f,
        outUv: FloatArray,
        clampMin: Float,
        clampMax: Float
    ) {
        computeVr180GazeEyeUvInto(
            headFwdX = headFwdX,
            headFwdY = headFwdY,
            headFwdZ = headFwdZ,
            screenYawDeg = screenYawDeg,
            screenPitchDeg = screenPitchDeg,
            outUv = outUv,
            clampMinU = clampMin,
            clampMaxU = clampMax,
            clampMinV = clampMin,
            clampMaxV = clampMax
        )
    }

    /**
     * 零堆分配版本（供 15Hz Spatial `SystemBase` 热路径复用预分配 `FloatArray(2)`，支持独立水平/垂直 ROI 限幅）。
     */
    fun computeVr180GazeEyeUvInto(
        headFwdX: Float,
        headFwdY: Float,
        headFwdZ: Float,
        screenYawDeg: Float = 0f,
        screenPitchDeg: Float = 0f,
        outUv: FloatArray,
        clampMinU: Float = ROI_CENTER_CLAMP_U_MIN,
        clampMaxU: Float = ROI_CENTER_CLAMP_U_MAX,
        clampMinV: Float = ROI_CENTER_CLAMP_V_MIN,
        clampMaxV: Float = ROI_CENTER_CLAMP_V_MAX
    ) {
        if (!headFwdX.isFinite() || !headFwdY.isFinite() || !headFwdZ.isFinite()) {
            outUv[0] = 0.5f
            outUv[1] = 0.5f
            return
        }
        val len = sqrt(
            headFwdX.toDouble() * headFwdX.toDouble() +
                headFwdY.toDouble() * headFwdY.toDouble() +
                headFwdZ.toDouble() * headFwdZ.toDouble()
        )
        if (!len.isFinite() || len < 1e-5) {
            outUv[0] = 0.5f
            outUv[1] = 0.5f
            return
        }
        val gx = headFwdX.toDouble() / len
        val gy = headFwdY.toDouble() / len
        val gz = headFwdZ.toDouble() / len

        val safeYaw = if (screenYawDeg.isFinite()) screenYawDeg.toDouble() else 0.0
        val safePitch = if (screenPitchDeg.isFinite()) screenPitchDeg.toDouble() else 0.0
        val yawRad = Math.toRadians(safeYaw)
        val pitchRad = Math.toRadians(safePitch)
        val sinY = sin(yawRad)
        val cosY = cos(yawRad)
        val sinP = sin(pitchRad)
        val cosP = cos(pitchRad)

        // 与 MainActivity.computeVideoPose / SpatialPanelPlacementMath 严格一致的左手系正交基
        val fwdX = sinY * cosP
        val fwdY = sinP
        val fwdZ = cosY * cosP

        val rightX = cosY
        val rightZ = -sinY

        val upX = -sinY * sinP
        val upY = cosP
        val upZ = -cosY * sinP

        val localX = gx * rightX + gz * rightZ
        val localY = gx * upX + gy * upY + gz * upZ
        val localZ = gx * fwdX + gy * fwdY + gz * fwdZ

        val relYawDeg = Math.toDegrees(atan2(localX, localZ)).toFloat()
        val relPitchDeg = Math.toDegrees(asin(localY.coerceIn(-1.0, 1.0))).toFloat()

        outUv[0] = (0.5f + relYawDeg / 180f).coerceIn(clampMinU, clampMaxU)
        outUv[1] = (0.5f + relPitchDeg / 180f).coerceIn(clampMinV, clampMaxV)
    }

    /**
     * 根据物距（米）与物理瞳距（米）计算双眼总汇聚视差（度）：`2 * atan(ipd / (2 * d))`。
     */
    fun disparityDegFromDistance(
        distanceMeters: Float,
        ipdMeters: Float = DEFAULT_USER_IPD_METERS
    ): Float {
        if (!distanceMeters.isFinite() || distanceMeters <= 0f) return 0f
        val safeIpd = sanitizeIpdMeters(ipdMeters).toDouble()
        val safeDist = distanceMeters.toDouble().coerceAtLeast(0.05)
        return Math.toDegrees(2.0 * atan(safeIpd / (2.0 * safeDist))).toFloat()
    }

    /**
     * 根据双眼总汇聚视差（度）与物理瞳距（米）反算估算物距（米）：`ipd / (2 * tan(dispRad / 2))`。
     * 视差接近零或发散（`<= 0.05°`）时返回 `null`。
     */
    fun distanceMetersFromDisparityDeg(
        disparityDeg: Float,
        ipdMeters: Float = DEFAULT_USER_IPD_METERS
    ): Float? {
        if (!disparityDeg.isFinite() || disparityDeg <= 0.05f) return null
        val safeIpd = sanitizeIpdMeters(ipdMeters).toDouble()
        val halfRad = Math.toRadians(disparityDeg.coerceAtMost(170f).toDouble() * 0.5)
        val t = tan(halfRad)
        if (!t.isFinite() || t <= 1e-6) return null
        return (safeIpd / (2.0 * t)).toFloat()
    }
}

/**
 * 纯 Kotlin VR180 立体视差分析引擎（零 Android/GL 依赖，预分配缓冲区实现热路径零堆分配）：
 * - 输入为 Pass 2B 采集的 `256 × 64` RGBA（左眼 `0..127`、右眼 `128..255`，GL 底向上行序，覆盖 `126° H × 72° V` 宽视角 ROI，
 *   水平分辨率 `0.984375°/px`、垂直分辨率 `1.125°/px`）；
 * - **重要约定**：Pass 2B 采样自**未施加任何着色器偏移的原始视频帧**，因此分析输出的视差恒定为原始帧绝对值，
 *   不随当前自动对焦着色器偏移产生反馈漂移；
 * - 采用收窄中心走廊 `3 × 4`（12 区，`cx ∈ {54, 64, 74}` 覆盖 `±9.8°`，`cy ∈ {14, 26, 38, 50}` 下探至 `-28°`）
 *   `18 × 14 px` 自适应权重 **Luma + 水平 Sobel-X 梯度联合 ZNCC**，配合中心走廊优先与单侧边缘贴耳抑制、
 *   粗搜（步长 2）→ 双峰细搜（±2px 步长 1）→ 3 点抛物线亚像素插值 → 双向左右一致性 LRC（`<= 2.5 px`），
 *   水平视差搜索覆盖 `[-5.9°, +51.2°]`（约 `6.5cm` 极近距贴脸）。
 */
class StereoDisparityAnalyzer {

    // 预分配复用缓冲区（零逐帧堆分配）：左右眼灰度、Sobel-X 梯度及 2D 积分图（Double 精确表示 34-bit 整数和，0-ULP 等价）
    private val leftLuma = FloatArray(ROI_EYE_PIXELS)
    private val rightLuma = FloatArray(ROI_EYE_PIXELS)
    private val leftGradX = FloatArray(ROI_EYE_PIXELS)
    private val rightGradX = FloatArray(ROI_EYE_PIXELS)

    private val leftLumaSat = DoubleArray(SAT_SIZE)
    private val leftLumaSqSat = DoubleArray(SAT_SIZE)
    private val rightLumaSat = DoubleArray(SAT_SIZE)
    private val rightLumaSqSat = DoubleArray(SAT_SIZE)
    private val leftGradSat = DoubleArray(SAT_SIZE)
    private val leftGradSqSat = DoubleArray(SAT_SIZE)
    private val rightGradSat = DoubleArray(SAT_SIZE)
    private val rightGradSqSat = DoubleArray(SAT_SIZE)

    // 粗搜网格评分与 LRC 1D 扫描评分复用缓存
    private val coarseScores = FloatArray(MAX_COARSE_CELLS)
    private val coarseDisps = IntArray(MAX_COARSE_CELLS)
    private val coarseDys = IntArray(MAX_COARSE_CELLS)
    private val lrcScores = FloatArray(ROI_EYE_WIDTH)

    // 3×4 自动对焦原始可靠区与中心走廊筛选后复用缓存（零逐帧堆分配）
    private val rawColScratch = IntArray(AUTOFOCUS_PATCH_COUNT)
    private val rawDispScratch = FloatArray(AUTOFOCUS_PATCH_COUNT)
    private val rawConfScratch = FloatArray(AUTOFOCUS_PATCH_COUNT)
    private val rawCyScratch = IntArray(AUTOFOCUS_PATCH_COUNT)

    private val afDispScratch = FloatArray(AUTOFOCUS_PATCH_COUNT)
    private val afConfScratch = FloatArray(AUTOFOCUS_PATCH_COUNT)
    private val afCyScratch = IntArray(AUTOFOCUS_PATCH_COUNT)

    // 单块匹配零分配结果槽（单线程复用）
    private var matchDispPx: Float = 0f
    private var matchConfidence: Float = 0f
    private var matchLrcPassed: Boolean = false
    private var matchHasSufficientTexture: Boolean = false

    /**
     * 将 `256 × 64` GL 底向上 RGBA 缓冲区解包至左右眼灰度与水平 Sobel-X 梯度复用缓冲区（零堆分配）。
     *
     * @return 当缓冲区长度有效并完成提取时返回 `true`。
     */
    fun extractLumaFromRgba(rgba256x64: ByteArray): Boolean {
        if (rgba256x64.size < ROI_RGBA_BYTES) return false

        for (y in 0 until ROI_EYE_HEIGHT) {
            val rowRgbaBase = y * ROI_TOTAL_WIDTH * 4
            val rowLumaBase = y * ROI_EYE_WIDTH
            for (x in 0 until ROI_EYE_WIDTH) {
                val idxL = rowRgbaBase + (x shl 2)
                val rL = rgba256x64[idxL].toInt() and 0xFF
                val gL = rgba256x64[idxL + 1].toInt() and 0xFF
                val bL = rgba256x64[idxL + 2].toInt() and 0xFF
                leftLuma[rowLumaBase + x] = ((77 * rL + 150 * gL + 29 * bL) ushr 8).toFloat()

                val idxR = rowRgbaBase + ((x + ROI_EYE_WIDTH) shl 2)
                val rR = rgba256x64[idxR].toInt() and 0xFF
                val gR = rgba256x64[idxR + 1].toInt() and 0xFF
                val bR = rgba256x64[idxR + 2].toInt() and 0xFF
                rightLuma[rowLumaBase + x] = ((77 * rR + 150 * gR + 29 * bR) ushr 8).toFloat()
            }
        }

        // 清零四周 1 像素边框并计算内部水平 Sobel-X 梯度
        leftGradX.fill(0f, 0, ROI_EYE_WIDTH)
        rightGradX.fill(0f, 0, ROI_EYE_WIDTH)
        val lastRowStart = (ROI_EYE_HEIGHT - 1) * ROI_EYE_WIDTH
        leftGradX.fill(0f, lastRowStart, ROI_EYE_PIXELS)
        rightGradX.fill(0f, lastRowStart, ROI_EYE_PIXELS)

        for (y in 1 until ROI_EYE_HEIGHT - 1) {
            val up = (y - 1) * ROI_EYE_WIDTH
            val mid = y * ROI_EYE_WIDTH
            val dn = (y + 1) * ROI_EYE_WIDTH
            leftGradX[mid] = 0f
            leftGradX[mid + ROI_EYE_WIDTH - 1] = 0f
            rightGradX[mid] = 0f
            rightGradX[mid + ROI_EYE_WIDTH - 1] = 0f

            for (x in 1 until ROI_EYE_WIDTH - 1) {
                val xm = x - 1
                val xp = x + 1
                leftGradX[mid + x] =
                    (leftLuma[up + xp] + 2f * leftLuma[mid + xp] + leftLuma[dn + xp]) -
                        (leftLuma[up + xm] + 2f * leftLuma[mid + xm] + leftLuma[dn + xm])
                rightGradX[mid + x] =
                    (rightLuma[up + xp] + 2f * rightLuma[mid + xp] + rightLuma[dn + xp]) -
                        (rightLuma[up + xm] + 2f * rightLuma[mid + xm] + rightLuma[dn + xm])
            }
        }

        // 单趟构建 8 张 2D 积分图（L/R × {luma, luma^2, gradX, gradX^2}），使任意块均值/方差与低纹理剔除均为 O(1)
        buildIntegralImages()
        return true
    }

    private fun buildIntegralImages() {
        val llSrc = leftLuma
        val rlSrc = rightLuma
        val lgSrc = leftGradX
        val rgSrc = rightGradX

        val llSat = leftLumaSat
        val llSqSat = leftLumaSqSat
        val rlSat = rightLumaSat
        val rlSqSat = rightLumaSqSat
        val lgSat = leftGradSat
        val lgSqSat = leftGradSqSat
        val rgSat = rightGradSat
        val rgSqSat = rightGradSqSat

        for (y in 0 until ROI_EYE_HEIGHT) {
            val srcRow = y * ROI_EYE_WIDTH
            val prevSatRow = y * SAT_STRIDE
            val curSatRow = (y + 1) * SAT_STRIDE

            var runLL = 0.0
            var runLL2 = 0.0
            var runRL = 0.0
            var runRL2 = 0.0
            var runLG = 0.0
            var runLG2 = 0.0
            var runRG = 0.0
            var runRG2 = 0.0

            for (x in 0 until ROI_EYE_WIDTH) {
                val srcIdx = srcRow + x
                val prevCol = prevSatRow + x + 1
                val curCol = curSatRow + x + 1

                val ll = llSrc[srcIdx].toDouble()
                runLL += ll
                runLL2 += ll * ll
                llSat[curCol] = llSat[prevCol] + runLL
                llSqSat[curCol] = llSqSat[prevCol] + runLL2

                val rl = rlSrc[srcIdx].toDouble()
                runRL += rl
                runRL2 += rl * rl
                rlSat[curCol] = rlSat[prevCol] + runRL
                rlSqSat[curCol] = rlSqSat[prevCol] + runRL2

                val lg = lgSrc[srcIdx].toDouble()
                runLG += lg
                runLG2 += lg * lg
                lgSat[curCol] = lgSat[prevCol] + runLG
                lgSqSat[curCol] = lgSqSat[prevCol] + runLG2

                val rg = rgSrc[srcIdx].toDouble()
                runRG += rg
                runRG2 += rg * rg
                rgSat[curCol] = rgSat[prevCol] + runRG
                rgSqSat[curCol] = rgSqSat[prevCol] + runRG2
            }
        }
    }

    private fun rectSum(sat: DoubleArray, x0: Int, y0: Int, x1: Int, y1: Int): Double {
        val r0 = y0 * SAT_STRIDE
        val r1 = y1 * SAT_STRIDE
        return sat[r1 + x1] - sat[r1 + x0] - sat[r0 + x1] + sat[r0 + x0]
    }

    /**
     * **实时近距自动对焦中心走廊多区测量入口（10–12Hz 热路径 & 跳进度同步瞬时帧分析）**。
     *
     * 1. 运行收窄中心走廊 `3 × 4 = 12` 个 `18 × 14 px` 特征区（`cx ∈ {54, 64, 74}` 覆盖 `±9.8°`、
     *    `cy ∈ {14, 26, 38, 50}` 下探至 `-28°` 捕获 `<10cm` 下中贴脸），搜索水平视差 `d ∈ [-6, +52] px`
     *    （`-5.9° .. +51.2°` / 约 `6.5cm`）；
     * 2. 底部行（`cy <= 26`）搜索 `dy ∈ [-3, +3]`（`±3.4°`）容忍 VR180 广角鱼眼下缘切变，上方行搜索 `dy ∈ [-2, +2]`；
     * 3. **中心走廊优先与单侧边缘贴耳抑制**：
     *    - 若中心列（`cx=64`）无可靠匹配且左右侧列不同时存在可靠匹配（单侧耳语/手臂边缘入画），直接拒绝（`lrcOk = false`）；
     *    - 保留全部中心列匹配区，左右侧列仅保留视差 `<= max(centerMax, bilateralFloor) + 4.0°` 的区，彻底屏蔽侧边贴耳误触发；
     * 4. 仅在通过中心走廊校验的有效区内聚合：`>= 3` 取第 2 近（`sorted[n - 2]`），`== 2` 一致（`<= 8.0°`）取均值否则取小值，
     *    `== 1` 仅当置信度 `>= 0.58` 才放行，并上报前景垂直区域 [AutofocusFrameMeasurement.activeZone]（`偏下` / `正中` / `偏上`）。
     */
    fun analyzeAutofocusFrame(rgba256x64: ByteArray): AutofocusFrameMeasurement {
        if (!extractLumaFromRgba(rgba256x64)) {
            return AutofocusFrameMeasurement(
                rawCenterDispDeg = 0f,
                confidence = 0f,
                lrcOk = false,
                hasSufficientTexture = false,
                matchedPatchCount = 0,
                totalPatchCount = AUTOFOCUS_PATCH_COUNT,
                activeZone = ""
            )
        }

        var rawReliableCount = 0
        var leftCount = 0
        var centerCount = 0
        var rightCount = 0
        var leftMax = Float.NEGATIVE_INFINITY
        var centerMax = Float.NEGATIVE_INFINITY
        var rightMax = Float.NEGATIVE_INFINITY
        var anyTexture = false
        var bestFallbackConf = 0f

        for (rowIdx in AF_GRID_CY.indices) {
            val cy = AF_GRID_CY[rowIdx]
            val dyRadius = if (cy <= 26) AF_LOWER_ROW_DY_RADIUS_PX else AF_UPPER_ROW_DY_RADIUS_PX
            val minDyPx = -dyRadius
            val maxDyPx = dyRadius
            for (colIdx in AF_GRID_CX.indices) {
                val cx = AF_GRID_CX[colIdx]
                matchBlockIntoScratch(
                    centerX = cx,
                    centerY = cy,
                    bw = PATCH_WIDTH,
                    bh = PATCH_HEIGHT,
                    minDispPx = AUTOFOCUS_MIN_DISP_PX,
                    maxDispPx = AUTOFOCUS_MAX_DISP_PX,
                    minDyPx = minDyPx,
                    maxDyPx = maxDyPx
                )
                if (matchHasSufficientTexture) {
                    anyTexture = true
                    if (matchConfidence > bestFallbackConf) {
                        bestFallbackConf = matchConfidence
                    }
                }
                if (matchHasSufficientTexture && matchLrcPassed && matchConfidence >= PATCH_MIN_CONFIDENCE) {
                    val dispDeg = matchDispPx * DEG_PER_PX_X
                    rawColScratch[rawReliableCount] = colIdx
                    rawDispScratch[rawReliableCount] = dispDeg
                    rawConfScratch[rawReliableCount] = matchConfidence
                    rawCyScratch[rawReliableCount] = cy
                    rawReliableCount++
                    when (colIdx) {
                        0 -> {
                            leftCount++
                            if (dispDeg > leftMax) leftMax = dispDeg
                        }

                        1 -> {
                            centerCount++
                            if (dispDeg > centerMax) centerMax = dispDeg
                        }

                        else -> {
                            rightCount++
                            if (dispDeg > rightMax) rightMax = dispDeg
                        }
                    }
                }
            }
        }

        // 无可靠匹配或纯单侧边缘入画（中心列无纹理且对侧列也无纹理）→ 拒绝误触发
        if (rawReliableCount == 0 || (centerCount == 0 && !(leftCount > 0 && rightCount > 0))) {
            return AutofocusFrameMeasurement(
                rawCenterDispDeg = 0f,
                confidence = if (rawReliableCount == 0) bestFallbackConf.coerceIn(0f, 1f) else 0f,
                lrcOk = false,
                hasSufficientTexture = anyTexture,
                matchedPatchCount = 0,
                totalPatchCount = AUTOFOCUS_PATCH_COUNT,
                activeZone = ""
            )
        }

        // 中心走廊优先过滤：允许居中贴脸及双侧跨中贴脸（平滑眉心），剔除单侧边缘贴耳/手臂高视差入侵
        val bilateralFloor = if (leftCount > 0 && rightCount > 0) {
            minOf(leftMax, rightMax)
        } else {
            Float.NEGATIVE_INFINITY
        }
        val flankMaxAllowedDeg = if (centerCount > 0) {
            maxOf(centerMax + FLANK_EDGE_MARGIN_DEG, bilateralFloor + FLANK_EDGE_MARGIN_DEG)
        } else {
            bilateralFloor + FLANK_EDGE_MARGIN_DEG
        }

        var eligibleCount = 0
        for (i in 0 until rawReliableCount) {
            val colIdx = rawColScratch[i]
            val dispDeg = rawDispScratch[i]
            if (colIdx == 1 || dispDeg <= flankMaxAllowedDeg) {
                afDispScratch[eligibleCount] = dispDeg
                afConfScratch[eligibleCount] = rawConfScratch[i]
                afCyScratch[eligibleCount] = rawCyScratch[i]
                eligibleCount++
            }
        }

        return when {
            eligibleCount >= 3 -> {
                sortTriplesAscending(afDispScratch, afConfScratch, afCyScratch, eligibleCount)
                val pickIdx = eligibleCount - 2
                AutofocusFrameMeasurement(
                    rawCenterDispDeg = afDispScratch[pickIdx],
                    confidence = afConfScratch[pickIdx].coerceIn(0f, 1f),
                    lrcOk = true,
                    hasSufficientTexture = true,
                    matchedPatchCount = eligibleCount,
                    totalPatchCount = AUTOFOCUS_PATCH_COUNT,
                    activeZone = zoneLabelForCy(afCyScratch[pickIdx])
                )
            }

            eligibleCount == 2 -> {
                sortTriplesAscending(afDispScratch, afConfScratch, afCyScratch, 2)
                val d0 = afDispScratch[0]
                val d1 = afDispScratch[1]
                val chosenDisp: Float
                val chosenConf: Float
                val chosenZone: String
                if ((d1 - d0) <= AF_TWO_PATCH_AGREE_DEG) {
                    chosenDisp = (d0 + d1) * 0.5f
                    chosenConf = (afConfScratch[0] + afConfScratch[1]) * 0.5f
                    chosenZone = zoneLabelForCy(afCyScratch[1])
                } else {
                    chosenDisp = d0
                    chosenConf = afConfScratch[0]
                    chosenZone = zoneLabelForCy(afCyScratch[0])
                }
                AutofocusFrameMeasurement(
                    rawCenterDispDeg = chosenDisp,
                    confidence = chosenConf.coerceIn(0f, 1f),
                    lrcOk = true,
                    hasSufficientTexture = true,
                    matchedPatchCount = 2,
                    totalPatchCount = AUTOFOCUS_PATCH_COUNT,
                    activeZone = chosenZone
                )
            }

            eligibleCount == 1 -> {
                val conf = afConfScratch[0].coerceIn(0f, 1f)
                val accepted = conf >= AF_SINGLE_PATCH_MIN_CONFIDENCE
                AutofocusFrameMeasurement(
                    rawCenterDispDeg = afDispScratch[0],
                    confidence = conf,
                    lrcOk = accepted,
                    hasSufficientTexture = true,
                    matchedPatchCount = 1,
                    totalPatchCount = AUTOFOCUS_PATCH_COUNT,
                    activeZone = if (accepted) zoneLabelForCy(afCyScratch[0]) else ""
                )
            }

            else -> AutofocusFrameMeasurement(
                rawCenterDispDeg = 0f,
                confidence = bestFallbackConf.coerceIn(0f, 1f),
                lrcOk = false,
                hasSufficientTexture = anyTexture,
                matchedPatchCount = 0,
                totalPatchCount = AUTOFOCUS_PATCH_COUNT,
                activeZone = ""
            )
        }
    }

    /**
     * 对称注视中心 Cyclopean 块匹配（零堆分配，结果写入实例复用槽）：
     * - 左眼窗中心 `cx + floor(d / 2)`、右眼窗中心 `cx + floor(d / 2) - d`，严格校验 `lx0, rx0 ∈ 1..maxXLimit`；
     * - 粗搜（步长 2）取两个相距 `>= 4 px` 的主次峰 → 双峰 `±2 px` 步长 1 精搜 → 固定左眼模板 3 点抛物线亚像素插值 →
     *   固定左眼 L→R 与固定右眼 R→L 双向 LRC 校验（`|d_LR + d_RL| <= 2.5 px`）。
     */
    private fun matchBlockIntoScratch(
        centerX: Int,
        centerY: Int,
        bw: Int,
        bh: Int,
        minDispPx: Int,
        maxDispPx: Int,
        minDyPx: Int,
        maxDyPx: Int
    ) {
        val halfBw = bw ushr 1
        val halfBh = bh ushr 1
        val maxXLimit = ROI_EYE_WIDTH - 1 - bw
        val maxYLimit = ROI_EYE_HEIGHT - 1 - bh
        val dyStep = if (maxDyPx - minDyPx <= 2) 1 else 2

        var coarseCount = 0
        var best1Idx = -1
        var best1Score = -2f

        var dy = minDyPx
        while (dy <= maxDyPx) {
            val halfV = dy shr 1
            val ly0 = centerY - halfV - halfBh
            val ry0 = ly0 + dy
            if (ly0 in 1..maxYLimit && ry0 in 1..maxYLimit) {
                var d = minDispPx
                while (d <= maxDispPx) {
                    val halfD = d shr 1
                    val lx0 = centerX + halfD - halfBw
                    val rx0 = lx0 - d
                    if (lx0 in 1..maxXLimit && rx0 in 1..maxXLimit) {
                        val score = hybridZncc(lx0, ly0, rx0, ry0, bw, bh)
                        if (coarseCount < MAX_COARSE_CELLS) {
                            coarseScores[coarseCount] = score
                            coarseDisps[coarseCount] = d
                            coarseDys[coarseCount] = dy
                            if (score > best1Score) {
                                best1Score = score
                                best1Idx = coarseCount
                            }
                            coarseCount++
                        }
                    }
                    d += 2
                }
            }
            dy += dyStep
        }

        if (best1Idx < 0 || best1Score <= INVALID_SCORE_SENTINEL) {
            matchDispPx = 0f
            matchConfidence = 0f
            matchLrcPassed = false
            matchHasSufficientTexture = false
            return
        }

        // 查找与主峰距离 >= 4 px 的次高峰（防御双峰/独眼局部极值）
        val peak1D = coarseDisps[best1Idx]
        val peak1V = coarseDys[best1Idx]
        var peak2Idx = -1
        var peak2Score = -2f
        for (i in 0 until coarseCount) {
            val s = coarseScores[i]
            if (s > peak2Score) {
                val distD = abs(coarseDisps[i] - peak1D)
                val distV = abs(coarseDys[i] - peak1V)
                if (distD >= SECOND_PEAK_MIN_SEP_PX || distV >= SECOND_PEAK_MIN_SEP_PX) {
                    peak2Score = s
                    peak2Idx = i
                }
            }
        }

        // 精搜主峰 ±2 px 与次峰 ±2 px（步长 1）
        var bestD = peak1D
        var bestV = peak1V
        var bestScore = best1Score

        for (peak in 0..1) {
            val pD: Int
            val pV: Int
            if (peak == 0) {
                pD = peak1D
                pV = peak1V
            } else {
                if (peak2Idx < 0 || peak2Score <= INVALID_SCORE_SENTINEL) break
                pD = coarseDisps[peak2Idx]
                pV = coarseDys[peak2Idx]
            }

            val vLo = (pV - 2).coerceAtLeast(minDyPx)
            val vHi = (pV + 2).coerceAtMost(maxDyPx)
            val dLo = (pD - 2).coerceAtLeast(minDispPx)
            val dHi = (pD + 2).coerceAtMost(maxDispPx)

            for (vCand in vLo..vHi) {
                val halfV = vCand shr 1
                val ly0 = centerY - halfV - halfBh
                val ry0 = ly0 + vCand
                if (ly0 !in 1..maxYLimit || ry0 !in 1..maxYLimit) continue

                for (dCand in dLo..dHi) {
                    val halfD = dCand shr 1
                    val lx0 = centerX + halfD - halfBw
                    val rx0 = lx0 - dCand
                    if (lx0 !in 1..maxXLimit || rx0 !in 1..maxXLimit) continue

                    val s = hybridZncc(lx0, ly0, rx0, ry0, bw, bh)
                    if (s > bestScore) {
                        bestScore = s
                        bestD = dCand
                        bestV = vCand
                    }
                }
            }
        }

        if (bestScore <= INVALID_SCORE_SENTINEL) {
            matchDispPx = 0f
            matchConfidence = 0f
            matchLrcPassed = false
            matchHasSufficientTexture = false
            return
        }

        // 固定左眼模板做 3 点抛物线水平亚像素拟合
        val lx0 = centerX + (bestD shr 1) - halfBw
        val rx0 = lx0 - bestD
        val ly0 = centerY - (bestV shr 1) - halfBh
        val ry0 = ly0 + bestV

        val subD = if (rx0 - 1 >= 1 && rx0 + 1 <= maxXLimit) {
            val sPrev = hybridZncc(lx0, ly0, rx0 + 1, ry0, bw, bh) // d - 1
            val sNext = hybridZncc(lx0, ly0, rx0 - 1, ry0, bw, bh) // d + 1
            if (sPrev > INVALID_SCORE_SENTINEL && sNext > INVALID_SCORE_SENTINEL &&
                bestScore >= sPrev && bestScore >= sNext
            ) {
                parabolicOffset(sPrev, bestScore, sNext)
            } else {
                0f
            }
        } else {
            0f
        }

        val refinedDispPx = bestD + subD
        val clampedConfidence = bestScore.coerceIn(0f, 1f)

        // 低于单区最低置信度门限时无需执行双向 LRC 校验，直接短路省去无效算力
        if (clampedConfidence < PATCH_MIN_CONFIDENCE) {
            matchDispPx = refinedDispPx
            matchConfidence = clampedConfidence
            matchLrcPassed = false
            matchHasSufficientTexture = true
            return
        }

        // 双向一致性检验（LRC）：固定左眼搜右眼 (d_LR) + 固定右眼搜左眼 (d_RL)，检查 |d_LR + d_RL| <= 2.5 px
        val dLrFixed = searchFixedLeftDisparityPx(
            lx0 = lx0,
            ly0 = ly0,
            ry0 = ry0,
            bw = bw,
            bh = bh,
            minDispPx = minDispPx,
            maxDispPx = maxDispPx,
            maxXLimit = maxXLimit
        )
        val dRlFixed = searchFixedRightReverseDisparityPx(
            rx0 = rx0,
            ry0 = ry0,
            ly0 = ly0,
            bw = bw,
            bh = bh,
            minDispPx = minDispPx,
            maxDispPx = maxDispPx,
            maxXLimit = maxXLimit
        )

        val lrcPassed = dLrFixed.isFinite() &&
            dRlFixed.isFinite() &&
            abs(refinedDispPx - dLrFixed) <= LRC_MAX_ERROR_PX &&
            abs(dLrFixed + dRlFixed) <= LRC_MAX_ERROR_PX

        matchDispPx = refinedDispPx
        matchConfidence = clampedConfidence
        matchLrcPassed = lrcPassed
        matchHasSufficientTexture = true
    }

    /**
     * 固定左眼模板 `(lx0, ly0)` 在右眼同一对齐行 `ry0` 上逐像素搜索最佳视差 `d_LR = lx0 - rx`。
     * 左眼模板的亮度/梯度均值与方差仅在循环外计算一次，并复用扫描评分缓存完成亚像素拟合。
     */
    private fun searchFixedLeftDisparityPx(
        lx0: Int,
        ly0: Int,
        ry0: Int,
        bw: Int,
        bh: Int,
        minDispPx: Int,
        maxDispPx: Int,
        maxXLimit: Int
    ): Float {
        val dLoBound = maxOf(minDispPx, lx0 - maxXLimit)
        val dHiBound = minOf(maxDispPx, lx0 - 1)
        if (dLoBound > dHiBound) return Float.NaN

        val invN = 1.0 / (bw * bh).toDouble()
        val lx1 = lx0 + bw
        val ly1 = ly0 + bh
        val meanLL = rectSum(leftLumaSat, lx0, ly0, lx1, ly1) * invN
        val varLL = rectSum(leftLumaSqSat, lx0, ly0, lx1, ly1) * invN - meanLL * meanLL
        if (varLL < MIN_BLOCK_LUMA_VAR) return Float.NaN

        val meanLG = rectSum(leftGradSat, lx0, ly0, lx1, ly1) * invN
        val varLG = rectSum(leftGradSqSat, lx0, ly0, lx1, ly1) * invN - meanLG * meanLG
        if (varLG < MIN_BLOCK_GRAD_X_VAR) return Float.NaN

        val ry1 = ry0 + bh
        var bestD = dLoBound
        var bestS = -2f
        val scores = lrcScores
        for (d in dLoBound..dHiBound) {
            val rx0 = lx0 - d
            val rx1 = rx0 + bw
            val meanRL = rectSum(rightLumaSat, rx0, ry0, rx1, ry1) * invN
            val varRL = rectSum(rightLumaSqSat, rx0, ry0, rx1, ry1) * invN - meanRL * meanRL
            val s = if (varRL < MIN_BLOCK_LUMA_VAR) {
                INVALID_SCORE_SENTINEL
            } else {
                val meanRG = rectSum(rightGradSat, rx0, ry0, rx1, ry1) * invN
                val varRG = rectSum(rightGradSqSat, rx0, ry0, rx1, ry1) * invN - meanRG * meanRG
                if (varRG < MIN_BLOCK_GRAD_X_VAR) {
                    INVALID_SCORE_SENTINEL
                } else {
                    hybridZnccWithPrecomputedStats(
                        lx0 = lx0,
                        ly0 = ly0,
                        rx0 = rx0,
                        ry0 = ry0,
                        bw = bw,
                        bh = bh,
                        invN = invN,
                        meanLL = meanLL,
                        varLL = varLL,
                        meanLG = meanLG,
                        varLG = varLG,
                        meanRL = meanRL,
                        varRL = varRL,
                        meanRG = meanRG,
                        varRG = varRG
                    )
                }
            }
            scores[d - dLoBound] = s
            if (s > bestS) {
                bestS = s
                bestD = d
            }
        }
        if (bestS <= INVALID_SCORE_SENTINEL) return Float.NaN

        val sub = if (bestD - 1 >= dLoBound && bestD + 1 <= dHiBound) {
            val sp = scores[bestD - 1 - dLoBound]
            val sn = scores[bestD + 1 - dLoBound]
            if (sp > INVALID_SCORE_SENTINEL && sn > INVALID_SCORE_SENTINEL && bestS >= sp && bestS >= sn) {
                parabolicOffset(sp, bestS, sn)
            } else {
                0f
            }
        } else {
            0f
        }
        return bestD + sub
    }

    /**
     * 固定右眼模板 `(rx0, ry0)` 在左眼同一对齐行 `ly0` 上逐像素反向搜索最佳左眼位置，返回 `d_RL = rx0 - lx`
     * （与正向 `d_LR = lx - rx` 符号互反，完全一致时 `d_LR + d_RL == 0`）。
     * 右眼模板的亮度/梯度均值与方差仅在循环外计算一次，并复用扫描评分缓存完成亚像素拟合。
     */
    private fun searchFixedRightReverseDisparityPx(
        rx0: Int,
        ry0: Int,
        ly0: Int,
        bw: Int,
        bh: Int,
        minDispPx: Int,
        maxDispPx: Int,
        maxXLimit: Int
    ): Float {
        val lxLoBound = maxOf(1, rx0 + minDispPx)
        val lxHiBound = minOf(maxXLimit, rx0 + maxDispPx)
        if (lxLoBound > lxHiBound) return Float.NaN

        val invN = 1.0 / (bw * bh).toDouble()
        val rx1 = rx0 + bw
        val ry1 = ry0 + bh
        val meanRL = rectSum(rightLumaSat, rx0, ry0, rx1, ry1) * invN
        val varRL = rectSum(rightLumaSqSat, rx0, ry0, rx1, ry1) * invN - meanRL * meanRL
        if (varRL < MIN_BLOCK_LUMA_VAR) return Float.NaN

        val meanRG = rectSum(rightGradSat, rx0, ry0, rx1, ry1) * invN
        val varRG = rectSum(rightGradSqSat, rx0, ry0, rx1, ry1) * invN - meanRG * meanRG
        if (varRG < MIN_BLOCK_GRAD_X_VAR) return Float.NaN

        val ly1 = ly0 + bh
        var bestLx = lxLoBound
        var bestS = -2f
        val scores = lrcScores
        for (lx in lxLoBound..lxHiBound) {
            val lx1 = lx + bw
            val meanLL = rectSum(leftLumaSat, lx, ly0, lx1, ly1) * invN
            val varLL = rectSum(leftLumaSqSat, lx, ly0, lx1, ly1) * invN - meanLL * meanLL
            val s = if (varLL < MIN_BLOCK_LUMA_VAR) {
                INVALID_SCORE_SENTINEL
            } else {
                val meanLG = rectSum(leftGradSat, lx, ly0, lx1, ly1) * invN
                val varLG = rectSum(leftGradSqSat, lx, ly0, lx1, ly1) * invN - meanLG * meanLG
                if (varLG < MIN_BLOCK_GRAD_X_VAR) {
                    INVALID_SCORE_SENTINEL
                } else {
                    hybridZnccWithPrecomputedStats(
                        lx0 = lx,
                        ly0 = ly0,
                        rx0 = rx0,
                        ry0 = ry0,
                        bw = bw,
                        bh = bh,
                        invN = invN,
                        meanLL = meanLL,
                        varLL = varLL,
                        meanLG = meanLG,
                        varLG = varLG,
                        meanRL = meanRL,
                        varRL = varRL,
                        meanRG = meanRG,
                        varRG = varRG
                    )
                }
            }
            scores[lx - lxLoBound] = s
            if (s > bestS) {
                bestS = s
                bestLx = lx
            }
        }
        if (bestS <= INVALID_SCORE_SENTINEL) return Float.NaN

        val sub = if (bestLx - 1 >= lxLoBound && bestLx + 1 <= lxHiBound) {
            val sp = scores[bestLx - 1 - lxLoBound]
            val sn = scores[bestLx + 1 - lxLoBound]
            if (sp > INVALID_SCORE_SENTINEL && sn > INVALID_SCORE_SENTINEL && bestS >= sp && bestS >= sn) {
                parabolicOffset(sp, bestS, sn)
            } else {
                0f
            }
        } else {
            0f
        }
        return rx0 - (bestLx + sub)
    }

    /**
     * 面向真实室内柔焦视频调优的动态权重 Luma + 水平 Sobel-X 梯度联合 ZNCC：
     * - 通过 O(1) 2D 积分图即时校验左右块亮度与梯度方差并剔除低纹理块，仅在双侧均过门限时执行内层互相关累加；
     * - 全程 `Double` 标量累加，与逐像素重算保持 0-ULP 数学等价；
     * - 亮度方差门限 `9.0`（std >= 3.0）与水平 Sobel-X 梯度方差门限 `16.0`（RMS >= 4.0），
     *   仍可稳定剔除纯白/纯黑墙面与纯横条纹孔径歧义，同时放行室内柔焦人脸皮肤；
     * - 动态权重：当 `varLG >= 36.0 && varRG >= 36.0` 使用 `0.65 * znccL + 0.35 * znccG`，
     *   否则使用 `0.85 * znccL + 0.15 * znccG`；
     * - 纹理不足时返回 [INVALID_SCORE_SENTINEL]（`-1.5f`）。
     */
    private fun hybridZncc(
        lx0: Int,
        ly0: Int,
        rx0: Int,
        ry0: Int,
        bw: Int,
        bh: Int
    ): Float {
        val invN = 1.0 / (bw * bh).toDouble()
        val lx1 = lx0 + bw
        val ly1 = ly0 + bh
        val meanLL = rectSum(leftLumaSat, lx0, ly0, lx1, ly1) * invN
        val varLL = rectSum(leftLumaSqSat, lx0, ly0, lx1, ly1) * invN - meanLL * meanLL
        if (varLL < MIN_BLOCK_LUMA_VAR) return INVALID_SCORE_SENTINEL

        val rx1 = rx0 + bw
        val ry1 = ry0 + bh
        val meanRL = rectSum(rightLumaSat, rx0, ry0, rx1, ry1) * invN
        val varRL = rectSum(rightLumaSqSat, rx0, ry0, rx1, ry1) * invN - meanRL * meanRL
        if (varRL < MIN_BLOCK_LUMA_VAR) return INVALID_SCORE_SENTINEL

        val meanLG = rectSum(leftGradSat, lx0, ly0, lx1, ly1) * invN
        val varLG = rectSum(leftGradSqSat, lx0, ly0, lx1, ly1) * invN - meanLG * meanLG
        if (varLG < MIN_BLOCK_GRAD_X_VAR) return INVALID_SCORE_SENTINEL

        val meanRG = rectSum(rightGradSat, rx0, ry0, rx1, ry1) * invN
        val varRG = rectSum(rightGradSqSat, rx0, ry0, rx1, ry1) * invN - meanRG * meanRG
        if (varRG < MIN_BLOCK_GRAD_X_VAR) return INVALID_SCORE_SENTINEL

        return hybridZnccWithPrecomputedStats(
            lx0 = lx0,
            ly0 = ly0,
            rx0 = rx0,
            ry0 = ry0,
            bw = bw,
            bh = bh,
            invN = invN,
            meanLL = meanLL,
            varLL = varLL,
            meanLG = meanLG,
            varLG = varLG,
            meanRL = meanRL,
            varRL = varRL,
            meanRG = meanRG,
            varRG = varRG
        )
    }

    private fun hybridZnccWithPrecomputedStats(
        lx0: Int,
        ly0: Int,
        rx0: Int,
        ry0: Int,
        bw: Int,
        bh: Int,
        invN: Double,
        meanLL: Double,
        varLL: Double,
        meanLG: Double,
        varLG: Double,
        meanRL: Double,
        varRL: Double,
        meanRG: Double,
        varRG: Double
    ): Float {
        var sumLRL = 0.0
        var sumLRG = 0.0

        val lumaL = leftLuma
        val lumaR = rightLuma
        val gradL = leftGradX
        val gradR = rightGradX

        for (dy in 0 until bh) {
            val rowL = (ly0 + dy) * ROI_EYE_WIDTH + lx0
            val rowR = (ry0 + dy) * ROI_EYE_WIDTH + rx0
            for (dx in 0 until bw) {
                val iL = rowL + dx
                val iR = rowR + dx
                sumLRL += (lumaL[iL] * lumaR[iR]).toDouble()
                sumLRG += (gradL[iL] * gradR[iR]).toDouble()
            }
        }

        val covL = sumLRL * invN - meanLL * meanRL
        val znccL = (covL / sqrt(varLL * varRL)).coerceIn(-1.0, 1.0)

        val covG = sumLRG * invN - meanLG * meanRG
        val znccG = (covG / sqrt(varLG * varRG)).coerceIn(-1.0, 1.0)

        val wLuma: Double
        val wGrad: Double
        if (varLG >= STRONG_GRAD_X_VAR_THRESHOLD && varRG >= STRONG_GRAD_X_VAR_THRESHOLD) {
            wLuma = STRONG_LUMA_ZNCC_WEIGHT
            wGrad = STRONG_GRAD_X_ZNCC_WEIGHT
        } else {
            wLuma = SOFT_LUMA_ZNCC_WEIGHT
            wGrad = SOFT_GRAD_X_ZNCC_WEIGHT
        }
        return (wLuma * znccL + wGrad * znccG).toFloat()
    }

    private fun parabolicOffset(sPrev: Float, sMid: Float, sNext: Float): Float {
        val denom = sPrev - 2f * sMid + sNext
        if (denom >= -1e-6f) return 0f
        return (0.5f * (sPrev - sNext) / denom).coerceIn(-0.5f, 0.5f)
    }

    private fun sortTriplesAscending(
        keys: FloatArray,
        values: FloatArray,
        cyVals: IntArray,
        count: Int
    ) {
        for (i in 1 until count) {
            val k = keys[i]
            val v = values[i]
            val cy = cyVals[i]
            var j = i - 1
            while (j >= 0 && keys[j] > k) {
                keys[j + 1] = keys[j]
                values[j + 1] = values[j]
                cyVals[j + 1] = cyVals[j]
                j--
            }
            keys[j + 1] = k
            values[j + 1] = v
            cyVals[j + 1] = cy
        }
    }

    private fun zoneLabelForCy(cy: Int): String = when {
        cy <= 26 -> ZONE_LOWER
        cy >= 50 -> ZONE_UPPER
        else -> ZONE_CENTER
    }

    companion object {
        const val ROI_EYE_WIDTH = 128
        const val ROI_EYE_HEIGHT = 64
        const val ROI_TOTAL_WIDTH = 256
        const val ROI_TOTAL_HEIGHT = 64
        const val ROI_RGBA_BYTES = ROI_TOTAL_WIDTH * ROI_TOTAL_HEIGHT * 4
        const val ROI_FOV_H_DEG = 126f
        const val ROI_FOV_V_DEG = 72f
        const val DEG_PER_PX_X = ROI_FOV_H_DEG / ROI_EYE_WIDTH   // 0.984375°/px
        const val DEG_PER_PX_Y = ROI_FOV_V_DEG / ROI_EYE_HEIGHT  // 1.125°/px
        const val DEG_PER_PX = DEG_PER_PX_X

        private const val ROI_EYE_PIXELS = ROI_EYE_WIDTH * ROI_EYE_HEIGHT
        private const val SAT_STRIDE = ROI_EYE_WIDTH + 1
        private const val SAT_HEIGHT = ROI_EYE_HEIGHT + 1
        private const val SAT_SIZE = SAT_STRIDE * SAT_HEIGHT

        // 18 × 14 px（17.7° × 15.8°）特征区；收窄中心走廊 3×4=12 区（±9.8° 水平防贴耳误触，下探 -28° 锁近距）
        const val PATCH_WIDTH = 18
        const val PATCH_HEIGHT = 14
        private val AF_GRID_CX = intArrayOf(54, 64, 74)
        private val AF_GRID_CY = intArrayOf(14, 26, 38, 50)
        const val AUTOFOCUS_PATCH_COUNT = 12

        const val ZONE_LOWER = "偏下"
        const val ZONE_CENTER = "正中"
        const val ZONE_UPPER = "偏上"

        // 搜索像素范围（水平 0.984375°/px，垂直 1.125°/px）
        const val AUTOFOCUS_MIN_DISP_PX = -6           // -5.9°
        const val AUTOFOCUS_MAX_DISP_PX = 52           // +51.2°（覆盖低至 ~6.5cm 极近距贴脸，防止过度推远发散）
        const val AF_LOWER_ROW_DY_RADIUS_PX = 3        // 底部行 ±3.4° 容忍 VR180 鱼眼下缘垂直切变
        const val AF_UPPER_ROW_DY_RADIUS_PX = 2        // 上方行 ±2.25° 垂直容差
        const val FLANK_EDGE_MARGIN_DEG = 4.0f         // 侧列允许超出中心/双侧底线的最大视差裕量

        private const val MAX_COARSE_CELLS = 512
        private const val SECOND_PEAK_MIN_SEP_PX = 4
        private const val INVALID_SCORE_SENTINEL = -1.5f

        // 面向真实室内柔焦视频调优的纹理门限与动态混合权重
        private const val MIN_BLOCK_LUMA_VAR = 9.0            // Luma std >= 3.0
        private const val MIN_BLOCK_GRAD_X_VAR = 16.0         // Sobel-X RMS >= 4.0
        private const val STRONG_GRAD_X_VAR_THRESHOLD = 36.0
        private const val STRONG_LUMA_ZNCC_WEIGHT = 0.65
        private const val STRONG_GRAD_X_ZNCC_WEIGHT = 0.35
        private const val SOFT_LUMA_ZNCC_WEIGHT = 0.85
        private const val SOFT_GRAD_X_ZNCC_WEIGHT = 0.15

        const val LRC_MAX_ERROR_PX = 2.5f
        const val PATCH_MIN_CONFIDENCE = 0.42f
        const val AF_SINGLE_PATCH_MIN_CONFIDENCE = 0.58f
        const val AF_TWO_PATCH_AGREE_DEG = 8.0f
    }
}

/**
 * **实时近距自动对焦平滑控制器（Autofocus v4：正常播放电影级平滑 + 跳进度首帧瞬时精准切入）**。
 *
 * 设计铁律——极近距不脱锁、中远景零呼吸感、跳进度零拖尾、彻底消除拉风箱：
 * 1. **单边减压（`>= 0°`）**：仅当视差超过当前强度档的舒适上限 `comfortDispDeg` 时介入减压，中远景目标恒为 `0°`；
 * 2. **跳进度首帧瞬时切入（[snapImmediatelyAfterSeek]）**：
 *    - 同步分析跳转后首帧，直接清零旧中值历史与回落保持计时，瞬间切至新场景最佳减压值（中远景秒归 `0°`、近距秒达目标）；
 *    - 若首帧恰为黑场/过渡暗帧，立即归 `0°` 清除旧残留并开启 `800ms` 瞬时响应窗口，首个有效画面出现瞬间一步到位；
 * 3. **连续播放五重防抖防拉风箱**：
 *    - 置信度门控（`>= 0.42` 且 LRC 通过）+ 深度贴脸加强失锁保持（`offset >= 2.5°` 时保持 `1500ms`，其余 `1000ms`）+ 极缓回落（`τ = 2.50s, 1.2°/s`）；
 *    - **5 帧滑动中值**滤除最多 2 帧异常毛刺与短暂背景闪落；
 *    - **`±0.65°` 迟滞死区**（静止或小幅微晃画面零呼吸感）；
 *    - **下调峰值保持（`RELEASE_HOLD_MS = 900ms`）**：减小减压量前持续确认 900ms，期间任一近距帧回弹即立即重置计时；
 *    - 电影级非对称阻尼 + 角速度限幅（贴脸 Attack `τ = 0.55s, 4.0°/s`；退远 Release `τ = 1.30s, 1.8°/s`；失锁 Decay `τ = 2.50s, 1.2°/s`）。
 */
class CloseUpAutofocusController {

    @Volatile
    var currentAutofocusOffsetDeg: Float = 0f
        private set

    @Volatile
    private var isEnabled: Boolean = false

    @Volatile
    private var targetOffsetDeg: Float = 0f

    @Volatile
    private var lastReliableMs: Long = NO_TIMESTAMP

    @Volatile
    private var releasePendingSinceMs: Long = NO_TIMESTAMP

    @Volatile
    private var postSeekInstantWindowUntilMs: Long = NO_TIMESTAMP

    @Volatile
    private var inSlowDecay: Boolean = false

    @Volatile
    private var inConfidenceHold: Boolean = false

    @Volatile
    private var lastConfidence: Float = 0f

    @Volatile
    private var lastRawDisparityDeg: Float? = null

    @Volatile
    private var lastResidualDisparityDeg: Float? = null

    @Volatile
    private var lastEstimatedDistanceMeters: Float? = null

    @Volatile
    private var lastMatchedPatchCount: Int = 0

    @Volatile
    private var lastTotalPatchCount: Int = 0

    @Volatile
    private var lastActiveZone: String = ""

    private val medianRing = FloatArray(MEDIAN_WINDOW_SIZE)
    private val medianScratch = FloatArray(MEDIAN_WINDOW_SIZE)
    private var medianCount: Int = 0
    private var medianIndex: Int = 0

    /**
     * 跳进度 / 开关切换 / 新片首帧同步瞬时切入入口：
     * - 清空旧中值环与 900ms 回落保持计时，避免将上一场景的减压状态拖入新场景；
     * - 若新帧可靠：直接同步将 `targetOffsetDeg` 与 `currentAutofocusOffsetDeg` 一步切至精确目标值；
     * - 若新帧为黑场/过渡无特征帧：立即归零清除旧残留，并开启 `800ms` 瞬时窗口待首个有效画面到达时一步到位。
     */
    fun snapImmediatelyAfterSeek(
        measurement: AutofocusFrameMeasurement,
        userIpdMeters: Float,
        config: VrAutofocusConfig,
        nowMs: Long
    ): Float {
        if (!config.enabled) {
            reset()
            return 0f
        }

        isEnabled = true
        medianCount = 0
        medianIndex = 0
        medianRing.fill(0f)
        releasePendingSinceMs = NO_TIMESTAMP
        inSlowDecay = false
        inConfidenceHold = false

        val safeConf = if (measurement.hasSufficientTexture && measurement.confidence.isFinite()) {
            measurement.confidence.coerceIn(0f, 1f)
        } else {
            0f
        }
        lastConfidence = safeConf
        lastMatchedPatchCount = measurement.matchedPatchCount.coerceAtLeast(0)
        lastTotalPatchCount = measurement.totalPatchCount.coerceAtLeast(0)

        val isReliable = measurement.lrcOk &&
            measurement.hasSufficientTexture &&
            measurement.rawCenterDispDeg.isFinite() &&
            safeConf >= MIN_CONFIDENCE

        if (!isReliable) {
            currentAutofocusOffsetDeg = 0f
            targetOffsetDeg = 0f
            lastReliableMs = NO_TIMESTAMP
            lastRawDisparityDeg = null
            lastResidualDisparityDeg = null
            lastEstimatedDistanceMeters = null
            lastActiveZone = ""
            postSeekInstantWindowUntilMs = nowMs + POST_SEEK_INSTANT_WINDOW_MS
            return 0f
        }

        val rawDispDeg = measurement.rawCenterDispDeg
        lastReliableMs = nowMs
        lastActiveZone = measurement.activeZone
        lastRawDisparityDeg = rawDispDeg
        lastResidualDisparityDeg = rawDispDeg
        lastEstimatedDistanceMeters = VideoStereoShaderMath.distanceMetersFromDisparityDeg(
            disparityDeg = rawDispDeg,
            ipdMeters = userIpdMeters
        )

        medianRing[0] = rawDispDeg
        medianCount = 1
        medianIndex = 1

        val rawTargetDeg = computeTargetReliefDeg(rawDispDeg, userIpdMeters, config)
        targetOffsetDeg = rawTargetDeg
        currentAutofocusOffsetDeg = rawTargetDeg
        postSeekInstantWindowUntilMs = NO_TIMESTAMP
        return currentAutofocusOffsetDeg
    }

    fun onStereoFrameMeasured(
        measurement: AutofocusFrameMeasurement,
        userIpdMeters: Float,
        config: VrAutofocusConfig,
        nowMs: Long
    ) {
        onStereoFrameMeasured(
            rawCenterDispDeg = measurement.rawCenterDispDeg,
            confidence = if (measurement.hasSufficientTexture) measurement.confidence else 0f,
            lrcOk = measurement.lrcOk && measurement.hasSufficientTexture,
            userIpdMeters = userIpdMeters,
            config = config,
            nowMs = nowMs,
            matchedPatchCount = measurement.matchedPatchCount,
            totalPatchCount = measurement.totalPatchCount,
            activeZone = measurement.activeZone
        )
    }

    fun onStereoFrameMeasured(
        rawCenterDispDeg: Float,
        confidence: Float,
        lrcOk: Boolean,
        userIpdMeters: Float,
        config: VrAutofocusConfig,
        nowMs: Long,
        matchedPatchCount: Int = 0,
        totalPatchCount: Int = 0,
        activeZone: String = ""
    ) {
        if (!config.enabled) {
            reset()
            return
        }

        isEnabled = true
        val safeConf = if (confidence.isFinite()) confidence.coerceIn(0f, 1f) else 0f
        lastConfidence = safeConf
        lastMatchedPatchCount = matchedPatchCount.coerceAtLeast(0)
        lastTotalPatchCount = totalPatchCount.coerceAtLeast(0)

        val isReliable = lrcOk && rawCenterDispDeg.isFinite() && safeConf >= MIN_CONFIDENCE
        if (!isReliable) {
            releasePendingSinceMs = NO_TIMESTAMP
            if (lastReliableMs == NO_TIMESTAMP) {
                targetOffsetDeg = 0f
                inSlowDecay = false
                inConfidenceHold = false
                lastRawDisparityDeg = null
                lastResidualDisparityDeg = null
                lastEstimatedDistanceMeters = null
                lastActiveZone = ""
            } else {
                val lostMs = (nowMs - lastReliableMs).coerceAtLeast(0L)
                val effectiveHoldMs = if (currentAutofocusOffsetDeg >= DEEP_CLOSEUP_HOLD_THRESHOLD_DEG) {
                    DEEP_CLOSEUP_HOLD_MS
                } else {
                    CONFIDENCE_HOLD_MS
                }
                if (lostMs >= effectiveHoldMs) {
                    targetOffsetDeg = 0f
                    inSlowDecay = true
                    inConfidenceHold = false
                    lastRawDisparityDeg = null
                    lastResidualDisparityDeg = null
                    lastEstimatedDistanceMeters = null
                    lastActiveZone = ""
                } else {
                    // 失锁保持期内维持当前 targetOffsetDeg 与非衰减状态，防止极近距贴镜头短暂失锁导致减压骤降
                    inConfidenceHold = true
                    inSlowDecay = false
                }
            }
            return
        }

        lastReliableMs = nowMs
        inSlowDecay = false
        inConfidenceHold = false
        lastActiveZone = activeZone
        lastRawDisparityDeg = rawCenterDispDeg
        lastResidualDisparityDeg = rawCenterDispDeg
        lastEstimatedDistanceMeters = VideoStereoShaderMath.distanceMetersFromDisparityDeg(
            disparityDeg = rawCenterDispDeg,
            ipdMeters = userIpdMeters
        )

        // 若正处于跳进度后黑场瞬时窗口（<= 800ms）内，首个有效画面立即一步切入，随后恢复电影级平滑阻尼
        val windowUntil = postSeekInstantWindowUntilMs
        if (windowUntil != NO_TIMESTAMP) {
            postSeekInstantWindowUntilMs = NO_TIMESTAMP
            if (nowMs <= windowUntil) {
                medianRing.fill(0f)
                medianRing[0] = rawCenterDispDeg
                medianCount = 1
                medianIndex = 1
                releasePendingSinceMs = NO_TIMESTAMP
                val snapTarget = computeTargetReliefDeg(rawCenterDispDeg, userIpdMeters, config)
                targetOffsetDeg = snapTarget
                currentAutofocusOffsetDeg = snapTarget
                return
            }
        }

        // 第 2 重防抖：5 帧滑动中值滤除单/双帧毛刺与短暂背景闪落
        medianRing[medianIndex] = rawCenterDispDeg
        medianIndex = (medianIndex + 1) % MEDIAN_WINDOW_SIZE
        if (medianCount < MEDIAN_WINDOW_SIZE) medianCount++

        val filteredDispDeg = computeSlidingMedian()
        val rawTargetDeg = computeTargetReliefDeg(filteredDispDeg, userIpdMeters, config)

        // 第 3 & 4 重防抖：±0.65° 迟滞死区 + 900ms 下调峰值保持（杜绝拉风箱）
        when {
            rawTargetDeg > targetOffsetDeg + HYSTERESIS_DEADBAND_DEG -> {
                // 更近一步：取消回落等待并立即更新目标（仍受 Attack 电影级阻尼平滑推进）
                releasePendingSinceMs = NO_TIMESTAMP
                targetOffsetDeg = rawTargetDeg
            }

            rawTargetDeg < targetOffsetDeg - HYSTERESIS_DEADBAND_DEG ||
                (rawTargetDeg == 0f && targetOffsetDeg > 0f) -> {
                // 想要减小减压量：必须连续保持 >= 900ms 才允许下调目标，彻底消除短暂跳回背景引起的拉风箱
                if (releasePendingSinceMs == NO_TIMESTAMP) {
                    releasePendingSinceMs = nowMs
                } else if ((nowMs - releasePendingSinceMs).coerceAtLeast(0L) >= RELEASE_HOLD_MS) {
                    targetOffsetDeg = rawTargetDeg
                    releasePendingSinceMs = NO_TIMESTAMP
                }
            }

            else -> {
                // 读数落回当前目标 ±0.65° 稳定带内，重置回落等待计时
                releasePendingSinceMs = NO_TIMESTAMP
            }
        }
    }

    /**
     * 每视频渲染帧（60Hz）调用一次，按电影级非对称指数阻尼与最大角速度限幅推进 [currentAutofocusOffsetDeg]。
     */
    fun tickSmooth(dtSec: Float): Float {
        if (!dtSec.isFinite() || dtSec <= 0f) return currentAutofocusOffsetDeg
        val dt = dtSec.coerceAtMost(MAX_TICK_DT_SEC)

        val tau: Float
        val maxRate: Float
        if (inSlowDecay) {
            tau = DECAY_TAU_SEC
            maxRate = MAX_DECAY_DEG_PER_SEC
        } else if (targetOffsetDeg > currentAutofocusOffsetDeg) {
            tau = ATTACK_TAU_SEC
            maxRate = MAX_ATTACK_DEG_PER_SEC
        } else {
            tau = RELEASE_TAU_SEC
            maxRate = MAX_RELEASE_DEG_PER_SEC
        }

        val alpha = 1f - exp((-dt / tau).toDouble()).toFloat()
        val rawDelta = (targetOffsetDeg - currentAutofocusOffsetDeg) * alpha
        val maxDelta = maxRate * dt
        val clampedDelta = rawDelta.coerceIn(-maxDelta, maxDelta)

        var next = (currentAutofocusOffsetDeg + clampedDelta).coerceAtLeast(0f)
        if (targetOffsetDeg == 0f && next < ZERO_SNAP_EPSILON_DEG) {
            next = 0f
        }
        currentAutofocusOffsetDeg = next
        return next
    }

    fun snapshot(): VrStereoRuntimeSnapshot {
        val offset = currentAutofocusOffsetDeg
        val reliefActive = offset >= ACTIVE_RELIEF_EPSILON_DEG
        val statusReason = when {
            !isEnabled -> STATUS_DISABLED
            inSlowDecay -> STATUS_WEAK_SIGNAL_DECAY
            inConfidenceHold -> STATUS_HOLD_BUFFER
            lastReliableMs == NO_TIMESTAMP -> STATUS_WEAK_SIGNAL_DECAY
            reliefActive || targetOffsetDeg >= ACTIVE_RELIEF_EPSILON_DEG -> STATUS_RELIEF_ACTIVE
            else -> STATUS_STANDBY_FAR
        }
        return VrStereoRuntimeSnapshot(
            autofocusOffsetDeg = offset,
            rawDisparityDeg = lastRawDisparityDeg,
            residualDisparityDeg = lastResidualDisparityDeg,
            estimatedDistanceMeters = lastEstimatedDistanceMeters,
            confidence = lastConfidence,
            matchedPatchCount = lastMatchedPatchCount,
            totalPatchCount = lastTotalPatchCount,
            isReliefActive = reliefActive,
            statusReason = statusReason,
            activeZone = lastActiveZone
        )
    }

    fun reset() {
        isEnabled = false
        currentAutofocusOffsetDeg = 0f
        targetOffsetDeg = 0f
        lastReliableMs = NO_TIMESTAMP
        releasePendingSinceMs = NO_TIMESTAMP
        postSeekInstantWindowUntilMs = NO_TIMESTAMP
        inSlowDecay = false
        inConfidenceHold = false
        lastConfidence = 0f
        lastRawDisparityDeg = null
        lastResidualDisparityDeg = null
        lastEstimatedDistanceMeters = null
        lastMatchedPatchCount = 0
        lastTotalPatchCount = 0
        lastActiveZone = ""
        medianCount = 0
        medianIndex = 0
        medianRing.fill(0f)
    }

    private fun computeTargetReliefDeg(
        disparityDeg: Float,
        userIpdMeters: Float,
        config: VrAutofocusConfig
    ): Float {
        val comfortDispDeg = VideoStereoShaderMath.disparityDegFromDistance(
            distanceMeters = config.strength.comfortDistanceMeters,
            ipdMeters = userIpdMeters
        )
        return if (disparityDeg <= comfortDispDeg) {
            0f
        } else {
            val excessDeg = disparityDeg - comfortDispDeg
            ((excessDeg * config.strength.reliefFactor) * 0.5f)
                .coerceIn(0f, config.strength.maxReliefDeg)
        }
    }

    private fun computeSlidingMedian(): Float {
        val count = medianCount
        if (count <= 0) return 0f
        if (count == 1) return medianRing[0]
        if (count == 2) return minOf(medianRing[0], medianRing[1])
        for (i in 0 until count) {
            medianScratch[i] = medianRing[i]
        }
        for (i in 1 until count) {
            val key = medianScratch[i]
            var j = i - 1
            while (j >= 0 && medianScratch[j] > key) {
                medianScratch[j + 1] = medianScratch[j]
                j--
            }
            medianScratch[j + 1] = key
        }
        return when (count) {
            3 -> medianScratch[1]
            4 -> medianScratch[1]
            else -> medianScratch[2]
        }
    }

    companion object {
        const val MIN_CONFIDENCE = 0.42f
        const val MEDIAN_WINDOW_SIZE = 5
        const val CONFIDENCE_HOLD_MS = 1000L
        const val DEEP_CLOSEUP_HOLD_MS = 1500L
        const val DEEP_CLOSEUP_HOLD_THRESHOLD_DEG = 2.5f
        const val RELEASE_HOLD_MS = 900L
        const val POST_SEEK_INSTANT_WINDOW_MS = 800L
        const val HYSTERESIS_DEADBAND_DEG = 0.65f

        const val ATTACK_TAU_SEC = 0.55f
        const val MAX_ATTACK_DEG_PER_SEC = 4.0f
        const val ATTACK_MAX_RATE_DEG_PER_SEC = MAX_ATTACK_DEG_PER_SEC
        const val RELEASE_TAU_SEC = 1.30f
        const val MAX_RELEASE_DEG_PER_SEC = 1.8f
        const val RELEASE_MAX_RATE_DEG_PER_SEC = MAX_RELEASE_DEG_PER_SEC
        const val DECAY_TAU_SEC = 2.50f
        const val MAX_DECAY_DEG_PER_SEC = 1.2f

        const val STATUS_DISABLED = "未开启"
        const val STATUS_RELIEF_ACTIVE = "近距减压中"
        const val STATUS_STANDBY_FAR = "待命(中远景)"
        const val STATUS_HOLD_BUFFER = "保持缓冲"
        const val STATUS_WEAK_SIGNAL_DECAY = "信号弱回落"

        private const val NO_TIMESTAMP = -1L
        private const val MAX_TICK_DT_SEC = 0.10f
        private const val ZERO_SNAP_EPSILON_DEG = 0.005f
        private const val ACTIVE_RELIEF_EPSILON_DEG = 0.05f
    }
}
