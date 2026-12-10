package com.spatialmedia.ui.state

import com.spatialmedia.data.webdav.WebDavLocalAssetMatcher
import com.spatialmedia.data.webdav.WebDavPathUtils
import com.spatialmedia.data.webdav.WebDavRepository
import com.spatialmedia.data.webdav.WebDavResource
import com.spatialmedia.domain.Episode
import com.spatialmedia.domain.LibraryLatestShelf
import com.spatialmedia.domain.LibraryViewMode
import com.spatialmedia.domain.MediaItem
import com.spatialmedia.domain.MediaLibrary
import com.spatialmedia.domain.MediaPartItem
import com.spatialmedia.domain.MediaType
import com.spatialmedia.domain.PlaybackQueueEntry
import com.spatialmedia.domain.ServerConfig
import com.spatialmedia.domain.ServerConnectionStatus
import com.spatialmedia.domain.SourceType
import com.spatialmedia.domain.StereoLayout
import com.spatialmedia.domain.VideoProjection
import com.spatialmedia.domain.WebDavLibraryCategory
import com.spatialmedia.domain.WebDavScanPolicy
import com.spatialmedia.player.VideoProjectionDetector
import java.util.Locale
import kotlin.random.Random

/**
 * 统一播放队列纯逻辑策略（覆盖剧集、随机播放、Emby 单集/目录、WebDAV 目录直播），
 * 保持纯 Kotlin 无 Android 依赖以便全量 JVM 单测验证。
 */
object PlaybackQueuePolicy {

    fun isDirectlyPlayable(item: MediaItem): Boolean =
        !item.isFolder && item.type != MediaType.FOLDER && item.type != MediaType.SERIES

    fun formatEntrySubtitle(item: MediaItem): String {
        if (item.type == MediaType.EPISODE && item.seasonNumber != null && item.episodeNumber != null) {
            val code = "S%02dE%02d".format(Locale.US, item.seasonNumber, item.episodeNumber)
            val prefix = item.seriesName?.takeIf { it.isNotBlank() }
            return if (prefix != null) "$prefix · $code" else code
        }
        val seriesHint = item.seriesName?.takeIf { it.isNotBlank() }
        if (seriesHint != null) return seriesHint
        return item.year?.toString().orEmpty()
    }

    fun buildFromMediaParts(
        parts: List<MediaPartItem>,
        parentItem: MediaItem?,
        startPartItemId: String
    ): Pair<List<PlaybackQueueEntry>, Int> {
        val queue = parts.map { part ->
            val enrichedItem = part.item.copy(
                title = part.item.title.ifBlank {
                    parentItem?.title?.let { "$it · ${part.badgeLabel}" } ?: part.badgeLabel
                },
                primaryImageUrl = part.item.primaryImageUrl ?: parentItem?.primaryImageUrl,
                backdropImageUrl = part.item.backdropImageUrl ?: parentItem?.backdropImageUrl,
                thumbImageUrl = part.item.thumbImageUrl ?: parentItem?.thumbImageUrl,
                overview = part.item.overview.ifBlank { parentItem?.overview.orEmpty() }
            )
            val durationMin = if (enrichedItem.durationMs > 0L) {
                "${(enrichedItem.durationMs / 60_000L).coerceAtLeast(1L)}分钟"
            } else {
                ""
            }
            val subLabel = listOf(part.badgeLabel, durationMin)
                .filter { it.isNotBlank() }
                .joinToString(" · ")
            PlaybackQueueEntry(
                item = enrichedItem,
                subtitleLabel = subLabel
            )
        }
        val startIndex = queue.indexOfFirst { it.item.id == startPartItemId }
        return queue to startIndex
    }

    fun buildFromEpisodes(
        episodes: List<Episode>,
        seriesName: String?,
        backdropUrl: String?,
        startEpisodeId: String
    ): Pair<List<PlaybackQueueEntry>, Int> {
        val queue = episodes.map { ep ->
            val mediaItem = ep.toMediaItem(backdropUrl = backdropUrl, seriesName = seriesName)
            PlaybackQueueEntry(
                item = mediaItem,
                subtitleLabel = formatEntrySubtitle(mediaItem)
            )
        }
        val startIndex = queue.indexOfFirst { it.item.id == startEpisodeId }
        return queue to startIndex
    }

    fun buildFromMediaItems(
        items: List<MediaItem>,
        startItemId: String? = null
    ): Pair<List<PlaybackQueueEntry>, Int> {
        val queue = items
            .filter(::isDirectlyPlayable)
            .map { item ->
                PlaybackQueueEntry(
                    item = item,
                    subtitleLabel = formatEntrySubtitle(item)
                )
            }
        val startIndex = when {
            queue.isEmpty() -> -1
            startItemId != null -> queue.indexOfFirst { it.item.id == startItemId }
            else -> 0
        }
        return queue to startIndex
    }

    fun buildFromWebDavResources(
        entries: List<WebDavResource>,
        startResourcePath: String,
        fallbackResource: WebDavResource? = null
    ): Pair<List<PlaybackQueueEntry>, Int> {
        val targetPath = WebDavPathUtils.normalizePath(startResourcePath)
        val videos = entries
            .filter { resource ->
                !resource.isDirectory && (
                    WebDavLocalAssetMatcher.isVideoFile(resource) ||
                        WebDavPathUtils.normalizePath(resource.path) == targetPath
                    )
            }
            .sortedWith { a, b -> compareNaturalIgnoreCase(a.name, b.name) }
        val effectiveVideos = if (videos.any { WebDavPathUtils.normalizePath(it.path) == targetPath }) {
            videos
        } else if (fallbackResource != null && !fallbackResource.isDirectory) {
            (listOf(fallbackResource) + videos)
                .sortedWith { a, b -> compareNaturalIgnoreCase(a.name, b.name) }
        } else {
            videos
        }
        val queue = effectiveVideos.map { resource ->
            val normalizedPath = WebDavPathUtils.normalizePath(resource.path)
            val parentLabel = resource.parentPath
                .takeIf { it != "/" }
                ?.substringAfterLast('/')
                .orEmpty()
            val mediaItem = MediaItem(
                id = WebDavPathUtils.stableId("item", normalizedPath),
                title = resource.baseNameWithoutExtension.ifBlank { resource.name },
                type = MediaType.VIDEO,
                filePath = normalizedPath
            )
            PlaybackQueueEntry(
                item = mediaItem,
                subtitleLabel = parentLabel
            )
        }
        val startIndex = queue.indexOfFirst { it.item.filePath == targetPath }
        return queue to startIndex
    }

    internal fun compareNaturalIgnoreCase(a: String, b: String): Int {
        var ia = 0
        var ib = 0
        val lenA = a.length
        val lenB = b.length
        while (ia < lenA && ib < lenB) {
            val ca = a[ia]
            val cb = b[ib]
            if (ca.isDigit() && cb.isDigit()) {
                var endA = ia
                while (endA < lenA && a[endA].isDigit()) endA++
                var endB = ib
                while (endB < lenB && b[endB].isDigit()) endB++
                val trimA = a.substring(ia, endA).trimStart('0')
                val trimB = b.substring(ib, endB).trimStart('0')
                if (trimA.length != trimB.length) {
                    return trimA.length.compareTo(trimB.length)
                }
                val numCmp = trimA.compareTo(trimB)
                if (numCmp != 0) return numCmp
                val rawLenCmp = (endA - ia).compareTo(endB - ib)
                if (rawLenCmp != 0) return rawLenCmp
                ia = endA
                ib = endB
            } else {
                val la = ca.lowercaseChar()
                val lb = cb.lowercaseChar()
                if (la != lb) return la.compareTo(lb)
                ia++
                ib++
            }
        }
        return (lenA - ia).compareTo(lenB - ib)
    }

    fun hasPrevious(queue: List<PlaybackQueueEntry>, currentIndex: Int): Boolean =
        queue.isNotEmpty() && currentIndex in 1 until queue.size

    fun hasNext(queue: List<PlaybackQueueEntry>, currentIndex: Int): Boolean =
        queue.isNotEmpty() && currentIndex in 0 until (queue.size - 1)

    fun previousIndex(queue: List<PlaybackQueueEntry>, currentIndex: Int): Int? =
        if (hasPrevious(queue, currentIndex)) currentIndex - 1 else null

    fun nextIndex(queue: List<PlaybackQueueEntry>, currentIndex: Int): Int? =
        if (hasNext(queue, currentIndex)) currentIndex + 1 else null

    fun nextAutoPlayCandidate(
        queue: List<PlaybackQueueEntry>,
        currentIndex: Int,
        autoPlayNextEnabled: Boolean
    ): PlaybackQueueEntry? =
        if (autoPlayNextEnabled && hasNext(queue, currentIndex)) queue[currentIndex + 1] else null

    fun shuffleRemaining(
        queue: List<PlaybackQueueEntry>,
        currentIndex: Int,
        random: Random = Random.Default
    ): List<PlaybackQueueEntry> {
        if (currentIndex < 0 || currentIndex + 2 >= queue.size) return queue
        val head = queue.subList(0, currentIndex + 1)
        val tail = queue.subList(currentIndex + 1, queue.size)
        return head + tail.shuffled(random)
    }
}

/**
 * Infuse 风格 WebDAV 自动扫库判定策略（纯 Kotlin 逻辑，便于单测验证 TTL 与手动模式免重扫契约）。
 */
object WebDavScanDecisionPolicy {

    fun maxAgeMsForPolicy(policy: WebDavScanPolicy): Long = when (policy) {
        WebDavScanPolicy.MANUAL_ONLY -> -1L
        WebDavScanPolicy.SMART_INCREMENTAL -> WebDavRepository.DEFAULT_AUTO_SCAN_TTL_MS
    }

    fun shouldRunNetworkScan(
        policy: WebDavScanPolicy,
        forceRefresh: Boolean,
        userInitiatedScan: Boolean,
        alreadyIndexedInSession: Boolean,
        hasFreshPersistedIndex: Boolean
    ): Boolean {
        if (forceRefresh || userInitiatedScan) return true
        if (alreadyIndexedInSession) return false
        if (hasFreshPersistedIndex) return false
        return true
    }
}

/**
 * 服务器切换与默认/恢复路由纯逻辑策略：
 * - 确保 Emby ↔ WebDAV 切换时立即原子清空上一服务器的媒体库、路由、搜索词与详情状态，
 *   绝不出现侧栏卡死在 Emby 状态或把 Emby 媒体库泄漏到 WebDAV 的问题。
 */
object ServerSwitchStatePolicy {

    fun resolveDefaultDestination(
        serverType: SourceType,
        libraries: List<MediaLibrary>
    ): Pair<AppDestination, String?> = when (serverType) {
        SourceType.EMBY -> AppDestination.Home to libraries.firstOrNull()?.id
        SourceType.WEBDAV -> {
            if (libraries.isEmpty()) {
                AppDestination.WebDavFiles to null
            } else {
                val aggregated = libraries.firstOrNull { it.id == WebDavRepository.AGGREGATED_LIBRARY_ID }?.id
                    ?: libraries.first().id
                AppDestination.Home to aggregated
            }
        }
    }

    fun resolveRestoredDestination(
        serverType: SourceType,
        libraries: List<MediaLibrary>,
        cachedDestination: AppDestination?,
        cachedSelectedLibraryId: String?
    ): Pair<AppDestination, String?> {
        if (cachedDestination == null) {
            return resolveDefaultDestination(serverType, libraries)
        }
        return when (serverType) {
            SourceType.EMBY -> when (cachedDestination) {
                AppDestination.Home -> AppDestination.Home to (
                    cachedSelectedLibraryId?.takeIf { id -> libraries.any { it.id == id } }
                        ?: libraries.firstOrNull()?.id
                )
                AppDestination.Movies -> AppDestination.Movies to CinemaViewModel.VIRTUAL_MOVIES_LIBRARY_ID
                AppDestination.Shows -> AppDestination.Shows to CinemaViewModel.VIRTUAL_SHOWS_LIBRARY_ID
                is AppDestination.Library -> {
                    if (libraries.any { it.id == cachedDestination.libraryId }) {
                        cachedDestination to cachedDestination.libraryId
                    } else {
                        resolveDefaultDestination(serverType, libraries)
                    }
                }
                AppDestination.WebDavFiles -> resolveDefaultDestination(serverType, libraries)
            }
            SourceType.WEBDAV -> when (cachedDestination) {
                AppDestination.WebDavFiles -> {
                    val keptLib = cachedSelectedLibraryId?.takeIf { id -> libraries.any { it.id == id } }
                        ?: libraries.firstOrNull()?.id
                    AppDestination.WebDavFiles to keptLib
                }
                AppDestination.Home -> {
                    if (libraries.isEmpty()) {
                        AppDestination.WebDavFiles to null
                    } else {
                        val aggregated = libraries.firstOrNull { it.id == WebDavRepository.AGGREGATED_LIBRARY_ID }?.id
                            ?: libraries.first().id
                        AppDestination.Home to aggregated
                    }
                }
                AppDestination.Movies -> {
                    if (libraries.isEmpty()) AppDestination.WebDavFiles to null
                    else AppDestination.Movies to CinemaViewModel.VIRTUAL_MOVIES_LIBRARY_ID
                }
                AppDestination.Shows -> {
                    if (libraries.isEmpty()) AppDestination.WebDavFiles to null
                    else AppDestination.Shows to CinemaViewModel.VIRTUAL_SHOWS_LIBRARY_ID
                }
                is AppDestination.Library -> {
                    if (libraries.any { it.id == cachedDestination.libraryId }) {
                        cachedDestination to cachedDestination.libraryId
                    } else {
                        resolveDefaultDestination(serverType, libraries)
                    }
                }
            }
        }
    }

    fun buildColdSwitchState(
        current: CinemaUiState,
        allServers: List<ServerConfig>,
        targetServer: ServerConfig,
        preloadedLibraries: List<MediaLibrary> = emptyList(),
        preloadedContinueWatching: List<MediaItem> = emptyList(),
        preloadedLatestShelves: List<LibraryLatestShelf> = emptyList(),
        preloadedHomeRandomPicks: List<MediaItem> = emptyList(),
        preloadedHomeLatestMovies: List<MediaItem> = emptyList(),
        preloadedHomeLatestShows: List<MediaItem> = emptyList(),
        preloadedWebDavLastScanMs: Long = 0L,
        isTestingServer: Boolean = false,
        statusMessage: String? = null,
        serverConnectionStatus: ServerConnectionStatus = ServerConnectionStatus.CONNECTING,
        serverConnectionError: String? = null,
        isHomeShelvesLoading: Boolean = false
    ): CinemaUiState {
        val (targetDest, targetLibId) = resolveDefaultDestination(targetServer.type, preloadedLibraries)
        val isWebDavFiles = targetDest == AppDestination.WebDavFiles
        val effectiveLatestShelves = if (targetServer.type == SourceType.EMBY) preloadedLatestShelves else emptyList()
        val effectiveHomeMovies = if (targetServer.type == SourceType.WEBDAV) preloadedHomeLatestMovies else emptyList()
        val effectiveHomeShows = if (targetServer.type == SourceType.WEBDAV) preloadedHomeLatestShows else emptyList()
        val hasPreloadedHomeContent = preloadedContinueWatching.isNotEmpty() ||
            preloadedHomeRandomPicks.isNotEmpty() ||
            effectiveHomeMovies.isNotEmpty() ||
            effectiveHomeShows.isNotEmpty() ||
            effectiveLatestShelves.any { it.items.isNotEmpty() }
        val shouldShowLoading = if (hasPreloadedHomeContent) {
            false
        } else {
            when (targetServer.type) {
                SourceType.EMBY -> true
                SourceType.WEBDAV -> targetLibId != null
            }
        }
        return current.copy(
            servers = allServers,
            activeServer = targetServer,
            serverConnectionStatus = serverConnectionStatus,
            serverConnectionError = serverConnectionError,
            libraries = preloadedLibraries,
            destination = targetDest,
            selectedLibraryId = targetLibId,
            libraryViewMode = LibraryViewMode.ALL,
            embyFolderStack = emptyList(),
            latestShelves = effectiveLatestShelves,
            homeRandomPicks = preloadedHomeRandomPicks,
            homeLatestMovies = effectiveHomeMovies,
            homeLatestShows = effectiveHomeShows,
            continueWatching = preloadedContinueWatching,
            items = emptyList(),
            totalItemsCount = 0,
            hasMoreItems = false,
            searchQuery = "",
            showWebDavBrowser = isWebDavFiles,
            webDavCurrentDir = "/",
            webDavDirEntries = emptyList(),
            webDavDirLoading = isWebDavFiles,
            webDavDirError = null,
            webDavLastScanEpochMs = preloadedWebDavLastScanMs,
            webDavCategoryFilter = WebDavLibraryCategory.ALL,
            webDavGenreFilter = null,
            webDavEntryPreviews = emptyMap(),
            selectedItem = null,
            detailParts = emptyList(),
            detailCollections = emptyList(),
            detailSimilarItems = emptyList(),
            activeCollection = null,
            collectionItems = emptyList(),
            isCollectionLoading = false,
            detailBackDepth = 0,
            seasons = emptyList(),
            selectedSeasonId = null,
            episodes = emptyList(),
            focusedEpisodeId = null,
            isLoading = shouldShowLoading,
            isHomeShelvesLoading = if (hasPreloadedHomeContent) false else isHomeShelvesLoading,
            isLoadingMore = false,
            isDetailLoading = false,
            isTestingServer = isTestingServer,
            serverFormIsError = false,
            serverFormNotice = null,
            scrapeProgress = null,
            scrapeActivityLog = emptyList(),
            showScrapeDetailSheet = false,
            activeTaskBanner = null,
            showSettings = false,
            statusMessage = statusMessage
        )
    }
}

/**
 * WebDAV 固定捷径（仅直达浏览，绝不入库、绝不参与扫描与刮削）纯逻辑策略。
 */
object WebDavPinnedShortcutPolicy {

    fun normalizePinnedDirs(dirs: List<String>): List<String> = dirs
        .map(WebDavPathUtils::normalizePath)
        .filter { it != "/" }
        .distinct()

    fun togglePinnedDir(
        existing: List<String>,
        dirPath: String
    ): Pair<List<String>, Boolean> {
        val normalizedList = normalizePinnedDirs(existing)
        val normalizedTarget = WebDavPathUtils.normalizePath(dirPath)
        if (normalizedTarget == "/") {
            return normalizedList to false
        }
        return if (normalizedTarget in normalizedList) {
            normalizedList.filterNot { it == normalizedTarget } to false
        } else {
            (normalizedList + normalizedTarget) to true
        }
    }

    /**
     * 当处于 WebDAV 文件浏览页时，计算当前路径对应的最具体固定捷径（确保嵌套捷径严格单选高亮）。
     */
    fun resolveActivePinnedDir(
        destination: AppDestination,
        currentWebDavDir: String,
        pinnedDirs: List<String>
    ): String? {
        if (destination !is AppDestination.WebDavFiles) return null
        val current = WebDavPathUtils.normalizePath(currentWebDavDir)
        return normalizePinnedDirs(pinnedDirs)
            .filter { pin -> current == pin || current.startsWith("$pin/") }
            .maxByOrNull { it.length }
    }

    /**
     * 为每个固定捷径生成清晰展示名称；当多个不同父路径下存在同名子目录时自动附带父目录名消歧。
     */
    fun formatShortcutLabels(pinnedDirs: List<String>): Map<String, String> {
        val normalized = normalizePinnedDirs(pinnedDirs)
        val baseNames = normalized.associateWith { path ->
            path.trimEnd('/').substringAfterLast('/').ifBlank { path }
        }
        val counts = baseNames.values.groupingBy { it }.eachCount()
        return normalized.associateWith { path ->
            val leaf = baseNames[path].orEmpty()
            if ((counts[leaf] ?: 0) > 1) {
                val parent = path.trimEnd('/').substringBeforeLast('/', "").substringAfterLast('/')
                if (parent.isNotBlank()) "$leaf ($parent)" else path
            } else {
                leaf
            }
        }
    }

    /**
     * 从左侧栏点击「文件目录」时的目标路径：
     * 若当前正处于某个固定捷径目录内，点击「文件目录」直接回到根目录 "/" 并切回「文件目录」高亮；
     * 否则保留当前/上次浏览路径。
     */
    fun resolveNavFileBrowserTargetPath(
        currentDestination: AppDestination,
        currentWebDavDir: String,
        pinnedDirs: List<String>
    ): String {
        val activePin = resolveActivePinnedDir(currentDestination, currentWebDavDir, pinnedDirs)
        if (activePin != null) {
            return "/"
        }
        return WebDavPathUtils.normalizePath(currentWebDavDir.ifBlank { "/" })
    }
}

/**
 * Infuse 8 风格 WebDAV 媒体库本地零延迟分类、3D/VR 识别与类型标签筛选策略（纯 Kotlin 便于 JVM 单测）。
 */
object WebDavLibraryFilterPolicy {

    fun isVrOr3D(item: MediaItem): Boolean {
        val detected = VideoProjectionDetector.detect(item.filePath ?: item.title)
        return detected.projection == VideoProjection.VR180 ||
            detected.projection == VideoProjection.VR360 ||
            detected.stereoLayout != StereoLayout.MONO
    }

    fun matchesCategory(item: MediaItem, category: WebDavLibraryCategory): Boolean = when (category) {
        WebDavLibraryCategory.ALL -> true
        WebDavLibraryCategory.MOVIES -> item.type == MediaType.MOVIE || item.type == MediaType.VIDEO
        WebDavLibraryCategory.SERIES -> item.type == MediaType.SERIES
        WebDavLibraryCategory.VR_3D -> isVrOr3D(item)
        WebDavLibraryCategory.UNWATCHED -> !item.played
        WebDavLibraryCategory.WATCHED -> item.played
    }

    fun filterItems(
        items: List<MediaItem>,
        category: WebDavLibraryCategory,
        genre: String?
    ): List<MediaItem> {
        val cleanGenre = genre?.trim()?.takeIf { it.isNotEmpty() }
        if (category == WebDavLibraryCategory.ALL && cleanGenre == null) return items
        return items.filter { item ->
            matchesCategory(item, category) && (
                cleanGenre == null ||
                    item.genres.any { it.equals(cleanGenre, ignoreCase = true) }
                )
        }
    }

    fun computeCategoryCounts(items: List<MediaItem>): Map<WebDavLibraryCategory, Int> {
        var movies = 0
        var series = 0
        var vr3d = 0
        var unwatched = 0
        var watched = 0
        for (item in items) {
            if (item.type == MediaType.MOVIE || item.type == MediaType.VIDEO) movies++
            if (item.type == MediaType.SERIES) series++
            if (isVrOr3D(item)) vr3d++
            if (item.played) watched++ else unwatched++
        }
        return mapOf(
            WebDavLibraryCategory.ALL to items.size,
            WebDavLibraryCategory.MOVIES to movies,
            WebDavLibraryCategory.SERIES to series,
            WebDavLibraryCategory.VR_3D to vr3d,
            WebDavLibraryCategory.UNWATCHED to unwatched,
            WebDavLibraryCategory.WATCHED to watched
        )
    }

    fun extractTopGenres(items: List<MediaItem>, maxGenres: Int = 10): List<String> {
        if (items.isEmpty() || maxGenres <= 0) return emptyList()
        val freq = LinkedHashMap<String, Int>()
        for (item in items) {
            for (raw in item.genres) {
                val g = raw.trim()
                if (g.isNotEmpty()) {
                    freq[g] = (freq[g] ?: 0) + 1
                }
            }
        }
        return freq.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(maxGenres)
            .map { it.key }
    }
}

data class WebDavScanScopeOption(
    val libraryId: String,
    val label: String
)

/**
 * 纯 Kotlin 设置页 WebDAV 目标服务器与扫库范围选择策略（可直接 JVM 单测）：
 * - 在多 WebDAV 或当前浏览 Emby 时，允许用户自由选择任意已保存 WebDAV 执行增量/全量扫描、刮削或整盘入库；
 * - 为所选 WebDAV 构造清晰的扫库范围胶囊列表（全部已入库 + 整盘 / 各已收藏目录）。
 */
object WebDavSettingsTargetPolicy {

    fun listWebDavServers(servers: List<ServerConfig>): List<ServerConfig> =
        servers.filter { it.type == SourceType.WEBDAV }

    fun resolveSelectedServerId(
        servers: List<ServerConfig>,
        activeServer: ServerConfig?,
        currentSelectionId: String?
    ): String? {
        val davServers = listWebDavServers(servers)
        if (davServers.isEmpty()) return null
        if (!currentSelectionId.isNullOrBlank() && davServers.any { it.id == currentSelectionId }) {
            return currentSelectionId
        }
        if (activeServer != null && activeServer.type == SourceType.WEBDAV &&
            davServers.any { it.id == activeServer.id }
        ) {
            return activeServer.id
        }
        return davServers.first().id
    }

    fun isWholeDavLibraryEnabled(server: ServerConfig?): Boolean =
        server != null && server.favoriteDirs.any {
            WebDavPathUtils.normalizePath(it) == WebDavRepository.ROOT_VIDEOS_LIBRARY_ID
        }

    fun buildScanScopeOptions(server: ServerConfig?): List<WebDavScanScopeOption> {
        if (server == null) return emptyList()
        val normalizedFavs = server.favoriteDirs
            .map(WebDavPathUtils::normalizePath)
            .distinct()
        if (normalizedFavs.isEmpty()) return emptyList()

        val result = mutableListOf<WebDavScanScopeOption>()
        if (normalizedFavs.size > 1) {
            result += WebDavScanScopeOption(
                libraryId = WebDavRepository.AGGREGATED_LIBRARY_ID,
                label = "全部已入库（${normalizedFavs.size}）"
            )
        }
        for (fav in normalizedFavs) {
            val label = if (fav == WebDavRepository.ROOT_VIDEOS_LIBRARY_ID) {
                "整盘媒体库 (/)"
            } else {
                fav.substringAfterLast('/').ifBlank { fav }
            }
            result += WebDavScanScopeOption(libraryId = fav, label = label)
        }
        return result
    }

    fun resolveSelectedScopeId(
        options: List<WebDavScanScopeOption>,
        currentScopeId: String?
    ): String? {
        if (options.isEmpty()) return null
        if (!currentScopeId.isNullOrBlank() && options.any { it.libraryId == currentScopeId }) {
            return currentScopeId
        }
        return options.first().libraryId
    }
}
