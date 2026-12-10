package com.spatialmedia

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import com.spatialmedia.domain.ServerConfig
import com.spatialmedia.domain.SourceType
import com.spatialmedia.ui.state.CinemaViewModel
import okhttp3.ConnectionPool
import okhttp3.Credentials
import okhttp3.Dispatcher
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okio.Path.Companion.toOkioPath
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Application entry point for SpatialCinema VR.
 *
 * Configures Coil 3 with:
 * - a strict 15% memory cache ceiling so high-resolution Emby/TMDB/WebDAV poster walls stay smooth
 *   without triggering OOM pressure on Quest 3 alongside hardware video buffers;
 * - a persistent 256 MB disk cache under `filesDir/poster_disk_cache` (immune to Android `cacheDir`
 *   eviction) so downloaded TMDB & WebDAV covers/backdrops render instantaneously across restarts;
 * - isolated OkHttpClient instances for API calls ([apiOkHttpClient]) vs poster image downloads
 *   ([imageOkHttpClient]) so high-concurrency poster wall fetches never starve Emby/WebDAV API calls.
 */
class SpatialCinemaApp : Application(), SingletonImageLoader.Factory {

    /**
     * 当前活跃的 WebDAV 服务器配置（仅用于同源限定地给 Coil 加载本地 `poster.jpg`/`fanart.jpg`
     * 补充 Basic 鉴权与自定义 UA，严格校验 scheme/host/port 绝不向第三方主机泄露凭据）。
     */
    @Volatile
    var activeWebDavServer: ServerConfig? = null

    val cinemaViewModel: CinemaViewModel by lazy {
        CinemaViewModel(this)
    }

    /**
     * 专用于 Emby / WebDAV / TMDB / AI 接口请求的独立高速 OkHttpClient，
     * 与海报图下载连接池和 Dispatcher 完全隔离，防止切服或刷墙时 API 被图片队列饿死。
     */
    val apiOkHttpClient: OkHttpClient by lazy {
        val apiDispatcher = Dispatcher().apply {
            maxRequests = 64
            maxRequestsPerHost = 12
        }
        OkHttpClient.Builder()
            .dispatcher(apiDispatcher)
            .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .addInterceptor { chain ->
                val original = chain.request()
                if (original.header("User-Agent") == null) {
                    chain.proceed(
                        original.newBuilder()
                            .header("User-Agent", ServerConfig.DEFAULT_USER_AGENT)
                            .build()
                    )
                } else {
                    chain.proceed(original)
                }
            }
            .build()
    }

    /**
     * 专用于 Coil 海报与背景图下载的独立 OkHttpClient：
     * 限制单主机图片并发并携带同源限定的 WebDAV Basic 鉴权与自定义 UA。
     */
    val imageOkHttpClient: OkHttpClient by lazy {
        val imageDispatcher = Dispatcher().apply {
            maxRequests = 24
            maxRequestsPerHost = 6
        }
        OkHttpClient.Builder()
            .dispatcher(imageDispatcher)
            .connectionPool(ConnectionPool(12, 3, TimeUnit.MINUTES))
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .addNetworkInterceptor { chain ->
                val original = chain.request()
                val builder = original.newBuilder()
                // BridgeInterceptor 会在调用方未显式设置 User-Agent 时自动注入 okhttp/x.y.z
                val existingUa = original.header("User-Agent")
                val hasExplicitUa = existingUa != null && !existingUa.startsWith("okhttp/", ignoreCase = true)

                val webDav = activeWebDavServer
                val isSameWebDavOrigin = webDav != null &&
                    webDav.type == SourceType.WEBDAV &&
                    webDav.baseUrl.toHttpUrlOrNull()?.let { base ->
                        base.scheme.equals(original.url.scheme, ignoreCase = true) &&
                            base.host.equals(original.url.host, ignoreCase = true) &&
                            base.port == original.url.port
                    } == true

                if (isSameWebDavOrigin) {
                    var hasCustomUa = false
                    var hasCustomAuth = false
                    for ((rawKey, value) in webDav.customHeaders) {
                        val key = rawKey.trim()
                        if (key.isEmpty()) continue
                        if (key.equals("User-Agent", ignoreCase = true)) {
                            hasCustomUa = true
                            if (!hasExplicitUa) {
                                builder.header(key, value)
                            }
                            continue
                        }
                        if (key.equals("Authorization", ignoreCase = true)) hasCustomAuth = true
                        if (original.header(key) == null) {
                            builder.header(key, value)
                        }
                    }
                    if (!hasCustomAuth && original.header("Authorization") == null &&
                        (webDav.username.isNotBlank() || webDav.password.isNotEmpty())
                    ) {
                        builder.header(
                            "Authorization",
                            Credentials.basic(webDav.username, webDav.password, Charsets.UTF_8)
                        )
                    }
                    if (!hasCustomUa && !hasExplicitUa) {
                        builder.header(
                            "User-Agent",
                            webDav.customUserAgent.ifBlank { ServerConfig.DEFAULT_USER_AGENT }
                        )
                    }
                } else if (!hasExplicitUa) {
                    builder.header("User-Agent", ServerConfig.DEFAULT_USER_AGENT)
                }

                chain.proceed(builder.build())
            }
            .build()
    }

    val sharedOkHttpClient: OkHttpClient
        get() = apiOkHttpClient

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        return ImageLoader.Builder(context)
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, MAX_MEMORY_CACHE_PERCENT)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(context.filesDir, POSTER_DISK_CACHE_DIR).toOkioPath())
                    .maxSizeBytes(MAX_DISK_CACHE_BYTES)
                    .build()
            }
            .components {
                add(
                    OkHttpNetworkFetcherFactory(
                        callFactory = { imageOkHttpClient }
                    )
                )
            }
            .crossfade(false)
            .build()
    }

    companion object {
        private const val MAX_MEMORY_CACHE_PERCENT = 0.15
        private const val MAX_DISK_CACHE_BYTES = 256L * 1024L * 1024L
        private const val POSTER_DISK_CACHE_DIR = "poster_disk_cache"
    }
}
