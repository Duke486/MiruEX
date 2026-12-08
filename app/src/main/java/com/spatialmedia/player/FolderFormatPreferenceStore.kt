package com.spatialmedia.player

import com.spatialmedia.domain.VideoFormatSpec
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * 按「服务器 + 所在目录」自动记忆视频画面/立体格式（2D 平面/微曲、VR180/360、SBS/TB）：
 * - Zero-Leak 零泄露：磁盘 JSON 仅保存 `SHA-256("$serverId|${normalizeFolderPath(folderPath)}")` 哈希键与枚举值，
 *   绝不在磁盘明文存储任何目录路径、文件名、URL 或服务器名称；
 * - 线程安全内存缓存 + 单线程顺序后台原子落盘（写 `.tmp` 后原子重命名替换），杜绝并发写冲突与主线程 IO 卡顿。
 */
class FolderFormatPreferenceStore(
    private val filesDir: File,
    private val persistAsync: Boolean = true
) {
    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }
    private val targetFile = File(filesDir, PREFS_FILE_NAME)
    private val cache = LinkedHashMap<String, VideoFormatSpec>(64, 0.75f, true)
    private var loaded: Boolean = false

    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "folder-format-pref-io").apply {
            isDaemon = true
        }
    }

    fun get(serverId: String?, folderPath: String?): VideoFormatSpec? {
        val key = buildKeyOrNull(serverId, folderPath) ?: return null
        synchronized(lock) {
            ensureLoadedLocked()
            return cache[key]
        }
    }

    fun put(serverId: String?, folderPath: String?, format: VideoFormatSpec) {
        val key = buildKeyOrNull(serverId, folderPath) ?: return
        val snapshot: Map<String, VideoFormatSpec> = synchronized(lock) {
            ensureLoadedLocked()
            cache[key] = format
            trimIfNeededLocked()
            LinkedHashMap(cache)
        }
        schedulePersist(snapshot)
    }

    fun remove(serverId: String?, folderPath: String?) {
        val key = buildKeyOrNull(serverId, folderPath) ?: return
        val snapshot: Map<String, VideoFormatSpec>? = synchronized(lock) {
            ensureLoadedLocked()
            if (cache.remove(key) == null) null else LinkedHashMap(cache)
        }
        if (snapshot != null) {
            schedulePersist(snapshot)
        }
    }

    fun clear() {
        val snapshot: Map<String, VideoFormatSpec> = synchronized(lock) {
            loaded = true
            cache.clear()
            emptyMap()
        }
        schedulePersist(snapshot)
    }

    internal fun flushPendingWrites() {
        runCatching {
            ioExecutor.submit { }.get()
        }
    }

    fun close() {
        ioExecutor.shutdown()
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        if (!targetFile.exists() || !targetFile.isFile) return
        val restored = runCatching {
            val raw = targetFile.readText(StandardCharsets.UTF_8)
            if (raw.isBlank()) emptyMap()
            else json.decodeFromString<Map<String, VideoFormatSpec>>(raw)
        }.getOrNull() ?: return
        cache.clear()
        cache.putAll(restored)
        trimIfNeededLocked()
    }

    private fun trimIfNeededLocked() {
        if (cache.size <= MAX_CACHED_FOLDERS) return
        val iterator = cache.entries.iterator()
        while (cache.size > MAX_CACHED_FOLDERS && iterator.hasNext()) {
            iterator.next()
            iterator.remove()
        }
    }

    private fun schedulePersist(snapshot: Map<String, VideoFormatSpec>) {
        if (!persistAsync) {
            writeAtomically(snapshot)
            return
        }
        if (ioExecutor.isShutdown) return
        runCatching {
            ioExecutor.execute {
                writeAtomically(snapshot)
            }
        }
    }

    private fun writeAtomically(snapshot: Map<String, VideoFormatSpec>) {
        runCatching {
            if (!filesDir.exists()) {
                filesDir.mkdirs()
            }
            val tmpFile = File(filesDir, "$PREFS_FILE_NAME.tmp")
            val encoded = json.encodeToString(snapshot)
            tmpFile.writeText(encoded, StandardCharsets.UTF_8)
            if (!tmpFile.renameTo(targetFile)) {
                tmpFile.copyTo(targetFile, overwrite = true)
                tmpFile.delete()
            }
        }
    }

    private fun buildKeyOrNull(serverId: String?, folderPath: String?): String? {
        val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val cleanFolder = folderPath?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return computeFolderKey(cleanServerId, cleanFolder)
    }

    companion object {
        const val PREFS_FILE_NAME = "folder_format_prefs.json"
        private const val MAX_CACHED_FOLDERS = 2_000
        private val MULTI_SLASH_REGEX = Regex("/{2,}")
        private val LOWER_HEX = charArrayOf(
            '0', '1', '2', '3', '4', '5', '6', '7',
            '8', '9', 'a', 'b', 'c', 'd', 'e', 'f'
        )

        fun normalizeFolderPath(rawPath: String): String {
            val trimmed = rawPath.trim()
            if (trimmed.isEmpty()) return ""
            val unified = MULTI_SLASH_REGEX.replace(trimmed.replace('\\', '/'), "/")
            if (unified == "/") return "/"
            val stripped = unified.trimEnd('/')
            return if (stripped.isEmpty()) "/" else stripped
        }

        fun computeFolderKey(serverId: String, folderPath: String): String {
            val normalizedFolder = normalizeFolderPath(folderPath)
            return sha256Hex("${serverId.trim()}|$normalizedFolder")
        }

        /**
         * 从媒体文件路径提取所属父目录（兼容 Emby Windows/Unix 路径与 WebDAV 路径）：
         * - 统一将 `\` 转为 `/` 并去除末尾 `/`；
         * - 根目录文件（如 `/a.mp4`）返回 `"/"`；
         * - 无目录前缀的纯文件名或缺失路径时，依次回退至 [fallbackDir]（如当前浏览目录）或 `"series:$seriesId"`。
         */
        fun extractParentFolderPath(
            filePath: String?,
            fallbackDir: String? = null,
            seriesId: String? = null
        ): String? {
            val raw = filePath?.trim()?.takeIf { it.isNotEmpty() }
            if (raw != null) {
                val unified = MULTI_SLASH_REGEX.replace(raw.replace('\\', '/'), "/")
                if (unified == "/") {
                    return "/"
                }
                val noTrailingSlash = unified.trimEnd('/')
                val lastSlash = noTrailingSlash.lastIndexOf('/')
                when {
                    lastSlash == 0 -> return "/"
                    lastSlash > 0 -> {
                        val parent = noTrailingSlash.substring(0, lastSlash)
                        val normalizedParent = normalizeFolderPath(parent)
                        if (normalizedParent.isNotEmpty()) return normalizedParent
                    }
                }
            }

            val cleanFallback = fallbackDir?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanFallback != null) {
                val normalizedFallback = normalizeFolderPath(cleanFallback)
                if (normalizedFallback.isNotEmpty()) return normalizedFallback
            }

            val cleanSeries = seriesId?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanSeries != null) {
                return "series:$cleanSeries"
            }

            return null
        }

        private fun sha256Hex(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(input.toByteArray(StandardCharsets.UTF_8))
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                val v = b.toInt() and 0xFF
                sb.append(LOWER_HEX[v ushr 4])
                sb.append(LOWER_HEX[v and 0x0F])
            }
            return sb.toString()
        }
    }
}
