package com.spatialmedia.player

import android.content.Context
import android.media.AudioManager
import android.media.MediaFormat
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.extractor.text.SubtitleDecoderException
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.mkv.MatroskaExtractor
import io.github.peerless2012.ass.AssRender
import io.github.peerless2012.ass.AssTrack
import io.github.peerless2012.ass.media.AssHandler
import io.github.peerless2012.ass.media.AssHandlerConfig
import io.github.peerless2012.ass.media.extractor.AssMatroskaExtractor
import io.github.peerless2012.ass.media.kt.withAssSupport
import io.github.peerless2012.ass.media.type.AssRenderType
import com.spatialmedia.domain.DiagnosticLogger
import com.spatialmedia.domain.PlaybackSpec
import com.spatialmedia.domain.StereoLayout
import com.spatialmedia.domain.SubtitleTrackSpec
import com.spatialmedia.domain.VideoAspectOverride
import com.spatialmedia.domain.VideoFormatSpec
import com.spatialmedia.player.RedirectAndUaOkHttpFactory.toAuthority
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.lang.reflect.Field
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.sqrt

const val DEFAULT_VIDEO_ASPECT_RATIO = 16f / 9f

/**
 * 纯 Kotlin 视频显示比例与空间物理尺寸计算器（供 `SpatialPlaybackEngine`、`MainActivity` 与 JVM 单测共用）。
 *
 * - 正确处理竖屏（9:16）、90°/270° 旋转元数据、非方形像素（SAR）、超宽屏（2.35/2.39:1）、
 *   3D Full/Half-SBS、Full/Half-TB 与用户手动比例覆写；
 * - 物理尺寸采用等面积 + 上限等比缩放策略，确保最终 `width / height == aspectRatio` 零拉伸变形。
 */
object VideoAspectRatioCalculator {

    const val MIN_ASPECT_RATIO = 0.35f
    const val MAX_ASPECT_RATIO = 4.0f
    const val DEFAULT_TARGET_AREA_M2 = 5.0625f
    const val DEFAULT_MAX_WIDTH_M = 3.36f
    const val DEFAULT_MAX_HEIGHT_M = 2.05f

    private const val FULL_SBS_MIN_RAW_AR = 2.8f
    private const val FULL_TB_MAX_RAW_AR = 1.25f

    fun computeDisplayAspectRatio(
        width: Int,
        height: Int,
        pixelWidthHeightRatio: Float = 1f,
        unappliedRotationDegrees: Int = 0,
        stereoLayout: StereoLayout = StereoLayout.MONO,
        override: VideoAspectOverride = VideoAspectOverride.AUTO
    ): Float {
        when (override) {
            VideoAspectOverride.RATIO_16_9 -> return 16f / 9f
            VideoAspectOverride.RATIO_21_9 -> return 21f / 9f
            VideoAspectOverride.RATIO_4_3 -> return 4f / 3f
            VideoAspectOverride.RATIO_9_16 -> return 9f / 16f
            VideoAspectOverride.AUTO -> Unit
        }

        if (width <= 0 || height <= 0) {
            return DEFAULT_VIDEO_ASPECT_RATIO
        }

        val rotated = unappliedRotationDegrees % 180 != 0
        val effectiveWidth = if (rotated) height else width
        val effectiveHeight = if (rotated) width else height
        val safeSar = if (pixelWidthHeightRatio.isFinite() && pixelWidthHeightRatio > 0f) {
            pixelWidthHeightRatio
        } else {
            1f
        }
        val rawAr = (effectiveWidth.toFloat() / effectiveHeight.toFloat()) * safeSar

        val adjustedAr = when (stereoLayout) {
            StereoLayout.MONO -> rawAr
            StereoLayout.SIDE_BY_SIDE -> if (rawAr >= FULL_SBS_MIN_RAW_AR) rawAr / 2f else rawAr
            StereoLayout.TOP_BOTTOM -> if (rawAr <= FULL_TB_MAX_RAW_AR) rawAr * 2f else rawAr
        }

        return if (adjustedAr.isFinite()) {
            adjustedAr.coerceIn(MIN_ASPECT_RATIO, MAX_ASPECT_RATIO)
        } else {
            DEFAULT_VIDEO_ASPECT_RATIO
        }
    }

    fun computePhysicalVideoDimensions(
        aspectRatio: Float,
        targetAreaM2: Float = DEFAULT_TARGET_AREA_M2,
        maxWidthM: Float = DEFAULT_MAX_WIDTH_M,
        maxHeightM: Float = DEFAULT_MAX_HEIGHT_M
    ): Pair<Float, Float> {
        val ar = if (aspectRatio.isFinite()) {
            aspectRatio.coerceIn(MIN_ASPECT_RATIO, MAX_ASPECT_RATIO)
        } else {
            DEFAULT_VIDEO_ASPECT_RATIO
        }
        val safeArea = if (targetAreaM2.isFinite() && targetAreaM2 > 0f) {
            targetAreaM2
        } else {
            DEFAULT_TARGET_AREA_M2
        }
        val safeMaxWidth = if (maxWidthM.isFinite() && maxWidthM > 0f) maxWidthM else DEFAULT_MAX_WIDTH_M
        val safeMaxHeight = if (maxHeightM.isFinite() && maxHeightM > 0f) maxHeightM else DEFAULT_MAX_HEIGHT_M

        var width = sqrt(safeArea * ar)
        var height = sqrt(safeArea / ar)

        if (width > safeMaxWidth) {
            width = safeMaxWidth
            height = width / ar
        }
        if (height > safeMaxHeight) {
            height = safeMaxHeight
            width = height * ar
        }
        return width to height
    }
}

data class PlayerTrackItem(
    val id: String,
    val label: String,
    val language: String,
    val groupIndex: Int,
    val trackIndex: Int,
    val isSelected: Boolean,
    val codecTag: String = "",
    val channelTag: String = "",
    val isExternal: Boolean = false
)

data class FormattedTrackDisplay(
    val primaryTitle: String,
    val secondaryTag: String? = null,
    val badges: List<String> = emptyList()
)

/**
 * 纯 Kotlin 音轨与字幕视觉元数据格式化器（专业影院级信息层级）：
 * - 自动将 ISO 639-1 / 639-2 语言代码映射为自然简体中文名称（如 `zh`/`chi` -> `中文`，`jpn` -> `日语`）；
 * - 智能去重容器自带的冗余后缀（彻底消灭 `中文简体 (ZH) (zh)` 类重复拼接）；
 * - 将编码（`TrueHD`、`Atmos`、`DTS-HD`、`ASS`、`PGS 位图`）、声道（`7.1`/`5.1`）与外挂标记拆分为独立徽章。
 */
object TrackDisplayFormatter {

    private val TRAILING_PAREN_CODE_REGEX = Regex("\\s*[\\(\\[]\\s*([A-Za-z]{2,3}(?:-[A-Za-z]{2,4})?)\\s*[\\)\\]]\\s*$")
    private val EXTERNAL_MARKER_REGEX = Regex("\\s*[\\(\\[]?\\s*外挂(?:字幕)?\\s*[\\)\\]]?\\s*")

    fun localizedLanguageName(rawCode: String?): String? {
        val normalized = rawCode
            ?.trim()
            ?.replace('_', '-')
            ?.lowercase(Locale.ROOT)
            ?.takeIf { it.isNotEmpty() && it != "und" && it != "unknown" && it != "none" }
            ?: return null

        return when (normalized) {
            "zh-cn", "zh-hans", "chs", "sc", "gb" -> "简体中文"
            "zh-tw", "zh-hk", "zh-mo", "zh-hant", "cht", "tc", "big5" -> "繁体中文"
            "yue", "zh-yue", "cantonese" -> "粤语"
            "zh", "zho", "chi", "cmn" -> "中文"
            "en", "eng", "en-us", "en-gb" -> "英语"
            "ja", "jpn", "jp" -> "日语"
            "ko", "kor", "kr" -> "韩语"
            "fr", "fra", "fre" -> "法语"
            "de", "deu", "ger" -> "德语"
            "es", "spa" -> "西班牙语"
            "ru", "rus" -> "俄语"
            "it", "ita" -> "意大利语"
            "pt", "por", "pt-br", "pt-pt" -> "葡萄牙语"
            "ar", "ara" -> "阿拉伯语"
            "th", "tha" -> "泰语"
            "vi", "vie" -> "越南语"
            "hi", "hin" -> "印地语"
            "id", "ind" -> "印尼语"
            "ms", "msa", "may" -> "马来语"
            "nl", "nld", "dut" -> "荷兰语"
            "pl", "pol" -> "波兰语"
            "sv", "swe" -> "瑞典语"
            "tr", "tur" -> "土耳其语"
            "uk", "ukr" -> "乌克兰语"
            "cs", "ces", "cze" -> "捷克语"
            "da", "dan" -> "丹麦语"
            "fi", "fin" -> "芬兰语"
            "no", "nor", "nb", "nn" -> "挪威语"
            "el", "ell", "gre" -> "希腊语"
            "he", "heb" -> "希伯来语"
            else -> {
                val baseTag = normalized.substringBefore('-')
                if (baseTag != normalized) {
                    localizedLanguageName(baseTag)
                } else {
                    val locale = Locale.forLanguageTag(normalized)
                    val display = locale.getDisplayLanguage(Locale.SIMPLIFIED_CHINESE).trim()
                    if (display.isNotEmpty() && !display.equals(normalized, ignoreCase = true)) {
                        display
                    } else {
                        normalized.uppercase(Locale.ROOT)
                    }
                }
            }
        }
    }

    fun formatAudioCodecTag(sampleMimeType: String?, codecs: String? = null): String {
        val mime = sampleMimeType?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val codecStr = codecs?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return when {
            mime == MimeTypes.AUDIO_E_AC3_JOC || codecStr.contains("ec+3") -> "Atmos"
            mime == MimeTypes.AUDIO_TRUEHD || codecStr.contains("mlpa") -> "TrueHD"
            mime == MimeTypes.AUDIO_DTS_X || codecStr.contains("dtsx") -> "DTS:X"
            mime == MimeTypes.AUDIO_DTS_HD || codecStr.contains("dtsh") || codecStr.contains("dtsl") -> "DTS-HD"
            mime == MimeTypes.AUDIO_DTS || codecStr.contains("dtsc") -> "DTS"
            mime == MimeTypes.AUDIO_E_AC3 -> "EAC3"
            mime == MimeTypes.AUDIO_AC3 -> "AC3"
            mime == MimeTypes.AUDIO_FLAC -> "FLAC"
            mime == MimeTypes.AUDIO_AAC || codecStr.startsWith("mp4a") -> "AAC"
            mime == MimeTypes.AUDIO_OPUS -> "Opus"
            mime == MimeTypes.AUDIO_VORBIS -> "Vorbis"
            mime == MimeTypes.AUDIO_MPEG -> "MP3"
            mime == MimeTypes.AUDIO_RAW || mime == MimeTypes.AUDIO_ALAC -> if (mime == MimeTypes.AUDIO_ALAC) "ALAC" else "PCM"
            mime.startsWith("audio/") -> mime.substringAfter("audio/").uppercase(Locale.ROOT).take(8)
            else -> ""
        }
    }

    fun formatChannelTag(channelCount: Int): String = when (channelCount) {
        1 -> "1.0"
        2 -> "2.0"
        6 -> "5.1"
        8 -> "7.1"
        in 3..16 -> "${channelCount}声道"
        else -> ""
    }

    fun formatSubtitleCodecTag(sampleMimeType: String?, codecs: String? = null): String {
        val candidate = (codecs?.takeIf { it.isNotBlank() } ?: sampleMimeType)
            ?.trim()
            ?.lowercase(Locale.ROOT)
            .orEmpty()
        return when (candidate) {
            MimeTypes.TEXT_SSA, "text/x-ass", "application/x-ass", "text/ssa" -> "ASS"
            MimeTypes.APPLICATION_SUBRIP -> "SRT"
            MimeTypes.TEXT_VTT -> "VTT"
            MimeTypes.APPLICATION_PGS, "application/x-pgs" -> "PGS 位图"
            MimeTypes.APPLICATION_VOBSUB -> "VobSub"
            MimeTypes.APPLICATION_DVBSUBS -> "DVB 位图"
            MimeTypes.APPLICATION_TTML -> "TTML"
            else -> ""
        }
    }

    fun formatTrackForUi(
        track: PlayerTrackItem,
        isSubtitle: Boolean,
        fallbackIndex: Int
    ): FormattedTrackDisplay {
        val localizedLang = localizedLanguageName(track.language)
        var cleanedLabel = track.label.trim()
        val hasExternalHint = track.isExternal || EXTERNAL_MARKER_REGEX.containsMatchIn(cleanedLabel)

        if (isSubtitle && hasExternalHint) {
            cleanedLabel = cleanedLabel.replace(EXTERNAL_MARKER_REGEX, " ").trim()
        }

        // 清理容器或旧逻辑末尾附带的 `(ZH)` / `[ENG]` 重复语言码
        val trailingMatch = TRAILING_PAREN_CODE_REGEX.find(cleanedLabel)
        if (trailingMatch != null) {
            val codeInside = trailingMatch.groupValues[1]
            val matchesLang = track.language.isNotBlank() &&
                (codeInside.equals(track.language, ignoreCase = true) ||
                    localizedLanguageName(codeInside) == localizedLang)
            if (matchesLang) {
                cleanedLabel = cleanedLabel.removeRange(trailingMatch.range).trim()
            }
        }

        // 如果清理后的标题只是纯语言代码（例如 "ZH" / "ENG" / "JPN"），直接替换为自然中文语言名
        if (cleanedLabel.isNotEmpty() && cleanedLabel.length <= 5 && cleanedLabel.all { it.isLetter() || it == '-' }) {
            localizedLanguageName(cleanedLabel)?.let { mapped ->
                cleanedLabel = mapped
            }
        }

        val primaryTitle = when {
            cleanedLabel.isNotEmpty() -> cleanedLabel
            localizedLang != null -> localizedLang
            else -> if (isSubtitle) "字幕 #$fallbackIndex" else "音轨 #$fallbackIndex"
        }

        val badges = mutableListOf<String>()
        if (isSubtitle && hasExternalHint) {
            badges.add("外挂")
        }

        val techBadge = when {
            track.codecTag.isNotBlank() && track.channelTag.isNotBlank() -> "${track.codecTag} · ${track.channelTag}"
            track.codecTag.isNotBlank() -> track.codecTag
            track.channelTag.isNotBlank() -> track.channelTag
            else -> ""
        }
        if (techBadge.isNotBlank() && !primaryTitle.contains(track.codecTag.ifBlank { techBadge }, ignoreCase = true)) {
            badges.add(techBadge)
        }

        val langAlreadyMentioned = localizedLang == null ||
            primaryTitle.contains(localizedLang, ignoreCase = true) ||
            (localizedLang.contains("中文") &&
                (primaryTitle.contains("中") || primaryTitle.contains("简") || primaryTitle.contains("繁") || primaryTitle.contains("国语") || primaryTitle.contains("粤语"))) ||
            (localizedLang == "英语" && primaryTitle.contains("英", ignoreCase = true)) ||
            (localizedLang == "日语" && primaryTitle.contains("日", ignoreCase = true)) ||
            (localizedLang == "韩语" && primaryTitle.contains("韩", ignoreCase = true))

        val secondaryTag = if (!langAlreadyMentioned) localizedLang else null

        return FormattedTrackDisplay(
            primaryTitle = primaryTitle,
            secondaryTag = secondaryTag,
            badges = badges
        )
    }
}

data class DetectedVideoColorInfo(
    val colorTransfer: Int = C.COLOR_TRANSFER_SDR,
    val colorSpace: Int = C.COLOR_SPACE_BT709,
    val colorRange: Int = Format.NO_VALUE,
    val bitDepth: Int = 8,
    val isHdr: Boolean = false,
    val isDolbyVision: Boolean = false,
    /**
     * 当硬件杜比视界解码器（如 Quest 3 的 `c2.dolby.decoder.hevc`，内置 Dolby Vision DM 4.0，
     * 已按 `/vendor/etc/dolby_vision.cfg` 将画面映射为 Rec.709 `POWER` SDR 输出）接管解码时为 `true`，
     * 下游着色器绝不可对其叠加二次 PQ/HLG EOTF 或 BT.2020→BT.709 色域矩阵，否则会造成局部严重过饱和。
     */
    val isHardwareToneMapped: Boolean = false,
    val badge: String = ""
)

/**
 * 纯 Kotlin 视频色彩空间 / HDR10 / HLG / Dolby Vision 识别器（区分 10-bit BT.709 SDR 动画与真 HDR）：
 * - 三层权威来源融合：容器 `Format.colorInfo` + `MediaCodec` 解码器输出 `MediaFormat`（HEVC VUI）+ API 33+ `SurfaceTexture.getDataSpace()`；
 * - 真 HDR（ST.2084 PQ / HLG / Dolby Vision）才标记 `isHdr = true`；
 * - 10-bit BT.709 SDR（常见高码率 4K 动漫 WebRip）保持 `isHdr = false`，绝不误套 PQ 映射导致发暗发艳。
 */
object VideoColorDetector {

    // Android android.hardware.DataSpace 权威位掩码与常量（纯 Kotlin 定义，JVM 单测可直接验证）
    private const val DS_STANDARD_MASK = 63 shl 16
    private const val DS_TRANSFER_MASK = 31 shl 22
    private const val DS_RANGE_MASK = 7 shl 27

    const val DS_STANDARD_BT709 = 1 shl 16
    const val DS_STANDARD_BT2020 = 6 shl 16
    const val DS_STANDARD_BT2020_CONSTANT_LUMINANCE = 7 shl 16

    const val DS_TRANSFER_SRGB = 2 shl 22
    const val DS_TRANSFER_SMPTE_170M = 3 shl 22
    const val DS_TRANSFER_ST2084 = 7 shl 22
    const val DS_TRANSFER_HLG = 8 shl 22

    const val DS_RANGE_FULL = 1 shl 27
    const val DS_RANGE_LIMITED = 2 shl 27

    fun detect(
        colorInfo: ColorInfo?,
        sampleMimeType: String?,
        codecs: String?
    ): DetectedVideoColorInfo {
        val mimeLower = sampleMimeType?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val codecLower = codecs?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val isDv = mimeLower == MimeTypes.VIDEO_DOLBY_VISION ||
            codecLower.startsWith("dvhe") ||
            codecLower.startsWith("dvh1") ||
            codecLower.startsWith("dav1")

        val rawTransfer = colorInfo?.colorTransfer ?: Format.NO_VALUE
        val rawSpace = colorInfo?.colorSpace ?: Format.NO_VALUE
        val rawRange = colorInfo?.colorRange ?: Format.NO_VALUE
        val rawBitDepth = colorInfo?.lumaBitdepth?.takeIf { it > 0 } ?: 8

        return buildSummary(
            rawTransfer = rawTransfer,
            rawSpace = rawSpace,
            rawRange = rawRange,
            rawBitDepth = rawBitDepth,
            isDv = isDv
        )
    }

    /**
     * 解析 `MediaCodec.getOutputFormat()` 的 `KEY_COLOR_TRANSFER` / `KEY_COLOR_STANDARD` / `KEY_COLOR_RANGE`，
     * 捕获容器头缺失但写在 HEVC/AV1/VP9 码流 VUI 内的真实 HDR10 / HLG 色彩信息。
     */
    fun fromMediaFormatValues(
        colorTransfer: Int,
        colorStandard: Int,
        colorRange: Int,
        bitDepthHint: Int = 8,
        isDvHint: Boolean = false
    ): DetectedVideoColorInfo? {
        val mappedTransfer = when (colorTransfer) {
            MediaFormat.COLOR_TRANSFER_ST2084 -> C.COLOR_TRANSFER_ST2084
            MediaFormat.COLOR_TRANSFER_HLG -> C.COLOR_TRANSFER_HLG
            MediaFormat.COLOR_TRANSFER_SDR_VIDEO -> C.COLOR_TRANSFER_SDR
            else -> Format.NO_VALUE
        }
        val mappedSpace = when (colorStandard) {
            MediaFormat.COLOR_STANDARD_BT2020 -> C.COLOR_SPACE_BT2020
            MediaFormat.COLOR_STANDARD_BT709 -> C.COLOR_SPACE_BT709
            MediaFormat.COLOR_STANDARD_BT601_PAL,
            MediaFormat.COLOR_STANDARD_BT601_NTSC -> C.COLOR_SPACE_BT601
            else -> Format.NO_VALUE
        }
        val mappedRange = when (colorRange) {
            MediaFormat.COLOR_RANGE_FULL -> C.COLOR_RANGE_FULL
            MediaFormat.COLOR_RANGE_LIMITED -> C.COLOR_RANGE_LIMITED
            else -> Format.NO_VALUE
        }
        if (mappedTransfer == Format.NO_VALUE && mappedSpace == Format.NO_VALUE && !isDvHint) {
            return null
        }
        val effectiveBitDepth = if (mappedTransfer == C.COLOR_TRANSFER_ST2084 || mappedTransfer == C.COLOR_TRANSFER_HLG) {
            maxOf(bitDepthHint, 10)
        } else {
            bitDepthHint
        }
        return buildSummary(
            rawTransfer = mappedTransfer,
            rawSpace = mappedSpace,
            rawRange = mappedRange,
            rawBitDepth = effectiveBitDepth,
            isDv = isDvHint
        )
    }

    /**
     * 解析 Android 13+ (API 33+) `SurfaceTexture.getDataSpace()` 返回的底层硬件 `HAL_DATASPACE`，
     * 作为每一帧渲染时的最终权威 HDR/色域信号。
     */
    fun fromAndroidDataSpace(dataSpace: Int): DetectedVideoColorInfo? {
        if (dataSpace == 0) return null
        val standard = dataSpace and DS_STANDARD_MASK
        val transfer = dataSpace and DS_TRANSFER_MASK
        val range = dataSpace and DS_RANGE_MASK

        val mappedTransfer = when (transfer) {
            DS_TRANSFER_ST2084 -> C.COLOR_TRANSFER_ST2084
            DS_TRANSFER_HLG -> C.COLOR_TRANSFER_HLG
            DS_TRANSFER_SRGB, DS_TRANSFER_SMPTE_170M -> C.COLOR_TRANSFER_SDR
            else -> Format.NO_VALUE
        }
        val mappedSpace = when (standard) {
            DS_STANDARD_BT2020, DS_STANDARD_BT2020_CONSTANT_LUMINANCE -> C.COLOR_SPACE_BT2020
            DS_STANDARD_BT709 -> C.COLOR_SPACE_BT709
            else -> Format.NO_VALUE
        }
        val mappedRange = when (range) {
            DS_RANGE_FULL -> C.COLOR_RANGE_FULL
            DS_RANGE_LIMITED -> C.COLOR_RANGE_LIMITED
            else -> Format.NO_VALUE
        }
        if (mappedTransfer == Format.NO_VALUE && mappedSpace == Format.NO_VALUE) {
            return null
        }
        val bitDepth = if (mappedTransfer == C.COLOR_TRANSFER_ST2084 || mappedTransfer == C.COLOR_TRANSFER_HLG) 10 else 8
        return buildSummary(
            rawTransfer = mappedTransfer,
            rawSpace = mappedSpace,
            rawRange = mappedRange,
            rawBitDepth = bitDepth,
            isDv = false
        )
    }

    fun isDolbyVisionHardwareDecoder(decoderName: String?): Boolean {
        val lower = decoderName?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return lower.contains("dolby") && (lower.contains("hevc") || lower.contains("vision") || lower.contains("avc"))
    }

    fun withHardwareToneMapped(
        base: DetectedVideoColorInfo,
        isHardwareToneMapped: Boolean
    ): DetectedVideoColorInfo {
        if (base.isHardwareToneMapped == isHardwareToneMapped) return base
        return buildSummary(
            rawTransfer = base.colorTransfer,
            rawSpace = base.colorSpace,
            rawRange = base.colorRange,
            rawBitDepth = base.bitDepth,
            isDv = base.isDolbyVision || isHardwareToneMapped,
            isHardwareToneMapped = isHardwareToneMapped
        )
    }

    /**
     * 融合多源色彩信号：
     * - 任意来源确认 ST.2084 PQ / HLG / BT.2020 均优先生效；
     * - 若已确认硬件杜比视界解码器（如 Quest 3 `c2.dolby.decoder.hevc`）完成了片内色调映射，
     *   或杜比视界流的实际解码输出 / `SurfaceTexture.DataSpace` 显式上报 Rec.709 SDR，则锁定 `isHardwareToneMapped = true`，
     *   避免下游重复执行 PQ + BT.2020→BT.709 导致局部过饱和。
     */
    fun merge(
        base: DetectedVideoColorInfo,
        incoming: DetectedVideoColorInfo?
    ): DetectedVideoColorInfo {
        if (incoming == null) return base
        val isDv = base.isDolbyVision || incoming.isDolbyVision
        val incomingReportsExplicitSdr709 = !incoming.isHdr &&
            incoming.colorTransfer == C.COLOR_TRANSFER_SDR &&
            incoming.colorSpace == C.COLOR_SPACE_BT709 &&
            incoming.colorRange != Format.NO_VALUE
        val hwToneMapped = base.isHardwareToneMapped ||
            incoming.isHardwareToneMapped ||
            (base.isDolbyVision && incomingReportsExplicitSdr709)
        val transfer = when {
            incoming.colorTransfer == C.COLOR_TRANSFER_ST2084 || incoming.colorTransfer == C.COLOR_TRANSFER_HLG ->
                incoming.colorTransfer
            base.colorTransfer == C.COLOR_TRANSFER_ST2084 || base.colorTransfer == C.COLOR_TRANSFER_HLG ->
                base.colorTransfer
            incoming.colorTransfer != Format.NO_VALUE -> incoming.colorTransfer
            else -> base.colorTransfer
        }
        val space = when {
            incoming.colorSpace == C.COLOR_SPACE_BT2020 -> C.COLOR_SPACE_BT2020
            base.colorSpace == C.COLOR_SPACE_BT2020 -> C.COLOR_SPACE_BT2020
            incoming.colorSpace != Format.NO_VALUE -> incoming.colorSpace
            else -> base.colorSpace
        }
        val range = if (incoming.colorRange != Format.NO_VALUE) incoming.colorRange else base.colorRange
        val bitDepth = maxOf(base.bitDepth, incoming.bitDepth)
        return buildSummary(
            rawTransfer = transfer,
            rawSpace = space,
            rawRange = range,
            rawBitDepth = bitDepth,
            isDv = isDv,
            isHardwareToneMapped = hwToneMapped
        )
    }

    private fun buildSummary(
        rawTransfer: Int,
        rawSpace: Int,
        rawRange: Int,
        rawBitDepth: Int,
        isDv: Boolean,
        isHardwareToneMapped: Boolean = false
    ): DetectedVideoColorInfo {
        val effectiveTransfer = when {
            rawTransfer == C.COLOR_TRANSFER_ST2084 -> C.COLOR_TRANSFER_ST2084
            rawTransfer == C.COLOR_TRANSFER_HLG -> C.COLOR_TRANSFER_HLG
            isDv -> C.COLOR_TRANSFER_ST2084
            rawTransfer == C.COLOR_TRANSFER_SDR || rawTransfer == C.COLOR_TRANSFER_SRGB -> rawTransfer
            rawSpace == C.COLOR_SPACE_BT2020 && rawBitDepth >= 10 -> C.COLOR_TRANSFER_ST2084
            else -> C.COLOR_TRANSFER_SDR
        }
        val effectiveSpace = when {
            rawSpace != Format.NO_VALUE -> rawSpace
            effectiveTransfer == C.COLOR_TRANSFER_ST2084 || effectiveTransfer == C.COLOR_TRANSFER_HLG || isDv ->
                C.COLOR_SPACE_BT2020
            else -> C.COLOR_SPACE_BT709
        }
        val isHdr = isDv ||
            effectiveTransfer == C.COLOR_TRANSFER_ST2084 ||
            effectiveTransfer == C.COLOR_TRANSFER_HLG

        val badge = when {
            isDv && isHardwareToneMapped -> "Dolby Vision · 硬件映射"
            isDv -> "Dolby Vision"
            effectiveTransfer == C.COLOR_TRANSFER_ST2084 -> "HDR10"
            effectiveTransfer == C.COLOR_TRANSFER_HLG -> "HLG"
            rawBitDepth >= 10 -> "10-bit SDR"
            else -> ""
        }

        return DetectedVideoColorInfo(
            colorTransfer = effectiveTransfer,
            colorSpace = effectiveSpace,
            colorRange = rawRange,
            bitDepth = rawBitDepth,
            isHdr = isHdr,
            isDolbyVision = isDv,
            isHardwareToneMapped = isHardwareToneMapped,
            badge = badge
        )
    }
}

data class PlayerUiState(
    val isActive: Boolean = false,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val activeSpec: PlaybackSpec? = null,
    val activeFormat: VideoFormatSpec = VideoFormatSpec(),
    val audioTracks: List<PlayerTrackItem> = emptyList(),
    val subtitleTracks: List<PlayerTrackItem> = emptyList(),
    val currentSubtitleText: String = "",
    val subtitleCues: List<StyledSubtitleCue> = emptyList(),
    val hasActiveLibassTrack: Boolean = false,
    val volumePercent: Int = 100,
    val errorMessage: String? = null,
    val isRecoveringExpiredLink: Boolean = false,
    val bufferingSpeedBytesPerSec: Long = 0L,
    val playbackStatusDetail: String? = null,
    val playbackEnded: Boolean = false,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val videoAspectRatio: Float = DEFAULT_VIDEO_ASPECT_RATIO,
    val aspectOverride: VideoAspectOverride = VideoAspectOverride.AUTO,
    val videoColorInfo: DetectedVideoColorInfo = DetectedVideoColorInfo()
)

/**
 * 基于 AndroidX Media3 ExoPlayer 的 Quest 3 空间播放引擎：
 * - 硬件 MediaCodec 优先 + Jellyfin FFmpeg 音频扩展兜底（EXTENSION_RENDERER_MODE_ON + DecoderFallback）；
 * - 共享连接池的 302/UA 安全网络层 + 实时吞吐速率监控；
 * - 20 秒零吞吐缓冲看门狗（宽容网盘/CD2 冷唤醒 302）+ 精简候选线路切换 + 过期直链自愈；
 * - 外挂字幕异常静默降级为纯视频播放，绝不拖死正片；
 * - 实时字幕 Cue 推送与播完回调（支持剧集自动连播）。
 */
@OptIn(UnstableApi::class)
class SpatialPlaybackEngine(
    private val context: Context,
    private val logger: DiagnosticLogger
) {

    internal companion object {
        const val TAG = "SpatialPlaybackEngine"
        const val POSITION_TICK_INTERVAL_MS = 500L
        const val SPEED_SAMPLE_INTERVAL_MS = 500L
        const val ZERO_THROUGHPUT_TIMEOUT_MS = 20_000L
        // 高码率 4K Remux / 8K VR180（50–120+ Mbps）稳态预缓冲与阶梯抗抖动重缓冲参数：
        // - 128 KB 分配器块减少大吞吐锁竞争；
        // - prioritizeTimeOverSizeThresholds = true 杜绝 256 MB 字节上限误杀前向缓冲；
        // - 1.5s 起播垫片（50 MB/s 下仅 ~0.2s）+ 3.5s→6s→9s 阶梯重缓冲垫片，彻底终结「加载→播一下→再加载」循环；
        // - 15s 后置回放缓冲精准覆盖 ±15s 内存零重拉快退，且不与高码率前向缓冲争抢上限。
        const val MIN_BUFFER_MS = 25_000
        const val MAX_BUFFER_MS = 60_000
        const val BUFFER_FOR_PLAYBACK_MS = 1_500
        const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 3_500
        const val BACK_BUFFER_MS = 15_000
        const val TARGET_BUFFER_BYTES = 256 * 1024 * 1024
        const val ALLOCATOR_SEGMENT_BYTES = 128 * 1024
        const val PROGRESSIVE_LOAD_CHECK_INTERVAL_BYTES = 1 * 1024 * 1024
        const val MAX_CAUSE_DEPTH = 10
        const val QUEST_AUDIO_KICK_INITIAL_DELAY_MS = 85L
        const val QUEST_AUDIO_KICK_HOLD_MS = 35L
        const val DEFAULT_INITIAL_VOLUME_PERCENT = 100

        /**
         * 原生 libass 渲染画布像素上限（严格封顶 1080p = 2,073,600 px）：
         * 避免 2160p（4K）影片叠加重度 `\blur` 或全屏 OP/ED 特效时按 4K 分辨率光栅化导致掉帧与显存暴涨。
         */
        const val LIBASS_MAX_RENDER_PIXELS = 1920 * 1080
        const val LIBASS_CACHE_SIZE_MB = 96
        const val LIBASS_GLYPH_CACHE_MAX = 10_000

        val SUPPORTED_TEXT_SUBTITLE_MIMES = setOf(
            MimeTypes.APPLICATION_SUBRIP,
            MimeTypes.TEXT_VTT,
            MimeTypes.TEXT_SSA,
            MimeTypes.APPLICATION_TTML,
            MimeTypes.APPLICATION_PGS,
            "application/x-pgs",
            "text/x-ass",
            "application/x-ass",
            "text/ssa"
        )

        // 外挂 .sub/.idx 为分离双文件结构，无法由单 URL SingleSampleMediaSource 挂载（内封 MKV VobSub 已原生支持）
        val BLOCKED_SUBTITLE_EXTENSIONS = setOf(
            ".sub", ".idx", ".vobsub"
        )

        private val assHandlerAvailableTracksField: Field? by lazy(LazyThreadSafetyMode.PUBLICATION) {
            runCatching {
                AssHandler::class.java.getDeclaredField("availableTracks").apply {
                    isAccessible = true
                }
            }.getOrNull()
        }

        /**
         * 判断当前 `PlaybackException` 是否应触发「剥离外挂字幕并纯视频重试」安全降级：
         * - 若异常链携带明确的外挂字幕 HTTP/IO URI，立即允许降级；
         * - 若异常链携带视频流 HTTP/IO URI，严禁误剥离外挂字幕；
         * - 对视频/音频解码器初始化或解码失败（非 `SubtitleDecoderException`）、音频输出故障、
         *   DRM、通用超时或网络连接失败等明显非字幕故障，严禁误杀有效外挂字幕；
         * - 仅在明确属于字幕解码器异常、字幕源合并异常、或文本/字幕解析格式异常时才降级。
         */
        internal fun shouldDowngradeExternalSubtitlesOnError(
            errorCode: Int,
            activeSubtitleUrls: Set<String>,
            subtitlesStrippedForSession: Boolean,
            failedHttpUri: String?,
            hasSubtitleCause: Boolean,
            causeMentionsSubtitleUrl: Boolean
        ): Boolean {
            if (activeSubtitleUrls.isEmpty() || subtitlesStrippedForSession) return false
            if (failedHttpUri != null) {
                return activeSubtitleUrls.contains(failedHttpUri)
            }
            if (hasSubtitleCause || causeMentionsSubtitleUrl) {
                return true
            }
            return when (errorCode) {
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED -> true
                else -> false
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler: Handler? = runCatching {
        Looper.getMainLooper()?.let { Handler(it) }
    }.getOrNull()
    private val expiredStreamRecovery = ExpiredStreamRecovery()
    private val audioManager: AudioManager? =
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val volumeIpcCoordinator = AudioVolumeIpcCoordinator(
        backend = audioManager?.let { AndroidSystemVolumeBackend(it) }
    )
    private val volumeMutationVersion = AtomicLong(0L)
    @Volatile
    private var pendingPlayerGain: Float? = null
    private var hasModifiedSystemVolume: Boolean = false

    private val createdLibassTracks: MutableSet<AssTrack> =
        Collections.synchronizedSet(Collections.newSetFromMap(IdentityHashMap()))
    private val libassCleanupExecutorLazy: Lazy<ExecutorService> = lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "spatial-libass-cleanup").apply {
                isDaemon = true
            }
        }
    }
    private val libassCleanupExecutor: ExecutorService
        get() = libassCleanupExecutorLazy.value

    // AssHandler 自身仅持有轻量字段与 lazy<Ass>，按需懒构建既保持对外签名 100% 兼容，
    // 又不会在冷启动阶段触发 ExoPlayer / DefaultRenderersFactory / libass.so 初始化。
    private val assHandlerLazy: Lazy<AssHandler> = lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        AssHandler(
            renderType = AssRenderType.OVERLAY_CANVAS,
            config = AssHandlerConfig(
                glyphSize = LIBASS_GLYPH_CACHE_MAX,
                cacheSize = LIBASS_CACHE_SIZE_MB,
                maxRenderPixels = LIBASS_MAX_RENDER_PIXELS
            )
        )
    }
    val assHandler: AssHandler
        get() = assHandlerLazy.value

    private class LazyPlayerComponents(
        val assHandler: AssHandler,
        val subtitleParserFactory: EnhancedSubtitleParserFactory,
        val extractorsFactory: ExtractorsFactory,
        val exoPlayer: ExoPlayer
    )

    @Volatile
    private var playerComponents: LazyPlayerComponents? = null

    val isPlayerInitialized: Boolean
        get() = playerComponents != null

    private val _state = MutableStateFlow(PlayerUiState(volumePercent = DEFAULT_INITIAL_VOLUME_PERCENT))
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    private var currentSurface: Surface? = null
    private var surfaceNeedsRebind: Boolean = false

    private var currentBaseSpec: PlaybackSpec? = null
    private var candidateStreamUrls: List<String> = emptyList()
    private var candidateIndex: Int = 0
    private val candidateFailureReasons = mutableListOf<String>()
    private var subtitlesStrippedForSession: Boolean = false
    private var activeSubtitleUrls: Set<String> = emptySet()

    private var currentRefreshCallback: (suspend () -> Result<PlaybackSpec>)? = null
    private var currentOnPlaybackEnded: (() -> Unit)? = null
    private var currentOnAutoDetectedFormat: ((VideoFormatSpec, String) -> Unit)? = null
    private var hasNotifiedPlaybackEnded: Boolean = false

    @Volatile
    private var onPostSeekVideoFrameListener: (() -> Unit)? = null
    private val lastRenderedVideoPtsUs = AtomicLong(C.TIME_UNSET)
    private val pendingSeekTargetUs = AtomicLong(C.TIME_UNSET)

    private val videoFrameMetadataListener = VideoFrameMetadataListener { presentationTimeUs, _, _, _ ->
        val prevPts = lastRenderedVideoPtsUs.getAndSet(presentationTimeUs)
        val ptsJumped = prevPts != C.TIME_UNSET &&
            (presentationTimeUs < prevPts - 100_000L || presentationTimeUs - prevPts > 500_000L)
        val targetUs = pendingSeekTargetUs.get()
        val matchedPendingSeek = targetUs != C.TIME_UNSET &&
            (ptsJumped || abs(presentationTimeUs - targetUs) <= 5_000_000L)
        if (matchedPendingSeek) {
            pendingSeekTargetUs.set(C.TIME_UNSET)
        }
        if (ptsJumped || matchedPendingSeek) {
            onPostSeekVideoFrameListener?.invoke()
        }
    }

    // Phase 1 自动 VR 识别优先级状态：
    // 1. 用户手动切换 / 文件夹记忆 -> formatLockedByUserOrFolder = true（最高优先级，绝不被自动识别覆盖）
    // 2. 容器元数据（MP4 st3d/sv3d、MKV StereoMode/ProjectionPrivate、XMP）-> 权威识别
    // 3. L1 文件名/路径规则 -> 起播 0ms 生效
    // 4. L2B 高置信 VR180 尺寸/比例特征（如 5K-8K 2:1 或 /VR/ + 2:1）-> 无显式标签时精准兜底
    private var formatLockedByUserOrFolder: Boolean = false
    private var currentL1Match: VideoProjectionMatch = VideoProjectionMatch(
        format = VideoFormatSpec(),
        explicitMatch = false,
        hasSoftVrHint = false
    )
    private var containerAutoDetectionApplied: Boolean = false
    private var latestTrackStereoMode: Int = Format.NO_VALUE
    private var latestTrackProjectionData: ByteArray? = null
    private var latestTrackMetadataHints: List<String> = emptyList()

    private var rawVideoWidth: Int = 0
    private var rawVideoHeight: Int = 0
    private var rawPixelWidthHeightRatio: Float = 1f
    private var rawUnappliedRotationDegrees: Int = 0

    private var positionTickerJob: Job? = null
    private var bufferingMonitorJob: Job? = null
    private var recoveryJob: Job? = null
    private var audioRouteKickJob: Job? = null
    private var pendingMixerKickRestore: PlaybackVolumeMapping? = null
    private var hasTriggeredStereoKickForSession: Boolean = false
    @Volatile
    private var activeVideoDecoderName: String = ""
    @Volatile
    private var activeVideoDecoderIsDolbyHardware: Boolean = false
    private var hasUsedLibassInSession: Boolean = false
    private var isReleased: Boolean = false

    private val playbackGeneration = AtomicLong(0L)
    private val totalVideoBytesTransferred = AtomicLong(0L)
    private val windowVideoBytes = AtomicLong(0L)
    private val lastTerminalHttpStatus = AtomicInteger(0)
    private val lastAnyHttpStatus = AtomicInteger(0)

    private val playerListener = object : Player.Listener {

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _state.update {
                it.copy(
                    isPlaying = isPlaying,
                    positionMs = currentSafePositionMs(),
                    durationMs = currentSafeDurationMs()
                )
            }
            if (isPlaying) {
                startPositionTicker()
            } else {
                stopPositionTicker()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val duration = currentSafeDurationMs()
            val position = currentSafePositionMs()
            val currentGen = playbackGeneration.get()

            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    _state.update { current ->
                        current.copy(
                            isBuffering = true,
                            durationMs = duration,
                            positionMs = position,
                            playbackEnded = false,
                            playbackStatusDetail = current.playbackStatusDetail ?: "正在缓冲视频流..."
                        )
                    }
                    startBufferingMonitor(currentGen)
                }

                Player.STATE_READY -> {
                    stopBufferingMonitor()
                    _state.update { current ->
                        current.copy(
                            isBuffering = false,
                            durationMs = duration,
                            positionMs = position,
                            isRecoveringExpiredLink = false,
                            bufferingSpeedBytesPerSec = 0L,
                            playbackStatusDetail = null,
                            errorMessage = null,
                            playbackEnded = false
                        )
                    }
                }

                Player.STATE_ENDED -> {
                    stopBufferingMonitor()
                    stopPositionTicker()
                    _state.update { current ->
                        current.copy(
                            isPlaying = false,
                            isBuffering = false,
                            durationMs = duration,
                            positionMs = if (duration > 0L) duration else position,
                            isRecoveringExpiredLink = false,
                            bufferingSpeedBytesPerSec = 0L,
                            playbackStatusDetail = null,
                            playbackEnded = true
                        )
                    }
                    if (!hasNotifiedPlaybackEnded) {
                        hasNotifiedPlaybackEnded = true
                        currentOnPlaybackEnded?.invoke()
                    }
                }

                Player.STATE_IDLE -> {
                    stopBufferingMonitor()
                    stopPositionTicker()
                    _state.update { current ->
                        current.copy(
                            isBuffering = current.isRecoveringExpiredLink,
                            bufferingSpeedBytesPerSec = 0L
                        )
                    }
                }
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            val audio = mutableListOf<PlayerTrackItem>()
            val subtitles = mutableListOf<PlayerTrackItem>()

            var selectedVideoFormat: Format? = null
            var activeLibassSelected = false
            tracks.groups.forEachIndexed { groupIndex, group ->
                when (group.type) {
                    C.TRACK_TYPE_VIDEO -> {
                        for (trackIndex in 0 until group.length) {
                            if (group.isTrackSelected(trackIndex)) {
                                selectedVideoFormat = group.getTrackFormat(trackIndex)
                                break
                            }
                        }
                        if (selectedVideoFormat == null && group.length > 0) {
                            selectedVideoFormat = group.getTrackFormat(0)
                        }
                    }

                    C.TRACK_TYPE_AUDIO -> {
                        for (trackIndex in 0 until group.length) {
                            if (!group.isTrackSupported(trackIndex)) continue
                            val format = group.getTrackFormat(trackIndex)
                            audio.add(
                                PlayerTrackItem(
                                    id = trackId(C.TRACK_TYPE_AUDIO, groupIndex, trackIndex),
                                    label = buildTrackLabel(format, C.TRACK_TYPE_AUDIO, audio.size + 1),
                                    language = format.language.orEmpty(),
                                    groupIndex = groupIndex,
                                    trackIndex = trackIndex,
                                    isSelected = group.isTrackSelected(trackIndex),
                                    codecTag = TrackDisplayFormatter.formatAudioCodecTag(
                                        format.sampleMimeType,
                                        format.codecs
                                    ),
                                    channelTag = TrackDisplayFormatter.formatChannelTag(format.channelCount)
                                )
                            )
                        }
                    }

                    C.TRACK_TYPE_TEXT -> {
                        for (trackIndex in 0 until group.length) {
                            if (!group.isTrackSupported(trackIndex)) continue
                            val format = group.getTrackFormat(trackIndex)
                            val isSelected = group.isTrackSelected(trackIndex)
                            if (isSelected && isAssSubtitleFormat(format)) {
                                activeLibassSelected = true
                            }
                            subtitles.add(
                                PlayerTrackItem(
                                    id = trackId(C.TRACK_TYPE_TEXT, groupIndex, trackIndex),
                                    label = buildTrackLabel(format, C.TRACK_TYPE_TEXT, subtitles.size + 1),
                                    language = format.language.orEmpty(),
                                    groupIndex = groupIndex,
                                    trackIndex = trackIndex,
                                    isSelected = isSelected,
                                    codecTag = TrackDisplayFormatter.formatSubtitleCodecTag(
                                        format.sampleMimeType,
                                        format.codecs
                                    ),
                                    isExternal = format.id?.startsWith("ext_") == true
                                )
                            )
                        }
                    }
                }
            }

            val activeAssHandler = playerComponents?.assHandler
            if (activeLibassSelected ||
                activeAssHandler?.render != null ||
                activeAssHandler?.track != null ||
                activeAssHandler?.hasTracks() == true
            ) {
                hasUsedLibassInSession = true
            }

            _state.update {
                it.copy(
                    audioTracks = audio,
                    subtitleTracks = subtitles,
                    hasActiveLibassTrack = activeLibassSelected,
                    currentSubtitleText = if (activeLibassSelected) "" else it.currentSubtitleText,
                    subtitleCues = if (activeLibassSelected) emptyList() else it.subtitleCues
                )
            }

            selectedVideoFormat?.let { videoFormat ->
                updateDetectedVideoColorInfo(videoFormat, source = "tracks")
                inspectVideoFormatForVrAutoDetection(videoFormat)
            }
        }

        override fun onCues(cueGroup: CueGroup) {
            if (_state.value.hasActiveLibassTrack) {
                if (_state.value.currentSubtitleText.isEmpty() && _state.value.subtitleCues.isEmpty()) {
                    return
                }
                _state.update {
                    it.copy(
                        currentSubtitleText = "",
                        subtitleCues = emptyList()
                    )
                }
                return
            }
            val styledCues = SubtitleCueMapper.fromMedia3Cues(cueGroup.cues)
            val combinedText = styledCues
                .mapNotNull { cue -> cue.plainText.trim().takeIf { it.isNotEmpty() } }
                .joinToString("\n")

            _state.update {
                if (it.currentSubtitleText == combinedText && it.subtitleCues == styledCues) {
                    it
                } else {
                    it.copy(
                        currentSubtitleText = combinedText,
                        subtitleCues = styledCues
                    )
                }
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width <= 0 || videoSize.height <= 0) return
            rawVideoWidth = videoSize.width
            rawVideoHeight = videoSize.height
            rawPixelWidthHeightRatio = videoSize.pixelWidthHeightRatio
            @Suppress("DEPRECATION")
            val rotation = videoSize.unappliedRotationDegrees
            rawUnappliedRotationDegrees = rotation
            recomputeVideoAspectState(logChange = true)
            evaluateVrAutoDetectionFromCurrentSignals(
                width = rawVideoWidth,
                height = rawVideoHeight,
                pixelWidthHeightRatio = rawPixelWidthHeightRatio,
                rotationDegrees = rawUnappliedRotationDegrees
            )
        }

        override fun onPlayerError(error: PlaybackException) {
            stopBufferingMonitor()
            val httpException = findInvalidResponseCodeException(error)
            val anyHttpException = httpException ?: findHttpDataSourceException(error)
            val statusCode = httpException?.responseCode
            val failedHttpUri = anyHttpException?.dataSpec?.uri?.toString()
            val refreshCallback = currentRefreshCallback
            val lastPositionMs = currentSafePositionMs()
                .takeIf { it > 0L }
                ?: _state.value.positionMs.coerceAtLeast(0L)

            // 1. 外挂字幕安全降级：仅当异常明确指向外挂字幕 URL（HTTP/网络/超时）、字幕解码/合并失败
            //    或非视频 HTTP 导致的内容解析损坏时才剥离外挂字幕重试，绝不因视频解码器/音频/视频网络故障误杀有效字幕。
            val shouldStripSubtitles = shouldDowngradeExternalSubtitlesOnError(
                errorCode = error.errorCode,
                activeSubtitleUrls = activeSubtitleUrls,
                subtitlesStrippedForSession = subtitlesStrippedForSession,
                failedHttpUri = failedHttpUri,
                hasSubtitleCause = hasSubtitleSpecificCause(error),
                causeMentionsSubtitleUrl = causeChainMentionsAnyUrl(error, activeSubtitleUrls)
            )
            if (shouldStripSubtitles) {
                subtitlesStrippedForSession = true
                logger.log(
                    TAG,
                    "External subtitle failure [${error.errorCodeName}, http=${statusCode ?: 0}]; retrying video-only"
                )
                prepareCurrentCandidate(
                    isRecovery = false,
                    resumePositionOverrideMs = lastPositionMs,
                    statusOverride = "外挂字幕不可用，已切换纯视频播放..."
                )
                return
            }

            // 2. 过期直链自愈（HTTP 401/403/410）
            if (statusCode != null &&
                expiredStreamRecovery.isExpiredStatusCode(statusCode) &&
                refreshCallback != null &&
                expiredStreamRecovery.canRetry()
            ) {
                logger.log(
                    TAG,
                    "Detected expired stream HTTP $statusCode at ${lastPositionMs}ms; attempting recovery"
                )
                triggerExpiredLinkRecovery(statusCode, lastPositionMs, refreshCallback)
                return
            }

            // 3. 记录当前路线脱敏失败原因并切换下一条备用流（Direct/STRM -> /original -> Static -> Transcode）
            val resolvedHttpCode = statusCode ?: effectiveHttpStatusCode()
            recordCandidateFailure(
                index = candidateIndex,
                httpCode = resolvedHttpCode,
                isTimeout = false,
                error = error
            )
            if (tryAdvanceToNextCandidate(
                    reasonTag = "${error.errorCodeName}/http=$resolvedHttpCode",
                    resumePositionMs = lastPositionMs,
                    statusPrefix = "主源不可用，正在尝试备用方式"
                )
            ) {
                return
            }

            // 4. 全部自愈与备用线路均耗尽，停止转圈并给出明确脱敏中文原因（含主源真实原因）
            logger.log(
                TAG,
                "Playback error [${error.errorCodeName}] http=$resolvedHttpCode chain=${candidateFailureReasons.joinToString(" -> ")}"
            )
            stopPositionTicker()
            val message = formatExhaustedFailureSummary(buildErrorMessage(error, httpException))
            _state.update {
                it.copy(
                    isPlaying = false,
                    isBuffering = false,
                    isRecoveringExpiredLink = false,
                    bufferingSpeedBytesPerSec = 0L,
                    playbackStatusDetail = message,
                    errorMessage = message
                )
            }
        }
    }

    private val analyticsListener = object : AnalyticsListener {
        override fun onVideoDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long
        ) {
            val expectedGen = playbackGeneration.get()
            activeVideoDecoderName = decoderName
            val isDolbyHw = VideoColorDetector.isDolbyVisionHardwareDecoder(decoderName)
            activeVideoDecoderIsDolbyHardware = isDolbyHw
            logger.log(
                TAG,
                "Video decoder initialized: name=$decoderName, dolbyHwToneMap=$isDolbyHw"
            )
            if (isDolbyHw) {
                scope.launch {
                    if (!isReleased && playbackGeneration.get() == expectedGen && _state.value.isActive) {
                        val updated = VideoColorDetector.withHardwareToneMapped(
                            _state.value.videoColorInfo,
                            isHardwareToneMapped = true
                        )
                        mergeDetectedVideoColorInfo(
                            incoming = updated,
                            source = "dolbyDecoder($decoderName)",
                            expectedGeneration = expectedGen
                        )
                    }
                }
            }
        }

        override fun onVideoInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?
        ) {
            updateDetectedVideoColorInfo(format, source = "decoder")
        }

        override fun onAudioTrackInitialized(
            eventTime: AnalyticsListener.EventTime,
            audioTrackConfig: AudioSink.AudioTrackConfig
        ) {
            // Quest 3 Horizon OS 已知系统混音限制（多款 VR 播放器同类现象）：
            // 仅在每次打开视频起播、首个 AudioTrack 就绪时执行一次音频路由刷新，
            // 严禁在快进/快退/暂停恢复重建 AudioTrack 时重复触发，避免频繁弹出系统音量条。
            if (!hasTriggeredStereoKickForSession) {
                hasTriggeredStereoKickForSession = true
                scheduleQuestStereoMixerKick(
                    reason = "initialTrackInit(ch=${audioTrackConfig.channelConfig},sr=${audioTrackConfig.sampleRate})"
                )
            }
        }
    }

    init {
        refreshInitialSystemVolumeAsync()
    }

    /**
     * 在主线程空闲时机（如首帧后通过 `IdleHandler` 或延迟任务）按需预热 ExoPlayer / RenderersFactory /
     * 系统音量步进缓存，确保冷启动首帧零阻塞，同时首次点播影片秒开。
     * - 已初始化或已释放时零开销直接返回；
     * - 非主线程调用时自动切回主线程 Looper 创建 ExoPlayer 与绑定 AssHandler。
     */
    fun warmupIfNeeded() {
        if (isReleased) return
        volumeIpcCoordinator.warmupAsync()
        if (playerComponents != null) return
        val mainLooper = runCatching { Looper.getMainLooper() }.getOrNull()
        if (mainLooper != null && Looper.myLooper() != mainLooper) {
            postToMainThread {
                if (!isReleased && playerComponents == null) {
                    ensurePlayerInitialized()
                }
            }
            return
        }
        ensurePlayerInitialized()
    }

    private fun ensurePlayerInitialized(): LazyPlayerComponents? {
        if (isReleased) return null
        playerComponents?.let { return it }

        val mainLooper = runCatching { Looper.getMainLooper() }.getOrNull()
        check(mainLooper == null || Looper.myLooper() == mainLooper) {
            "SpatialPlaybackEngine ExoPlayer must be initialized on the main thread"
        }

        val initStartMs = SystemClock.elapsedRealtime()
        val handler = assHandler
        val subtitleParserFactory = EnhancedSubtitleParserFactory(
            assHandler = handler,
            onLibassTrackCreated = { track ->
                createdLibassTracks.add(track)
            }
        )

        val renderersFactory = object : DefaultRenderersFactory(context) {
            override fun buildVideoRenderers(
                context: Context,
                extensionRendererMode: Int,
                mediaCodecSelector: MediaCodecSelector,
                enableDecoderFallback: Boolean,
                eventHandler: Handler,
                eventListener: VideoRendererEventListener,
                allowedVideoJoiningTimeMs: Long,
                out: ArrayList<Renderer>
            ) {
                val builder = MediaCodecVideoRenderer.Builder(context)
                    .setCodecAdapterFactory(codecAdapterFactory)
                    .setMediaCodecSelector(mediaCodecSelector)
                    .setAllowedJoiningTimeMs(allowedVideoJoiningTimeMs)
                    .setEnableDecoderFallback(enableDecoderFallback)
                    .setEventHandler(eventHandler)
                    .setEventListener(eventListener)
                    .setMaxDroppedFramesToNotify(MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY)
                out.add(
                    object : MediaCodecVideoRenderer(builder) {
                        override fun onOutputFormatChanged(format: Format, outputMediaFormat: MediaFormat?) {
                            super.onOutputFormatChanged(format, outputMediaFormat)
                            val expectedGen = playbackGeneration.get()
                            if (outputMediaFormat != null) {
                                val transfer = if (outputMediaFormat.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) {
                                    outputMediaFormat.getInteger(MediaFormat.KEY_COLOR_TRANSFER)
                                } else {
                                    Format.NO_VALUE
                                }
                                val standard = if (outputMediaFormat.containsKey(MediaFormat.KEY_COLOR_STANDARD)) {
                                    outputMediaFormat.getInteger(MediaFormat.KEY_COLOR_STANDARD)
                                } else {
                                    Format.NO_VALUE
                                }
                                val range = if (outputMediaFormat.containsKey(MediaFormat.KEY_COLOR_RANGE)) {
                                    outputMediaFormat.getInteger(MediaFormat.KEY_COLOR_RANGE)
                                } else {
                                    Format.NO_VALUE
                                }
                                val codecName = codecInfo?.name?.takeIf { it.isNotBlank() }
                                val decoderNameNow = codecName ?: activeVideoDecoderName
                                val isDolbyHwNow = if (codecName != null) {
                                    VideoColorDetector.isDolbyVisionHardwareDecoder(codecName)
                                } else {
                                    activeVideoDecoderIsDolbyHardware
                                }
                                if (codecName != null) {
                                    activeVideoDecoderName = codecName
                                    activeVideoDecoderIsDolbyHardware = isDolbyHwNow
                                }
                                val bitHint = format.colorInfo?.lumaBitdepth?.takeIf { it > 0 } ?: 8
                                val isDvHint = format.sampleMimeType.equals(MimeTypes.VIDEO_DOLBY_VISION, ignoreCase = true)
                                val detected = VideoColorDetector.fromMediaFormatValues(
                                    colorTransfer = transfer,
                                    colorStandard = standard,
                                    colorRange = range,
                                    bitDepthHint = bitHint,
                                    isDvHint = isDvHint
                                )
                                val effectiveDetected = if (detected != null && isDolbyHwNow) {
                                    VideoColorDetector.withHardwareToneMapped(detected, true)
                                } else {
                                    detected
                                }
                                logger.log(
                                    TAG,
                                    "Codec output format: decoder=${decoderNameNow.ifBlank { "unknown" }}, " +
                                        "mime=${format.sampleMimeType}, transfer=$transfer, standard=$standard, range=$range, " +
                                        "hwToneMapped=${effectiveDetected?.isHardwareToneMapped ?: isDolbyHwNow}"
                                )
                                if (effectiveDetected != null) {
                                    scope.launch {
                                        mergeDetectedVideoColorInfo(
                                            incoming = effectiveDetected,
                                            source = "codecOutput",
                                            expectedGeneration = expectedGen
                                        )
                                    }
                                }
                            }
                        }
                    }
                )
            }
        }
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)
            .withAssSupport(handler)

        val loadControl: LoadControl = AdaptiveCinemaLoadControl(
            delegate = DefaultLoadControl.Builder()
                .setAllocator(DefaultAllocator(true, ALLOCATOR_SEGMENT_BYTES))
                .setBufferDurationsMs(
                    MIN_BUFFER_MS,
                    MAX_BUFFER_MS,
                    BUFFER_FOR_PLAYBACK_MS,
                    BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
                )
                .setBackBuffer(BACK_BUFFER_MS, true)
                .setTargetBufferBytes(TARGET_BUFFER_BYTES)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build(),
            baseRebufferMs = BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS.toLong()
        )

        val baseExtractorsFactory = DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)
            .setSubtitleParserFactory(subtitleParserFactory)

        // 保留所有默认解复用器顺序（含 URI/HTTP 响应头嗅探排序），将 MatroskaExtractor 替换为支持 MKV 内嵌字体与原生 libass 轨提取的 AssMatroskaExtractor
        val extractorsFactory = object : ExtractorsFactory {
            private fun replaceMatroskaWithAss(extractors: Array<Extractor>): Array<Extractor> {
                for (index in extractors.indices) {
                    if (extractors[index] is MatroskaExtractor) {
                        extractors[index] = AssMatroskaExtractor(subtitleParserFactory, handler)
                    }
                }
                return extractors
            }

            override fun createExtractors(): Array<Extractor> =
                replaceMatroskaWithAss(baseExtractorsFactory.createExtractors())

            override fun createExtractors(
                uri: Uri,
                responseHeaders: Map<String, List<String>>
            ): Array<Extractor> =
                replaceMatroskaWithAss(baseExtractorsFactory.createExtractors(uri, responseHeaders))
        }

        // 显式声明影院立体声媒体音频属性并禁用 Android 14 系统虚拟空间化（SPATIALIZATION_BEHAVIOR_NEVER），
        // 防止 Quest 3 Horizon OS 将刚起播的立体声/多声道 AudioTrack 误混成干瘪单声道
        val mediaAudioAttributes: AudioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .setSpatializationBehavior(C.SPATIALIZATION_BEHAVIOR_NEVER)
            .build()

        val player = ExoPlayer.Builder(context, renderersFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(mediaAudioAttributes, true)
            .build()

        player.setSeekParameters(SeekParameters.CLOSEST_SYNC)
        player.setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
        player.addListener(playerListener)
        player.addAnalyticsListener(analyticsListener)
        player.setVideoFrameMetadataListener(videoFrameMetadataListener)
        handler.init(player)

        pendingPlayerGain?.let { gain ->
            player.volume = gain
        }

        val components = LazyPlayerComponents(
            assHandler = handler,
            subtitleParserFactory = subtitleParserFactory,
            extractorsFactory = extractorsFactory,
            exoPlayer = player
        )
        playerComponents = components

        val initCostMs = (SystemClock.elapsedRealtime() - initStartMs).coerceAtLeast(0L)
        logger.log(TAG, "Lazy-initialized ExoPlayer pipeline in ${initCostMs}ms")
        return components
    }

    private fun postToMainThread(block: () -> Unit) {
        if (isReleased) return
        val handler = mainHandler
        if (handler != null) {
            handler.post {
                if (!isReleased) {
                    block()
                }
            }
        } else {
            scope.launch {
                if (!isReleased) {
                    block()
                }
            }
        }
    }

    private fun applyPlayerGain(gain: Float) {
        val clampedGain = gain.coerceIn(0f, 1f)
        pendingPlayerGain = clampedGain
        playerComponents?.exoPlayer?.volume = clampedGain
    }

    private fun refreshInitialSystemVolumeAsync() {
        val expectedVersion = volumeMutationVersion.get()
        volumeIpcCoordinator.readSystemVolumeAsync { _, _, systemPercent ->
            if (isReleased || volumeMutationVersion.get() != expectedVersion) return@readSystemVolumeAsync
            postToMainThread {
                if (!isReleased && volumeMutationVersion.get() == expectedVersion && !_state.value.isActive) {
                    _state.update { current ->
                        if (current.isActive || current.volumePercent == systemPercent) {
                            current
                        } else {
                            current.copy(volumePercent = systemPercent)
                        }
                    }
                }
            }
        }
    }

    fun setOnPostSeekVideoFrameListener(listener: (() -> Unit)?) {
        onPostSeekVideoFrameListener = listener
    }

    private fun updateDetectedVideoColorInfo(format: Format, source: String) {
        val detected = VideoColorDetector.detect(
            colorInfo = format.colorInfo,
            sampleMimeType = format.sampleMimeType,
            codecs = format.codecs
        )
        // 若此前已从容器、解码器或 SurfaceTexture DataSpace 识别出真 HDR，不因缺省 ColorInfo 回调回退
        if (_state.value.videoColorInfo.isHdr && !detected.isHdr && format.colorInfo == null) {
            return
        }
        mergeDetectedVideoColorInfo(detected, source)
    }

    /**
     * 供 `VideoAmbientSurfaceTee`（API 33+ `SurfaceTexture.getDataSpace()`）或硬件解码器输出回调上报真实帧级 HDR 元数据。
     */
    fun reportHardwareVideoColorInfo(
        detected: DetectedVideoColorInfo,
        source: String = "surfaceDataSpace",
        expectedGeneration: Long = playbackGeneration.get()
    ) {
        if (isReleased) return
        scope.launch {
            if (!isReleased && playbackGeneration.get() == expectedGeneration && _state.value.isActive) {
                mergeDetectedVideoColorInfo(detected, source, expectedGeneration)
            }
        }
    }

    private fun mergeDetectedVideoColorInfo(
        incoming: DetectedVideoColorInfo,
        source: String,
        expectedGeneration: Long = playbackGeneration.get()
    ) {
        if (isReleased || playbackGeneration.get() != expectedGeneration || !_state.value.isActive) {
            return
        }
        val previous = _state.value.videoColorInfo
        val merged = VideoColorDetector.merge(previous, incoming)
        if (merged != previous) {
            _state.update { it.copy(videoColorInfo = merged) }
            logger.log(
                TAG,
                "Video color ($source): badge=${merged.badge.ifBlank { "SDR" }}, " +
                    "transfer=${merged.colorTransfer}, space=${merged.colorSpace}, " +
                    "bitDepth=${merged.bitDepth}, isHdr=${merged.isHdr}, hwToneMapped=${merged.isHardwareToneMapped}"
            )
        }
    }

    fun attachSurface(surface: Surface?) {
        if (isReleased) return
        if (surface == null) {
            val wasNonNull = currentSurface != null
            currentSurface = null
            surfaceNeedsRebind = false
            playerComponents?.exoPlayer?.setVideoSurface(null)
            if (wasNonNull) {
                logger.log(TAG, "Detached video surface (null)")
            }
            return
        }
        if (!surface.isValid) {
            logger.log(TAG, "Ignored invalid video surface")
            return
        }
        val isSame = surface === currentSurface
        val existingPlayer = playerComponents?.exoPlayer
        if (isSame && !surfaceNeedsRebind && existingPlayer != null) return
        currentSurface = surface
        surfaceNeedsRebind = false
        val player = (existingPlayer ?: ensurePlayerInitialized()?.exoPlayer) ?: return
        player.setVideoSurface(surface)
        logger.log(TAG, "Attached video surface=true (rebind=$isSame)")
    }

    fun clearSurface(surface: Surface?) {
        if (isReleased) return
        val player = playerComponents?.exoPlayer
        if (surface == null) {
            currentSurface = null
            surfaceNeedsRebind = true
            player?.clearVideoSurface()
            logger.log(TAG, "Cleared video surface (forced)")
        } else if (surface === currentSurface) {
            currentSurface = null
            surfaceNeedsRebind = true
            player?.clearVideoSurface(surface)
            logger.log(TAG, "Cleared active video surface")
        }
    }

    fun play(
        spec: PlaybackSpec,
        onRefreshExpiredSpec: (suspend () -> Result<PlaybackSpec>)? = null,
        onPlaybackEnded: (() -> Unit)? = null,
        formatOverride: VideoFormatSpec? = null,
        onAutoDetectedFormat: ((VideoFormatSpec, String) -> Unit)? = null
    ) {
        if (isReleased) return
        recoveryJob?.cancel()
        recoveryJob = null
        audioRouteKickJob?.cancel()
        audioRouteKickJob = null
        restorePendingMixerKickIfNeeded()
        hasTriggeredStereoKickForSession = false
        activeVideoDecoderName = ""
        activeVideoDecoderIsDolbyHardware = false
        lastRenderedVideoPtsUs.set(C.TIME_UNSET)
        pendingSeekTargetUs.set(C.TIME_UNSET)
        stopBufferingMonitor()
        expiredStreamRecovery.reset()

        currentRefreshCallback = onRefreshExpiredSpec
        currentOnPlaybackEnded = onPlaybackEnded
        currentOnAutoDetectedFormat = onAutoDetectedFormat
        hasNotifiedPlaybackEnded = false
        currentBaseSpec = spec
        candidateStreamUrls = buildCandidateUrls(spec)
        candidateIndex = 0
        candidateFailureReasons.clear()
        subtitlesStrippedForSession = false
        resetRawVideoSizeState()
        ensurePlayerInitialized() ?: return
        syncInitialVolumeForSession()

        // 严格重置本次播放会话的自动 VR 识别状态
        formatLockedByUserOrFolder = formatOverride != null
        containerAutoDetectionApplied = false
        latestTrackStereoMode = Format.NO_VALUE
        latestTrackProjectionData = null
        latestTrackMetadataHints = emptyList()

        val l1Match = resolveVideoFormatDetailed(spec)
        currentL1Match = l1Match
        val resolvedFormat = formatOverride ?: l1Match.format
        prepareCurrentCandidate(
            formatOverride = resolvedFormat,
            isRecovery = false,
            resetVideoAspectState = true,
            resumePositionOverrideMs = spec.startPositionMs,
            statusOverride = "正在连接视频流..."
        )
    }

    fun togglePlayPause() {
        if (isReleased) return
        val player = playerComponents?.exoPlayer ?: return
        when {
            player.playbackState == Player.STATE_ENDED -> {
                hasNotifiedPlaybackEnded = false
                _state.update { it.copy(playbackEnded = false) }
                player.seekTo(0L)
                player.play()
            }
            player.isPlaying -> pause()
            else -> play()
        }
    }

    fun play() {
        if (isReleased) return
        playerComponents?.exoPlayer?.play()
    }

    fun pause() {
        if (isReleased) return
        val player = playerComponents?.exoPlayer ?: return
        player.pause()
        _state.update { it.copy(positionMs = currentSafePositionMs()) }
    }

    fun seekTo(positionMs: Long) {
        if (isReleased) return
        val player = playerComponents?.exoPlayer ?: return
        val prevPosMs = currentSafePositionMs()
        val duration = currentSafeDurationMs()
        val clamped = if (duration > 0L) {
            positionMs.coerceIn(0L, duration)
        } else {
            positionMs.coerceAtLeast(0L)
        }
        if (duration <= 0L || clamped < duration) {
            hasNotifiedPlaybackEnded = false
        }
        if (abs(clamped - prevPosMs) >= 400L) {
            pendingSeekTargetUs.set(clamped * 1_000L)
        }
        player.seekTo(clamped)
        if (_state.value.hasActiveLibassTrack && assHandlerLazy.isInitialized()) {
            assHandler.videoTimeCallback?.invoke(clamped * 1_000L)
        }
        _state.update { it.copy(positionMs = clamped, playbackEnded = false) }
    }

    fun seekBy(deltaMs: Long) {
        if (isReleased) return
        if (playerComponents == null) return
        seekTo(currentSafePositionMs() + deltaMs)
    }

    /**
     * 1% 级精细调节播放音量（混合系统媒体流步进 + ExoPlayer 浮点微调，0%–100% 逐 1% 平滑生效）。
     */
    fun adjustVolumePercent(deltaPercent: Int): Int {
        val current = _state.value.volumePercent
        return setVolumePercent(current + deltaPercent)
    }

    fun setVolumePercent(percent: Int): Int {
        val clamped = percent.coerceIn(0, 100)
        if (isReleased) return clamped
        val mutationVersion = volumeMutationVersion.incrementAndGet()
        pendingMixerKickRestore = null
        audioRouteKickJob?.cancel()
        audioRouteKickJob = null
        hasTriggeredStereoKickForSession = true
        hasModifiedSystemVolume = true

        val cachedMaxSteps = volumeIpcCoordinator.cachedMaxStepsOrZero()
        if (cachedMaxSteps > 0) {
            val mapping = PlaybackVolumeMapper.mapPercentToSteps(
                volumePercent = clamped,
                maxSystemSteps = cachedMaxSteps
            )
            applyPlayerGain(mapping.playerGain)
            _state.update { it.copy(volumePercent = mapping.clampedPercent) }
            volumeIpcCoordinator.enqueueTargetStep(mapping.systemStep)
            return mapping.clampedPercent
        }

        // 冷启动初期后台尚未缓存 maxSteps 时，主线程零阻塞先行应用软增益，后台按最新百分比合帧落盘并回补软增益
        applyPlayerGain(clamped / 100f)
        _state.update { it.copy(volumePercent = clamped) }
        volumeIpcCoordinator.enqueueTargetPercent(clamped) { resolvedGain ->
            if (!isReleased && volumeMutationVersion.get() == mutationVersion) {
                postToMainThread {
                    if (!isReleased && volumeMutationVersion.get() == mutationVersion) {
                        applyPlayerGain(resolvedGain)
                    }
                }
            }
        }
        return clamped
    }

    private fun restorePendingMixerKickIfNeeded(applyExoVolume: Boolean = true) {
        val pending = pendingMixerKickRestore ?: return
        pendingMixerKickRestore = null
        hasModifiedSystemVolume = true
        volumeIpcCoordinator.enqueueTargetStep(pending.systemStep)
        if (applyExoVolume) {
            runCatching {
                applyPlayerGain(pending.playerGain)
            }
        }
    }

    /**
     * 静默执行一次「等响度补偿」的 1 档系统媒体流音量触发 + 回位（`flags = 0`，不弹系统音量条、无听感跳变）：
     * 专治 Meta Quest 3 Horizon OS 起播 AudioTrack 初期落入异常单声道、必须手动动一下音量才恢复立体声的底层路由问题。
     */
    private fun scheduleQuestStereoMixerKick(reason: String) {
        if (isReleased) return
        val expectedGen = playbackGeneration.get()
        audioRouteKickJob?.cancel()
        restorePendingMixerKickIfNeeded()
        audioRouteKickJob = scope.launch {
            delay(QUEST_AUDIO_KICK_INITIAL_DELAY_MS)
            if (isReleased || playbackGeneration.get() != expectedGen || !_state.value.isActive) return@launch
            val currentPct = _state.value.volumePercent
            if (currentPct <= 0) return@launch
            val maxSteps = volumeIpcCoordinator.cachedMaxStepsOrZero()
            if (maxSteps <= 1) return@launch

            val targetMapping = PlaybackVolumeMapper.mapPercentToSteps(currentPct, maxSteps)
            val baseStep = targetMapping.systemStep.coerceIn(1, maxSteps)
            val kickStep = if (baseStep < maxSteps) baseStep + 1 else (baseStep - 1).coerceAtLeast(1)
            if (kickStep == baseStep) return@launch

            // 按步进比反向微调 ExoPlayer 浮点增益，保证 35ms 刷新瞬间耳感响度恒定无跳变
            val compensatedGain = (targetMapping.playerGain * (baseStep.toFloat() / kickStep.toFloat()))
                .coerceIn(0.02f, 1.0f)

            pendingMixerKickRestore = targetMapping
            hasModifiedSystemVolume = true
            runCatching {
                applyPlayerGain(compensatedGain)
            }
            volumeIpcCoordinator.enqueueTargetStep(kickStep, forceApply = true)
            try {
                delay(QUEST_AUDIO_KICK_HOLD_MS)
            } finally {
                if (pendingMixerKickRestore === targetMapping) {
                    pendingMixerKickRestore = null
                    if (!isReleased) {
                        volumeIpcCoordinator.enqueueTargetStep(targetMapping.systemStep)
                        runCatching {
                            applyPlayerGain(targetMapping.playerGain)
                        }
                    }
                }
            }
            if (isReleased || playbackGeneration.get() != expectedGen || !_state.value.isActive) return@launch
            logger.log(TAG, "Applied Quest stereo mixer route refresh ($reason, step=$baseStep->$kickStep->$baseStep)")
        }
    }

    private fun syncInitialVolumeForSession() {
        val syncVersion = volumeMutationVersion.incrementAndGet()
        hasModifiedSystemVolume = true
        if (_state.value.isActive) {
            val activePct = _state.value.volumePercent
            val cachedMaxSteps = volumeIpcCoordinator.cachedMaxStepsOrZero()
            if (cachedMaxSteps > 0) {
                val mapping = PlaybackVolumeMapper.mapPercentToSteps(activePct, cachedMaxSteps)
                applyPlayerGain(mapping.playerGain)
                _state.update { it.copy(volumePercent = mapping.clampedPercent) }
                volumeIpcCoordinator.enqueueTargetStep(mapping.systemStep)
            } else {
                applyPlayerGain(activePct / 100f)
                volumeIpcCoordinator.enqueueTargetPercent(activePct) { resolvedGain ->
                    if (!isReleased && volumeMutationVersion.get() == syncVersion) {
                        postToMainThread {
                            if (!isReleased && volumeMutationVersion.get() == syncVersion) {
                                applyPlayerGain(resolvedGain)
                            }
                        }
                    }
                }
            }
            return
        }

        // 全新播放会话：先用缓存值零延迟初始化软增益，同时在后台 MediaLib-AudioIpc 线程同步设备物理音量键变化
        val cachedMaxSteps = volumeIpcCoordinator.cachedMaxStepsOrZero()
        val optimisticPct = _state.value.volumePercent
        if (cachedMaxSteps > 0) {
            val optimisticMapping = PlaybackVolumeMapper.mapPercentToSteps(optimisticPct, cachedMaxSteps)
            applyPlayerGain(optimisticMapping.playerGain)
        } else {
            applyPlayerGain(optimisticPct / 100f)
        }

        volumeIpcCoordinator.syncSessionVolumeAsync(
            shouldStillApply = { !isReleased && volumeMutationVersion.get() == syncVersion },
            onSynced = { mapping ->
                postToMainThread {
                    if (!isReleased && volumeMutationVersion.get() == syncVersion) {
                        applyPlayerGain(mapping.playerGain)
                        _state.update { it.copy(volumePercent = mapping.clampedPercent) }
                    }
                }
            }
        )
    }

    private fun restoreSystemVolumeAfterPlayback(finalPercent: Int) {
        val restoreVersion = volumeMutationVersion.incrementAndGet()
        if (hasModifiedSystemVolume) {
            hasModifiedSystemVolume = false
            volumeIpcCoordinator.enqueueRestoreVolume(
                finalPercent = finalPercent,
                shouldStillApply = { !isReleased && volumeMutationVersion.get() == restoreVersion }
            )
        }
        applyPlayerGain(1f)
    }

    fun selectAudioTrack(trackId: String) {
        if (isReleased) return
        val player = playerComponents?.exoPlayer ?: return
        val target = _state.value.audioTracks.firstOrNull { it.id == trackId } ?: return
        val group = player.currentTracks.groups.getOrNull(target.groupIndex) ?: return
        if (group.type != C.TRACK_TYPE_AUDIO || target.trackIndex !in 0 until group.length) return

        val updatedParams = player.trackSelectionParameters
            .buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            .addOverride(TrackSelectionOverride(group.mediaTrackGroup, target.trackIndex))
            .build()
        player.trackSelectionParameters = updatedParams
        logger.log(TAG, "Selected audio track id=$trackId (${target.label})")
    }

    fun selectSubtitleTrack(trackId: String?) {
        if (isReleased) return
        val player = playerComponents?.exoPlayer
        if (trackId == null) {
            if (player != null) {
                val updatedParams = player.trackSelectionParameters
                    .buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    .build()
                player.trackSelectionParameters = updatedParams
            }
            _state.update {
                it.copy(
                    currentSubtitleText = "",
                    subtitleCues = emptyList(),
                    hasActiveLibassTrack = false
                )
            }
            logger.log(TAG, "Disabled subtitle track")
            return
        }

        if (player == null) return
        val target = _state.value.subtitleTracks.firstOrNull { it.id == trackId } ?: return
        val group = player.currentTracks.groups.getOrNull(target.groupIndex) ?: return
        if (group.type != C.TRACK_TYPE_TEXT || target.trackIndex !in 0 until group.length) return

        val updatedParams = player.trackSelectionParameters
            .buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .addOverride(TrackSelectionOverride(group.mediaTrackGroup, target.trackIndex))
            .build()
        player.trackSelectionParameters = updatedParams
        logger.log(TAG, "Selected subtitle track id=$trackId (${target.label})")
    }

    fun setVideoFormat(format: VideoFormatSpec) {
        // 用户手动切换格式拥有最高优先级，锁定本次播放不再被容器/尺寸自动检测覆盖
        formatLockedByUserOrFolder = true
        _state.update { current ->
            val updatedAspect = computeCurrentDisplayAspectRatio(
                stereoLayout = format.stereoLayout,
                override = current.aspectOverride
            )
            current.copy(
                activeFormat = format,
                videoAspectRatio = updatedAspect
            )
        }
        logger.log(
            TAG,
            "Updated video format to projection=${format.projection}, stereo=${format.stereoLayout}, " +
                "ar=${formatAspectRatio(_state.value.videoAspectRatio)}"
        )
    }

    fun setAspectOverride(override: VideoAspectOverride) {
        _state.update { current ->
            val updatedAspect = computeCurrentDisplayAspectRatio(
                stereoLayout = current.activeFormat.stereoLayout,
                override = override
            )
            current.copy(
                aspectOverride = override,
                videoAspectRatio = updatedAspect
            )
        }
        logger.log(
            TAG,
            "Updated aspect override=$override, ar=${formatAspectRatio(_state.value.videoAspectRatio)}"
        )
    }

    fun stop() {
        if (isReleased) return
        val components = playerComponents
        val wasActive = _state.value.isActive
        val preservedVolumePercent = _state.value.volumePercent
        playbackGeneration.incrementAndGet()
        recoveryJob?.cancel()
        recoveryJob = null
        audioRouteKickJob?.cancel()
        audioRouteKickJob = null
        val hadPendingKick = pendingMixerKickRestore != null
        pendingMixerKickRestore = null
        if (hadPendingKick) {
            hasModifiedSystemVolume = true
        }
        hasTriggeredStereoKickForSession = false
        activeVideoDecoderName = ""
        activeVideoDecoderIsDolbyHardware = false
        lastRenderedVideoPtsUs.set(C.TIME_UNSET)
        pendingSeekTargetUs.set(C.TIME_UNSET)
        stopBufferingMonitor()
        stopPositionTicker()
        expiredStreamRecovery.reset()
        currentRefreshCallback = null
        currentOnPlaybackEnded = null
        currentOnAutoDetectedFormat = null
        currentBaseSpec = null
        formatLockedByUserOrFolder = false
        containerAutoDetectionApplied = false
        latestTrackStereoMode = Format.NO_VALUE
        latestTrackProjectionData = null
        latestTrackMetadataHints = emptyList()
        candidateStreamUrls = emptyList()
        candidateIndex = 0
        candidateFailureReasons.clear()
        subtitlesStrippedForSession = false
        activeSubtitleUrls = emptySet()
        hasNotifiedPlaybackEnded = false
        resetRawVideoSizeState()
        restoreSystemVolumeAfterPlayback(preservedVolumePercent)
        surfaceNeedsRebind = true

        if (components != null) {
            val handler = components.assHandler
            val prevAssRender = handler.render
            val prevAssTracks = snapshotLibassSessionTracks(handler)
            val hadLibassActivity = hasUsedLibassInSession ||
                prevAssRender != null ||
                prevAssTracks.isNotEmpty() ||
                handler.hasTracks()
            components.exoPlayer.stop()
            components.exoPlayer.clearMediaItems()
            releasePreviousLibassResources(
                handler = handler,
                prevRender = prevAssRender,
                prevTracks = prevAssTracks,
                hadLibassActivity = hadLibassActivity,
                expectedGeneration = playbackGeneration.get()
            )
        } else if (assHandlerLazy.isInitialized() && hasUsedLibassInSession) {
            val handler = assHandlerLazy.value
            val prevAssRender = handler.render
            val prevAssTracks = snapshotLibassSessionTracks(handler)
            releasePreviousLibassResources(
                handler = handler,
                prevRender = prevAssRender,
                prevTracks = prevAssTracks,
                hadLibassActivity = true,
                expectedGeneration = playbackGeneration.get()
            )
        }

        if (wasActive || components != null) {
            _state.value = PlayerUiState(volumePercent = preservedVolumePercent)
            logger.log(TAG, "Playback stopped")
        } else {
            _state.value = PlayerUiState(volumePercent = preservedVolumePercent)
        }
    }

    private fun snapshotLibassSessionTracks(handler: AssHandler): List<AssTrack> {
        val unique = Collections.newSetFromMap(IdentityHashMap<AssTrack, Boolean>())
        synchronized(createdLibassTracks) {
            unique.addAll(createdLibassTracks)
        }
        synchronized(handler) {
            handler.track?.let { unique.add(it) }
            readAssHandlerAvailableTracksLocked(handler)?.values?.let { unique.addAll(it) }
        }
        return unique.toList()
    }

    @Suppress("UNCHECKED_CAST")
    private fun readAssHandlerAvailableTracksLocked(handler: AssHandler): MutableMap<String, AssTrack>? =
        runCatching {
            assHandlerAvailableTracksField?.get(handler) as? MutableMap<String, AssTrack>
        }.getOrNull()

    private fun pruneStaleTracksFromHandler(handler: AssHandler, prevTracks: List<AssTrack>) {
        if (prevTracks.isEmpty()) return
        synchronized(createdLibassTracks) {
            prevTracks.forEach { createdLibassTracks.remove(it) }
        }
        synchronized(handler) {
            val map = readAssHandlerAvailableTracksLocked(handler) ?: return
            if (map.isEmpty()) return
            val iterator = map.entries.iterator()
            while (iterator.hasNext()) {
                val value = iterator.next().value
                if (prevTracks.any { it === value }) {
                    iterator.remove()
                }
            }
        }
    }

    private fun releasePreviousLibassResources(
        handler: AssHandler,
        prevRender: AssRender?,
        prevTracks: List<AssTrack>,
        hadLibassActivity: Boolean,
        expectedGeneration: Long
    ) {
        if (!hadLibassActivity) return
        hasUsedLibassInSession = false

        // 若 onMediaItemTransition 未触发（例如相同 MediaItem 重试或从空态 stop），先剔除残留旧轨索引，
        // 并绝不 release 仍由 assHandler.render 持有的 AssRender（否则 AssHandler.createRenderIfNeeded 会跳过重建导致永久僵尸）。
        pruneStaleTracksFromHandler(handler, prevTracks)

        val currentHandlerRender = handler.render
        val orphanRender = if (prevRender != null && prevRender !== currentHandlerRender) prevRender else null
        val liveRenderToDetach = if (prevRender != null && prevRender === currentHandlerRender) prevRender else null

        if (orphanRender == null && prevTracks.isEmpty() && liveRenderToDetach == null && !hadLibassActivity) {
            return
        }

        // 将所有需获取 Ass.lock 的原生释放与清字体操作串行卸载至后台线程，避免与渲染线程争锁卡顿主线程
        runCatching {
            libassCleanupExecutor.execute {
                if (liveRenderToDetach != null) {
                    synchronized(handler) {
                        if (!isReleased && handler.render === liveRenderToDetach) {
                            val activeTrack = handler.track
                            if (activeTrack == null || prevTracks.any { it === activeTrack }) {
                                runCatching { liveRenderToDetach.setTrack(null) }
                            }
                        }
                    }
                }
                if (orphanRender != null) {
                    runCatching { orphanRender.release() }
                }
                for (track in prevTracks) {
                    runCatching { track.release() }
                }
                synchronized(handler) {
                    if (!isReleased &&
                        playbackGeneration.get() == expectedGeneration &&
                        !handler.hasTracks()
                    ) {
                        runCatching { handler.ass.clearFont() }
                    }
                }
            }
        }
    }

    fun release() {
        if (isReleased) return
        isReleased = true
        playbackGeneration.incrementAndGet()
        volumeMutationVersion.incrementAndGet()
        recoveryJob?.cancel()
        recoveryJob = null
        audioRouteKickJob?.cancel()
        audioRouteKickJob = null
        val hadPendingKick = pendingMixerKickRestore != null
        pendingMixerKickRestore = null
        val shouldRestoreVolume = hasModifiedSystemVolume || hadPendingKick || _state.value.isActive
        hasModifiedSystemVolume = false
        val finalVolumePercent = _state.value.volumePercent
        if (shouldRestoreVolume) {
            // 先提交最后一次恢复系统音量任务，再优雅 shutdown()，不丢单且绝不阻塞主线程
            volumeIpcCoordinator.restoreVolumeAndShutdownAsync(finalVolumePercent)
        } else {
            volumeIpcCoordinator.shutdownWithoutRestore()
        }
        hasTriggeredStereoKickForSession = false
        activeVideoDecoderName = ""
        activeVideoDecoderIsDolbyHardware = false
        val hadLibassSession = hasUsedLibassInSession
        hasUsedLibassInSession = false
        stopBufferingMonitor()
        stopPositionTicker()
        currentRefreshCallback = null
        currentOnPlaybackEnded = null
        currentOnAutoDetectedFormat = null
        currentBaseSpec = null
        formatLockedByUserOrFolder = false
        containerAutoDetectionApplied = false
        latestTrackStereoMode = Format.NO_VALUE
        latestTrackProjectionData = null
        latestTrackMetadataHints = emptyList()
        currentSurface = null
        onPostSeekVideoFrameListener = null
        lastRenderedVideoPtsUs.set(C.TIME_UNSET)
        pendingSeekTargetUs.set(C.TIME_UNSET)

        val components = playerComponents
        playerComponents = null
        if (components != null) {
            val player = components.exoPlayer
            player.clearVideoFrameMetadataListener(videoFrameMetadataListener)
            player.removeListener(playerListener)
            player.removeListener(components.assHandler)
            player.removeAnalyticsListener(analyticsListener)
            player.release()
        }

        if (assHandlerLazy.isInitialized()) {
            val handler = assHandlerLazy.value
            runCatching { handler.renderCallback?.invoke(null) }
            handler.renderCallback = null
            handler.videoTimeCallback = null
            val remainingTracks = snapshotLibassSessionTracks(handler)
            createdLibassTracks.clear()
            val needsAsyncCleanup = libassCleanupExecutorLazy.isInitialized() ||
                hadLibassSession ||
                remainingTracks.isNotEmpty() ||
                handler.render != null ||
                handler.hasTracks()
            if (needsAsyncCleanup) {
                // 严格排在所有先前异步 track/render 释放任务之后再执行 assHandler.release()，确保先释放子句柄再释放 ASS_Library
                val scheduledFinalRelease = runCatching {
                    libassCleanupExecutor.execute {
                        for (track in remainingTracks) {
                            runCatching { track.release() }
                        }
                        runCatching { handler.release() }
                    }
                    libassCleanupExecutor.shutdown()
                    true
                }.getOrDefault(false)
                if (!scheduledFinalRelease) {
                    for (track in remainingTracks) {
                        runCatching { track.release() }
                    }
                    runCatching { handler.release() }
                }
            } else {
                // AssHandler 仅被 UI 读取过且未加载任何 libass 原生句柄时直接轻量释放，不额外拉起清理线程
                runCatching { handler.release() }
            }
        } else {
            createdLibassTracks.clear()
            if (libassCleanupExecutorLazy.isInitialized()) {
                runCatching { libassCleanupExecutorLazy.value.shutdown() }
            }
        }

        scope.cancel()
        logger.log(TAG, "SpatialPlaybackEngine released")
    }

    private fun prepareCurrentCandidate(
        formatOverride: VideoFormatSpec? = null,
        isRecovery: Boolean = false,
        resetVideoAspectState: Boolean = false,
        resumePositionOverrideMs: Long? = null,
        statusOverride: String? = null
    ) {
        val baseSpec = currentBaseSpec ?: return
        val activeUrl = candidateStreamUrls.getOrNull(candidateIndex) ?: baseSpec.streamUrl
        val effectiveStartMs = (resumePositionOverrideMs ?: baseSpec.startPositionMs).coerceAtLeast(0L)
        val effectiveHeaders = if (
            candidateIndex > 0 &&
            !isSameCandidateAuthority(baseSpec.streamUrl, activeUrl, baseSpec.loopbackRewriteHost)
        ) {
            baseSpec.requestHeaders.filterKeys { !RedirectAndUaOkHttpFactory.isSensitiveHeader(it) }
        } else {
            baseSpec.requestHeaders
        }
        val effectiveSpec = baseSpec.copy(
            streamUrl = activeUrl,
            requestHeaders = effectiveHeaders,
            startPositionMs = effectiveStartMs,
            externalSubtitles = if (subtitlesStrippedForSession) emptyList() else baseSpec.externalSubtitles
        )
        val targetFormat = formatOverride ?: _state.value.activeFormat

        prepareAndPlay(
            spec = effectiveSpec,
            format = targetFormat,
            isRecovery = isRecovery,
            resetVideoAspectState = resetVideoAspectState,
            statusOverride = statusOverride
        )
    }

    private fun prepareAndPlay(
        spec: PlaybackSpec,
        format: VideoFormatSpec,
        isRecovery: Boolean,
        resetVideoAspectState: Boolean = false,
        statusOverride: String? = null
    ) {
        val components = ensurePlayerInitialized() ?: return
        val player = components.exoPlayer
        val handler = components.assHandler

        stopBufferingMonitor()
        audioRouteKickJob?.cancel()
        audioRouteKickJob = null
        restorePendingMixerKickIfNeeded()
        val generation = playbackGeneration.incrementAndGet()
        totalVideoBytesTransferred.set(0L)
        windowVideoBytes.set(0L)
        lastTerminalHttpStatus.set(0)
        lastAnyHttpStatus.set(0)

        val subtitleConfigurations = mutableListOf<MediaItem.SubtitleConfiguration>()
        val subtitleUrlSet = LinkedHashSet<String>()
        spec.externalSubtitles.forEach { sub ->
            val config = buildSubtitleConfiguration(sub, spec.loopbackRewriteHost)
            if (config != null) {
                subtitleConfigurations += config
                subtitleUrlSet += config.uri.toString()
                sub.url?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
                    subtitleUrlSet += raw
                }
            }
        }
        activeSubtitleUrls = subtitleUrlSet

        val transferListener = object : TransferListener {
            override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit

            override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit

            override fun onBytesTransferred(
                source: DataSource,
                dataSpec: DataSpec,
                isNetwork: Boolean,
                bytesTransferred: Int
            ) {
                if (bytesTransferred <= 0 || generation != playbackGeneration.get()) return
                if (subtitleUrlSet.isNotEmpty() && subtitleUrlSet.contains(dataSpec.uri.toString())) return
                totalVideoBytesTransferred.addAndGet(bytesTransferred.toLong())
                windowVideoBytes.addAndGet(bytesTransferred.toLong())
            }

            override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
        }

        val playableStreamUrl = RedirectAndUaOkHttpFactory.normalizePlayableUrl(
            rawUrl = spec.streamUrl,
            loopbackRewriteHost = spec.loopbackRewriteHost
        )

        val dataSourceFactory = RedirectAndUaOkHttpFactory.createDataSourceFactory(
            originUrl = playableStreamUrl,
            userAgent = spec.userAgent,
            customHeaders = spec.requestHeaders,
            auxiliaryOriginHeaders = spec.auxiliaryOriginHeaders,
            logger = logger,
            transferListener = transferListener,
            onHttpStatus = { statusCode, isRedirect, _ ->
                if (generation == playbackGeneration.get()) {
                    lastAnyHttpStatus.set(statusCode)
                    if (!isRedirect) {
                        lastTerminalHttpStatus.set(statusCode)
                    }
                }
            },
            loopbackRewriteHost = spec.loopbackRewriteHost
        )

        val pathLower = playableStreamUrl.substringBefore('?').lowercase(Locale.ROOT)
        val containerLower = spec.containerHint?.trim()?.lowercase(Locale.ROOT)
        val isAdaptiveStream = pathLower.endsWith(".m3u8") ||
            pathLower.endsWith(".mpd") ||
            pathLower.endsWith(".ism") ||
            pathLower.endsWith(".isml") ||
            containerLower == "hls" ||
            containerLower == "m3u8" ||
            containerLower == "dash" ||
            containerLower == "mpd"

        val mediaSource: MediaSource = if (isAdaptiveStream || subtitleConfigurations.isNotEmpty()) {
            val mediaItemBuilder = MediaItem.Builder()
                .setMediaId(spec.itemId)
                .setUri(playableStreamUrl)
                .setSubtitleConfigurations(subtitleConfigurations)
            if (pathLower.endsWith(".m3u8") || containerLower == "hls" || containerLower == "m3u8") {
                mediaItemBuilder.setMimeType(MimeTypes.APPLICATION_M3U8)
            }
            DefaultMediaSourceFactory(dataSourceFactory, components.extractorsFactory)
                .setSubtitleParserFactory(components.subtitleParserFactory)
                .createMediaSource(mediaItemBuilder.build())
        } else {
            val videoMediaItem = MediaItem.Builder()
                .setMediaId(spec.itemId)
                .setUri(playableStreamUrl)
                .build()
            ProgressiveMediaSource.Factory(dataSourceFactory, components.extractorsFactory)
                .setContinueLoadingCheckIntervalBytes(PROGRESSIVE_LOAD_CHECK_INTERVAL_BYTES)
                .createMediaSource(videoMediaItem)
        }

        val initialStatus = statusOverride ?: when {
            isRecovery -> "直链已过期，正在自动续链..."
            candidateIndex > 0 -> "主源不可用，正在尝试备用方式 (${candidateIndex + 1}/${candidateStreamUrls.size})..."
            else -> "正在连接视频流..."
        }

        _state.update { current ->
            current.copy(
                isActive = true,
                isBuffering = true,
                positionMs = spec.startPositionMs.coerceAtLeast(0L),
                durationMs = if (isRecovery) current.durationMs else 0L,
                activeSpec = spec,
                activeFormat = format,
                audioTracks = if (isRecovery) current.audioTracks else emptyList(),
                subtitleTracks = if (isRecovery) current.subtitleTracks else emptyList(),
                currentSubtitleText = "",
                subtitleCues = emptyList(),
                hasActiveLibassTrack = false,
                errorMessage = null,
                isRecoveringExpiredLink = isRecovery,
                bufferingSpeedBytesPerSec = 0L,
                playbackStatusDetail = initialStatus,
                playbackEnded = false,
                videoWidth = if (resetVideoAspectState) 0 else current.videoWidth,
                videoHeight = if (resetVideoAspectState) 0 else current.videoHeight,
                videoAspectRatio = if (resetVideoAspectState) DEFAULT_VIDEO_ASPECT_RATIO else current.videoAspectRatio,
                aspectOverride = if (resetVideoAspectState) VideoAspectOverride.AUTO else current.aspectOverride,
                videoColorInfo = if (resetVideoAspectState) DetectedVideoColorInfo() else current.videoColorInfo
            )
        }

        // 新起播/切线前对有效 Surface 精确重绑一次，防止 Qualcomm MediaCodec 黑屏或卡缓冲
        currentSurface?.takeIf { it.isValid }?.let { validSurface ->
            player.setVideoSurface(validSurface)
            surfaceNeedsRebind = false
        }

        val prevAssRender = handler.render
        val prevAssTracks = snapshotLibassSessionTracks(handler)
        val hadLibassActivity = hasUsedLibassInSession ||
            prevAssRender != null ||
            prevAssTracks.isNotEmpty() ||
            handler.hasTracks()

        player.setMediaSource(mediaSource)
        releasePreviousLibassResources(
            handler = handler,
            prevRender = prevAssRender,
            prevTracks = prevAssTracks,
            hadLibassActivity = hadLibassActivity,
            expectedGeneration = generation
        )
        if (spec.startPositionMs > 0L) {
            player.seekTo(spec.startPositionMs)
        }
        player.prepare()
        player.playWhenReady = true
        startBufferingMonitor(generation)

        logger.log(
            TAG,
            "Prepared playback item=${spec.itemId}, candidate=${candidateIndex + 1}/${candidateStreamUrls.size.coerceAtLeast(1)}, " +
                "startMs=${spec.startPositionMs}, extSubs=${subtitleConfigurations.size}, " +
                "format=${format.projection}/${format.stereoLayout}, recovery=$isRecovery"
        )
    }

    private fun startBufferingMonitor(generation: Long) {
        if (bufferingMonitorJob?.isActive == true) return
        bufferingMonitorJob = scope.launch {
            var bufferingStartElapsedMs = SystemClock.elapsedRealtime()
            val bytesAtBufferingStart = totalVideoBytesTransferred.get()
            var lastSampleElapsedMs = bufferingStartElapsedMs
            var consecutiveZeroSpeedMs = 0L
            windowVideoBytes.set(0L)

            while (isActive && !isReleased && generation == playbackGeneration.get()) {
                delay(SPEED_SAMPLE_INTERVAL_MS)
                if (isReleased || generation != playbackGeneration.get()) break

                val player = playerComponents?.exoPlayer ?: break
                val playerState = player.playbackState
                if (playerState == Player.STATE_READY || playerState == Player.STATE_ENDED) {
                    break
                }

                val now = SystemClock.elapsedRealtime()
                val elapsedSinceSampleMs = (now - lastSampleElapsedMs).coerceAtLeast(1L)
                val bytesInWindow = windowVideoBytes.getAndSet(0L)
                val speedBytesPerSec = (bytesInWindow * 1_000L) / elapsedSinceSampleMs
                lastSampleElapsedMs = now

                // 若用户主动暂停在缓冲态，不计入 20 秒零吞吐超时
                if (!player.playWhenReady) {
                    bufferingStartElapsedMs = now
                    consecutiveZeroSpeedMs = 0L
                    continue
                }

                if (bytesInWindow > 0L) {
                    consecutiveZeroSpeedMs = 0L
                } else {
                    consecutiveZeroSpeedMs += elapsedSinceSampleMs
                }

                val bytesSinceBufferingStart = totalVideoBytesTransferred.get() - bytesAtBufferingStart
                val bufferingDurationMs = now - bufferingStartElapsedMs

                // 20 秒零吞吐看门狗（涵盖 0 首字节连接死等，以及首包后因外挂字幕/代理断流导致的持续 0 KB/s 卡缓冲；
                // 宽容 CloudDrive2 / 115 / OpenList 冷 302 唤醒通常需 6–15 秒）
                val zeroThroughputTimedOut =
                    (bufferingDurationMs >= ZERO_THROUGHPUT_TIMEOUT_MS && bytesSinceBufferingStart == 0L) ||
                        consecutiveZeroSpeedMs >= ZERO_THROUGHPUT_TIMEOUT_MS

                if (zeroThroughputTimedOut) {
                    val lastPosMs = currentSafePositionMs()
                        .takeIf { it > 0L }
                        ?: _state.value.positionMs.coerceAtLeast(0L)
                    val httpCode = effectiveHttpStatusCode()
                    logger.log(
                        TAG,
                        "Zero-throughput buffering timeout (total=${bufferingDurationMs}ms, zeroRun=${consecutiveZeroSpeedMs}ms) " +
                            "on candidate ${candidateIndex + 1}/${candidateStreamUrls.size.coerceAtLeast(1)}, lastHttp=$httpCode"
                    )

                    // 先清空当前 job 引用，避免 prepareAndPlay() 中 stopBufferingMonitor() 自取消当前协程
                    bufferingMonitorJob = null

                    if (activeSubtitleUrls.isNotEmpty() && !subtitlesStrippedForSession) {
                        subtitlesStrippedForSession = true
                        logger.log(TAG, "Buffering stalled with external subtitles attached; retrying video-only")
                        prepareCurrentCandidate(
                            isRecovery = false,
                            resumePositionOverrideMs = lastPosMs,
                            statusOverride = "外挂字幕加载超时，已切换纯视频播放..."
                        )
                        return@launch
                    }

                    recordCandidateFailure(
                        index = candidateIndex,
                        httpCode = httpCode,
                        isTimeout = true
                    )

                    if (tryAdvanceToNextCandidate(
                            reasonTag = "zero_throughput_timeout/http=$httpCode",
                            resumePositionMs = lastPosMs,
                            statusPrefix = "主源不可用，正在尝试备用方式"
                        )
                    ) {
                        return@launch
                    }

                    // 全部候选线路均 0 吞吐，停止无休止转圈并给出明确中文提示
                    player.stop()
                    stopPositionTicker()
                    val httpPart = if (httpCode > 0) "HTTP 状态码 $httpCode" else "无 HTTP 响应"
                    val baseTimeoutMsg = "流媒体连接超时（0 KB/s，$httpPart），请检查服务器或自定义 UA"
                    val timeoutMessage = formatExhaustedFailureSummary(baseTimeoutMsg)
                    _state.update {
                        it.copy(
                            isPlaying = false,
                            isBuffering = false,
                            isRecoveringExpiredLink = false,
                            bufferingSpeedBytesPerSec = 0L,
                            playbackStatusDetail = timeoutMessage,
                            errorMessage = timeoutMessage
                        )
                    }
                    return@launch
                }

                val waitedSec = (bufferingDurationMs / 1_000L).coerceAtLeast(1L)
                val zeroRunSec = (consecutiveZeroSpeedMs / 1_000L).coerceAtLeast(1L)
                val statusDetail = when {
                    speedBytesPerSec > 0L -> "缓冲中 · ${formatTransferSpeed(speedBytesPerSec)}"
                    // 首包已高速下载完毕、随后硬件解码器初始化/首帧解码期间会有 0.5–1.5s 短暂停止拉流，
                    // 明确显示「解码首帧中...」而非回退为令人误解的「正在解析与缓冲视频流...」
                    bytesSinceBufferingStart > 0L && consecutiveZeroSpeedMs < 2_500L -> "解码首帧中..."
                    bytesSinceBufferingStart > 0L -> "等待网络续传 (${zeroRunSec}s)..."
                    candidateIndex > 0 ->
                        "主源不可用，正在尝试备用方式 (${candidateIndex + 1}/${candidateStreamUrls.size}) · ${waitedSec}s"
                    else -> "等待片源响应 (${waitedSec}s)..."
                }

                _state.update { current ->
                    if (!current.isBuffering) current
                    else current.copy(
                        bufferingSpeedBytesPerSec = speedBytesPerSec,
                        playbackStatusDetail = statusDetail
                    )
                }
            }
        }
    }

    private fun stopBufferingMonitor() {
        bufferingMonitorJob?.cancel()
        bufferingMonitorJob = null
    }

    private fun tryAdvanceToNextCandidate(
        reasonTag: String,
        resumePositionMs: Long,
        statusPrefix: String
    ): Boolean {
        if (candidateIndex + 1 >= candidateStreamUrls.size) return false
        candidateIndex += 1
        logger.log(
            TAG,
            "Switching to fallback candidate ${candidateIndex + 1}/${candidateStreamUrls.size} due to $reasonTag"
        )
        prepareCurrentCandidate(
            isRecovery = false,
            resumePositionOverrideMs = resumePositionMs,
            statusOverride = "$statusPrefix (${candidateIndex + 1}/${candidateStreamUrls.size})..."
        )
        return true
    }

    private fun triggerExpiredLinkRecovery(
        statusCode: Int,
        lastPositionMs: Long,
        refreshCallback: suspend () -> Result<PlaybackSpec>
    ) {
        recoveryJob?.cancel()
        stopBufferingMonitor()
        stopPositionTicker()
        _state.update {
            it.copy(
                isRecoveringExpiredLink = true,
                isBuffering = true,
                isPlaying = false,
                bufferingSpeedBytesPerSec = 0L,
                playbackStatusDetail = "直链已过期（HTTP $statusCode），正在自动续链...",
                errorMessage = null
            )
        }

        recoveryJob = scope.launch {
            val outcome = expiredStreamRecovery.attemptRecovery(
                statusCode = statusCode,
                lastPositionMs = lastPositionMs,
                refresh = refreshCallback
            )

            if (isReleased) return@launch

            when (outcome) {
                is RecoveryOutcome.Recovered -> {
                    logger.log(
                        TAG,
                        "Expired stream recovered; resuming at ${outcome.resumePositionMs}ms"
                    )
                    val preservedFormat = _state.value.activeFormat
                    currentBaseSpec = outcome.spec
                    candidateStreamUrls = buildCandidateUrls(outcome.spec)
                    candidateIndex = 0
                    candidateFailureReasons.clear()
                    subtitlesStrippedForSession = false
                    prepareCurrentCandidate(
                        formatOverride = preservedFormat,
                        isRecovery = true,
                        resumePositionOverrideMs = outcome.resumePositionMs,
                        statusOverride = "直链续签成功，正在恢复播放..."
                    )
                }

                is RecoveryOutcome.Exhausted -> {
                    recordCandidateFailure(index = candidateIndex, httpCode = statusCode)
                    if (tryAdvanceToNextCandidate(
                            reasonTag = "expired_recovery_exhausted/http=$statusCode",
                            resumePositionMs = lastPositionMs,
                            statusPrefix = "主源不可用，正在尝试备用方式"
                        )
                    ) {
                        return@launch
                    }
                    logger.log(TAG, "Expired stream recovery exhausted: ${outcome.reason}")
                    val message = formatExhaustedFailureSummary(
                        "直链已过期（HTTP $statusCode），自动续链失败，请重新进入播放"
                    )
                    _state.update {
                        it.copy(
                            isRecoveringExpiredLink = false,
                            isBuffering = false,
                            isPlaying = false,
                            bufferingSpeedBytesPerSec = 0L,
                            playbackStatusDetail = message,
                            errorMessage = message
                        )
                    }
                }

                is RecoveryOutcome.NotRecoverable -> {
                    recordCandidateFailure(index = candidateIndex, httpCode = statusCode)
                    if (tryAdvanceToNextCandidate(
                            reasonTag = "expired_recovery_failed/http=$statusCode",
                            resumePositionMs = lastPositionMs,
                            statusPrefix = "主源不可用，正在尝试备用方式"
                        )
                    ) {
                        return@launch
                    }
                    logger.log(TAG, "Expired stream recovery failed: ${outcome.reason}")
                    val message = formatExhaustedFailureSummary(
                        "无法恢复过期直链（HTTP $statusCode），请检查服务器连接或自定义 UA"
                    )
                    _state.update {
                        it.copy(
                            isRecoveringExpiredLink = false,
                            isBuffering = false,
                            isPlaying = false,
                            bufferingSpeedBytesPerSec = 0L,
                            playbackStatusDetail = message,
                            errorMessage = message
                        )
                    }
                }
            }
        }
    }

    private fun startPositionTicker() {
        if (positionTickerJob?.isActive == true) return
        positionTickerJob = scope.launch {
            while (isActive) {
                _state.update {
                    it.copy(
                        positionMs = currentSafePositionMs(),
                        durationMs = currentSafeDurationMs()
                    )
                }
                delay(POSITION_TICK_INTERVAL_MS)
            }
        }
    }

    private fun stopPositionTicker() {
        positionTickerJob?.cancel()
        positionTickerJob = null
    }

    private fun currentSafePositionMs(): Long =
        playerComponents?.exoPlayer?.currentPosition?.coerceAtLeast(0L) ?: 0L

    private fun currentSafeDurationMs(): Long {
        val duration = playerComponents?.exoPlayer?.duration ?: C.TIME_UNSET
        return if (duration == C.TIME_UNSET || duration < 0L) 0L else duration
    }

    private fun effectiveHttpStatusCode(): Int {
        val terminal = lastTerminalHttpStatus.get()
        return if (terminal > 0) terminal else lastAnyHttpStatus.get()
    }

    private fun buildCandidateUrls(spec: PlaybackSpec): List<String> = buildList {
        if (spec.streamUrl.isNotBlank()) {
            add(spec.streamUrl)
        }
        spec.fallbackStreamUrls.forEach { fallback ->
            if (fallback.isNotBlank() && fallback !in this) {
                add(fallback)
            }
        }
    }

    private fun isSameCandidateAuthority(
        primaryUrl: String,
        candidateUrl: String,
        loopbackRewriteHost: String?
    ): Boolean {
        val primaryAuth = RedirectAndUaOkHttpFactory
            .normalizePlayableUrl(primaryUrl, loopbackRewriteHost)
            .toHttpUrlOrNull()
            ?.toAuthority()
            ?: return false
        val candidateAuth = RedirectAndUaOkHttpFactory
            .normalizePlayableUrl(candidateUrl, loopbackRewriteHost)
            .toHttpUrlOrNull()
            ?.toAuthority()
            ?: return false
        return primaryAuth == candidateAuth
    }

    private fun resolveVideoFormatDetailed(spec: PlaybackSpec): VideoProjectionMatch {
        val defaultSpec = VideoFormatSpec()
        val decodedStreamPath = runCatching {
            com.spatialmedia.data.webdav.WebDavClient.percentDecode(spec.streamUrl.substringBefore('?'))
        }.getOrNull()
        val l1FromHints = VideoProjectionDetector.detectFromCandidates(
            spec.filePathHint,
            spec.title,
            decodedStreamPath
        )
        if (spec.detectedFormat != defaultSpec) {
            return VideoProjectionMatch(
                format = spec.detectedFormat,
                explicitMatch = true,
                hasSoftVrHint = true,
                reasonLabel = l1FromHints.reasonLabel ?: "文件名规则"
            )
        }
        return l1FromHints
    }

    private fun inspectVideoFormatForVrAutoDetection(videoFormat: Format) {
        latestTrackStereoMode = videoFormat.stereoMode
        latestTrackProjectionData = videoFormat.projectionData
        val hints = mutableListOf<String>()
        videoFormat.metadata?.let { meta ->
            for (i in 0 until meta.length()) {
                val entryStr = meta.get(i).toString()
                if (entryStr.contains("spherical", ignoreCase = true) ||
                    entryStr.contains("stereo", ignoreCase = true) ||
                    entryStr.contains("projection", ignoreCase = true) ||
                    entryStr.contains("vr180", ignoreCase = true)
                ) {
                    hints += entryStr
                }
            }
        }
        latestTrackMetadataHints = hints

        val effectiveW = if (videoFormat.width > 0) videoFormat.width else rawVideoWidth
        val effectiveH = if (videoFormat.height > 0) videoFormat.height else rawVideoHeight
        val effectiveSar = if (videoFormat.pixelWidthHeightRatio > 0f) {
            videoFormat.pixelWidthHeightRatio
        } else {
            rawPixelWidthHeightRatio
        }
        val effectiveRot = if (videoFormat.rotationDegrees != 0) {
            videoFormat.rotationDegrees
        } else {
            rawUnappliedRotationDegrees
        }

        evaluateVrAutoDetectionFromCurrentSignals(
            width = effectiveW,
            height = effectiveH,
            pixelWidthHeightRatio = effectiveSar,
            rotationDegrees = effectiveRot
        )
    }

    private fun evaluateVrAutoDetectionFromCurrentSignals(
        width: Int,
        height: Int,
        pixelWidthHeightRatio: Float,
        rotationDegrees: Int
    ) {
        if (formatLockedByUserOrFolder || containerAutoDetectionApplied) return

        val detected = ContainerVrMetadataDetector.detect(
            stereoMode = latestTrackStereoMode,
            projectionData = latestTrackProjectionData,
            metadataHints = latestTrackMetadataHints,
            width = width,
            height = height,
            pixelWidthHeightRatio = pixelWidthHeightRatio,
            rotationDegrees = rotationDegrees,
            l1Hint = currentL1Match
        ) ?: return

        // 容器元数据（st3d/sv3d/MKV Projection）权威于文件名规则；尺寸启发式仅在 L1 未显式命中时兜底
        if (!detected.isAuthoritativeContainer && currentL1Match.explicitMatch) {
            return
        }

        containerAutoDetectionApplied = true
        val currentFormat = _state.value.activeFormat
        if (detected.format == currentFormat) return

        _state.update { current ->
            val updatedAspect = computeCurrentDisplayAspectRatio(
                stereoLayout = detected.format.stereoLayout,
                override = current.aspectOverride
            )
            current.copy(
                activeFormat = detected.format,
                videoAspectRatio = updatedAspect
            )
        }
        logger.log(
            TAG,
            "Auto-detected VR/3D format projection=${detected.format.projection}, stereo=${detected.format.stereoLayout}, " +
                "source=${detected.reasonLabel}, size=${width}x${height}"
        )
        currentOnAutoDetectedFormat?.invoke(detected.format, detected.reasonLabel)
    }

    private fun buildSubtitleConfiguration(
        sub: SubtitleTrackSpec,
        loopbackRewriteHost: String? = null
    ): MediaItem.SubtitleConfiguration? {
        val rawUrl = sub.url?.takeIf { it.isNotBlank() } ?: return null
        val subUrl = RedirectAndUaOkHttpFactory.normalizePlayableUrl(
            rawUrl = rawUrl,
            loopbackRewriteHost = loopbackRewriteHost
        )
        if (subUrl.isBlank()) return null
        val pathWithoutQuery = subUrl.substringBefore('?').lowercase(Locale.ROOT)
        if (BLOCKED_SUBTITLE_EXTENSIONS.any { pathWithoutQuery.endsWith(it) }) {
            return null
        }
        val mimeType = inferSubtitleMimeType(sub.mimeType, subUrl) ?: return null
        val label = sub.title.ifBlank { sub.language.ifBlank { "外挂字幕" } }
        // 统一加 ext_ 前缀，避免外挂字幕数字 ID（如 Emby "2"）与 MKV 内封字幕轨 ID 在 AssHandler 中冲突
        val safeExternalId = "ext_${sub.id.replace(":", "_")}"
        return MediaItem.SubtitleConfiguration.Builder(Uri.parse(subUrl))
            .setId(safeExternalId)
            .setLabel(label)
            .setLanguage(sub.language.ifBlank { null })
            .setMimeType(mimeType)
            .setSelectionFlags(if (sub.isDefault) C.SELECTION_FLAG_DEFAULT else 0)
            .build()
    }

    private fun inferSubtitleMimeType(declaredMime: String, url: String): String? {
        val normalizedDeclared = declaredMime.trim().lowercase()
        if (normalizedDeclared in setOf("text/x-ass", "application/x-ass", "text/ssa", MimeTypes.TEXT_SSA)) {
            return MimeTypes.TEXT_SSA
        }
        if (normalizedDeclared in setOf(MimeTypes.APPLICATION_PGS, "application/x-pgs")) {
            return MimeTypes.APPLICATION_PGS
        }
        if (normalizedDeclared in SUPPORTED_TEXT_SUBTITLE_MIMES) {
            return normalizedDeclared
        }
        if (normalizedDeclared.isNotEmpty() && normalizedDeclared != "application/octet-stream") {
            return null
        }
        val pathWithoutQuery = url.substringBefore('?').lowercase()
        return when {
            pathWithoutQuery.endsWith(".vtt") -> MimeTypes.TEXT_VTT
            pathWithoutQuery.endsWith(".ass") || pathWithoutQuery.endsWith(".ssa") -> MimeTypes.TEXT_SSA
            pathWithoutQuery.endsWith(".ttml") || pathWithoutQuery.endsWith(".xml") -> MimeTypes.APPLICATION_TTML
            pathWithoutQuery.endsWith(".sup") || pathWithoutQuery.endsWith(".pgs") -> MimeTypes.APPLICATION_PGS
            pathWithoutQuery.endsWith(".srt") -> MimeTypes.APPLICATION_SUBRIP
            else -> null
        }
    }

    private fun findInvalidResponseCodeException(
        error: Throwable
    ): HttpDataSource.InvalidResponseCodeException? {
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < MAX_CAUSE_DEPTH) {
            if (current is HttpDataSource.InvalidResponseCodeException) {
                return current
            }
            current = current.cause
            depth++
        }
        return null
    }

    private fun findHttpDataSourceException(
        error: Throwable
    ): HttpDataSource.HttpDataSourceException? {
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < MAX_CAUSE_DEPTH) {
            if (current is HttpDataSource.HttpDataSourceException) {
                return current
            }
            current = current.cause
            depth++
        }
        return null
    }

    private fun hasSubtitleSpecificCause(error: Throwable): Boolean {
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < MAX_CAUSE_DEPTH) {
            if (current is SubtitleDecoderException || current is MergingMediaSource.IllegalMergeException) {
                return true
            }
            val className = current.javaClass.name
            if (className.contains("Subtitle", ignoreCase = true)) {
                return true
            }
            current = current.cause
            depth++
        }
        return false
    }

    private fun causeChainMentionsAnyUrl(error: Throwable, urls: Set<String>): Boolean {
        if (urls.isEmpty()) return false
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < MAX_CAUSE_DEPTH) {
            val msg = current.message
            if (!msg.isNullOrEmpty() && urls.any { msg.contains(it) }) {
                return true
            }
            current = current.cause
            depth++
        }
        return false
    }

    private fun recordCandidateFailure(
        index: Int,
        httpCode: Int,
        isTimeout: Boolean = false,
        error: PlaybackException? = null
    ) {
        val routeLabel = if (index == 0) "主源" else "服务端备用流"
        val reason = when {
            isTimeout -> if (httpCode > 0) {
                "${routeLabel}超时无数据(HTTP $httpCode)"
            } else {
                "${routeLabel}超时无数据(0 KB/s)"
            }
            httpCode > 0 -> "$routeLabel HTTP $httpCode"
            error != null -> "$routeLabel ${concisePlaybackErrorLabel(error)}"
            else -> "${routeLabel}不可用"
        }
        if (candidateFailureReasons.lastOrNull() != reason) {
            candidateFailureReasons += reason
        }
    }

    private fun concisePlaybackErrorLabel(error: PlaybackException): String = when (error.errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "连接超时"
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED -> "网络不可达"
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "HTTP 异常"
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> "封装格式不支持"
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> "解码失败"
        else -> error.errorCodeName
    }

    private fun formatExhaustedFailureSummary(fallbackMessage: String): String {
        if (candidateFailureReasons.size <= 1) return fallbackMessage
        val summary = candidateFailureReasons.take(4).joinToString(" -> ")
        return "播放失败（$summary）"
    }

    private fun buildErrorMessage(
        error: PlaybackException,
        httpException: HttpDataSource.InvalidResponseCodeException?
    ): String {
        val code = httpException?.responseCode ?: effectiveHttpStatusCode()
        if (httpException != null) {
            return when (httpException.responseCode) {
                401, 403 -> "访问被拒绝（HTTP ${httpException.responseCode}），请检查服务器认证或自定义 UA"
                404 -> "媒体流地址不存在（HTTP 404），请检查服务器反代路径或刷新片库"
                410 -> "媒体直链已失效（HTTP 410），请重新进入播放"
                in 500..599 -> "服务器流媒体异常（HTTP ${httpException.responseCode}），请检查服务端状态"
                else -> "流媒体请求失败（HTTP ${httpException.responseCode} · ${error.errorCodeName}）"
            }
        }
        return when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED -> {
                val httpPart = if (code > 0) "，HTTP 状态码 $code" else ""
                "流媒体连接失败或超时（${error.errorCodeName}$httpPart），请检查网络、服务器或自定义 UA"
            }
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> {
                "视频或音频解码失败（${error.errorCodeName}），该编码格式可能不受支持"
            }
            else -> "播放异常（${error.errorCodeName}）"
        }
    }

    private fun formatTransferSpeed(bytesPerSec: Long): String {
        val safe = bytesPerSec.coerceAtLeast(0L)
        return when {
            safe >= 1_048_576L -> String.format(Locale.US, "%.1f MB/s", safe / 1_048_576.0)
            safe >= 1_024L -> String.format(Locale.US, "%.0f KB/s", safe / 1_024.0)
            else -> "$safe B/s"
        }
    }

    private fun resetRawVideoSizeState() {
        rawVideoWidth = 0
        rawVideoHeight = 0
        rawPixelWidthHeightRatio = 1f
        rawUnappliedRotationDegrees = 0
    }

    private fun computeCurrentDisplayAspectRatio(
        stereoLayout: StereoLayout,
        override: VideoAspectOverride
    ): Float = VideoAspectRatioCalculator.computeDisplayAspectRatio(
        width = rawVideoWidth,
        height = rawVideoHeight,
        pixelWidthHeightRatio = rawPixelWidthHeightRatio,
        unappliedRotationDegrees = rawUnappliedRotationDegrees,
        stereoLayout = stereoLayout,
        override = override
    )

    private fun recomputeVideoAspectState(logChange: Boolean) {
        val rotated = rawUnappliedRotationDegrees % 180 != 0
        val displayWidth = if (rawVideoWidth > 0 && rawVideoHeight > 0) {
            if (rotated) rawVideoHeight else rawVideoWidth
        } else {
            0
        }
        val displayHeight = if (rawVideoWidth > 0 && rawVideoHeight > 0) {
            if (rotated) rawVideoWidth else rawVideoHeight
        } else {
            0
        }
        _state.update { current ->
            val updatedAspect = computeCurrentDisplayAspectRatio(
                stereoLayout = current.activeFormat.stereoLayout,
                override = current.aspectOverride
            )
            current.copy(
                videoWidth = displayWidth,
                videoHeight = displayHeight,
                videoAspectRatio = updatedAspect
            )
        }
        if (logChange) {
            val stateNow = _state.value
            logger.log(
                TAG,
                "Video size ${rawVideoWidth}x${rawVideoHeight} (sar=$rawPixelWidthHeightRatio, rot=$rawUnappliedRotationDegrees) " +
                    "-> display=${stateNow.videoWidth}x${stateNow.videoHeight}, ar=${formatAspectRatio(stateNow.videoAspectRatio)}, " +
                    "override=${stateNow.aspectOverride}"
            )
        }
    }

    private fun formatAspectRatio(ar: Float): String = String.format(Locale.US, "%.3f", ar)

    private fun trackId(trackType: Int, groupIndex: Int, trackIndex: Int): String =
        "$trackType:$groupIndex:$trackIndex"

    private fun isAssSubtitleFormat(format: Format): Boolean =
        EnhancedSubtitleParserFactory.canUseNativeLibass(format)

    private fun buildTrackLabel(format: Format, trackType: Int, fallbackIndex: Int): String {
        val explicitLabel = format.label?.trim().orEmpty()
        if (explicitLabel.isNotEmpty()) {
            return explicitLabel
        }
        val localizedLang = TrackDisplayFormatter.localizedLanguageName(format.language)
        if (localizedLang != null) {
            return localizedLang
        }
        return when (trackType) {
            C.TRACK_TYPE_AUDIO -> "音轨 #$fallbackIndex"
            else -> "字幕 #$fallbackIndex"
        }
    }
}

/**
 * 影院级自适应抗抖动缓冲控制器（包装 Media3 `DefaultLoadControl`）：
 * - 常规起播采用 `1.5s` 轻量垫片（高带宽局域网 / 115 CD2 下起播仍仅 ~0.2–0.4s）；
 * - 一旦高码率影片在冷启动爬坡期触发重缓冲，动态将恢复阈值阶梯抬升为 `3.5s -> 6.0s -> 9.0s`，
 *   单次攒足安全水库后再恢复播放，彻底杜绝「加载一会→播半秒→再加载」循环十几次的卡顿震荡；
 * - 连续流畅播放超过 25 秒后自动回落至基础阈值。
 */
@OptIn(UnstableApi::class)
internal class AdaptiveCinemaLoadControl(
    private val delegate: DefaultLoadControl,
    private val baseRebufferMs: Long = 3_500L
) : LoadControl {

    private var lastRebufferRealtimeMs: Long = C.TIME_UNSET
    private var rapidRebufferStreak: Int = 0

    override fun onPrepared(playerId: PlayerId) {
        resetStreak()
        delegate.onPrepared(playerId)
    }

    override fun onTracksSelected(
        parameters: LoadControl.Parameters,
        trackGroups: TrackGroupArray,
        trackSelections: Array<out ExoTrackSelection?>
    ) {
        delegate.onTracksSelected(parameters, trackGroups, trackSelections)
    }

    override fun onStopped(playerId: PlayerId) {
        resetStreak()
        delegate.onStopped(playerId)
    }

    override fun onReleased(playerId: PlayerId) {
        resetStreak()
        delegate.onReleased(playerId)
    }

    override fun getAllocator(playerId: PlayerId): Allocator =
        delegate.getAllocator(playerId)

    override fun getBackBufferDurationUs(playerId: PlayerId): Long =
        delegate.getBackBufferDurationUs(playerId)

    override fun retainBackBufferFromKeyframe(playerId: PlayerId): Boolean =
        delegate.retainBackBufferFromKeyframe(playerId)

    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean =
        delegate.shouldContinueLoading(parameters)

    override fun shouldContinuePreloading(
        playerId: PlayerId,
        timeline: Timeline,
        mediaPeriodId: androidx.media3.exoplayer.source.MediaSource.MediaPeriodId,
        bufferedDurationUs: Long
    ): Boolean = delegate.shouldContinuePreloading(playerId, timeline, mediaPeriodId, bufferedDurationUs)

    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean {
        if (!parameters.rebuffering) {
            return delegate.shouldStartPlayback(parameters)
        }
        val rebufferMarker = parameters.lastRebufferRealtimeMs
        if (rebufferMarker != C.TIME_UNSET && rebufferMarker != lastRebufferRealtimeMs) {
            val gapMs = if (lastRebufferRealtimeMs == C.TIME_UNSET) {
                Long.MAX_VALUE
            } else {
                (rebufferMarker - lastRebufferRealtimeMs).coerceAtLeast(0L)
            }
            rapidRebufferStreak = if (gapMs <= STREAK_WINDOW_MS) {
                (rapidRebufferStreak + 1).coerceAtMost(3)
            } else {
                1
            }
            lastRebufferRealtimeMs = rebufferMarker
        }

        val requiredMs = when {
            rapidRebufferStreak >= 3 -> MAX_ESCALATED_REBUFFER_MS
            rapidRebufferStreak == 2 -> MID_ESCALATED_REBUFFER_MS
            else -> baseRebufferMs
        }
        var requiredUs = requiredMs * 1_000L
        if (parameters.targetLiveOffsetUs != C.TIME_UNSET) {
            requiredUs = minOf(requiredUs, parameters.targetLiveOffsetUs / 2L)
        }
        val safeSpeed = parameters.playbackSpeed.takeIf { it > 0f } ?: 1f
        val playoutBufferedUs = (parameters.bufferedDurationUs / safeSpeed).toLong()
        return playoutBufferedUs >= requiredUs
    }

    private fun resetStreak() {
        lastRebufferRealtimeMs = C.TIME_UNSET
        rapidRebufferStreak = 0
    }

    internal companion object {
        const val STREAK_WINDOW_MS = 25_000L
        const val MID_ESCALATED_REBUFFER_MS = 6_000L
        const val MAX_ESCALATED_REBUFFER_MS = 9_000L
    }
}

internal interface SystemVolumeBackend {
    fun getStreamMaxVolume(): Int
    fun getStreamVolume(): Int
    fun setStreamVolume(step: Int)
}

private class AndroidSystemVolumeBackend(
    private val audioManager: AudioManager
) : SystemVolumeBackend {
    override fun getStreamMaxVolume(): Int = runCatching {
        audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    }.getOrDefault(0)

    override fun getStreamVolume(): Int = runCatching {
        audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
    }.getOrDefault(0)

    override fun setStreamVolume(step: Int) {
        runCatching {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, step, 0)
        }
    }
}

/**
 * 异步 AudioManager Binder IPC 协调器（单线程守护执行器 `MediaLib-AudioIpc` + 步进缓存 + 高频合帧覆盖）：
 * - `maxSystemVolumeSteps` 仅在后台首次获取有效正值后缓存，消除每次 1% 调音量的重复 Binder IPC；
 * - 连续高频调音量通过 `AtomicInteger` 合帧覆盖为最新目标硬件步进，后台任务只应用最新值，
 *   且当 `targetStep == lastAppliedSystemStep` 时完全跳过 Binder IPC；
 * - 释放时先将最终恢复系统音量任务入队再优雅 `shutdown()`，绝不丢单、绝不阻塞主线程。
 */
internal class AudioVolumeIpcCoordinator(
    private val backend: SystemVolumeBackend?,
    private val executorFactory: () -> ExecutorService = {
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "MediaLib-AudioIpc").apply {
                isDaemon = true
            }
        }
    }
) {
    private data class PendingPercentRequest(
        val percent: Int,
        val onResolvedGain: ((Float) -> Unit)?
    )

    private val executorLazy: Lazy<ExecutorService> = lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        executorFactory()
    }
    private val cachedMaxSteps = AtomicInteger(UNSET)
    private val lastAppliedSystemStep = AtomicInteger(UNSET)
    private val pendingTargetStep = AtomicInteger(NO_PENDING)
    private val pendingPercentRequest = AtomicReference<PendingPercentRequest?>(null)
    private val forceNextStepApply = AtomicBoolean(false)
    private val drainScheduled = AtomicBoolean(false)
    private val inFlightReads = AtomicInteger(0)
    private val isShuttingDown = AtomicBoolean(false)

    private val drainRunnable = Runnable {
        try {
            while (!isShuttingDown.get()) {
                val targetStep = pendingTargetStep.getAndSet(NO_PENDING)
                if (targetStep != NO_PENDING) {
                    val force = forceNextStepApply.getAndSet(false)
                    applyStepOnWorker(targetStep, force)
                    continue
                }
                val percentReq = pendingPercentRequest.getAndSet(null)
                if (percentReq != null) {
                    val maxSteps = resolveMaxStepsOnWorker()
                    val mapping = PlaybackVolumeMapper.mapPercentToSteps(percentReq.percent, maxSteps)
                    if (maxSteps > 0) {
                        applyStepOnWorker(mapping.systemStep, force = false)
                    }
                    if (!isShuttingDown.get()) {
                        percentReq.onResolvedGain?.invoke(mapping.playerGain)
                    }
                    continue
                }
                break
            }
        } finally {
            drainScheduled.set(false)
            if (!isShuttingDown.get() && hasPendingWrite()) {
                scheduleDrainIfNeeded()
            }
        }
    }

    fun cachedMaxStepsOrZero(): Int = cachedMaxSteps.get().coerceAtLeast(0)

    fun lastAppliedStepOrUnset(): Int = lastAppliedSystemStep.get()

    fun isExecutorCreated(): Boolean = executorLazy.isInitialized()

    fun warmupAsync() {
        if (backend == null || isShuttingDown.get() || cachedMaxSteps.get() > 0) return
        inFlightReads.incrementAndGet()
        val submitted = submitTask {
            try {
                if (!isShuttingDown.get()) {
                    val maxSteps = resolveMaxStepsOnWorker()
                    if (maxSteps > 0 && lastAppliedSystemStep.get() == UNSET) {
                        val current = backend.getStreamVolume().coerceIn(0, maxSteps)
                        lastAppliedSystemStep.compareAndSet(UNSET, current)
                    }
                }
            } finally {
                inFlightReads.decrementAndGet()
            }
        }
        if (!submitted) {
            inFlightReads.decrementAndGet()
        }
    }

    fun readSystemVolumeAsync(
        onResult: (maxSteps: Int, currentStep: Int, volumePercent: Int) -> Unit
    ) {
        if (backend == null || isShuttingDown.get()) return
        inFlightReads.incrementAndGet()
        val submitted = submitTask {
            try {
                if (isShuttingDown.get()) return@submitTask
                val maxSteps = resolveMaxStepsOnWorker()
                if (maxSteps <= 0) {
                    onResult(0, 0, SpatialPlaybackEngine.DEFAULT_INITIAL_VOLUME_PERCENT)
                    return@submitTask
                }
                val currentStep = backend.getStreamVolume().coerceIn(0, maxSteps)
                lastAppliedSystemStep.set(currentStep)
                val pct = PlaybackVolumeMapper.percentFromSystemStep(currentStep, maxSteps)
                onResult(maxSteps, currentStep, pct)
            } finally {
                inFlightReads.decrementAndGet()
            }
        }
        if (!submitted) {
            inFlightReads.decrementAndGet()
        }
    }

    fun syncSessionVolumeAsync(
        shouldStillApply: () -> Boolean,
        onSynced: (mapping: PlaybackVolumeMapping) -> Unit
    ) {
        if (backend == null || isShuttingDown.get()) return
        inFlightReads.incrementAndGet()
        val submitted = submitTask {
            try {
                if (isShuttingDown.get() || !shouldStillApply()) return@submitTask
                val maxSteps = resolveMaxStepsOnWorker()
                if (maxSteps <= 0) return@submitTask
                val currentStep = backend.getStreamVolume().coerceIn(0, maxSteps)
                lastAppliedSystemStep.set(currentStep)
                if (isShuttingDown.get() || !shouldStillApply()) return@submitTask
                val systemPct = PlaybackVolumeMapper.percentFromSystemStep(currentStep, maxSteps)
                val mapping = PlaybackVolumeMapper.mapPercentToSteps(systemPct, maxSteps)
                if (mapping.systemStep != currentStep) {
                    backend.setStreamVolume(mapping.systemStep)
                    lastAppliedSystemStep.set(mapping.systemStep)
                }
                if (!isShuttingDown.get() && shouldStillApply()) {
                    onSynced(mapping)
                }
            } finally {
                inFlightReads.decrementAndGet()
            }
        }
        if (!submitted) {
            inFlightReads.decrementAndGet()
        }
    }

    fun enqueueTargetStep(targetStep: Int, forceApply: Boolean = false) {
        if (backend == null || isShuttingDown.get()) return
        val safeStep = targetStep.coerceAtLeast(0)
        if (!forceApply &&
            !drainScheduled.get() &&
            inFlightReads.get() == 0 &&
            !hasPendingWrite() &&
            lastAppliedSystemStep.get() == safeStep
        ) {
            return
        }
        pendingPercentRequest.set(null)
        if (forceApply) {
            forceNextStepApply.set(true)
        }
        pendingTargetStep.set(safeStep)
        scheduleDrainIfNeeded()
    }

    fun enqueueTargetPercent(
        volumePercent: Int,
        onResolvedGain: ((Float) -> Unit)? = null
    ) {
        if (backend == null || isShuttingDown.get()) return
        val clamped = volumePercent.coerceIn(0, 100)
        pendingTargetStep.set(NO_PENDING)
        forceNextStepApply.set(false)
        pendingPercentRequest.set(PendingPercentRequest(clamped, onResolvedGain))
        scheduleDrainIfNeeded()
    }

    fun enqueueRestoreVolume(
        finalPercent: Int,
        shouldStillApply: () -> Boolean
    ) {
        if (backend == null || isShuttingDown.get()) return
        val clamped = finalPercent.coerceIn(0, 100)
        val cachedMax = cachedMaxSteps.get()
        if (cachedMax > 0) {
            val roundedStep = PlaybackVolumeMapper.systemStepForRestore(clamped, cachedMax)
            enqueueTargetStep(roundedStep, forceApply = false)
            return
        }
        clearPendingWrites()
        submitTask {
            if (isShuttingDown.get() || !shouldStillApply()) return@submitTask
            val maxSteps = resolveMaxStepsOnWorker()
            if (maxSteps > 0) {
                val roundedStep = PlaybackVolumeMapper.systemStepForRestore(clamped, maxSteps)
                applyStepOnWorker(roundedStep, force = false)
            }
        }
    }

    fun restoreVolumeAndShutdownAsync(finalPercent: Int) {
        if (!isShuttingDown.compareAndSet(false, true)) return
        clearPendingWrites()
        if (backend == null) {
            if (executorLazy.isInitialized()) {
                runCatching { executorLazy.value.shutdown() }
            }
            return
        }
        val clamped = finalPercent.coerceIn(0, 100)
        val executor = executorLazy.value
        runCatching {
            executor.execute {
                val maxSteps = resolveMaxStepsOnWorker()
                if (maxSteps > 0) {
                    val roundedStep = PlaybackVolumeMapper.systemStepForRestore(clamped, maxSteps)
                    applyStepOnWorker(roundedStep, force = false)
                }
            }
        }
        runCatching { executor.shutdown() }
    }

    fun shutdownWithoutRestore() {
        if (!isShuttingDown.compareAndSet(false, true)) return
        clearPendingWrites()
        if (executorLazy.isInitialized()) {
            runCatching { executorLazy.value.shutdown() }
        }
    }

    private fun clearPendingWrites() {
        pendingTargetStep.set(NO_PENDING)
        pendingPercentRequest.set(null)
        forceNextStepApply.set(false)
    }

    private fun hasPendingWrite(): Boolean =
        pendingTargetStep.get() != NO_PENDING || pendingPercentRequest.get() != null

    private fun scheduleDrainIfNeeded() {
        if (isShuttingDown.get()) return
        if (drainScheduled.compareAndSet(false, true)) {
            val submitted = submitTask(drainRunnable)
            if (!submitted) {
                drainScheduled.set(false)
            }
        }
    }

    private fun submitTask(task: Runnable): Boolean {
        if (isShuttingDown.get()) return false
        return runCatching {
            executorLazy.value.execute(task)
            true
        }.getOrDefault(false)
    }

    private fun resolveMaxStepsOnWorker(): Int {
        val current = cachedMaxSteps.get()
        if (current > 0) return current
        val queried = backend?.getStreamMaxVolume()?.coerceAtLeast(0) ?: 0
        if (queried > 0) {
            cachedMaxSteps.set(queried)
        }
        return queried
    }

    private fun applyStepOnWorker(targetStep: Int, force: Boolean) {
        val b = backend ?: return
        val maxSteps = resolveMaxStepsOnWorker()
        if (maxSteps <= 0) return
        val clampedStep = targetStep.coerceIn(0, maxSteps)
        val prev = lastAppliedSystemStep.get()
        val effectivePrev = if (prev == UNSET) {
            val current = b.getStreamVolume().coerceIn(0, maxSteps)
            lastAppliedSystemStep.set(current)
            current
        } else {
            prev
        }
        if (!force && clampedStep == effectivePrev) {
            return
        }
        b.setStreamVolume(clampedStep)
        lastAppliedSystemStep.set(clampedStep)
    }

    internal companion object {
        const val UNSET = -1
        private const val NO_PENDING = -1
    }
}
