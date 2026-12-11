package com.spatialmedia.data.emby

import com.spatialmedia.domain.DiagnosticLogger
import com.spatialmedia.domain.LibraryViewMode
import com.spatialmedia.domain.MediaSortBy
import com.spatialmedia.domain.ServerAddressHelper
import com.spatialmedia.domain.ServerConfig
import com.spatialmedia.domain.SortDirection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.ConnectionPool
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

class EmbyApiException(
    val statusCode: Int,
    val endpointCategory: String,
    message: String
) : IOException(message)

/**
 * Low-level Emby REST API client backed by OkHttp and Kotlinx Serialization.
 */
class EmbyApiClient(
    @Volatile var server: ServerConfig,
    private val okHttpClient: OkHttpClient,
    private val logger: DiagnosticLogger,
    private val deviceId: String = DEFAULT_DEVICE_ID,
    private val clientName: String = DEFAULT_CLIENT_NAME,
    private val clientVersion: String = DEFAULT_CLIENT_VERSION
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        coerceInputValues = true
    }

    // 独立短生命周期连接池（30s 空闲即回收）：彻底杜绝 Emby / Nginx 空闲断连后复用死 Socket 导致切服瞬间失败
    private val embyConnectionPool = ConnectionPool(8, 30, TimeUnit.SECONDS)
    private val resilientClient: OkHttpClient = okHttpClient.newBuilder()
        .connectionPool(embyConnectionPool)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()
    private val http1FallbackClient: OkHttpClient = resilientClient.newBuilder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .build()
    private val preferHttp1Origins = ConcurrentHashMap.newKeySet<String>()
    // 记录不支持 `/emby` 前缀、需直接走根路径 `/` 的反代/Jellyfin 兼容源（遇到 404 自动探测并记忆）
    private val preferRootApiPathOrigins = ConcurrentHashMap.newKeySet<String>()

    /**
     * 主动驱逐空闲连接池，供用户显式重连或切换媒体源时强制建立全新 TCP 连接。
     */
    fun evictIdleConnections() {
        runCatching { embyConnectionPool.evictAll() }
    }

    /**
     * 返回指定 [baseUrl] 是否已探测为无 `/emby` 前缀的根路径兼容模式（如 Jellyfin 或去除 `/emby` 的反代）。
     */
    fun prefersRootApiPath(baseUrl: String = server.baseUrl): Boolean {
        val originKey = originCacheKey(baseUrl) ?: return false
        return originKey in preferRootApiPathOrigins
    }

    suspend fun authenticateByName(
        username: String = server.username,
        password: String = server.password,
        targetServer: ServerConfig = server
    ): EmbyAuthResponse {
        val url = apiUrlBuilder(targetServer, "Users", "AuthenticateByName").build()
        val payload = json.encodeToString(EmbyAuthRequest(username = username, pw = password))
        val body = executePostJson(
            url = url,
            jsonBody = payload,
            endpointCategory = "auth",
            targetServer = targetServer
        )
        return json.decodeFromString(body)
    }

    suspend fun getViews(): EmbyItemsResponse {
        val current = server
        val url = apiUrlBuilder(current, "Users", requireUserId(current), "Views").build()
        val body = executeGet(url = url, endpointCategory = "views", targetServer = current)
        return json.decodeFromString(body)
    }

    suspend fun getItems(
        parentId: String,
        startIndex: Int = 0,
        limit: Int = 60,
        sortBy: MediaSortBy = MediaSortBy.DATE_CREATED,
        sortDirection: SortDirection = SortDirection.defaultFor(sortBy),
        searchTerm: String? = null
    ): EmbyItemsResponse {
        val current = server
        val (embySortBy, embySortOrder) = resolveEmbySort(sortBy, sortDirection)
        val url = apiUrlBuilder(current, "Users", requireUserId(current), "Items")
            .addQueryParameter("ParentId", parentId)
            .addQueryParameter("StartIndex", startIndex.toString())
            .addQueryParameter("Limit", limit.toString())
            .addQueryParameter("Recursive", "true")
            .addQueryParameter("IncludeItemTypes", "Movie,Series,Video")
            .addQueryParameter(
                "Fields",
                LIST_ITEM_FIELDS
            )
            .addQueryParameter("EnableImages", "true")
            .addQueryParameter("EnableImageTypes", "Primary,Backdrop,Thumb")
            .addQueryParameter("SortBy", embySortBy)
            .addQueryParameter("SortOrder", embySortOrder)
            .apply {
                if (!searchTerm.isNullOrBlank()) {
                    addQueryParameter("SearchTerm", searchTerm.trim())
                }
            }
            .build()

        val body = executeGet(url = url, endpointCategory = "items", targetServer = current)
        return json.decodeFromString(body)
    }

    suspend fun getLatestItems(
        parentId: String,
        limit: Int = 12
    ): List<EmbyItemDto> {
        val current = server
        val url = apiUrlBuilder(current, "Users", requireUserId(current), "Items", "Latest")
            .addQueryParameter("ParentId", parentId)
            .addQueryParameter("Limit", limit.toString())
            .addQueryParameter(
                "Fields",
                LIST_ITEM_FIELDS
            )
            .addQueryParameter("EnableImages", "true")
            .addQueryParameter("EnableImageTypes", "Primary,Backdrop,Thumb")
            .addQueryParameter("GroupItems", "true")
            .build()

        return try {
            val body = executeGet(url = url, endpointCategory = "latest_items", targetServer = current)
            val trimmed = body.trimStart()
            when {
                trimmed.isEmpty() -> emptyList()
                trimmed.startsWith("[") -> json.decodeFromString<List<EmbyItemDto>>(trimmed)
                else -> json.decodeFromString<EmbyItemsResponse>(trimmed).items
            }
        } catch (e: EmbyApiException) {
            if (e.statusCode == 404 || e.statusCode == 405) {
                getItems(
                    parentId = parentId,
                    startIndex = 0,
                    limit = limit,
                    sortBy = MediaSortBy.DATE_CREATED
                ).items
            } else {
                throw e
            }
        }
    }

    suspend fun getItemsByView(
        parentId: String,
        viewMode: LibraryViewMode,
        folderId: String? = null,
        startIndex: Int = 0,
        limit: Int = 60,
        sortBy: MediaSortBy = MediaSortBy.DATE_CREATED,
        sortDirection: SortDirection = SortDirection.defaultFor(sortBy),
        searchTerm: String? = null
    ): EmbyItemsResponse {
        val current = server
        val trimmedSearch = searchTerm?.trim()?.takeIf { it.isNotEmpty() }
        val (baseSortBy, embySortOrder) = resolveEmbySort(sortBy, sortDirection)

        val effectiveParentId = if (viewMode == LibraryViewMode.FOLDERS) {
            folderId?.takeIf { it.isNotBlank() } ?: parentId
        } else {
            parentId
        }
        val recursive = when (viewMode) {
            LibraryViewMode.FOLDERS -> trimmedSearch != null
            LibraryViewMode.ALL,
            LibraryViewMode.SERIES,
            LibraryViewMode.EPISODES -> true
        }
        val includeItemTypes = when (viewMode) {
            LibraryViewMode.ALL -> "Movie,Series,Video"
            LibraryViewMode.SERIES -> "Series"
            LibraryViewMode.EPISODES -> "Episode"
            LibraryViewMode.FOLDERS -> null
        }
        val fields = when (viewMode) {
            LibraryViewMode.EPISODES ->
                EPISODE_LIST_FIELDS
            LibraryViewMode.FOLDERS ->
                FOLDER_LIST_FIELDS
            LibraryViewMode.ALL,
            LibraryViewMode.SERIES ->
                LIST_ITEM_FIELDS
        }
        val embySortBy = if (viewMode == LibraryViewMode.FOLDERS) {
            "IsFolder,$baseSortBy"
        } else {
            baseSortBy
        }

        val url = apiUrlBuilder(current, "Users", requireUserId(current), "Items")
            .addQueryParameter("ParentId", effectiveParentId)
            .addQueryParameter("StartIndex", startIndex.toString())
            .addQueryParameter("Limit", limit.toString())
            .addQueryParameter("Recursive", recursive.toString())
            .apply {
                if (includeItemTypes != null) {
                    addQueryParameter("IncludeItemTypes", includeItemTypes)
                }
                if (viewMode == LibraryViewMode.EPISODES) {
                    addQueryParameter("IsMissing", "false")
                }
            }
            .addQueryParameter("Fields", fields)
            .addQueryParameter("EnableImages", "true")
            .addQueryParameter("EnableImageTypes", "Primary,Backdrop,Thumb")
            .addQueryParameter("SortBy", embySortBy)
            .addQueryParameter("SortOrder", embySortOrder)
            .apply {
                if (trimmedSearch != null) {
                    addQueryParameter("SearchTerm", trimmedSearch)
                }
            }
            .build()

        val body = executeGet(
            url = url,
            endpointCategory = "items_${viewMode.name.lowercase()}",
            targetServer = current
        )
        return json.decodeFromString(body)
    }

    suspend fun getShuffleItems(
        parentId: String,
        limit: Int = 50
    ): EmbyItemsResponse {
        val current = server
        val url = apiUrlBuilder(current, "Users", requireUserId(current), "Items")
            .addQueryParameter("ParentId", parentId)
            .addQueryParameter("Recursive", "true")
            .addQueryParameter("IncludeItemTypes", "Movie,Episode,Video")
            .addQueryParameter("SortBy", "Random")
            .addQueryParameter("EnableImages", "true")
            .addQueryParameter("EnableImageTypes", "Primary,Backdrop,Thumb")
            .addQueryParameter("Limit", limit.toString())
            .addQueryParameter(
                "Fields",
                SHUFFLE_PLAYABLE_FIELDS
            )
            .build()

        val body = executeGet(url = url, endpointCategory = "shuffle_items", targetServer = current)
        return json.decodeFromString(body)
    }

    suspend fun getGlobalPlayableShuffleItems(
        includeItemTypes: String,
        limit: Int = 50
    ): EmbyItemsResponse {
        val current = server
        val url = apiUrlBuilder(current, "Users", requireUserId(current), "Items")
            .addQueryParameter("Recursive", "true")
            .addQueryParameter("IncludeItemTypes", includeItemTypes)
            .addQueryParameter("SortBy", "Random")
            .addQueryParameter("EnableImages", "true")
            .addQueryParameter("EnableImageTypes", "Primary,Backdrop,Thumb")
            .addQueryParameter("Limit", limit.toString())
            .addQueryParameter("Fields", SHUFFLE_PLAYABLE_FIELDS)
            .build()

        val body = executeGet(url = url, endpointCategory = "global_playable_shuffle", targetServer = current)
        return json.decodeFromString(body)
    }

    suspend fun getGlobalItemsByTypes(
        includeItemTypes: String,
        startIndex: Int = 0,
        limit: Int = 60,
        sortBy: MediaSortBy = MediaSortBy.DATE_CREATED,
        sortDirection: SortDirection = SortDirection.defaultFor(sortBy),
        searchTerm: String? = null,
        genre: String? = null
    ): EmbyItemsResponse {
        val current = server
        val (embySortBy, embySortOrder) = resolveEmbySort(sortBy, sortDirection)
        val url = apiUrlBuilder(current, "Users", requireUserId(current), "Items")
            .addQueryParameter("StartIndex", startIndex.toString())
            .addQueryParameter("Limit", limit.toString())
            .addQueryParameter("Recursive", "true")
            .addQueryParameter("IncludeItemTypes", includeItemTypes)
            .addQueryParameter(
                "Fields",
                LIST_ITEM_FIELDS
            )
            .addQueryParameter("EnableImages", "true")
            .addQueryParameter("EnableImageTypes", "Primary,Backdrop,Thumb")
            .addQueryParameter("SortBy", embySortBy)
            .addQueryParameter("SortOrder", embySortOrder)
            .apply {
                if (!searchTerm.isNullOrBlank()) {
                    addQueryParameter("SearchTerm", searchTerm.trim())
                }
                if (!genre.isNullOrBlank()) {
                    addQueryParameter("Genres", genre.trim())
                }
            }
            .build()

        val body = executeGet(url = url, endpointCategory = "global_items", targetServer = current)
        return json.decodeFromString(body)
    }

    suspend fun getGlobalShuffleItems(
        limit: Int = 16
    ): EmbyItemsResponse {
        val current = server
        val url = apiUrlBuilder(current, "Users", requireUserId(current), "Items")
            .addQueryParameter("Recursive", "true")
            .addQueryParameter("IncludeItemTypes", "Movie,Series")
            .addQueryParameter("SortBy", "Random")
            .addQueryParameter("EnableImages", "true")
            .addQueryParameter("EnableImageTypes", "Primary,Backdrop,Thumb")
            .addQueryParameter("Limit", limit.toString())
            .addQueryParameter(
                "Fields",
                LIST_ITEM_FIELDS
            )
            .build()

        val body = executeGet(url = url, endpointCategory = "global_shuffle", targetServer = current)
        return json.decodeFromString(body)
    }

    private fun resolveEmbySort(
        sortBy: MediaSortBy,
        sortDirection: SortDirection = SortDirection.defaultFor(sortBy)
    ): Pair<String, String> {
        val order = if (sortDirection == SortDirection.ASCENDING) "Ascending" else "Descending"
        val fields = when (sortBy) {
            MediaSortBy.DATE_CREATED -> "DateCreated,SortName"
            MediaSortBy.NAME -> "SortName"
            MediaSortBy.RATING -> "CommunityRating,SortName"
            MediaSortBy.YEAR -> "ProductionYear,SortName"
            MediaSortBy.DURATION -> "Runtime,SortName"
            MediaSortBy.RANDOM -> "Random"
        }
        return fields to order
    }

    suspend fun getResumeItems(limit: Int = 12): EmbyItemsResponse {
        val current = server
        val url = apiUrlBuilder(current, "Users", requireUserId(current), "Items", "Resume")
            .addQueryParameter("Limit", limit.toString())
            .addQueryParameter("Recursive", "true")
            .addQueryParameter("MediaTypes", "Video")
            .addQueryParameter("EnableImages", "true")
            .addQueryParameter("EnableImageTypes", "Primary,Backdrop,Thumb")
            .addQueryParameter(
                "Fields",
                RESUME_LIST_FIELDS
            )
            .build()

        val body = executeGet(url = url, endpointCategory = "resume", targetServer = current)
        return json.decodeFromString(body)
    }

    suspend fun getItemDetail(itemId: String): EmbyItemDto {
        val current = server
        val url = apiUrlBuilder(current, "Users", requireUserId(current), "Items", itemId).build()
        val body = executeGet(url = url, endpointCategory = "item_detail", targetServer = current)
        return json.decodeFromString(body)
    }

    suspend fun getAdditionalParts(itemId: String): EmbyItemsResponse {
        val current = server
        val url = apiUrlBuilder(current, "Videos", itemId, "AdditionalParts")
            .addQueryParameter("UserId", requireUserId(current))
            .addQueryParameter("EnableImages", "true")
            .addQueryParameter("EnableImageTypes", "Primary,Backdrop,Thumb")
            .addQueryParameter(
                "Fields",
                "Overview,Genres,Path,OriginalTitle,MediaSources,ProductionYear,CommunityRating,DateCreated,PartCount"
            )
            .build()
        val body = executeGet(url = url, endpointCategory = "additional_parts", targetServer = current)
        return json.decodeFromString(body)
    }

    /**
     * 查询影片所属合集（BoxSet）：
     * - Emby 4.x 原生支持 `ListItemIds` 按成员 ID 反查所属合集；
     * - 部分 Jellyfin 兼容源可能忽略 `ListItemIds` 而返回全服合集，故显式加上 `Limit=24` 兜底上限，
     *   避免单次详情页请求瞬间拉回全服数百个合集。
     */
    suspend fun getItemCollections(
        itemId: String,
        limit: Int = DEFAULT_ITEM_COLLECTIONS_LIMIT
    ): EmbyItemsResponse {
        val current = server
        val url = apiUrlBuilder(current, "Users", requireUserId(current), "Items")
            .addQueryParameter("ListItemIds", itemId)
            .addQueryParameter("IncludeItemTypes", "BoxSet")
            .addQueryParameter("Recursive", "true")
            .addQueryParameter("Limit", limit.coerceAtLeast(1).toString())
            .addQueryParameter("EnableImages", "true")
            .addQueryParameter("EnableImageTypes", "Primary,Backdrop,Thumb")
            .addQueryParameter("Fields", "Overview,ImageTags,BackdropImageTags,ChildCount,RecursiveItemCount")
            .build()
        val body = executeGet(url = url, endpointCategory = "item_collections", targetServer = current)
        return json.decodeFromString(body)
    }

    suspend fun getSimilarItems(itemId: String, limit: Int = 16): EmbyItemsResponse {
        val current = server
        val url = apiUrlBuilder(current, "Items", itemId, "Similar")
            .addQueryParameter("UserId", requireUserId(current))
            .addQueryParameter("Limit", limit.toString())
            .addQueryParameter("EnableImages", "true")
            .addQueryParameter("EnableImageTypes", "Primary,Backdrop,Thumb")
            .addQueryParameter("Fields", LIST_ITEM_FIELDS)
            .build()
        val body = executeGet(url = url, endpointCategory = "similar_items", targetServer = current)
        return json.decodeFromString(body)
    }

    suspend fun getCollectionItems(collectionId: String, limit: Int = 120): EmbyItemsResponse {
        val current = server
        val url = apiUrlBuilder(current, "Users", requireUserId(current), "Items")
            .addQueryParameter("ParentId", collectionId)
            .addQueryParameter("Recursive", "false")
            .addQueryParameter("Limit", limit.toString())
            .addQueryParameter("EnableImages", "true")
            .addQueryParameter("EnableImageTypes", "Primary,Backdrop,Thumb")
            .addQueryParameter("Fields", LIST_ITEM_FIELDS)
            .build()
        val body = executeGet(url = url, endpointCategory = "collection_items", targetServer = current)
        return json.decodeFromString(body)
    }

    suspend fun getSeasons(seriesId: String): EmbyItemsResponse {
        val current = server
        val url = apiUrlBuilder(current, "Shows", seriesId, "Seasons")
            .addQueryParameter("UserId", requireUserId(current))
            .addQueryParameter("Fields", "Overview")
            .build()
        val body = executeGet(url = url, endpointCategory = "seasons", targetServer = current)
        return json.decodeFromString(body)
    }

    suspend fun getEpisodes(seriesId: String, seasonId: String): EmbyItemsResponse {
        val current = server
        val url = apiUrlBuilder(current, "Shows", seriesId, "Episodes")
            .addQueryParameter("UserId", requireUserId(current))
            .addQueryParameter("SeasonId", seasonId)
            .addQueryParameter("IsMissing", "false")
            .addQueryParameter("Fields", "Overview,Path,MediaSources")
            .build()
        val body = executeGet(url = url, endpointCategory = "episodes", targetServer = current)
        return json.decodeFromString(body)
    }

    suspend fun getPlaybackInfo(
        itemId: String,
        mediaSourceId: String? = null
    ): EmbyPlaybackInfoResponse {
        val current = server
        val userId = requireUserId(current)
        val url = apiUrlBuilder(current, "Items", itemId, "PlaybackInfo")
            .addQueryParameter("UserId", userId)
            .addQueryParameter("DeviceId", deviceId)
            .addQueryParameter("IsPlayback", "true")
            .addQueryParameter("AutoOpenLiveStream", "true")
            .apply {
                if (!mediaSourceId.isNullOrBlank()) {
                    addQueryParameter("MediaSourceId", mediaSourceId)
                }
            }
            .build()

        val requestDto = EmbyPlaybackInfoRequest(
            userId = userId,
            mediaSourceId = mediaSourceId,
            isPlayback = true,
            enableDirectPlay = true,
            enableDirectStream = true,
            enableTranscoding = true,
            autoOpenLiveStream = true,
            deviceProfile = EmbyDeviceProfile.permissiveDirectPlay()
        )
        val payload = json.encodeToString(requestDto)
        val body = executePostJson(
            url = url,
            jsonBody = payload,
            endpointCategory = "playback_info",
            targetServer = current
        )
        return json.decodeFromString(body)
    }

    suspend fun reportPlaying(payload: EmbyPlaybackStartPayload) {
        val current = server
        val url = apiUrlBuilder(current, "Sessions", "Playing").build()
        executePostJson(
            url = url,
            jsonBody = json.encodeToString(payload),
            endpointCategory = "playback_start",
            targetServer = current
        )
    }

    suspend fun reportProgress(payload: EmbyPlaybackProgressPayload) {
        val current = server
        val url = apiUrlBuilder(current, "Sessions", "Playing", "Progress").build()
        executePostJson(
            url = url,
            jsonBody = json.encodeToString(payload),
            endpointCategory = "playback_progress",
            targetServer = current
        )
    }

    suspend fun reportStopped(payload: EmbyPlaybackStopPayload) {
        val current = server
        val url = apiUrlBuilder(current, "Sessions", "Playing", "Stopped").build()
        executePostJson(
            url = url,
            jsonBody = json.encodeToString(payload),
            endpointCategory = "playback_stopped",
            targetServer = current
        )
    }

    /**
     * Builds a bounded Primary image URL (default maxWidth = 342) to avoid Quest 3 bitmap OOM.
     */
    fun buildPrimaryImageUrl(
        itemId: String,
        maxWidth: Int = DEFAULT_PRIMARY_MAX_WIDTH,
        tag: String? = null
    ): String {
        val current = server
        return apiUrlBuilder(current, "Items", itemId, "Images", "Primary")
            .addQueryParameter("maxWidth", maxWidth.toString())
            .addQueryParameter("quality", IMAGE_QUALITY.toString())
            .apply {
                if (!tag.isNullOrBlank()) addQueryParameter("tag", tag)
                if (current.accessToken.isNotBlank()) addQueryParameter("api_key", current.accessToken)
            }
            .build()
            .toString()
    }

    /**
     * Builds a bounded Thumb (landscape 16:9 card) image URL to avoid Quest 3 bitmap OOM.
     */
    fun buildThumbImageUrl(
        itemId: String,
        maxWidth: Int = DEFAULT_THUMB_MAX_WIDTH,
        tag: String? = null
    ): String {
        val current = server
        return apiUrlBuilder(current, "Items", itemId, "Images", "Thumb")
            .addQueryParameter("maxWidth", maxWidth.toString())
            .addQueryParameter("quality", IMAGE_QUALITY.toString())
            .apply {
                if (!tag.isNullOrBlank()) addQueryParameter("tag", tag)
                if (current.accessToken.isNotBlank()) addQueryParameter("api_key", current.accessToken)
            }
            .build()
            .toString()
    }

    /**
     * Builds a bounded Backdrop image URL (default maxWidth = 1280) to avoid Quest 3 bitmap OOM.
     */
    fun buildBackdropImageUrl(
        itemId: String,
        maxWidth: Int = DEFAULT_BACKDROP_MAX_WIDTH,
        tag: String? = null
    ): String {
        val current = server
        return apiUrlBuilder(current, "Items", itemId, "Images", "Backdrop", "0")
            .addQueryParameter("maxWidth", maxWidth.toString())
            .addQueryParameter("quality", IMAGE_QUALITY.toString())
            .apply {
                if (!tag.isNullOrBlank()) addQueryParameter("tag", tag)
                if (current.accessToken.isNotBlank()) addQueryParameter("api_key", current.accessToken)
            }
            .build()
            .toString()
    }

    private suspend fun executeGet(
        url: HttpUrl,
        endpointCategory: String,
        targetServer: ServerConfig
    ): String {
        return executeWithPathFallback(
            initialUrl = url,
            endpointCategory = endpointCategory,
            targetServer = targetServer,
            requestFactory = { candidateUrl, forceClose ->
                baseRequestBuilder(candidateUrl, targetServer, forceClose).get().build()
            }
        )
    }

    private suspend fun executePostJson(
        url: HttpUrl,
        jsonBody: String,
        endpointCategory: String,
        targetServer: ServerConfig
    ): String {
        return executeWithPathFallback(
            initialUrl = url,
            endpointCategory = endpointCategory,
            targetServer = targetServer,
            requestFactory = { candidateUrl, forceClose ->
                baseRequestBuilder(candidateUrl, targetServer, forceClose)
                    .post(jsonBody.toRequestBody(JSON_MEDIA_TYPE))
                    .build()
            }
        )
    }

    private fun baseRequestBuilder(
        url: HttpUrl,
        targetServer: ServerConfig,
        forceConnectionClose: Boolean = false
    ): Request.Builder {
        val userAgent = targetServer.customUserAgent.ifBlank { ServerConfig.DEFAULT_USER_AGENT }
        val authHeader = buildEmbyAuthHeader(targetServer.accessToken)

        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", userAgent)
            .header("X-Emby-Authorization", authHeader)

        if (targetServer.accessToken.isNotBlank()) {
            builder.header("X-Emby-Token", targetServer.accessToken)
        }
        if (forceConnectionClose) {
            builder.header("Connection", "close")
        }

        targetServer.customHeaders.forEach { (key, value) ->
            if (key.isNotBlank()) {
                builder.header(key, value)
            }
        }
        return builder
    }

    internal fun buildEmbyAuthHeader(accessToken: String): String = buildString {
        append("""MediaBrowser Client="$clientName", Device="Meta Quest 3", DeviceId="$deviceId", Version="$clientVersion"""")
        if (accessToken.isNotBlank()) {
            append(""", Token="$accessToken"""")
        }
    }

    /**
     * 针对 Emby/Jellyfin/Nginx 反代路径差异（`/emby/...` 与根路径 `/...`）执行 404 自动回退：
     * 若当前路径返回 HTTP 404 且存在对偶候选前缀，立即用对偶前缀重试一次，成功则记住该源前缀模式，
     * 彻底解决部分反代或兼容服务端因硬编码 `/emby` 引发的持续 404。
     */
    private suspend fun executeWithPathFallback(
        initialUrl: HttpUrl,
        endpointCategory: String,
        targetServer: ServerConfig,
        requestFactory: (HttpUrl, Boolean) -> Request
    ): String {
        return try {
            executeRequest(
                candidateUrl = initialUrl,
                endpointCategory = endpointCategory,
                requestFactory = requestFactory
            )
        } catch (e: EmbyApiException) {
            if (e.statusCode == 404 && endpointCategory in PATH_FALLBACK_ENDPOINTS) {
                val alternate = buildAlternatePrefixUrl(initialUrl, targetServer)
                if (alternate != null) {
                    val (altUrl, altUsesRoot) = alternate
                    logger.log(
                        TAG,
                        "endpoint=$endpointCategory received HTTP 404; retrying with ${if (altUsesRoot) "root" else "/emby"} prefix"
                    )
                    val body = executeRequest(
                        candidateUrl = altUrl,
                        endpointCategory = endpointCategory,
                        requestFactory = requestFactory
                    )
                    val originKey = originCacheKey(targetServer)
                    if (originKey != null) {
                        if (altUsesRoot) {
                            preferRootApiPathOrigins.add(originKey)
                        } else {
                            preferRootApiPathOrigins.remove(originKey)
                        }
                    }
                    return body
                }
            }
            throw e
        }
    }

    private suspend fun executeRequest(
        candidateUrl: HttpUrl,
        endpointCategory: String,
        requestFactory: (HttpUrl, Boolean) -> Request
    ): String = withContext(Dispatchers.IO) {
        val originKey = "${candidateUrl.scheme.lowercase(Locale.ROOT)}://${candidateUrl.host.lowercase(Locale.ROOT)}:${candidateUrl.port}"
        var forceHttp1 = originKey in preferHttp1Origins
        var forceClose = false
        var attempt = 0

        while (true) {
            val request = requestFactory(candidateUrl, forceClose)
            val client = if (forceHttp1) http1FallbackClient else resilientClient
            val startNs = System.nanoTime()
            val call = client.newCall(request)
            val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
                if (cause != null) {
                    call.cancel()
                }
            }
            try {
                call.execute().use { response ->
                    val latencyMs = (System.nanoTime() - startNs) / 1_000_000L
                    val statusCode = response.code

                    val safeOrigin = "${request.url.scheme}://${request.url.host}:${request.url.port}"
                    logger.log(
                        TAG,
                        "endpoint=$endpointCategory status=$statusCode latencyMs=$latencyMs origin=$safeOrigin"
                    )

                    if (!response.isSuccessful) {
                        throw EmbyApiException(
                            statusCode = statusCode,
                            endpointCategory = endpointCategory,
                            message = "Emby request failed ($endpointCategory) with HTTP $statusCode"
                        )
                    }
                    return@withContext readBoundedUtf8(
                        body = response.body,
                        maxBytes = MAX_JSON_RESPONSE_BYTES,
                        endpointCategory = endpointCategory,
                        statusCode = statusCode
                    )
                }
            } catch (e: EmbyApiException) {
                throw e
            } catch (e: IOException) {
                coroutineContext.ensureActive()
                val latencyMs = (System.nanoTime() - startNs) / 1_000_000L
                val safeOrigin = "${request.url.scheme}://${request.url.host}:${request.url.port}"
                val canRetryFreshSocket = attempt < MAX_TRANSIENT_SOCKET_RETRIES && !isFailFastTransportError(e)
                if (canRetryFreshSocket) {
                    attempt++
                    if (!forceHttp1) {
                        forceHttp1 = true
                        preferHttp1Origins.add(originKey)
                    }
                    forceClose = true
                    evictIdleConnections()
                    logger.log(
                        TAG,
                        "endpoint=$endpointCategory status=RETRY_$attempt(${e::class.java.simpleName}) latencyMs=$latencyMs origin=$safeOrigin"
                    )
                    continue
                }
                logger.log(
                    TAG,
                    "endpoint=$endpointCategory status=IO_ERROR latencyMs=$latencyMs origin=$safeOrigin",
                    e
                )
                throw e
            } finally {
                cancelHandle?.dispose()
            }
        }
        @Suppress("UNREACHABLE_CODE")
        error("Unreachable")
    }

    private fun readBoundedUtf8(
        body: ResponseBody?,
        maxBytes: Long,
        endpointCategory: String,
        statusCode: Int
    ): String {
        if (body == null) return ""
        val declaredLength = body.contentLength()
        if (declaredLength > maxBytes) {
            throw EmbyApiException(
                statusCode = statusCode,
                endpointCategory = endpointCategory,
                message = "Emby response exceeds safe limit ($declaredLength > $maxBytes bytes)"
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
                throw EmbyApiException(
                    statusCode = statusCode,
                    endpointCategory = endpointCategory,
                    message = "Emby response exceeds safe limit (>$maxBytes bytes)"
                )
            }
            output.write(buffer, 0, read)
        }
        return output.toString(Charsets.UTF_8.name())
    }

    private fun isFailFastTransportError(io: IOException): Boolean {
        var cur: Throwable? = io
        var depth = 0
        while (cur != null && depth < 6) {
            if (cur is UnknownHostException ||
                cur is ConnectException ||
                cur is NoRouteToHostException ||
                cur is SSLException
            ) {
                return true
            }
            if (cur is SocketTimeoutException &&
                cur.message?.contains("connect", ignoreCase = true) == true
            ) {
                return true
            }
            cur = cur.cause
            depth++
        }
        return false
    }

    private fun normalizeBaseUrl(rawBaseUrl: String): String {
        val cleaned = rawBaseUrl
            .trim()
            .substringBefore('#')
            .substringBefore('?')
            .trim()
            .trimEnd('/')
        if (cleaned.isEmpty()) return ""
        val parsed = runCatching { cleaned.toHttpUrl() }.getOrNull() ?: return cleaned
        val rawPath = parsed.encodedPath.trimEnd('/')
        val sanitizedPath = ServerAddressHelper.sanitizeUrlSubpath(rawPath)
        if (sanitizedPath == rawPath) return cleaned
        return parsed.newBuilder()
            .encodedPath(if (sanitizedPath.isEmpty()) "/" else sanitizedPath)
            .build()
            .toString()
            .trimEnd('/')
    }

    private fun originCacheKey(rawBaseUrl: String): String? {
        val normalized = normalizeBaseUrl(rawBaseUrl)
        val parsed = runCatching { normalized.toHttpUrl() }.getOrNull() ?: return null
        val path = parsed.encodedPath.trimEnd('/').lowercase(Locale.ROOT)
        return "${parsed.scheme.lowercase(Locale.ROOT)}://${parsed.host.lowercase(Locale.ROOT)}:${parsed.port}$path"
    }

    private fun originCacheKey(targetServer: ServerConfig): String? =
        originCacheKey(targetServer.baseUrl)

    private fun buildAlternatePrefixUrl(currentUrl: HttpUrl, targetServer: ServerConfig): Pair<HttpUrl, Boolean>? {
        val base = normalizeBaseUrl(targetServer.baseUrl)
        val parsedBase = runCatching { base.toHttpUrl() }.getOrNull() ?: return null
        val baseSegments = parsedBase.pathSegments.filter { it.isNotEmpty() }
        val currentSegments = currentUrl.pathSegments.filter { it.isNotEmpty() }
        if (currentSegments.size <= baseSegments.size) return null

        val trailingSegments = currentSegments.drop(baseSegments.size)
        val baseEndsWithEmby = baseSegments.lastOrNull()?.equals("emby", ignoreCase = true) == true
        val builder = parsedBase.newBuilder()
        val altUsesRoot: Boolean
        val finalSegments: List<String>

        if (trailingSegments.firstOrNull()?.equals("emby", ignoreCase = true) == true) {
            // 当前请求走了 `/emby/...` -> 回退去掉 `/emby` 直连根路径
            finalSegments = baseSegments + trailingSegments.drop(1)
            altUsesRoot = true
        } else if (baseEndsWithEmby) {
            // baseUrl 本身以 `/emby` 结尾但收到 404 -> 回退尝试去掉尾部 `/emby`
            finalSegments = baseSegments.dropLast(1) + trailingSegments
            altUsesRoot = true
        } else {
            // 当前请求走了根路径 `/...` -> 回退补上 `/emby`
            finalSegments = baseSegments + listOf("emby") + trailingSegments
            altUsesRoot = false
        }

        builder.encodedPath("/")
        finalSegments.forEach { seg -> builder.addPathSegment(seg) }
        for (i in 0 until currentUrl.querySize) {
            builder.addQueryParameter(currentUrl.queryParameterName(i), currentUrl.queryParameterValue(i))
        }
        val altUrl = builder.build()
        return if (altUrl == currentUrl) null else (altUrl to altUsesRoot)
    }

    private fun apiUrlBuilder(targetServer: ServerConfig, vararg pathSegments: String): HttpUrl.Builder {
        val base = normalizeBaseUrl(targetServer.baseUrl)
        require(base.isNotEmpty()) { "Emby server baseUrl is blank" }
        val originKey = originCacheKey(targetServer)
        val useRootMode = originKey != null && originKey in preferRootApiPathOrigins
        val apiRoot = when {
            useRootMode -> {
                if (base.endsWith("/emby", ignoreCase = true)) {
                    base.dropLast(5).trimEnd('/')
                } else {
                    base
                }
            }
            base.endsWith("/emby", ignoreCase = true) -> base
            else -> "$base/emby"
        }
        val builder = apiRoot.toHttpUrl().newBuilder()
        pathSegments.forEach { segment ->
            builder.addPathSegment(segment)
        }
        return builder
    }

    private fun requireUserId(targetServer: ServerConfig): String {
        val userId = targetServer.userId.trim()
        require(userId.isNotEmpty()) { "Emby userId is empty; authenticate first" }
        return userId
    }

    companion object {
        private const val TAG = "EmbyApi"
        private const val MAX_TRANSIENT_SOCKET_RETRIES = 1
        private const val MAX_JSON_RESPONSE_BYTES = 16L * 1024L * 1024L
        private val PATH_FALLBACK_ENDPOINTS = setOf(
            "auth",
            "views",
            "items",
            "items_all",
            "items_series",
            "items_episodes",
            "items_folders",
            "global_items",
            "global_shuffle",
            "global_playable_shuffle",
            "latest_items",
            "shuffle_items",
            "resume",
            "item_detail",
            "additional_parts",
            "item_collections",
            "similar_items",
            "collection_items",
            "seasons",
            "episodes",
            "playback_info"
        )
        // 列表级轻量 Fields：刻意移除笨重的 MediaSources（避免 Emby SQLite 对 60 部影片逐条联查音视频流拖慢 10 倍）
        private const val LIST_ITEM_FIELDS =
            "Overview,Genres,Path,OriginalTitle,ProductionYear,CommunityRating,DateCreated"
        private const val RESUME_LIST_FIELDS =
            "Overview,Genres,Path,OriginalTitle,ProductionYear,CommunityRating,SeriesName,SeriesId,ParentIndexNumber,IndexNumber"
        private const val EPISODE_LIST_FIELDS =
            "ParentIndexNumber,IndexNumber,SeriesName,SeriesId,Overview,Genres,Path,OriginalTitle,ProductionYear,CommunityRating,DateCreated"
        private const val FOLDER_LIST_FIELDS =
            "Overview,Genres,Path,OriginalTitle,ProductionYear,CommunityRating,DateCreated,SeriesName,SeriesId,ParentIndexNumber,IndexNumber"
        private const val SHUFFLE_PLAYABLE_FIELDS =
            "Overview,Genres,Path,OriginalTitle,ProductionYear,CommunityRating,SeriesName,SeriesId,ParentIndexNumber,IndexNumber"
        internal const val DEFAULT_DEVICE_ID = "quest3-spatial-cinema"
        private const val DEFAULT_CLIENT_NAME = "MiruEX"
        private const val DEFAULT_CLIENT_VERSION = "0.1.0"
        private const val DEFAULT_ITEM_COLLECTIONS_LIMIT = 24
        private const val DEFAULT_PRIMARY_MAX_WIDTH = 480
        private const val DEFAULT_THUMB_MAX_WIDTH = 640
        private const val DEFAULT_BACKDROP_MAX_WIDTH = 1280
        private const val IMAGE_QUALITY = 85
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
