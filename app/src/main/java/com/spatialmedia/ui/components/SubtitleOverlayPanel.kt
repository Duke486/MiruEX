package com.spatialmedia.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.spatialmedia.domain.StereoLayout
import com.spatialmedia.domain.VideoProjection
import com.spatialmedia.domain.VrStereoRuntimeSnapshot
import com.spatialmedia.player.PlayerUiState
import com.spatialmedia.player.SpatialLibassSubtitleView
import com.spatialmedia.player.StyledSubtitleCue
import com.spatialmedia.player.StyledSubtitleSpan
import com.spatialmedia.player.VideoAspectRatioCalculator
import com.spatialmedia.ui.state.CinemaUiState
import com.spatialmedia.ui.theme.SpatialPalette
import io.github.peerless2012.ass.media.AssHandler
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 独立悬浮透明全画幅空间字幕面板（完整支持 ASS / SSA / SRT / WebVTT / TTML 文本字幕 + PGS / `.sup` / VobSub / DVB 位图字幕）：
 * - 通过 `Hittable(MeshCollision.NoCollision)` 保证绝不拦截手柄射线；
 * - 2D / 曲面影院模式下内嵌与当前影片精确等比的画幅容器（配合外层等比缩放），使 ASS 顶部/四角
 *   （`\an7`–`\an9`、`\an1`–`\an3`）、`\pos(x,y)` 以及 PGS/VobSub/DVB 归一化位图坐标 1:1 精准贴合银幕；
 * - 内置高对比度暗色字救护策略：自动识别深灰/纯黑/极低透明字幕，避免在暗色画面或黑底上消失看不清。
 */
@Composable
fun SubtitleOverlayPanel(
    cinemaState: CinemaUiState,
    playerState: PlayerUiState,
    assHandler: AssHandler? = null,
    modifier: Modifier = Modifier
) {
    val showLibass = playerState.isActive && playerState.hasActiveLibassTrack && assHandler != null
    val activeCues = remember(playerState.isActive, showLibass, playerState.subtitleCues, playerState.currentSubtitleText) {
        when {
            !playerState.isActive || showLibass -> emptyList()
            playerState.subtitleCues.isNotEmpty() -> playerState.subtitleCues
            playerState.currentSubtitleText.isNotBlank() -> listOf(
                StyledSubtitleCue(
                    spans = listOf(StyledSubtitleSpan(text = playerState.currentSubtitleText.trim())),
                    alignment = StyledSubtitleCue.DEFAULT_ALIGNMENT,
                    plainText = playerState.currentSubtitleText.trim()
                )
            )
            else -> emptyList()
        }
    }

    val isScreenMatched2D = playerState.activeFormat.projection == VideoProjection.FLAT_2D ||
        playerState.activeFormat.projection == VideoProjection.CURVED_2D
    val safeVideoAspect = playerState.videoAspectRatio.coerceIn(
        VideoAspectRatioCalculator.MIN_ASPECT_RATIO,
        VideoAspectRatioCalculator.MAX_ASPECT_RATIO
    )

    val showAfDebug = playerState.isActive &&
        playerState.activeFormat.stereoLayout != StereoLayout.MONO &&
        cinemaState.vrAutofocusConfig.debugOverlayEnabled

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Transparent),
        contentAlignment = Alignment.Center
    ) {
        if (showAfDebug) {
            VrAutofocusDebugHudCapsule(
                snapshot = cinemaState.vrStereoRuntimeSnapshot,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 18.dp)
            )
        }

        if (!showLibass && activeCues.isEmpty()) return@BoxWithConstraints

        // 2D/曲面影院模式：严格按影片真实画幅比例精确居中计算帧框，使 libass / 位图 / 文本字幕 1:1 贴合银幕边缘且零拉伸
        val outerAr = if (maxHeight > 0.dp) maxWidth / maxHeight else safeVideoAspect
        val frameWidth = if (!isScreenMatched2D || safeVideoAspect >= outerAr) {
            maxWidth
        } else {
            maxHeight * safeVideoAspect
        }
        val frameHeight = if (!isScreenMatched2D || safeVideoAspect < outerAr) {
            maxHeight
        } else {
            maxWidth / safeVideoAspect
        }

        val bitmapCues = remember(activeCues) {
            activeCues.filter { it.isBitmap }.sortedBy { it.layer }
        }
        val textCues = remember(activeCues) {
            activeCues.filterNot { it.isBitmap }
        }

        Box(
            modifier = Modifier
                .size(width = frameWidth, height = frameHeight)
                .background(Color.Transparent)
        ) {
            // 原生 libass 实时特效渲染层（1080p 画布封顶 + 后台线程渲染 + MKV 内嵌字体 + 完整 \p1/\blur/\move/\t/多层叠绘）
            if (showLibass) {
                val activeHandler = assHandler!!
                val libassFontScale = (cinemaState.subtitleFontSizeSp / CinemaUiState.DEFAULT_SUBTITLE_FONT_SP)
                    .coerceIn(0.65f, 1.75f)
                val selectedSubtitleTrackId = remember(playerState.subtitleTracks) {
                    playerState.subtitleTracks.firstOrNull { it.isSelected }?.id
                }
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        SpatialLibassSubtitleView(ctx, activeHandler).apply {
                            setFontScale(libassFontScale)
                            onSelectedTrackChanged(selectedSubtitleTrackId)
                        }
                    },
                    update = { view ->
                        view.setFontScale(libassFontScale)
                        view.onSelectedTrackChanged(selectedSubtitleTrackId)
                    }
                )
            }

            // 位图字幕（PGS / .sup / VobSub / DVB）：直接绘制在精确 1:1 影片画幅帧框上（无文本内边距偏移）
            if (bitmapCues.isNotEmpty()) {
                BitmapSubtitleLayer(
                    bitmapCues = bitmapCues,
                    isScreenMatched2D = isScreenMatched2D,
                    subtitleVerticalOffsetDeg = cinemaState.subtitleVerticalOffsetDeg
                )
            }

            if (textCues.isNotEmpty()) {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Transparent)
                        .padding(horizontal = 22.dp, vertical = 14.dp)
                ) {
                    val bgAlpha = cinemaState.subtitleBgAlpha.coerceIn(0f, 0.95f)
                    val baseFontSp = cinemaState.subtitleFontSizeSp
                    val innerMaxWidth = maxWidth
                    val density = LocalDensity.current
                    val maxWidthPx = with(density) { innerMaxWidth.toPx() }
                    val maxHeightPx = with(density) { maxHeight.toPx() }

                    // 2D 银幕对齐模式下，用户设置的「字幕高度偏移」仅温和调节底部标准对白（\an1..\an3）的底边距，
                    // 绝不把顶部/四角注释与 \pos(x,y) 拖离银幕边缘！
                    val bottomDialogueExtraPaddingDp = if (isScreenMatched2D) {
                        val norm = ((cinemaState.subtitleVerticalOffsetDeg - CinemaUiState.MIN_SUBTITLE_PITCH_OFFSET_DEG) /
                            (CinemaUiState.MAX_SUBTITLE_PITCH_OFFSET_DEG - CinemaUiState.MIN_SUBTITLE_PITCH_OFFSET_DEG))
                            .coerceIn(0f, 1f)
                        // 默认 -7.5° -> norm ≈ 0.425 -> 约占画高 5% 底部留白；上调最高可抬升至约 22%
                        val frac = (norm * 0.22f - 0.04f).coerceIn(0f, 0.24f)
                        maxHeight * frac
                    } else {
                        0.dp
                    }

                    val positionedCues = remember(textCues) {
                        textCues
                            .filter { it.posXFraction != null && it.posYFraction != null }
                            .sortedBy { it.layer }
                    }
                    val zonedCues = remember(textCues) {
                        textCues.filter { it.posXFraction == null || it.posYFraction == null }
                    }
                    val byAlignment = remember(zonedCues) {
                        zonedCues.groupBy { it.alignment.coerceIn(1, 9) }
                    }
                    val positionedBgAlpha = (bgAlpha * 0.55f).coerceIn(0f, 0.7f)
                    val explicitBoxColors = remember(textCues) {
                        textCues.mapNotNull { it.boxBackgroundArgb }.distinct()
                    }

                    val explicitBoxCounts = remember(textCues) {
                        val counts = HashMap<Int, Int>()
                        for (cue in textCues) {
                            val argb = cue.boxBackgroundArgb ?: continue
                            counts[argb] = counts.getOrDefault(argb, 0) + 1
                        }
                        counts
                    }

                    // =========================================================================
                    // 三层同层融合绘制管线（彻底解决 ASS 逐字/逐区特效字幕背景相互重叠并遮盖旧字的问题）：
                    // Layer 1（最底层）：仅在多块可能重叠且半透明（alpha < 1f）时启用 Offscreen 离屏融合，
                    //   单区/单条字幕使用 ModulateAlpha 免去全画幅 FBO 分配，视觉 100% 一致且零重影暗缝！
                    // Layer 2（中间层）：统一绘制全部字幕高对比度外描边，相邻字描边不再切咬前字字心。
                    // Layer 3（最顶层）：统一绘制全部真彩色主字形，所有文字永远清晰无遮挡。
                    // =========================================================================

                    // Layer 1A：9 宫格标准区域默认半透底衬（单区无重叠走 ModulateAlpha 免全屏 FBO，多区半透走 Offscreen 融合）
                    if (bgAlpha > 0.01f && byAlignment.isNotEmpty()) {
                        val zonedBgStrategy = when {
                            bgAlpha >= 0.999f -> CompositingStrategy.Auto
                            byAlignment.size > 1 -> CompositingStrategy.Offscreen
                            else -> CompositingStrategy.ModulateAlpha
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    alpha = bgAlpha
                                    compositingStrategy = zonedBgStrategy
                                }
                        ) {
                            ZonedSubtitleLayer(
                                byAlignment = byAlignment,
                                maxWidth = innerMaxWidth,
                                bottomDialogueExtraPaddingDp = bottomDialogueExtraPaddingDp,
                                baseFontSp = baseFontSp,
                                renderPass = SubtitleRenderPass.BACKGROUND_DEFAULT,
                                targetExplicitBoxArgb = null
                            )
                        }
                    }

                    // Layer 1B：精确 \pos(x,y) 定位/逐字字幕默认底衬（多条定位字幕在单张离屏层内 100% 实色合并后再统一半透，单条直出免 FBO）
                    if (positionedBgAlpha > 0.01f && positionedCues.isNotEmpty()) {
                        val posBgStrategy = when {
                            positionedBgAlpha >= 0.999f -> CompositingStrategy.Auto
                            positionedCues.size > 1 -> CompositingStrategy.Offscreen
                            else -> CompositingStrategy.ModulateAlpha
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    alpha = positionedBgAlpha
                                    compositingStrategy = posBgStrategy
                                }
                        ) {
                            PositionedSubtitleLayer(
                                positionedCues = positionedCues,
                                maxWidth = innerMaxWidth,
                                maxWidthPx = maxWidthPx,
                                maxHeightPx = maxHeightPx,
                                baseFontSp = baseFontSp,
                                renderPass = SubtitleRenderPass.BACKGROUND_DEFAULT,
                                targetExplicitBoxArgb = null
                            )
                        }
                    }

                    // Layer 1C：ASS 显式 BorderStyle=3 底盒（多块同色半透才走 Offscreen 融合，单块或不透明免 FBO）
                    for (explicitArgb in explicitBoxColors) {
                        val boxAlpha = ((explicitArgb ushr 24) and 0xFF) / 255f
                        if (boxAlpha <= 0.01f) continue
                        val matchCount = explicitBoxCounts[explicitArgb] ?: 0
                        val explicitBgStrategy = when {
                            boxAlpha >= 0.999f -> CompositingStrategy.Auto
                            matchCount > 1 -> CompositingStrategy.Offscreen
                            else -> CompositingStrategy.ModulateAlpha
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    alpha = boxAlpha
                                    compositingStrategy = explicitBgStrategy
                                }
                        ) {
                            if (byAlignment.isNotEmpty()) {
                                ZonedSubtitleLayer(
                                    byAlignment = byAlignment,
                                    maxWidth = innerMaxWidth,
                                    bottomDialogueExtraPaddingDp = bottomDialogueExtraPaddingDp,
                                    baseFontSp = baseFontSp,
                                    renderPass = SubtitleRenderPass.BACKGROUND_EXPLICIT,
                                    targetExplicitBoxArgb = explicitArgb
                                )
                            }
                            if (positionedCues.isNotEmpty()) {
                                PositionedSubtitleLayer(
                                    positionedCues = positionedCues,
                                    maxWidth = innerMaxWidth,
                                    maxWidthPx = maxWidthPx,
                                    maxHeightPx = maxHeightPx,
                                    baseFontSp = baseFontSp,
                                    renderPass = SubtitleRenderPass.BACKGROUND_EXPLICIT,
                                    targetExplicitBoxArgb = explicitArgb
                                )
                            }
                        }
                    }

                    // Layer 2：统一绘制全部字幕的外描边层（严格高于全部背景层，且不遮挡其他字的主字形）
                    if (byAlignment.isNotEmpty()) {
                        ZonedSubtitleLayer(
                            byAlignment = byAlignment,
                            maxWidth = innerMaxWidth,
                            bottomDialogueExtraPaddingDp = bottomDialogueExtraPaddingDp,
                            baseFontSp = baseFontSp,
                            renderPass = SubtitleRenderPass.TEXT_STROKE,
                            targetExplicitBoxArgb = null
                        )
                    }
                    if (positionedCues.isNotEmpty()) {
                        PositionedSubtitleLayer(
                            positionedCues = positionedCues,
                            maxWidth = innerMaxWidth,
                            maxWidthPx = maxWidthPx,
                            maxHeightPx = maxHeightPx,
                            baseFontSp = baseFontSp,
                            renderPass = SubtitleRenderPass.TEXT_STROKE,
                            targetExplicitBoxArgb = null
                        )
                    }

                    // Layer 3：最顶层统一绘制全部字幕主字形（确保逐字动画、卡拉 OK 与多行对白全部清晰可读）
                    if (byAlignment.isNotEmpty()) {
                        ZonedSubtitleLayer(
                            byAlignment = byAlignment,
                            maxWidth = innerMaxWidth,
                            bottomDialogueExtraPaddingDp = bottomDialogueExtraPaddingDp,
                            baseFontSp = baseFontSp,
                            renderPass = SubtitleRenderPass.TEXT_FILL,
                            targetExplicitBoxArgb = null
                        )
                    }
                    if (positionedCues.isNotEmpty()) {
                        PositionedSubtitleLayer(
                            positionedCues = positionedCues,
                            maxWidth = innerMaxWidth,
                            maxWidthPx = maxWidthPx,
                            maxHeightPx = maxHeightPx,
                            baseFontSp = baseFontSp,
                            renderPass = SubtitleRenderPass.TEXT_FILL,
                            targetExplicitBoxArgb = null
                        )
                    }
                }
            }
        }
    }
}

/**
 * 位图字幕高精度渲染层（PGS / `.sup` / VobSub / DVB）：
 * - 按原视频画幅 1:1 映射归一化矩形，采用 `FilterQuality.High` 高质量缩放插值防锯齿；
 * - 默认高度偏移（`-7.5°`）下严格保持蓝光/DVD 原始坐标；若用户主动调节了「字幕高度偏移」，
 *   仅对底部区域位图字幕施加温和上下微调，绝不移动顶部注释或特效标牌。
 */
@Composable
private fun BitmapSubtitleLayer(
    bitmapCues: List<StyledSubtitleCue>,
    isScreenMatched2D: Boolean,
    subtitleVerticalOffsetDeg: Float
) {
    val prepared = remember(bitmapCues) {
        bitmapCues.mapNotNull { cue ->
            val data = cue.bitmapCue ?: return@mapNotNull null
            val bmp = data.bitmap
            if (bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0) return@mapNotNull null
            data to bmp.asImageBitmap()
        }
    }
    if (prepared.isEmpty()) return

    val relativePitchDelta = if (isScreenMatched2D) {
        (subtitleVerticalOffsetDeg - CinemaUiState.DEFAULT_SUBTITLE_PITCH_OFFSET_DEG)
            .coerceIn(-12f, 12f)
    } else {
        0f
    }

    Canvas(modifier = Modifier.fillMaxSize()) {
        val canvasW = size.width
        val canvasH = size.height
        if (canvasW <= 1f || canvasH <= 1f) return@Canvas

        for ((data, imageBitmap) in prepared) {
            val bmpW = imageBitmap.width.coerceAtLeast(1)
            val bmpH = imageBitmap.height.coerceAtLeast(1)
            val dstW = (data.widthFraction * canvasW).roundToInt().coerceIn(1, canvasW.roundToInt())
            val dstH = if (data.heightFraction != null) {
                (data.heightFraction * canvasH).roundToInt().coerceIn(1, canvasH.roundToInt())
            } else {
                (dstW.toFloat() * (bmpH.toFloat() / bmpW.toFloat()))
                    .roundToInt()
                    .coerceIn(1, canvasH.roundToInt())
            }

            val maxX = (canvasW.roundToInt() - dstW).coerceAtLeast(0)
            val maxY = (canvasH.roundToInt() - dstH).coerceAtLeast(0)
            val dstX = (data.leftFraction * canvasW).roundToInt().coerceIn(0, maxX)

            val estBottomFrac = data.topFraction + (dstH.toFloat() / canvasH)
            val verticalNudgePx = if (isScreenMatched2D && estBottomFrac >= 0.62f) {
                // 倾角上调（正差值）→ 字幕向上抬升（负 Y 偏移）；默认倾角差值为 0 保持原生蓝光位置
                (-relativePitchDelta * 0.008f * canvasH).roundToInt()
            } else {
                0
            }
            val dstY = ((data.topFraction * canvasH).roundToInt() + verticalNudgePx).coerceIn(0, maxY)

            drawImage(
                image = imageBitmap,
                dstOffset = IntOffset(dstX, dstY),
                dstSize = IntSize(dstW, dstH),
                filterQuality = FilterQuality.High
            )
        }
    }
}

private enum class SubtitleRenderPass {
    BACKGROUND_DEFAULT,
    BACKGROUND_EXPLICIT,
    TEXT_STROKE,
    TEXT_FILL
}

@Composable
private fun BoxScope.ZonedSubtitleLayer(
    byAlignment: Map<Int, List<StyledSubtitleCue>>,
    maxWidth: Dp,
    bottomDialogueExtraPaddingDp: Dp,
    baseFontSp: Float,
    renderPass: SubtitleRenderPass,
    targetExplicitBoxArgb: Int?
) {
    for ((alignNum, cuesInZone) in byAlignment) {
        val boxAlign = numpadToBoxAlignment(alignNum)
        val horizontalAlign = numpadToHorizontalAlignment(alignNum)
        val textAlign = numpadToTextAlign(alignNum)
        // 底部区域（1/2/3）最新或高层字幕往上叠放，顶部区域（7/8/9）往下叠放
        val orderedCues = if (alignNum in 1..3) cuesInZone.asReversed() else cuesInZone
        val zonePadding = if (alignNum in 1..3 && bottomDialogueExtraPaddingDp > 0.dp) {
            Modifier.padding(bottom = bottomDialogueExtraPaddingDp)
        } else {
            Modifier
        }

        Column(
            modifier = Modifier
                .align(boxAlign)
                .then(zonePadding)
                .widthIn(max = maxWidth * 0.94f),
            horizontalAlignment = horizontalAlign,
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            orderedCues.forEach { cue ->
                StyledSubtitleCuePassItem(
                    cue = cue,
                    baseFontSp = baseFontSp,
                    textAlign = textAlign,
                    isPositionedSign = false,
                    renderPass = renderPass,
                    targetExplicitBoxArgb = targetExplicitBoxArgb
                )
            }
        }
    }
}

@Composable
private fun PositionedSubtitleLayer(
    positionedCues: List<StyledSubtitleCue>,
    maxWidth: Dp,
    maxWidthPx: Float,
    maxHeightPx: Float,
    baseFontSp: Float,
    renderPass: SubtitleRenderPass,
    targetExplicitBoxArgb: Int?
) {
    positionedCues.forEach { cue ->
        val fx = cue.posXFraction ?: return@forEach
        val fy = cue.posYFraction ?: return@forEach
        val textAlign = numpadToTextAlign(cue.alignment)

        Box(
            modifier = Modifier
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints)
                    val anchorOffsetX = when (cue.alignment) {
                        1, 4, 7 -> 0f
                        3, 6, 9 -> placeable.width.toFloat()
                        else -> placeable.width / 2f
                    }
                    val anchorOffsetY = when (cue.alignment) {
                        7, 8, 9 -> 0f
                        4, 5, 6 -> placeable.height / 2f
                        else -> placeable.height.toFloat()
                    }
                    val targetX = ((fx * maxWidthPx) - anchorOffsetX)
                        .coerceIn(0f, (maxWidthPx - placeable.width).coerceAtLeast(0f))
                        .roundToInt()
                    val targetY = ((fy * maxHeightPx) - anchorOffsetY)
                        .coerceIn(0f, (maxHeightPx - placeable.height).coerceAtLeast(0f))
                        .roundToInt()
                    layout(placeable.width, placeable.height) {
                        placeable.place(targetX, targetY)
                    }
                }
                .widthIn(max = maxWidth * 0.90f)
        ) {
            StyledSubtitleCuePassItem(
                cue = cue,
                baseFontSp = baseFontSp,
                textAlign = textAlign,
                isPositionedSign = true,
                renderPass = renderPass,
                targetExplicitBoxArgb = targetExplicitBoxArgb
            )
        }
    }
}

@Composable
private fun StyledSubtitleCuePassItem(
    cue: StyledSubtitleCue,
    baseFontSp: Float,
    textAlign: TextAlign,
    isPositionedSign: Boolean,
    renderPass: SubtitleRenderPass,
    targetExplicitBoxArgb: Int?
) {
    val hasExplicitBox = cue.boxBackgroundArgb != null
    val hasBrightOpaqueBox = hasExplicitBox &&
        SubtitleReadabilityHelper.isBrightOpaqueBackground(cue.boxBackgroundArgb!!)
    // 对逐字/单字定位特效字幕收紧胶囊内边距，使相邻单字背板平滑拼接成一条紧凑丝滑底带而非臃肿方框
    val isCompactPerCharSign = isPositionedSign && cue.plainText.trim().length <= 2
    val horizontalPad = when {
        isCompactPerCharSign -> 7.dp
        isPositionedSign -> 11.dp
        else -> 18.dp
    }
    val verticalPad = when {
        isCompactPerCharSign -> 3.5.dp
        isPositionedSign -> 5.dp
        else -> 7.dp
    }
    val cornerRadiusDp = when {
        isCompactPerCharSign -> 8.dp
        isPositionedSign -> 10.dp
        else -> 13.dp
    }
    val baseLineHeight = (baseFontSp * 1.34f).sp

    val drawSolidBackdropColor: Color? = when (renderPass) {
        SubtitleRenderPass.BACKGROUND_DEFAULT -> if (!hasExplicitBox) Color(0xFF08090B) else null
        SubtitleRenderPass.BACKGROUND_EXPLICIT -> {
            if (hasExplicitBox && cue.boxBackgroundArgb == targetExplicitBoxArgb) {
                Color((cue.boxBackgroundArgb!! and 0x00FFFFFF) or (0xFF shl 24))
            } else {
                null
            }
        }
        SubtitleRenderPass.TEXT_STROKE,
        SubtitleRenderPass.TEXT_FILL -> null
    }
    val isBackgroundPass = renderPass == SubtitleRenderPass.BACKGROUND_DEFAULT ||
        renderPass == SubtitleRenderPass.BACKGROUND_EXPLICIT

    Box(
        modifier = Modifier
            .drawWithContent {
                if (isBackgroundPass) {
                    if (drawSolidBackdropColor != null) {
                        val r = cornerRadiusDp.toPx()
                        drawRoundRect(
                            color = drawSolidBackdropColor,
                            cornerRadius = CornerRadius(r, r)
                        )
                    }
                    // 背景层跳过 drawContent()：仅复用文本完全一致的布局测量尺寸，零文字绘制开销
                } else {
                    drawContent()
                }
            }
            .padding(horizontal = horizontalPad, vertical = verticalPad)
    ) {
        when (renderPass) {
            SubtitleRenderPass.TEXT_STROKE -> {
                val strokeAnnotated = remember(cue.spans, baseFontSp, hasBrightOpaqueBox) {
                    buildSubtitleAnnotatedString(
                        spans = cue.spans,
                        baseFontSp = baseFontSp,
                        hasBrightOpaqueBox = hasBrightOpaqueBox,
                        isStrokePass = true
                    )
                }
                Text(
                    text = strokeAnnotated,
                    textAlign = textAlign,
                    style = TextStyle(
                        color = Color(0xEB000000),
                        fontSize = baseFontSp.sp,
                        lineHeight = baseLineHeight,
                        fontWeight = FontWeight.Medium,
                        drawStyle = Stroke(width = (baseFontSp * 0.14f).coerceIn(2.4f, 5.5f))
                    )
                )
            }

            SubtitleRenderPass.BACKGROUND_DEFAULT,
            SubtitleRenderPass.BACKGROUND_EXPLICIT,
            SubtitleRenderPass.TEXT_FILL -> {
                val mainAnnotated = remember(cue.spans, baseFontSp, hasBrightOpaqueBox) {
                    buildSubtitleAnnotatedString(
                        spans = cue.spans,
                        baseFontSp = baseFontSp,
                        hasBrightOpaqueBox = hasBrightOpaqueBox,
                        isStrokePass = false
                    )
                }
                if (isBackgroundPass) {
                    // 占位测量用（drawWithContent 已跳过绘制），保证与文字层 100% 像素对齐
                    Text(
                        text = mainAnnotated,
                        textAlign = textAlign,
                        style = TextStyle(
                            color = Color.Transparent,
                            fontSize = baseFontSp.sp,
                            lineHeight = baseLineHeight,
                            fontWeight = FontWeight.Medium
                        )
                    )
                } else {
                    // Layer 2 已在字形正下方绘制高对比度外描边，此处跳过逐字高斯模糊 Shadow 节省 GPU 填充开销
                    Text(
                        text = mainAnnotated,
                        textAlign = textAlign,
                        style = TextStyle(
                            color = SpatialPalette.TextPrimary,
                            fontSize = baseFontSp.sp,
                            lineHeight = baseLineHeight,
                            fontWeight = FontWeight.Medium
                        )
                    )
                }
            }
        }
    }
}

private fun buildSubtitleAnnotatedString(
    spans: List<StyledSubtitleSpan>,
    baseFontSp: Float,
    hasBrightOpaqueBox: Boolean,
    isStrokePass: Boolean
): AnnotatedString = buildAnnotatedString {
    for (span in spans) {
        val textDecoration = when {
            span.underline && span.strikethrough -> TextDecoration.combine(
                listOf(TextDecoration.Underline, TextDecoration.LineThrough)
            )
            span.underline -> TextDecoration.Underline
            span.strikethrough -> TextDecoration.LineThrough
            else -> TextDecoration.None
        }
        val colors = SubtitleReadabilityHelper.resolveReadableColors(
            primaryColorArgb = span.primaryColorArgb,
            outlineColorArgb = span.outlineColorArgb,
            hasBrightOpaqueBox = hasBrightOpaqueBox
        )
        val resolvedColor = if (isStrokePass) Color(colors.strokeArgb) else Color(colors.fillArgb)
        val scaledSp = (baseFontSp * span.fontScale).coerceIn(13f, 56f)

        pushStyle(
            SpanStyle(
                color = resolvedColor,
                fontSize = scaledSp.sp,
                fontWeight = if (span.bold) FontWeight.Bold else FontWeight.Medium,
                fontStyle = if (span.italic) FontStyle.Italic else FontStyle.Normal,
                textDecoration = textDecoration
            )
        )
        append(span.text)
        pop()
    }
}

internal data class ResolvedSubtitleColors(
    val fillArgb: Int,
    val strokeArgb: Int
)

/**
 * 字幕暗色/深灰可读性保护引擎（纯 Kotlin，便于 JVM 单元测试）：
 * - 拦截意外解析出的深灰、纯黑或低透明前景字幕（常见于 ASS 淡入动画、无白底盒的深色字、
 *   以及部分封装自带 `ForegroundColorSpan(#222222 / #000000)` 的 SRT/VTT/TTML 字幕）；
 * - 若字幕自带明亮不透明底盒（`BorderStyle = 3` 浅色盒）或明确亮色外描边，则尊重原设计；
 * - 否则将深灰/纯黑无彩度文字自动提升为清晰影院亮白（`#F4F7FC`），将暗色有彩度文字在保留色相前提下提亮至清晰可读亮度。
 */
internal object SubtitleReadabilityHelper {
    private const val DEFAULT_READABLE_WHITE_ARGB: Int = 0xFFF4F7FC.toInt()
    private const val DEFAULT_DARK_STROKE_ARGB: Int = 0xEB000000.toInt()
    private const val MIN_READABLE_LUMA = 0.42f
    private const val TARGET_RESCUED_COLOR_LUMA = 0.68f

    fun relativeLuminance(argb: Int): Float {
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        return 0.2126f * r + 0.7152f * g + 0.0722f * b
    }

    fun isBrightOpaqueBackground(argb: Int): Boolean {
        val alpha = ((argb ushr 24) and 0xFF) / 255f
        return alpha >= 0.65f && relativeLuminance(argb) >= 0.60f
    }

    fun resolveReadableColors(
        primaryColorArgb: Int?,
        outlineColorArgb: Int?,
        hasBrightOpaqueBox: Boolean
    ): ResolvedSubtitleColors {
        val rawFill = primaryColorArgb ?: DEFAULT_READABLE_WHITE_ARGB
        val rawAlpha = (rawFill ushr 24) and 0xFF
        val safeAlpha = if (rawAlpha < 0xD8) 0xF5 else rawAlpha
        val normalizedFill = (safeAlpha shl 24) or (rawFill and 0x00FFFFFF)

        if (hasBrightOpaqueBox) {
            val luma = relativeLuminance(normalizedFill)
            val stroke = if (luma < 0.45f) 0x55FFFFFF else DEFAULT_DARK_STROKE_ARGB
            return ResolvedSubtitleColors(fillArgb = normalizedFill, strokeArgb = stroke)
        }

        val luma = relativeLuminance(normalizedFill)
        if (luma >= MIN_READABLE_LUMA) {
            return ResolvedSubtitleColors(
                fillArgb = normalizedFill,
                strokeArgb = DEFAULT_DARK_STROKE_ARGB
            )
        }

        // 若 ASS 明确指定了高亮度外描边（典型“黑字白边”样式），保留清晰亮描边并微提字心防糊
        if (outlineColorArgb != null) {
            val outAlpha = (outlineColorArgb ushr 24) and 0xFF
            if (outAlpha >= 0x99 && relativeLuminance(outlineColorArgb) >= 0.68f) {
                val liftedStroke = (0xF2 shl 24) or (outlineColorArgb and 0x00FFFFFF)
                return ResolvedSubtitleColors(
                    fillArgb = normalizedFill,
                    strokeArgb = liftedStroke
                )
            }
        }

        // 无亮底盒也无亮描边的深灰/黑色字：自动救护为清晰可读亮色
        val r = (normalizedFill ushr 16) and 0xFF
        val g = (normalizedFill ushr 8) and 0xFF
        val b = normalizedFill and 0xFF
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val saturation = if (maxC == 0) 0f else (maxC - minC).toFloat() / maxC.toFloat()

        // 近无彩度（纯黑/深灰/铅灰）直接救护为高清晰影院亮白
        if (maxC < 48 || saturation < 0.22f) {
            return ResolvedSubtitleColors(
                fillArgb = (safeAlpha shl 24) or (DEFAULT_READABLE_WHITE_ARGB and 0x00FFFFFF),
                strokeArgb = DEFAULT_DARK_STROKE_ARGB
            )
        }

        // 暗彩色字（如深蓝/暗红/暗紫）：按比例柔和混白提亮，既保原色相又彻底清晰
        val blendToWhite = ((TARGET_RESCUED_COLOR_LUMA - luma) / (1f - luma)).coerceIn(0.35f, 0.78f)
        val nr = (r + (255 - r) * blendToWhite).roundToInt().coerceIn(0, 255)
        val ng = (g + (255 - g) * blendToWhite).roundToInt().coerceIn(0, 255)
        val nb = (b + (255 - b) * blendToWhite).roundToInt().coerceIn(0, 255)
        return ResolvedSubtitleColors(
            fillArgb = (safeAlpha shl 24) or (nr shl 16) or (ng shl 8) or nb,
            strokeArgb = DEFAULT_DARK_STROKE_ARGB
        )
    }
}

private fun numpadToBoxAlignment(alignment: Int): Alignment = when (alignment) {
    1 -> Alignment.BottomStart
    2 -> Alignment.BottomCenter
    3 -> Alignment.BottomEnd
    4 -> Alignment.CenterStart
    5 -> Alignment.Center
    6 -> Alignment.CenterEnd
    7 -> Alignment.TopStart
    8 -> Alignment.TopCenter
    9 -> Alignment.TopEnd
    else -> Alignment.BottomCenter
}

private fun numpadToHorizontalAlignment(alignment: Int): Alignment.Horizontal = when (alignment) {
    1, 4, 7 -> Alignment.Start
    3, 6, 9 -> Alignment.End
    else -> Alignment.CenterHorizontally
}

private fun numpadToTextAlign(alignment: Int): TextAlign = when (alignment) {
    1, 4, 7 -> TextAlign.Start
    3, 6, 9 -> TextAlign.End
    else -> TextAlign.Center
}

/**
 * 视野顶部悬浮近距自动对焦实时调试遥测胶囊（渲染于独立字幕层，不拦截射线，隐藏播控栏后仍常驻可见）：
 * - 行 1：语义状态圆点 + `自动对焦 · 状态` + 醒目当前减压度数；
 * - 行 2：视差 / 估算距离 / 多块命中数与区域 / 置信度（等宽数字防跳动）。
 */
@Composable
private fun VrAutofocusDebugHudCapsule(
    snapshot: VrStereoRuntimeSnapshot,
    modifier: Modifier = Modifier
) {
    val statusDotColor = when {
        snapshot.isReliefActive -> Color(0xFF38E8FF)
        snapshot.statusReason.startsWith("待命") -> SpatialPalette.SuccessMint
        snapshot.statusReason.contains("保持") ||
            snapshot.statusReason.contains("回落") ||
            snapshot.statusReason.contains("弱") -> SpatialPalette.WarningAmber
        else -> SpatialPalette.TextMuted
    }
    val reliefColor = if (snapshot.isReliefActive) Color(0xFF38E8FF) else SpatialPalette.TextPrimary
    val rawDeg = snapshot.rawDisparityDeg?.let(::formatOverlaySignedDeg) ?: "--"
    val distText = snapshot.estimatedDistanceMeters
        ?.takeIf { it.isFinite() && it in 0.05f..25f }
        ?.let { String.format(Locale.US, "%.2fm", it) }
        ?: "--"
    val zonePart = snapshot.activeZone.takeIf { it.isNotBlank() }?.let { "·$it" }.orEmpty()
    val confPct = (snapshot.confidence.coerceIn(0f, 1f) * 100f).roundToInt()

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = Color(0xCC0D111A),
        border = BorderStroke(0.9.dp, SpatialPalette.GlassRimBrush)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(statusDotColor)
                )
                Text(
                    text = "自动对焦 · ${snapshot.statusReason}",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = SpatialPalette.TextPrimary,
                    maxLines = 1
                )
                Text(
                    text = "·",
                    fontSize = 13.sp,
                    color = SpatialPalette.TextMuted
                )
                Text(
                    text = "减压 ${formatOverlaySignedDeg(snapshot.autofocusOffsetDeg)}",
                    style = tabularNumberStyle(MaterialTheme.typography.labelLarge),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = reliefColor,
                    maxLines = 1
                )
            }
            Text(
                text = "视差 $rawDeg · 距 $distText · 命中 ${snapshot.matchedPatchCount}/${snapshot.totalPatchCount}区$zonePart · 置信 ${confPct}%",
                style = tabularNumberStyle(MaterialTheme.typography.labelSmall),
                fontSize = 12.sp,
                color = SpatialPalette.TextSecondary,
                maxLines = 1
            )
        }
    }
}

private fun formatOverlaySignedDeg(deg: Float): String {
    val safe = if (deg.isFinite()) deg else 0f
    val snapped = if (abs(safe) < 0.045f) 0f else safe
    return if (snapped == 0f) "0.0°" else String.format(Locale.US, "%+.1f°", snapped)
}
