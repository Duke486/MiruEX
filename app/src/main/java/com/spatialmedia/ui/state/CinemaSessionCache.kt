package com.spatialmedia.ui.state

import com.spatialmedia.data.webdav.WebDavResource
import com.spatialmedia.domain.EmbyFolderCrumb
import com.spatialmedia.domain.Episode
import com.spatialmedia.domain.LibraryLatestShelf
import com.spatialmedia.domain.LibraryViewMode
import com.spatialmedia.domain.MediaItem
import com.spatialmedia.domain.MediaLibrary
import com.spatialmedia.domain.MediaSortBy
import com.spatialmedia.domain.Season
import com.spatialmedia.domain.SortDirection
import java.util.Locale

/**
 * 单个 `(libraryId, viewMode, folderId, sortBy, searchQuery)` 组合的内存分页缓存快照。
 */
data class CachedLibraryPage(
    val libraryId: String,
    val items: List<MediaItem>,
    val totalCount: Int,
    val sortBy: MediaSortBy,
    val searchQuery: String,
    val loadedAtMs: Long,
    val viewMode: LibraryViewMode = LibraryViewMode.ALL,
    val folderId: String? = null,
    val sortDirection: SortDirection = SortDirection.defaultFor(sortBy)
) {
    val hasMore: Boolean
        get() = items.size < totalCount
}

/**
 * 按服务器维度隔离的会话内存缓存：
 * - 切库、切视图、切目录、切服、进退详情、开关视频均 0ms 瞬时恢复，绝不清空侧栏或重置列表滚动位置。
 * - 全部读写操作均加内置锁保护，兼容主线程 UI 读取与 IO 线程流式扫描/刮削实时写入。
 */
class ServerSessionCache(
    val serverId: String
) {
    private val lock = Any()

    var libraries: List<MediaLibrary> = emptyList()
        get() = synchronized(lock) { field }
        set(value) = synchronized(lock) { field = value }

    var continueWatching: List<MediaItem> = emptyList()
        get() = synchronized(lock) { field }
        set(value) = synchronized(lock) { field = value }

    var latestShelves: List<LibraryLatestShelf> = emptyList()
        get() = synchronized(lock) { field }
        set(value) = synchronized(lock) { field = value }

    var homeRandomPicks: List<MediaItem> = emptyList()
        get() = synchronized(lock) { field }
        set(value) = synchronized(lock) { field = value }

    var homeLatestMovies: List<MediaItem> = emptyList()
        get() = synchronized(lock) { field }
        set(value) = synchronized(lock) { field = value }

    var homeLatestShows: List<MediaItem> = emptyList()
        get() = synchronized(lock) { field }
        set(value) = synchronized(lock) { field = value }

    var lastDestination: AppDestination? = null
        get() = synchronized(lock) { field }
        set(value) = synchronized(lock) { field = value }

    var lastSelectedLibraryId: String? = null
        get() = synchronized(lock) { field }
        set(value) = synchronized(lock) { field = value }

    var lastLibraryViewMode: LibraryViewMode = LibraryViewMode.ALL
        get() = synchronized(lock) { field }
        set(value) = synchronized(lock) { field = value }

    var embyFolderStack: List<EmbyFolderCrumb> = emptyList()
        get() = synchronized(lock) { field }
        set(value) = synchronized(lock) { field = value }

    var lastSortBy: MediaSortBy = MediaSortBy.DATE_CREATED
        get() = synchronized(lock) { field }
        set(value) = synchronized(lock) { field = value }

    var lastSortDirection: SortDirection = SortDirection.DESCENDING
        get() = synchronized(lock) { field }
        set(value) = synchronized(lock) { field = value }

    var lastSearchQuery: String = ""
        get() = synchronized(lock) { field }
        set(value) = synchronized(lock) { field = value }

    var webDavCurrentDir: String = "/"
        get() = synchronized(lock) { field }
        set(value) = synchronized(lock) { field = value }

    var webDavLastScanEpochMs: Long = 0L
        get() = synchronized(lock) { field }
        set(value) = synchronized(lock) { field = value }

    var homeShelvesLoaded: Boolean = false
        get() = synchronized(lock) { field }
        set(value) = synchronized(lock) { field = value }

    var catalogLoadedAtMs: Long = 0L
        get() = synchronized(lock) { field }
        set(value) = synchronized(lock) { field = value }

    val itemsByLibrary: MutableMap<String, CachedLibraryPage> =
        object : LinkedHashMap<String, CachedLibraryPage>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedLibraryPage>?): Boolean =
                size > MAX_CACHED_LIBRARY_PAGES
        }
    val detailByItemId: MutableMap<String, MediaItem> =
        object : LinkedHashMap<String, MediaItem>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MediaItem>?): Boolean {
                if (size > MAX_CACHED_DETAILS) {
                    eldest?.key?.let { detailLoadedAtByItemId.remove(it) }
                    return true
                }
                return false
            }
        }
    val seasonsBySeriesId: MutableMap<String, List<Season>> = LinkedHashMap()
    val episodesBySeasonKey: MutableMap<String, List<Episode>> = LinkedHashMap()
    val episodesLoadedAtBySeason: MutableMap<Pair<String, String>, Long> = LinkedHashMap()
    val detailLoadedAtByItemId: MutableMap<String, Long> = LinkedHashMap()
    val webDavDirCache: MutableMap<String, List<WebDavResource>> =
        object : LinkedHashMap<String, List<WebDavResource>>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<WebDavResource>>?): Boolean =
                size > MAX_CACHED_WEBDAV_DIRS
        }
    val scrollPositions: MutableMap<String, ScrollAnchor> = LinkedHashMap()
    private val indexedWebDavLibraries: MutableSet<String> = HashSet()

    val hasCatalogSnapshot: Boolean
        get() = synchronized(lock) {
            catalogLoadedAtMs > 0L ||
                libraries.isNotEmpty() ||
                itemsByLibrary.isNotEmpty() ||
                webDavDirCache.isNotEmpty() ||
                latestShelves.isNotEmpty()
        }

    fun getLibraryPage(
        libraryId: String,
        sortBy: MediaSortBy,
        searchQuery: String,
        viewMode: LibraryViewMode = LibraryViewMode.ALL,
        folderId: String? = null,
        sortDirection: SortDirection = SortDirection.defaultFor(sortBy)
    ): CachedLibraryPage? = synchronized(lock) {
        itemsByLibrary[CinemaSessionCacheManager.libraryCacheKey(libraryId, sortBy, searchQuery, viewMode, folderId, sortDirection)]
    }

    fun putLibraryPage(
        libraryId: String,
        sortBy: MediaSortBy,
        searchQuery: String,
        items: List<MediaItem>,
        totalCount: Int,
        loadedAtMs: Long,
        viewMode: LibraryViewMode = LibraryViewMode.ALL,
        folderId: String? = null,
        sortDirection: SortDirection = SortDirection.defaultFor(sortBy)
    ): CachedLibraryPage = synchronized(lock) {
        val deduped = deduplicateItems(items)
        val safeTotal = maxOf(totalCount, deduped.size)
        val effectiveFolderId = if (viewMode == LibraryViewMode.FOLDERS) folderId else null
        val page = CachedLibraryPage(
            libraryId = libraryId,
            items = deduped,
            totalCount = safeTotal,
            sortBy = sortBy,
            searchQuery = searchQuery,
            loadedAtMs = loadedAtMs,
            viewMode = viewMode,
            folderId = effectiveFolderId,
            sortDirection = sortDirection
        )
        itemsByLibrary[CinemaSessionCacheManager.libraryCacheKey(libraryId, sortBy, searchQuery, viewMode, effectiveFolderId, sortDirection)] = page
        page
    }

    fun appendLibraryPage(
        libraryId: String,
        sortBy: MediaSortBy,
        searchQuery: String,
        nextItems: List<MediaItem>,
        totalCount: Int,
        loadedAtMs: Long,
        viewMode: LibraryViewMode = LibraryViewMode.ALL,
        folderId: String? = null,
        sortDirection: SortDirection = SortDirection.defaultFor(sortBy)
    ): CachedLibraryPage = synchronized(lock) {
        val effectiveFolderId = if (viewMode == LibraryViewMode.FOLDERS) folderId else null
        val key = CinemaSessionCacheManager.libraryCacheKey(libraryId, sortBy, searchQuery, viewMode, effectiveFolderId, sortDirection)
        val existing = itemsByLibrary[key]?.items.orEmpty()
        val merged = deduplicateItems(existing + nextItems)
        val safeTotal = maxOf(totalCount, merged.size)
        val page = CachedLibraryPage(
            libraryId = libraryId,
            items = merged,
            totalCount = safeTotal,
            sortBy = sortBy,
            searchQuery = searchQuery,
            loadedAtMs = loadedAtMs,
            viewMode = viewMode,
            folderId = effectiveFolderId,
            sortDirection = sortDirection
        )
        itemsByLibrary[key] = page
        page
    }

    fun clearLibraryPages(libraryId: String) = synchronized(lock) {
        val prefix = "$libraryId|"
        itemsByLibrary.keys.removeAll { it.startsWith(prefix) }
        indexedWebDavLibraries.remove(libraryId)
    }

    fun clearMediaCatalogCaches() = synchronized(lock) {
        itemsByLibrary.clear()
        detailByItemId.clear()
        detailLoadedAtByItemId.clear()
        seasonsBySeriesId.clear()
        episodesBySeasonKey.clear()
        episodesLoadedAtBySeason.clear()
        webDavDirCache.clear()
        indexedWebDavLibraries.clear()
        latestShelves = emptyList()
        homeRandomPicks = emptyList()
        homeLatestMovies = emptyList()
        homeLatestShows = emptyList()
        homeShelvesLoaded = false
        webDavLastScanEpochMs = 0L
    }

    /**
     * WebDAV 扫库或目录变动完成后，彻底失效所有受影响的列表分页、虚拟库（电影/剧集/全局搜索）、
     * 详情、剧集分季/单集以及目录浏览缓存，确保远端增删改在全站任意视图立即可见。
     */
    fun invalidateAfterWebDavCatalogChange(
        scannedLibraryId: String,
        virtualLibraryIds: Set<String>
    ) = synchronized(lock) {
        if (scannedLibraryId == com.spatialmedia.data.webdav.WebDavRepository.AGGREGATED_LIBRARY_ID) {
            itemsByLibrary.clear()
        } else {
            val normalizedScanned = com.spatialmedia.data.webdav.WebDavPathUtils.normalizePath(scannedLibraryId)
            val prefixesToClear = LinkedHashSet<String>().apply {
                add("${com.spatialmedia.data.webdav.WebDavRepository.AGGREGATED_LIBRARY_ID}|")
                add("$scannedLibraryId|")
                add("$normalizedScanned|")
                virtualLibraryIds.forEach { add("$it|") }
            }
            itemsByLibrary.keys.removeAll { key ->
                if (prefixesToClear.any { key.startsWith(it) }) {
                    true
                } else {
                    val keyLib = key.substringBefore('|')
                    keyLib.startsWith("/") && (
                        normalizedScanned == "/" ||
                            keyLib == normalizedScanned ||
                            keyLib.startsWith("$normalizedScanned/") ||
                            normalizedScanned.startsWith("$keyLib/")
                        )
                }
            }
        }
        detailByItemId.clear()
        detailLoadedAtByItemId.clear()
        seasonsBySeriesId.clear()
        episodesBySeasonKey.clear()
        episodesLoadedAtBySeason.clear()
        webDavDirCache.clear()
    }

    /**
     * Emby 手动刷新时清空列表分页与 10 分钟详情/分季/单集缓存，确保远端增删改单集立即生效，保留滚动锚点。
     */
    fun invalidateAfterEmbyRefresh() = synchronized(lock) {
        itemsByLibrary.clear()
        detailByItemId.clear()
        detailLoadedAtByItemId.clear()
        seasonsBySeriesId.clear()
        episodesBySeasonKey.clear()
        episodesLoadedAtBySeason.clear()
    }

    fun markWebDavLibraryIndexed(libraryId: String) = synchronized(lock) {
        indexedWebDavLibraries.add(libraryId)
    }

    fun isWebDavLibraryIndexed(libraryId: String): Boolean = synchronized(lock) {
        libraryId in indexedWebDavLibraries
    }

    fun getWebDavDirectory(path: String): List<WebDavResource>? = synchronized(lock) {
        webDavDirCache[path]
    }

    fun putWebDavDirectory(path: String, entries: List<WebDavResource>) = synchronized(lock) {
        webDavDirCache[path] = entries
    }

    fun getDetail(itemId: String): MediaItem? = synchronized(lock) {
        detailByItemId[itemId]
    }

    fun putDetail(item: MediaItem, loadedAtMs: Long = System.currentTimeMillis()) = synchronized(lock) {
        detailByItemId[item.id] = item
        detailLoadedAtByItemId[item.id] = loadedAtMs
    }

    fun isDetailFresh(
        itemId: String,
        ttlMs: Long = EMBY_EPISODE_CACHE_TTL_MS,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean = synchronized(lock) {
        val loadedAt = detailLoadedAtByItemId[itemId] ?: return false
        itemId in detailByItemId && (nowMs - loadedAt) in 0L until ttlMs
    }

    fun getSeasons(seriesId: String): List<Season>? = synchronized(lock) {
        seasonsBySeriesId[seriesId]
    }

    fun putSeasons(seriesId: String, seasons: List<Season>) = synchronized(lock) {
        seasonsBySeriesId[seriesId] = seasons
    }

    fun getEpisodes(seriesId: String, seasonId: String): List<Episode>? = synchronized(lock) {
        episodesBySeasonKey[CinemaSessionCacheManager.seasonCacheKey(seriesId, seasonId)]
    }

    fun putEpisodes(
        seriesId: String,
        seasonId: String,
        episodes: List<Episode>,
        loadedAtMs: Long = System.currentTimeMillis()
    ) = synchronized(lock) {
        episodesBySeasonKey[CinemaSessionCacheManager.seasonCacheKey(seriesId, seasonId)] = episodes
        episodesLoadedAtBySeason[seriesId to seasonId] = loadedAtMs
    }

    fun isEpisodesFresh(
        seriesId: String,
        seasonId: String,
        ttlMs: Long = EMBY_EPISODE_CACHE_TTL_MS,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean = synchronized(lock) {
        val key = CinemaSessionCacheManager.seasonCacheKey(seriesId, seasonId)
        val loadedAt = episodesLoadedAtBySeason[seriesId to seasonId] ?: return false
        key in episodesBySeasonKey && (nowMs - loadedAt) in 0L until ttlMs
    }

    fun invalidateSeriesEpisodes(seriesId: String) = synchronized(lock) {
        seasonsBySeriesId.remove(seriesId)
        val prefix = "$seriesId:"
        episodesBySeasonKey.keys.removeAll { it.startsWith(prefix) }
        episodesLoadedAtBySeason.keys.removeAll { it.first == seriesId }
    }

    fun saveScrollAnchor(routeKey: String, anchor: ScrollAnchor): String = synchronized(lock) {
        val fullKey = CinemaUiState.scrollPositionKey(serverId, routeKey)
        scrollPositions[fullKey] = anchor
        fullKey
    }

    fun getScrollAnchor(routeKey: String): ScrollAnchor? = synchronized(lock) {
        scrollPositions[CinemaUiState.scrollPositionKey(serverId, routeKey)]
    }

    fun snapshotScrollPositions(): Map<String, ScrollAnchor> = synchronized(lock) {
        LinkedHashMap(scrollPositions)
    }

    /**
     * 就地更新全部缓存副本中的单个影片（如刮削命中海报、TMDB 纠偏或加载详情后），不触发整库重载。
     */
    fun updateItemInPlace(updated: MediaItem) = synchronized(lock) {
        detailByItemId[updated.id] = updated
        if (continueWatching.any { it.id == updated.id }) {
            continueWatching = continueWatching.map { if (it.id == updated.id) updated else it }
        }
        if (homeRandomPicks.any { it.id == updated.id }) {
            homeRandomPicks = homeRandomPicks.map { if (it.id == updated.id) updated else it }
        }
        if (homeLatestMovies.any { it.id == updated.id }) {
            homeLatestMovies = homeLatestMovies.map { if (it.id == updated.id) updated else it }
        }
        if (homeLatestShows.any { it.id == updated.id }) {
            homeLatestShows = homeLatestShows.map { if (it.id == updated.id) updated else it }
        }
        if (latestShelves.any { shelf -> shelf.items.any { it.id == updated.id } }) {
            latestShelves = latestShelves.map { shelf ->
                if (shelf.items.any { it.id == updated.id }) {
                    shelf.copy(items = shelf.items.map { if (it.id == updated.id) updated else it })
                } else {
                    shelf
                }
            }
        }
        val keys = itemsByLibrary.keys.toList()
        for (key in keys) {
            val page = itemsByLibrary[key] ?: continue
            if (page.items.any { it.id == updated.id }) {
                itemsByLibrary[key] = page.copy(
                    items = page.items.map { if (it.id == updated.id) updated else it }
                )
            }
        }
    }

    /**
     * 关闭播放器后就地同步单条影片/单集的播放进度，彻底避免整库重载与回顶。
     */
    fun updatePlaybackProgressLocally(
        itemId: String,
        positionMs: Long,
        durationMs: Long,
        played: Boolean
    ) = synchronized(lock) {
        val posTicks = if (played) 0L else positionMs.coerceAtLeast(0L) * TICKS_PER_MS
        val runtimeTicksHint = durationMs.coerceAtLeast(0L) * TICKS_PER_MS

        fun MediaItem.withUpdatedProgress(): MediaItem {
            if (id != itemId) return this
            val resolvedRuntime = if (runtimeTicks > 0L) runtimeTicks else runtimeTicksHint
            return copy(
                runtimeTicks = resolvedRuntime,
                playbackPositionTicks = posTicks,
                played = played
            )
        }

        detailByItemId[itemId]?.let { existing ->
            detailByItemId[itemId] = existing.withUpdatedProgress()
        }

        if (continueWatching.any { it.id == itemId }) {
            continueWatching = continueWatching.map { it.withUpdatedProgress() }
        }
        if (homeRandomPicks.any { it.id == itemId }) {
            homeRandomPicks = homeRandomPicks.map { it.withUpdatedProgress() }
        }
        if (homeLatestMovies.any { it.id == itemId }) {
            homeLatestMovies = homeLatestMovies.map { it.withUpdatedProgress() }
        }
        if (homeLatestShows.any { it.id == itemId }) {
            homeLatestShows = homeLatestShows.map { it.withUpdatedProgress() }
        }

        if (latestShelves.any { shelf -> shelf.items.any { it.id == itemId } }) {
            latestShelves = latestShelves.map { shelf ->
                if (shelf.items.any { it.id == itemId }) {
                    shelf.copy(items = shelf.items.map { it.withUpdatedProgress() })
                } else {
                    shelf
                }
            }
        }

        val pageKeys = itemsByLibrary.keys.toList()
        for (key in pageKeys) {
            val page = itemsByLibrary[key] ?: continue
            if (page.items.any { it.id == itemId }) {
                itemsByLibrary[key] = page.copy(
                    items = page.items.map { it.withUpdatedProgress() }
                )
            }
        }

        val seasonKeys = episodesBySeasonKey.keys.toList()
        for (key in seasonKeys) {
            val eps = episodesBySeasonKey[key] ?: continue
            if (eps.any { it.id == itemId }) {
                episodesBySeasonKey[key] = eps.map { ep ->
                    if (ep.id != itemId) ep
                    else {
                        val resolvedRuntime = if (ep.runtimeTicks > 0L) ep.runtimeTicks else runtimeTicksHint
                        ep.copy(
                            runtimeTicks = resolvedRuntime,
                            playbackPositionTicks = posTicks,
                            played = played
                        )
                    }
                }
            }
        }
    }

    private fun deduplicateItems(items: List<MediaItem>): List<MediaItem> {
        if (items.size <= 1) return items
        val seen = LinkedHashMap<String, MediaItem>(items.size)
        for (item in items) {
            seen[item.id] = item
        }
        return seen.values.toList()
    }

    companion object {
        private const val TICKS_PER_MS = 10_000L
        const val EMBY_EPISODE_CACHE_TTL_MS = 10L * 60L * 1000L
        const val MAX_CACHED_LIBRARY_PAGES = 48
        const val MAX_CACHED_DETAILS = 160
        const val MAX_CACHED_WEBDAV_DIRS = 80
    }
}

/**
 * 多服务器会话缓存管理器，确保不同服务器、不同媒体库与不同路由的缓存与滚动锚点严格隔离。
 */
class CinemaSessionCacheManager {
    private val lock = Any()
    private val caches = LinkedHashMap<String, ServerSessionCache>()

    fun forServer(serverId: String): ServerSessionCache = synchronized(lock) {
        caches.getOrPut(serverId) { ServerSessionCache(serverId) }
    }

    fun getIfPresent(serverId: String): ServerSessionCache? = synchronized(lock) {
        caches[serverId]
    }

    fun removeServer(serverId: String) = synchronized(lock) {
        caches.remove(serverId)
    }

    fun clearAll() = synchronized(lock) {
        caches.clear()
    }

    fun allScrollPositions(): Map<String, ScrollAnchor> = synchronized(lock) {
        val merged = LinkedHashMap<String, ScrollAnchor>()
        for (cache in caches.values) {
            merged.putAll(cache.snapshotScrollPositions())
        }
        merged
    }

    companion object {
        fun libraryCacheKey(
            libraryId: String,
            sortBy: MediaSortBy,
            searchQuery: String
        ): String = libraryCacheKey(
            libraryId = libraryId,
            sortBy = sortBy,
            searchQuery = searchQuery,
            viewMode = LibraryViewMode.ALL,
            folderId = null
        )

        fun libraryCacheKey(
            libraryId: String,
            sortBy: MediaSortBy,
            searchQuery: String,
            viewMode: LibraryViewMode,
            folderId: String? = null,
            sortDirection: SortDirection = SortDirection.defaultFor(sortBy)
        ): String {
            val normalizedFolder = if (viewMode == LibraryViewMode.FOLDERS) {
                folderId?.trim().orEmpty()
            } else {
                ""
            }
            return "$libraryId|${viewMode.name}|$normalizedFolder|${sortBy.name}|${sortDirection.name}|${searchQuery.trim().lowercase(Locale.ROOT)}"
        }

        fun seasonCacheKey(seriesId: String, seasonId: String): String = "$seriesId:$seasonId"

        fun scrollKey(serverId: String?, destination: AppDestination): String =
            CinemaUiState.scrollPositionKey(serverId, destination)
    }
}
