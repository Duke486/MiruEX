package com.spatialmedia.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderSpecial
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material.icons.rounded.Vrpano
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.spatialmedia.data.webdav.WebDavLocalAssetMatcher
import com.spatialmedia.data.webdav.WebDavPathUtils
import com.spatialmedia.data.webdav.WebDavResource
import com.spatialmedia.domain.ServerConnectionStatus
import com.spatialmedia.domain.StereoLayout
import com.spatialmedia.domain.VideoProjection
import com.spatialmedia.domain.WebDavBrowseLayout
import com.spatialmedia.domain.WebDavEntryPreview
import com.spatialmedia.player.VideoProjectionDetector
import com.spatialmedia.ui.state.CinemaUiState
import com.spatialmedia.ui.state.WebDavPinnedShortcutPolicy
import com.spatialmedia.ui.theme.SpatialPalette
import java.util.Locale

private val PinnedShortcutAccent = Color(0xFF93C5FD)

private val WebDavEntryCardShape = RoundedCornerShape(15.dp)
private val WebDavThumbShape = RoundedCornerShape(12.dp)
private val WebDavMiniBadgeShape = RoundedCornerShape(6.dp)
private val WebDavTogglePillShape = RoundedCornerShape(11.dp)

private val WebDavGridPosterScrimBrush = Brush.verticalGradient(
    0.0f to Color(0x400B0C0E),
    0.55f to Color.Transparent,
    1.0f to Color(0xB80B0C0E)
)

private val WebDavGridFallbackBgBrush = Brush.linearGradient(
    colors = listOf(Color(0xD82A303D), Color(0xE81B202B))
)

/**
 * 标准媒体库 WebDAV 文件目录浏览器（适配宽屏全景视口）：
 * - 顶栏极简克制：上一级 + 当前服务器标题 + 已入库/固定捷径计数 + 刷新；
 * - 快捷直达胶囊栏：根目录 + 已入库目录（★）+ 固定捷径（图钉，不入库、不刮削）；
 * - 支持面包屑快速回跳、星标挂载为媒体库（入库并刮削）与图钉固定为快捷入口（仅直达浏览、不入库）；
 * - 目录内任意视频文件可直接点击流式播放并自动建立同目录连续播放队列。
 */
@Composable
internal fun WebDavDirectoryBrowserView(
    state: CinemaUiState,
    onNavigateDir: (path: String, forceRefresh: Boolean) -> Unit,
    onNavigateUp: () -> Unit,
    onCloseBrowser: () -> Unit = {},
    onToggleFavoriteDir: (dirPath: String) -> Unit,
    onTogglePinnedDir: (dirPath: String) -> Unit = {},
    onSelectBrowseLayout: (WebDavBrowseLayout) -> Unit = {},
    onPlayFileDirectly: (WebDavResource) -> Unit,
    onDismissStatus: () -> Unit,
    onInspectScrapeDetails: () -> Unit = {},
    onCancelActiveTask: () -> Unit = {},
    onRetryConnection: (() -> Unit)? = null
) {
    val favoriteDirsOrdered = remember(state.activeServer?.favoriteDirs) {
        state.activeServer?.favoriteDirs
            ?.map(WebDavPathUtils::normalizePath)
            ?.distinct()
            .orEmpty()
    }
    val favoriteSet = remember(favoriteDirsOrdered) { favoriteDirsOrdered.toSet() }
    val pinnedDirsOrdered = remember(state.activeServer?.pinnedDirs) {
        WebDavPinnedShortcutPolicy.normalizePinnedDirs(state.activeServer?.pinnedDirs.orEmpty())
    }
    val pinnedSet = remember(pinnedDirsOrdered) { pinnedDirsOrdered.toSet() }
    val pinnedLabels = remember(pinnedDirsOrdered) {
        WebDavPinnedShortcutPolicy.formatShortcutLabels(pinnedDirsOrdered)
    }
    val pinnedOnlyForQuickJump = remember(pinnedDirsOrdered, favoriteSet) {
        pinnedDirsOrdered.filterNot { it in favoriteSet }
    }
    val nonRootFavoriteDirs = remember(favoriteDirsOrdered) {
        favoriteDirsOrdered.filterNot { it == "/" }
    }
    val currentPath = WebDavPathUtils.normalizePath(state.webDavCurrentDir)
    val pathSegments = remember(currentPath) {
        if (currentPath == "/") emptyList() else currentPath.trim('/').split('/')
    }
    val gridState = remember(currentPath) { LazyGridState() }
    val listState = remember(currentPath) { LazyListState() }
    val coroutineScope = rememberCoroutineScope()
    val showScrollToTop by remember(gridState, listState, state.webDavBrowseLayout) {
        derivedStateOf {
            if (state.webDavBrowseLayout == WebDavBrowseLayout.GRID) {
                gridState.firstVisibleItemIndex > 0 || gridState.firstVisibleItemScrollOffset > 260
            } else {
                listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 260
            }
        }
    }

    val canGoBack = currentPath != "/" || state.libraries.isNotEmpty()

    Box(modifier = Modifier.fillMaxSize()) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 36.dp, vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 顶栏（左侧固定预留给统一左上角返回按钮，标题位置永不跳动）
        val handMode = LocalHandTrackingActive.current
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(fixedBackTopBarHeight(handMode)),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Spacer(modifier = Modifier.width(fixedBackReservedWidth(handMode)))

            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = state.activeServer?.name ?: "文件目录",
                    style = MaterialTheme.typography.headlineMedium,
                    color = SpatialPalette.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = SpatialPalette.ElevatedGlass,
                    border = BorderStroke(0.8.dp, SpatialPalette.GlassBorder)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Star,
                            contentDescription = null,
                            tint = if (favoriteSet.isNotEmpty()) SpatialPalette.StarGold else SpatialPalette.TextMuted,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = "已入库 ${favoriteSet.size} 个",
                            style = tabularNumberStyle(MaterialTheme.typography.labelMedium),
                            color = SpatialPalette.TextSecondary
                        )
                    }
                }
                if (pinnedSet.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = SpatialPalette.ElevatedGlass,
                        border = BorderStroke(0.8.dp, PinnedShortcutAccent.copy(alpha = 0.45f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PushPin,
                                contentDescription = null,
                                tint = PinnedShortcutAccent,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = "固定捷径 ${pinnedSet.size} 个",
                                style = tabularNumberStyle(MaterialTheme.typography.labelMedium),
                                color = SpatialPalette.TextSecondary
                            )
                        }
                    }
                }
            }

            // 列表 / 海报网格 一键切换
            Surface(
                shape = RoundedCornerShape(13.dp),
                color = SpatialPalette.SegmentedTrackBg,
                border = BorderStroke(0.9.dp, SpatialPalette.GlassBorder)
            ) {
                Row(
                    modifier = Modifier.padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BrowseLayoutOptionPill(
                        icon = Icons.AutoMirrored.Rounded.ViewList,
                        label = "列表",
                        selected = state.webDavBrowseLayout == WebDavBrowseLayout.LIST,
                        onClick = { onSelectBrowseLayout(WebDavBrowseLayout.LIST) }
                    )
                    BrowseLayoutOptionPill(
                        icon = Icons.Rounded.GridView,
                        label = "网格",
                        selected = state.webDavBrowseLayout == WebDavBrowseLayout.GRID,
                        onClick = { onSelectBrowseLayout(WebDavBrowseLayout.GRID) }
                    )
                }
            }

            SpatialGlassIconButton(
                icon = Icons.Rounded.Refresh,
                contentDescription = "刷新当前目录",
                size = 44.dp,
                enabled = !state.webDavDirLoading,
                onClick = { onNavigateDir(currentPath, true) }
            )
        }

        // 快捷直达横向胶囊栏：根目录 + 已入库目录（★）+ 固定捷径（📌，不入库、不刮削）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "快捷直达",
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                color = SpatialPalette.TextMuted,
                modifier = Modifier.padding(end = 4.dp)
            )
            val deepestMatchedShortcut = remember(currentPath, favoriteDirsOrdered, pinnedOnlyForQuickJump) {
                (favoriteDirsOrdered + pinnedOnlyForQuickJump)
                    .filter { path ->
                        path != "/" && (currentPath == path || currentPath.startsWith("$path/"))
                    }
                    .maxByOrNull { it.length }
            }
            val rootStarred = "/" in favoriteSet
            QuickJumpShortcutCapsule(
                label = if (rootStarred) "整盘媒体库 (/)" else "根目录",
                kind = if (rootStarred) QuickJumpKind.STARRED_LIBRARY else QuickJumpKind.ROOT,
                active = currentPath == "/",
                onClick = { onNavigateDir("/", false) }
            )
            nonRootFavoriteDirs.forEach { favPath ->
                val displayName = favPath.trimEnd('/').substringAfterLast('/').ifBlank { "根目录" }
                QuickJumpShortcutCapsule(
                    label = displayName,
                    kind = QuickJumpKind.STARRED_LIBRARY,
                    active = deepestMatchedShortcut == favPath,
                    onClick = { onNavigateDir(favPath, false) }
                )
            }
            pinnedOnlyForQuickJump.forEach { pinPath ->
                val displayName = pinnedLabels[pinPath]
                    ?: pinPath.trimEnd('/').substringAfterLast('/').ifBlank { pinPath }
                QuickJumpShortcutCapsule(
                    label = displayName,
                    kind = QuickJumpKind.PINNED_SHORTCUT,
                    active = deepestMatchedShortcut == pinPath,
                    onClick = { onNavigateDir(pinPath, false) }
                )
            }
        }

        // 面包屑路径条 + 当前目录星标开关
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = SpatialPalette.SegmentedTrackBg,
            border = BorderStroke(0.9.dp, SpatialPalette.GlassBorder)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    BreadcrumbChip(
                        label = "根目录",
                        active = currentPath == "/",
                        onClick = { onNavigateDir("/", false) }
                    )
                    var runningPath = ""
                    pathSegments.forEachIndexed { idx, seg ->
                        runningPath = "$runningPath/$seg"
                        val clickTarget = runningPath
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            tint = SpatialPalette.TextMuted,
                            modifier = Modifier.size(16.dp)
                        )
                        BreadcrumbChip(
                            label = seg,
                            active = idx == pathSegments.lastIndex,
                            onClick = { onNavigateDir(clickTarget, false) }
                        )
                    }
                }

                val currentStarred = currentPath in favoriteSet
                if (currentPath != "/") {
                    val currentPinned = currentPath in pinnedSet
                    PinShortcutTogglePill(
                        pinned = currentPinned,
                        label = if (currentPinned) "已固定捷径" else "固定捷径",
                        onClick = { onTogglePinnedDir(currentPath) }
                    )
                    StarFavoriteTogglePill(
                        starred = currentStarred,
                        label = if (currentStarred) "已入库" else "设为媒体库",
                        onClick = { onToggleFavoriteDir(currentPath) }
                    )
                } else {
                    StarFavoriteTogglePill(
                        starred = currentStarred,
                        label = if (currentStarred) "已整盘入库" else "整个 DAV 设为媒体库",
                        onClick = { onToggleFavoriteDir("/") }
                    )
                }
            }
        }

        // 克制单行说明
        Text(
            text = "点亮星标挂载为媒体库（参与扫描与刮削）；图钉固定为快捷目录（仅侧栏直达浏览，不入库、不刮削）。",
            fontSize = 12.5.sp,
            color = SpatialPalette.TextMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp)
        )

        // 后台任务进度横幅（无任务时完全隐身）
        val taskBanner = state.activeTaskBanner
        if (taskBanner != null) {
            LibraryTaskProgressBanner(
                banner = taskBanner,
                onInspectDetails = onInspectScrapeDetails,
                onCancel = onCancelActiveTask
            )
        }

        val isConnecting = state.serverConnectionStatus == ServerConnectionStatus.CONNECTING ||
            state.isTestingServer
        val isConnectionFailed = state.serverConnectionStatus == ServerConnectionStatus.FAILED && !isConnecting

        if (isConnecting) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = SpatialPalette.ElevatedGlass,
                border = BorderStroke(0.95.dp, SpatialPalette.GlassRimBrush)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(15.dp),
                        strokeWidth = 2.dp,
                        color = SpatialPalette.TextPrimary
                    )
                    Text(
                        text = "正在连接「${state.activeServer?.name ?: "WebDAV"}」并读取目录...",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = SpatialPalette.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        val isRedundantConnectingToast = isConnecting && (
            state.statusMessage?.startsWith("正在连接") == true ||
                state.statusMessage?.startsWith("正在切换") == true ||
                state.statusMessage?.startsWith("正在重新连接") == true
            )
        if (!state.statusMessage.isNullOrBlank() && !isRedundantConnectingToast) {
            SpatialStatusBanner(
                message = state.statusMessage,
                onDismiss = onDismissStatus
            )
        }

        val retryAction: () -> Unit = {
            if (onRetryConnection != null) {
                onRetryConnection()
            } else {
                onNavigateDir(currentPath, true)
            }
        }
        val activeErrorText = state.webDavDirError?.takeIf { it.isNotBlank() }
            ?: state.serverConnectionError?.takeIf { isConnectionFailed && it.isNotBlank() }

        if (activeErrorText != null && state.webDavDirEntries.isNotEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = SpatialPalette.DangerRose.copy(alpha = 0.14f),
                border = BorderStroke(0.95.dp, SpatialPalette.DangerRose.copy(alpha = 0.55f))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CloudOff,
                        contentDescription = "连接失败",
                        tint = SpatialPalette.DangerRose,
                        modifier = Modifier.size(17.dp)
                    )
                    Text(
                        text = if (isConnectionFailed && state.webDavDirError.isNullOrBlank()) {
                            "当前展示缓存目录 · 连接「${state.activeServer?.name ?: "WebDAV"}」失败：$activeErrorText"
                        } else {
                            activeErrorText
                        },
                        fontSize = 13.5.sp,
                        color = SpatialPalette.TextPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    SpatialSecondaryGlassButton(
                        text = "重试连接",
                        icon = Icons.Rounded.Refresh,
                        height = 36.dp,
                        horizontalPadding = 13.dp,
                        containerColor = SpatialPalette.DangerRose.copy(alpha = 0.20f),
                        hoverContainerColor = SpatialPalette.DangerRose.copy(alpha = 0.34f),
                        onClick = retryAction
                    )
                }
            }
        }

        // 目录与视频文件列表
        Box(modifier = Modifier.weight(1f)) {
            when {
                state.webDavDirLoading && state.webDavDirEntries.isEmpty() -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(
                                color = SpatialPalette.TextPrimary,
                                strokeWidth = 2.4.dp
                            )
                            Text(
                                text = "正在读取 WebDAV 目录...",
                                style = MaterialTheme.typography.bodyMedium,
                                color = SpatialPalette.TextSecondary
                            )
                        }
                    }
                }

                state.webDavDirEntries.isEmpty() && (isConnectionFailed || !state.webDavDirError.isNullOrBlank()) -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(62.dp)
                                    .clip(CircleShape)
                                    .background(SpatialPalette.DangerRose.copy(alpha = 0.14f))
                                    .border(1.1.dp, SpatialPalette.DangerRose.copy(alpha = 0.55f), CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CloudOff,
                                    contentDescription = "连接失败",
                                    tint = SpatialPalette.DangerRose,
                                    modifier = Modifier.size(30.dp)
                                )
                            }
                            Text(
                                text = "无法连接到「${state.activeServer?.name ?: "WebDAV"}」",
                                style = MaterialTheme.typography.headlineSmall,
                                color = SpatialPalette.TextPrimary
                            )
                            Text(
                                text = activeErrorText ?: "目录读取失败，请检查服务器地址、网络与账号凭据",
                                style = MaterialTheme.typography.bodyMedium,
                                color = SpatialPalette.TextSecondary,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                            SpatialPrimaryButton(
                                text = "重新连接",
                                icon = Icons.Rounded.Refresh,
                                height = 46.dp,
                                horizontalPadding = 24.dp,
                                onClick = retryAction
                            )
                        }
                    }
                }

                state.webDavDirEntries.isEmpty() -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "当前目录下没有子文件夹或视频文件",
                            style = MaterialTheme.typography.titleMedium,
                            color = SpatialPalette.TextMuted
                        )
                    }
                }

                state.webDavBrowseLayout == WebDavBrowseLayout.GRID -> {
                    LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Fixed(6),
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                        contentPadding = PaddingValues(top = 6.dp, bottom = 24.dp)
                    ) {
                        gridItems(
                            items = state.webDavDirEntries,
                            key = { "grid_${it.path}" },
                            contentType = { if (it.isDirectory) "webdav_grid_dir" else "webdav_grid_file" }
                        ) { entry ->
                            val normalized = WebDavPathUtils.normalizePath(entry.path)
                            val preview = state.webDavEntryPreviews[normalized]
                            if (entry.isDirectory) {
                                WebDavGridEntryCard(
                                    resource = entry,
                                    preview = preview,
                                    isStarred = normalized in favoriteSet,
                                    isPinned = normalized in pinnedSet,
                                    onClick = { onNavigateDir(normalized, false) },
                                    onTogglePin = { onTogglePinnedDir(normalized) },
                                    onToggleStar = { onToggleFavoriteDir(normalized) }
                                )
                            } else {
                                WebDavGridEntryCard(
                                    resource = entry,
                                    preview = preview,
                                    isStarred = false,
                                    isPinned = false,
                                    onClick = { onPlayFileDirectly(entry) },
                                    onTogglePin = null,
                                    onToggleStar = null
                                )
                            }
                        }
                    }
                }

                else -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(bottom = 20.dp)
                    ) {
                        items(
                            items = state.webDavDirEntries,
                            key = { it.path },
                            contentType = { if (it.isDirectory) "webdav_list_dir" else "webdav_list_file" }
                        ) { entry ->
                            val normalized = WebDavPathUtils.normalizePath(entry.path)
                            val preview = state.webDavEntryPreviews[normalized]
                            if (entry.isDirectory) {
                                val isStarred = normalized in favoriteSet
                                val isPinned = normalized in pinnedSet
                                WebDavFolderRow(
                                    resource = entry,
                                    preview = preview,
                                    isStarred = isStarred,
                                    isPinned = isPinned,
                                    onOpen = { onNavigateDir(normalized, false) },
                                    onTogglePin = { onTogglePinnedDir(normalized) },
                                    onToggleStar = { onToggleFavoriteDir(normalized) }
                                )
                            } else {
                                WebDavVideoFileRow(
                                    resource = entry,
                                    preview = preview,
                                    onPlay = { onPlayFileDirectly(entry) }
                                )
                            }
                        }
                    }
                }
            }

            FloatingScrollToTopButton(
                visible = showScrollToTop,
                onClick = {
                    coroutineScope.launch {
                        if (state.webDavBrowseLayout == WebDavBrowseLayout.GRID) {
                            gridState.animateScrollToItem(0)
                        } else {
                            listState.animateScrollToItem(0)
                        }
                    }
                },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 28.dp, bottom = 24.dp)
            )
        }
    }

    FixedTopLeftBackButton(
        onClick = {
            if (currentPath != "/") {
                onNavigateUp()
            } else {
                onCloseBrowser()
            }
        },
        enabled = canGoBack,
        modifier = Modifier
            .align(Alignment.TopStart)
            .padding(start = FIXED_BACK_START_PADDING, top = FIXED_BACK_TOP_PADDING)
    )
    }
}

@Composable
private fun WebDavFolderRow(
    resource: WebDavResource,
    preview: WebDavEntryPreview?,
    isStarred: Boolean,
    isPinned: Boolean,
    onOpen: () -> Unit,
    onTogglePin: () -> Unit,
    onToggleStar: () -> Unit
) {
    val rowHover = rememberSpatialHoverState()
    val shape = WebDavEntryCardShape
    val bgColor = when {
        rowHover.isPressed -> SpatialPalette.PressedGlass
        rowHover.isHovered -> SpatialPalette.HoverGlass
        else -> SpatialPalette.ElevatedGlass
    }
    val borderColor = when {
        rowHover.isHovered -> SpatialPalette.GlassBorderActive
        isStarred -> SpatialPalette.StarGold.copy(alpha = 0.42f)
        isPinned -> PinnedShortcutAccent.copy(alpha = 0.45f)
        else -> SpatialPalette.GlassBorder
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .spatialHoverScale(
                hovered = rowHover.isHovered,
                pressed = rowHover.isPressed,
                targetScale = 1.012f,
                pressedScale = 0.988f
            )
            .clip(shape)
            .background(bgColor)
            .border(
                width = if (rowHover.isHovered) 1.3.dp else 0.9.dp,
                color = borderColor,
                shape = shape
            )
            .hoverable(rowHover.interactionSource)
            .clickable(
                interactionSource = rowHover.interactionSource,
                indication = null,
                onClick = onOpen
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(46.dp)
                .clip(WebDavThumbShape)
                .background(
                    when {
                        isStarred -> SpatialPalette.StarGold.copy(alpha = 0.14f)
                        isPinned -> PinnedShortcutAccent.copy(alpha = 0.16f)
                        else -> SpatialPalette.SecondaryButtonBg
                    }
                ),
            contentAlignment = Alignment.Center
        ) {
            val thumbModel = rememberBoundedImageRequest(preview?.posterUrl, 140, 210)
            if (thumbModel != null) {
                AsyncImage(
                    model = thumbModel,
                    contentDescription = preview?.displayTitle ?: resource.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = if (isPinned && !isStarred) Icons.Rounded.PushPin else Icons.Rounded.Folder,
                    contentDescription = null,
                    tint = when {
                        isStarred -> SpatialPalette.StarGold
                        isPinned -> PinnedShortcutAccent
                        else -> SpatialPalette.TextPrimary
                    },
                    modifier = Modifier.size(22.dp)
                )
            }
        }

        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = preview?.displayTitle?.takeIf { it.isNotBlank() } ?: resource.name,
                    fontSize = 15.5.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = SpatialPalette.TextPrimary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (isStarred) {
                    Surface(
                        shape = WebDavMiniBadgeShape,
                        color = SpatialPalette.StarGold.copy(alpha = 0.15f)
                    ) {
                        Text(
                            text = "已入库",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = SpatialPalette.StarGold,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }
                if (isPinned) {
                    Surface(
                        shape = WebDavMiniBadgeShape,
                        color = PinnedShortcutAccent.copy(alpha = 0.16f)
                    ) {
                        Text(
                            text = "捷径",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = PinnedShortcutAccent,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }
            }
            Text(
                text = when {
                    isPinned && !isStarred -> "已固定为侧栏捷径（不入库、不刮削），点击进入目录"
                    isStarred -> "已挂载为媒体库，点击浏览子目录"
                    else -> "点击进入子目录"
                },
                fontSize = 12.sp,
                color = SpatialPalette.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        PinShortcutTogglePill(
            pinned = isPinned,
            label = if (isPinned) "已固定" else "固定捷径",
            onClick = onTogglePin
        )

        StarFavoriteTogglePill(
            starred = isStarred,
            label = if (isStarred) "已入库" else "设为媒体库",
            onClick = onToggleStar
        )

        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = "进入目录",
            tint = SpatialPalette.TextMuted,
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
private fun WebDavVideoFileRow(
    resource: WebDavResource,
    preview: WebDavEntryPreview?,
    onPlay: () -> Unit
) {
    val rowHover = rememberSpatialHoverState()
    val detected = remember(resource.path) { VideoProjectionDetector.detect(resource.path) }
    val isVr = detected.projection == VideoProjection.VR180 ||
        detected.projection == VideoProjection.VR360 ||
        detected.stereoLayout != StereoLayout.MONO
    val shape = WebDavEntryCardShape
    val bgColor = when {
        rowHover.isPressed -> SpatialPalette.PressedGlass
        rowHover.isHovered -> SpatialPalette.HoverGlass
        else -> SpatialPalette.ObsidianSurfaceSubtle
    }
    val borderColor = if (rowHover.isHovered) SpatialPalette.GlassBorderActive else SpatialPalette.GlassBorder

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .spatialHoverScale(
                hovered = rowHover.isHovered,
                pressed = rowHover.isPressed,
                targetScale = 1.012f,
                pressedScale = 0.988f
            )
            .clip(shape)
            .background(bgColor)
            .border(
                width = if (rowHover.isHovered) 1.3.dp else 0.9.dp,
                color = borderColor,
                shape = shape
            )
            .hoverable(rowHover.interactionSource)
            .clickable(
                interactionSource = rowHover.interactionSource,
                indication = null,
                onClick = onPlay
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(
            modifier = Modifier
                .size(46.dp)
                .clip(WebDavThumbShape)
                .background(SpatialPalette.SecondaryButtonBg),
            contentAlignment = Alignment.Center
        ) {
            val thumbModel = rememberBoundedImageRequest(preview?.posterUrl, 140, 210)
            if (thumbModel != null) {
                AsyncImage(
                    model = thumbModel,
                    contentDescription = preview?.displayTitle ?: resource.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = if (isVr) Icons.Rounded.Vrpano else Icons.Rounded.Movie,
                    contentDescription = null,
                    tint = SpatialPalette.TextPrimary,
                    modifier = Modifier.size(21.dp)
                )
            }
        }

        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = preview?.displayTitle?.takeIf { it.isNotBlank() } ?: resource.name,
                    fontSize = 15.sp,
                    lineHeight = 19.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = SpatialPalette.TextPrimary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (preview?.played == true) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "已看完",
                        tint = SpatialPalette.SuccessMint,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
            val metaText = remember(resource.path, resource.contentLength, resource.name, preview) {
                val isStrm = WebDavLocalAssetMatcher.isStrmFile(resource)
                buildList {
                    if (isStrm) {
                        add("STRM 直链")
                    } else if (resource.contentLength > 0L) {
                        add(formatFileSizeLabel(resource.contentLength))
                    }
                    if (preview != null && preview.progressFraction > 0.01f && !preview.played) {
                        add("已看 ${(preview.progressFraction * 100).toInt()}%")
                    }
                    if (!preview?.displayTitle.isNullOrBlank() && preview!!.displayTitle != resource.name) {
                        add(resource.name)
                    }
                }.joinToString(" · ")
            }
            if (metaText.isNotEmpty()) {
                Text(
                    text = metaText,
                    style = tabularNumberStyle(MaterialTheme.typography.bodySmall),
                    color = SpatialPalette.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(
                    if (rowHover.isHovered) SpatialPalette.PrimaryButtonBg else SpatialPalette.SecondaryButtonBg
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.PlayArrow,
                contentDescription = "直接播放",
                tint = if (rowHover.isHovered) SpatialPalette.PrimaryButtonContent else SpatialPalette.TextPrimary,
                modifier = Modifier.size(21.dp)
            )
        }
    }
}

@Composable
private fun StarFavoriteTogglePill(
    starred: Boolean,
    label: String,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val shape = WebDavTogglePillShape
    val bgColor = when {
        starred && hoverState.isHovered -> SpatialPalette.StarGold.copy(alpha = 0.28f)
        starred -> SpatialPalette.StarGold.copy(alpha = 0.16f)
        hoverState.isPressed -> SpatialPalette.SecondaryButtonPressedBg
        hoverState.isHovered -> SpatialPalette.SecondaryButtonHoverBg
        else -> SpatialPalette.SecondaryButtonBg
    }
    val borderColor = when {
        starred -> SpatialPalette.StarGold.copy(alpha = 0.7f)
        hoverState.isHovered -> SpatialPalette.GlassBorderActive
        else -> SpatialPalette.GlassBorder
    }

    Row(
        modifier = Modifier
            .height(40.dp)
            .spatialHoverScale(
                hovered = hoverState.isHovered,
                pressed = hoverState.isPressed,
                targetScale = 1.03f,
                pressedScale = 0.965f
            )
            .clip(shape)
            .background(bgColor)
            .border(width = 0.9.dp, color = borderColor, shape = shape)
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(
            imageVector = if (starred) Icons.Rounded.Star else Icons.Rounded.StarOutline,
            contentDescription = label,
            tint = if (starred) SpatialPalette.StarGold else SpatialPalette.TextSecondary,
            modifier = Modifier.size(18.dp)
        )
        Text(
            text = label,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (starred) SpatialPalette.StarGold else SpatialPalette.TextPrimary,
            maxLines = 1
        )
    }
}

@Composable
private fun PinShortcutTogglePill(
    pinned: Boolean,
    label: String,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val shape = WebDavTogglePillShape
    val bgColor = when {
        pinned && hoverState.isHovered -> PinnedShortcutAccent.copy(alpha = 0.28f)
        pinned -> PinnedShortcutAccent.copy(alpha = 0.16f)
        hoverState.isPressed -> SpatialPalette.SecondaryButtonPressedBg
        hoverState.isHovered -> SpatialPalette.SecondaryButtonHoverBg
        else -> SpatialPalette.SecondaryButtonBg
    }
    val borderColor = when {
        pinned -> PinnedShortcutAccent.copy(alpha = 0.72f)
        hoverState.isHovered -> SpatialPalette.GlassBorderActive
        else -> SpatialPalette.GlassBorder
    }

    Row(
        modifier = Modifier
            .height(40.dp)
            .spatialHoverScale(
                hovered = hoverState.isHovered,
                pressed = hoverState.isPressed,
                targetScale = 1.03f,
                pressedScale = 0.965f
            )
            .clip(shape)
            .background(bgColor)
            .border(width = 0.9.dp, color = borderColor, shape = shape)
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(
            imageVector = Icons.Rounded.PushPin,
            contentDescription = label,
            tint = if (pinned) PinnedShortcutAccent else SpatialPalette.TextSecondary,
            modifier = Modifier.size(17.dp)
        )
        Text(
            text = label,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (pinned) PinnedShortcutAccent else SpatialPalette.TextPrimary,
            maxLines = 1
        )
    }
}

private enum class QuickJumpKind {
    ROOT,
    STARRED_LIBRARY,
    PINNED_SHORTCUT
}

@Composable
private fun QuickJumpShortcutCapsule(
    label: String,
    kind: QuickJumpKind,
    active: Boolean,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val shape = WebDavTogglePillShape
    val bgColor = when {
        active -> SpatialPalette.PrimaryButtonBg
        hoverState.isPressed -> SpatialPalette.SecondaryButtonPressedBg
        hoverState.isHovered -> SpatialPalette.SecondaryButtonHoverBg
        else -> SpatialPalette.ElevatedGlass
    }
    val borderColor = when {
        active -> Color.White
        hoverState.isHovered -> SpatialPalette.GlassBorderActive
        kind == QuickJumpKind.STARRED_LIBRARY -> SpatialPalette.StarGold.copy(alpha = 0.38f)
        kind == QuickJumpKind.PINNED_SHORTCUT -> PinnedShortcutAccent.copy(alpha = 0.45f)
        else -> SpatialPalette.GlassBorder
    }
    val contentColor = when {
        active -> SpatialPalette.PrimaryButtonContent
        hoverState.isHovered -> SpatialPalette.TextPrimary
        else -> SpatialPalette.TextSecondary
    }

    Row(
        modifier = Modifier
            .height(38.dp)
            .spatialHoverScale(
                hovered = hoverState.isHovered && !active,
                pressed = hoverState.isPressed,
                targetScale = 1.03f,
                pressedScale = 0.97f
            )
            .clip(shape)
            .background(bgColor)
            .border(
                width = if (active || hoverState.isHovered) 1.2.dp else 0.85.dp,
                color = borderColor,
                shape = shape
            )
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(
            imageVector = when (kind) {
                QuickJumpKind.ROOT -> Icons.Rounded.Folder
                QuickJumpKind.STARRED_LIBRARY -> Icons.Rounded.FolderSpecial
                QuickJumpKind.PINNED_SHORTCUT -> Icons.Rounded.PushPin
            },
            contentDescription = null,
            tint = when {
                active -> SpatialPalette.PrimaryButtonContent
                kind == QuickJumpKind.STARRED_LIBRARY -> SpatialPalette.StarGold
                kind == QuickJumpKind.PINNED_SHORTCUT -> PinnedShortcutAccent
                else -> SpatialPalette.TextSecondary
            },
            modifier = Modifier.size(16.dp)
        )
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun BreadcrumbChip(
    label: String,
    active: Boolean,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    Box(
        modifier = Modifier
            .height(34.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(
                when {
                    active -> SpatialPalette.ActiveNavGlassBg
                    hoverState.isPressed -> SpatialPalette.PressedNavGlassBg
                    hoverState.isHovered -> SpatialPalette.HoverNavGlassBg
                    else -> Color.Transparent
                }
            )
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            color = if (active) SpatialPalette.TextPrimary else SpatialPalette.TextSecondary,
            maxLines = 1
        )
    }
}

private fun formatFileSizeLabel(bytes: Long): String {
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        bytes >= gb -> String.format(Locale.US, "%.2f GB", bytes / gb)
        bytes >= mb -> String.format(Locale.US, "%.1f MB", bytes / mb)
        bytes >= kb -> String.format(Locale.US, "%.0f KB", bytes / kb)
        else -> "$bytes B"
    }
}

@Composable
private fun BrowseLayoutOptionPill(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val shape = RoundedCornerShape(9.dp)
    val bgColor = when {
        selected -> SpatialPalette.PrimaryButtonBg
        hoverState.isPressed -> SpatialPalette.PressedNavGlassBg
        hoverState.isHovered -> SpatialPalette.HoverNavGlassBg
        else -> Color.Transparent
    }
    val contentColor = when {
        selected -> SpatialPalette.PrimaryButtonContent
        hoverState.isHovered -> SpatialPalette.TextPrimary
        else -> SpatialPalette.TextSecondary
    }
    Row(
        modifier = Modifier
            .height(36.dp)
            .clip(shape)
            .background(bgColor)
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = contentColor,
            modifier = Modifier.size(16.dp)
        )
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = contentColor,
            maxLines = 1
        )
    }
}

/**
 * WebDAV 文件目录海报网格卡片：
 * 优先呈现本地/已刮削封面与进度，支持在目录网格上直接一键点亮「固定捷径」与「设为媒体库」。
 */
@Composable
private fun WebDavGridEntryCard(
    resource: WebDavResource,
    preview: WebDavEntryPreview?,
    isStarred: Boolean,
    isPinned: Boolean,
    onClick: () -> Unit,
    onTogglePin: (() -> Unit)?,
    onToggleStar: (() -> Unit)?
) {
    val hoverState = rememberSpatialHoverState()
    val hovered = hoverState.isHovered
    val cardShape = WebDavEntryCardShape
    val detected = remember(resource.path) { VideoProjectionDetector.detect(resource.path) }
    val isStrm = remember(resource.path) { WebDavLocalAssetMatcher.isStrmFile(resource) }
    val isVr = !resource.isDirectory && (
        detected.projection == VideoProjection.VR180 ||
            detected.projection == VideoProjection.VR360 ||
            detected.stereoLayout != StereoLayout.MONO
        )
    val displayTitle = preview?.displayTitle?.takeIf { it.isNotBlank() } ?: resource.name

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            ),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .spatialHoverLift(
                    hoverState = hoverState,
                    liftDp = 6.dp,
                    hoverScale = 1.045f,
                    pressedScale = 0.975f,
                    shape = cardShape
                )
                .clip(cardShape)
                .background(SpatialPalette.ElevatedGlass)
                .border(
                    width = if (hovered) 1.5.dp else 0.9.dp,
                    color = when {
                        hovered -> SpatialPalette.GlassBorderActive
                        isStarred -> SpatialPalette.StarGold.copy(alpha = 0.52f)
                        isPinned -> PinnedShortcutAccent.copy(alpha = 0.52f)
                        else -> SpatialPalette.GlassBorder
                    },
                    shape = cardShape
                )
        ) {
            val gridPosterModel = rememberBoundedImageRequest(preview?.posterUrl, 240, 360)
            if (gridPosterModel != null) {
                AsyncImage(
                    model = gridPosterModel,
                    contentDescription = displayTitle,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(WebDavGridPosterScrimBrush)
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(WebDavGridFallbackBgBrush),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = when {
                            resource.isDirectory && isPinned && !isStarred -> Icons.Rounded.PushPin
                            resource.isDirectory -> Icons.Rounded.Folder
                            isVr -> Icons.Rounded.Vrpano
                            else -> Icons.Rounded.Movie
                        },
                        contentDescription = null,
                        tint = when {
                            isStarred -> SpatialPalette.StarGold
                            isPinned -> PinnedShortcutAccent
                            else -> SpatialPalette.TextSecondary
                        },
                        modifier = Modifier.size(44.dp)
                    )
                }
            }

            // 文件夹卡片右上角紧凑 图钉 + 星标 快捷操作
            if (resource.isDirectory && (onTogglePin != null || onToggleStar != null)) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(7.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    if (onTogglePin != null) {
                        GridMiniActionBadge(
                            icon = Icons.Rounded.PushPin,
                            active = isPinned,
                            activeTint = PinnedShortcutAccent,
                            contentDescription = if (isPinned) "取消固定捷径" else "固定捷径",
                            onClick = onTogglePin
                        )
                    }
                    if (onToggleStar != null) {
                        GridMiniActionBadge(
                            icon = if (isStarred) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                            active = isStarred,
                            activeTint = SpatialPalette.StarGold,
                            contentDescription = if (isStarred) "取消媒体库收藏" else "设为媒体库",
                            onClick = onToggleStar
                        )
                    }
                }
            } else if (!resource.isDirectory && preview?.played == true) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(7.dp)
                        .clip(CircleShape)
                        .background(SpatialPalette.BadgeGlassBg)
                        .padding(3.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "已看完",
                        tint = SpatialPalette.SuccessMint,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            // 左下角类型/大小微标
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(7.dp),
                shape = WebDavMiniBadgeShape,
                color = SpatialPalette.BadgeGlassBg,
                border = BorderStroke(0.65.dp, SpatialPalette.BadgeGlassBorder)
            ) {
                Text(
                    text = when {
                        resource.isDirectory && isStarred -> "已入库"
                        resource.isDirectory && isPinned -> "捷径"
                        resource.isDirectory -> "文件夹"
                        isVr && isStrm -> "3D / STRM"
                        isVr -> "3D / VR"
                        isStrm -> "STRM"
                        resource.contentLength > 0L -> formatFileSizeLabel(resource.contentLength)
                        else -> "视频"
                    },
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = when {
                        isStarred -> SpatialPalette.StarGold
                        isPinned -> PinnedShortcutAccent
                        else -> SpatialPalette.TextPrimary
                    },
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }

            // 观看进度条
            if (preview != null && preview.progressFraction > 0.01f && !preview.played) {
                LinearProgressIndicator(
                    progress = { preview.progressFraction },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(3.dp),
                    color = SpatialPalette.ProgressActive,
                    trackColor = SpatialPalette.ProgressTrack
                )
            }
        }

        Text(
            text = displayTitle,
            fontSize = 13.5.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (hovered) Color.White else SpatialPalette.TextPrimary,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp)
        )
    }
}

@Composable
private fun GridMiniActionBadge(
    icon: ImageVector,
    active: Boolean,
    activeTint: Color,
    contentDescription: String,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    Box(
        modifier = Modifier
            .size(30.dp)
            .clip(CircleShape)
            .background(
                when {
                    active -> activeTint.copy(alpha = 0.24f)
                    hoverState.isHovered -> SpatialPalette.HoverGlass
                    else -> SpatialPalette.BadgeGlassBg
                }
            )
            .border(
                width = 0.8.dp,
                color = if (active) activeTint.copy(alpha = 0.78f) else SpatialPalette.BadgeGlassBorder,
                shape = CircleShape
            )
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (active) activeTint else SpatialPalette.TextPrimary,
            modifier = Modifier.size(16.dp)
        )
    }
}
