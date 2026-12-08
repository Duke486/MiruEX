package com.spatialmedia.ui.state

/**
 * 空间影院唯一主导航目的地（严格互斥，杜绝多处重复高亮与混乱跳转）。
 *
 * - 详情页（`selectedItem != null`）与设置弹窗（`showSettings == true`）以叠层方式覆盖在主目的地之上，
 *   绝不卸载底层视图，从而保证前进/后退/开关视频后 100% 保持原滚动位置与列表状态。
 */
sealed interface AppDestination {
    /** Infuse 风格精选首页（继续观看 + 随机推荐 + 最新电影 + 最新剧集 + 媒体库）。 */
    data object Home : AppDestination

    /** Infuse 风格「电影」独立分类浏览页（支持类型筛选、多维排序、正序/倒序与搜索）。 */
    data object Movies : AppDestination

    /** Infuse 风格「剧集」独立分类浏览页（支持类型筛选、多维排序、正序/倒序与搜索）。 */
    data object Shows : AppDestination

    /** 指定媒体库（Emby 单库 / WebDAV 全部影片聚合或单个星标目录）。 */
    data class Library(val libraryId: String) : AppDestination

    /** Infuse 风格 WebDAV 文件目录浏览器与星标管理。 */
    data object WebDavFiles : AppDestination

    fun routeKey(): String = when (this) {
        Home -> "home"
        Movies -> "movies"
        Shows -> "shows"
        is Library -> "lib:$libraryId"
        WebDavFiles -> "webdav_files"
    }
}

/**
 * 列表/网格精确滚动锚点，按 `(serverId, routeKey)` 持久缓存在内存会话中。
 */
data class ScrollAnchor(
    val firstVisibleItemIndex: Int = 0,
    val firstVisibleItemScrollOffset: Int = 0
)

/**
 * 统一的后台异步任务进度横幅状态（覆盖 WebDAV 目录流式扫描与 TMDB/AI 智能刮削），
 * 确保用户点击操作后 <50ms 内立即获得明确反馈与实时百分比进度。
 */
data class LibraryTaskBanner(
    val title: String,
    val detail: String,
    val fraction: Float? = null,
    val isActive: Boolean = true,
    val canCancel: Boolean = false,
    val canInspectDetails: Boolean = false
)
