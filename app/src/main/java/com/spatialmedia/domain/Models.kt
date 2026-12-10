package com.spatialmedia.domain

import kotlinx.serialization.Serializable
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale

private fun Float.coerceFiniteIn(min: Float, max: Float, defaultValue: Float): Float =
    if (isFinite()) coerceIn(min, max) else defaultValue

@Serializable
enum class MediaType {
    MOVIE,
    SERIES,
    EPISODE,
    VIDEO,
    FOLDER
}

@Serializable
enum class LibraryViewMode {
    ALL,
    SERIES,
    EPISODES,
    FOLDERS
}

@Serializable
enum class EpisodeViewMode {
    GRID,
    LIST,
    COMPACT
}

@Serializable
enum class VideoAspectOverride {
    AUTO,
    RATIO_16_9,
    RATIO_21_9,
    RATIO_4_3,
    RATIO_9_16
}

@Serializable
enum class WebDavScanPolicy {
    SMART_INCREMENTAL,
    MANUAL_ONLY
}

@Serializable
enum class WebDavLibraryCategory {
    ALL,
    MOVIES,
    SERIES,
    VR_3D,
    UNWATCHED,
    WATCHED
}

@Serializable
enum class WebDavBrowseLayout {
    LIST,
    GRID
}

data class WebDavEntryPreview(
    val path: String,
    val displayTitle: String? = null,
    val posterUrl: String? = null,
    val year: Int? = null,
    val rating: Float? = null,
    val progressFraction: Float = 0f,
    val played: Boolean = false,
    val isSeries: Boolean = false
)

@Serializable
enum class VideoProjection {
    FLAT_2D,
    CURVED_2D,
    VR180,
    VR360
}

@Serializable
enum class StereoLayout {
    MONO,
    SIDE_BY_SIDE,
    TOP_BOTTOM
}

@Serializable
enum class PosterCardAspect(
    val displayName: String,
    val shortLabel: String,
    val aspectRatio: Float,
    val gridSpanOf24: Int,
    val shelfWidthDp: Int,
    val requestWidthPx: Int,
    val requestHeightPx: Int
) {
    PORTRAIT(
        displayName = "纵向海报",
        shortLabel = "纵向",
        aspectRatio = 2f / 3f,
        gridSpanOf24 = 3,
        shelfWidthDp = 156,
        requestWidthPx = 320,
        requestHeightPx = 480
    ),
    LANDSCAPE(
        displayName = "横版海报",
        shortLabel = "横版",
        aspectRatio = 16f / 9f,
        gridSpanOf24 = 6,
        shelfWidthDp = 252,
        requestWidthPx = 540,
        requestHeightPx = 304
    ),
    SQUARE(
        displayName = "方形海报",
        shortLabel = "方形",
        aspectRatio = 1f,
        gridSpanOf24 = 4,
        shelfWidthDp = 188,
        requestWidthPx = 420,
        requestHeightPx = 420
    );

    val gridColumnCount: Int
        get() = GRID_BASE_COLUMNS / gridSpanOf24

    fun resolveImageUrl(item: MediaItem): String? = when (this) {
        PORTRAIT -> item.primaryImageUrl ?: item.thumbImageUrl ?: item.backdropImageUrl
        LANDSCAPE -> item.thumbImageUrl ?: item.backdropImageUrl ?: item.primaryImageUrl
        SQUARE -> item.primaryImageUrl ?: item.thumbImageUrl ?: item.backdropImageUrl
    }

    companion object {
        const val GRID_BASE_COLUMNS = 24
    }
}

@Serializable
enum class EnvironmentMode(
    val displayName: String,
    val shortLabel: String
) {
    MR_PASSTHROUGH("透视", "透视"),
    MR_DIMMED_PASSTHROUGH("暗化透视", "暗透"),
    VR_AMBIENT("氛围模式", "氛围");

    val usesPassthrough: Boolean
        get() = this == MR_PASSTHROUGH || this == MR_DIMMED_PASSTHROUGH

    val isImmersiveVr: Boolean
        get() = this == VR_AMBIENT

    fun next(): EnvironmentMode {
        val all = entries
        return all[(ordinal + 1) % all.size]
    }
}

/**
 * 4XVR 风格长按摇杆快进/快退微进度预览状态。
 * 保持推动期间仅更新本预览状态而不频繁调用解码器 seekTo，松手瞬间一次精准跳转。
 */
data class MicroScrubState(
    val isActive: Boolean = false,
    val originPositionMs: Long = 0L,
    val targetPositionMs: Long = 0L,
    val deltaMs: Long = 0L,
    val durationMs: Long = 0L
)

/**
 * 左右手柄抗漂移微小位移屏蔽配置（支持独立开关与 0%–100% 屏蔽比例）。
 * - 0%–99%：屏蔽低于该比例的摇杆漂移与点击微抖，超出死区的正常推动按线性重映射保持跟手手感；
 * - 100%：彻底屏蔽该手摇杆位移，同时完整保留扳机、侧键、A/B/X/Y 按键与射线点击操作。
 */
@Serializable
data class ControllerAntiDriftConfig(
    val leftEnabled: Boolean = false,
    val leftDeadzonePercent: Int = 35,
    val rightEnabled: Boolean = false,
    val rightDeadzonePercent: Int = 35
) {
    fun clamped(): ControllerAntiDriftConfig = copy(
        leftDeadzonePercent = leftDeadzonePercent.coerceIn(0, 100),
        rightDeadzonePercent = rightDeadzonePercent.coerceIn(0, 100)
    )
}

/**
 * 视频 HDR 色调映射模式（面向 Quest 3 8-bit sRGB OpenXR 交换链的实时 GPU 色彩还原）：
 * - [AUTO]：根据视频轨 `ColorInfo`（ST.2084 PQ / HLG / Dolby Vision / BT.2020）自动启用精确 EOTF + 色域映射，SDR 10-bit 动画保持直通不误映射；
 * - [FORCE_PQ]：强制按 HDR10 (ST.2084 PQ + BT.2020) 映射（救护缺少容器色彩标签的 HDR 片源）；
 * - [FORCE_HLG]：强制按 HLG (BT.2100 + BT.2020) 映射；
 * - [OFF]：关闭 GPU 色调映射（仅应用常规曝光/对比度/饱和度/伽马或直通输出）。
 */
@Serializable
enum class HdrToneMapMode(val label: String) {
    AUTO("自动"),
    FORCE_PQ("HDR10"),
    FORCE_HLG("HLG"),
    OFF("关闭")
}

/**
 * 实时视频 HDR 与色彩调校参数（90Hz GLES 3.0 零重连即时生效，可持久化）：
 * - [hdrPeakNits]：HDR 高光峰值映射参考（尼特，默认 1000 nit；越低画面越明亮通透，越高保留越多高光层次）；
 * - [exposure]：画面亮度 / 曝光增益（默认 1.00×）；
 * - [contrast]：对比度（默认 1.00×）；
 * - [saturation]：色彩饱和度（默认 1.00×）；
 * - [gamma]：暗部伽马（默认 1.00；>1 提亮暗部细节，<1 压深黑位）。
 */
@Serializable
data class VideoColorConfig(
    val hdrMode: HdrToneMapMode = HdrToneMapMode.AUTO,
    val hdrPeakNits: Float = DEFAULT_HDR_PEAK_NITS,
    val exposure: Float = DEFAULT_EXPOSURE,
    val contrast: Float = DEFAULT_CONTRAST,
    val saturation: Float = DEFAULT_SATURATION,
    val gamma: Float = DEFAULT_GAMMA
) {
    fun clamped(): VideoColorConfig = copy(
        hdrPeakNits = hdrPeakNits.coerceFiniteIn(MIN_HDR_PEAK_NITS, MAX_HDR_PEAK_NITS, DEFAULT_HDR_PEAK_NITS),
        exposure = exposure.coerceFiniteIn(MIN_EXPOSURE, MAX_EXPOSURE, DEFAULT_EXPOSURE),
        contrast = contrast.coerceFiniteIn(MIN_CONTRAST, MAX_CONTRAST, DEFAULT_CONTRAST),
        saturation = saturation.coerceFiniteIn(MIN_SATURATION, MAX_SATURATION, DEFAULT_SATURATION),
        gamma = gamma.coerceFiniteIn(MIN_GAMMA, MAX_GAMMA, DEFAULT_GAMMA)
    )

    val hasCustomGrading: Boolean
        get() = kotlin.math.abs(exposure - DEFAULT_EXPOSURE) > EPSILON ||
            kotlin.math.abs(contrast - DEFAULT_CONTRAST) > EPSILON ||
            kotlin.math.abs(saturation - DEFAULT_SATURATION) > EPSILON ||
            kotlin.math.abs(gamma - DEFAULT_GAMMA) > EPSILON

    val hasCustomHdrPeakNits: Boolean
        get() = kotlin.math.abs(hdrPeakNits - DEFAULT_HDR_PEAK_NITS) > 1f

    fun isDefault(): Boolean = hdrMode == HdrToneMapMode.AUTO &&
        !hasCustomHdrPeakNits &&
        !hasCustomGrading

    companion object {
        const val MIN_HDR_PEAK_NITS = 300f
        const val MAX_HDR_PEAK_NITS = 4000f
        const val DEFAULT_HDR_PEAK_NITS = 1000f

        const val MIN_EXPOSURE = 0.50f
        const val MAX_EXPOSURE = 2.00f
        const val DEFAULT_EXPOSURE = 1.00f

        const val MIN_CONTRAST = 0.60f
        const val MAX_CONTRAST = 1.60f
        const val DEFAULT_CONTRAST = 1.00f

        const val MIN_SATURATION = 0.40f
        const val MAX_SATURATION = 1.60f
        const val DEFAULT_SATURATION = 1.00f

        const val MIN_GAMMA = 0.60f
        const val MAX_GAMMA = 1.60f
        const val DEFAULT_GAMMA = 1.00f

        private const val EPSILON = 0.005f
    }
}

/**
 * 实时近距自动对焦（Autofocus）舒适减压强度档位：
 * - [comfortDistanceMeters]：触发近距减压的舒适视距阈值（更远的中远景严格静默归零）；
 * - [reliefFactor]：超限视差减压比例（保留真实立体层次而非压扁成 2D）；
 * - [maxReliefDeg]：动态单眼水平减压上限（度，严防过度推远导致背景发散外斜）。
 */
@Serializable
enum class VrAutofocusStrength(
    val label: String,
    val comfortDistanceMeters: Float,
    val reliefFactor: Float,
    val maxReliefDeg: Float
) {
    SOFT(
        label = "柔和",
        comfortDistanceMeters = 0.50f,
        reliefFactor = 0.60f,
        maxReliefDeg = 4.0f
    ),
    STANDARD(
        label = "标准",
        comfortDistanceMeters = 0.62f,
        reliefFactor = 0.70f,
        maxReliefDeg = 6.0f
    ),
    STRONG(
        label = "强力",
        comfortDistanceMeters = 0.75f,
        reliefFactor = 0.80f,
        maxReliefDeg = 7.5f
    )
}

/**
 * 持久化全局近距自动对焦开关、舒适强度与调试遥测浮层配置。
 */
@Serializable
data class VrAutofocusConfig(
    val enabled: Boolean = false,
    val strength: VrAutofocusStrength = VrAutofocusStrength.STANDARD,
    val debugOverlayEnabled: Boolean = false
)

/**
 * 近距自动对焦实时运行遥测快照（节流同步至 UI 状态徽章与调试面板，避免 60Hz 重组风暴）。
 */
data class VrStereoRuntimeSnapshot(
    val autofocusOffsetDeg: Float = 0f,
    val rawDisparityDeg: Float? = null,
    val residualDisparityDeg: Float? = null,
    val estimatedDistanceMeters: Float? = null,
    val confidence: Float = 0f,
    val matchedPatchCount: Int = 0,
    val totalPatchCount: Int = 0,
    val isReliefActive: Boolean = false,
    val statusReason: String = "未开启",
    val activeZone: String = ""
)

/**
 * 持久化空间字幕参数：
 * - [scaleFactor] 默认 `0.90f`（90%），确保位于视频前方的字幕层在立体视差与微曲面弧度下略小于视频层、边界内收不外溢；
 * - [fontSizeSp] 同时作用于文本字幕字号与 `libass` 相对字体倍率（`fontSizeSp / 24f`）。
 */
@Serializable
data class SubtitleTuningConfig(
    val scaleFactor: Float = DEFAULT_SCALE_FACTOR,
    val fontSizeSp: Float = DEFAULT_FONT_SP,
    val distanceMeters: Float = DEFAULT_DISTANCE_METERS,
    val verticalOffsetDeg: Float = DEFAULT_VERTICAL_OFFSET_DEG,
    val bgAlpha: Float = DEFAULT_BG_ALPHA
) {
    fun clamped(): SubtitleTuningConfig = copy(
        scaleFactor = scaleFactor.coerceFiniteIn(MIN_SCALE_FACTOR, MAX_SCALE_FACTOR, DEFAULT_SCALE_FACTOR),
        fontSizeSp = fontSizeSp.coerceFiniteIn(MIN_FONT_SP, MAX_FONT_SP, DEFAULT_FONT_SP),
        distanceMeters = distanceMeters.coerceFiniteIn(MIN_DISTANCE_METERS, MAX_DISTANCE_METERS, DEFAULT_DISTANCE_METERS),
        verticalOffsetDeg = verticalOffsetDeg.coerceFiniteIn(MIN_VERTICAL_OFFSET_DEG, MAX_VERTICAL_OFFSET_DEG, DEFAULT_VERTICAL_OFFSET_DEG),
        bgAlpha = bgAlpha.coerceFiniteIn(MIN_BG_ALPHA, MAX_BG_ALPHA, DEFAULT_BG_ALPHA)
    )

    companion object {
        const val MIN_SCALE_FACTOR = 0.65f
        const val MAX_SCALE_FACTOR = 1.05f
        const val DEFAULT_SCALE_FACTOR = 0.90f

        const val MIN_FONT_SP = 16f
        const val MAX_FONT_SP = 42f
        const val DEFAULT_FONT_SP = 24f

        const val MIN_DISTANCE_METERS = 1.40f
        const val MAX_DISTANCE_METERS = 2.60f
        const val DEFAULT_DISTANCE_METERS = 1.85f

        const val MIN_VERTICAL_OFFSET_DEG = -16f
        const val MAX_VERTICAL_OFFSET_DEG = 4f
        const val DEFAULT_VERTICAL_OFFSET_DEG = -7.5f

        const val MIN_BG_ALPHA = 0f
        const val MAX_BG_ALPHA = 0.95f
        const val DEFAULT_BG_ALPHA = 0.65f
    }
}

/**
 * 持久化空间观影与主界面尺寸/距离配置（自动记住用户的屏幕大小与距离，不包含 HDR 临时调色参数）。
 */
@Serializable
data class CinemaDisplayConfig(
    val screenDistanceMeters: Float = DEFAULT_SCREEN_DISTANCE_METERS,
    val screenScale: Float = DEFAULT_SCREEN_SCALE,
    val browserDistanceMeters: Float = DEFAULT_BROWSER_DISTANCE_METERS,
    val browserScale: Float = DEFAULT_BROWSER_SCALE
) {
    fun clamped(): CinemaDisplayConfig = copy(
        screenDistanceMeters = screenDistanceMeters.coerceFiniteIn(
            MIN_SCREEN_DISTANCE_METERS,
            MAX_SCREEN_DISTANCE_METERS,
            DEFAULT_SCREEN_DISTANCE_METERS
        ),
        screenScale = screenScale.coerceFiniteIn(MIN_SCREEN_SCALE, MAX_SCREEN_SCALE, DEFAULT_SCREEN_SCALE),
        browserDistanceMeters = browserDistanceMeters.coerceFiniteIn(
            MIN_BROWSER_DISTANCE_METERS,
            MAX_BROWSER_DISTANCE_METERS,
            DEFAULT_BROWSER_DISTANCE_METERS
        ),
        browserScale = browserScale.coerceFiniteIn(MIN_BROWSER_SCALE, MAX_BROWSER_SCALE, DEFAULT_BROWSER_SCALE)
    )

    companion object {
        const val MIN_SCREEN_DISTANCE_METERS = 1.6f
        const val MAX_SCREEN_DISTANCE_METERS = 4.5f
        const val DEFAULT_SCREEN_DISTANCE_METERS = 2.6f

        const val MIN_SCREEN_SCALE = 0.6f
        const val MAX_SCREEN_SCALE = 1.6f
        const val DEFAULT_SCREEN_SCALE = 1.0f

        const val MIN_BROWSER_DISTANCE_METERS = 1.20f
        const val MAX_BROWSER_DISTANCE_METERS = 3.20f
        const val DEFAULT_BROWSER_DISTANCE_METERS = 1.85f

        const val MIN_BROWSER_SCALE = 0.70f
        const val MAX_BROWSER_SCALE = 1.40f
        const val DEFAULT_BROWSER_SCALE = 1.00f
    }
}

@Serializable
data class VideoFormatSpec(
    val projection: VideoProjection = VideoProjection.CURVED_2D,
    val stereoLayout: StereoLayout = StereoLayout.MONO
)

@Serializable
data class ServerConfig(
    val id: String,
    val name: String,
    val type: SourceType = SourceType.EMBY,
    val baseUrl: String,
    val username: String = "",
    val password: String = "",
    val accessToken: String = "",
    val userId: String = "",
    val customUserAgent: String = DEFAULT_USER_AGENT,
    val customHeaders: Map<String, String> = emptyMap(),
    val favoriteDirs: List<String> = emptyList(),
    val pinnedDirs: List<String> = emptyList(),
    val webDavScanPolicy: WebDavScanPolicy = WebDavScanPolicy.SMART_INCREMENTAL,
    val isLocked: Boolean = false
) {
    companion object {
        const val DEFAULT_USER_AGENT = "SpatialCinemaVR/0.1 (Quest3; HorizonOS)"
    }
}

/**
 * 用户明确约束：
 * 正式客户端仅保留真实媒体源类型（Emby / WebDAV），禁止在 app/src/main 中重新引入内置 Demo/假片库。
 * 测试与联调所需的假数据仅允许保留在 mock-server/ 和 app/src/test/ 中。
 */
@Serializable
enum class SourceType {
    EMBY,
    WEBDAV
}

/**
 * 当前选中媒体源的显式连通状态（用于左上角与主界面明确呈现连接中/已连接/失败与重试入口，绝不静默失败）。
 */
enum class ServerConnectionStatus {
    IDLE,
    CONNECTING,
    CONNECTED,
    FAILED
}

@Serializable
data class AppSecretsConfig(
    val servers: List<ServerConfig> = emptyList(),
    val activeServerId: String? = null,
    val tmdbApiKey: String = "",
    val aiBaseUrl: String = "",
    val aiModel: String = "",
    val aiApiKey: String = "",
    val volcAsrAppId: String = "",
    val volcAsrAccessToken: String = "",
    val volcAsrResourceId: String = DEFAULT_VOLC_ASR_RESOURCE_ID,
    val defaultUserAgent: String = ServerConfig.DEFAULT_USER_AGENT,
    val privacyPinHash: String = "",
    val controllerAntiDrift: ControllerAntiDriftConfig = ControllerAntiDriftConfig(),
    val handMicrogesturesEnabled: Boolean = true,
    val hideControllersDuringPlayback: Boolean = false,
    val embyPosterAspect: PosterCardAspect = PosterCardAspect.PORTRAIT,
    val videoColorConfig: VideoColorConfig = VideoColorConfig(),
    val subtitleTuningConfig: SubtitleTuningConfig = SubtitleTuningConfig(),
    val cinemaDisplayConfig: CinemaDisplayConfig = CinemaDisplayConfig(),
    val vrAutofocusConfig: VrAutofocusConfig = VrAutofocusConfig()
) {
    companion object {
        const val SEED_VOLC_ASR_RESOURCE_ID = "volc.seedasr.sauc.duration"
        const val LEGACY_VOLC_ASR_RESOURCE_ID = "volc.bigasr.sauc.duration"
        const val DEFAULT_VOLC_ASR_RESOURCE_ID = SEED_VOLC_ASR_RESOURCE_ID
    }
}

@Serializable
data class MediaLibrary(
    val id: String,
    val name: String,
    val collectionType: String = "movies",
    val imageUrl: String? = null
)

@Serializable
data class MediaStreamInfo(
    val type: String,
    val index: Int = 0,
    val displayTitle: String? = null,
    val title: String? = null,
    val codec: String? = null,
    val codecTag: String? = null,
    val profile: String? = null,
    val level: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val aspectRatio: String? = null,
    val frameRate: Float? = null,
    val bitRate: Long? = null,
    val bitDepth: Int? = null,
    val videoRange: String? = null,
    val colorSpace: String? = null,
    val language: String? = null,
    val channels: Int? = null,
    val channelLayout: String? = null,
    val sampleRate: Int? = null,
    val isDefault: Boolean = false,
    val isExternal: Boolean = false
)

@Serializable
data class MediaSourceInfo(
    val id: String = "",
    val name: String? = null,
    val path: String? = null,
    val container: String? = null,
    val sizeBytes: Long? = null,
    val bitrate: Long? = null,
    val runtimeTicks: Long? = null,
    val streams: List<MediaStreamInfo> = emptyList()
)

@Serializable
data class MediaItem(
    val id: String,
    val title: String,
    val originalTitle: String? = null,
    val type: MediaType,
    val overview: String = "",
    val year: Int? = null,
    val rating: Float? = null,
    val genres: List<String> = emptyList(),
    val primaryImageUrl: String? = null,
    val backdropImageUrl: String? = null,
    val thumbImageUrl: String? = null,
    val runtimeTicks: Long = 0L,
    val playbackPositionTicks: Long = 0L,
    val played: Boolean = false,
    val filePath: String? = null,
    val seriesId: String? = null,
    val seriesName: String? = null,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val tmdbId: Int? = null,
    val isFolder: Boolean = false,
    val dateCreated: String? = null,
    val partCount: Int = 1,
    val mediaSources: List<MediaSourceInfo> = emptyList(),
    val isCollection: Boolean = false
) {
    val durationMs: Long get() = runtimeTicks / 10_000L
    val positionMs: Long get() = playbackPositionTicks / 10_000L
    val progressFraction: Float
        get() = if (runtimeTicks > 0L) (playbackPositionTicks.toFloat() / runtimeTicks).coerceIn(0f, 1f) else 0f
}

/**
 * 平等多 CD / 多分段条目（主片 CD1 与 Emby AdditionalParts CD2/CD3... 完全平权展示，类似剧集选集）。
 */
data class MediaPartItem(
    val partNumber: Int,
    val badgeLabel: String,
    val item: MediaItem
)

object MediaPartHelper {
    private val PART_TAG_REGEX = Regex(
        pattern = """(?i)(?:^|[\s._\-\[\(（【])(cd|disc|disk|part|pt)[\s._\-]?0*(\d{1,2})(?:$|[\s._\-\]\)）】])"""
    )
    private val URL_CREDS_REGEX = Regex("""(?i)\b(https?|davs?|ftp|smb|rtsp|rtmp)://[^/\s?#]+@""")
    private val PERCENT_ENCODED_RUN_REGEX = Regex("""(?:%[0-9A-Fa-f]{2})+""")
    private val SENSITIVE_QUERY_KEYS = setOf(
        "api_key",
        "apikey",
        "token",
        "access_token",
        "sign",
        "signature",
        "password",
        "pwd",
        "secret",
        "auth",
        "key"
    )

    /**
     * 将主片与额外分段合并为平权的完整分段列表（仅当总段数 >= 2 时返回非空列表）。
     */
    fun buildEqualParts(primary: MediaItem, additionalParts: List<MediaItem>): List<MediaPartItem> {
        if (additionalParts.isEmpty()) return emptyList()
        val seenIds = linkedSetOf(primary.id)
        val ordered = mutableListOf(primary)
        additionalParts.forEach { extra ->
            if (seenIds.add(extra.id)) {
                ordered += extra
            }
        }
        if (ordered.size < 2) return emptyList()

        return ordered.mapIndexed { idx, partItem ->
            val partNum = idx + 1
            val badge = partItem.filePath?.trim()?.takeIf { it.isNotEmpty() }
                ?.let { matchPartBadge(extractFileName(it)) }
                ?: partItem.title.trim().takeIf { it.isNotEmpty() }?.let(::matchPartBadge)
                ?: "CD$partNum"
            MediaPartItem(
                partNumber = partNum,
                badgeLabel = badge,
                item = partItem
            )
        }
    }

    fun extractPartBadge(pathOrTitle: String?, fallbackNumber: Int): String {
        val raw = pathOrTitle?.trim().orEmpty()
        if (raw.isNotEmpty()) {
            val isPath = '/' in raw || '\\' in raw
            val target = if (isPath) extractFileName(raw) else raw
            matchPartBadge(target)?.let { return it }
        }
        return "CD$fallbackNumber"
    }

    /**
     * 剥离 URL 中可能内嵌的 `user:pass@` 凭据并脱敏敏感 query 参数，
     * 同时安全解码 `%XX` UTF-8 编码而不破坏字面量 `+` 与本地路径，用于界面「媒体信息」路径展示。
     */
    fun sanitizePathForDisplay(rawPath: String?): String? {
        val trimmed = rawPath?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val withoutCreds = URL_CREDS_REGEX.replace(trimmed) { match ->
            "${match.groupValues[1]}://"
        }
        val redacted = redactSensitiveQueryParams(withoutCreds)
        return decodePercentSequences(redacted)
    }

    private fun extractFileName(rawPath: String): String =
        rawPath.substringBefore('#')
            .substringBefore('?')
            .substringAfterLast('/')
            .substringAfterLast('\\')

    private fun matchPartBadge(text: String): String? {
        if (text.isEmpty()) return null
        val match = PART_TAG_REGEX.findAll(text)
            .mapNotNull { m ->
                val num = m.groupValues[2].toIntOrNull() ?: return@mapNotNull null
                if (num <= 0) return@mapNotNull null
                m.groupValues[1].uppercase(Locale.ROOT) to num
            }
            .lastOrNull()
            ?: return null
        val (prefixRaw, num) = match
        val normalizedPrefix = when (prefixRaw) {
            "CD" -> "CD"
            "DISC", "DISK" -> "Disc "
            else -> "Part "
        }
        return "$normalizedPrefix$num"
    }

    private fun redactSensitiveQueryParams(input: String): String {
        val qIndex = input.indexOf('?')
        if (qIndex < 0) return input
        val prefix = input.substring(0, qIndex)
        val afterQuery = input.substring(qIndex + 1)
        val hashIndex = afterQuery.indexOf('#')
        val queryPart = if (hashIndex >= 0) afterQuery.substring(0, hashIndex) else afterQuery
        val fragmentPart = if (hashIndex >= 0) afterQuery.substring(hashIndex) else ""
        if (queryPart.isEmpty()) return input

        val sanitizedQuery = queryPart.split('&').joinToString("&") { param ->
            val eqIdx = param.indexOf('=')
            if (eqIdx > 0) {
                val rawKey = param.substring(0, eqIdx)
                val normalizedKey = decodePercentSequences(rawKey).trim().lowercase(Locale.ROOT)
                if (normalizedKey in SENSITIVE_QUERY_KEYS) {
                    "$rawKey=***"
                } else {
                    param
                }
            } else {
                param
            }
        }
        return "$prefix?$sanitizedQuery$fragmentPart"
    }

    private fun decodePercentSequences(input: String): String {
        if (!PERCENT_ENCODED_RUN_REGEX.containsMatchIn(input)) return input
        return PERCENT_ENCODED_RUN_REGEX.replace(input) { match ->
            val encoded = match.value
            val byteCount = encoded.length / 3
            val bytes = ByteArray(byteCount)
            for (i in 0 until byteCount) {
                val hi = Character.digit(encoded[i * 3 + 1], 16)
                val lo = Character.digit(encoded[i * 3 + 2], 16)
                bytes[i] = ((hi shl 4) or lo).toByte()
            }
            runCatching {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString()
            }.getOrDefault(encoded)
        }
    }
}

@Serializable
data class Season(
    val id: String,
    val seriesId: String,
    val name: String,
    val seasonNumber: Int,
    val primaryImageUrl: String? = null,
    val episodeCount: Int = 0
)

@Serializable
data class Episode(
    val id: String,
    val seriesId: String,
    val seasonId: String,
    val title: String,
    val overview: String = "",
    val seasonNumber: Int,
    val episodeNumber: Int,
    val primaryImageUrl: String? = null,
    val runtimeTicks: Long = 0L,
    val playbackPositionTicks: Long = 0L,
    val played: Boolean = false,
    val filePath: String? = null
) {
    val positionMs: Long get() = playbackPositionTicks / 10_000L
    val durationMs: Long get() = runtimeTicks / 10_000L

    fun toMediaItem(backdropUrl: String? = null, seriesName: String? = null): MediaItem = MediaItem(
        id = id,
        title = title,
        type = MediaType.EPISODE,
        overview = overview,
        primaryImageUrl = primaryImageUrl,
        backdropImageUrl = backdropUrl,
        runtimeTicks = runtimeTicks,
        playbackPositionTicks = playbackPositionTicks,
        played = played,
        filePath = filePath,
        seriesId = seriesId,
        seriesName = seriesName,
        seasonNumber = seasonNumber,
        episodeNumber = episodeNumber
    )
}

@Serializable
data class SeriesDetail(
    val item: MediaItem,
    val seasons: List<Season>,
    val episodesBySeason: Map<String, List<Episode>> = emptyMap()
)

@Serializable
data class SubtitleTrackSpec(
    val id: String,
    val title: String,
    val language: String,
    val url: String? = null,
    val mimeType: String = "application/x-subrip",
    val isExternal: Boolean = false,
    val isDefault: Boolean = false
)

@Serializable
data class AudioTrackSpec(
    val id: String,
    val title: String,
    val language: String,
    val codec: String,
    val channels: Int = 2,
    val isDefault: Boolean = false
)

@Serializable
data class PlaybackSpec(
    val itemId: String,
    val title: String,
    val mediaSourceId: String,
    val playSessionId: String,
    val streamUrl: String,
    val fallbackStreamUrls: List<String> = emptyList(),
    val containerHint: String? = null,
    val requestHeaders: Map<String, String> = emptyMap(),
    val auxiliaryOriginHeaders: Map<String, Map<String, String>> = emptyMap(),
    val userAgent: String = ServerConfig.DEFAULT_USER_AGENT,
    val startPositionMs: Long = 0L,
    val detectedFormat: VideoFormatSpec = VideoFormatSpec(),
    val externalSubtitles: List<SubtitleTrackSpec> = emptyList(),
    val audioTracks: List<AudioTrackSpec> = emptyList(),
    val filePathHint: String? = null,
    val loopbackRewriteHost: String? = null
)

data class PaginatedItems(
    val items: List<MediaItem>,
    val totalCount: Int
)

enum class MediaSortBy {
    DATE_CREATED,
    NAME,
    RATING,
    YEAR,
    DURATION,
    RANDOM
}

@Serializable
enum class SortDirection {
    DESCENDING,
    ASCENDING;

    fun toggled(): SortDirection = if (this == DESCENDING) ASCENDING else DESCENDING

    companion object {
        fun defaultFor(sortBy: MediaSortBy): SortDirection = when (sortBy) {
            MediaSortBy.NAME -> ASCENDING
            MediaSortBy.DATE_CREATED,
            MediaSortBy.RATING,
            MediaSortBy.YEAR,
            MediaSortBy.DURATION,
            MediaSortBy.RANDOM -> DESCENDING
        }
    }
}

enum class VoiceSearchPhase {
    IDLE,
    CONNECTING,
    LISTENING,
    FINALIZING,
    ERROR
}

data class VoiceSearchUiState(
    val phase: VoiceSearchPhase = VoiceSearchPhase.IDLE,
    val liveTranscript: String = "",
    val audioLevel: Float = 0f,
    val errorMessage: String? = null
) {
    val isActive: Boolean
        get() = phase == VoiceSearchPhase.CONNECTING ||
            phase == VoiceSearchPhase.LISTENING ||
            phase == VoiceSearchPhase.FINALIZING
}

@Serializable
data class LibraryLatestShelf(
    val library: MediaLibrary,
    val items: List<MediaItem>
)

data class EmbyFolderCrumb(
    val id: String,
    val name: String
)

data class PlaybackQueueEntry(
    val item: MediaItem,
    val subtitleLabel: String = ""
)
