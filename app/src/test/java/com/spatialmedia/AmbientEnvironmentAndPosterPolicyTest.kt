package com.spatialmedia

import com.spatialmedia.domain.AppSecretsConfig
import com.spatialmedia.domain.EnvironmentMode
import com.spatialmedia.domain.MediaItem
import com.spatialmedia.domain.MediaType
import com.spatialmedia.domain.PosterCardAspect
import com.spatialmedia.spatial.AmbientColorExtractor
import com.spatialmedia.spatial.AmbientGlowPalette
import com.spatialmedia.spatial.AmbientGlowTextureSynthesizer
import com.spatialmedia.spatial.AmbientRgb
import com.spatialmedia.spatial.DimmedPassthroughLutPolicy
import com.spatialmedia.spatial.SpatialEnvironment3DManager
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min

class AmbientEnvironmentAndPosterPolicyTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun environmentMode_hasExactlyThreeRequestedModesAndValidCycle() {
        val entries = EnvironmentMode.entries
        assertEquals(3, entries.size)
        assertEquals(
            listOf(
                EnvironmentMode.MR_PASSTHROUGH,
                EnvironmentMode.MR_DIMMED_PASSTHROUGH,
                EnvironmentMode.VR_AMBIENT
            ),
            entries
        )

        assertEquals("透视", EnvironmentMode.MR_PASSTHROUGH.displayName)
        assertEquals("暗化透视", EnvironmentMode.MR_DIMMED_PASSTHROUGH.displayName)
        assertEquals("氛围模式", EnvironmentMode.VR_AMBIENT.displayName)

        assertTrue(EnvironmentMode.MR_PASSTHROUGH.usesPassthrough)
        assertTrue(EnvironmentMode.MR_DIMMED_PASSTHROUGH.usesPassthrough)
        assertFalse(EnvironmentMode.VR_AMBIENT.usesPassthrough)

        assertFalse(EnvironmentMode.MR_PASSTHROUGH.isImmersiveVr)
        assertFalse(EnvironmentMode.MR_DIMMED_PASSTHROUGH.isImmersiveVr)
        assertTrue(EnvironmentMode.VR_AMBIENT.isImmersiveVr)

        assertEquals(EnvironmentMode.MR_DIMMED_PASSTHROUGH, EnvironmentMode.MR_PASSTHROUGH.next())
        assertEquals(EnvironmentMode.VR_AMBIENT, EnvironmentMode.MR_DIMMED_PASSTHROUGH.next())
        assertEquals(EnvironmentMode.MR_PASSTHROUGH, EnvironmentMode.VR_AMBIENT.next())
    }

    @Test
    fun posterCardAspect_spansAndEmbyImagePrioritiesAreExact() {
        assertEquals(8, PosterCardAspect.PORTRAIT.gridColumnCount)
        assertEquals(6, PosterCardAspect.SQUARE.gridColumnCount)
        assertEquals(4, PosterCardAspect.LANDSCAPE.gridColumnCount)
        assertEquals(0, PosterCardAspect.GRID_BASE_COLUMNS % PosterCardAspect.PORTRAIT.gridSpanOf24)
        assertEquals(0, PosterCardAspect.GRID_BASE_COLUMNS % PosterCardAspect.SQUARE.gridSpanOf24)
        assertEquals(0, PosterCardAspect.GRID_BASE_COLUMNS % PosterCardAspect.LANDSCAPE.gridSpanOf24)

        val fullItem = MediaItem(
            id = "m1",
            title = "测试超长电影标题",
            type = MediaType.MOVIE,
            primaryImageUrl = "https://example.invalid/Primary",
            backdropImageUrl = "https://example.invalid/Backdrop",
            thumbImageUrl = "https://example.invalid/Thumb"
        )
        assertEquals("https://example.invalid/Primary", PosterCardAspect.PORTRAIT.resolveImageUrl(fullItem))
        assertEquals("https://example.invalid/Thumb", PosterCardAspect.LANDSCAPE.resolveImageUrl(fullItem))
        assertEquals("https://example.invalid/Primary", PosterCardAspect.SQUARE.resolveImageUrl(fullItem))

        val noThumbItem = fullItem.copy(thumbImageUrl = null)
        assertEquals("https://example.invalid/Backdrop", PosterCardAspect.LANDSCAPE.resolveImageUrl(noThumbItem))

        val primaryOnlyItem = fullItem.copy(thumbImageUrl = null, backdropImageUrl = null)
        assertEquals("https://example.invalid/Primary", PosterCardAspect.LANDSCAPE.resolveImageUrl(primaryOnlyItem))
    }

    @Test
    fun appSecretsConfig_roundTripsEmbyPosterAspectAndDefaultsSafely() {
        val legacy = json.decodeFromString<AppSecretsConfig>("""{"servers":[]}""")
        assertEquals(PosterCardAspect.PORTRAIT, legacy.embyPosterAspect)

        for (aspect in PosterCardAspect.entries) {
            val encoded = json.encodeToString(AppSecretsConfig(embyPosterAspect = aspect))
            val decoded = json.decodeFromString<AppSecretsConfig>(encoded)
            assertEquals(aspect, decoded.embyPosterAspect)
        }
    }

    @Test
    fun dimmedPassthroughLutPolicy_monotonicallyDimsAllChannels() {
        assertEquals(16, DimmedPassthroughLutPolicy.LUT_DIMENSION)
        assertEquals(0, DimmedPassthroughLutPolicy.mapChannel(0, 0.27f))
        var prev = -1
        for (i in 0 until DimmedPassthroughLutPolicy.LUT_DIMENSION) {
            val mapped = DimmedPassthroughLutPolicy.mapChannel(i, 0.27f)
            assertTrue("Expected monotonic increase at $i: prev=$prev mapped=$mapped", mapped >= prev)
            assertTrue("Dimmed output must stay subdued (< 90): $mapped", mapped in 0..85)
            prev = mapped
        }
        val maxRed = DimmedPassthroughLutPolicy.mapChannel(15, 0.27f)
        val maxBlue = DimmedPassthroughLutPolicy.mapChannel(15, 0.30f)
        assertTrue("Expected cinema dimming (~27%): maxRed=$maxRed", maxRed in 60..75)
        assertTrue("Expected subtle cool tint: maxBlue=$maxBlue > maxRed=$maxRed", maxBlue > maxRed)

        // 校验预计算 16 项通道查表构建的 Lut(16) 与逐项 mapChannel 公式 4096 个槽位逐字节 100% 一致
        val builtLut = DimmedPassthroughLutPolicy.buildLut()
        val defaultLut = DimmedPassthroughLutPolicy.getDefaultLut()
        assertEquals(DimmedPassthroughLutPolicy.LUT_DIMENSION, builtLut.dimension)
        val tableField = builtLut.javaClass.getDeclaredField("table").apply { isAccessible = true }
        val table = tableField.get(builtLut) as IntArray
        val defaultTable = tableField.get(defaultLut) as IntArray
        assertArrayEquals(table, defaultTable)
        assertEquals(16 * 16 * 16, table.size)
        for (b in 0 until 16) {
            val expectedB = DimmedPassthroughLutPolicy.mapChannel(b, 0.30f)
            for (g in 0 until 16) {
                val expectedG = DimmedPassthroughLutPolicy.mapChannel(g, 0.27f)
                for (r in 0 until 16) {
                    val expectedR = DimmedPassthroughLutPolicy.mapChannel(r, 0.27f)
                    val packed = table[b * 256 + g * 16 + r]
                    val actualR = packed and 0xFF
                    val actualG = (packed ushr 8) and 0xFF
                    val actualB = (packed ushr 16) and 0xFF
                    assertEquals("Mismatch R at ($r,$g,$b)", expectedR, actualR)
                    assertEquals("Mismatch G at ($r,$g,$b)", expectedG, actualG)
                    assertEquals("Mismatch B at ($r,$g,$b)", expectedB, actualB)
                }
            }
        }
    }

    @Test
    fun spatialEnvironment3DManager_warmupBackgroundIsIdempotentAndThreadSafe() {
        val errors = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()
        val threads = List(4) {
            Thread {
                runCatching {
                    SpatialEnvironment3DManager.warmupBackground()
                    SpatialEnvironment3DManager.warmupBackground()
                }.onFailure { errors.add(it) }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join(5_000L) }
        assertTrue("Expected zero errors during concurrent warmupBackground: $errors", errors.isEmpty())
        assertEquals(16, DimmedPassthroughLutPolicy.getDefaultLut().dimension)
    }

    @Test
    fun ambientColorExtractor_liveEdgeExtractionSkipsLetterboxAndBoostsSaturation() {
        // 1. 实时视频全黑画面应自然退暗至 DARK（绝不强行发灰发白）
        val allBlack = ByteArray(16 * 10 * 4) { idx -> if (idx % 4 == 3) 0xFF.toByte() else 0 }
        assertEquals(
            AmbientGlowPalette.DARK,
            AmbientColorExtractor.extractFromLiveRgba(allBlack, 16, 10, bottomUp = true)
        )

        // 2. 构造带上下宽银幕黑边（第 0/1 行与第 8/9 行为纯黑）的 16×10 实时视频（OpenGL bottom-up 行序）：
        //    真实画面上沿为鲜红，下沿为深蓝，左侧为翠绿，右侧为金橙
        val w = 16
        val h = 10
        val rgba = ByteArray(w * h * 4)
        for (screenY in 0 until h) {
            val glY = h - 1 - screenY // bottom-up 映射
            for (x in 0 until w) {
                val (r, g, b) = when {
                    screenY <= 1 || screenY >= 8 -> Triple(0, 0, 0) // 2.39:1 上下黑边
                    screenY <= 3 -> Triple(220, 68, 52) // 真实画面顶部：鲜红（带轻微低饱和底色检验提纯）
                    screenY >= 6 -> Triple(44, 118, 228) // 真实画面底部：亮蓝
                    x <= 4 -> Triple(54, 200, 112) // 左侧边带：翠绿
                    x >= 11 -> Triple(236, 152, 34) // 右侧边带：金橙
                    else -> Triple(24, 24, 24)
                }
                val base = (glY * w + x) * 4
                rgba[base] = r.toByte()
                rgba[base + 1] = g.toByte()
                rgba[base + 2] = b.toByte()
                rgba[base + 3] = 0xFF.toByte()
            }
        }

        val palette = AmbientColorExtractor.extractFromLiveRgba(rgba, w, h, bottomUp = true)
        assertTrue("Top edge should be rich dark red despite top letterbox: ${palette.topCenter}", palette.topCenter.r > palette.topCenter.b + 0.35f)
        assertTrue("Bottom edge should be rich dark blue despite bottom letterbox: ${palette.bottomCenter}", palette.bottomCenter.b > palette.bottomCenter.r + 0.35f)
        assertTrue("Left edge should be rich dark green: ${palette.midLeft}", palette.midLeft.g > palette.midLeft.r + 0.25f)
        assertTrue("Right edge should be rich dark amber-orange: ${palette.midRight}", palette.midRight.r > palette.midRight.b + 0.35f)

        // 检验高饱和度（零发白）且整体明度克制暗沉（<= 0.68，不抢视频主体）
        fun saturation(c: AmbientRgb): Float {
            val mx = max(c.r, max(c.g, c.b))
            val mn = min(c.r, min(c.g, c.b))
            return if (mx > 1e-4f) (mx - mn) / mx else 0f
        }
        assertTrue("Top saturation should be >= 0.76: ${palette.topCenter}", saturation(palette.topCenter) >= 0.76f)
        assertTrue("Bottom saturation should be >= 0.76: ${palette.bottomCenter}", saturation(palette.bottomCenter) >= 0.76f)
        assertTrue("Top brightness should stay subdued (<= 0.68): ${palette.topCenter}", palette.topCenter.r <= 0.681f)

        // 3. 校验纯白无色画面不会发白刺眼（亮度压低 <= 0.16）
        val allWhite = ByteArray(w * h * 4) { 0xFF.toByte() }
        val whitePalette = AmbientColorExtractor.extractFromLiveRgba(allWhite, w, h, bottomUp = true)
        val whiteMax = max(whitePalette.topCenter.r, max(whitePalette.topCenter.g, whitePalette.topCenter.b))
        assertTrue("Pure white frame must stay dark & calm (<= 0.16), got $whiteMax", whiteMax <= 0.16f)
    }

    @Test
    fun ambientGlowTextureSynthesizer_isFullyOpaqueWideFieldAndSeamlessAtBorder() {
        val palette = AmbientGlowPalette(
            topLeft = AmbientRgb(0.95f, 0.12f, 0.08f),
            topCenter = AmbientRgb(0.92f, 0.18f, 0.06f),
            topRight = AmbientRgb(0.08f, 0.35f, 0.96f),
            midLeft = AmbientRgb(0.95f, 0.22f, 0.05f),
            midRight = AmbientRgb(0.06f, 0.42f, 0.96f),
            bottomLeft = AmbientRgb(0.08f, 0.88f, 0.34f),
            bottomCenter = AmbientRgb(0.10f, 0.84f, 0.40f),
            bottomRight = AmbientRgb(0.94f, 0.62f, 0.05f)
        )
        val size = AmbientGlowTextureSynthesizer.TEXTURE_SIZE
        val pixels = AmbientGlowTextureSynthesizer.renderOpaqueGlowPixels(
            palette = palette,
            isVideoMode = true,
            size = size
        )
        assertEquals(size * size, pixels.size)

        // 1. 全图每一个像素 Alpha 必须严格为 255（100% 不透明，彻底零闪烁）
        for (p in pixels) {
            assertEquals(0xFF, (p ushr 24) and 0xFF)
        }

        // 2. 四条最外边框必须严格收敛至与 36m 黑场球幕一致的 VOID_ARGB（零接缝）
        for (i in 0 until size) {
            assertEquals(AmbientGlowTextureSynthesizer.VOID_ARGB, pixels[i])
            assertEquals(AmbientGlowTextureSynthesizer.VOID_ARGB, pixels[(size - 1) * size + i])
            assertEquals(AmbientGlowTextureSynthesizer.VOID_ARGB, pixels[i * size])
            assertEquals(AmbientGlowTextureSynthesizer.VOID_ARGB, pixels[i * size + (size - 1)])
        }

        // 3. 广域暗调辐射检验：距屏幕边缘超过 1 倍屏幕宽度依然保持柔和深邃的暗红/暗蓝辉光，且不过亮抢戏（<= 115）
        val leftFarSample = pixels[(size / 2) * size + (size * 0.21f).toInt()]
        val rightFarSample = pixels[(size / 2) * size + (size * 0.79f).toInt()]
        val lR = (leftFarSample ushr 16) and 0xFF
        val lB = leftFarSample and 0xFF
        val rR = (rightFarSample ushr 16) and 0xFF
        val rB = rightFarSample and 0xFF
        assertTrue("Wide left halo should radiate rich dark red far outward: r=$lR b=$lB", lR in 28..115 && lR > lB * 4)
        assertTrue("Wide right halo should radiate rich dark blue far outward: r=$rR b=$rB", rB in 28..115 && rB > rR * 4)

        // 4. 自定义尺寸渲染检验（不再忽略 size 参数）且复用 scratch 多次渲染保持确定性一致
        val customSize = 32
        val smallPixels = AmbientGlowTextureSynthesizer.renderOpaqueGlowPixels(
            palette = palette,
            isVideoMode = true,
            size = customSize
        )
        assertEquals(customSize * customSize, smallPixels.size)
        for (i in 0 until customSize) {
            assertEquals(AmbientGlowTextureSynthesizer.VOID_ARGB, smallPixels[i])
            assertEquals(AmbientGlowTextureSynthesizer.VOID_ARGB, smallPixels[(customSize - 1) * customSize + i])
            assertEquals(AmbientGlowTextureSynthesizer.VOID_ARGB, smallPixels[i * customSize])
            assertEquals(AmbientGlowTextureSynthesizer.VOID_ARGB, smallPixels[i * customSize + (customSize - 1)])
        }

        val buf1 = ByteBuffer.allocate(AmbientGlowTextureSynthesizer.TEXTURE_BYTE_COUNT)
        val buf2 = ByteBuffer.allocate(AmbientGlowTextureSynthesizer.TEXTURE_BYTE_COUNT)
        AmbientGlowTextureSynthesizer.renderIntoRgbaBuffer(palette, isVideoMode = true, outRgba = buf1)
        AmbientGlowTextureSynthesizer.renderIntoRgbaBuffer(palette, isVideoMode = true, outRgba = buf2)
        assertArrayEquals(buf1.array(), buf2.array())
    }
}
