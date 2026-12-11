package com.spatialmedia.data.emby

import com.spatialmedia.data.webdav.StrmFileParser
import com.spatialmedia.domain.AudioTrackSpec
import com.spatialmedia.domain.DiagnosticLogger
import com.spatialmedia.domain.Episode
import com.spatialmedia.domain.LibraryViewMode
import com.spatialmedia.domain.MediaItem
import com.spatialmedia.domain.MediaLibrary
import com.spatialmedia.domain.MediaRepository
import com.spatialmedia.domain.MediaSortBy
import com.spatialmedia.domain.MediaSourceInfo
import com.spatialmedia.domain.MediaStreamInfo
import com.spatialmedia.domain.MediaType
import com.spatialmedia.domain.PaginatedItems
import com.spatialmedia.domain.PlaybackSpec
import com.spatialmedia.domain.Season
import com.spatialmedia.domain.ServerConfig
import com.spatialmedia.domain.SortDirection
import com.spatialmedia.domain.SubtitleTrackSpec
import com.spatialmedia.domain.VideoFormatSpec
import com.spatialmedia.player.RedirectAndUaOkHttpFactory
import com.spatialmedia.player.RedirectAndUaOkHttpFactory.toAuthority
import kotlinx.coroutines.CancellationException
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID

/**
 * Full Emby implementation of [MediaRepository].
 * Handles authentication, library browsing, series/episodes, 302/STRM/direct playback resolution,
 * external subtitle extraction, video format detection, and watch progress sync.
 */
class EmbyRepository(
    private val initialServer: ServerConfig,
    private val okHttpClient: OkHttpClient,
    private val logger: DiagnosticLogger,
    private val formatDetector: (String?) -> VideoFormatSpec = { VideoFormatSpec() }
) : MediaRepository {

    private val apiClient = EmbyApiClient(
        server = initialServer,
        okHttpClient = okHttpClient,
        logger = logger
    )

    fun resetConnections() {
        apiClient.evictIdleConnections()
    }

    override suspend fun authenticate(server: ServerConfig): Result<ServerConfig> = safeCall {
        val response = apiClient.authenticateByName(
            username = server.username,
            password = server.password,
            targetServer = server
        )
        val authenticated = server.copy(
            accessToken = response.accessToken,
            userId = response.user.id
        )
        apiClient.server = authenticated
        authenticated
    }

    override suspend fun getLibraries(): Result<List<MediaLibrary>> = safeCall {
        val response = apiClient.getViews()
        response.items.map { dto ->
            val primaryTag = dto.imageTags["Primary"]
            MediaLibrary(
                id = dto.id,
                name = dto.name,
                collectionType = dto.collectionType ?: "movies",
                imageUrl = if (primaryTag != null) {
                    apiClient.buildPrimaryImageUrl(dto.id, tag = primaryTag)
                } else {
                    null
                }
            )
        }
    }

    override suspend fun getContinueWatching(limit: Int): Result<List<MediaItem>> = safeCall {
        val response = apiClient.getResumeItems(limit = limit)
        response.items.map { it.toDomainMediaItem() }
    }

    override suspend fun getItems(
        libraryId: String,
        startIndex: Int,
        limit: Int,
        searchQuery: String?,
        sortBy: MediaSortBy,
        sortDirection: SortDirection
    ): Result<PaginatedItems> = safeCall {
        val response = apiClient.getItems(
            parentId = libraryId,
            startIndex = startIndex,
            limit = limit,
            sortBy = sortBy,
            sortDirection = sortDirection,
            searchTerm = searchQuery
        )
        PaginatedItems(
            items = response.items.map { it.toDomainMediaItem() },
            totalCount = response.totalRecordCount
        )
    }

    override suspend fun getLatestItems(libraryId: String, limit: Int): Result<List<MediaItem>> =
        safeCall {
            apiClient.getLatestItems(parentId = libraryId, limit = limit)
                .map { it.toDomainMediaItem() }
        }

    override suspend fun getItemsByView(
        libraryId: String,
        viewMode: LibraryViewMode,
        folderId: String?,
        startIndex: Int,
        limit: Int,
        searchQuery: String?,
        sortBy: MediaSortBy,
        sortDirection: SortDirection
    ): Result<PaginatedItems> = safeCall {
        val response = apiClient.getItemsByView(
            parentId = libraryId,
            viewMode = viewMode,
            folderId = folderId,
            startIndex = startIndex,
            limit = limit,
            sortBy = sortBy,
            sortDirection = sortDirection,
            searchTerm = searchQuery
        )
        PaginatedItems(
            items = response.items.map { it.toDomainMediaItem() },
            totalCount = response.totalRecordCount
        )
    }

    override suspend fun getItemsByMediaTypes(
        mediaTypes: Set<MediaType>,
        startIndex: Int,
        limit: Int,
        searchQuery: String?,
        sortBy: MediaSortBy,
        sortDirection: SortDirection,
        genre: String?
    ): Result<PaginatedItems> = safeCall {
        val includeTypes = buildList {
            if (MediaType.MOVIE in mediaTypes) add("Movie")
            if (MediaType.SERIES in mediaTypes) add("Series")
            if (MediaType.VIDEO in mediaTypes) add("Video")
            if (MediaType.EPISODE in mediaTypes) add("Episode")
        }.ifEmpty { listOf("Movie", "Series", "Video") }.joinToString(",")

        val response = apiClient.getGlobalItemsByTypes(
            includeItemTypes = includeTypes,
            startIndex = startIndex,
            limit = limit,
            sortBy = sortBy,
            sortDirection = sortDirection,
            searchTerm = searchQuery,
            genre = genre
        )
        PaginatedItems(
            items = response.items.map { it.toDomainMediaItem() },
            totalCount = response.totalRecordCount
        )
    }

    override suspend fun getGlobalShuffleItems(limit: Int): Result<List<MediaItem>> = safeCall {
        val response = apiClient.getGlobalShuffleItems(limit = limit)
        response.items
            .map { it.toDomainMediaItem() }
            .filter { !it.isFolder && it.type != MediaType.FOLDER }
    }

    override suspend fun getGlobalPlayableShuffleItems(
        mediaTypes: Set<MediaType>,
        limit: Int
    ): Result<List<MediaItem>> = safeCall {
        val includeTypes = buildList {
            if (MediaType.MOVIE in mediaTypes) add("Movie")
            if (MediaType.EPISODE in mediaTypes || MediaType.SERIES in mediaTypes) add("Episode")
            if (MediaType.VIDEO in mediaTypes) add("Video")
        }.distinct().ifEmpty { listOf("Movie", "Episode", "Video") }.joinToString(",")

        val response = apiClient.getGlobalPlayableShuffleItems(
            includeItemTypes = includeTypes,
            limit = limit
        )
        response.items
            .map { it.toDomainMediaItem() }
            .filter { !it.isFolder && it.type != MediaType.FOLDER && it.type != MediaType.SERIES }
    }

    override suspend fun getShuffleItems(
        libraryId: String,
        limit: Int,
        folderId: String?
    ): Result<List<MediaItem>> =
        safeCall {
            val targetParentId = folderId?.takeIf { it.isNotBlank() } ?: libraryId
            val response = apiClient.getShuffleItems(parentId = targetParentId, limit = limit)
            response.items
                .map { it.toDomainMediaItem() }
                .filter { !it.isFolder && it.type != MediaType.FOLDER && it.type != MediaType.SERIES }
        }

    override suspend fun getItemDetail(itemId: String): Result<MediaItem> = safeCall {
        apiClient.getItemDetail(itemId).toDomainMediaItem()
    }

    override suspend fun getAdditionalParts(itemId: String): Result<List<MediaItem>> = safeCall {
        apiClient.getAdditionalParts(itemId).items.map { it.toDomainMediaItem() }
    }

    override suspend fun getItemCollections(itemId: String): Result<List<MediaItem>> = safeCall {
        apiClient.getItemCollections(itemId).items.map { it.toDomainMediaItem() }
    }

    override suspend fun getSimilarItems(itemId: String, limit: Int): Result<List<MediaItem>> = safeCall {
        apiClient.getSimilarItems(itemId, limit = limit).items.map { it.toDomainMediaItem() }
    }

    override suspend fun getCollectionItems(collectionId: String, limit: Int): Result<List<MediaItem>> = safeCall {
        apiClient.getCollectionItems(collectionId, limit = limit).items.map { it.toDomainMediaItem() }
    }

    override suspend fun getSeasons(seriesId: String): Result<List<Season>> = safeCall {
        val response = apiClient.getSeasons(seriesId)
        response.items.map { dto ->
            val primaryTag = dto.imageTags["Primary"]
            Season(
                id = dto.id,
                seriesId = dto.seriesId ?: seriesId,
                name = dto.name.ifBlank { "Season ${dto.indexNumber ?: 1}" },
                seasonNumber = dto.indexNumber ?: 1,
                primaryImageUrl = if (primaryTag != null) {
                    apiClient.buildPrimaryImageUrl(dto.id, tag = primaryTag)
                } else {
                    null
                },
                episodeCount = dto.childCount ?: dto.recursiveItemCount ?: 0
            )
        }
    }

    override suspend fun getEpisodes(seriesId: String, seasonId: String): Result<List<Episode>> = safeCall {
        val response = apiClient.getEpisodes(seriesId = seriesId, seasonId = seasonId)
        response.items
            .filterNot { dto ->
                dto.isMissing || dto.locationType.equals("Virtual", ignoreCase = true)
            }
            .map { dto ->
            val primaryTag = dto.imageTags["Primary"]
            Episode(
                id = dto.id,
                seriesId = dto.seriesId ?: seriesId,
                seasonId = dto.seasonId ?: seasonId,
                title = dto.name,
                overview = dto.overview.orEmpty(),
                seasonNumber = dto.parentIndexNumber ?: 1,
                episodeNumber = dto.indexNumber ?: 1,
                primaryImageUrl = if (primaryTag != null) {
                    apiClient.buildPrimaryImageUrl(dto.id, tag = primaryTag)
                } else {
                    null
                },
                runtimeTicks = dto.runTimeTicks ?: 0L,
                playbackPositionTicks = dto.userData?.playbackPositionTicks ?: 0L,
                played = dto.userData?.played ?: false,
                filePath = dto.path ?: dto.mediaSources.firstOrNull()?.path
            )
        }
    }

    override suspend fun resolvePlayback(
        item: MediaItem,
        mediaSourceId: String?
    ): Result<PlaybackSpec> = safeCall {
        val currentServer = apiClient.server
        val playbackInfo = apiClient.getPlaybackInfo(
            itemId = item.id,
            mediaSourceId = mediaSourceId
        )
        val mediaSource = when {
            !mediaSourceId.isNullOrBlank() ->
                playbackInfo.mediaSources.firstOrNull { it.id == mediaSourceId }
                    ?: playbackInfo.mediaSources.firstOrNull()
            playbackInfo.mediaSources.size > 1 -> {
                val first = playbackInfo.mediaSources.first()
                if (first.path.isNullOrBlank()) {
                    playbackInfo.mediaSources.firstOrNull {
                        !it.directStreamUrl.isNullOrBlank() || !it.path.isNullOrBlank()
                    } ?: first
                } else {
                    first
                }
            }
            else -> playbackInfo.mediaSources.firstOrNull()
        } ?: throw IllegalStateException("No playable MediaSource returned for item ${item.id}")

        val resolvedSourceId = mediaSource.id.ifBlank { item.id }
        val playSessionId = playbackInfo.playSessionId?.takeIf { it.isNotBlank() }
            ?: UUID.randomUUID().toString()
        val baseUrl = currentServer.baseUrl.trim().trimEnd('/')
        val token = currentServer.accessToken
        val normalizedContainer = normalizeContainer(mediaSource.container, mediaSource.path)

        val parsedBaseUrl = baseUrl.toHttpUrlOrNull()
        val embyAuthority = parsedBaseUrl?.toAuthority()
        val loopbackRewriteHost = RedirectAndUaOkHttpFactory.sanitizeLoopbackRewriteHost(parsedBaseUrl?.host)

        val rawMediaPath = mediaSource.path?.trim()
        val isDirectHttpOrWebDavPath = rawMediaPath != null && (
            rawMediaPath.startsWith("http://", ignoreCase = true) ||
                rawMediaPath.startsWith("https://", ignoreCase = true) ||
                rawMediaPath.startsWith("dav://", ignoreCase = true) ||
                rawMediaPath.startsWith("davs://", ignoreCase = true)
            )

        val auxHeaders = linkedMapOf<String, LinkedHashMap<String, String>>()
        fun putAuxHeader(authority: String?, name: String, value: String) {
            val normalizedAuthority = authority?.trim()?.lowercase(Locale.US).orEmpty()
            if (normalizedAuthority.isEmpty() || name.isBlank()) return
            auxHeaders.getOrPut(normalizedAuthority) { linkedMapOf() }[name] = value
        }

        val streamCandidates = linkedSetOf<String>()
        var sanitizedDirectHint: String? = null
        if (isDirectHttpOrWebDavPath) {
            val schemeNormalized = when {
                rawMediaPath!!.startsWith("davs://", ignoreCase = true) ->
                    "https://" + rawMediaPath.substring(7)
                rawMediaPath.startsWith("dav://", ignoreCase = true) ->
                    "http://" + rawMediaPath.substring(6)
                else -> rawMediaPath
            }
            val encodedDirectUrl = StrmFileParser.normalizeHttpStreamUrl(schemeNormalized)
            val parsedDirect = encodedDirectUrl.toHttpUrlOrNull()
            val resolvedDirectUrl = if (parsedDirect != null) {
                val rewrittenDirect = RedirectAndUaOkHttpFactory.rewriteLoopbackHost(
                    parsedDirect,
                    loopbackRewriteHost
                )
                val extracted = RedirectAndUaOkHttpFactory.extractAndStripCredentials(rewrittenDirect)
                if (extracted.credentials != null) {
                    val directAuthority = extracted.cleanUrl.toAuthority()
                    val basicAuth = Credentials.basic(
                        extracted.credentials.username,
                        extracted.credentials.password,
                        StandardCharsets.UTF_8
                    )
                    putAuxHeader(directAuthority, "Authorization", basicAuth)
                }
                extracted.cleanUrl.toString()
            } else {
                encodedDirectUrl
            }
            sanitizedDirectHint = resolvedDirectUrl
            streamCandidates.add(resolvedDirectUrl)
        }

        val includeEmbyPrefix = !apiClient.prefersRootApiPath(baseUrl)

        val directStreamUrlEmby = mediaSource.directStreamUrl
            ?.takeIf { it.isNotBlank() }
            ?.let { resolveEmbyApiUrl(baseUrl, it, token, ensureEmbyPrefix = includeEmbyPrefix) }
            ?.let { resolved ->
                if (isSameOriginUrl(baseUrl, resolved)) {
                    appendDeviceIdIfMissing(resolved, EmbyApiClient.DEFAULT_DEVICE_ID)
                } else {
                    resolved
                }
            }

        val originalStreamUrl = buildOriginalStreamUrl(
            baseUrl = baseUrl,
            itemId = item.id,
            sourceId = resolvedSourceId,
            playSessionId = playSessionId,
            token = token,
            includeEmbyPrefix = includeEmbyPrefix
        )

        val staticStreamUrlWithEmby = buildStaticStreamUrl(
            baseUrl = baseUrl,
            itemId = item.id,
            sourceId = resolvedSourceId,
            playSessionId = playSessionId,
            token = token,
            container = normalizedContainer,
            includeEmbyPrefix = includeEmbyPrefix
        )

        val transcodingUrlEmby = mediaSource.transcodingUrl
            ?.takeIf { it.isNotBlank() }
            ?.let { resolveEmbyApiUrl(baseUrl, it, token, ensureEmbyPrefix = includeEmbyPrefix) }

        val serverExplicitlyRefusedDirect = !mediaSource.supportsDirectPlay && !mediaSource.supportsDirectStream

        // 精简无冗余候选链（消除无意义的 /emby 与非 /emby 重复尝试）：
        // - 直链 STRM/CD2：1. 直连 URL -> 2. DirectStreamUrl 或 /original 原片流 -> 3. Static 静态流 -> 4. 仅服务端拒绝直连且允许转码时转码；
        // - Emby 本机文件：1. DirectStreamUrl（若有）-> 2. /original 原片流（规避 Emby 4.8+ stream.xxx HTTP 500）-> 3. Static 静态流 -> 4. 转码兜底。
        if (isDirectHttpOrWebDavPath) {
            streamCandidates.add(directStreamUrlEmby ?: originalStreamUrl)
            streamCandidates.add(staticStreamUrlWithEmby)
            if (transcodingUrlEmby != null && mediaSource.supportsTranscoding && serverExplicitlyRefusedDirect) {
                streamCandidates.add(transcodingUrlEmby)
            }
        } else {
            if (directStreamUrlEmby != null) {
                streamCandidates.add(directStreamUrlEmby)
            }
            streamCandidates.add(originalStreamUrl)
            streamCandidates.add(staticStreamUrlWithEmby)
            if (transcodingUrlEmby != null && (mediaSource.supportsTranscoding || serverExplicitlyRefusedDirect)) {
                streamCandidates.add(transcodingUrlEmby)
            }
        }

        val primaryStreamUrl = streamCandidates.first()
        val fallbackStreamUrls = streamCandidates.drop(1)

        val externalSubtitles = mediaSource.mediaStreams
            .filter { isSupportedExternalTextSubtitle(it) }
            .map { stream ->
                val effectiveCodec = resolveSupportedSubtitleCodec(stream)
                val subUrl = if (!stream.deliveryUrl.isNullOrBlank()) {
                    resolveEmbyApiUrl(baseUrl, stream.deliveryUrl, token, ensureEmbyPrefix = includeEmbyPrefix)
                } else {
                    val ext = normalizeSubtitleExtension(effectiveCodec)
                    val apiRoot = if (includeEmbyPrefix) ensureEmbyRoot(baseUrl) else stripEmbyRoot(baseUrl)
                    val parsedRoot = apiRoot.toHttpUrlOrNull()
                    if (parsedRoot != null) {
                        parsedRoot.newBuilder()
                            .addPathSegment("Videos")
                            .addPathSegment(item.id)
                            .addPathSegment(resolvedSourceId)
                            .addPathSegment("Subtitles")
                            .addPathSegment(stream.index.toString())
                            .addPathSegment("Stream.$ext")
                            .apply {
                                if (token.isNotBlank()) {
                                    addQueryParameter("api_key", token)
                                }
                            }
                            .build()
                            .toString()
                    } else {
                        appendApiKeyIfMissing(
                            "$apiRoot/Videos/${item.id}/$resolvedSourceId/Subtitles/${stream.index}/Stream.$ext",
                            token
                        )
                    }
                }
                SubtitleTrackSpec(
                    id = stream.index.toString(),
                    title = stream.displayTitle
                        ?: stream.title
                        ?: stream.language
                        ?: "字幕 ${stream.index}",
                    language = stream.language ?: "und",
                    url = subUrl,
                    mimeType = subtitleMimeType(effectiveCodec),
                    isExternal = true,
                    isDefault = stream.isDefault
                )
            }

        val audioTracks = mediaSource.mediaStreams
            .filter { it.type.equals("Audio", ignoreCase = true) }
            .map { stream ->
                AudioTrackSpec(
                    id = stream.index.toString(),
                    title = stream.displayTitle
                        ?: stream.title
                        ?: stream.language
                        ?: "音轨 ${stream.index}",
                    language = stream.language ?: "und",
                    codec = stream.codec ?: "unknown",
                    channels = stream.channels ?: 2,
                    isDefault = stream.isDefault
                )
            }

        val filePathHint = sanitizedDirectHint ?: mediaSource.path ?: item.filePath ?: item.title
        val detectedFormat = formatDetector(filePathHint)

        val embyAuthHeader = apiClient.buildEmbyAuthHeader(token)
        val headers = linkedMapOf<String, String>()
        val primaryMatchesBaseOrigin = isSameOriginUrl(baseUrl, primaryStreamUrl)
        if (primaryMatchesBaseOrigin && !isDirectHttpOrWebDavPath) {
            headers.putAll(currentServer.customHeaders)
            headers.putAll(mediaSource.requiredHttpHeaders)
            headers.putIfAbsent("X-Emby-Authorization", embyAuthHeader)
            putAuxHeader(embyAuthority, "X-Emby-Authorization", embyAuthHeader)
            if (token.isNotBlank()) {
                headers.putIfAbsent("X-Emby-Token", token)
                putAuxHeader(embyAuthority, "X-Emby-Token", token)
            }
        } else {
            // 直连外部或 CloudDrive2 流地址时，严禁将 X-Emby-Token 与 X-Emby-Authorization 写入顶层 requestHeaders；
            // 统一收纳至 auxiliaryOriginHeaders[embyAuthority]，保障 Emby 外挂字幕与回退代理流正常鉴权且零泄露。
            for ((rawKey, value) in currentServer.customHeaders) {
                val key = rawKey.trim()
                if (key.isEmpty()) continue
                if (RedirectAndUaOkHttpFactory.isSensitiveHeader(key)) {
                    putAuxHeader(embyAuthority, key, value)
                } else {
                    headers[key] = value
                }
            }
            headers.putAll(mediaSource.requiredHttpHeaders)
            putAuxHeader(embyAuthority, "X-Emby-Authorization", embyAuthHeader)
            if (token.isNotBlank()) {
                putAuxHeader(embyAuthority, "X-Emby-Token", token)
            }
        }

        val userAgent = currentServer.customUserAgent.ifBlank { ServerConfig.DEFAULT_USER_AGENT }

        PlaybackSpec(
            itemId = item.id,
            title = item.title,
            mediaSourceId = resolvedSourceId,
            playSessionId = playSessionId,
            streamUrl = primaryStreamUrl,
            fallbackStreamUrls = fallbackStreamUrls,
            containerHint = normalizedContainer,
            requestHeaders = headers,
            auxiliaryOriginHeaders = auxHeaders.mapValues { it.value.toMap() },
            userAgent = userAgent,
            startPositionMs = item.positionMs,
            detectedFormat = detectedFormat,
            externalSubtitles = externalSubtitles,
            audioTracks = audioTracks,
            filePathHint = filePathHint,
            loopbackRewriteHost = loopbackRewriteHost
        )
    }

    override suspend fun reportPlaybackStart(spec: PlaybackSpec, positionMs: Long): Result<Unit> =
        safeCall {
            apiClient.reportPlaying(
                EmbyPlaybackStartPayload(
                    itemId = spec.itemId,
                    mediaSourceId = spec.mediaSourceId,
                    playSessionId = spec.playSessionId,
                    positionTicks = positionMs.coerceAtLeast(0L) * TICKS_PER_MS
                )
            )
        }

    override suspend fun reportPlaybackProgress(
        spec: PlaybackSpec,
        positionMs: Long,
        isPaused: Boolean
    ): Result<Unit> = safeCall {
        apiClient.reportProgress(
            EmbyPlaybackProgressPayload(
                itemId = spec.itemId,
                mediaSourceId = spec.mediaSourceId,
                playSessionId = spec.playSessionId,
                positionTicks = positionMs.coerceAtLeast(0L) * TICKS_PER_MS,
                isPaused = isPaused,
                eventName = if (isPaused) "Pause" else "TimeUpdate"
            )
        )
    }

    override suspend fun reportPlaybackStopped(spec: PlaybackSpec, positionMs: Long): Result<Unit> =
        safeCall {
            apiClient.reportStopped(
                EmbyPlaybackStopPayload(
                    itemId = spec.itemId,
                    mediaSourceId = spec.mediaSourceId,
                    playSessionId = spec.playSessionId,
                    positionTicks = positionMs.coerceAtLeast(0L) * TICKS_PER_MS
                )
            )
        }

    private fun EmbyItemDto.toDomainMediaItem(): MediaItem {
        val primaryTag = imageTags["Primary"]
        val thumbTag = imageTags["Thumb"]
        val backdropTag = backdropImageTags.firstOrNull()
        val parentBackdropTag = parentBackdropImageTags.firstOrNull()
        val normalizedType = type.trim().lowercase()
        val domainType = when {
            normalizedType == "movie" -> MediaType.MOVIE
            normalizedType == "series" -> MediaType.SERIES
            normalizedType == "episode" -> MediaType.EPISODE
            normalizedType in FOLDER_ITEM_TYPES -> MediaType.FOLDER
            isFolder && normalizedType != "series" && normalizedType != "season" -> MediaType.FOLDER
            else -> MediaType.VIDEO
        }
        val domainIsFolder = domainType == MediaType.FOLDER
        val isBoxSet = normalizedType == "boxset"
        val resolvedBackdropUrl = when {
            backdropTag != null -> apiClient.buildBackdropImageUrl(id, tag = backdropTag)
            !parentBackdropItemId.isNullOrBlank() && parentBackdropTag != null ->
                apiClient.buildBackdropImageUrl(parentBackdropItemId, tag = parentBackdropTag)
            else -> null
        }
        val resolvedThumbUrl = when {
            thumbTag != null -> apiClient.buildThumbImageUrl(id, tag = thumbTag)
            !parentThumbItemId.isNullOrBlank() && !parentThumbImageTag.isNullOrBlank() ->
                apiClient.buildThumbImageUrl(parentThumbItemId, tag = parentThumbImageTag)
            else -> null
        }
        val mappedMediaSources = mediaSources.map { src ->
            MediaSourceInfo(
                id = src.id,
                name = src.name,
                path = src.path,
                container = src.container,
                sizeBytes = src.size,
                bitrate = src.bitrate,
                runtimeTicks = src.runTimeTicks,
                streams = src.mediaStreams.map { st ->
                    val formattedLevel = st.level?.takeIf { it.isFinite() }?.let { lv ->
                        if (lv == lv.toLong().toDouble()) lv.toLong().toString() else lv.toString()
                    }
                    MediaStreamInfo(
                        type = st.type,
                        index = st.index,
                        displayTitle = st.displayTitle,
                        title = st.title,
                        codec = st.codec,
                        codecTag = st.codecTag,
                        profile = st.profile,
                        level = formattedLevel,
                        width = st.width,
                        height = st.height,
                        aspectRatio = st.aspectRatio,
                        frameRate = st.averageFrameRate?.takeIf { it.isFinite() && it > 0f }
                            ?: st.realFrameRate?.takeIf { it.isFinite() && it > 0f },
                        bitRate = st.bitRate,
                        bitDepth = st.bitDepth,
                        videoRange = st.videoRange,
                        colorSpace = st.colorSpace,
                        language = st.language,
                        channels = st.channels,
                        channelLayout = st.channelLayout,
                        sampleRate = st.sampleRate,
                        isDefault = st.isDefault,
                        isExternal = st.isExternal
                    )
                }
            )
        }
        return MediaItem(
            id = id,
            title = name,
            originalTitle = originalTitle,
            type = domainType,
            overview = overview.orEmpty(),
            year = productionYear,
            rating = communityRating,
            genres = genres,
            primaryImageUrl = if (primaryTag != null) {
                apiClient.buildPrimaryImageUrl(id, tag = primaryTag)
            } else {
                null
            },
            backdropImageUrl = resolvedBackdropUrl,
            thumbImageUrl = resolvedThumbUrl,
            runtimeTicks = runTimeTicks ?: 0L,
            playbackPositionTicks = userData?.playbackPositionTicks ?: 0L,
            played = userData?.played ?: false,
            filePath = path ?: mediaSources.firstOrNull()?.path,
            seriesId = seriesId,
            seriesName = seriesName,
            seasonNumber = parentIndexNumber,
            episodeNumber = indexNumber,
            isFolder = domainIsFolder,
            dateCreated = dateCreated,
            partCount = (partCount ?: 1).coerceAtLeast(1),
            mediaSources = mappedMediaSources,
            isCollection = isBoxSet
        )
    }

    private fun isSameOriginUrl(baseUrl: String, targetUrl: String): Boolean {
        val baseParsed = baseUrl.toHttpUrlOrNull() ?: return false
        val targetParsed = targetUrl.toHttpUrlOrNull() ?: return false
        return baseParsed.scheme.equals(targetParsed.scheme, ignoreCase = true) &&
            baseParsed.host.equals(targetParsed.host, ignoreCase = true) &&
            baseParsed.port == targetParsed.port
    }

    private fun ensureEmbyRoot(baseUrl: String): String {
        val cleanBase = baseUrl.trim().trimEnd('/')
        return if (cleanBase.endsWith("/emby", ignoreCase = true)) cleanBase else "$cleanBase/emby"
    }

    private fun stripEmbyRoot(baseUrl: String): String {
        val cleanBase = baseUrl.trim().trimEnd('/')
        return if (cleanBase.endsWith("/emby", ignoreCase = true)) {
            cleanBase.dropLast(5).trimEnd('/')
        } else {
            cleanBase
        }
    }

    private fun resolveEmbyApiUrl(
        baseUrl: String,
        relativeOrAbsolute: String,
        token: String,
        ensureEmbyPrefix: Boolean = true
    ): String {
        val trimmed = relativeOrAbsolute.trim()
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return trimmed
        }
        val cleanRel = trimmed.trimStart('/')
        val relWithoutEmby = if (cleanRel.startsWith("emby/", ignoreCase = true)) {
            cleanRel.substring(5)
        } else {
            cleanRel
        }
        val targetRoot = if (ensureEmbyPrefix) {
            ensureEmbyRoot(baseUrl)
        } else {
            stripEmbyRoot(baseUrl)
        }
        val combined = "$targetRoot/$relWithoutEmby"
        return appendApiKeyIfMissing(combined, token)
    }

    private fun encodeQueryValue(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")

    private fun appendApiKeyIfMissing(url: String, token: String): String {
        if (token.isBlank()) return url
        val parsed = url.toHttpUrlOrNull()
        if (parsed != null) {
            if (parsed.queryParameterNames.any { it.equals("api_key", ignoreCase = true) }) {
                return url
            }
            return parsed.newBuilder()
                .addQueryParameter("api_key", token)
                .build()
                .toString()
        }
        if (API_KEY_QUERY_REGEX.containsMatchIn(url)) return url
        val separator = if ('?' in url) '&' else '?'
        return "$url${separator}api_key=${encodeQueryValue(token)}"
    }

    private fun appendDeviceIdIfMissing(
        url: String,
        deviceId: String = EmbyApiClient.DEFAULT_DEVICE_ID
    ): String {
        if (deviceId.isBlank()) return url
        val parsed = url.toHttpUrlOrNull()
        if (parsed != null) {
            if (parsed.queryParameterNames.any { it.equals("DeviceId", ignoreCase = true) }) {
                return url
            }
            return parsed.newBuilder()
                .addQueryParameter("DeviceId", deviceId)
                .build()
                .toString()
        }
        if (DEVICE_ID_QUERY_REGEX.containsMatchIn(url)) return url
        val separator = if ('?' in url) '&' else '?'
        return "$url${separator}DeviceId=${encodeQueryValue(deviceId)}"
    }

    private fun buildOriginalStreamUrl(
        baseUrl: String,
        itemId: String,
        sourceId: String,
        playSessionId: String,
        token: String,
        includeEmbyPrefix: Boolean = true
    ): String {
        val root = if (includeEmbyPrefix) ensureEmbyRoot(baseUrl) else stripEmbyRoot(baseUrl)
        val parsedRoot = root.toHttpUrlOrNull()
        if (parsedRoot != null) {
            return parsedRoot.newBuilder()
                .addPathSegment("Videos")
                .addPathSegment(itemId)
                .addPathSegment("original")
                .addQueryParameter("MediaSourceId", sourceId)
                .apply {
                    if (playSessionId.isNotBlank()) {
                        addQueryParameter("PlaySessionId", playSessionId)
                    }
                    addQueryParameter("DeviceId", EmbyApiClient.DEFAULT_DEVICE_ID)
                    if (token.isNotBlank()) {
                        addQueryParameter("api_key", token)
                    }
                }
                .build()
                .toString()
        }
        val query = buildString {
            append("MediaSourceId=").append(encodeQueryValue(sourceId))
            if (playSessionId.isNotBlank()) {
                append("&PlaySessionId=").append(encodeQueryValue(playSessionId))
            }
            append("&DeviceId=").append(encodeQueryValue(EmbyApiClient.DEFAULT_DEVICE_ID))
            if (token.isNotBlank()) {
                append("&api_key=").append(encodeQueryValue(token))
            }
        }
        return "$root/Videos/$itemId/original?$query"
    }

    private fun buildStaticStreamUrl(
        baseUrl: String,
        itemId: String,
        sourceId: String,
        playSessionId: String,
        token: String,
        container: String?,
        includeEmbyPrefix: Boolean = true
    ): String {
        val root = if (includeEmbyPrefix) ensureEmbyRoot(baseUrl) else stripEmbyRoot(baseUrl)
        val streamSegment = if (!container.isNullOrBlank()) "stream.$container" else "stream"
        val parsedRoot = root.toHttpUrlOrNull()
        if (parsedRoot != null) {
            return parsedRoot.newBuilder()
                .addPathSegment("Videos")
                .addPathSegment(itemId)
                .addPathSegment(streamSegment)
                .addQueryParameter("Static", "true")
                .addQueryParameter("MediaSourceId", sourceId)
                .apply {
                    if (playSessionId.isNotBlank()) {
                        addQueryParameter("PlaySessionId", playSessionId)
                    }
                    addQueryParameter("DeviceId", EmbyApiClient.DEFAULT_DEVICE_ID)
                    if (token.isNotBlank()) {
                        addQueryParameter("api_key", token)
                    }
                }
                .build()
                .toString()
        }
        val query = buildString {
            append("Static=true")
            append("&MediaSourceId=").append(encodeQueryValue(sourceId))
            if (playSessionId.isNotBlank()) {
                append("&PlaySessionId=").append(encodeQueryValue(playSessionId))
            }
            append("&DeviceId=").append(encodeQueryValue(EmbyApiClient.DEFAULT_DEVICE_ID))
            if (token.isNotBlank()) {
                append("&api_key=").append(encodeQueryValue(token))
            }
        }
        return "$root/Videos/$itemId/$streamSegment?$query"
    }

    private fun normalizeContainer(rawContainer: String?, filePath: String?): String? {
        if (rawContainer.isNullOrBlank()) return null
        val tokens = rawContainer
            .split(',')
            .mapNotNull { part ->
                val normalized = when (val cleaned = part.trim().lowercase()) {
                    "matroska" -> "mkv"
                    "mpegts" -> "ts"
                    "strm", "" -> ""
                    else -> cleaned
                }
                normalized.takeIf { CONTAINER_EXT_REGEX.matches(it) }
            }
            .distinct()
        if (tokens.isEmpty()) return null
        if (tokens.size == 1) return tokens[0]

        val pathExt = filePath
            ?.substringBefore('?')
            ?.substringAfterLast('/', "")
            ?.substringAfterLast('.', "")
            ?.trim()
            ?.lowercase()
        if (!pathExt.isNullOrBlank() && pathExt in tokens) {
            return pathExt
        }
        return PREFERRED_CONTAINER_ORDER.firstOrNull { it in tokens } ?: tokens.first()
    }

    private fun isSupportedExternalTextSubtitle(stream: EmbyMediaStreamDto): Boolean {
        if (!stream.type.equals("Subtitle", ignoreCase = true) || !stream.isExternal) {
            return false
        }
        val deliveryMethod = stream.deliveryMethod?.trim().orEmpty()
        if (deliveryMethod.isNotEmpty() && !deliveryMethod.equals("External", ignoreCase = true)) {
            return false
        }
        return resolveSupportedSubtitleCodec(stream) != null
    }

    private fun resolveSupportedSubtitleCodec(stream: EmbyMediaStreamDto): String? {
        val rawCodec = stream.codec?.trim()?.lowercase().orEmpty()
        if (rawCodec.isNotEmpty()) {
            return rawCodec.takeIf { it in SUPPORTED_EXTERNAL_SUBTITLE_CODECS }
        }
        val urlExt = stream.deliveryUrl
            ?.substringBefore('?')
            ?.substringAfterLast('.', "")
            ?.trim()
            ?.lowercase()
        if (!urlExt.isNullOrBlank() && urlExt in SUPPORTED_EXTERNAL_SUBTITLE_CODECS) {
            return urlExt
        }
        val pathExt = stream.path
            ?.substringBefore('?')
            ?.substringAfterLast('.', "")
            ?.trim()
            ?.lowercase()
        return pathExt?.takeIf { it in SUPPORTED_EXTERNAL_SUBTITLE_CODECS }
    }

    private fun normalizeSubtitleExtension(codec: String?): String = when (codec?.lowercase()) {
        "vtt", "webvtt" -> "vtt"
        "ass" -> "ass"
        "ssa" -> "ssa"
        "ttml" -> "ttml"
        "pgssub", "pgs", "sup", "hdmv_pgs_subtitle" -> "sup"
        else -> "srt"
    }

    private fun subtitleMimeType(codec: String?): String = when (codec?.lowercase()) {
        "vtt", "webvtt" -> "text/vtt"
        "ass", "ssa" -> "text/x-ssa"
        "ttml" -> "application/ttml+xml"
        "pgssub", "pgs", "sup", "hdmv_pgs_subtitle" -> "application/pgs"
        else -> "application/x-subrip"
    }

    private suspend inline fun <T> safeCall(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }

    companion object {
        private const val TICKS_PER_MS = 10_000L
        private val API_KEY_QUERY_REGEX = Regex("(?i)[?&]api_key=")
        private val DEVICE_ID_QUERY_REGEX = Regex("(?i)[?&]DeviceId=")
        private val CONTAINER_EXT_REGEX = Regex("^[a-z0-9]{2,6}$")
        private val PREFERRED_CONTAINER_ORDER = listOf("mp4", "mkv", "m4v", "mov", "ts", "m2ts", "webm", "avi")
        private val SUPPORTED_EXTERNAL_SUBTITLE_CODECS = setOf(
            "srt",
            "subrip",
            "vtt",
            "webvtt",
            "ass",
            "ssa",
            "ttml",
            "pgssub",
            "pgs",
            "sup",
            "hdmv_pgs_subtitle"
        )
        private val FOLDER_ITEM_TYPES = setOf(
            "folder",
            "collectionfolder",
            "boxset",
            "userview"
        )
    }
}
