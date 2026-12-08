package com.spatialmedia.player

import android.content.Context
import android.media.AudioManager
import android.net.Uri
import android.os.SystemClock
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.extractor.DefaultExtractorsFactory
import com.spatialmedia.domain.DiagnosticLogger
import com.spatialmedia.domain.PlaybackSpec
import com.spatialmedia.domain.StereoLayout
import com.spatialmedia.domain.SubtitleTrackSpec
import com.spatialmedia.domain.VideoAspectOverride
import com.spatialmedia.domain.VideoFormatSpec
import com.spatialmedia.player.RedirectAndUaOkHttpFactory.toAuthority
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.sqrt

const val DEFAULT_VIDEO_ASPECT_RATIO = 16f / 9f

/**
 * 纯 Kotlin 视频显示比例与空间物理尺寸计算器（供 `SpatialPlaybackEngine`、`MainActivity` 与 JVM 单测共用）。
 *
 * - 正确处理竖屏（9:16）、90°/270° 旋转元数据、非方形像素（SAR）、超宽屏（2.35/2.39:1）、
 *   3D Full/Half-SBS、Full/Half-TB 与用户手动比例覆写；
 * - 物理尺寸采用等面积 + 上限等比缩放策略，确保最终 `width / height == aspectRatio` 零拉伸变形。
 */
object VideoAspectRatioCalculator {

    const val MIN_ASPECT_RATIO = 0.35f
    const val MAX_ASPECT_RATIO = 4.0f
    const val DEFAULT_TARGET_AREA_M2 = 5.0625f
    const val DEFAULT_MAX_WIDTH_M = 3.36f
    const val DEFAULT_MAX_HEIGHT_M = 2.05f

    private const val FULL_SBS_MIN_RAW_AR = 2.8f
    private const val FULL_TB_MAX_RAW_AR = 1.25f

    fun computeDisplayAspectRatio(
        width: Int,
        height: Int,
        pixelWidthHeightRatio: Float = 1f,
        unappliedRotationDegrees: Int = 0,
        stereoLayout: StereoLayout = StereoLayout.MONO,
        override: VideoAspectOverride = VideoAspectOverride.AUTO
    ): Float {
        when (override) {
            VideoAspectOverride.RATIO_16_9 -> return 16f / 9f
            VideoAspectOverride.RATIO_21_9 -> return 21f / 9f
            VideoAspectOverride.RATIO_4_3 -> return 4f / 3f
            VideoAspectOverride.RATIO_9_16 -> return 9f / 16f
            VideoAspectOverride.AUTO -> Unit
        }

        if (width <= 0 || height <= 0) {
            return DEFAULT_VIDEO_ASPECT_RATIO
        }

        val rotated = unappliedRotationDegrees % 180 != 0
        val effectiveWidth = if (rotated) height else width
        val effectiveHeight = if (rotated) width else height
        val safeSar = if (pixelWidthHeightRatio.isFinite() && pixelWidthHeightRatio > 0f) {
            pixelWidthHeightRatio
        } else {
            1f
        }
        val rawAr = (effectiveWidth.toFloat() / effectiveHeight.toFloat()) * safeSar

        val adjustedAr = when (stereoLayout) {
            StereoLayout.MONO -> rawAr
            StereoLayout.SIDE_BY_SIDE -> if (rawAr >= FULL_SBS_MIN_RAW_AR) rawAr / 2f else rawAr
            StereoLayout.TOP_BOTTOM -> if (rawAr <= FULL_TB_MAX_RAW_AR) rawAr * 2f else rawAr
        }

        return if (adjustedAr.isFinite()) {
            adjustedAr.coerceIn(MIN_ASPECT_RATIO, MAX_ASPECT_RATIO)
        } else {
            DEFAULT_VIDEO_ASPECT_RATIO
        }
    }

    fun computePhysicalVideoDimensions(
        aspectRatio: Float,
        targetAreaM2: Float = DEFAULT_TARGET_AREA_M2,
        maxWidthM: Float = DEFAULT_MAX_WIDTH_M,
        maxHeightM: Float = DEFAULT_MAX_HEIGHT_M
    ): Pair<Float, Float> {
        val ar = if (aspectRatio.isFinite()) {
            aspectRatio.coerceIn(MIN_ASPECT_RATIO, MAX_ASPECT_RATIO)
        } else {
            DEFAULT_VIDEO_ASPECT_RATIO
        }
        val safeArea = if (targetAreaM2.isFinite() && targetAreaM2 > 0f) {
            targetAreaM2
        } else {
            DEFAULT_TARGET_AREA_M2
        }
        val safeMaxWidth = if (maxWidthM.isFinite() && maxWidthM > 0f) maxWidthM else DEFAULT_MAX_WIDTH_M
        val safeMaxHeight = if (maxHeightM.isFinite() && maxHeightM > 0f) maxHeightM else DEFAULT_MAX_HEIGHT_M

        var width = sqrt(safeArea * ar)
        var height = sqrt(safeArea / ar)

        if (width > safeMaxWidth) {
            width = safeMaxWidth
            height = width / ar
        }
        if (height > safeMaxHeight) {
            height = safeMaxHeight
            width = height * ar
        }
        return width to height
    }
}

data class PlayerTrackItem(
    val id: String,
    val label: String,
    val language: String,
    val groupIndex: Int,
    val trackIndex: Int,
    val isSelected: Boolean
)

data class PlayerUiState(
    val isActive: Boolean = false,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val activeSpec: PlaybackSpec? = null,
    val activeFormat: VideoFormatSpec = VideoFormatSpec(),
    val audioTracks: List<PlayerTrackItem> = emptyList(),
    val subtitleTracks: List<PlayerTrackItem> = emptyList(),
    val currentSubtitleText: String = "",
    val subtitleCues: List<StyledSubtitleCue> = emptyList(),
    val volumePercent: Int = 100,
    val errorMessage: String? = null,
    val isRecoveringExpiredLink: Boolean = false,
    val bufferingSpeedBytesPerSec: Long = 0L,
    val playbackStatusDetail: String? = null,
    val playbackEnded: Boolean = false,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val videoAspectRatio: Float = DEFAULT_VIDEO_ASPECT_RATIO,
    val aspectOverride: VideoAspectOverride = VideoAspectOverride.AUTO
)

/**
 * 基于 AndroidX Media3 ExoPlayer 的 Quest 3 空间播放引擎：
 * - 硬件 MediaCodec 优先 + Jellyfin FFmpeg 音频扩展兜底（EXTENSION_RENDERER_MODE_ON + DecoderFallback）；
 * - 共享连接池的 302/UA 安全网络层 + 实时吞吐速率监控；
 * - 20 秒零吞吐缓冲看门狗（宽容网盘/CD2 冷唤醒 302）+ 精简候选线路切换 + 过期直链自愈；
 * - 外挂字幕异常静默降级为纯视频播放，绝不拖死正片；
 * - 实时字幕 Cue 推送与播完回调（支持剧集自动连播）。
 */
@OptIn(UnstableApi::class)
class SpatialPlaybackEngine(
    private val context: Context,
    private val logger: DiagnosticLogger
) {

    private companion object {
        const val TAG = "SpatialPlaybackEngine"
        const val POSITION_TICK_INTERVAL_MS = 500L
        const val SPEED_SAMPLE_INTERVAL_MS = 500L
        const val ZERO_THROUGHPUT_TIMEOUT_MS = 20_000L
        // 高码率 4K Remux / 8K VR180（50–120+ Mbps）稳态预缓冲与阶梯抗抖动重缓冲参数：
        // - 128 KB 分配器块减少大吞吐锁竞争；
        // - prioritizeTimeOverSizeThresholds = true 杜绝 256 MB 字节上限误杀前向缓冲；
        // - 1.5s 起播垫片（50 MB/s 下仅 ~0.2s）+ 3.5s→6s→9s 阶梯重缓冲垫片，彻底终结「加载→播一下→再加载」循环；
        // - 15s 后置回放缓冲精准覆盖 ±15s 内存零重拉快退，且不与高码率前向缓冲争抢上限。
        const val MIN_BUFFER_MS = 25_000
        const val MAX_BUFFER_MS = 60_000
        const val BUFFER_FOR_PLAYBACK_MS = 1_500
        const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 3_500
        const val BACK_BUFFER_MS = 15_000
        const val TARGET_BUFFER_BYTES = 256 * 1024 * 1024
        const val ALLOCATOR_SEGMENT_BYTES = 128 * 1024
        const val PROGRESSIVE_LOAD_CHECK_INTERVAL_BYTES = 1 * 1024 * 1024
        const val MAX_CAUSE_DEPTH = 10

        val SUPPORTED_TEXT_SUBTITLE_MIMES = setOf(
            MimeTypes.APPLICATION_SUBRIP,
            MimeTypes.TEXT_VTT,
            MimeTypes.TEXT_SSA,
            MimeTypes.APPLICATION_TTML,
            "text/x-ass",
            "application/x-ass",
            "text/ssa"
        )

        val BLOCKED_SUBTITLE_EXTENSIONS = setOf(
            ".sup", ".sub", ".idx", ".pgs", ".vobsub"
        )
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val expiredStreamRecovery = ExpiredStreamRecovery()
    private val audioManager: AudioManager? =
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val subtitleParserFactory = EnhancedSubtitleParserFactory()

    private val renderersFactory = DefaultRenderersFactory(context)
        .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        .setEnableDecoderFallback(true)

    private val loadControl: LoadControl = AdaptiveCinemaLoadControl(
        delegate = DefaultLoadControl.Builder()
            .setAllocator(DefaultAllocator(true, ALLOCATOR_SEGMENT_BYTES))
            .setBufferDurationsMs(
                MIN_BUFFER_MS,
                MAX_BUFFER_MS,
                BUFFER_FOR_PLAYBACK_MS,
                BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
            )
            .setBackBuffer(BACK_BUFFER_MS, true)
            .setTargetBufferBytes(TARGET_BUFFER_BYTES)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build(),
        baseRebufferMs = BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS.toLong()
    )

    private val extractorsFactory = DefaultExtractorsFactory()
        .setConstantBitrateSeekingEnabled(true)
        .setSubtitleParserFactory(subtitleParserFactory)

    private val exoPlayer: ExoPlayer = ExoPlayer.Builder(context, renderersFactory)
        .setLoadControl(loadControl)
        .build()

    private val _state = MutableStateFlow(PlayerUiState(volumePercent = readSystemVolumePercent()))
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    private var currentSurface: Surface? = null
    private var surfaceNeedsRebind: Boolean = false

    private var currentBaseSpec: PlaybackSpec? = null
    private var candidateStreamUrls: List<String> = emptyList()
    private var candidateIndex: Int = 0
    private val candidateFailureReasons = mutableListOf<String>()
    private var subtitlesStrippedForSession: Boolean = false
    private var activeSubtitleUrls: Set<String> = emptySet()

    private var currentRefreshCallback: (suspend () -> Result<PlaybackSpec>)? = null
    private var currentOnPlaybackEnded: (() -> Unit)? = null
    private var currentOnAutoDetectedFormat: ((VideoFormatSpec, String) -> Unit)? = null
    private var hasNotifiedPlaybackEnded: Boolean = false

    // Phase 1 自动 VR 识别优先级状态：
    // 1. 用户手动切换 / 文件夹记忆 -> formatLockedByUserOrFolder = true（最高优先级，绝不被自动识别覆盖）
    // 2. 容器元数据（MP4 st3d/sv3d、MKV StereoMode/ProjectionPrivate、XMP）-> 权威识别
    // 3. L1 文件名/路径规则 -> 起播 0ms 生效
    // 4. L2B 高置信 VR180 尺寸/比例特征（如 5K-8K 2:1 或 /VR/ + 2:1）-> 无显式标签时精准兜底
    private var formatLockedByUserOrFolder: Boolean = false
    private var currentL1Match: VideoProjectionMatch = VideoProjectionMatch(
        format = VideoFormatSpec(),
        explicitMatch = false,
        hasSoftVrHint = false
    )
    private var containerAutoDetectionApplied: Boolean = false
    private var latestTrackStereoMode: Int = Format.NO_VALUE
    private var latestTrackProjectionData: ByteArray? = null
    private var latestTrackMetadataHints: List<String> = emptyList()

    private var rawVideoWidth: Int = 0
    private var rawVideoHeight: Int = 0
    private var rawPixelWidthHeightRatio: Float = 1f
    private var rawUnappliedRotationDegrees: Int = 0

    private var positionTickerJob: Job? = null
    private var bufferingMonitorJob: Job? = null
    private var recoveryJob: Job? = null
    private var isReleased: Boolean = false

    private val playbackGeneration = AtomicLong(0L)
    private val totalVideoBytesTransferred = AtomicLong(0L)
    private val windowVideoBytes = AtomicLong(0L)
    private val lastTerminalHttpStatus = AtomicInteger(0)
    private val lastAnyHttpStatus = AtomicInteger(0)

    private val playerListener = object : Player.Listener {

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _state.update {
                it.copy(
                    isPlaying = isPlaying,
                    positionMs = currentSafePositionMs(),
                    durationMs = currentSafeDurationMs()
                )
            }
            if (isPlaying) {
                startPositionTicker()
            } else {
                stopPositionTicker()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val duration = currentSafeDurationMs()
            val position = currentSafePositionMs()
            val currentGen = playbackGeneration.get()

            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    _state.update { current ->
                        current.copy(
                            isBuffering = true,
                            durationMs = duration,
                            positionMs = position,
                            playbackEnded = false,
                            playbackStatusDetail = current.playbackStatusDetail ?: "正在缓冲视频流..."
                        )
                    }
                    startBufferingMonitor(currentGen)
                }

                Player.STATE_READY -> {
                    stopBufferingMonitor()
                    _state.update { current ->
                        current.copy(
                            isBuffering = false,
                            durationMs = duration,
                            positionMs = position,
                            isRecoveringExpiredLink = false,
                            bufferingSpeedBytesPerSec = 0L,
                            playbackStatusDetail = null,
                            errorMessage = null,
                            playbackEnded = false
                        )
                    }
                }

                Player.STATE_ENDED -> {
                    stopBufferingMonitor()
                    stopPositionTicker()
                    _state.update { current ->
                        current.copy(
                            isPlaying = false,
                            isBuffering = false,
                            durationMs = duration,
                            positionMs = if (duration > 0L) duration else position,
                            isRecoveringExpiredLink = false,
                            bufferingSpeedBytesPerSec = 0L,
                            playbackStatusDetail = null,
                            playbackEnded = true
                        )
                    }
                    if (!hasNotifiedPlaybackEnded) {
                        hasNotifiedPlaybackEnded = true
                        currentOnPlaybackEnded?.invoke()
                    }
                }

                Player.STATE_IDLE -> {
                    stopBufferingMonitor()
                    stopPositionTicker()
                    _state.update { current ->
                        current.copy(
                            isBuffering = current.isRecoveringExpiredLink,
                            bufferingSpeedBytesPerSec = 0L
                        )
                    }
                }
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            val audio = mutableListOf<PlayerTrackItem>()
            val subtitles = mutableListOf<PlayerTrackItem>()

            var selectedVideoFormat: Format? = null
            tracks.groups.forEachIndexed { groupIndex, group ->
                when (group.type) {
                    C.TRACK_TYPE_VIDEO -> {
                        for (trackIndex in 0 until group.length) {
                            if (group.isTrackSelected(trackIndex)) {
                                selectedVideoFormat = group.getTrackFormat(trackIndex)
                                break
                            }
                        }
                        if (selectedVideoFormat == null && group.length > 0) {
                            selectedVideoFormat = group.getTrackFormat(0)
                        }
                    }

                    C.TRACK_TYPE_AUDIO -> {
                        for (trackIndex in 0 until group.length) {
                            if (!group.isTrackSupported(trackIndex)) continue
                            val format = group.getTrackFormat(trackIndex)
                            audio.add(
                                PlayerTrackItem(
                                    id = trackId(C.TRACK_TYPE_AUDIO, groupIndex, trackIndex),
                                    label = buildTrackLabel(format, C.TRACK_TYPE_AUDIO, audio.size + 1),
                                    language = format.language.orEmpty(),
                                    groupIndex = groupIndex,
                                    trackIndex = trackIndex,
                                    isSelected = group.isTrackSelected(trackIndex)
                                )
                            )
                        }
                    }

                    C.TRACK_TYPE_TEXT -> {
                        for (trackIndex in 0 until group.length) {
                            if (!group.isTrackSupported(trackIndex)) continue
                            val format = group.getTrackFormat(trackIndex)
                            subtitles.add(
                                PlayerTrackItem(
                                    id = trackId(C.TRACK_TYPE_TEXT, groupIndex, trackIndex),
                                    label = buildTrackLabel(format, C.TRACK_TYPE_TEXT, subtitles.size + 1),
                                    language = format.language.orEmpty(),
                                    groupIndex = groupIndex,
                                    trackIndex = trackIndex,
                                    isSelected = group.isTrackSelected(trackIndex)
                                )
                            )
                        }
                    }
                }
            }

            _state.update {
                it.copy(
                    audioTracks = audio,
                    subtitleTracks = subtitles
                )
            }

            selectedVideoFormat?.let { videoFormat ->
                inspectVideoFormatForVrAutoDetection(videoFormat)
            }
        }

        override fun onCues(cueGroup: CueGroup) {
            val styledCues = SubtitleCueMapper.fromMedia3Cues(cueGroup.cues)
            val combinedText = styledCues
                .mapNotNull { cue -> cue.plainText.trim().takeIf { it.isNotEmpty() } }
                .joinToString("\n")

            _state.update {
                it.copy(
                    currentSubtitleText = combinedText,
                    subtitleCues = styledCues
                )
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width <= 0 || videoSize.height <= 0) return
            rawVideoWidth = videoSize.width
            rawVideoHeight = videoSize.height
            rawPixelWidthHeightRatio = videoSize.pixelWidthHeightRatio
            @Suppress("DEPRECATION")
            val rotation = videoSize.unappliedRotationDegrees
            rawUnappliedRotationDegrees = rotation
            recomputeVideoAspectState(logChange = true)
            evaluateVrAutoDetectionFromCurrentSignals(
                width = rawVideoWidth,
                height = rawVideoHeight,
                pixelWidthHeightRatio = rawPixelWidthHeightRatio,
                rotationDegrees = rawUnappliedRotationDegrees
            )
        }

        override fun onPlayerError(error: PlaybackException) {
            stopBufferingMonitor()
            val httpException = findInvalidResponseCodeException(error)
            val statusCode = httpException?.responseCode
            val failedUri = httpException?.dataSpec?.uri?.toString()
            val isSubtitleHttpError = failedUri != null && activeSubtitleUrls.contains(failedUri)
            val isVideoHttpError = httpException != null && !isSubtitleHttpError
            val refreshCallback = currentRefreshCallback
            val lastPositionMs = currentSafePositionMs()
                .takeIf { it > 0L }
                ?: _state.value.positionMs.coerceAtLeast(0L)

            // 1. 外挂字幕安全降级：若当前挂载了外挂字幕，且异常来自字幕请求或非视频直连 HTTP 错误（如解析/合并失败），
            //    自动静默去掉外挂字幕改用纯视频重播，绝不让坏字幕拖死正片。
            if (activeSubtitleUrls.isNotEmpty() && !subtitlesStrippedForSession && (!isVideoHttpError || isSubtitleHttpError)) {
                subtitlesStrippedForSession = true
                logger.log(
                    TAG,
                    "External subtitle failure [${error.errorCodeName}, http=${statusCode ?: 0}]; retrying video-only"
                )
                prepareCurrentCandidate(
                    isRecovery = false,
                    resumePositionOverrideMs = lastPositionMs,
                    statusOverride = "外挂字幕不可用，已切换纯视频播放..."
                )
                return
            }

            // 2. 过期直链自愈（HTTP 401/403/410）
            if (statusCode != null &&
                expiredStreamRecovery.isExpiredStatusCode(statusCode) &&
                refreshCallback != null &&
                expiredStreamRecovery.canRetry()
            ) {
                logger.log(
                    TAG,
                    "Detected expired stream HTTP $statusCode at ${lastPositionMs}ms; attempting recovery"
                )
                triggerExpiredLinkRecovery(statusCode, lastPositionMs, refreshCallback)
                return
            }

            // 3. 记录当前路线脱敏失败原因并切换下一条备用流（Direct/STRM -> /original -> Static -> Transcode）
            val resolvedHttpCode = statusCode ?: effectiveHttpStatusCode()
            recordCandidateFailure(
                index = candidateIndex,
                httpCode = resolvedHttpCode,
                isTimeout = false,
                error = error
            )
            if (tryAdvanceToNextCandidate(
                    reasonTag = "${error.errorCodeName}/http=$resolvedHttpCode",
                    resumePositionMs = lastPositionMs,
                    statusPrefix = "主源不可用，正在尝试备用方式"
                )
            ) {
                return
            }

            // 4. 全部自愈与备用线路均耗尽，停止转圈并给出明确脱敏中文原因（含主源真实原因）
            logger.log(
                TAG,
                "Playback error [${error.errorCodeName}] http=$resolvedHttpCode chain=${candidateFailureReasons.joinToString(" -> ")}"
            )
            stopPositionTicker()
            val message = formatExhaustedFailureSummary(buildErrorMessage(error, httpException))
            _state.update {
                it.copy(
                    isPlaying = false,
                    isBuffering = false,
                    isRecoveringExpiredLink = false,
                    bufferingSpeedBytesPerSec = 0L,
                    playbackStatusDetail = message,
                    errorMessage = message
                )
            }
        }
    }

    init {
        exoPlayer.setSeekParameters(SeekParameters.CLOSEST_SYNC)
        exoPlayer.setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
        exoPlayer.addListener(playerListener)
    }

    fun attachSurface(surface: Surface?) {
        if (isReleased) return
        if (surface != null && !surface.isValid) {
            logger.log(TAG, "Ignored invalid video surface")
            return
        }
        val isSame = surface === currentSurface
        if (isSame && !surfaceNeedsRebind) return
        currentSurface = surface
        surfaceNeedsRebind = false
        exoPlayer.setVideoSurface(surface)
        logger.log(TAG, "Attached video surface=${surface != null} (rebind=$isSame)")
    }

    fun clearSurface(surface: Surface?) {
        if (isReleased) return
        if (surface == null) {
            currentSurface = null
            surfaceNeedsRebind = true
            exoPlayer.clearVideoSurface()
            logger.log(TAG, "Cleared video surface (forced)")
        } else if (surface === currentSurface) {
            currentSurface = null
            surfaceNeedsRebind = true
            exoPlayer.clearVideoSurface(surface)
            logger.log(TAG, "Cleared active video surface")
        }
    }

    fun play(
        spec: PlaybackSpec,
        onRefreshExpiredSpec: (suspend () -> Result<PlaybackSpec>)? = null,
        onPlaybackEnded: (() -> Unit)? = null,
        formatOverride: VideoFormatSpec? = null,
        onAutoDetectedFormat: ((VideoFormatSpec, String) -> Unit)? = null
    ) {
        if (isReleased) return
        recoveryJob?.cancel()
        recoveryJob = null
        stopBufferingMonitor()
        expiredStreamRecovery.reset()

        currentRefreshCallback = onRefreshExpiredSpec
        currentOnPlaybackEnded = onPlaybackEnded
        currentOnAutoDetectedFormat = onAutoDetectedFormat
        hasNotifiedPlaybackEnded = false
        currentBaseSpec = spec
        candidateStreamUrls = buildCandidateUrls(spec)
        candidateIndex = 0
        candidateFailureReasons.clear()
        subtitlesStrippedForSession = false
        resetRawVideoSizeState()
        syncInitialVolumeForSession()

        // 严格重置本次播放会话的自动 VR 识别状态
        formatLockedByUserOrFolder = formatOverride != null
        containerAutoDetectionApplied = false
        latestTrackStereoMode = Format.NO_VALUE
        latestTrackProjectionData = null
        latestTrackMetadataHints = emptyList()

        val l1Match = resolveVideoFormatDetailed(spec)
        currentL1Match = l1Match
        val resolvedFormat = formatOverride ?: l1Match.format
        prepareCurrentCandidate(
            formatOverride = resolvedFormat,
            isRecovery = false,
            resetVideoAspectState = true,
            resumePositionOverrideMs = spec.startPositionMs,
            statusOverride = "正在连接视频流..."
        )
    }

    fun togglePlayPause() {
        if (isReleased) return
        when {
            exoPlayer.playbackState == Player.STATE_ENDED -> {
                hasNotifiedPlaybackEnded = false
                _state.update { it.copy(playbackEnded = false) }
                exoPlayer.seekTo(0L)
                exoPlayer.play()
            }
            exoPlayer.isPlaying -> pause()
            else -> play()
        }
    }

    fun play() {
        if (isReleased) return
        exoPlayer.play()
    }

    fun pause() {
        if (isReleased) return
        exoPlayer.pause()
        _state.update { it.copy(positionMs = currentSafePositionMs()) }
    }

    fun seekTo(positionMs: Long) {
        if (isReleased) return
        val duration = currentSafeDurationMs()
        val clamped = if (duration > 0L) {
            positionMs.coerceIn(0L, duration)
        } else {
            positionMs.coerceAtLeast(0L)
        }
        if (duration <= 0L || clamped < duration) {
            hasNotifiedPlaybackEnded = false
        }
        exoPlayer.seekTo(clamped)
        _state.update { it.copy(positionMs = clamped, playbackEnded = false) }
    }

    fun seekBy(deltaMs: Long) {
        if (isReleased) return
        seekTo(currentSafePositionMs() + deltaMs)
    }

    /**
     * 1% 级精细调节播放音量（混合系统媒体流步进 + ExoPlayer 浮点微调，0%–100% 逐 1% 平滑生效）。
     */
    fun adjustVolumePercent(deltaPercent: Int): Int {
        val current = _state.value.volumePercent
        return setVolumePercent(current + deltaPercent)
    }

    fun setVolumePercent(percent: Int): Int {
        val clamped = percent.coerceIn(0, 100)
        if (isReleased) return clamped
        val maxSteps = runCatching {
            audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 0
        }.getOrDefault(0)
        val mapping = PlaybackVolumeMapper.mapPercentToSteps(
            volumePercent = clamped,
            maxSystemSteps = maxSteps
        )
        if (maxSteps > 0) {
            runCatching {
                audioManager?.setStreamVolume(AudioManager.STREAM_MUSIC, mapping.systemStep, 0)
            }
        }
        exoPlayer.volume = mapping.playerGain
        _state.update { it.copy(volumePercent = mapping.clampedPercent) }
        return mapping.clampedPercent
    }

    private fun readSystemVolumePercent(): Int {
        val am = audioManager ?: return 100
        return runCatching {
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            PlaybackVolumeMapper.percentFromSystemStep(cur, max)
        }.getOrDefault(100)
    }

    private fun syncInitialVolumeForSession() {
        val initialPct = if (_state.value.isActive) {
            _state.value.volumePercent
        } else {
            readSystemVolumePercent()
        }
        setVolumePercent(initialPct)
    }

    private fun restoreSystemVolumeAfterPlayback() {
        val finalPercent = _state.value.volumePercent
        val maxSteps = runCatching {
            audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 0
        }.getOrDefault(0)
        if (maxSteps > 0) {
            val roundedStep = PlaybackVolumeMapper.systemStepForRestore(finalPercent, maxSteps)
            runCatching {
                audioManager?.setStreamVolume(AudioManager.STREAM_MUSIC, roundedStep, 0)
            }
        }
        exoPlayer.volume = 1f
    }

    fun selectAudioTrack(trackId: String) {
        if (isReleased) return
        val target = _state.value.audioTracks.firstOrNull { it.id == trackId } ?: return
        val group = exoPlayer.currentTracks.groups.getOrNull(target.groupIndex) ?: return
        if (group.type != C.TRACK_TYPE_AUDIO || target.trackIndex !in 0 until group.length) return

        val updatedParams = exoPlayer.trackSelectionParameters
            .buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            .addOverride(TrackSelectionOverride(group.mediaTrackGroup, target.trackIndex))
            .build()
        exoPlayer.trackSelectionParameters = updatedParams
        logger.log(TAG, "Selected audio track id=$trackId (${target.label})")
    }

    fun selectSubtitleTrack(trackId: String?) {
        if (isReleased) return
        if (trackId == null) {
            val updatedParams = exoPlayer.trackSelectionParameters
                .buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .build()
            exoPlayer.trackSelectionParameters = updatedParams
            _state.update {
                it.copy(
                    currentSubtitleText = "",
                    subtitleCues = emptyList()
                )
            }
            logger.log(TAG, "Disabled subtitle track")
            return
        }

        val target = _state.value.subtitleTracks.firstOrNull { it.id == trackId } ?: return
        val group = exoPlayer.currentTracks.groups.getOrNull(target.groupIndex) ?: return
        if (group.type != C.TRACK_TYPE_TEXT || target.trackIndex !in 0 until group.length) return

        val updatedParams = exoPlayer.trackSelectionParameters
            .buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .addOverride(TrackSelectionOverride(group.mediaTrackGroup, target.trackIndex))
            .build()
        exoPlayer.trackSelectionParameters = updatedParams
        logger.log(TAG, "Selected subtitle track id=$trackId (${target.label})")
    }

    fun setVideoFormat(format: VideoFormatSpec) {
        // 用户手动切换格式拥有最高优先级，锁定本次播放不再被容器/尺寸自动检测覆盖
        formatLockedByUserOrFolder = true
        _state.update { current ->
            val updatedAspect = computeCurrentDisplayAspectRatio(
                stereoLayout = format.stereoLayout,
                override = current.aspectOverride
            )
            current.copy(
                activeFormat = format,
                videoAspectRatio = updatedAspect
            )
        }
        logger.log(
            TAG,
            "Updated video format to projection=${format.projection}, stereo=${format.stereoLayout}, " +
                "ar=${formatAspectRatio(_state.value.videoAspectRatio)}"
        )
    }

    fun setAspectOverride(override: VideoAspectOverride) {
        _state.update { current ->
            val updatedAspect = computeCurrentDisplayAspectRatio(
                stereoLayout = current.activeFormat.stereoLayout,
                override = override
            )
            current.copy(
                aspectOverride = override,
                videoAspectRatio = updatedAspect
            )
        }
        logger.log(
            TAG,
            "Updated aspect override=$override, ar=${formatAspectRatio(_state.value.videoAspectRatio)}"
        )
    }

    fun stop() {
        if (isReleased) return
        playbackGeneration.incrementAndGet()
        recoveryJob?.cancel()
        recoveryJob = null
        stopBufferingMonitor()
        stopPositionTicker()
        expiredStreamRecovery.reset()
        currentRefreshCallback = null
        currentOnPlaybackEnded = null
        currentOnAutoDetectedFormat = null
        currentBaseSpec = null
        formatLockedByUserOrFolder = false
        containerAutoDetectionApplied = false
        latestTrackStereoMode = Format.NO_VALUE
        latestTrackProjectionData = null
        latestTrackMetadataHints = emptyList()
        candidateStreamUrls = emptyList()
        candidateIndex = 0
        candidateFailureReasons.clear()
        subtitlesStrippedForSession = false
        activeSubtitleUrls = emptySet()
        hasNotifiedPlaybackEnded = false
        resetRawVideoSizeState()
        restoreSystemVolumeAfterPlayback()
        surfaceNeedsRebind = true
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        _state.value = PlayerUiState(volumePercent = readSystemVolumePercent())
        logger.log(TAG, "Playback stopped")
    }

    fun release() {
        if (isReleased) return
        isReleased = true
        restoreSystemVolumeAfterPlayback()
        playbackGeneration.incrementAndGet()
        recoveryJob?.cancel()
        recoveryJob = null
        stopBufferingMonitor()
        stopPositionTicker()
        currentRefreshCallback = null
        currentOnPlaybackEnded = null
        currentOnAutoDetectedFormat = null
        currentBaseSpec = null
        formatLockedByUserOrFolder = false
        containerAutoDetectionApplied = false
        latestTrackStereoMode = Format.NO_VALUE
        latestTrackProjectionData = null
        latestTrackMetadataHints = emptyList()
        currentSurface = null
        exoPlayer.removeListener(playerListener)
        exoPlayer.release()
        scope.cancel()
        logger.log(TAG, "SpatialPlaybackEngine released")
    }

    private fun prepareCurrentCandidate(
        formatOverride: VideoFormatSpec? = null,
        isRecovery: Boolean = false,
        resetVideoAspectState: Boolean = false,
        resumePositionOverrideMs: Long? = null,
        statusOverride: String? = null
    ) {
        val baseSpec = currentBaseSpec ?: return
        val activeUrl = candidateStreamUrls.getOrNull(candidateIndex) ?: baseSpec.streamUrl
        val effectiveStartMs = (resumePositionOverrideMs ?: baseSpec.startPositionMs).coerceAtLeast(0L)
        val effectiveHeaders = if (
            candidateIndex > 0 &&
            !isSameCandidateAuthority(baseSpec.streamUrl, activeUrl, baseSpec.loopbackRewriteHost)
        ) {
            baseSpec.requestHeaders.filterKeys { !RedirectAndUaOkHttpFactory.isSensitiveHeader(it) }
        } else {
            baseSpec.requestHeaders
        }
        val effectiveSpec = baseSpec.copy(
            streamUrl = activeUrl,
            requestHeaders = effectiveHeaders,
            startPositionMs = effectiveStartMs,
            externalSubtitles = if (subtitlesStrippedForSession) emptyList() else baseSpec.externalSubtitles
        )
        val targetFormat = formatOverride ?: _state.value.activeFormat

        prepareAndPlay(
            spec = effectiveSpec,
            format = targetFormat,
            isRecovery = isRecovery,
            resetVideoAspectState = resetVideoAspectState,
            statusOverride = statusOverride
        )
    }

    private fun prepareAndPlay(
        spec: PlaybackSpec,
        format: VideoFormatSpec,
        isRecovery: Boolean,
        resetVideoAspectState: Boolean = false,
        statusOverride: String? = null
    ) {
        stopBufferingMonitor()
        val generation = playbackGeneration.incrementAndGet()
        totalVideoBytesTransferred.set(0L)
        windowVideoBytes.set(0L)
        lastTerminalHttpStatus.set(0)
        lastAnyHttpStatus.set(0)

        val subtitleConfigurations = spec.externalSubtitles.mapNotNull { sub ->
            buildSubtitleConfiguration(sub)
        }
        val subtitleUrlSet = subtitleConfigurations.map { it.uri.toString() }.toSet()
        activeSubtitleUrls = subtitleUrlSet

        val transferListener = object : TransferListener {
            override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit

            override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit

            override fun onBytesTransferred(
                source: DataSource,
                dataSpec: DataSpec,
                isNetwork: Boolean,
                bytesTransferred: Int
            ) {
                if (bytesTransferred <= 0 || generation != playbackGeneration.get()) return
                val uriStr = dataSpec.uri.toString()
                if (subtitleUrlSet.contains(uriStr)) return
                totalVideoBytesTransferred.addAndGet(bytesTransferred.toLong())
                windowVideoBytes.addAndGet(bytesTransferred.toLong())
            }

            override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
        }

        val playableStreamUrl = RedirectAndUaOkHttpFactory.normalizePlayableUrl(
            rawUrl = spec.streamUrl,
            loopbackRewriteHost = spec.loopbackRewriteHost
        )

        val dataSourceFactory = RedirectAndUaOkHttpFactory.createDataSourceFactory(
            originUrl = playableStreamUrl,
            userAgent = spec.userAgent,
            customHeaders = spec.requestHeaders,
            auxiliaryOriginHeaders = spec.auxiliaryOriginHeaders,
            logger = logger,
            transferListener = transferListener,
            onHttpStatus = { statusCode, isRedirect, _ ->
                if (generation == playbackGeneration.get()) {
                    lastAnyHttpStatus.set(statusCode)
                    if (!isRedirect) {
                        lastTerminalHttpStatus.set(statusCode)
                    }
                }
            },
            loopbackRewriteHost = spec.loopbackRewriteHost
        )

        val pathLower = playableStreamUrl.substringBefore('?').lowercase(Locale.ROOT)
        val containerLower = spec.containerHint?.trim()?.lowercase(Locale.ROOT)
        val isAdaptiveStream = pathLower.endsWith(".m3u8") ||
            pathLower.endsWith(".mpd") ||
            pathLower.endsWith(".ism") ||
            pathLower.endsWith(".isml") ||
            containerLower == "hls" ||
            containerLower == "m3u8" ||
            containerLower == "dash" ||
            containerLower == "mpd"

        val mediaSource: MediaSource = if (isAdaptiveStream || subtitleConfigurations.isNotEmpty()) {
            val mediaItemBuilder = MediaItem.Builder()
                .setMediaId(spec.itemId)
                .setUri(playableStreamUrl)
                .setSubtitleConfigurations(subtitleConfigurations)
            if (pathLower.endsWith(".m3u8") || containerLower == "hls" || containerLower == "m3u8") {
                mediaItemBuilder.setMimeType(MimeTypes.APPLICATION_M3U8)
            }
            DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory)
                .setSubtitleParserFactory(subtitleParserFactory)
                .createMediaSource(mediaItemBuilder.build())
        } else {
            val videoMediaItem = MediaItem.Builder()
                .setMediaId(spec.itemId)
                .setUri(playableStreamUrl)
                .build()
            ProgressiveMediaSource.Factory(dataSourceFactory, extractorsFactory)
                .setContinueLoadingCheckIntervalBytes(PROGRESSIVE_LOAD_CHECK_INTERVAL_BYTES)
                .createMediaSource(videoMediaItem)
        }

        val initialStatus = statusOverride ?: when {
            isRecovery -> "直链已过期，正在自动续链..."
            candidateIndex > 0 -> "主源不可用，正在尝试备用方式 (${candidateIndex + 1}/${candidateStreamUrls.size})..."
            else -> "正在连接视频流..."
        }

        _state.update { current ->
            current.copy(
                isActive = true,
                isBuffering = true,
                positionMs = spec.startPositionMs.coerceAtLeast(0L),
                durationMs = if (isRecovery) current.durationMs else 0L,
                activeSpec = spec,
                activeFormat = format,
                audioTracks = if (isRecovery) current.audioTracks else emptyList(),
                subtitleTracks = if (isRecovery) current.subtitleTracks else emptyList(),
                currentSubtitleText = "",
                subtitleCues = emptyList(),
                errorMessage = null,
                isRecoveringExpiredLink = isRecovery,
                bufferingSpeedBytesPerSec = 0L,
                playbackStatusDetail = initialStatus,
                playbackEnded = false,
                videoWidth = if (resetVideoAspectState) 0 else current.videoWidth,
                videoHeight = if (resetVideoAspectState) 0 else current.videoHeight,
                videoAspectRatio = if (resetVideoAspectState) DEFAULT_VIDEO_ASPECT_RATIO else current.videoAspectRatio,
                aspectOverride = if (resetVideoAspectState) VideoAspectOverride.AUTO else current.aspectOverride
            )
        }

        // 新起播/切线前对有效 Surface 精确重绑一次，防止 Qualcomm MediaCodec 黑屏或卡缓冲
        currentSurface?.takeIf { it.isValid }?.let { validSurface ->
            exoPlayer.setVideoSurface(validSurface)
            surfaceNeedsRebind = false
        }

        exoPlayer.setMediaSource(mediaSource)
        if (spec.startPositionMs > 0L) {
            exoPlayer.seekTo(spec.startPositionMs)
        }
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
        startBufferingMonitor(generation)

        logger.log(
            TAG,
            "Prepared playback item=${spec.itemId}, candidate=${candidateIndex + 1}/${candidateStreamUrls.size.coerceAtLeast(1)}, " +
                "startMs=${spec.startPositionMs}, extSubs=${subtitleConfigurations.size}, " +
                "format=${format.projection}/${format.stereoLayout}, recovery=$isRecovery"
        )
    }

    private fun startBufferingMonitor(generation: Long) {
        if (bufferingMonitorJob?.isActive == true) return
        bufferingMonitorJob = scope.launch {
            var bufferingStartElapsedMs = SystemClock.elapsedRealtime()
            val bytesAtBufferingStart = totalVideoBytesTransferred.get()
            var lastSampleElapsedMs = bufferingStartElapsedMs
            var consecutiveZeroSpeedMs = 0L
            windowVideoBytes.set(0L)

            while (isActive && !isReleased && generation == playbackGeneration.get()) {
                delay(SPEED_SAMPLE_INTERVAL_MS)
                if (isReleased || generation != playbackGeneration.get()) break

                val playerState = exoPlayer.playbackState
                if (playerState == Player.STATE_READY || playerState == Player.STATE_ENDED) {
                    break
                }

                val now = SystemClock.elapsedRealtime()
                val elapsedSinceSampleMs = (now - lastSampleElapsedMs).coerceAtLeast(1L)
                val bytesInWindow = windowVideoBytes.getAndSet(0L)
                val speedBytesPerSec = (bytesInWindow * 1_000L) / elapsedSinceSampleMs
                lastSampleElapsedMs = now

                // 若用户主动暂停在缓冲态，不计入 20 秒零吞吐超时
                if (!exoPlayer.playWhenReady) {
                    bufferingStartElapsedMs = now
                    consecutiveZeroSpeedMs = 0L
                    continue
                }

                if (bytesInWindow > 0L) {
                    consecutiveZeroSpeedMs = 0L
                } else {
                    consecutiveZeroSpeedMs += elapsedSinceSampleMs
                }

                val bytesSinceBufferingStart = totalVideoBytesTransferred.get() - bytesAtBufferingStart
                val bufferingDurationMs = now - bufferingStartElapsedMs

                // 20 秒零吞吐看门狗（涵盖 0 首字节连接死等，以及首包后因外挂字幕/代理断流导致的持续 0 KB/s 卡缓冲；
                // 宽容 CloudDrive2 / 115 / OpenList 冷 302 唤醒通常需 6–15 秒）
                val zeroThroughputTimedOut =
                    (bufferingDurationMs >= ZERO_THROUGHPUT_TIMEOUT_MS && bytesSinceBufferingStart == 0L) ||
                        consecutiveZeroSpeedMs >= ZERO_THROUGHPUT_TIMEOUT_MS

                if (zeroThroughputTimedOut) {
                    val lastPosMs = currentSafePositionMs()
                        .takeIf { it > 0L }
                        ?: _state.value.positionMs.coerceAtLeast(0L)
                    val httpCode = effectiveHttpStatusCode()
                    logger.log(
                        TAG,
                        "Zero-throughput buffering timeout (total=${bufferingDurationMs}ms, zeroRun=${consecutiveZeroSpeedMs}ms) " +
                            "on candidate ${candidateIndex + 1}/${candidateStreamUrls.size.coerceAtLeast(1)}, lastHttp=$httpCode"
                    )

                    // 先清空当前 job 引用，避免 prepareAndPlay() 中 stopBufferingMonitor() 自取消当前协程
                    bufferingMonitorJob = null

                    if (activeSubtitleUrls.isNotEmpty() && !subtitlesStrippedForSession) {
                        subtitlesStrippedForSession = true
                        logger.log(TAG, "Buffering stalled with external subtitles attached; retrying video-only")
                        prepareCurrentCandidate(
                            isRecovery = false,
                            resumePositionOverrideMs = lastPosMs,
                            statusOverride = "外挂字幕加载超时，已切换纯视频播放..."
                        )
                        return@launch
                    }

                    recordCandidateFailure(
                        index = candidateIndex,
                        httpCode = httpCode,
                        isTimeout = true
                    )

                    if (tryAdvanceToNextCandidate(
                            reasonTag = "zero_throughput_timeout/http=$httpCode",
                            resumePositionMs = lastPosMs,
                            statusPrefix = "主源不可用，正在尝试备用方式"
                        )
                    ) {
                        return@launch
                    }

                    // 全部候选线路均 0 吞吐，停止无休止转圈并给出明确中文提示
                    exoPlayer.stop()
                    stopPositionTicker()
                    val httpPart = if (httpCode > 0) "HTTP 状态码 $httpCode" else "无 HTTP 响应"
                    val baseTimeoutMsg = "流媒体连接超时（0 KB/s，$httpPart），请检查服务器或自定义 UA"
                    val timeoutMessage = formatExhaustedFailureSummary(baseTimeoutMsg)
                    _state.update {
                        it.copy(
                            isPlaying = false,
                            isBuffering = false,
                            isRecoveringExpiredLink = false,
                            bufferingSpeedBytesPerSec = 0L,
                            playbackStatusDetail = timeoutMessage,
                            errorMessage = timeoutMessage
                        )
                    }
                    return@launch
                }

                val waitedSec = (bufferingDurationMs / 1_000L).coerceAtLeast(1L)
                val zeroRunSec = (consecutiveZeroSpeedMs / 1_000L).coerceAtLeast(1L)
                val statusDetail = when {
                    speedBytesPerSec > 0L -> "缓冲中 · ${formatTransferSpeed(speedBytesPerSec)}"
                    // 首包已高速下载完毕、随后硬件解码器初始化/首帧解码期间会有 0.5–1.5s 短暂停止拉流，
                    // 明确显示「解码首帧中...」而非回退为令人误解的「正在解析与缓冲视频流...」
                    bytesSinceBufferingStart > 0L && consecutiveZeroSpeedMs < 2_500L -> "解码首帧中..."
                    bytesSinceBufferingStart > 0L -> "等待网络续传 (${zeroRunSec}s)..."
                    candidateIndex > 0 ->
                        "主源不可用，正在尝试备用方式 (${candidateIndex + 1}/${candidateStreamUrls.size}) · ${waitedSec}s"
                    else -> "等待片源响应 (${waitedSec}s)..."
                }

                _state.update { current ->
                    if (!current.isBuffering) current
                    else current.copy(
                        bufferingSpeedBytesPerSec = speedBytesPerSec,
                        playbackStatusDetail = statusDetail
                    )
                }
            }
        }
    }

    private fun stopBufferingMonitor() {
        bufferingMonitorJob?.cancel()
        bufferingMonitorJob = null
    }

    private fun tryAdvanceToNextCandidate(
        reasonTag: String,
        resumePositionMs: Long,
        statusPrefix: String
    ): Boolean {
        if (candidateIndex + 1 >= candidateStreamUrls.size) return false
        candidateIndex += 1
        logger.log(
            TAG,
            "Switching to fallback candidate ${candidateIndex + 1}/${candidateStreamUrls.size} due to $reasonTag"
        )
        prepareCurrentCandidate(
            isRecovery = false,
            resumePositionOverrideMs = resumePositionMs,
            statusOverride = "$statusPrefix (${candidateIndex + 1}/${candidateStreamUrls.size})..."
        )
        return true
    }

    private fun triggerExpiredLinkRecovery(
        statusCode: Int,
        lastPositionMs: Long,
        refreshCallback: suspend () -> Result<PlaybackSpec>
    ) {
        recoveryJob?.cancel()
        stopBufferingMonitor()
        stopPositionTicker()
        _state.update {
            it.copy(
                isRecoveringExpiredLink = true,
                isBuffering = true,
                isPlaying = false,
                bufferingSpeedBytesPerSec = 0L,
                playbackStatusDetail = "直链已过期（HTTP $statusCode），正在自动续链...",
                errorMessage = null
            )
        }

        recoveryJob = scope.launch {
            val outcome = expiredStreamRecovery.attemptRecovery(
                statusCode = statusCode,
                lastPositionMs = lastPositionMs,
                refresh = refreshCallback
            )

            if (isReleased) return@launch

            when (outcome) {
                is RecoveryOutcome.Recovered -> {
                    logger.log(
                        TAG,
                        "Expired stream recovered; resuming at ${outcome.resumePositionMs}ms"
                    )
                    val preservedFormat = _state.value.activeFormat
                    currentBaseSpec = outcome.spec
                    candidateStreamUrls = buildCandidateUrls(outcome.spec)
                    candidateIndex = 0
                    candidateFailureReasons.clear()
                    subtitlesStrippedForSession = false
                    prepareCurrentCandidate(
                        formatOverride = preservedFormat,
                        isRecovery = true,
                        resumePositionOverrideMs = outcome.resumePositionMs,
                        statusOverride = "直链续签成功，正在恢复播放..."
                    )
                }

                is RecoveryOutcome.Exhausted -> {
                    recordCandidateFailure(index = candidateIndex, httpCode = statusCode)
                    if (tryAdvanceToNextCandidate(
                            reasonTag = "expired_recovery_exhausted/http=$statusCode",
                            resumePositionMs = lastPositionMs,
                            statusPrefix = "主源不可用，正在尝试备用方式"
                        )
                    ) {
                        return@launch
                    }
                    logger.log(TAG, "Expired stream recovery exhausted: ${outcome.reason}")
                    val message = formatExhaustedFailureSummary(
                        "直链已过期（HTTP $statusCode），自动续链失败，请重新进入播放"
                    )
                    _state.update {
                        it.copy(
                            isRecoveringExpiredLink = false,
                            isBuffering = false,
                            isPlaying = false,
                            bufferingSpeedBytesPerSec = 0L,
                            playbackStatusDetail = message,
                            errorMessage = message
                        )
                    }
                }

                is RecoveryOutcome.NotRecoverable -> {
                    recordCandidateFailure(index = candidateIndex, httpCode = statusCode)
                    if (tryAdvanceToNextCandidate(
                            reasonTag = "expired_recovery_failed/http=$statusCode",
                            resumePositionMs = lastPositionMs,
                            statusPrefix = "主源不可用，正在尝试备用方式"
                        )
                    ) {
                        return@launch
                    }
                    logger.log(TAG, "Expired stream recovery failed: ${outcome.reason}")
                    val message = formatExhaustedFailureSummary(
                        "无法恢复过期直链（HTTP $statusCode），请检查服务器连接或自定义 UA"
                    )
                    _state.update {
                        it.copy(
                            isRecoveringExpiredLink = false,
                            isBuffering = false,
                            isPlaying = false,
                            bufferingSpeedBytesPerSec = 0L,
                            playbackStatusDetail = message,
                            errorMessage = message
                        )
                    }
                }
            }
        }
    }

    private fun startPositionTicker() {
        if (positionTickerJob?.isActive == true) return
        positionTickerJob = scope.launch {
            while (isActive) {
                _state.update {
                    it.copy(
                        positionMs = currentSafePositionMs(),
                        durationMs = currentSafeDurationMs()
                    )
                }
                delay(POSITION_TICK_INTERVAL_MS)
            }
        }
    }

    private fun stopPositionTicker() {
        positionTickerJob?.cancel()
        positionTickerJob = null
    }

    private fun currentSafePositionMs(): Long =
        exoPlayer.currentPosition.coerceAtLeast(0L)

    private fun currentSafeDurationMs(): Long {
        val duration = exoPlayer.duration
        return if (duration == C.TIME_UNSET || duration < 0L) 0L else duration
    }

    private fun effectiveHttpStatusCode(): Int {
        val terminal = lastTerminalHttpStatus.get()
        return if (terminal > 0) terminal else lastAnyHttpStatus.get()
    }

    private fun buildCandidateUrls(spec: PlaybackSpec): List<String> = buildList {
        if (spec.streamUrl.isNotBlank()) {
            add(spec.streamUrl)
        }
        spec.fallbackStreamUrls.forEach { fallback ->
            if (fallback.isNotBlank() && fallback !in this) {
                add(fallback)
            }
        }
    }

    private fun isSameCandidateAuthority(
        primaryUrl: String,
        candidateUrl: String,
        loopbackRewriteHost: String?
    ): Boolean {
        val primaryAuth = RedirectAndUaOkHttpFactory
            .normalizePlayableUrl(primaryUrl, loopbackRewriteHost)
            .toHttpUrlOrNull()
            ?.toAuthority()
            ?: return false
        val candidateAuth = RedirectAndUaOkHttpFactory
            .normalizePlayableUrl(candidateUrl, loopbackRewriteHost)
            .toHttpUrlOrNull()
            ?.toAuthority()
            ?: return false
        return primaryAuth == candidateAuth
    }

    private fun resolveVideoFormat(spec: PlaybackSpec): VideoFormatSpec =
        resolveVideoFormatDetailed(spec).format

    private fun resolveVideoFormatDetailed(spec: PlaybackSpec): VideoProjectionMatch {
        val defaultSpec = VideoFormatSpec()
        val decodedStreamPath = runCatching {
            com.spatialmedia.data.webdav.WebDavClient.percentDecode(spec.streamUrl.substringBefore('?'))
        }.getOrNull()
        val l1FromHints = VideoProjectionDetector.detectFromCandidates(
            spec.filePathHint,
            spec.title,
            decodedStreamPath
        )
        if (spec.detectedFormat != defaultSpec) {
            return VideoProjectionMatch(
                format = spec.detectedFormat,
                explicitMatch = true,
                hasSoftVrHint = true,
                reasonLabel = l1FromHints.reasonLabel ?: "文件名规则"
            )
        }
        return l1FromHints
    }

    private fun inspectVideoFormatForVrAutoDetection(videoFormat: Format) {
        latestTrackStereoMode = videoFormat.stereoMode
        latestTrackProjectionData = videoFormat.projectionData
        val hints = mutableListOf<String>()
        videoFormat.metadata?.let { meta ->
            for (i in 0 until meta.length()) {
                val entryStr = meta.get(i).toString()
                if (entryStr.contains("spherical", ignoreCase = true) ||
                    entryStr.contains("stereo", ignoreCase = true) ||
                    entryStr.contains("projection", ignoreCase = true) ||
                    entryStr.contains("vr180", ignoreCase = true)
                ) {
                    hints += entryStr
                }
            }
        }
        latestTrackMetadataHints = hints

        val effectiveW = if (videoFormat.width > 0) videoFormat.width else rawVideoWidth
        val effectiveH = if (videoFormat.height > 0) videoFormat.height else rawVideoHeight
        val effectiveSar = if (videoFormat.pixelWidthHeightRatio > 0f) {
            videoFormat.pixelWidthHeightRatio
        } else {
            rawPixelWidthHeightRatio
        }
        val effectiveRot = if (videoFormat.rotationDegrees != 0) {
            videoFormat.rotationDegrees
        } else {
            rawUnappliedRotationDegrees
        }

        evaluateVrAutoDetectionFromCurrentSignals(
            width = effectiveW,
            height = effectiveH,
            pixelWidthHeightRatio = effectiveSar,
            rotationDegrees = effectiveRot
        )
    }

    private fun evaluateVrAutoDetectionFromCurrentSignals(
        width: Int,
        height: Int,
        pixelWidthHeightRatio: Float,
        rotationDegrees: Int
    ) {
        if (formatLockedByUserOrFolder || containerAutoDetectionApplied) return

        val detected = ContainerVrMetadataDetector.detect(
            stereoMode = latestTrackStereoMode,
            projectionData = latestTrackProjectionData,
            metadataHints = latestTrackMetadataHints,
            width = width,
            height = height,
            pixelWidthHeightRatio = pixelWidthHeightRatio,
            rotationDegrees = rotationDegrees,
            l1Hint = currentL1Match
        ) ?: return

        // 容器元数据（st3d/sv3d/MKV Projection）权威于文件名规则；尺寸启发式仅在 L1 未显式命中时兜底
        if (!detected.isAuthoritativeContainer && currentL1Match.explicitMatch) {
            return
        }

        containerAutoDetectionApplied = true
        val currentFormat = _state.value.activeFormat
        if (detected.format == currentFormat) return

        _state.update { current ->
            val updatedAspect = computeCurrentDisplayAspectRatio(
                stereoLayout = detected.format.stereoLayout,
                override = current.aspectOverride
            )
            current.copy(
                activeFormat = detected.format,
                videoAspectRatio = updatedAspect
            )
        }
        logger.log(
            TAG,
            "Auto-detected VR/3D format projection=${detected.format.projection}, stereo=${detected.format.stereoLayout}, " +
                "source=${detected.reasonLabel}, size=${width}x${height}"
        )
        currentOnAutoDetectedFormat?.invoke(detected.format, detected.reasonLabel)
    }

    private fun buildSubtitleConfiguration(sub: SubtitleTrackSpec): MediaItem.SubtitleConfiguration? {
        val subUrl = sub.url?.takeIf { it.isNotBlank() } ?: return null
        val pathWithoutQuery = subUrl.substringBefore('?').lowercase()
        if (BLOCKED_SUBTITLE_EXTENSIONS.any { pathWithoutQuery.endsWith(it) }) {
            return null
        }
        val mimeType = inferSubtitleMimeType(sub.mimeType, subUrl) ?: return null
        val label = sub.title.ifBlank { sub.language.ifBlank { "外挂字幕" } }
        return MediaItem.SubtitleConfiguration.Builder(Uri.parse(subUrl))
            .setId(sub.id)
            .setLabel(label)
            .setLanguage(sub.language.ifBlank { null })
            .setMimeType(mimeType)
            .setSelectionFlags(if (sub.isDefault) C.SELECTION_FLAG_DEFAULT else 0)
            .build()
    }

    private fun inferSubtitleMimeType(declaredMime: String, url: String): String? {
        val normalizedDeclared = declaredMime.trim().lowercase()
        if (normalizedDeclared in setOf("text/x-ass", "application/x-ass", "text/ssa", MimeTypes.TEXT_SSA)) {
            return MimeTypes.TEXT_SSA
        }
        if (normalizedDeclared in SUPPORTED_TEXT_SUBTITLE_MIMES) {
            return normalizedDeclared
        }
        if (normalizedDeclared.isNotEmpty() && normalizedDeclared != "application/octet-stream") {
            return null
        }
        val pathWithoutQuery = url.substringBefore('?').lowercase()
        return when {
            pathWithoutQuery.endsWith(".vtt") -> MimeTypes.TEXT_VTT
            pathWithoutQuery.endsWith(".ass") || pathWithoutQuery.endsWith(".ssa") -> MimeTypes.TEXT_SSA
            pathWithoutQuery.endsWith(".ttml") || pathWithoutQuery.endsWith(".xml") -> MimeTypes.APPLICATION_TTML
            pathWithoutQuery.endsWith(".srt") -> MimeTypes.APPLICATION_SUBRIP
            else -> null
        }
    }

    private fun findInvalidResponseCodeException(
        error: Throwable
    ): HttpDataSource.InvalidResponseCodeException? {
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < MAX_CAUSE_DEPTH) {
            if (current is HttpDataSource.InvalidResponseCodeException) {
                return current
            }
            current = current.cause
            depth++
        }
        return null
    }

    private fun recordCandidateFailure(
        index: Int,
        httpCode: Int,
        isTimeout: Boolean = false,
        error: PlaybackException? = null
    ) {
        val routeLabel = if (index == 0) "主源" else "服务端备用流"
        val reason = when {
            isTimeout -> if (httpCode > 0) {
                "${routeLabel}超时无数据(HTTP $httpCode)"
            } else {
                "${routeLabel}超时无数据(0 KB/s)"
            }
            httpCode > 0 -> "$routeLabel HTTP $httpCode"
            error != null -> "$routeLabel ${concisePlaybackErrorLabel(error)}"
            else -> "${routeLabel}不可用"
        }
        if (candidateFailureReasons.lastOrNull() != reason) {
            candidateFailureReasons += reason
        }
    }

    private fun concisePlaybackErrorLabel(error: PlaybackException): String = when (error.errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "连接超时"
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED -> "网络不可达"
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "HTTP 异常"
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> "封装格式不支持"
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> "解码失败"
        else -> error.errorCodeName
    }

    private fun formatExhaustedFailureSummary(fallbackMessage: String): String {
        if (candidateFailureReasons.size <= 1) return fallbackMessage
        val summary = candidateFailureReasons.take(4).joinToString(" -> ")
        return "播放失败（$summary）"
    }

    private fun buildErrorMessage(
        error: PlaybackException,
        httpException: HttpDataSource.InvalidResponseCodeException?
    ): String {
        val code = httpException?.responseCode ?: effectiveHttpStatusCode()
        if (httpException != null) {
            return when (httpException.responseCode) {
                401, 403 -> "访问被拒绝（HTTP ${httpException.responseCode}），请检查服务器认证或自定义 UA"
                404 -> "媒体流地址不存在（HTTP 404），请检查服务器反代路径或刷新片库"
                410 -> "媒体直链已失效（HTTP 410），请重新进入播放"
                in 500..599 -> "服务器流媒体异常（HTTP ${httpException.responseCode}），请检查服务端状态"
                else -> "流媒体请求失败（HTTP ${httpException.responseCode} · ${error.errorCodeName}）"
            }
        }
        return when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED -> {
                val httpPart = if (code > 0) "，HTTP 状态码 $code" else ""
                "流媒体连接失败或超时（${error.errorCodeName}$httpPart），请检查网络、服务器或自定义 UA"
            }
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> {
                "视频或音频解码失败（${error.errorCodeName}），该编码格式可能不受支持"
            }
            else -> "播放异常（${error.errorCodeName}）"
        }
    }

    private fun formatTransferSpeed(bytesPerSec: Long): String {
        val safe = bytesPerSec.coerceAtLeast(0L)
        return when {
            safe >= 1_048_576L -> String.format(Locale.US, "%.1f MB/s", safe / 1_048_576.0)
            safe >= 1_024L -> String.format(Locale.US, "%.0f KB/s", safe / 1_024.0)
            else -> "$safe B/s"
        }
    }

    private fun resetRawVideoSizeState() {
        rawVideoWidth = 0
        rawVideoHeight = 0
        rawPixelWidthHeightRatio = 1f
        rawUnappliedRotationDegrees = 0
    }

    private fun computeCurrentDisplayAspectRatio(
        stereoLayout: StereoLayout,
        override: VideoAspectOverride
    ): Float = VideoAspectRatioCalculator.computeDisplayAspectRatio(
        width = rawVideoWidth,
        height = rawVideoHeight,
        pixelWidthHeightRatio = rawPixelWidthHeightRatio,
        unappliedRotationDegrees = rawUnappliedRotationDegrees,
        stereoLayout = stereoLayout,
        override = override
    )

    private fun recomputeVideoAspectState(logChange: Boolean) {
        val rotated = rawUnappliedRotationDegrees % 180 != 0
        val displayWidth = if (rawVideoWidth > 0 && rawVideoHeight > 0) {
            if (rotated) rawVideoHeight else rawVideoWidth
        } else {
            0
        }
        val displayHeight = if (rawVideoWidth > 0 && rawVideoHeight > 0) {
            if (rotated) rawVideoWidth else rawVideoHeight
        } else {
            0
        }
        _state.update { current ->
            val updatedAspect = computeCurrentDisplayAspectRatio(
                stereoLayout = current.activeFormat.stereoLayout,
                override = current.aspectOverride
            )
            current.copy(
                videoWidth = displayWidth,
                videoHeight = displayHeight,
                videoAspectRatio = updatedAspect
            )
        }
        if (logChange) {
            val stateNow = _state.value
            logger.log(
                TAG,
                "Video size ${rawVideoWidth}x${rawVideoHeight} (sar=$rawPixelWidthHeightRatio, rot=$rawUnappliedRotationDegrees) " +
                    "-> display=${stateNow.videoWidth}x${stateNow.videoHeight}, ar=${formatAspectRatio(stateNow.videoAspectRatio)}, " +
                    "override=${stateNow.aspectOverride}"
            )
        }
    }

    private fun formatAspectRatio(ar: Float): String = String.format(Locale.US, "%.3f", ar)

    private fun trackId(trackType: Int, groupIndex: Int, trackIndex: Int): String =
        "$trackType:$groupIndex:$trackIndex"

    private fun buildTrackLabel(format: Format, trackType: Int, fallbackIndex: Int): String {
        val explicitLabel = format.label?.trim().orEmpty()
        val lang = format.language?.trim()?.takeIf { it.isNotEmpty() && it != "und" }?.uppercase()
        if (explicitLabel.isNotEmpty()) {
            return if (lang != null && !explicitLabel.contains(lang, ignoreCase = true)) {
                "$explicitLabel ($lang)"
            } else {
                explicitLabel
            }
        }
        return when (trackType) {
            C.TRACK_TYPE_AUDIO -> {
                val codec = format.sampleMimeType
                    ?.substringAfter('/')
                    ?.uppercase()
                    ?.takeIf { it.isNotEmpty() }
                val channels = when (format.channelCount) {
                    1 -> "1.0"
                    2 -> "2.0"
                    6 -> "5.1"
                    8 -> "7.1"
                    in 3..16 -> "${format.channelCount}ch"
                    else -> null
                }
                val details = listOfNotNull(codec, channels).joinToString(" ")
                val base = lang ?: "音轨 #$fallbackIndex"
                if (details.isNotEmpty()) "$base ($details)" else base
            }

            else -> lang ?: "字幕 #$fallbackIndex"
        }
    }
}

/**
 * 影院级自适应抗抖动缓冲控制器（包装 Media3 `DefaultLoadControl`）：
 * - 常规起播采用 `1.5s` 轻量垫片（高带宽局域网 / 115 CD2 下起播仍仅 ~0.2–0.4s）；
 * - 一旦高码率影片在冷启动爬坡期触发重缓冲，动态将恢复阈值阶梯抬升为 `3.5s -> 6.0s -> 9.0s`，
 *   单次攒足安全水库后再恢复播放，彻底杜绝「加载一会→播半秒→再加载」循环十几次的卡顿震荡；
 * - 连续流畅播放超过 25 秒后自动回落至基础阈值。
 */
@OptIn(UnstableApi::class)
internal class AdaptiveCinemaLoadControl(
    private val delegate: DefaultLoadControl,
    private val baseRebufferMs: Long = 3_500L
) : LoadControl {

    private var lastRebufferRealtimeMs: Long = C.TIME_UNSET
    private var rapidRebufferStreak: Int = 0

    override fun onPrepared(playerId: PlayerId) {
        resetStreak()
        delegate.onPrepared(playerId)
    }

    override fun onTracksSelected(
        parameters: LoadControl.Parameters,
        trackGroups: TrackGroupArray,
        trackSelections: Array<out ExoTrackSelection?>
    ) {
        delegate.onTracksSelected(parameters, trackGroups, trackSelections)
    }

    override fun onStopped(playerId: PlayerId) {
        resetStreak()
        delegate.onStopped(playerId)
    }

    override fun onReleased(playerId: PlayerId) {
        resetStreak()
        delegate.onReleased(playerId)
    }

    override fun getAllocator(playerId: PlayerId): Allocator =
        delegate.getAllocator(playerId)

    override fun getBackBufferDurationUs(playerId: PlayerId): Long =
        delegate.getBackBufferDurationUs(playerId)

    override fun retainBackBufferFromKeyframe(playerId: PlayerId): Boolean =
        delegate.retainBackBufferFromKeyframe(playerId)

    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean =
        delegate.shouldContinueLoading(parameters)

    override fun shouldContinuePreloading(
        playerId: PlayerId,
        timeline: Timeline,
        mediaPeriodId: androidx.media3.exoplayer.source.MediaSource.MediaPeriodId,
        bufferedDurationUs: Long
    ): Boolean = delegate.shouldContinuePreloading(playerId, timeline, mediaPeriodId, bufferedDurationUs)

    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean {
        if (!parameters.rebuffering) {
            return delegate.shouldStartPlayback(parameters)
        }
        val rebufferMarker = parameters.lastRebufferRealtimeMs
        if (rebufferMarker != C.TIME_UNSET && rebufferMarker != lastRebufferRealtimeMs) {
            val gapMs = if (lastRebufferRealtimeMs == C.TIME_UNSET) {
                Long.MAX_VALUE
            } else {
                (rebufferMarker - lastRebufferRealtimeMs).coerceAtLeast(0L)
            }
            rapidRebufferStreak = if (gapMs <= STREAK_WINDOW_MS) {
                (rapidRebufferStreak + 1).coerceAtMost(3)
            } else {
                1
            }
            lastRebufferRealtimeMs = rebufferMarker
        }

        val requiredMs = when {
            rapidRebufferStreak >= 3 -> MAX_ESCALATED_REBUFFER_MS
            rapidRebufferStreak == 2 -> MID_ESCALATED_REBUFFER_MS
            else -> baseRebufferMs
        }
        var requiredUs = requiredMs * 1_000L
        if (parameters.targetLiveOffsetUs != C.TIME_UNSET) {
            requiredUs = minOf(requiredUs, parameters.targetLiveOffsetUs / 2L)
        }
        val safeSpeed = parameters.playbackSpeed.takeIf { it > 0f } ?: 1f
        val playoutBufferedUs = (parameters.bufferedDurationUs / safeSpeed).toLong()
        return playoutBufferedUs >= requiredUs
    }

    private fun resetStreak() {
        lastRebufferRealtimeMs = C.TIME_UNSET
        rapidRebufferStreak = 0
    }

    private companion object {
        const val STREAK_WINDOW_MS = 25_000L
        const val MID_ESCALATED_REBUFFER_MS = 6_000L
        const val MAX_ESCALATED_REBUFFER_MS = 9_000L
    }
}
