package com.spatialmedia.data.webdav

import com.spatialmedia.data.scraper.BatchScrapeResult
import com.spatialmedia.data.scraper.HybridScraperEngine
import com.spatialmedia.data.scraper.LocalMetadataHint
import com.spatialmedia.data.scraper.MetadataSource
import com.spatialmedia.data.scraper.ScrapeItemResult
import com.spatialmedia.data.scraper.ScrapePhase
import com.spatialmedia.data.scraper.ScrapeProgress
import com.spatialmedia.data.scraper.ScrapeTarget
import com.spatialmedia.data.scraper.ScrapedMetadata
import com.spatialmedia.data.security.RedactingDiagnosticLogger
import com.spatialmedia.domain.DiagnosticLogger
import com.spatialmedia.domain.Episode
import com.spatialmedia.domain.MediaItem
import com.spatialmedia.domain.MediaLibrary
import com.spatialmedia.domain.MediaRepository
import com.spatialmedia.domain.MediaSortBy
import com.spatialmedia.domain.MediaType
import com.spatialmedia.domain.PaginatedItems
import com.spatialmedia.domain.PlaybackSpec
import com.spatialmedia.domain.Season
import com.spatialmedia.domain.ServerConfig
import com.spatialmedia.domain.SortDirection
import com.spatialmedia.domain.StereoLayout
import com.spatialmedia.domain.VideoFormatSpec
import com.spatialmedia.domain.VideoProjection
import com.spatialmedia.domain.WebDavEntryPreview
import com.spatialmedia.player.RedirectAndUaOkHttpFactory
import com.spatialmedia.player.RedirectAndUaOkHttpFactory.toAuthority
import com.spatialmedia.player.VideoProjectionDetector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Standard WebDAV media library implementation of [MediaRepository].
 *
 * Capabilities:
 * - Root `PROPFIND` authentication and top-level directory-to-library mapping
 * - Incremental directory scanning backed by [WebDavCatalogCache] (skips unchanged child
 *   directories via ETag / Last-Modified and skips unchanged `.nfo` files)
 * - Local Kodi/Emby `.nfo`, poster/fanart, movie folder, TV series (`Show/Season XX/S01E01`),
 *   and same-name external subtitle matching
 * - Direct streaming URL resolution with auth headers, custom User-Agent, automatic
 *   2D/3D/VR180/VR360 detection, and local watch progress / continue watching persistence
 */
class WebDavRepository(
    private val initialServer: ServerConfig,
    private val okHttpClient: OkHttpClient,
    private val logger: DiagnosticLogger,
    private val catalogCache: WebDavCatalogCache = InMemoryWebDavCatalogCache(),
    private val formatDetector: (String?) -> VideoFormatSpec = VideoProjectionDetector::detect,
    private val webDavClient: WebDavClient = WebDavClient(
        server = initialServer,
        okHttpClient = okHttpClient,
        logger = logger
    ),
    private val maxScanDepth: Int = DEFAULT_MAX_SCAN_DEPTH,
    private val strictFavoriteLibraries: Boolean = false,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val progressEmitThrottleMs: Long = DEFAULT_UI_EMIT_THROTTLE_MS
) : MediaRepository {

    private val stateMutex = Mutex()
    private val snapshotLoadMutex = Mutex()
    private val scanMutex = Mutex()
    private val inFlightSeasonEpisodeLoads = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    private var snapshotLoaded = false
    private var loadedServerId: String? = null
    private var lastFullScanEpochMs: Long = 0L
    private val directorySnapshots = LinkedHashMap<String, WebDavDirectorySnapshot>()
    private val nfoByPath = LinkedHashMap<String, NfoMetadata>()
    private val nfoFingerprints = LinkedHashMap<String, String>()
    private val failedNfoPaths = HashMap<String, String>()
    private val playbackProgress = LinkedHashMap<String, WebDavPlaybackProgress>()
    private val lastReportedPausedByItemId = HashMap<String, Boolean>()
    private val scrapedByItemId = LinkedHashMap<String, ScrapedMetadata>()
    private val scrapedEpisodesByKey = LinkedHashMap<String, ScrapedEpisodeMetadata>()
    private val seasonEpisodesFetchedAtMs = LinkedHashMap<String, Long>()

    private val scannedInSession = HashSet<String>()
    private val indexedLibraries = HashSet<String>()
    private val rebuiltFromCacheLibraries = HashSet<String>()

    private val libraryItems = LinkedHashMap<String, List<IndexedMediaEntry>>()
    private val itemsById = LinkedHashMap<String, IndexedMediaEntry>()
    private val seasonsBySeriesId = LinkedHashMap<String, List<Season>>()
    private val episodesBySeriesAndSeason = LinkedHashMap<Pair<String, String>, List<Episode>>()
    private val episodesById = LinkedHashMap<String, IndexedEpisodeEntry>()

    private data class ScanDirTask(
        val path: String,
        val hint: WebDavResource?,
        val depth: Int,
        val libraryId: String
    )

    private data class IndexedMediaEntry(
        val item: MediaItem,
        val lastModifiedEpochMs: Long,
        val libraryId: String,
        val hasLocalNfo: Boolean = false
    )

    private data class IndexedEpisodeEntry(
        val episode: Episode,
        val seriesName: String,
        val seriesBackdropUrl: String?,
        val lastModifiedEpochMs: Long,
        val hasLocalNfo: Boolean = false,
        val hasLocalThumb: Boolean = false
    )

    /**
     * 主动清空底层短连接池与旧 Digest 质询缓存，用于切服重连或 CD2 重启后的干净恢复。
     */
    fun resetConnections() {
        webDavClient.resetConnectionState()
    }

    /**
     * 兼容 CloudDrive2 / OpenList / 各类 NAS WebDAV 的高优先级快速连通性探测：
     * 直接绕过后台扫库并发信号量发起 `PROPFIND / Depth: 1`（12s 快速读超时，最多重试 1 次），
     * 彻底杜绝 `Depth: 0` 不兼容与后台扫库占满并发导致的长达数分钟假死转圈，并顺手刷新根目录内存快照。
     */
    suspend fun checkConnectivity(): Result<Unit> = safeCall {
        val propfind = webDavClient.propfind(
            path = "/",
            depth = 1,
            priorityBypassSemaphore = true,
            readTimeoutMsOverride = FAST_CONNECTIVITY_TIMEOUT_MS,
            maxTransportRetriesOverride = 1
        )
        val currentServer = webDavClient.server
        stateMutex.withLock {
            if (loadedServerId == null || loadedServerId == currentServer.id) {
                directorySnapshots["/"] = buildDirectorySnapshot(propfind, hint = null)
                invalidateRebuiltFromCacheLocked("/")
                scannedInSession += "/"
            }
        }
        Unit
    }

    override suspend fun authenticate(server: ServerConfig): Result<ServerConfig> = safeCall {
        val propfind = webDavClient.propfind(
            path = "/",
            depth = 1,
            targetServer = server,
            priorityBypassSemaphore = true,
            readTimeoutMsOverride = INTERACTIVE_BROWSE_TIMEOUT_MS,
            maxTransportRetriesOverride = 1
        )
        stateMutex.withLock {
            webDavClient.server = server
            resetInMemoryStateForServerSwitch(server)
        }
        ensureSnapshotLoaded(server)
        stateMutex.withLock {
            val rootSnapshot = buildDirectorySnapshot(propfind, hint = null)
            directorySnapshots["/"] = rootSnapshot
            invalidateRebuiltFromCacheLocked("/")
            scannedInSession += "/"
        }
        server
    }

    /**
     * 浏览指定 WebDAV 目录的直接子项（目录在前、视频文件在后，过滤隐藏系统文件），
     * 供「文件目录浏览器」展示与点星收藏媒体库。
     * 高优先级绕过后台扫库信号量且不阻塞在全盘 JSON 写盘上，实现毫秒级目录浏览响应。
     */
    suspend fun browseDirectory(
        path: String = "/",
        forceRefresh: Boolean = false
    ): Result<List<WebDavResource>> = safeCall {
        val currentServer = webDavClient.server
        val normalizedPath = WebDavPathUtils.normalizePath(path)
        ensureSnapshotLoaded(currentServer)
        val snapshot = scanDirectory(
            path = normalizedPath,
            hint = null,
            forceRefresh = forceRefresh,
            priorityInteractive = true
        )
        snapshot.entries
            .asSequence()
            .filterNot(WebDavLocalAssetMatcher::isHiddenOrSystemEntry)
            .filter { it.isDirectory || WebDavLocalAssetMatcher.isVideoFile(it) }
            .sortedWith(
                compareByDescending<WebDavResource> { it.isDirectory }
                    .thenBy { it.name.lowercase(Locale.ROOT) }
            )
            .toList()
    }

    /**
     * 更新当前 WebDAV 服务器收藏的媒体库目录列表（星标收藏目录）。
     */
    suspend fun updateFavoriteDirs(dirs: List<String>) {
        val normalized = dirs
            .map(WebDavPathUtils::normalizePath)
            .distinct()
        val snapshotToSave = stateMutex.withLock {
            val previousServer = webDavClient.server
            val previousFavorites = previousServer.favoriteDirs
                .map(WebDavPathUtils::normalizePath)
                .distinct()
            val updated = previousServer.copy(favoriteDirs = normalized)
            webDavClient.server = updated

            // 移除不再属于收藏目录的会话索引标记，并清理缓存重建锁，保证媒体库实时同步
            val favSet = normalized.toSet()
            indexedLibraries.retainAll(favSet)
            rebuiltFromCacheLibraries.clear()

            val droppedDirs = previousFavorites.filter { prev ->
                normalized.none { active -> isPathEqualOrUnder(prev, active) }
            }
            var prunedAny = false
            if (droppedDirs.isNotEmpty()) {
                prunedAny = pruneDroppedFavoriteDirsLocked(
                    droppedDirs = droppedDirs,
                    remainingFavorites = normalized
                )
            }
            if (prunedAny && snapshotLoaded && loadedServerId == updated.id) {
                buildSnapshotLocked(updated)
            } else {
                null
            }
        }
        snapshotToSave?.let { saveSnapshot(it) }
    }

    /**
     * 同步非索引类服务器元数据变更（例如固定捷径 pinnedDirs、扫库策略 webDavScanPolicy），
     * 绝不清空内存缓存或触发重新扫描/刮削。
     */
    fun updateServerConfig(server: ServerConfig) {
        webDavClient.server = server
    }

    /**
     * 0ms 零网络开销读取当前目录子项的本地已缓存封面、刮削片名与观看进度预览，
     * 供「海报网格 / 列表缩略图」在文件目录和固定捷径中直接呈现真实海报。
     */
    suspend fun getCachedDirectoryPreviews(
        entries: List<WebDavResource>
    ): Map<String, WebDavEntryPreview> {
        if (entries.isEmpty()) return emptyMap()
        val currentServer = webDavClient.server
        ensureSnapshotLoaded(currentServer)
        return stateMutex.withLock {
            val result = LinkedHashMap<String, WebDavEntryPreview>(entries.size)
            val assetIndexByParent = HashMap<String, WebDavLocalAssetMatcher.DirectoryAssetIndex?>()
            fun assetIndexForParent(parentPath: String): WebDavLocalAssetMatcher.DirectoryAssetIndex? =
                assetIndexByParent.getOrPut(parentPath) {
                    val parentEntries = directorySnapshots[parentPath]?.entries
                        ?.filterNot(WebDavLocalAssetMatcher::isHiddenOrSystemEntry)
                        .orEmpty()
                    if (parentEntries.isNotEmpty()) {
                        WebDavLocalAssetMatcher.DirectoryAssetIndex(parentEntries)
                    } else {
                        null
                    }
                }
            for (entry in entries) {
                val normalized = WebDavPathUtils.normalizePath(entry.path)
                val videoItemId = WebDavPathUtils.stableId("item", normalized)
                val seriesItemId = WebDavPathUtils.stableId("series", normalized)
                val episodeItemId = WebDavPathUtils.stableId("ep", normalized)

                val indexedEntry = itemsById[videoItemId]
                    ?: itemsById[seriesItemId]
                val enrichedItem = indexedEntry?.let { applyProgressToItemLocked(it.item, it.hasLocalNfo) }
                val scrapedMeta = scrapedByItemId[videoItemId] ?: scrapedByItemId[seriesItemId]
                val epEntry = episodesById[episodeItemId]
                val enrichedEp = epEntry?.let { applyProgressToEpisodeLocked(it) }
                val savedProgress = playbackProgress[videoItemId]
                    ?: playbackProgress[episodeItemId]

                val existingPoster = enrichedItem?.primaryImageUrl
                    ?: scrapedMeta?.posterUrl
                    ?: enrichedEp?.primaryImageUrl
                val dirLocalPoster = if (existingPoster != null) {
                    null
                } else if (entry.isDirectory) {
                    directorySnapshots[normalized]?.entries
                        ?.filter(WebDavLocalAssetMatcher::isImageFile)
                        ?.let { WebDavLocalAssetMatcher.findDirectoryPoster(it) }
                        ?.let { webDavClient.buildResourceUrl(it.path) }
                } else {
                    val parentIndex = assetIndexForParent(entry.parentPath)
                    if (parentIndex != null) {
                        WebDavLocalAssetMatcher.matchAssetsForVideoIndexed(
                            videoFile = entry,
                            index = parentIndex,
                            allowDirectoryFallbackArtwork = parentIndex.videoCount == 1,
                            allowMovieNfoFallback = false
                        ).posterFile?.let { webDavClient.buildResourceUrl(it.path) }
                    } else {
                        null
                    }
                }

                val resolvedPoster = existingPoster ?: dirLocalPoster
                val resolvedTitle = enrichedItem?.title
                    ?: scrapedMeta?.title?.takeIf { it.isNotBlank() }
                    ?: enrichedEp?.title?.takeIf { it.isNotBlank() }
                val resolvedYear = enrichedItem?.year ?: scrapedMeta?.year
                val resolvedRating = enrichedItem?.rating ?: scrapedMeta?.rating
                val progressFraction = when {
                    enrichedItem != null -> enrichedItem.progressFraction
                    enrichedEp != null && enrichedEp.runtimeTicks > 0L ->
                        (enrichedEp.playbackPositionTicks.toFloat() / enrichedEp.runtimeTicks).coerceIn(0f, 1f)
                    savedProgress != null && savedProgress.durationMs > 0L ->
                        (savedProgress.positionMs.toFloat() / savedProgress.durationMs).coerceIn(0f, 1f)
                    else -> 0f
                }
                val played = enrichedItem?.played ?: enrichedEp?.played ?: savedProgress?.played ?: false
                val isSeries = enrichedItem?.type == MediaType.SERIES || scrapedMeta?.mediaType == MediaType.SERIES

                if (resolvedPoster != null || resolvedTitle != null || progressFraction > 0.01f || played) {
                    result[normalized] = WebDavEntryPreview(
                        path = normalized,
                        displayTitle = resolvedTitle,
                        posterUrl = resolvedPoster,
                        year = resolvedYear,
                        rating = resolvedRating,
                        progressFraction = progressFraction,
                        played = played,
                        isSeries = isSeries
                    )
                }
            }
            result
        }
    }

    /**
     * 允许在 WebDAV 目录浏览器中直接点击任意视频文件立即播放（即使所在目录尚未加星标）。
     */
    suspend fun resolveDirectFilePlayback(resource: WebDavResource): Result<PlaybackSpec> {
        val tempItem = MediaItem(
            id = WebDavPathUtils.stableId("item", WebDavPathUtils.normalizePath(resource.path)),
            title = WebDavLocalAssetMatcher.parseTitleAndYear(resource.name).title,
            type = MediaType.VIDEO,
            filePath = WebDavPathUtils.normalizePath(resource.path)
        )
        return resolvePlayback(tempItem)
    }

    override suspend fun getLibraries(): Result<List<MediaLibrary>> = safeCall {
        val currentServer = webDavClient.server
        ensureSnapshotLoaded(currentServer)

        val favorites = currentServer.favoriteDirs
            .map(WebDavPathUtils::normalizePath)
            .distinct()

        // 星标媒体库模式（strictFavoriteLibraries=true 或已配置收藏目录）：只挂载星标媒体库目录，顶部提供聚合视图
        if (strictFavoriteLibraries || favorites.isNotEmpty()) {
            if (favorites.isEmpty()) {
                return@safeCall emptyList()
            }
            val cachedDirsSnapshot = stateMutex.withLock { directorySnapshots.toMap() }
            val libraries = mutableListOf<MediaLibrary>()
            libraries += MediaLibrary(
                id = AGGREGATED_LIBRARY_ID,
                name = AGGREGATED_LIBRARY_NAME,
                collectionType = "all",
                imageUrl = null
            )
            for (favPath in favorites) {
                val cachedEntries = cachedDirsSnapshot[favPath]?.entries.orEmpty()
                val dirPoster = WebDavLocalAssetMatcher.findDirectoryPoster(
                    cachedEntries.filter(WebDavLocalAssetMatcher::isImageFile)
                )?.let { webDavClient.buildResourceUrl(it.path) }
                val displayName = if (favPath == "/") {
                    ROOT_WHOLE_DAV_LIBRARY_NAME
                } else {
                    favPath.substringAfterLast('/').ifBlank { favPath }
                }
                libraries += MediaLibrary(
                    id = favPath,
                    name = displayName,
                    collectionType = if (favPath == "/") "all" else inferCollectionType(displayName),
                    imageUrl = dirPoster
                )
            }
            return@safeCall libraries
        }

        val rootSnapshot = scanDirectory(path = "/", hint = null, forceRefresh = false)
        val visibleEntries = rootSnapshot.entries.filterNot(WebDavLocalAssetMatcher::isHiddenOrSystemEntry)
        val childDirs = visibleEntries
            .filter { it.isDirectory }
            .sortedBy { it.name.lowercase(Locale.ROOT) }
        val rootVideos = visibleEntries.filter(WebDavLocalAssetMatcher::isVideoFile)

        val libraries = mutableListOf<MediaLibrary>()

        if (rootVideos.isNotEmpty()) {
            val rootPoster = WebDavLocalAssetMatcher.findDirectoryPoster(
                visibleEntries.filter(WebDavLocalAssetMatcher::isImageFile)
            )?.let { webDavClient.buildResourceUrl(it.path) }
            libraries += MediaLibrary(
                id = ROOT_VIDEOS_LIBRARY_ID,
                name = ROOT_VIDEOS_LIBRARY_NAME,
                collectionType = "movies",
                imageUrl = rootPoster
            )
        }

        val cachedDirsSnapshot = stateMutex.withLock { directorySnapshots.toMap() }
        for (dir in childDirs) {
            val cachedChildEntries = cachedDirsSnapshot[dir.path]?.entries.orEmpty()
            val dirPoster = WebDavLocalAssetMatcher.findDirectoryPoster(
                cachedChildEntries.filter(WebDavLocalAssetMatcher::isImageFile)
            )?.let { webDavClient.buildResourceUrl(it.path) }
            libraries += MediaLibrary(
                id = dir.path,
                name = dir.name,
                collectionType = inferCollectionType(dir.name),
                imageUrl = dirPoster
            )
        }

        val snapshotToSave = stateMutex.withLock {
            buildSnapshotLocked(currentServer)
        }
        saveSnapshot(snapshotToSave)
        libraries
    }

    override suspend fun getContinueWatching(limit: Int): Result<List<MediaItem>> = safeCall {
        val currentServer = webDavClient.server
        ensureSnapshotLoaded(currentServer)

        rebuildIndexFromCachedSnapshotsIfNeeded()

        val entries = stateMutex.withLock {
            playbackProgress.values
                .asSequence()
                .filter { it.positionMs > 0L && !it.played }
                .sortedByDescending { it.updatedAtEpochMs }
                .mapNotNull { progress -> resolveProgressToMediaItemLocked(progress) }
                .take(limit.coerceAtLeast(0))
                .toList()
        }
        entries
    }

    /**
     * 毫秒级直接读取内存或本地磁盘快照中已索引的影片列表（零网络开销），
     * 让 UI 0ms 先出内容，彻底避免进入片库时白屏转圈。
     */
    suspend fun getCachedItemsImmediate(
        libraryId: String,
        searchQuery: String? = null,
        sortBy: MediaSortBy = MediaSortBy.DATE_CREATED,
        sortDirection: SortDirection = SortDirection.defaultFor(sortBy)
    ): List<MediaItem> {
        val currentServer = webDavClient.server
        ensureSnapshotLoaded(currentServer)

        val targetDirs = resolveTargetLibraryDirs(libraryId, currentServer)
        if (targetDirs.isEmpty()) return emptyList()

        for (dir in targetDirs) {
            rebuildLibraryFromCachedSnapshotsIfEmpty(dir)
        }

        val entries = stateMutex.withLock {
            collectEntriesForTargetDirsLocked(targetDirs)
        }
        return withContext(Dispatchers.Default) {
            filterAndSortEntries(entries, searchQuery, sortBy, sortDirection).map { it.item }
        }
    }

    /**
     * 毫秒级读取全库中指定媒体类型（如电影 / 剧集）的本地缓存列表，支持搜索、类型与正/倒序排序。
     */
    suspend fun getCachedItemsByMediaTypesImmediate(
        mediaTypes: Set<MediaType>,
        searchQuery: String? = null,
        sortBy: MediaSortBy = MediaSortBy.DATE_CREATED,
        sortDirection: SortDirection = SortDirection.defaultFor(sortBy),
        genre: String? = null
    ): List<MediaItem> {
        val currentServer = webDavClient.server
        ensureSnapshotLoaded(currentServer)

        val targetDirs = resolveTargetLibraryDirs(AGGREGATED_LIBRARY_ID, currentServer)
        if (targetDirs.isEmpty()) return emptyList()

        for (dir in targetDirs) {
            rebuildLibraryFromCachedSnapshotsIfEmpty(dir)
        }

        val cleanGenre = genre?.trim()?.takeIf { it.isNotEmpty() }
        val entries = stateMutex.withLock {
            collectEntriesForTargetDirsLocked(targetDirs).filter { entry ->
                (mediaTypes.isEmpty() || entry.item.type in mediaTypes) &&
                    (cleanGenre == null || entry.item.genres.any { it.equals(cleanGenre, ignoreCase = true) })
            }
        }
        return withContext(Dispatchers.Default) {
            filterAndSortEntries(entries, searchQuery, sortBy, sortDirection).map { it.item }
        }
    }

    override suspend fun getGlobalShuffleItems(limit: Int): Result<List<MediaItem>> = safeCall {
        val safeLimit = limit.coerceAtLeast(0)
        if (safeLimit == 0) return@safeCall emptyList()

        val currentServer = webDavClient.server
        ensureSnapshotLoaded(currentServer)
        val targetDirs = resolveTargetLibraryDirs(AGGREGATED_LIBRARY_ID, currentServer)
        if (targetDirs.isEmpty()) return@safeCall emptyList()

        for (dir in targetDirs) {
            rebuildLibraryFromCachedSnapshotsIfEmpty(dir)
        }

        val allItems = stateMutex.withLock {
            collectEntriesForTargetDirsLocked(targetDirs)
                .map { it.item }
                .filter { !it.isFolder && it.type != MediaType.FOLDER }
        }
        if (allItems.isEmpty()) return@safeCall emptyList()

        // 优先从有海报/刮削元数据的条目中随机抽取，不足时用其余影片补齐
        val withArt = allItems.filter { !it.primaryImageUrl.isNullOrBlank() }.shuffled()
        val withoutArt = allItems.filter { it.primaryImageUrl.isNullOrBlank() }.shuffled()
        (withArt + withoutArt).take(safeLimit)
    }

    /**
     * 智能扫库新鲜度判断（根治冷启动/切库重复扫网）：
     * - 检查目标库（对 [AGGREGATED_LIBRARY_ID] 要求所有收藏目录）均已存在本地持久化目录快照；
     * - 当 [maxAgeMs] <= 0L（`MANUAL_ONLY` 模式）时，仅要求本地已有有效扫描快照即可秒开不扫网；
     * - 当 [maxAgeMs] > 0L（`SMART_INCREMENTAL` 模式）时，还要求 `lastFullScanEpochMs > 0`
     *   且 `clock() - lastFullScanEpochMs <= maxAgeMs`。
     */
    suspend fun hasFreshPersistedIndex(
        libraryId: String,
        maxAgeMs: Long = DEFAULT_AUTO_SCAN_TTL_MS
    ): Boolean {
        val currentServer = webDavClient.server
        ensureSnapshotLoaded(currentServer)
        return stateMutex.withLock {
            val targetDirs = resolveTargetLibraryDirs(libraryId, currentServer)
            if (targetDirs.isEmpty()) return@withLock false

            val allDirsHaveSnapshot = targetDirs.all { dir ->
                val snap = directorySnapshots[dir]
                snap != null && snap.scannedAtEpochMs > 0L
            }
            if (!allDirsHaveSnapshot) return@withLock false

            if (maxAgeMs <= 0L) {
                return@withLock lastFullScanEpochMs > 0L || targetDirs.all { dir ->
                    val snap = directorySnapshots[dir] ?: return@all false
                    val visible = snap.entries.filterNot(WebDavLocalAssetMatcher::isHiddenOrSystemEntry)
                    val subDirs = visible.filter { it.isDirectory }
                    subDirs.isEmpty() || subDirs.any { it.path in directorySnapshots }
                }
            }

            if (lastFullScanEpochMs <= 0L) return@withLock false
            val elapsedMs = clock() - lastFullScanEpochMs
            elapsedMs <= maxAgeMs
        }
    }

    /**
     * 返回最近一次完整扫库的时间戳（毫秒），未曾扫描过返回 0L。
     */
    suspend fun getLastFullScanEpochMs(): Long {
        val currentServer = webDavClient.server
        ensureSnapshotLoaded(currentServer)
        return stateMutex.withLock {
            lastFullScanEpochMs
        }
    }

    override suspend fun getGlobalPlayableShuffleItems(
        mediaTypes: Set<MediaType>,
        limit: Int
    ): Result<List<MediaItem>> = safeCall {
        val safeLimit = limit.coerceAtLeast(0)
        if (safeLimit == 0) return@safeCall emptyList()

        val currentServer = webDavClient.server
        ensureSnapshotLoaded(currentServer)
        val targetDirs = resolveTargetLibraryDirs(AGGREGATED_LIBRARY_ID, currentServer)
        if (targetDirs.isEmpty()) return@safeCall emptyList()

        for (dir in targetDirs) {
            rebuildLibraryFromCachedSnapshotsIfEmpty(dir)
        }

        val effectiveTypes = if (mediaTypes.isEmpty() ||
            (MediaType.MOVIE !in mediaTypes && MediaType.EPISODE !in mediaTypes &&
                MediaType.SERIES !in mediaTypes && MediaType.VIDEO !in mediaTypes)
        ) {
            setOf(MediaType.MOVIE, MediaType.EPISODE, MediaType.VIDEO)
        } else {
            mediaTypes
        }
        val wantEpisodes = MediaType.EPISODE in effectiveTypes || MediaType.SERIES in effectiveTypes
        val wantMovies = MediaType.MOVIE in effectiveTypes || MediaType.VIDEO in effectiveTypes
        val candidates = stateMutex.withLock {
            collectPlayableShuffleCandidatesLocked(targetDirs).filter { item ->
                when (item.type) {
                    MediaType.EPISODE -> wantEpisodes
                    MediaType.MOVIE, MediaType.VIDEO -> wantMovies
                    else -> false
                }
            }
        }
        candidates.shuffled().take(safeLimit)
    }

    /**
     * 随机播放候选展开：优先从本地缓存/已索引条目展开全部直接可播影片与剧集单集，随机打乱返回最多 [limit] 条。
     */
    override suspend fun getShuffleItems(
        libraryId: String,
        limit: Int,
        folderId: String?
    ): Result<List<MediaItem>> = safeCall {
        val safeLimit = limit.coerceAtLeast(0)
        if (safeLimit == 0) return@safeCall emptyList()

        val currentServer = webDavClient.server
        ensureSnapshotLoaded(currentServer)

        val targetDirs = resolveTargetLibraryDirs(libraryId, currentServer)
        if (targetDirs.isEmpty()) return@safeCall emptyList()

        for (dir in targetDirs) {
            rebuildLibraryFromCachedSnapshotsIfEmpty(dir)
        }

        var playable = stateMutex.withLock {
            collectPlayableShuffleCandidatesLocked(targetDirs)
        }

        if (playable.isEmpty()) {
            val hasUnindexed = stateMutex.withLock {
                targetDirs.any { it !in indexedLibraries }
            }
            if (hasUnindexed) {
                indexLibraryProgressive(libraryId = libraryId, forceRefresh = false).getOrThrow()
                playable = stateMutex.withLock {
                    collectPlayableShuffleCandidatesLocked(targetDirs)
                }
            }
        }

        val normalizedFolder = folderId?.trim()?.takeIf { it.isNotEmpty() }
            ?.let(WebDavPathUtils::normalizePath)
        val filtered = if (normalizedFolder != null && normalizedFolder != "/") {
            val folderPrefix = "$normalizedFolder/"
            val matched = playable.filter { item ->
                val rawPath = item.filePath?.takeIf { it.isNotBlank() } ?: return@filter false
                val itemPath = WebDavPathUtils.normalizePath(rawPath)
                itemPath == normalizedFolder || itemPath.startsWith(folderPrefix)
            }
            matched.ifEmpty { playable }
        } else {
            playable
        }

        filtered.shuffled().take(safeLimit)
    }

    /**
     * 真正异步流式扫描 WebDAV 媒体库：
     * - 进入方法立刻发射初始进度 `WebDavScanProgress(0, existingCount, "准备扫描...", false)`；
     * - 采用广度优先队列（BFS）+ 有界协程并发（3 并发配合 [WebDavClient] Semaphore），
     *   每扫完一个子目录就增量更新内存索引、实时发射 [onProgress] 并通过 [onItemsBatch] 流式推送给 UI 上屏；
     * - 每 5 个目录或每 1.5s 自动落盘一次磁盘 checkpoint，防止大库中途中断白扫。
     */
    suspend fun indexLibraryProgressive(
        libraryId: String,
        forceRefresh: Boolean = false,
        resetSessionScanState: Boolean = false,
        verifyAllDirectories: Boolean = false,
        onProgress: (WebDavScanProgress) -> Unit = {},
        onItemsBatch: (List<MediaItem>) -> Unit = {}
    ): Result<List<MediaItem>> = safeCall {
        indexLibraryProgressiveInternal(
            libraryId = libraryId,
            forceRefresh = forceRefresh,
            onProgress = onProgress,
            onItemsBatch = onItemsBatch,
            resetSessionScanState = resetSessionScanState,
            verifyAllDirectories = verifyAllDirectories
        )
    }

    private suspend fun indexLibraryProgressiveInternal(
        libraryId: String,
        forceRefresh: Boolean,
        onProgress: (WebDavScanProgress) -> Unit,
        onItemsBatch: (List<MediaItem>) -> Unit,
        resetSessionScanState: Boolean = false,
        verifyAllDirectories: Boolean = false
    ): List<MediaItem> = scanMutex.withLock {
        val currentServer = webDavClient.server
        ensureSnapshotLoaded(currentServer)

        val targetDirs = resolveTargetLibraryDirs(libraryId, currentServer)
        for (dir in targetDirs) {
            rebuildLibraryFromCachedSnapshotsIfEmpty(dir)
        }

        val initialEntries = stateMutex.withLock {
            collectEntriesForTargetDirsLocked(targetDirs)
        }
        val initialItems = withContext(Dispatchers.Default) {
            filterAndSortEntries(initialEntries, searchQuery = null, sortBy = MediaSortBy.DATE_CREATED)
                .map { it.item }
        }

        // 第一时间发射准备状态，确保 UI <50ms 内立刻展示扫描横幅
        onProgress(
            WebDavScanProgress(
                scannedDirs = 0,
                discoveredItems = initialItems.size,
                currentDirName = "准备扫描...",
                isCompleted = false,
                pendingDirs = targetDirs.size
            )
        )

        if (targetDirs.isEmpty()) {
            onProgress(
                WebDavScanProgress(
                    scannedDirs = 0,
                    discoveredItems = 0,
                    currentDirName = "暂无收藏媒体库目录",
                    isCompleted = true,
                    pendingDirs = 0
                )
            )
            return@withLock emptyList()
        }

        val mustVerifyDirectories = forceRefresh || verifyAllDirectories
        if (forceRefresh || resetSessionScanState || verifyAllDirectories) {
            stateMutex.withLock {
                for (dir in targetDirs) {
                    indexedLibraries.remove(dir)
                    scannedInSession.remove(dir)
                    if (dir == ROOT_VIDEOS_LIBRARY_ID) {
                        scannedInSession.clear()
                        failedNfoPaths.clear()
                        if (forceRefresh) {
                            nfoFingerprints.clear()
                            nfoByPath.clear()
                        }
                    } else {
                        scannedInSession.removeAll { it == dir || it.startsWith("$dir/") }
                        failedNfoPaths.keys.removeAll { it == dir || it.startsWith("$dir/") }
                        if (forceRefresh) {
                            nfoFingerprints.keys.removeAll { it == dir || it.startsWith("$dir/") }
                            nfoByPath.keys.removeAll { it == dir || it.startsWith("$dir/") }
                        }
                    }
                }
            }
        }

        val dirsToScan = stateMutex.withLock {
            if (forceRefresh || resetSessionScanState || verifyAllDirectories) {
                targetDirs
            } else {
                targetDirs.filterNot { it in indexedLibraries }
            }
        }

        if (dirsToScan.isEmpty()) {
            val snapshotToSave = stateMutex.withLock {
                if (lastFullScanEpochMs <= 0L) {
                    lastFullScanEpochMs = clock()
                    buildSnapshotLocked(currentServer)
                } else {
                    null
                }
            }
            if (snapshotToSave != null) {
                saveSnapshot(snapshotToSave)
            }
            if (initialItems.isNotEmpty()) {
                onItemsBatch(initialItems)
            }
            onProgress(
                WebDavScanProgress(
                    scannedDirs = 0,
                    discoveredItems = initialItems.size,
                    currentDirName = "扫描完成",
                    isCompleted = true,
                    pendingDirs = 0
                )
            )
            return@withLock initialItems
        }

        val emitMutex = Mutex()
        val totalScheduledDirs = AtomicInteger(dirsToScan.size)
        var scannedDirsCount = 0
        var dirsSinceCheckpoint = 0
        var lastCheckpointMs = clock()
        var lastUiEmitMs = clock()
        var hasPendingItemChanges = false
        var hasEmittedAnyBatch = false
        var lastEmittedSignature: List<String> = initialItems.map { it.id }

        val freshItemsByLib = LinkedHashMap<String, LinkedHashMap<String, IndexedMediaEntry>>()
        val freshSeasonsByLib = LinkedHashMap<String, LinkedHashMap<String, List<Season>>>()
        val freshEpisodesBySeasonByLib = LinkedHashMap<String, LinkedHashMap<Pair<String, String>, List<Episode>>>()
        val freshEpisodeEntriesByLib = LinkedHashMap<String, LinkedHashMap<String, IndexedEpisodeEntry>>()
        val visitedDirsByLib = ConcurrentHashMap<String, MutableSet<String>>()
        val erroredDirsByLib = ConcurrentHashMap<String, MutableSet<String>>()
        val depthLimitedDirsByLib = ConcurrentHashMap<String, MutableSet<String>>()
        for (dir in dirsToScan) {
            freshItemsByLib[dir] = LinkedHashMap()
            freshSeasonsByLib[dir] = LinkedHashMap()
            freshEpisodesBySeasonByLib[dir] = LinkedHashMap()
            freshEpisodeEntriesByLib[dir] = LinkedHashMap()
            visitedDirsByLib[dir] = ConcurrentHashMap.newKeySet()
            erroredDirsByLib[dir] = ConcurrentHashMap.newKeySet()
            depthLimitedDirsByLib[dir] = ConcurrentHashMap.newKeySet()
        }

        // 在任何目录开始写入前先拍一份扫描前的剧集/分季/单集基线快照，
        // 避免扫描进行中的流式写入覆盖旧值，导致扫描结束时的删季/删集 diff 失效。
        val (previousIdsByLibSnapshot, previousSeasonsSnapshot, previousEpisodesBySeasonSnapshot) = stateMutex.withLock {
            val prevIdsByLib = LinkedHashMap<String, Set<String>>(dirsToScan.size)
            val prevSeasons = LinkedHashMap<String, List<Season>>()
            val prevEpsBySeason = LinkedHashMap<Pair<String, String>, List<Episode>>()
            for (dir in dirsToScan) {
                val entries = libraryItems[dir].orEmpty()
                prevIdsByLib[dir] = entries.map { it.item.id }.toSet()
                for (entry in entries) {
                    val itemId = entry.item.id
                    val oldSeasons = seasonsBySeriesId[itemId] ?: continue
                    prevSeasons[itemId] = oldSeasons.toList()
                    for (season in oldSeasons) {
                        prevEpsBySeason[itemId to season.id] =
                            episodesBySeriesAndSeason[itemId to season.id].orEmpty().toList()
                    }
                }
            }
            Triple(prevIdsByLib, prevSeasons, prevEpsBySeason)
        }

        fun replaceSeriesEpisodesInMemoryLocked(
            seriesId: String,
            newSeasons: List<Season>,
            newEpisodesBySeason: Map<Pair<String, String>, List<Episode>>,
            newEpisodeEntries: Map<String, IndexedEpisodeEntry>
        ) {
            // 先彻底移除该剧集在内存中的全部旧分季与旧单集，再写入本次实扫结果，杜绝任何已删除单集/分季残留
            val existingSeasons = seasonsBySeriesId.remove(seriesId).orEmpty()
            for (oldSeason in existingSeasons) {
                val oldEps = episodesBySeriesAndSeason.remove(seriesId to oldSeason.id).orEmpty()
                oldEps.forEach { episodesById.remove(it.id) }
            }
            // 防御性清理可能残留的孤立 season 键与 episode 条目
            val danglingSeasonKeys = episodesBySeriesAndSeason.keys.filter { it.first == seriesId }
            for (key in danglingSeasonKeys) {
                episodesBySeriesAndSeason.remove(key).orEmpty().forEach { episodesById.remove(it.id) }
            }
            episodesById.entries.removeAll { it.value.episode.seriesId == seriesId }

            seasonsBySeriesId[seriesId] = newSeasons
            for (season in newSeasons) {
                val key = seriesId to season.id
                newEpisodesBySeason[key]?.let { eps ->
                    episodesBySeriesAndSeason[key] = eps
                }
            }
            for ((epId, epEntry) in newEpisodeEntries) {
                if (epEntry.episode.seriesId == seriesId) {
                    episodesById[epId] = epEntry
                }
            }
        }

        suspend fun recordDirectoryScan(
            targetLib: String,
            dirPath: String,
            newItems: List<IndexedMediaEntry>,
            newSeasons: Map<String, List<Season>>,
            newEpisodesBySeason: Map<Pair<String, String>, List<Episode>>,
            newEpisodeEntries: Map<String, IndexedEpisodeEntry>
        ) {
            var checkpointSnapshot: WebDavCatalogSnapshot? = null
            emitMutex.withLock {
                scannedDirsCount++
                dirsSinceCheckpoint++
                if (newItems.isNotEmpty()) {
                    hasPendingItemChanges = true
                }

                val now = clock()
                val shouldEmitUi = progressEmitThrottleMs <= 0L || (now - lastUiEmitMs) >= progressEmitThrottleMs

                val liveEntries: List<IndexedMediaEntry>? = stateMutex.withLock {
                    if (newItems.isNotEmpty() || newSeasons.isNotEmpty() || newEpisodeEntries.isNotEmpty()) {
                        val freshMap = freshItemsByLib.getOrPut(targetLib) { LinkedHashMap() }
                        for (entry in newItems) {
                            freshMap[entry.item.id] = entry
                        }
                        freshSeasonsByLib.getOrPut(targetLib) { LinkedHashMap() }.putAll(newSeasons)
                        freshEpisodesBySeasonByLib.getOrPut(targetLib) { LinkedHashMap() }.putAll(newEpisodesBySeason)
                        freshEpisodeEntriesByLib.getOrPut(targetLib) { LinkedHashMap() }.putAll(newEpisodeEntries)

                        val mergedLibMap = LinkedHashMap<String, IndexedMediaEntry>()
                        libraryItems[targetLib].orEmpty().forEach { mergedLibMap[it.item.id] = it }
                        for (entry in newItems) {
                            mergedLibMap[entry.item.id] = entry
                            itemsById[entry.item.id] = entry
                        }
                        libraryItems[targetLib] = mergedLibMap.values.toList()
                        for ((seriesId, seriesSeasons) in newSeasons) {
                            replaceSeriesEpisodesInMemoryLocked(
                                seriesId = seriesId,
                                newSeasons = seriesSeasons,
                                newEpisodesBySeason = newEpisodesBySeason,
                                newEpisodeEntries = newEpisodeEntries
                            )
                        }
                    }

                    if (dirsSinceCheckpoint >= CHECKPOINT_DIR_INTERVAL ||
                        (now - lastCheckpointMs) >= CHECKPOINT_TIME_INTERVAL_MS
                    ) {
                        checkpointSnapshot = buildSnapshotLocked(currentServer)
                        dirsSinceCheckpoint = 0
                        lastCheckpointMs = now
                    }

                    if (shouldEmitUi) {
                        collectEntriesForTargetDirsLocked(targetDirs)
                    } else {
                        null
                    }
                }

                if (shouldEmitUi && liveEntries != null) {
                    val liveItems = withContext(Dispatchers.Default) {
                        filterAndSortEntries(liveEntries, searchQuery = null, sortBy = MediaSortBy.DATE_CREATED)
                            .map { it.item }
                    }
                    lastUiEmitMs = now
                    val pendingRemaining = (totalScheduledDirs.get() - scannedDirsCount).coerceAtLeast(0)
                    val dirDisplayName = displayNameForDirPath(dirPath)
                    onProgress(
                        WebDavScanProgress(
                            scannedDirs = scannedDirsCount,
                            discoveredItems = liveItems.size,
                            currentDirName = dirDisplayName,
                            isCompleted = false,
                            pendingDirs = pendingRemaining
                        )
                    )

                    val currentSignature = liveItems.map { it.id }
                    if (hasPendingItemChanges || currentSignature != lastEmittedSignature) {
                        lastEmittedSignature = currentSignature
                        hasPendingItemChanges = false
                        hasEmittedAnyBatch = true
                        onItemsBatch(liveItems)
                    }
                }
            }

            // 磁盘落盘严格在 emitMutex 与 stateMutex 之外执行，杜绝持锁序列化阻塞其余 BFS 扫库协程与浏览/切服
            checkpointSnapshot?.let { saveSnapshot(it) }
        }

        val isWholeDavRootFavorite = isWholeDavRootFavorite(currentServer)

        // 1. 仅在非收藏自动发现模式下，将 "/" 作为虚拟根目录（只扫根目录直属视频，避免与同级子目录库重复）；
        // 若用户显式将整个 DAV ("/") 设为媒体库，则交由下方 BFS 队列全盘递归扫描所有子目录与根目录直属视频。
        val handleRootDirectOnly = ROOT_VIDEOS_LIBRARY_ID in dirsToScan && !isWholeDavRootFavorite
        if (handleRootDirectOnly) {
            val rootSnapshot = scanDirectory(
                path = ROOT_VIDEOS_LIBRARY_ID,
                hint = null,
                forceRefresh = mustVerifyDirectories
            )
            visitedDirsByLib[ROOT_VIDEOS_LIBRARY_ID]?.add(ROOT_VIDEOS_LIBRARY_ID)
            val visibleEntries = rootSnapshot.entries.filterNot(WebDavLocalAssetMatcher::isHiddenOrSystemEntry)
            val directVideos = visibleEntries.filter(WebDavLocalAssetMatcher::isVideoFile)
            val allowMovieFallback = directVideos.size == 1
            val rootAssetIndex = WebDavLocalAssetMatcher.DirectoryAssetIndex(visibleEntries)
            val rootItems = directVideos.map { video ->
                buildMovieOrVideoEntry(
                    video = video,
                    parentDirName = null,
                    assetIndex = rootAssetIndex,
                    libraryId = ROOT_VIDEOS_LIBRARY_ID,
                    allowDirectoryFallbackArtwork = allowMovieFallback,
                    allowMovieNfoFallback = allowMovieFallback
                )
            }
            recordDirectoryScan(
                targetLib = ROOT_VIDEOS_LIBRARY_ID,
                dirPath = ROOT_VIDEOS_LIBRARY_ID,
                newItems = rootItems,
                newSeasons = emptyMap(),
                newEpisodesBySeason = emptyMap(),
                newEpisodeEntries = emptyMap()
            )
        }

        // 2. 广度优先队列（BFS）+ 有界协程并发递归扫描所有媒体库目录（含整盘入库的 "/"）
        val recursiveDirs = if (handleRootDirectOnly) {
            dirsToScan.filterNot { it == ROOT_VIDEOS_LIBRARY_ID }
        } else {
            dirsToScan
        }
        if (recursiveDirs.isNotEmpty()) {
            val visitedKeys = HashSet<Pair<String, String>>()
            var currentLevel: List<ScanDirTask> = recursiveDirs.map { dir ->
                visitedKeys += dir to dir
                ScanDirTask(path = dir, hint = null, depth = 0, libraryId = dir)
            }

            while (currentLevel.isNotEmpty()) {
                val queue = ArrayDeque(currentLevel)
                val nextLevel = mutableListOf<ScanDirTask>()
                val queueMutex = Mutex()
                val workerCount = minOf(SCAN_CONCURRENCY, currentLevel.size)

                coroutineScope {
                    repeat(workerCount) {
                        launch {
                            while (true) {
                                val task = queueMutex.withLock {
                                    if (queue.isEmpty()) null else queue.removeFirst()
                                } ?: break

                                val snapshot = try {
                                    scanDirectory(
                                        path = task.path,
                                        hint = task.hint,
                                        forceRefresh = mustVerifyDirectories
                                    )
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (t: Throwable) {
                                    if (task.depth == 0) throw t
                                    erroredDirsByLib[task.libraryId]?.add(task.path)
                                    logger.log(
                                        TAG,
                                        "跳过无法读取的 WebDAV 子目录 path=${RedactingDiagnosticLogger.hashItemToken(task.path)} (${t::class.java.simpleName})"
                                    )
                                    recordDirectoryScan(
                                        targetLib = task.libraryId,
                                        dirPath = task.path,
                                        newItems = emptyList(),
                                        newSeasons = emptyMap(),
                                        newEpisodesBySeason = emptyMap(),
                                        newEpisodeEntries = emptyMap()
                                    )
                                    continue
                                }
                                visitedDirsByLib[task.libraryId]?.add(task.path)

                                val dirEntries = snapshot.entries.filterNot(WebDavLocalAssetMatcher::isHiddenOrSystemEntry)
                                val directVideos = dirEntries.filter(WebDavLocalAssetMatcher::isVideoFile)
                                val directDirs = dirEntries
                                    .filter { it.isDirectory }
                                    .sortedBy { it.name.lowercase(Locale.ROOT) }

                                if (task.depth > 0 && isTvSeriesDirectory(dirEntries, directVideos, directDirs)) {
                                    val tvItems = mutableListOf<IndexedMediaEntry>()
                                    val tvSeasons = LinkedHashMap<String, List<Season>>()
                                    val tvEpisodesBySeason = LinkedHashMap<Pair<String, String>, List<Episode>>()
                                    val tvEpisodeEntries = LinkedHashMap<String, IndexedEpisodeEntry>()

                                    indexTvSeriesDirectory(
                                        seriesDirPath = task.path,
                                        seriesDirEntries = dirEntries,
                                        libraryId = task.libraryId,
                                        forceRefresh = mustVerifyDirectories,
                                        collectedItems = tvItems,
                                        collectedSeasons = tvSeasons,
                                        collectedEpisodesBySeason = tvEpisodesBySeason,
                                        collectedEpisodeEntries = tvEpisodeEntries,
                                        onSeasonDirsDiscovered = { seasonDirCount ->
                                            if (seasonDirCount > 0) {
                                                totalScheduledDirs.addAndGet(seasonDirCount)
                                            }
                                        },
                                        onSeasonDirScanned = { seasonPath ->
                                            visitedDirsByLib[task.libraryId]?.add(seasonPath)
                                            recordDirectoryScan(
                                                targetLib = task.libraryId,
                                                dirPath = seasonPath,
                                                newItems = emptyList(),
                                                newSeasons = emptyMap(),
                                                newEpisodesBySeason = emptyMap(),
                                                newEpisodeEntries = emptyMap()
                                            )
                                        },
                                        onSeasonDirError = { failedSeasonPath ->
                                            erroredDirsByLib[task.libraryId]?.add(failedSeasonPath)
                                        }
                                    )

                                    recordDirectoryScan(
                                        targetLib = task.libraryId,
                                        dirPath = task.path,
                                        newItems = tvItems,
                                        newSeasons = tvSeasons,
                                        newEpisodesBySeason = tvEpisodesBySeason,
                                        newEpisodeEntries = tvEpisodeEntries
                                    )
                                    continue
                                }

                                val dirItems = mutableListOf<IndexedMediaEntry>()
                                if (directVideos.isNotEmpty()) {
                                    val isDedicatedMovieFolder = task.depth > 0 && directVideos.size == 1
                                    val parentFolderName = if (isDedicatedMovieFolder) {
                                        WebDavResource(path = task.path, isDirectory = true).name
                                    } else {
                                        null
                                    }
                                    val dirAssetIndex = WebDavLocalAssetMatcher.DirectoryAssetIndex(dirEntries)
                                    for (video in directVideos) {
                                        dirItems += buildMovieOrVideoEntry(
                                            video = video,
                                            parentDirName = parentFolderName,
                                            assetIndex = dirAssetIndex,
                                            libraryId = task.libraryId,
                                            allowDirectoryFallbackArtwork = isDedicatedMovieFolder,
                                            allowMovieNfoFallback = isDedicatedMovieFolder
                                        )
                                    }
                                }

                                // 先将子目录入队并计入待扫总数，再发射本目录进度，确保 pendingDirs 与进度百分比真实准确
                                if (task.depth < maxScanDepth && directDirs.isNotEmpty()) {
                                    var newlyScheduled = 0
                                    queueMutex.withLock {
                                        for (subDir in directDirs) {
                                            if (visitedKeys.add(task.libraryId to subDir.path)) {
                                                nextLevel += ScanDirTask(
                                                    path = subDir.path,
                                                    hint = subDir,
                                                    depth = task.depth + 1,
                                                    libraryId = task.libraryId
                                                )
                                                newlyScheduled++
                                            }
                                        }
                                    }
                                    if (newlyScheduled > 0) {
                                        totalScheduledDirs.addAndGet(newlyScheduled)
                                    }
                                } else if (task.depth >= maxScanDepth && directDirs.isNotEmpty()) {
                                    depthLimitedDirsByLib[task.libraryId]?.add(task.path)
                                }

                                recordDirectoryScan(
                                    targetLib = task.libraryId,
                                    dirPath = task.path,
                                    newItems = dirItems,
                                    newSeasons = emptyMap(),
                                    newEpisodesBySeason = emptyMap(),
                                    newEpisodeEntries = emptyMap()
                                )
                            }
                        }
                    }
                }
                currentLevel = nextLevel
            }
        }

        // 3. 扫描完整结束：以扫描前基线快照为准，原子清理服务端已删除的旧条目、已删除分季/单集、重叠收藏目录幽灵项与孤儿缓存
        val (allFinalEntries, finalSnapshot) = stateMutex.withLock {
            for (dir in dirsToScan) {
                val freshMap = freshItemsByLib[dir].orEmpty()
                val freshList = freshMap.values.toList()
                val freshIds = freshMap.keys
                val freshSeasonsMap = freshSeasonsByLib[dir].orEmpty()
                val freshEpisodesBySeasonMap = freshEpisodesBySeasonByLib[dir].orEmpty()
                val freshEpisodeEntriesMap = freshEpisodeEntriesByLib[dir].orEmpty()
                val previousIds = previousIdsByLibSnapshot[dir].orEmpty() +
                    libraryItems[dir].orEmpty().map { it.item.id }
                val protectedSubtrees = HashSet<String>().apply {
                    addAll(erroredDirsByLib[dir].orEmpty())
                    addAll(depthLimitedDirsByLib[dir].orEmpty())
                }
                fun isPathProtected(path: String?): Boolean {
                    if (path.isNullOrBlank() || protectedSubtrees.isEmpty()) return false
                    val normalized = WebDavPathUtils.normalizePath(path)
                    return protectedSubtrees.any { isPathEqualOrUnder(normalized, it) }
                }

                // 3a. 若用户存在父子重叠收藏目录（如同时收藏 "/" 与 "/剧集"），同步从其他重叠目录的缓存列表中清除已被本次扫描确认删除的条目
                for ((otherDir, otherEntries) in libraryItems.entries.toList()) {
                    if (otherDir == dir) continue
                    val filteredOther = otherEntries.filter { otherEntry ->
                        val otherPath = otherEntry.item.filePath?.let(WebDavPathUtils::normalizePath)
                        val coveredByThisScan = otherPath != null &&
                            isPathEqualOrUnder(otherPath, dir) &&
                            !isPathProtected(otherPath)
                        !coveredByThisScan || otherEntry.item.id in freshIds
                    }
                    if (filteredOther.size != otherEntries.size) {
                        libraryItems[otherDir] = filteredOther
                    }
                }

                val idsInOtherLibs = libraryItems.entries
                    .asSequence()
                    .filter { it.key != dir }
                    .flatMap { it.value.asSequence() }
                    .map { it.item.id }
                    .toSet()

                // 3b. 清理整部已从服务端删除的电影/剧集条目及其全部分季/单集/刮削缓存
                for (staleId in previousIds) {
                    if (staleId !in freshIds && staleId !in idsInOtherLibs) {
                        itemsById.remove(staleId)
                        val oldSeasons = (previousSeasonsSnapshot[staleId].orEmpty() + seasonsBySeriesId.remove(staleId).orEmpty())
                            .distinctBy { it.id }
                        for (season in oldSeasons) {
                            val oldEps = episodesBySeriesAndSeason.remove(staleId to season.id).orEmpty()
                            oldEps.forEach { episodesById.remove(it.id) }
                            previousEpisodesBySeasonSnapshot[staleId to season.id].orEmpty()
                                .forEach { episodesById.remove(it.id) }
                        }
                        val danglingKeys = episodesBySeriesAndSeason.keys.filter { it.first == staleId }
                        for (key in danglingKeys) {
                            episodesBySeriesAndSeason.remove(key).orEmpty().forEach { episodesById.remove(it.id) }
                        }
                        episodesById.entries.removeAll { it.value.episode.seriesId == staleId }
                        removeOrphanedMetadataForItemIdLocked(staleId)
                    }
                }

                // 3c. 对仍然存在的剧集，严格基于扫描前基线快照精准清理远端已删除的分季与单集，并失效变更分季的剧照缓存时间戳
                for ((seriesId, newSeasons) in freshSeasonsMap) {
                    val oldSeasons = previousSeasonsSnapshot[seriesId].orEmpty()
                    val newSeasonIds = newSeasons.map { it.id }.toHashSet()
                    val newSeasonNumById = newSeasons.associate { it.id to it.seasonNumber }

                    for (oldSeason in oldSeasons) {
                        val oldEps = previousEpisodesBySeasonSnapshot[seriesId to oldSeason.id].orEmpty()
                        if (oldSeason.id !in newSeasonIds) {
                            episodesBySeriesAndSeason.remove(seriesId to oldSeason.id)
                            oldEps.forEach { episodesById.remove(it.id) }
                            seasonEpisodesFetchedAtMs.remove(seasonFetchKey(seriesId, oldSeason.seasonNumber))
                            val epMetaPrefix = "$seriesId|S${oldSeason.seasonNumber}|"
                            scrapedEpisodesByKey.keys.removeAll { it.startsWith(epMetaPrefix) }
                        } else {
                            val newEps = freshEpisodesBySeasonMap[seriesId to oldSeason.id].orEmpty()
                            val oldEpIds = oldEps.map { it.id }.toHashSet()
                            val newEpIds = newEps.map { it.id }.toHashSet()
                            for (oldEpId in oldEpIds) {
                                if (oldEpId !in newEpIds) {
                                    episodesById.remove(oldEpId)
                                }
                            }
                            if (oldEpIds != newEpIds) {
                                val targetSeasonNum = newSeasonNumById[oldSeason.id] ?: oldSeason.seasonNumber
                                seasonEpisodesFetchedAtMs.remove(seasonFetchKey(seriesId, targetSeasonNum))
                            }
                        }
                    }

                    // 原子替换该剧集全部内存分季与单集，确保零残留
                    replaceSeriesEpisodesInMemoryLocked(
                        seriesId = seriesId,
                        newSeasons = newSeasons,
                        newEpisodesBySeason = freshEpisodesBySeasonMap,
                        newEpisodeEntries = freshEpisodeEntriesMap
                    )
                }

                libraryItems[dir] = freshList
                for (entry in freshList) {
                    itemsById[entry.item.id] = entry
                }
                indexedLibraries += dir

                if (handleRootDirectOnly && dir == ROOT_VIDEOS_LIBRARY_ID) {
                    pruneDirectRootNfoOrphansLocked()
                } else {
                    pruneOrphanedCacheForCompletedRootLocked(
                        rootDir = dir,
                        visitedDirs = visitedDirsByLib[dir].orEmpty(),
                        protectedSubtrees = protectedSubtrees
                    )
                }
            }

            lastFullScanEpochMs = clock()
            val snapshot = buildSnapshotLocked(currentServer)
            val allEntries = collectEntriesForTargetDirsLocked(targetDirs)
            allEntries to snapshot
        }
        val finalItems = withContext(Dispatchers.Default) {
            filterAndSortEntries(allFinalEntries, searchQuery = null, sortBy = MediaSortBy.DATE_CREATED)
                .map { it.item }
        }
        saveSnapshot(finalSnapshot)

        emitMutex.withLock {
            val finalSignature = finalItems.map { it.id }
            if (hasPendingItemChanges || finalSignature != lastEmittedSignature || (!hasEmittedAnyBatch && finalItems.isNotEmpty())) {
                lastEmittedSignature = finalSignature
                hasPendingItemChanges = false
                hasEmittedAnyBatch = true
                onItemsBatch(finalItems)
            }
            onProgress(
                WebDavScanProgress(
                    scannedDirs = scannedDirsCount,
                    discoveredItems = finalItems.size,
                    currentDirName = "扫描完成",
                    isCompleted = true,
                    pendingDirs = 0
                )
            )
        }

        finalItems
    }

    override suspend fun getItems(
        libraryId: String,
        startIndex: Int,
        limit: Int,
        searchQuery: String?,
        sortBy: MediaSortBy,
        sortDirection: SortDirection
    ): Result<PaginatedItems> = safeCall {
        val currentServer = webDavClient.server
        ensureSnapshotLoaded(currentServer)

        val targetDirs = resolveTargetLibraryDirs(libraryId, currentServer)
        val hasUnindexed = stateMutex.withLock {
            targetDirs.any { it !in indexedLibraries }
        }
        if (hasUnindexed) {
            indexLibraryProgressive(libraryId = libraryId, forceRefresh = false).getOrThrow()
        }

        val indexed = stateMutex.withLock {
            collectEntriesForTargetDirsLocked(targetDirs)
        }
        val sorted = filterAndSortEntries(indexed, searchQuery, sortBy, sortDirection)

        val safeStart = startIndex.coerceAtLeast(0)
        val safeLimit = limit.coerceAtLeast(0)
        val paged = if (safeStart >= sorted.size || safeLimit == 0) {
            emptyList()
        } else {
            sorted.subList(safeStart, (safeStart + safeLimit).coerceAtMost(sorted.size))
                .map { it.item }
        }

        PaginatedItems(items = paged, totalCount = sorted.size)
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
        val currentServer = webDavClient.server
        ensureSnapshotLoaded(currentServer)

        val targetDirs = resolveTargetLibraryDirs(AGGREGATED_LIBRARY_ID, currentServer)
        if (targetDirs.isEmpty()) return@safeCall PaginatedItems(emptyList(), 0)

        for (dir in targetDirs) {
            rebuildLibraryFromCachedSnapshotsIfEmpty(dir)
        }

        val cleanGenre = genre?.trim()?.takeIf { it.isNotEmpty() }
        val indexed = stateMutex.withLock {
            collectEntriesForTargetDirsLocked(targetDirs).filter { entry ->
                (mediaTypes.isEmpty() || entry.item.type in mediaTypes) &&
                    (cleanGenre == null || entry.item.genres.any { it.equals(cleanGenre, ignoreCase = true) })
            }
        }
        val sorted = filterAndSortEntries(indexed, searchQuery, sortBy, sortDirection)

        val safeStart = startIndex.coerceAtLeast(0)
        val safeLimit = limit.coerceAtLeast(0)
        val paged = if (safeStart >= sorted.size || safeLimit == 0) {
            emptyList()
        } else {
            sorted.subList(safeStart, (safeStart + safeLimit).coerceAtMost(sorted.size))
                .map { it.item }
        }
        PaginatedItems(items = paged, totalCount = sorted.size)
    }

    override suspend fun getItemDetail(itemId: String): Result<MediaItem> = safeCall {
        val currentServer = webDavClient.server
        ensureSnapshotLoaded(currentServer)

        findIndexedItem(itemId)?.let { return@safeCall it }

        rebuildIndexFromCachedSnapshotsIfNeeded()
        findIndexedItem(itemId)?.let { return@safeCall it }

        // Fallback: scan libraries once if item was requested before browsing
        val libs = getLibraries().getOrThrow()
        for (lib in libs) {
            ensureLibraryIndexed(lib.id, forceRefresh = false)
            findIndexedItem(itemId)?.let { return@safeCall it }
        }

        throw NoSuchElementException("未找到指定的 WebDAV 媒体项目：$itemId")
    }

    override suspend fun getSeasons(seriesId: String): Result<List<Season>> = safeCall {
        val currentServer = webDavClient.server
        ensureSnapshotLoaded(currentServer)

        val cached = stateMutex.withLock { seasonsBySeriesId[seriesId] }
        if (cached != null) return@safeCall cached

        rebuildIndexFromCachedSnapshotsIfNeeded()
        stateMutex.withLock { seasonsBySeriesId[seriesId] }.orEmpty()
    }

    override suspend fun getEpisodes(seriesId: String, seasonId: String): Result<List<Episode>> = safeCall {
        val currentServer = webDavClient.server
        ensureSnapshotLoaded(currentServer)

        val cached = stateMutex.withLock {
            episodesBySeriesAndSeason[seriesId to seasonId]?.map { ep ->
                episodesById[ep.id]?.let { applyProgressToEpisodeLocked(it) }
                    ?: applyProgressToEpisodeLocked(ep, hasLocalNfo = false, hasLocalThumb = false)
            }
        }
        if (cached != null) return@safeCall cached

        rebuildIndexFromCachedSnapshotsIfNeeded()
        stateMutex.withLock {
            episodesBySeriesAndSeason[seriesId to seasonId]?.map { ep ->
                episodesById[ep.id]?.let { applyProgressToEpisodeLocked(it) }
                    ?: applyProgressToEpisodeLocked(ep, hasLocalNfo = false, hasLocalThumb = false)
            }
        }.orEmpty()
    }

    override suspend fun resolvePlayback(
        item: MediaItem,
        mediaSourceId: String?
    ): Result<PlaybackSpec> = safeCall {
        val currentServer = webDavClient.server
        ensureSnapshotLoaded(currentServer)

        val resolvedItem = if (item.type == MediaType.SERIES) {
            resolveNextPlayableEpisodeForSeries(item.id)
                ?: throw IllegalStateException("该剧集暂无可播放的视频文件：${item.title}")
        } else {
            item
        }

        val indexedFallback = findIndexedItem(resolvedItem.id)
        val rawVideoPath = resolvedItem.filePath
            ?: indexedFallback?.filePath
            ?: throw IllegalStateException("未找到对应的 WebDAV 视频文件路径：${resolvedItem.title}")

        val videoPath = WebDavPathUtils.normalizePath(rawVideoPath)
        val parentPath = WebDavResource(path = videoPath, isDirectory = false).parentPath

        val parentSnapshot = stateMutex.withLock { directorySnapshots[parentPath] }
            ?: runCatching {
                scanDirectory(path = parentPath, hint = null, forceRefresh = false)
            }.onFailure { err ->
                if (err is CancellationException) throw err
                logger.log(
                    TAG,
                    "解析播放时读取同目录字幕清单失败，跳过外挂字幕直接起播 path=${RedactingDiagnosticLogger.hashItemToken(parentPath)} (${err::class.java.simpleName})"
                )
            }.getOrNull()

        val parentEntries = parentSnapshot?.entries.orEmpty()
        val videoResource = parentEntries.firstOrNull { it.path == videoPath }
            ?: WebDavResource(path = videoPath, isDirectory = false)

        val matchedSubtitles = WebDavLocalAssetMatcher.matchSubtitles(
            videoFile = videoResource,
            directoryEntries = parentEntries
        )
        val externalSubtitles = WebDavLocalAssetMatcher.toSubtitleTrackSpecs(matchedSubtitles) { sub ->
            webDavClient.buildResourceUrl(sub.path, isDirectory = false, targetServer = currentServer)
        }

        val webDavFileUrl = webDavClient.buildResourceUrl(
            path = videoPath,
            isDirectory = false,
            targetServer = currentServer
        )
        val webDavOrigin = extractOrigin(webDavFileUrl)
            ?: extractOrigin(currentServer.baseUrl)
        val webDavAuthority = webDavFileUrl.toHttpUrlOrNull()?.toAuthority()
            ?: currentServer.baseUrl.toHttpUrlOrNull()?.toAuthority()
        val webDavHeaders = webDavClient.buildRequestHeaders(
            method = "GET",
            url = webDavFileUrl,
            targetServer = currentServer
        )
        val defaultUserAgent = webDavClient.resolveUserAgent(currentServer)

        val streamUrl: String
        val fallbackStreamUrls: List<String>
        val requestHeaders: Map<String, String>
        val auxiliaryOriginHeaders: Map<String, Map<String, String>>
        val userAgent: String

        if (WebDavLocalAssetMatcher.isStrmPath(videoPath)) {
            val rawStrm = webDavClient.getText(
                path = videoPath,
                maxBytes = MAX_STRM_BYTES,
                targetServer = currentServer
            )
            val parsedStrm = StrmFileParser.parse(
                rawContent = rawStrm,
                strmPath = videoPath,
                webDavUrlBuilder = { resolvedPath ->
                    webDavClient.buildResourceUrl(
                        path = resolvedPath,
                        isDirectory = false,
                        targetServer = currentServer
                    )
                }
            ) ?: throw IllegalStateException("STRM 文件为空或不包含有效的流媒体链接：${resolvedItem.title}")

            streamUrl = parsedStrm.primaryUrl
            fallbackStreamUrls = parsedStrm.fallbackUrls
            userAgent = parsedStrm.userAgentOverride?.takeIf { it.isNotBlank() } ?: defaultUserAgent

            val targetOrigin = extractOrigin(streamUrl)
            val isSameOriginAsWebDav = webDavOrigin != null && targetOrigin == webDavOrigin
            val mergedHeaders = LinkedHashMap<String, String>()
            if (isSameOriginAsWebDav) {
                mergedHeaders.putAll(webDavHeaders)
            } else {
                // 跨源 STRM（如指向 AList / OpenList / CloudDrive2 / 网盘 302 入口）：
                // 仅保留非敏感自定义头与 STRM 内联头，绝不向第三方主机泄露 WebDAV 鉴权凭据
                for ((k, v) in currentServer.customHeaders) {
                    val key = k.trim()
                    if (key.isEmpty() || RedirectAndUaOkHttpFactory.isSensitiveHeader(key)) continue
                    mergedHeaders[key] = v
                }
            }
            for ((k, v) in parsedStrm.inlineHeaders) {
                val key = k.trim()
                if (key.isNotEmpty() && !key.equals("User-Agent", ignoreCase = true)) {
                    mergedHeaders[key] = v
                }
            }
            requestHeaders = mergedHeaders
            val auxHeaders = LinkedHashMap<String, Map<String, String>>()
            if (!isSameOriginAsWebDav &&
                externalSubtitles.isNotEmpty() &&
                webDavAuthority != null &&
                webDavHeaders.isNotEmpty()
            ) {
                auxHeaders[webDavAuthority] = webDavHeaders
            }
            val primaryAuthority = streamUrl.toHttpUrlOrNull()?.toAuthority()
            for (fbUrl in fallbackStreamUrls) {
                val fbHeaders = parsedStrm.fallbackHeadersByUrl[fbUrl].orEmpty()
                val fbUa = parsedStrm.fallbackUserAgentByUrl[fbUrl]?.takeIf { it.isNotBlank() }
                if (fbHeaders.isEmpty() && fbUa == null) continue
                val fbAuthority = fbUrl.toHttpUrlOrNull()?.toAuthority() ?: continue
                if (fbAuthority == primaryAuthority) continue
                val mergedFb = LinkedHashMap<String, String>(auxHeaders[fbAuthority].orEmpty())
                for ((k, v) in fbHeaders) {
                    val key = k.trim()
                    if (key.isNotEmpty() && !key.equals("User-Agent", ignoreCase = true)) {
                        mergedFb[key] = v
                    }
                }
                if (fbUa != null) {
                    mergedFb["User-Agent"] = fbUa
                }
                if (mergedFb.isNotEmpty()) {
                    auxHeaders[fbAuthority] = mergedFb
                }
            }
            auxiliaryOriginHeaders = auxHeaders
        } else {
            streamUrl = webDavFileUrl
            fallbackStreamUrls = emptyList()
            requestHeaders = webDavHeaders
            auxiliaryOriginHeaders = emptyMap()
            userAgent = defaultUserAgent
        }

        val detectedFromPath = formatDetector(videoPath)
        val detectedFormat = if (
            detectedFromPath.projection == VideoProjection.CURVED_2D &&
            detectedFromPath.stereoLayout == StereoLayout.MONO
        ) {
            val fromTitle = formatDetector(resolvedItem.title)
            if (fromTitle.projection == VideoProjection.CURVED_2D &&
                fromTitle.stereoLayout == StereoLayout.MONO &&
                streamUrl != webDavFileUrl
            ) {
                formatDetector(WebDavClient.percentDecode(streamUrl.substringBefore('?')))
            } else {
                fromTitle
            }
        } else {
            detectedFromPath
        }

        val persistedPositionMs = stateMutex.withLock {
            val saved = playbackProgress[resolvedItem.id]
            when {
                saved != null && !saved.played && saved.positionMs > 0L -> saved.positionMs
                resolvedItem.positionMs > 0L -> resolvedItem.positionMs
                else -> 0L
            }
        }

        PlaybackSpec(
            itemId = resolvedItem.id,
            title = resolvedItem.title,
            mediaSourceId = mediaSourceId?.takeIf { it.isNotBlank() } ?: videoPath,
            playSessionId = UUID.randomUUID().toString(),
            streamUrl = streamUrl,
            fallbackStreamUrls = fallbackStreamUrls,
            requestHeaders = requestHeaders,
            auxiliaryOriginHeaders = auxiliaryOriginHeaders,
            userAgent = userAgent,
            startPositionMs = persistedPositionMs,
            detectedFormat = detectedFormat,
            externalSubtitles = externalSubtitles,
            audioTracks = emptyList(),
            filePathHint = videoPath
        )
    }

    override suspend fun reportPlaybackStart(spec: PlaybackSpec, positionMs: Long): Result<Unit> = safeCall {
        val currentServer = webDavClient.server
        val safePos = positionMs.coerceAtLeast(0L)
        ensureSnapshotLoaded(currentServer)
        val progressToSave = stateMutex.withLock {
            val existing = playbackProgress[spec.itemId]
            val durationMs = existing?.durationMs?.takeIf { it > 0L }
                ?: resolveKnownDurationMsLocked(spec.itemId)
            lastReportedPausedByItemId[spec.itemId] = false
            playbackProgress[spec.itemId] = WebDavPlaybackProgress(
                itemId = spec.itemId,
                positionMs = safePos,
                durationMs = durationMs,
                played = false,
                updatedAtEpochMs = clock()
            )
            LinkedHashMap(playbackProgress)
        }
        saveProgressSnapshot(currentServer.id, progressToSave)
    }

    override suspend fun reportPlaybackProgress(
        spec: PlaybackSpec,
        positionMs: Long,
        isPaused: Boolean
    ): Result<Unit> = safeCall {
        val currentServer = webDavClient.server
        val safePos = positionMs.coerceAtLeast(0L)
        ensureSnapshotLoaded(currentServer)
        val progressToSave = stateMutex.withLock {
            val existing = playbackProgress[spec.itemId]
            val durationMs = existing?.durationMs?.takeIf { it > 0L }
                ?: resolveKnownDurationMsLocked(spec.itemId)
            val isCompleted = durationMs > 0L && safePos >= (durationMs * PLAYED_COMPLETION_RATIO).toLong()
            val previousPaused = lastReportedPausedByItemId[spec.itemId]
            val positionDeltaMs = if (existing != null) {
                kotlin.math.abs(safePos - existing.positionMs)
            } else {
                Long.MAX_VALUE
            }
            val shouldPersist = existing == null ||
                existing.played != isCompleted ||
                existing.durationMs != durationMs ||
                positionDeltaMs >= PROGRESS_PERSIST_MIN_DELTA_MS ||
                (isPaused && previousPaused != true && safePos != existing.positionMs)
            lastReportedPausedByItemId[spec.itemId] = isPaused
            if (!shouldPersist) {
                return@withLock null
            }
            playbackProgress[spec.itemId] = WebDavPlaybackProgress(
                itemId = spec.itemId,
                positionMs = safePos,
                durationMs = durationMs,
                played = isCompleted,
                updatedAtEpochMs = clock()
            )
            LinkedHashMap(playbackProgress)
        }
        if (progressToSave != null) {
            saveProgressSnapshot(currentServer.id, progressToSave)
        }
    }

    override suspend fun reportPlaybackStopped(spec: PlaybackSpec, positionMs: Long): Result<Unit> = safeCall {
        val currentServer = webDavClient.server
        val safePos = positionMs.coerceAtLeast(0L)
        ensureSnapshotLoaded(currentServer)
        val progressToSave = stateMutex.withLock {
            val existing = playbackProgress[spec.itemId]
            val durationMs = existing?.durationMs?.takeIf { it > 0L }
                ?: resolveKnownDurationMsLocked(spec.itemId)
            val isCompleted = durationMs > 0L && safePos >= (durationMs * PLAYED_COMPLETION_RATIO).toLong()
            lastReportedPausedByItemId.remove(spec.itemId)
            playbackProgress[spec.itemId] = WebDavPlaybackProgress(
                itemId = spec.itemId,
                positionMs = if (isCompleted) 0L else safePos,
                durationMs = durationMs,
                played = isCompleted,
                updatedAtEpochMs = clock()
            )
            LinkedHashMap(playbackProgress)
        }
        saveProgressSnapshot(currentServer.id, progressToSave)
    }

    /**
     * Triggers an incremental refresh of [libraryId]: re-checks the library directory via
     * `PROPFIND`, skips unchanged child directories whose ETag / Last-Modified still match,
     * and rescans only newly added or modified directories.
     */
    suspend fun refreshLibrary(libraryId: String): Result<Unit> = safeCall {
        indexLibraryProgressiveInternal(
            libraryId = libraryId,
            forceRefresh = false,
            onProgress = {},
            onItemsBatch = {},
            resetSessionScanState = true,
            verifyAllDirectories = true
        )
        Unit
    }

    /**
     * 使用 [HybridScraperEngine]（L1 本地 NFO -> L2 并发 TMDB -> L3 AI 兜底）对指定库（或聚合视图下的全部收藏目录）
     * 执行真正异步并发刮削：
     * - 进入方法立刻发射初始进度，彻底消灭点击无反馈；
     * - 对未索引目录执行流式扫描并透传进度；
     * - 仅拉取并永久持久化影片/剧集的基本元数据（封面、背景、标题、原名、简介、年份、评分、类型、TMDB ID）；
     * - 每命中 1 条立刻写入缓存、通过 [onItemScraped] 实时刷新 UI 海报，每 5 条磁盘落盘；
     * - 剧集单集详情（集名、集简介、w300 剧照）不再在全库刮削期批量拉取，改为进入详情页按需加载并按 TTL 缓存（[ensureSeasonEpisodesMetadataLoaded]）。
     */
    suspend fun scrapeLibraryWithEngine(
        libraryId: String,
        engine: HybridScraperEngine,
        forceRescrape: Boolean = false,
        onProgress: (ScrapeProgress) -> Unit = {},
        onItemScraped: (MediaItem) -> Unit = {},
        onItemResult: (ScrapeItemResult) -> Unit = {}
    ): Result<BatchScrapeResult> = safeCall {
        scrapeLibraryWithEngineInternal(
            libraryId = libraryId,
            engine = engine,
            forceRescrape = forceRescrape,
            onProgress = onProgress,
            onItemScraped = onItemScraped,
            onItemResult = onItemResult
        )
    }

    private suspend fun scrapeLibraryWithEngineInternal(
        libraryId: String,
        engine: HybridScraperEngine,
        forceRescrape: Boolean,
        onProgress: (ScrapeProgress) -> Unit,
        onItemScraped: (MediaItem) -> Unit,
        onItemResult: (ScrapeItemResult) -> Unit
    ): BatchScrapeResult {
        val currentServer = webDavClient.server

        // 1. 进入方法第一时间发射进度，彻底消灭「点了刮削毫无反馈」的死寂
        onProgress(
            ScrapeProgress(
                phase = ScrapePhase.LOCAL_METADATA,
                statusMessage = "正在整理待刮削影片列表..."
            )
        )

        ensureSnapshotLoaded(currentServer)

        val targetDirs = resolveTargetLibraryDirs(libraryId, currentServer)
        val hasUnindexedDir = stateMutex.withLock {
            targetDirs.any { it !in indexedLibraries }
        }
        if (hasUnindexedDir) {
            indexLibraryProgressive(
                libraryId = libraryId,
                forceRefresh = false,
                onProgress = { scanProgress ->
                    if (!scanProgress.isCompleted && scanProgress.scannedDirs > 0) {
                        onProgress(
                            ScrapeProgress(
                                phase = ScrapePhase.LOCAL_METADATA,
                                currentItemTitle = scanProgress.currentDirName,
                                statusMessage = "正在扫描目录：${scanProgress.currentDirName}（已扫描 ${scanProgress.scannedDirs} 个目录，发现 ${scanProgress.discoveredItems} 部）"
                            )
                        )
                    }
                }
            ).getOrThrow()
        }

        val engineAiConfigured = engine.isAiConfigured()
        val targets = stateMutex.withLock {
            val seenIds = HashSet<String>()
            val collected = mutableListOf<ScrapeTarget>()
            for (dir in targetDirs) {
                val entries = libraryItems[dir].orEmpty()
                for (entry in entries) {
                    val item = entry.item
                    if (!seenIds.add(item.id)) continue
                    val relativePath = buildScrapeRelativePathLocked(item)
                    val localHint = buildLocalMetadataHint(entry)
                    val signature = computeScrapeSignature(relativePath, localHint)
                    val existing = scrapedByItemId[item.id]
                    val action = decideIncrementalScrapeAction(
                        existing = existing,
                        localHint = localHint,
                        currentSignature = signature,
                        forceRescrape = forceRescrape,
                        aiConfigured = engineAiConfigured
                    )
                    if (action == IncrementalScrapeAction.SKIP) {
                        continue
                    }
                    collected += ScrapeTarget(
                        itemId = item.id,
                        relativePath = relativePath,
                        localMetadata = localHint,
                        scrapeSignature = signature,
                        skipTmdbL2 = action == IncrementalScrapeAction.AI_ONLY
                    )
                }
            }
            collected
        }

        // 2. 流式并发刮削基本元数据：每命中 1 条立刻永久写入缓存并通知 UI 上屏，每 5 条磁盘落盘
        val streamedChannel = Channel<ScrapeItemResult>(Channel.UNLIMITED)
        var deferredCompletedProgress: ScrapeProgress? = null

        val batchResult = coroutineScope {
            var unsavedCount = 0
            val consumerJob = launch {
                for (itemResult in streamedChannel) {
                    var checkpointSnapshot: WebDavCatalogSnapshot? = null
                    val enrichedItem: MediaItem? = stateMutex.withLock {
                        val existing = scrapedByItemId[itemResult.itemId]
                        val shouldPersist = shouldPersistScrapedResult(
                            existing = existing,
                            incoming = itemResult.metadata,
                            forceRescrape = forceRescrape
                        )
                        if (shouldPersist) {
                            if (itemResult.metadata.mediaType == MediaType.SERIES &&
                                (forceRescrape || (existing?.tmdbId != null && existing.tmdbId != itemResult.metadata.tmdbId))
                            ) {
                                val prefix = "${itemResult.itemId}|"
                                seasonEpisodesFetchedAtMs.keys.removeAll { it.startsWith(prefix) }
                            }
                            scrapedByItemId[itemResult.itemId] = itemResult.metadata
                            unsavedCount++
                            if (unsavedCount >= SCRAPE_CHECKPOINT_INTERVAL) {
                                checkpointSnapshot = buildSnapshotLocked(currentServer)
                                unsavedCount = 0
                            }
                        }
                        itemsById[itemResult.itemId]?.let { entry ->
                            applyProgressToItemLocked(entry.item, entry.hasLocalNfo)
                        }
                    }
                    checkpointSnapshot?.let { saveSnapshot(it) }
                    onItemResult(itemResult)
                    if (enrichedItem != null) {
                        onItemScraped(enrichedItem)
                    }
                }
            }

            val rawBatch = try {
                engine.scrapeBatch(
                    targets = targets,
                    onProgress = { progress ->
                        if (progress.phase == ScrapePhase.COMPLETED) {
                            deferredCompletedProgress = progress
                        } else {
                            onProgress(progress)
                        }
                    },
                    onItemResult = { itemResult ->
                        streamedChannel.trySend(itemResult)
                    }
                )
            } finally {
                streamedChannel.close()
            }
            consumerJob.join()
            rawBatch
        }

        // 3. 最终落盘（严格在 stateMutex 之外写盘，确保最后不足 5 条的基础元数据结果永久持久化）
        if (batchResult.results.isNotEmpty()) {
            val snapshotToSave = stateMutex.withLock {
                for ((itemId, itemResult) in batchResult.results) {
                    val existing = scrapedByItemId[itemId]
                    if (shouldPersistScrapedResult(existing, itemResult.metadata, forceRescrape)) {
                        scrapedByItemId[itemId] = itemResult.metadata
                    }
                }
                buildSnapshotLocked(currentServer)
            }
            saveSnapshot(snapshotToSave)
        }

        // 4. 发射最终完成状态（严格保证在落盘与所有回调完成后触发）
        onProgress(deferredCompletedProgress ?: batchResult.progress)
        return batchResult
    }

    /**
     * 手动指定 TMDB ID 对单部影片或剧集进行精准纠偏，并立即持久化到本地缓存。
     * 剧集纠偏时仅清空旧的单集元数据与分季缓存时间戳，交由详情页按需仅拉取当前所选分季，避免一次性拉取十季。
     */
    suspend fun applyManualTmdbMatch(
        itemId: String,
        tmdbId: Int,
        mediaType: MediaType,
        engine: HybridScraperEngine
    ): Result<MediaItem> = safeCall {
        val currentServer = webDavClient.server
        ensureSnapshotLoaded(currentServer)
        val scraped = engine.manualMatchByTmdbId(
            tmdbId = tmdbId,
            mediaType = mediaType
        ).getOrThrow()

        val snapshotToSave = stateMutex.withLock {
            scrapedByItemId[itemId] = scraped
            if (mediaType == MediaType.SERIES) {
                val prefix = "$itemId|"
                scrapedEpisodesByKey.keys.removeAll { it.startsWith(prefix) }
                seasonEpisodesFetchedAtMs.keys.removeAll { it.startsWith(prefix) }
            }
            buildSnapshotLocked(currentServer)
        }
        saveSnapshot(snapshotToSave)

        findIndexedItem(itemId)
            ?: throw NoSuchElementException("未找到需要纠偏的 WebDAV 媒体项目：$itemId")
    }

    /**
     * 仅在进入剧集详情页或切换分季时按需加载指定分季的单集元数据（集名、简介与 `w300` 剧照），
     * 并按 [ttlMs]（默认 7 天）持久化缓存，避免全库刮削期批量请求所有剧集分季：
     * 1. 若本季所有单集均已具备本地 NFO 与本地单集剧照且未强制刷新，直接返回 `false`（0 次 TMDB 请求）；
     * 2. 若本季缓存仍在 [ttlMs] 有效期内且未强制刷新，直接返回 `false`（0 次 TMDB 请求）；
     * 3. 若剧集尚无 `tmdbId`（例如用户未先全库刮削就直接打开剧集详情页），按需仅刮削该单部剧集的基本元数据并永久落盘；
     * 4. 拉取单季详情后写入 `scrapedEpisodesByKey` 与 `seasonEpisodesFetchedAtMs` 并持久化落盘。
     */
    suspend fun ensureSeasonEpisodesMetadataLoaded(
        seriesId: String,
        seasonNumber: Int,
        engine: HybridScraperEngine,
        ttlMs: Long = DEFAULT_EPISODE_DETAIL_TTL_MS,
        forceRefresh: Boolean = false
    ): Boolean {
        val currentServer = webDavClient.server
        ensureSnapshotLoaded(currentServer)

        val fetchKey = seasonFetchKey(seriesId, seasonNumber)
        val inFlightKey = "${currentServer.id}|$fetchKey"
        var ownDeferred: CompletableDeferred<Boolean>? = null
        while (true) {
            val candidate = CompletableDeferred<Boolean>()
            val existing = inFlightSeasonEpisodeLoads.putIfAbsent(inFlightKey, candidate)
            if (existing == null) {
                ownDeferred = candidate
                break
            }
            val existingResult = existing.await()
            if (!forceRefresh) {
                return existingResult
            }
        }

        val deferred = ownDeferred!!
        return try {
            val result = ensureSeasonEpisodesMetadataLoadedInternal(
                currentServer = currentServer,
                seriesId = seriesId,
                seasonNumber = seasonNumber,
                fetchKey = fetchKey,
                engine = engine,
                ttlMs = ttlMs,
                forceRefresh = forceRefresh
            )
            deferred.complete(result)
            result
        } catch (ce: CancellationException) {
            deferred.complete(false)
            throw ce
        } catch (t: Throwable) {
            deferred.completeExceptionally(t)
            throw t
        } finally {
            inFlightSeasonEpisodeLoads.remove(inFlightKey, deferred)
        }
    }

    private suspend fun ensureSeasonEpisodesMetadataLoadedInternal(
        currentServer: ServerConfig,
        seriesId: String,
        seasonNumber: Int,
        fetchKey: String,
        engine: HybridScraperEngine,
        ttlMs: Long,
        forceRefresh: Boolean
    ): Boolean {
        val needsRebuild = stateMutex.withLock {
            seasonsBySeriesId[seriesId] == null && itemsById[seriesId] == null
        }
        if (needsRebuild) {
            rebuildIndexFromCachedSnapshotsIfNeeded()
        }

        val precheck = stateMutex.withLock {
            val matchedSeason = seasonsBySeriesId[seriesId]?.firstOrNull { it.seasonNumber == seasonNumber }
            val seasonEps = if (matchedSeason != null) {
                episodesBySeriesAndSeason[seriesId to matchedSeason.id].orEmpty()
            } else {
                episodesById.values
                    .asSequence()
                    .filter { it.episode.seriesId == seriesId && it.episode.seasonNumber == seasonNumber }
                    .map { it.episode }
                    .toList()
            }
            if (seasonEps.isEmpty()) {
                return@withLock null
            }

            // 本地优先：若本季全部单集都已有本地 NFO 与本地单集剧照，0 次 TMDB 请求
            val allHaveCompleteLocalEpisodeAssets = seasonEps.all { ep ->
                val epEntry = episodesById[ep.id]
                epEntry != null && epEntry.hasLocalNfo && epEntry.hasLocalThumb
            }
            if (!forceRefresh && allHaveCompleteLocalEpisodeAssets) {
                return@withLock null
            }

            // TTL 缓存命中检查：仍在有效期内则 0 次 TMDB 请求
            val fetchedAt = seasonEpisodesFetchedAtMs[fetchKey] ?: 0L
            val elapsedMs = clock() - fetchedAt
            if (!forceRefresh && fetchedAt > 0L && elapsedMs in 0L until ttlMs) {
                return@withLock null
            }

            val existingTvId = scrapedByItemId[seriesId]?.tmdbId ?: itemsById[seriesId]?.item?.tmdbId
            val seriesTarget = if (existingTvId == null || existingTvId <= 0) {
                itemsById[seriesId]?.let { entry ->
                    val relativePath = buildScrapeRelativePathLocked(entry.item)
                    val localHint = buildLocalMetadataHint(entry)
                    val signature = computeScrapeSignature(relativePath, localHint)
                    val action = decideIncrementalScrapeAction(
                        existing = scrapedByItemId[seriesId],
                        localHint = localHint,
                        currentSignature = signature,
                        forceRescrape = forceRefresh,
                        aiConfigured = engine.isAiConfigured()
                    )
                    if (action == IncrementalScrapeAction.SKIP) {
                        null
                    } else {
                        ScrapeTarget(
                            itemId = seriesId,
                            relativePath = relativePath,
                            localMetadata = localHint,
                            scrapeSignature = signature,
                            skipTmdbL2 = action == IncrementalScrapeAction.AI_ONLY
                        )
                    }
                }
            } else {
                null
            }
            existingTvId to seriesTarget
        } ?: return false

        var tvId = precheck.first
        val seriesTarget = precheck.second
        var seriesBasicUpdated = false

        // 若打开剧集详情时该剧尚未刮削基本元数据，则仅对该单部剧集按需补齐基础元数据并永久落盘
        if ((tvId == null || tvId <= 0) && seriesTarget != null) {
            val singleResult = try {
                engine.scrapeSingle(seriesTarget)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                logger.log(
                    TAG,
                    "按需补充剧集基础元数据失败 series=${RedactingDiagnosticLogger.hashItemToken(seriesId)} (${t::class.java.simpleName})"
                )
                null
            }
            if (singleResult != null) {
                val basicSnapshot = stateMutex.withLock {
                    var snap: WebDavCatalogSnapshot? = null
                    val existing = scrapedByItemId[seriesId]
                    if (shouldPersistScrapedResult(existing, singleResult.metadata, forceRefresh)) {
                        scrapedByItemId[seriesId] = singleResult.metadata
                        snap = buildSnapshotLocked(currentServer)
                        if (singleResult.metadata.source != MetadataSource.FILENAME || singleResult.metadata.tmdbId != null) {
                            seriesBasicUpdated = true
                        }
                    }
                    tvId = scrapedByItemId[seriesId]?.tmdbId ?: itemsById[seriesId]?.item?.tmdbId
                    snap
                }
                basicSnapshot?.let { saveSnapshot(it) }
            }
        }

        val resolvedTvId = tvId
        if (resolvedTvId == null || resolvedTvId <= 0) {
            return false
        }

        val seasonDetail = engine.fetchSeasonDetail(resolvedTvId, seasonNumber)
            ?: return seriesBasicUpdated

        val (episodesUpdated, episodeSnapshot) = stateMutex.withLock {
            val now = clock()
            var anyEpisodeStored = false
            for (epDetail in seasonDetail.episodes) {
                val epKey = episodeMetadataKey(
                    seriesId = seriesId,
                    seasonNumber = seasonNumber,
                    episodeNumber = epDetail.episodeNumber
                )
                scrapedEpisodesByKey[epKey] = ScrapedEpisodeMetadata(
                    title = epDetail.name.trim(),
                    overview = epDetail.overview.trim(),
                    stillUrl = engine.buildEpisodeStillUrl(epDetail.stillPath),
                    seasonNumber = seasonNumber,
                    episodeNumber = epDetail.episodeNumber,
                    cachedAtEpochMs = now
                )
                anyEpisodeStored = true
            }
            seasonEpisodesFetchedAtMs[fetchKey] = now
            anyEpisodeStored to buildSnapshotLocked(currentServer)
        }
        saveSnapshot(episodeSnapshot)

        return episodesUpdated || seriesBasicUpdated
    }

    /**
     * 清空内存索引、目录快照、NFO 缓存与已刮削结果并清理磁盘索引缓存，
     * 但完整保留本地观看进度（playbackProgress）以便重建索引后自动恢复续播位置。
     */
    suspend fun clearMetadataAndIndexCache(): Result<Unit> = safeCall {
        val currentServer = webDavClient.server
        ensureSnapshotLoaded(currentServer)
        val (snapshotToPreserve, progressToPreserve) = stateMutex.withLock {
            directorySnapshots.clear()
            nfoByPath.clear()
            nfoFingerprints.clear()
            failedNfoPaths.clear()
            scrapedByItemId.clear()
            scrapedEpisodesByKey.clear()
            seasonEpisodesFetchedAtMs.clear()
            scannedInSession.clear()
            indexedLibraries.clear()
            rebuiltFromCacheLibraries.clear()
            libraryItems.clear()
            itemsById.clear()
            seasonsBySeriesId.clear()
            episodesBySeriesAndSeason.clear()
            episodesById.clear()
            lastFullScanEpochMs = 0L
            loadedServerId = currentServer.id
            snapshotLoaded = true
            if (playbackProgress.isNotEmpty()) {
                buildSnapshotLocked(currentServer) to LinkedHashMap(playbackProgress)
            } else {
                null to null
            }
        }
        withContext(Dispatchers.IO) {
            catalogCache.clear(currentServer.id)
        }
        if (snapshotToPreserve != null) {
            saveSnapshot(snapshotToPreserve)
        }
        if (progressToPreserve != null) {
            saveProgressSnapshot(currentServer.id, progressToPreserve)
        }
    }

    /**
     * Clears persisted catalog cache and in-memory index for the current server.
     */
    suspend fun clearCache(): Result<Unit> = safeCall {
        val currentServer = webDavClient.server
        stateMutex.withLock {
            directorySnapshots.clear()
            nfoByPath.clear()
            nfoFingerprints.clear()
            failedNfoPaths.clear()
            playbackProgress.clear()
            scrapedByItemId.clear()
            scrapedEpisodesByKey.clear()
            seasonEpisodesFetchedAtMs.clear()
            scannedInSession.clear()
            indexedLibraries.clear()
            rebuiltFromCacheLibraries.clear()
            libraryItems.clear()
            itemsById.clear()
            seasonsBySeriesId.clear()
            episodesBySeriesAndSeason.clear()
            episodesById.clear()
            lastFullScanEpochMs = 0L
            loadedServerId = currentServer.id
            snapshotLoaded = true
        }
        withContext(Dispatchers.IO) {
            catalogCache.clear(currentServer.id)
        }
    }

    private fun buildLocalMetadataHint(entry: IndexedMediaEntry): LocalMetadataHint? {
        val item = entry.item
        val hasLocalNfo = entry.hasLocalNfo
        val hasLocalCover = !item.primaryImageUrl.isNullOrBlank()
        val hasLocalBackdrop = !item.backdropImageUrl.isNullOrBlank()
        return when {
            // 情形 1：现有 NFO 与封面均齐全 -> L1 零网络直通，彻底跳过 TMDB 与 AI
            hasLocalNfo && hasLocalCover -> LocalMetadataHint(
                tmdbId = item.tmdbId,
                title = item.title,
                originalTitle = item.originalTitle,
                overview = item.overview,
                year = item.year,
                rating = item.rating,
                genres = item.genres,
                posterUrl = item.primaryImageUrl,
                backdropUrl = item.backdropImageUrl,
                mediaType = item.type,
                hasLocalNfo = true,
                hasLocalArtwork = true,
                needsTmdbSupplement = false
            )
            // 情形 2：已有 NFO 但缺失封面 -> 按需查询 TMDB 仅补齐封面与空白字段，保留 NFO 原内容
            hasLocalNfo -> LocalMetadataHint(
                tmdbId = item.tmdbId,
                title = item.title,
                originalTitle = item.originalTitle,
                overview = item.overview,
                year = item.year,
                rating = item.rating,
                genres = item.genres,
                posterUrl = item.primaryImageUrl,
                backdropUrl = item.backdropImageUrl,
                mediaType = item.type,
                hasLocalNfo = true,
                hasLocalArtwork = false,
                needsTmdbSupplement = true
            )
            // 情形 3：缺少 NFO 但已有本地封面/背景图 -> 查 TMDB 补齐元数据，同时严格保留本地封面不覆盖
            hasLocalCover || hasLocalBackdrop -> LocalMetadataHint(
                posterUrl = item.primaryImageUrl,
                backdropUrl = item.backdropImageUrl,
                mediaType = item.type,
                hasLocalNfo = false,
                hasLocalArtwork = hasLocalCover,
                needsTmdbSupplement = true
            )
            // 情形 4：无 NFO 且无封面 -> 走标准 TMDB / AI 刮削
            else -> null
        }
    }

    private suspend fun ensureLibraryIndexed(libraryId: String, forceRefresh: Boolean) {
        indexLibraryProgressive(libraryId = libraryId, forceRefresh = forceRefresh).getOrThrow()
    }

    private fun isTvSeriesDirectory(
        dirEntries: List<WebDavResource>,
        directVideos: List<WebDavResource>,
        directDirs: List<WebDavResource>
    ): Boolean {
        val hasTvShowNfo = dirEntries.any {
            WebDavLocalAssetMatcher.isNfoFile(it) && it.name.equals("tvshow.nfo", ignoreCase = true)
        }
        if (hasTvShowNfo) return true

        val hasSeasonSubdir = directDirs.any {
            WebDavLocalAssetMatcher.parseSeasonFolderNumber(it.name) != null
        }
        if (hasSeasonSubdir) return true

        val hasMovieNfo = dirEntries.any {
            WebDavLocalAssetMatcher.isNfoFile(it) && it.name.equals("movie.nfo", ignoreCase = true)
        }
        if (hasMovieNfo) return false

        val episodeMatches = directVideos.count {
            WebDavLocalAssetMatcher.parseEpisodeInfo(it.name, fallbackSeasonNumber = null) != null
        }
        return episodeMatches >= 2
    }

    private suspend fun indexTvSeriesDirectory(
        seriesDirPath: String,
        seriesDirEntries: List<WebDavResource>,
        libraryId: String,
        forceRefresh: Boolean = false,
        collectedItems: MutableList<IndexedMediaEntry>,
        collectedSeasons: MutableMap<String, List<Season>>,
        collectedEpisodesBySeason: MutableMap<Pair<String, String>, List<Episode>>,
        collectedEpisodeEntries: MutableMap<String, IndexedEpisodeEntry>,
        onSeasonDirsDiscovered: ((Int) -> Unit)? = null,
        onSeasonDirScanned: (suspend (String) -> Unit)? = null,
        onSeasonDirError: ((String) -> Unit)? = null
    ) {
        val seriesId = WebDavPathUtils.stableId("series", seriesDirPath)
        val seriesDirName = WebDavResource(path = seriesDirPath, isDirectory = true).name
        val parsedDirTitle = WebDavLocalAssetMatcher.parseTitleAndYear(seriesDirName)

        val dirAssets = WebDavLocalAssetMatcher.matchDirectoryAssets(
            directoryEntries = seriesDirEntries,
            preferTvShowNfo = true
        )
        val showNfo = dirAssets.nfoFile?.let { fetchNfoCached(it) }

        val seriesTitle = showNfo?.title?.takeIf { it.isNotBlank() } ?: parsedDirTitle.title
        val seriesPosterUrl = dirAssets.posterFile?.let { webDavClient.buildResourceUrl(it.path) }
            ?: resolveNfoArtworkUrl(showNfo?.posterUrl, seriesDirPath)
        val seriesBackdropUrl = dirAssets.backdropFile?.let { webDavClient.buildResourceUrl(it.path) }
            ?: resolveNfoArtworkUrl(showNfo?.backdropUrl, seriesDirPath)

        val episodesBySeasonNum = LinkedHashMap<Int, MutableList<IndexedEpisodeEntry>>()
        val seasonEntriesByNum = LinkedHashMap<Int, List<WebDavResource>>()

        // 1. Scan Season subdirectories
        val seasonDirs = seriesDirEntries
            .filter { it.isDirectory }
            .mapNotNull { dir ->
                WebDavLocalAssetMatcher.parseSeasonFolderNumber(dir.name)?.let { num -> num to dir }
            }
            .sortedBy { it.first }

        if (seasonDirs.isNotEmpty()) {
            onSeasonDirsDiscovered?.invoke(seasonDirs.size)
        }

        for ((seasonNum, seasonDir) in seasonDirs) {
            val seasonSnapshot = try {
                scanDirectory(path = seasonDir.path, hint = seasonDir, forceRefresh = forceRefresh)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                onSeasonDirError?.invoke(seasonDir.path)
                logger.log(
                    TAG,
                    "跳过无法读取的季目录 path=${RedactingDiagnosticLogger.hashItemToken(seasonDir.path)} (${t::class.java.simpleName})"
                )
                onSeasonDirScanned?.invoke(seasonDir.path)
                continue
            }
            onSeasonDirScanned?.invoke(seasonDir.path)
            val visibleSeasonEntries = seasonSnapshot.entries
                .filterNot(WebDavLocalAssetMatcher::isHiddenOrSystemEntry)
            seasonEntriesByNum[seasonNum] = visibleSeasonEntries

            val seasonVideos = visibleSeasonEntries
                .filter(WebDavLocalAssetMatcher::isVideoFile)
                .sortedBy { it.name.lowercase(Locale.ROOT) }
            val seasonAssetIndex = WebDavLocalAssetMatcher.DirectoryAssetIndex(visibleSeasonEntries)

            val seasonId = WebDavPathUtils.stableId("season", "$seriesDirPath#S$seasonNum")
            seasonVideos.forEachIndexed { idx, video ->
                val epEntry = buildEpisodeEntry(
                    video = video,
                    assetIndex = seasonAssetIndex,
                    seriesId = seriesId,
                    seriesName = seriesTitle,
                    seriesBackdropUrl = seriesBackdropUrl,
                    seasonId = seasonId,
                    defaultSeasonNum = seasonNum,
                    fallbackEpisodeNum = idx + 1,
                    fallbackPosterUrl = seriesPosterUrl
                )
                val targetSeasonNum = epEntry.episode.seasonNumber
                val resolvedSeasonId = WebDavPathUtils.stableId("season", "$seriesDirPath#S$targetSeasonNum")
                val normalizedEpisode = epEntry.copy(
                    episode = epEntry.episode.copy(seasonId = resolvedSeasonId)
                )
                episodesBySeasonNum.getOrPut(targetSeasonNum) { mutableListOf() } += normalizedEpisode
            }
        }

        // 2. Also include direct episode video files placed directly inside the show directory
        val directVideos = seriesDirEntries
            .filter(WebDavLocalAssetMatcher::isVideoFile)
            .sortedBy { it.name.lowercase(Locale.ROOT) }
        val seriesAssetIndex = if (directVideos.isNotEmpty()) {
            WebDavLocalAssetMatcher.DirectoryAssetIndex(seriesDirEntries)
        } else {
            null
        }
        directVideos.forEachIndexed { idx, video ->
            val parsedEp = WebDavLocalAssetMatcher.parseEpisodeInfo(video.name, fallbackSeasonNumber = 1)
            val seasonNum = parsedEp?.seasonNumber ?: 1
            val seasonId = WebDavPathUtils.stableId("season", "$seriesDirPath#S$seasonNum")
            val epEntry = buildEpisodeEntry(
                video = video,
                assetIndex = seriesAssetIndex!!,
                seriesId = seriesId,
                seriesName = seriesTitle,
                seriesBackdropUrl = seriesBackdropUrl,
                seasonId = seasonId,
                defaultSeasonNum = seasonNum,
                fallbackEpisodeNum = parsedEp?.episodeNumber ?: (idx + 1),
                fallbackPosterUrl = seriesPosterUrl
            )
            val targetSeasonNum = epEntry.episode.seasonNumber
            val resolvedSeasonId = WebDavPathUtils.stableId("season", "$seriesDirPath#S$targetSeasonNum")
            val normalizedEpisode = epEntry.copy(
                episode = epEntry.episode.copy(seasonId = resolvedSeasonId)
            )
            episodesBySeasonNum.getOrPut(targetSeasonNum) { mutableListOf() } += normalizedEpisode
        }

        if (episodesBySeasonNum.isEmpty()) return

        var latestModified = 0L
        val seasons = mutableListOf<Season>()
        for (seasonNum in episodesBySeasonNum.keys.sorted()) {
            val seasonId = WebDavPathUtils.stableId("season", "$seriesDirPath#S$seasonNum")
            val sortedEpEntries = episodesBySeasonNum[seasonNum].orEmpty()
                .sortedWith(
                    compareBy<IndexedEpisodeEntry> { it.episode.episodeNumber }
                        .thenBy { it.episode.filePath.orEmpty().lowercase(Locale.ROOT) }
                )

            val seasonPosterUrl = WebDavLocalAssetMatcher.findSeasonPoster(
                seasonNumber = seasonNum,
                seasonDirEntries = seasonEntriesByNum[seasonNum].orEmpty(),
                showDirEntries = seriesDirEntries
            )?.let { webDavClient.buildResourceUrl(it.path) } ?: seriesPosterUrl

            seasons += Season(
                id = seasonId,
                seriesId = seriesId,
                name = if (seasonNum == 0) "特别篇" else "第 $seasonNum 季",
                seasonNumber = seasonNum,
                primaryImageUrl = seasonPosterUrl,
                episodeCount = sortedEpEntries.size
            )
            collectedEpisodesBySeason[seriesId to seasonId] = sortedEpEntries.map { it.episode }
            for (epEntry in sortedEpEntries) {
                collectedEpisodeEntries[epEntry.episode.id] = epEntry
                if (epEntry.lastModifiedEpochMs > latestModified) {
                    latestModified = epEntry.lastModifiedEpochMs
                }
            }
        }

        val seriesItem = MediaItem(
            id = seriesId,
            title = seriesTitle,
            originalTitle = showNfo?.originalTitle,
            type = MediaType.SERIES,
            overview = showNfo?.plot.orEmpty(),
            year = showNfo?.year ?: parsedDirTitle.year,
            rating = showNfo?.rating,
            genres = showNfo?.genres.orEmpty(),
            primaryImageUrl = seriesPosterUrl,
            backdropImageUrl = seriesBackdropUrl,
            filePath = seriesDirPath,
            tmdbId = showNfo?.tmdbId?.toIntOrNull()
        )

        collectedSeasons[seriesId] = seasons
        collectedItems += IndexedMediaEntry(
            item = seriesItem,
            lastModifiedEpochMs = latestModified,
            libraryId = libraryId,
            hasLocalNfo = showNfo != null && !showNfo.isEmpty
        )
    }

    private suspend fun buildEpisodeEntry(
        video: WebDavResource,
        assetIndex: WebDavLocalAssetMatcher.DirectoryAssetIndex,
        seriesId: String,
        seriesName: String,
        seriesBackdropUrl: String?,
        seasonId: String,
        defaultSeasonNum: Int,
        fallbackEpisodeNum: Int,
        fallbackPosterUrl: String?
    ): IndexedEpisodeEntry {
        val parsed = WebDavLocalAssetMatcher.parseEpisodeInfo(
            fileName = video.name,
            fallbackSeasonNumber = defaultSeasonNum
        )
        val assets = WebDavLocalAssetMatcher.matchAssetsForVideoIndexed(
            videoFile = video,
            index = assetIndex,
            allowDirectoryFallbackArtwork = false,
            allowMovieNfoFallback = false
        )
        val nfo = assets.nfoFile?.let { fetchNfoCached(it) }

        val seasonNum = nfo?.season ?: parsed?.seasonNumber ?: defaultSeasonNum
        val episodeNum = nfo?.episode ?: parsed?.episodeNumber ?: fallbackEpisodeNum
        val title = nfo?.title?.takeIf { it.isNotBlank() }
            ?: parsed?.episodeTitleHint?.takeIf { it.isNotBlank() }
            ?: "第 $episodeNum 集"

        val ownThumbUrl = assets.posterFile?.let { webDavClient.buildResourceUrl(it.path) }
            ?: resolveNfoArtworkUrl(nfo?.posterUrl, video.parentPath)
        val thumbUrl = ownThumbUrl ?: fallbackPosterUrl
        val runtimeTicks = nfo?.runtimeMinutes?.let { it.toLong() * TICKS_PER_MINUTE } ?: 0L

        val episode = Episode(
            id = WebDavPathUtils.stableId("ep", video.path),
            seriesId = seriesId,
            seasonId = seasonId,
            title = title,
            overview = nfo?.plot.orEmpty(),
            seasonNumber = seasonNum,
            episodeNumber = episodeNum,
            primaryImageUrl = thumbUrl,
            runtimeTicks = runtimeTicks,
            filePath = video.path
        )

        return IndexedEpisodeEntry(
            episode = episode,
            seriesName = seriesName,
            seriesBackdropUrl = seriesBackdropUrl,
            lastModifiedEpochMs = video.lastModifiedEpochMs,
            hasLocalNfo = nfo != null && !nfo.isEmpty,
            hasLocalThumb = ownThumbUrl != null
        )
    }

    private suspend fun buildMovieOrVideoEntry(
        video: WebDavResource,
        parentDirName: String?,
        assetIndex: WebDavLocalAssetMatcher.DirectoryAssetIndex,
        libraryId: String,
        allowDirectoryFallbackArtwork: Boolean,
        allowMovieNfoFallback: Boolean
    ): IndexedMediaEntry {
        val assets = WebDavLocalAssetMatcher.matchAssetsForVideoIndexed(
            videoFile = video,
            index = assetIndex,
            allowDirectoryFallbackArtwork = allowDirectoryFallbackArtwork,
            allowMovieNfoFallback = allowMovieNfoFallback
        )
        val nfo = assets.nfoFile?.let { fetchNfoCached(it) }

        val parsedFromFile = WebDavLocalAssetMatcher.parseTitleAndYear(video.name)
        val parsedFromFolder = parentDirName?.let(WebDavLocalAssetMatcher::parseTitleAndYear)

        val title = nfo?.title?.takeIf { it.isNotBlank() }
            ?: parsedFromFolder?.title?.takeIf { it.isNotBlank() }
            ?: parsedFromFile.title

        val year = nfo?.year ?: parsedFromFile.year ?: parsedFromFolder?.year
        val posterUrl = assets.posterFile?.let { webDavClient.buildResourceUrl(it.path) }
            ?: resolveNfoArtworkUrl(nfo?.posterUrl, video.parentPath)
        val backdropUrl = assets.backdropFile?.let { webDavClient.buildResourceUrl(it.path) }
            ?: resolveNfoArtworkUrl(nfo?.backdropUrl, video.parentPath)
        val runtimeTicks = nfo?.runtimeMinutes?.let { it.toLong() * TICKS_PER_MINUTE } ?: 0L
        val mediaType = when {
            nfo?.type == NfoType.MOVIE -> MediaType.MOVIE
            year != null || allowDirectoryFallbackArtwork -> MediaType.MOVIE
            else -> MediaType.VIDEO
        }

        val item = MediaItem(
            id = WebDavPathUtils.stableId("item", video.path),
            title = title,
            originalTitle = nfo?.originalTitle,
            type = mediaType,
            overview = nfo?.plot.orEmpty(),
            year = year,
            rating = nfo?.rating,
            genres = nfo?.genres.orEmpty(),
            primaryImageUrl = posterUrl,
            backdropImageUrl = backdropUrl,
            runtimeTicks = runtimeTicks,
            filePath = video.path,
            tmdbId = nfo?.tmdbId?.toIntOrNull()
        )

        return IndexedMediaEntry(
            item = item,
            lastModifiedEpochMs = video.lastModifiedEpochMs,
            libraryId = libraryId,
            hasLocalNfo = nfo != null && !nfo.isEmpty
        )
    }

    private suspend fun scanDirectory(
        path: String,
        hint: WebDavResource?,
        forceRefresh: Boolean,
        priorityInteractive: Boolean = false
    ): WebDavDirectorySnapshot {
        val normalizedPath = WebDavPathUtils.normalizePath(path)

        val cachedSnapshot = stateMutex.withLock {
            val cached = directorySnapshots[normalizedPath]
            if (!forceRefresh && cached != null) {
                if (normalizedPath in scannedInSession || canSkipDirectoryScan(hint, cached)) {
                    return@withLock cached
                }
            }
            null
        }
        if (cachedSnapshot != null) {
            return cachedSnapshot
        }

        val propfindResult = webDavClient.propfind(
            path = normalizedPath,
            depth = 1,
            priorityBypassSemaphore = priorityInteractive,
            readTimeoutMsOverride = if (priorityInteractive) INTERACTIVE_BROWSE_TIMEOUT_MS else null,
            maxTransportRetriesOverride = if (priorityInteractive) 1 else null
        )
        val freshSnapshot = buildDirectorySnapshot(propfindResult, hint = hint)

        stateMutex.withLock {
            directorySnapshots[normalizedPath] = freshSnapshot
            invalidateRebuiltFromCacheLocked(normalizedPath)
            scannedInSession += normalizedPath
        }
        return freshSnapshot
    }

    private fun buildDirectorySnapshot(
        result: WebDavPropfindResult,
        hint: WebDavResource?
    ): WebDavDirectorySnapshot {
        val sortedChildren = result.children.sortedBy { it.path }
        return WebDavDirectorySnapshot(
            directoryPath = result.directoryPath,
            directoryEtag = result.self?.etag?.takeIf { it.isNotBlank() }
                ?: hint?.etag?.takeIf { it.isNotBlank() },
            directoryLastModified = result.self?.lastModified?.takeIf { it.isNotBlank() }
                ?: hint?.lastModified?.takeIf { it.isNotBlank() },
            fingerprint = WebDavPathUtils.computeDirectoryFingerprint(sortedChildren),
            scannedAtEpochMs = clock(),
            entries = sortedChildren
        )
    }

    private fun canSkipDirectoryScan(
        hint: WebDavResource?,
        cached: WebDavDirectorySnapshot?
    ): Boolean {
        if (hint == null || cached == null) return false
        // POSIX / NAS / AList / CloudDrive2 规则：修改深层子目录中的文件不会更新祖先目录的 mtime / ETag，
        // 因此只要缓存显示该目录下仍有子目录，绝不能凭父目录传来的 hint 跳过整棵子树！
        if (cached.entries.any { it.isDirectory && !WebDavLocalAssetMatcher.isHiddenOrSystemEntry(it) }) {
            return false
        }
        val hintEtag = hint.etag?.takeIf { it.isNotBlank() }
        val cachedEtag = cached.directoryEtag?.takeIf { it.isNotBlank() }
        if (hintEtag != null && cachedEtag != null) {
            return hintEtag == cachedEtag
        }
        val hintMod = hint.lastModified?.takeIf { it.isNotBlank() }
        val cachedMod = cached.directoryLastModified?.takeIf { it.isNotBlank() }
        if (hintMod != null && cachedMod != null) {
            return hintMod == cachedMod
        }
        return false
    }

    private suspend fun fetchNfoCached(nfoResource: WebDavResource): NfoMetadata? {
        val token = nfoResource.changeToken
        var isNegativeHit = false
        val cached = stateMutex.withLock {
            val savedToken = nfoFingerprints[nfoResource.path]
            val savedMeta = nfoByPath[nfoResource.path]
            if (savedMeta != null && (token.isEmpty() || savedToken == token)) {
                savedMeta
            } else {
                val failedToken = failedNfoPaths[nfoResource.path]
                if (failedToken != null && (token.isEmpty() || failedToken == token)) {
                    isNegativeHit = true
                }
                null
            }
        }
        if (cached != null) return cached
        if (isNegativeHit) return null

        val rawXml = try {
            webDavClient.getText(nfoResource.path)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            stateMutex.withLock {
                failedNfoPaths[nfoResource.path] = token
            }
            logger.log(
                TAG,
                "读取本地 NFO 失败，将回退文件名解析 path=${RedactingDiagnosticLogger.hashItemToken(nfoResource.path)} (${t::class.java.simpleName})"
            )
            return null
        }

        val parsed = NfoParser.parse(rawXml)
        if (parsed == null) {
            stateMutex.withLock {
                failedNfoPaths[nfoResource.path] = token
            }
            return null
        }
        stateMutex.withLock {
            failedNfoPaths.remove(nfoResource.path)
            nfoByPath[nfoResource.path] = parsed
            if (token.isNotEmpty()) {
                nfoFingerprints[nfoResource.path] = token
            }
        }
        return parsed
    }

    private fun invalidateRebuiltFromCacheLocked(updatedDirPath: String) {
        rebuiltFromCacheLibraries.remove(updatedDirPath)
        if (updatedDirPath == "/") {
            rebuiltFromCacheLibraries.remove(ROOT_VIDEOS_LIBRARY_ID)
            rebuiltFromCacheLibraries.remove(AGGREGATED_LIBRARY_ID)
        } else {
            rebuiltFromCacheLibraries.removeAll { libId ->
                libId == AGGREGATED_LIBRARY_ID ||
                    libId == ROOT_VIDEOS_LIBRARY_ID ||
                    updatedDirPath.startsWith(if (libId == "/") "/" else "$libId/")
            }
        }
    }

    private data class RebuiltLibraryIndex(
        val items: List<IndexedMediaEntry>,
        val seasons: Map<String, List<Season>>,
        val episodesBySeason: Map<Pair<String, String>, List<Episode>>,
        val episodeEntries: Map<String, IndexedEpisodeEntry>
    )

    private suspend fun rebuildLibraryFromCachedSnapshotsIfEmpty(targetLibId: String) {
        val currentServer = webDavClient.server
        val isWholeDavFavorite = isWholeDavRootFavorite(currentServer)
        val (dirSnapshot, cachedDirs, cachedNfoMap) = stateMutex.withLock {
            if (targetLibId in rebuiltFromCacheLibraries || !libraryItems[targetLibId].isNullOrEmpty()) return
            val snap = directorySnapshots[targetLibId] ?: return
            Triple(snap, directorySnapshots.toMap(), nfoByPath.toMap())
        }

        val rebuilt = withContext(Dispatchers.Default) {
            val cachedNfos = cachedNfoMap
            val visibleEntries = dirSnapshot.entries.filterNot(WebDavLocalAssetMatcher::isHiddenOrSystemEntry)
            val collectedItems = mutableListOf<IndexedMediaEntry>()
            val collectedSeasons = LinkedHashMap<String, List<Season>>()
            val collectedEpisodesBySeason = LinkedHashMap<Pair<String, String>, List<Episode>>()
            val collectedEpisodeEntries = LinkedHashMap<String, IndexedEpisodeEntry>()

            if (targetLibId == ROOT_VIDEOS_LIBRARY_ID && !isWholeDavFavorite) {
                val rootVideos = visibleEntries.filter(WebDavLocalAssetMatcher::isVideoFile)
                val rootAssetIndex = WebDavLocalAssetMatcher.DirectoryAssetIndex(visibleEntries)
                for (video in rootVideos) {
                    collectedItems += buildMovieOrVideoFromCacheOnly(
                        video = video,
                        parentDirName = null,
                        assetIndex = rootAssetIndex,
                        libraryId = ROOT_VIDEOS_LIBRARY_ID,
                        allowDirectoryFallbackArtwork = rootVideos.size == 1,
                        allowMovieNfoFallback = rootVideos.size == 1,
                        cachedNfos = cachedNfos,
                        targetServer = currentServer
                    )
                }
            } else {
                indexCachedDirectoryRecursive(
                    directoryPath = targetLibId,
                    dirEntries = visibleEntries,
                    libraryId = targetLibId,
                    depth = 0,
                    cachedDirs = cachedDirs,
                    cachedNfos = cachedNfos,
                    targetServer = currentServer,
                    collectedItems = collectedItems,
                    collectedSeasons = collectedSeasons,
                    collectedEpisodesBySeason = collectedEpisodesBySeason,
                    collectedEpisodeEntries = collectedEpisodeEntries
                )
            }
            RebuiltLibraryIndex(
                items = collectedItems,
                seasons = collectedSeasons,
                episodesBySeason = collectedEpisodesBySeason,
                episodeEntries = collectedEpisodeEntries
            )
        }

        stateMutex.withLock {
            if (loadedServerId != null && loadedServerId != currentServer.id) {
                return@withLock
            }
            rebuiltFromCacheLibraries += targetLibId
            if (rebuilt.items.isEmpty() && rebuilt.seasons.isEmpty() && rebuilt.episodeEntries.isEmpty()) {
                return@withLock
            }
            if (libraryItems[targetLibId].isNullOrEmpty()) {
                libraryItems[targetLibId] = rebuilt.items
            }
            for (entry in rebuilt.items) {
                itemsById.putIfAbsent(entry.item.id, entry)
            }
            for ((k, v) in rebuilt.seasons) {
                seasonsBySeriesId.putIfAbsent(k, v)
            }
            for ((k, v) in rebuilt.episodesBySeason) {
                episodesBySeriesAndSeason.putIfAbsent(k, v)
            }
            for ((k, v) in rebuilt.episodeEntries) {
                episodesById.putIfAbsent(k, v)
            }
        }
    }

    private suspend fun rebuildIndexFromCachedSnapshotsIfNeeded() {
        val currentServer = webDavClient.server
        val (rootEntries, cachedDirKeys) = stateMutex.withLock {
            if (itemsById.isNotEmpty() || episodesById.isNotEmpty()) {
                return
            }
            directorySnapshots["/"]?.entries.orEmpty() to directorySnapshots.keys.toSet()
        }

        val candidateLibIds = LinkedHashSet<String>()
        val normalizedFavorites = currentServer.favoriteDirs
            .map(WebDavPathUtils::normalizePath)
            .distinct()
        if (strictFavoriteLibraries || normalizedFavorites.isNotEmpty()) {
            // 仅重建已星标媒体库目录，绝不浪费冷启动 CPU 遍历未星标的超大根目录
            candidateLibIds.addAll(normalizedFavorites)
        } else {
            val visibleRoot = rootEntries.filterNot(WebDavLocalAssetMatcher::isHiddenOrSystemEntry)
            if (visibleRoot.any(WebDavLocalAssetMatcher::isVideoFile)) {
                candidateLibIds += ROOT_VIDEOS_LIBRARY_ID
            }
            for (dir in visibleRoot.filter { it.isDirectory }) {
                candidateLibIds += dir.path
            }
        }

        if (candidateLibIds.isEmpty()) return

        for (libId in candidateLibIds) {
            if (libId in cachedDirKeys) {
                rebuildLibraryFromCachedSnapshotsIfEmpty(libId)
            }
        }
    }

    private fun indexCachedDirectoryRecursive(
        directoryPath: String,
        dirEntries: List<WebDavResource>,
        libraryId: String,
        depth: Int,
        cachedDirs: Map<String, WebDavDirectorySnapshot>,
        cachedNfos: Map<String, NfoMetadata>,
        targetServer: ServerConfig,
        collectedItems: MutableList<IndexedMediaEntry>,
        collectedSeasons: MutableMap<String, List<Season>>,
        collectedEpisodesBySeason: MutableMap<Pair<String, String>, List<Episode>>,
        collectedEpisodeEntries: MutableMap<String, IndexedEpisodeEntry>
    ) {
        val directVideos = dirEntries.filter(WebDavLocalAssetMatcher::isVideoFile)
        val directDirs = dirEntries.filter { it.isDirectory }

        if (depth > 0 && isTvSeriesDirectory(dirEntries, directVideos, directDirs)) {
            indexCachedTvSeries(
                seriesDirPath = directoryPath,
                seriesDirEntries = dirEntries,
                libraryId = libraryId,
                cachedDirs = cachedDirs,
                cachedNfos = cachedNfos,
                targetServer = targetServer,
                collectedItems = collectedItems,
                collectedSeasons = collectedSeasons,
                collectedEpisodesBySeason = collectedEpisodesBySeason,
                collectedEpisodeEntries = collectedEpisodeEntries
            )
            return
        }

        if (directVideos.isNotEmpty()) {
            val isDedicated = depth > 0 && directVideos.size == 1
            val parentName = if (isDedicated) WebDavResource(directoryPath, true).name else null
            val dirAssetIndex = WebDavLocalAssetMatcher.DirectoryAssetIndex(dirEntries)
            for (video in directVideos) {
                collectedItems += buildMovieOrVideoFromCacheOnly(
                    video = video,
                    parentDirName = parentName,
                    assetIndex = dirAssetIndex,
                    libraryId = libraryId,
                    allowDirectoryFallbackArtwork = isDedicated,
                    allowMovieNfoFallback = isDedicated,
                    cachedNfos = cachedNfos,
                    targetServer = targetServer
                )
            }
        }

        if (depth >= maxScanDepth) return
        for (subDir in directDirs) {
            val subEntries = cachedDirs[subDir.path]?.entries
                ?.filterNot(WebDavLocalAssetMatcher::isHiddenOrSystemEntry)
                ?: continue
            indexCachedDirectoryRecursive(
                directoryPath = subDir.path,
                dirEntries = subEntries,
                libraryId = libraryId,
                depth = depth + 1,
                cachedDirs = cachedDirs,
                cachedNfos = cachedNfos,
                targetServer = targetServer,
                collectedItems = collectedItems,
                collectedSeasons = collectedSeasons,
                collectedEpisodesBySeason = collectedEpisodesBySeason,
                collectedEpisodeEntries = collectedEpisodeEntries
            )
        }
    }

    private fun indexCachedTvSeries(
        seriesDirPath: String,
        seriesDirEntries: List<WebDavResource>,
        libraryId: String,
        cachedDirs: Map<String, WebDavDirectorySnapshot>,
        cachedNfos: Map<String, NfoMetadata>,
        targetServer: ServerConfig,
        collectedItems: MutableList<IndexedMediaEntry>,
        collectedSeasons: MutableMap<String, List<Season>>,
        collectedEpisodesBySeason: MutableMap<Pair<String, String>, List<Episode>>,
        collectedEpisodeEntries: MutableMap<String, IndexedEpisodeEntry>
    ) {
        val seriesId = WebDavPathUtils.stableId("series", seriesDirPath)
        val seriesDirName = WebDavResource(path = seriesDirPath, isDirectory = true).name
        val parsedDirTitle = WebDavLocalAssetMatcher.parseTitleAndYear(seriesDirName)
        val dirAssets = WebDavLocalAssetMatcher.matchDirectoryAssets(seriesDirEntries, preferTvShowNfo = true)
        val showNfo = dirAssets.nfoFile?.let { cachedNfos[it.path] }

        val seriesTitle = showNfo?.title?.takeIf { it.isNotBlank() } ?: parsedDirTitle.title
        val seriesPosterUrl = dirAssets.posterFile?.let { webDavClient.buildResourceUrl(it.path, targetServer = targetServer) }
            ?: resolveNfoArtworkUrl(showNfo?.posterUrl, seriesDirPath, targetServer)
        val seriesBackdropUrl = dirAssets.backdropFile?.let { webDavClient.buildResourceUrl(it.path, targetServer = targetServer) }
            ?: resolveNfoArtworkUrl(showNfo?.backdropUrl, seriesDirPath, targetServer)

        val episodesBySeasonNum = LinkedHashMap<Int, MutableList<IndexedEpisodeEntry>>()
        val seasonEntriesByNum = LinkedHashMap<Int, List<WebDavResource>>()

        for (dir in seriesDirEntries.filter { it.isDirectory }) {
            val seasonNum = WebDavLocalAssetMatcher.parseSeasonFolderNumber(dir.name) ?: continue
            val visibleSeasonEntries = cachedDirs[dir.path]?.entries
                ?.filterNot(WebDavLocalAssetMatcher::isHiddenOrSystemEntry)
                ?: continue
            seasonEntriesByNum[seasonNum] = visibleSeasonEntries

            val seasonVideos = visibleSeasonEntries
                .filter(WebDavLocalAssetMatcher::isVideoFile)
                .sortedBy { it.name.lowercase(Locale.ROOT) }
            val seasonAssetIndex = WebDavLocalAssetMatcher.DirectoryAssetIndex(visibleSeasonEntries)

            seasonVideos.forEachIndexed { idx, video ->
                val parsed = WebDavLocalAssetMatcher.parseEpisodeInfo(video.name, fallbackSeasonNumber = seasonNum)
                val assets = WebDavLocalAssetMatcher.matchAssetsForVideoIndexed(
                    videoFile = video,
                    index = seasonAssetIndex,
                    allowDirectoryFallbackArtwork = false,
                    allowMovieNfoFallback = false
                )
                val epNfo = assets.nfoFile?.let { cachedNfos[it.path] }
                val targetSeason = epNfo?.season ?: parsed?.seasonNumber ?: seasonNum
                val epNum = epNfo?.episode ?: parsed?.episodeNumber ?: (idx + 1)
                val epTitle = epNfo?.title?.takeIf { it.isNotBlank() }
                    ?: parsed?.episodeTitleHint?.takeIf { it.isNotBlank() }
                    ?: "第 $epNum 集"
                val resolvedSeasonId = WebDavPathUtils.stableId("season", "$seriesDirPath#S$targetSeason")
                val ownThumbUrl = assets.posterFile?.let { webDavClient.buildResourceUrl(it.path, targetServer = targetServer) }
                    ?: resolveNfoArtworkUrl(epNfo?.posterUrl, video.parentPath, targetServer)
                val episode = Episode(
                    id = WebDavPathUtils.stableId("ep", video.path),
                    seriesId = seriesId,
                    seasonId = resolvedSeasonId,
                    title = epTitle,
                    overview = epNfo?.plot.orEmpty(),
                    seasonNumber = targetSeason,
                    episodeNumber = epNum,
                    primaryImageUrl = ownThumbUrl ?: seriesPosterUrl,
                    runtimeTicks = epNfo?.runtimeMinutes?.let { it.toLong() * TICKS_PER_MINUTE } ?: 0L,
                    filePath = video.path
                )
                episodesBySeasonNum.getOrPut(targetSeason) { mutableListOf() } += IndexedEpisodeEntry(
                    episode = episode,
                    seriesName = seriesTitle,
                    seriesBackdropUrl = seriesBackdropUrl,
                    lastModifiedEpochMs = video.lastModifiedEpochMs,
                    hasLocalNfo = epNfo != null && !epNfo.isEmpty,
                    hasLocalThumb = ownThumbUrl != null
                )
            }
        }

        val directVideos = seriesDirEntries
            .filter(WebDavLocalAssetMatcher::isVideoFile)
            .sortedBy { it.name.lowercase(Locale.ROOT) }
        val seriesAssetIndex = if (directVideos.isNotEmpty()) {
            WebDavLocalAssetMatcher.DirectoryAssetIndex(seriesDirEntries)
        } else {
            null
        }
        directVideos.forEachIndexed { idx, video ->
            val parsed = WebDavLocalAssetMatcher.parseEpisodeInfo(video.name, fallbackSeasonNumber = 1)
            val assets = WebDavLocalAssetMatcher.matchAssetsForVideoIndexed(
                videoFile = video,
                index = seriesAssetIndex!!,
                allowDirectoryFallbackArtwork = false,
                allowMovieNfoFallback = false
            )
            val epNfo = assets.nfoFile?.let { cachedNfos[it.path] }
            val targetSeason = epNfo?.season ?: parsed?.seasonNumber ?: 1
            val epNum = epNfo?.episode ?: parsed?.episodeNumber ?: (idx + 1)
            val epTitle = epNfo?.title?.takeIf { it.isNotBlank() }
                ?: parsed?.episodeTitleHint?.takeIf { it.isNotBlank() }
                ?: "第 $epNum 集"
            val resolvedSeasonId = WebDavPathUtils.stableId("season", "$seriesDirPath#S$targetSeason")
            val ownThumbUrl = assets.posterFile?.let { webDavClient.buildResourceUrl(it.path, targetServer = targetServer) }
                ?: resolveNfoArtworkUrl(epNfo?.posterUrl, video.parentPath, targetServer)
            val episode = Episode(
                id = WebDavPathUtils.stableId("ep", video.path),
                seriesId = seriesId,
                seasonId = resolvedSeasonId,
                title = epTitle,
                overview = epNfo?.plot.orEmpty(),
                seasonNumber = targetSeason,
                episodeNumber = epNum,
                primaryImageUrl = ownThumbUrl ?: seriesPosterUrl,
                runtimeTicks = epNfo?.runtimeMinutes?.let { it.toLong() * TICKS_PER_MINUTE } ?: 0L,
                filePath = video.path
            )
            episodesBySeasonNum.getOrPut(targetSeason) { mutableListOf() } += IndexedEpisodeEntry(
                episode = episode,
                seriesName = seriesTitle,
                seriesBackdropUrl = seriesBackdropUrl,
                lastModifiedEpochMs = video.lastModifiedEpochMs,
                hasLocalNfo = epNfo != null && !epNfo.isEmpty,
                hasLocalThumb = ownThumbUrl != null
            )
        }

        if (episodesBySeasonNum.isEmpty()) return

        var latestMod = 0L
        val seasons = mutableListOf<Season>()
        for (seasonNum in episodesBySeasonNum.keys.sorted()) {
            val seasonId = WebDavPathUtils.stableId("season", "$seriesDirPath#S$seasonNum")
            val sortedEps = episodesBySeasonNum[seasonNum].orEmpty().sortedBy { it.episode.episodeNumber }
            val seasonPosterUrl = WebDavLocalAssetMatcher.findSeasonPoster(
                seasonNumber = seasonNum,
                seasonDirEntries = seasonEntriesByNum[seasonNum].orEmpty(),
                showDirEntries = seriesDirEntries
            )?.let { webDavClient.buildResourceUrl(it.path, targetServer = targetServer) } ?: seriesPosterUrl
            seasons += Season(
                id = seasonId,
                seriesId = seriesId,
                name = if (seasonNum == 0) "特别篇" else "第 $seasonNum 季",
                seasonNumber = seasonNum,
                primaryImageUrl = seasonPosterUrl,
                episodeCount = sortedEps.size
            )
            collectedEpisodesBySeason[seriesId to seasonId] = sortedEps.map { it.episode }
            for (epEntry in sortedEps) {
                collectedEpisodeEntries[epEntry.episode.id] = epEntry
                if (epEntry.lastModifiedEpochMs > latestMod) latestMod = epEntry.lastModifiedEpochMs
            }
        }

        collectedSeasons[seriesId] = seasons
        collectedItems += IndexedMediaEntry(
            item = MediaItem(
                id = seriesId,
                title = seriesTitle,
                originalTitle = showNfo?.originalTitle,
                type = MediaType.SERIES,
                overview = showNfo?.plot.orEmpty(),
                year = showNfo?.year ?: parsedDirTitle.year,
                rating = showNfo?.rating,
                genres = showNfo?.genres.orEmpty(),
                primaryImageUrl = seriesPosterUrl,
                backdropImageUrl = seriesBackdropUrl,
                filePath = seriesDirPath,
                tmdbId = showNfo?.tmdbId?.toIntOrNull()
            ),
            lastModifiedEpochMs = latestMod,
            libraryId = libraryId,
            hasLocalNfo = showNfo != null && !showNfo.isEmpty
        )
    }

    private fun buildMovieOrVideoFromCacheOnly(
        video: WebDavResource,
        parentDirName: String?,
        assetIndex: WebDavLocalAssetMatcher.DirectoryAssetIndex,
        libraryId: String,
        allowDirectoryFallbackArtwork: Boolean,
        allowMovieNfoFallback: Boolean,
        cachedNfos: Map<String, NfoMetadata>,
        targetServer: ServerConfig
    ): IndexedMediaEntry {
        val assets = WebDavLocalAssetMatcher.matchAssetsForVideoIndexed(
            videoFile = video,
            index = assetIndex,
            allowDirectoryFallbackArtwork = allowDirectoryFallbackArtwork,
            allowMovieNfoFallback = allowMovieNfoFallback
        )
        val nfo = assets.nfoFile?.let { cachedNfos[it.path] }
        val parsedFile = WebDavLocalAssetMatcher.parseTitleAndYear(video.name)
        val parsedFolder = parentDirName?.let(WebDavLocalAssetMatcher::parseTitleAndYear)
        val title = nfo?.title?.takeIf { it.isNotBlank() }
            ?: parsedFolder?.title?.takeIf { it.isNotBlank() }
            ?: parsedFile.title
        val year = nfo?.year ?: parsedFile.year ?: parsedFolder?.year
        val posterUrl = assets.posterFile?.let { webDavClient.buildResourceUrl(it.path, targetServer = targetServer) }
            ?: resolveNfoArtworkUrl(nfo?.posterUrl, video.parentPath, targetServer)
        val backdropUrl = assets.backdropFile?.let { webDavClient.buildResourceUrl(it.path, targetServer = targetServer) }
            ?: resolveNfoArtworkUrl(nfo?.backdropUrl, video.parentPath, targetServer)
        val item = MediaItem(
            id = WebDavPathUtils.stableId("item", video.path),
            title = title,
            originalTitle = nfo?.originalTitle,
            type = if (nfo?.type == NfoType.MOVIE || year != null || allowDirectoryFallbackArtwork) {
                MediaType.MOVIE
            } else {
                MediaType.VIDEO
            },
            overview = nfo?.plot.orEmpty(),
            year = year,
            rating = nfo?.rating,
            genres = nfo?.genres.orEmpty(),
            primaryImageUrl = posterUrl,
            backdropImageUrl = backdropUrl,
            runtimeTicks = nfo?.runtimeMinutes?.let { it.toLong() * TICKS_PER_MINUTE } ?: 0L,
            filePath = video.path,
            tmdbId = nfo?.tmdbId?.toIntOrNull()
        )
        return IndexedMediaEntry(
            item = item,
            lastModifiedEpochMs = video.lastModifiedEpochMs,
            libraryId = libraryId,
            hasLocalNfo = nfo != null && !nfo.isEmpty
        )
    }

    private suspend fun findIndexedItem(itemId: String): MediaItem? = stateMutex.withLock {
        itemsById[itemId]?.let { return@withLock applyProgressToItemLocked(it.item, it.hasLocalNfo) }
        episodesById[itemId]?.let { entry ->
            val ep = applyProgressToEpisodeLocked(entry)
            return@withLock ep.toMediaItem(
                backdropUrl = entry.seriesBackdropUrl,
                seriesName = entry.seriesName
            )
        }
        null
    }

    private suspend fun resolveNextPlayableEpisodeForSeries(seriesId: String): MediaItem? = stateMutex.withLock {
        val seasons = seasonsBySeriesId[seriesId].orEmpty()
        val allEpisodes = seasons.flatMap { season ->
            episodesBySeriesAndSeason[seriesId to season.id].orEmpty()
        }
        if (allEpisodes.isEmpty()) return@withLock null

        val inProgress = allEpisodes
            .mapNotNull { ep ->
                val prog = playbackProgress[ep.id]
                if (prog != null && prog.positionMs > 0L && !prog.played) ep to prog.updatedAtEpochMs else null
            }
            .maxByOrNull { it.second }
            ?.first

        val chosen = inProgress
            ?: allEpisodes.firstOrNull { ep -> playbackProgress[ep.id]?.played != true }
            ?: allEpisodes.first()

        val epEntry = episodesById[chosen.id]
        val enrichedEp = epEntry?.let { applyProgressToEpisodeLocked(it) }
            ?: applyProgressToEpisodeLocked(chosen, hasLocalNfo = false, hasLocalThumb = false)
        enrichedEp.toMediaItem(
            backdropUrl = epEntry?.seriesBackdropUrl,
            seriesName = epEntry?.seriesName
        )
    }

    private fun resolveProgressToMediaItemLocked(progress: WebDavPlaybackProgress): MediaItem? {
        itemsById[progress.itemId]?.let { entry ->
            return applyProgressToItemLocked(entry.item, entry.hasLocalNfo)
        }
        episodesById[progress.itemId]?.let { epEntry ->
            return applyProgressToEpisodeLocked(epEntry).toMediaItem(
                backdropUrl = epEntry.seriesBackdropUrl,
                seriesName = epEntry.seriesName
            )
        }
        return null
    }

    private fun applyProgressToItemLocked(item: MediaItem, hasLocalNfo: Boolean = false): MediaItem {
        val enriched = applyScrapedMetadataLocked(item, hasLocalNfo)
        val saved = playbackProgress[enriched.id] ?: return enriched
        val runtimeTicks = if (enriched.runtimeTicks > 0L) {
            enriched.runtimeTicks
        } else {
            saved.durationMs * TICKS_PER_MS
        }
        return enriched.copy(
            runtimeTicks = runtimeTicks,
            playbackPositionTicks = saved.positionMs * TICKS_PER_MS,
            played = saved.played
        )
    }

    private fun resolveTargetLibraryDirs(libraryId: String, server: ServerConfig): List<String> =
        if (libraryId == AGGREGATED_LIBRARY_ID) {
            server.favoriteDirs.map(WebDavPathUtils::normalizePath).distinct()
        } else {
            listOf(WebDavPathUtils.normalizePath(libraryId))
        }

    private fun collectEntriesForTargetDirsLocked(targetDirs: List<String>): List<IndexedMediaEntry> {
        if (targetDirs.size == 1) {
            return libraryItems[targetDirs.first()].orEmpty().map { entry ->
                entry.copy(item = applyProgressToItemLocked(entry.item, entry.hasLocalNfo))
            }
        }
        val merged = LinkedHashMap<String, IndexedMediaEntry>()
        for (dir in targetDirs) {
            for (entry in libraryItems[dir].orEmpty()) {
                merged.putIfAbsent(
                    entry.item.id,
                    entry.copy(item = applyProgressToItemLocked(entry.item, entry.hasLocalNfo))
                )
            }
        }
        return merged.values.toList()
    }

    private fun collectPlayableShuffleCandidatesLocked(targetDirs: List<String>): List<MediaItem> {
        val entries = collectEntriesForTargetDirsLocked(targetDirs)
        val playableById = LinkedHashMap<String, MediaItem>()
        for (entry in entries) {
            val item = entry.item
            if (item.isFolder || item.type == MediaType.FOLDER) continue
            if (item.type == MediaType.SERIES) {
                val seasons = seasonsBySeriesId[item.id].orEmpty()
                for (season in seasons) {
                    val seasonEpisodes = episodesBySeriesAndSeason[item.id to season.id].orEmpty()
                    for (episode in seasonEpisodes) {
                        val epEntry = episodesById[episode.id]
                        val enrichedEp = epEntry?.let { applyProgressToEpisodeLocked(it) }
                            ?: applyProgressToEpisodeLocked(episode, hasLocalNfo = false, hasLocalThumb = false)
                        val epItem = enrichedEp.toMediaItem(
                            backdropUrl = item.backdropImageUrl ?: epEntry?.seriesBackdropUrl,
                            seriesName = item.title
                        )
                        playableById.putIfAbsent(epItem.id, epItem)
                    }
                }
            } else {
                playableById.putIfAbsent(item.id, item)
            }
        }
        return playableById.values.toList()
    }

    private fun filterAndSortEntries(
        entries: List<IndexedMediaEntry>,
        searchQuery: String?,
        sortBy: MediaSortBy,
        sortDirection: SortDirection = SortDirection.defaultFor(sortBy)
    ): List<IndexedMediaEntry> {
        val trimmedQuery = searchQuery?.trim().orEmpty()
        val filtered = if (trimmedQuery.isEmpty()) {
            entries
        } else {
            entries.filter { entry ->
                val item = entry.item
                item.title.contains(trimmedQuery, ignoreCase = true) ||
                    (item.originalTitle?.contains(trimmedQuery, ignoreCase = true) == true) ||
                    item.overview.contains(trimmedQuery, ignoreCase = true) ||
                    item.genres.any { it.contains(trimmedQuery, ignoreCase = true) } ||
                    (item.filePath?.contains(trimmedQuery, ignoreCase = true) == true)
            }
        }

        val asc = sortDirection == SortDirection.ASCENDING
        return when (sortBy) {
            MediaSortBy.DATE_CREATED -> filtered.sortedWith(
                if (asc) {
                    compareBy<IndexedMediaEntry> { if (it.lastModifiedEpochMs > 0L) it.lastModifiedEpochMs else Long.MAX_VALUE }
                        .thenBy { it.item.title.lowercase(Locale.ROOT) }
                } else {
                    compareByDescending<IndexedMediaEntry> { it.lastModifiedEpochMs }
                        .thenBy { it.item.title.lowercase(Locale.ROOT) }
                }
            )
            MediaSortBy.NAME -> filtered.sortedWith(
                if (asc) {
                    compareBy<IndexedMediaEntry> { it.item.title.lowercase(Locale.ROOT) }
                } else {
                    compareByDescending<IndexedMediaEntry> { it.item.title.lowercase(Locale.ROOT) }
                }
            )
            MediaSortBy.RATING -> filtered.sortedWith(
                if (asc) {
                    compareBy<IndexedMediaEntry> { it.item.rating == null }
                        .thenBy { it.item.rating ?: Float.POSITIVE_INFINITY }
                        .thenBy { it.item.title.lowercase(Locale.ROOT) }
                } else {
                    compareBy<IndexedMediaEntry> { it.item.rating == null }
                        .thenByDescending { it.item.rating ?: Float.NEGATIVE_INFINITY }
                        .thenBy { it.item.title.lowercase(Locale.ROOT) }
                }
            )
            MediaSortBy.YEAR -> filtered.sortedWith(
                if (asc) {
                    compareBy<IndexedMediaEntry> { it.item.year == null }
                        .thenBy { it.item.year ?: Int.MAX_VALUE }
                        .thenBy { it.item.title.lowercase(Locale.ROOT) }
                } else {
                    compareBy<IndexedMediaEntry> { it.item.year == null }
                        .thenByDescending { it.item.year ?: Int.MIN_VALUE }
                        .thenBy { it.item.title.lowercase(Locale.ROOT) }
                }
            )
            MediaSortBy.DURATION -> filtered.sortedWith(
                if (asc) {
                    compareBy<IndexedMediaEntry> { it.item.runtimeTicks <= 0L }
                        .thenBy { it.item.runtimeTicks }
                        .thenBy { it.item.title.lowercase(Locale.ROOT) }
                } else {
                    compareBy<IndexedMediaEntry> { it.item.runtimeTicks <= 0L }
                        .thenByDescending { it.item.runtimeTicks }
                        .thenBy { it.item.title.lowercase(Locale.ROOT) }
                }
            )
            MediaSortBy.RANDOM -> filtered.shuffled()
        }
    }

    private fun buildScrapeRelativePathLocked(item: MediaItem): String {
        val rawPath = item.filePath ?: item.title
        if (item.type != MediaType.SERIES) return rawPath
        val lastSegment = rawPath.trimEnd('/').substringAfterLast('/')
        if (WebDavLocalAssetMatcher.parseSeasonFolderNumber(lastSegment) != null) {
            return rawPath
        }
        val firstSeasonNum = seasonsBySeriesId[item.id]
            ?.firstOrNull { it.seasonNumber > 0 }
            ?.seasonNumber
            ?: seasonsBySeriesId[item.id]?.firstOrNull()?.seasonNumber
            ?: 1
        return "${rawPath.trimEnd('/')}/Season $firstSeasonNum"
    }

    private fun isWholeDavRootFavorite(server: ServerConfig): Boolean =
        server.favoriteDirs.any { WebDavPathUtils.normalizePath(it) == ROOT_VIDEOS_LIBRARY_ID }

    private fun displayNameForDirPath(path: String): String {
        val normalized = WebDavPathUtils.normalizePath(path)
        return if (normalized == "/") "根目录" else normalized.substringAfterLast('/').ifBlank { normalized }
    }

    private fun seasonFetchKey(seriesId: String, seasonNumber: Int): String =
        "$seriesId|S$seasonNumber"

    private fun episodeMetadataKey(seriesId: String, seasonNumber: Int, episodeNumber: Int): String =
        "$seriesId|S$seasonNumber|E$episodeNumber"

    /**
     * 默认本地 NFO 与本地封面严格优先合并：
     * - 仅当用户通过详情页主动「手动匹配 TMDB ID」（[ScrapedMetadata.isManualOverride] == true）时，才允许 TMDB 覆盖本地字段；
     * - 常规自动刮削/补全下：既有 NFO 字段（片名/原名/简介/年份/评分/类型/TMDB ID）与既有本地/NFO 封面及背景图绝不被 TMDB 覆盖，
     *   TMDB 仅用于填补缺失项。
     */
    private fun applyScrapedMetadataLocked(item: MediaItem, hasLocalNfo: Boolean = false): MediaItem {
        val scraped = scrapedByItemId[item.id] ?: return item
        if (scraped.source == MetadataSource.LOCAL_NFO) return item
        if (scraped.isManualOverride) {
            return item.copy(
                title = scraped.title.takeIf { it.isNotBlank() } ?: item.title,
                originalTitle = scraped.originalTitle?.takeIf { it.isNotBlank() } ?: item.originalTitle,
                type = if (item.type == MediaType.SERIES) MediaType.SERIES else scraped.mediaType,
                overview = scraped.overview.takeIf { it.isNotBlank() } ?: item.overview,
                year = scraped.year ?: item.year,
                rating = scraped.rating ?: item.rating,
                genres = scraped.genres.takeIf { it.isNotEmpty() } ?: item.genres,
                primaryImageUrl = scraped.posterUrl?.takeIf { it.isNotBlank() } ?: item.primaryImageUrl,
                backdropImageUrl = scraped.backdropUrl?.takeIf { it.isNotBlank() } ?: item.backdropImageUrl,
                tmdbId = scraped.tmdbId ?: item.tmdbId
            )
        }
        val isMatched = scraped.tmdbId != null
        val resolvedTitle = if (hasLocalNfo && item.title.isNotBlank()) {
            item.title
        } else {
            scraped.title.takeIf { it.isNotBlank() && isMatched } ?: item.title
        }
        val resolvedYear = if (hasLocalNfo && item.year != null) {
            item.year
        } else {
            item.year ?: scraped.year
        }
        return item.copy(
            title = resolvedTitle,
            originalTitle = item.originalTitle?.takeIf { it.isNotBlank() } ?: scraped.originalTitle?.takeIf { it.isNotBlank() },
            type = if (item.type == MediaType.SERIES) MediaType.SERIES else if (hasLocalNfo) item.type else scraped.mediaType,
            overview = item.overview.takeIf { it.isNotBlank() } ?: scraped.overview,
            year = resolvedYear,
            rating = item.rating ?: scraped.rating,
            genres = item.genres.takeIf { it.isNotEmpty() } ?: scraped.genres,
            primaryImageUrl = item.primaryImageUrl?.takeIf { it.isNotBlank() } ?: scraped.posterUrl,
            backdropImageUrl = item.backdropImageUrl?.takeIf { it.isNotBlank() } ?: scraped.backdropUrl,
            tmdbId = item.tmdbId ?: scraped.tmdbId
        )
    }

    /**
     * 将持久化缓存中的单集元数据合并到 [Episode] 上（严格支持 stale-while-revalidate）：
     * 即使缓存条目已超过 [DEFAULT_EPISODE_DETAIL_TTL_MS]，仍会先立即渲染旧单集名/简介/剧照实现 0ms 无空白闪烁，
     * 再由详情页后台调用 [ensureSeasonEpisodesMetadataLoaded] 无感刷新。
     */
    private fun applyScrapedEpisodeMetadataLocked(
        episode: Episode,
        hasLocalNfo: Boolean,
        hasLocalThumb: Boolean
    ): Episode {
        val key = episodeMetadataKey(episode.seriesId, episode.seasonNumber, episode.episodeNumber)
        val scraped = scrapedEpisodesByKey[key] ?: return episode
        val seriesScraped = scrapedByItemId[episode.seriesId]
        val isManualOverride = seriesScraped?.isManualOverride == true
        val resolvedTitle = when {
            isManualOverride -> scraped.title.takeIf { it.isNotBlank() } ?: episode.title
            hasLocalNfo && episode.title.isNotBlank() -> episode.title
            else -> scraped.title.takeIf { it.isNotBlank() } ?: episode.title
        }
        val resolvedOverview = when {
            isManualOverride -> scraped.overview.takeIf { it.isNotBlank() } ?: episode.overview
            episode.overview.isNotBlank() -> episode.overview
            else -> scraped.overview
        }
        val resolvedStill = when {
            isManualOverride -> scraped.stillUrl?.takeIf { it.isNotBlank() } ?: episode.primaryImageUrl
            hasLocalThumb -> episode.primaryImageUrl
            else -> scraped.stillUrl?.takeIf { it.isNotBlank() } ?: episode.primaryImageUrl
        }
        return episode.copy(
            title = resolvedTitle,
            overview = resolvedOverview,
            primaryImageUrl = resolvedStill
        )
    }

    private fun applyProgressToEpisodeLocked(entry: IndexedEpisodeEntry): Episode =
        applyProgressToEpisodeLocked(
            episode = entry.episode,
            hasLocalNfo = entry.hasLocalNfo,
            hasLocalThumb = entry.hasLocalThumb
        )

    private fun applyProgressToEpisodeLocked(
        episode: Episode,
        hasLocalNfo: Boolean,
        hasLocalThumb: Boolean
    ): Episode {
        val enriched = applyScrapedEpisodeMetadataLocked(episode, hasLocalNfo, hasLocalThumb)
        val saved = playbackProgress[enriched.id] ?: return enriched
        val runtimeTicks = if (enriched.runtimeTicks > 0L) {
            enriched.runtimeTicks
        } else {
            saved.durationMs * TICKS_PER_MS
        }
        return enriched.copy(
            runtimeTicks = runtimeTicks,
            playbackPositionTicks = saved.positionMs * TICKS_PER_MS,
            played = saved.played
        )
    }

    private fun resolveNfoArtworkUrl(
        rawValue: String?,
        dirPath: String,
        targetServer: ServerConfig = webDavClient.server
    ): String? {
        val trimmed = rawValue?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val lower = trimmed.lowercase(Locale.ROOT)
        return when {
            lower.startsWith("http://") || lower.startsWith("https://") -> {
                StrmFileParser.normalizeHttpStreamUrl(trimmed)
            }
            lower.contains("://") -> null
            else -> {
                val baseDir = WebDavPathUtils.normalizePath(dirPath)
                val dummyChild = if (baseDir == "/") "/_nfo_" else "$baseDir/_nfo_"
                val resolvedPath = StrmFileParser.resolveRelativeWebDavPath(trimmed, dummyChild)
                webDavClient.buildResourceUrl(resolvedPath, isDirectory = false, targetServer = targetServer)
            }
        }
    }

    private fun extractOrigin(url: String?): String? =
        url?.toHttpUrlOrNull()?.let {
            "${it.scheme.lowercase(Locale.ROOT)}://${it.host.lowercase(Locale.ROOT)}:${it.port}"
        }

    private fun resolveKnownDurationMsLocked(itemId: String): Long {
        itemsById[itemId]?.item?.durationMs?.takeIf { it > 0L }?.let { return it }
        episodesById[itemId]?.episode?.durationMs?.takeIf { it > 0L }?.let { return it }
        return 0L
    }

    private suspend fun ensureSnapshotLoaded(server: ServerConfig) {
        if (stateMutex.withLock { snapshotLoaded && loadedServerId == server.id }) return
        snapshotLoadMutex.withLock {
            if (stateMutex.withLock { snapshotLoaded && loadedServerId == server.id }) return
            val (loaded, loadedProgress) = withContext(Dispatchers.IO) {
                val snap = runCatching { catalogCache.load(server.id) }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrNull()
                val prog = runCatching { catalogCache.loadProgress(server.id) }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrNull()
                snap to prog
            }
            stateMutex.withLock {
                if (snapshotLoaded && loadedServerId == server.id) return@withLock
                if (webDavClient.server.id != server.id) return@withLock
                val expectedRoot = server.baseUrl.trim().trimEnd('/')
                val snapshotMatchesRoot = loaded != null && loaded.rootUrl.equals(expectedRoot, ignoreCase = true)
                if (snapshotMatchesRoot) {
                    directorySnapshots.clear()
                    directorySnapshots.putAll(loaded!!.directories)
                    rebuiltFromCacheLibraries.clear()
                    nfoByPath.clear()
                    nfoByPath.putAll(loaded.nfoByPath)
                    nfoFingerprints.clear()
                    nfoFingerprints.putAll(loaded.nfoFingerprints)
                    playbackProgress.clear()
                    playbackProgress.putAll(loaded.playbackProgress)
                    scrapedByItemId.clear()
                    scrapedByItemId.putAll(loaded.scrapedByItemId)
                    scrapedEpisodesByKey.clear()
                    scrapedEpisodesByKey.putAll(loaded.scrapedEpisodesByKey)
                    seasonEpisodesFetchedAtMs.clear()
                    seasonEpisodesFetchedAtMs.putAll(loaded.seasonEpisodesFetchedAtMs)
                    lastFullScanEpochMs = loaded.lastFullScanEpochMs
                } else {
                    lastFullScanEpochMs = 0L
                }
                if (loadedProgress != null && (loaded == null || snapshotMatchesRoot)) {
                    for ((itemId, sidecar) in loadedProgress) {
                        val existing = playbackProgress[itemId]
                        if (existing == null || sidecar.updatedAtEpochMs >= existing.updatedAtEpochMs) {
                            playbackProgress[itemId] = sidecar
                        }
                    }
                }
                loadedServerId = server.id
                snapshotLoaded = true
            }
        }
    }

    private fun buildSnapshotLocked(server: ServerConfig): WebDavCatalogSnapshot =
        WebDavCatalogSnapshot(
            serverId = server.id,
            rootUrl = server.baseUrl.trim().trimEnd('/'),
            directories = LinkedHashMap(directorySnapshots),
            nfoByPath = LinkedHashMap(nfoByPath),
            nfoFingerprints = LinkedHashMap(nfoFingerprints),
            playbackProgress = LinkedHashMap(playbackProgress),
            scrapedByItemId = LinkedHashMap(scrapedByItemId),
            scrapedEpisodesByKey = LinkedHashMap(scrapedEpisodesByKey),
            seasonEpisodesFetchedAtMs = LinkedHashMap(seasonEpisodesFetchedAtMs),
            lastFullScanEpochMs = lastFullScanEpochMs
        )

    private suspend fun saveSnapshot(snapshot: WebDavCatalogSnapshot) {
        runCatching {
            withContext(Dispatchers.IO) {
                catalogCache.save(snapshot)
            }
        }.onFailure { err ->
            if (err is CancellationException) throw err
            logger.log(TAG, "保存 WebDAV 目录缓存失败：${err::class.java.simpleName}")
        }
    }

    private suspend fun saveProgressSnapshot(
        serverId: String,
        progress: Map<String, WebDavPlaybackProgress>
    ) {
        runCatching {
            withContext(Dispatchers.IO) {
                catalogCache.saveProgress(serverId, progress)
            }
        }.onFailure { err ->
            if (err is CancellationException) throw err
            logger.log(TAG, "保存 WebDAV 观看进度缓存失败：${err::class.java.simpleName}")
        }
    }

    private fun resetInMemoryStateForServerSwitch(newServer: ServerConfig) {
        snapshotLoaded = false
        loadedServerId = null
        lastFullScanEpochMs = 0L
        directorySnapshots.clear()
        nfoByPath.clear()
        nfoFingerprints.clear()
        failedNfoPaths.clear()
        playbackProgress.clear()
        lastReportedPausedByItemId.clear()
        scrapedByItemId.clear()
        scrapedEpisodesByKey.clear()
        seasonEpisodesFetchedAtMs.clear()
        scannedInSession.clear()
        indexedLibraries.clear()
        rebuiltFromCacheLibraries.clear()
        libraryItems.clear()
        itemsById.clear()
        seasonsBySeriesId.clear()
        episodesBySeriesAndSeason.clear()
        episodesById.clear()
        logger.log(TAG, "已切换 WebDAV 服务器会话：${newServer.id}")
    }

    /**
     * 保守清理被用户显式取消星标收藏的目录对应的孤儿快照与元数据缓存（绝不清除观看进度）。
     */
    private fun pruneDroppedFavoriteDirsLocked(
        droppedDirs: List<String>,
        remainingFavorites: List<String>
    ): Boolean {
        var prunedAny = false
        val candidateOrphanItemIds = HashSet<String>()

        fun isProtectedByRemaining(path: String): Boolean {
            if (path == "/") return true
            return remainingFavorites.any { fav ->
                isPathEqualOrUnder(path, fav) || isAncestorOf(path, fav)
            }
        }

        fun shouldPrunePath(path: String): Boolean {
            if (isProtectedByRemaining(path)) return false
            return droppedDirs.any { dropped ->
                if (dropped == "/") path != "/" else isPathEqualOrUnder(path, dropped)
            }
        }

        for (dropped in droppedDirs) {
            val removedEntries = libraryItems.remove(dropped).orEmpty()
            if (removedEntries.isNotEmpty()) {
                prunedAny = true
                for (entry in removedEntries) {
                    candidateOrphanItemIds += entry.item.id
                }
            }
        }

        val dirsToRemove = directorySnapshots.keys.filter(::shouldPrunePath)
        for (dirPath in dirsToRemove) {
            val snap = directorySnapshots.remove(dirPath)
            if (snap != null) {
                prunedAny = true
                candidateOrphanItemIds += WebDavPathUtils.stableId("series", dirPath)
                for (entry in snap.entries) {
                    if (!entry.isDirectory && WebDavLocalAssetMatcher.isVideoFile(entry)) {
                        candidateOrphanItemIds += WebDavPathUtils.stableId("item", entry.path)
                    }
                }
            }
            scannedInSession.remove(dirPath)
        }

        val nfosToRemove = (nfoByPath.keys + nfoFingerprints.keys + failedNfoPaths.keys)
            .filterTo(HashSet(), ::shouldPrunePath)
        for (nfoPath in nfosToRemove) {
            if (nfoByPath.remove(nfoPath) != null) prunedAny = true
            if (nfoFingerprints.remove(nfoPath) != null) prunedAny = true
            failedNfoPaths.remove(nfoPath)
        }

        val remainingLiveItemIds = libraryItems.values
            .asSequence()
            .flatMap { it.asSequence() }
            .map { it.item.id }
            .toHashSet()
        for (itemId in candidateOrphanItemIds) {
            if (itemId !in remainingLiveItemIds) {
                itemsById.remove(itemId)
                val oldSeasons = seasonsBySeriesId.remove(itemId).orEmpty()
                for (season in oldSeasons) {
                    val oldEps = episodesBySeriesAndSeason.remove(itemId to season.id).orEmpty()
                    oldEps.forEach { episodesById.remove(it.id) }
                }
                if (removeOrphanedMetadataForItemIdLocked(itemId)) {
                    prunedAny = true
                }
            }
        }
        return prunedAny
    }

    /**
     * 回收该根目录下已从服务端删除的子目录快照、NFO 缓存与刮削孤儿；
     * 仅保护本次读取报错或触及深度上限的子树（[protectedSubtrees]），绝不因某个无关子目录异常而放弃回收全库其余已删除项。
     */
    private fun pruneOrphanedCacheForCompletedRootLocked(
        rootDir: String,
        visitedDirs: Set<String>,
        protectedSubtrees: Set<String> = emptySet()
    ) {
        if (visitedDirs.isEmpty()) return

        fun isUnderProtectedSubtree(path: String): Boolean {
            if (protectedSubtrees.isEmpty()) return false
            return protectedSubtrees.any { protectedRoot ->
                isPathEqualOrUnder(path, protectedRoot)
            }
        }

        val liveNfoPaths = HashSet<String>()
        for (dirPath in visitedDirs) {
            val entries = directorySnapshots[dirPath]?.entries.orEmpty()
            for (entry in entries) {
                if (WebDavLocalAssetMatcher.isNfoFile(entry)) {
                    liveNfoPaths += entry.path
                }
            }
        }

        val orphanItemIds = HashSet<String>()
        val orphanedDirs = directorySnapshots.keys.filter { cachedDir ->
            isStrictlyUnder(cachedDir, rootDir) &&
                cachedDir !in visitedDirs &&
                !isUnderProtectedSubtree(cachedDir)
        }
        for (orphanDir in orphanedDirs) {
            val snap = directorySnapshots.remove(orphanDir)
            if (snap != null) {
                orphanItemIds += WebDavPathUtils.stableId("series", orphanDir)
                for (entry in snap.entries) {
                    if (!entry.isDirectory && WebDavLocalAssetMatcher.isVideoFile(entry)) {
                        orphanItemIds += WebDavPathUtils.stableId("item", entry.path)
                    }
                }
            }
            scannedInSession.remove(orphanDir)
        }

        val orphanedNfos = (nfoByPath.keys + nfoFingerprints.keys + failedNfoPaths.keys)
            .filterTo(HashSet()) { nfoPath ->
                isStrictlyUnder(nfoPath, rootDir) &&
                    nfoPath !in liveNfoPaths &&
                    !isUnderProtectedSubtree(nfoPath)
            }
        for (nfoPath in orphanedNfos) {
            nfoByPath.remove(nfoPath)
            nfoFingerprints.remove(nfoPath)
            failedNfoPaths.remove(nfoPath)
        }

        for (itemId in orphanItemIds) {
            if (itemId !in itemsById) {
                removeOrphanedMetadataForItemIdLocked(itemId)
            }
        }
    }

    /**
     * 非整盘收藏模式扫描根目录直属视频后，仅清理根目录直属已删除 NFO（绝不触碰子目录）。
     */
    private fun pruneDirectRootNfoOrphansLocked() {
        val rootEntries = directorySnapshots[ROOT_VIDEOS_LIBRARY_ID]?.entries ?: return
        val liveDirectNfos = rootEntries
            .asSequence()
            .filter(WebDavLocalAssetMatcher::isNfoFile)
            .map { it.path }
            .toHashSet()
        val staleDirectNfos = (nfoByPath.keys + nfoFingerprints.keys + failedNfoPaths.keys)
            .filterTo(HashSet()) { path ->
                WebDavResource(path = path, isDirectory = false).parentPath == ROOT_VIDEOS_LIBRARY_ID &&
                    path !in liveDirectNfos
            }
        for (path in staleDirectNfos) {
            nfoByPath.remove(path)
            nfoFingerprints.remove(path)
            failedNfoPaths.remove(path)
        }
    }

    private fun removeOrphanedMetadataForItemIdLocked(itemId: String): Boolean {
        var removed = false
        if (scrapedByItemId.remove(itemId) != null) {
            removed = true
        }
        val prefix = "$itemId|"
        if (scrapedEpisodesByKey.keys.removeAll { it.startsWith(prefix) }) {
            removed = true
        }
        if (seasonEpisodesFetchedAtMs.keys.removeAll { it.startsWith(prefix) }) {
            removed = true
        }
        return removed
    }

    private fun isPathEqualOrUnder(path: String, rootDir: String): Boolean {
        if (rootDir == "/") return true
        return path == rootDir || path.startsWith("$rootDir/")
    }

    private fun isStrictlyUnder(path: String, rootDir: String): Boolean {
        if (rootDir == "/") return path != "/" && path.startsWith("/")
        return path.startsWith("$rootDir/")
    }

    private fun isAncestorOf(candidateAncestor: String, descendant: String): Boolean {
        if (candidateAncestor == "/") return descendant != "/"
        return descendant.startsWith("$candidateAncestor/")
    }

    private fun inferCollectionType(folderName: String): String {
        val lower = folderName.lowercase(Locale.ROOT)
        val tvHints = listOf("tv", "show", "series", "anime", "drama", "剧集", "电视剧", "美剧", "日剧", "韩剧", "番剧", "动漫")
        return if (tvHints.any { lower.contains(it) }) "tvshows" else "movies"
    }

    private suspend inline fun <T> safeCall(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }

    internal enum class IncrementalScrapeAction {
        SKIP,
        AI_ONLY,
        FULL
    }

    companion object {
        private const val TAG = "WebDavRepository"

        internal fun computeScrapeSignature(
            relativePath: String,
            localHint: LocalMetadataHint?
        ): String {
            val canonical = buildString {
                append(WebDavPathUtils.normalizePath(relativePath))
                append('|')
                if (localHint != null) {
                    append(localHint.hasLocalNfo)
                    append('|')
                    append(localHint.hasLocalArtwork)
                    append('|')
                    append(localHint.needsTmdbSupplement)
                    append('|')
                    append(localHint.tmdbId ?: 0)
                    append('|')
                    append(localHint.title.orEmpty().trim())
                    append('|')
                    append(localHint.year ?: 0)
                } else {
                    append("none")
                }
            }
            return WebDavPathUtils.stableId("sig", canonical)
        }

        internal fun decideIncrementalScrapeAction(
            existing: ScrapedMetadata?,
            localHint: LocalMetadataHint?,
            currentSignature: String,
            forceRescrape: Boolean,
            aiConfigured: Boolean
        ): IncrementalScrapeAction {
            if (forceRescrape) return IncrementalScrapeAction.FULL
            if (existing == null) return IncrementalScrapeAction.FULL
            if (existing.isManualOverride) return IncrementalScrapeAction.SKIP

            return when (existing.source) {
                MetadataSource.TMDB, MetadataSource.AI_TMDB -> IncrementalScrapeAction.SKIP
                MetadataSource.LOCAL_NFO -> {
                    // 若本地 NFO 与封面仍齐全则零网络跳过；若远端删掉了本地 NFO 或封面，则自动触发补刮
                    if (localHint != null && localHint.hasLocalNfo && !localHint.needsTmdbSupplement) {
                        IncrementalScrapeAction.SKIP
                    } else if (localHint != null && localHint.hasLocalNfo && existing.tmdbAttempted && existing.scrapeSignature == currentSignature) {
                        IncrementalScrapeAction.SKIP
                    } else {
                        IncrementalScrapeAction.FULL
                    }
                }
                MetadataSource.FILENAME -> {
                    val signatureUnchanged = existing.scrapeSignature.isNotEmpty() &&
                        existing.scrapeSignature == currentSignature
                    when {
                        // 核心防烧钱护栏：该片在当前路径/本地特征下已经正式经过 AI 评估，绝不再重复请求 AI 或 TMDB
                        signatureUnchanged && existing.aiAttempted -> IncrementalScrapeAction.SKIP
                        // 已经查过 TMDB 未命中，且当前未配置 AI：绝不再重复请求 TMDB
                        signatureUnchanged && existing.tmdbAttempted && !aiConfigured -> IncrementalScrapeAction.SKIP
                        // 此前仅查过 TMDB 未命中、如今新配置了 AI：跳过 L2 TMDB 直接做一次 L3 AI 补判
                        signatureUnchanged && existing.tmdbAttempted && !existing.aiAttempted && aiConfigured ->
                            IncrementalScrapeAction.AI_ONLY
                        else -> IncrementalScrapeAction.FULL
                    }
                }
            }
        }

        internal fun shouldPersistScrapedResult(
            existing: ScrapedMetadata?,
            incoming: ScrapedMetadata,
            forceRescrape: Boolean
        ): Boolean {
            if (forceRescrape || existing == null) return true
            if (existing.isManualOverride) return false
            if (existing.source == MetadataSource.FILENAME) return true
            if (existing.source == MetadataSource.LOCAL_NFO) return true
            return existing.scrapeSignature != incoming.scrapeSignature
        }
        const val AGGREGATED_LIBRARY_ID = "__all_favorites__"
        const val AGGREGATED_LIBRARY_NAME = "全部影片"
        const val ROOT_VIDEOS_LIBRARY_ID = "/"
        const val ROOT_VIDEOS_LIBRARY_NAME = "全部视频"
        const val ROOT_WHOLE_DAV_LIBRARY_NAME = "整盘媒体库"
        const val DEFAULT_MAX_SCAN_DEPTH = 6
        const val DEFAULT_AUTO_SCAN_TTL_MS = 24L * 60L * 60L * 1000L
        const val DEFAULT_EPISODE_DETAIL_TTL_MS = 7L * 24L * 60L * 60L * 1000L
        private const val MAX_STRM_BYTES = 64L * 1024L
        private const val FAST_CONNECTIVITY_TIMEOUT_MS = 12_000L
        private const val INTERACTIVE_BROWSE_TIMEOUT_MS = 20_000L
        private const val SCAN_CONCURRENCY = 3
        private const val CHECKPOINT_DIR_INTERVAL = 40
        private const val CHECKPOINT_TIME_INTERVAL_MS = 15_000L
        private const val DEFAULT_UI_EMIT_THROTTLE_MS = 350L
        private const val SCRAPE_CHECKPOINT_INTERVAL = 25
        private const val TICKS_PER_MS = 10_000L
        private const val TICKS_PER_MINUTE = 60L * 1000L * TICKS_PER_MS
        private const val PLAYED_COMPLETION_RATIO = 0.92
        internal const val PROGRESS_PERSIST_MIN_DELTA_MS = 5_000L
    }
}
