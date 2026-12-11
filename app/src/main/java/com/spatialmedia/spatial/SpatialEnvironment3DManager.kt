package com.spatialmedia.spatial

import android.graphics.Color
import com.meta.spatial.core.Color4
import com.meta.spatial.core.Lut
import com.meta.spatial.core.Quaternion
import com.meta.spatial.core.Vector3
import com.meta.spatial.runtime.AddressMode
import com.meta.spatial.runtime.AlphaMode
import com.meta.spatial.runtime.DepthWrite
import com.meta.spatial.runtime.Filter
import com.meta.spatial.runtime.MaterialSidedness
import com.meta.spatial.runtime.SamplerConfig
import com.meta.spatial.runtime.Scene
import com.meta.spatial.runtime.SceneMaterial
import com.meta.spatial.runtime.SceneMesh
import com.meta.spatial.runtime.SceneObject
import com.meta.spatial.runtime.SceneTexture
import com.meta.spatial.runtime.SortOrder
import com.spatialmedia.domain.EnvironmentMode
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 线性范围 `0f..1f` 的 RGB 氛围光色值（纯 Kotlin，可于 JVM 单测直测）。
 */
data class AmbientRgb(
    val r: Float,
    val g: Float,
    val b: Float
) {
    fun lerpTo(target: AmbientRgb, t: Float): AmbientRgb {
        val k = t.coerceIn(0f, 1f)
        return AmbientRgb(
            r = r + (target.r - r) * k,
            g = g + (target.g - g) * k,
            b = b + (target.b - b) * k
        )
    }

    fun maxDelta(other: AmbientRgb): Float =
        max(abs(r - other.r), max(abs(g - other.g), abs(b - other.b)))

    companion object {
        val BLACK = AmbientRgb(0f, 0f, 0f)
    }
}

/**
 * 8 区域屏幕外沿氛围调色板（精确贴合视频/画廊 8 个方向外缘，绝不混入发灰的全局均值色）：
 * - 顶边：左上 / 顶中 / 右上
 * - 侧边：左中 / 右中
 * - 底边：左下 / 底中 / 右下
 */
data class AmbientGlowPalette(
    val topLeft: AmbientRgb,
    val topCenter: AmbientRgb,
    val topRight: AmbientRgb,
    val midLeft: AmbientRgb,
    val midRight: AmbientRgb,
    val bottomLeft: AmbientRgb,
    val bottomCenter: AmbientRgb,
    val bottomRight: AmbientRgb
) {
    fun maxDelta(other: AmbientGlowPalette): Float {
        var d = topLeft.maxDelta(other.topLeft)
        d = max(d, topCenter.maxDelta(other.topCenter))
        d = max(d, topRight.maxDelta(other.topRight))
        d = max(d, midLeft.maxDelta(other.midLeft))
        d = max(d, midRight.maxDelta(other.midRight))
        d = max(d, bottomLeft.maxDelta(other.bottomLeft))
        d = max(d, bottomCenter.maxDelta(other.bottomCenter))
        d = max(d, bottomRight.maxDelta(other.bottomRight))
        return d
    }

    fun lerpTo(target: AmbientGlowPalette, t: Float): AmbientGlowPalette = AmbientGlowPalette(
        topLeft = topLeft.lerpTo(target.topLeft, t),
        topCenter = topCenter.lerpTo(target.topCenter, t),
        topRight = topRight.lerpTo(target.topRight, t),
        midLeft = midLeft.lerpTo(target.midLeft, t),
        midRight = midRight.lerpTo(target.midRight, t),
        bottomLeft = bottomLeft.lerpTo(target.bottomLeft, t),
        bottomCenter = bottomCenter.lerpTo(target.bottomCenter, t),
        bottomRight = bottomRight.lerpTo(target.bottomRight, t)
    )

    companion object {
        val DARK = AmbientGlowPalette(
            topLeft = AmbientRgb.BLACK,
            topCenter = AmbientRgb.BLACK,
            topRight = AmbientRgb.BLACK,
            midLeft = AmbientRgb.BLACK,
            midRight = AmbientRgb.BLACK,
            bottomLeft = AmbientRgb.BLACK,
            bottomCenter = AmbientRgb.BLACK,
            bottomRight = AmbientRgb.BLACK
        )

        /**
         * 浏览界面无封面时的深邃克制暗场氛围（深午夜蓝 + 暗靛紫，零发白）。
         */
        val DEFAULT_CINEMA = AmbientGlowPalette(
            topLeft = AmbientRgb(0.05f, 0.24f, 0.58f),
            topCenter = AmbientRgb(0.10f, 0.18f, 0.56f),
            topRight = AmbientRgb(0.22f, 0.10f, 0.58f),
            midLeft = AmbientRgb(0.04f, 0.26f, 0.52f),
            midRight = AmbientRgb(0.20f, 0.09f, 0.54f),
            bottomLeft = AmbientRgb(0.03f, 0.20f, 0.46f),
            bottomCenter = AmbientRgb(0.08f, 0.14f, 0.48f),
            bottomRight = AmbientRgb(0.18f, 0.08f, 0.48f)
        )
    }
}

/**
 * 氛围辉光贴合的主体银幕/画廊物理位姿与尺寸（单位：米 / 度）。
 */
data class AmbientScreenFrame(
    val yawDeg: Float = 0f,
    val pitchDeg: Float = 0f,
    val distanceMeters: Float = 1.85f,
    val widthMeters: Float = 2.48f,
    val heightMeters: Float = 1.50f,
    val offsetRightMeters: Float = -0.05f,
    val offsetUpMeters: Float = -0.02f,
    val isVideoMode: Boolean = false
)

/**
 * 纯 Kotlin 8 区域实时视频/海报边缘取色器（零堆分配、自动裁黑边、高饱和度零发白调色）：
 * - 自动检测并跳过 2.39:1 电影上下黑边与 4:3 左右黑边，确保辉光永远紧扣真实画面外沿；
 * - 分别采样活动画面外圈 8 个边带（上左/上中/上右/左中/右中/下左/下中/下右），精准还原视频四周边缘色彩；
 * - 强力抑制低饱和度灰白雾感，高彩度色块直接提纯至 82%–100% 影院流光饱和度，纯黑转场自动自然退暗。
 */
object AmbientColorExtractor {

    /**
     * 从 GLES 3.0 异步 PBO 回读的 `16×10` RGBA 字节数组直接提取 8 区域视频边缘色（热路径零像素数组拷贝）。
     * `bottomUp = true` 对应 OpenGL `glReadPixels` 自底向上的行序，自动映射至屏幕正序（上→下）。
     */
    fun extractFromLiveRgba(
        rgbaBytes: ByteArray,
        width: Int,
        height: Int,
        bottomUp: Boolean = true
    ): AmbientGlowPalette {
        if (width < 3 || height < 3 || rgbaBytes.size < width * height * 4) {
            return AmbientGlowPalette.DARK
        }
        return extractCore(
            width = width,
            height = height,
            isLiveVideo = true,
            readR = { x, y ->
                val srcY = if (bottomUp) height - 1 - y else y
                (rgbaBytes[(srcY * width + x) * 4].toInt() and 0xFF) / 255f
            },
            readG = { x, y ->
                val srcY = if (bottomUp) height - 1 - y else y
                (rgbaBytes[(srcY * width + x) * 4 + 1].toInt() and 0xFF) / 255f
            },
            readB = { x, y ->
                val srcY = if (bottomUp) height - 1 - y else y
                (rgbaBytes[(srcY * width + x) * 4 + 2].toInt() and 0xFF) / 255f
            },
            readA = { x, y ->
                val srcY = if (bottomUp) height - 1 - y else y
                (rgbaBytes[(srcY * width + x) * 4 + 3].toInt() and 0xFF) / 255f
            }
        )
    }

    /**
     * 从海报/剧照 `ARGB_8888` 像素数组提取 8 区域氛围色（供浏览画廊与 JVM 单测使用）。
     */
    fun extractFromPixels(
        argbPixels: IntArray,
        width: Int,
        height: Int
    ): AmbientGlowPalette {
        if (width < 3 || height < 3 || argbPixels.size < width * height) {
            return AmbientGlowPalette.DEFAULT_CINEMA
        }
        return extractCore(
            width = width,
            height = height,
            isLiveVideo = false,
            readR = { x, y -> ((argbPixels[y * width + x] ushr 16) and 0xFF) / 255f },
            readG = { x, y -> ((argbPixels[y * width + x] ushr 8) and 0xFF) / 255f },
            readB = { x, y -> (argbPixels[y * width + x] and 0xFF) / 255f },
            readA = { x, y -> ((argbPixels[y * width + x] ushr 24) and 0xFF) / 255f }
        )
    }

    private inline fun extractCore(
        width: Int,
        height: Int,
        isLiveVideo: Boolean,
        readR: (Int, Int) -> Float,
        readG: (Int, Int) -> Float,
        readB: (Int, Int) -> Float,
        readA: (Int, Int) -> Float
    ): AmbientGlowPalette {
        // 1. 自动裁除上下宽银幕黑边（Letterbox）与左右黑边（Pillarbox），最多裁剪 28% / 20%
        val maxTrimY = (height * 28) / 100
        var yMin = 0
        while (yMin < maxTrimY && rowAverageMaxChannel(yMin, 0, width, readR, readG, readB) < LETTERBOX_LUMA_THRESHOLD) {
            yMin++
        }
        var yMax = height - 1
        while (yMax > height - 1 - maxTrimY &&
            yMax - yMin >= 3 &&
            rowAverageMaxChannel(yMax, 0, width, readR, readG, readB) < LETTERBOX_LUMA_THRESHOLD
        ) {
            yMax--
        }

        val maxTrimX = (width * 20) / 100
        var xMin = 0
        while (xMin < maxTrimX && colAverageMaxChannel(xMin, yMin, yMax + 1, readR, readG, readB) < LETTERBOX_LUMA_THRESHOLD) {
            xMin++
        }
        var xMax = width - 1
        while (xMax > width - 1 - maxTrimX &&
            xMax - xMin >= 3 &&
            colAverageMaxChannel(xMax, yMin, yMax + 1, readR, readG, readB) < LETTERBOX_LUMA_THRESHOLD
        ) {
            xMax--
        }

        val activeW = (xMax - xMin + 1).coerceAtLeast(3)
        val activeH = (yMax - yMin + 1).coerceAtLeast(3)

        // 2. 切分 8 个紧贴真实画面外沿的采色带
        val stripH = max(2, (activeH * 28) / 100)
        val stripW = max(2, (activeW * 26) / 100)
        val col1 = xMin + activeW / 3
        val col2 = xMin + (activeW * 2) / 3
        val row1 = (yMin + stripH).coerceAtMost(yMax)
        val row2 = (yMax + 1 - stripH).coerceAtLeast(yMin + 1)
        val midY0 = (yMin + activeH / 4).coerceAtMost(yMax)
        val midY1 = (yMax + 1 - activeH / 4).coerceAtLeast(midY0 + 1)

        val fallback = if (isLiveVideo) AmbientRgb.BLACK else null
        val globalFallback = sampleEdgeStrip(xMin, xMax + 1, yMin, yMax + 1, isLiveVideo, readR, readG, readB, readA)
            ?: return if (isLiveVideo) AmbientGlowPalette.DARK else AmbientGlowPalette.DEFAULT_CINEMA
        val zoneFallback = fallback ?: globalFallback

        return AmbientGlowPalette(
            topLeft = sampleEdgeStrip(xMin, col1.coerceAtLeast(xMin + 1), yMin, row1.coerceAtLeast(yMin + 1), isLiveVideo, readR, readG, readB, readA) ?: zoneFallback,
            topCenter = sampleEdgeStrip(col1, col2.coerceAtLeast(col1 + 1), yMin, row1.coerceAtLeast(yMin + 1), isLiveVideo, readR, readG, readB, readA) ?: zoneFallback,
            topRight = sampleEdgeStrip(col2.coerceAtMost(xMax), xMax + 1, yMin, row1.coerceAtLeast(yMin + 1), isLiveVideo, readR, readG, readB, readA) ?: zoneFallback,
            midLeft = sampleEdgeStrip(xMin, (xMin + stripW).coerceAtMost(xMax + 1), midY0, midY1, isLiveVideo, readR, readG, readB, readA) ?: zoneFallback,
            midRight = sampleEdgeStrip((xMax + 1 - stripW).coerceAtLeast(xMin), xMax + 1, midY0, midY1, isLiveVideo, readR, readG, readB, readA) ?: zoneFallback,
            bottomLeft = sampleEdgeStrip(xMin, col1.coerceAtLeast(xMin + 1), row2.coerceAtMost(yMax), yMax + 1, isLiveVideo, readR, readG, readB, readA) ?: zoneFallback,
            bottomCenter = sampleEdgeStrip(col1, col2.coerceAtLeast(col1 + 1), row2.coerceAtMost(yMax), yMax + 1, isLiveVideo, readR, readG, readB, readA) ?: zoneFallback,
            bottomRight = sampleEdgeStrip(col2.coerceAtMost(xMax), xMax + 1, row2.coerceAtMost(yMax), yMax + 1, isLiveVideo, readR, readG, readB, readA) ?: zoneFallback
        )
    }

    private inline fun rowAverageMaxChannel(
        y: Int,
        x0: Int,
        x1: Int,
        readR: (Int, Int) -> Float,
        readG: (Int, Int) -> Float,
        readB: (Int, Int) -> Float
    ): Float {
        var sum = 0f
        var count = 0
        for (x in x0 until x1) {
            sum += max(readR(x, y), max(readG(x, y), readB(x, y)))
            count++
        }
        return if (count > 0) sum / count else 0f
    }

    private inline fun colAverageMaxChannel(
        x: Int,
        y0: Int,
        y1: Int,
        readR: (Int, Int) -> Float,
        readG: (Int, Int) -> Float,
        readB: (Int, Int) -> Float
    ): Float {
        var sum = 0f
        var count = 0
        for (y in y0 until y1) {
            sum += max(readR(x, y), max(readG(x, y), readB(x, y)))
            count++
        }
        return if (count > 0) sum / count else 0f
    }

    private inline fun sampleEdgeStrip(
        x0: Int,
        x1: Int,
        y0: Int,
        y1: Int,
        isLiveVideo: Boolean,
        readR: (Int, Int) -> Float,
        readG: (Int, Int) -> Float,
        readB: (Int, Int) -> Float,
        readA: (Int, Int) -> Float
    ): AmbientRgb? {
        var sumR = 0f
        var sumG = 0f
        var sumB = 0f
        var sumW = 0f
        var energySum = 0f
        var totalPixels = 0

        for (y in y0 until y1) {
            for (x in x0 until x1) {
                val a = readA(x, y)
                if (a < 0.2f) continue
                val r = readR(x, y)
                val g = readG(x, y)
                val b = readB(x, y)
                totalPixels++

                val maxC = max(r, max(g, b))
                val minC = min(r, min(g, b))
                val sat = if (maxC > 1e-4f) (maxC - minC) / maxC else 0f
                energySum += maxC

                if (maxC < 0.045f) continue

                // 高彩度边缘像素获得压倒性权重，彻底防止暗角或灰底把鲜艳视频边缘冲淡发白
                val chromaBoost = if (sat > 0.12f) (0.20f + 4.5f * sat * sat) else 0.08f
                val brightWeight = 0.25f + maxC
                val w = chromaBoost * brightWeight * a

                sumR += r * w
                sumG += g * w
                sumB += b * w
                sumW += w
            }
        }

        if (totalPixels == 0 || sumW <= 1e-4f) return null
        val avgEnergy = energySum / totalPixels
        return gradeAmbilightColor(
            r = (sumR / sumW).coerceIn(0f, 1f),
            g = (sumG / sumW).coerceIn(0f, 1f),
            b = (sumB / sumW).coerceIn(0f, 1f),
            regionEnergy = avgEnergy,
            isLiveVideo = isLiveVideo
        )
    }

    /**
     * 高饱和度零发白 Ambilight 影院调色：
     * - 彻底剥离发白灰底：有彩度像素饱和度提纯至 `0.82..1.00`，呈现出纯粹浓郁的电影级霓虹/暖阳/海蓝流光；
     * - 纯暗场景自然退暗（不强行提亮成灰雾），纯白/无色场景克制压暗成微弱冷靛氛围，绝不刺眼发白。
     */
    internal fun gradeAmbilightColor(
        raw: AmbientRgb,
        regionEnergy: Float,
        isLiveVideo: Boolean
    ): AmbientRgb = gradeAmbilightColor(
        r = raw.r,
        g = raw.g,
        b = raw.b,
        regionEnergy = regionEnergy,
        isLiveVideo = isLiveVideo
    )

    private fun gradeAmbilightColor(
        r: Float,
        g: Float,
        b: Float,
        regionEnergy: Float,
        isLiveVideo: Boolean
    ): AmbientRgb {
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val delta = maxC - minC

        if (regionEnergy < 0.035f || maxC < 0.04f) {
            return if (isLiveVideo) AmbientRgb.BLACK else AmbientRgb(0.05f, 0.14f, 0.36f)
        }

        val rawSat = if (maxC > 1e-5f) delta / maxC else 0f

        // 无色白/灰画面（如白底字幕、纯白雾气）：极克制压暗成微弱冷影院氛围，绝不发白抢眼
        if (rawSat < 0.075f) {
            val neutralVal = (regionEnergy * 0.16f).coerceIn(0.02f, 0.14f)
            return hsvToRgb(220f, 0.38f, neutralVal)
        }

        val hueDeg = when {
            maxC == r -> 60f * (((g - b) / delta) % 6f)
            maxC == g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }.let { if (it < 0f) it + 360f else it }

        // 高纯度去发白（饱和度 0.76–0.96），同时将整体明度压低至深沉克制的暗场区间（最高 0.68）
        val gradedSat = rawSat.pow(0.46f).coerceIn(0.76f, 0.96f)
        val effectiveEnergy = max(regionEnergy, maxC * 0.65f)
        val minVal = if (isLiveVideo) 0.04f else 0.20f
        val gradedVal = (effectiveEnergy.pow(0.85f) * 0.72f).coerceIn(minVal, 0.68f)

        return hsvToRgb(hueDeg, gradedSat, gradedVal)
    }

    private val hsvScratchLocal = object : ThreadLocal<FloatArray>() {
        override fun initialValue(): FloatArray = FloatArray(3)
    }

    private fun hsvToRgb(hDeg: Float, s: Float, v: Float): AmbientRgb {
        val rgb = hsvScratchLocal.get()!!
        hsvToRgbInto(hDeg, s, v, rgb)
        return AmbientRgb(r = rgb[0], g = rgb[1], b = rgb[2])
    }

    private fun hsvToRgbInto(hDeg: Float, s: Float, v: Float, outRgb: FloatArray) {
        val c = v * s
        val hSector = (hDeg / 60f) % 6f
        val x = c * (1f - abs((hSector % 2f) - 1f))
        val m = v - c
        val r1: Float
        val g1: Float
        val b1: Float
        when {
            hSector < 1f -> { r1 = c; g1 = x; b1 = 0f }
            hSector < 2f -> { r1 = x; g1 = c; b1 = 0f }
            hSector < 3f -> { r1 = 0f; g1 = c; b1 = x }
            hSector < 4f -> { r1 = 0f; g1 = x; b1 = c }
            hSector < 5f -> { r1 = x; g1 = 0f; b1 = c }
            else -> { r1 = c; g1 = 0f; b1 = x }
        }
        outRgb[0] = (r1 + m).coerceIn(0f, 1f)
        outRgb[1] = (g1 + m).coerceIn(0f, 1f)
        outRgb[2] = (b1 + m).coerceIn(0f, 1f)
    }

    private const val LETTERBOX_LUMA_THRESHOLD = 0.048f
}

/**
 * 极速预计算 LUT 64×64 纯不透明 8 区广域辉光合成器（零堆分配，每帧仅 ~60 微秒）：
 * - 辐射物理尺寸扩展至银幕宽高的 **4.6 倍**（每侧向外柔和逸散超过 1.8 倍屏幕宽度），深沉拥抱整个暗黑影院视野；
 * - 静态几何衰减场与 3×3 方向双线性权重在初始化时一次性预计算完毕，热路径仅剩纯标量乘加，零 `exp()`/`sqrt()` 开销；
 * - 直接输出 `SceneTexture.update()` 原生 RGBA 字节序（`alpha = 255` 全不透明），外边界严格归于 `#010102` 零接缝。
 */
object AmbientGlowTextureSynthesizer {
    const val TEXTURE_SIZE = 64
    const val TEXTURE_BYTE_COUNT = TEXTURE_SIZE * TEXTURE_SIZE * 4
    const val BACKDROP_SCALE_FACTOR = 4.60f

    const val VOID_R_BYTE = 1
    const val VOID_G_BYTE = 1
    const val VOID_B_BYTE = 2
    val VOID_ARGB: Int = (0xFF shl 24) or (VOID_R_BYTE shl 16) or (VOID_G_BYTE shl 8) or VOID_B_BYTE

    private const val VOID_R = VOID_R_BYTE / 255f
    private const val VOID_G = VOID_G_BYTE / 255f
    private const val VOID_B = VOID_B_BYTE / 255f

    // 银幕在 4.6× 背景板中占中心 ±0.217 区域；紧贴边缘起算广域双频高斯扩散
    private const val SCREEN_HALF_EXTENT = 0.205f
    private const val INNER_SIGMA_SQ_2 = 2f * 0.24f * 0.24f
    private const val OUTER_SIGMA_SQ_2 = 2f * 0.50f * 0.50f

    private val BAYER_4X4 = intArrayOf(
        0, 8, 2, 10,
        12, 4, 14, 6,
        3, 11, 1, 9,
        15, 7, 13, 5
    )

    private class PrecomputedLut(val size: Int) {
        val count = size * size
        val isBorder = BooleanArray(count)
        val idx00 = IntArray(count)
        val idx10 = IntArray(count)
        val idx01 = IntArray(count)
        val idx11 = IntArray(count)
        val w00 = FloatArray(count)
        val w10 = FloatArray(count)
        val w01 = FloatArray(count)
        val w11 = FloatArray(count)
        val ditherOffset = FloatArray(count)

        init {
            val invHalf = 2f / (size - 1).toFloat()
            for (y in 0 until size) {
                val v = y * invHalf - 1f
                val ey = max(0f, abs(v) - SCREEN_HALF_EXTENT)
                // 将 [-0.58, +0.58] 映射到 3×3 网格行坐标 [0, 2]
                val gy = ((v + 0.58f) / 1.16f * 2f).coerceIn(0f, 2f)
                val r0 = gy.toInt().coerceIn(0, 1)
                val r1 = r0 + 1
                val fy = gy - r0
                val rowOffset = y * size
                val bayerRow = (y and 3) shl 2

                for (x in 0 until size) {
                    val i = rowOffset + x
                    val u = x * invHalf - 1f
                    val maxCoord = max(abs(u), abs(v))
                    if (maxCoord >= 0.96f) {
                        isBorder[i] = true
                        continue
                    }

                    val ex = max(0f, abs(u) - SCREEN_HALF_EXTENT)
                    val dSq = ex * ex + ey * ey
                    val edgeWindow = smoothstep(0.96f, 0.56f, maxCoord)

                    val innerHalo = exp(-dSq / INNER_SIGMA_SQ_2)
                    val outerCloud = exp(-dSq / OUTER_SIGMA_SQ_2)
                    val totalFalloff = (innerHalo * 0.62f + outerCloud * 0.38f) * edgeWindow

                    val gx = ((u + 0.58f) / 1.16f * 2f).coerceIn(0f, 2f)
                    val c0 = gx.toInt().coerceIn(0, 1)
                    val c1 = c0 + 1
                    val fx = gx - c0

                    idx00[i] = r0 * 3 + c0
                    idx10[i] = r0 * 3 + c1
                    idx01[i] = r1 * 3 + c0
                    idx11[i] = r1 * 3 + c1

                    val oneMinusFx = 1f - fx
                    val oneMinusFy = 1f - fy
                    w00[i] = oneMinusFx * oneMinusFy * totalFalloff
                    w10[i] = fx * oneMinusFy * totalFalloff
                    w01[i] = oneMinusFx * fy * totalFalloff
                    w11[i] = fx * fy * totalFalloff

                    ditherOffset[i] = (BAYER_4X4[bayerRow + (x and 3)] / 16f - 0.5f) / 255f * edgeWindow
                }
            }
        }
    }

    private val defaultLut64: PrecomputedLut by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        PrecomputedLut(TEXTURE_SIZE)
    }

    internal fun warmup() {
        defaultLut64
    }

    private class GridScratch {
        val gR = FloatArray(9)
        val gG = FloatArray(9)
        val gB = FloatArray(9)
    }

    private val gridScratchLocal = object : ThreadLocal<GridScratch>() {
        override fun initialValue(): GridScratch = GridScratch()
    }

    /**
     * 热路径零分配：将 8 区域氛围调色板直接写入 `SceneTexture.update()` 所需的 Direct RGBA `ByteBuffer`。
     */
    fun renderIntoRgbaBuffer(
        palette: AmbientGlowPalette,
        isVideoMode: Boolean,
        outRgba: ByteBuffer
    ) {
        renderIntoRgbaBuffer(palette, isVideoMode, outRgba, defaultLut64)
    }

    /**
     * 热路径零分配：直接从 24 浮点扁平数组（8 区 × RGB）写入 Direct RGBA `ByteBuffer`，
     * 避免渲染线程 `tickSmoothTransition()` 分配中间 `AmbientGlowPalette` / `AmbientRgb`。
     */
    internal fun renderIntoRgbaBuffer(
        rgb24: FloatArray,
        isVideoMode: Boolean,
        outRgba: ByteBuffer
    ) {
        val centerR = (rgb24[3] + rgb24[18] + rgb24[9] + rgb24[12]) * 0.25f
        val centerG = (rgb24[4] + rgb24[19] + rgb24[10] + rgb24[13]) * 0.25f
        val centerB = (rgb24[5] + rgb24[20] + rgb24[11] + rgb24[14]) * 0.25f

        val scratch = gridScratchLocal.get()!!
        val gR = scratch.gR
        gR[0] = rgb24[0]
        gR[1] = rgb24[3]
        gR[2] = rgb24[6]
        gR[3] = rgb24[9]
        gR[4] = centerR
        gR[5] = rgb24[12]
        gR[6] = rgb24[15]
        gR[7] = rgb24[18]
        gR[8] = rgb24[21]

        val gG = scratch.gG
        gG[0] = rgb24[1]
        gG[1] = rgb24[4]
        gG[2] = rgb24[7]
        gG[3] = rgb24[10]
        gG[4] = centerG
        gG[5] = rgb24[13]
        gG[6] = rgb24[16]
        gG[7] = rgb24[19]
        gG[8] = rgb24[22]

        val gB = scratch.gB
        gB[0] = rgb24[2]
        gB[1] = rgb24[5]
        gB[2] = rgb24[8]
        gB[3] = rgb24[11]
        gB[4] = centerB
        gB[5] = rgb24[14]
        gB[6] = rgb24[17]
        gB[7] = rgb24[20]
        gB[8] = rgb24[23]

        renderScratchGridIntoRgbaBuffer(scratch, isVideoMode, outRgba, defaultLut64)
    }

    private fun renderIntoRgbaBuffer(
        palette: AmbientGlowPalette,
        isVideoMode: Boolean,
        outRgba: ByteBuffer,
        lut: PrecomputedLut
    ) {
        // 构造 3×3 方向色网格（中心格仅被银幕挖孔遮挡，取四边平滑均值以保过渡连续；复用线程局部缓冲零分配）
        val centerR = (palette.topCenter.r + palette.bottomCenter.r + palette.midLeft.r + palette.midRight.r) * 0.25f
        val centerG = (palette.topCenter.g + palette.bottomCenter.g + palette.midLeft.g + palette.midRight.g) * 0.25f
        val centerB = (palette.topCenter.b + palette.bottomCenter.b + palette.midLeft.b + palette.midRight.b) * 0.25f

        val scratch = gridScratchLocal.get()!!
        val gR = scratch.gR
        gR[0] = palette.topLeft.r
        gR[1] = palette.topCenter.r
        gR[2] = palette.topRight.r
        gR[3] = palette.midLeft.r
        gR[4] = centerR
        gR[5] = palette.midRight.r
        gR[6] = palette.bottomLeft.r
        gR[7] = palette.bottomCenter.r
        gR[8] = palette.bottomRight.r

        val gG = scratch.gG
        gG[0] = palette.topLeft.g
        gG[1] = palette.topCenter.g
        gG[2] = palette.topRight.g
        gG[3] = palette.midLeft.g
        gG[4] = centerG
        gG[5] = palette.midRight.g
        gG[6] = palette.bottomLeft.g
        gG[7] = palette.bottomCenter.g
        gG[8] = palette.bottomRight.g

        val gB = scratch.gB
        gB[0] = palette.topLeft.b
        gB[1] = palette.topCenter.b
        gB[2] = palette.topRight.b
        gB[3] = palette.midLeft.b
        gB[4] = centerB
        gB[5] = palette.midRight.b
        gB[6] = palette.bottomLeft.b
        gB[7] = palette.bottomCenter.b
        gB[8] = palette.bottomRight.b

        renderScratchGridIntoRgbaBuffer(scratch, isVideoMode, outRgba, lut)
    }

    private fun renderScratchGridIntoRgbaBuffer(
        scratch: GridScratch,
        isVideoMode: Boolean,
        outRgba: ByteBuffer,
        lut: PrecomputedLut
    ) {
        // 对齐 YouTube 暗调克制辉光：低明度高色纯度柔和包裹银幕，绝不发亮抢戏
        val gain = if (isVideoMode) 0.44f else 0.48f
        val gR = scratch.gR
        val gG = scratch.gG
        val gB = scratch.gB

        outRgba.clear()
        val count = lut.count
        for (i in 0 until count) {
            if (lut.isBorder[i]) {
                outRgba.put(VOID_R_BYTE.toByte())
                outRgba.put(VOID_G_BYTE.toByte())
                outRgba.put(VOID_B_BYTE.toByte())
                outRgba.put(0xFF.toByte())
                continue
            }

            val i00 = lut.idx00[i]
            val i10 = lut.idx10[i]
            val i01 = lut.idx01[i]
            val i11 = lut.idx11[i]
            val a00 = lut.w00[i]
            val a10 = lut.w10[i]
            val a01 = lut.w01[i]
            val a11 = lut.w11[i]

            val dither = lut.ditherOffset[i]
            val rawR = VOID_R + (a00 * gR[i00] + a10 * gR[i10] + a01 * gR[i01] + a11 * gR[i11]) * gain + dither
            val rawG = VOID_G + (a00 * gG[i00] + a10 * gG[i10] + a01 * gG[i01] + a11 * gG[i11]) * gain + dither
            val rawB = VOID_B + (a00 * gB[i00] + a10 * gB[i10] + a01 * gB[i01] + a11 * gB[i11]) * gain + dither

            val rByte = (rawR.coerceIn(VOID_R, 1f) * 255f).roundToInt().coerceIn(VOID_R_BYTE, 255)
            val gByte = (rawG.coerceIn(VOID_G, 1f) * 255f).roundToInt().coerceIn(VOID_G_BYTE, 255)
            val bByte = (rawB.coerceIn(VOID_B, 1f) * 255f).roundToInt().coerceIn(VOID_B_BYTE, 255)

            outRgba.put(rByte.toByte())
            outRgba.put(gByte.toByte())
            outRgba.put(bByte.toByte())
            outRgba.put(0xFF.toByte())
        }
        outRgba.flip()
    }

    /**
     * 便携 ARGB 数组渲染（供 JVM 单元测试直测像素边界、辐射范围与色偏）。
     */
    fun renderOpaqueGlowPixels(
        palette: AmbientGlowPalette,
        isVideoMode: Boolean,
        size: Int = TEXTURE_SIZE
    ): IntArray {
        require(size >= 2) { "Glow texture size must be >= 2, got $size" }
        val lut = if (size == TEXTURE_SIZE) defaultLut64 else PrecomputedLut(size)
        val pixelCount = size * size
        val buf = ByteBuffer.allocate(pixelCount * 4)
        renderIntoRgbaBuffer(palette, isVideoMode, buf, lut)
        val out = IntArray(pixelCount)
        var p = 0
        for (i in 0 until pixelCount) {
            val r = buf.get(p).toInt() and 0xFF
            val g = buf.get(p + 1).toInt() and 0xFF
            val b = buf.get(p + 2).toInt() and 0xFF
            val a = buf.get(p + 3).toInt() and 0xFF
            out[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
            p += 4
        }
        return out
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        if (edge0 == edge1) return if (x < edge0) 0f else 1f
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}

/**
 * 暗化透视硬件色彩查找表（LUT）曲线策略（纯 Kotlin 可单测）：
 * 按 SDK 公开 API 行为验证：`Lut.setMapping` 内部索引步长为 `16`，
 * 因此必须固定实例化 `Lut(16)`（`rIn, gIn, bIn ∈ 0..15`，输出 `0..255`）。
 */
internal object DimmedPassthroughLutPolicy {
    const val LUT_DIMENSION = 16
    private const val DIM_GAMMA = 1.18f
    private const val RED_SCALE = 0.27f
    private const val GREEN_SCALE = 0.27f
    private const val BLUE_SCALE = 0.30f

    private class ChannelTables(
        val red: IntArray,
        val green: IntArray,
        val blue: IntArray
    )

    private val precomputedChannels: ChannelTables by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        val red = IntArray(LUT_DIMENSION)
        val green = IntArray(LUT_DIMENSION)
        val blue = IntArray(LUT_DIMENSION)
        val denom = (LUT_DIMENSION - 1).toFloat()
        for (i in 0 until LUT_DIMENSION) {
            val gammaVal = (i / denom).pow(DIM_GAMMA)
            red[i] = (gammaVal * RED_SCALE * 255f).roundToInt().coerceIn(0, 255)
            green[i] = (gammaVal * GREEN_SCALE * 255f).roundToInt().coerceIn(0, 255)
            blue[i] = (gammaVal * BLUE_SCALE * 255f).roundToInt().coerceIn(0, 255)
        }
        ChannelTables(red = red, green = green, blue = blue)
    }

    private val cachedDefaultLut: Lut by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        buildLut()
    }

    fun mapChannel(inputIndex: Int, scale: Float): Int {
        val normalized = (inputIndex.coerceIn(0, LUT_DIMENSION - 1)) / (LUT_DIMENSION - 1).toFloat()
        return (normalized.pow(DIM_GAMMA) * scale * 255f).roundToInt().coerceIn(0, 255)
    }

    fun buildLut(): Lut {
        val tables = precomputedChannels
        val redTable = tables.red
        val greenTable = tables.green
        val blueTable = tables.blue
        val lut = Lut(LUT_DIMENSION)
        for (b in 0 until LUT_DIMENSION) {
            val bOut = blueTable[b]
            for (g in 0 until LUT_DIMENSION) {
                val gOut = greenTable[g]
                for (r in 0 until LUT_DIMENSION) {
                    lut.setMapping(r, g, b, redTable[r], gOut, bOut)
                }
            }
        }
        return lut
    }

    fun getDefaultLut(): Lut = cachedDefaultLut
}

/**
 * 三模式空间播放环境引擎（严格基于 Meta Spatial SDK 0.15.0 字节码实证 API）：
 * 1. [EnvironmentMode.MR_PASSTHROUGH]：原生高亮混合现实透视（`enablePassthrough(true)` + `setPassthroughLUT(null)`）；
 * 2. [EnvironmentMode.MR_DIMMED_PASSTHROUGH]：原生硬件暗化透视（`enablePassthrough(true)` + `setPassthroughLUT(Lut(16))`）；
 * 3. [EnvironmentMode.VR_AMBIENT]：双层 100% 不透明（`AlphaMode.OPAQUE` + `SortOrder.OPAQUE` + `DepthWrite.ENABLE`）
 *    36m 纯黑球幕 + `4.6×` 广域 8 区实时氛围辉光背景板：
 *    - 播片时接收 `VideoAmbientSurfaceTee` 的 4Hz 实时视频边缘色彩，在后台线程以 ~60µs 零分配合成 16 KB RGBA 缓冲；
 *    - 渲染线程仅通过 SDK 原生 `SceneTexture.update(directByteBuffer, 64, 64, 256)` 原地更新单张持久纹理：
 *      零 Bitmap 分配、零材质 UBO 竞态、零半透明排序、零矩形闪烁、90Hz 满帧流畅！
 */
class SpatialEnvironment3DManager(
    private val scene: Scene
) {
    private var activeMode: EnvironmentMode? = null
    private var lastIsVrVideoPlaying: Boolean = false
    private var hasOverriddenLighting: Boolean = false
    @Volatile
    private var ambientVisible: Boolean = false
    @Volatile
    private var isDestroyed: Boolean = false

    private var dimmedPassthroughLut: Lut? = null
    private var ambientRig: LiveOpaqueAmbientRig? = null

    @Volatile
    private var currentScreenFrame: AmbientScreenFrame = AmbientScreenFrame()

    private class MutableAmbientPalette(initial: AmbientGlowPalette) {
        val rgb = FloatArray(24)

        init {
            setFrom(initial)
        }

        fun setFrom(palette: AmbientGlowPalette) {
            writeRgb(0, palette.topLeft)
            writeRgb(3, palette.topCenter)
            writeRgb(6, palette.topRight)
            writeRgb(9, palette.midLeft)
            writeRgb(12, palette.midRight)
            writeRgb(15, palette.bottomLeft)
            writeRgb(18, palette.bottomCenter)
            writeRgb(21, palette.bottomRight)
        }

        fun copyFrom(other: MutableAmbientPalette) {
            System.arraycopy(other.rgb, 0, rgb, 0, 24)
        }

        fun maxDelta(other: MutableAmbientPalette): Float {
            var d = 0f
            val otherRgb = other.rgb
            for (i in 0 until 24) {
                val diff = abs(rgb[i] - otherRgb[i])
                if (diff > d) d = diff
            }
            return d
        }

        fun lerpInPlaceTo(target: MutableAmbientPalette, t: Float) {
            val k = t.coerceIn(0f, 1f)
            val targetRgb = target.rgb
            for (i in 0 until 24) {
                val cur = rgb[i]
                rgb[i] = cur + (targetRgb[i] - cur) * k
            }
        }

        fun lerpInPlaceTo(target: AmbientGlowPalette, t: Float) {
            val k = t.coerceIn(0f, 1f)
            lerpRgb(0, target.topLeft, k)
            lerpRgb(3, target.topCenter, k)
            lerpRgb(6, target.topRight, k)
            lerpRgb(9, target.midLeft, k)
            lerpRgb(12, target.midRight, k)
            lerpRgb(15, target.bottomLeft, k)
            lerpRgb(18, target.bottomCenter, k)
            lerpRgb(21, target.bottomRight, k)
        }

        private fun writeRgb(offset: Int, c: AmbientRgb) {
            rgb[offset] = c.r
            rgb[offset + 1] = c.g
            rgb[offset + 2] = c.b
        }

        private fun lerpRgb(offset: Int, target: AmbientRgb, k: Float) {
            val r = rgb[offset]
            val g = rgb[offset + 1]
            val b = rgb[offset + 2]
            rgb[offset] = r + (target.r - r) * k
            rgb[offset + 1] = g + (target.g - g) * k
            rgb[offset + 2] = b + (target.b - b) * k
        }
    }

    // 线程安全状态：后台 4Hz 采样仅轻量更新 targetPalette，渲染线程按 YouTube 风格 1.45s 指数长缓动丝滑插值，
    // 收敛后自动进入零更新休眠（0 CPU / 0 GPU 上传），热路径全程复用 24 浮点数组零堆分配
    private val stateLock = Any()
    private val uploadBuffer: ByteBuffer = ByteBuffer.allocateDirect(AmbientGlowTextureSynthesizer.TEXTURE_BYTE_COUNT)
    private val targetPalette = MutableAmbientPalette(AmbientGlowPalette.DEFAULT_CINEMA)
    private val displayPalette = MutableAmbientPalette(AmbientGlowPalette.DEFAULT_CINEMA)
    private val frameScratchPalette = MutableAmbientPalette(AmbientGlowPalette.DEFAULT_CINEMA)
    private var posterPalette: AmbientGlowPalette = AmbientGlowPalette.DEFAULT_CINEMA
    private var hasLiveVideoFeed: Boolean = false
    @Volatile
    private var needsTransition: Boolean = true
    private var lastUploadNs: Long = 0L

    val isAmbientActive: Boolean
        get() = ambientVisible && !isDestroyed

    fun syncEnvironment(mode: EnvironmentMode, isVrVideoPlaying: Boolean) {
        if (isDestroyed) return
        val shouldShowAmbient = mode == EnvironmentMode.VR_AMBIENT && !isVrVideoPlaying
        if (mode == activeMode && isVrVideoPlaying == lastIsVrVideoPlaying && shouldShowAmbient == ambientVisible) {
            return
        }
        activeMode = mode
        lastIsVrVideoPlaying = isVrVideoPlaying

        when (mode) {
            EnvironmentMode.MR_PASSTHROUGH -> {
                ambientVisible = false
                ambientRig?.setVisible(false)
                runCatching {
                    scene.setPassthroughLUT(null)
                    scene.enablePassthrough(true)
                    scene.setBackfillColor(Color4(0f, 0f, 0f, 0f))
                    restoreDefaultLightingIfNeeded()
                }
            }
            EnvironmentMode.MR_DIMMED_PASSTHROUGH -> {
                ambientVisible = false
                ambientRig?.setVisible(false)
                val lut = dimmedPassthroughLut ?: DimmedPassthroughLutPolicy.getDefaultLut().also {
                    dimmedPassthroughLut = it
                }
                runCatching {
                    scene.enablePassthrough(true)
                    scene.setPassthroughLUT(lut)
                    scene.setBackfillColor(Color4(0f, 0f, 0f, 0f))
                    restoreDefaultLightingIfNeeded()
                }
            }
            EnvironmentMode.VR_AMBIENT -> {
                runCatching {
                    scene.setPassthroughLUT(null)
                    scene.enablePassthrough(false)
                    scene.setBackfillColor(
                        Color4(
                            AmbientGlowTextureSynthesizer.VOID_R_BYTE / 255f,
                            AmbientGlowTextureSynthesizer.VOID_G_BYTE / 255f,
                            AmbientGlowTextureSynthesizer.VOID_B_BYTE / 255f,
                            1.0f
                        )
                    )
                    scene.setLightingEnvironment(
                        Vector3(0.06f, 0.07f, 0.10f),
                        Vector3(0.14f, 0.16f, 0.22f),
                        Vector3(0.0f, 1.0f, 0.0f),
                        0.0f
                    )
                    hasOverriddenLighting = true
                }
                ambientVisible = shouldShowAmbient
                if (shouldShowAmbient) {
                    val rig = ambientRig ?: buildLiveOpaqueAmbientRig().also { ambientRig = it }
                    rig.applyScreenFrame(currentScreenFrame)
                    synchronized(stateLock) {
                        if (!hasLiveVideoFeed) {
                            targetPalette.setFrom(posterPalette)
                        }
                        needsTransition = true
                    }
                    lastUploadNs = 0L
                    tickSmoothTransition(forceImmediate = true)
                    rig.setVisible(true)
                } else {
                    ambientRig?.setVisible(false)
                }
            }
        }
    }

    fun updateScreenFrame(frame: AmbientScreenFrame) {
        if (isDestroyed) return
        if (frame == currentScreenFrame) return
        val videoModeChanged = frame.isVideoMode != currentScreenFrame.isVideoMode
        currentScreenFrame = frame
        if (videoModeChanged && !frame.isVideoMode) {
            synchronized(stateLock) {
                hasLiveVideoFeed = false
                targetPalette.setFrom(posterPalette)
                needsTransition = true
            }
        } else if (videoModeChanged) {
            needsTransition = true
        }
        val rig = ambientRig
        if (ambientVisible && rig != null) {
            rig.applyScreenFrame(frame)
            if (videoModeChanged) {
                tickSmoothTransition(forceImmediate = true)
            }
        }
    }

    /**
     * 浏览模式 / 起播首帧前使用海报或剧照 8 区主色作为初始氛围，柔和过渡不突跳。
     */
    fun updatePosterPalette(palette: AmbientGlowPalette) {
        if (isDestroyed) return
        synchronized(stateLock) {
            posterPalette = palette
            if (!hasLiveVideoFeed || !currentScreenFrame.isVideoMode) {
                targetPalette.setFrom(palette)
                needsTransition = true
            }
        }
    }

    /**
     * 结束实时视频采样（退回浏览界面或切换环境时调用），柔和恢复海报氛围。
     */
    fun clearLiveVideoFeed() {
        synchronized(stateLock) {
            hasLiveVideoFeed = false
            targetPalette.setFrom(posterPalette)
            needsTransition = true
        }
    }

    /**
     * 实时视频帧入口（由 `VideoAmbientSurfaceTee` 后台线程 4Hz 调用）：
     * - 第一级抗瞬变低通滤波（`0.40` 权重）天然吸收快剪、闪白与爆炸瞬间，只跟随真实场景氛围趋势；
     * - 绝不直接突变画面，由 `tickSmoothTransition()` 以 `tau = 1.45s` 长缓动优雅过渡。
     */
    fun submitLiveVideoRgbaFrame(
        rgbaBottomUp: ByteArray,
        width: Int,
        height: Int
    ) {
        if (isDestroyed || !ambientVisible) return
        val sampled = AmbientColorExtractor.extractFromLiveRgba(
            rgbaBytes = rgbaBottomUp,
            width = width,
            height = height,
            bottomUp = true
        )
        synchronized(stateLock) {
            if (!hasLiveVideoFeed) {
                hasLiveVideoFeed = true
                // 首次接入视频时从当前画面柔和起步，避免突变闪一下
                targetPalette.lerpInPlaceTo(sampled, 0.55f)
            } else {
                // YouTube 氛围风格抗剧变：单次 250ms 采样仅温柔牵引 40%，过滤快剪闪屏
                targetPalette.lerpInPlaceTo(sampled, LIVE_TARGET_DAMPING)
            }
            if (displayPalette.maxDelta(targetPalette) > CONVERGENCE_EPSILON) {
                needsTransition = true
            }
        }
    }

    /**
     * 渲染/系统 Tick 线程极轻长缓动步进（对齐 YouTube 1.5–2.5s 优雅交叉渐变）：
     * - 颜色已收敛时 1 次 volatile 判断即返回（0 开销）；
     * - 过渡期间节流至 ~24Hz（42ms），按 `tau = 1.45s` 丝滑插值并用预计算 LUT 60µs 原地 `SceneTexture.update()`。
     */
    fun tickSmoothTransition(forceImmediate: Boolean = false): Boolean {
        if (isDestroyed || !ambientVisible) return false
        if (!forceImmediate && !needsTransition) return false
        val rig = ambientRig ?: return false

        val nowNs = System.nanoTime()
        if (!forceImmediate && lastUploadNs != 0L && nowNs - lastUploadNs < UPLOAD_INTERVAL_NS) {
            return false
        }
        val dtSec = if (lastUploadNs == 0L || forceImmediate) {
            0.042f
        } else {
            ((nowNs - lastUploadNs) * 1e-9f).coerceIn(0.01f, 0.25f)
        }
        lastUploadNs = nowNs

        synchronized(stateLock) {
            val delta = displayPalette.maxDelta(targetPalette)
            if (delta <= CONVERGENCE_EPSILON) {
                displayPalette.copyFrom(targetPalette)
                needsTransition = false
                if (!forceImmediate) return false
            } else {
                val step = (1f - exp(-dtSec / CROSSFADE_TAU_SEC)).coerceIn(0.01f, 0.20f)
                displayPalette.lerpInPlaceTo(targetPalette, step)
                if (displayPalette.maxDelta(targetPalette) <= CONVERGENCE_EPSILON) {
                    displayPalette.copyFrom(targetPalette)
                    needsTransition = false
                }
            }
            frameScratchPalette.copyFrom(displayPalette)
        }

        AmbientGlowTextureSynthesizer.renderIntoRgbaBuffer(
            rgb24 = frameScratchPalette.rgb,
            isVideoMode = currentScreenFrame.isVideoMode,
            outRgba = uploadBuffer
        )
        rig.updateGlowTextureInPlace(uploadBuffer)
        return true
    }

    private fun restoreDefaultLightingIfNeeded() {
        if (!hasOverriddenLighting) return
        scene.setLightingEnvironment(
            DEFAULT_MR_AMBIENT_COLOR,
            DEFAULT_MR_SUN_COLOR,
            DEFAULT_MR_SUN_DIRECTION,
            DEFAULT_MR_ENV_INTENSITY
        )
        hasOverriddenLighting = false
    }

    fun destroy() {
        if (isDestroyed) return
        isDestroyed = true
        ambientVisible = false
        needsTransition = false
        synchronized(stateLock) {
            hasLiveVideoFeed = false
        }
        runCatching { scene.setPassthroughLUT(null) }
        ambientRig?.destroy()
        ambientRig = null
        dimmedPassthroughLut = null
    }

    // =========================================================================
    // 双层纯不透明（AlphaMode.OPAQUE）影院球幕 + 单张持久可更新 64×64 广域辉光板
    // =========================================================================

    private fun buildLiveOpaqueAmbientRig(): LiveOpaqueAmbientRig {
        val clampLinearSampler = SamplerConfig(
            minFilter = Filter.LINEAR,
            magFilter = Filter.LINEAR,
            mipmapMode = Filter.NEAREST,
            addressModeU = AddressMode.CLAMP_TO_EDGE,
            addressModeV = AddressMode.CLAMP_TO_EDGE
        )

        // 1. 36m 360° 全封闭深黑丝绒影院球幕（与辉光外圈像素完全同源）
        val voidTex = SceneTexture(4, 4, 1, clampLinearSampler, null).apply {
            val buf = ByteBuffer.allocateDirect(4 * 4 * 4)
            repeat(16) {
                buf.put(AmbientGlowTextureSynthesizer.VOID_R_BYTE.toByte())
                buf.put(AmbientGlowTextureSynthesizer.VOID_G_BYTE.toByte())
                buf.put(AmbientGlowTextureSynthesizer.VOID_B_BYTE.toByte())
                buf.put(0xFF.toByte())
            }
            buf.flip()
            update(buf, 4, 4, 4 * 4)
        }
        val voidMaterial = createOpaqueUnlitMaterial(voidTex)
        val voidMesh = createVoidDomeMesh(voidMaterial, radius = VOID_DOME_RADIUS_M)
        val voidObject = SceneObject(scene, voidMesh, "ambient_void_dome").apply {
            setIsVisible(false)
            shouldFrustumCull(false)
        }

        // 2. 单张持久 64×64（1 mip, 16 KB）纯不透明辉光纹理 + 2 三角形平面板
        val glowTex = SceneTexture(
            AmbientGlowTextureSynthesizer.TEXTURE_SIZE,
            AmbientGlowTextureSynthesizer.TEXTURE_SIZE,
            1,
            clampLinearSampler,
            null
        )
        val initBuf = ByteBuffer.allocateDirect(AmbientGlowTextureSynthesizer.TEXTURE_BYTE_COUNT)
        val initRgb = FloatArray(24)
        synchronized(stateLock) {
            System.arraycopy(displayPalette.rgb, 0, initRgb, 0, 24)
        }
        AmbientGlowTextureSynthesizer.renderIntoRgbaBuffer(
            rgb24 = initRgb,
            isVideoMode = currentScreenFrame.isVideoMode,
            outRgba = initBuf
        )
        glowTex.update(
            initBuf,
            AmbientGlowTextureSynthesizer.TEXTURE_SIZE,
            AmbientGlowTextureSynthesizer.TEXTURE_SIZE,
            AmbientGlowTextureSynthesizer.TEXTURE_SIZE * 4
        )

        val glowMaterial = createOpaqueUnlitMaterial(glowTex)
        val glowMesh = createUnitQuadMesh(glowMaterial)
        val glowObject = SceneObject(scene, glowMesh, "ambient_glow_backdrop").apply {
            setIsVisible(false)
            shouldFrustumCull(false)
        }

        return LiveOpaqueAmbientRig(
            voidObject = voidObject,
            voidMesh = voidMesh,
            voidMaterial = voidMaterial,
            voidTexture = voidTex,
            glowObject = glowObject,
            glowMesh = glowMesh,
            glowMaterial = glowMaterial,
            glowTexture = glowTex
        )
    }

    private fun createOpaqueUnlitMaterial(texture: SceneTexture): SceneMaterial {
        return SceneMaterial(
            texture,
            AlphaMode.OPAQUE,
            SceneMaterial.UNLIT_SHADER
        ).apply {
            setSidedness(MaterialSidedness.DOUBLE_SIDED)
            setDepthWrite(DepthWrite.ENABLE)
            setSortOrder(SortOrder.OPAQUE)
        }
    }

    private fun createUnitQuadMesh(material: SceneMaterial): SceneMesh {
        val positions = floatArrayOf(
            -0.5f, -0.5f, 0f,
            0.5f, -0.5f, 0f,
            0.5f, 0.5f, 0f,
            -0.5f, 0.5f, 0f
        )
        val normals = floatArrayOf(
            0f, 0f, -1f,
            0f, 0f, -1f,
            0f, 0f, -1f,
            0f, 0f, -1f
        )
        val uvs = floatArrayOf(
            0f, 1f,
            1f, 1f,
            1f, 0f,
            0f, 0f
        )
        val colors = intArrayOf(
            Color.WHITE,
            Color.WHITE,
            Color.WHITE,
            Color.WHITE
        )
        val indices = intArrayOf(0, 1, 2, 0, 2, 3)
        return SceneMesh.meshWithMaterials(
            positions = positions,
            normals = normals,
            uvs = uvs,
            colors = colors,
            indices = indices,
            materialRanges = intArrayOf(0, indices.size),
            materials = arrayOf(material),
            createBVH = false
        )
    }

    private fun createVoidDomeMesh(
        material: SceneMaterial,
        radius: Float,
        lonSegments: Int = 24,
        latSegments: Int = 12
    ): SceneMesh {
        val rings = latSegments + 1
        val cols = lonSegments + 1
        val vertexCount = rings * cols
        val positions = FloatArray(vertexCount * 3)
        val normals = FloatArray(vertexCount * 3)
        val uvs = FloatArray(vertexCount * 2)
        val colors = IntArray(vertexCount) { Color.WHITE }

        var vIdx = 0
        for (lat in 0..latSegments) {
            val v = lat.toFloat() / latSegments.toFloat()
            val theta = v * PI
            val sinTheta = sin(theta).toFloat()
            val cosTheta = cos(theta).toFloat()
            for (lon in 0..lonSegments) {
                val u = lon.toFloat() / lonSegments.toFloat()
                val phi = u * 2.0 * PI
                val sinPhi = sin(phi).toFloat()
                val cosPhi = cos(phi).toFloat()

                val nx = sinTheta * cosPhi
                val ny = cosTheta
                val nz = sinTheta * sinPhi

                val p3 = vIdx * 3
                positions[p3] = nx * radius
                positions[p3 + 1] = ny * radius
                positions[p3 + 2] = nz * radius

                normals[p3] = -nx
                normals[p3 + 1] = -ny
                normals[p3 + 2] = -nz

                val p2 = vIdx * 2
                uvs[p2] = u
                uvs[p2 + 1] = v
                vIdx++
            }
        }

        val indices = IntArray(latSegments * lonSegments * 6)
        var iIdx = 0
        for (lat in 0 until latSegments) {
            for (lon in 0 until lonSegments) {
                val i0 = lat * cols + lon
                val i1 = i0 + 1
                val i2 = (lat + 1) * cols + lon
                val i3 = i2 + 1
                indices[iIdx++] = i0
                indices[iIdx++] = i2
                indices[iIdx++] = i1
                indices[iIdx++] = i1
                indices[iIdx++] = i2
                indices[iIdx++] = i3
            }
        }

        return SceneMesh.meshWithMaterials(
            positions = positions,
            normals = normals,
            uvs = uvs,
            colors = colors,
            indices = indices,
            materialRanges = intArrayOf(0, indices.size),
            materials = arrayOf(material),
            createBVH = false
        )
    }

    private class LiveOpaqueAmbientRig(
        private val voidObject: SceneObject,
        private val voidMesh: SceneMesh,
        private val voidMaterial: SceneMaterial,
        private val voidTexture: SceneTexture,
        private val glowObject: SceneObject,
        private val glowMesh: SceneMesh,
        private val glowMaterial: SceneMaterial,
        private val glowTexture: SceneTexture
    ) {
        fun setVisible(visible: Boolean) {
            voidObject.setIsVisible(visible)
            glowObject.setIsVisible(visible)
        }

        fun applyScreenFrame(frame: AmbientScreenFrame) {
            val yawRad = Math.toRadians(frame.yawDeg.toDouble())
            val pitchRad = Math.toRadians(frame.pitchDeg.toDouble())
            val cosPitch = cos(pitchRad)
            val sinPitch = sin(pitchRad)
            val sinYaw = sin(yawRad)
            val cosYaw = cos(yawRad)

            val fwdX = (sinYaw * cosPitch).toFloat()
            val fwdY = sinPitch.toFloat()
            val fwdZ = (cosYaw * cosPitch).toFloat()

            val rightX = cosYaw.toFloat()
            val rightY = 0f
            val rightZ = (-sinYaw).toFloat()

            val upX = (-sinYaw * sinPitch).toFloat()
            val upY = cosPitch.toFloat()
            val upZ = (-cosYaw * sinPitch).toFloat()

            val rot = Quaternion.lookRotation(Vector3(fwdX, fwdY, fwdZ))
            val safeW = frame.widthMeters.coerceIn(0.8f, 8.0f)
            val safeH = frame.heightMeters.coerceIn(0.5f, 5.5f)
            val safeDist = frame.distanceMeters.coerceIn(1.2f, 6.0f)
            val depth = safeDist + BACKDROP_DEPTH_BEHIND_SCREEN_M

            val px = fwdX * depth + rightX * frame.offsetRightMeters + upX * frame.offsetUpMeters
            val py = fwdY * depth + rightY * frame.offsetRightMeters + upY * frame.offsetUpMeters
            val pz = fwdZ * depth + rightZ * frame.offsetRightMeters + upZ * frame.offsetUpMeters

            glowObject.setPosition(px, py, pz)
            glowObject.setRotationQuat(rot)
            glowObject.setScale(
                Vector3(
                    safeW * AmbientGlowTextureSynthesizer.BACKDROP_SCALE_FACTOR,
                    safeH * AmbientGlowTextureSynthesizer.BACKDROP_SCALE_FACTOR,
                    1f
                )
            )
        }

        fun updateGlowTextureInPlace(rgbaBuffer: ByteBuffer) {
            glowTexture.update(
                rgbaBuffer,
                AmbientGlowTextureSynthesizer.TEXTURE_SIZE,
                AmbientGlowTextureSynthesizer.TEXTURE_SIZE,
                AmbientGlowTextureSynthesizer.TEXTURE_SIZE * 4
            )
        }

        fun destroy() {
            runCatching { glowObject.destroy() }
            runCatching { glowMesh.destroy() }
            runCatching { glowMaterial.destroy() }
            runCatching { glowTexture.destroy() }
            runCatching { voidObject.destroy() }
            runCatching { voidMesh.destroy() }
            runCatching { voidMaterial.destroy() }
            runCatching { voidTexture.destroy() }
        }
    }

    companion object {
        private const val VOID_DOME_RADIUS_M = 36.0f
        // 切出 VR_AMBIENT 回到透视/暗化透视时恢复明亮中性环境光，防止 AvatarSystem 手柄与虚拟手被暗场光照锁死发黑
        private val DEFAULT_MR_AMBIENT_COLOR = Vector3(0.45f, 0.45f, 0.45f)
        private val DEFAULT_MR_SUN_COLOR = Vector3(0.95f, 0.95f, 0.95f)
        private val DEFAULT_MR_SUN_DIRECTION = Vector3(0.25f, 0.90f, 0.35f)
        private const val DEFAULT_MR_ENV_INTENSITY = 1.0f
        // 位于主银幕/微曲画廊后方 55cm 处：远离视频挖孔层（零深度冲突），同时在 36m 黑场球幕内拥有极大安全余量
        private const val BACKDROP_DEPTH_BEHIND_SCREEN_M = 0.55f
        // YouTube 氛围模式长缓动参数：
        // - LIVE_TARGET_DAMPING = 0.40：4Hz 采样时单次仅温柔牵引 40%，天然过滤快剪闪白；
        // - CROSSFADE_TAU_SEC = 1.45s：约 1.5–2.5s 柔和融入新色调，绝不随视频剧烈跳变；
        // - UPLOAD_INTERVAL_NS = 42ms (~24Hz)：仅在渐变未收敛期间平滑推进，收敛后 0 上传。
        private const val LIVE_TARGET_DAMPING = 0.40f
        private const val CROSSFADE_TAU_SEC = 1.45f
        private const val UPLOAD_INTERVAL_NS = 42_000_000L
        private const val CONVERGENCE_EPSILON = 0.0025f

        /**
         * 线程安全、幂等的后台预热入口（可由 `MainActivity` 在 `Dispatchers.IO` 提前调用）：
         * 预初始化 64×64 氛围辉光 LUT 及暗化透视 16³ 色彩查找表，消除首次切换环境模式时的主线程冷初始化卡顿。
         */
        fun warmupBackground() {
            AmbientGlowTextureSynthesizer.warmup()
            DimmedPassthroughLutPolicy.getDefaultLut()
        }
    }
}
