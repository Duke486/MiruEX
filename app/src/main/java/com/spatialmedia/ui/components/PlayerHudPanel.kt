package com.spatialmedia.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Compare
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.SubtitlesOff
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.spatialmedia.domain.EnvironmentMode
import com.spatialmedia.domain.Episode
import com.spatialmedia.domain.HdrToneMapMode
import com.spatialmedia.domain.MicroScrubState
import com.spatialmedia.domain.PlaybackQueueEntry
import com.spatialmedia.domain.StereoLayout
import com.spatialmedia.domain.VideoAspectOverride
import com.spatialmedia.domain.VideoColorConfig
import com.spatialmedia.domain.VideoFormatSpec
import com.spatialmedia.domain.VideoProjection
import com.spatialmedia.domain.VrAutofocusStrength
import com.spatialmedia.player.PlayerTrackItem
import com.spatialmedia.player.PlayerUiState
import com.spatialmedia.player.TrackDisplayFormatter
import com.spatialmedia.ui.state.CinemaUiState
import com.spatialmedia.ui.state.PlayerHudDrawer
import com.spatialmedia.ui.theme.SpatialPalette
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private data class ProjectionOption(
    val label: String,
    val projection: VideoProjection
)

private val PROJECTION_OPTIONS = listOf(
    ProjectionOption("微曲面", VideoProjection.CURVED_2D),
    ProjectionOption("平面", VideoProjection.FLAT_2D),
    ProjectionOption("VR180", VideoProjection.VR180),
    ProjectionOption("VR360", VideoProjection.VR360)
)

private data class StereoOption(
    val label: String,
    val layout: StereoLayout
)

private val STEREO_OPTIONS = listOf(
    StereoOption("2D 单画面", StereoLayout.MONO),
    StereoOption("3D 左右 (SBS)", StereoLayout.SIDE_BY_SIDE),
    StereoOption("3D 上下 (TB)", StereoLayout.TOP_BOTTOM)
)

private data class AspectOption(
    val label: String,
    val override: VideoAspectOverride
)

private val ASPECT_OPTIONS = listOf(
    AspectOption("自动", VideoAspectOverride.AUTO),
    AspectOption("16:9", VideoAspectOverride.RATIO_16_9),
    AspectOption("21:9", VideoAspectOverride.RATIO_21_9),
    AspectOption("4:3", VideoAspectOverride.RATIO_4_3),
    AspectOption("9:16 竖屏", VideoAspectOverride.RATIO_9_16)
)

private val HudCapsuleShape = RoundedCornerShape(30.dp)
private val HudCapsuleBorder = BorderStroke(1.dp, SpatialPalette.GlassRimBrush)
private val QuickFeedbackBorder = BorderStroke(0.95.dp, SpatialPalette.GlassRimBrush)
private val VolumeBadgeBorder = BorderStroke(0.75.dp, SpatialPalette.BadgeGlassBorder)
private val FormatBadgeBorder = BorderStroke(0.7.dp, SpatialPalette.BadgeGlassBorder)
private val MicroScrubShape = RoundedCornerShape(28.dp)
private val MicroScrubBorder = BorderStroke(1.1.dp, SpatialPalette.GlassRimBrush)

/**
 * 极简悬浮播控底栏（912dp × 164dp @ 800 dp/m，零透明死区）：
 * - 优先呈现长按摇杆微进度预览胶囊；
 * - 主控胶囊克制呼吸、对称均衡：顶行仅留核心片名与状态，底行左右对称留白，
 *   右侧精简为「音轨字幕」「画面」「选集/队列」三枚短标签触发胶囊，杜绝拥挤感；
 * - 500ms 高频播放进度与拖动状态严格隔离于 [PlaybackTimelineSection] / [QuickFeedbackTimeText]，
 *   配合可选的进度 Provider lambda，彻底避免整棵播控树 2Hz 重复重组。
 */
@Composable
fun PlayerHudPanel(
    cinemaState: CinemaUiState,
    playerState: PlayerUiState,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    @Suppress("UNUSED_PARAMETER") onSeekBy: (Long) -> Unit,
    onToggleEnvironment: () -> Unit,
    onExitPlayer: () -> Unit,
    onSelectDrawer: (PlayerHudDrawer) -> Unit = {},
    onToggleLock: () -> Unit = {},
    onUserInteract: () -> Unit = {},
    onPlayPreviousEpisode: () -> Unit = {},
    onPlayNextEpisode: () -> Unit = {},
    hasPreviousEpisode: Boolean = false,
    hasNextEpisode: Boolean = false,
    @Suppress("UNUSED_PARAMETER") onSelectEnvironment: (EnvironmentMode) -> Unit = {},
    positionMsProvider: () -> Long = { playerState.positionMs },
    durationMsProvider: () -> Long = { playerState.durationMs },
    bufferedPositionMsProvider: () -> Long = { 0L },
    modifier: Modifier = Modifier
) {
    if (!playerState.isActive) {
        Box(modifier = modifier.fillMaxSize())
        return
    }

    val activePlaybackKey = remember(playerState.activeSpec) {
        playerState.activeSpec?.let {
            "${it.itemId}:${it.mediaSourceId}:${it.playSessionId}"
        }
    }
    val handMode = cinemaState.isHandTrackingActive

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.BottomCenter
    ) {
        // 情形 0（最高优先级）：长按摇杆微进度预览胶囊
        if (cinemaState.microScrubState.isActive) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                MicroScrubCapsule(microScrub = cinemaState.microScrubState)
            }
            return@Box
        }

        // 情形 1：HUD 已隐藏 -> 仅展示极简快捷反馈浮卡（音量 / 快捷提示）
        if (!cinemaState.playerHudVisible) {
            val feedback = cinemaState.playerQuickFeedback
            if (!feedback.isNullOrBlank()) {
                QuickFeedbackCapsule(
                    text = feedback,
                    positionMsProvider = positionMsProvider,
                    durationMsProvider = durationMsProvider,
                    volumePercent = playerState.volumePercent,
                    handMode = handMode
                )
            }
            return@Box
        }

        // 情形 2：播控已锁屏 -> 仅展示紧凑解锁胶囊
        if (cinemaState.playerHudLocked) {
            LockedHudCapsule(
                onUnlock = onToggleLock,
                handMode = handMode
            )
            return@Box
        }

        // 情形 3：烟熏玻璃主控胶囊（手追模式保持同 3 行布局，放大命中目标与进度条）
        val baseLabelSmall = MaterialTheme.typography.labelSmall
        val quickHintStyle = remember(baseLabelSmall) { tabularNumberStyle(baseLabelSmall) }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = HudCapsuleShape,
            color = Color.Transparent,
            border = HudCapsuleBorder
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SpatialPalette.HudCapsuleBrush)
                    .padding(horizontal = 18.dp, vertical = if (handMode) 10.dp else 8.dp),
                verticalArrangement = Arrangement.spacedBy(if (handMode) 6.dp else 4.dp)
            ) {
                // 顶行：返回 + 片名 + 精简实时异常/提示 + 静谧格式微标 + 音量 + 锁屏
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (handMode) 12.dp else 10.dp)
                ) {
                    if (handMode) {
                        HudBackPillButton(
                            onClick = onExitPlayer
                        )
                    } else {
                        SpatialGlassIconButton(
                            icon = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "返回片库",
                            size = 38.dp,
                            iconSize = 19.dp,
                            shape = CircleShape,
                            onClick = onExitPlayer
                        )
                    }

                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = playerState.activeSpec?.title ?: "正在播放",
                            fontSize = if (handMode) 16.sp else 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = SpatialPalette.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )

                        val quickHint = cinemaState.playerQuickFeedback
                        if (!quickHint.isNullOrBlank()) {
                            Text(
                                text = "· $quickHint",
                                style = quickHintStyle,
                                color = SpatialPalette.TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        } else {
                            InlinePlaybackAlert(
                                isRecoveringExpiredLink = playerState.isRecoveringExpiredLink,
                                errorMessage = playerState.errorMessage,
                                isBuffering = playerState.isBuffering,
                                playbackStatusDetail = playerState.playbackStatusDetail
                            )
                        }
                    }

                    FormatStatusBadge(format = playerState.activeFormat, handMode = handMode)
                    VolumeStatusBadge(volumePercent = playerState.volumePercent, handMode = handMode)

                    SpatialGlassIconButton(
                        icon = Icons.Rounded.Lock,
                        contentDescription = "锁定播控",
                        size = if (handMode) 50.dp else 38.dp,
                        iconSize = if (handMode) 22.dp else 17.dp,
                        shape = CircleShape,
                        onClick = onToggleLock
                    )
                }

                // 中行：独立隔离的等宽时间与进度滑条子树（仅本段响应 500ms 时钟与拖动）
                PlaybackTimelineSection(
                    activePlaybackKey = activePlaybackKey,
                    handMode = handMode,
                    positionMsProvider = positionMsProvider,
                    durationMsProvider = durationMsProvider,
                    bufferedPositionMsProvider = bufferedPositionMsProvider,
                    onSeekTo = onSeekTo,
                    onUserInteract = onUserInteract
                )

                // 底行：左（环境速切）— 中（上一集/上一个 · 纯白大圆播停 · 下一集/下一个）— 右（音轨字幕 · 画面 · 选集/队列）
                val hasQueue = cinemaState.playbackQueue.isNotEmpty()
                val hasMultiParts = cinemaState.detailParts.size >= 2
                val hasPlaylist = cinemaState.playbackQueue.size > 1 || cinemaState.episodes.size > 1
                val queueActionLabel = when {
                    hasMultiParts -> "选盘"
                    cinemaState.episodes.size > 1 -> "选集"
                    else -> "队列"
                }
                val prevTrackLabel = when {
                    hasMultiParts -> "上一盘"
                    cinemaState.episodes.size > 1 -> "上一集"
                    else -> "上一个"
                }
                val nextTrackLabel = when {
                    hasMultiParts -> "下一盘"
                    cinemaState.episodes.size > 1 -> "下一集"
                    else -> "下一个"
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = if (handMode) Modifier else Modifier.weight(1f)
                    ) {
                        HudEnvironmentCyclePill(
                            mode = cinemaState.environmentMode,
                            handMode = handMode,
                            onClick = {
                                onToggleEnvironment()
                                onUserInteract()
                            }
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(if (handMode) 18.dp else 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (handMode) {
                            HudSkipTrackCapsuleButton(
                                icon = Icons.Rounded.SkipPrevious,
                                label = prevTrackLabel,
                                iconFirst = true,
                                enabled = hasPreviousEpisode,
                                onClick = {
                                    onPlayPreviousEpisode()
                                    onUserInteract()
                                }
                            )
                        } else {
                            SpatialGlassIconButton(
                                icon = Icons.Rounded.SkipPrevious,
                                contentDescription = prevTrackLabel,
                                size = 40.dp,
                                iconSize = 22.dp,
                                shape = CircleShape,
                                enabled = hasPreviousEpisode,
                                onClick = {
                                    onPlayPreviousEpisode()
                                    onUserInteract()
                                }
                            )
                        }

                        PlayPausePrimaryCircleButton(
                            isPlaying = playerState.isPlaying,
                            handMode = handMode,
                            onClick = {
                                onTogglePlayPause()
                                onUserInteract()
                            }
                        )

                        if (handMode) {
                            HudSkipTrackCapsuleButton(
                                icon = Icons.Rounded.SkipNext,
                                label = nextTrackLabel,
                                iconFirst = false,
                                enabled = hasNextEpisode,
                                onClick = {
                                    onPlayNextEpisode()
                                    onUserInteract()
                                }
                            )
                        } else {
                            SpatialGlassIconButton(
                                icon = Icons.Rounded.SkipNext,
                                contentDescription = nextTrackLabel,
                                size = 40.dp,
                                iconSize = 22.dp,
                                shape = CircleShape,
                                enabled = hasNextEpisode,
                                onClick = {
                                    onPlayNextEpisode()
                                    onUserInteract()
                                }
                            )
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = if (handMode) Modifier else Modifier.weight(1f)
                    ) {
                        HudPillAction(
                            icon = Icons.Rounded.Subtitles,
                            label = "音轨字幕",
                            active = cinemaState.playerHudDrawer == PlayerHudDrawer.TRACKS,
                            handMode = handMode,
                            onClick = { onSelectDrawer(PlayerHudDrawer.TRACKS) }
                        )
                        HudPillAction(
                            icon = Icons.Rounded.Tune,
                            label = "画面",
                            active = cinemaState.playerHudDrawer == PlayerHudDrawer.DISPLAY,
                            handMode = handMode,
                            onClick = { onSelectDrawer(PlayerHudDrawer.DISPLAY) }
                        )
                        if (hasQueue || hasPlaylist) {
                            HudPillAction(
                                icon = Icons.AutoMirrored.Rounded.List,
                                label = queueActionLabel,
                                active = cinemaState.playerHudDrawer == PlayerHudDrawer.EPISODES,
                                handMode = handMode,
                                onClick = { onSelectDrawer(PlayerHudDrawer.EPISODES) }
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 隔离 500ms 高频播放时钟与拖动状态的时间轴子树：
 * - 仅在本 Composable 内部调用 [positionMsProvider] / [durationMsProvider] / [bufferedPositionMsProvider]，
 *   将高频状态读取边界收口到最小子树，避免顶行与底行静态播控控件随 2Hz 时钟整树重组；
 * - 按整秒缓存 `formatTimeMs` 字符串，减少半秒刻度上的 `Formatter` 临时对象分配。
 */
@Composable
private fun PlaybackTimelineSection(
    activePlaybackKey: String?,
    handMode: Boolean,
    positionMsProvider: () -> Long,
    durationMsProvider: () -> Long,
    bufferedPositionMsProvider: () -> Long,
    onSeekTo: (Long) -> Unit,
    onUserInteract: () -> Unit
) {
    var isScrubbing by remember(activePlaybackKey) { mutableStateOf(false) }
    var scrubPositionMs by remember(activePlaybackKey) { mutableFloatStateOf(0f) }

    val currentOnSeekTo by rememberUpdatedState(onSeekTo)
    val currentOnUserInteract by rememberUpdatedState(onUserInteract)

    val rawDurationMs = durationMsProvider()
    val safeDurationMs = rawDurationMs.coerceAtLeast(1L)
    val displayPosMs = if (isScrubbing) {
        scrubPositionMs.toLong().coerceIn(0L, safeDurationMs)
    } else {
        positionMsProvider().coerceIn(0L, safeDurationMs)
    }
    val bufferedPosMs = bufferedPositionMsProvider().coerceIn(0L, safeDurationMs)
    val bufferedFraction = if (bufferedPosMs > 0L) {
        (bufferedPosMs.toFloat() / safeDurationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    val displaySec = displayPosMs / 1000L
    val durationSec = rawDurationMs.coerceAtLeast(0L) / 1000L
    val displayTimeText = remember(displaySec) { formatTimeMs(displaySec * 1000L) }
    val durationTimeText = remember(durationSec) { formatTimeMs(durationSec * 1000L) }
    val valueRange = remember(safeDurationMs) { 0f..safeDurationMs.toFloat() }

    val baseLabelMedium = MaterialTheme.typography.labelMedium
    val timeTextStyle = remember(baseLabelMedium) { tabularNumberStyle(baseLabelMedium) }
    val sliderColors = SliderDefaults.colors(
        thumbColor = Color.White,
        activeTrackColor = SpatialPalette.ProgressActive,
        inactiveTrackColor = SpatialPalette.ProgressTrack
    )

    val handleValueChange: (Float) -> Unit = remember(activePlaybackKey) {
        { value ->
            isScrubbing = true
            scrubPositionMs = value
            currentOnUserInteract()
        }
    }
    val handleValueChangeFinished: () -> Unit = remember(activePlaybackKey) {
        {
            isScrubbing = false
            currentOnSeekTo(scrubPositionMs.toLong())
        }
    }

    // 中行：等宽时间 + 纯白流光进度滑条（手追模式升级为 44dp 大命中区 + 10dp 粗轨 + 24/28dp 大滑块）
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = displayTimeText,
            fontSize = if (handMode) 15.sp else 13.sp,
            fontWeight = FontWeight.Medium,
            color = SpatialPalette.TextPrimary,
            style = timeTextStyle
        )
        if (handMode) {
            HandTrackingProgressSlider(
                value = displayPosMs.toFloat(),
                valueRange = valueRange,
                bufferedFraction = bufferedFraction,
                isScrubbing = isScrubbing,
                onValueChange = handleValueChange,
                onValueChangeFinished = handleValueChangeFinished,
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
            )
        } else {
            Slider(
                value = displayPosMs.toFloat(),
                onValueChange = handleValueChange,
                onValueChangeFinished = handleValueChangeFinished,
                valueRange = valueRange,
                modifier = Modifier
                    .weight(1f)
                    .height(24.dp),
                colors = sliderColors
            )
        }
        Text(
            text = durationTimeText,
            fontSize = if (handMode) 15.sp else 13.sp,
            color = SpatialPalette.TextSecondary,
            style = timeTextStyle
        )
    }
}

/**
 * 独立悬浮播控面板与自动连播倒计时面板（`panel_player_drawer`，912dp × 432dp @ 800 dp/m）：
 * - 音轨与字幕采用双栏独立竖向滚动清单，再多音轨/字幕均完整清晰呈现；
 * - 画面设置按「银幕与环境」「格式与比例」双页渐进披露，零横向溢出、零选项墙；
 * - 选集与队列升级为双列竖向网格，一屏呈现 10 项并支持手柄摇杆顺滑上下滚动。
 */
@Composable
fun PlayerHudDrawerPanel(
    cinemaState: CinemaUiState,
    playerState: PlayerUiState,
    onSelectAudioTrack: (String) -> Unit,
    onSelectSubtitleTrack: (String?) -> Unit,
    onSelectFormat: (VideoFormatSpec) -> Unit,
    onSelectAspectOverride: (VideoAspectOverride) -> Unit,
    onAdjustScale: (Float) -> Unit,
    onAdjustDistance: (Float) -> Unit,
    onResetDisplay: () -> Unit,
    @Suppress("UNUSED_PARAMETER") onToggleEnvironment: () -> Unit,
    onUpdateSubtitleFontSize: (Float) -> Unit,
    onUpdateSubtitleDistance: (Float) -> Unit,
    onUpdateSubtitleVerticalOffset: (Float) -> Unit,
    onUpdateSubtitleScale: (Float) -> Unit = {},
    onUpdateSubtitleBgAlpha: (Float) -> Unit = {},
    onResetSubtitleSettings: () -> Unit = {},
    onUpdateVideoColorConfig: (VideoColorConfig) -> Unit = {},
    onResetVideoColorConfig: () -> Unit = {},
    onSetVrStereoCompareOriginal: (Boolean) -> Unit = {},
    onSetVrAutofocusEnabled: (Boolean) -> Unit = {},
    onSetVrAutofocusStrength: (VrAutofocusStrength) -> Unit = {},
    onSetVrAutofocusDebugOverlayEnabled: (Boolean) -> Unit = {},
    onSelectDrawer: (PlayerHudDrawer) -> Unit,
    onUserInteract: () -> Unit,
    onPlayEpisode: (Episode) -> Unit,
    onPlayQueueIndex: (Int) -> Unit,
    onToggleAutoPlayNext: () -> Unit,
    onShuffleRemainingQueue: () -> Unit,
    onCancelNextEpisode: () -> Unit,
    onPlayNextEpisodeNow: () -> Unit,
    onSelectEnvironment: (EnvironmentMode) -> Unit = {},
    onSetScale: ((Float) -> Unit)? = null,
    onSetDistance: ((Float) -> Unit)? = null,
    hoveredEntityIds: Set<Long> = emptySet(),
    modifier: Modifier = Modifier
) {
    if (!playerState.isActive) {
        Box(modifier = modifier.fillMaxSize())
        return
    }

    val countdownSec = cinemaState.nextEpisodeCountdownSec
    val activeDrawer = if (cinemaState.playerHudVisible && !cinemaState.playerHudLocked) {
        cinemaState.playerHudDrawer
    } else {
        PlayerHudDrawer.NONE
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .antiDriftScrollGuard(hoveredEntityIds)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.BottomCenter
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (countdownSec != null && activeDrawer == PlayerHudDrawer.NONE) {
                NextEpisodeCountdownCard(
                    secondsRemaining = countdownSec,
                    nextQueueEntry = cinemaState.nextQueueCandidate,
                    nextEpisode = cinemaState.nextEpisodeCandidate,
                    onPlayNow = onPlayNextEpisodeNow,
                    onCancel = onCancelNextEpisode
                )
            }

            when (activeDrawer) {
                PlayerHudDrawer.TRACKS -> {
                    TracksInspectorSheet(
                        cinemaState = cinemaState,
                        audioTracks = playerState.audioTracks,
                        subtitleTracks = playerState.subtitleTracks,
                        onSelectAudio = {
                            onSelectAudioTrack(it)
                            onUserInteract()
                        },
                        onSelectSubtitle = {
                            onSelectSubtitleTrack(it)
                            onUserInteract()
                        },
                        onUpdateSubtitleScale = {
                            onUpdateSubtitleScale(it)
                            onUserInteract()
                        },
                        onUpdateSubtitleFontSize = {
                            onUpdateSubtitleFontSize(it)
                            onUserInteract()
                        },
                        onUpdateSubtitleDistance = {
                            onUpdateSubtitleDistance(it)
                            onUserInteract()
                        },
                        onUpdateSubtitleVerticalOffset = {
                            onUpdateSubtitleVerticalOffset(it)
                            onUserInteract()
                        },
                        onUpdateSubtitleBgAlpha = {
                            onUpdateSubtitleBgAlpha(it)
                            onUserInteract()
                        },
                        onResetSubtitleStyle = {
                            onResetSubtitleSettings()
                            onUserInteract()
                        },
                        onClose = { onSelectDrawer(PlayerHudDrawer.NONE) }
                    )
                }

                PlayerHudDrawer.DISPLAY -> {
                    DisplayInspectorSheet(
                        cinemaState = cinemaState,
                        playerState = playerState,
                        onSelectEnvironment = { mode ->
                            onSelectEnvironment(mode)
                            onUserInteract()
                        },
                        onSelectFormat = {
                            onSelectFormat(it)
                            onUserInteract()
                        },
                        onSelectAspectOverride = {
                            onSelectAspectOverride(it)
                            onUserInteract()
                        },
                        onAdjustScale = {
                            onAdjustScale(it)
                            onUserInteract()
                        },
                        onAdjustDistance = {
                            onAdjustDistance(it)
                            onUserInteract()
                        },
                        onSetScale = onSetScale?.let { setter ->
                            { target ->
                                setter(target)
                                onUserInteract()
                            }
                        },
                        onSetDistance = onSetDistance?.let { setter ->
                            { target ->
                                setter(target)
                                onUserInteract()
                            }
                        },
                        onResetDisplay = {
                            onResetDisplay()
                            onUserInteract()
                        },
                        onUpdateVideoColorConfig = {
                            onUpdateVideoColorConfig(it)
                            onUserInteract()
                        },
                        onResetVideoColorConfig = {
                            onResetVideoColorConfig()
                            onUserInteract()
                        },
                        onSetVrStereoCompareOriginal = { active ->
                            onSetVrStereoCompareOriginal(active)
                            if (active) onUserInteract()
                        },
                        onSetVrAutofocusEnabled = {
                            onSetVrAutofocusEnabled(it)
                            onUserInteract()
                        },
                        onSetVrAutofocusStrength = {
                            onSetVrAutofocusStrength(it)
                            onUserInteract()
                        },
                        onSetVrAutofocusDebugOverlayEnabled = {
                            onSetVrAutofocusDebugOverlayEnabled(it)
                            onUserInteract()
                        },
                        onClose = { onSelectDrawer(PlayerHudDrawer.NONE) }
                    )
                }

                PlayerHudDrawer.EPISODES -> {
                    PlaybackQueueInspectorSheet(
                        queue = cinemaState.playbackQueue,
                        currentIndex = cinemaState.playbackQueueIndex,
                        autoPlayNextEnabled = cinemaState.autoPlayNextEnabled,
                        episodes = cinemaState.episodes,
                        activeEpisodeId = cinemaState.activeEpisodeId,
                        onPlayQueueIndex = { idx ->
                            onSelectDrawer(PlayerHudDrawer.NONE)
                            onPlayQueueIndex(idx)
                            onUserInteract()
                        },
                        onToggleAutoPlayNext = {
                            onToggleAutoPlayNext()
                            onUserInteract()
                        },
                        onShuffleRemainingQueue = {
                            onShuffleRemainingQueue()
                            onUserInteract()
                        },
                        onPlayEpisode = { ep ->
                            onSelectDrawer(PlayerHudDrawer.NONE)
                            onPlayEpisode(ep)
                            onUserInteract()
                        },
                        onClose = { onSelectDrawer(PlayerHudDrawer.NONE) }
                    )
                }

                PlayerHudDrawer.NONE -> Unit
            }
        }
    }
}

/**
 * 音轨与字幕双栏悬浮面板（398dp 高）：
 * - 分段标签「音轨与字幕」「字幕样式」彻底解耦选轨与排版调参；
 * - 左栏 43% 音轨 + 右栏 57% 字幕独立竖向 `LazyColumn` + 自动滚至当前选中项 + 极简磨砂滚动条。
 */
@Composable
private fun TracksInspectorSheet(
    cinemaState: CinemaUiState,
    audioTracks: List<PlayerTrackItem>,
    subtitleTracks: List<PlayerTrackItem>,
    onSelectAudio: (String) -> Unit,
    onSelectSubtitle: (String?) -> Unit,
    onUpdateSubtitleScale: (Float) -> Unit,
    onUpdateSubtitleFontSize: (Float) -> Unit,
    onUpdateSubtitleDistance: (Float) -> Unit,
    onUpdateSubtitleVerticalOffset: (Float) -> Unit,
    onUpdateSubtitleBgAlpha: (Float) -> Unit,
    onResetSubtitleStyle: () -> Unit,
    onClose: () -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    val summaryBadge = buildString {
        append("${audioTracks.size.coerceAtLeast(1)} 音轨")
        append(" · ")
        append(if (subtitleTracks.isEmpty()) "无字幕" else "${subtitleTracks.size} 字幕")
    }

    SpatialInspectorSheet(
        height = 398.dp,
        headerStart = {
            SpatialSegmentedTabs(
                tabs = listOf("音轨与字幕", "字幕样式"),
                selectedIndex = selectedTab,
                onSelect = { selectedTab = it }
            )
        },
        headerEnd = {
            InspectorMetadataBadge(text = summaryBadge)
        },
        onClose = onClose
    ) {
        if (selectedTab == 0) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // 左栏：音轨独立竖向清单
                AudioTrackColumn(
                    tracks = audioTracks,
                    onSelectAudio = onSelectAudio,
                    modifier = Modifier
                        .weight(0.43f)
                        .fillMaxHeight()
                )

                // 右栏：字幕独立竖向清单（首项固定「关闭字幕」）
                SubtitleTrackColumn(
                    tracks = subtitleTracks,
                    onSelectSubtitle = onSelectSubtitle,
                    modifier = Modifier
                        .weight(0.57f)
                        .fillMaxHeight()
                )
            }
        } else {
            SubtitleStyleTabContent(
                cinemaState = cinemaState,
                onUpdateSubtitleScale = onUpdateSubtitleScale,
                onUpdateSubtitleFontSize = onUpdateSubtitleFontSize,
                onUpdateSubtitleDistance = onUpdateSubtitleDistance,
                onUpdateSubtitleVerticalOffset = onUpdateSubtitleVerticalOffset,
                onUpdateSubtitleBgAlpha = onUpdateSubtitleBgAlpha,
                onResetSubtitleStyle = onResetSubtitleStyle
            )
        }
    }
}

@Composable
private fun AudioTrackColumn(
    tracks: List<PlayerTrackItem>,
    onSelectAudio: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    val canScroll by remember {
        derivedStateOf { listState.canScrollForward || listState.canScrollBackward }
    }
    val selectedTrackId = tracks.firstOrNull { it.isSelected }?.id
    val audioTrackKeys = remember(tracks) {
        val seenCounts = HashMap<String, Int>(tracks.size)
        tracks.map { track ->
            val occ = seenCounts.getOrDefault(track.id, 0)
            seenCounts[track.id] = occ + 1
            if (occ == 0) "aud_${track.id}" else "aud_${track.id}#$occ"
        }
    }
    LaunchedEffect(tracks.size, tracks.firstOrNull()?.id, selectedTrackId) {
        val selectedIdx = tracks.indexOfFirst { it.isSelected }
        if (selectedIdx > 2) {
            listState.scrollToItem((selectedIdx - 1).coerceAtLeast(0))
        }
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        TrackColumnHeader(
            icon = Icons.Rounded.Audiotrack,
            title = "音轨",
            count = tracks.size,
            showScrollHint = canScroll
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0x520C1018))
                .border(0.8.dp, SpatialPalette.GlassBorderSubtle, RoundedCornerShape(18.dp))
        ) {
            if (tracks.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "默认音轨",
                        fontSize = 13.sp,
                        color = SpatialPalette.TextMuted
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalGlassScrollbar(listState),
                    contentPadding = PaddingValues(start = 8.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    itemsIndexed(
                        items = tracks,
                        key = { idx, _ -> audioTrackKeys[idx] }
                    ) { idx, track ->
                        val formatted = remember(track) {
                            TrackDisplayFormatter.formatTrackForUi(
                                track = track,
                                isSubtitle = false,
                                fallbackIndex = idx + 1
                            )
                        }
                        TrackSelectionRow(
                            title = formatted.primaryTitle,
                            secondaryTag = formatted.secondaryTag,
                            badges = formatted.badges,
                            selected = track.isSelected,
                            onClick = { onSelectAudio(track.id) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SubtitleTrackColumn(
    tracks: List<PlayerTrackItem>,
    onSelectSubtitle: (String?) -> Unit,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    val canScroll by remember {
        derivedStateOf { listState.canScrollForward || listState.canScrollBackward }
    }
    val noneSelected = tracks.none { it.isSelected }
    val selectedTrackId = tracks.firstOrNull { it.isSelected }?.id
    val subtitleTrackKeys = remember(tracks) {
        val seenCounts = HashMap<String, Int>(tracks.size)
        tracks.map { track ->
            val occ = seenCounts.getOrDefault(track.id, 0)
            seenCounts[track.id] = occ + 1
            if (occ == 0) "sub_${track.id}" else "sub_${track.id}#$occ"
        }
    }

    LaunchedEffect(tracks.size, tracks.firstOrNull()?.id, selectedTrackId) {
        val selectedIdx = tracks.indexOfFirst { it.isSelected }
        if (selectedIdx > 1) {
            listState.scrollToItem(selectedIdx.coerceAtLeast(0))
        }
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        TrackColumnHeader(
            icon = Icons.Rounded.Subtitles,
            title = "字幕",
            count = tracks.size,
            showScrollHint = canScroll
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0x520C1018))
                .border(0.8.dp, SpatialPalette.GlassBorderSubtle, RoundedCornerShape(18.dp))
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .verticalGlassScrollbar(listState),
                contentPadding = PaddingValues(start = 8.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                item(key = "sub_off") {
                    TrackSelectionRow(
                        title = "关闭字幕",
                        secondaryTag = null,
                        badges = emptyList(),
                        selected = noneSelected,
                        leadingIcon = if (noneSelected) Icons.Rounded.Check else Icons.Rounded.SubtitlesOff,
                        onClick = { onSelectSubtitle(null) }
                    )
                }

                itemsIndexed(
                    items = tracks,
                    key = { idx, _ -> subtitleTrackKeys[idx] }
                ) { idx, track ->
                    val formatted = remember(track) {
                        TrackDisplayFormatter.formatTrackForUi(
                            track = track,
                            isSubtitle = true,
                            fallbackIndex = idx + 1
                        )
                    }
                    TrackSelectionRow(
                        title = formatted.primaryTitle,
                        secondaryTag = formatted.secondaryTag,
                        badges = formatted.badges,
                        selected = track.isSelected,
                        onClick = { onSelectSubtitle(track.id) }
                    )
                }
            }
        }
    }
}

@Composable
private fun TrackColumnHeader(
    icon: ImageVector,
    title: String,
    count: Int,
    showScrollHint: Boolean
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = SpatialPalette.TextSecondary,
            modifier = Modifier.size(15.dp)
        )
        Text(
            text = title,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = SpatialPalette.TextPrimary
        )
        if (count > 0) {
            Text(
                text = "$count",
                style = tabularNumberStyle(MaterialTheme.typography.labelSmall),
                color = SpatialPalette.TextMuted,
                modifier = Modifier
                    .clip(SpatialPalette.PillShape)
                    .background(Color(0x1EFFFFFF))
                    .padding(horizontal = 7.dp, vertical = 1.dp)
            )
        }
        Spacer(modifier = Modifier.weight(1f))
        if (showScrollHint) {
            Text(
                text = "摇杆上下翻页",
                fontSize = 11.sp,
                color = SpatialPalette.TextSubtle
            )
        }
    }
}

@Composable
private fun TrackSelectionRow(
    title: String,
    secondaryTag: String?,
    badges: List<String>,
    selected: Boolean,
    leadingIcon: ImageVector? = null,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val shape = RoundedCornerShape(13.dp)
    val bgColorState = animateColorAsState(
        targetValue = when {
            selected -> SpatialPalette.PrimaryButtonBg
            hoverState.isPressed -> SpatialPalette.SecondaryButtonPressedBg
            hoverState.isHovered -> SpatialPalette.SecondaryButtonHoverBg
            else -> Color(0x12FFFFFF)
        },
        animationSpec = tween(100),
        label = "trackRowBg"
    )
    val titleColor = if (selected) SpatialPalette.PrimaryButtonContent else SpatialPalette.TextPrimary
    val mutedColor = if (selected) SpatialPalette.PrimaryButtonContent.copy(alpha = 0.68f) else SpatialPalette.TextMuted
    val badgeBg = if (selected) Color(0x1810131B) else Color(0x20FFFFFF)
    val badgeText = if (selected) SpatialPalette.PrimaryButtonContent.copy(alpha = 0.85f) else SpatialPalette.TextSecondary

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .spatialHoverScale(
                hovered = hoverState.isHovered && !selected,
                pressed = hoverState.isPressed,
                targetScale = 1.012f,
                pressedScale = 0.985f
            )
            .clip(shape)
            .drawBehind { drawRect(bgColorState.value) }
            .border(
                width = if (selected || hoverState.isHovered) 1.dp else 0.7.dp,
                brush = if (selected || hoverState.isHovered) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
                shape = shape
            )
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        Box(
            modifier = Modifier.size(18.dp),
            contentAlignment = Alignment.Center
        ) {
            when {
                leadingIcon != null -> {
                    Icon(
                        imageVector = leadingIcon,
                        contentDescription = null,
                        tint = if (selected) SpatialPalette.PrimaryButtonContent else SpatialPalette.TextMuted,
                        modifier = Modifier.size(16.dp)
                    )
                }
                selected -> {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = "已选中",
                        tint = SpatialPalette.PrimaryButtonContent,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
        }

        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = title,
                fontSize = 13.5.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = titleColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (!secondaryTag.isNullOrBlank()) {
                Text(
                    text = secondaryTag,
                    fontSize = 11.5.sp,
                    color = mutedColor,
                    maxLines = 1
                )
            }
        }

        if (badges.isNotEmpty()) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                badges.take(2).forEach { badge ->
                    Text(
                        text = badge,
                        style = tabularNumberStyle(MaterialTheme.typography.labelSmall),
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = badgeText,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .background(badgeBg)
                            .padding(horizontal = 7.dp, vertical = 2.5.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.SubtitleStyleTabContent(
    cinemaState: CinemaUiState,
    onUpdateSubtitleScale: (Float) -> Unit,
    onUpdateSubtitleFontSize: (Float) -> Unit,
    onUpdateSubtitleDistance: (Float) -> Unit,
    onUpdateSubtitleVerticalOffset: (Float) -> Unit,
    onUpdateSubtitleBgAlpha: (Float) -> Unit,
    onResetSubtitleStyle: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .weight(1f),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 排 1：字幕层比例（视差/弧度内收）+ 字幕字号（同步缩放文本与 libass）
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SpatialSliderControlCard(
                title = "字幕层比例",
                valueLabel = "${(cinemaState.subtitleScale * 100).roundToInt()}%",
                value = cinemaState.subtitleScale,
                valueRange = CinemaUiState.MIN_SUBTITLE_SCALE..CinemaUiState.MAX_SUBTITLE_SCALE,
                onValueChange = onUpdateSubtitleScale,
                onMinus = { onUpdateSubtitleScale(cinemaState.subtitleScale - 0.02f) },
                onPlus = { onUpdateSubtitleScale(cinemaState.subtitleScale + 0.02f) },
                modifier = Modifier.weight(1f)
            )
            SpatialSliderControlCard(
                title = "字幕字号",
                valueLabel = "${cinemaState.subtitleFontSizeSp.roundToInt()} sp",
                value = cinemaState.subtitleFontSizeSp,
                valueRange = CinemaUiState.MIN_SUBTITLE_FONT_SP..CinemaUiState.MAX_SUBTITLE_FONT_SP,
                onValueChange = onUpdateSubtitleFontSize,
                onMinus = { onUpdateSubtitleFontSize(cinemaState.subtitleFontSizeSp - 2f) },
                onPlus = { onUpdateSubtitleFontSize(cinemaState.subtitleFontSizeSp + 2f) },
                modifier = Modifier.weight(1f)
            )
        }

        // 排 2：空间景深 + 垂直高度
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SpatialSliderControlCard(
                title = "空间景深",
                valueLabel = String.format(Locale.US, "%.2f 米", cinemaState.subtitleDistanceMeters),
                value = cinemaState.subtitleDistanceMeters,
                valueRange = CinemaUiState.MIN_SUBTITLE_DISTANCE_METERS..CinemaUiState.MAX_SUBTITLE_DISTANCE_METERS,
                onValueChange = onUpdateSubtitleDistance,
                onMinus = { onUpdateSubtitleDistance(cinemaState.subtitleDistanceMeters - 0.05f) },
                onPlus = { onUpdateSubtitleDistance(cinemaState.subtitleDistanceMeters + 0.05f) },
                modifier = Modifier.weight(1f)
            )
            SpatialSliderControlCard(
                title = "垂直高度",
                valueLabel = String.format(Locale.US, "%+.1f°", cinemaState.subtitleVerticalOffsetDeg),
                value = cinemaState.subtitleVerticalOffsetDeg,
                valueRange = CinemaUiState.MIN_SUBTITLE_PITCH_OFFSET_DEG..CinemaUiState.MAX_SUBTITLE_PITCH_OFFSET_DEG,
                onValueChange = onUpdateSubtitleVerticalOffset,
                onMinus = { onUpdateSubtitleVerticalOffset(cinemaState.subtitleVerticalOffsetDeg - 0.5f) },
                onPlus = { onUpdateSubtitleVerticalOffset(cinemaState.subtitleVerticalOffsetDeg + 0.5f) },
                modifier = Modifier.weight(1f)
            )
        }

        // 排 3：字幕底衬透明度
        SpatialSliderControlCard(
            title = "字幕底衬透明度",
            valueLabel = "${(cinemaState.subtitleBgAlpha * 100).roundToInt()}%",
            value = cinemaState.subtitleBgAlpha,
            valueRange = 0f..0.95f,
            onValueChange = onUpdateSubtitleBgAlpha,
            onMinus = { onUpdateSubtitleBgAlpha(cinemaState.subtitleBgAlpha - 0.05f) },
            onPlus = { onUpdateSubtitleBgAlpha(cinemaState.subtitleBgAlpha + 0.05f) },
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.weight(1f))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "字幕默认内收至视频层 90% 以贴合曲面与视差；字号同步缩放文本与 ASS 字幕",
                fontSize = 11.5.sp,
                color = SpatialPalette.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(12.dp))
            HudPillAction(
                icon = Icons.Rounded.Refresh,
                label = "恢复默认字幕",
                compact = true,
                onClick = onResetSubtitleStyle
            )
        }
    }
}

/**
 * 画面与环境悬浮面板（398dp 高）：
 * - 页签 1「银幕与环境」：3 境直选视觉卡 + 银幕大小 / 观影距离双滑条卡 + 一键复位；
 * - 页签 2「HDR 与色彩」：HDR 色调映射 + 峰值/曝光/对比度/饱和度/暗部伽马；
 * - 页签 3「格式与比例」：银幕形态（4）× 3D 立体（3）× 画面比例（5）正交分区；
 * - 页签 4「近距对焦」（仅 3D SBS/TB 显示）：近距自动对焦开关与 3 档强度 + 实时遥测与视野悬浮调试 + 按住对比原片。
 */
@Composable
private fun DisplayInspectorSheet(
    cinemaState: CinemaUiState,
    playerState: PlayerUiState,
    onSelectEnvironment: (EnvironmentMode) -> Unit,
    onSelectFormat: (VideoFormatSpec) -> Unit,
    onSelectAspectOverride: (VideoAspectOverride) -> Unit,
    onAdjustScale: (Float) -> Unit,
    onAdjustDistance: (Float) -> Unit,
    onSetScale: ((Float) -> Unit)? = null,
    onSetDistance: ((Float) -> Unit)? = null,
    onResetDisplay: () -> Unit,
    onUpdateVideoColorConfig: (VideoColorConfig) -> Unit,
    onResetVideoColorConfig: () -> Unit,
    onSetVrStereoCompareOriginal: (Boolean) -> Unit = {},
    onSetVrAutofocusEnabled: (Boolean) -> Unit = {},
    onSetVrAutofocusStrength: (VrAutofocusStrength) -> Unit = {},
    onSetVrAutofocusDebugOverlayEnabled: (Boolean) -> Unit = {},
    onClose: () -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    val activeFormat = playerState.activeFormat
    val isStereoVideo = activeFormat.stereoLayout != StereoLayout.MONO
    val tabs = remember(isStereoVideo) {
        if (isStereoVideo) {
            listOf("银幕与环境", "HDR 与色彩", "格式与比例", "近距对焦")
        } else {
            listOf("银幕与环境", "HDR 与色彩", "格式与比例")
        }
    }
    val clampedSelectedTab = selectedTab.coerceIn(0, tabs.lastIndex)
    LaunchedEffect(isStereoVideo, selectedTab) {
        if (selectedTab != clampedSelectedTab) {
            selectedTab = clampedSelectedTab
        }
    }
    val latestOnSetVrStereoCompareOriginal by rememberUpdatedState(onSetVrStereoCompareOriginal)
    DisposableEffect(Unit) {
        onDispose {
            latestOnSetVrStereoCompareOriginal(false)
        }
    }

    val isVrSpherical = activeFormat.projection == VideoProjection.VR180 ||
        activeFormat.projection == VideoProjection.VR360
    val colorBadge = playerState.videoColorInfo.badge
    val colorCfg = cinemaState.videoColorConfig
    val isHdrToneMapActive = when (colorCfg.hdrMode) {
        HdrToneMapMode.FORCE_PQ, HdrToneMapMode.FORCE_HLG -> true
        HdrToneMapMode.OFF -> false
        HdrToneMapMode.AUTO -> playerState.videoColorInfo.isHdr && !playerState.videoColorInfo.isHardwareToneMapped
    }

    val detectedMetricsLabel = buildString {
        if (playerState.videoWidth > 0 && playerState.videoHeight > 0) {
            append(
                String.format(
                    Locale.US,
                    "%d×%d · %.2f",
                    playerState.videoWidth,
                    playerState.videoHeight,
                    playerState.videoAspectRatio
                )
            )
        } else {
            append(String.format(Locale.US, "比例 %.2f", playerState.videoAspectRatio))
        }
        if (colorBadge.isNotBlank()) {
            append(" · ")
            append(colorBadge)
        }
    }

    SpatialInspectorSheet(
        height = 398.dp,
        headerStart = {
            SpatialSegmentedTabs(
                tabs = tabs,
                selectedIndex = clampedSelectedTab,
                onSelect = { selectedTab = it }
            )
        },
        headerEnd = {
            InspectorMetadataBadge(text = detectedMetricsLabel)
        },
        onClose = onClose
    ) {
        if (clampedSelectedTab == 0) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // 区块 1：3 境空间环境等宽视觉卡片
                InspectorSectionWell {
                    Text(
                        text = "空间环境",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = SpatialPalette.TextPrimary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        EnvironmentMode.entries.forEach { mode ->
                            EnvironmentVisualCard(
                                mode = mode,
                                selected = cinemaState.environmentMode == mode,
                                onClick = { onSelectEnvironment(mode) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                // 区块 2：银幕尺寸 + 观影距离双滑条卡
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    SpatialSliderControlCard(
                        title = "银幕大小",
                        valueLabel = "${(cinemaState.screenScale * 100).roundToInt()}%",
                        value = cinemaState.screenScale,
                        valueRange = CinemaUiState.MIN_SCREEN_SCALE..CinemaUiState.MAX_SCREEN_SCALE,
                        enabled = !isVrSpherical,
                        onValueChange = { target ->
                            onSetScale?.invoke(target) ?: onAdjustScale(target - cinemaState.screenScale)
                        },
                        onMinus = { onAdjustScale(-0.1f) },
                        onPlus = { onAdjustScale(0.1f) },
                        modifier = Modifier.weight(1f)
                    )
                    SpatialSliderControlCard(
                        title = "观影距离",
                        valueLabel = String.format(Locale.US, "%.1f 米", cinemaState.screenDistanceMeters),
                        value = cinemaState.screenDistanceMeters,
                        valueRange = CinemaUiState.MIN_SCREEN_DISTANCE_METERS..CinemaUiState.MAX_SCREEN_DISTANCE_METERS,
                        enabled = !isVrSpherical,
                        onValueChange = { target ->
                            onSetDistance?.invoke(target) ?: onAdjustDistance(target - cinemaState.screenDistanceMeters)
                        },
                        onMinus = { onAdjustDistance(-0.25f) },
                        onPlus = { onAdjustDistance(0.25f) },
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(modifier = Modifier.weight(1f))

                // 底部提示与复位
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = if (isVrSpherical) {
                            "全景球幕模式下自动铺满视场；长按右手柄 Meta 键可随时重置正前方"
                        } else {
                            "按住任一手柄侧扳机即可自由拖拽银幕位置，拖拽时上下推摇杆可实时调距"
                        },
                        fontSize = 11.5.sp,
                        color = SpatialPalette.TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    HudPillAction(
                        icon = Icons.Rounded.Refresh,
                        label = if (cinemaState.screenYawDeg != 0f || cinemaState.screenPitchDeg != 0f) {
                            "复位银幕"
                        } else {
                            "恢复默认"
                        },
                        compact = true,
                        onClick = onResetDisplay
                    )
                }
            }
        } else if (clampedSelectedTab == 1) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // 区块 1：HDR 映射模式（自动 / HDR10 / HLG / 关闭）
                InspectorSectionWell {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "HDR 色调映射模式",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = SpatialPalette.TextPrimary
                        )
                        Text(
                            text = if (colorBadge.isNotBlank()) {
                                "识别片源：$colorBadge"
                            } else {
                                "识别片源：SDR"
                            },
                            style = tabularNumberStyle(MaterialTheme.typography.labelMedium),
                            fontSize = 12.sp,
                            color = SpatialPalette.TextSecondary
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        HdrToneMapMode.entries.forEach { mode ->
                            EqualWidthOptionTile(
                                label = mode.label,
                                selected = colorCfg.hdrMode == mode,
                                onClick = { onUpdateVideoColorConfig(colorCfg.copy(hdrMode = mode)) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                // 区块 2：HDR 峰值映射 + 画面亮度/曝光（滑块 + 加减）
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    SpatialSliderControlCard(
                        title = "HDR 峰值映射",
                        valueLabel = "${colorCfg.hdrPeakNits.roundToInt()} nit",
                        value = colorCfg.hdrPeakNits,
                        valueRange = VideoColorConfig.MIN_HDR_PEAK_NITS..VideoColorConfig.MAX_HDR_PEAK_NITS,
                        enabled = isHdrToneMapActive,
                        onValueChange = { v -> onUpdateVideoColorConfig(colorCfg.copy(hdrPeakNits = v)) },
                        onMinus = { onUpdateVideoColorConfig(colorCfg.copy(hdrPeakNits = colorCfg.hdrPeakNits - 100f)) },
                        onPlus = { onUpdateVideoColorConfig(colorCfg.copy(hdrPeakNits = colorCfg.hdrPeakNits + 100f)) },
                        modifier = Modifier.weight(1f)
                    )
                    SpatialSliderControlCard(
                        title = "亮度 / 曝光",
                        valueLabel = "${(colorCfg.exposure * 100).roundToInt()}%",
                        value = colorCfg.exposure,
                        valueRange = VideoColorConfig.MIN_EXPOSURE..VideoColorConfig.MAX_EXPOSURE,
                        onValueChange = { v -> onUpdateVideoColorConfig(colorCfg.copy(exposure = v)) },
                        onMinus = { onUpdateVideoColorConfig(colorCfg.copy(exposure = colorCfg.exposure - 0.05f)) },
                        onPlus = { onUpdateVideoColorConfig(colorCfg.copy(exposure = colorCfg.exposure + 0.05f)) },
                        modifier = Modifier.weight(1f)
                    )
                }

                // 区块 3：对比度 + 饱和度 + 暗部伽马（三列滑块 + 加减）
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    SpatialSliderControlCard(
                        title = "对比度",
                        valueLabel = "${(colorCfg.contrast * 100).roundToInt()}%",
                        value = colorCfg.contrast,
                        valueRange = VideoColorConfig.MIN_CONTRAST..VideoColorConfig.MAX_CONTRAST,
                        onValueChange = { v -> onUpdateVideoColorConfig(colorCfg.copy(contrast = v)) },
                        onMinus = { onUpdateVideoColorConfig(colorCfg.copy(contrast = colorCfg.contrast - 0.05f)) },
                        onPlus = { onUpdateVideoColorConfig(colorCfg.copy(contrast = colorCfg.contrast + 0.05f)) },
                        modifier = Modifier.weight(1f)
                    )
                    SpatialSliderControlCard(
                        title = "饱和度",
                        valueLabel = "${(colorCfg.saturation * 100).roundToInt()}%",
                        value = colorCfg.saturation,
                        valueRange = VideoColorConfig.MIN_SATURATION..VideoColorConfig.MAX_SATURATION,
                        onValueChange = { v -> onUpdateVideoColorConfig(colorCfg.copy(saturation = v)) },
                        onMinus = { onUpdateVideoColorConfig(colorCfg.copy(saturation = colorCfg.saturation - 0.05f)) },
                        onPlus = { onUpdateVideoColorConfig(colorCfg.copy(saturation = colorCfg.saturation + 0.05f)) },
                        modifier = Modifier.weight(1f)
                    )
                    SpatialSliderControlCard(
                        title = "暗部伽马",
                        valueLabel = String.format(Locale.US, "%.2f", colorCfg.gamma),
                        value = colorCfg.gamma,
                        valueRange = VideoColorConfig.MIN_GAMMA..VideoColorConfig.MAX_GAMMA,
                        onValueChange = { v -> onUpdateVideoColorConfig(colorCfg.copy(gamma = v)) },
                        onMinus = { onUpdateVideoColorConfig(colorCfg.copy(gamma = colorCfg.gamma - 0.05f)) },
                        onPlus = { onUpdateVideoColorConfig(colorCfg.copy(gamma = colorCfg.gamma + 0.05f)) },
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(modifier = Modifier.weight(1f))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = if (playerState.videoColorInfo.isHardwareToneMapped) {
                            "Quest 杜比视界硬件引擎已自动完成色彩映射，请保持「自动」；强选 HDR10/HLG 会造成二次映射局部过饱和"
                        } else {
                            "峰值越低画面越明亮通透，越高保留更多高光层次；暂停时拖动滑块也会实时预览"
                        },
                        fontSize = 11.5.sp,
                        color = SpatialPalette.TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    HudPillAction(
                        icon = Icons.Rounded.Refresh,
                        label = "恢复默认色彩",
                        compact = true,
                        onClick = onResetVideoColorConfig
                    )
                }
            }
        } else if (clampedSelectedTab == 2) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // 正交区块 1：银幕形态（4 等宽格）
                InspectorSectionWell {
                    Text(
                        text = "银幕形态",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = SpatialPalette.TextPrimary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        PROJECTION_OPTIONS.forEach { option ->
                            EqualWidthOptionTile(
                                label = option.label,
                                selected = activeFormat.projection == option.projection,
                                onClick = {
                                    onSelectFormat(activeFormat.copy(projection = option.projection))
                                },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                // 正交区块 2：3D 立体格式（3 等宽格）
                InspectorSectionWell {
                    Text(
                        text = "3D 立体格式",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = SpatialPalette.TextPrimary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        STEREO_OPTIONS.forEach { option ->
                            EqualWidthOptionTile(
                                label = option.label,
                                selected = activeFormat.stereoLayout == option.layout,
                                onClick = {
                                    onSelectFormat(activeFormat.copy(stereoLayout = option.layout))
                                },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                // 正交区块 3：画面比例（5 等宽格）
                InspectorSectionWell {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "画面比例",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = SpatialPalette.TextPrimary
                        )
                        if (isVrSpherical) {
                            Text(
                                text = "全景球幕模式自动铺满，无需手动切比例",
                                fontSize = 11.sp,
                                color = SpatialPalette.TextMuted
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ASPECT_OPTIONS.forEach { option ->
                            EqualWidthOptionTile(
                                label = option.label,
                                selected = playerState.aspectOverride == option.override,
                                enabled = !isVrSpherical,
                                onClick = { onSelectAspectOverride(option.override) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        } else {
            VrStereoAutofocusTabContent(
                cinemaState = cinemaState,
                onSetCompareOriginal = onSetVrStereoCompareOriginal,
                onSetAutofocusEnabled = onSetVrAutofocusEnabled,
                onSetAutofocusStrength = onSetVrAutofocusStrength,
                onSetAutofocusDebugOverlayEnabled = onSetVrAutofocusDebugOverlayEnabled
            )
        }
    }
}

/**
 * 画面设置第 4 页签「近距对焦」（总高 <= 240dp，手追 297dp / 手柄 309dp 双模式极简清爽零裁剪）：
 * - 卡片 1「近距自动对焦」：开关胶囊 + 实时状态徽章 + 3 档舒适强度（柔和 / 标准 / 强力）+ 白话说明；
 * - 卡片 2「调试与实时监控」：实时减压 / 估算距离 / 命中区域遥测摘要 + 「视野悬浮调试」开关胶囊；
 * - 底栏：跳进度瞬时响应提示 + 「按住对比原片」。
 */
@Composable
private fun ColumnScope.VrStereoAutofocusTabContent(
    cinemaState: CinemaUiState,
    onSetCompareOriginal: (Boolean) -> Unit,
    onSetAutofocusEnabled: (Boolean) -> Unit,
    onSetAutofocusStrength: (VrAutofocusStrength) -> Unit,
    onSetAutofocusDebugOverlayEnabled: (Boolean) -> Unit
) {
    val autofocusCfg = cinemaState.vrAutofocusConfig
    val snapshot = cinemaState.vrStereoRuntimeSnapshot
    val canCompareOriginal = autofocusCfg.enabled

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .weight(1f),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 卡片 1：近距自动对焦主卡
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0x520C1018))
                .border(0.8.dp, SpatialPalette.GlassBorderSubtle, RoundedCornerShape(18.dp))
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "近距自动对焦",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = SpatialPalette.TextPrimary,
                    maxLines = 1
                )
                VrAutofocusTogglePill(
                    enabled = autofocusCfg.enabled,
                    onToggle = { onSetAutofocusEnabled(!autofocusCfg.enabled) }
                )
                Spacer(modifier = Modifier.weight(1f))
                VrAutofocusLiveStatusBadge(
                    autofocusEnabled = autofocusCfg.enabled,
                    isReliefActive = snapshot.isReliefActive,
                    autofocusOffsetDeg = snapshot.autofocusOffsetDeg,
                    statusReason = snapshot.statusReason
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                VrAutofocusStrength.entries.forEach { strength ->
                    VrCompactOptionTile(
                        label = strength.label,
                        selected = autofocusCfg.strength == strength,
                        enabled = autofocusCfg.enabled,
                        onClick = { onSetAutofocusStrength(strength) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            Text(
                text = "贴脸/接吻时平滑推远减压，中远景与边缘贴耳自动静默防干扰",
                fontSize = 11.5.sp,
                color = SpatialPalette.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        // 卡片 2：调试与实时监控卡
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0x520C1018))
                .border(0.8.dp, SpatialPalette.GlassBorderSubtle, RoundedCornerShape(18.dp))
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                val distSummary = snapshot.estimatedDistanceMeters
                    ?.takeIf { it.isFinite() && it in 0.05f..25f }
                    ?.let { String.format(Locale.US, "约 %.2fm", it) }
                    ?: "约 --"
                val zoneSuffix = snapshot.activeZone
                    .takeIf { it.isNotBlank() }
                    ?.let { "($it)" }
                    .orEmpty()
                val telemetryLine = if (autofocusCfg.enabled) {
                    "当前减压 ${formatSignedDegrees(snapshot.autofocusOffsetDeg)} · 估算$distSummary · 命中 ${snapshot.matchedPatchCount}/${snapshot.totalPatchCount}区$zoneSuffix"
                } else {
                    "当前减压 0.0° · 自动对焦未开启（0 开销硬件直出）"
                }
                Text(
                    text = telemetryLine,
                    style = tabularNumberStyle(MaterialTheme.typography.labelMedium),
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = SpatialPalette.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "隐藏播控栏后仍可在视野顶部实时查看减压数据",
                    fontSize = 11.sp,
                    color = SpatialPalette.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            VrDebugOverlayTogglePill(
                enabled = autofocusCfg.debugOverlayEnabled,
                onToggle = { onSetAutofocusDebugOverlayEnabled(!autofocusCfg.debugOverlayEnabled) }
            )
        }

        Spacer(modifier = Modifier.weight(1f))

        // 底栏：状态提示 + 按住对比原片
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = if (cinemaState.vrStereoCompareOriginal) {
                    "正在对比原片（松手自动恢复当前效果）"
                } else {
                    "跳进度瞬时匹配最佳减压 · 正常播放平滑过渡"
                },
                fontSize = 12.sp,
                color = if (cinemaState.vrStereoCompareOriginal) {
                    SpatialPalette.WarningAmber
                } else {
                    SpatialPalette.TextMuted
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(12.dp))
            VrHoldToComparePill(
                labelIdle = "按住对比原片",
                labelActive = "对比原片中",
                isComparing = cinemaState.vrStereoCompareOriginal,
                enabled = canCompareOriginal,
                onCompareChange = onSetCompareOriginal
            )
        }
    }
}

@Composable
private fun VrDebugOverlayTogglePill(
    enabled: Boolean,
    onToggle: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val shape = SpatialPalette.PillShape
    val bgColorState = animateColorAsState(
        targetValue = when {
            enabled -> SpatialPalette.PrimaryButtonBg
            hoverState.isPressed -> SpatialPalette.SecondaryButtonPressedBg
            hoverState.isHovered -> SpatialPalette.SecondaryButtonHoverBg
            else -> SpatialPalette.SecondaryButtonBg
        },
        animationSpec = tween(100),
        label = "vrDebugOverlayToggleBg"
    )
    val contentColor = if (enabled) SpatialPalette.PrimaryButtonContent else SpatialPalette.TextPrimary

    Row(
        modifier = Modifier
            .height(34.dp)
            .spatialHoverScale(
                hovered = hoverState.isHovered,
                pressed = hoverState.isPressed,
                targetScale = 1.03f,
                pressedScale = 0.965f
            )
            .clip(shape)
            .drawBehind { drawRect(bgColorState.value) }
            .border(
                width = if (enabled || hoverState.isHovered) 1.1.dp else 0.85.dp,
                brush = if (enabled || hoverState.isHovered) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
                shape = shape
            )
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onToggle
            )
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(if (enabled) Color(0xFF0EA5E9) else SpatialPalette.TextMuted)
        )
        Text(
            text = if (enabled) "视野悬浮调试 · 开" else "视野悬浮调试",
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = contentColor,
            maxLines = 1
        )
    }
}

private fun formatSignedDegrees(deg: Float): String {
    val safe = if (deg.isFinite()) deg else 0f
    val snapped = if (abs(safe) < 0.045f) 0f else safe
    return if (snapped == 0f) "0.0°" else String.format(Locale.US, "%+.1f°", snapped)
}

@Composable
private fun VrAutofocusTogglePill(
    enabled: Boolean,
    onToggle: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val shape = SpatialPalette.PillShape
    val bgColorState = animateColorAsState(
        targetValue = when {
            enabled -> SpatialPalette.PrimaryButtonBg
            hoverState.isPressed -> SpatialPalette.SecondaryButtonPressedBg
            hoverState.isHovered -> SpatialPalette.SecondaryButtonHoverBg
            else -> SpatialPalette.SecondaryButtonBg
        },
        animationSpec = tween(100),
        label = "vrAfToggleBg"
    )
    val contentColor = if (enabled) SpatialPalette.PrimaryButtonContent else SpatialPalette.TextPrimary

    Row(
        modifier = Modifier
            .height(32.dp)
            .spatialHoverScale(
                hovered = hoverState.isHovered,
                pressed = hoverState.isPressed,
                targetScale = 1.03f,
                pressedScale = 0.965f
            )
            .clip(shape)
            .drawBehind { drawRect(bgColorState.value) }
            .border(
                width = if (enabled || hoverState.isHovered) 1.dp else 0.8.dp,
                brush = if (enabled || hoverState.isHovered) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
                shape = shape
            )
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onToggle
            )
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(if (enabled) Color(0xFF16A34A) else SpatialPalette.TextMuted)
        )
        Text(
            text = if (enabled) "已开启" else "已关闭",
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = contentColor,
            maxLines = 1
        )
    }
}

@Composable
private fun VrCompactOptionTile(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val hoverState = rememberSpatialHoverState()
    val hovered = hoverState.isHovered && enabled
    val pressed = hoverState.isPressed && enabled
    val shape = RoundedCornerShape(10.dp)
    val bgColorState = animateColorAsState(
        targetValue = when {
            selected && enabled -> SpatialPalette.PrimaryButtonBg
            selected && !enabled -> SpatialPalette.PrimaryButtonBg.copy(alpha = 0.30f)
            !enabled -> Color(0x0DFFFFFF)
            pressed -> SpatialPalette.SecondaryButtonPressedBg
            hovered -> SpatialPalette.SecondaryButtonHoverBg
            else -> Color(0x18FFFFFF)
        },
        animationSpec = tween(100),
        label = "vrCompactOptBg"
    )
    val textColor = when {
        selected -> SpatialPalette.PrimaryButtonContent
        !enabled -> SpatialPalette.TextSubtle
        else -> SpatialPalette.TextPrimary
    }

    Box(
        modifier = modifier
            .height(32.dp)
            .spatialHoverScale(
                hovered = hovered && !selected,
                pressed = pressed,
                targetScale = 1.022f,
                pressedScale = 0.975f
            )
            .clip(shape)
            .drawBehind { drawRect(bgColorState.value) }
            .border(
                width = if ((selected || hovered) && enabled) 1.dp else 0.75.dp,
                brush = if ((selected || hovered) && enabled) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
                shape = shape
            )
            .hoverable(hoverState.interactionSource, enabled = enabled)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                enabled = enabled,
                onClick = onClick
            )
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = textColor,
            maxLines = 1
        )
    }
}

@Composable
private fun VrAutofocusLiveStatusBadge(
    autofocusEnabled: Boolean,
    isReliefActive: Boolean,
    autofocusOffsetDeg: Float,
    statusReason: String
) {
    val reliefLive = autofocusEnabled && isReliefActive && autofocusOffsetDeg >= 0.05f
    val label = when {
        !autofocusEnabled -> "未开启"
        reliefLive -> "减压中 ${formatSignedDegrees(autofocusOffsetDeg)}"
        statusReason.isNotBlank() && statusReason != "未开启" -> statusReason
        else -> "待命"
    }
    val bgColor = when {
        reliefLive -> Color(0x2638E8FF)
        autofocusEnabled && statusReason.startsWith("待命") -> Color(0x204ADE80)
        autofocusEnabled && (statusReason.contains("保持") || statusReason.contains("回落")) -> Color(0x22FBBF24)
        else -> SpatialPalette.BadgeGlassBg
    }
    val borderColor = when {
        reliefLive -> Color(0x6638E8FF)
        autofocusEnabled && statusReason.startsWith("待命") -> Color(0x524ADE80)
        autofocusEnabled && (statusReason.contains("保持") || statusReason.contains("回落")) -> Color(0x52FBBF24)
        else -> SpatialPalette.BadgeGlassBorder
    }
    val textColor = when {
        reliefLive -> Color(0xFF7CEEFF)
        autofocusEnabled && statusReason.startsWith("待命") -> SpatialPalette.SuccessMint
        autofocusEnabled && (statusReason.contains("保持") || statusReason.contains("回落")) -> SpatialPalette.WarningAmber
        else -> SpatialPalette.TextSecondary
    }

    Surface(
        shape = SpatialPalette.PillShape,
        color = bgColor,
        border = BorderStroke(0.75.dp, borderColor)
    ) {
        Text(
            text = label,
            style = tabularNumberStyle(MaterialTheme.typography.labelSmall),
            fontSize = 11.5.sp,
            fontWeight = if (reliefLive) FontWeight.SemiBold else FontWeight.Medium,
            color = textColor,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun VrHoldToComparePill(
    labelIdle: String = "按住对比原片",
    labelActive: String = "对比原片中",
    isComparing: Boolean,
    enabled: Boolean,
    onCompareChange: (Boolean) -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val latestOnCompare by rememberUpdatedState(onCompareChange)
    val hovered = hoverState.isHovered && enabled
    val shape = SpatialPalette.PillShape
    val bgColorState = animateColorAsState(
        targetValue = when {
            isComparing -> SpatialPalette.WarningAmber
            !enabled -> Color(0x10FFFFFF)
            hovered -> SpatialPalette.SecondaryButtonHoverBg
            else -> SpatialPalette.SecondaryButtonBg
        },
        animationSpec = tween(90),
        label = "vrHoldCompareBg"
    )
    val contentColor = when {
        isComparing -> SpatialPalette.PrimaryButtonContent
        enabled -> SpatialPalette.TextPrimary
        else -> SpatialPalette.TextMuted
    }

    Row(
        modifier = Modifier
            .height(31.dp)
            .spatialHoverScale(
                hovered = hovered && !isComparing,
                pressed = isComparing,
                targetScale = 1.032f,
                pressedScale = 0.965f
            )
            .clip(shape)
            .drawBehind { drawRect(bgColorState.value) }
            .border(
                width = if (isComparing || hovered) 1.15.dp else 0.85.dp,
                brush = if (isComparing || hovered) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
                shape = shape
            )
            .hoverable(hoverState.interactionSource, enabled = enabled)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    latestOnCompare(true)
                    try {
                        waitForUpOrCancellation()
                    } finally {
                        latestOnCompare(false)
                    }
                }
            }
            .padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Icon(
            imageVector = Icons.Rounded.Compare,
            contentDescription = labelIdle,
            tint = contentColor,
            modifier = Modifier.size(14.dp)
        )
        Text(
            text = if (isComparing) labelActive else labelIdle,
            fontSize = 11.5.sp,
            fontWeight = if (isComparing) FontWeight.SemiBold else FontWeight.Medium,
            color = contentColor,
            maxLines = 1
        )
    }
}

/**
 * 选集与播放队列双列竖向网格面板（398dp 高）：
 * - 一屏同显 10 项，自动定位至正在播放条目，支持手柄摇杆顺滑上下翻页。
 */
@Composable
private fun PlaybackQueueInspectorSheet(
    queue: List<PlaybackQueueEntry>,
    currentIndex: Int,
    autoPlayNextEnabled: Boolean,
    episodes: List<Episode>,
    activeEpisodeId: String?,
    onPlayQueueIndex: (Int) -> Unit,
    onToggleAutoPlayNext: () -> Unit,
    onShuffleRemainingQueue: () -> Unit,
    onPlayEpisode: (Episode) -> Unit,
    onClose: () -> Unit
) {
    val usingUnifiedQueue = queue.isNotEmpty()
    val safeIndex = if (usingUnifiedQueue && currentIndex in queue.indices) currentIndex else 0
    val hasRemainingToShuffle = usingUnifiedQueue && safeIndex + 1 < queue.size
    val titleText = when {
        usingUnifiedQueue && queue.any { it.subtitleLabel.startsWith("CD", ignoreCase = true) || it.subtitleLabel.startsWith("Disc", ignoreCase = true) || it.subtitleLabel.startsWith("Part", ignoreCase = true) } ->
            "分段选盘"
        usingUnifiedQueue -> "播放队列"
        else -> "剧集选集"
    }
    val progressBadge = if (usingUnifiedQueue) {
        "${if (currentIndex in queue.indices) currentIndex + 1 else 1} / ${queue.size}"
    } else {
        "共 ${episodes.size} 集"
    }

    SpatialInspectorSheet(
        height = 398.dp,
        headerStart = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = titleText,
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = SpatialPalette.TextPrimary
                )
                InspectorMetadataBadge(text = progressBadge)
            }
        },
        headerEnd = {
            if (usingUnifiedQueue) {
                HudPillAction(
                    icon = Icons.Rounded.Repeat,
                    label = if (autoPlayNextEnabled) "自动连播" else "单曲停止",
                    active = autoPlayNextEnabled,
                    compact = true,
                    onClick = onToggleAutoPlayNext
                )
                HudPillAction(
                    icon = Icons.Rounded.Shuffle,
                    label = "打乱剩余",
                    enabled = hasRemainingToShuffle,
                    compact = true,
                    onClick = onShuffleRemainingQueue
                )
            }
        },
        onClose = onClose
    ) {
        val gridState = rememberLazyGridState()
        val queueItemKeys = remember(queue) {
            val seenCounts = HashMap<String, Int>(queue.size)
            queue.map { entry ->
                val baseId = entry.item.id
                val occ = seenCounts.getOrDefault(baseId, 0)
                seenCounts[baseId] = occ + 1
                if (occ == 0) "q_$baseId" else "q_${baseId}#$occ"
            }
        }
        if (usingUnifiedQueue) {
            LaunchedEffect(currentIndex, queue.size) {
                if (currentIndex in queue.indices) {
                    gridState.scrollToItem((currentIndex - 2).coerceAtLeast(0))
                }
            }
        } else {
            LaunchedEffect(activeEpisodeId, episodes.size) {
                val activeIdx = episodes.indexOfFirst { it.id == activeEpisodeId }
                if (activeIdx >= 0) {
                    gridState.scrollToItem((activeIdx - 2).coerceAtLeast(0))
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0x520C1018))
                .border(0.8.dp, SpatialPalette.GlassBorderSubtle, RoundedCornerShape(18.dp))
        ) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                state = gridState,
                modifier = Modifier
                    .fillMaxSize()
                    .verticalGridGlassScrollbar(gridState),
                contentPadding = PaddingValues(start = 10.dp, end = 14.dp, top = 10.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (usingUnifiedQueue) {
                    gridItemsIndexed(
                        items = queue,
                        key = { idx, _ -> queueItemKeys[idx] }
                    ) { idx, entry ->
                        QueueGridItemCard(
                            indexNumber = idx + 1,
                            title = entry.item.title,
                            subtitle = entry.subtitleLabel,
                            selected = idx == currentIndex,
                            onClick = { onPlayQueueIndex(idx) }
                        )
                    }
                } else {
                    gridItemsIndexed(
                        items = episodes,
                        key = { _, ep -> "ep_grid_${ep.id}" }
                    ) { _, ep ->
                        val title = ep.title.takeIf { it.isNotBlank() } ?: "第 ${ep.episodeNumber} 集"
                        QueueGridItemCard(
                            indexNumber = ep.episodeNumber,
                            title = title,
                            subtitle = "第 ${ep.episodeNumber} 集",
                            selected = ep.id == activeEpisodeId,
                            onClick = { onPlayEpisode(ep) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SpatialInspectorSheet(
    height: Dp,
    headerStart: @Composable () -> Unit,
    headerEnd: (@Composable () -> Unit)? = null,
    onClose: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(height),
        shape = RoundedCornerShape(28.dp),
        color = Color.Transparent,
        border = BorderStroke(1.dp, SpatialPalette.GlassRimBrush)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(SpatialPalette.ModalGlassBrush)
        ) {
            // 顶部柔和镜面高光，营造空间玻璃层次
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .align(Alignment.TopCenter)
                    .background(SpatialPalette.AmbientTopGlowBrush)
            )

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    headerStart()
                    Spacer(modifier = Modifier.weight(1f))
                    headerEnd?.invoke()
                    SpatialModalCloseButton(
                        onClick = onClose,
                        label = "关闭",
                        compactSize = 34.dp,
                        compactIconSize = 16.dp,
                        handHeight = 48.dp
                    )
                }

                HorizontalDivider(
                    thickness = 0.8.dp,
                    color = SpatialPalette.DividerHairline
                )

                content()
            }
        }
    }
}

@Composable
private fun SpatialSegmentedTabs(
    tabs: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit
) {
    Row(
        modifier = Modifier
            .clip(SpatialPalette.PillShape)
            .background(SpatialPalette.SegmentedTrackBg)
            .border(0.85.dp, SpatialPalette.GlassRimBrush, SpatialPalette.PillShape)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        tabs.forEachIndexed { index, label ->
            val selected = index == selectedIndex
            val hoverState = rememberSpatialHoverState()
            val bgColorState = animateColorAsState(
                targetValue = when {
                    selected -> SpatialPalette.PrimaryButtonBg
                    hoverState.isPressed -> SpatialPalette.SecondaryButtonPressedBg
                    hoverState.isHovered -> SpatialPalette.SecondaryButtonHoverBg
                    else -> Color.Transparent
                },
                animationSpec = tween(110),
                label = "segTabBg"
            )
            Box(
                modifier = Modifier
                    .height(30.dp)
                    .clip(SpatialPalette.PillShape)
                    .drawBehind {
                        val color = bgColorState.value
                        if (color.alpha > 0f) drawRect(color)
                    }
                    .hoverable(hoverState.interactionSource)
                    .clickable(
                        interactionSource = hoverState.interactionSource,
                        indication = null,
                        onClick = { onSelect(index) }
                    )
                    .padding(horizontal = 15.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (selected) SpatialPalette.PrimaryButtonContent else SpatialPalette.TextSecondary,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun InspectorMetadataBadge(text: String) {
    Surface(
        shape = SpatialPalette.PillShape,
        color = SpatialPalette.BadgeGlassBg,
        border = BorderStroke(0.75.dp, SpatialPalette.BadgeGlassBorder)
    ) {
        Text(
            text = text,
            style = tabularNumberStyle(MaterialTheme.typography.labelSmall),
            fontSize = 11.5.sp,
            color = SpatialPalette.TextSecondary,
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 4.5.dp)
        )
    }
}

@Composable
private fun InspectorSectionWell(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0x520C1018))
            .border(0.8.dp, SpatialPalette.GlassBorderSubtle, RoundedCornerShape(18.dp))
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
        content = content
    )
}

@Composable
private fun EqualWidthOptionTile(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val hoverState = rememberSpatialHoverState()
    val hovered = hoverState.isHovered && enabled
    val pressed = hoverState.isPressed && enabled
    val shape = RoundedCornerShape(12.dp)
    val bgColorState = animateColorAsState(
        targetValue = when {
            selected && enabled -> SpatialPalette.PrimaryButtonBg
            selected && !enabled -> SpatialPalette.PrimaryButtonBg.copy(alpha = 0.35f)
            !enabled -> Color(0x0DFFFFFF)
            pressed -> SpatialPalette.SecondaryButtonPressedBg
            hovered -> SpatialPalette.SecondaryButtonHoverBg
            else -> Color(0x18FFFFFF)
        },
        animationSpec = tween(100),
        label = "eqOptionBg"
    )
    val textColor = when {
        selected -> SpatialPalette.PrimaryButtonContent
        !enabled -> SpatialPalette.TextSubtle
        else -> SpatialPalette.TextPrimary
    }

    Box(
        modifier = modifier
            .height(36.dp)
            .spatialHoverScale(
                hovered = hovered && !selected,
                pressed = pressed,
                targetScale = 1.022f,
                pressedScale = 0.975f
            )
            .clip(shape)
            .drawBehind { drawRect(bgColorState.value) }
            .border(
                width = if ((selected || hovered) && enabled) 1.dp else 0.75.dp,
                brush = if ((selected || hovered) && enabled) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
                shape = shape
            )
            .hoverable(hoverState.interactionSource, enabled = enabled)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                enabled = enabled,
                onClick = onClick
            )
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 12.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun EnvironmentVisualCard(
    mode: EnvironmentMode,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val hoverState = rememberSpatialHoverState()
    val shape = RoundedCornerShape(14.dp)
    val bgColorState = animateColorAsState(
        targetValue = when {
            selected -> SpatialPalette.PrimaryButtonBg
            hoverState.isPressed -> SpatialPalette.SecondaryButtonPressedBg
            hoverState.isHovered -> SpatialPalette.SecondaryButtonHoverBg
            else -> Color(0x18FFFFFF)
        },
        animationSpec = tween(110),
        label = "envVisualCardBg"
    )
    val subtitle = when (mode) {
        EnvironmentMode.MR_PASSTHROUGH -> "真实空间视野"
        EnvironmentMode.MR_DIMMED_PASSTHROUGH -> "柔暗聚光观影"
        EnvironmentMode.VR_AMBIENT -> "沉浸影院光晕"
    }
    val titleColor = if (selected) SpatialPalette.PrimaryButtonContent else SpatialPalette.TextPrimary
    val subColor = if (selected) SpatialPalette.PrimaryButtonContent.copy(alpha = 0.68f) else SpatialPalette.TextMuted

    Row(
        modifier = modifier
            .height(54.dp)
            .spatialHoverScale(
                hovered = hoverState.isHovered && !selected,
                pressed = hoverState.isPressed,
                targetScale = 1.022f,
                pressedScale = 0.975f
            )
            .clip(shape)
            .drawBehind { drawRect(bgColorState.value) }
            .border(
                width = if (selected || hoverState.isHovered) 1.15.dp else 0.8.dp,
                brush = if (selected || hoverState.isHovered) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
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
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        EnvironmentSwatchOrb(mode = mode, size = 18.dp)
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            Text(
                text = mode.displayName,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = titleColor,
                maxLines = 1
            )
            Text(
                text = subtitle,
                fontSize = 11.sp,
                color = subColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = "已启用",
                tint = SpatialPalette.PrimaryButtonContent,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
private fun SpatialSliderControlCard(
    title: String,
    valueLabel: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    Column(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.45f)
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0x520C1018))
            .border(0.8.dp, SpatialPalette.GlassBorderSubtle, RoundedCornerShape(18.dp))
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = title,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = SpatialPalette.TextPrimary
            )
            Text(
                text = valueLabel,
                style = tabularNumberStyle(MaterialTheme.typography.labelMedium),
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = SpatialPalette.TextPrimary
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SpatialGlassIconButton(
                icon = Icons.Rounded.Remove,
                contentDescription = "减小$title",
                size = 28.dp,
                iconSize = 15.dp,
                shape = CircleShape,
                enabled = enabled,
                onClick = onMinus
            )
            Slider(
                value = value.coerceIn(valueRange.start, valueRange.endInclusive),
                onValueChange = onValueChange,
                valueRange = valueRange,
                enabled = enabled,
                modifier = Modifier
                    .weight(1f)
                    .height(24.dp),
                colors = SliderDefaults.colors(
                    thumbColor = Color.White,
                    activeTrackColor = SpatialPalette.ProgressActive,
                    inactiveTrackColor = SpatialPalette.ProgressTrack,
                    disabledThumbColor = Color(0x88FFFFFF),
                    disabledActiveTrackColor = Color(0x66FFFFFF),
                    disabledInactiveTrackColor = Color(0x22FFFFFF)
                )
            )
            SpatialGlassIconButton(
                icon = Icons.Rounded.Add,
                contentDescription = "增大$title",
                size = 28.dp,
                iconSize = 15.dp,
                shape = CircleShape,
                enabled = enabled,
                onClick = onPlus
            )
        }
    }
}

@Composable
private fun QueueGridItemCard(
    indexNumber: Int,
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val shape = RoundedCornerShape(14.dp)
    val bgColorState = animateColorAsState(
        targetValue = when {
            selected -> SpatialPalette.PrimaryButtonBg
            hoverState.isPressed -> SpatialPalette.SecondaryButtonPressedBg
            hoverState.isHovered -> SpatialPalette.SecondaryButtonHoverBg
            else -> Color(0x14FFFFFF)
        },
        animationSpec = tween(100),
        label = "queueGridItemBg"
    )
    val primaryColor = if (selected) SpatialPalette.PrimaryButtonContent else SpatialPalette.TextPrimary
    val secondaryColor = if (selected) SpatialPalette.PrimaryButtonContent.copy(alpha = 0.68f) else SpatialPalette.TextMuted

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .spatialHoverScale(
                hovered = hoverState.isHovered && !selected,
                pressed = hoverState.isPressed,
                targetScale = 1.015f,
                pressedScale = 0.985f
            )
            .clip(shape)
            .drawBehind { drawRect(bgColorState.value) }
            .border(
                width = if (selected || hoverState.isHovered) 1.dp else 0.75.dp,
                brush = if (selected || hoverState.isHovered) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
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
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(if (selected) Color(0x1A10131B) else Color(0x18FFFFFF)),
            contentAlignment = Alignment.Center
        ) {
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = "正在播放",
                    tint = SpatialPalette.PrimaryButtonContent,
                    modifier = Modifier.size(16.dp)
                )
            } else {
                Text(
                    text = String.format(Locale.US, "%02d", indexNumber),
                    style = tabularNumberStyle(MaterialTheme.typography.labelSmall),
                    fontWeight = FontWeight.Bold,
                    color = SpatialPalette.TextSecondary
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            Text(
                text = title,
                fontSize = 13.sp,
                lineHeight = 16.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = primaryColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    fontSize = 11.sp,
                    lineHeight = 13.5.sp,
                    color = secondaryColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (selected) {
            Text(
                text = "播放中",
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = SpatialPalette.PrimaryButtonContent.copy(alpha = 0.85f),
                modifier = Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(Color(0x1610131B))
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            )
        }
    }
}

/**
 * 极简竖向磨砂滚动条（纯绘制期零额外排版开销，仅在内容溢出可滚时浮现）。
 */
private fun Modifier.verticalGlassScrollbar(
    state: LazyListState,
    width: Dp = 3.5.dp,
    endPadding: Dp = 4.dp,
    verticalPadding: Dp = 8.dp
): Modifier = drawWithContent {
    drawContent()
    val layoutInfo = state.layoutInfo
    val totalItems = layoutInfo.totalItemsCount
    val visibleItems = layoutInfo.visibleItemsInfo
    if (totalItems <= 0 || visibleItems.isEmpty() || visibleItems.size >= totalItems) return@drawWithContent

    val barWidthPx = width.toPx()
    val padY = verticalPadding.toPx()
    val trackHeight = (size.height - padY * 2f).coerceAtLeast(16f)
    val trackLeft = size.width - barWidthPx - endPadding.toPx()
    val corner = CornerRadius(barWidthPx / 2f, barWidthPx / 2f)

    drawRoundRect(
        color = Color(0x1AFFFFFF),
        topLeft = Offset(trackLeft, padY),
        size = Size(barWidthPx, trackHeight),
        cornerRadius = corner
    )

    val visibleFraction = (visibleItems.size.toFloat() / totalItems.toFloat()).coerceIn(0.14f, 0.92f)
    val thumbHeight = (trackHeight * visibleFraction).coerceAtLeast(22.dp.toPx())
    val maxFirstIndex = (totalItems - visibleItems.size).coerceAtLeast(1)
    val scrollProgress = (state.firstVisibleItemIndex.toFloat() / maxFirstIndex.toFloat()).coerceIn(0f, 1f)
    val thumbTop = padY + (trackHeight - thumbHeight) * scrollProgress

    drawRoundRect(
        color = Color(0x8AFFFFFF),
        topLeft = Offset(trackLeft, thumbTop),
        size = Size(barWidthPx, thumbHeight),
        cornerRadius = corner
    )
}

/**
 * 网格用极简竖向磨砂滚动条（仅在内容超过一屏时显示）。
 */
private fun Modifier.verticalGridGlassScrollbar(
    state: LazyGridState,
    width: Dp = 3.5.dp,
    endPadding: Dp = 4.dp,
    verticalPadding: Dp = 10.dp
): Modifier = drawWithContent {
    drawContent()
    val layoutInfo = state.layoutInfo
    val totalItems = layoutInfo.totalItemsCount
    val visibleItems = layoutInfo.visibleItemsInfo
    if (totalItems <= 0 || visibleItems.isEmpty() || visibleItems.size >= totalItems) return@drawWithContent

    val barWidthPx = width.toPx()
    val padY = verticalPadding.toPx()
    val trackHeight = (size.height - padY * 2f).coerceAtLeast(16f)
    val trackLeft = size.width - barWidthPx - endPadding.toPx()
    val corner = CornerRadius(barWidthPx / 2f, barWidthPx / 2f)

    drawRoundRect(
        color = Color(0x1AFFFFFF),
        topLeft = Offset(trackLeft, padY),
        size = Size(barWidthPx, trackHeight),
        cornerRadius = corner
    )

    val visibleFraction = (visibleItems.size.toFloat() / totalItems.toFloat()).coerceIn(0.14f, 0.92f)
    val thumbHeight = (trackHeight * visibleFraction).coerceAtLeast(22.dp.toPx())
    val maxFirstIndex = (totalItems - visibleItems.size).coerceAtLeast(1)
    val scrollProgress = (state.firstVisibleItemIndex.toFloat() / maxFirstIndex.toFloat()).coerceIn(0f, 1f)
    val thumbTop = padY + (trackHeight - thumbHeight) * scrollProgress

    drawRoundRect(
        color = Color(0x8AFFFFFF),
        topLeft = Offset(trackLeft, thumbTop),
        size = Size(barWidthPx, thumbHeight),
        cornerRadius = corner
    )
}

/**
 * 长按摇杆微进度悬浮胶囊：
 * - 行 1：等宽粗体偏移徽标（`+01:45` 天空亮白 / `-00:35` 暖琥珀白）+ `起点 → 目标时间` + `/ 总时长`；
 * - 行 2：自定义 `6.dp` 极简微进度条（底轨 + 起点至目标高亮偏移段 + 起点竖标 + 目标发光圆点）。
 */
@Composable
private fun MicroScrubCapsule(
    microScrub: MicroScrubState
) {
    val isForward = microScrub.deltaMs >= 0L
    val deltaColor = if (isForward) SpatialPalette.MicroScrubForward else SpatialPalette.MicroScrubBackward
    val deltaSec = microScrub.deltaMs / 1000L
    val originSec = microScrub.originPositionMs.coerceAtLeast(0L) / 1000L
    val targetSec = microScrub.targetPositionMs.coerceAtLeast(0L) / 1000L
    val durationSec = microScrub.durationMs.coerceAtLeast(0L) / 1000L
    val deltaLabel = remember(isForward, deltaSec) { formatMicroScrubDelta(microScrub.deltaMs) }
    val rangeLabel = remember(originSec, targetSec) {
        "${formatTimeMs(originSec * 1000L)}  →  ${formatTimeMs(targetSec * 1000L)}"
    }
    val durationLabel = remember(durationSec) { "/ ${formatTimeMs(durationSec * 1000L)}" }
    val safeDuration = microScrub.durationMs.coerceAtLeast(1L).toFloat()
    val originFraction = (microScrub.originPositionMs.toFloat() / safeDuration).coerceIn(0f, 1f)
    val targetFraction = (microScrub.targetPositionMs.toFloat() / safeDuration).coerceIn(0f, 1f)

    val baseTitleLarge = MaterialTheme.typography.titleLarge
    val baseLabelLarge = MaterialTheme.typography.labelLarge
    val baseLabelMedium = MaterialTheme.typography.labelMedium
    val titleLargeStyle = remember(baseTitleLarge) { tabularNumberStyle(baseTitleLarge) }
    val labelLargeStyle = remember(baseLabelLarge) { tabularNumberStyle(baseLabelLarge) }
    val labelMediumStyle = remember(baseLabelMedium) { tabularNumberStyle(baseLabelMedium) }

    Surface(
        modifier = Modifier.width(560.dp),
        shape = MicroScrubShape,
        color = Color.Transparent,
        border = MicroScrubBorder
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(SpatialPalette.HudCapsuleBrush)
                .padding(horizontal = 24.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = deltaLabel,
                    fontSize = 20.sp,
                    lineHeight = 24.sp,
                    fontWeight = FontWeight.Bold,
                    color = deltaColor,
                    style = titleLargeStyle
                )

                Text(
                    text = rangeLabel,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = SpatialPalette.TextPrimary,
                    style = labelLargeStyle
                )

                Text(
                    text = durationLabel,
                    fontSize = 13.sp,
                    color = SpatialPalette.TextMuted,
                    style = labelMediumStyle
                )
            }

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(14.dp)
            ) {
                val trackHeight = 6.dp.toPx()
                val centerY = size.height / 2f
                val trackTop = centerY - trackHeight / 2f
                val radius = trackHeight / 2f
                val cornerRadius = CornerRadius(radius, radius)

                val originX = (originFraction * size.width).coerceIn(0f, size.width)
                val targetX = (targetFraction * size.width).coerceIn(0f, size.width)
                val segStart = min(originX, targetX)
                val segEnd = max(originX, targetX)

                drawRoundRect(
                    color = Color(0x33FFFFFF),
                    topLeft = Offset(0f, trackTop),
                    size = Size(size.width, trackHeight),
                    cornerRadius = cornerRadius
                )

                if (segStart > 0f) {
                    drawRoundRect(
                        color = Color(0x4DFFFFFF),
                        topLeft = Offset(0f, trackTop),
                        size = Size(segStart, trackHeight),
                        cornerRadius = cornerRadius
                    )
                }

                val segWidth = (segEnd - segStart).coerceAtLeast(trackHeight * 0.5f)
                drawRoundRect(
                    color = Color.White,
                    topLeft = Offset(segStart.coerceAtMost((size.width - segWidth).coerceAtLeast(0f)), trackTop),
                    size = Size(segWidth.coerceAtMost(size.width), trackHeight),
                    cornerRadius = cornerRadius
                )

                val tickHalf = 5.dp.toPx()
                drawLine(
                    color = Color(0xCCFFFFFF),
                    start = Offset(originX, centerY - tickHalf),
                    end = Offset(originX, centerY + tickHalf),
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round
                )

                val thumbX = targetX.coerceIn(6.dp.toPx(), (size.width - 6.dp.toPx()).coerceAtLeast(6.dp.toPx()))
                drawCircle(
                    color = deltaColor.copy(alpha = 0.36f),
                    radius = 7.dp.toPx(),
                    center = Offset(thumbX, centerY)
                )
                drawCircle(
                    color = Color.White,
                    radius = 4.6.dp.toPx(),
                    center = Offset(thumbX, centerY)
                )
            }
        }
    }
}

private fun formatMicroScrubDelta(deltaMs: Long): String {
    val sign = if (deltaMs >= 0L) "+" else "-"
    val totalSeconds = abs(deltaMs) / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%s%d:%02d:%02d", sign, hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%s%02d:%02d", sign, minutes, seconds)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HandTrackingProgressSlider(
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    bufferedFraction: Float = 0f,
    isScrubbing: Boolean,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    modifier: Modifier = Modifier
) {
    val thumbScale by animateFloatAsState(
        targetValue = if (isScrubbing) 1f else (24f / 28f),
        animationSpec = tween(110),
        label = "handHudSliderThumbScale"
    )
    Slider(
        value = value,
        onValueChange = onValueChange,
        onValueChangeFinished = onValueChangeFinished,
        valueRange = valueRange,
        modifier = modifier,
        thumb = {
            Box(
                modifier = Modifier.size(32.dp),
                contentAlignment = Alignment.Center
            ) {
                if (isScrubbing) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(Color(0x47FFFFFF))
                    )
                }
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .graphicsLayer {
                            scaleX = thumbScale
                            scaleY = thumbScale
                        }
                        .clip(CircleShape)
                        .background(Color.White)
                        .border(1.2.dp, Color(0x520E121B), CircleShape)
                )
            }
        },
        track = { sliderState ->
            val span = (sliderState.valueRange.endInclusive - sliderState.valueRange.start)
                .coerceAtLeast(1e-5f)
            val fraction = ((sliderState.value - sliderState.valueRange.start) / span)
                .coerceIn(0f, 1f)
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(16.dp)
            ) {
                val trackHeightPx = 10.dp.toPx()
                val glowHeightPx = 14.dp.toPx()
                val topY = (size.height - trackHeightPx) / 2f
                val glowTopY = (size.height - glowHeightPx) / 2f
                val corner = CornerRadius(trackHeightPx / 2f, trackHeightPx / 2f)
                val glowCorner = CornerRadius(glowHeightPx / 2f, glowHeightPx / 2f)
                val activeWidth = (size.width * fraction).coerceIn(0f, size.width)
                val bufferedWidth = (size.width * bufferedFraction.coerceIn(0f, 1f)).coerceIn(0f, size.width)

                drawRoundRect(
                    color = SpatialPalette.ProgressTrack,
                    topLeft = Offset(0f, topY),
                    size = Size(size.width, trackHeightPx),
                    cornerRadius = corner
                )
                if (bufferedWidth > activeWidth) {
                    drawRoundRect(
                        color = Color(0x40FFFFFF),
                        topLeft = Offset(0f, topY),
                        size = Size(bufferedWidth, trackHeightPx),
                        cornerRadius = corner
                    )
                }
                if (activeWidth > 0f) {
                    drawRoundRect(
                        color = if (isScrubbing) Color(0x4DFFFFFF) else Color(0x2EFFFFFF),
                        topLeft = Offset(0f, glowTopY),
                        size = Size(activeWidth, glowHeightPx),
                        cornerRadius = glowCorner
                    )
                    drawRoundRect(
                        color = SpatialPalette.ProgressActive,
                        topLeft = Offset(0f, topY),
                        size = Size(activeWidth, trackHeightPx),
                        cornerRadius = corner
                    )
                }
            }
        }
    )
}

@Composable
private fun HudEnvironmentCyclePill(
    mode: EnvironmentMode,
    handMode: Boolean = false,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val shape = SpatialPalette.PillShape
    val bgColorState = animateColorAsState(
        targetValue = when {
            hoverState.isPressed -> SpatialPalette.SecondaryButtonPressedBg
            hoverState.isHovered -> SpatialPalette.SecondaryButtonHoverBg
            else -> SpatialPalette.SecondaryButtonBg
        },
        animationSpec = tween(110),
        label = "hudEnvCycleBg"
    )

    Row(
        modifier = Modifier
            .height(if (handMode) 44.dp else 36.dp)
            .spatialHoverScale(
                hovered = hoverState.isHovered,
                pressed = hoverState.isPressed,
                targetScale = 1.032f,
                pressedScale = 0.965f
            )
            .clip(shape)
            .drawBehind { drawRect(bgColorState.value) }
            .border(
                width = if (hoverState.isHovered) 1.2.dp else 0.85.dp,
                brush = if (hoverState.isHovered) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
                shape = shape
            )
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = if (handMode) 16.dp else 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        EnvironmentSwatchOrb(mode = mode, size = if (handMode) 13.dp else 11.dp)
        Text(
            text = mode.shortLabel,
            fontSize = if (handMode) 13.5.sp else 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = SpatialPalette.TextPrimary,
            maxLines = 1
        )
    }
}

@Composable
private fun VolumeStatusBadge(
    volumePercent: Int,
    handMode: Boolean = false
) {
    val clamped = volumePercent.coerceIn(0, 100)
    val baseLabelSmall = MaterialTheme.typography.labelSmall
    val labelSmallStyle = remember(baseLabelSmall) { tabularNumberStyle(baseLabelSmall) }
    Surface(
        shape = SpatialPalette.PillShape,
        color = SpatialPalette.BadgeGlassBg,
        border = VolumeBadgeBorder
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = if (handMode) 11.dp else 10.dp,
                vertical = if (handMode) 5.dp else 4.dp
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = if (clamped == 0) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                contentDescription = "音量",
                tint = if (clamped == 0) SpatialPalette.WarningAmber else SpatialPalette.TextPrimary,
                modifier = Modifier.size(if (handMode) 16.dp else 14.dp)
            )
            Text(
                text = "$clamped%",
                style = labelSmallStyle,
                fontSize = if (handMode) 12.5.sp else 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = SpatialPalette.TextPrimary
            )
        }
    }
}

@Composable
private fun PlayPausePrimaryCircleButton(
    isPlaying: Boolean,
    handMode: Boolean = false,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val bgColorState = animateColorAsState(
        targetValue = when {
            hoverState.isPressed -> SpatialPalette.PrimaryButtonPressedBg
            hoverState.isHovered -> SpatialPalette.PrimaryButtonHoverBg
            else -> SpatialPalette.PrimaryButtonBg
        },
        animationSpec = tween(110),
        label = "hudPlayBtnBg"
    )

    Box(
        modifier = Modifier
            .size(if (handMode) 60.dp else 48.dp)
            .spatialHoverScale(
                hovered = hoverState.isHovered,
                pressed = hoverState.isPressed,
                targetScale = 1.06f,
                pressedScale = 0.94f
            )
            .clip(CircleShape)
            .drawBehind { drawRect(bgColorState.value) }
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
            contentDescription = if (isPlaying) "暂停" else "播放",
            tint = SpatialPalette.PrimaryButtonContent,
            modifier = Modifier.size(if (handMode) 34.dp else 28.dp)
        )
    }
}

/**
 * 手势追踪模式专属播控大号「返回」胶囊按钮（`54dp × >=128dp`，高对比度底色 + Hover 反白放大），
 * 取代手追远场难以命中的小圆点，一抬手一捏即可退出播放。
 */
@Composable
private fun HudBackPillButton(
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val hovered = hoverState.isHovered
    val pressed = hoverState.isPressed
    val shape = SpatialPalette.PillShape
    val bgColorState = animateColorAsState(
        targetValue = when {
            pressed -> SpatialPalette.SecondaryButtonPressedBg
            hovered -> SpatialPalette.PrimaryButtonBg
            else -> Color(0xF0253048)
        },
        animationSpec = tween(110),
        label = "hudHandBackBg"
    )
    val contentColor = if (hovered && !pressed) {
        SpatialPalette.PrimaryButtonContent
    } else {
        SpatialPalette.TextPrimary
    }

    Row(
        modifier = Modifier
            .height(54.dp)
            .widthIn(min = 128.dp)
            .spatialHoverScale(
                hovered = hovered,
                pressed = pressed,
                targetScale = 1.06f,
                pressedScale = 0.95f
            )
            .clip(shape)
            .drawBehind { drawRect(bgColorState.value) }
            .border(
                width = if (hovered) 2.dp else 1.35.dp,
                brush = SpatialPalette.FocusRimBrush,
                shape = shape
            )
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = "返回片库",
            tint = contentColor,
            modifier = Modifier.size(24.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = "返回",
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            color = contentColor,
            maxLines = 1
        )
    }
}

/**
 * 手势追踪模式专属播控「上一集 / 下一集」超大热区胶囊按钮（`54dp × >=116dp`）：
 * - 带清晰方向图标与语义中文文案（上一集/下一集、上一盘/下一盘、上一个/下一个）；
 * - 可用态采用高亮磨砂胶囊与 Hover 聚光灯反白反馈，禁用态柔和退隐，杜绝与播停按钮误触。
 */
@Composable
private fun HudSkipTrackCapsuleButton(
    icon: ImageVector,
    label: String,
    iconFirst: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val hovered = enabled && hoverState.isHovered
    val pressed = enabled && hoverState.isPressed
    val shape = SpatialPalette.PillShape
    val bgColorState = animateColorAsState(
        targetValue = when {
            !enabled -> Color(0x52182030)
            pressed -> SpatialPalette.SecondaryButtonPressedBg
            hovered -> SpatialPalette.PrimaryButtonBg
            else -> Color(0xE8242F46)
        },
        animationSpec = tween(110),
        label = "hudHandSkipBg"
    )
    val contentColor = when {
        !enabled -> SpatialPalette.TextMuted.copy(alpha = 0.45f)
        hovered && !pressed -> SpatialPalette.PrimaryButtonContent
        else -> SpatialPalette.TextPrimary
    }

    Row(
        modifier = Modifier
            .height(54.dp)
            .widthIn(min = 116.dp)
            .spatialHoverScale(
                hovered = hovered,
                pressed = pressed,
                targetScale = 1.06f,
                pressedScale = 0.95f
            )
            .clip(shape)
            .drawBehind { drawRect(bgColorState.value) }
            .border(
                width = when {
                    hovered -> 2.dp
                    enabled -> 1.3.dp
                    else -> 0.85.dp
                },
                brush = if (enabled) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
                shape = shape
            )
            .hoverable(hoverState.interactionSource, enabled = enabled)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                enabled = enabled,
                onClick = onClick
            )
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        if (iconFirst) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = contentColor,
                modifier = Modifier.size(26.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.Bold,
                color = contentColor,
                maxLines = 1
            )
        } else {
            Text(
                text = label,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.Bold,
                color = contentColor,
                maxLines = 1
            )
            Spacer(modifier = Modifier.width(6.dp))
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = contentColor,
                modifier = Modifier.size(26.dp)
            )
        }
    }
}

@Composable
private fun NextEpisodeCountdownCard(
    secondsRemaining: Int,
    nextQueueEntry: PlaybackQueueEntry?,
    nextEpisode: Episode?,
    onPlayNow: () -> Unit,
    onCancel: () -> Unit
) {
    val nextLabel = when {
        nextQueueEntry != null -> {
            val subPrefix = nextQueueEntry.subtitleLabel.takeIf { it.isNotBlank() }?.let { "$it · " }.orEmpty()
            "${secondsRemaining} 秒后自动连播：$subPrefix${nextQueueEntry.item.title}"
        }
        nextEpisode != null -> {
            val titleSuffix = nextEpisode.title.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
            "${secondsRemaining} 秒后自动播放下一集：第 ${nextEpisode.episodeNumber} 集$titleSuffix"
        }
        else -> "${secondsRemaining} 秒后自动连播下一项"
    }

    Surface(
        shape = RoundedCornerShape(24.dp),
        color = Color.Transparent,
        border = BorderStroke(1.dp, SpatialPalette.GlassRimBrush)
    ) {
        Row(
            modifier = Modifier
                .background(SpatialPalette.HudCapsuleBrush)
                .padding(horizontal = 18.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.SkipNext,
                contentDescription = null,
                tint = SpatialPalette.TextPrimary,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = nextLabel,
                style = tabularNumberStyle(MaterialTheme.typography.labelLarge),
                color = SpatialPalette.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            val handMode = LocalHandTrackingActive.current
            SpatialPrimaryButton(
                text = "立即播放",
                height = if (handMode) 48.dp else 38.dp,
                horizontalPadding = if (handMode) 22.dp else 16.dp,
                onClick = onPlayNow
            )
            SpatialSecondaryGlassButton(
                text = "取消",
                height = if (handMode) 48.dp else 38.dp,
                horizontalPadding = if (handMode) 20.dp else 14.dp,
                onClick = onCancel
            )
        }
    }
}

@Composable
private fun InlinePlaybackAlert(
    isRecoveringExpiredLink: Boolean,
    errorMessage: String?,
    isBuffering: Boolean,
    playbackStatusDetail: String?
) {
    when {
        isRecoveringExpiredLink -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(11.dp),
                    strokeWidth = 1.6.dp,
                    color = SpatialPalette.WarningAmber
                )
                Text(
                    text = playbackStatusDetail?.takeIf { it.isNotBlank() }
                        ?: "自动续链中...",
                    fontSize = 12.sp,
                    color = SpatialPalette.WarningAmber,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        !errorMessage.isNullOrBlank() -> {
            Text(
                text = "· $errorMessage",
                fontSize = 12.sp,
                color = SpatialPalette.DangerRose,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        isBuffering -> {
            val baseLabelSmall = MaterialTheme.typography.labelSmall
            val statusStyle = remember(baseLabelSmall) { tabularNumberStyle(baseLabelSmall) }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(11.dp),
                    strokeWidth = 1.6.dp,
                    color = SpatialPalette.TextPrimary
                )
                Text(
                    text = playbackStatusDetail?.takeIf { it.isNotBlank() }
                        ?: "缓冲中...",
                    style = statusStyle,
                    color = SpatialPalette.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun QuickFeedbackCapsule(
    text: String,
    positionMsProvider: () -> Long,
    durationMsProvider: () -> Long,
    volumePercent: Int,
    handMode: Boolean = false
) {
    val isVolumeFeedback = remember(text) {
        text.startsWith("音量") || text.startsWith("微手势 音量")
    }
    val baseLabelLarge = MaterialTheme.typography.labelLarge
    val labelLargeStyle = remember(baseLabelLarge) { tabularNumberStyle(baseLabelLarge) }
    Surface(
        shape = SpatialPalette.PillShape,
        color = Color.Transparent,
        border = QuickFeedbackBorder
    ) {
        Row(
            modifier = Modifier
                .background(SpatialPalette.HudCapsuleBrush)
                .padding(
                    horizontal = if (handMode) 22.dp else 20.dp,
                    vertical = if (handMode) 12.dp else 10.dp
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (isVolumeFeedback) {
                Icon(
                    imageVector = if (volumePercent <= 0) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                    contentDescription = "音量",
                    tint = if (volumePercent <= 0) SpatialPalette.WarningAmber else SpatialPalette.TextPrimary,
                    modifier = Modifier.size(if (handMode) 20.dp else 18.dp)
                )
            }
            Text(
                text = text,
                fontSize = if (handMode) 15.sp else 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = SpatialPalette.TextPrimary,
                style = labelLargeStyle
            )
            if (isVolumeFeedback) {
                LinearProgressIndicator(
                    progress = { (volumePercent.coerceIn(0, 100) / 100f) },
                    modifier = Modifier
                        .width(120.dp)
                        .height(if (handMode) 6.dp else 5.dp)
                        .clip(CircleShape),
                    color = SpatialPalette.ProgressActive,
                    trackColor = SpatialPalette.ProgressTrack
                )
            } else {
                QuickFeedbackTimeText(
                    positionMsProvider = positionMsProvider,
                    durationMsProvider = durationMsProvider,
                    handMode = handMode
                )
            }
        }
    }
}

@Composable
private fun QuickFeedbackTimeText(
    positionMsProvider: () -> Long,
    durationMsProvider: () -> Long,
    handMode: Boolean
) {
    val durationMs = durationMsProvider()
    if (durationMs <= 0L) return
    val positionMs = positionMsProvider().coerceIn(0L, durationMs)
    val posSec = positionMs / 1000L
    val durSec = durationMs / 1000L
    val timeText = remember(posSec, durSec) {
        "${formatTimeMs(posSec * 1000L)} / ${formatTimeMs(durSec * 1000L)}"
    }
    val baseLabelMedium = MaterialTheme.typography.labelMedium
    val timeStyle = remember(baseLabelMedium) { tabularNumberStyle(baseLabelMedium) }
    Text(
        text = timeText,
        fontSize = if (handMode) 14.sp else 13.sp,
        color = SpatialPalette.TextSecondary,
        style = timeStyle
    )
}

@Composable
private fun LockedHudCapsule(
    onUnlock: () -> Unit,
    handMode: Boolean = false
) {
    val hoverState = rememberSpatialHoverState()
    val shape = SpatialPalette.PillShape
    Surface(
        modifier = Modifier
            .spatialHoverScale(
                hovered = hoverState.isHovered,
                pressed = hoverState.isPressed,
                targetScale = 1.032f,
                pressedScale = 0.965f
            )
            .clip(shape)
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onUnlock
            ),
        shape = shape,
        color = if (hoverState.isHovered) SpatialPalette.HoverGlass else SpatialPalette.HudGlass,
        border = BorderStroke(
            1.dp,
            if (hoverState.isHovered) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush
        )
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = if (handMode) 28.dp else 20.dp,
                vertical = if (handMode) 14.dp else 10.dp
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (handMode) 10.dp else 8.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.LockOpen,
                contentDescription = "解锁播控",
                tint = SpatialPalette.TextPrimary,
                modifier = Modifier.size(if (handMode) 22.dp else 18.dp)
            )
            Text(
                text = "播控已锁定 · 点击解锁",
                fontSize = if (handMode) 16.sp else 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = SpatialPalette.TextPrimary
            )
        }
    }
}

@Composable
private fun FormatStatusBadge(
    format: VideoFormatSpec,
    handMode: Boolean = false
) {
    val label = remember(format) {
        buildString {
            append(
                when (format.projection) {
                    VideoProjection.CURVED_2D -> "微曲面"
                    VideoProjection.FLAT_2D -> "平面"
                    VideoProjection.VR180 -> "VR180"
                    VideoProjection.VR360 -> "VR360"
                }
            )
            when (format.stereoLayout) {
                StereoLayout.SIDE_BY_SIDE -> append(" · 3D左右")
                StereoLayout.TOP_BOTTOM -> append(" · 3D上下")
                StereoLayout.MONO -> Unit
            }
        }
    }

    Surface(
        shape = SpatialPalette.PillShape,
        color = SpatialPalette.BadgeGlassBg,
        border = FormatBadgeBorder
    ) {
        Text(
            text = label,
            fontSize = if (handMode) 12.sp else 11.sp,
            fontWeight = FontWeight.Medium,
            color = SpatialPalette.TextSecondary,
            modifier = Modifier.padding(
                horizontal = if (handMode) 10.dp else 9.dp,
                vertical = if (handMode) 4.5.dp else 3.5.dp
            )
        )
    }
}

@Composable
private fun HudPillAction(
    icon: ImageVector,
    label: String,
    active: Boolean = false,
    enabled: Boolean = true,
    compact: Boolean = false,
    handMode: Boolean = false,
    tint: Color = if (active) SpatialPalette.PrimaryButtonContent else if (enabled) SpatialPalette.TextPrimary else SpatialPalette.TextMuted,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val hovered = hoverState.isHovered && enabled
    val pressed = hoverState.isPressed && enabled
    val shape = SpatialPalette.PillShape
    val bgColorState = animateColorAsState(
        targetValue = when {
            active -> SpatialPalette.PrimaryButtonBg
            !enabled -> Color(0x10FFFFFF)
            pressed -> SpatialPalette.SecondaryButtonPressedBg
            hovered -> SpatialPalette.SecondaryButtonHoverBg
            else -> SpatialPalette.SecondaryButtonBg
        },
        animationSpec = tween(110),
        label = "hudPillBg"
    )

    val pillHeight = when {
        compact -> 31.dp
        handMode -> 44.dp
        else -> 36.dp
    }
    val horizontalPadding = when {
        compact -> 11.dp
        handMode -> 15.dp
        else -> 13.dp
    }
    val iconSize = when {
        compact -> 14.dp
        handMode -> 18.dp
        else -> 16.dp
    }
    val labelFontSize = when {
        compact -> 11.5.sp
        handMode -> 13.5.sp
        else -> 12.5.sp
    }

    Row(
        modifier = Modifier
            .height(pillHeight)
            .spatialHoverScale(
                hovered = hovered,
                pressed = pressed,
                targetScale = 1.032f,
                pressedScale = 0.965f
            )
            .clip(shape)
            .drawBehind { drawRect(bgColorState.value) }
            .border(
                width = if (active || hovered) 1.15.dp else 0.85.dp,
                brush = if (active || hovered) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
                shape = shape
            )
            .hoverable(hoverState.interactionSource, enabled = enabled)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                enabled = enabled,
                onClick = onClick
            )
            .padding(horizontal = horizontalPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (handMode && !compact) 6.dp else 5.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(iconSize)
        )
        Text(
            text = label,
            fontSize = labelFontSize,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
