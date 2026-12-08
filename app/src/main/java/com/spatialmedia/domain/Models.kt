package com.spatialmedia.domain

import kotlinx.serialization.Serializable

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
    val embyPosterAspect: PosterCardAspect = PosterCardAspect.PORTRAIT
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
    val isFolder: Boolean = false
) {
    val durationMs: Long get() = runtimeTicks / 10_000L
    val positionMs: Long get() = playbackPositionTicks / 10_000L
    val progressFraction: Float
        get() = if (runtimeTicks > 0L) (playbackPositionTicks.toFloat() / runtimeTicks).coerceIn(0f, 1f) else 0f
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
    DURATION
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
            MediaSortBy.DURATION -> DESCENDING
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
