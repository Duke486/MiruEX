package com.spatialmedia.data

import com.spatialmedia.data.webdav.WebDavRepository
import com.spatialmedia.domain.LibraryLatestShelf
import com.spatialmedia.domain.MediaItem
import com.spatialmedia.domain.MediaLibrary
import com.spatialmedia.domain.MediaSourceInfo
import com.spatialmedia.domain.MediaType
import com.spatialmedia.domain.ServerConfig
import com.spatialmedia.domain.SourceType
import com.spatialmedia.ui.state.CinemaUiState
import com.spatialmedia.ui.state.ServerSwitchStatePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile

class HomePageSnapshotStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `emby snapshot strips api_key on disk, drops movies and shows shelves, and rehydrates same-origin urls`() {
        val store = HomePageSnapshotStore(tempFolder.root, persistAsync = false) { 123_456L }
        val server = ServerConfig(
            id = "emby-home-1",
            name = "客厅 Emby",
            type = SourceType.EMBY,
            baseUrl = "http://192.168.1.50:8096/emby",
            accessToken = "SUPER_SECRET_TOKEN_999",
            userId = "user-1"
        )
        val movieLib = MediaLibrary(
            id = "lib-movies",
            name = "4K 电影",
            collectionType = "movies",
            imageUrl = "http://192.168.1.50:8096/emby/Items/lib-movies/Images/Primary?maxWidth=320&tag=libtag1&api_key=SUPER_SECRET_TOKEN_999"
        )
        val item = MediaItem(
            id = "item-1",
            title = "沙丘 2",
            type = MediaType.MOVIE,
            overview = "A".repeat(400),
            primaryImageUrl = "http://192.168.1.50:8096/emby/Items/item-1/Images/Primary?maxWidth=320&quality=90&tag=t1&api_key=SUPER_SECRET_TOKEN_999",
            backdropImageUrl = "https://image.tmdb.org/t/p/w780/backdrop.jpg",
            mediaSources = listOf(MediaSourceInfo(id = "src-1", path = "/secret/path/movie.mkv"))
        )

        store.save(
            server = server,
            libraries = listOf(movieLib),
            continueWatching = listOf(item),
            homeRandomPicks = listOf(item),
            homeLatestMovies = listOf(item),
            homeLatestShows = listOf(item),
            latestShelves = listOf(LibraryLatestShelf(library = movieLib, items = listOf(item)))
        )

        // 校验磁盘 JSON 零泄露：绝不含 api_key / token / 冗余 mediaSources
        val snapshotDir = File(tempFolder.root, "home_page_snapshots")
        val files = snapshotDir.listFiles().orEmpty()
        assertEquals(1, files.size)
        val rawDiskText = files.first().readText(Charsets.UTF_8)
        assertFalse("Disk snapshot must never contain accessToken", rawDiskText.contains("SUPER_SECRET_TOKEN_999"))
        assertFalse("Disk snapshot must never contain api_key query param", rawDiskText.contains("api_key"))
        assertFalse("Disk snapshot must strip mediaSources", rawDiskText.contains("src-1"))

        val loaded = store.load(server)
        assertNotNull(loaded)
        loaded!!
        assertEquals(123_456L, loaded.savedAtEpochMs)
        assertTrue(loaded.hasHomeContent)
        assertTrue("Emby must not restore homeLatestMovies", loaded.homeLatestMovies.isEmpty())
        assertTrue("Emby must not restore homeLatestShows", loaded.homeLatestShows.isEmpty())
        assertEquals(1, loaded.latestShelves.size)
        assertEquals(1, loaded.continueWatching.size)
        assertEquals(1, loaded.homeRandomPicks.size)
        assertEquals(240, loaded.continueWatching.first().overview.length)

        // 同源图片精确还原 api_key 以命中 Coil 磁盘缓存；第三方 TMDB 图片绝不附带 Emby api_key
        assertEquals(
            "http://192.168.1.50:8096/emby/Items/item-1/Images/Primary?maxWidth=320&quality=90&tag=t1&api_key=SUPER_SECRET_TOKEN_999",
            loaded.continueWatching.first().primaryImageUrl
        )
        assertEquals(
            "https://image.tmdb.org/t/p/w780/backdrop.jpg",
            loaded.continueWatching.first().backdropImageUrl
        )
        assertEquals(
            "http://192.168.1.50:8096/emby/Items/lib-movies/Images/Primary?maxWidth=320&tag=libtag1&api_key=SUPER_SECRET_TOKEN_999",
            loaded.libraries.first().imageUrl
        )
    }

    @Test
    fun `locked server never persists snapshot and deletes any prior snapshot`() {
        val store = HomePageSnapshotStore(tempFolder.root, persistAsync = false)
        val unlocked = ServerConfig(
            id = "srv-priv",
            name = "私人库",
            type = SourceType.EMBY,
            baseUrl = "http://10.0.0.5:8096",
            accessToken = "tok-1",
            userId = "u-1",
            isLocked = false
        )
        val lib = MediaLibrary(id = "lib-1", name = "收藏", collectionType = "movies")
        val item = MediaItem(id = "m-1", title = "影片", type = MediaType.MOVIE)

        store.save(
            server = unlocked,
            libraries = listOf(lib),
            continueWatching = listOf(item),
            homeRandomPicks = emptyList(),
            homeLatestMovies = emptyList(),
            homeLatestShows = emptyList(),
            latestShelves = listOf(LibraryLatestShelf(lib, listOf(item)))
        )
        assertNotNull(store.load(unlocked))

        val locked = unlocked.copy(isLocked = true)
        assertNull(store.load(locked))
        // 解锁后也不应残留旧快照，因为 load(locked) 已立即清理磁盘
        assertNull(store.load(unlocked))

        store.save(
            server = locked,
            libraries = listOf(lib),
            continueWatching = listOf(item),
            homeRandomPicks = emptyList(),
            homeLatestMovies = emptyList(),
            homeLatestShows = emptyList(),
            latestShelves = listOf(LibraryLatestShelf(lib, listOf(item)))
        )
        assertNull(store.load(unlocked))
    }

    @Test
    fun `webdav snapshot restores movies and shows shelves and reconciles favorite directories`() {
        val store = HomePageSnapshotStore(tempFolder.root, persistAsync = false)
        val dav = ServerConfig(
            id = "dav-1",
            name = "NAS WebDAV",
            type = SourceType.WEBDAV,
            baseUrl = "https://user:pass@nas.local:5006/dav",
            favoriteDirs = listOf("/Movies", "/VR")
        )
        val movie = MediaItem(
            id = "dav-m1",
            title = "测试电影",
            type = MediaType.MOVIE,
            primaryImageUrl = "https://user:pass@nas.local:5006/dav/Movies/poster.jpg"
        )
        val show = MediaItem(id = "dav-s1", title = "测试剧集", type = MediaType.SERIES)

        store.save(
            server = dav,
            libraries = listOf(
                MediaLibrary(id = WebDavRepository.AGGREGATED_LIBRARY_ID, name = "全部影片", collectionType = "all"),
                MediaLibrary(id = "/Movies", name = "Movies", collectionType = "folders")
            ),
            continueWatching = listOf(movie),
            homeRandomPicks = listOf(movie, show),
            homeLatestMovies = listOf(movie),
            homeLatestShows = listOf(show),
            latestShelves = emptyList(),
            webDavLastScanEpochMs = 999_000L
        )

        val snapshotDir = File(tempFolder.root, "home_page_snapshots")
        val rawText = snapshotDir.listFiles()!!.first().readText(Charsets.UTF_8)
        assertFalse("Disk snapshot must strip embedded WebDAV user:pass@", rawText.contains("user:pass@"))

        val loaded = store.load(dav)
        assertNotNull(loaded)
        loaded!!
        assertEquals(listOf(WebDavRepository.AGGREGATED_LIBRARY_ID, "/Movies", "/VR"), loaded.libraries.map { it.id })
        assertEquals(1, loaded.homeLatestMovies.size)
        assertEquals(1, loaded.homeLatestShows.size)
        assertEquals(999_000L, loaded.webDavLastScanEpochMs)
        assertEquals("https://nas.local:5006/dav/Movies/poster.jpg", loaded.homeLatestMovies.first().primaryImageUrl)

        // 若用户清空了收藏目录或改了服务器地址，旧快照必须失效
        assertNull(store.load(dav.copy(favoriteDirs = emptyList())))
        assertNull(store.load(dav.copy(baseUrl = "https://other.nas:5006/dav")))
    }

    @Test
    fun `buildColdSwitchState clears loading when home snapshot hits and strips emby movies and shows shelves`() {
        val emby = ServerConfig(
            id = "emby-1",
            name = "Emby",
            type = SourceType.EMBY,
            baseUrl = "http://192.168.1.50:8096"
        )
        val lib = MediaLibrary(id = "lib-1", name = "电影库", collectionType = "movies")
        val item = MediaItem(id = "m-1", title = "影片 A", type = MediaType.MOVIE)

        val restored = ServerSwitchStatePolicy.buildColdSwitchState(
            current = CinemaUiState(isLoading = true),
            allServers = listOf(emby),
            targetServer = emby,
            preloadedLibraries = listOf(lib),
            preloadedLatestShelves = listOf(LibraryLatestShelf(lib, listOf(item))),
            preloadedHomeLatestMovies = listOf(item),
            preloadedHomeLatestShows = listOf(item),
            isHomeShelvesLoading = true
        )

        assertFalse("Preloaded snapshot must not show full-screen loading", restored.isLoading)
        assertFalse("Preloaded snapshot must clear isHomeShelvesLoading", restored.isHomeShelvesLoading)
        assertEquals(1, restored.latestShelves.size)
        assertTrue("Emby must never expose homeLatestMovies", restored.homeLatestMovies.isEmpty())
        assertTrue("Emby must never expose homeLatestShows", restored.homeLatestShows.isEmpty())

        val emptyCold = ServerSwitchStatePolicy.buildColdSwitchState(
            current = CinemaUiState(),
            allServers = listOf(emby),
            targetServer = emby,
            isHomeShelvesLoading = true
        )
        assertTrue(emptyCold.isLoading)
        assertTrue(emptyCold.isHomeShelvesLoading)
    }

    @Test
    fun `mutation sequence prevents stale async delete or save from clobbering newer operations`() {
        val store = HomePageSnapshotStore(tempFolder.root, persistAsync = true) { 777_000L }
        try {
            val server = ServerConfig(
                id = "emby-race-1",
                name = "Emby",
                type = SourceType.EMBY,
                baseUrl = "http://192.168.1.50:8096",
                accessToken = "tok-race",
                userId = "u-1"
            )
            val lib = MediaLibrary(id = "lib-1", name = "电影库", collectionType = "movies")
            val itemV1 = MediaItem(id = "m-v1", title = "旧影片", type = MediaType.MOVIE)
            val itemV2 = MediaItem(id = "m-v2", title = "新影片", type = MediaType.MOVIE)

            // 1. 异步 delete 紧跟阻塞 save(V2)：旧 delete 绝不能删除刚写入的 V2
            store.save(
                server = server,
                libraries = listOf(lib),
                continueWatching = listOf(itemV1),
                homeRandomPicks = emptyList(),
                homeLatestMovies = emptyList(),
                homeLatestShows = emptyList(),
                latestShelves = listOf(LibraryLatestShelf(lib, listOf(itemV1))),
                blocking = true
            )
            store.delete(server.id)
            store.save(
                server = server,
                libraries = listOf(lib),
                continueWatching = listOf(itemV2),
                homeRandomPicks = emptyList(),
                homeLatestMovies = emptyList(),
                homeLatestShows = emptyList(),
                latestShelves = listOf(LibraryLatestShelf(lib, listOf(itemV2))),
                blocking = true
            )
            store.flushPendingWrites()

            val loadedAfterResave = store.load(server)
            assertNotNull("Newer blocking save must survive earlier queued async delete", loadedAfterResave)
            assertEquals("m-v2", loadedAfterResave!!.continueWatching.first().id)

            // 2. 异步 save 紧跟 delete：load 应立即可见删除结果，且 flush 后不被旧异步 save 复活
            store.save(
                server = server,
                libraries = listOf(lib),
                continueWatching = listOf(itemV1),
                homeRandomPicks = emptyList(),
                homeLatestMovies = emptyList(),
                homeLatestShows = emptyList(),
                latestShelves = listOf(LibraryLatestShelf(lib, listOf(itemV1))),
                blocking = false
            )
            store.delete(server.id)
            assertNull("load must immediately observe newer delete", store.load(server))
            store.flushPendingWrites()
            assertNull("Stale async save must not resurrect deleted snapshot", store.load(server))
        } finally {
            store.close()
        }
    }

    @Test
    fun `load rejects oversized snapshot files without reading them into memory`() {
        val store = HomePageSnapshotStore(tempFolder.root, persistAsync = false)
        val server = ServerConfig(
            id = "emby-oversized-1",
            name = "Emby",
            type = SourceType.EMBY,
            baseUrl = "http://192.168.1.50:8096",
            accessToken = "tok-1"
        )
        val lib = MediaLibrary(id = "lib-1", name = "电影库", collectionType = "movies")
        val item = MediaItem(id = "m-1", title = "影片", type = MediaType.MOVIE)

        store.save(
            server = server,
            libraries = listOf(lib),
            continueWatching = listOf(item),
            homeRandomPicks = emptyList(),
            homeLatestMovies = emptyList(),
            homeLatestShows = emptyList(),
            latestShelves = listOf(LibraryLatestShelf(lib, listOf(item)))
        )

        val snapshotFile = File(tempFolder.root, "home_page_snapshots").listFiles()!!.first()
        RandomAccessFile(snapshotFile, "rw").use { raf ->
            raf.setLength(HomePageSnapshotStore.MAX_SNAPSHOT_FILE_BYTES + 1L)
        }

        assertNull("Oversized snapshot file must be ignored safely", store.load(server))
    }

    @Test
    fun `saving an empty snapshot removes stale snapshot file on disk`() {
        val store = HomePageSnapshotStore(tempFolder.root, persistAsync = false) { 999_000L }
        val dav = ServerConfig(
            id = "dav-empty-1",
            name = "NAS",
            type = SourceType.WEBDAV,
            baseUrl = "https://nas.local/dav",
            favoriteDirs = listOf("/Movies")
        )
        val movie = MediaItem(id = "m-1", title = "旧电影", type = MediaType.MOVIE)
        store.save(
            server = dav,
            libraries = listOf(
                MediaLibrary(id = WebDavRepository.AGGREGATED_LIBRARY_ID, name = "全部影片", collectionType = "all"),
                MediaLibrary(id = "/Movies", name = "Movies", collectionType = "folders")
            ),
            continueWatching = emptyList(),
            homeRandomPicks = listOf(movie),
            homeLatestMovies = listOf(movie),
            homeLatestShows = emptyList(),
            latestShelves = emptyList()
        )
        assertNotNull(store.load(dav))

        // 全部清空后保存应直接删除磁盘旧快照，防止重启复活旧片
        store.save(
            server = dav,
            libraries = emptyList(),
            continueWatching = emptyList(),
            homeRandomPicks = emptyList(),
            homeLatestMovies = emptyList(),
            homeLatestShows = emptyList(),
            latestShelves = emptyList()
        )
        assertNull(store.load(dav))
    }

    @Test
    fun `async save snapshots caller lists before offloading sanitization and delete degrades safely after close`() {
        val store = HomePageSnapshotStore(tempFolder.root, persistAsync = true) { 555_000L }
        val server = ServerConfig(
            id = "emby-async-copy",
            name = "异步测试服",
            type = SourceType.EMBY,
            baseUrl = "http://192.168.1.88:8096/emby",
            accessToken = "ASYNC_SECRET_TOK",
            userId = "u-async"
        )
        val lib = MediaLibrary(
            id = "lib-1",
            name = "电影",
            collectionType = "movies",
            imageUrl = "http://192.168.1.88:8096/emby/Items/lib-1/Images/Primary?api_key=ASYNC_SECRET_TOK"
        )
        val item = MediaItem(
            id = "item-async-1",
            title = "星际穿越",
            type = MediaType.MOVIE,
            primaryImageUrl = "http://192.168.1.88:8096/emby/Items/item-async-1/Images/Primary?tag=a1&api_key=ASYNC_SECRET_TOK"
        )
        val mutableLibs = mutableListOf(lib)
        val mutableCw = mutableListOf(item)
        val mutableShelves = mutableListOf(LibraryLatestShelf(lib, mutableListOf(item)))

        try {
            store.save(
                server = server,
                libraries = mutableLibs,
                continueWatching = mutableCw,
                homeRandomPicks = emptyList(),
                homeLatestMovies = emptyList(),
                homeLatestShows = emptyList(),
                latestShelves = mutableShelves,
                blocking = false
            )
            // 调用返回后立刻清空外部可变列表，后台线程仍应落盘调用时刻的快照副本
            mutableLibs.clear()
            mutableCw.clear()
            mutableShelves.clear()
            store.flushPendingWrites()

            val snapshotDir = File(tempFolder.root, "home_page_snapshots")
            val rawDiskText = snapshotDir.listFiles()!!.first().readText(Charsets.UTF_8)
            assertFalse("Async background sanitization must strip accessToken", rawDiskText.contains("ASYNC_SECRET_TOK"))

            val loaded = store.load(server)
            assertNotNull(loaded)
            assertEquals(1, loaded!!.libraries.size)
            assertEquals("item-async-1", loaded.continueWatching.first().id)
            assertEquals(1, loaded.latestShelves.size)
        } finally {
            store.close()
        }

        // 执行器已关闭后调用 delete() 不应抛出异常，且内存删除标记应令 load() 立即返回 null
        store.delete(server.id)
        assertNull(store.load(server))
    }
}
