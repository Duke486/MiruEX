package com.spatialmedia.ui.components

import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import com.spatialmedia.domain.Episode
import com.spatialmedia.domain.EpisodeViewMode
import com.spatialmedia.domain.MediaItem
import com.spatialmedia.domain.MediaType
import com.spatialmedia.domain.Season
import com.spatialmedia.domain.StereoLayout
import com.spatialmedia.domain.VideoProjection
import com.spatialmedia.player.VideoProjectionDetector
import com.spatialmedia.ui.theme.SpatialPalette
import java.util.Locale
import kotlin.math.roundToInt

private const val EPISODE_GRID_COLUMNS = 4
private const val EPISODE_COMPACT_COLUMNS = 10

/**
 * Apple TV+ / visionOS 沉浸式影院详情页：
 * - 全幅圆润背景剧照配以丝滑深烟熏暗角过渡，突出影片原色与编辑级排版；
 * - 零卸载底层片库列表，返回瞬间精准还原滚动位置；
 * - 支持纯白胶囊主播放、从头播放、WebDAV 换源匹配（保留 NativeSettingsField 输入法稳定）与三视图分集浏览。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ItemDetailView(
    item: MediaItem,
    seasons: List<Season>,
    selectedSeasonId: String?,
    episodes: List<Episode>,
    isLoading: Boolean,
    onBack: () -> Unit,
    onPlayItem: (MediaItem) -> Unit,
    onSelectSeason: (String) -> Unit,
    onPlayEpisode: (Episode) -> Unit,
    episodeViewMode: EpisodeViewMode = EpisodeViewMode.GRID,
    onUpdateEpisodeViewMode: (EpisodeViewMode) -> Unit = {},
    isWebDavSource: Boolean = false,
    isRematching: Boolean = false,
    onManualRematchTmdb: (itemId: String, tmdbIdInput: String) -> Unit = { _, _ -> }
) {
    val isStandaloneMedia = item.type != MediaType.SERIES
    val techBadges = remember(item.filePath, item.title, item.originalTitle) {
        detectTechBadges(item)
    }
    val detectedFormat = remember(item.filePath, item.title) {
        VideoProjectionDetector.detect(item.filePath ?: item.title)
    }
    var showTmdbRematchBar by remember(item.id) { mutableStateOf(false) }
    var tmdbIdInput by remember(item.id) { mutableStateOf("") }

    Box(modifier = Modifier.fillMaxSize()) {
        // 电影/单视频使用全画幅背景铺满整个空间视口；剧集使用 560dp 高挑头图自然衔接到选集区
        val backdropUrl = item.backdropImageUrl ?: item.primaryImageUrl
        val backdropModel = rememberBoundedImageRequest(backdropUrl, 1280, 720)
        if (backdropModel != null) {
            Box(
                modifier = if (isStandaloneMedia) {
                    Modifier.fillMaxSize()
                } else {
                    Modifier
                        .fillMaxWidth()
                        .height(560.dp)
                        .align(Alignment.TopCenter)
                }
            ) {
                AsyncImage(
                    model = backdropModel,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            if (isStandaloneMedia) {
                                Brush.verticalGradient(
                                    0.0f to Color(0x3611151E),
                                    0.38f to Color(0x8E121621),
                                    0.70f to Color(0xDB121621),
                                    1.0f to Color(0xF611151E)
                                )
                            } else {
                                Brush.verticalGradient(
                                    0.0f to Color(0x3011151E),
                                    0.42f to Color(0x8A131722),
                                    0.78f to Color(0xDE131722),
                                    1.0f to Color(0xFA11151E)
                                )
                            }
                        )
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.horizontalGradient(
                                0.0f to Color(0xCE11151E),
                                0.56f to Color(0x5211151E),
                                1.0f to Color(0x1611151E)
                            )
                        )
                )
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 46.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(if (isStandaloneMedia) 32.dp else 28.dp)
        ) {
            // 顶部极简圆形玻璃返回键 + 右侧简洁作品定位胶囊
            item(key = "detail_top_bar") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    FloatingBackGlassPill(onClick = onBack)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        DetailMetadataPill(
                            text = if (isWebDavSource) "WebDAV 影库" else "Emby 影库"
                        )
                        if (item.played) {
                            Surface(
                                shape = SpatialPalette.PillShape,
                                color = SpatialPalette.SuccessMint.copy(alpha = 0.16f),
                                border = BorderStroke(0.85.dp, SpatialPalette.SuccessMint.copy(alpha = 0.55f))
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.CheckCircle,
                                        contentDescription = null,
                                        tint = SpatialPalette.SuccessMint,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = "已看完",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = SpatialPalette.SuccessMint
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Apple TV+ 电影级主视觉：单影片放大海报与标题呼吸感，剧集保持高挑比例与选集无缝衔接
            item(key = "detail_hero") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(if (isStandaloneMedia) 44.dp else 38.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    val posterShape = SpatialPalette.CardShape
                    Box(
                        modifier = Modifier
                            .width(if (isStandaloneMedia) 268.dp else 228.dp)
                            .aspectRatio(2f / 3f)
                            .clip(posterShape)
                            .background(SpatialPalette.ElevatedGlass)
                            .border(1.1.dp, SpatialPalette.GlassRimBrush, posterShape)
                    ) {
                        val posterModel = rememberBoundedImageRequest(
                            item.primaryImageUrl,
                            if (isStandaloneMedia) 420 else 340,
                            if (isStandaloneMedia) 630 else 510
                        )
                        if (posterModel != null) {
                            AsyncImage(
                                model = posterModel,
                                contentDescription = item.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Movie,
                                    contentDescription = null,
                                    tint = SpatialPalette.TextMuted,
                                    modifier = Modifier.size(56.dp)
                                )
                            }
                        }

                        if (item.progressFraction > 0.01f && !item.played) {
                            LinearProgressIndicator(
                                progress = { item.progressFraction },
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .height(4.dp),
                                color = SpatialPalette.ProgressActive,
                                trackColor = SpatialPalette.ProgressTrack
                            )
                        }
                    }

                    // 右侧详情排版区
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(top = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(if (isStandaloneMedia) 18.dp else 15.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = item.title,
                                style = if (isStandaloneMedia) {
                                    MaterialTheme.typography.displayMedium
                                } else {
                                    MaterialTheme.typography.displaySmall
                                },
                                color = SpatialPalette.TextPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            val altTitle = item.originalTitle?.trim()
                            if (!altTitle.isNullOrBlank() && !altTitle.equals(item.title.trim(), ignoreCase = true)) {
                                Text(
                                    text = altTitle,
                                    fontSize = 16.sp,
                                    lineHeight = 22.sp,
                                    color = SpatialPalette.TextMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        // 克制胶囊元数据芯片行
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            techBadges.forEach { badge ->
                                TechSpecBadge(spec = badge)
                            }
                            if (item.year != null) {
                                DetailMetadataPill(text = item.year.toString(), tabular = true)
                            }
                            if (item.rating != null && item.rating > 0f) {
                                DetailRatingPill(rating = item.rating)
                            }
                            if (item.durationMs > 0L) {
                                DetailMetadataPill(
                                    text = formatChineseDuration(item.durationMs),
                                    tabular = true
                                )
                            }
                            DetailMetadataPill(text = formatMediaTypeChinese(item.type))
                            item.genres.take(5).forEach { genre ->
                                DetailMetadataPill(text = genre)
                            }
                        }

                        // 剧集在头图区展示紧凑简介；电影/单视频将完整简介交由下方大号磨砂剧情卡完整呈现，避免重复与截断
                        if (!isStandaloneMedia && item.overview.isNotBlank()) {
                            Text(
                                text = item.overview,
                                style = MaterialTheme.typography.bodyLarge,
                                color = SpatialPalette.TextSecondary,
                                maxLines = 5,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        // 单影片若已有播放进度，展示精致的续播进度胶囊条
                        if (isStandaloneMedia && item.progressFraction > 0.01f && !item.played && item.durationMs > 0L) {
                            val pct = (item.progressFraction * 100f).roundToInt().coerceIn(1, 99)
                            val remainMs = (item.durationMs - item.positionMs).coerceAtLeast(0L)
                            Surface(
                                modifier = Modifier.fillMaxWidth(0.86f),
                                shape = RoundedCornerShape(16.dp),
                                color = SpatialPalette.ElevatedGlass,
                                border = BorderStroke(0.85.dp, SpatialPalette.GlassBorder)
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 11.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "上次观看至 ${formatTimeMs(item.positionMs)}（$pct%）",
                                            style = tabularNumberStyle(MaterialTheme.typography.labelLarge),
                                            color = SpatialPalette.TextPrimary
                                        )
                                        Text(
                                            text = "剩余 ${formatChineseDuration(remainMs)}",
                                            style = tabularNumberStyle(MaterialTheme.typography.labelMedium),
                                            color = SpatialPalette.TextSecondary
                                        )
                                    }
                                    LinearProgressIndicator(
                                        progress = { item.progressFraction.coerceIn(0f, 1f) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(4.dp)
                                            .clip(SpatialPalette.PillShape),
                                        color = SpatialPalette.ProgressActive,
                                        trackColor = SpatialPalette.ProgressTrack
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(if (isStandaloneMedia) 6.dp else 4.dp))

                        // 主播放胶囊 + 次级玻璃胶囊（从头播放 / 换源匹配 / 返回）
                        val primaryEpisode = episodes.firstOrNull { !it.played } ?: episodes.firstOrNull()
                        val hasProgress = when {
                            item.type == MediaType.SERIES && primaryEpisode != null -> primaryEpisode.positionMs > 0L
                            else -> item.positionMs > 0L
                        }
                        val primaryCtaLabel = when {
                            item.type == MediaType.SERIES && primaryEpisode != null -> {
                                val epTag = "第${primaryEpisode.seasonNumber}季 第${primaryEpisode.episodeNumber}集"
                                if (primaryEpisode.positionMs > 0L) "继续播放 $epTag" else "播放 $epTag"
                            }
                            item.positionMs > 0L -> "继续播放 · ${formatTimeMs(item.positionMs)}"
                            else -> "立即播放"
                        }

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            SpatialPrimaryButton(
                                text = primaryCtaLabel,
                                icon = Icons.Rounded.PlayArrow,
                                enabled = item.type != MediaType.SERIES || primaryEpisode != null,
                                height = 52.dp,
                                horizontalPadding = 30.dp,
                                onClick = {
                                    if (item.type == MediaType.SERIES && primaryEpisode != null) {
                                        onPlayEpisode(primaryEpisode)
                                    } else {
                                        onPlayItem(item)
                                    }
                                }
                            )

                            if (hasProgress) {
                                SpatialSecondaryGlassButton(
                                    text = "从头播放",
                                    icon = Icons.Rounded.Replay,
                                    height = 52.dp,
                                    horizontalPadding = 22.dp,
                                    onClick = {
                                        if (item.type == MediaType.SERIES && primaryEpisode != null) {
                                            onPlayEpisode(primaryEpisode.copy(playbackPositionTicks = 0L))
                                        } else {
                                            onPlayItem(item.copy(playbackPositionTicks = 0L))
                                        }
                                    }
                                )
                            }

                            if (isWebDavSource) {
                                SpatialSecondaryGlassButton(
                                    text = if (isRematching) "匹配中..." else "换源匹配",
                                    icon = Icons.Rounded.AutoAwesome,
                                    enabled = !isRematching,
                                    height = 52.dp,
                                    horizontalPadding = 22.dp,
                                    onClick = { showTmdbRematchBar = !showTmdbRematchBar }
                                )
                            }

                            SpatialSecondaryGlassButton(
                                text = "返回",
                                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                                height = 52.dp,
                                horizontalPadding = 20.dp,
                                onClick = onBack
                            )
                        }

                        if (isWebDavSource && showTmdbRematchBar) {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(22.dp),
                                color = SpatialPalette.ElevatedGlass,
                                border = BorderStroke(1.dp, SpatialPalette.GlassRimBrush)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 14.dp),
                                    verticalAlignment = Alignment.Bottom,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    NativeSettingsField(
                                        value = tmdbIdInput,
                                        onValueChange = { input -> tmdbIdInput = input.filter { it.isDigit() }.take(10) },
                                        label = "手动指定 TMDB ID（覆盖当前海报与简介）",
                                        placeholder = "输入纯数字 ID，例如 693134",
                                        inputType = InputType.TYPE_CLASS_NUMBER,
                                        imeOptions = EditorInfo.IME_ACTION_DONE,
                                        onImeAction = {
                                            if (tmdbIdInput.isNotBlank()) {
                                                onManualRematchTmdb(item.id, tmdbIdInput)
                                                showTmdbRematchBar = false
                                            }
                                        },
                                        modifier = Modifier.weight(1f)
                                    )
                                    SpatialPrimaryButton(
                                        text = "确认匹配",
                                        enabled = !isRematching && tmdbIdInput.isNotBlank(),
                                        height = 48.dp,
                                        horizontalPadding = 20.dp,
                                        onClick = {
                                            onManualRematchTmdb(item.id, tmdbIdInput)
                                            showTmdbRematchBar = false
                                        }
                                    )
                                    SpatialSecondaryGlassButton(
                                        text = "取消",
                                        icon = Icons.Rounded.Close,
                                        height = 48.dp,
                                        horizontalPadding = 16.dp,
                                        onClick = { showTmdbRematchBar = false }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 电影 / 独立视频底部双栏大号空间玻璃卡（完整剧情简介 + 影片规格与播放信息），让 1050dp 全画幅充实通透
            if (isStandaloneMedia) {
                item(key = "standalone_info_grid") {
                    StandaloneMediaShowcaseSection(
                        item = item,
                        techBadges = techBadges,
                        detectedFormatLabel = formatSpatialProjectionLabel(
                            detectedFormat.projection,
                            detectedFormat.stereoLayout
                        ),
                        isWebDavSource = isWebDavSource
                    )
                }
            }

            // 剧集分季胶囊 + 三视图分段胶囊 + 悬浮分集卡片
            if (item.type == MediaType.SERIES) {
                if (seasons.isNotEmpty() || episodes.isNotEmpty()) {
                    item(key = "season_selector") {
                        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = "分季选集",
                                    style = MaterialTheme.typography.headlineSmall,
                                    color = SpatialPalette.TextPrimary
                                )
                                if (episodes.isNotEmpty()) {
                                    Text(
                                        text = "共 ${episodes.size} 集",
                                        style = tabularNumberStyle(MaterialTheme.typography.bodySmall),
                                        color = SpatialPalette.TextMuted
                                    )
                                }
                                if (isLoading && episodes.isNotEmpty()) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(14.dp),
                                        strokeWidth = 1.8.dp,
                                        color = SpatialPalette.TextSecondary
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(16.dp)
                            ) {
                                if (seasons.isNotEmpty()) {
                                    LazyRow(
                                        modifier = Modifier.weight(1f),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        items(seasons, key = { it.id }) { season ->
                                            SeasonCapsuleTab(
                                                season = season,
                                                selected = season.id == selectedSeasonId,
                                                onClick = { onSelectSeason(season.id) }
                                            )
                                        }
                                    }
                                } else {
                                    Spacer(modifier = Modifier.weight(1f))
                                }

                                EpisodeViewModeSegmentedControl(
                                    selectedMode = episodeViewMode,
                                    onSelectMode = onUpdateEpisodeViewMode
                                )
                            }
                        }
                    }
                }

                if (isLoading && episodes.isEmpty()) {
                    item(key = "episodes_loading") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 36.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(
                                color = SpatialPalette.TextPrimary,
                                strokeWidth = 2.4.dp
                            )
                        }
                    }
                } else {
                    when (episodeViewMode) {
                        EpisodeViewMode.GRID -> {
                            val gridRows = episodes.chunked(EPISODE_GRID_COLUMNS)
                            items(
                                items = gridRows,
                                key = { row -> "ep_grid_${row.first().id}" }
                            ) { rowItems ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(18.dp)
                                ) {
                                    rowItems.forEach { episode ->
                                        EpisodeStillGridCard(
                                            episode = episode,
                                            onClick = { onPlayEpisode(episode) },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                    repeat(EPISODE_GRID_COLUMNS - rowItems.size) {
                                        Spacer(modifier = Modifier.weight(1f))
                                    }
                                }
                            }
                        }

                        EpisodeViewMode.LIST -> {
                            items(episodes, key = { "ep_list_${it.id}" }) { episode ->
                                EpisodeCinemaCard(
                                    episode = episode,
                                    onClick = { onPlayEpisode(episode) }
                                )
                            }
                        }

                        EpisodeViewMode.COMPACT -> {
                            val matrixRows = episodes.chunked(EPISODE_COMPACT_COLUMNS)
                            items(
                                items = matrixRows,
                                key = { row -> "ep_matrix_${row.first().id}" }
                            ) { rowItems ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    rowItems.forEach { episode ->
                                        EpisodeCompactMatrixCell(
                                            episode = episode,
                                            onClick = { onPlayEpisode(episode) },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                    repeat(EPISODE_COMPACT_COLUMNS - rowItems.size) {
                                        Spacer(modifier = Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StandaloneMediaShowcaseSection(
    item: MediaItem,
    techBadges: List<TechBadgeSpec>,
    detectedFormatLabel: String,
    isWebDavSource: Boolean
) {
    val cardShape = RoundedCornerShape(26.dp)
    val safeFileName = remember(item.filePath) {
        item.filePath
            ?.trim()
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
            ?.takeIf { it.isNotBlank() }
    }
    val watchStatusLabel = when {
        item.played -> "已观看完成"
        item.progressFraction > 0.01f && item.durationMs > 0L -> {
            val pct = (item.progressFraction * 100f).roundToInt().coerceIn(1, 99)
            "观看至 ${formatTimeMs(item.positionMs)}（$pct%）"
        }
        else -> "尚未观看"
    }
    val specsSummary = if (techBadges.isNotEmpty()) {
        techBadges.joinToString(" · ") { it.label }
    } else {
        "标准规格"
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(24.dp),
        verticalAlignment = Alignment.Top
    ) {
        // 左卡：完整剧情简介 + 题材标签
        Surface(
            modifier = Modifier
                .weight(1.36f)
                .heightIn(min = 340.dp),
            shape = cardShape,
            color = SpatialPalette.ElevatedGlass,
            border = BorderStroke(1.dp, SpatialPalette.GlassRimBrush)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 30.dp, vertical = 26.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                Text(
                    text = "剧情简介",
                    style = MaterialTheme.typography.headlineSmall,
                    color = SpatialPalette.TextPrimary
                )

                Text(
                    text = item.overview.trim().ifBlank {
                        if (isWebDavSource) {
                            "暂无剧情简介。若需补充完整海报、简介与评分，可点击上方「换源匹配」输入 TMDB ID 或在设置中执行刮削。"
                        } else {
                            "媒体服务器暂未提供该作品的剧情简介。"
                        }
                    },
                    fontSize = 16.5.sp,
                    lineHeight = 27.sp,
                    color = if (item.overview.isNotBlank()) SpatialPalette.TextSecondary else SpatialPalette.TextMuted
                )

                if (item.genres.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        item.genres.forEach { genre ->
                            DetailMetadataPill(text = genre)
                        }
                    }
                }
            }
        }

        // 右卡：影片信息与空间放映规格
        Surface(
            modifier = Modifier
                .weight(0.92f)
                .heightIn(min = 340.dp),
            shape = cardShape,
            color = SpatialPalette.ElevatedGlass,
            border = BorderStroke(1.dp, SpatialPalette.GlassRimBrush)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 28.dp, vertical = 26.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Text(
                    text = "影片规格与信息",
                    style = MaterialTheme.typography.headlineSmall,
                    color = SpatialPalette.TextPrimary
                )

                DetailInfoSpecRow(label = "空间投影", value = detectedFormatLabel)
                DetailInfoSpecRow(label = "视频规格", value = specsSummary)
                if (item.durationMs > 0L) {
                    DetailInfoSpecRow(
                        label = "影片时长",
                        value = formatChineseDuration(item.durationMs),
                        tabular = true
                    )
                }
                if (item.year != null) {
                    DetailInfoSpecRow(
                        label = "发行年份",
                        value = "${item.year} 年",
                        tabular = true
                    )
                }
                if (item.rating != null && item.rating > 0f) {
                    DetailInfoSpecRow(
                        label = "观众评分",
                        value = String.format(Locale.US, "%.1f / 10", item.rating),
                        tabular = true
                    )
                }
                DetailInfoSpecRow(label = "观看状态", value = watchStatusLabel, tabular = true)
                DetailInfoSpecRow(
                    label = "片源类型",
                    value = if (isWebDavSource) "WebDAV 影库" else "Emby 影库"
                )
                if (safeFileName != null) {
                    DetailInfoSpecRow(label = "文件名称", value = safeFileName, maxLines = 2)
                }
            }
        }
    }
}

@Composable
private fun DetailInfoSpecRow(
    label: String,
    value: String,
    tabular: Boolean = false,
    maxLines: Int = 1
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            fontSize = 13.5.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.Medium,
            color = SpatialPalette.TextMuted,
            modifier = Modifier.width(74.dp)
        )
        val baseStyle = MaterialTheme.typography.bodyMedium
        Text(
            text = value,
            style = if (tabular) tabularNumberStyle(baseStyle) else baseStyle,
            color = SpatialPalette.TextPrimary,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}

private fun formatSpatialProjectionLabel(
    projection: VideoProjection,
    stereoLayout: StereoLayout
): String {
    val stereoSuffix = when (stereoLayout) {
        StereoLayout.MONO -> ""
        StereoLayout.SIDE_BY_SIDE -> " · 3D 左右 (SBS)"
        StereoLayout.TOP_BOTTOM -> " · 3D 上下 (OU)"
    }
    val base = when (projection) {
        VideoProjection.FLAT_2D -> "2D 影院巨幕"
        VideoProjection.CURVED_2D -> "2D 曲面影院"
        VideoProjection.VR180 -> "VR 180° 半球"
        VideoProjection.VR360 -> "VR 360° 全景"
    }
    return base + stereoSuffix
}

@Composable
private fun FloatingBackGlassPill(onClick: () -> Unit) {
    val hoverState = rememberSpatialHoverState()
    val hovered = hoverState.isHovered
    val pressed = hoverState.isPressed
    val shape = SpatialPalette.PillShape
    val bgColor = when {
        pressed -> SpatialPalette.SecondaryButtonPressedBg
        hovered -> SpatialPalette.SecondaryButtonHoverBg
        else -> SpatialPalette.ElevatedGlass
    }

    Row(
        modifier = Modifier
            .height(44.dp)
            .spatialHoverScale(
                hovered = hovered,
                pressed = pressed,
                targetScale = 1.032f,
                pressedScale = 0.97f
            )
            .clip(shape)
            .background(bgColor)
            .border(
                width = if (hovered) 1.3.dp else 0.9.dp,
                brush = if (hovered) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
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
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = "返回媒体库",
            tint = SpatialPalette.TextPrimary,
            modifier = Modifier.size(18.dp)
        )
        Text(
            text = "返回",
            fontSize = 14.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = SpatialPalette.TextPrimary
        )
    }
}

@Composable
private fun DetailMetadataPill(
    text: String,
    tabular: Boolean = false
) {
    Surface(
        shape = SpatialPalette.PillShape,
        color = SpatialPalette.ElevatedGlass,
        border = BorderStroke(0.8.dp, SpatialPalette.GlassBorder)
    ) {
        val base = MaterialTheme.typography.labelMedium
        Text(
            text = text,
            style = if (tabular) tabularNumberStyle(base) else base,
            color = SpatialPalette.TextSecondary,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
        )
    }
}

@Composable
private fun DetailRatingPill(rating: Float) {
    Surface(
        shape = SpatialPalette.PillShape,
        color = SpatialPalette.BadgeGlassBg,
        border = BorderStroke(0.8.dp, SpatialPalette.GlassBorder)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Star,
                contentDescription = null,
                tint = SpatialPalette.StarGold,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = String.format(Locale.US, "%.1f", rating),
                style = tabularNumberStyle(MaterialTheme.typography.labelMedium),
                fontWeight = FontWeight.SemiBold,
                color = SpatialPalette.TextPrimary
            )
        }
    }
}

@Composable
private fun SeasonCapsuleTab(
    season: Season,
    selected: Boolean,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val hovered = hoverState.isHovered
    val pressed = hoverState.isPressed
    val shape = SpatialPalette.PillShape
    val bgColor = when {
        selected -> SpatialPalette.PrimaryButtonBg
        pressed -> SpatialPalette.SecondaryButtonPressedBg
        hovered -> SpatialPalette.SecondaryButtonHoverBg
        else -> SpatialPalette.ElevatedGlass
    }
    val labelText = if (season.episodeCount > 0 && !season.name.contains("集")) {
        "${season.name} · ${season.episodeCount}集"
    } else {
        season.name
    }

    Box(
        modifier = Modifier
            .height(42.dp)
            .spatialHoverScale(
                hovered = hovered,
                pressed = pressed,
                targetScale = 1.032f,
                pressedScale = 0.97f
            )
            .clip(shape)
            .background(bgColor)
            .border(
                width = if (hovered || selected) 1.25.dp else 0.9.dp,
                brush = if (hovered || selected) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
                shape = shape
            )
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = labelText,
            style = tabularNumberStyle(MaterialTheme.typography.labelLarge),
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) SpatialPalette.PrimaryButtonContent else SpatialPalette.TextSecondary
        )
    }
}

@Composable
private fun EpisodeCinemaCard(
    episode: Episode,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val hovered = hoverState.isHovered
    val pressed = hoverState.isPressed
    val progress = if (episode.runtimeTicks > 0L) {
        (episode.playbackPositionTicks.toFloat() / episode.runtimeTicks).coerceIn(0f, 1f)
    } else {
        0f
    }

    val shape = SpatialPalette.CardShape
    val bgColor = when {
        pressed -> SpatialPalette.PressedGlass
        hovered -> SpatialPalette.HoverGlass
        else -> SpatialPalette.ElevatedGlass
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .spatialHoverLift(
                hovered = hovered,
                pressed = pressed,
                liftDp = 4.dp,
                hoverScale = 1.015f,
                pressedScale = 0.985f,
                shape = shape
            )
            .clip(shape)
            .background(bgColor)
            .border(
                width = if (hovered) 1.4.dp else 0.9.dp,
                brush = if (hovered) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
                shape = shape
            )
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(22.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val thumbShape = RoundedCornerShape(14.dp)
        Box(
            modifier = Modifier
                .width(196.dp)
                .height(110.dp)
                .clip(thumbShape)
                .background(SpatialPalette.DeepGlass)
        ) {
            val episodeThumbModel = rememberBoundedImageRequest(episode.primaryImageUrl, 384, 216)
            if (episodeThumbModel != null) {
                AsyncImage(
                    model = episodeThumbModel,
                    contentDescription = episode.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Movie,
                        contentDescription = null,
                        tint = SpatialPalette.TextMuted,
                        modifier = Modifier.size(34.dp)
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(if (hovered) 0x1A000000 else 0x3D000000))
            )

            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(if (hovered) SpatialPalette.PrimaryButtonBg else SpatialPalette.BadgeGlassBg)
                    .border(
                        width = 1.dp,
                        color = if (hovered) Color.White else Color(0x4DFFFFFF),
                        shape = CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = "播放本集",
                    tint = if (hovered) SpatialPalette.PrimaryButtonContent else SpatialPalette.TextPrimary,
                    modifier = Modifier.size(26.dp)
                )
            }

            if (episode.played) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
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

            if (progress > 0.01f && !episode.played) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(3.5.dp),
                    color = SpatialPalette.ProgressActive,
                    trackColor = SpatialPalette.ProgressTrack
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "第${episode.seasonNumber}季 第${episode.episodeNumber}集",
                    style = tabularNumberStyle(MaterialTheme.typography.labelLarge),
                    color = SpatialPalette.TextPrimary
                )
                if (episode.durationMs > 0L) {
                    Text(
                        text = formatChineseDuration(episode.durationMs),
                        style = tabularNumberStyle(MaterialTheme.typography.bodySmall),
                        color = SpatialPalette.TextMuted
                    )
                }
                if (episode.positionMs > 0L && !episode.played) {
                    Text(
                        text = "· 已看 ${formatTimeMs(episode.positionMs)}",
                        style = tabularNumberStyle(MaterialTheme.typography.bodySmall),
                        color = SpatialPalette.TextSecondary
                    )
                }
            }

            Text(
                text = episode.title,
                style = MaterialTheme.typography.titleLarge,
                color = SpatialPalette.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            if (episode.overview.isNotBlank()) {
                Text(
                    text = episode.overview,
                    style = MaterialTheme.typography.bodyMedium,
                    color = SpatialPalette.TextSecondary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun EpisodeViewModeSegmentedControl(
    selectedMode: EpisodeViewMode,
    onSelectMode: (EpisodeViewMode) -> Unit
) {
    Surface(
        shape = SpatialPalette.PillShape,
        color = SpatialPalette.SegmentedTrackBg,
        border = BorderStroke(0.9.dp, SpatialPalette.GlassRimBrush)
    ) {
        Row(
            modifier = Modifier.padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            EpisodeViewModeOption(
                icon = Icons.Rounded.GridView,
                label = "剧照网格",
                selected = selectedMode == EpisodeViewMode.GRID,
                onClick = { onSelectMode(EpisodeViewMode.GRID) }
            )
            EpisodeViewModeOption(
                icon = Icons.AutoMirrored.Rounded.ViewList,
                label = "详情列表",
                selected = selectedMode == EpisodeViewMode.LIST,
                onClick = { onSelectMode(EpisodeViewMode.LIST) }
            )
            EpisodeViewModeOption(
                icon = Icons.Rounded.Apps,
                label = "选集矩阵",
                selected = selectedMode == EpisodeViewMode.COMPACT,
                onClick = { onSelectMode(EpisodeViewMode.COMPACT) }
            )
        }
    }
}

@Composable
private fun EpisodeViewModeOption(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val shape = SpatialPalette.PillShape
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
            .height(34.dp)
            .spatialHoverScale(
                hovered = hoverState.isHovered && !selected,
                pressed = hoverState.isPressed,
                targetScale = 1.025f,
                pressedScale = 0.97f
            )
            .clip(shape)
            .background(bgColor)
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(15.dp)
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
 * 4 列 16:9 悬浮上浮剧照卡（`18.dp` 圆角 + `1.032f` 悬停抬升 + 顶光镜面焦点边）。
 */
@Composable
private fun EpisodeStillGridCard(
    episode: Episode,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val hoverState = rememberSpatialHoverState()
    val hovered = hoverState.isHovered
    val pressed = hoverState.isPressed
    val progress = if (episode.runtimeTicks > 0L) {
        (episode.playbackPositionTicks.toFloat() / episode.runtimeTicks).coerceIn(0f, 1f)
    } else {
        0f
    }
    val cardShape = SpatialPalette.CardShape

    Column(
        modifier = modifier
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            ),
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .spatialHoverLift(
                    hovered = hovered,
                    pressed = pressed,
                    liftDp = 5.dp,
                    hoverScale = 1.032f,
                    pressedScale = 0.975f,
                    shape = cardShape
                )
                .clip(cardShape)
                .background(SpatialPalette.ElevatedGlass)
                .border(
                    width = if (hovered) 1.4.dp else 0.9.dp,
                    brush = if (hovered) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
                    shape = cardShape
                )
        ) {
            val episodeThumbModel = rememberBoundedImageRequest(episode.primaryImageUrl, 384, 216)
            if (episodeThumbModel != null) {
                AsyncImage(
                    model = episodeThumbModel,
                    contentDescription = episode.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Movie,
                        contentDescription = null,
                        tint = SpatialPalette.TextMuted,
                        modifier = Modifier.size(38.dp)
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color(if (hovered) 0x1A000000 else 0x32000000),
                            0.55f to Color(0x16000000),
                            1.0f to Color(0xCC0B0E16)
                        )
                    )
            )

            if (hovered) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(SpatialPalette.CardHoverSheenBrush)
                )
            }

            Surface(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(10.dp),
                shape = SpatialPalette.PillShape,
                color = SpatialPalette.BadgeGlassBg,
                border = BorderStroke(0.7.dp, SpatialPalette.BadgeGlassBorder)
            ) {
                Text(
                    text = String.format(Locale.US, "E%02d", episode.episodeNumber),
                    style = tabularNumberStyle(MaterialTheme.typography.labelSmall),
                    fontWeight = FontWeight.SemiBold,
                    color = SpatialPalette.TextPrimary,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }

            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                if (episode.durationMs > 0L) {
                    Surface(
                        shape = SpatialPalette.PillShape,
                        color = SpatialPalette.BadgeGlassBg,
                        border = BorderStroke(0.7.dp, SpatialPalette.BadgeGlassBorder)
                    ) {
                        Text(
                            text = formatChineseDuration(episode.durationMs),
                            style = tabularNumberStyle(MaterialTheme.typography.labelSmall),
                            color = SpatialPalette.TextSecondary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
                if (episode.played) {
                    Box(
                        modifier = Modifier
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
            }

            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(if (hovered) SpatialPalette.PrimaryButtonBg else SpatialPalette.BadgeGlassBg)
                    .border(
                        width = 1.dp,
                        color = if (hovered) Color.White else Color(0x4DFFFFFF),
                        shape = CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = "播放本集",
                    tint = if (hovered) SpatialPalette.PrimaryButtonContent else SpatialPalette.TextPrimary,
                    modifier = Modifier.size(25.dp)
                )
            }

            if (progress > 0.01f && !episode.played) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(3.5.dp),
                    color = SpatialPalette.ProgressActive,
                    trackColor = SpatialPalette.ProgressTrack
                )
            }
        }

        Column(
            modifier = Modifier.padding(horizontal = 3.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = episode.title.ifBlank { "第 ${episode.episodeNumber} 集" },
                fontSize = 14.5.sp,
                lineHeight = 19.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (hovered) Color.White else SpatialPalette.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val subText = when {
                episode.positionMs > 0L && !episode.played -> "已看 ${formatTimeMs(episode.positionMs)}"
                episode.overview.isNotBlank() -> episode.overview
                else -> "第${episode.seasonNumber}季 第${episode.episodeNumber}集"
            }
            Text(
                text = subText,
                style = tabularNumberStyle(MaterialTheme.typography.bodySmall),
                color = SpatialPalette.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * 10 列选集矩阵单元（长篇剧集快速秒选）。
 */
@Composable
private fun EpisodeCompactMatrixCell(
    episode: Episode,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val hoverState = rememberSpatialHoverState()
    val hovered = hoverState.isHovered
    val pressed = hoverState.isPressed
    val progress = if (episode.runtimeTicks > 0L) {
        (episode.playbackPositionTicks.toFloat() / episode.runtimeTicks).coerceIn(0f, 1f)
    } else {
        0f
    }
    val cellShape = RoundedCornerShape(14.dp)
    val bgColor = when {
        pressed -> SpatialPalette.PressedGlass
        hovered -> SpatialPalette.PrimaryButtonBg
        else -> SpatialPalette.ElevatedGlass
    }
    val titleColor = if (hovered) SpatialPalette.PrimaryButtonContent else SpatialPalette.TextPrimary
    val subColor = if (hovered) SpatialPalette.PrimaryButtonContent.copy(alpha = 0.72f) else SpatialPalette.TextMuted

    Box(
        modifier = modifier
            .height(68.dp)
            .spatialHoverLift(
                hovered = hovered,
                pressed = pressed,
                liftDp = 4.dp,
                hoverScale = 1.038f,
                pressedScale = 0.96f,
                shape = cellShape
            )
            .clip(cellShape)
            .background(bgColor)
            .border(
                width = if (hovered) 1.4.dp else 0.9.dp,
                brush = if (hovered) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
                shape = cellShape
            )
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 11.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = String.format(Locale.US, "E%02d", episode.episodeNumber),
                    style = tabularNumberStyle(MaterialTheme.typography.titleMedium),
                    fontWeight = FontWeight.Bold,
                    color = titleColor,
                    maxLines = 1
                )
                if (episode.played) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(SpatialPalette.SuccessMint)
                    )
                } else if (hovered) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = SpatialPalette.PrimaryButtonContent,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
            Text(
                text = episode.title.ifBlank { "第 ${episode.episodeNumber} 集" },
                fontSize = 11.5.sp,
                lineHeight = 14.sp,
                color = subColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (progress > 0.01f && !episode.played) {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(2.5.dp),
                color = if (hovered) SpatialPalette.PrimaryButtonContent else SpatialPalette.ProgressActive,
                trackColor = if (hovered) SpatialPalette.PrimaryButtonContent.copy(alpha = 0.25f) else SpatialPalette.ProgressTrack
            )
        }
    }
}
