package com.spatialmedia.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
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

    var containerSizePx by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Transparent)
            .onSizeChanged { newSize ->
                if (newSize != containerSizePx) {
                    containerSizePx = newSize
                }
            },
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

        if ((!showLibass && activeCues.isEmpty()) ||
            containerSizePx.width <= 0 ||
            containerSizePx.height <= 0
        ) {
            return@Box
        }

        // 2D/曲面影院模式：严格按影片真实画幅比例精确居中计算帧框，使 libass / 位图 / 文本字幕 1:1 贴合银幕边缘且零拉伸
        val maxWidth = with(density) { containerSizePx.width.toDp() }
        val maxHeight = with(density) { containerSizePx.height.toDp() }
        val outerAr = containerSizePx.width.toFloat() / containerSizePx.height.toFloat()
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
                val innerMaxWidth = (frameWidth - 44.dp).coerceAtLeast(0.dp)
                val innerMaxHeight = (frameHeight - 28.dp).coerceAtLeast(0.dp)
                if (innerMaxWidth > 0.dp && innerMaxHeight > 0.dp) {
                    TextSubtitleContentLayer(
                        textCues = textCues,
                        innerMaxWidth = innerMaxWidth,
                        innerMaxHeight = innerMaxHeight,
                        isScreenMatched2D = isScreenMatched2D,
                        subtitleBgAlpha = cinemaState.subtitleBgAlpha,
                        subtitleFontSizeSp = cinemaState.subtitleFontSizeSp,
                        subtitleVerticalOffsetDeg = cinemaState.subtitleVerticalOffsetDeg
                    )
                }
            }
        }
    }
}

/**
 * 文本字幕渲染层（零 `BoxWithConstraints` 嵌套 + `TextMeasurer` 单次排版测量驱动多层绘制）：
 * - 单区域常规文本字幕（SRT / WebVTT / TTML / 双语及单区 ASS）：每条字幕仅执行 1 次 `TextMeasurer.measure`，
 *   在单个绘制节点内依次完成底衬（默认半透或 `BorderStyle=3` 显式底盒）→ 阴影 → 圆角外描边 → 主字形填充；
 * - 多区域 / `\pos(x,y)` 定位特效字幕：复用同一批预测量结果，保留三层全局融合管线（背景离屏融合 → 全局描边 → 全局字心），
 *   彻底免除背景层重复 `Text` 布局与双重 `SubcomposeLayout` 开销。
 */
@Composable
private fun TextSubtitleContentLayer(
    textCues: List<StyledSubtitleCue>,
    innerMaxWidth: Dp,
    innerMaxHeight: Dp,
    isScreenMatched2D: Boolean,
    subtitleBgAlpha: Float,
    subtitleFontSizeSp: Float,
    subtitleVerticalOffsetDeg: Float
) {
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer(cacheSize = 32)
    val fontFamily = LocalTextStyle.current.fontFamily

    val bgAlpha = subtitleBgAlpha.coerceIn(0f, 0.95f)
    val baseFontSp = subtitleFontSizeSp
    val maxWidthPx = with(density) { innerMaxWidth.toPx() }
    val maxHeightPx = with(density) { innerMaxHeight.toPx() }

    // 2D 银幕对齐模式下，用户设置的「字幕高度偏移」仅温和调节底部标准对白（\an1..\an3）的底边距，
    // 绝不把顶部/四角注释与 \pos(x,y) 拖离银幕边缘！
    val bottomDialogueExtraPaddingDp = if (isScreenMatched2D) {
        val norm = ((subtitleVerticalOffsetDeg - CinemaUiState.MIN_SUBTITLE_PITCH_OFFSET_DEG) /
            (CinemaUiState.MAX_SUBTITLE_PITCH_OFFSET_DEG - CinemaUiState.MIN_SUBTITLE_PITCH_OFFSET_DEG))
            .coerceIn(0f, 1f)
        // 默认 -7.5° -> norm ≈ 0.425 -> 约占画高 5% 底部留白；上调最高可抬升至约 22%
        val frac = (norm * 0.22f - 0.04f).coerceIn(0f, 0.24f)
        innerMaxHeight * frac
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

    val preparedByAlignment = remember(byAlignment, baseFontSp, maxWidthPx, density, fontFamily, textMeasurer) {
        byAlignment.mapValues { (alignNum, cuesInZone) ->
            val textAlign = numpadToTextAlign(alignNum)
            // 底部区域（1/2/3）最新或高层字幕往上叠放，顶部区域（7/8/9）往下叠放
            val orderedCues = if (alignNum in 1..3) cuesInZone.asReversed() else cuesInZone
            orderedCues.map { cue ->
                prepareSubtitleCueLayout(
                    cue = cue,
                    textMeasurer = textMeasurer,
                    baseFontSp = baseFontSp,
                    fontFamily = fontFamily,
                    textAlign = textAlign,
                    isPositionedSign = false,
                    maxContainerWidthPx = maxWidthPx,
                    density = density
                )
            }
        }
    }
    val preparedPositioned = remember(positionedCues, baseFontSp, maxWidthPx, density, fontFamily, textMeasurer) {
        positionedCues.map { cue ->
            prepareSubtitleCueLayout(
                cue = cue,
                textMeasurer = textMeasurer,
                baseFontSp = baseFontSp,
                fontFamily = fontFamily,
                textAlign = numpadToTextAlign(cue.alignment),
                isPositionedSign = true,
                maxContainerWidthPx = maxWidthPx,
                density = density
            )
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent)
            .padding(horizontal = 22.dp, vertical = 14.dp)
    ) {
        // 单区域常规文本字幕快路径（99% 电影/剧集字幕：垂直排布无重叠，零离屏 FBO，单节点三层绘制）
        if (preparedPositioned.isEmpty() && preparedByAlignment.size == 1) {
            val (alignNum, preparedCues) = preparedByAlignment.entries.first()
            val boxAlign = numpadToBoxAlignment(alignNum)
            val horizontalAlign = numpadToHorizontalAlignment(alignNum)
            val zonePadding = if (alignNum in 1..3 && bottomDialogueExtraPaddingDp > 0.dp) {
                Modifier.padding(bottom = bottomDialogueExtraPaddingDp)
            } else {
                Modifier
            }
            Column(
                modifier = Modifier
                    .align(boxAlign)
                    .then(zonePadding),
                horizontalAlignment = horizontalAlign,
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                preparedCues.forEach { prepared ->
                    SinglePassSubtitleCueItem(
                        prepared = prepared,
                        defaultBgAlpha = bgAlpha
                    )
                }
            }
            return@Box
        }

        // =========================================================================
        // 多区域 / \pos(x,y) 特效字幕三层同层融合绘制管线（复用同一批预测量结果，零重复文本排版）：
        // Layer 1（最底层）：仅在多块可能重叠且半透明（alpha < 1f）时启用 Offscreen 离屏融合，
        //   单区/单条字幕使用 ModulateAlpha 免去全画幅 FBO 分配，视觉 100% 一致且零重影暗缝！
        // Layer 2（中间层）：统一绘制全部字幕阴影与高对比度圆角外描边，相邻字描边不再切咬前字字心。
        // Layer 3（最顶层）：统一绘制全部真彩色主字形，所有文字永远清晰无遮挡。
        // =========================================================================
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

        // Layer 1A：9 宫格标准区域默认半透底衬
        if (bgAlpha > 0.01f && preparedByAlignment.isNotEmpty()) {
            val zonedBgStrategy = when {
                bgAlpha >= 0.999f -> CompositingStrategy.Auto
                preparedByAlignment.size > 1 -> CompositingStrategy.Offscreen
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
                    preparedByAlignment = preparedByAlignment,
                    bottomDialogueExtraPaddingDp = bottomDialogueExtraPaddingDp,
                    renderPass = SubtitleRenderPass.BACKGROUND_DEFAULT,
                    targetExplicitBoxArgb = null
                )
            }
        }

        // Layer 1B：精确 \pos(x,y) 定位/逐字字幕默认底衬
        if (positionedBgAlpha > 0.01f && preparedPositioned.isNotEmpty()) {
            val posBgStrategy = when {
                positionedBgAlpha >= 0.999f -> CompositingStrategy.Auto
                preparedPositioned.size > 1 -> CompositingStrategy.Offscreen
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
                    preparedPositioned = preparedPositioned,
                    maxWidthPx = maxWidthPx,
                    maxHeightPx = maxHeightPx,
                    renderPass = SubtitleRenderPass.BACKGROUND_DEFAULT,
                    targetExplicitBoxArgb = null
                )
            }
        }

        // Layer 1C：ASS 显式 BorderStyle=3 底盒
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
                if (preparedByAlignment.isNotEmpty()) {
                    ZonedSubtitleLayer(
                        preparedByAlignment = preparedByAlignment,
                        bottomDialogueExtraPaddingDp = bottomDialogueExtraPaddingDp,
                        renderPass = SubtitleRenderPass.BACKGROUND_EXPLICIT,
                        targetExplicitBoxArgb = explicitArgb
                    )
                }
                if (preparedPositioned.isNotEmpty()) {
                    PositionedSubtitleLayer(
                        preparedPositioned = preparedPositioned,
                        maxWidthPx = maxWidthPx,
                        maxHeightPx = maxHeightPx,
                        renderPass = SubtitleRenderPass.BACKGROUND_EXPLICIT,
                        targetExplicitBoxArgb = explicitArgb
                    )
                }
            }
        }

        // Layer 2：统一绘制全部字幕阴影与外描边层（严格高于全部背景层，且不遮挡其他字的主字形）
        if (preparedByAlignment.isNotEmpty()) {
            ZonedSubtitleLayer(
                preparedByAlignment = preparedByAlignment,
                bottomDialogueExtraPaddingDp = bottomDialogueExtraPaddingDp,
                renderPass = SubtitleRenderPass.TEXT_STROKE,
                targetExplicitBoxArgb = null
            )
        }
        if (preparedPositioned.isNotEmpty()) {
            PositionedSubtitleLayer(
                preparedPositioned = preparedPositioned,
                maxWidthPx = maxWidthPx,
                maxHeightPx = maxHeightPx,
                renderPass = SubtitleRenderPass.TEXT_STROKE,
                targetExplicitBoxArgb = null
            )
        }

        // Layer 3：最顶层统一绘制全部字幕主字形（确保逐字动画、卡拉 OK 与多行对白全部清晰可读）
        if (preparedByAlignment.isNotEmpty()) {
            ZonedSubtitleLayer(
                preparedByAlignment = preparedByAlignment,
                bottomDialogueExtraPaddingDp = bottomDialogueExtraPaddingDp,
                renderPass = SubtitleRenderPass.TEXT_FILL,
                targetExplicitBoxArgb = null
            )
        }
        if (preparedPositioned.isNotEmpty()) {
            PositionedSubtitleLayer(
                preparedPositioned = preparedPositioned,
                maxWidthPx = maxWidthPx,
                maxHeightPx = maxHeightPx,
                renderPass = SubtitleRenderPass.TEXT_FILL,
                targetExplicitBoxArgb = null
            )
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

private enum class SubtitleAnnotatedColorMode {
    OMIT_COLOR,
    FILL_PER_SPAN,
    STROKE_PER_SPAN
}

private data class PreparedSubtitleCueLayout(
    val cue: StyledSubtitleCue,
    val fillLayout: TextLayoutResult,
    val strokeLayout: TextLayoutResult,
    val uniformFillColor: Color?,
    val uniformStrokeColor: Color?,
    val textTopLeft: Offset,
    val shadowTopLeft: Offset,
    val shadowColor: Color,
    val strokeStyle: Stroke,
    val cornerRadius: CornerRadius,
    val totalWidthPx: Int,
    val totalHeightPx: Int,
    val hasExplicitBox: Boolean
)

private val DEFAULT_SUBTITLE_BACKDROP_COLOR = Color(0xFF08090B)
private val DEFAULT_SUBTITLE_SHADOW_COLOR = Color(0x8C000000)
private val AfDebugCapsuleShape = RoundedCornerShape(18.dp)
private val AfDebugCapsuleBorder = BorderStroke(0.9.dp, SpatialPalette.GlassRimBrush)

private fun prepareSubtitleCueLayout(
    cue: StyledSubtitleCue,
    textMeasurer: TextMeasurer,
    baseFontSp: Float,
    fontFamily: FontFamily?,
    textAlign: TextAlign,
    isPositionedSign: Boolean,
    maxContainerWidthPx: Float,
    density: Density
): PreparedSubtitleCueLayout {
    val hasExplicitBox = cue.boxBackgroundArgb != null
    val hasBrightOpaqueBox = hasExplicitBox &&
        SubtitleReadabilityHelper.isBrightOpaqueBackground(cue.boxBackgroundArgb!!)
    // 对逐字/单字定位特效字幕收紧胶囊内边距，使相邻单字背板平滑拼接成一条紧凑丝滑底带而非臃肿方框
    val isCompactPerCharSign = isPositionedSign && cue.plainText.trim().length <= 2
    val horizontalPadDp = when {
        isCompactPerCharSign -> 7.dp
        isPositionedSign -> 11.dp
        else -> 18.dp
    }
    val verticalPadDp = when {
        isCompactPerCharSign -> 3.5.dp
        isPositionedSign -> 5.dp
        else -> 7.dp
    }
    val cornerRadiusDp = when {
        isCompactPerCharSign -> 8.dp
        isPositionedSign -> 10.dp
        else -> 13.dp
    }

    val strokeWidthPx = (baseFontSp * 0.14f).coerceIn(2.4f, 5.5f)
    val shadowOffsetX = (strokeWidthPx * 0.45f).coerceIn(1.2f, 2.5f)
    val shadowOffsetY = (strokeWidthPx * 0.55f).coerceIn(1.5f, 3.0f)
    val minSafePadX = strokeWidthPx * 0.5f + shadowOffsetX + 1f
    val minSafePadY = strokeWidthPx * 0.5f + shadowOffsetY + 1f

    val horizontalPadPx = max(with(density) { horizontalPadDp.toPx() }, minSafePadX)
    val verticalPadPx = max(with(density) { verticalPadDp.toPx() }, minSafePadY)
    val cornerRadiusPx = with(density) { cornerRadiusDp.toPx() }

    val maxWidthFraction = if (isPositionedSign) 0.90f else 0.94f
    val maxTextWidthPx = (maxContainerWidthPx * maxWidthFraction - horizontalPadPx * 2f)
        .roundToInt()
        .coerceAtLeast(1)
    val constraints = Constraints(
        minWidth = 0,
        maxWidth = maxTextWidthPx,
        minHeight = 0,
        maxHeight = Constraints.Infinity
    )
    val baseStyle = TextStyle(
        fontFamily = fontFamily,
        fontSize = baseFontSp.sp,
        lineHeight = (baseFontSp * 1.34f).sp,
        fontWeight = FontWeight.Medium,
        textAlign = textAlign
    )

    val resolvedColors = cue.spans.map { span ->
        SubtitleReadabilityHelper.resolveReadableColors(
            primaryColorArgb = span.primaryColorArgb,
            outlineColorArgb = span.outlineColorArgb,
            hasBrightOpaqueBox = hasBrightOpaqueBox
        )
    }
    val firstFillArgb = resolvedColors.firstOrNull()?.fillArgb ?: 0xFFF4F7FC.toInt()
    val firstStrokeArgb = resolvedColors.firstOrNull()?.strokeArgb ?: 0xEB000000.toInt()
    val isUniformFill = resolvedColors.all { it.fillArgb == firstFillArgb }
    val isUniformStroke = resolvedColors.all { it.strokeArgb == firstStrokeArgb }

    val fillLayout: TextLayoutResult
    val strokeLayout: TextLayoutResult
    val uniformFillColor: Color?
    val uniformStrokeColor: Color?

    if (isUniformFill && isUniformStroke) {
        // 单次测量快路径（覆盖常规 SRT/WebVTT/TTML/双语及同色 ASS）：
        // 省略 SpanStyle.color 避免生成 ForegroundColorSpan，仅测量一次即可驱动阴影 + 描边 + 填充三层绘制。
        val sharedAnnotated = buildSubtitleAnnotatedString(
            spans = cue.spans,
            resolvedColors = resolvedColors,
            baseFontSp = baseFontSp,
            colorMode = SubtitleAnnotatedColorMode.OMIT_COLOR
        )
        val measured = textMeasurer.measure(
            text = sharedAnnotated,
            style = baseStyle,
            overflow = TextOverflow.Visible,
            softWrap = true,
            maxLines = Int.MAX_VALUE,
            constraints = constraints
        )
        fillLayout = measured
        strokeLayout = measured
        uniformFillColor = Color(firstFillArgb)
        uniformStrokeColor = Color(firstStrokeArgb)
    } else {
        // 多色富样式 ASS 路径：主填充保留逐段前景颜色，描边与阴影共享无色或逐段描边测量，零背景层排版开销
        val fillAnnotated = buildSubtitleAnnotatedString(
            spans = cue.spans,
            resolvedColors = resolvedColors,
            baseFontSp = baseFontSp,
            colorMode = SubtitleAnnotatedColorMode.FILL_PER_SPAN
        )
        fillLayout = textMeasurer.measure(
            text = fillAnnotated,
            style = baseStyle,
            overflow = TextOverflow.Visible,
            softWrap = true,
            maxLines = Int.MAX_VALUE,
            constraints = constraints
        )
        uniformFillColor = null

        if (isUniformStroke) {
            val strokeAnnotated = buildSubtitleAnnotatedString(
                spans = cue.spans,
                resolvedColors = resolvedColors,
                baseFontSp = baseFontSp,
                colorMode = SubtitleAnnotatedColorMode.OMIT_COLOR
            )
            strokeLayout = textMeasurer.measure(
                text = strokeAnnotated,
                style = baseStyle,
                overflow = TextOverflow.Visible,
                softWrap = true,
                maxLines = Int.MAX_VALUE,
                constraints = constraints
            )
            uniformStrokeColor = Color(firstStrokeArgb)
        } else {
            val strokeAnnotated = buildSubtitleAnnotatedString(
                spans = cue.spans,
                resolvedColors = resolvedColors,
                baseFontSp = baseFontSp,
                colorMode = SubtitleAnnotatedColorMode.STROKE_PER_SPAN
            )
            strokeLayout = textMeasurer.measure(
                text = strokeAnnotated,
                style = baseStyle,
                overflow = TextOverflow.Visible,
                softWrap = true,
                maxLines = Int.MAX_VALUE,
                constraints = constraints
            )
            uniformStrokeColor = null
        }
    }

    val totalWidthPx = (fillLayout.size.width + horizontalPadPx * 2f).roundToInt().coerceAtLeast(1)
    val totalHeightPx = (fillLayout.size.height + verticalPadPx * 2f).roundToInt().coerceAtLeast(1)

    return PreparedSubtitleCueLayout(
        cue = cue,
        fillLayout = fillLayout,
        strokeLayout = strokeLayout,
        uniformFillColor = uniformFillColor,
        uniformStrokeColor = uniformStrokeColor,
        textTopLeft = Offset(horizontalPadPx, verticalPadPx),
        shadowTopLeft = Offset(horizontalPadPx + shadowOffsetX, verticalPadPx + shadowOffsetY),
        shadowColor = if (hasBrightOpaqueBox) Color.Transparent else DEFAULT_SUBTITLE_SHADOW_COLOR,
        strokeStyle = Stroke(width = strokeWidthPx, join = StrokeJoin.Round),
        cornerRadius = CornerRadius(cornerRadiusPx, cornerRadiusPx),
        totalWidthPx = totalWidthPx,
        totalHeightPx = totalHeightPx,
        hasExplicitBox = hasExplicitBox
    )
}

@Composable
private fun SinglePassSubtitleCueItem(
    prepared: PreparedSubtitleCueLayout,
    defaultBgAlpha: Float
) {
    val backdropColor = if (prepared.hasExplicitBox) {
        val explicitArgb = prepared.cue.boxBackgroundArgb!!
        val boxAlpha = ((explicitArgb ushr 24) and 0xFF) / 255f
        if (boxAlpha > 0.01f) Color(explicitArgb) else null
    } else if (defaultBgAlpha > 0.01f) {
        DEFAULT_SUBTITLE_BACKDROP_COLOR.copy(alpha = defaultBgAlpha)
    } else {
        null
    }

    Spacer(
        modifier = Modifier
            .layout { measurable, _ ->
                val w = prepared.totalWidthPx
                val h = prepared.totalHeightPx
                val placeable = measurable.measure(Constraints.fixed(w, h))
                layout(w, h) {
                    placeable.place(0, 0)
                }
            }
            .drawBehind {
                if (backdropColor != null) {
                    drawRoundRect(
                        color = backdropColor,
                        cornerRadius = prepared.cornerRadius
                    )
                }
                drawSubtitleShadowAndStroke(prepared)
                drawSubtitleFill(prepared)
            }
    )
}

@Composable
private fun BoxScope.ZonedSubtitleLayer(
    preparedByAlignment: Map<Int, List<PreparedSubtitleCueLayout>>,
    bottomDialogueExtraPaddingDp: Dp,
    renderPass: SubtitleRenderPass,
    targetExplicitBoxArgb: Int?
) {
    for ((alignNum, preparedCues) in preparedByAlignment) {
        val boxAlign = numpadToBoxAlignment(alignNum)
        val horizontalAlign = numpadToHorizontalAlignment(alignNum)
        val zonePadding = if (alignNum in 1..3 && bottomDialogueExtraPaddingDp > 0.dp) {
            Modifier.padding(bottom = bottomDialogueExtraPaddingDp)
        } else {
            Modifier
        }

        Column(
            modifier = Modifier
                .align(boxAlign)
                .then(zonePadding),
            horizontalAlignment = horizontalAlign,
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            preparedCues.forEach { prepared ->
                PreparedSubtitleCuePassItem(
                    prepared = prepared,
                    renderPass = renderPass,
                    targetExplicitBoxArgb = targetExplicitBoxArgb
                )
            }
        }
    }
}

@Composable
private fun PositionedSubtitleLayer(
    preparedPositioned: List<PreparedSubtitleCueLayout>,
    maxWidthPx: Float,
    maxHeightPx: Float,
    renderPass: SubtitleRenderPass,
    targetExplicitBoxArgb: Int?
) {
    preparedPositioned.forEach { prepared ->
        val cue = prepared.cue
        val fx = cue.posXFraction ?: return@forEach
        val fy = cue.posYFraction ?: return@forEach

        val drawSolidBackdropColor = resolvePassBackdropColor(
            prepared = prepared,
            renderPass = renderPass,
            targetExplicitBoxArgb = targetExplicitBoxArgb
        )

        Spacer(
            modifier = Modifier
                .layout { measurable, _ ->
                    val w = prepared.totalWidthPx
                    val h = prepared.totalHeightPx
                    val placeable = measurable.measure(Constraints.fixed(w, h))
                    val anchorOffsetX = when (cue.alignment) {
                        1, 4, 7 -> 0f
                        3, 6, 9 -> w.toFloat()
                        else -> w / 2f
                    }
                    val anchorOffsetY = when (cue.alignment) {
                        7, 8, 9 -> 0f
                        4, 5, 6 -> h / 2f
                        else -> h.toFloat()
                    }
                    val targetX = ((fx * maxWidthPx) - anchorOffsetX)
                        .coerceIn(0f, (maxWidthPx - w).coerceAtLeast(0f))
                        .roundToInt()
                    val targetY = ((fy * maxHeightPx) - anchorOffsetY)
                        .coerceIn(0f, (maxHeightPx - h).coerceAtLeast(0f))
                        .roundToInt()
                    layout(w, h) {
                        placeable.place(targetX, targetY)
                    }
                }
                .drawBehind {
                    drawSubtitlePassContent(
                        prepared = prepared,
                        renderPass = renderPass,
                        drawSolidBackdropColor = drawSolidBackdropColor
                    )
                }
        )
    }
}

@Composable
private fun PreparedSubtitleCuePassItem(
    prepared: PreparedSubtitleCueLayout,
    renderPass: SubtitleRenderPass,
    targetExplicitBoxArgb: Int?
) {
    val drawSolidBackdropColor = resolvePassBackdropColor(
        prepared = prepared,
        renderPass = renderPass,
        targetExplicitBoxArgb = targetExplicitBoxArgb
    )

    Spacer(
        modifier = Modifier
            .layout { measurable, _ ->
                val w = prepared.totalWidthPx
                val h = prepared.totalHeightPx
                val placeable = measurable.measure(Constraints.fixed(w, h))
                layout(w, h) {
                    placeable.place(0, 0)
                }
            }
            .drawBehind {
                drawSubtitlePassContent(
                    prepared = prepared,
                    renderPass = renderPass,
                    drawSolidBackdropColor = drawSolidBackdropColor
                )
            }
    )
}

private fun resolvePassBackdropColor(
    prepared: PreparedSubtitleCueLayout,
    renderPass: SubtitleRenderPass,
    targetExplicitBoxArgb: Int?
): Color? = when (renderPass) {
    SubtitleRenderPass.BACKGROUND_DEFAULT -> if (!prepared.hasExplicitBox) DEFAULT_SUBTITLE_BACKDROP_COLOR else null
    SubtitleRenderPass.BACKGROUND_EXPLICIT -> {
        if (prepared.hasExplicitBox && prepared.cue.boxBackgroundArgb == targetExplicitBoxArgb) {
            Color((prepared.cue.boxBackgroundArgb!! and 0x00FFFFFF) or (0xFF shl 24))
        } else {
            null
        }
    }
    SubtitleRenderPass.TEXT_STROKE,
    SubtitleRenderPass.TEXT_FILL -> null
}

private fun DrawScope.drawSubtitlePassContent(
    prepared: PreparedSubtitleCueLayout,
    renderPass: SubtitleRenderPass,
    drawSolidBackdropColor: Color?
) {
    when (renderPass) {
        SubtitleRenderPass.BACKGROUND_DEFAULT,
        SubtitleRenderPass.BACKGROUND_EXPLICIT -> {
            if (drawSolidBackdropColor != null) {
                drawRoundRect(
                    color = drawSolidBackdropColor,
                    cornerRadius = prepared.cornerRadius
                )
            }
        }
        SubtitleRenderPass.TEXT_STROKE -> drawSubtitleShadowAndStroke(prepared)
        SubtitleRenderPass.TEXT_FILL -> drawSubtitleFill(prepared)
    }
}

private fun DrawScope.drawSubtitleShadowAndStroke(prepared: PreparedSubtitleCueLayout) {
    if (prepared.shadowColor.alpha > 0.01f) {
        if (prepared.uniformStrokeColor != null) {
            drawText(
                textLayoutResult = prepared.strokeLayout,
                color = prepared.shadowColor,
                topLeft = prepared.shadowTopLeft,
                drawStyle = prepared.strokeStyle
            )
        } else {
            drawText(
                textLayoutResult = prepared.strokeLayout,
                topLeft = prepared.shadowTopLeft,
                alpha = 0.55f,
                drawStyle = prepared.strokeStyle
            )
        }
    }
    if (prepared.uniformStrokeColor != null) {
        drawText(
            textLayoutResult = prepared.strokeLayout,
            color = prepared.uniformStrokeColor,
            topLeft = prepared.textTopLeft,
            drawStyle = prepared.strokeStyle
        )
    } else {
        drawText(
            textLayoutResult = prepared.strokeLayout,
            topLeft = prepared.textTopLeft,
            drawStyle = prepared.strokeStyle
        )
    }
}

private fun DrawScope.drawSubtitleFill(prepared: PreparedSubtitleCueLayout) {
    if (prepared.uniformFillColor != null) {
        drawText(
            textLayoutResult = prepared.fillLayout,
            color = prepared.uniformFillColor,
            topLeft = prepared.textTopLeft
        )
    } else {
        drawText(
            textLayoutResult = prepared.fillLayout,
            topLeft = prepared.textTopLeft
        )
    }
}

private fun buildSubtitleAnnotatedString(
    spans: List<StyledSubtitleSpan>,
    resolvedColors: List<ResolvedSubtitleColors>,
    baseFontSp: Float,
    colorMode: SubtitleAnnotatedColorMode
): AnnotatedString = buildAnnotatedString {
    spans.forEachIndexed { index, span ->
        val textDecoration = when {
            span.underline && span.strikethrough -> TextDecoration.combine(
                listOf(TextDecoration.Underline, TextDecoration.LineThrough)
            )
            span.underline -> TextDecoration.Underline
            span.strikethrough -> TextDecoration.LineThrough
            else -> TextDecoration.None
        }
        val colors = resolvedColors[index]
        val resolvedColor = when (colorMode) {
            SubtitleAnnotatedColorMode.OMIT_COLOR -> Color.Unspecified
            SubtitleAnnotatedColorMode.FILL_PER_SPAN -> Color(colors.fillArgb)
            SubtitleAnnotatedColorMode.STROKE_PER_SPAN -> Color(colors.strokeArgb)
        }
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

    val baseLabelLarge = MaterialTheme.typography.labelLarge
    val baseLabelSmall = MaterialTheme.typography.labelSmall
    val labelLargeStyle = remember(baseLabelLarge) { tabularNumberStyle(baseLabelLarge) }
    val labelSmallStyle = remember(baseLabelSmall) { tabularNumberStyle(baseLabelSmall) }

    Surface(
        modifier = modifier,
        shape = AfDebugCapsuleShape,
        color = Color(0xCC0D111A),
        border = AfDebugCapsuleBorder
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
                    style = labelLargeStyle,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = reliefColor,
                    maxLines = 1
                )
            }
            Text(
                text = "视差 $rawDeg · 距 $distText · 命中 ${snapshot.matchedPatchCount}/${snapshot.totalPatchCount}区$zonePart · 置信 ${confPct}%",
                style = labelSmallStyle,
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
