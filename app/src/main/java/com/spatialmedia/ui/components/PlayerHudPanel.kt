package com.spatialmedia.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.spatialmedia.domain.EnvironmentMode
import com.spatialmedia.domain.Episode
import com.spatialmedia.domain.MicroScrubState
import com.spatialmedia.domain.PlaybackQueueEntry
import com.spatialmedia.domain.StereoLayout
import com.spatialmedia.domain.VideoAspectOverride
import com.spatialmedia.domain.VideoFormatSpec
import com.spatialmedia.domain.VideoProjection
import com.spatialmedia.player.PlayerTrackItem
import com.spatialmedia.player.PlayerUiState
import com.spatialmedia.ui.state.CinemaUiState
import com.spatialmedia.ui.state.PlayerHudDrawer
import com.spatialmedia.ui.theme.SpatialPalette
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private data class FormatPreset(
    val label: String,
    val spec: VideoFormatSpec
)

private val FORMAT_PRESETS = listOf(
    FormatPreset("微曲面 2D", VideoFormatSpec(VideoProjection.CURVED_2D, StereoLayout.MONO)),
    FormatPreset("平面 2D", VideoFormatSpec(VideoProjection.FLAT_2D, StereoLayout.MONO)),
    FormatPreset("3D 左右", VideoFormatSpec(VideoProjection.CURVED_2D, StereoLayout.SIDE_BY_SIDE)),
    FormatPreset("3D 上下", VideoFormatSpec(VideoProjection.CURVED_2D, StereoLayout.TOP_BOTTOM)),
    FormatPreset("VR180 左右", VideoFormatSpec(VideoProjection.VR180, StereoLayout.SIDE_BY_SIDE)),
    FormatPreset("VR180 上下", VideoFormatSpec(VideoProjection.VR180, StereoLayout.TOP_BOTTOM)),
    FormatPreset("VR360", VideoFormatSpec(VideoProjection.VR360, StereoLayout.MONO))
)

private data class AspectPreset(
    val label: String,
    val override: VideoAspectOverride
)

private val ASPECT_PRESETS = listOf(
    AspectPreset("自动", VideoAspectOverride.AUTO),
    AspectPreset("16:9", VideoAspectOverride.RATIO_16_9),
    AspectPreset("21:9", VideoAspectOverride.RATIO_21_9),
    AspectPreset("4:3", VideoAspectOverride.RATIO_4_3),
    AspectPreset("9:16 竖屏", VideoAspectOverride.RATIO_9_16)
)

/**
 * Apple Vision Pro 悬浮播控底栏（912dp × 156dp..164dp @ 800 dp/m，零透明死区）：
 * - 优先响应 4XVR 风格长按摇杆微进度胶囊（无论主 HUD 显隐均清晰悬浮呈现偏移与目标进度）；
 * - 主控胶囊（`30.dp` 烟熏玻璃 + 顶光镜面边）完全去除冗杂文字提示，底部居中「上一个 — 纯白大圆播放/暂停 — 下一个」；
 * - 左侧集成 5 境空间环境循环胶囊，右侧提供音轨/字幕、画面与环境、选集/队列三大悬浮抽屉入口。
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
    modifier: Modifier = Modifier
) {
    if (!playerState.isActive) {
        Box(modifier = modifier.fillMaxSize())
        return
    }

    var isScrubbing by remember { mutableStateOf(false) }
    var scrubPositionMs by remember { mutableFloatStateOf(0f) }

    val durationMs = playerState.durationMs.coerceAtLeast(1L)
    val displayPosMs = if (isScrubbing) {
        scrubPositionMs.toLong()
    } else {
        playerState.positionMs.coerceIn(0L, durationMs)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.BottomCenter
    ) {
        // 情形 0（最高优先级）：4XVR 长按摇杆微进度预览胶囊（无论 HUD 显隐均精准呈现）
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
                    positionMs = displayPosMs,
                    durationMs = playerState.durationMs,
                    volumePercent = playerState.volumePercent
                )
            }
            return@Box
        }

        // 情形 2：播控已锁屏 -> 仅展示紧凑解锁胶囊
        if (cinemaState.playerHudLocked) {
            LockedHudCapsule(onUnlock = onToggleLock)
            return@Box
        }

        // 情形 3：Apple Vision Pro 悬浮烟熏玻璃主控胶囊（`30.dp` 圆角 + 顶光镜面发丝边）
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(30.dp),
            color = Color.Transparent,
            border = BorderStroke(1.dp, SpatialPalette.GlassRimBrush)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SpatialPalette.HudCapsuleBrush)
                    .padding(horizontal = 18.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                // 顶行：圆形返回 + 片名 + 格式微标 + 精简实时状态（仅缓冲/错误/快捷反馈）+ 音量胶囊 + 圆形锁屏
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    SpatialGlassIconButton(
                        icon = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "返回片库",
                        size = 36.dp,
                        iconSize = 18.dp,
                        shape = CircleShape,
                        onClick = onExitPlayer
                    )

                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = playerState.activeSpec?.title ?: "正在播放",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = SpatialPalette.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        FormatStatusBadge(format = playerState.activeFormat)

                        val quickHint = cinemaState.playerQuickFeedback
                        if (!quickHint.isNullOrBlank()) {
                            Text(
                                text = "· $quickHint",
                                style = tabularNumberStyle(MaterialTheme.typography.labelSmall),
                                color = SpatialPalette.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        } else {
                            InlinePlaybackAlert(playerState = playerState)
                        }
                    }

                    VolumeStatusBadge(volumePercent = playerState.volumePercent)

                    SpatialGlassIconButton(
                        icon = Icons.Rounded.Lock,
                        contentDescription = "锁定播控",
                        size = 36.dp,
                        iconSize = 16.dp,
                        shape = CircleShape,
                        onClick = onToggleLock
                    )
                }

                // 中行：等宽时间 + Apple 风格纯白流光进度滑条
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = formatTimeMs(displayPosMs),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = SpatialPalette.TextPrimary,
                        style = tabularNumberStyle(MaterialTheme.typography.labelMedium)
                    )
                    Slider(
                        value = displayPosMs.toFloat(),
                        onValueChange = { value ->
                            isScrubbing = true
                            scrubPositionMs = value
                            onUserInteract()
                        },
                        onValueChangeFinished = {
                            isScrubbing = false
                            onSeekTo(scrubPositionMs.toLong())
                        },
                        valueRange = 0f..durationMs.toFloat(),
                        modifier = Modifier
                            .weight(1f)
                            .height(24.dp),
                        colors = SliderDefaults.colors(
                            thumbColor = Color.White,
                            activeTrackColor = SpatialPalette.ProgressActive,
                            inactiveTrackColor = SpatialPalette.ProgressTrack
                        )
                    )
                    Text(
                        text = formatTimeMs(playerState.durationMs),
                        fontSize = 13.sp,
                        color = SpatialPalette.TextSecondary,
                        style = tabularNumberStyle(MaterialTheme.typography.labelMedium)
                    )
                }

                // 底行：左（5境环境胶囊）— 中（上一个 · 纯白大圆播停 · 下一个）— 右（音轨/字幕 · 画面与环境 · 选集/队列）
                val hasQueue = cinemaState.playbackQueue.isNotEmpty()
                val hasPlaylist = cinemaState.playbackQueue.size > 1 || cinemaState.episodes.size > 1
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    // 左区：紧凑空间环境胶囊（点击循环切换 5 种沉浸环境）
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        HudEnvironmentCyclePill(
                            mode = cinemaState.environmentMode,
                            onClick = {
                                onToggleEnvironment()
                                onUserInteract()
                            }
                        )
                    }

                    // 中区：视觉绝对重心（上一个 / 48dp 纯白大圆播放暂停 / 下一个）
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SpatialGlassIconButton(
                            icon = Icons.Rounded.SkipPrevious,
                            contentDescription = "上一个",
                            size = 40.dp,
                            iconSize = 22.dp,
                            shape = CircleShape,
                            enabled = hasPreviousEpisode,
                            onClick = {
                                onPlayPreviousEpisode()
                                onUserInteract()
                            }
                        )

                        PlayPausePrimaryCircleButton(
                            isPlaying = playerState.isPlaying,
                            onClick = {
                                onTogglePlayPause()
                                onUserInteract()
                            }
                        )

                        SpatialGlassIconButton(
                            icon = Icons.Rounded.SkipNext,
                            contentDescription = "下一个",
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

                    // 右区：极简抽屉触发胶囊
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        HudPillAction(
                            icon = Icons.Rounded.Subtitles,
                            label = "音轨/字幕",
                            active = cinemaState.playerHudDrawer == PlayerHudDrawer.TRACKS,
                            onClick = { onSelectDrawer(PlayerHudDrawer.TRACKS) }
                        )
                        HudPillAction(
                            icon = Icons.Rounded.Tune,
                            label = "画面与环境",
                            active = cinemaState.playerHudDrawer == PlayerHudDrawer.DISPLAY,
                            onClick = { onSelectDrawer(PlayerHudDrawer.DISPLAY) }
                        )
                        if (hasQueue || hasPlaylist) {
                            HudPillAction(
                                icon = Icons.AutoMirrored.Rounded.List,
                                label = "选集/队列",
                                active = cinemaState.playerHudDrawer == PlayerHudDrawer.EPISODES,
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
 * 4XVR 风格微进度悬浮胶囊：
 * - 行 1：等宽粗体偏移徽标（`+01:45` 天空亮白 / `-00:35` 暖琥珀白）+ `起点 → 目标时间` + `/ 总时长`；
 * - 行 2：自定义 `6.dp` 极简微进度条（底轨 + 起点至目标高亮偏移段 + 起点竖标 + 目标发光圆点）。
 */
@Composable
private fun MicroScrubCapsule(
    microScrub: MicroScrubState
) {
    val isForward = microScrub.deltaMs >= 0L
    val deltaColor = if (isForward) SpatialPalette.MicroScrubForward else SpatialPalette.MicroScrubBackward
    val deltaLabel = formatMicroScrubDelta(microScrub.deltaMs)
    val safeDuration = microScrub.durationMs.coerceAtLeast(1L).toFloat()
    val originFraction = (microScrub.originPositionMs.toFloat() / safeDuration).coerceIn(0f, 1f)
    val targetFraction = (microScrub.targetPositionMs.toFloat() / safeDuration).coerceIn(0f, 1f)

    Surface(
        modifier = Modifier.width(560.dp),
        shape = RoundedCornerShape(28.dp),
        color = Color.Transparent,
        border = BorderStroke(1.1.dp, SpatialPalette.GlassRimBrush)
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
                // 左侧粗体偏移徽标
                Text(
                    text = deltaLabel,
                    fontSize = 20.sp,
                    lineHeight = 24.sp,
                    fontWeight = FontWeight.Bold,
                    color = deltaColor,
                    style = tabularNumberStyle(MaterialTheme.typography.titleLarge)
                )

                // 中央：起点 → 目标时间
                Text(
                    text = "${formatTimeMs(microScrub.originPositionMs)}  →  ${formatTimeMs(microScrub.targetPositionMs)}",
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = SpatialPalette.TextPrimary,
                    style = tabularNumberStyle(MaterialTheme.typography.labelLarge)
                )

                // 右侧：总时长
                Text(
                    text = "/ ${formatTimeMs(microScrub.durationMs)}",
                    fontSize = 13.sp,
                    color = SpatialPalette.TextMuted,
                    style = tabularNumberStyle(MaterialTheme.typography.labelMedium)
                )
            }

            // 6.dp 精简微进度轨道（包含起点竖线与目标圆点）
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

                // 底层轨道
                drawRoundRect(
                    color = Color(0x33FFFFFF),
                    topLeft = Offset(0f, trackTop),
                    size = Size(size.width, trackHeight),
                    cornerRadius = cornerRadius
                )

                // 已有基础进度柔和底光
                if (segStart > 0f) {
                    drawRoundRect(
                        color = Color(0x4DFFFFFF),
                        topLeft = Offset(0f, trackTop),
                        size = Size(segStart, trackHeight),
                        cornerRadius = cornerRadius
                    )
                }

                // 起点至目标高亮偏移段
                val segWidth = (segEnd - segStart).coerceAtLeast(trackHeight * 0.5f)
                drawRoundRect(
                    color = Color.White,
                    topLeft = Offset(segStart.coerceAtMost((size.width - segWidth).coerceAtLeast(0f)), trackTop),
                    size = Size(segWidth.coerceAtMost(size.width), trackHeight),
                    cornerRadius = cornerRadius
                )

                // 起点柔和竖向标线
                val tickHalf = 5.dp.toPx()
                drawLine(
                    color = Color(0xCCFFFFFF),
                    start = Offset(originX, centerY - tickHalf),
                    end = Offset(originX, centerY + tickHalf),
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round
                )

                // 目标发光圆点与外光晕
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

/**
 * 独立悬浮播控抽屉与自动连播倒计时面板（`panel_player_drawer`，848dp × 236dp @ 800 dp/m）：
 * - 根容器挂载 `antiDriftScrollGuard(hoveredEntityIds)` 拦截漂移滚轮；
 * - 画面与环境抽屉集成 5 种 360° 全景空间环境直选胶囊（`onSelectEnvironment`）。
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
    onSelectDrawer: (PlayerHudDrawer) -> Unit,
    onUserInteract: () -> Unit,
    onPlayEpisode: (Episode) -> Unit,
    onPlayQueueIndex: (Int) -> Unit,
    onToggleAutoPlayNext: () -> Unit,
    onShuffleRemainingQueue: () -> Unit,
    onCancelNextEpisode: () -> Unit,
    onPlayNextEpisodeNow: () -> Unit,
    onSelectEnvironment: (EnvironmentMode) -> Unit = {},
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
            if (countdownSec != null) {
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
                    TracksDrawerCard(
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
                        onClose = { onSelectDrawer(PlayerHudDrawer.NONE) }
                    )
                }

                PlayerHudDrawer.DISPLAY -> {
                    DisplaySettingsDrawerCard(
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
                        onResetDisplay = {
                            onResetDisplay()
                            onUserInteract()
                        },
                        onClose = { onSelectDrawer(PlayerHudDrawer.NONE) }
                    )
                }

                PlayerHudDrawer.EPISODES -> {
                    PlaybackQueueDrawerCard(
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

@Composable
private fun HudEnvironmentCyclePill(
    mode: EnvironmentMode,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val shape = SpatialPalette.PillShape
    val bgColor by animateColorAsState(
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
            .height(36.dp)
            .spatialHoverScale(
                hovered = hoverState.isHovered,
                pressed = hoverState.isPressed,
                targetScale = 1.032f,
                pressedScale = 0.965f
            )
            .clip(shape)
            .background(bgColor)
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
            .padding(horizontal = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        EnvironmentSwatchOrb(mode = mode, size = 11.dp)
        Text(
            text = mode.shortLabel,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = SpatialPalette.TextPrimary,
            maxLines = 1
        )
    }
}

@Composable
private fun EnvironmentDrawerPill(
    mode: EnvironmentMode,
    selected: Boolean,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val shape = SpatialPalette.PillShape
    val bgColor by animateColorAsState(
        targetValue = when {
            selected -> SpatialPalette.PrimaryButtonBg
            hoverState.isPressed -> SpatialPalette.SecondaryButtonPressedBg
            hoverState.isHovered -> SpatialPalette.SecondaryButtonHoverBg
            else -> SpatialPalette.ElevatedGlass
        },
        animationSpec = tween(110),
        label = "envDrawerPillBg"
    )

    Row(
        modifier = Modifier
            .height(32.dp)
            .spatialHoverScale(
                hovered = hoverState.isHovered && !selected,
                pressed = hoverState.isPressed,
                targetScale = 1.032f,
                pressedScale = 0.97f
            )
            .clip(shape)
            .background(bgColor)
            .border(
                width = if (selected || hoverState.isHovered) 1.15.dp else 0.85.dp,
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
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        EnvironmentSwatchOrb(mode = mode, size = 12.dp)
        Text(
            text = mode.displayName,
            fontSize = 12.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) SpatialPalette.PrimaryButtonContent else SpatialPalette.TextPrimary,
            maxLines = 1
        )
    }
}

@Composable
private fun VolumeStatusBadge(volumePercent: Int) {
    val clamped = volumePercent.coerceIn(0, 100)
    Surface(
        shape = SpatialPalette.PillShape,
        color = SpatialPalette.BadgeGlassBg,
        border = BorderStroke(0.75.dp, SpatialPalette.BadgeGlassBorder)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = if (clamped == 0) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                contentDescription = "音量",
                tint = if (clamped == 0) SpatialPalette.WarningAmber else SpatialPalette.TextPrimary,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = "$clamped%",
                style = tabularNumberStyle(MaterialTheme.typography.labelSmall),
                fontWeight = FontWeight.SemiBold,
                color = SpatialPalette.TextPrimary
            )
        }
    }
}

@Composable
private fun PlayPausePrimaryCircleButton(
    isPlaying: Boolean,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val bgColor by animateColorAsState(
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
            .size(48.dp)
            .spatialHoverScale(
                hovered = hoverState.isHovered,
                pressed = hoverState.isPressed,
                targetScale = 1.06f,
                pressedScale = 0.94f
            )
            .clip(CircleShape)
            .background(bgColor)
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
            modifier = Modifier.size(28.dp)
        )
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
            SpatialPrimaryButton(
                text = "立即播放",
                height = 38.dp,
                horizontalPadding = 16.dp,
                onClick = onPlayNow
            )
            SpatialSecondaryGlassButton(
                text = "取消",
                height = 38.dp,
                horizontalPadding = 14.dp,
                onClick = onCancel
            )
        }
    }
}

/**
 * 仅在缓冲、续链或错误等异常/瞬时状态时展示精简提示；正常播放保持绝对纯净。
 */
@Composable
private fun InlinePlaybackAlert(playerState: PlayerUiState) {
    when {
        playerState.isRecoveringExpiredLink -> {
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
                    text = playerState.playbackStatusDetail?.takeIf { it.isNotBlank() }
                        ?: "自动续链中...",
                    fontSize = 12.sp,
                    color = SpatialPalette.WarningAmber,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        !playerState.errorMessage.isNullOrBlank() -> {
            Text(
                text = "· ${playerState.errorMessage}",
                fontSize = 12.sp,
                color = SpatialPalette.DangerRose,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        playerState.isBuffering -> {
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
                    text = playerState.playbackStatusDetail?.takeIf { it.isNotBlank() }
                        ?: "缓冲中...",
                    style = tabularNumberStyle(MaterialTheme.typography.labelSmall),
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
    positionMs: Long,
    durationMs: Long,
    volumePercent: Int
) {
    val isVolumeFeedback = text.startsWith("音量")
    Surface(
        shape = SpatialPalette.PillShape,
        color = Color.Transparent,
        border = BorderStroke(0.95.dp, SpatialPalette.GlassRimBrush)
    ) {
        Row(
            modifier = Modifier
                .background(SpatialPalette.HudCapsuleBrush)
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (isVolumeFeedback) {
                Icon(
                    imageVector = if (volumePercent <= 0) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                    contentDescription = "音量",
                    tint = if (volumePercent <= 0) SpatialPalette.WarningAmber else SpatialPalette.TextPrimary,
                    modifier = Modifier.size(18.dp)
                )
            }
            Text(
                text = text,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = SpatialPalette.TextPrimary,
                style = tabularNumberStyle(MaterialTheme.typography.labelLarge)
            )
            if (isVolumeFeedback) {
                LinearProgressIndicator(
                    progress = { (volumePercent.coerceIn(0, 100) / 100f) },
                    modifier = Modifier
                        .width(120.dp)
                        .height(5.dp)
                        .clip(CircleShape),
                    color = SpatialPalette.ProgressActive,
                    trackColor = SpatialPalette.ProgressTrack
                )
            } else if (durationMs > 0L) {
                Text(
                    text = "${formatTimeMs(positionMs)} / ${formatTimeMs(durationMs)}",
                    fontSize = 13.sp,
                    color = SpatialPalette.TextSecondary,
                    style = tabularNumberStyle(MaterialTheme.typography.labelMedium)
                )
            }
        }
    }
}

@Composable
private fun LockedHudCapsule(onUnlock: () -> Unit) {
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
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.LockOpen,
                contentDescription = "解锁播控",
                tint = SpatialPalette.TextPrimary,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = "播控已锁定 · 点击解锁",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = SpatialPalette.TextPrimary
            )
        }
    }
}

@Composable
private fun TracksDrawerCard(
    cinemaState: CinemaUiState,
    audioTracks: List<PlayerTrackItem>,
    subtitleTracks: List<PlayerTrackItem>,
    onSelectAudio: (String) -> Unit,
    onSelectSubtitle: (String?) -> Unit,
    onUpdateSubtitleFontSize: (Float) -> Unit,
    onUpdateSubtitleDistance: (Float) -> Unit,
    onUpdateSubtitleVerticalOffset: (Float) -> Unit,
    onClose: () -> Unit
) {
    DrawerGlassCard(title = "音轨与字幕", onClose = onClose) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Audiotrack,
                contentDescription = null,
                tint = SpatialPalette.TextSecondary,
                modifier = Modifier.size(15.dp)
            )
            Text("音轨", fontSize = 12.5.sp, color = SpatialPalette.TextSecondary)
            if (audioTracks.isEmpty()) {
                Text("默认音轨", fontSize = 12.5.sp, color = SpatialPalette.TextMuted)
            } else {
                audioTracks.forEach { track ->
                    DrawerChip(
                        label = if (track.language.isNotBlank()) "${track.label} (${track.language})" else track.label,
                        selected = track.isSelected,
                        onClick = { onSelectAudio(track.id) }
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Subtitles,
                contentDescription = null,
                tint = SpatialPalette.TextSecondary,
                modifier = Modifier.size(15.dp)
            )
            Text("字幕", fontSize = 12.5.sp, color = SpatialPalette.TextSecondary)
            DrawerChip(
                label = "关闭",
                selected = subtitleTracks.none { it.isSelected },
                onClick = { onSelectSubtitle(null) }
            )
            subtitleTracks.forEach { track ->
                DrawerChip(
                    label = if (track.language.isNotBlank()) "${track.label} (${track.language})" else track.label,
                    selected = track.isSelected,
                    onClick = { onSelectSubtitle(track.id) }
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
            Text("字号", fontSize = 12.5.sp, color = SpatialPalette.TextMuted)
            listOf("小" to 20f, "中" to 26f, "大" to 32f).forEach { (label, spVal) ->
                DrawerChip(
                    label = label,
                    selected = abs(cinemaState.subtitleFontSizeSp - spVal) < 2.5f,
                    onClick = { onUpdateSubtitleFontSize(spVal) }
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("空间字幕", fontSize = 12.5.sp, color = SpatialPalette.TextSecondary)
            StepperControl(
                label = String.format(Locale.US, "景深 %.2f米", cinemaState.subtitleDistanceMeters),
                onMinus = { onUpdateSubtitleDistance(cinemaState.subtitleDistanceMeters - 0.1f) },
                onPlus = { onUpdateSubtitleDistance(cinemaState.subtitleDistanceMeters + 0.1f) }
            )
            StepperControl(
                label = String.format(Locale.US, "高度 %+.1f°", cinemaState.subtitleVerticalOffsetDeg),
                onMinus = { onUpdateSubtitleVerticalOffset(cinemaState.subtitleVerticalOffsetDeg - 1.5f) },
                onPlus = { onUpdateSubtitleVerticalOffset(cinemaState.subtitleVerticalOffsetDeg + 1.5f) }
            )
        }
    }
}

@Composable
private fun DisplaySettingsDrawerCard(
    cinemaState: CinemaUiState,
    playerState: PlayerUiState,
    onSelectEnvironment: (EnvironmentMode) -> Unit,
    onSelectFormat: (VideoFormatSpec) -> Unit,
    onSelectAspectOverride: (VideoAspectOverride) -> Unit,
    onAdjustScale: (Float) -> Unit,
    onAdjustDistance: (Float) -> Unit,
    onResetDisplay: () -> Unit,
    onClose: () -> Unit
) {
    val activeFormat = playerState.activeFormat
    val detectedMetricsLabel = if (playerState.videoWidth > 0 && playerState.videoHeight > 0) {
        String.format(
            Locale.US,
            "%d×%d · %.2f",
            playerState.videoWidth,
            playerState.videoHeight,
            playerState.videoAspectRatio
        )
    } else {
        String.format(Locale.US, "比例 %.2f", playerState.videoAspectRatio)
    }

    DrawerGlassCard(title = "画面与空间环境", onClose = onClose) {
        // 行 1：播放环境（透视 / 暗化透视 / 氛围模式）3 境直选胶囊
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Public,
                contentDescription = null,
                tint = SpatialPalette.TextSecondary,
                modifier = Modifier.size(15.dp)
            )
            Text("播放环境", fontSize = 12.sp, color = SpatialPalette.TextSecondary)
            EnvironmentMode.entries.forEach { mode ->
                EnvironmentDrawerPill(
                    mode = mode,
                    selected = cinemaState.environmentMode == mode,
                    onClick = { onSelectEnvironment(mode) }
                )
            }
        }

        // 行 2：投影格式切换
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text("投影", fontSize = 12.sp, color = SpatialPalette.TextSecondary)
            FORMAT_PRESETS.forEach { preset ->
                DrawerChip(
                    label = preset.label,
                    selected = activeFormat == preset.spec,
                    onClick = { onSelectFormat(preset.spec) }
                )
            }
        }

        // 行 3：画面比例 + 实时检测分辨率
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.AspectRatio,
                contentDescription = null,
                tint = SpatialPalette.TextSecondary,
                modifier = Modifier.size(14.dp)
            )
            Text("画面比例", fontSize = 12.sp, color = SpatialPalette.TextSecondary)
            ASPECT_PRESETS.forEach { preset ->
                DrawerChip(
                    label = preset.label,
                    selected = playerState.aspectOverride == preset.override,
                    onClick = { onSelectAspectOverride(preset.override) }
                )
            }
            Spacer(modifier = Modifier.width(4.dp))
            Surface(
                shape = SpatialPalette.PillShape,
                color = SpatialPalette.BadgeGlassBg,
                border = BorderStroke(0.75.dp, SpatialPalette.BadgeGlassBorder)
            ) {
                Text(
                    text = detectedMetricsLabel,
                    style = tabularNumberStyle(MaterialTheme.typography.labelSmall),
                    color = SpatialPalette.TextSecondary,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                )
            }
        }

        // 行 4：银幕尺寸 + 视距 + 复位银幕
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            StepperControl(
                label = "银幕 ${(cinemaState.screenScale * 100).toInt()}%",
                onMinus = { onAdjustScale(-0.1f) },
                onPlus = { onAdjustScale(0.1f) }
            )
            StepperControl(
                label = String.format(Locale.US, "视距 %.1f米", cinemaState.screenDistanceMeters),
                onMinus = { onAdjustDistance(-0.25f) },
                onPlus = { onAdjustDistance(0.25f) }
            )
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
}

@Composable
private fun PlaybackQueueDrawerCard(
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
    val drawerTitle = if (usingUnifiedQueue) {
        "选集与播放队列 (${if (currentIndex in queue.indices) currentIndex + 1 else 1}/${queue.size})"
    } else {
        "剧集选集 (${episodes.size} 集)"
    }

    DrawerGlassCard(
        title = drawerTitle,
        headerActions = {
            if (usingUnifiedQueue) {
                HudPillAction(
                    icon = Icons.Rounded.Repeat,
                    label = if (autoPlayNextEnabled) "自动连播：开" else "自动连播：关",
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
        if (usingUnifiedQueue) {
            val listState = rememberLazyListState()
            LaunchedEffect(currentIndex, queue.size) {
                if (currentIndex in queue.indices) {
                    listState.animateScrollToItem((currentIndex - 1).coerceAtLeast(0))
                }
            }
            LazyRow(
                state = listState,
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(end = 6.dp)
            ) {
                itemsIndexed(
                    items = queue,
                    key = { idx, entry -> "q_${idx}_${entry.item.id}" }
                ) { idx, entry ->
                    val isCurrent = idx == currentIndex
                    QueueItemChip(
                        indexNumber = idx + 1,
                        title = entry.item.title,
                        subtitle = entry.subtitleLabel,
                        selected = isCurrent,
                        onClick = { onPlayQueueIndex(idx) }
                    )
                }
            }
        } else {
            val epListState = rememberLazyListState()
            LazyRow(
                state = epListState,
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(end = 6.dp)
            ) {
                itemsIndexed(
                    items = episodes,
                    key = { _, ep -> "ep_drawer_${ep.id}" }
                ) { _, ep ->
                    val selected = ep.id == activeEpisodeId
                    DrawerChip(
                        label = "第${ep.episodeNumber}集 · ${ep.title.take(12)}",
                        selected = selected,
                        onClick = { onPlayEpisode(ep) }
                    )
                }
            }
        }
    }
}

@Composable
private fun QueueItemChip(
    indexNumber: Int,
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val shape = RoundedCornerShape(14.dp)
    val bgColor by animateColorAsState(
        targetValue = when {
            selected -> SpatialPalette.PrimaryButtonBg
            hoverState.isPressed -> SpatialPalette.SecondaryButtonPressedBg
            hoverState.isHovered -> SpatialPalette.SecondaryButtonHoverBg
            else -> SpatialPalette.ElevatedGlass
        },
        animationSpec = tween(110),
        label = "queueChipBg"
    )
    val primaryColor = if (selected) SpatialPalette.PrimaryButtonContent else SpatialPalette.TextPrimary
    val secondaryColor = if (selected) SpatialPalette.PrimaryButtonContent.copy(alpha = 0.72f) else SpatialPalette.TextMuted

    Row(
        modifier = Modifier
            .height(44.dp)
            .widthIn(min = 128.dp, max = 236.dp)
            .spatialHoverScale(
                hovered = hoverState.isHovered && !selected,
                pressed = hoverState.isPressed,
                targetScale = 1.032f,
                pressedScale = 0.97f
            )
            .clip(shape)
            .background(bgColor)
            .border(
                width = 0.9.dp,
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
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = String.format(Locale.US, "%02d", indexNumber),
            style = tabularNumberStyle(MaterialTheme.typography.labelMedium),
            fontWeight = FontWeight.Bold,
            color = secondaryColor
        )
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = title,
                fontSize = 12.5.sp,
                lineHeight = 15.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = primaryColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    fontSize = 10.5.sp,
                    lineHeight = 13.sp,
                    color = secondaryColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun DrawerGlassCard(
    title: String,
    onClose: () -> Unit,
    headerActions: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = Color.Transparent,
        border = BorderStroke(1.dp, SpatialPalette.GlassRimBrush)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(SpatialPalette.HudCapsuleBrush)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = title,
                    style = tabularNumberStyle(MaterialTheme.typography.labelLarge),
                    fontWeight = FontWeight.SemiBold,
                    color = SpatialPalette.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.weight(1f))
                headerActions?.invoke()
                SpatialGlassIconButton(
                    icon = Icons.Rounded.Close,
                    contentDescription = "关闭抽屉",
                    size = 28.dp,
                    iconSize = 14.dp,
                    shape = CircleShape,
                    tint = SpatialPalette.TextSecondary,
                    onClick = onClose
                )
            }
            content()
        }
    }
}

@Composable
private fun DrawerChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val shape = SpatialPalette.PillShape
    val bgColor by animateColorAsState(
        targetValue = when {
            selected -> SpatialPalette.PrimaryButtonBg
            hoverState.isPressed -> SpatialPalette.SecondaryButtonPressedBg
            hoverState.isHovered -> SpatialPalette.SecondaryButtonHoverBg
            else -> SpatialPalette.ElevatedGlass
        },
        animationSpec = tween(110),
        label = "drawerChipBg"
    )

    Box(
        modifier = Modifier
            .height(30.dp)
            .spatialHoverScale(
                hovered = hoverState.isHovered && !selected,
                pressed = hoverState.isPressed,
                targetScale = 1.032f,
                pressedScale = 0.97f
            )
            .clip(shape)
            .background(bgColor)
            .border(
                width = if (selected || hoverState.isHovered) 1.1.dp else 0.85.dp,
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
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) SpatialPalette.PrimaryButtonContent else SpatialPalette.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun FormatStatusBadge(format: VideoFormatSpec) {
    val label = buildString {
        append(
            when (format.projection) {
                VideoProjection.CURVED_2D -> "微曲面 2D"
                VideoProjection.FLAT_2D -> "平面 2D"
                VideoProjection.VR180 -> "VR180"
                VideoProjection.VR360 -> "VR360"
            }
        )
        when (format.stereoLayout) {
            StereoLayout.SIDE_BY_SIDE -> append(" · 左右")
            StereoLayout.TOP_BOTTOM -> append(" · 上下")
            StereoLayout.MONO -> Unit
        }
    }

    Surface(
        shape = SpatialPalette.PillShape,
        color = SpatialPalette.BadgeGlassBg,
        border = BorderStroke(0.7.dp, SpatialPalette.BadgeGlassBorder)
    ) {
        Text(
            text = label,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = SpatialPalette.TextPrimary,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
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
    tint: Color = if (active) SpatialPalette.PrimaryButtonContent else if (enabled) SpatialPalette.TextPrimary else SpatialPalette.TextMuted,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val hovered = hoverState.isHovered && enabled
    val pressed = hoverState.isPressed && enabled
    val shape = SpatialPalette.PillShape
    val bgColor by animateColorAsState(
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

    Row(
        modifier = Modifier
            .height(if (compact) 31.dp else 36.dp)
            .spatialHoverScale(
                hovered = hovered,
                pressed = pressed,
                targetScale = 1.032f,
                pressedScale = 0.965f
            )
            .clip(shape)
            .background(bgColor)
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
            .padding(horizontal = if (compact) 11.dp else 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(if (compact) 14.dp else 16.dp)
        )
        Text(
            text = label,
            fontSize = if (compact) 11.5.sp else 12.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun StepperControl(
    label: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit
) {
    Surface(
        modifier = Modifier.height(32.dp),
        shape = SpatialPalette.PillShape,
        color = SpatialPalette.ElevatedGlass,
        border = BorderStroke(0.85.dp, SpatialPalette.GlassRimBrush)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 4.dp)
        ) {
            SpatialGlassIconButton(
                icon = Icons.Rounded.Remove,
                contentDescription = "减小",
                size = 26.dp,
                iconSize = 14.dp,
                shape = CircleShape,
                containerColor = Color.Transparent,
                onClick = onMinus
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = tabularNumberStyle(MaterialTheme.typography.labelMedium),
                fontSize = 12.sp,
                color = SpatialPalette.TextPrimary
            )
            Spacer(modifier = Modifier.width(6.dp))
            SpatialGlassIconButton(
                icon = Icons.Rounded.Add,
                contentDescription = "增大",
                size = 26.dp,
                iconSize = 14.dp,
                shape = CircleShape,
                containerColor = Color.Transparent,
                onClick = onPlus
            )
        }
    }
}
