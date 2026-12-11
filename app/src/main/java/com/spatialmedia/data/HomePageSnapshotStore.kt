package com.spatialmedia.data

import com.spatialmedia.data.webdav.WebDavPathUtils
import com.spatialmedia.data.webdav.WebDavRepository
import com.spatialmedia.domain.LibraryLatestShelf
import com.spatialmedia.domain.MediaItem
import com.spatialmedia.domain.MediaLibrary
import com.spatialmedia.domain.ServerConfig
import com.spatialmedia.domain.SourceType
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * 轻量级持久化首页快照模型（每服务器约 25–60 KB，冷启动 `< 5ms` 直读上屏）：
 * - 仅保存首页可见的媒体库导航与书架条目，严禁冷启动为了渲染首页去全量解析/重建整个媒体库；
 * - Emby 严格不保存/不加载 `homeLatestMovies` / `homeLatestShows`（已按媒体库分栏）；
 * - Zero-Leak 零泄露：落盘前剥离全部 `api_key`/Token/凭据与冗余 `mediaSources`，且隐私锁定服务器绝不落盘。
 */
@Serializable
data class HomePageSnapshot(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val serverId: String,
    val serverType: SourceType,
    val serverBaseUrl: String,
    val savedAtEpochMs: Long = 0L,
    val libraries: List<MediaLibrary> = emptyList(),
    val continueWatching: List<MediaItem> = emptyList(),
    val homeRandomPicks: List<MediaItem> = emptyList(),
    val homeLatestMovies: List<MediaItem> = emptyList(),
    val homeLatestShows: List<MediaItem> = emptyList(),
    val latestShelves: List<LibraryLatestShelf> = emptyList(),
    val webDavLastScanEpochMs: Long = 0L
) {
    val hasHomeContent: Boolean
        get() = continueWatching.isNotEmpty() ||
            homeRandomPicks.isNotEmpty() ||
            (serverType == SourceType.WEBDAV && (homeLatestMovies.isNotEmpty() || homeLatestShows.isNotEmpty())) ||
            (serverType == SourceType.EMBY && latestShelves.any { it.items.isNotEmpty() })

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

/**
 * 按服务器独立维护轻量首页退出快照的原子磁盘缓存：
 * - 写盘原子替换（`.tmp` → rename），防止强杀进程损坏 JSON；
 * - Emby 读取时仅对同源图片 URL 内存回填 `api_key`，与 `EmbyApiClient` URL 逐字一致，0ms 命中 Coil 256MB 本地海报缓存；
 * - 上锁隐私服务器调用 [load] 或 [save] 时会立即清理磁盘文件并拒绝落盘。
 */
class HomePageSnapshotStore(
    private val filesDir: File,
    private val persistAsync: Boolean = true,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val lock = Any()
    private val cacheDir = File(filesDir, SNAPSHOT_DIR_NAME)
    private var nextMutationSeq: Long = 0L
    private val latestMutationSeq = HashMap<String, Long>()
    private val deletedSeq = HashMap<String, Long>()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        prettyPrint = false
    }
    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "home-snapshot-io").apply {
            isDaemon = true
        }
    }

    fun load(server: ServerConfig): HomePageSnapshot? {
        if (server.id.isBlank()) return null
        if (server.isLocked) {
            delete(server.id)
            return null
        }
        val file = snapshotFileFor(server.id)
        val raw = synchronized(lock) {
            val latestSeq = latestMutationSeq[server.id]
            if (latestSeq != null && deletedSeq[server.id] == latestSeq) {
                return null
            }
            if (!file.isFile) return null
            val fileLength = file.length()
            if (fileLength <= 0L || fileLength > MAX_SNAPSHOT_FILE_BYTES) return null
            runCatching {
                json.decodeFromString<HomePageSnapshot>(file.readText(StandardCharsets.UTF_8))
            }.getOrNull()
        } ?: return null

        if (raw.schemaVersion != HomePageSnapshot.CURRENT_SCHEMA_VERSION) return null
        if (raw.serverId != server.id || raw.serverType != server.type) return null

        val expectedBase = sanitizeBaseUrl(server.baseUrl)
        if (expectedBase.isBlank() || !raw.serverBaseUrl.equals(expectedBase, ignoreCase = true)) {
            return null
        }

        val serverOrigin = server.baseUrl.trim().toHttpUrlOrNull()
        val rehydratedLibraries = when (server.type) {
            SourceType.WEBDAV -> reconcileWebDavLibraries(server, raw.libraries)
            SourceType.EMBY -> raw.libraries.map { lib ->
                lib.copy(imageUrl = rehydrateEmbyImageUrl(lib.imageUrl, server, serverOrigin))
            }
        }
        if (server.type == SourceType.WEBDAV && rehydratedLibraries.isEmpty()) {
            return null
        }

        return when (server.type) {
            SourceType.EMBY -> raw.copy(
                libraries = rehydratedLibraries,
                continueWatching = raw.continueWatching.map { rehydrateItem(it, server, serverOrigin) },
                homeRandomPicks = raw.homeRandomPicks.map { rehydrateItem(it, server, serverOrigin) },
                homeLatestMovies = emptyList(),
                homeLatestShows = emptyList(),
                latestShelves = raw.latestShelves.mapNotNull { shelf ->
                    val items = shelf.items.map { rehydrateItem(it, server, serverOrigin) }
                    if (items.isEmpty()) {
                        null
                    } else {
                        LibraryLatestShelf(
                            library = shelf.library.copy(
                                imageUrl = rehydrateEmbyImageUrl(shelf.library.imageUrl, server, serverOrigin)
                            ),
                            items = items
                        )
                    }
                }
            )

            SourceType.WEBDAV -> raw.copy(
                libraries = rehydratedLibraries,
                latestShelves = emptyList()
            )
        }
    }

    fun save(
        server: ServerConfig,
        libraries: List<MediaLibrary>,
        continueWatching: List<MediaItem>,
        homeRandomPicks: List<MediaItem>,
        homeLatestMovies: List<MediaItem>,
        homeLatestShows: List<MediaItem>,
        latestShelves: List<LibraryLatestShelf>,
        webDavLastScanEpochMs: Long = 0L,
        blocking: Boolean = false
    ) {
        if (server.id.isBlank()) return
        if (server.isLocked) {
            delete(server.id)
            return
        }
        val rawBaseUrl = server.baseUrl.trim()
        if (rawBaseUrl.trimEnd('/').isEmpty()) return

        val isEmby = server.type == SourceType.EMBY
        val librariesCopy = libraries.toList()
        val continueWatchingCopy = continueWatching.take(MAX_SHELF_ITEMS)
        val homeRandomPicksCopy = homeRandomPicks.take(MAX_SHELF_ITEMS)
        val homeLatestMoviesCopy = if (isEmby) emptyList() else homeLatestMovies.take(MAX_SHELF_ITEMS)
        val homeLatestShowsCopy = if (isEmby) emptyList() else homeLatestShows.take(MAX_SHELF_ITEMS)
        val latestShelvesCopy = if (isEmby) {
            latestShelves.take(MAX_EMBY_SHELVES).mapNotNull { shelf ->
                val items = shelf.items.take(MAX_SHELF_ITEMS)
                if (items.isEmpty()) null else LibraryLatestShelf(library = shelf.library, items = items)
            }
        } else {
            emptyList()
        }

        val hasHomeContent = continueWatchingCopy.isNotEmpty() ||
            homeRandomPicksCopy.isNotEmpty() ||
            (!isEmby && (homeLatestMoviesCopy.isNotEmpty() || homeLatestShowsCopy.isNotEmpty())) ||
            (isEmby && latestShelvesCopy.isNotEmpty())
        if (librariesCopy.isEmpty() && !hasHomeContent) {
            delete(server.id)
            return
        }

        val serverId = server.id
        val serverType = server.type
        val savedAtEpochMs = clock()
        val safeWebDavLastScanEpochMs = if (isEmby) 0L else webDavLastScanEpochMs.coerceAtLeast(0L)

        val expectedSeq = synchronized(lock) {
            recordMutationLocked(serverId, isDelete = false)
        }
        val writeAction = Runnable {
            // 若已有更新的写入/删除覆盖了本次序号，直接跳过 URL 清洗与 JSON 序列化
            val stillLatest = synchronized(lock) {
                latestMutationSeq[serverId] == expectedSeq
            }
            if (!stillLatest) return@Runnable

            val base = sanitizeBaseUrl(rawBaseUrl)
            if (base.isBlank()) return@Runnable

            val sanitizedSnapshot = HomePageSnapshot(
                schemaVersion = HomePageSnapshot.CURRENT_SCHEMA_VERSION,
                serverId = serverId,
                serverType = serverType,
                serverBaseUrl = base,
                savedAtEpochMs = savedAtEpochMs,
                libraries = librariesCopy.map(::sanitizeLibraryForDisk),
                continueWatching = continueWatchingCopy.map(::sanitizeItemForDisk),
                homeRandomPicks = homeRandomPicksCopy.map(::sanitizeItemForDisk),
                homeLatestMovies = if (isEmby) emptyList() else homeLatestMoviesCopy.map(::sanitizeItemForDisk),
                homeLatestShows = if (isEmby) emptyList() else homeLatestShowsCopy.map(::sanitizeItemForDisk),
                latestShelves = if (isEmby) {
                    latestShelvesCopy.map { shelf ->
                        LibraryLatestShelf(
                            library = sanitizeLibraryForDisk(shelf.library),
                            items = shelf.items.map(::sanitizeItemForDisk)
                        )
                    }
                } else {
                    emptyList()
                },
                webDavLastScanEpochMs = safeWebDavLastScanEpochMs
            )
            val payload = runCatching { json.encodeToString(sanitizedSnapshot) }.getOrNull() ?: return@Runnable
            writeAtomicallyLocked(serverId, payload, expectedSeq)
        }
        if (blocking || !persistAsync) {
            writeAction.run()
        } else if (!ioExecutor.isShutdown) {
            runCatching { ioExecutor.execute(writeAction) }
        }
    }

    fun delete(serverId: String) {
        if (serverId.isBlank()) return
        val expectedSeq = synchronized(lock) {
            recordMutationLocked(serverId, isDelete = true)
        }
        val action = Runnable {
            deleteLocked(serverId, expectedSeq)
        }
        if (!persistAsync) {
            action.run()
        } else if (!ioExecutor.isShutdown) {
            runCatching { ioExecutor.execute(action) }
                .onFailure {
                    // 异步执行器已被拒绝或关闭时避免回退到主线程同步 I/O；
                    // recordMutationLocked 已标记删除态，本会话内 load() 会立即返回 null。
                    runCatching {
                        android.util.Log.w(TAG, "Skip async snapshot delete because executor rejected task")
                    }
                }
        }
    }

    fun flushPendingWrites() {
        if (!persistAsync || ioExecutor.isShutdown) return
        runCatching {
            ioExecutor.submit { }.get()
        }
    }

    fun close() {
        flushPendingWrites()
        ioExecutor.shutdown()
    }

    private fun recordMutationLocked(serverId: String, isDelete: Boolean): Long {
        val seq = ++nextMutationSeq
        latestMutationSeq[serverId] = seq
        if (isDelete) {
            deletedSeq[serverId] = seq
        } else {
            deletedSeq.remove(serverId)
        }
        return seq
    }

    private fun deleteLocked(serverId: String, expectedSeq: Long) {
        synchronized(lock) {
            if (latestMutationSeq[serverId] != expectedSeq) {
                return
            }
            val target = snapshotFileFor(serverId)
            val tmp = File(target.parentFile, "${target.name}.tmp")
            runCatching { if (target.exists()) target.delete() }
            runCatching { if (tmp.exists()) tmp.delete() }
        }
    }

    private fun writeAtomicallyLocked(
        serverId: String,
        payload: String,
        expectedSeq: Long
    ) {
        synchronized(lock) {
            if (latestMutationSeq[serverId] != expectedSeq) {
                return
            }
            val target = snapshotFileFor(serverId)
            val tmp = File(cacheDir, "${target.name}.tmp")
            runCatching {
                if (!cacheDir.exists()) {
                    cacheDir.mkdirs()
                }
                tmp.writeText(payload, StandardCharsets.UTF_8)
                // 优先直接原子 rename 替换目标文件（不预先删除 target，防止强杀丢失快照）
                if (!tmp.renameTo(target)) {
                    val moved = runCatching {
                        Files.move(
                            tmp.toPath(),
                            target.toPath(),
                            StandardCopyOption.REPLACE_EXISTING
                        )
                        true
                    }.getOrDefault(false)
                    if (!moved) {
                        if (target.exists()) {
                            target.delete()
                        }
                        if (!tmp.renameTo(target)) {
                            target.writeText(payload, StandardCharsets.UTF_8)
                        }
                    }
                }
            }
            if (tmp.exists()) {
                runCatching { tmp.delete() }
            }
        }
    }

    private fun snapshotFileFor(serverId: String): File {
        val digest = SHA256_DIGEST.get()!!.apply { reset() }
            .digest(serverId.trim().toByteArray(StandardCharsets.UTF_8))
        val chars = CharArray(digest.size * 2)
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            chars[i * 2] = HEX_CHARS[v ushr 4]
            chars[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return File(cacheDir, "${String(chars)}.json")
    }

    private fun reconcileWebDavLibraries(
        server: ServerConfig,
        cachedLibraries: List<MediaLibrary>
    ): List<MediaLibrary> {
        val favs = server.favoriteDirs
            .map(WebDavPathUtils::normalizePath)
            .distinct()
        if (favs.isEmpty()) return emptyList()

        val cachedById = cachedLibraries.associateBy { it.id }
        val result = ArrayList<MediaLibrary>(favs.size + 1)
        result += cachedById[WebDavRepository.AGGREGATED_LIBRARY_ID]
            ?: MediaLibrary(
                id = WebDavRepository.AGGREGATED_LIBRARY_ID,
                name = WebDavRepository.AGGREGATED_LIBRARY_NAME,
                collectionType = "all",
                imageUrl = null
            )
        for (dir in favs) {
            val existing = cachedById[dir]
            if (existing != null) {
                result += existing
            } else {
                val label = if (dir == "/") "根目录" else dir.trimEnd('/').substringAfterLast('/')
                result += MediaLibrary(
                    id = dir,
                    name = label.ifBlank { dir },
                    collectionType = "folders",
                    imageUrl = null
                )
            }
        }
        return result
    }

    private fun sanitizeLibraryForDisk(library: MediaLibrary): MediaLibrary = library.copy(
        imageUrl = sanitizeUrlForDisk(library.imageUrl)
    )

    private fun sanitizeItemForDisk(item: MediaItem): MediaItem = item.copy(
        overview = if (item.overview.length > MAX_OVERVIEW_CHARS) {
            item.overview.take(MAX_OVERVIEW_CHARS)
        } else {
            item.overview
        },
        primaryImageUrl = sanitizeUrlForDisk(item.primaryImageUrl),
        thumbImageUrl = sanitizeUrlForDisk(item.thumbImageUrl),
        backdropImageUrl = sanitizeUrlForDisk(item.backdropImageUrl),
        mediaSources = emptyList()
    )

    private fun rehydrateItem(
        item: MediaItem,
        server: ServerConfig,
        serverOrigin: HttpUrl?
    ): MediaItem = item.copy(
        primaryImageUrl = rehydrateEmbyImageUrl(item.primaryImageUrl, server, serverOrigin),
        thumbImageUrl = rehydrateEmbyImageUrl(item.thumbImageUrl, server, serverOrigin),
        backdropImageUrl = rehydrateEmbyImageUrl(item.backdropImageUrl, server, serverOrigin)
    )

    companion object {
        private const val TAG = "HomePageSnapshotStore"
        private const val SNAPSHOT_DIR_NAME = "home_page_snapshots"
        private const val MAX_SHELF_ITEMS = 16
        private const val MAX_EMBY_SHELVES = 24
        private const val MAX_OVERVIEW_CHARS = 240
        internal const val MAX_SNAPSHOT_FILE_BYTES = 16L * 1024L * 1024L

        private val SHA256_DIGEST: ThreadLocal<MessageDigest> =
            ThreadLocal.withInitial { MessageDigest.getInstance("SHA-256") }

        private val HEX_CHARS: CharArray = charArrayOf(
            '0', '1', '2', '3', '4', '5', '6', '7',
            '8', '9', 'a', 'b', 'c', 'd', 'e', 'f'
        )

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
        private val URL_CREDS_REGEX = Regex("""(?i)\b(https?|davs?)://[^/\s?#]+@""")

        internal fun sanitizeBaseUrl(rawBaseUrl: String): String {
            val trimmed = rawBaseUrl.trim().trimEnd('/')
            if (trimmed.isEmpty()) return ""
            val parsed = trimmed.toHttpUrlOrNull()
            if (parsed != null) {
                return parsed.newBuilder()
                    .username("")
                    .password("")
                    .query(null)
                    .fragment(null)
                    .build()
                    .toString()
                    .trimEnd('/')
            }
            return URL_CREDS_REGEX.replace(trimmed) { "${it.groupValues[1]}://" }
                .substringBefore('?')
                .substringBefore('#')
                .trimEnd('/')
        }

        internal fun sanitizeUrlForDisk(rawUrl: String?): String? {
            val trimmed = rawUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val parsed = trimmed.toHttpUrlOrNull()
            if (parsed != null) {
                val builder = parsed.newBuilder()
                    .username("")
                    .password("")
                for (name in parsed.queryParameterNames) {
                    if (name.trim().lowercase(Locale.ROOT) in SENSITIVE_QUERY_KEYS) {
                        builder.removeAllQueryParameters(name)
                    }
                }
                return builder.build().toString()
            }
            val withoutCreds = URL_CREDS_REGEX.replace(trimmed) { "${it.groupValues[1]}://" }
            val qIdx = withoutCreds.indexOf('?')
            if (qIdx < 0) return withoutCreds
            val prefix = withoutCreds.substring(0, qIdx)
            val rest = withoutCreds.substring(qIdx + 1)
            val fragIdx = rest.indexOf('#')
            val query = if (fragIdx >= 0) rest.substring(0, fragIdx) else rest
            val fragment = if (fragIdx >= 0) rest.substring(fragIdx) else ""
            val kept = query.split('&').filter { part ->
                val key = part.substringBefore('=').trim().lowercase(Locale.ROOT)
                key.isNotEmpty() && key !in SENSITIVE_QUERY_KEYS
            }
            return if (kept.isEmpty()) {
                "$prefix$fragment"
            } else {
                "$prefix?${kept.joinToString("&")}$fragment"
            }
        }

        internal fun rehydrateEmbyImageUrl(
            sanitizedUrl: String?,
            server: ServerConfig,
            serverOrigin: HttpUrl? = server.baseUrl.trim().toHttpUrlOrNull()
        ): String? {
            val trimmed = sanitizedUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            if (server.type != SourceType.EMBY || server.accessToken.isBlank() || serverOrigin == null) {
                return trimmed
            }
            val parsed = trimmed.toHttpUrlOrNull() ?: return trimmed
            val sameOrigin = parsed.scheme.equals(serverOrigin.scheme, ignoreCase = true) &&
                parsed.host.equals(serverOrigin.host, ignoreCase = true) &&
                parsed.port == serverOrigin.port
            if (!sameOrigin) return trimmed
            if (parsed.queryParameter("api_key") != null) return trimmed
            return parsed.newBuilder()
                .addQueryParameter("api_key", server.accessToken)
                .build()
                .toString()
        }
    }
}
