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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CollectionsBookmark
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import com.spatialmedia.domain.Episode
import com.spatialmedia.domain.EpisodeViewMode
import com.spatialmedia.domain.MediaItem
import com.spatialmedia.domain.MediaPartHelper
import com.spatialmedia.domain.MediaPartItem
import com.spatialmedia.domain.MediaSourceInfo
import com.spatialmedia.domain.MediaStreamInfo
import com.spatialmedia.domain.MediaType
import com.spatialmedia.domain.PosterCardAspect
import com.spatialmedia.domain.Season
import com.spatialmedia.domain.StereoLayout
import com.spatialmedia.domain.VideoProjection
import com.spatialmedia.player.TrackDisplayFormatter
import com.spatialmedia.player.VideoProjectionDetector
import com.spatialmedia.ui.theme.SpatialPalette
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

private const val EPISODE_GRID_COLUMNS = 4
private const val EPISODE_COMPACT_COLUMNS = 10

private val DetailStandaloneVerticalScrimBrush = Brush.verticalGradient(
    0.0f to Color(0x3611151E),
    0.38f to Color(0x8E121621),
    0.70f to Color(0xDB121621),
    1.0f to Color(0xF611151E)
)

private val DetailSeriesVerticalScrimBrush = Brush.verticalGradient(
    0.0f to Color(0x3011151E),
    0.42f to Color(0x8A131722),
    0.78f to Color(0xDE131722),
    1.0f to Color(0xFA11151E)
)

private val DetailHorizontalScrimBrush = Brush.horizontalGradient(
    0.0f to Color(0xCE11151E),
    0.56f to Color(0x5211151E),
    1.0f to Color(0x1611151E)
)

private val EpisodeStillHoveredScrimBrush = Brush.verticalGradient(
    0.0f to Color(0x1A000000),
    0.55f to Color(0x16000000),
    1.0f to Color(0xCC0B0E16)
)

private val EpisodeStillNormalScrimBrush = Brush.verticalGradient(
    0.0f to Color(0x32000000),
    0.55f to Color(0x16000000),
    1.0f to Color(0xCC0B0E16)
)

private val MediaPartCardScrimBrush = Brush.verticalGradient(
    0.0f to Color(0x55080B12),
    0.45f to Color.Transparent,
    1.0f to Color(0xBD080B12)
)

private val DetailInfoCardShape = RoundedCornerShape(26.dp)
private val MediaPartCardShape = RoundedCornerShape(22.dp)
private val DetailRelatedCardShape = RoundedCornerShape(18.dp)
private val EpisodeCompactCellShape = RoundedCornerShape(14.dp)

/**
 * 沉浸式影院详情页：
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
    detailParts: List<MediaPartItem> = emptyList(),
    detailCollections: List<MediaItem> = emptyList(),
    detailSimilarItems: List<MediaItem> = emptyList(),
    posterAspect: PosterCardAspect = PosterCardAspect.PORTRAIT,
    onPlayMediaPart: (MediaPartItem, Boolean) -> Unit = { part, restart ->
        onPlayItem(if (restart) part.item.copy(playbackPositionTicks = 0L) else part.item)
    },
    onOpenCollection: (MediaItem) -> Unit = {},
    onOpenSimilarItem: (MediaItem) -> Unit = {},
    focusedEpisodeId: String? = null,
    episodeViewMode: EpisodeViewMode = EpisodeViewMode.GRID,
    onUpdateEpisodeViewMode: (EpisodeViewMode) -> Unit = {},
    isWebDavSource: Boolean = false,
    isRematching: Boolean = false,
    onManualRematchTmdb: (itemId: String, tmdbIdInput: String) -> Unit = { _, _ -> }
) {
    val isStandaloneMedia = item.type != MediaType.SERIES
    val hasMultiParts = detailParts.size >= 2
    val techBadges = remember(item.filePath, item.title, item.originalTitle) {
        detectTechBadges(item)
    }
    val detectedFormat = remember(item.filePath, item.title) {
        VideoProjectionDetector.detect(item.filePath ?: item.title)
    }
    var showTmdbRematchBar by remember(item.id) { mutableStateOf(false) }
    var tmdbIdInput by remember(item.id) { mutableStateOf("") }
    val detailPartIds = remember(detailParts) { detailParts.map { it.item.id } }
    var inspectedPartId by remember(item.id, detailPartIds) {
        mutableStateOf(detailParts.firstOrNull()?.item?.id ?: item.id)
    }
    val episodeGridRows = remember(episodes, episodeViewMode) {
        if (episodeViewMode == EpisodeViewMode.GRID) episodes.chunked(EPISODE_GRID_COLUMNS) else emptyList()
    }
    val episodeCompactRows = remember(episodes, episodeViewMode) {
        if (episodeViewMode == EpisodeViewMode.COMPACT) episodes.chunked(EPISODE_COMPACT_COLUMNS) else emptyList()
    }
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val showScrollToTop by remember(listState) {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 220
        }
    }
    var autoScrolledKey by remember(item.id, focusedEpisodeId) { mutableStateOf<String?>(null) }

    LaunchedEffect(item.id, focusedEpisodeId, episodes, episodeViewMode, hasMultiParts) {
        val targetEpId = focusedEpisodeId?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        if (item.type != MediaType.SERIES || episodes.isEmpty()) return@LaunchedEffect
        val epIndex = episodes.indexOfFirst { it.id == targetEpId }
        if (epIndex < 0) return@LaunchedEffect
        val scrollKey = "${item.id}:$targetEpId:${episodes.size}:$hasMultiParts"
        if (autoScrolledKey == scrollKey) return@LaunchedEffect
        autoScrolledKey = scrollKey

        // 动态计算前序列表项数量：detail_top_bar + detail_hero + 可选 media_parts_selector (+ 可选 season_selector)
        val seasonSelectorIndex = 2 + if (hasMultiParts) 1 else 0
        val hasSeasonSelector = seasons.isNotEmpty() || episodes.isNotEmpty()
        val episodesStartIndex = seasonSelectorIndex + if (hasSeasonSelector) 1 else 0
        val episodeRowIndex = when (episodeViewMode) {
            EpisodeViewMode.GRID -> epIndex / EPISODE_GRID_COLUMNS
            EpisodeViewMode.LIST -> epIndex
            EpisodeViewMode.COMPACT -> epIndex / EPISODE_COMPACT_COLUMNS
        }
        val targetListIndex = if (episodeRowIndex == 0) {
            seasonSelectorIndex
        } else {
            episodesStartIndex + episodeRowIndex
        }
        listState.animateScrollToItem(
            index = targetListIndex,
            scrollOffset = if (episodeRowIndex == 0) -24 else -110
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // 电影/单视频使用全画幅背景铺满整个空间视口；剧集使用 560dp 高挑头图自然衔接到选集区
        val backdropUrl = item.backdropImageUrl ?: item.primaryImageUrl
        val backdropModel = rememberBoundedImageRequest(backdropUrl, 960, 540)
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
                                DetailStandaloneVerticalScrimBrush
                            } else {
                                DetailSeriesVerticalScrimBrush
                            }
                        )
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(DetailHorizontalScrimBrush)
                )
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 46.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(if (isStandaloneMedia) 32.dp else 28.dp)
        ) {
            // 顶部占位栏（左侧留空给始终固定在统一左上角坐标的返回按钮，右侧展示作品来源与看完状态）
            item(key = "detail_top_bar", contentType = "detail_top_bar") {
                val handMode = LocalHandTrackingActive.current
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(fixedBackTopBarHeight(handMode)),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Spacer(modifier = Modifier.width(fixedBackReservedWidth(handMode)))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (hasMultiParts) {
                            Surface(
                                shape = SpatialPalette.PillShape,
                                color = SpatialPalette.ActiveNavGlassBg,
                                border = BorderStroke(0.95.dp, SpatialPalette.FocusRimBrush)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Album,
                                        contentDescription = null,
                                        tint = SpatialPalette.TextPrimary,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = "多盘作品 · 共 ${detailParts.size} 盘",
                                        style = tabularNumberStyle(MaterialTheme.typography.labelMedium),
                                        color = SpatialPalette.TextPrimary
                                    )
                                }
                            }
                        }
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

            // 电影级主视觉：单影片放大海报与标题呼吸感，剧集保持高挑比例与选集无缝衔接
            item(key = "detail_hero", contentType = "detail_hero") {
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
                                style = MaterialTheme.typography.displaySmall,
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

                        val primaryPart = remember(detailParts) {
                            detailParts.firstOrNull { it.item.positionMs > 0L && !it.item.played }
                                ?: detailParts.firstOrNull { !it.item.played }
                                ?: detailParts.firstOrNull()
                        }

                        // 单影片或多盘主续播分盘若已有播放进度，展示精致的续播进度胶囊条
                        val progressTargetItem = if (hasMultiParts && primaryPart != null) primaryPart.item else item
                        val progressPrefix = if (hasMultiParts && primaryPart != null) "${primaryPart.badgeLabel} · " else ""
                        if (isStandaloneMedia && progressTargetItem.progressFraction > 0.01f && !progressTargetItem.played && progressTargetItem.durationMs > 0L) {
                            val pct = (progressTargetItem.progressFraction * 100f).roundToInt().coerceIn(1, 99)
                            val remainMs = (progressTargetItem.durationMs - progressTargetItem.positionMs).coerceAtLeast(0L)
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
                                            text = "${progressPrefix}上次观看至 ${formatTimeMs(progressTargetItem.positionMs)}（$pct%）",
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
                                        progress = { progressTargetItem.progressFraction.coerceIn(0f, 1f) },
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

                        // 主播放胶囊 + 次级玻璃胶囊（智能感知多 CD 选盘与剧集续播；返回按钮统一固定在左上角）
                        val focusedEpisode = remember(episodes, focusedEpisodeId) {
                            focusedEpisodeId?.let { id -> episodes.firstOrNull { it.id == id } }
                        }
                        val primaryEpisode = remember(episodes, focusedEpisode) {
                            focusedEpisode
                                ?: episodes.firstOrNull { !it.played }
                                ?: episodes.firstOrNull()
                        }
                        val hasProgress = when {
                            item.type == MediaType.SERIES && primaryEpisode != null -> primaryEpisode.positionMs > 0L
                            hasMultiParts && primaryPart != null -> primaryPart.item.positionMs > 0L
                            else -> item.positionMs > 0L
                        }
                        val primaryCtaLabel = when {
                            item.type == MediaType.SERIES && primaryEpisode != null -> {
                                val epTag = "第${primaryEpisode.seasonNumber}季 第${primaryEpisode.episodeNumber}集"
                                if (primaryEpisode.positionMs > 0L) "继续播放 $epTag" else "播放 $epTag"
                            }
                            hasMultiParts && primaryPart != null -> {
                                if (primaryPart.item.positionMs > 0L) {
                                    "继续播放 ${primaryPart.badgeLabel} · ${formatTimeMs(primaryPart.item.positionMs)}"
                                } else {
                                    "播放 ${primaryPart.badgeLabel}"
                                }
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
                                    when {
                                        item.type == MediaType.SERIES && primaryEpisode != null -> onPlayEpisode(primaryEpisode)
                                        hasMultiParts && primaryPart != null -> onPlayMediaPart(primaryPart, false)
                                        else -> onPlayItem(item)
                                    }
                                }
                            )

                            if (hasProgress) {
                                SpatialSecondaryGlassButton(
                                    text = if (hasMultiParts && primaryPart != null) "从头播放 ${primaryPart.badgeLabel}" else "从头播放",
                                    icon = Icons.Rounded.Replay,
                                    height = 52.dp,
                                    horizontalPadding = 22.dp,
                                    onClick = {
                                        when {
                                            item.type == MediaType.SERIES && primaryEpisode != null ->
                                                onPlayEpisode(primaryEpisode.copy(playbackPositionTicks = 0L))
                                            hasMultiParts && primaryPart != null ->
                                                onPlayMediaPart(primaryPart, true)
                                            else -> onPlayItem(item.copy(playbackPositionTicks = 0L))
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

            // 平权多 CD / 多分段选盘区（VR 多 CD 影片核心体验：CD1 / CD2 / CD3 完全平等，类选集一键直播与连播）
            if (hasMultiParts) {
                item(key = "media_parts_selector", contentType = "media_parts_selector") {
                    MediaPartsSelectorSection(
                        parts = detailParts,
                        parentItem = item,
                        onPlayPart = { part -> onPlayMediaPart(part, false) }
                    )
                }
            }

            // 电影 / 独立视频：剧情简介 + 结构化媒体信息（支持按 CD 切换查看编码详情）
            if (isStandaloneMedia) {
                item(key = "standalone_info_grid", contentType = "standalone_info_grid") {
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

                val inspectedItem = detailParts.firstOrNull { it.item.id == inspectedPartId }?.item ?: item
                if (inspectedItem.mediaSources.isNotEmpty() || !inspectedItem.filePath.isNullOrBlank()) {
                    item(key = "media_technical_info", contentType = "media_technical_info") {
                        MediaInfoSection(
                            inspectedItem = inspectedItem,
                            parts = detailParts,
                            selectedPartId = inspectedItem.id,
                            onSelectPart = { partId -> inspectedPartId = partId }
                        )
                    }
                }
            }

            // 剧集分季胶囊 + 三视图分段胶囊 + 悬浮分集卡片
            if (item.type == MediaType.SERIES) {
                if (seasons.isNotEmpty() || episodes.isNotEmpty()) {
                    item(key = "season_selector", contentType = "season_selector") {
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
                                        items(
                                            items = seasons,
                                            key = { it.id },
                                            contentType = { "season_tab" }
                                        ) { season ->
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
                    item(key = "episodes_loading", contentType = "episodes_loading") {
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
                            items(
                                items = episodeGridRows,
                                key = { row -> "ep_grid_${row.first().id}" },
                                contentType = { "episode_grid_row" }
                            ) { rowItems ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(18.dp)
                                ) {
                                    rowItems.forEach { episode ->
                                        EpisodeStillGridCard(
                                            episode = episode,
                                            isFocused = episode.id == focusedEpisodeId,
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
                            items(
                                items = episodes,
                                key = { "ep_list_${it.id}" },
                                contentType = { "episode_list_card" }
                            ) { episode ->
                                EpisodeCinemaCard(
                                    episode = episode,
                                    isFocused = episode.id == focusedEpisodeId,
                                    onClick = { onPlayEpisode(episode) }
                                )
                            }
                        }

                        EpisodeViewMode.COMPACT -> {
                            items(
                                items = episodeCompactRows,
                                key = { row -> "ep_matrix_${row.first().id}" },
                                contentType = { "episode_compact_row" }
                            ) { rowItems ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    rowItems.forEach { episode ->
                                        EpisodeCompactMatrixCell(
                                            episode = episode,
                                            isFocused = episode.id == focusedEpisodeId,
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

            // 所属合集（BoxSet）：横向卡片列表，点击可展开合集浏览全部作品
            if (detailCollections.isNotEmpty()) {
                item(key = "detail_collections_section", contentType = "detail_collections_section") {
                    ItemCollectionsSection(
                        collections = detailCollections,
                        onOpenCollection = onOpenCollection
                    )
                }
            }

            // 其他类似（Similar）：横向推荐列表，点击推入详情栈并支持逐级返回
            if (detailSimilarItems.isNotEmpty()) {
                item(key = "detail_similar_section", contentType = "detail_similar_section") {
                    SimilarItemsSection(
                        items = detailSimilarItems,
                        posterAspect = posterAspect,
                        onOpenItem = onOpenSimilarItem
                    )
                }
            }

            item(key = "detail_bottom_spacer", contentType = "detail_bottom_spacer") {
                Spacer(modifier = Modifier.height(64.dp))
            }
        }

        // 左上角统一坐标固定大号「返回」毛玻璃胶囊，绝不随滚动移位
        FixedTopLeftBackButton(
            onClick = onBack,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = FIXED_BACK_START_PADDING, top = FIXED_BACK_TOP_PADDING)
        )

        // 右下角大号悬浮「回顶部」毛玻璃胶囊
        FloatingScrollToTopButton(
            visible = showScrollToTop,
            onClick = {
                coroutineScope.launch {
                    listState.animateScrollToItem(0)
                }
            },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 28.dp, bottom = 24.dp)
        )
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
    val cardShape = DetailInfoCardShape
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
    isFocused: Boolean = false,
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
        isFocused -> SpatialPalette.ActiveNavGlassBg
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
                width = when {
                    hovered -> 1.5.dp
                    isFocused -> 1.8.dp
                    else -> 0.9.dp
                },
                brush = if (hovered || isFocused) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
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
                if (isFocused) {
                    Surface(
                        shape = SpatialPalette.PillShape,
                        color = SpatialPalette.PrimaryButtonBg
                    ) {
                        Text(
                            text = "上次观看",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = SpatialPalette.PrimaryButtonContent,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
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
    isFocused: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val hoverState = rememberSpatialHoverState()
    val hovered = hoverState.isHovered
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
                    hoverState = hoverState,
                    liftDp = 5.dp,
                    hoverScale = 1.032f,
                    pressedScale = 0.975f,
                    shape = cardShape
                )
                .clip(cardShape)
                .background(SpatialPalette.ElevatedGlass)
                .spatialHoverBorderAndSheen(
                    hoverState = hoverState,
                    shape = cardShape,
                    selected = isFocused,
                    drawSheen = true,
                    normalBorderWidth = 0.9.dp,
                    focusedBorderWidth = if (isFocused && !hovered) 2.dp else 1.5.dp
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
                        if (hovered) EpisodeStillHoveredScrimBrush else EpisodeStillNormalScrimBrush
                    )
            )

            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Surface(
                    shape = SpatialPalette.PillShape,
                    color = if (isFocused) SpatialPalette.PrimaryButtonBg else SpatialPalette.BadgeGlassBg,
                    border = BorderStroke(0.7.dp, if (isFocused) Color.White else SpatialPalette.BadgeGlassBorder)
                ) {
                    Text(
                        text = String.format(Locale.US, "E%02d", episode.episodeNumber),
                        style = tabularNumberStyle(MaterialTheme.typography.labelSmall),
                        fontWeight = FontWeight.SemiBold,
                        color = if (isFocused) SpatialPalette.PrimaryButtonContent else SpatialPalette.TextPrimary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
                if (isFocused) {
                    Surface(
                        shape = SpatialPalette.PillShape,
                        color = SpatialPalette.PrimaryButtonBg
                    ) {
                        Text(
                            text = "上次观看",
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = SpatialPalette.PrimaryButtonContent,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                        )
                    }
                }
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
    isFocused: Boolean = false,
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
    val cellShape = EpisodeCompactCellShape
    val bgColor = when {
        pressed -> SpatialPalette.PressedGlass
        hovered || isFocused -> SpatialPalette.PrimaryButtonBg
        else -> SpatialPalette.ElevatedGlass
    }
    val titleColor = if (hovered || isFocused) SpatialPalette.PrimaryButtonContent else SpatialPalette.TextPrimary
    val subColor = if (hovered || isFocused) SpatialPalette.PrimaryButtonContent.copy(alpha = 0.72f) else SpatialPalette.TextMuted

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
                width = if (hovered || isFocused) 1.6.dp else 0.9.dp,
                brush = if (hovered || isFocused) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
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

/**
 * 平权多 CD / 多分段选盘区（CD1 / CD2 / CD3 完全平等，类选集体验，点击任意盘即播并自动排入连播队列）。
 */
@Composable
private fun MediaPartsSelectorSection(
    parts: List<MediaPartItem>,
    parentItem: MediaItem,
    onPlayPart: (MediaPartItem) -> Unit
) {
    val columns = when {
        parts.size <= 2 -> 2
        parts.size == 3 -> 3
        else -> 4
    }
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Album,
                contentDescription = null,
                tint = SpatialPalette.TextPrimary,
                modifier = Modifier.size(24.dp)
            )
            Text(
                text = "分段选盘",
                style = MaterialTheme.typography.headlineSmall,
                color = SpatialPalette.TextPrimary
            )
            Text(
                text = "共 ${parts.size} 盘 · 点击任意 CD 播放并支持自动连播",
                style = tabularNumberStyle(MaterialTheme.typography.bodyMedium),
                color = SpatialPalette.TextMuted
            )
        }

        val rows = remember(parts, columns) { parts.chunked(columns) }
        Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
            rows.forEach { rowItems ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    rowItems.forEach { part ->
                        MediaPartEqualCard(
                            part = part,
                            parentItem = parentItem,
                            onClick = { onPlayPart(part) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    repeat(columns - rowItems.size) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaPartEqualCard(
    part: MediaPartItem,
    parentItem: MediaItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val hoverState = rememberSpatialHoverState()
    val hovered = hoverState.isHovered
    val pressed = hoverState.isPressed
    val cardShape = MediaPartCardShape
    val partItem = part.item
    val imageUrl = partItem.thumbImageUrl
        ?: partItem.backdropImageUrl
        ?: partItem.primaryImageUrl
        ?: parentItem.backdropImageUrl
        ?: parentItem.primaryImageUrl
    val thumbModel = rememberBoundedImageRequest(imageUrl, 540, 304)
    val displayTitle = remember(partItem.filePath, partItem.title, parentItem.title, part.badgeLabel) {
        partItem.filePath
            ?.substringBefore('?')
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
            ?.substringBeforeLast('.')
            ?.let { raw -> runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw) }
            ?.takeIf { it.isNotBlank() }
            ?: partItem.title.ifBlank { "${parentItem.title} · ${part.badgeLabel}" }
    }
    val metaLine = remember(
        partItem.progressFraction,
        partItem.played,
        partItem.positionMs,
        partItem.durationMs,
        partItem.mediaSources
    ) {
        val sizeText = partItem.mediaSources.firstOrNull()?.sizeBytes?.let { formatBytesReadable(it) }
        buildList {
            if (partItem.progressFraction > 0.01f && !partItem.played && partItem.durationMs > 0L) {
                add("已看至 ${formatTimeMs(partItem.positionMs)}")
            } else if (partItem.durationMs > 0L) {
                add(formatChineseDuration(partItem.durationMs))
            }
            val videoStream = partItem.mediaSources.firstOrNull()?.streams
                ?.firstOrNull { it.type.equals("Video", ignoreCase = true) }
            if (videoStream?.width != null && videoStream.height != null) {
                add("${videoStream.width}×${videoStream.height}")
            }
            if (!sizeText.isNullOrBlank()) {
                add(sizeText)
            }
        }.joinToString(" · ")
    }

    Column(
        modifier = modifier
            .spatialHoverScale(
                hovered = hovered,
                pressed = pressed,
                targetScale = 1.032f,
                pressedScale = 0.98f
            )
            .clip(cardShape)
            .background(
                when {
                    pressed -> SpatialPalette.SecondaryButtonPressedBg
                    hovered -> SpatialPalette.SecondaryButtonHoverBg
                    else -> SpatialPalette.ElevatedGlass
                }
            )
            .border(
                width = if (hovered) 1.7.dp else 1.dp,
                brush = if (hovered) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
                shape = cardShape
            )
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            )
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .background(SpatialPalette.ElevatedGlass)
        ) {
            if (thumbModel != null) {
                AsyncImage(
                    model = thumbModel,
                    contentDescription = displayTitle,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.Movie,
                        contentDescription = null,
                        tint = SpatialPalette.TextMuted,
                        modifier = Modifier.size(40.dp)
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MediaPartCardScrimBrush)
            )

            // 左上角醒目平权盘号胶囊（CD1 / CD2 / CD3）
            Surface(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(12.dp),
                shape = SpatialPalette.PillShape,
                color = if (hovered) SpatialPalette.PrimaryButtonBg else Color(0xE0111622),
                border = BorderStroke(1.dp, SpatialPalette.GlassRimBrush)
            ) {
                Text(
                    text = part.badgeLabel,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (hovered) SpatialPalette.PrimaryButtonContent else SpatialPalette.TextPrimary,
                    modifier = Modifier.padding(horizontal = 13.dp, vertical = 4.5.dp)
                )
            }

            // 右上角已看完 / 时长标签
            if (partItem.played) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(12.dp),
                    shape = SpatialPalette.PillShape,
                    color = Color(0xD90E1C16),
                    border = BorderStroke(0.9.dp, SpatialPalette.SuccessMint.copy(alpha = 0.65f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = SpatialPalette.SuccessMint,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "已看完",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = SpatialPalette.SuccessMint
                        )
                    }
                }
            } else if (partItem.durationMs > 0L) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(12.dp),
                    shape = SpatialPalette.PillShape,
                    color = Color(0xCC0D111A)
                ) {
                    Text(
                        text = formatChineseDuration(partItem.durationMs),
                        style = tabularNumberStyle(MaterialTheme.typography.labelMedium),
                        color = SpatialPalette.TextPrimary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            // 居中柔和播放徽标（悬停放大）
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(if (hovered) 56.dp else 48.dp)
                    .clip(CircleShape)
                    .background(if (hovered) SpatialPalette.PrimaryButtonBg else Color(0xBF121723))
                    .border(1.2.dp, SpatialPalette.GlassRimBrush, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = "播放 ${part.badgeLabel}",
                    tint = if (hovered) SpatialPalette.PrimaryButtonContent else SpatialPalette.TextPrimary,
                    modifier = Modifier.size(30.dp)
                )
            }

            if (partItem.progressFraction > 0.01f && !partItem.played) {
                LinearProgressIndicator(
                    progress = { partItem.progressFraction },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(4.dp),
                    color = SpatialPalette.ProgressActive,
                    trackColor = SpatialPalette.ProgressTrack
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 13.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Text(
                text = displayTitle,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = SpatialPalette.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (metaLine.isNotEmpty()) {
                Text(
                    text = metaLine,
                    style = tabularNumberStyle(MaterialTheme.typography.bodySmall),
                    color = SpatialPalette.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/**
 * 结构化「媒体信息」区（对齐 Emby 媒体信息卡：脱敏路径、封装/大小/添加时间 + 视频/音频/字幕详细编码卡，多 CD 支持按盘切换查看）。
 */
@Composable
private fun MediaInfoSection(
    inspectedItem: MediaItem,
    parts: List<MediaPartItem>,
    selectedPartId: String,
    onSelectPart: (String) -> Unit
) {
    val cardShape = DetailInfoCardShape
    val primarySource: MediaSourceInfo? = inspectedItem.mediaSources.firstOrNull()
    val displayPath = remember(primarySource?.path, inspectedItem.filePath) {
        MediaPartHelper.sanitizePathForDisplay(primarySource?.path ?: inspectedItem.filePath)
    }
    val videoStreams = remember(primarySource) {
        primarySource?.streams?.filter { it.type.equals("Video", ignoreCase = true) }.orEmpty()
    }
    val audioStreams = remember(primarySource) {
        primarySource?.streams?.filter { it.type.equals("Audio", ignoreCase = true) }.orEmpty()
    }
    val subtitleStreams = remember(primarySource) {
        primarySource?.streams?.filter { it.type.equals("Subtitle", ignoreCase = true) }.orEmpty()
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "媒体信息",
                    style = MaterialTheme.typography.headlineSmall,
                    color = SpatialPalette.TextPrimary
                )
                if (parts.size >= 2) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        parts.forEach { part ->
                            val selected = part.item.id == selectedPartId
                            Surface(
                                shape = SpatialPalette.PillShape,
                                color = if (selected) SpatialPalette.PrimaryButtonBg else SpatialPalette.SecondaryButtonBg,
                                border = BorderStroke(
                                    width = if (selected) 1.2.dp else 0.9.dp,
                                    brush = if (selected) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush
                                ),
                                modifier = Modifier
                                    .clip(SpatialPalette.PillShape)
                                    .clickable { onSelectPart(part.item.id) }
                            ) {
                                Text(
                                    text = part.badgeLabel,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (selected) SpatialPalette.PrimaryButtonContent else SpatialPalette.TextPrimary,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }
            }

            // 文件路径与基础元数据摘要（已自动剥离 URL 内嵌账密）
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!displayPath.isNullOrBlank()) {
                    Text(
                        text = displayPath,
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        color = SpatialPalette.TextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                val summaryItems = remember(primarySource, inspectedItem.dateCreated) {
                    buildList {
                        primarySource?.container?.trim()?.takeIf { it.isNotEmpty() }?.let {
                            add(it.uppercase(Locale.US))
                        }
                        primarySource?.sizeBytes?.takeIf { it > 0L }?.let {
                            add(formatBytesReadable(it))
                        }
                        primarySource?.bitrate?.takeIf { it > 0L }?.let {
                            add(formatBitrateReadable(it))
                        }
                        formatDateCreatedReadable(inspectedItem.dateCreated)?.let {
                            add("添加于 $it")
                        }
                    }
                }
                if (summaryItems.isNotEmpty()) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        summaryItems.forEach { label ->
                            DetailMetadataPill(text = label, tabular = true)
                        }
                    }
                }
            }

            // 视频 / 音频 / 字幕 详细编码卡片行
            val streamCards = buildList<@Composable (Modifier) -> Unit> {
                videoStreams.forEachIndexed { idx, stream ->
                    add { mod ->
                        MediaStreamDetailCard(
                            icon = Icons.Rounded.Videocam,
                            sectionTitle = if (videoStreams.size > 1) "视频 #${idx + 1}" else "视频",
                            rows = buildVideoStreamRows(stream),
                            modifier = mod
                        )
                    }
                }
                audioStreams.forEachIndexed { idx, stream ->
                    add { mod ->
                        MediaStreamDetailCard(
                            icon = Icons.Rounded.GraphicEq,
                            sectionTitle = if (audioStreams.size > 1) "音频 #${idx + 1}" else "音频",
                            rows = buildAudioStreamRows(stream),
                            modifier = mod
                        )
                    }
                }
                if (subtitleStreams.isNotEmpty()) {
                    add { mod ->
                        MediaStreamDetailCard(
                            icon = Icons.Rounded.Subtitles,
                            sectionTitle = "字幕（${subtitleStreams.size}）",
                            rows = subtitleStreams.take(6).mapIndexed { idx, st ->
                                val lang = TrackDisplayFormatter.localizedLanguageName(st.language)
                                    ?: st.language
                                    ?: "轨道 ${idx + 1}"
                                val desc = listOfNotNull(
                                    st.displayTitle?.takeIf { it.isNotBlank() } ?: st.title?.takeIf { it.isNotBlank() },
                                    st.codec?.uppercase(Locale.US),
                                    if (st.isExternal) "外挂" else "内封"
                                ).distinct().joinToString(" · ")
                                lang to desc.ifBlank { "字幕" }
                            },
                            modifier = mod
                        )
                    }
                }
            }

            if (streamCards.isNotEmpty()) {
                val cardRows = streamCards.chunked(3)
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    cardRows.forEach { rowBuilders ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            rowBuilders.forEach { builder ->
                                builder(Modifier.weight(1f))
                            }
                            if (rowBuilders.size < 2) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaStreamDetailCard(
    icon: ImageVector,
    sectionTitle: String,
    rows: List<Pair<String, String>>,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = Color(0x66121724),
        border = BorderStroke(0.9.dp, SpatialPalette.GlassBorder)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = SpatialPalette.TextPrimary,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = sectionTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = SpatialPalette.TextPrimary
                )
            }

            rows.forEach { (k, v) ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Text(
                        text = k,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = SpatialPalette.TextMuted,
                        modifier = Modifier.width(86.dp)
                    )
                    Text(
                        text = v,
                        style = tabularNumberStyle(MaterialTheme.typography.bodyMedium),
                        color = SpatialPalette.TextPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

private fun buildVideoStreamRows(stream: MediaStreamInfo): List<Pair<String, String>> = buildList {
    stream.displayTitle?.takeIf { it.isNotBlank() }?.let { add("标题" to it) }
    stream.codec?.takeIf { it.isNotBlank() }?.let { add("编解码器" to it.uppercase(Locale.US)) }
    stream.codecTag?.takeIf { it.isNotBlank() }?.let { add("编解码器标签" to it) }
    stream.profile?.takeIf { it.isNotBlank() }?.let { add("规格" to it) }
    stream.level?.takeIf { it.isNotBlank() }?.let { add("等级" to it) }
    if (stream.width != null && stream.height != null) {
        add("分辨率" to "${stream.width}×${stream.height}")
    }
    stream.aspectRatio?.takeIf { it.isNotBlank() }?.let { add("宽高比" to it) }
    stream.frameRate?.takeIf { it > 0f }?.let { fps ->
        val formatted = if (fps == fps.roundToInt().toFloat()) {
            "${fps.roundToInt()} fps"
        } else {
            String.format(Locale.US, "%.2f fps", fps)
        }
        add("帧率" to formatted)
    }
    stream.bitRate?.takeIf { it > 0L }?.let { add("码率" to formatBitrateReadable(it)) }
    val colorDetail = listOfNotNull(
        stream.bitDepth?.takeIf { it > 0 }?.let { "${it}-bit" },
        stream.videoRange?.takeIf { it.isNotBlank() },
        stream.colorSpace?.takeIf { it.isNotBlank() }
    ).joinToString(" · ")
    if (colorDetail.isNotEmpty()) add("色彩规格" to colorDetail)
}

private fun buildAudioStreamRows(stream: MediaStreamInfo): List<Pair<String, String>> = buildList {
    stream.displayTitle?.takeIf { it.isNotBlank() }?.let { add("标题" to it) }
    stream.language?.takeIf { it.isNotBlank() }?.let { rawLang ->
        val localized = TrackDisplayFormatter.localizedLanguageName(rawLang)
        add("语言" to if (localized != null && !localized.equals(rawLang, ignoreCase = true)) "$localized ($rawLang)" else rawLang)
    }
    stream.codec?.takeIf { it.isNotBlank() }?.let { add("编解码器" to it.uppercase(Locale.US)) }
    stream.codecTag?.takeIf { it.isNotBlank() }?.let { add("编解码器标签" to it) }
    stream.profile?.takeIf { it.isNotBlank() }?.let { add("规格" to it) }
    stream.channelLayout?.takeIf { it.isNotBlank() }?.let { add("布局" to it) }
    stream.channels?.takeIf { it > 0 }?.let { add("声道" to "$it 声道") }
    stream.sampleRate?.takeIf { it > 0 }?.let { add("采样率" to "$it Hz") }
    stream.bitRate?.takeIf { it > 0L }?.let { add("码率" to formatBitrateReadable(it)) }
}

private fun formatBytesReadable(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val gb = bytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
    if (gb >= 1.0) return String.format(Locale.US, "%.2f GB", gb).replace(".00 ", " ")
    val mb = bytes.toDouble() / (1024.0 * 1024.0)
    if (mb >= 1.0) return String.format(Locale.US, "%.1f MB", mb)
    val kb = bytes.toDouble() / 1024.0
    return String.format(Locale.US, "%.0f KB", kb)
}

private fun formatBitrateReadable(bps: Long): String {
    if (bps <= 0L) return ""
    val mbps = bps.toDouble() / 1_000_000.0
    if (mbps >= 1.0) return String.format(Locale.US, "%.1f Mbps", mbps)
    val kbps = bps.toDouble() / 1_000.0
    return String.format(Locale.US, "%.0f kbps", kbps)
}

private fun formatDateCreatedReadable(rawIso: String?): String? {
    val trimmed = rawIso?.trim()?.takeIf { it.length >= 10 } ?: return null
    val datePart = trimmed.substring(0, 10).replace('-', '/')
    val timePart = if (trimmed.length >= 16 && (trimmed[10] == 'T' || trimmed[10] == ' ')) {
        trimmed.substring(11, 16)
    } else {
        null
    }
    return if (timePart != null) "$datePart $timePart" else datePart
}

/**
 * 所属合集横向书架（BoxSet）。
 */
@Composable
private fun ItemCollectionsSection(
    collections: List<MediaItem>,
    onOpenCollection: (MediaItem) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.CollectionsBookmark,
                contentDescription = null,
                tint = SpatialPalette.TextPrimary,
                modifier = Modifier.size(22.dp)
            )
            Text(
                text = "所属合集",
                style = MaterialTheme.typography.headlineSmall,
                color = SpatialPalette.TextPrimary
            )
            Text(
                text = "${collections.size} 个合集",
                style = tabularNumberStyle(MaterialTheme.typography.bodySmall),
                color = SpatialPalette.TextMuted
            )
        }

        LazyRow(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            items(
                items = collections,
                key = { "col_${it.id}" },
                contentType = { "detail_collection_card" }
            ) { collection ->
                DetailRelatedCard(
                    item = collection,
                    widthDp = 240,
                    aspectRatio = 16f / 9f,
                    badge = "合集",
                    onClick = { onOpenCollection(collection) }
                )
            }
        }
    }
}

/**
 * 其他类似推荐横向书架（Emby Similar）。
 */
@Composable
private fun SimilarItemsSection(
    items: List<MediaItem>,
    posterAspect: PosterCardAspect,
    onOpenItem: (MediaItem) -> Unit
) {
    val cardWidth = when (posterAspect) {
        PosterCardAspect.LANDSCAPE -> 252
        PosterCardAspect.SQUARE -> 188
        PosterCardAspect.PORTRAIT -> 168
    }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "其他类似",
                style = MaterialTheme.typography.headlineSmall,
                color = SpatialPalette.TextPrimary
            )
            Text(
                text = "${items.size} 部推荐",
                style = tabularNumberStyle(MaterialTheme.typography.bodySmall),
                color = SpatialPalette.TextMuted
            )
        }

        LazyRow(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            items(
                items = items,
                key = { "sim_${it.id}" },
                contentType = { "detail_similar_card" }
            ) { similar ->
                DetailRelatedCard(
                    item = similar,
                    widthDp = cardWidth,
                    aspectRatio = posterAspect.aspectRatio,
                    imageUrlOverride = posterAspect.resolveImageUrl(similar),
                    badge = similar.rating?.takeIf { it > 0f }?.let { String.format(Locale.US, "★ %.1f", it) },
                    onClick = { onOpenItem(similar) }
                )
            }
        }
    }
}

@Composable
private fun DetailRelatedCard(
    item: MediaItem,
    widthDp: Int,
    aspectRatio: Float,
    imageUrlOverride: String? = null,
    badge: String? = null,
    modifier: Modifier = Modifier.width(widthDp.dp),
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val hovered = hoverState.isHovered
    val pressed = hoverState.isPressed
    val shape = DetailRelatedCardShape
    val imageUrl = imageUrlOverride ?: item.thumbImageUrl ?: item.primaryImageUrl ?: item.backdropImageUrl
    val reqW = (widthDp * 2).coerceIn(320, 560)
    val reqH = (reqW / aspectRatio).roundToInt().coerceIn(220, 560)
    val model = rememberBoundedImageRequest(imageUrl, reqW, reqH)

    Column(
        modifier = modifier
            .spatialHoverScale(
                hovered = hovered,
                pressed = pressed,
                targetScale = 1.036f,
                pressedScale = 0.98f
            )
            .clip(shape)
            .background(if (hovered) SpatialPalette.SecondaryButtonHoverBg else SpatialPalette.ElevatedGlass)
            .border(
                width = if (hovered) 1.6.dp else 0.95.dp,
                brush = if (hovered) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
                shape = shape
            )
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            )
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(aspectRatio)
                .background(SpatialPalette.ElevatedGlass)
        ) {
            if (model != null) {
                AsyncImage(
                    model = model,
                    contentDescription = item.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.Movie,
                        contentDescription = null,
                        tint = SpatialPalette.TextMuted,
                        modifier = Modifier.size(34.dp)
                    )
                }
            }
            if (!badge.isNullOrBlank()) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(9.dp),
                    shape = SpatialPalette.PillShape,
                    color = Color(0xD6101521)
                ) {
                    Text(
                        text = badge,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = SpatialPalette.TextPrimary,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
                    )
                }
            }
        }

        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleSmall,
                color = SpatialPalette.TextPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (item.year != null) {
                Text(
                    text = item.year.toString(),
                    style = tabularNumberStyle(MaterialTheme.typography.labelSmall),
                    color = SpatialPalette.TextMuted
                )
            }
        }
    }
}

/**
 * 合集内容浏览全屏视图（拥有与详情页完全相同坐标的固定左上角返回按钮与大号右下角回顶部按钮）。
 */
@Composable
internal fun CollectionDetailOverlay(
    collection: MediaItem,
    items: List<MediaItem>,
    isLoading: Boolean,
    posterAspect: PosterCardAspect,
    onBack: () -> Unit,
    onOpenItem: (MediaItem) -> Unit
) {
    val gridState = rememberLazyGridState()
    val coroutineScope = rememberCoroutineScope()
    val showScrollToTop by remember(gridState) {
        derivedStateOf {
            gridState.firstVisibleItemIndex > 0 || gridState.firstVisibleItemScrollOffset > 220
        }
    }
    val columns = when (posterAspect) {
        PosterCardAspect.LANDSCAPE -> 4
        PosterCardAspect.SQUARE -> 5
        PosterCardAspect.PORTRAIT -> 6
    }

    Box(modifier = Modifier.fillMaxSize()) {
        val backdropModel = rememberBoundedImageRequest(
            collection.backdropImageUrl ?: collection.primaryImageUrl,
            960,
            540
        )
        if (backdropModel != null) {
            AsyncImage(
                model = backdropModel,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xD90E131D))
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xF00E131D))
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 36.dp, vertical = 22.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            // 顶栏（左侧固定预留给左上角统一返回按钮）
            val handMode = LocalHandTrackingActive.current
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(fixedBackTopBarHeight(handMode)),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Spacer(modifier = Modifier.width(fixedBackReservedWidth(handMode)))
                Text(
                    text = collection.title,
                    style = MaterialTheme.typography.headlineLarge,
                    color = SpatialPalette.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                DetailMetadataPill(text = "合集 · 共 ${items.size} 部", tabular = true)
            }

            if (collection.overview.isNotBlank()) {
                Text(
                    text = collection.overview,
                    style = MaterialTheme.typography.bodyLarge,
                    color = SpatialPalette.TextSecondary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (isLoading && items.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(
                        color = SpatialPalette.TextPrimary,
                        strokeWidth = 2.6.dp
                    )
                }
            } else if (items.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "该合集中暂无影片",
                        style = MaterialTheme.typography.titleMedium,
                        color = SpatialPalette.TextMuted
                    )
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(columns),
                    state = gridState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(top = 4.dp, bottom = 92.dp),
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp)
                ) {
                    gridItems(
                        items = items,
                        key = { "col_item_${it.id}" },
                        contentType = { "collection_grid_card" }
                    ) { child ->
                        DetailRelatedCard(
                            item = child,
                            widthDp = when (posterAspect) {
                                PosterCardAspect.LANDSCAPE -> 340
                                PosterCardAspect.SQUARE -> 240
                                PosterCardAspect.PORTRAIT -> 210
                            },
                            aspectRatio = posterAspect.aspectRatio,
                            imageUrlOverride = posterAspect.resolveImageUrl(child),
                            badge = child.rating?.takeIf { it > 0f }?.let { String.format(Locale.US, "★ %.1f", it) },
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { onOpenItem(child) }
                        )
                    }
                }
            }
        }

        FixedTopLeftBackButton(
            onClick = onBack,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = FIXED_BACK_START_PADDING, top = FIXED_BACK_TOP_PADDING)
        )

        FloatingScrollToTopButton(
            visible = showScrollToTop,
            onClick = {
                coroutineScope.launch {
                    gridState.animateScrollToItem(0)
                }
            },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 28.dp, bottom = 24.dp)
        )
    }
}
