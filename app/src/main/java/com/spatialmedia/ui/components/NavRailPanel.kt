package com.spatialmedia.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material.icons.rounded.Vrpano
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.spatialmedia.domain.EnvironmentMode
import com.spatialmedia.domain.LibraryViewMode
import com.spatialmedia.domain.MediaLibrary
import com.spatialmedia.domain.ServerConnectionStatus
import com.spatialmedia.domain.SourceType
import com.spatialmedia.ui.state.AppDestination
import com.spatialmedia.ui.state.CinemaUiState
import com.spatialmedia.ui.state.WebDavPinnedShortcutPolicy
import com.spatialmedia.ui.theme.SpatialPalette

private val NavPickerCardShape = RoundedCornerShape(22.dp)

/**
 * 悬浮玻璃主导航饰件（280dp × 1050dp @ 700 dp/m）：
 * - 圆润 `32.dp` 烟熏空间玻璃与通透垂直呼吸感；
 * - 严格按 `state.destination: AppDestination` 单选胶囊高亮（`0x2EFFFFFF` + 纯白图标文字）；
 * - 媒体源列表支持隐私锁状态指示（已上锁且会话未解锁时展示柔和锁定图标）；
 * - 底部克制收纳：5 境空间环境胶囊（点击循环切换，也可展开直选）与设置胶囊；
 * - 根容器挂载 `antiDriftScrollGuard(hoveredEntityIds)` 拦截手柄微漂移滚动。
 */
@Composable
fun NavRailPanel(
    state: CinemaUiState,
    onToggleEnvironment: () -> Unit,
    onSelectHome: () -> Unit,
    onSelectMovies: () -> Unit = {},
    onSelectShows: () -> Unit = {},
    onSelectLibrary: (String) -> Unit,
    onSwitchServer: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenWebDavBrowser: () -> Unit = {},
    onOpenWebDavShortcut: (String) -> Unit = {},
    onSelectEnvironment: (EnvironmentMode) -> Unit = {},
    onNavigateBack: () -> Unit = {},
    hoveredEntityIds: Set<Long> = emptySet(),
    modifier: Modifier = Modifier
) {
    var serverMenuExpanded by remember { mutableStateOf(false) }
    var envPickerExpanded by remember { mutableStateOf(false) }
    val handBackLabel = remember(
        state.isHandTrackingActive,
        state.voiceSearch.isActive,
        state.showPinUnlockModal,
        state.showScrapeDetailSheet,
        state.showSettings,
        state.selectedItem,
        state.activeCollection,
        state.activeServer?.type,
        state.libraryViewMode,
        state.embyFolderStack.size,
        state.destination,
        state.webDavCurrentDir,
        state.libraries.size
    ) {
        if (!state.isHandTrackingActive) {
            null
        } else {
            when {
                state.voiceSearch.isActive -> "取消语音"
                state.showPinUnlockModal -> "关闭解锁"
                state.showScrapeDetailSheet -> "关闭监控"
                state.showSettings -> "关闭设置"
                state.selectedItem != null || state.activeCollection != null -> "返回片库"
                state.activeServer?.type == SourceType.EMBY &&
                    state.libraryViewMode == LibraryViewMode.FOLDERS &&
                    state.embyFolderStack.isNotEmpty() -> "返回上级"
                state.destination == AppDestination.WebDavFiles && state.webDavCurrentDir != "/" -> "返回上级"
                state.destination == AppDestination.WebDavFiles && state.libraries.isNotEmpty() -> "返回片库"
                else -> null
            }
        }
    }

    SpatialGlassPanel(
        modifier = modifier.antiDriftScrollGuard(hoveredEntityIds),
        shape = SpatialPalette.OrnamentShape
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 顶部品牌标识 + 悬浮服务器切换胶囊
            BrandAndServerHeader(
                state = state,
                expanded = serverMenuExpanded,
                onToggleExpand = {
                    if (state.activeServer == null && state.servers.isEmpty()) {
                        onOpenSettings()
                    } else {
                        serverMenuExpanded = !serverMenuExpanded
                    }
                },
                onSwitchServer = { id ->
                    serverMenuExpanded = false
                    onSwitchServer(id)
                },
                onOpenSettings = {
                    serverMenuExpanded = false
                    onOpenSettings()
                }
            )

            HorizontalDivider(color = SpatialPalette.DividerHairline)

            // 手追模式专属：处于可返回页面/弹窗时，在左手最顺手的导航栏顶部呈现超大高对比度返回胶囊
            AnimatedVisibility(
                visible = handBackLabel != null,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                if (handBackLabel != null) {
                    NavRailHandBackCapsule(
                        label = handBackLabel,
                        onClick = onNavigateBack
                    )
                }
            }

            // 唯一主导航区（严格按 state.destination 单选胶囊高亮）
            val activeServer = state.activeServer
            val isWebDav = activeServer?.type == SourceType.WEBDAV
            val destination = state.destination
            val canHighlightNav = !state.showSettings
            val isAllLocked = activeServer == null &&
                state.servers.isNotEmpty() &&
                state.hasPrivacyPin &&
                !state.isPrivacyUnlocked

            val pinnedDirsOrdered = remember(activeServer?.id, activeServer?.pinnedDirs) {
                if (isWebDav) {
                    WebDavPinnedShortcutPolicy.normalizePinnedDirs(activeServer?.pinnedDirs.orEmpty())
                } else {
                    emptyList()
                }
            }
            val pinnedShortcutLabels = remember(pinnedDirsOrdered) {
                WebDavPinnedShortcutPolicy.formatShortcutLabels(pinnedDirsOrdered)
            }
            val activePinnedDir = remember(isWebDav, destination, state.webDavCurrentDir, pinnedDirsOrdered) {
                if (isWebDav) {
                    WebDavPinnedShortcutPolicy.resolveActivePinnedDir(
                        destination = destination,
                        currentWebDavDir = state.webDavCurrentDir,
                        pinnedDirs = pinnedDirsOrdered
                    )
                } else {
                    null
                }
            }
            val aggregatedWebDavLibrary = remember(isWebDav, state.libraries) {
                if (isWebDav) {
                    state.libraries.firstOrNull { it.collectionType.equals("all", ignoreCase = true) }
                } else {
                    null
                }
            }
            val starredWebDavDirLibraries = remember(isWebDav, state.libraries, aggregatedWebDavLibrary) {
                if (isWebDav) {
                    state.libraries.filterNot { it.id == aggregatedWebDavLibrary?.id }
                } else {
                    emptyList()
                }
            }

            key(activeServer?.id ?: "no_server") {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = PaddingValues(vertical = 4.dp)
                ) {
                    if (activeServer == null) {
                        item(key = "nav_empty_hint", contentType = "nav_empty_hint") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (isAllLocked) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Lock,
                                            contentDescription = null,
                                            tint = SpatialPalette.LockAccentAmber,
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Text(
                                            text = "片源已锁定",
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = SpatialPalette.TextPrimary
                                        )
                                    }
                                    Text(
                                        text = "请在主屏输入 4 位隐私密码，即可在本次会话解锁全部片库。",
                                        fontSize = 12.5.sp,
                                        lineHeight = 18.sp,
                                        color = SpatialPalette.TextMuted
                                    )
                                } else {
                                    Text(
                                        text = "添加媒体源后，此处将显示全部片库分类。",
                                        fontSize = 13.sp,
                                        lineHeight = 19.sp,
                                        color = SpatialPalette.TextMuted
                                    )
                                }
                            }
                        }
                    } else if (isWebDav) {
                        if (state.libraries.isNotEmpty()) {
                            item(key = "nav_webdav_home", contentType = "nav_item") {
                                NavRailItem(
                                    icon = Icons.Rounded.Home,
                                    label = "首页",
                                    selected = canHighlightNav && destination is AppDestination.Home,
                                    onClick = onSelectHome
                                )
                            }
                            item(key = "nav_webdav_movies", contentType = "nav_item") {
                                NavRailItem(
                                    icon = Icons.Rounded.Movie,
                                    label = "电影",
                                    selected = canHighlightNav && destination is AppDestination.Movies,
                                    onClick = onSelectMovies
                                )
                            }
                            item(key = "nav_webdav_shows", contentType = "nav_item") {
                                NavRailItem(
                                    icon = Icons.Rounded.LiveTv,
                                    label = "剧集",
                                    selected = canHighlightNav && destination is AppDestination.Shows,
                                    onClick = onSelectShows
                                )
                            }
                        }

                        if (aggregatedWebDavLibrary != null) {
                            item(key = "webdav_libs_header", contentType = "nav_section_header") {
                                NavSectionHeader(title = "媒体库")
                            }
                            item(key = "webdav_all_${aggregatedWebDavLibrary.id}", contentType = "nav_item") {
                                NavRailItem(
                                    icon = Icons.Rounded.VideoLibrary,
                                    label = aggregatedWebDavLibrary.name,
                                    selected = canHighlightNav && destination == AppDestination.Library(aggregatedWebDavLibrary.id),
                                    onClick = { onSelectLibrary(aggregatedWebDavLibrary.id) }
                                )
                            }
                        }

                        if (starredWebDavDirLibraries.isNotEmpty()) {
                            item(key = "webdav_starred_header", contentType = "nav_section_header") {
                                NavSectionHeader(title = "已入库目录")
                            }
                            items(
                                items = starredWebDavDirLibraries,
                                key = { "webdav_dir_${it.id}" },
                                contentType = { "nav_item" }
                            ) { library ->
                                NavRailItem(
                                    icon = libraryIcon(library),
                                    label = library.name,
                                    selected = canHighlightNav && destination == AppDestination.Library(library.id),
                                    onClick = { onSelectLibrary(library.id) }
                                )
                            }
                        }

                        item(key = "webdav_files_header", contentType = "nav_section_header") {
                            NavSectionHeader(
                                title = "文件",
                                topPadding = if (state.libraries.isNotEmpty()) 14.dp else 2.dp
                            )
                        }
                        item(key = "nav_webdav_files", contentType = "nav_item") {
                            NavRailItem(
                                icon = Icons.Rounded.FolderOpen,
                                label = "文件目录",
                                selected = canHighlightNav &&
                                    destination is AppDestination.WebDavFiles &&
                                    activePinnedDir == null,
                                onClick = onOpenWebDavBrowser
                            )
                        }

                        if (pinnedDirsOrdered.isNotEmpty()) {
                            item(key = "webdav_pinned_header", contentType = "nav_section_header") {
                                NavSectionHeader(
                                    title = "固定捷径",
                                    topPadding = 12.dp
                                )
                            }
                            items(
                                items = pinnedDirsOrdered,
                                key = { "webdav_pin_$it" },
                                contentType = { "nav_item" }
                            ) { pinPath ->
                                NavRailItem(
                                    icon = Icons.Rounded.PushPin,
                                    label = pinnedShortcutLabels[pinPath]
                                        ?: pinPath.substringAfterLast('/').ifBlank { pinPath },
                                    selected = canHighlightNav && activePinnedDir == pinPath,
                                    onClick = { onOpenWebDavShortcut(pinPath) }
                                )
                            }
                        }
                    } else {
                        item(key = "nav_emby_home", contentType = "nav_item") {
                            NavRailItem(
                                icon = Icons.Rounded.Home,
                                label = "首页",
                                selected = canHighlightNav && destination is AppDestination.Home,
                                onClick = onSelectHome
                            )
                        }
                        item(key = "nav_emby_movies", contentType = "nav_item") {
                            NavRailItem(
                                icon = Icons.Rounded.Movie,
                                label = "电影",
                                selected = canHighlightNav && destination is AppDestination.Movies,
                                onClick = onSelectMovies
                            )
                        }
                        item(key = "nav_emby_shows", contentType = "nav_item") {
                            NavRailItem(
                                icon = Icons.Rounded.LiveTv,
                                label = "剧集",
                                selected = canHighlightNav && destination is AppDestination.Shows,
                                onClick = onSelectShows
                            )
                        }

                        if (state.libraries.isNotEmpty()) {
                            item(key = "emby_libs_header", contentType = "nav_section_header") {
                                NavSectionHeader(title = "媒体库")
                            }
                            items(
                                items = state.libraries,
                                key = { "emby_lib_${it.id}" },
                                contentType = { "nav_item" }
                            ) { library ->
                                NavRailItem(
                                    icon = libraryIcon(library),
                                    label = library.name,
                                    selected = canHighlightNav && destination == AppDestination.Library(library.id),
                                    onClick = { onSelectLibrary(library.id) }
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = SpatialPalette.DividerHairline)

            // 底部极简悬浮胶囊：空间环境切换 + 设置
            Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                AnimatedVisibility(
                    visible = envPickerExpanded,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(NavPickerCardShape)
                            .background(SpatialPalette.ElevatedGlass)
                            .border(0.9.dp, SpatialPalette.GlassRimBrush, NavPickerCardShape)
                            .padding(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        EnvironmentMode.entries.forEach { mode ->
                            EnvironmentQuickOptionRow(
                                mode = mode,
                                selected = state.environmentMode == mode,
                                onClick = {
                                    envPickerExpanded = false
                                    onSelectEnvironment(mode)
                                }
                            )
                        }
                    }
                }

                EnvironmentFooterPill(
                    mode = state.environmentMode,
                    expanded = envPickerExpanded,
                    onCycle = onToggleEnvironment,
                    onTogglePicker = { envPickerExpanded = !envPickerExpanded }
                )

                SettingsFooterPill(
                    isSelected = state.showSettings,
                    lanActive = state.lanServerUrl != null,
                    onClick = onOpenSettings
                )
            }
        }
    }
}

@Composable
private fun NavSectionHeader(
    title: String,
    topPadding: Dp = 14.dp
) {
    Text(
        text = title,
        fontSize = 11.5.sp,
        lineHeight = 15.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.7.sp,
        color = SpatialPalette.TextMuted,
        modifier = Modifier.padding(start = 14.dp, top = topPadding, bottom = 4.dp)
    )
}

@Composable
private fun BrandAndServerHeader(
    state: CinemaUiState,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onSwitchServer: (String) -> Unit,
    onOpenSettings: () -> Unit
) {
    val activeServer = state.activeServer
    val isAllLocked = activeServer == null &&
        state.servers.isNotEmpty() &&
        state.hasPrivacyPin &&
        !state.isPrivacyUnlocked
    val isConnecting = activeServer != null &&
        (state.serverConnectionStatus == ServerConnectionStatus.CONNECTING || state.isTestingServer)
    val isFailed = activeServer != null &&
        state.serverConnectionStatus == ServerConnectionStatus.FAILED &&
        !state.isTestingServer
    val isConnected = activeServer != null &&
        state.serverConnectionStatus == ServerConnectionStatus.CONNECTED &&
        !state.isTestingServer

    val hoverState = rememberSpatialHoverState()
    val headerBg = when {
        expanded -> SpatialPalette.HoverGlass
        hoverState.isPressed -> SpatialPalette.PressedGlass
        hoverState.isHovered -> SpatialPalette.HoverGlass
        else -> SpatialPalette.ElevatedGlass
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // 品牌标识行
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(11.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(SpatialPalette.PrimaryButtonBg),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Vrpano,
                    contentDescription = null,
                    tint = SpatialPalette.PrimaryButtonContent,
                    modifier = Modifier.size(21.dp)
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "MiruEX",
                    fontSize = 18.sp,
                    lineHeight = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = SpatialPalette.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    if (isConnecting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(10.dp),
                            strokeWidth = 1.5.dp,
                            color = SpatialPalette.TextPrimary
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        isFailed -> SpatialPalette.DangerRose
                                        isConnected -> SpatialPalette.SuccessMint
                                        isAllLocked -> SpatialPalette.LockAccentAmber
                                        else -> SpatialPalette.TextMuted
                                    }
                                )
                        )
                    }
                    Text(
                        text = when {
                            isConnecting -> "正在连接..."
                            isFailed -> "连接失败"
                            isConnected && activeServer?.type == SourceType.WEBDAV -> "WebDAV"
                            isConnected && activeServer?.type == SourceType.EMBY -> "Emby"
                            activeServer?.type == SourceType.WEBDAV -> "WebDAV · 待连接"
                            activeServer?.type == SourceType.EMBY -> "Emby · 待连接"
                            isAllLocked -> "隐私锁保护中"
                            else -> "未连接片源"
                        },
                        fontSize = 12.sp,
                        lineHeight = 15.sp,
                        color = if (isFailed) SpatialPalette.DangerRose else SpatialPalette.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // 悬浮圆润服务器切换胶囊
        val cardShape = if (expanded) NavPickerCardShape else SpatialPalette.PillShape
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(cardShape)
                .background(headerBg)
                .then(
                    if (isFailed && !hoverState.isHovered && !expanded) {
                        Modifier.border(
                            width = 1.dp,
                            color = SpatialPalette.DangerRose.copy(alpha = 0.58f),
                            shape = cardShape
                        )
                    } else {
                        Modifier.border(
                            width = if (hoverState.isHovered || expanded) 1.25.dp else 0.9.dp,
                            brush = if (hoverState.isHovered || expanded) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
                            shape = cardShape
                        )
                    }
                )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp)
                    .hoverable(hoverState.interactionSource)
                    .clickable(
                        interactionSource = hoverState.interactionSource,
                        indication = null,
                        onClick = onToggleExpand
                    )
                    .padding(horizontal = 15.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                when {
                    isConnecting || state.isTestingServer -> {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = SpatialPalette.TextPrimary
                        )
                    }
                    isAllLocked -> {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = "已锁定",
                            tint = SpatialPalette.LockAccentAmber,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                    else -> {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        isFailed -> SpatialPalette.DangerRose
                                        isConnected -> SpatialPalette.SuccessMint
                                        else -> SpatialPalette.TextMuted
                                    }
                                )
                        )
                    }
                }

                Text(
                    text = when {
                        activeServer != null -> activeServer.name
                        isAllLocked -> "已锁定片源"
                        else -> "添加片源"
                    },
                    fontSize = 14.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Medium,
                    color = SpatialPalette.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                Icon(
                    imageVector = when {
                        activeServer == null && state.servers.isEmpty() -> Icons.Rounded.ChevronRight
                        expanded -> Icons.Rounded.ExpandLess
                        else -> Icons.Rounded.ExpandMore
                    },
                    contentDescription = if (state.servers.isNotEmpty()) "切换服务器" else "添加片源",
                    tint = SpatialPalette.TextSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 8.dp, end = 8.dp, bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    HorizontalDivider(
                        color = SpatialPalette.DividerHairline,
                        modifier = Modifier.padding(bottom = 4.dp)
                    )
                    state.servers.forEach { server ->
                        val isCurrent = activeServer?.id == server.id
                        val isCurrentlyLocked = server.isLocked && state.hasPrivacyPin && !state.isPrivacyUnlocked
                        ServerDropdownOption(
                            label = server.name,
                            typeBadge = if (server.type == SourceType.WEBDAV) "DAV" else "Emby",
                            selected = isCurrent,
                            locked = isCurrentlyLocked,
                            connectionStatus = if (isCurrent) state.serverConnectionStatus else null,
                            isConnecting = isCurrent && isConnecting,
                            onClick = { onSwitchServer(server.id) }
                        )
                    }
                    ServerManageOption(onClick = onOpenSettings)
                }
            }
        }
    }
}

@Composable
private fun ServerDropdownOption(
    label: String,
    typeBadge: String,
    selected: Boolean,
    locked: Boolean,
    connectionStatus: ServerConnectionStatus? = null,
    isConnecting: Boolean = false,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val isCurrentFailed = selected && !isConnecting && connectionStatus == ServerConnectionStatus.FAILED
    val bgColor = when {
        selected -> SpatialPalette.ActiveNavGlassBg
        hoverState.isPressed -> SpatialPalette.PressedNavGlassBg
        hoverState.isHovered -> SpatialPalette.HoverNavGlassBg
        else -> Color.Transparent
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(SpatialPalette.PillShape)
            .background(bgColor)
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        when {
            isConnecting -> {
                CircularProgressIndicator(
                    modifier = Modifier.size(13.dp),
                    strokeWidth = 1.8.dp,
                    color = SpatialPalette.TextPrimary
                )
            }
            locked -> {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = "需要隐私密码",
                    tint = SpatialPalette.LockAccentAmber,
                    modifier = Modifier.size(14.dp)
                )
            }
            isCurrentFailed -> {
                Icon(
                    imageVector = Icons.Rounded.CloudOff,
                    contentDescription = "连接失败，点击重试",
                    tint = SpatialPalette.DangerRose,
                    modifier = Modifier.size(14.dp)
                )
            }
            else -> {
                Icon(
                    imageVector = Icons.Rounded.CloudDone,
                    contentDescription = null,
                    tint = when {
                        selected && connectionStatus == ServerConnectionStatus.CONNECTED -> SpatialPalette.SuccessMint
                        selected -> SpatialPalette.TextPrimary
                        else -> SpatialPalette.TextMuted
                    },
                    modifier = Modifier.size(14.dp)
                )
            }
        }
        Text(
            text = label,
            fontSize = 13.sp,
            lineHeight = 17.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) SpatialPalette.TextPrimary else SpatialPalette.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Surface(
            shape = SpatialPalette.PillShape,
            color = if (isCurrentFailed) SpatialPalette.DangerRose.copy(alpha = 0.16f) else SpatialPalette.SecondaryButtonBg,
            border = BorderStroke(
                0.6.dp,
                if (isCurrentFailed) SpatialPalette.DangerRose.copy(alpha = 0.55f) else SpatialPalette.GlassBorderSubtle
            )
        ) {
            Text(
                text = if (isCurrentFailed) "重连" else typeBadge,
                fontSize = 10.sp,
                lineHeight = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (isCurrentFailed) SpatialPalette.DangerRose else SpatialPalette.TextMuted,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.5.dp)
            )
        }
    }
}

@Composable
private fun ServerManageOption(onClick: () -> Unit) {
    val hoverState = rememberSpatialHoverState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(38.dp)
            .clip(SpatialPalette.PillShape)
            .background(
                when {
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
            .padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Icon(
            imageVector = Icons.Rounded.Add,
            contentDescription = null,
            tint = SpatialPalette.TextPrimary,
            modifier = Modifier.size(15.dp)
        )
        Text(
            text = "管理媒体源",
            fontSize = 13.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.Medium,
            color = SpatialPalette.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun NavRailItem(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val hovered = hoverState.isHovered
    val pressed = hoverState.isPressed
    val shape = SpatialPalette.PillShape
    val bgColor = when {
        selected -> SpatialPalette.ActiveNavGlassBg
        pressed -> SpatialPalette.PressedNavGlassBg
        hovered -> SpatialPalette.HoverNavGlassBg
        else -> Color.Transparent
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(50.dp)
            .spatialHoverScale(
                hovered = hovered,
                pressed = pressed,
                targetScale = 1.028f,
                pressedScale = 0.975f
            )
            .clip(shape)
            .background(bgColor)
            .then(
                when {
                    hovered -> Modifier.border(1.2.dp, SpatialPalette.FocusRimBrush, shape)
                    selected -> Modifier.border(0.9.dp, SpatialPalette.GlassRimBrush, shape)
                    else -> Modifier
                }
            )
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = when {
                    selected || hovered -> SpatialPalette.TextPrimary
                    else -> SpatialPalette.TextSecondary
                },
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = label,
                fontSize = 15.5.sp,
                lineHeight = 20.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = when {
                    selected || hovered -> SpatialPalette.TextPrimary
                    else -> SpatialPalette.TextSecondary
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun EnvironmentFooterPill(
    mode: EnvironmentMode,
    expanded: Boolean,
    onCycle: () -> Unit,
    onTogglePicker: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val expandHover = rememberSpatialHoverState()
    val shape = SpatialPalette.PillShape
    val bgColor = when {
        hoverState.isPressed -> SpatialPalette.PressedGlass
        hoverState.isHovered || expanded -> SpatialPalette.HoverGlass
        else -> SpatialPalette.ElevatedGlass
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .spatialHoverScale(
                hovered = hoverState.isHovered,
                pressed = hoverState.isPressed,
                targetScale = 1.028f,
                pressedScale = 0.975f
            )
            .clip(shape)
            .background(bgColor)
            .border(
                width = if (hoverState.isHovered || expanded) 1.25.dp else 0.9.dp,
                brush = if (hoverState.isHovered || expanded) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
                shape = shape
            )
            .padding(start = 15.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        // 主胶囊区域：点击循环切换 3 种空间播放环境（透视 / 暗化透视 / 氛围模式）
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxSize()
                .hoverable(hoverState.interactionSource)
                .clickable(
                    interactionSource = hoverState.interactionSource,
                    indication = null,
                    onClick = onCycle
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            EnvironmentSwatchOrb(mode = mode, size = 12.dp)
            Text(
                text = "环境",
                fontSize = 13.sp,
                color = SpatialPalette.TextMuted,
                maxLines = 1
            )
            Text(
                text = mode.shortLabel,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = SpatialPalette.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }

        // 右侧轻量展开箭头：展开后可一键直选 3 种空间播放环境
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(if (expandHover.isHovered || expanded) SpatialPalette.SecondaryButtonBg else Color.Transparent)
                .hoverable(expandHover.interactionSource)
                .clickable(
                    interactionSource = expandHover.interactionSource,
                    indication = null,
                    onClick = onTogglePicker
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandMore else Icons.Rounded.ExpandLess,
                contentDescription = "选择空间环境",
                tint = if (expandHover.isHovered || expanded) SpatialPalette.TextPrimary else SpatialPalette.TextMuted,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun EnvironmentQuickOptionRow(
    mode: EnvironmentMode,
    selected: Boolean,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val bgColor = when {
        selected -> SpatialPalette.ActiveNavGlassBg
        hoverState.isPressed -> SpatialPalette.PressedNavGlassBg
        hoverState.isHovered -> SpatialPalette.HoverNavGlassBg
        else -> Color.Transparent
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(38.dp)
            .clip(SpatialPalette.PillShape)
            .background(bgColor)
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        EnvironmentSwatchOrb(mode = mode, size = 11.dp)
        Text(
            text = mode.displayName,
            fontSize = 13.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected || hoverState.isHovered) SpatialPalette.TextPrimary else SpatialPalette.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (selected) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(Color.White)
            )
        }
    }
}

@Composable
private fun SettingsFooterPill(
    isSelected: Boolean,
    lanActive: Boolean,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val hovered = hoverState.isHovered
    val pressed = hoverState.isPressed
    val shape = SpatialPalette.PillShape
    val bgColor = when {
        isSelected -> SpatialPalette.ActiveNavGlassBg
        pressed -> SpatialPalette.PressedGlass
        hovered -> SpatialPalette.HoverGlass
        else -> SpatialPalette.ElevatedGlass
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .spatialHoverScale(
                hovered = hovered,
                pressed = pressed,
                targetScale = 1.028f,
                pressedScale = 0.975f
            )
            .clip(shape)
            .background(bgColor)
            .border(
                width = if (hovered || isSelected) 1.25.dp else 0.9.dp,
                brush = if (hovered || isSelected) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
                shape = shape
            )
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(11.dp)
        ) {
            Icon(
                imageVector = if (lanActive) Icons.Rounded.QrCode2 else Icons.Rounded.Settings,
                contentDescription = null,
                tint = if (isSelected || hovered) SpatialPalette.TextPrimary else SpatialPalette.TextSecondary,
                modifier = Modifier.size(19.dp)
            )
            Text(
                text = "设置",
                fontSize = 14.5.sp,
                lineHeight = 19.sp,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                color = SpatialPalette.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (lanActive) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(SpatialPalette.SuccessMint)
                )
            }
        }
    }
}

@Composable
private fun NavRailHandBackCapsule(
    label: String,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val hovered = hoverState.isHovered
    val pressed = hoverState.isPressed
    val shape = SpatialPalette.PillShape
    val bgColor = when {
        pressed -> SpatialPalette.SecondaryButtonPressedBg
        hovered -> SpatialPalette.PrimaryButtonBg
        else -> Color(0xF025314B)
    }
    val contentColor = if (hovered && !pressed) {
        SpatialPalette.PrimaryButtonContent
    } else {
        SpatialPalette.TextPrimary
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(60.dp)
            .spatialHoverScale(
                hovered = hovered,
                pressed = pressed,
                targetScale = 1.045f,
                pressedScale = 0.96f
            )
            .clip(shape)
            .background(bgColor)
            .border(
                width = if (hovered) 2.dp else 1.4.dp,
                brush = SpatialPalette.FocusRimBrush,
                shape = shape
            )
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = label,
            tint = contentColor,
            modifier = Modifier.size(26.dp)
        )
        Text(
            text = label,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}

private fun libraryIcon(library: MediaLibrary): ImageVector {
    return when (library.collectionType.lowercase()) {
        "all" -> Icons.Rounded.VideoLibrary
        "movies" -> Icons.Rounded.Movie
        "tvshows" -> Icons.Rounded.LiveTv
        "vr", "homevideos", "musicvideos" -> Icons.Rounded.Vrpano
        "boxsets", "playlists" -> Icons.Rounded.VideoLibrary
        else -> Icons.Rounded.Folder
    }
}
