package com.spatialmedia.data.webdav

import com.spatialmedia.data.scraper.ScrapedMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Single resource returned by a WebDAV `PROPFIND` multistatus response.
 * [path] is always a normalized decoded path relative to the configured WebDAV root
 * (starts with `/`, no trailing slash except for root `"/"`).
 */
@Serializable
data class WebDavResource(
    val path: String,
    val isDirectory: Boolean,
    val contentLength: Long = 0L,
    val etag: String? = null,
    val lastModified: String? = null,
    val lastModifiedEpochMs: Long = 0L,
    val contentType: String? = null,
    val displayName: String? = null
) {
    val name: String
        get() {
            val trimmed = path.trimEnd('/')
            if (trimmed.isEmpty()) return displayName?.takeIf { it.isNotBlank() } ?: "/"
            val segment = trimmed.substringAfterLast('/')
            return segment.ifBlank { displayName.orEmpty() }
        }

    val parentPath: String
        get() {
            val trimmed = path.trimEnd('/')
            if (trimmed.isEmpty()) return "/"
            val lastSlash = trimmed.lastIndexOf('/')
            return if (lastSlash <= 0) "/" else trimmed.substring(0, lastSlash)
        }

    val extension: String
        get() {
            if (isDirectory) return ""
            val fileName = name
            val dot = fileName.lastIndexOf('.')
            return if (dot > 0 && dot < fileName.lastIndex) {
                fileName.substring(dot + 1).lowercase()
            } else {
                ""
            }
        }

    val baseNameWithoutExtension: String
        get() {
            val fileName = name
            if (isDirectory) return fileName
            val dot = fileName.lastIndexOf('.')
            return if (dot > 0) fileName.substring(0, dot) else fileName
        }

    val changeToken: String
        get() = listOfNotNull(
            etag?.takeIf { it.isNotBlank() },
            contentLength.takeIf { !isDirectory }?.toString(),
            lastModified?.takeIf { it.isNotBlank() }
        ).joinToString("|")
}

/**
 * Result of a single WebDAV `PROPFIND` call separating the queried directory itself
 * (carrying its own ETag / Last-Modified) from its immediate children.
 */
data class WebDavPropfindResult(
    val directoryPath: String,
    val self: WebDavResource?,
    val children: List<WebDavResource>
)

/**
 * Cached directory listing snapshot used for incremental scanning.
 */
@Serializable
data class WebDavDirectorySnapshot(
    val directoryPath: String,
    val directoryEtag: String? = null,
    val directoryLastModified: String? = null,
    val fingerprint: String = "",
    val scannedAtEpochMs: Long = 0L,
    val entries: List<WebDavResource> = emptyList()
)

/**
 * Persisted local playback progress for a WebDAV item (movie, video, or episode).
 */
@Serializable
data class WebDavPlaybackProgress(
    val itemId: String,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val played: Boolean = false,
    val updatedAtEpochMs: Long = 0L
)

/**
 * Real-time progress snapshot emitted during progressive WebDAV library scanning.
 */
data class WebDavScanProgress(
    val scannedDirs: Int,
    val discoveredItems: Int,
    val currentDirName: String,
    val isCompleted: Boolean = false,
    val pendingDirs: Int = 0
) {
    val estimatedFraction: Float?
        get() {
            if (isCompleted) return 1f
            val total = scannedDirs + pendingDirs
            return if (total > 0 && scannedDirs > 0) {
                (scannedDirs.toFloat() / total.toFloat()).coerceIn(0.02f, 0.98f)
            } else {
                null
            }
        }
}

/**
 * Persisted episode-level metadata (title, overview, and Quest 3-safe w300 still URL)
 * fetched on-demand from TMDB season details when opening a series detail page, with a TTL timestamp
 * ([cachedAtEpochMs]) so episode details stay cached for a period while supporting stale-while-revalidate.
 */
@Serializable
data class ScrapedEpisodeMetadata(
    val title: String = "",
    val overview: String = "",
    val stillUrl: String? = null,
    val seasonNumber: Int = 1,
    val episodeNumber: Int = 1,
    val cachedAtEpochMs: Long = 0L
)

/**
 * Serializable catalog snapshot persisted per WebDAV server.
 * Avoids extra Room/KSP build coupling while remaining cleanly replaceable via [WebDavCatalogCache].
 */
@Serializable
data class WebDavCatalogSnapshot(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val serverId: String,
    val rootUrl: String = "",
    val directories: Map<String, WebDavDirectorySnapshot> = emptyMap(),
    val nfoByPath: Map<String, NfoMetadata> = emptyMap(),
    val nfoFingerprints: Map<String, String> = emptyMap(),
    val playbackProgress: Map<String, WebDavPlaybackProgress> = emptyMap(),
    val scrapedByItemId: Map<String, ScrapedMetadata> = emptyMap(),
    val scrapedEpisodesByKey: Map<String, ScrapedEpisodeMetadata> = emptyMap(),
    val seasonEpisodesFetchedAtMs: Map<String, Long> = emptyMap(),
    val lastFullScanEpochMs: Long = 0L
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

/**
 * Replaceable persistence boundary for WebDAV directory snapshots, parsed NFO cache,
 * and local playback progress.
 */
interface WebDavCatalogCache {
    suspend fun load(serverId: String): WebDavCatalogSnapshot?
    suspend fun save(snapshot: WebDavCatalogSnapshot)
    suspend fun clear(serverId: String)

    /**
     * 轻量级观看进度 sidecar 读取（可选实现；默认返回 null，保证自定义测试替身零破坏）。
     */
    suspend fun loadProgress(serverId: String): Map<String, WebDavPlaybackProgress>? = null

    /**
     * 轻量级观看进度 sidecar 持久化（可选实现；避免播放打点重复序列化 5-20MB 全库快照）。
     */
    suspend fun saveProgress(serverId: String, progress: Map<String, WebDavPlaybackProgress>) {}
}

/**
 * Thread-safe in-memory implementation of [WebDavCatalogCache].
 */
class InMemoryWebDavCatalogCache : WebDavCatalogCache {
    private val mutex = Mutex()
    private val store = LinkedHashMap<String, WebDavCatalogSnapshot>()
    private val progressStore = LinkedHashMap<String, Map<String, WebDavPlaybackProgress>>()

    override suspend fun load(serverId: String): WebDavCatalogSnapshot? = mutex.withLock {
        store[serverId]
    }

    override suspend fun save(snapshot: WebDavCatalogSnapshot) {
        mutex.withLock {
            store[snapshot.serverId] = snapshot
        }
    }

    override suspend fun loadProgress(serverId: String): Map<String, WebDavPlaybackProgress>? = mutex.withLock {
        progressStore[serverId]?.let { LinkedHashMap(it) }
    }

    override suspend fun saveProgress(serverId: String, progress: Map<String, WebDavPlaybackProgress>) {
        mutex.withLock {
            progressStore[serverId] = LinkedHashMap(progress)
        }
    }

    override suspend fun clear(serverId: String) {
        mutex.withLock {
            store.remove(serverId)
            progressStore.remove(serverId)
        }
    }
}

/**
 * File-backed JSON implementation of [WebDavCatalogCache] with atomic write semantics.
 *
 * Performance guarantees on Quest 3:
 * - Per-server [Mutex] isolation so persisting a large catalog on Server A never blocks loading Server B (e.g. CD2);
 * - Streaming `encodeToStream` / `decodeFromStream` with 64 KB buffers, eliminating 10–40 MB UTF-16 String
 *   LOS heap spikes and GC stalls when caches grow to 5–20 MB.
 */
@OptIn(ExperimentalSerializationApi::class)
class FileWebDavCatalogCache(
    private val cacheDirectory: File
) : WebDavCatalogCache {

    private val mutexByServerId = ConcurrentHashMap<String, Mutex>()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }

    private fun mutexFor(serverId: String): Mutex =
        mutexByServerId.computeIfAbsent(serverId) { Mutex() }

    override suspend fun load(serverId: String): WebDavCatalogSnapshot? = mutexFor(serverId).withLock {
        withContext(Dispatchers.IO) {
            val file = cacheFileFor(serverId)
            if (!file.exists() || !file.isFile) return@withContext null
            runCatching {
                BufferedInputStream(FileInputStream(file), IO_BUFFER_BYTES).use { stream ->
                    val snapshot = json.decodeFromStream<WebDavCatalogSnapshot>(stream)
                    if (snapshot.schemaVersion == WebDavCatalogSnapshot.CURRENT_SCHEMA_VERSION) {
                        snapshot
                    } else {
                        null
                    }
                }
            }.getOrNull()
        }
    }

    override suspend fun save(snapshot: WebDavCatalogSnapshot) {
        mutexFor(snapshot.serverId).withLock {
            withContext(Dispatchers.IO) {
                writeJsonAtomically(cacheFileFor(snapshot.serverId)) { stream ->
                    json.encodeToStream(snapshot, stream)
                }
            }
        }
    }

    override suspend fun loadProgress(serverId: String): Map<String, WebDavPlaybackProgress>? =
        mutexFor(serverId).withLock {
            withContext(Dispatchers.IO) {
                val file = progressFileFor(serverId)
                if (!file.exists() || !file.isFile) return@withContext null
                runCatching {
                    BufferedInputStream(FileInputStream(file), IO_BUFFER_BYTES).use { stream ->
                        json.decodeFromStream<Map<String, WebDavPlaybackProgress>>(stream)
                    }
                }.getOrNull()
            }
        }

    override suspend fun saveProgress(
        serverId: String,
        progress: Map<String, WebDavPlaybackProgress>
    ) {
        mutexFor(serverId).withLock {
            withContext(Dispatchers.IO) {
                writeJsonAtomically(progressFileFor(serverId)) { stream ->
                    json.encodeToStream(progress, stream)
                }
            }
        }
    }

    override suspend fun clear(serverId: String) {
        mutexFor(serverId).withLock {
            withContext(Dispatchers.IO) {
                for (file in listOf(cacheFileFor(serverId), progressFileFor(serverId))) {
                    if (file.exists()) {
                        file.delete()
                    }
                    val temp = File(cacheDirectory, "${file.name}.tmp")
                    if (temp.exists()) {
                        temp.delete()
                    }
                }
            }
        }
    }

    private inline fun writeJsonAtomically(
        target: File,
        writeBlock: (BufferedOutputStream) -> Unit
    ) {
        if (!cacheDirectory.exists()) {
            cacheDirectory.mkdirs()
        }
        val temp = File(cacheDirectory, "${target.name}.tmp")
        var committed = false
        try {
            BufferedOutputStream(FileOutputStream(temp), IO_BUFFER_BYTES).use { stream ->
                writeBlock(stream)
                stream.flush()
            }
            // POSIX/Android 优先直接原子替换，不预删 target 防止写入中断丢缓存；Windows 覆盖失败再回退
            if (temp.renameTo(target)) {
                committed = true
            } else {
                if (target.exists()) target.delete()
                if (temp.renameTo(target)) {
                    committed = true
                } else {
                    temp.copyTo(target, overwrite = true)
                    committed = true
                }
            }
        } finally {
            if (!committed || temp.exists()) {
                runCatching { temp.delete() }
            }
        }
    }

    private companion object {
        const val IO_BUFFER_BYTES = 64 * 1024
    }

    private fun serverFileHash(serverId: String): String =
        WebDavPathUtils.sha256HexPrefix(serverId, 24)

    private fun cacheFileFor(serverId: String): File =
        File(cacheDirectory, "webdav_catalog_${serverFileHash(serverId)}.json")

    private fun progressFileFor(serverId: String): File =
        File(cacheDirectory, "playback_progress_${serverFileHash(serverId)}.json")
}

internal object WebDavPathUtils {

    fun normalizePath(rawPath: String): String {
        val unified = rawPath.trim().replace('\\', '/')
        if (unified.isEmpty() || unified == "/") return "/"
        val segments = unified.split('/').filter { it.isNotEmpty() && it != "." }
        val resolved = ArrayDeque<String>()
        for (segment in segments) {
            if (segment == "..") {
                if (resolved.isNotEmpty()) resolved.removeLast()
            } else {
                resolved.addLast(segment)
            }
        }
        return if (resolved.isEmpty()) "/" else "/" + resolved.joinToString("/")
    }

    fun joinPath(parent: String, child: String): String {
        val cleanParent = normalizePath(parent)
        val cleanChild = child.trim().trimStart('/')
        return if (cleanParent == "/") {
            normalizePath("/$cleanChild")
        } else {
            normalizePath("$cleanParent/$cleanChild")
        }
    }

    private val SHA256_DIGEST: ThreadLocal<MessageDigest> =
        ThreadLocal.withInitial { MessageDigest.getInstance("SHA-256") }

    private val HEX_CHARS: CharArray = charArrayOf(
        '0', '1', '2', '3', '4', '5', '6', '7',
        '8', '9', 'a', 'b', 'c', 'd', 'e', 'f'
    )

    internal fun sha256Hex(input: String): String {
        val digest = SHA256_DIGEST.get()!!.apply { reset() }
            .digest(input.toByteArray(Charsets.UTF_8))
        return bytesToHex(digest, digest.size * 2)
    }

    internal fun sha256HexPrefix(input: String, hexLength: Int): String {
        val digest = SHA256_DIGEST.get()!!.apply { reset() }
            .digest(input.toByteArray(Charsets.UTF_8))
        return bytesToHex(digest, hexLength)
    }

    private fun bytesToHex(bytes: ByteArray, maxChars: Int): String {
        val charCount = minOf(maxChars, bytes.size * 2)
        val chars = CharArray(charCount)
        var out = 0
        var idx = 0
        while (out < charCount) {
            val v = bytes[idx++].toInt() and 0xFF
            chars[out++] = HEX_CHARS[v ushr 4]
            if (out < charCount) {
                chars[out++] = HEX_CHARS[v and 0x0F]
            }
        }
        return String(chars)
    }

    /**
     * Computes a deterministic fingerprint over sorted child entries so incremental scans
     * can detect additions, deletions, renames, or file/folder metadata updates.
     */
    fun computeDirectoryFingerprint(entries: List<WebDavResource>): String {
        val canonical = entries
            .sortedBy { it.path }
            .joinToString("\n") { entry ->
                "${entry.path}|${entry.isDirectory}|${entry.contentLength}|${entry.etag.orEmpty()}|${entry.lastModified.orEmpty()}"
            }
        return sha256HexPrefix(canonical, 32)
    }

    /**
     * Generates a stable, deterministic ID for a WebDAV path so items and watch progress
     * survive app restarts without server-assigned IDs.
     */
    fun stableId(prefix: String, normalizedPath: String): String {
        val hash = sha256HexPrefix(normalizedPath, 16)
        return "${prefix}_$hash"
    }
}
