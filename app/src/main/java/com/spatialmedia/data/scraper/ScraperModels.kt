package com.spatialmedia.data.scraper

import com.spatialmedia.domain.MediaType
import kotlinx.serialization.Serializable

/**
 * 元数据来源层级，对应三层混合刮削架构（L1 本地 -> L2 规则+TMDB -> L3 AI+TMDB -> 文件名兜底）。
 */
@Serializable
enum class MetadataSource {
    LOCAL_NFO,
    TMDB,
    AI_TMDB,
    FILENAME
}

/**
 * 标准媒体库文件名与目录上下文的确定性解析结果。
 */
@Serializable
data class ParsedMediaFilename(
    val cleanTitle: String,
    val secondaryTitle: String? = null,
    val year: Int? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val isTvShowHint: Boolean = false,
    val mediaBadges: List<String> = emptyList(),
    val confidence: Float = 0f,
    val rawFilename: String = "",
    val parentDirectoryHint: String? = null
)

/**
 * 刮削完成后的统一媒体元数据结果。
 */
@Serializable
data class ScrapedMetadata(
    val tmdbId: Int? = null,
    val mediaType: MediaType,
    val title: String,
    val originalTitle: String? = null,
    val overview: String = "",
    val year: Int? = null,
    val rating: Float? = null,
    val genres: List<String> = emptyList(),
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val episodeTitle: String? = null,
    val episodeStillUrl: String? = null,
    val mediaBadges: List<String> = emptyList(),
    val source: MetadataSource = MetadataSource.FILENAME,
    val confidence: Float = 0f,
    val isManualOverride: Boolean = false,
    val scrapeSignature: String = "",
    val tmdbAttempted: Boolean = false,
    val aiAttempted: Boolean = false
)

/**
 * 刮削阶段枚举。
 */
@Serializable
enum class ScrapePhase {
    IDLE,
    LOCAL_METADATA,
    TMDB_MATCHING,
    AI_FALLBACK,
    COMPLETED,
    FAILED
}

/**
 * 批量刮削实时进度模型（面向 UI 展示的简体中文状态文案）。
 */
@Serializable
data class ScrapeProgress(
    val totalCount: Int = 0,
    val processedCount: Int = 0,
    val matchedCount: Int = 0,
    val aiFallbackCount: Int = 0,
    val phase: ScrapePhase = ScrapePhase.IDLE,
    val currentItemTitle: String = "",
    val statusMessage: String = "",
    val localNfoCount: Int = 0,
    val tmdbMatchedCount: Int = 0,
    val aiMatchedCount: Int = 0,
    val failedCount: Int = 0,
    val aiActiveCount: Int = 0,
    val aiLastDetail: String = ""
) {
    val fraction: Float
        get() = if (totalCount > 0) (processedCount.toFloat() / totalCount).coerceIn(0f, 1f) else 0f
}

/**
 * 单条刮削实时追踪记录（仅驻留本机内存用于向用户实时展示匹配来源与 AI 参与细节，不写入脱敏导出日志）。
 */
data class ScrapeActivityEntry(
    val itemId: String,
    val displayTitle: String,
    val source: MetadataSource,
    val matched: Boolean,
    val aiInvolved: Boolean = false,
    val detail: String = "",
    val timestampMs: Long = System.currentTimeMillis()
)

/**
 * AI 兜底客户端的每日 Token 消耗与配额保护状态。
 */
@Serializable
data class AiTokenBudgetState(
    val dateKey: String,
    val usedTokens: Int = 0,
    val dailyLimitTokens: Int = DEFAULT_DAILY_TOKEN_LIMIT,
    val requestCount: Int = 0,
    val skippedBatchCount: Int = 0
) {
    val remainingTokens: Int
        get() = (dailyLimitTokens - usedTokens).coerceAtLeast(0)

    val isExhausted: Boolean
        get() = dailyLimitTokens <= 0 || usedTokens >= dailyLimitTokens

    val usageFraction: Float
        get() = if (dailyLimitTokens > 0) (usedTokens.toFloat() / dailyLimitTokens).coerceIn(0f, 1f) else 1f

    companion object {
        const val DEFAULT_DAILY_TOKEN_LIMIT = 50_000
    }
}

/**
 * L1 本地 NFO / 同目录海报等本地已存在元数据提示。
 */
@Serializable
data class LocalMetadataHint(
    val tmdbId: Int? = null,
    val mediaType: MediaType? = null,
    val title: String? = null,
    val originalTitle: String? = null,
    val overview: String? = null,
    val year: Int? = null,
    val rating: Float? = null,
    val genres: List<String> = emptyList(),
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val episodeTitle: String? = null,
    val hasLocalNfo: Boolean = true,
    val hasLocalArtwork: Boolean = !posterUrl.isNullOrBlank(),
    val needsTmdbSupplement: Boolean = false
)

/**
 * 提交给混合刮削引擎的单个待刮削媒体项。
 */
@Serializable
data class ScrapeTarget(
    val itemId: String,
    val relativePath: String,
    val localMetadata: LocalMetadataHint? = null,
    val scrapeSignature: String = "",
    val skipTmdbL2: Boolean = false
)

/**
 * 单条媒体的完整刮削产出（同时保留确定性解析与最终元数据）。
 */
@Serializable
data class ScrapeItemResult(
    val itemId: String,
    val relativePath: String,
    val parsed: ParsedMediaFilename,
    val metadata: ScrapedMetadata,
    val aiInvolved: Boolean = false,
    val aiDetail: String = ""
)

/**
 * 批量刮削总体返回结果。
 */
@Serializable
data class BatchScrapeResult(
    val results: Map<String, ScrapeItemResult>,
    val progress: ScrapeProgress,
    val aiTokenBudget: AiTokenBudgetState
)
