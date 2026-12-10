package com.spatialmedia.player

import android.graphics.Bitmap
import android.graphics.Typeface
import android.text.Layout
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.text.Cue
import androidx.media3.common.util.Consumer
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.text.pgs.PgsParser
import io.github.peerless2012.ass.AssTrack
import io.github.peerless2012.ass.media.AssHandler
import io.github.peerless2012.ass.media.parser.AssNoOpSubtitleParser
import io.github.peerless2012.ass.media.parser.AssSubtitleParser
import io.github.peerless2012.ass.media.type.AssRenderType
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.abs

/**
 * 富文本字幕片段模型（支持 ASS/SSA 内联样式与标准 SRT/VTT/TTML 字幕统一渲染）。
 */
data class StyledSubtitleSpan(
    val text: String,
    val primaryColorArgb: Int? = null,
    val outlineColorArgb: Int? = null,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strikethrough: Boolean = false,
    val fontScale: Float = 1f
)

/**
 * 位图字幕帧数据（支持内封与外挂 PGS / `.sup`、内封 DVD VobSub、DVB 等图形字幕）。
 * 坐标系严格对齐 Media3 `Cue` 规范：以当前视频画幅为 `[0, 1] × [0, 1]` 归一化空间。
 */
data class BitmapSubtitleCueData(
    val bitmap: Bitmap,
    val leftFraction: Float,
    val topFraction: Float,
    val widthFraction: Float,
    val heightFraction: Float? = null
)

internal data class NormalizedBitmapRect(
    val leftFraction: Float,
    val topFraction: Float,
    val widthFraction: Float,
    val heightFraction: Float?
)

/**
 * 空间渲染级字幕条（支持文本富样式字幕 `\an1`–`\an9` / `\pos(x,y)` 与 PGS/VobSub/DVB 位图字幕统一承载）。
 */
data class StyledSubtitleCue(
    val spans: List<StyledSubtitleSpan> = emptyList(),
    val alignment: Int = DEFAULT_ALIGNMENT,
    val posXFraction: Float? = null,
    val posYFraction: Float? = null,
    val boxBackgroundArgb: Int? = null,
    val layer: Int = 0,
    val plainText: String = spans.joinToString("") { it.text },
    val bitmapCue: BitmapSubtitleCueData? = null
) {
    val isBitmap: Boolean get() = bitmapCue != null

    companion object {
        const val DEFAULT_ALIGNMENT = 2 // 底部居中（\an2）
    }
}

/**
 * ASS / SSA 字符集自动探测解码器：
 * 依次识别 UTF-8 BOM → UTF-16 LE/BE BOM → 严格 UTF-8 → GB18030（彻底根治中文 ASS/SSA 乱码）。
 */
object AssTextDecoder {

    private val GB18030: Charset = runCatching { Charset.forName("GB18030") }
        .getOrElse { StandardCharsets.UTF_8 }

    fun decode(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): String {
        if (length <= 0 || offset < 0 || offset >= bytes.size) return ""
        val safeLen = length.coerceAtMost(bytes.size - offset)

        // 1. UTF-8 BOM
        if (safeLen >= 3 &&
            bytes[offset] == 0xEF.toByte() &&
            bytes[offset + 1] == 0xBB.toByte() &&
            bytes[offset + 2] == 0xBF.toByte()
        ) {
            return String(bytes, offset + 3, safeLen - 3, StandardCharsets.UTF_8)
        }
        // 2. UTF-16 LE BOM
        if (safeLen >= 2 &&
            bytes[offset] == 0xFF.toByte() &&
            bytes[offset + 1] == 0xFE.toByte()
        ) {
            return String(bytes, offset + 2, safeLen - 2, StandardCharsets.UTF_16LE)
        }
        // 3. UTF-16 BE BOM
        if (safeLen >= 2 &&
            bytes[offset] == 0xFE.toByte() &&
            bytes[offset + 1] == 0xFF.toByte()
        ) {
            return String(bytes, offset + 2, safeLen - 2, StandardCharsets.UTF_16BE)
        }

        // 4. 严格 UTF-8 校验，不合法字节流回退至 GB18030（兼容 GBK/GB2312 中文外挂 ASS）
        return try {
            val decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes, offset, safeLen)).toString()
        } catch (_: Exception) {
            String(bytes, offset, safeLen, GB18030)
        }
    }
}

internal data class AssStyleDef(
    val name: String,
    val primaryColorArgb: Int? = null,
    val outlineColorArgb: Int? = null,
    val backColorArgb: Int? = null,
    val fontSize: Float = 0f,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strikeout: Boolean = false,
    val borderStyle: Int = 1,
    val alignment: Int = 2
)

internal data class AssDialogueColumnMap(
    val layerIndex: Int,
    val startIndex: Int,
    val endIndex: Int,
    val styleIndex: Int,
    val textIndex: Int,
    val totalColumns: Int
)

internal data class ParsedAssEvent(
    val startTimeUs: Long,
    val endTimeUs: Long,
    val cue: StyledSubtitleCue
)

/**
 * 纯 Kotlin 全功能 ASS / SSA 解析核心（零 Android 依赖，供 JVM 单测与 Media3 `EnhancedAssSubtitleParser` 共用）：
 * - 完整解析 `[Script Info]`（`PlayResX` / `PlayResY`）、`[V4+ Styles]` 与旧版 `[V4 Styles]`；
 * - 兼容外挂 `.ass`/`.ssa` 整文件与 Matroska 内嵌 `S_TEXT/ASS`（`initializationData`）；
 * - 完整解析内联覆盖标签：`\b`、`\i`、`\u`、`\s`、`\c`/`\1c`、`\1a`/`\alpha`、`\fs`、`\r`/`\rStyle`、
 *   `\an1`–`\an9`、`\a1`–`\a11`、`\pos(x,y)`、`\move(...)`、`\N`/`\n`/`\h`；
 * - 自动过滤 `\p1`–`\p9` 矢量绘图指令块，绝不在屏幕上显示 `m 0 0 l 1920 0 ...` 路径乱码。
 */
internal class AssSubtitleDocumentParser(
    initializationData: List<ByteArray>? = null
) {
    private val styles = LinkedHashMap<String, AssStyleDef>()
    private var defaultDialogueMap: AssDialogueColumnMap? = null
    private var playResX: Float = 0f
    private var playResY: Float = 0f
    private val hasInitData: Boolean

    init {
        if (!initializationData.isNullOrEmpty()) {
            hasInitData = true
            val formatLine = AssTextDecoder.decode(initializationData[0]).trim()
            if (formatLine.startsWith("Format:", ignoreCase = true)) {
                defaultDialogueMap = parseDialogueFormatLine(formatLine)
            }
            if (initializationData.size >= 2) {
                val headerText = AssTextDecoder.decode(initializationData[1])
                parseHeaderLines(headerText.lineSequence().toList())
            }
        } else {
            hasInitData = false
        }
    }

    fun resetDynamicState() {
        if (!hasInitData) {
            styles.clear()
            defaultDialogueMap = null
            playResX = 0f
            playResY = 0f
        }
    }

    fun parseBytes(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): List<ParsedAssEvent> {
        val text = AssTextDecoder.decode(bytes, offset, length)
        return parseText(text)
    }

    fun parseText(text: String): List<ParsedAssEvent> {
        if (text.isBlank()) return emptyList()
        val lines = text.split("\r\n", "\n", "\r")
        if (!hasInitData) {
            parseHeaderLines(lines)
        }
        return parseEvents(lines)
    }

    private fun parseHeaderLines(lines: List<String>) {
        var section = ""
        var styleColMap: Map<String, Int>? = null
        var isLegacyV4 = false

        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith(";")) continue
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.lowercase(Locale.ROOT)
                styleColMap = null
                isLegacyV4 = section == "[v4 styles]"
                continue
            }

            when (section) {
                "[script info]" -> {
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        val key = line.substring(0, colon).trim().lowercase(Locale.ROOT)
                        val value = line.substring(colon + 1).trim()
                        when (key) {
                            "playresx" -> value.toFloatOrNull()?.takeIf { it > 0f }?.let { playResX = it }
                            "playresy" -> value.toFloatOrNull()?.takeIf { it > 0f }?.let { playResY = it }
                        }
                    }
                }

                "[v4+ styles]", "[v4 styles]" -> {
                    if (line.startsWith("Format:", ignoreCase = true)) {
                        val cols = line.substringAfter(':').split(',')
                        val map = LinkedHashMap<String, Int>()
                        cols.forEachIndexed { idx, col ->
                            map[col.trim().lowercase(Locale.ROOT)] = idx
                        }
                        styleColMap = map
                    } else if (line.startsWith("Style:", ignoreCase = true)) {
                        val map = styleColMap ?: continue
                        val parsed = parseStyleLine(
                            body = line.substringAfter(':').trim(),
                            cols = map,
                            isLegacyV4 = isLegacyV4
                        ) ?: continue
                        styles[parsed.name.lowercase(Locale.ROOT)] = parsed
                    }
                }
            }
        }
    }

    private fun parseEvents(lines: List<String>): List<ParsedAssEvent> {
        val events = mutableListOf<ParsedAssEvent>()
        var dialogueMap = defaultDialogueMap
        var inEvents = hasInitData

        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith(";")) continue
            if (line.startsWith("[") && line.endsWith("]")) {
                inEvents = line.equals("[Events]", ignoreCase = true)
                continue
            }
            if (!inEvents && !line.startsWith("Dialogue:", ignoreCase = true)) continue

            if (line.startsWith("Format:", ignoreCase = true)) {
                dialogueMap = parseDialogueFormatLine(line)
                continue
            }
            if (line.startsWith("Dialogue:", ignoreCase = true)) {
                val map = dialogueMap ?: DEFAULT_DIALOGUE_MAP
                val event = parseDialogueLine(line.substringAfter(':').trimStart(), map)
                if (event != null) {
                    events += event
                }
            }
        }
        return events
    }

    private fun parseDialogueLine(
        payload: String,
        map: AssDialogueColumnMap
    ): ParsedAssEvent? {
        val parts = payload.split(',', limit = map.totalColumns)
        if (parts.size < map.totalColumns) return null

        val startUs = parseAssTimecodeUs(parts[map.startIndex].trim()) ?: return null
        val endUs = parseAssTimecodeUs(parts[map.endIndex].trim()) ?: return null
        if (endUs <= startUs) return null

        val layer = if (map.layerIndex in parts.indices) {
            parts[map.layerIndex].trim().toIntOrNull() ?: 0
        } else {
            0
        }
        val styleName = if (map.styleIndex in parts.indices) {
            parts[map.styleIndex].trim()
        } else {
            "Default"
        }
        val rawText = parts[map.textIndex]
        if (rawText.isBlank()) return null

        val baseStyle = resolveStyle(styleName)
        val cue = parseDialogueTextToCue(
            rawText = rawText,
            baseStyle = baseStyle,
            layer = layer
        ) ?: return null

        return ParsedAssEvent(
            startTimeUs = startUs,
            endTimeUs = endUs,
            cue = cue
        )
    }

    private fun resolveStyle(name: String): AssStyleDef {
        val key = name.trim().trimStart('*').lowercase(Locale.ROOT)
        return styles[key]
            ?: styles["default"]
            ?: DEFAULT_STYLE
    }

    private fun parseDialogueTextToCue(
        rawText: String,
        baseStyle: AssStyleDef,
        layer: Int
    ): StyledSubtitleCue? {
        var alignment = baseStyle.alignment.takeIf { it in 1..9 } ?: 2
        var posX: Float? = null
        var posY: Float? = null

        var activeColor: Int? = baseStyle.primaryColorArgb
        var activeOutlineColor: Int? = baseStyle.outlineColorArgb
        var activeBold = baseStyle.bold
        var activeItalic = baseStyle.italic
        var activeUnderline = baseStyle.underline
        var activeStrike = baseStyle.strikeout
        var activeFontScale = computeRelativeFontScale(baseStyle.fontSize)
        var drawingModeLevel = 0
        var primaryFillStaticallyInvisible = false

        val spans = mutableListOf<StyledSubtitleSpan>()

        fun emitText(segment: String) {
            if (drawingModeLevel > 0 || primaryFillStaticallyInvisible || segment.isEmpty()) return
            val expanded = expandAssEscapes(segment)
            if (expanded.isEmpty()) return
            val prev = spans.lastOrNull()
            if (prev != null &&
                prev.primaryColorArgb == activeColor &&
                prev.outlineColorArgb == activeOutlineColor &&
                prev.bold == activeBold &&
                prev.italic == activeItalic &&
                prev.underline == activeUnderline &&
                prev.strikethrough == activeStrike &&
                abs(prev.fontScale - activeFontScale) < 0.02f
            ) {
                spans[spans.lastIndex] = prev.copy(text = prev.text + expanded)
            } else {
                spans += StyledSubtitleSpan(
                    text = expanded,
                    primaryColorArgb = activeColor,
                    outlineColorArgb = activeOutlineColor,
                    bold = activeBold,
                    italic = activeItalic,
                    underline = activeUnderline,
                    strikethrough = activeStrike,
                    fontScale = activeFontScale
                )
            }
        }

        var cursor = 0
        while (cursor < rawText.length) {
            val openBrace = rawText.indexOf('{', cursor)
            if (openBrace < 0) {
                emitText(rawText.substring(cursor))
                break
            }
            if (openBrace > cursor) {
                emitText(rawText.substring(cursor, openBrace))
            }
            val closeBrace = rawText.indexOf('}', openBrace + 1)
            if (closeBrace < 0) {
                // 未闭合的花括号按普通文本兜底，不丢失字幕
                emitText(rawText.substring(openBrace))
                break
            }
            val block = rawText.substring(openBrace + 1, closeBrace)
            if (block.contains('\\')) {
                val tags = splitOverrideTags(block)
                // 若同一覆写块包含 \t(...) 渐变动画（如 {\alpha&HFF&\t(0,300,\alpha&H00&)} 淡入字幕），
                // 避免套用初始全透明/极低透明覆写导致主字形消失、仅剩深黑描边；
                // 但若 \1a&HFF& 为静态全透明填充且 \t(...) 仅改描边透明度 \3a（典型闪烁光晕叠加层），
                // 则判定为纯光晕幽灵层并忽略，避免在主字幕上方叠出几十个重复不透明字母。
                val hasTransformAnim = tags.any { it.startsWith("t(", ignoreCase = true) }
                val transformRestoresPrimaryAlpha = tags.any {
                    it.startsWith("t(", ignoreCase = true) &&
                        (it.contains("\\1a", ignoreCase = true) || it.contains("\\alpha", ignoreCase = true))
                }
                for (tag in tags) {
                    when {
                        tag.startsWith("an", ignoreCase = true) && tag.length >= 3 && tag[2].isDigit() -> {
                            val num = tag.substring(2).takeWhile { it.isDigit() }.toIntOrNull()
                            if (num != null && num in 1..9) alignment = num
                        }
                        tag.startsWith("a", ignoreCase = true) &&
                            !tag.startsWith("alpha", ignoreCase = true) &&
                            tag.length >= 2 && tag[1].isDigit() -> {
                            val legacy = tag.substring(1).takeWhile { it.isDigit() }.toIntOrNull()
                            if (legacy != null) {
                                alignment = legacyAlignmentToNumpad(legacy)
                            }
                        }
                        tag.startsWith("pos(", ignoreCase = true) -> {
                            parsePointCoords(tag)?.let { (x, y) ->
                                val (fx, fy) = normalizeCoords(x, y)
                                posX = fx
                                posY = fy
                            }
                        }
                        tag.startsWith("move(", ignoreCase = true) -> {
                            parseMoveRestingCoords(tag)?.let { (x, y) ->
                                val (fx, fy) = normalizeCoords(x, y)
                                posX = fx
                                posY = fy
                            }
                        }
                        tag.startsWith("p", ignoreCase = true) &&
                            !tag.startsWith("pos", ignoreCase = true) &&
                            !tag.startsWith("pbo", ignoreCase = true) &&
                            tag.length >= 2 && tag[1].isDigit() -> {
                            drawingModeLevel = tag.substring(1).takeWhile { it.isDigit() }.toIntOrNull() ?: 0
                        }
                        tag.startsWith("r", ignoreCase = true) &&
                            !tag.startsWith("rb", ignoreCase = true) -> {
                            val resetStyleName = tag.substring(1).trim()
                            val resetStyle = if (resetStyleName.isEmpty()) baseStyle else resolveStyle(resetStyleName)
                            activeColor = resetStyle.primaryColorArgb
                            activeOutlineColor = resetStyle.outlineColorArgb
                            activeBold = resetStyle.bold
                            activeItalic = resetStyle.italic
                            activeUnderline = resetStyle.underline
                            activeStrike = resetStyle.strikeout
                            activeFontScale = computeRelativeFontScale(resetStyle.fontSize)
                            primaryFillStaticallyInvisible = false
                        }
                        tag.startsWith("b", ignoreCase = true) &&
                            !tag.startsWith("be", ignoreCase = true) &&
                            !tag.startsWith("blur", ignoreCase = true) &&
                            !tag.startsWith("bord", ignoreCase = true) &&
                            tag.length >= 2 && tag[1].isDigit() -> {
                            val v = tag.substring(1).takeWhile { it.isDigit() }.toIntOrNull() ?: 0
                            activeBold = v == 1 || v >= 600
                        }
                        tag.startsWith("i", ignoreCase = true) &&
                            !tag.startsWith("iclip", ignoreCase = true) &&
                            tag.length >= 2 && tag[1].isDigit() -> {
                            val v = tag.substring(1).takeWhile { it.isDigit() }.toIntOrNull() ?: 0
                            activeItalic = v != 0
                        }
                        tag.startsWith("u", ignoreCase = true) && tag.length >= 2 && tag[1].isDigit() -> {
                            val v = tag.substring(1).takeWhile { it.isDigit() }.toIntOrNull() ?: 0
                            activeUnderline = v != 0
                        }
                        tag.startsWith("s", ignoreCase = true) &&
                            !tag.startsWith("shad", ignoreCase = true) &&
                            tag.length >= 2 && tag[1].isDigit() -> {
                            val v = tag.substring(1).takeWhile { it.isDigit() }.toIntOrNull() ?: 0
                            activeStrike = v != 0
                        }
                        tag.startsWith("1c", ignoreCase = true) -> {
                            val arg = tag.substring(2).trim()
                            if (arg.isEmpty()) {
                                activeColor = baseStyle.primaryColorArgb
                            } else {
                                parseAssInlineColor(arg, existingArgb = activeColor)?.let { activeColor = it }
                            }
                        }
                        tag.startsWith("3c", ignoreCase = true) -> {
                            val arg = tag.substring(2).trim()
                            if (arg.isEmpty()) {
                                activeOutlineColor = baseStyle.outlineColorArgb
                            } else {
                                parseAssInlineColor(arg, existingArgb = activeOutlineColor)?.let { activeOutlineColor = it }
                            }
                        }
                        tag.startsWith("c", ignoreCase = true) &&
                            !tag.startsWith("clip", ignoreCase = true) -> {
                            val arg = tag.substring(1).trim()
                            if (arg.isEmpty()) {
                                activeColor = baseStyle.primaryColorArgb
                            } else {
                                parseAssInlineColor(arg, existingArgb = activeColor)?.let { activeColor = it }
                            }
                        }
                        tag.startsWith("1a", ignoreCase = true) ||
                            tag.startsWith("alpha", ignoreCase = true) -> {
                            val arg = if (tag.startsWith("alpha", ignoreCase = true)) {
                                tag.substring(5)
                            } else {
                                tag.substring(2)
                            }
                            parseAssAlphaOverride(arg)?.let { alphaByte ->
                                if (alphaByte <= 0x05 && !transformRestoresPrimaryAlpha) {
                                    primaryFillStaticallyInvisible = true
                                } else {
                                    primaryFillStaticallyInvisible = false
                                    if (!hasTransformAnim || alphaByte >= 0x80) {
                                        val safeAlpha = alphaByte.coerceAtLeast(0xB0)
                                        val baseRgb = (activeColor ?: 0xFFFFFFFF.toInt()) and 0x00FFFFFF
                                        activeColor = (safeAlpha shl 24) or baseRgb
                                    }
                                }
                            }
                        }
                        tag.startsWith("fs", ignoreCase = true) &&
                            !tag.startsWith("fsc", ignoreCase = true) &&
                            !tag.startsWith("fsp", ignoreCase = true) -> {
                            val arg = tag.substring(2).trim()
                            if (arg.isEmpty()) {
                                activeFontScale = computeRelativeFontScale(baseStyle.fontSize)
                            } else {
                                val rawSize = arg.toFloatOrNull()
                                if (rawSize != null && rawSize > 0f) {
                                    activeFontScale = computeRelativeFontScale(rawSize)
                                }
                            }
                        }
                    }
                }
            }
            cursor = closeBrace + 1
        }

        // 清理首尾纯空白行，保留有意义内容
        val trimmedPlain = spans.joinToString("") { it.text }.trim()
        if (trimmedPlain.isEmpty()) return null

        val boxBg = if (baseStyle.borderStyle == 3) {
            baseStyle.backColorArgb ?: baseStyle.outlineColorArgb
        } else {
            null
        }

        return StyledSubtitleCue(
            spans = spans,
            alignment = alignment,
            posXFraction = posX,
            posYFraction = posY,
            boxBackgroundArgb = boxBg,
            layer = layer,
            plainText = trimmedPlain
        )
    }

    private fun computeRelativeFontScale(fontSize: Float): Float {
        if (fontSize <= 0f) return 1f
        val referenceHeight = if (playResY > 0f) playResY else DEFAULT_REF_PLAY_RES_Y
        // 常规 1080p ASS 正文字号约 52–60px（占画面高 ~5.2%），按此归一化至 [0.68f..1.45f]
        val expectedBasePx = referenceHeight * 0.054f
        if (expectedBasePx <= 1f) return 1f
        val ratio = fontSize / expectedBasePx
        return ratio.coerceIn(0.68f, 1.45f)
    }

    private fun parseMoveRestingCoords(tag: String): Pair<Float, Float>? {
        val m = MOVE_QUAD_REGEX.find(tag)
        if (m != null) {
            val x1 = m.groupValues[1].toFloatOrNull()
            val y1 = m.groupValues[2].toFloatOrNull()
            val x2 = m.groupValues[3].toFloatOrNull()
            val y2 = m.groupValues[4].toFloatOrNull()
            if (x1 != null && y1 != null && x2 != null && y2 != null) {
                val refW = if (playResX > 0f) playResX else 1920f
                val refH = if (playResY > 0f) playResY else 1080f
                val dstOnScreen = x2 in 0f..refW && y2 in 0f..refH
                val srcOnScreen = x1 in 0f..refW && y1 in 0f..refH
                return when {
                    dstOnScreen -> x2 to y2
                    srcOnScreen -> x1 to y1
                    else -> x2 to y2
                }
            }
        }
        return parsePointCoords(tag)
    }

    private fun normalizeCoords(x: Float, y: Float): Pair<Float, Float> {
        val refW = when {
            playResX > 0f -> playResX
            x > 1280f -> 1920f
            x > 720f -> 1280f
            else -> 384f
        }
        val refH = when {
            playResY > 0f -> playResY
            y > 720f -> 1080f
            y > 400f -> 720f
            else -> 288f
        }
        return (x / refW).coerceIn(0.008f, 0.992f) to (y / refH).coerceIn(0.008f, 0.992f)
    }

    private fun splitOverrideTags(block: String): List<String> {
        val tags = mutableListOf<String>()
        var i = 0
        while (i < block.length) {
            val slash = block.indexOf('\\', i)
            if (slash < 0) break
            var next = slash + 1
            var parenDepth = 0
            while (next < block.length) {
                val ch = block[next]
                if (ch == '(') parenDepth++
                else if (ch == ')' && parenDepth > 0) parenDepth--
                else if (ch == '\\' && parenDepth == 0) break
                next++
            }
            val token = block.substring(slash + 1, next).trim()
            if (token.isNotEmpty()) {
                tags += token
            }
            i = next
        }
        return tags
    }

    companion object {
        private const val DEFAULT_REF_PLAY_RES_Y = 288f
        private val DEFAULT_STYLE = AssStyleDef(name = "Default")
        private val DEFAULT_DIALOGUE_MAP = AssDialogueColumnMap(
            layerIndex = 0,
            startIndex = 1,
            endIndex = 2,
            styleIndex = 3,
            textIndex = 9,
            totalColumns = 10
        )
        private val TIMECODE_REGEX = Regex("""(\d+):(\d{1,2}):(\d{1,2})[.:](\d{1,3})""")
        private val NUMBER_PAIR_REGEX = Regex("""\(\s*(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)""")
        private val MOVE_QUAD_REGEX = Regex(
            """\(\s*(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)"""
        )

        fun parseDialogueFormatLine(line: String): AssDialogueColumnMap? {
            val cols = line.substringAfter(':').split(',').map { it.trim().lowercase(Locale.ROOT) }
            val startIdx = cols.indexOf("start")
            val endIdx = cols.indexOf("end")
            val textIdx = cols.indexOf("text")
            if (startIdx < 0 || endIdx < 0 || textIdx < 0) return null
            return AssDialogueColumnMap(
                layerIndex = cols.indexOf("layer"),
                startIndex = startIdx,
                endIndex = endIdx,
                styleIndex = cols.indexOf("style"),
                textIndex = textIdx,
                totalColumns = cols.size
            )
        }

        fun parseAssTimecodeUs(raw: String): Long? {
            val m = TIMECODE_REGEX.find(raw) ?: return null
            val hours = m.groupValues[1].toLongOrNull() ?: return null
            val minutes = m.groupValues[2].toLongOrNull() ?: return null
            val seconds = m.groupValues[3].toLongOrNull() ?: return null
            val fracRaw = m.groupValues[4]
            val micros = when (fracRaw.length) {
                1 -> (fracRaw.toLongOrNull() ?: 0L) * 100_000L
                2 -> (fracRaw.toLongOrNull() ?: 0L) * 10_000L
                else -> (fracRaw.take(3).toLongOrNull() ?: 0L) * 1_000L
            }
            return (((hours * 60L + minutes) * 60L) + seconds) * 1_000_000L + micros
        }

        /**
         * 解析 ASS `&HAABBGGRR` / `&HBBGGRR&` 或十进制颜色为标准 Android ARGB。
         * 注意 ASS 的 alpha 字节是反转的（`00` = 完全不透明，`FF` = 完全透明）且 RGB 为小端 BGR 顺序；
         * 对无符号/有符号十进制（如旧版 SSA 中的 `-1` / `16777215`）及缺少 alpha 字节的 6 位色值均视为完全不透明。
         */
        fun parseAssStyleColor(raw: String): Int? {
            val trimmed = raw.trim().trimEnd('&')
            if (trimmed.isEmpty()) return null
            val hasExplicitAlpha: Boolean
            val value: Long = if (trimmed.startsWith("&H", ignoreCase = true)) {
                val hex = trimmed.substring(2)
                hasExplicitAlpha = hex.length > 6
                hex.toLongOrNull(16) ?: return null
            } else if (trimmed.startsWith("0x", ignoreCase = true)) {
                val hex = trimmed.substring(2)
                hasExplicitAlpha = hex.length > 6
                hex.toLongOrNull(16) ?: return null
            } else {
                val dec = trimmed.toLongOrNull() ?: return null
                // 有符号负数（如 -1 = 0xFFFFFFFF）或 <= 0xFFFFFF 的旧版 SSA 十进制色值按不透明处理
                hasExplicitAlpha = dec > 0xFFFFFFL
                dec and 0xFFFFFFFFL
            }
            val r = (value and 0xFFL).toInt()
            val g = ((value shr 8) and 0xFFL).toInt()
            val b = ((value shr 16) and 0xFFL).toInt()
            val androidAlpha = if (hasExplicitAlpha) {
                val assAlpha = ((value shr 24) and 0xFFL).toInt()
                (255 - assAlpha).coerceIn(0, 255)
            } else {
                255
            }
            return (androidAlpha shl 24) or (r shl 16) or (g shl 8) or b
        }

        private fun parseAssInlineColor(raw: String, existingArgb: Int?): Int? {
            val trimmed = raw.trim().trimEnd('&')
            if (trimmed.isEmpty()) return null
            val hex = when {
                trimmed.startsWith("&H", ignoreCase = true) -> trimmed.substring(2)
                trimmed.startsWith("H", ignoreCase = true) -> trimmed.substring(1)
                else -> trimmed
            }
            val value = hex.toLongOrNull(16) ?: return null
            val r = (value and 0xFFL).toInt()
            val g = ((value shr 8) and 0xFFL).toInt()
            val b = ((value shr 16) and 0xFFL).toInt()
            val alpha = if (hex.length > 6) {
                (255 - ((value shr 24) and 0xFFL).toInt()).coerceIn(0, 255)
            } else {
                existingArgb?.let { (it ushr 24) and 0xFF } ?: 0xFF
            }
            return (alpha shl 24) or (r shl 16) or (g shl 8) or b
        }

        private fun parseAssAlphaOverride(raw: String): Int? {
            val trimmed = raw.trim().trimEnd('&')
            val hex = when {
                trimmed.startsWith("&H", ignoreCase = true) -> trimmed.substring(2)
                trimmed.startsWith("H", ignoreCase = true) -> trimmed.substring(1)
                else -> trimmed
            }
            val assAlpha = hex.toIntOrNull(16) ?: return null
            return (255 - (assAlpha and 0xFF)).coerceIn(0, 255)
        }

        private fun parsePointCoords(tag: String): Pair<Float, Float>? {
            val m = NUMBER_PAIR_REGEX.find(tag) ?: return null
            val x = m.groupValues[1].toFloatOrNull() ?: return null
            val y = m.groupValues[2].toFloatOrNull() ?: return null
            return x to y
        }

        private fun parseStyleLine(
            body: String,
            cols: Map<String, Int>,
            isLegacyV4: Boolean
        ): AssStyleDef? {
            val parts = body.split(',')
            val nameIdx = cols["name"] ?: return null
            val name = parts.getOrNull(nameIdx)?.trim()?.takeIf { it.isNotEmpty() } ?: return null

            fun col(key: String): String? = cols[key]?.let { parts.getOrNull(it)?.trim() }

            val alignmentRaw = col("alignment")?.toIntOrNull()
            val alignment = when {
                alignmentRaw == null -> 2
                isLegacyV4 -> legacyAlignmentToNumpad(alignmentRaw)
                alignmentRaw in 1..9 -> alignmentRaw
                else -> 2
            }

            return AssStyleDef(
                name = name,
                primaryColorArgb = col("primarycolour")?.let(::parseAssStyleColor),
                outlineColorArgb = col("outlinecolour")?.let(::parseAssStyleColor),
                backColorArgb = col("backcolour")?.let(::parseAssStyleColor),
                fontSize = col("fontsize")?.toFloatOrNull() ?: 0f,
                bold = parseAssBool(col("bold")),
                italic = parseAssBool(col("italic")),
                underline = parseAssBool(col("underline")),
                strikeout = parseAssBool(col("strikeout")),
                borderStyle = col("borderstyle")?.toIntOrNull() ?: 1,
                alignment = alignment
            )
        }

        private fun parseAssBool(raw: String?): Boolean {
            val v = raw?.trim()?.toIntOrNull() ?: return false
            return v == -1 || v == 1 || v >= 600
        }

        fun legacyAlignmentToNumpad(legacy: Int): Int = when (legacy) {
            1 -> 1
            2 -> 2
            3 -> 3
            5 -> 7
            6 -> 8
            7 -> 9
            9 -> 4
            10 -> 5
            11 -> 6
            else -> 2
        }

        private fun expandAssEscapes(raw: String): String {
            if (!raw.contains('\\')) return raw
            val sb = StringBuilder(raw.length)
            var i = 0
            while (i < raw.length) {
                if (raw[i] == '\\' && i + 1 < raw.length) {
                    when (raw[i + 1]) {
                        'N', 'n' -> {
                            sb.append('\n')
                            i += 2
                            continue
                        }
                        'h' -> {
                            sb.append('\u00A0')
                            i += 2
                            continue
                        }
                    }
                }
                sb.append(raw[i])
                i++
            }
            return sb.toString()
        }
    }
}

/**
 * 将 `StyledSubtitleCue` 双向编解码到标准 Media3 `Cue`（使用全套标准 Android `Spanned` Span 与 `Cue` 几何字段），
 * 确保经由 Media3 `DefaultMediaSourceFactory` 提取期转码（`CueEncoder` / `CueDecoder`）后样式、颜色、对齐与坐标 100% 保留。
 */
@OptIn(UnstableApi::class)
object SubtitleCueMapper {

    fun toMedia3Cue(styled: StyledSubtitleCue): Cue {
        val builder = SpannableStringBuilder()
        for (span in styled.spans) {
            val start = builder.length
            builder.append(span.text)
            val end = builder.length
            if (end <= start) continue

            span.primaryColorArgb?.let { argb ->
                builder.setSpan(ForegroundColorSpan(argb), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            val styleFlags = when {
                span.bold && span.italic -> Typeface.BOLD_ITALIC
                span.bold -> Typeface.BOLD
                span.italic -> Typeface.ITALIC
                else -> Typeface.NORMAL
            }
            if (styleFlags != Typeface.NORMAL) {
                builder.setSpan(StyleSpan(styleFlags), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (span.underline) {
                builder.setSpan(UnderlineSpan(), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (span.strikethrough) {
                builder.setSpan(StrikethroughSpan(), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (abs(span.fontScale - 1f) >= 0.03f) {
                builder.setSpan(
                    RelativeSizeSpan(span.fontScale.coerceIn(0.65f, 1.5f)),
                    start,
                    end,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
        }

        val alignment = styled.alignment.coerceIn(1, 9)
        val textAlign = when (alignment) {
            1, 4, 7 -> Layout.Alignment.ALIGN_NORMAL
            3, 6, 9 -> Layout.Alignment.ALIGN_OPPOSITE
            else -> Layout.Alignment.ALIGN_CENTER
        }
        val posAnchor = when (alignment) {
            1, 4, 7 -> Cue.ANCHOR_TYPE_START
            3, 6, 9 -> Cue.ANCHOR_TYPE_END
            else -> Cue.ANCHOR_TYPE_MIDDLE
        }
        val lineAnchor = when (alignment) {
            7, 8, 9 -> Cue.ANCHOR_TYPE_START
            4, 5, 6 -> Cue.ANCHOR_TYPE_MIDDLE
            else -> Cue.ANCHOR_TYPE_END
        }

        val cueBuilder = Cue.Builder()
            .setText(builder)
            .setTextAlignment(textAlign)
            .setPositionAnchor(posAnchor)
            .setLineAnchor(lineAnchor)
            .setZIndex(styled.layer)

        if (styled.posXFraction != null && styled.posYFraction != null) {
            cueBuilder
                .setPosition(styled.posXFraction.coerceIn(0f, 1f))
                .setLine(styled.posYFraction.coerceIn(0f, 1f), Cue.LINE_TYPE_FRACTION)
                .setSize(EXPLICIT_POSITION_CUE_SIZE)
        } else {
            // 非显式定位的常规 9 宫格 ASS 字幕保持 position/line = DIMEN_UNSET，
            // 避免中轴附近（如 (0.50, 0.02) / (0.50, 0.98)）的显式 \pos/\move 与默认位置混淆
            cueBuilder
                .setPosition(Cue.DIMEN_UNSET)
                .setLine(Cue.DIMEN_UNSET, Cue.TYPE_UNSET)
        }

        styled.boxBackgroundArgb?.let { bg ->
            cueBuilder.setWindowColor(bg)
        }

        return cueBuilder.build()
    }

    private const val EXPLICIT_POSITION_CUE_SIZE = 1f

    fun fromMedia3Cues(cues: List<Cue>): List<StyledSubtitleCue> {
        if (cues.isEmpty()) return emptyList()
        return cues.mapNotNull { cue -> fromMedia3Cue(cue) }
            .sortedBy { it.layer }
    }

    fun fromMedia3Cue(cue: Cue): StyledSubtitleCue? {
        val bmp = cue.bitmap
        if (bmp != null && !bmp.isRecycled && bmp.width > 0 && bmp.height > 0) {
            val rect = resolveBitmapCueGeometry(
                bitmapWidth = bmp.width,
                bitmapHeight = bmp.height,
                position = cue.position,
                positionAnchor = cue.positionAnchor,
                line = cue.line,
                lineType = cue.lineType,
                lineAnchor = cue.lineAnchor,
                size = cue.size,
                cueBitmapHeight = cue.bitmapHeight
            )
            return StyledSubtitleCue(
                spans = emptyList(),
                alignment = 7,
                posXFraction = rect.leftFraction,
                posYFraction = rect.topFraction,
                layer = cue.zIndex,
                plainText = "",
                bitmapCue = BitmapSubtitleCueData(
                    bitmap = bmp,
                    leftFraction = rect.leftFraction,
                    topFraction = rect.topFraction,
                    widthFraction = rect.widthFraction,
                    heightFraction = rect.heightFraction
                )
            )
        }

        val rawSeq = cue.text ?: return null
        val plain = rawSeq.toString().trim()
        if (plain.isEmpty()) return null

        val spans = extractStyledSpans(rawSeq)
        if (spans.isEmpty()) return null

        val alignment = resolveNumpadAlignment(cue)
        val hasMarkedExplicitPos = cue.size == EXPLICIT_POSITION_CUE_SIZE &&
            cue.position != Cue.DIMEN_UNSET &&
            cue.line != Cue.DIMEN_UNSET &&
            cue.lineType == Cue.LINE_TYPE_FRACTION
        val hasExplicitPos = hasMarkedExplicitPos || isExplicitPosition(cue, alignment)
        val posX = if (hasExplicitPos && cue.position != Cue.DIMEN_UNSET) {
            cue.position.coerceIn(0.008f, 0.992f)
        } else {
            null
        }
        val posY = if (hasExplicitPos && cue.line != Cue.DIMEN_UNSET && cue.lineType == Cue.LINE_TYPE_FRACTION) {
            cue.line.coerceIn(0.008f, 0.992f)
        } else {
            null
        }

        return StyledSubtitleCue(
            spans = spans,
            alignment = alignment,
            posXFraction = posX,
            posYFraction = posY,
            boxBackgroundArgb = if (cue.windowColorSet) cue.windowColor else null,
            layer = cue.zIndex,
            plainText = plain
        )
    }

    /**
     * 将 Media3 位图 `Cue` 的位置/锚点/宽高字段归一化为视频画幅内的 `[0, 1]` 左上角矩形。
     * 纯 Kotlin 实现，便于 JVM 单测完整覆盖 PGS / VobSub / DVB 各类锚点与缺省值。
     */
    internal fun resolveBitmapCueGeometry(
        bitmapWidth: Int,
        bitmapHeight: Int,
        position: Float,
        positionAnchor: Int,
        line: Float,
        lineType: Int,
        lineAnchor: Int,
        size: Float,
        cueBitmapHeight: Float
    ): NormalizedBitmapRect {
        val safeBmpW = bitmapWidth.coerceAtLeast(1)
        val safeBmpH = bitmapHeight.coerceAtLeast(1)

        val widthFrac = if (size != Cue.DIMEN_UNSET && size > 0f && size.isFinite()) {
            size.coerceIn(0.01f, 1f)
        } else {
            0.70f
        }
        val heightFrac = if (cueBitmapHeight != Cue.DIMEN_UNSET && cueBitmapHeight > 0f && cueBitmapHeight.isFinite()) {
            cueBitmapHeight.coerceIn(0.01f, 1f)
        } else {
            null
        }
        // 当 Media3 未指定 bitmapHeight（DIMEN_UNSET）时，按位图自身纵横比估算用于锚点与边界夹紧的高度
        val estHeightForAnchor = heightFrac
            ?: (widthFrac * (safeBmpH.toFloat() / safeBmpW.toFloat())).coerceIn(0.02f, 0.50f)

        val rawPos = if (position != Cue.DIMEN_UNSET && position.isFinite()) position else 0.5f
        val rawLeft = when (positionAnchor) {
            Cue.ANCHOR_TYPE_START -> rawPos
            Cue.ANCHOR_TYPE_END -> rawPos - widthFrac
            else -> rawPos - (widthFrac / 2f)
        }
        val leftFrac = rawLeft.coerceIn(0f, (1f - widthFrac).coerceAtLeast(0f))

        val rawLine = if (line != Cue.DIMEN_UNSET && line.isFinite() && lineType == Cue.LINE_TYPE_FRACTION) {
            line
        } else {
            (0.92f - estHeightForAnchor).coerceAtLeast(0f)
        }
        val rawTop = when (lineAnchor) {
            Cue.ANCHOR_TYPE_START -> rawLine
            Cue.ANCHOR_TYPE_END -> rawLine - estHeightForAnchor
            Cue.ANCHOR_TYPE_MIDDLE -> rawLine - (estHeightForAnchor / 2f)
            else -> rawLine
        }
        val topFrac = rawTop.coerceIn(0f, (1f - estHeightForAnchor).coerceAtLeast(0f))

        return NormalizedBitmapRect(
            leftFraction = leftFrac,
            topFraction = topFrac,
            widthFraction = widthFrac,
            heightFraction = heightFrac
        )
    }

    private fun extractStyledSpans(seq: CharSequence): List<StyledSubtitleSpan> {
        if (seq !is Spanned) {
            val cleaned = seq.toString().trim()
            return if (cleaned.isEmpty()) emptyList() else listOf(StyledSubtitleSpan(text = cleaned))
        }
        val totalLen = seq.length
        if (totalLen == 0) return emptyList()

        // 收集所有 Span 边界切片，确保嵌套 Span（如同时加粗+变色+缩放）精准合成
        val boundaries = sortedSetOf(0, totalLen)
        val allSpans = seq.getSpans(0, totalLen, Any::class.java)
        for (sp in allSpans) {
            val s = seq.getSpanStart(sp).coerceIn(0, totalLen)
            val e = seq.getSpanEnd(sp).coerceIn(0, totalLen)
            if (e > s) {
                boundaries += s
                boundaries += e
            }
        }
        val pts = boundaries.toList()
        val result = mutableListOf<StyledSubtitleSpan>()
        for (i in 0 until pts.size - 1) {
            val start = pts[i]
            val end = pts[i + 1]
            if (end <= start) continue
            val chunk = seq.subSequence(start, end).toString()
            if (chunk.isEmpty()) continue

            var color: Int? = null
            var bold = false
            var italic = false
            var underline = false
            var strike = false
            var fontScale = 1f

            val active = seq.getSpans(start, end, Any::class.java)
            for (sp in active) {
                val spStart = seq.getSpanStart(sp)
                val spEnd = seq.getSpanEnd(sp)
                if (spStart > start || spEnd < end) continue
                when (sp) {
                    is ForegroundColorSpan -> {
                        val rawColor = sp.foregroundColor
                        // 某些 SRT/VTT/TTML 封装会输出 alpha == 0 的 24 位 RGB（0x00RRGGBB），自动补齐不透明通道
                        color = if ((rawColor ushr 24) == 0) (rawColor or 0xFF000000.toInt()) else rawColor
                    }
                    is StyleSpan -> {
                        if (sp.style == Typeface.BOLD || sp.style == Typeface.BOLD_ITALIC) bold = true
                        if (sp.style == Typeface.ITALIC || sp.style == Typeface.BOLD_ITALIC) italic = true
                    }
                    is UnderlineSpan -> underline = true
                    is StrikethroughSpan -> strike = true
                    is RelativeSizeSpan -> fontScale = (fontScale * sp.sizeChange).coerceIn(0.65f, 1.5f)
                }
            }
            result += StyledSubtitleSpan(
                text = chunk,
                primaryColorArgb = color,
                bold = bold,
                italic = italic,
                underline = underline,
                strikethrough = strike,
                fontScale = fontScale
            )
        }
        return result
    }

    private fun resolveNumpadAlignment(cue: Cue): Int {
        val hCol = when {
            cue.positionAnchor == Cue.ANCHOR_TYPE_START -> 0
            cue.positionAnchor == Cue.ANCHOR_TYPE_END -> 2
            cue.textAlignment == Layout.Alignment.ALIGN_NORMAL -> 0
            cue.textAlignment == Layout.Alignment.ALIGN_OPPOSITE -> 2
            else -> 1
        }
        val vRow = when {
            cue.lineAnchor == Cue.ANCHOR_TYPE_START -> 2 // top: 7, 8, 9
            cue.lineAnchor == Cue.ANCHOR_TYPE_MIDDLE -> 1 // middle: 4, 5, 6
            cue.lineAnchor == Cue.ANCHOR_TYPE_END -> 0 // bottom: 1, 2, 3
            cue.line != Cue.DIMEN_UNSET && cue.lineType == Cue.LINE_TYPE_FRACTION && cue.line < 0.25f -> 2
            cue.line != Cue.DIMEN_UNSET && cue.lineType == Cue.LINE_TYPE_FRACTION && cue.line < 0.65f -> 1
            else -> 0
        }
        return (vRow * 3) + hCol + 1
    }

    private fun isExplicitPosition(cue: Cue, alignment: Int): Boolean {
        if (cue.position == Cue.DIMEN_UNSET || cue.line == Cue.DIMEN_UNSET) return false
        if (cue.lineType != Cue.LINE_TYPE_FRACTION) return false
        val defaultPos = when (alignment) {
            1, 4, 7 -> 0.05f
            3, 6, 9 -> 0.95f
            else -> 0.50f
        }
        val defaultLine = when (alignment) {
            7, 8, 9 -> 0.05f
            4, 5, 6 -> 0.50f
            else -> 0.95f
        }
        return abs(cue.position - defaultPos) > 0.06f || abs(cue.line - defaultLine) > 0.06f
    }
}

/**
 * Media3 1.9.0 增强型 ASS/SSA 解析器，替换默认 `SsaParser`：
 * - 自动支持 UTF-8 / UTF-16 / GB18030 中文 ASS；
 * - 完整保留内联颜色/加粗/斜体/下划线/删除线/字号缩放/9 宫格对齐/精确坐标；
 * - 自动过滤 `\p1` 矢量绘图块；
 * - 正确切分重叠时间轴并发射 `CuesWithTiming`。
 */
@OptIn(UnstableApi::class)
class EnhancedAssSubtitleParser(
    initializationData: List<ByteArray>? = null
) : SubtitleParser {

    private class PreparedAssEvent(
        val startTimeUs: Long,
        val endTimeUs: Long,
        val layer: Int,
        val order: Int,
        val media3Cue: Cue
    )

    private val docParser = AssSubtitleDocumentParser(initializationData)

    override fun getCueReplacementBehavior(): Int = Format.CUE_REPLACEMENT_BEHAVIOR_MERGE

    override fun reset() {
        docParser.resetDynamicState()
    }

    override fun parse(
        data: ByteArray,
        offset: Int,
        length: Int,
        outputOptions: SubtitleParser.OutputOptions,
        output: Consumer<CuesWithTiming>
    ) {
        val events = docParser.parseBytes(data, offset, length)
        if (events.isEmpty()) return

        val beforeStartSlices = if (outputOptions.startTimeUs != C.TIME_UNSET && outputOptions.outputAllCues) {
            mutableListOf<CuesWithTiming>()
        } else {
            null
        }

        fun emitSlice(activeCues: List<Cue>, sliceStart: Long, sliceEnd: Long) {
            if (sliceEnd <= sliceStart || activeCues.isEmpty()) return
            val startFilter = outputOptions.startTimeUs
            if (startFilter == C.TIME_UNSET || sliceStart >= startFilter) {
                output.accept(CuesWithTiming(activeCues, sliceStart, sliceEnd - sliceStart))
            } else if (sliceEnd > startFilter) {
                output.accept(CuesWithTiming(activeCues, startFilter, sliceEnd - startFilter))
                beforeStartSlices?.add(CuesWithTiming(activeCues, sliceStart, startFilter - sliceStart))
            } else {
                beforeStartSlices?.add(CuesWithTiming(activeCues, sliceStart, sliceEnd - sliceStart))
            }
        }

        // 单条事件快路径（Matroska 内封 S_TEXT/ASS 逐包解码零排序开销）
        if (events.size == 1) {
            val single = events[0]
            if (single.endTimeUs > single.startTimeUs) {
                emitSlice(
                    activeCues = listOf(SubtitleCueMapper.toMedia3Cue(single.cue)),
                    sliceStart = single.startTimeUs,
                    sliceEnd = single.endTimeUs
                )
            }
            beforeStartSlices?.forEach { output.accept(it) }
            return
        }

        // 1. 每条事件仅转换一次 Media3 Cue（消除重叠切片中的重复 Spannable/Cue 构建）
        val n = events.size
        val prepared = ArrayList<PreparedAssEvent>(n)
        for (i in 0 until n) {
            val ev = events[i]
            prepared.add(
                PreparedAssEvent(
                    startTimeUs = ev.startTimeUs,
                    endTimeUs = ev.endTimeUs,
                    layer = ev.cue.layer,
                    order = i,
                    media3Cue = SubtitleCueMapper.toMedia3Cue(ev.cue)
                )
            )
        }

        // 2. O(N log N + active) 扫描线：按起止时间戳推进活跃事件集，避免 O(N^2) 全表扫描
        val byStart = ArrayList(prepared).apply { sortBy { it.startTimeUs } }
        val byEnd = ArrayList(prepared).apply { sortBy { it.endTimeUs } }
        val activeSet = LinkedHashSet<PreparedAssEvent>()
        val activeSortComparator = Comparator<PreparedAssEvent> { a, b ->
            val layerCmp = a.layer.compareTo(b.layer)
            if (layerCmp != 0) layerCmp else a.order.compareTo(b.order)
        }

        var startIdx = 0
        var endIdx = 0
        var prevTime = C.TIME_UNSET

        while (startIdx < n || endIdx < n) {
            val t = when {
                startIdx < n && endIdx < n -> minOf(byStart[startIdx].startTimeUs, byEnd[endIdx].endTimeUs)
                startIdx < n -> byStart[startIdx].startTimeUs
                else -> byEnd[endIdx].endTimeUs
            }

            if (prevTime != C.TIME_UNSET && t > prevTime && activeSet.isNotEmpty()) {
                val activeCues: List<Cue> = if (activeSet.size == 1) {
                    listOf(activeSet.first().media3Cue)
                } else {
                    val ordered = ArrayList<PreparedAssEvent>(activeSet)
                    ordered.sortWith(activeSortComparator)
                    val cues = ArrayList<Cue>(ordered.size)
                    for (j in 0 until ordered.size) {
                        cues.add(ordered[j].media3Cue)
                    }
                    cues
                }
                emitSlice(activeCues, prevTime, t)
            }

            while (endIdx < n && byEnd[endIdx].endTimeUs == t) {
                activeSet.remove(byEnd[endIdx])
                endIdx++
            }
            while (startIdx < n && byStart[startIdx].startTimeUs == t) {
                activeSet.add(byStart[startIdx])
                startIdx++
            }
            prevTime = t
        }

        beforeStartSlices?.forEach { output.accept(it) }
    }
}

/**
 * 独立蓝光 `.sup`（HDMV PGS）文件帧解包器（纯 Kotlin，零 Android 依赖）：
 * - `.sup` 外挂文件每个段前带有 10 字节头：`"PG"(2B) + PTS(4B, 90kHz) + DTS(4B, 90kHz)`，
 *   随后才是 Media3 `PgsParser` 可直接消费的 `[segmentType:1B][segmentLength:2B][payload]`；
 * - 按 `0x80`（End of Display Set）聚合成完整的 Display Set，同时保留最近一次出现的调色板段（`0x14` PDS），
 *   以兼容 Normal Case 复用调色板的增量 Display Set。
 */
internal data class SupDisplaySet(
    val ptsUs: Long,
    val rawPgsPayload: ByteArray
)

internal object SupFileDemuxer {
    private const val MAGIC_P: Byte = 0x50 // 'P'
    private const val MAGIC_G: Byte = 0x47 // 'G'
    private const val HEADER_SIZE = 13     // "PG"(2) + PTS(4) + DTS(4) + type(1) + size(2)
    private const val SEG_PDS = 0x14
    private const val SEG_ODS = 0x15
    private const val SEG_END = 0x80

    fun isSupContainer(data: ByteArray, offset: Int, length: Int): Boolean {
        if (length < HEADER_SIZE || offset < 0 || offset + length > data.size) return false
        return data[offset] == MAGIC_P && data[offset + 1] == MAGIC_G
    }

    fun extractDisplaySets(data: ByteArray, offset: Int, length: Int): List<SupDisplaySet> {
        if (!isSupContainer(data, offset, length)) return emptyList()
        val endLimit = offset + length
        var pos = offset

        val result = mutableListOf<SupDisplaySet>()
        val currentSet = ByteArrayOutputStream()
        var currentPtsUs = C.TIME_UNSET
        var currentHasPds = false
        var currentHasOds = false
        var lastPdsSegment: ByteArray? = null

        fun flushDisplaySet() {
            if (currentSet.size() == 0 || currentPtsUs == C.TIME_UNSET) {
                currentSet.reset()
                currentPtsUs = C.TIME_UNSET
                currentHasPds = false
                currentHasOds = false
                return
            }
            val payload = if (currentHasOds && !currentHasPds && lastPdsSegment != null) {
                // 某些 Normal Case Display Set 省略调色板段（沿用上一帧调色板）；
                // 因 Media3 PgsParser 每次 parse() 都会 reset 调色板，此处自动补回最近调色板段。
                val combined = ByteArrayOutputStream(lastPdsSegment!!.size + currentSet.size())
                combined.write(lastPdsSegment!!)
                combined.write(currentSet.toByteArray())
                combined.toByteArray()
            } else {
                currentSet.toByteArray()
            }
            result += SupDisplaySet(ptsUs = currentPtsUs, rawPgsPayload = payload)
            currentSet.reset()
            currentPtsUs = C.TIME_UNSET
            currentHasPds = false
            currentHasOds = false
        }

        while (pos + HEADER_SIZE <= endLimit) {
            if (data[pos] != MAGIC_P || data[pos + 1] != MAGIC_G) {
                // 尝试向前同步至下一个 "PG" 头，容忍尾部轻微脏字节
                pos++
                continue
            }
            val pts90k = readUnsignedInt32BE(data, pos + 2)
            val segType = data[pos + 10].toInt() and 0xFF
            val segLen = readUnsignedInt16BE(data, pos + 11)
            val payloadStart = pos + HEADER_SIZE
            val nextPos = payloadStart + segLen
            if (nextPos > endLimit) break

            val ptsUs = (pts90k * 1_000L) / 90L
            if (currentPtsUs == C.TIME_UNSET) {
                currentPtsUs = ptsUs
            }

            // 写入剥离 "PG"+PTS+DTS 后的标准 PGS 段：[type:1][len:2][payload:segLen]
            val segFrameSize = 3 + segLen
            currentSet.write(data, pos + 10, segFrameSize)

            when (segType) {
                SEG_PDS -> {
                    currentHasPds = true
                    lastPdsSegment = data.copyOfRange(pos + 10, nextPos)
                }
                SEG_ODS -> {
                    currentHasOds = true
                }
                SEG_END -> {
                    flushDisplaySet()
                }
            }
            pos = nextPos
        }

        if (currentSet.size() > 0 && currentPtsUs != C.TIME_UNSET) {
            flushDisplaySet()
        }
        return result
    }

    private fun readUnsignedInt32BE(buf: ByteArray, index: Int): Long {
        val b0 = (buf[index].toLong() and 0xFFL) shl 24
        val b1 = (buf[index + 1].toLong() and 0xFFL) shl 16
        val b2 = (buf[index + 2].toLong() and 0xFFL) shl 8
        val b3 = buf[index + 3].toLong() and 0xFFL
        return b0 or b1 or b2 or b3
    }

    private fun readUnsignedInt16BE(buf: ByteArray, index: Int): Int {
        val b0 = (buf[index].toInt() and 0xFF) shl 8
        val b1 = buf[index + 1].toInt() and 0xFF
        return b0 or b1
    }
}

/**
 * 兼容「MKV/TS 内封 PGS 流」与「外挂 `.sup` 蓝光位图字幕文件」的统一 PGS 解析器：
 * - 内封流（无 `"PG"` 头部）：零开销直通 Media3 原生 [PgsParser]；
 * - 外挂 `.sup` 文件（带 `"PG"` + 90kHz PTS/DTS 头部）：由 [SupFileDemuxer] 按 Display Set 解包后
 *   交由 [PgsParser] 解码 ARGB 位图，并根据相邻 Display Set PTS 计算精准显示时长与清屏时机。
 */
@OptIn(UnstableApi::class)
class PgsAndSupSubtitleParser : SubtitleParser {

    private data class PendingSupEntry(
        val displaySetIndex: Int,
        val startTimeUs: Long,
        val durationUs: Long
    )

    private val delegate = PgsParser()

    override fun getCueReplacementBehavior(): Int = Format.CUE_REPLACEMENT_BEHAVIOR_REPLACE

    override fun parse(
        data: ByteArray,
        offset: Int,
        length: Int,
        outputOptions: SubtitleParser.OutputOptions,
        output: Consumer<CuesWithTiming>
    ) {
        if (!SupFileDemuxer.isSupContainer(data, offset, length)) {
            delegate.parse(data, offset, length, outputOptions, output)
            return
        }

        val displaySets = SupFileDemuxer.extractDisplaySets(data, offset, length)
        if (displaySets.isEmpty()) return

        val startFilter = outputOptions.startTimeUs
        // 仅记录前置 Display Set 的索引与时间窗，绝不提前解码并同时常驻全部 Bitmap，避免大型蓝光 .sup 续播内存暴涨
        val beforeStartEntries = if (startFilter != C.TIME_UNSET && outputOptions.outputAllCues) {
            mutableListOf<PendingSupEntry>()
        } else {
            null
        }

        for (i in displaySets.indices) {
            val current = displaySets[i]
            val nextPtsUs = displaySets.getOrNull(i + 1)?.ptsUs ?: C.TIME_UNSET
            val durationUs = if (nextPtsUs != C.TIME_UNSET && nextPtsUs > current.ptsUs) {
                nextPtsUs - current.ptsUs
            } else {
                C.TIME_UNSET
            }

            if (startFilter == C.TIME_UNSET || current.ptsUs >= startFilter) {
                val parsedCues = decodeDisplaySet(current)
                output.accept(CuesWithTiming(parsedCues, current.ptsUs, durationUs))
            } else if (durationUs != C.TIME_UNSET && current.ptsUs + durationUs > startFilter) {
                val parsedCues = decodeDisplaySet(current)
                output.accept(
                    CuesWithTiming(
                        parsedCues,
                        startFilter,
                        (current.ptsUs + durationUs) - startFilter
                    )
                )
                beforeStartEntries?.add(
                    PendingSupEntry(
                        displaySetIndex = i,
                        startTimeUs = current.ptsUs,
                        durationUs = startFilter - current.ptsUs
                    )
                )
            } else {
                beforeStartEntries?.add(
                    PendingSupEntry(
                        displaySetIndex = i,
                        startTimeUs = current.ptsUs,
                        durationUs = durationUs
                    )
                )
            }
        }

        // 主播放区间发射完成后再按需逐帧解码前置 Display Set，发射即释放引用
        beforeStartEntries?.forEach { entry ->
            val parsedCues = decodeDisplaySet(displaySets[entry.displaySetIndex])
            output.accept(CuesWithTiming(parsedCues, entry.startTimeUs, entry.durationUs))
        }
    }

    private fun decodeDisplaySet(displaySet: SupDisplaySet): List<Cue> {
        var parsedCues: List<Cue> = emptyList()
        delegate.parse(
            displaySet.rawPgsPayload,
            0,
            displaySet.rawPgsPayload.size,
            SubtitleParser.OutputOptions.allCues()
        ) { result ->
            if (result.cues.isNotEmpty()) {
                parsedCues = result.cues
            }
        }
        return parsedCues
    }

    override fun reset() {
        delegate.reset()
    }
}

/**
 * 编码安全的外挂 `.ass` / `.ssa` 原生 `libass` 解析器：
 * - 自动通过 [AssTextDecoder] 探测 UTF-8 / UTF-16 LE/BE / GB18030 中文编码并统一转为 UTF-8，
 *   再交由原生 `libass` (`AssTrack.readBuffer`) 完整渲染全部特效、样式、定位与动画。
 */
@OptIn(UnstableApi::class)
class EncodingSafeAssFullSubtitleParser(
    assHandler: AssHandler,
    track: AssTrack
) : AssSubtitleParser(assHandler, track, false) {

    override fun onParse(data: ByteArray, offset: Int, length: Int) {
        val decodedUtf8 = AssTextDecoder.decode(data, offset, length).toByteArray(StandardCharsets.UTF_8)
        if (decodedUtf8.isNotEmpty()) {
            track.readBuffer(decodedUtf8, 0, decodedUtf8.size)
        }
    }
}

/**
 * 统一字幕解析器工厂：
 * - 当传入 [assHandler]（Quest 3 运行期）：ASS/SSA 全部交由原生 `libass` 渲染（支持 MKV 内嵌字体、
 *   `\p1` 矢量绘图、多层发光叠绘、`\blur` 与 OP/ED 逐帧动画）；
 * - 当 [assHandler] 为 null（纯 JVM 单元测试环境）：回退至纯 Kotlin [EnhancedAssSubtitleParser]；
 * - PGS / `.sup` 路由至 [PgsAndSupSubtitleParser]（同时兼容内封 PGS 与外挂 `.sup`）；
 * - 其余文本与位图格式（SRT / WebVTT / TTML / 内封 VobSub / 内封 DVB 等）委托 Media3 官方默认解析器。
 */
@OptIn(UnstableApi::class)
class EnhancedSubtitleParserFactory(
    private val assHandler: AssHandler? = null,
    private val onLibassTrackCreated: ((AssTrack) -> Unit)? = null
) : SubtitleParser.Factory {

    private val delegate = DefaultSubtitleParserFactory()

    private fun isAssOrSsa(format: Format): Boolean {
        val mime = format.sampleMimeType?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return mime == MimeTypes.TEXT_SSA ||
            mime == "text/x-ass" ||
            mime == "application/x-ass" ||
            mime == "text/ssa"
    }

    private fun isPgsOrSup(format: Format): Boolean {
        val mime = format.sampleMimeType?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return mime == MimeTypes.APPLICATION_PGS || mime == "application/x-pgs"
    }

    override fun supportsFormat(format: Format): Boolean =
        isAssOrSsa(format) || isPgsOrSup(format) || delegate.supportsFormat(format)

    override fun getCueReplacementBehavior(format: Format): Int = when {
        isAssOrSsa(format) -> Format.CUE_REPLACEMENT_BEHAVIOR_MERGE
        isPgsOrSup(format) -> Format.CUE_REPLACEMENT_BEHAVIOR_REPLACE
        else -> delegate.getCueReplacementBehavior(format)
    }

    override fun create(format: Format): SubtitleParser = when {
        isAssOrSsa(format) -> {
            val handler = assHandler
            // AssHandler.createTrack 强依赖非空 format.id，且 getSelectedAssTrack 仅匹配标准 MimeTypes.TEXT_SSA；
            // 对缺失 id 或未归一化为 text/x-ssa 的非标 ASS 轨安全回退纯 Kotlin 解析器，杜绝 NPE 与静默丢字幕
            if (handler != null && canUseNativeLibass(format)) {
                val isEmbeddedMkv = MimeTypes.VIDEO_MATROSKA.contentEquals(format.containerMimeType)
                val track = handler.createTrack(format)
                onLibassTrackCreated?.invoke(track)
                if (isEmbeddedMkv && handler.renderType != AssRenderType.CUES) {
                    AssNoOpSubtitleParser()
                } else {
                    EncodingSafeAssFullSubtitleParser(handler, track)
                }
            } else {
                EnhancedAssSubtitleParser(format.initializationData)
            }
        }
        isPgsOrSup(format) -> PgsAndSupSubtitleParser()
        else -> delegate.create(format)
    }

    internal companion object {
        fun canUseNativeLibass(format: Format): Boolean =
            format.id != null &&
                (format.sampleMimeType == MimeTypes.TEXT_SSA || format.codecs == MimeTypes.TEXT_SSA)
    }
}
