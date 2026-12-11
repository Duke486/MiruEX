package com.spatialmedia.ui.components

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size as ComposeSize
import androidx.compose.ui.geometry.isSimple
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.ObserverModifierNode
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.node.invalidateLayer
import androidx.compose.ui.node.invalidatePlacement
import androidx.compose.ui.node.observeReads
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.transformations
import coil3.size.Precision
import coil3.size.Size
import coil3.transform.Transformation
import com.spatialmedia.domain.EnvironmentMode
import com.spatialmedia.domain.MediaItem
import com.spatialmedia.domain.MediaType
import com.spatialmedia.spatial.ControllerDriftFilter
import com.spatialmedia.ui.state.LibraryTaskBanner
import com.spatialmedia.ui.theme.SpatialPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val SpatialGlassAmbientScrimBrush = Brush.verticalGradient(
    colors = listOf(
        Color(0x881A202D),
        Color(0xA6141924),
        Color(0xBC10141E)
    )
)

private val EnvDimmedOrbFillBrush = Brush.linearGradient(
    colors = listOf(Color(0xFF3E4658), Color(0xFF171C26))
)

private val EnvVrAmbientOrbFillBrush = Brush.radialGradient(
    colors = listOf(
        Color(0xFF06070B),
        Color(0xFF131929),
        Color(0xFF4F46E5)
    )
)

private val EnvVrAmbientOrbBorderBrush = Brush.sweepGradient(
    colors = listOf(
        Color(0xFF38BDF8),
        Color(0xFFA78BFA),
        Color(0xFFF472B6),
        Color(0xFF38BDF8)
    )
)

private val chineseScanDateFormat = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
}

private val chineseClockDateFormat = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm:ss", Locale.CHINA)
}

/**
 * 全局手势追踪状态上下文（由宿主面板顶层注入 `uiState.isHandTrackingActive`）：
 * 供各页面返回按钮、弹窗关闭按钮与播控控件自动感知手追模式并放大命中热区与视觉反馈。
 */
val LocalHandTrackingActive = compositionLocalOf { false }

/**
 * 零静息协程交互源：直接在 `emit` / `tryEmit` 同步维护悬停与按压状态，
 * 消除 `collectIsHoveredAsState` / `collectIsPressedAsState` 每张卡片常驻 2 条收集协程与 `SharedFlow` 分配。
 */
private class TrackingMutableInteractionSource : MutableInteractionSource {
    private var delegate: MutableInteractionSource? = null
    private var hoverInteractions: ArrayList<HoverInteraction.Enter>? = null
    private var pressInteractions: ArrayList<PressInteraction.Press>? = null

    val hoveredState = mutableStateOf(false)
    val pressedState = mutableStateOf(false)

    override val interactions: Flow<Interaction>
        get() = (delegate ?: MutableInteractionSource().also { delegate = it }).interactions

    override suspend fun emit(interaction: Interaction) {
        track(interaction)
        delegate?.emit(interaction)
    }

    override fun tryEmit(interaction: Interaction): Boolean {
        track(interaction)
        return delegate?.tryEmit(interaction) ?: true
    }

    private fun track(interaction: Interaction) {
        when (interaction) {
            is HoverInteraction.Enter -> {
                val list = hoverInteractions ?: ArrayList<HoverInteraction.Enter>(1).also { hoverInteractions = it }
                list.add(interaction)
                hoveredState.value = true
            }
            is HoverInteraction.Exit -> {
                val list = hoverInteractions
                if (list != null) {
                    list.remove(interaction.enter)
                    hoveredState.value = list.isNotEmpty()
                } else {
                    hoveredState.value = false
                }
            }
            is PressInteraction.Press -> {
                val list = pressInteractions ?: ArrayList<PressInteraction.Press>(1).also { pressInteractions = it }
                list.add(interaction)
                pressedState.value = true
            }
            is PressInteraction.Release -> {
                val list = pressInteractions
                if (list != null) {
                    list.remove(interaction.press)
                    pressedState.value = list.isNotEmpty()
                } else {
                    pressedState.value = false
                }
            }
            is PressInteraction.Cancel -> {
                val list = pressInteractions
                if (list != null) {
                    list.remove(interaction.press)
                    pressedState.value = list.isNotEmpty()
                } else {
                    pressedState.value = false
                }
            }
        }
    }
}

/**
 * 空间射线悬停与按压双态封装（对齐 visionOS 视线聚焦与轻捏手感）。
 */
@Stable
class SpatialHoverState(
    val interactionSource: MutableInteractionSource,
    private val hoveredState: State<Boolean>,
    private val pressedState: State<Boolean>
) {
    val isHovered: Boolean get() = hoveredState.value
    val isPressed: Boolean get() = pressedState.value
}

@Composable
fun rememberSpatialHoverState(): SpatialHoverState {
    return remember {
        val trackingSource = TrackingMutableInteractionSource()
        SpatialHoverState(
            interactionSource = trackingSource,
            hoveredState = trackingSource.hoveredState,
            pressedState = trackingSource.pressedState
        )
    }
}

/**
 * Compose 面板抗手柄摇杆漂移滚轮守卫（`PointerEventPass.Initial`）：
 * 拦截处于用户设定死区内的微漂移 `PointerEventType.Scroll`，防止左导航栏或播控抽屉自行乱滚。
 * 基于 `PointerInputModifierNode` 实现，零 `Modifier.composed` 子组合开销、零常驻协程。
 */
fun Modifier.antiDriftScrollGuard(hoveredEntityIds: Set<Long>): Modifier =
    this.then(AntiDriftScrollGuardElement(hoveredEntityIds))

private data class AntiDriftScrollGuardElement(
    val hoveredEntityIds: Set<Long>
) : ModifierNodeElement<AntiDriftScrollGuardNode>() {
    override fun create(): AntiDriftScrollGuardNode = AntiDriftScrollGuardNode(hoveredEntityIds)

    override fun update(node: AntiDriftScrollGuardNode) {
        node.hoveredEntityIds = hoveredEntityIds
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "antiDriftScrollGuard"
        properties["hoveredEntityIds"] = hoveredEntityIds
    }
}

private class AntiDriftScrollGuardNode(
    var hoveredEntityIds: Set<Long>
) : Modifier.Node(), PointerInputModifierNode {

    override val shouldAutoInvalidate: Boolean = false

    override fun onPointerEvent(
        pointerEvent: PointerEvent,
        pass: PointerEventPass,
        bounds: IntSize
    ) {
        if (pass == PointerEventPass.Initial && pointerEvent.type == PointerEventType.Scroll) {
            var dx = 0f
            var dy = 0f
            val changes = pointerEvent.changes
            for (i in changes.indices) {
                val delta = changes[i].scrollDelta
                dx += delta.x
                dy += delta.y
            }
            if (ControllerDriftFilter.shouldSuppressComposeScroll(hoveredEntityIds, dx, dy)) {
                for (i in changes.indices) {
                    changes[i].consume()
                }
            }
        }
    }

    override fun onCancelPointerInput() = Unit
}

/**
 * 空间零卡顿环境流光背景模糊变换（Coil 3 `Transformation`）：
 * - 作用于极低分辨率解码图（`72 × 40` = 仅 2,880 像素），在 `Dispatchers.Default` 上一次性执行
 *   3 遍可分离整型水平+垂直盒式模糊（半径 6，等效丝滑高斯模糊），耗时 < 0.2ms 并常驻 Coil 内存缓存；
 * - 彻底取代 Compose 全屏 `Modifier.blur(58.dp)`，消除 3.65MP Swapchain 每帧 GPU 模糊阻塞；
 * - 渲染阶段由 GPU 双线性上采样放大（`FilterQuality.Low`），仅占 ~12 KB 显存与 0.05ms/帧。
 */
object SoftAmbientBlurTransformation : Transformation() {
    private const val BLUR_RADIUS = 6
    private const val BLUR_PASSES = 3

    override val cacheKey: String =
        "com.spatialmedia.ui.components.SoftAmbientBlurTransformation:r${BLUR_RADIUS}p${BLUR_PASSES}"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap = withContext(Dispatchers.Default) {
        val width = input.width
        val height = input.height
        if (width <= 1 || height <= 1) return@withContext input

        val readable = if (input.config == Bitmap.Config.ARGB_8888) {
            input
        } else {
            input.copy(Bitmap.Config.ARGB_8888, false) ?: return@withContext input
        }

        val pixels = IntArray(width * height)
        readable.getPixels(pixels, 0, width, 0, 0, width, height)
        if (readable !== input) {
            readable.recycle()
        }

        val scratch = IntArray(width * height)
        val radius = BLUR_RADIUS
        val windowSize = radius * 2 + 1
        val halfWindow = windowSize / 2
        val maxX = width - 1
        val maxY = height - 1

        repeat(BLUR_PASSES) {
            // 水平滑动窗口盒式模糊（pixels -> scratch）
            for (y in 0 until height) {
                val rowOffset = y * width
                var aSum = 0
                var rSum = 0
                var gSum = 0
                var bSum = 0
                for (i in -radius..radius) {
                    val px = pixels[rowOffset + i.coerceIn(0, maxX)]
                    aSum += (px ushr 24) and 0xFF
                    rSum += (px ushr 16) and 0xFF
                    gSum += (px ushr 8) and 0xFF
                    bSum += px and 0xFF
                }
                for (x in 0 until width) {
                    val a = (aSum + halfWindow) / windowSize
                    val r = (rSum + halfWindow) / windowSize
                    val g = (gSum + halfWindow) / windowSize
                    val b = (bSum + halfWindow) / windowSize
                    scratch[rowOffset + x] = (a shl 24) or (r shl 16) or (g shl 8) or b

                    val outIdx = (x - radius).coerceAtLeast(0)
                    val inIdx = (x + radius + 1).coerceAtMost(maxX)
                    val pOut = pixels[rowOffset + outIdx]
                    val pIn = pixels[rowOffset + inIdx]
                    aSum += ((pIn ushr 24) and 0xFF) - ((pOut ushr 24) and 0xFF)
                    rSum += ((pIn ushr 16) and 0xFF) - ((pOut ushr 16) and 0xFF)
                    gSum += ((pIn ushr 8) and 0xFF) - ((pOut ushr 8) and 0xFF)
                    bSum += (pIn and 0xFF) - (pOut and 0xFF)
                }
            }

            // 垂直滑动窗口盒式模糊（scratch -> pixels）
            for (x in 0 until width) {
                var aSum = 0
                var rSum = 0
                var gSum = 0
                var bSum = 0
                for (i in -radius..radius) {
                    val px = scratch[i.coerceIn(0, maxY) * width + x]
                    aSum += (px ushr 24) and 0xFF
                    rSum += (px ushr 16) and 0xFF
                    gSum += (px ushr 8) and 0xFF
                    bSum += px and 0xFF
                }
                for (y in 0 until height) {
                    val a = (aSum + halfWindow) / windowSize
                    val r = (rSum + halfWindow) / windowSize
                    val g = (gSum + halfWindow) / windowSize
                    val b = (bSum + halfWindow) / windowSize
                    pixels[y * width + x] = (a shl 24) or (r shl 16) or (g shl 8) or b

                    val outRow = (y - radius).coerceAtLeast(0)
                    val inRow = (y + radius + 1).coerceAtMost(maxY)
                    val pOut = scratch[outRow * width + x]
                    val pIn = scratch[inRow * width + x]
                    aSum += ((pIn ushr 24) and 0xFF) - ((pOut ushr 24) and 0xFF)
                    rSum += ((pIn ushr 16) and 0xFF) - ((pOut ushr 16) and 0xFF)
                    gSum += ((pIn ushr 8) and 0xFF) - ((pOut ushr 8) and 0xFF)
                    bSum += (pIn and 0xFF) - (pOut and 0xFF)
                }
            }
        }

        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        output.setPixels(pixels, 0, width, 0, 0, width, height)
        output
    }
}

/**
 * 统一受限尺寸 Coil 3 图片请求构建器（杜绝 TMDB / WebDAV 原图直接解码撑爆 Quest 3 显存）：
 * - 采用 `Precision.INEXACT` 按目标像素尺寸快速下采样解码；
 * - 默认沿用 Coil 3 硬件位图（`allowHardware(true)`）直通 GPU 纹理并驻留缓存。
 */
@Composable
fun rememberBoundedImageRequest(
    url: String?,
    widthPx: Int,
    heightPx: Int
): Any? {
    val context = LocalContext.current
    return remember(context, url, widthPx, heightPx) {
        url?.takeIf { it.isNotBlank() }?.let { validUrl ->
            ImageRequest.Builder(context)
                .data(validUrl)
                .size(widthPx, heightPx)
                .precision(Precision.INEXACT)
                .build()
        }
    }
}

private val SpatialHoverTweenSpec = tween<Float>(durationMillis = 90)

/**
 * 空间悬停微上浮 + 按压干脆回弹修饰符（`Modifier.Node` 纯绘制期 GPU 图层缩放，零 `composed`、零静息协程）。
 */
fun Modifier.spatialHoverScale(
    hovered: Boolean,
    pressed: Boolean = false,
    targetScale: Float = 1.032f,
    pressedScale: Float = 0.975f
): Modifier = this.then(
    SpatialHoverTransformElement(
        hoverState = null,
        enabled = true,
        hovered = hovered,
        pressed = pressed,
        liftDp = 0.dp,
        hoverScale = targetScale,
        pressedScale = pressedScale,
        shape = null,
        applyZIndex = false
    )
)

/**
 * Apple visionOS 卡片悬浮上浮体系（90Hz 单时钟纯绘制期 GPU 变换，彻底跳过组合与布局阶段）：
 * - 基于 `LayoutModifierNode` + 按需短生命周期 `animate(tween(90))` 实现，静止卡片进入视口零协程创建；
 * - 严禁每帧动画 `shadowElevation`（Android HWUI 会触发逐帧阴影网格重建导致 Quest 掉帧）；
 * - 射线悬停时平滑缩放（默认 1.032x）并沿 Y 轴轻盈上浮（默认 5dp）+ `zIndex` 提权；
 * - 扳机/A 键按下时无过冲干脆回弹压低（默认 0.975x）。
 */
fun Modifier.spatialHoverLift(
    hovered: Boolean,
    pressed: Boolean = false,
    liftDp: Dp = 5.dp,
    hoverScale: Float = 1.032f,
    pressedScale: Float = 0.975f,
    shape: Shape = SpatialPalette.CardShape
): Modifier = this.then(
    SpatialHoverTransformElement(
        hoverState = null,
        enabled = true,
        hovered = hovered,
        pressed = pressed,
        liftDp = liftDp,
        hoverScale = hoverScale,
        pressedScale = pressedScale,
        shape = shape,
        applyZIndex = true
    )
)

/**
 * 零重组版空间悬停上浮修饰符：直接在 `ObserverModifierNode` 内监听 [hoverState]，
 * 射线扫过卡片时跳过 Composition 阶段，仅按需触发 90ms 图层变换与 `zIndex` 提权。
 */
fun Modifier.spatialHoverLift(
    hoverState: SpatialHoverState,
    liftDp: Dp = 5.dp,
    hoverScale: Float = 1.032f,
    pressedScale: Float = 0.975f,
    shape: Shape = SpatialPalette.CardShape,
    enabled: Boolean = true
): Modifier = this.then(
    SpatialHoverTransformElement(
        hoverState = hoverState,
        enabled = enabled,
        hovered = false,
        pressed = false,
        liftDp = liftDp,
        hoverScale = hoverScale,
        pressedScale = pressedScale,
        shape = shape,
        applyZIndex = true
    )
)

private data class SpatialHoverTransformElement(
    val hoverState: SpatialHoverState?,
    val enabled: Boolean,
    val hovered: Boolean,
    val pressed: Boolean,
    val liftDp: Dp,
    val hoverScale: Float,
    val pressedScale: Float,
    val shape: Shape?,
    val applyZIndex: Boolean
) : ModifierNodeElement<SpatialHoverTransformNode>() {

    override fun create(): SpatialHoverTransformNode = SpatialHoverTransformNode(
        hoverState = hoverState,
        enabled = enabled,
        hovered = hovered,
        pressed = pressed,
        liftDp = liftDp,
        hoverScale = hoverScale,
        pressedScale = pressedScale,
        shape = shape,
        applyZIndex = applyZIndex
    )

    override fun update(node: SpatialHoverTransformNode) {
        node.update(
            hoverState = hoverState,
            enabled = enabled,
            hovered = hovered,
            pressed = pressed,
            liftDp = liftDp,
            hoverScale = hoverScale,
            pressedScale = pressedScale,
            shape = shape,
            applyZIndex = applyZIndex
        )
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "spatialHoverTransform"
        properties["enabled"] = enabled
        properties["hovered"] = hovered
        properties["pressed"] = pressed
        properties["liftDp"] = liftDp
        properties["hoverScale"] = hoverScale
        properties["pressedScale"] = pressedScale
        properties["shape"] = shape
        properties["applyZIndex"] = applyZIndex
    }
}

private class SpatialHoverTransformNode(
    var hoverState: SpatialHoverState?,
    var enabled: Boolean,
    var hovered: Boolean,
    var pressed: Boolean,
    var liftDp: Dp,
    var hoverScale: Float,
    var pressedScale: Float,
    var shape: Shape?,
    var applyZIndex: Boolean
) : Modifier.Node(), LayoutModifierNode, ObserverModifierNode {

    override val shouldAutoInvalidate: Boolean = false

    private var currentHovered: Boolean = false
    private var currentPressed: Boolean = false
    private var targetProgress: Float = 0f
    private val progressState = mutableFloatStateOf(0f)
    private var animationJob: Job? = null
    private var wasReset: Boolean = false

    private val layerBlock: GraphicsLayerScope.() -> Unit = {
        val progress = progressState.floatValue
        val scale = if (progress >= 0f) {
            1f + (hoverScale - 1f) * progress
        } else {
            1f + (pressedScale - 1f) * (-progress)
        }
        scaleX = scale
        scaleY = scale
        translationY = if (liftDp.value > 0f && progress > 0f) -(liftDp.toPx() * progress) else 0f
        shape?.let { this.shape = it }
    }

    override fun onAttach() {
        wasReset = false
        syncState(animateChange = false)
    }

    override fun onObservedReadsChanged() {
        if (!isAttached) return
        syncState(animateChange = true)
    }

    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        val z = if (applyZIndex && currentHovered) 2f else 0f
        return layout(placeable.width, placeable.height) {
            placeable.placeWithLayer(0, 0, zIndex = z, layerBlock = layerBlock)
        }
    }

    fun update(
        hoverState: SpatialHoverState?,
        enabled: Boolean,
        hovered: Boolean,
        pressed: Boolean,
        liftDp: Dp,
        hoverScale: Float,
        pressedScale: Float,
        shape: Shape?,
        applyZIndex: Boolean
    ) {
        val oldZ = if (this.applyZIndex && this.currentHovered) 2f else 0f
        val layerParamsChanged = this.liftDp != liftDp ||
            this.hoverScale != hoverScale ||
            this.pressedScale != pressedScale ||
            this.shape != shape
        val stateSourceChanged = this.hoverState !== hoverState

        this.hoverState = hoverState
        this.enabled = enabled
        this.hovered = hovered
        this.pressed = pressed
        this.liftDp = liftDp
        this.hoverScale = hoverScale
        this.pressedScale = pressedScale
        this.shape = shape
        this.applyZIndex = applyZIndex

        val shouldAnimate = isAttached && !wasReset && !stateSourceChanged
        wasReset = false
        val zInvalidatedInSync = syncState(animateChange = shouldAnimate)

        val newZ = if (this.applyZIndex && this.currentHovered) 2f else 0f
        if (!zInvalidatedInSync && oldZ != newZ) {
            invalidatePlacement()
        } else if (layerParamsChanged) {
            invalidateLayer()
        }
    }

    private fun syncState(animateChange: Boolean): Boolean {
        val oldZ = if (applyZIndex && currentHovered) 2f else 0f
        val state = hoverState
        if (state != null) {
            var readHovered = false
            var readPressed = false
            if (isAttached) {
                observeReads {
                    readHovered = enabled && state.isHovered
                    readPressed = enabled && state.isPressed
                }
            } else {
                readHovered = enabled && state.isHovered
                readPressed = enabled && state.isPressed
            }
            currentHovered = readHovered
            currentPressed = readPressed
        } else {
            currentHovered = enabled && hovered
            currentPressed = enabled && pressed
        }

        val newTarget = resolveTarget(currentHovered, currentPressed)
        if (newTarget != targetProgress) {
            targetProgress = newTarget
            if (animateChange && isAttached) {
                animationJob?.cancel()
                animationJob = coroutineScope.launch {
                    animate(
                        initialValue = progressState.floatValue,
                        targetValue = newTarget,
                        animationSpec = SpatialHoverTweenSpec
                    ) { value, _ ->
                        progressState.floatValue = value
                    }
                }
            } else {
                animationJob?.cancel()
                animationJob = null
                progressState.floatValue = newTarget
            }
        } else if (!animateChange) {
            animationJob?.cancel()
            animationJob = null
            progressState.floatValue = newTarget
        }

        val newZ = if (applyZIndex && currentHovered) 2f else 0f
        if (isAttached && oldZ != newZ) {
            invalidatePlacement()
            return true
        }
        return false
    }

    override fun onDetach() {
        animationJob?.cancel()
        animationJob = null
        progressState.floatValue = targetProgress
    }

    override fun onReset() {
        animationJob?.cancel()
        animationJob = null
        wasReset = true
        progressState.floatValue = targetProgress
    }

    private fun resolveTarget(hovered: Boolean, pressed: Boolean): Float = when {
        pressed -> -1f
        hovered -> 1f
        else -> 0f
    }
}

/**
 * 绘制期悬停柔光与镜面焦点描边修饰符（零重组、零节点增删）：
 * - 几何轮廓与 `Stroke` 由 `drawWithCache` 按尺寸缓存，仅在尺寸变化时重建；
 * - 仅在 `onDrawWithContent` 绘制阶段读取 `hoverState.isHovered`，射线快速扫过海报墙时不触发任何节点插入或移除。
 */
internal fun Modifier.spatialHoverBorderAndSheen(
    hoverState: SpatialHoverState,
    shape: Shape = SpatialPalette.CardShape,
    selected: Boolean = false,
    enabled: Boolean = true,
    drawSheen: Boolean = false,
    normalBorderWidth: Dp = 0.9.dp,
    focusedBorderWidth: Dp = 1.4.dp,
    normalBorderBrush: Brush = SpatialPalette.GlassRimBrush,
    focusedBorderBrush: Brush = SpatialPalette.FocusRimBrush
): Modifier = this.drawWithCache {
    val outline = shape.createOutline(size, layoutDirection, this)
    val normalStrokePx = normalBorderWidth.toPx()
    val focusedStrokePx = focusedBorderWidth.toPx()
    val normalStroke = Stroke(width = normalStrokePx)
    val focusedStroke = Stroke(width = focusedStrokePx)
    val normalFallbackStroke = Stroke(width = normalStrokePx * 2f)
    val focusedFallbackStroke = Stroke(width = focusedStrokePx * 2f)

    onDrawWithContent {
        drawContent()
        val isHovered = enabled && hoverState.isHovered
        if (drawSheen && isHovered) {
            drawRect(brush = SpatialPalette.CardHoverSheenBrush)
        }
        val isFocused = isHovered || selected
        val brush = if (isFocused) focusedBorderBrush else normalBorderBrush
        val strokePx = if (isFocused) focusedStrokePx else normalStrokePx
        val stroke = if (isFocused) focusedStroke else normalStroke
        val halfStroke = strokePx * 0.5f

        when (outline) {
            is Outline.Rounded -> {
                val rr = outline.roundRect
                if (rr.isSimple) {
                    val crX = (rr.topLeftCornerRadius.x - halfStroke).coerceAtLeast(0f)
                    val crY = (rr.topLeftCornerRadius.y - halfStroke).coerceAtLeast(0f)
                    drawRoundRect(
                        brush = brush,
                        topLeft = Offset(halfStroke, halfStroke),
                        size = ComposeSize(
                            width = (size.width - strokePx).coerceAtLeast(0f),
                            height = (size.height - strokePx).coerceAtLeast(0f)
                        ),
                        cornerRadius = CornerRadius(crX, crY),
                        style = stroke
                    )
                } else {
                    drawOutline(
                        outline = outline,
                        brush = brush,
                        style = if (isFocused) focusedFallbackStroke else normalFallbackStroke
                    )
                }
            }
            is Outline.Rectangle -> {
                drawRect(
                    brush = brush,
                    topLeft = Offset(halfStroke, halfStroke),
                    size = ComposeSize(
                        width = (size.width - strokePx).coerceAtLeast(0f),
                        height = (size.height - strokePx).coerceAtLeast(0f)
                    ),
                    style = stroke
                )
            }
            is Outline.Generic -> {
                drawOutline(
                    outline = outline,
                    brush = brush,
                    style = if (isFocused) focusedFallbackStroke else normalFallbackStroke
                )
            }
        }
    }
}

/**
 * 统一空间交互表面修饰符（零 `Modifier.composed`、零静息协程）：
 * - Hover 平滑轻上浮（1.032x）+ 绘制期顶光柔白镜面焦点边（可选绘制期柔光高光）；
 * - Press 干脆回弹；
 * - 默认克制顶光发丝边，无噪杂线框。
 */
fun Modifier.spatialHoverSurface(
    hoverState: SpatialHoverState,
    shape: Shape = SpatialPalette.CardShape,
    targetScale: Float = 1.032f,
    pressedScale: Float = 0.975f,
    liftDp: Dp = 5.dp,
    selected: Boolean = false,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    drawHoverSheen: Boolean = false
): Modifier {
    var mod = this
        .spatialHoverLift(
            hoverState = hoverState,
            liftDp = liftDp,
            hoverScale = targetScale,
            pressedScale = pressedScale,
            shape = shape,
            enabled = enabled
        )
        .clip(shape)
        .spatialHoverBorderAndSheen(
            hoverState = hoverState,
            shape = shape,
            selected = selected,
            enabled = enabled,
            drawSheen = drawHoverSheen
        )
        .hoverable(interactionSource = hoverState.interactionSource, enabled = enabled)

    if (onClick != null) {
        mod = mod.clickable(
            interactionSource = hoverState.interactionSource,
            indication = null,
            enabled = enabled,
            onClick = onClick
        )
    }
    return mod
}

/**
 * Apple visionOS 烟熏黑曜石空间磨砂玻璃主面板容器：
 * - 支持传入可选 [ambientBackdropUrl]，通过 `72 × 40` 低像素解码 + `SoftAmbientBlurTransformation`
 *   一次性离线预模糊缓存 + GPU 双线性上采样渲染克制空间流光底色（零 `Modifier.blur` 开销），
 *   再叠加沉静烟熏磨砂玻璃与顶部镜面高光折光边。
 */
@Composable
fun SpatialGlassPanel(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(30.dp),
    borderBrush: Brush = SpatialPalette.GlassRimBrush,
    ambientBackdropUrl: String? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val context = LocalContext.current
    val ambientRequest = remember(context, ambientBackdropUrl) {
        ambientBackdropUrl?.takeIf { it.isNotBlank() }?.let { url ->
            ImageRequest.Builder(context)
                .data(url)
                .size(72, 40)
                .precision(Precision.INEXACT)
                .transformations(SoftAmbientBlurTransformation)
                .build()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .clip(shape)
            .background(SpatialPalette.CanvasGlassBrush)
            .border(width = 1.15.dp, brush = borderBrush, shape = shape)
    ) {
        if (ambientRequest != null) {
            AsyncImage(
                model = ambientRequest,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                filterQuality = FilterQuality.Low,
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(0.26f)
            )
            // 沉静烟熏磨砂罩层，统一深邃通透质感、确保纯白编辑排版极佳可读性
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(SpatialGlassAmbientScrimBrush)
            )
        }
        // 顶部柔和镜面微漫反射，营造 visionOS 顶光玻璃厚度
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(140.dp)
                .align(Alignment.TopCenter)
                .background(SpatialPalette.AmbientTopGlowBrush)
        )
        content()
    }
}

/**
 * Apple TV+ / visionOS 风格纯白胶囊主行动按钮（Pure White Pill CTA + Dark Charcoal Ink）。
 */
@Composable
fun SpatialPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    height: Dp = 48.dp,
    horizontalPadding: Dp = 24.dp
) {
    val hoverState = rememberSpatialHoverState()
    val hovered = hoverState.isHovered && enabled
    val pressed = hoverState.isPressed && enabled
    val bgColor = when {
        !enabled -> SpatialPalette.PrimaryButtonBg.copy(alpha = 0.28f)
        pressed -> SpatialPalette.PrimaryButtonPressedBg
        hovered -> SpatialPalette.PrimaryButtonHoverBg
        else -> SpatialPalette.PrimaryButtonBg
    }
    val shape = SpatialPalette.PillShape

    Box(
        modifier = modifier
            .height(height)
            .spatialHoverScale(
                hovered = hovered,
                pressed = pressed,
                targetScale = 1.032f,
                pressedScale = 0.97f
            )
            .clip(shape)
            .background(bgColor)
            .border(
                width = if (hovered) 1.4.dp else 0.75.dp,
                color = if (hovered) Color.White else Color(0x38FFFFFF),
                shape = shape
            )
            .hoverable(interactionSource = hoverState.interactionSource, enabled = enabled)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                enabled = enabled,
                onClick = onClick
            )
            .padding(horizontal = horizontalPadding),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = SpatialPalette.PrimaryButtonContent.copy(alpha = if (enabled) 1f else 0.50f),
                    modifier = Modifier.size(19.dp)
                )
                Spacer(modifier = Modifier.width(7.dp))
            }
            Text(
                text = text,
                fontSize = 15.sp,
                lineHeight = 19.sp,
                fontWeight = FontWeight.SemiBold,
                color = SpatialPalette.PrimaryButtonContent.copy(alpha = if (enabled) 1f else 0.50f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Apple visionOS 半透烟熏玻璃胶囊次级按钮（`999.dp` 胶囊 + 顶光镜面边 + Hover 聚光灯提亮）。
 */
@Composable
fun SpatialSecondaryGlassButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    accentColor: Color = SpatialPalette.TextPrimary,
    containerColor: Color = SpatialPalette.SecondaryButtonBg,
    hoverContainerColor: Color = SpatialPalette.SecondaryButtonHoverBg,
    height: Dp = 46.dp,
    horizontalPadding: Dp = 20.dp
) {
    val hoverState = rememberSpatialHoverState()
    val hovered = hoverState.isHovered && enabled
    val pressed = hoverState.isPressed && enabled
    val bgColor = when {
        pressed -> SpatialPalette.SecondaryButtonPressedBg
        hovered -> hoverContainerColor
        else -> containerColor
    }
    val shape = SpatialPalette.PillShape

    Box(
        modifier = modifier
            .height(height)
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
            .hoverable(interactionSource = hoverState.interactionSource, enabled = enabled)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                enabled = enabled,
                onClick = onClick
            )
            .padding(horizontal = horizontalPadding),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accentColor.copy(alpha = if (enabled) 1f else 0.38f),
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(7.dp))
            }
            Text(
                text = text,
                fontSize = 14.5.sp,
                lineHeight = 19.sp,
                fontWeight = FontWeight.Medium,
                color = accentColor.copy(alpha = if (enabled) 1f else 0.38f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Apple visionOS 圆形空间玻璃图标按钮（默认 `CircleShape` + 柔和顶光发丝边 + 聚光灯悬停感）。
 */
@Composable
fun SpatialGlassIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 46.dp,
    iconSize: Dp = 21.dp,
    shape: Shape = CircleShape,
    enabled: Boolean = true,
    active: Boolean = false,
    tint: Color = SpatialPalette.TextPrimary,
    containerColor: Color = SpatialPalette.SecondaryButtonBg
) {
    val hoverState = rememberSpatialHoverState()
    val hovered = hoverState.isHovered && enabled
    val pressed = hoverState.isPressed && enabled
    val bgColor = when {
        active -> SpatialPalette.PrimaryButtonBg
        !enabled -> containerColor.copy(alpha = containerColor.alpha * 0.45f)
        pressed -> SpatialPalette.SecondaryButtonPressedBg
        hovered -> SpatialPalette.SecondaryButtonHoverBg
        else -> containerColor
    }
    val resolvedTint = when {
        active -> SpatialPalette.PrimaryButtonContent
        !enabled -> tint.copy(alpha = 0.32f)
        else -> tint
    }

    Box(
        modifier = modifier
            .size(size)
            .spatialHoverScale(
                hovered = hovered,
                pressed = pressed,
                targetScale = 1.045f,
                pressedScale = 0.95f
            )
            .clip(shape)
            .background(bgColor)
            .border(
                width = if (hovered || active) 1.3.dp else 0.85.dp,
                brush = when {
                    active || hovered -> SpatialPalette.FocusRimBrush
                    else -> SpatialPalette.GlassRimBrush
                },
                shape = shape
            )
            .hoverable(interactionSource = hoverState.interactionSource, enabled = enabled)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                enabled = enabled,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = resolvedTint,
            modifier = Modifier.size(iconSize)
        )
    }
}

/**
 * 3 种空间播放环境（透视 / 暗化透视 / 氛围模式）的精致缩略色球，
 * 统一用于左导航栏环境胶囊与播控抽屉播放环境选择器。
 */
@Composable
internal fun EnvironmentSwatchOrb(
    mode: EnvironmentMode,
    size: Dp = 12.dp,
    modifier: Modifier = Modifier
) {
    when (mode) {
        EnvironmentMode.MR_PASSTHROUGH -> {
            Box(
                modifier = modifier
                    .size(size)
                    .clip(CircleShape)
                    .background(Color(0x36FFFFFF))
                    .border(width = 1.7.dp, color = Color(0xECFFFFFF), shape = CircleShape)
            )
        }
        EnvironmentMode.MR_DIMMED_PASSTHROUGH -> {
            Box(
                modifier = modifier
                    .size(size)
                    .clip(CircleShape)
                    .background(EnvDimmedOrbFillBrush)
                    .border(width = 1.3.dp, color = Color(0x99CBD5E1), shape = CircleShape)
            )
        }
        EnvironmentMode.VR_AMBIENT -> {
            Box(
                modifier = modifier
                    .size(size)
                    .clip(CircleShape)
                    .background(EnvVrAmbientOrbFillBrush)
                    .border(
                        width = 1.4.dp,
                        brush = EnvVrAmbientOrbBorderBrush,
                        shape = CircleShape
                    )
            )
        }
    }
}

/**
 * 后台异步任务（扫描/刮削）统一紧凑进度横幅：
 * - 无任务时完全隐身不占空间；
 * - 支持实时百分比进度、`查看详情` 透明监控浮层入口与一键 `停止` 任务控制。
 */
@Composable
internal fun LibraryTaskProgressBanner(
    banner: LibraryTaskBanner,
    onInspectDetails: (() -> Unit)? = null,
    onCancel: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = SpatialPalette.ElevatedGlass,
        border = BorderStroke(0.95.dp, SpatialPalette.GlassRimBrush)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (banner.isActive) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(15.dp),
                        strokeWidth = 1.9.dp,
                        color = SpatialPalette.TextPrimary
                    )
                }
                Text(
                    text = banner.title,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = SpatialPalette.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (banner.detail.isNotBlank()) {
                    Text(
                        text = banner.detail,
                        style = tabularNumberStyle(MaterialTheme.typography.bodySmall),
                        color = SpatialPalette.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                } else {
                    Spacer(modifier = Modifier.weight(1f))
                }
                val pct = banner.fraction
                if (pct != null) {
                    Text(
                        text = "${(pct.coerceIn(0f, 1f) * 100).toInt()}%",
                        style = tabularNumberStyle(MaterialTheme.typography.labelLarge),
                        fontWeight = FontWeight.SemiBold,
                        color = SpatialPalette.TextPrimary
                    )
                }
                if (banner.canInspectDetails && onInspectDetails != null) {
                    BannerCompactPillButton(
                        label = "查看详情",
                        icon = Icons.Rounded.Info,
                        accent = SpatialPalette.TextPrimary,
                        containerColor = SpatialPalette.SecondaryButtonBg,
                        borderColor = SpatialPalette.GlassBorder,
                        onClick = onInspectDetails
                    )
                }
                if (banner.canCancel && banner.isActive && onCancel != null) {
                    BannerCompactPillButton(
                        label = "停止",
                        icon = Icons.Rounded.Stop,
                        accent = SpatialPalette.DangerRose,
                        containerColor = SpatialPalette.DangerRose.copy(alpha = 0.14f),
                        borderColor = SpatialPalette.DangerRose.copy(alpha = 0.45f),
                        onClick = onCancel
                    )
                }
            }

            if (banner.fraction != null) {
                LinearProgressIndicator(
                    progress = { banner.fraction.coerceIn(0.02f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.5.dp)
                        .clip(CircleShape),
                    color = SpatialPalette.ProgressActive,
                    trackColor = SpatialPalette.ProgressTrack
                )
            } else if (banner.isActive) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.5.dp)
                        .clip(CircleShape),
                    color = SpatialPalette.ProgressActive,
                    trackColor = SpatialPalette.ProgressTrack
                )
            }
        }
    }
}

@Composable
private fun BannerCompactPillButton(
    label: String,
    icon: ImageVector,
    accent: Color,
    containerColor: Color,
    borderColor: Color,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val shape = SpatialPalette.PillShape
    val bgColor = when {
        hoverState.isPressed -> SpatialPalette.SecondaryButtonPressedBg
        hoverState.isHovered -> SpatialPalette.SecondaryButtonHoverBg
        else -> containerColor
    }
    Row(
        modifier = Modifier
            .height(34.dp)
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
                color = if (hoverState.isHovered) SpatialPalette.GlassBorderActive else borderColor,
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
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = accent,
            modifier = Modifier.size(14.dp)
        )
        Text(
            text = label,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = accent,
            maxLines = 1
        )
    }
}

/**
 * 等宽数字文本样式辅助（保证评分、年份、时长、进度数字列整齐不跳动）。
 */
fun tabularNumberStyle(base: TextStyle): TextStyle =
    base.copy(fontFeatureSettings = SpatialPalette.TabularNumbersFeature)

/**
 * 技术规格徽章类型。
 */
internal enum class TechBadgeKind {
    SPATIAL_VR,
    STEREO_3D,
    DOLBY_VISION,
    HDR,
    UHD_4K
}

internal data class TechBadgeSpec(
    val label: String,
    val kind: TechBadgeKind
)

/**
 * 从影片路径与标题自动识别技术规格标签（VR180 / VR360 / 3D / DV / HDR / 4K）。
 */
internal fun detectTechBadges(item: MediaItem): List<TechBadgeSpec> {
    val badges = mutableListOf<TechBadgeSpec>()
    val vrBadge = detectVrBadge(item)
    if (vrBadge != null) {
        val kind = if (vrBadge.startsWith("VR")) TechBadgeKind.SPATIAL_VR else TechBadgeKind.STEREO_3D
        badges += TechBadgeSpec(vrBadge, kind)
    }

    val haystack = "${item.filePath.orEmpty()} ${item.title} ${item.originalTitle.orEmpty()}".uppercase()
    if (DV_REGEX.containsMatchIn(haystack)) {
        badges += TechBadgeSpec("DV", TechBadgeKind.DOLBY_VISION)
    } else if (HDR_REGEX.containsMatchIn(haystack)) {
        badges += TechBadgeSpec("HDR", TechBadgeKind.HDR)
    }
    if (UHD_4K_REGEX.containsMatchIn(haystack)) {
        badges += TechBadgeSpec("4K", TechBadgeKind.UHD_4K)
    }
    return badges
}

/**
 * 海报卡与剧照卡左上角最多仅展示 1 个最高优先级技术微标，保持极简观影美学。
 */
internal fun detectPrimaryCardBadge(item: MediaItem): TechBadgeSpec? =
    detectTechBadges(item).firstOrNull()

private val UHD_4K_REGEX = Regex("""(?<![A-Z0-9])(4K|2160P|UHD)(?![A-Z0-9])""")
private val DV_REGEX = Regex("""(?<![A-Z0-9])(DV|DOVI|DOLBY[.\s_-]?VISION)(?![A-Z0-9])""")
private val HDR_REGEX = Regex("""(?<![A-Z0-9])(HDR10\+|HDR10|HDR|HLG)(?![A-Z0-9])""")

/**
 * 克制空间技术微标：
 * 烟熏暗磨砂胶囊 + 极细白边 + 纯白清晰字体。
 */
@Composable
internal fun TechSpecBadge(
    spec: TechBadgeSpec,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = SpatialPalette.PillShape,
        color = SpatialPalette.BadgeGlassBg,
        border = BorderStroke(0.75.dp, SpatialPalette.BadgeGlassBorder)
    ) {
        Text(
            text = spec.label,
            fontSize = 10.5.sp,
            lineHeight = 13.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.45.sp,
            color = SpatialPalette.TextPrimary,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

/**
 * 统一悬浮状态提示条（克制烟熏玻璃胶囊 + 圆形关闭键）。
 */
@Composable
internal fun SpatialStatusBanner(
    message: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = SpatialPalette.PillShape,
        color = SpatialPalette.ElevatedGlass,
        border = BorderStroke(0.9.dp, SpatialPalette.GlassRimBrush)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(SpatialPalette.TextPrimary)
            )
            Text(
                text = message,
                fontSize = 13.5.sp,
                lineHeight = 18.sp,
                color = SpatialPalette.TextPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            val handMode = LocalHandTrackingActive.current
            SpatialGlassIconButton(
                icon = Icons.Rounded.Close,
                contentDescription = "关闭提示",
                size = if (handMode) 48.dp else 36.dp,
                iconSize = if (handMode) 22.dp else 16.dp,
                shape = CircleShape,
                containerColor = if (handMode) SpatialPalette.SecondaryButtonBg else Color.Transparent,
                tint = if (handMode) SpatialPalette.TextPrimary else SpatialPalette.TextSecondary,
                onClick = onDismiss
            )
        }
    }
}

internal val FIXED_BACK_START_PADDING = 32.dp
internal val FIXED_BACK_TOP_PADDING = 22.dp
internal val FIXED_BACK_RESERVED_WIDTH = 156.dp
internal val FIXED_BACK_HAND_RESERVED_WIDTH = 200.dp

internal fun fixedBackReservedWidth(handMode: Boolean): Dp =
    if (handMode) FIXED_BACK_HAND_RESERVED_WIDTH else FIXED_BACK_RESERVED_WIDTH

internal fun fixedBackTopBarHeight(handMode: Boolean): Dp =
    if (handMode) 68.dp else 54.dp

/**
 * 全应用统一坐标的固定左上角大号「返回」毛玻璃胶囊按钮：
 * - 始终固定在面板左上角 `(32dp, 22dp)`，绝不随页面滚动、托盘展开或目录层级变化而移动；
 * - 手柄模式为克制 `54dp × >=128dp` 胶囊；
 * - 手势追踪模式自动升级为 `68dp × >=172dp` 超大热区高亮胶囊（面积增大 ~70%、高对比描边与悬停反白），
 *   彻底抵消远场手追捏合漂移，一抬手一捏即中。
 */
@Composable
internal fun FixedTopLeftBackButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    label: String = "返回",
    enabled: Boolean = true
) {
    val handMode = LocalHandTrackingActive.current
    val hoverState = rememberSpatialHoverState()
    val hovered = enabled && hoverState.isHovered
    val pressed = enabled && hoverState.isPressed
    val shape = SpatialPalette.PillShape
    val bgColor = when {
        !enabled -> Color(0x88151A26)
        pressed -> SpatialPalette.SecondaryButtonPressedBg
        hovered -> SpatialPalette.PrimaryButtonBg
        handMode -> Color(0xF2222C42)
        else -> Color(0xE8161C2A)
    }
    val contentColor = when {
        !enabled -> SpatialPalette.TextMuted
        hovered && !pressed -> SpatialPalette.PrimaryButtonContent
        else -> SpatialPalette.TextPrimary
    }
    val buttonHeight = if (handMode) 68.dp else 54.dp
    val minWidth = if (handMode) 172.dp else 128.dp
    val horizontalPad = if (handMode) 28.dp else 22.dp
    val iconSize = if (handMode) 30.dp else 24.dp
    val textSize = if (handMode) 20.sp else 17.sp

    Row(
        modifier = modifier
            .height(buttonHeight)
            .widthIn(min = minWidth)
            .zIndex(20f)
            .spatialHoverScale(
                hovered = hovered,
                pressed = pressed,
                targetScale = if (handMode) 1.06f else 1.04f,
                pressedScale = 0.96f
            )
            .clip(shape)
            .background(bgColor)
            .border(
                width = when {
                    hovered -> if (handMode) 2.2.dp else 1.6.dp
                    handMode -> 1.5.dp
                    else -> 1.15.dp
                },
                brush = if (hovered || handMode) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
                shape = shape
            )
            .hoverable(hoverState.interactionSource, enabled = enabled)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                enabled = enabled,
                onClick = onClick
            )
            .padding(horizontal = horizontalPad),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = label,
            tint = contentColor,
            modifier = Modifier.size(iconSize)
        )
        Spacer(modifier = Modifier.width(if (handMode) 10.dp else 8.dp))
        Text(
            text = label,
            fontSize = textSize,
            fontWeight = FontWeight.Bold,
            color = contentColor,
            maxLines = 1
        )
    }
}

/**
 * 弹窗/抽屉右上角关闭按钮：
 * - 手柄模式保持紧凑圆形图标按钮；
 * - 手势追踪模式自动升级为大热区带文字「关闭」高对比度胶囊，避免远场捏合难以点中小圆叉。
 */
@Composable
internal fun SpatialModalCloseButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    label: String = "关闭",
    compactSize: Dp = 36.dp,
    compactIconSize: Dp = 18.dp,
    handHeight: Dp = 48.dp
) {
    val handMode = LocalHandTrackingActive.current
    if (!handMode) {
        SpatialGlassIconButton(
            icon = Icons.Rounded.Close,
            contentDescription = label,
            size = compactSize,
            iconSize = compactIconSize,
            shape = CircleShape,
            tint = SpatialPalette.TextSecondary,
            onClick = onClick,
            modifier = modifier
        )
        return
    }

    val hoverState = rememberSpatialHoverState()
    val hovered = hoverState.isHovered
    val pressed = hoverState.isPressed
    val shape = SpatialPalette.PillShape
    val bgColor = when {
        pressed -> SpatialPalette.SecondaryButtonPressedBg
        hovered -> SpatialPalette.PrimaryButtonBg
        else -> Color(0xEC242E44)
    }
    val contentColor = if (hovered && !pressed) {
        SpatialPalette.PrimaryButtonContent
    } else {
        SpatialPalette.TextPrimary
    }

    Row(
        modifier = modifier
            .height(handHeight)
            .widthIn(min = 108.dp)
            .spatialHoverScale(
                hovered = hovered,
                pressed = pressed,
                targetScale = 1.055f,
                pressedScale = 0.96f
            )
            .clip(shape)
            .background(bgColor)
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
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = Icons.Rounded.Close,
            contentDescription = label,
            tint = contentColor,
            modifier = Modifier.size(21.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            fontSize = 15.5.sp,
            fontWeight = FontWeight.Bold,
            color = contentColor,
            maxLines = 1
        )
    }
}

/**
 * 悬浮大号「回顶部」毛玻璃胶囊按钮（滚动超过首屏后从右下角浮现，VR 射线大热区一扫即中）。
 */
@Composable
internal fun FloatingScrollToTopButton(
    visible: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier.zIndex(20f),
        enter = fadeIn(tween(150)) + scaleIn(initialScale = 0.88f, animationSpec = tween(150)),
        exit = fadeOut(tween(120)) + scaleOut(targetScale = 0.88f, animationSpec = tween(120))
    ) {
        val hoverState = rememberSpatialHoverState()
        val hovered = hoverState.isHovered
        val pressed = hoverState.isPressed
        val shape = SpatialPalette.PillShape
        val bgColor = when {
            pressed -> SpatialPalette.SecondaryButtonPressedBg
            hovered -> SpatialPalette.PrimaryButtonBg
            else -> Color(0xEB182032)
        }
        val contentColor = if (hovered && !pressed) {
            SpatialPalette.PrimaryButtonContent
        } else {
            SpatialPalette.TextPrimary
        }

        Row(
            modifier = Modifier
                .height(64.dp)
                .widthIn(min = 152.dp)
                .spatialHoverScale(
                    hovered = hovered,
                    pressed = pressed,
                    targetScale = 1.05f,
                    pressedScale = 0.96f
                )
                .clip(shape)
                .background(bgColor)
                .border(
                    width = if (hovered) 1.7.dp else 1.25.dp,
                    brush = if (hovered) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
                    shape = shape
                )
                .hoverable(hoverState.interactionSource)
                .clickable(
                    interactionSource = hoverState.interactionSource,
                    indication = null,
                    onClick = onClick
                )
                .padding(horizontal = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowUp,
                contentDescription = "回到顶部",
                tint = contentColor,
                modifier = Modifier.size(30.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "回顶部",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = contentColor,
                maxLines = 1
            )
        }
    }
}

/**
 * 自然简体中文片长格式化。
 */
internal fun formatChineseDuration(ms: Long): String {
    val totalMinutes = (ms / 60_000L).coerceAtLeast(1L)
    val hours = totalMinutes / 60L
    val minutes = totalMinutes % 60L
    return when {
        hours > 0L && minutes > 0L -> "${hours}小时${minutes}分"
        hours > 0L -> "${hours}小时"
        else -> "${minutes}分钟"
    }
}

/**
 * 影片类型中文显示名称。
 */
internal fun formatMediaTypeChinese(type: MediaType): String = when (type) {
    MediaType.MOVIE -> "电影"
    MediaType.SERIES -> "剧集"
    MediaType.EPISODE -> "分集"
    MediaType.VIDEO -> "视频"
    MediaType.FOLDER -> "文件夹"
}

/**
 * 格式化时间戳为自然简体中文（用于显示上次扫描时间或实时刮削日志时刻）。
 */
internal fun formatChineseScanTimestamp(epochMs: Long): String {
    if (epochMs <= 0L) return "尚未扫描"
    val diffMs = (System.currentTimeMillis() - epochMs).coerceAtLeast(0L)
    val minutes = diffMs / 60_000L
    val hours = minutes / 60L
    return when {
        minutes < 1L -> "刚刚"
        minutes < 60L -> "${minutes} 分钟前"
        hours < 24L -> "${hours} 小时前"
        else -> chineseScanDateFormat.get()?.format(Date(epochMs)) ?: "尚未扫描"
    }
}

internal fun formatChineseClockTime(epochMs: Long): String {
    if (epochMs <= 0L) return "--:--"
    return chineseClockDateFormat.get()?.format(Date(epochMs)) ?: "--:--"
}

/**
 * 继续观看卡片的自然简体中文副标题。
 */
internal fun formatContinueWatchingMeta(item: MediaItem): String = buildString {
    if (!item.seriesName.isNullOrBlank()) {
        append(item.seriesName)
        if (item.seasonNumber != null && item.episodeNumber != null) {
            append(" · 第${item.seasonNumber}季 第${item.episodeNumber}集")
        }
    } else if (item.positionMs > 0L) {
        append("已看 ${formatTimeMs(item.positionMs)}")
        if (item.durationMs > 0L) {
            append(" / ${formatTimeMs(item.durationMs)}")
        }
    } else if (item.durationMs > 0L) {
        append(formatChineseDuration(item.durationMs))
    }
}
