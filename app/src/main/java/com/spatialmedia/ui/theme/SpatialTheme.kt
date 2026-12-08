package com.spatialmedia.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Apple visionOS / Apple TV+ 空间玻璃视觉体系：
 * - 沉静通透的烟熏黑曜石磨砂层级（`0xD8151923` / `0xCC1E2433` / Hover `0xE42B3346`），
 *   搭配柔和顶光镜面发丝边（`0x5EFFFFFF → 0x1EFFFFFF → 0x0CFFFFFF`）；
 * - 杜绝廉价霓虹、青蓝线框与噪杂边框，让影片海报与剧照成为唯一视觉主角；
 * - 圆润胶囊与悬浮饰件几何（`999.dp` 胶囊、`24.dp–32.dp` 浮层、`18.dp` 海报卡片）；
 * - 保留全部旧常量名并重映射至纯正 visionOS 空间玻璃色板，确保跨面板零断链。
 */
object SpatialPalette {
    // --- visionOS 沉静烟熏黑曜石磨砂层级 ---
    val ObsidianGlass = Color(0xD8151923)
    val ObsidianGlassElevated = Color(0xCC1E2433)
    val ElevatedGlass = Color(0xCC1E2433)
    val ObsidianCard = ElevatedGlass
    val ObsidianSurfaceSubtle = Color(0xB8181D29)
    val DeepGlass = Color(0xE011151E)
    val HoverGlass = Color(0xE42B3346)
    val PressedGlass = Color(0xEE353E54)
    val HudGlass = Color(0xDE151923)
    val OverlayScrim = Color(0x99080B12)
    val SegmentedTrackBg = Color(0xBD121620)

    // --- 柔和顶光镜面发丝描边 ---
    val GlassBorder = Color(0x2EFFFFFF)
    val GlassBorderSubtle = Color(0x1BFFFFFF)
    val GlassBorderActive = Color(0xEBFFFFFF)
    val DividerHairline = Color(0x1FFFFFFF)

    // --- visionOS 空间磨砂主画布（配合 ALPHA_BLEND + 真高斯模糊底光） ---
    val CanvasGlassBrush: Brush = Brush.verticalGradient(
        colors = listOf(
            Color(0xD81B212E),
            Color(0xD8151923),
            Color(0xE011151E)
        )
    )

    // 浮层与弹窗专用高洁净烟熏磨砂底（配合底层真高斯模糊，杜绝上下层透字）
    val ModalGlassBrush: Brush = Brush.verticalGradient(
        colors = listOf(
            Color(0xF51A202D),
            Color(0xF8151924),
            Color(0xFC10141E)
        )
    )

    // 底部播控与悬浮胶囊烟熏玻璃渐变
    val HudCapsuleBrush: Brush = Brush.verticalGradient(
        colors = listOf(
            Color(0xDE1C2230),
            Color(0xE8131722)
        )
    )

    val AmbientTopGlowBrush: Brush = Brush.verticalGradient(
        colors = listOf(
            Color(0x24FFFFFF),
            Color(0x0BFFFFFF),
            Color.Transparent
        )
    )

    // visionOS 经典顶光镜面折光发丝边
    val GlassRimBrush: Brush = Brush.verticalGradient(
        colors = listOf(
            Color(0x5EFFFFFF),
            Color(0x1EFFFFFF),
            Color(0x0CFFFFFF)
        )
    )

    val FocusRimBrush: Brush = Brush.verticalGradient(
        colors = listOf(
            Color(0xFAFFFFFF),
            Color(0xB8FFFFFF),
            Color(0x66FFFFFF)
        )
    )

    val CardHoverSheenBrush: Brush = Brush.verticalGradient(
        colors = listOf(
            Color(0x2BFFFFFF),
            Color(0x0DFFFFFF),
            Color.Transparent
        )
    )

    // --- Apple TV+ / visionOS 高对比洁净控件 ---
    val PrimaryButtonBg = Color(0xFFFFFFFF)
    val PrimaryButtonHoverBg = Color(0xFFFFFFFF)
    val PrimaryButtonPressedBg = Color(0xFFE2E5EE)
    val PrimaryButtonContent = Color(0xFF10131B)

    val SecondaryButtonBg = Color(0x24FFFFFF)
    val SecondaryButtonHoverBg = Color(0x38FFFFFF)
    val SecondaryButtonPressedBg = Color(0x47FFFFFF)

    val ActiveNavGlassBg = Color(0x2EFFFFFF)
    val HoverNavGlassBg = Color(0x1EFFFFFF)
    val PressedNavGlassBg = Color(0x38FFFFFF)

    // --- 徽章磨砂底 ---
    val BadgeGlassBg = Color(0xBF0E121B)
    val BadgeGlassBorder = Color(0x38FFFFFF)

    // --- 保留旧命名并重映射至克制纯白/银灰，杜绝一切廉价霓虹青紫 ---
    val LuminousCyan = Color(0xFFFFFFFF)
    val LuminousIndigo = Color(0xFFE0E4EE)
    val ElectricBlue = Color(0xFFF0F3FA)
    val VrBadgeViolet = Color(0xFFF0F3FA)

    // --- 高对比呼吸感排版色阶 ---
    val TextPrimary = Color(0xFFFFFFFF)
    val TextSecondary = Color(0xFFD0D6E3)
    val TextMuted = Color(0xFF9BA3B5)
    val TextSubtle = Color(0xFF7B8396)

    // --- 克制语义点缀色 ---
    val SuccessMint = Color(0xFF4ADE80)
    val WarningAmber = Color(0xFFFBBF24)
    val LockAccentAmber = Color(0xFFF6C667)
    val DangerRose = Color(0xFFF87171)
    val StarGold = Color(0xFFFACC15)

    // --- 4XVR 微进度胶囊语义高亮色 ---
    val MicroScrubForward = Color(0xFFE6F4FF)
    val MicroScrubBackward = Color(0xFFFFE5C2)

    // --- 极简纯白进度条 ---
    val ProgressActive = Color(0xFFFFFFFF)
    val ProgressTrack = Color(0x38FFFFFF)

    // --- visionOS 标准几何圆角 ---
    val PillShape = RoundedCornerShape(999.dp)
    val CardShape = RoundedCornerShape(18.dp)
    val SheetShape = RoundedCornerShape(28.dp)
    val OrnamentShape = RoundedCornerShape(32.dp)

    const val TabularNumbersFeature = "tnum"
}

private val SpatialDarkColorScheme = darkColorScheme(
    primary = SpatialPalette.PrimaryButtonBg,
    onPrimary = SpatialPalette.PrimaryButtonContent,
    primaryContainer = Color(0xFF2B3346),
    onPrimaryContainer = SpatialPalette.TextPrimary,
    secondary = Color(0xFFE0E4EE),
    onSecondary = Color(0xFF10131B),
    secondaryContainer = Color(0xFF222838),
    onSecondaryContainer = SpatialPalette.TextPrimary,
    tertiary = Color(0xFFC5CCD9),
    onTertiary = Color(0xFF10131B),
    background = Color.Transparent,
    onBackground = SpatialPalette.TextPrimary,
    surface = SpatialPalette.ObsidianGlass,
    onSurface = SpatialPalette.TextPrimary,
    surfaceVariant = SpatialPalette.ElevatedGlass,
    onSurfaceVariant = SpatialPalette.TextSecondary,
    outline = SpatialPalette.GlassBorder,
    outlineVariant = SpatialPalette.DividerHairline,
    error = SpatialPalette.DangerRose,
    onError = Color(0xFF2B0909)
)

/**
 * 针对 Meta Quest 3（700 dp/m @ 1.85m 沉浸大视口）精调的 Apple TV+ 编辑感清晰字体阶梯。
 */
private val SpatialTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 36.sp,
        lineHeight = 44.sp,
        letterSpacing = (-0.6).sp
    ),
    headlineLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 31.sp,
        lineHeight = 38.sp,
        letterSpacing = (-0.45).sp
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 26.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.3).sp
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.5.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.2).sp
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 19.sp,
        lineHeight = 25.sp,
        letterSpacing = (-0.15).sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.5.sp,
        lineHeight = 22.sp
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 15.sp,
        lineHeight = 20.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 16.5.sp,
        lineHeight = 25.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.5.sp,
        lineHeight = 19.5.sp
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 19.sp,
        letterSpacing = 0.05.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 13.5.sp,
        lineHeight = 17.5.sp,
        letterSpacing = 0.1.sp
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 15.5.sp,
        letterSpacing = 0.15.sp
    )
)

private val SpatialShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(30.dp)
)

@Composable
fun SpatialCinemaTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = SpatialDarkColorScheme,
        typography = SpatialTypography,
        shapes = SpatialShapes,
        content = content
    )
}
