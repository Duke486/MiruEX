package com.spatialmedia.player

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.SubtitleParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class AssAndVolumeTest {

    // -------------------------------------------------------------------------
    // 1. 1% 级混合音量映射 & 手柄摇杆缓慢精细节拍器
    // -------------------------------------------------------------------------

    @Test
    fun `PlaybackVolumeMapper maps every integer percent 0 to 100 accurately onto 15-step Android STREAM_MUSIC`() {
        val maxSteps = 15

        val mute = PlaybackVolumeMapper.mapPercentToSteps(0, maxSteps)
        assertEquals(0, mute.clampedPercent)
        assertEquals(0, mute.systemStep)
        assertEquals(0f, mute.playerGain, 1e-5f)

        for (pct in 1..100) {
            val mapping = PlaybackVolumeMapper.mapPercentToSteps(pct, maxSteps)
            assertEquals(pct, mapping.clampedPercent)
            assertTrue("systemStep must be within 1..$maxSteps for $pct%", mapping.systemStep in 1..maxSteps)
            assertTrue("playerGain must be within (0, 1] for $pct%", mapping.playerGain > 0f && mapping.playerGain <= 1.0001f)
            val effectiveRatio = (mapping.systemStep.toFloat() / maxSteps.toFloat()) * mapping.playerGain
            assertEquals(
                "Effective gain for $pct% must equal ${pct / 100f}",
                pct / 100f,
                effectiveRatio,
                1e-4f
            )
        }

        // 边界值钳位
        assertEquals(0, PlaybackVolumeMapper.mapPercentToSteps(-10, maxSteps).clampedPercent)
        assertEquals(100, PlaybackVolumeMapper.mapPercentToSteps(150, maxSteps).clampedPercent)
        assertEquals(15, PlaybackVolumeMapper.mapPercentToSteps(150, maxSteps).systemStep)
        assertEquals(1f, PlaybackVolumeMapper.mapPercentToSteps(150, maxSteps).playerGain, 1e-5f)

        // 系统音量双向换算
        assertEquals(67, PlaybackVolumeMapper.percentFromSystemStep(10, 15))
        assertEquals(10, PlaybackVolumeMapper.systemStepForRestore(67, 15))
    }

    @Test
    fun `ThumbstickVolumeRepeater nudges immediately by 1 percent then ramps gently while held`() {
        val repeater = ThumbstickVolumeRepeater(
            initialRepeatDelayMs = 220L,
            slowIntervalMs = 75L,
            steadyIntervalMs = 42L,
            rampThresholdMs = 950L
        )

        // 首次上推立即响应 +1%
        assertEquals(1, repeater.tick(direction = 1, nowMs = 1_000L))
        // 220ms 防连跳窗口内保持 0
        assertEquals(0, repeater.tick(direction = 1, nowMs = 1_100L))
        assertEquals(0, repeater.tick(direction = 1, nowMs = 1_210L))
        // 超过 220ms 进入缓慢精细段（每 75ms 一步）
        assertEquals(1, repeater.tick(direction = 1, nowMs = 1_220L))
        assertEquals(0, repeater.tick(direction = 1, nowMs = 1_260L))
        assertEquals(1, repeater.tick(direction = 1, nowMs = 1_295L))
        // 持续按住超过 950ms 进入平稳匀速段（每 42ms 一步）
        assertEquals(1, repeater.tick(direction = 1, nowMs = 1_960L))
        assertEquals(0, repeater.tick(direction = 1, nowMs = 1_990L))
        assertEquals(1, repeater.tick(direction = 1, nowMs = 2_002L))

        // 反向立即切 -1% 并重置节奏
        assertEquals(-1, repeater.tick(direction = -1, nowMs = 2_020L))
        assertEquals(0, repeater.tick(direction = -1, nowMs = 2_100L))
        // 松手归零
        assertEquals(0, repeater.tick(direction = 0, nowMs = 2_200L))
        // 再次轻点重新立即响应
        assertEquals(-1, repeater.tick(direction = -1, nowMs = 2_250L))
    }

    @Test
    fun `ThumbstickPlaybackController short flick emits QuickSeek and long hold starts immediately from +-15s with clamping`() {
        val controller = ThumbstickPlaybackController()
        val durationMs = 7_200_000L // 2 小时影片

        // 1. 短拨（< 240ms）：松手发射 ±15s QuickSeek
        assertEquals(
            ThumbstickPlaybackAction.None,
            controller.tick(horizDir = 1, vertDir = 0, nowMs = 0L, currentPositionMs = 600_000L, durationMs = durationMs)
        )
        assertEquals(
            ThumbstickPlaybackAction.None,
            controller.tick(horizDir = 1, vertDir = 0, nowMs = 150L, currentPositionMs = 600_000L, durationMs = durationMs)
        )
        assertEquals(
            ThumbstickPlaybackAction.QuickSeek(ThumbstickPlaybackController.QUICK_SEEK_STEP_MS),
            controller.tick(horizDir = 0, vertDir = 0, nowMs = 180L, currentPositionMs = 600_000L, durationMs = durationMs)
        )

        // 2. 长推右进跨过 240ms 阈值：首帧立即从 +15s 起计
        val originMs = 600_000L
        assertEquals(
            ThumbstickPlaybackAction.None,
            controller.tick(horizDir = 1, vertDir = 0, nowMs = 1_000L, currentPositionMs = originMs, durationMs = durationMs)
        )
        assertEquals(
            ThumbstickPlaybackAction.None,
            controller.tick(horizDir = 1, vertDir = 0, nowMs = 1_230L, currentPositionMs = originMs, durationMs = durationMs)
        )
        val firstPreview = controller.tick(
            horizDir = 1,
            vertDir = 0,
            nowMs = 1_240L,
            currentPositionMs = originMs,
            durationMs = durationMs
        ) as ThumbstickPlaybackAction.MicroScrubPreview
        assertTrue(firstPreview.state.isActive)
        assertEquals(originMs, firstPreview.state.originPositionMs)
        assertEquals(15_000L, firstPreview.state.deltaMs)
        assertEquals(originMs + 15_000L, firstPreview.state.targetPositionMs)

        // 持续按住 1 秒（10ms 步进）：在更高加速度下推进明显超过起步速度
        var now = 1_240L
        var lastTargetMs = firstPreview.state.targetPositionMs
        repeat(100) {
            now += 10L
            val action = controller.tick(
                horizDir = 1,
                vertDir = 0,
                nowMs = now,
                currentPositionMs = originMs,
                durationMs = durationMs
            )
            if (action is ThumbstickPlaybackAction.MicroScrubPreview) {
                assertTrue(action.state.targetPositionMs > lastTargetMs)
                lastTargetMs = action.state.targetPositionMs
            }
        }
        // 理论积分：15s + ∫_0^1 (7.5 + 34*t) dt = 15 + 7.5 + 17 = 39.5s 左右
        val deltaAfter1SecMs = lastTargetMs - originMs
        assertTrue(
            "Expected ~39.5s scrub delta after 1s hold, got ${deltaAfter1SecMs}ms",
            deltaAfter1SecMs in 37_000L..42_500L
        )

        // 松手提交最终预览时间戳
        val commit = controller.tick(
            horizDir = 0,
            vertDir = 0,
            nowMs = now + 10L,
            currentPositionMs = originMs,
            durationMs = durationMs
        ) as ThumbstickPlaybackAction.MicroScrubCommit
        assertEquals(lastTargetMs, commit.targetPositionMs)

        // 3. 边界夹紧：靠近片头（5s 处）长推左退，首帧立即夹紧至 0ms
        controller.reset()
        controller.tick(horizDir = -1, vertDir = 0, nowMs = 2_000L, currentPositionMs = 5_000L, durationMs = durationMs)
        val clampedStartPreview = controller.tick(
            horizDir = -1,
            vertDir = 0,
            nowMs = 2_240L,
            currentPositionMs = 5_000L,
            durationMs = durationMs
        ) as ThumbstickPlaybackAction.MicroScrubPreview
        assertEquals(0L, clampedStartPreview.state.targetPositionMs)
        assertEquals(-5_000L, clampedStartPreview.state.deltaMs)

        // 4. 边界夹紧：靠近片尾（距结尾 4s）长推右进，首帧立即夹紧至 durationMs
        controller.reset()
        val nearEndMs = durationMs - 4_000L
        controller.tick(horizDir = 1, vertDir = 0, nowMs = 3_000L, currentPositionMs = nearEndMs, durationMs = durationMs)
        val clampedEndPreview = controller.tick(
            horizDir = 1,
            vertDir = 0,
            nowMs = 3_240L,
            currentPositionMs = nearEndMs,
            durationMs = durationMs
        ) as ThumbstickPlaybackAction.MicroScrubPreview
        assertEquals(durationMs, clampedEndPreview.state.targetPositionMs)
        assertEquals(4_000L, clampedEndPreview.state.deltaMs)
    }

    // -------------------------------------------------------------------------
    // 2. ASS / SSA 字符集探测与全功能样式/坐标/绘图过滤解析
    // -------------------------------------------------------------------------

    @Test
    fun `AssTextDecoder handles UTF-8 BOM, UTF-16 LE, and GB18030 Chinese ASS subtitles cleanly`() {
        val sample = "你好，空间影院 ASS 字幕！"

        val utf8Bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + sample.toByteArray(StandardCharsets.UTF_8)
        assertEquals(sample, AssTextDecoder.decode(utf8Bom))

        val utf16Le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + sample.toByteArray(StandardCharsets.UTF_16LE)
        assertEquals(sample, AssTextDecoder.decode(utf16Le))

        val gb18030 = sample.toByteArray(Charset.forName("GB18030"))
        assertEquals(sample, AssTextDecoder.decode(gb18030))
    }

    @Test
    fun `AssSubtitleDocumentParser parses styles, inline colors, alignment, pos, linebreaks, and strips vector drawings`() {
        val assScript = """
            [Script Info]
            Title: Spatial Test
            PlayResX: 1920
            PlayResY: 1080

            [V4+ Styles]
            Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
            Style: Default,Arial,58,&H00FFFFFF,&H000000FF,&H00000000,&H80000000,0,0,0,0,100,100,0,0,1,2,1,2,20,20,20,1
            Style: TopNote,Arial,44,&H0000FFFF,&H000000FF,&H00000000,&H40000000,-1,0,0,0,100,100,0,0,3,1,0,8,20,20,20,1

            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Dialogue: 0,0:00:01.00,0:00:04.50,Default,,0,0,0,,普通对话\N{\b1\i1\c&H00FF00&}绿色粗斜体{\r}回到默认
            Dialogue: 1,0:00:02.00,0:00:05.00,TopNote,,0,0,0,,{\pos(960,180)}顶部屏幕注记\h空格
            Dialogue: 0,0:00:03.00,0:00:06.00,Default,,0,0,0,,{\p1}m 0 0 l 1920 0 1920 1080 0 1080{\p0}
            Dialogue: 0,0:00:06.00,0:00:09.00,Default,,0,0,0,,{\an7\u1\s1\fs84}左上大字
        """.trimIndent()

        val parser = AssSubtitleDocumentParser()
        val events = parser.parseText(assScript)

        // 第 3 条纯 \p1 矢量绘图事件必须被完全过滤，最终应剩 3 条有效文本事件
        assertEquals(3, events.size)

        // 事件 1：多段内联样式 + \N 换行 + \r 复原
        val ev1 = events[0]
        assertEquals(1_000_000L, ev1.startTimeUs)
        assertEquals(4_500_000L, ev1.endTimeUs)
        assertEquals(2, ev1.cue.alignment)
        assertNull(ev1.cue.posXFraction)
        assertEquals("普通对话\n绿色粗斜体回到默认", ev1.cue.plainText)
        assertEquals(3, ev1.cue.spans.size)

        val greenSpan = ev1.cue.spans[1]
        assertEquals("绿色粗斜体", greenSpan.text)
        assertTrue(greenSpan.bold)
        assertTrue(greenSpan.italic)
        assertEquals(0xFF00FF00.toInt(), greenSpan.primaryColorArgb)

        val resetSpan = ev1.cue.spans[2]
        assertEquals("回到默认", resetSpan.text)
        assertFalse(resetSpan.bold)
        assertFalse(resetSpan.italic)
        assertEquals(0xFFFFFFFF.toInt(), resetSpan.primaryColorArgb)

        // 事件 2：TopNote 样式（黄色 &H0000FFFF -> ARGB 0xFFFFFF00）、BorderStyle=3 底盒、精确 \pos(960,180) 与 \h 不间断空格
        val ev2 = events[1]
        assertEquals(8, ev2.cue.alignment)
        assertEquals(1, ev2.cue.layer)
        assertNotNull(ev2.cue.posXFraction)
        assertNotNull(ev2.cue.posYFraction)
        assertEquals(0.5f, ev2.cue.posXFraction!!, 0.005f)
        assertEquals(180f / 1080f, ev2.cue.posYFraction!!, 0.005f)
        assertNotNull("BorderStyle=3 应生成背景盒颜色", ev2.cue.boxBackgroundArgb)
        assertEquals(0xFFFFFF00.toInt(), ev2.cue.spans.first().primaryColorArgb)
        assertTrue(ev2.cue.spans.first().bold)
        assertEquals("顶部屏幕注记\u00A0空格", ev2.cue.plainText)

        // 事件 3：\an7 + \u1 + \s1 + \fs84 放大字号
        val ev3 = events[2]
        assertEquals(7, ev3.cue.alignment)
        assertTrue(ev3.cue.spans.first().underline)
        assertTrue(ev3.cue.spans.first().strikethrough)
        assertTrue(ev3.cue.spans.first().fontScale > 1.2f)
    }

    @Test
    fun `AssSubtitleDocumentParser supports Matroska embedded S_TEXT_ASS initializationData packets`() {
        val formatBytes = "Format: Start, End, ReadOrder, Layer, Style, Name, MarginL, MarginR, MarginV, Effect, Text"
            .toByteArray(StandardCharsets.UTF_8)
        val headerBytes = """
            [Script Info]
            PlayResX: 1280
            PlayResY: 720
            [V4+ Styles]
            Format: Name, Fontname, Fontsize, PrimaryColour, Bold, Alignment
            Style: OP,Arial,40,&H00FF8800,1,8
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)

        val parser = AssSubtitleDocumentParser(listOf(formatBytes, headerBytes))
        val packet = "Dialogue: 0:00:00:00,0:00:03:25,0,0,OP,,0,0,0,,{\\fad(200,200)}片头歌词"
            .toByteArray(StandardCharsets.UTF_8)

        val events = parser.parseBytes(packet)
        assertEquals(1, events.size)
        val ev = events.single()
        assertEquals(0L, ev.startTimeUs)
        assertEquals(3_250_000L, ev.endTimeUs)
        assertEquals(8, ev.cue.alignment)
        assertEquals("片头歌词", ev.cue.plainText)
        assertEquals(0xFF0088FF.toInt(), ev.cue.spans.single().primaryColorArgb)
        assertTrue(ev.cue.spans.single().bold)
    }

    @Test
    fun `AssSubtitleDocumentParser resets static invisible fill flag on backslash r tag`() {
        val script = """
            [Script Info]
            PlayResX: 1920
            PlayResY: 1080

            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Dialogue: 0,0:00:01.00,0:00:04.00,Default,,0,0,0,,{\1a&HFF&}光晕隐藏部分{\r}恢复可见文本
        """.trimIndent()

        val events = AssSubtitleDocumentParser().parseText(script)
        assertEquals(1, events.size)
        assertEquals("恢复可见文本", events.single().cue.plainText)
    }

    @Test
    fun `AssSubtitleDocumentParser resets primary color outline color and font size on empty override tags`() {
        val script = """
            [Script Info]
            PlayResX: 1920
            PlayResY: 1080

            [V4+ Styles]
            Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
            Style: Default,Arial,58,&H00FFFFFF,&H000000FF,&H00112233,&H80000000,0,0,0,0,100,100,0,0,1,2,1,2,20,20,20,1

            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Dialogue: 0,0:00:01.00,0:00:04.00,Default,,0,0,0,,默认{\c&H0000FF&\3c&HFF0000&\fs84}红大{\c\3c\fs}归位{\1c&H00FF00&}绿{\1c}回白
        """.trimIndent()

        val events = AssSubtitleDocumentParser().parseText(script)
        assertEquals(1, events.size)
        val spans = events.single().cue.spans
        assertEquals(5, spans.size)

        val baseSpan = spans[0]
        assertEquals("默认", baseSpan.text)
        assertEquals(0xFFFFFFFF.toInt(), baseSpan.primaryColorArgb)
        assertEquals(0xFF332211.toInt(), baseSpan.outlineColorArgb)

        val styledSpan = spans[1]
        assertEquals("红大", styledSpan.text)
        assertEquals(0xFFFF0000.toInt(), styledSpan.primaryColorArgb)
        assertEquals(0xFF0000FF.toInt(), styledSpan.outlineColorArgb)
        assertTrue(styledSpan.fontScale > baseSpan.fontScale)

        val resetSpan = spans[2]
        assertEquals("归位", resetSpan.text)
        assertEquals(baseSpan.primaryColorArgb, resetSpan.primaryColorArgb)
        assertEquals(baseSpan.outlineColorArgb, resetSpan.outlineColorArgb)
        assertEquals(baseSpan.fontScale, resetSpan.fontScale, 1e-4f)

        val greenSpan = spans[3]
        assertEquals("绿", greenSpan.text)
        assertEquals(0xFF00FF00.toInt(), greenSpan.primaryColorArgb)

        val resetPrimarySpan = spans[4]
        assertEquals("回白", resetPrimarySpan.text)
        assertEquals(baseSpan.primaryColorArgb, resetPrimarySpan.primaryColorArgb)
    }

    @OptIn(UnstableApi::class)
    @Test
    fun `EnhancedAssSubtitleParser sweep-line slices overlapping cues in layer order and supports OutputOptions and reset`() {
        val script = """
            [Script Info]
            PlayResX: 1920
            PlayResY: 1080

            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Dialogue: 0,0:00:01.00,0:00:04.00,Default,,0,0,0,,Line A
            Dialogue: 1,0:00:02.00,0:00:05.00,Default,,0,0,0,,Line B
            Dialogue: 0,0:00:04.00,0:00:06.00,Default,,0,0,0,,Line C
            Dialogue: 2,0:00:08.00,0:00:09.00,Default,,0,0,0,,Line D
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)

        val parser = EnhancedAssSubtitleParser()
        val allSlices = mutableListOf<CuesWithTiming>()
        parser.parse(script, 0, script.size, SubtitleParser.OutputOptions.allCues()) {
            allSlices += it
        }

        // 期望精确切分为 5 个非重叠区间，并跳过 [6s, 8s) 空窗：
        // [1s,2s): L0 | [2s,4s): L0,L1 | [4s,5s): L0,L1 | [5s,6s): L0 | [8s,9s): L2
        assertEquals(5, allSlices.size)
        assertEquals(1_000_000L, allSlices[0].startTimeUs)
        assertEquals(1_000_000L, allSlices[0].durationUs)
        assertEquals(listOf(0), allSlices[0].cues.map { it.zIndex })

        assertEquals(2_000_000L, allSlices[1].startTimeUs)
        assertEquals(2_000_000L, allSlices[1].durationUs)
        assertEquals(listOf(0, 1), allSlices[1].cues.map { it.zIndex })

        assertEquals(4_000_000L, allSlices[2].startTimeUs)
        assertEquals(1_000_000L, allSlices[2].durationUs)
        assertEquals(listOf(0, 1), allSlices[2].cues.map { it.zIndex })

        assertEquals(5_000_000L, allSlices[3].startTimeUs)
        assertEquals(1_000_000L, allSlices[3].durationUs)
        assertEquals(listOf(0), allSlices[3].cues.map { it.zIndex })

        assertEquals(8_000_000L, allSlices[4].startTimeUs)
        assertEquals(1_000_000L, allSlices[4].durationUs)
        assertEquals(listOf(2), allSlices[4].cues.map { it.zIndex })

        // 验证 startTimeUs = 3s 切分与 cuesAfterThenRemainingCuesBefore 顺序
        val splitOrdered = mutableListOf<CuesWithTiming>()
        parser.parse(
            script,
            0,
            script.size,
            SubtitleParser.OutputOptions.cuesAfterThenRemainingCuesBefore(3_000_000L)
        ) {
            splitOrdered += it
        }
        assertEquals(6, splitOrdered.size)
        assertEquals(3_000_000L, splitOrdered[0].startTimeUs)
        assertEquals(1_000_000L, splitOrdered[0].durationUs)
        assertEquals(1_000_000L, splitOrdered[4].startTimeUs)
        assertEquals(2_000_000L, splitOrdered[5].startTimeUs)
        assertEquals(1_000_000L, splitOrdered[5].durationUs)

        // 验证 onlyCuesAfter(3s) 仅输出 >= 3s 片段
        val onlyAfter = mutableListOf<CuesWithTiming>()
        parser.parse(script, 0, script.size, SubtitleParser.OutputOptions.onlyCuesAfter(3_000_000L)) {
            onlyAfter += it
        }
        assertEquals(4, onlyAfter.size)
        assertTrue(onlyAfter.all { it.startTimeUs >= 3_000_000L })

        // 验证 reset() 后重用解析器与单事件快路径
        parser.reset()
        val singleEventScript = """
            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Dialogue: 3,0:00:10.00,0:00:12.50,Default,,0,0,0,,Single Line
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)
        val singleSlices = mutableListOf<CuesWithTiming>()
        parser.parse(singleEventScript, 0, singleEventScript.size, SubtitleParser.OutputOptions.allCues()) {
            singleSlices += it
        }
        assertEquals(1, singleSlices.size)
        assertEquals(10_000_000L, singleSlices[0].startTimeUs)
        assertEquals(2_500_000L, singleSlices[0].durationUs)
        assertEquals(listOf(3), singleSlices[0].cues.map { it.zIndex })
    }

    @OptIn(UnstableApi::class)
    @Test
    fun `EnhancedAssSubtitleParser handles 2500 overlapping events via sweep-line without O(N^2) slowdown`() {
        val sb = StringBuilder(200_000)
        sb.append("[Script Info]\nPlayResX: 1920\nPlayResY: 1080\n[Events]\n")
        sb.append("Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n")
        for (i in 0 until 2_500) {
            val startSec = i
            val endSec = i + 3
            val sh = startSec / 3600
            val sm = (startSec % 3600) / 60
            val ss = startSec % 60
            val eh = endSec / 3600
            val em = (endSec % 3600) / 60
            val es = endSec % 60
            sb.append("Dialogue: ${i % 3},$sh:${"%02d".format(sm)}:${"%02d".format(ss)}.00,$eh:${"%02d".format(em)}:${"%02d".format(es)}.00,Default,,0,0,0,,Line #$i\n")
        }
        val bytes = sb.toString().toByteArray(StandardCharsets.UTF_8)
        val parser = EnhancedAssSubtitleParser()
        val slices = mutableListOf<CuesWithTiming>()
        parser.parse(bytes, 0, bytes.size, SubtitleParser.OutputOptions.allCues()) {
            slices += it
        }
        // i in 0..2499，endSec = i + 3 -> 覆盖 [0..2502) 每秒 1 个切片，共 2502 个非重叠切片；中段稳定同时活跃 3 条字幕
        assertEquals(2_502, slices.size)
        assertEquals(1, slices[0].cues.size)
        assertEquals(2, slices[1].cues.size)
        assertEquals(3, slices[2].cues.size)
        assertEquals(3, slices[1_250].cues.size)
        assertEquals(1, slices[2_501].cues.size)
    }

    // -------------------------------------------------------------------------
    // 3. 异步 AudioManager Binder IPC 协调器（步进缓存 + 同档跳过 + 高频合帧 + 释放恢复不丢单）
    // -------------------------------------------------------------------------

    @Test
    fun `AudioVolumeIpcCoordinator caches maxSteps once and skips Binder IPC when target step is unchanged`() {
        val maxVolumeCalls = AtomicInteger(0)
        val getVolumeCalls = AtomicInteger(0)
        val appliedSteps = CopyOnWriteArrayList<Int>()
        val currentStep = AtomicInteger(10)

        val backend = object : SystemVolumeBackend {
            override fun getStreamMaxVolume(): Int {
                maxVolumeCalls.incrementAndGet()
                return 15
            }

            override fun getStreamVolume(): Int {
                getVolumeCalls.incrementAndGet()
                return currentStep.get()
            }

            override fun setStreamVolume(step: Int) {
                appliedSteps.add(step)
                currentStep.set(step)
            }
        }

        val executor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "MediaLib-AudioIpc-Test").apply { isDaemon = true }
        }
        val coordinator = AudioVolumeIpcCoordinator(backend = backend, executorFactory = { executor })

        // 1. 后台初始化读取：缓存 maxSteps=15 与 lastAppliedSystemStep=10
        val initLatch = CountDownLatch(1)
        val initialPct = AtomicInteger(-1)
        coordinator.readSystemVolumeAsync { maxSteps, step, pct ->
            assertEquals(15, maxSteps)
            assertEquals(10, step)
            initialPct.set(pct)
            initLatch.countDown()
        }
        assertTrue(initLatch.await(3, TimeUnit.SECONDS))
        assertEquals(67, initialPct.get())
        assertEquals(15, coordinator.cachedMaxStepsOrZero())
        assertEquals(10, coordinator.lastAppliedStepOrUnset())
        assertEquals(1, maxVolumeCalls.get())
        assertEquals(1, getVolumeCalls.get())

        // 2. 在 61%..66% 之间做 1% 微调：全部映射到 systemStep=10，应 0 次触发 setStreamVolume / getStreamMaxVolume
        for (pct in 61..66) {
            val mapping = PlaybackVolumeMapper.mapPercentToSteps(pct, coordinator.cachedMaxStepsOrZero())
            assertEquals(10, mapping.systemStep)
            coordinator.enqueueTargetStep(mapping.systemStep)
        }
        val flushLatch = CountDownLatch(1)
        executor.execute { flushLatch.countDown() }
        assertTrue(flushLatch.await(3, TimeUnit.SECONDS))
        assertTrue("Expected zero Binder setStreamVolume calls for same step", appliedSteps.isEmpty())
        assertEquals(1, maxVolumeCalls.get())
        assertEquals(1, getVolumeCalls.get())

        // 3. 跨越档位到 67% -> systemStep=11，应仅执行 1 次 setStreamVolume(11)
        val crossed = PlaybackVolumeMapper.mapPercentToSteps(67, coordinator.cachedMaxStepsOrZero())
        assertEquals(11, crossed.systemStep)
        coordinator.enqueueTargetStep(crossed.systemStep)

        val flushLatch2 = CountDownLatch(1)
        executor.execute { flushLatch2.countDown() }
        assertTrue(flushLatch2.await(3, TimeUnit.SECONDS))
        assertEquals(listOf(11), appliedSteps.toList())
        assertEquals(11, coordinator.lastAppliedStepOrUnset())
        assertEquals(1, maxVolumeCalls.get())
        assertEquals(1, getVolumeCalls.get())

        coordinator.shutdownWithoutRestore()
        assertTrue(executor.awaitTermination(3, TimeUnit.SECONDS))
    }

    @Test
    fun `AudioVolumeIpcCoordinator coalesces burst volume updates to latest step on background thread`() {
        val firstWriteEntered = CountDownLatch(1)
        val allowFirstWriteFinish = CountDownLatch(1)
        val appliedSteps = CopyOnWriteArrayList<Int>()
        val workerThreadName = AtomicReference<String>("")

        val backend = object : SystemVolumeBackend {
            override fun getStreamMaxVolume(): Int = 15
            override fun getStreamVolume(): Int = 5
            override fun setStreamVolume(step: Int) {
                workerThreadName.set(Thread.currentThread().name)
                appliedSteps.add(step)
                if (appliedSteps.size == 1) {
                    firstWriteEntered.countDown()
                    allowFirstWriteFinish.await(3, TimeUnit.SECONDS)
                }
            }
        }

        val executor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "MediaLib-AudioIpc").apply { isDaemon = true }
        }
        val coordinator = AudioVolumeIpcCoordinator(backend = backend, executorFactory = { executor })

        // 发起首次写入阻塞住后台线程，模拟慢 Binder IPC
        coordinator.enqueueTargetStep(6)
        assertTrue(firstWriteEntered.await(3, TimeUnit.SECONDS))

        // 后台阻塞期间连续高频调音量 7 -> 8 -> 9 -> 10 -> 11 -> 12
        for (step in 7..12) {
            coordinator.enqueueTargetStep(step)
        }
        allowFirstWriteFinish.countDown()

        val doneLatch = CountDownLatch(1)
        executor.execute { doneLatch.countDown() }
        assertTrue(doneLatch.await(3, TimeUnit.SECONDS))

        // 必须仅执行首次的 6 与最终合帧后的 12，中间 7..11 全部跳过
        assertEquals(listOf(6, 12), appliedSteps.toList())
        assertEquals(12, coordinator.lastAppliedStepOrUnset())
        assertEquals("MediaLib-AudioIpc", workerThreadName.get())

        coordinator.shutdownWithoutRestore()
        assertTrue(executor.awaitTermination(3, TimeUnit.SECONDS))
    }

    @Test
    fun `AudioVolumeIpcCoordinator restoreVolumeAndShutdownAsync preserves final restore without blocking caller`() {
        val appliedSteps = CopyOnWriteArrayList<Int>()
        val currentStep = AtomicInteger(11)

        val backend = object : SystemVolumeBackend {
            override fun getStreamMaxVolume(): Int = 15
            override fun getStreamVolume(): Int = currentStep.get()
            override fun setStreamVolume(step: Int) {
                appliedSteps.add(step)
                currentStep.set(step)
            }
        }

        val executor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "MediaLib-AudioIpc-Shutdown").apply { isDaemon = true }
        }
        val coordinator = AudioVolumeIpcCoordinator(backend = backend, executorFactory = { executor })

        // 模拟 release() 恢复 60%（15 档四舍五入 = 9），随后立即 shutdown，最终任务绝不丢失
        coordinator.restoreVolumeAndShutdownAsync(finalPercent = 60)
        assertTrue(executor.isShutdown)
        assertTrue(executor.awaitTermination(3, TimeUnit.SECONDS))
        assertEquals(listOf(9), appliedSteps.toList())
        assertEquals(9, coordinator.lastAppliedStepOrUnset())
    }

    @Test
    fun `AudioVolumeIpcCoordinator handles cold-start percent fallback and shutdownWithoutRestore without spawning executor`() {
        val appliedSteps = CopyOnWriteArrayList<Int>()
        val backend = object : SystemVolumeBackend {
            override fun getStreamMaxVolume(): Int = 15
            override fun getStreamVolume(): Int = 10
            override fun setStreamVolume(step: Int) {
                appliedSteps.add(step)
            }
        }

        // 1. 未使用过直接 shutdownWithoutRestore，不应创建任何后台线程
        val unusedCoordinator = AudioVolumeIpcCoordinator(backend = backend)
        assertFalse(unusedCoordinator.isExecutorCreated())
        unusedCoordinator.shutdownWithoutRestore()
        assertFalse(unusedCoordinator.isExecutorCreated())
        assertTrue(appliedSteps.isEmpty())

        // 2. 冷启动 maxSteps 尚未缓存时直接调用 enqueueTargetPercent，自动解析 maxSteps 并回调精确软增益
        val executor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "MediaLib-AudioIpc-Cold").apply { isDaemon = true }
        }
        val coldCoordinator = AudioVolumeIpcCoordinator(backend = backend, executorFactory = { executor })
        val gainLatch = CountDownLatch(1)
        val resolvedGain = AtomicReference<Float>(-1f)
        coldCoordinator.enqueueTargetPercent(50) { gain ->
            resolvedGain.set(gain)
            gainLatch.countDown()
        }
        assertTrue(gainLatch.await(3, TimeUnit.SECONDS))
        val expected = PlaybackVolumeMapper.mapPercentToSteps(50, 15)
        assertEquals(15, coldCoordinator.cachedMaxStepsOrZero())
        assertEquals(listOf(expected.systemStep), appliedSteps.toList())
        assertEquals(expected.playerGain, resolvedGain.get(), 1e-4f)

        coldCoordinator.shutdownWithoutRestore()
        assertTrue(executor.awaitTermination(3, TimeUnit.SECONDS))
    }
}
