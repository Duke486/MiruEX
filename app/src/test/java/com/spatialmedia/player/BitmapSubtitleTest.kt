package com.spatialmedia.player

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.text.Cue
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.SubtitleParser
import com.spatialmedia.data.webdav.WebDavLocalAssetMatcher
import com.spatialmedia.data.webdav.WebDavResource
import io.github.peerless2012.ass.media.AssHandler
import io.github.peerless2012.ass.media.AssHandlerConfig
import io.github.peerless2012.ass.media.type.AssRenderType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class BitmapSubtitleTest {

    @Test
    fun `resolveBitmapCueGeometry maps PGS and VobSub top-left anchors 1 to 1`() {
        // 典型 1920x1080 蓝光 PGS 底部居中字幕：bitmapX=460, bitmapY=920, w=1000, h=96
        val rect = SubtitleCueMapper.resolveBitmapCueGeometry(
            bitmapWidth = 1000,
            bitmapHeight = 96,
            position = 460f / 1920f,
            positionAnchor = Cue.ANCHOR_TYPE_START,
            line = 920f / 1080f,
            lineType = Cue.LINE_TYPE_FRACTION,
            lineAnchor = Cue.ANCHOR_TYPE_START,
            size = 1000f / 1920f,
            cueBitmapHeight = 96f / 1080f
        )

        assertEquals(460f / 1920f, rect.leftFraction, 0.0001f)
        assertEquals(920f / 1080f, rect.topFraction, 0.0001f)
        assertEquals(1000f / 1920f, rect.widthFraction, 0.0001f)
        assertNotNull(rect.heightFraction)
        assertEquals(96f / 1080f, rect.heightFraction!!, 0.0001f)
    }

    @Test
    fun `resolveBitmapCueGeometry supports middle and end anchors and unset height fallback`() {
        val centered = SubtitleCueMapper.resolveBitmapCueGeometry(
            bitmapWidth = 800,
            bitmapHeight = 100,
            position = 0.50f,
            positionAnchor = Cue.ANCHOR_TYPE_MIDDLE,
            line = 0.90f,
            lineType = Cue.LINE_TYPE_FRACTION,
            lineAnchor = Cue.ANCHOR_TYPE_END,
            size = 0.60f,
            cueBitmapHeight = Cue.DIMEN_UNSET
        )
        assertEquals(0.20f, centered.leftFraction, 0.001f)
        assertEquals(0.60f, centered.widthFraction, 0.001f)
        assertNull(centered.heightFraction)
        // estHeight = 0.60 * (100/800) = 0.075 -> top = 0.90 - 0.075 = 0.825
        assertEquals(0.825f, centered.topFraction, 0.001f)

        val endAnchored = SubtitleCueMapper.resolveBitmapCueGeometry(
            bitmapWidth = 400,
            bitmapHeight = 80,
            position = 0.95f,
            positionAnchor = Cue.ANCHOR_TYPE_END,
            line = 0.10f,
            lineType = Cue.LINE_TYPE_FRACTION,
            lineAnchor = Cue.ANCHOR_TYPE_START,
            size = 0.30f,
            cueBitmapHeight = 0.08f
        )
        assertEquals(0.65f, endAnchored.leftFraction, 0.001f)
        assertEquals(0.10f, endAnchored.topFraction, 0.001f)
    }

    @Test
    fun `SupFileDemuxer parses PG framed display sets, computes 90kHz PTS, and carries over palette`() {
        val supBytes = ByteArrayOutputStream().apply {
            // Display Set 1 @ 2.0s (180,000 ticks @ 90kHz): PCS + PDS + ODS + END
            writeSupSegment(pts90k = 180_000L, segType = 0x16, payload = byteArrayOf(0x01, 0x02))
            writeSupSegment(pts90k = 180_000L, segType = 0x14, payload = byteArrayOf(0x00, 0x01, 0x7F, 0x80.toByte(), 0x80.toByte(), 0xFF.toByte()))
            writeSupSegment(pts90k = 180_000L, segType = 0x15, payload = byteArrayOf(0x00, 0x01, 0x00, 0xC0.toByte()))
            writeSupSegment(pts90k = 180_000L, segType = 0x80, payload = ByteArray(0))

            // Display Set 2 @ 5.5s (495,000 ticks @ 90kHz): Normal Case 省略 PDS，仅含 PCS + ODS + END
            writeSupSegment(pts90k = 495_000L, segType = 0x16, payload = byteArrayOf(0x03, 0x04))
            writeSupSegment(pts90k = 495_000L, segType = 0x15, payload = byteArrayOf(0x00, 0x02, 0x00, 0xC0.toByte()))
            writeSupSegment(pts90k = 495_000L, segType = 0x80, payload = ByteArray(0))

            // Display Set 3 @ 8.0s (720,000 ticks @ 90kHz): 清屏 Display Set（仅 PCS + END）
            writeSupSegment(pts90k = 720_000L, segType = 0x16, payload = byteArrayOf(0x05))
            writeSupSegment(pts90k = 720_000L, segType = 0x80, payload = ByteArray(0))
        }.toByteArray()

        assertTrue(SupFileDemuxer.isSupContainer(supBytes, 0, supBytes.size))
        assertFalse(SupFileDemuxer.isSupContainer(byteArrayOf(0x16, 0x00, 0x02, 0x01, 0x02), 0, 5))

        val sets = SupFileDemuxer.extractDisplaySets(supBytes, 0, supBytes.size)
        assertEquals(3, sets.size)
        assertEquals(2_000_000L, sets[0].ptsUs)
        assertEquals(5_500_000L, sets[1].ptsUs)
        assertEquals(8_000_000L, sets[2].ptsUs)

        // Display Set 1 第一个段应为剥离 "PG"+PTS+DTS 后的 0x16
        assertEquals(0x16, sets[0].rawPgsPayload[0].toInt() and 0xFF)
        // Display Set 2 原本缺 0x14 PDS，应自动前置补回上一组调色板段 0x14
        assertEquals(0x14, sets[1].rawPgsPayload[0].toInt() and 0xFF)
        // Display Set 3 不含 ODS（清屏帧），不应多余注入 PDS
        assertEquals(0x16, sets[2].rawPgsPayload[0].toInt() and 0xFF)
    }

    @Test
    fun `EnhancedSubtitleParserFactory supports PGS, VobSub, and DVB bitmap formats`() {
        val factory = EnhancedSubtitleParserFactory()

        val pgsFormat = Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_PGS).build()
        val vobsubFormat = Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_VOBSUB).build()
        val dvbFormat = Format.Builder()
            .setSampleMimeType(MimeTypes.APPLICATION_DVBSUBS)
            .setInitializationData(listOf(byteArrayOf(0x00, 0x01, 0x00, 0x02)))
            .build()

        assertTrue(factory.supportsFormat(pgsFormat))
        assertTrue(factory.supportsFormat(vobsubFormat))
        assertTrue(factory.supportsFormat(dvbFormat))
        assertEquals(Format.CUE_REPLACEMENT_BEHAVIOR_REPLACE, factory.getCueReplacementBehavior(pgsFormat))
        assertTrue(factory.create(pgsFormat) is PgsAndSupSubtitleParser)
    }

    @Test
    fun `WebDavLocalAssetMatcher matches external sup bitmap subtitles and prefers text over sup for same language`() {
        val video = WebDavResource(path = "/movies/Movie.2025.mkv", isDirectory = false, displayName = "Movie.2025.mkv")
        val entries = listOf(
            video,
            WebDavResource(path = "/movies/Movie.2025.chs.sup", isDirectory = false, displayName = "Movie.2025.chs.sup"),
            WebDavResource(path = "/movies/Movie.2025.chs.srt", isDirectory = false, displayName = "Movie.2025.chs.srt"),
            WebDavResource(path = "/movies/Movie.2025.eng.sup", isDirectory = false, displayName = "Movie.2025.eng.sup")
        )

        val matched = WebDavLocalAssetMatcher.matchSubtitles(video, entries)
        assertEquals(3, matched.size)
        // 同为简体中文时，文本 SRT 排在位图 SUP 之前；而中文 SUP 仍排在英文 SUP 之前
        assertEquals("Movie.2025.chs.srt", matched[0].resource.name)
        assertEquals("application/x-subrip", matched[0].mimeType)
        assertTrue(matched[0].isDefault)

        assertEquals("Movie.2025.chs.sup", matched[1].resource.name)
        assertEquals("application/pgs", matched[1].mimeType)

        assertEquals("Movie.2025.eng.sup", matched[2].resource.name)
        assertEquals("application/pgs", matched[2].mimeType)
    }

    @Test
    fun `libass AssHandlerConfig strictly caps 4K subtitle render canvas to 1080p`() {
        val handler = AssHandler(
            renderType = AssRenderType.OVERLAY_CANVAS,
            config = AssHandlerConfig(
                glyphSize = SpatialPlaybackEngine.LIBASS_GLYPH_CACHE_MAX,
                cacheSize = SpatialPlaybackEngine.LIBASS_CACHE_SIZE_MB,
                maxRenderPixels = SpatialPlaybackEngine.LIBASS_MAX_RENDER_PIXELS
            )
        )

        // 4K 2160p -> 必须等比封顶至 1920x1080（像素量降至 1/4），且保持偶数维度
        val capped4k = handler.computeRenderSize(3840, 2160)
        assertEquals(1920, capped4k.width)
        assertEquals(1080, capped4k.height)
        assertTrue(capped4k.width.toLong() * capped4k.height <= SpatialPlaybackEngine.LIBASS_MAX_RENDER_PIXELS)

        // 1440p -> 同样封顶至 1920x1080
        val capped1440p = handler.computeRenderSize(2560, 1440)
        assertEquals(1920, capped1440p.width)
        assertEquals(1080, capped1440p.height)

        // 1080p 与 720p -> 原尺寸直通，不做多余缩放
        val exact1080p = handler.computeRenderSize(1920, 1080)
        assertEquals(1920, exact1080p.width)
        assertEquals(1080, exact1080p.height)

        val exact720p = handler.computeRenderSize(1280, 720)
        assertEquals(1280, exact720p.width)
        assertEquals(720, exact720p.height)
    }

    @Test
    fun `EnhancedSubtitleParserFactory safely falls back when format id is null or MIME is non-standard ASS`() {
        val handler = AssHandler(
            renderType = AssRenderType.OVERLAY_CANVAS,
            config = AssHandlerConfig(
                glyphSize = SpatialPlaybackEngine.LIBASS_GLYPH_CACHE_MAX,
                cacheSize = SpatialPlaybackEngine.LIBASS_CACHE_SIZE_MB,
                maxRenderPixels = SpatialPlaybackEngine.LIBASS_MAX_RENDER_PIXELS
            )
        )
        val factory = EnhancedSubtitleParserFactory(assHandler = handler)

        // id == null：不能传入 AssHandler.createTrack（否则 NPE），必须回退纯 Kotlin 解析器
        val nullIdAss = Format.Builder()
            .setSampleMimeType(MimeTypes.TEXT_SSA)
            .build()
        assertFalse(EnhancedSubtitleParserFactory.canUseNativeLibass(nullIdAss))
        assertTrue(factory.create(nullIdAss) is EnhancedAssSubtitleParser)

        // 非标 MIME text/x-ass（未归一化为 text/x-ssa）：AssHandler.getSelectedAssTrack 无法识别，必须回退
        val nonStandardAss = Format.Builder()
            .setId("ext_1")
            .setSampleMimeType("text/x-ass")
            .build()
        assertFalse(EnhancedSubtitleParserFactory.canUseNativeLibass(nonStandardAss))
        assertTrue(factory.create(nonStandardAss) is EnhancedAssSubtitleParser)

        // 标准 text/x-ssa 且含非空 id：允许走原生 libass
        val validLibass = Format.Builder()
            .setId("ext_2")
            .setSampleMimeType(MimeTypes.TEXT_SSA)
            .build()
        assertTrue(EnhancedSubtitleParserFactory.canUseNativeLibass(validLibass))
    }

    @Test
    fun `PgsAndSupSubtitleParser emits after-start cues first and lazily emits before-start entries`() {
        val supBytes = ByteArrayOutputStream().apply {
            // 3 个清屏 Display Set（PCS + END），无需原生 Bitmap 即可在 JVM 精准验证时间切片与延迟发射顺序
            writeSupSegment(pts90k = 180_000L, segType = 0x16, payload = byteArrayOf(0x01)) // 2.0s..5.0s
            writeSupSegment(pts90k = 180_000L, segType = 0x80, payload = ByteArray(0))

            writeSupSegment(pts90k = 450_000L, segType = 0x16, payload = byteArrayOf(0x02)) // 5.0s..9.0s (跨越 6.0s)
            writeSupSegment(pts90k = 450_000L, segType = 0x80, payload = ByteArray(0))

            writeSupSegment(pts90k = 810_000L, segType = 0x16, payload = byteArrayOf(0x03)) // 9.0s..unset
            writeSupSegment(pts90k = 810_000L, segType = 0x80, payload = ByteArray(0))
        }.toByteArray()

        val parser = PgsAndSupSubtitleParser()
        val startUs = 6_000_000L

        val allOrdered = mutableListOf<CuesWithTiming>()
        parser.parse(
            supBytes,
            0,
            supBytes.size,
            SubtitleParser.OutputOptions.cuesAfterThenRemainingCuesBefore(startUs)
        ) { allOrdered += it }

        // 先发射 6.0s..9.0s（跨越切分后段）与 9.0s..unset，再按需补发 2.0s..5.0s 与 5.0s..6.0s（跨越切分前段）
        assertEquals(4, allOrdered.size)
        assertEquals(6_000_000L, allOrdered[0].startTimeUs)
        assertEquals(3_000_000L, allOrdered[0].durationUs)
        assertEquals(9_000_000L, allOrdered[1].startTimeUs)
        assertEquals(2_000_000L, allOrdered[2].startTimeUs)
        assertEquals(3_000_000L, allOrdered[2].durationUs)
        assertEquals(5_000_000L, allOrdered[3].startTimeUs)
        assertEquals(1_000_000L, allOrdered[3].durationUs)

        // onlyCuesAfter 不应发射前置切片
        val onlyAfter = mutableListOf<CuesWithTiming>()
        parser.parse(
            supBytes,
            0,
            supBytes.size,
            SubtitleParser.OutputOptions.onlyCuesAfter(startUs)
        ) { onlyAfter += it }
        assertEquals(2, onlyAfter.size)
        assertEquals(6_000_000L, onlyAfter[0].startTimeUs)
        assertEquals(9_000_000L, onlyAfter[1].startTimeUs)
    }

    private fun ByteArrayOutputStream.writeSupSegment(pts90k: Long, segType: Int, payload: ByteArray) {
        write(0x50) // 'P'
        write(0x47) // 'G'
        write(((pts90k ushr 24) and 0xFF).toInt())
        write(((pts90k ushr 16) and 0xFF).toInt())
        write(((pts90k ushr 8) and 0xFF).toInt())
        write((pts90k and 0xFF).toInt())
        // DTS = 0
        write(0); write(0); write(0); write(0)
        write(segType and 0xFF)
        write((payload.size ushr 8) and 0xFF)
        write(payload.size and 0xFF)
        write(payload)
    }
}
