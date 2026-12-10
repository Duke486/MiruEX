package com.spatialmedia.data.scraper

import com.spatialmedia.domain.DiagnosticLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import java.io.ByteArrayOutputStream
import java.io.IOException

class TmdbApiException(
    val statusCode: Int,
    val endpoint: String,
    message: String
) : IOException(message)

@Serializable
data class TmdbSearchMovieResponse(
    val page: Int = 1,
    val results: List<TmdbMovieResult> = emptyList(),
    @SerialName("total_results") val totalResults: Int = 0
)

@Serializable
data class TmdbMovieResult(
    val id: Int,
    val title: String = "",
    @SerialName("original_title") val originalTitle: String? = null,
    val overview: String = "",
    @SerialName("release_date") val releaseDate: String? = null,
    @SerialName("vote_average") val voteAverage: Float? = null,
    val popularity: Float = 0f,
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("backdrop_path") val backdropPath: String? = null,
    @SerialName("genre_ids") val genreIds: List<Int> = emptyList()
) {
    val releaseYear: Int?
        get() = releaseDate?.take(4)?.toIntOrNull()
}

@Serializable
data class TmdbSearchTvResponse(
    val page: Int = 1,
    val results: List<TmdbTvResult> = emptyList(),
    @SerialName("total_results") val totalResults: Int = 0
)

@Serializable
data class TmdbTvResult(
    val id: Int,
    val name: String = "",
    @SerialName("original_name") val originalName: String? = null,
    val overview: String = "",
    @SerialName("first_air_date") val firstAirDate: String? = null,
    @SerialName("vote_average") val voteAverage: Float? = null,
    val popularity: Float = 0f,
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("backdrop_path") val backdropPath: String? = null,
    @SerialName("genre_ids") val genreIds: List<Int> = emptyList()
) {
    val firstAirYear: Int?
        get() = firstAirDate?.take(4)?.toIntOrNull()
}

@Serializable
data class TmdbGenre(
    val id: Int,
    val name: String
)

@Serializable
data class TmdbMovieDetail(
    val id: Int,
    val title: String = "",
    @SerialName("original_title") val originalTitle: String? = null,
    val overview: String = "",
    @SerialName("release_date") val releaseDate: String? = null,
    @SerialName("vote_average") val voteAverage: Float? = null,
    val genres: List<TmdbGenre> = emptyList(),
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("backdrop_path") val backdropPath: String? = null,
    val runtime: Int? = null
) {
    val releaseYear: Int?
        get() = releaseDate?.take(4)?.toIntOrNull()
}

@Serializable
data class TmdbTvDetail(
    val id: Int,
    val name: String = "",
    @SerialName("original_name") val originalName: String? = null,
    val overview: String = "",
    @SerialName("first_air_date") val firstAirDate: String? = null,
    @SerialName("vote_average") val voteAverage: Float? = null,
    val genres: List<TmdbGenre> = emptyList(),
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("backdrop_path") val backdropPath: String? = null,
    @SerialName("number_of_seasons") val numberOfSeasons: Int? = null,
    @SerialName("number_of_episodes") val numberOfEpisodes: Int? = null
) {
    val firstAirYear: Int?
        get() = firstAirDate?.take(4)?.toIntOrNull()
}

@Serializable
data class TmdbEpisodeDetail(
    val id: Int = 0,
    val name: String = "",
    val overview: String = "",
    @SerialName("season_number") val seasonNumber: Int = 1,
    @SerialName("episode_number") val episodeNumber: Int = 1,
    @SerialName("still_path") val stillPath: String? = null,
    @SerialName("vote_average") val voteAverage: Float? = null,
    @SerialName("air_date") val airDate: String? = null
)

@Serializable
data class TmdbSeasonDetail(
    val id: Int = 0,
    val name: String = "",
    val overview: String = "",
    @SerialName("season_number") val seasonNumber: Int = 1,
    @SerialName("poster_path") val posterPath: String? = null,
    val episodes: List<TmdbEpisodeDetail> = emptyList()
)

/**
 * TMDB API v3 客户端（基于 OkHttp + Kotlinx Serialization）。
 *
 * 特性：
 * - 支持自定义 `baseUrl`（便于单元测试 MockWebServer 及用户自建反代）；
 * - 强制请求 Quest 3 安全缩略图尺寸防 OOM：海报 `w342`，背景图 `w1280`，剧照 `w300`；
 * - 中文（`zh-CN`）检索或详情缺失简介/结果时，自动回退 `en-US` 并保留中文主标题；
 * - 严格遵守 Zero-Leak 零泄露规范，绝不在日志中输出 API Key。
 */
class TmdbApiClient(
    private val okHttpClient: OkHttpClient,
    private val apiKeyProvider: () -> String,
    baseUrl: String = DEFAULT_BASE_URL,
    imageBaseUrl: String = DEFAULT_IMAGE_BASE_URL,
    private val logger: DiagnosticLogger? = null,
    private val delayFn: suspend (Long) -> Unit = { delay(it) }
) {
    constructor(
        okHttpClient: OkHttpClient,
        apiKey: String,
        baseUrl: String = DEFAULT_BASE_URL,
        imageBaseUrl: String = DEFAULT_IMAGE_BASE_URL,
        logger: DiagnosticLogger? = null,
        delayFn: suspend (Long) -> Unit = { delay(it) }
    ) : this(
        okHttpClient = okHttpClient,
        apiKeyProvider = { apiKey },
        baseUrl = baseUrl,
        imageBaseUrl = imageBaseUrl,
        logger = logger,
        delayFn = delayFn
    )

    private val normalizedBaseUrl: String = baseUrl.trim().trimEnd('/')
    private val normalizedImageBaseUrl: String = imageBaseUrl.trim().trimEnd('/')

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    fun isConfigured(): Boolean = apiKeyProvider().isNotBlank()

    /**
     * 按 Quest 3 内存安全规范拼接海报 URL（固定 `w342` 防止原图 OOM）。
     */
    fun buildPosterUrl(posterPath: String?): String? =
        buildImageUrl(posterPath, POSTER_SIZE)

    /**
     * 按 Quest 3 内存安全规范拼接背景图 URL（固定 `w1280` 防止原图 OOM）。
     */
    fun buildBackdropUrl(backdropPath: String?): String? =
        buildImageUrl(backdropPath, BACKDROP_SIZE)

    /**
     * 按 Quest 3 内存安全规范拼接单集剧照 URL（固定 `w300`）。
     */
    fun buildStillUrl(stillPath: String?): String? =
        buildImageUrl(stillPath, STILL_SIZE)

    private fun buildImageUrl(relativePath: String?, sizeSegment: String): String? {
        val cleaned = relativePath?.trim().orEmpty()
        if (cleaned.isEmpty()) return null
        if (cleaned.startsWith("http://") || cleaned.startsWith("https://")) return cleaned
        val normalizedPath = if (cleaned.startsWith("/")) cleaned else "/$cleaned"
        return "$normalizedImageBaseUrl/$sizeSegment$normalizedPath"
    }

    /**
     * 搜索电影；当 `language` 为 `zh-CN` 且未命中结果或首条缺少简介时，自动回退 `en-US` 补全。
     */
    suspend fun searchMovie(
        query: String,
        year: Int? = null,
        language: String = DEFAULT_LANGUAGE
    ): List<TmdbMovieResult> {
        val trimmedQuery = query.trim()
        if (trimmedQuery.isEmpty() || !isConfigured()) return emptyList()

        val primary = executeSearchMovie(trimmedQuery, year, language)
        if (language.equals(FALLBACK_LANGUAGE, ignoreCase = true)) {
            return primary
        }

        if (primary.isEmpty()) {
            return runCatching { executeSearchMovie(trimmedQuery, year, FALLBACK_LANGUAGE) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrDefault(emptyList())
        }

        val topMatch = primary.first()
        val needsOverviewBackfill = topMatch.title.isBlank() || topMatch.overview.isBlank()
        if (!needsOverviewBackfill) return primary

        val fallbackById = runCatching { executeSearchMovie(trimmedQuery, year, FALLBACK_LANGUAGE) }
            .onFailure { if (it is CancellationException) throw it }
            .getOrDefault(emptyList())
            .associateBy { it.id }

        if (fallbackById.isEmpty()) return primary

        return primary.map { item ->
            val en = fallbackById[item.id] ?: return@map item
            item.copy(
                title = item.title.ifBlank { en.title },
                originalTitle = item.originalTitle?.ifBlank { en.originalTitle } ?: en.originalTitle,
                overview = item.overview.ifBlank { en.overview },
                posterPath = item.posterPath ?: en.posterPath,
                backdropPath = item.backdropPath ?: en.backdropPath
            )
        }
    }

    /**
     * 搜索剧集；当 `language` 为 `zh-CN` 且未命中结果或首条缺少简介时，自动回退 `en-US` 补全。
     */
    suspend fun searchTv(
        query: String,
        year: Int? = null,
        language: String = DEFAULT_LANGUAGE
    ): List<TmdbTvResult> {
        val trimmedQuery = query.trim()
        if (trimmedQuery.isEmpty() || !isConfigured()) return emptyList()

        val primary = executeSearchTv(trimmedQuery, year, language)
        if (language.equals(FALLBACK_LANGUAGE, ignoreCase = true)) {
            return primary
        }

        if (primary.isEmpty()) {
            return runCatching { executeSearchTv(trimmedQuery, year, FALLBACK_LANGUAGE) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrDefault(emptyList())
        }

        val topMatch = primary.first()
        val needsOverviewBackfill = topMatch.name.isBlank() || topMatch.overview.isBlank()
        if (!needsOverviewBackfill) return primary

        val fallbackById = runCatching { executeSearchTv(trimmedQuery, year, FALLBACK_LANGUAGE) }
            .onFailure { if (it is CancellationException) throw it }
            .getOrDefault(emptyList())
            .associateBy { it.id }

        if (fallbackById.isEmpty()) return primary

        return primary.map { item ->
            val en = fallbackById[item.id] ?: return@map item
            item.copy(
                name = item.name.ifBlank { en.name },
                originalName = item.originalName?.ifBlank { en.originalName } ?: en.originalName,
                overview = item.overview.ifBlank { en.overview },
                posterPath = item.posterPath ?: en.posterPath,
                backdropPath = item.backdropPath ?: en.backdropPath
            )
        }
    }

    /**
     * 获取电影详情；若中文简介缺失则自动请求 `en-US` 补齐简介与缺失图片。
     */
    suspend fun getMovieDetail(
        tmdbId: Int,
        language: String = DEFAULT_LANGUAGE
    ): TmdbMovieDetail {
        val primary = executeGet(
            pathSegments = listOf("movie", tmdbId.toString()),
            queryParams = mapOf("language" to language),
            endpointLabel = "movie_detail"
        ) { json.decodeFromString<TmdbMovieDetail>(it) }
        if (language.equals(FALLBACK_LANGUAGE, ignoreCase = true) ||
            (primary.overview.isNotBlank() && primary.posterPath != null && primary.backdropPath != null)
        ) {
            return primary
        }

        val en = runCatching {
            executeGet(
                pathSegments = listOf("movie", tmdbId.toString()),
                queryParams = mapOf("language" to FALLBACK_LANGUAGE),
                endpointLabel = "movie_detail_fallback"
            ) { json.decodeFromString<TmdbMovieDetail>(it) }
        }.onFailure { if (it is CancellationException) throw it }.getOrNull() ?: return primary

        return primary.copy(
            title = primary.title.ifBlank { en.title },
            originalTitle = primary.originalTitle?.ifBlank { en.originalTitle } ?: en.originalTitle,
            overview = primary.overview.ifBlank { en.overview },
            posterPath = primary.posterPath ?: en.posterPath,
            backdropPath = primary.backdropPath ?: en.backdropPath,
            genres = primary.genres.ifEmpty { en.genres }
        )
    }

    /**
     * 获取剧集详情；若中文简介缺失则自动请求 `en-US` 补齐简介与缺失图片。
     */
    suspend fun getTvDetail(
        tmdbId: Int,
        language: String = DEFAULT_LANGUAGE
    ): TmdbTvDetail {
        val primary = executeGet(
            pathSegments = listOf("tv", tmdbId.toString()),
            queryParams = mapOf("language" to language),
            endpointLabel = "tv_detail"
        ) { json.decodeFromString<TmdbTvDetail>(it) }
        if (language.equals(FALLBACK_LANGUAGE, ignoreCase = true) ||
            (primary.overview.isNotBlank() && primary.posterPath != null && primary.backdropPath != null)
        ) {
            return primary
        }

        val en = runCatching {
            executeGet(
                pathSegments = listOf("tv", tmdbId.toString()),
                queryParams = mapOf("language" to FALLBACK_LANGUAGE),
                endpointLabel = "tv_detail_fallback"
            ) { json.decodeFromString<TmdbTvDetail>(it) }
        }.onFailure { if (it is CancellationException) throw it }.getOrNull() ?: return primary

        return primary.copy(
            name = primary.name.ifBlank { en.name },
            originalName = primary.originalName?.ifBlank { en.originalName } ?: en.originalName,
            overview = primary.overview.ifBlank { en.overview },
            posterPath = primary.posterPath ?: en.posterPath,
            backdropPath = primary.backdropPath ?: en.backdropPath,
            genres = primary.genres.ifEmpty { en.genres }
        )
    }

    /**
     * 获取剧集分季详情（含每集标题、简介与剧照）；若部分分集简介缺失自动回退 `en-US` 补齐。
     */
    suspend fun getSeasonDetail(
        tvId: Int,
        seasonNumber: Int,
        language: String = DEFAULT_LANGUAGE
    ): TmdbSeasonDetail {
        val primary = executeGet(
            pathSegments = listOf("tv", tvId.toString(), "season", seasonNumber.toString()),
            queryParams = mapOf("language" to language),
            endpointLabel = "season_detail"
        ) { json.decodeFromString<TmdbSeasonDetail>(it) }
        val hasMissingEpisodeInfo = primary.episodes.any { it.name.isBlank() || it.overview.isBlank() }
        if (language.equals(FALLBACK_LANGUAGE, ignoreCase = true) || !hasMissingEpisodeInfo) {
            return primary
        }

        val en = runCatching {
            executeGet(
                pathSegments = listOf("tv", tvId.toString(), "season", seasonNumber.toString()),
                queryParams = mapOf("language" to FALLBACK_LANGUAGE),
                endpointLabel = "season_detail_fallback"
            ) { json.decodeFromString<TmdbSeasonDetail>(it) }
        }.onFailure { if (it is CancellationException) throw it }.getOrNull() ?: return primary

        val enByNumber = en.episodes.associateBy { it.episodeNumber }
        val mergedEpisodes = primary.episodes.map { ep ->
            val fallbackEp = enByNumber[ep.episodeNumber] ?: return@map ep
            ep.copy(
                name = ep.name.ifBlank { fallbackEp.name },
                overview = ep.overview.ifBlank { fallbackEp.overview },
                stillPath = ep.stillPath ?: fallbackEp.stillPath
            )
        }
        return primary.copy(
            name = primary.name.ifBlank { en.name },
            overview = primary.overview.ifBlank { en.overview },
            posterPath = primary.posterPath ?: en.posterPath,
            episodes = mergedEpisodes
        )
    }

    private suspend fun executeSearchMovie(
        query: String,
        year: Int?,
        language: String
    ): List<TmdbMovieResult> {
        val params = linkedMapOf(
            "query" to query,
            "language" to language,
            "include_adult" to "false"
        )
        if (year != null) {
            params["year"] = year.toString()
        }
        val response = executeGet(
            pathSegments = listOf("search", "movie"),
            queryParams = params,
            endpointLabel = "search_movie"
        ) { json.decodeFromString<TmdbSearchMovieResponse>(it) }
        return response.results
    }

    private suspend fun executeSearchTv(
        query: String,
        year: Int?,
        language: String
    ): List<TmdbTvResult> {
        val params = linkedMapOf(
            "query" to query,
            "language" to language,
            "include_adult" to "false"
        )
        if (year != null) {
            params["first_air_date_year"] = year.toString()
        }
        val response = executeGet(
            pathSegments = listOf("search", "tv"),
            queryParams = params,
            endpointLabel = "search_tv"
        ) { json.decodeFromString<TmdbSearchTvResponse>(it) }
        return response.results
    }

    private suspend fun <T> executeGet(
        pathSegments: List<String>,
        queryParams: Map<String, String>,
        endpointLabel: String,
        decode: (String) -> T
    ): T {
        val apiKey = apiKeyProvider().trim()
        if (apiKey.isEmpty()) {
            throw TmdbApiException(
                statusCode = 0,
                endpoint = endpointLabel,
                message = "未配置 TMDB API Key"
            )
        }

        val isBearerToken = apiKey.startsWith("eyJ") && apiKey.length > 64
        val urlBuilder: HttpUrl.Builder = normalizedBaseUrl.toHttpUrl().newBuilder()
        pathSegments.forEach { urlBuilder.addPathSegment(it) }
        queryParams.forEach { (k, v) -> urlBuilder.addQueryParameter(k, v) }
        if (!isBearerToken) {
            urlBuilder.addQueryParameter("api_key", apiKey)
        }

        val requestBuilder = Request.Builder()
            .url(urlBuilder.build())
            .get()
            .header("Accept", "application/json")
        if (isBearerToken) {
            requestBuilder.header("Authorization", "Bearer $apiKey")
        }

        val request = requestBuilder.build()
        var retryAttempt = 0
        var bodyText = ""
        while (true) {
            var retryDelayMs: Long? = null
            val responseBody = withContext(Dispatchers.IO) {
                val call = okHttpClient.newCall(request)
                val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
                    if (cause != null) {
                        call.cancel()
                    }
                }
                try {
                    call.execute().use { response ->
                        if (response.code == 429 && retryAttempt < MAX_RATE_LIMIT_RETRIES) {
                            retryDelayMs = computeRateLimitDelayMs(
                                attempt = retryAttempt,
                                retryAfterHeader = response.header("Retry-After")
                            )
                            return@use null
                        }
                        if (!response.isSuccessful) {
                            logger?.log(
                                TAG,
                                "TMDB 请求失败 endpoint=$endpointLabel status=${response.code}"
                            )
                            throw TmdbApiException(
                                statusCode = response.code,
                                endpoint = endpointLabel,
                                message = "TMDB 接口请求失败（HTTP ${response.code}）"
                            )
                        }
                        readBoundedUtf8(
                            body = response.body,
                            maxBytes = MAX_JSON_RESPONSE_BYTES,
                            endpointLabel = endpointLabel,
                            statusCode = response.code
                        )
                    }
                } catch (e: TmdbApiException) {
                    throw e
                } catch (e: IOException) {
                    coroutineContext.ensureActive()
                    logger?.log(TAG, "TMDB 网络异常 endpoint=$endpointLabel", e)
                    throw TmdbApiException(
                        statusCode = 0,
                        endpoint = endpointLabel,
                        message = "TMDB 网络连接失败：${e.message ?: "未知错误"}"
                    )
                } finally {
                    cancelHandle?.dispose()
                }
            }
            val waitMs = retryDelayMs
            if (waitMs != null) {
                retryAttempt++
                logger?.log(TAG, "TMDB 触发限流(429) endpoint=$endpointLabel，第 $retryAttempt 次退避重试（${waitMs}ms）")
                delayFn(waitMs)
                continue
            }
            bodyText = responseBody.orEmpty()
            break
        }

        return try {
            decode(bodyText)
        } catch (e: Exception) {
            logger?.log(TAG, "TMDB 响应解析失败 endpoint=$endpointLabel", e)
            throw TmdbApiException(
                statusCode = 200,
                endpoint = endpointLabel,
                message = "TMDB 数据解析失败"
            )
        }
    }

    private fun computeRateLimitDelayMs(attempt: Int, retryAfterHeader: String?): Long {
        val retryAfterSeconds = retryAfterHeader?.trim()?.toLongOrNull()
        if (retryAfterSeconds != null && retryAfterSeconds >= 0L) {
            return (retryAfterSeconds * 1000L).coerceAtMost(MAX_RATE_LIMIT_DELAY_MS)
        }
        val shift = attempt.coerceIn(0, 4)
        return (BASE_RATE_LIMIT_DELAY_MS * (1L shl shift)).coerceAtMost(MAX_RATE_LIMIT_DELAY_MS)
    }

    private fun readBoundedUtf8(
        body: ResponseBody?,
        maxBytes: Long,
        endpointLabel: String,
        statusCode: Int
    ): String {
        if (body == null) return ""
        val declaredLength = body.contentLength()
        if (declaredLength > maxBytes) {
            throw TmdbApiException(
                statusCode = statusCode,
                endpoint = endpointLabel,
                message = "TMDB 响应体积超出安全上限（$declaredLength > $maxBytes 字节）"
            )
        }
        val stream = body.byteStream()
        val initialCap = if (declaredLength in 1L..65536L) declaredLength.toInt() else 8192
        val output = ByteArrayOutputStream(initialCap)
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            val read = stream.read(buffer)
            if (read == -1) break
            total += read
            if (total > maxBytes) {
                throw TmdbApiException(
                    statusCode = statusCode,
                    endpoint = endpointLabel,
                    message = "TMDB 响应体积超出安全上限（>$maxBytes 字节）"
                )
            }
            output.write(buffer, 0, read)
        }
        return output.toString(Charsets.UTF_8.name())
    }

    companion object {
        private const val TAG = "TmdbApiClient"
        private const val MAX_RATE_LIMIT_RETRIES = 2
        private const val BASE_RATE_LIMIT_DELAY_MS = 500L
        private const val MAX_RATE_LIMIT_DELAY_MS = 3_000L
        private const val MAX_JSON_RESPONSE_BYTES = 16L * 1024L * 1024L
        const val DEFAULT_BASE_URL = "https://api.themoviedb.org/3"
        const val DEFAULT_IMAGE_BASE_URL = "https://image.tmdb.org/t/p"
        const val DEFAULT_LANGUAGE = "zh-CN"
        const val FALLBACK_LANGUAGE = "en-US"
        const val POSTER_SIZE = "w342"
        const val BACKDROP_SIZE = "w1280"
        const val STILL_SIZE = "w300"

        /**
         * 将 TMDB 搜索结果中的类型 ID 映射为简体中文类型名称。
         */
        fun mapGenreIdsToChinese(genreIds: List<Int>): List<String> =
            genreIds.mapNotNull { GENRE_ID_MAP_ZH[it] }.distinct()

        private val GENRE_ID_MAP_ZH = mapOf(
            28 to "动作",
            12 to "冒险",
            16 to "动画",
            35 to "喜剧",
            80 to "犯罪",
            99 to "纪录",
            18 to "剧情",
            10751 to "家庭",
            14 to "奇幻",
            36 to "历史",
            27 to "恐怖",
            10402 to "音乐",
            9648 to "悬疑",
            10749 to "爱情",
            878 to "科幻",
            10770 to "电视电影",
            53 to "惊悚",
            10752 to "战争",
            37 to "西部",
            10759 to "动作冒险",
            10762 to "儿童",
            10763 to "新闻",
            10764 to "真人秀",
            10765 to "科幻奇幻",
            10766 to "肥皂剧",
            10767 to "脱口秀",
            10768 to "战争政治"
        )
    }
}
