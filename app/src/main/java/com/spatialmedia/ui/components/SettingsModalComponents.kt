package com.spatialmedia.ui.components

import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.method.PasswordTransformationMethod
import android.text.method.SingleLineTransformationMethod
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Vrpano
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.spatialmedia.data.scraper.AiTokenBudgetState
import com.spatialmedia.data.scraper.ScrapePhase
import com.spatialmedia.domain.AppSecretsConfig
import com.spatialmedia.domain.ControllerAntiDriftConfig
import com.spatialmedia.domain.ParsedServerAddress
import com.spatialmedia.domain.ServerAddressHelper
import com.spatialmedia.domain.ServerConfig
import com.spatialmedia.domain.ServerConnectionStatus
import com.spatialmedia.domain.SourceType
import com.spatialmedia.domain.WebDavScanPolicy
import com.spatialmedia.ui.state.CinemaUiState
import com.spatialmedia.ui.state.WebDavSettingsTargetPolicy
import com.spatialmedia.ui.theme.SpatialPalette
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private val PIN_KEYPAD_ROWS = listOf(
    listOf("1", "2", "3"),
    listOf("4", "5", "6"),
    listOf("7", "8", "9")
)

private val SubtitlePreviewCardBgBrush = Brush.verticalGradient(
    colors = listOf(
        Color(0xFF1A1F2B),
        Color(0xFF11151E),
        Color(0xFF0A0D14)
    )
)

private enum class SettingsTab(val label: String, val icon: ImageVector) {
    SOURCES("媒体源与隐私", Icons.Rounded.Dns),
    SCRAPER("刮削与扫描", Icons.Rounded.AutoAwesome),
    VOICE("语音搜索", Icons.Rounded.Mic),
    CONTROLS("界面与操控", Icons.Rounded.Tune),
    SUBTITLES("字幕偏好", Icons.Rounded.Subtitles),
    DIAGNOSTICS("诊断日志", Icons.Rounded.BugReport)
}

/**
 * 未配置媒体源时的干净中文接入引导页（严禁内置任何假片库 / Demo 入口）。
 */
@Composable
internal fun EmptyServerOnboardingView(
    state: CinemaUiState,
    onToggleLanImport: () -> Unit,
    onOpenSettings: () -> Unit,
    onDismissStatus: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 44.dp, vertical = 32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 1220.dp),
            verticalArrangement = Arrangement.spacedBy(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (!state.statusMessage.isNullOrBlank()) {
                SpatialStatusBanner(
                    message = state.statusMessage,
                    onDismiss = onDismissStatus
                )
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(60.dp)
                        .clip(CircleShape)
                        .background(SpatialPalette.PrimaryButtonBg)
                        .border(1.dp, Color(0x66FFFFFF), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Vrpano,
                        contentDescription = null,
                        tint = SpatialPalette.PrimaryButtonContent,
                        modifier = Modifier.size(31.dp)
                    )
                }

                Text(
                    text = "欢迎使用 MiruEX",
                    style = MaterialTheme.typography.displaySmall,
                    color = SpatialPalette.TextPrimary,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = "尚未连接任何私人片源。请选择局域网网页快速导入，或在头显内手动添加你的 Emby 或 WebDAV 媒体源。",
                    style = MaterialTheme.typography.bodyLarge,
                    color = SpatialPalette.TextSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.widthIn(max = 680.dp)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(22.dp),
                verticalAlignment = Alignment.Top
            ) {
                // 主卡：局域网网页导入（推荐）
                val lanHover = rememberSpatialHoverState()
                val lanActive = state.lanServerUrl != null
                val lanShape = RoundedCornerShape(26.dp)
                Column(
                    modifier = Modifier
                        .weight(1.18f)
                        .spatialHoverScale(
                            hovered = lanHover.isHovered,
                            pressed = lanHover.isPressed,
                            targetScale = 1.018f,
                            pressedScale = 0.99f
                        )
                        .clip(lanShape)
                        .background(
                            if (lanHover.isHovered) SpatialPalette.HoverGlass else SpatialPalette.ElevatedGlass
                        )
                        .border(
                            width = if (lanHover.isHovered || lanActive) 1.3.dp else 0.95.dp,
                            brush = if (lanHover.isHovered) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
                            shape = lanShape
                        )
                        .hoverable(lanHover.interactionSource)
                        .padding(26.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(SpatialPalette.SecondaryButtonBg),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.QrCode2,
                                contentDescription = null,
                                tint = SpatialPalette.TextPrimary,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "局域网网页导入",
                                style = MaterialTheme.typography.titleLarge,
                                color = SpatialPalette.TextPrimary
                            )
                            Text(
                                text = "推荐使用 · 手机或电脑直接粘贴配置",
                                fontSize = 12.5.sp,
                                color = SpatialPalette.TextSecondary
                            )
                        }
                        if (lanActive) {
                            Surface(
                                shape = SpatialPalette.PillShape,
                                color = SpatialPalette.SuccessMint.copy(alpha = 0.14f),
                                border = BorderStroke(0.9.dp, SpatialPalette.SuccessMint.copy(alpha = 0.55f))
                            ) {
                                Text(
                                    text = "运行中",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = SpatialPalette.SuccessMint,
                                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }

                    Text(
                        text = "在头显开启临时本地网页，同一 Wi-Fi 下用手机或电脑浏览器打开即可快速粘贴 Emby / WebDAV 地址、账密、TMDB 密钥与自定义 User-Agent。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = SpatialPalette.TextSecondary
                    )

                    if (state.lanServerUrl != null) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            color = SpatialPalette.DeepGlass,
                            border = BorderStroke(1.dp, SpatialPalette.SuccessMint.copy(alpha = 0.5f))
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "请在手机或电脑浏览器访问：",
                                    fontSize = 12.sp,
                                    color = SpatialPalette.TextMuted
                                )
                                Text(
                                    text = state.lanServerUrl,
                                    fontSize = 16.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold,
                                    color = SpatialPalette.SuccessMint
                                )
                            }
                        }
                    }

                    if (lanActive) {
                        SpatialSecondaryGlassButton(
                            text = "关闭局域网导入服务",
                            icon = Icons.Rounded.Close,
                            accentColor = SpatialPalette.DangerRose,
                            containerColor = SpatialPalette.DangerRose.copy(alpha = 0.14f),
                            hoverContainerColor = SpatialPalette.DangerRose.copy(alpha = 0.24f),
                            onClick = onToggleLanImport
                        )
                    } else {
                        SpatialPrimaryButton(
                            text = "开启局域网网页导入",
                            icon = Icons.Rounded.QrCode2,
                            onClick = onToggleLanImport
                        )
                    }
                }

                // 次卡：手动添加媒体源
                val manualHover = rememberSpatialHoverState()
                val manualShape = RoundedCornerShape(26.dp)
                Column(
                    modifier = Modifier
                        .weight(0.88f)
                        .spatialHoverScale(
                            hovered = manualHover.isHovered,
                            pressed = manualHover.isPressed,
                            targetScale = 1.018f,
                            pressedScale = 0.99f
                        )
                        .clip(manualShape)
                        .background(
                            if (manualHover.isHovered) SpatialPalette.HoverGlass else SpatialPalette.ElevatedGlass
                        )
                        .border(
                            width = if (manualHover.isHovered) 1.3.dp else 0.95.dp,
                            brush = if (manualHover.isHovered) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
                            shape = manualShape
                        )
                        .hoverable(manualHover.interactionSource)
                        .padding(26.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(SpatialPalette.SecondaryButtonBg),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = null,
                                tint = SpatialPalette.TextPrimary,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Column {
                            Text(
                                text = "手动添加 Emby / WebDAV",
                                style = MaterialTheme.typography.titleLarge,
                                color = SpatialPalette.TextPrimary
                            )
                            Text(
                                text = "支持 302 STRM 直连与标准媒体库刮削",
                                fontSize = 12.5.sp,
                                color = SpatialPalette.TextMuted
                            )
                        }
                    }

                    Text(
                        text = "直接在头显内填写服务器地址、端口、账号与自定义请求头，自动预填局域网网段，并支持系统键盘顺序跳焦。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = SpatialPalette.TextSecondary
                    )

                    Spacer(modifier = Modifier.height(6.dp))

                    SpatialSecondaryGlassButton(
                        text = "打开服务器配置",
                        icon = Icons.Rounded.Dns,
                        onClick = onOpenSettings
                    )
                }
            }

            Surface(
                shape = SpatialPalette.PillShape,
                color = SpatialPalette.ObsidianSurfaceSubtle,
                border = BorderStroke(0.8.dp, SpatialPalette.GlassBorderSubtle)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = null,
                        tint = SpatialPalette.TextMuted,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = "所有服务器地址、账密与 TMDB/AI 密钥均通过本机 Android Keystore 加密存储，开发者不收集任何数据。",
                        fontSize = 13.sp,
                        color = SpatialPalette.TextMuted
                    )
                }
            }
        }
    }
}

/**
 * 空间磨砂玻璃 4 位隐私密码解锁弹窗（导出供 PosterWallPanel 最顶层叠加）：
 * - 输入满 4 位数字自动提交校验；
 * - 3×4 VR 友好大尺寸圆形按键（`58.dp`），悬停镜面高亮；
 * - 密码错误时展示柔和珊瑚红提示并自动重置圆点等待重输。
 */
@Composable
internal fun PrivacyPinUnlockModal(
    targetServerName: String?,
    errorMessage: String?,
    onSubmitPin: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var enteredPin by remember { mutableStateOf("") }
    var isSubmitting by remember { mutableStateOf(false) }
    val latestOnSubmitPin by rememberUpdatedState(onSubmitPin)

    // 输满 4 位后短暂停留让第 4 颗圆点点亮，随后自动提交并清零（支持连续错误重试）
    LaunchedEffect(enteredPin) {
        if (enteredPin.length == 4 && !isSubmitting) {
            isSubmitting = true
            try {
                val candidate = enteredPin
                delay(110L)
                latestOnSubmitPin(candidate)
                delay(140L)
                enteredPin = ""
            } finally {
                isSubmitting = false
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(SpatialPalette.OverlayScrim)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}
            )
            .padding(horizontal = 36.dp, vertical = 24.dp),
        contentAlignment = Alignment.Center
    ) {
        val modalShape = RoundedCornerShape(30.dp)
        Box(
            modifier = Modifier
                .widthIn(min = 420.dp, max = 480.dp)
                .clip(modalShape)
                .background(SpatialPalette.ModalGlassBrush)
                .border(1.15.dp, SpatialPalette.GlassRimBrush, modalShape)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(100.dp)
                    .align(Alignment.TopCenter)
                    .background(SpatialPalette.AmbientTopGlowBrush)
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 32.dp, vertical = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(CircleShape)
                        .background(SpatialPalette.LockAccentAmber.copy(alpha = 0.14f))
                        .border(1.1.dp, SpatialPalette.LockAccentAmber.copy(alpha = 0.55f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = null,
                        tint = SpatialPalette.LockAccentAmber,
                        modifier = Modifier.size(26.dp)
                    )
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "输入 4 位隐私密码",
                        style = MaterialTheme.typography.headlineMedium,
                        color = SpatialPalette.TextPrimary,
                        textAlign = TextAlign.Center
                    )
                    if (!targetServerName.isNullOrBlank()) {
                        Surface(
                            shape = SpatialPalette.PillShape,
                            color = SpatialPalette.ElevatedGlass,
                            border = BorderStroke(0.8.dp, SpatialPalette.GlassBorder)
                        ) {
                            Text(
                                text = "解锁来源：$targetServerName",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = SpatialPalette.TextPrimary,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                            )
                        }
                    }
                    Text(
                        text = "解锁一次后，本次会话内所有已锁来源均畅通访问，关闭应用后自动重新上锁",
                        style = MaterialTheme.typography.bodySmall,
                        color = SpatialPalette.TextSecondary,
                        textAlign = TextAlign.Center
                    )
                }

                // 4 颗发光 PIN 圆点指示器
                PinDotsRow(
                    filledCount = enteredPin.length,
                    isError = !errorMessage.isNullOrBlank() && enteredPin.isEmpty()
                )

                // 错误提示占位（保持布局高度稳定不跳动）
                Box(
                    modifier = Modifier.height(20.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (!errorMessage.isNullOrBlank()) {
                        Text(
                            text = errorMessage,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = SpatialPalette.DangerRose,
                            textAlign = TextAlign.Center
                        )
                    }
                }

                // 3×4 VR 友好圆形数字键盘（58.dp 大按钮）
                PinNumericKeypad(
                    keySize = 58.dp,
                    enabled = !isSubmitting,
                    onDigit = { digit ->
                        if (enteredPin.length < 4) {
                            enteredPin += digit
                        }
                    },
                    onClear = { enteredPin = "" },
                    onBackspace = {
                        if (enteredPin.isNotEmpty()) {
                            enteredPin = enteredPin.dropLast(1)
                        }
                    }
                )

                Spacer(modifier = Modifier.height(2.dp))

                SpatialSecondaryGlassButton(
                    text = "取消",
                    height = 44.dp,
                    horizontalPadding = 32.dp,
                    onClick = onDismiss
                )
            }
        }
    }
}

@Composable
private fun PinDotsRow(
    filledCount: Int,
    isError: Boolean = false
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        repeat(4) { index ->
            val filled = index < filledCount
            val dotColorState = animateColorAsState(
                targetValue = when {
                    filled -> Color.White
                    isError -> SpatialPalette.DangerRose.copy(alpha = 0.35f)
                    else -> Color(0x1FFFFFFF)
                },
                animationSpec = tween(120),
                label = "pinDotFill"
            )
            val borderColor = when {
                filled -> Color.White
                isError -> SpatialPalette.DangerRose
                else -> Color(0x55FFFFFF)
            }
            Box(
                modifier = Modifier
                    .size(16.dp)
                    .clip(CircleShape)
                    .drawBehind { drawRect(dotColorState.value) }
                    .border(1.4.dp, borderColor, CircleShape)
            )
        }
    }
}

@Composable
private fun PinNumericKeypad(
    keySize: Dp,
    enabled: Boolean,
    onDigit: (String) -> Unit,
    onClear: () -> Unit,
    onBackspace: () -> Unit
) {
    val rows = PIN_KEYPAD_ROWS
    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        rows.forEach { rowDigits ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                rowDigits.forEach { digit ->
                    PinCircleKey(
                        size = keySize,
                        label = digit,
                        enabled = enabled,
                        onClick = { onDigit(digit) }
                    )
                }
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PinCircleKey(
                size = keySize,
                label = "清空",
                isAux = true,
                enabled = enabled,
                onClick = onClear
            )
            PinCircleKey(
                size = keySize,
                label = "0",
                enabled = enabled,
                onClick = { onDigit("0") }
            )
            PinCircleKey(
                size = keySize,
                icon = Icons.AutoMirrored.Rounded.Backspace,
                contentDescription = "退格",
                isAux = true,
                enabled = enabled,
                onClick = onBackspace
            )
        }
    }
}

@Composable
private fun PinCircleKey(
    size: Dp,
    label: String? = null,
    icon: ImageVector? = null,
    contentDescription: String? = null,
    isAux: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val hovered = hoverState.isHovered && enabled
    val pressed = hoverState.isPressed && enabled
    val bgColorState = animateColorAsState(
        targetValue = when {
            pressed -> SpatialPalette.PrimaryButtonBg
            hovered -> SpatialPalette.HoverGlass
            isAux -> SpatialPalette.ObsidianSurfaceSubtle
            else -> SpatialPalette.ElevatedGlass
        },
        animationSpec = tween(100),
        label = "pinKeyBg"
    )
    val contentColor = when {
        pressed -> SpatialPalette.PrimaryButtonContent
        isAux && !hovered -> SpatialPalette.TextSecondary
        else -> SpatialPalette.TextPrimary
    }

    Box(
        modifier = Modifier
            .size(size)
            .spatialHoverScale(
                hovered = hovered,
                pressed = pressed,
                targetScale = 1.05f,
                pressedScale = 0.94f
            )
            .clip(CircleShape)
            .drawBehind { drawRect(bgColorState.value) }
            .border(
                width = if (hovered) 1.3.dp else 0.9.dp,
                brush = if (hovered) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
                shape = CircleShape
            )
            .hoverable(hoverState.interactionSource, enabled = enabled)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                enabled = enabled,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = contentColor,
                modifier = Modifier.size(if (size >= 54.dp) 21.dp else 18.dp)
            )
        } else if (label != null) {
            Text(
                text = label,
                fontSize = if (isAux) 13.sp else if (size >= 54.dp) 22.sp else 18.sp,
                fontWeight = if (isAux) FontWeight.Medium else FontWeight.SemiBold,
                style = tabularNumberStyle(MaterialTheme.typography.titleLarge),
                color = contentColor,
                maxLines = 1
            )
        }
    }
}

/**
 * 空间玻璃设置弹窗（`30.dp` 圆角 + 清晰分组页签：媒体源与隐私 / 刮削与扫描 / 语音搜索 / 界面与操控 / 字幕偏好 / 诊断日志）。
 * 100% 完整保留 NativeSettingsField（AndroidView EditText）在 Meta Quest 3 唤起虚拟键盘不失焦实现。
 */
@Composable
internal fun SettingsOverlayModal(
    state: CinemaUiState,
    onClose: () -> Unit,
    onAddOrUpdateServer: (
        id: String?,
        name: String,
        baseUrl: String,
        username: String,
        password: String,
        accessToken: String,
        userId: String,
        customUserAgent: String,
        sourceType: SourceType
    ) -> Unit,
    onSaveServerOnly: (
        id: String?,
        name: String,
        baseUrl: String,
        username: String,
        password: String,
        accessToken: String,
        userId: String,
        customUserAgent: String,
        sourceType: SourceType
    ) -> Unit,
    onClearServerFormNotice: () -> Unit,
    onSwitchServer: (String) -> Unit,
    onDeleteServer: (String) -> Unit,
    onToggleLanImport: () -> Unit,
    onUpdateSubtitleFontSize: (Float) -> Unit,
    onUpdateSubtitleBgAlpha: (Float) -> Unit,
    onUpdateSubtitleDistance: (Float) -> Unit = {},
    onUpdateSubtitleVerticalOffset: (Float) -> Unit = {},
    onExportRedactedLog: () -> Unit,
    onSaveScraperSettings: (
        tmdbApiKey: String,
        aiBaseUrl: String,
        aiModel: String,
        aiApiKey: String
    ) -> Unit = { _, _, _, _ -> },
    onClearScraperNotice: () -> Unit = {},
    onTriggerWebDavRescrape: (forceRescrape: Boolean, serverId: String?, libraryId: String?) -> Unit = { _, _, _ -> },
    onUpdateWebDavScanPolicy: (policy: WebDavScanPolicy, serverId: String?) -> Unit = { _, _ -> },
    onTriggerWebDavScan: (forceRefresh: Boolean, serverId: String?, libraryId: String?) -> Unit = { _, _, _ -> },
    onToggleWholeWebDavAsLibrary: (serverId: String?) -> Unit = {},
    onCancelActiveTask: () -> Unit = {},
    onClearWebDavCache: (serverId: String?) -> Unit = {},
    onOpenScrapeDetailSheet: () -> Unit = {},
    onSetPrivacyPin: (String) -> Boolean = { false },
    onRemovePrivacyPin: () -> Boolean = { false },
    onRelockPrivacySession: () -> Unit = {},
    onToggleServerLocked: (String) -> Unit = {},
    onRequestUnlockServer: (String?) -> Unit = {},
    onUpdateControllerAntiDrift: (ControllerAntiDriftConfig) -> Unit = {},
    onSetHandMicrogesturesEnabled: (Boolean) -> Unit = {},
    onSetHideControllersDuringPlayback: (Boolean) -> Unit = {},
    onUpdateBrowserDistance: (Float) -> Unit = {},
    onUpdateBrowserScale: (Float) -> Unit = {},
    onResetBrowserDisplay: () -> Unit = {},
    onSaveVoiceAsrSettings: (appId: String, accessToken: String, resourceId: String) -> Unit = { _, _, _ -> },
    onTestVoiceAsrConnection: (appId: String, accessToken: String, resourceId: String) -> Unit = { _, _, _ -> },
    onClearVoiceAsrNotice: () -> Unit = {}
) {
    var activeTab by remember { mutableStateOf(SettingsTab.SOURCES) }

    val defaultSubnet = state.localSubnetPrefix.ifBlank { "192.168.1." }
    var editingId by remember { mutableStateOf<String?>(null) }
    var sourceType by remember { mutableStateOf(SourceType.EMBY) }
    var scheme by remember { mutableStateOf("http") }
    var hostText by remember { mutableStateOf(defaultSubnet) }
    var port by remember { mutableStateOf(ParsedServerAddress.DEFAULT_EMBY_PORT) }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var accessToken by remember { mutableStateOf("") }
    var userId by remember { mutableStateOf("") }
    var customUserAgent by remember { mutableStateOf(ServerConfig.DEFAULT_USER_AGENT) }
    var localValidationError by remember { mutableStateOf<String?>(null) }

    var tmdbApiKeyInput by remember(state.tmdbApiKey) { mutableStateOf(state.tmdbApiKey) }
    var aiBaseUrlInput by remember(state.aiBaseUrl) { mutableStateOf(state.aiBaseUrl) }
    var aiModelInput by remember(state.aiModel) { mutableStateOf(state.aiModel) }
    var aiApiKeyInput by remember(state.aiApiKey) { mutableStateOf(state.aiApiKey) }
    var volcAppIdInput by remember(state.volcAsrAppId) { mutableStateOf(state.volcAsrAppId) }
    var volcTokenInput by remember(state.volcAsrAccessToken) { mutableStateOf(state.volcAsrAccessToken) }
    var volcResourceIdInput by remember(state.volcAsrResourceId) {
        mutableStateOf(state.volcAsrResourceId.ifBlank { AppSecretsConfig.DEFAULT_VOLC_ASR_RESOURCE_ID })
    }

    LaunchedEffect(state.localSubnetPrefix) {
        val detected = state.localSubnetPrefix
        if (editingId == null && detected.isNotBlank() &&
            (hostText.isBlank() || hostText == "192.168.1.")
        ) {
            hostText = detected
        }
    }

    val hostInputRef = remember { mutableStateOf<EditText?>(null) }
    val portInputRef = remember { mutableStateOf<EditText?>(null) }
    val userInputRef = remember { mutableStateOf<EditText?>(null) }
    val passInputRef = remember { mutableStateOf<EditText?>(null) }
    val nameInputRef = remember { mutableStateOf<EditText?>(null) }
    val uaInputRef = remember { mutableStateOf<EditText?>(null) }

    fun focusNativeField(ref: EditText?) {
        ref?.post {
            ref.requestFocus()
            ref.setSelection(ref.text?.length ?: 0)
        }
    }

    fun resetFormToNew() {
        editingId = null
        sourceType = SourceType.EMBY
        scheme = "http"
        hostText = defaultSubnet
        port = ParsedServerAddress.DEFAULT_EMBY_PORT
        username = ""
        password = ""
        name = ""
        accessToken = ""
        userId = ""
        customUserAgent = ServerConfig.DEFAULT_USER_AGENT
        localValidationError = null
        onClearServerFormNotice()
    }

    fun loadServerIntoForm(srv: ServerConfig) {
        val parsed = ServerAddressHelper.parseBaseUrl(srv.baseUrl)
        editingId = srv.id
        sourceType = srv.type
        scheme = parsed.scheme
        hostText = parsed.host
        port = parsed.port
        name = srv.name
        username = srv.username
        password = srv.password
        accessToken = srv.accessToken
        userId = srv.userId
        customUserAgent = srv.customUserAgent
        localValidationError = null
        onClearServerFormNotice()
    }

    fun submitServer(connectNow: Boolean) {
        val composed = ServerAddressHelper.composeBaseUrl(scheme, hostText, port)
        val builtUrl = composed.getOrElse { err ->
            localValidationError = err.message ?: "服务器地址格式无效"
            return
        }
        localValidationError = null
        if (connectNow) {
            onAddOrUpdateServer(
                editingId,
                name,
                builtUrl,
                username,
                password,
                accessToken,
                userId,
                customUserAgent,
                sourceType
            )
        } else {
            onSaveServerOnly(
                editingId,
                name,
                builtUrl,
                username,
                password,
                accessToken,
                userId,
                customUserAgent,
                sourceType
            )
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(SpatialPalette.OverlayScrim)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}
            )
            .padding(horizontal = 42.dp, vertical = 32.dp),
        contentAlignment = Alignment.Center
    ) {
        val modalShape = RoundedCornerShape(30.dp)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 1620.dp)
                .clip(modalShape)
                .background(SpatialPalette.ModalGlassBrush)
                .border(1.15.dp, SpatialPalette.GlassRimBrush, modalShape)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(120.dp)
                    .align(Alignment.TopCenter)
                    .background(SpatialPalette.AmbientTopGlowBrush)
            )

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 36.dp, vertical = 26.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                // 弹窗顶栏：标题 + visionOS 胶囊分段页签 + 关闭
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Text(
                        text = "设置",
                        style = MaterialTheme.typography.headlineMedium,
                        color = SpatialPalette.TextPrimary
                    )

                    Spacer(modifier = Modifier.width(4.dp))

                    Surface(
                        shape = SpatialPalette.PillShape,
                        color = SpatialPalette.SegmentedTrackBg,
                        border = BorderStroke(0.9.dp, SpatialPalette.GlassRimBrush)
                    ) {
                        Row(
                            modifier = Modifier
                                .horizontalScroll(rememberScrollState())
                                .padding(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            SettingsTab.entries.forEach { tab ->
                                val showDot = when (tab) {
                                    SettingsTab.SOURCES -> state.lanServerUrl != null
                                    SettingsTab.VOICE -> state.volcAsrAccessToken.isNotBlank()
                                    SettingsTab.CONTROLS -> state.controllerAntiDrift.let {
                                        (it.leftEnabled && it.leftDeadzonePercent > 0) ||
                                            (it.rightEnabled && it.rightDeadzonePercent > 0)
                                    }
                                    else -> false
                                }
                                SettingsTabPill(
                                    tab = tab,
                                    selected = activeTab == tab,
                                    badgeDot = showDot,
                                    onClick = { activeTab = tab }
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.weight(1f))

                    val handMode = LocalHandTrackingActive.current
                    SpatialSecondaryGlassButton(
                        text = "关闭",
                        icon = Icons.Rounded.Close,
                        height = if (handMode) 56.dp else 42.dp,
                        horizontalPadding = if (handMode) 26.dp else 18.dp,
                        containerColor = if (handMode) Color(0xEC242E44) else SpatialPalette.SecondaryButtonBg,
                        onClick = onClose
                    )
                }

                HorizontalDivider(color = SpatialPalette.DividerHairline)

                Box(modifier = Modifier.weight(1f)) {
                    when (activeTab) {
                        SettingsTab.SOURCES -> {
                            SourcesSettingsTab(
                                state = state,
                                defaultSubnet = defaultSubnet,
                                editingId = editingId,
                                sourceType = sourceType,
                                scheme = scheme,
                                hostText = hostText,
                                port = port,
                                username = username,
                                password = password,
                                name = name,
                                customUserAgent = customUserAgent,
                                localValidationError = localValidationError,
                                onSourceTypeChange = { nextType ->
                                    sourceType = nextType
                                    if (editingId == null) {
                                        port = if (nextType == SourceType.WEBDAV) {
                                            "5244"
                                        } else {
                                            ParsedServerAddress.DEFAULT_EMBY_PORT
                                        }
                                    }
                                    localValidationError = null
                                },
                                onSchemeChange = {
                                    scheme = it
                                    localValidationError = null
                                },
                                onHostChange = {
                                    hostText = it
                                    localValidationError = null
                                },
                                onPortChange = {
                                    port = it.filter { ch -> ch.isDigit() }.take(5)
                                    localValidationError = null
                                },
                                onUsernameChange = { username = it },
                                onPasswordChange = { password = it },
                                onNameChange = { name = it },
                                onUserAgentChange = { customUserAgent = it },
                                onFocusHost = { focusNativeField(hostInputRef.value) },
                                onFocusPort = { focusNativeField(portInputRef.value) },
                                onFocusUser = { focusNativeField(userInputRef.value) },
                                onFocusPass = { focusNativeField(passInputRef.value) },
                                onFocusName = { focusNativeField(nameInputRef.value) },
                                onFocusUa = { focusNativeField(uaInputRef.value) },
                                onHostRefReady = { hostInputRef.value = it },
                                onPortRefReady = { portInputRef.value = it },
                                onUserRefReady = { userInputRef.value = it },
                                onPassRefReady = { passInputRef.value = it },
                                onNameRefReady = { nameInputRef.value = it },
                                onUaRefReady = { uaInputRef.value = it },
                                onHostRefRelease = { if (hostInputRef.value === it) hostInputRef.value = null },
                                onPortRefRelease = { if (portInputRef.value === it) portInputRef.value = null },
                                onUserRefRelease = { if (userInputRef.value === it) userInputRef.value = null },
                                onPassRefRelease = { if (passInputRef.value === it) passInputRef.value = null },
                                onNameRefRelease = { if (nameInputRef.value === it) nameInputRef.value = null },
                                onUaRefRelease = { if (uaInputRef.value === it) uaInputRef.value = null },
                                onSubmitConnect = { submitServer(connectNow = true) },
                                onSubmitSaveOnly = { submitServer(connectNow = false) },
                                onResetForm = { resetFormToNew() },
                                onEditServer = { loadServerIntoForm(it) },
                                onSwitchServer = onSwitchServer,
                                onDeleteServer = { id ->
                                    if (editingId == id) resetFormToNew()
                                    onDeleteServer(id)
                                },
                                onToggleLanImport = onToggleLanImport,
                                onSetPrivacyPin = onSetPrivacyPin,
                                onRemovePrivacyPin = onRemovePrivacyPin,
                                onRelockPrivacySession = onRelockPrivacySession,
                                onToggleServerLocked = onToggleServerLocked,
                                onRequestUnlockServer = onRequestUnlockServer
                            )
                        }

                        SettingsTab.SCRAPER -> {
                            ScraperSettingsTab(
                                state = state,
                                tmdbApiKey = tmdbApiKeyInput,
                                aiBaseUrl = aiBaseUrlInput,
                                aiModel = aiModelInput,
                                aiApiKey = aiApiKeyInput,
                                onTmdbApiKeyChange = {
                                    tmdbApiKeyInput = it
                                    onClearScraperNotice()
                                },
                                onAiBaseUrlChange = {
                                    aiBaseUrlInput = it
                                    onClearScraperNotice()
                                },
                                onAiModelChange = {
                                    aiModelInput = it
                                    onClearScraperNotice()
                                },
                                onAiApiKeyChange = {
                                    aiApiKeyInput = it
                                    onClearScraperNotice()
                                },
                                onSave = {
                                    onSaveScraperSettings(
                                        tmdbApiKeyInput,
                                        aiBaseUrlInput,
                                        aiModelInput,
                                        aiApiKeyInput
                                    )
                                },
                                onIncrementalRescrape = { srvId, libId ->
                                    onTriggerWebDavRescrape(false, srvId, libId)
                                },
                                onForceRescrape = { srvId, libId ->
                                    onTriggerWebDavRescrape(true, srvId, libId)
                                },
                                onUpdateWebDavScanPolicy = onUpdateWebDavScanPolicy,
                                onTriggerWebDavScan = onTriggerWebDavScan,
                                onToggleWholeWebDavAsLibrary = onToggleWholeWebDavAsLibrary,
                                onCancelActiveTask = onCancelActiveTask,
                                onClearWebDavCache = onClearWebDavCache,
                                onOpenScrapeDetailSheet = onOpenScrapeDetailSheet
                            )
                        }

                        SettingsTab.VOICE -> {
                            VoiceSearchSettingsTab(
                                state = state,
                                appId = volcAppIdInput,
                                accessToken = volcTokenInput,
                                resourceId = volcResourceIdInput,
                                onAppIdChange = {
                                    volcAppIdInput = it
                                    onClearVoiceAsrNotice()
                                },
                                onAccessTokenChange = {
                                    volcTokenInput = it
                                    onClearVoiceAsrNotice()
                                },
                                onResourceIdChange = {
                                    volcResourceIdInput = it
                                    onClearVoiceAsrNotice()
                                },
                                onSave = {
                                    onSaveVoiceAsrSettings(volcAppIdInput, volcTokenInput, volcResourceIdInput)
                                },
                                onTestConnection = {
                                    onTestVoiceAsrConnection(volcAppIdInput, volcTokenInput, volcResourceIdInput)
                                },
                                onToggleLanImport = onToggleLanImport
                            )
                        }

                        SettingsTab.CONTROLS -> {
                            ControllerAntiDriftTab(
                                config = state.controllerAntiDrift,
                                handMicrogesturesEnabled = state.handMicrogesturesEnabled,
                                hideControllersDuringPlayback = state.hideControllersDuringPlayback,
                                browserDistanceMeters = state.browserDistanceMeters,
                                browserScale = state.browserScale,
                                browserYawDeg = state.browserYawDeg,
                                browserPitchDeg = state.browserPitchDeg,
                                onUpdateConfig = onUpdateControllerAntiDrift,
                                onSetHandMicrogesturesEnabled = onSetHandMicrogesturesEnabled,
                                onSetHideControllersDuringPlayback = onSetHideControllersDuringPlayback,
                                onUpdateBrowserDistance = onUpdateBrowserDistance,
                                onUpdateBrowserScale = onUpdateBrowserScale,
                                onResetBrowserDisplay = onResetBrowserDisplay
                            )
                        }

                        SettingsTab.SUBTITLES -> {
                            SubtitlesPreferencesTab(
                                state = state,
                                onUpdateSubtitleFontSize = onUpdateSubtitleFontSize,
                                onUpdateSubtitleBgAlpha = onUpdateSubtitleBgAlpha,
                                onUpdateSubtitleDistance = onUpdateSubtitleDistance,
                                onUpdateSubtitleVerticalOffset = onUpdateSubtitleVerticalOffset
                            )
                        }

                        SettingsTab.DIAGNOSTICS -> {
                            DiagnosticsLogTab(
                                logPreview = state.redactedLogPreview,
                                onExportRedactedLog = onExportRedactedLog
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsTabPill(
    tab: SettingsTab,
    selected: Boolean,
    badgeDot: Boolean,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val bgColorState = animateColorAsState(
        targetValue = when {
            selected -> SpatialPalette.PrimaryButtonBg
            hoverState.isPressed -> SpatialPalette.PressedNavGlassBg
            hoverState.isHovered -> SpatialPalette.HoverNavGlassBg
            else -> Color.Transparent
        },
        animationSpec = tween(120),
        label = "settingsTabBg"
    )
    val contentColor = when {
        selected -> SpatialPalette.PrimaryButtonContent
        hoverState.isHovered -> SpatialPalette.TextPrimary
        else -> SpatialPalette.TextSecondary
    }

    Row(
        modifier = Modifier
            .height(38.dp)
            .spatialHoverScale(
                hovered = hoverState.isHovered && !selected,
                pressed = hoverState.isPressed,
                targetScale = 1.025f,
                pressedScale = 0.975f
            )
            .clip(SpatialPalette.PillShape)
            .drawBehind {
                val color = bgColorState.value
                if (color.alpha > 0f) drawRect(color)
            }
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Icon(
            imageVector = tab.icon,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(16.dp)
        )
        Text(
            text = tab.label,
            fontSize = 13.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = contentColor,
            maxLines = 1
        )
        if (badgeDot) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(SpatialPalette.SuccessMint)
            )
        }
    }
}

@Composable
private fun SourcesSettingsTab(
    state: CinemaUiState,
    defaultSubnet: String,
    editingId: String?,
    sourceType: SourceType,
    scheme: String,
    hostText: String,
    port: String,
    username: String,
    password: String,
    name: String,
    customUserAgent: String,
    localValidationError: String?,
    onSourceTypeChange: (SourceType) -> Unit,
    onSchemeChange: (String) -> Unit,
    onHostChange: (String) -> Unit,
    onPortChange: (String) -> Unit,
    onUsernameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onNameChange: (String) -> Unit,
    onUserAgentChange: (String) -> Unit,
    onFocusHost: () -> Unit,
    onFocusPort: () -> Unit,
    onFocusUser: () -> Unit,
    onFocusPass: () -> Unit,
    onFocusName: () -> Unit,
    onFocusUa: () -> Unit,
    onHostRefReady: (EditText) -> Unit,
    onPortRefReady: (EditText) -> Unit,
    onUserRefReady: (EditText) -> Unit,
    onPassRefReady: (EditText) -> Unit,
    onNameRefReady: (EditText) -> Unit,
    onUaRefReady: (EditText) -> Unit,
    onHostRefRelease: (EditText) -> Unit,
    onPortRefRelease: (EditText) -> Unit,
    onUserRefRelease: (EditText) -> Unit,
    onPassRefRelease: (EditText) -> Unit,
    onNameRefRelease: (EditText) -> Unit,
    onUaRefRelease: (EditText) -> Unit,
    onSubmitConnect: () -> Unit,
    onSubmitSaveOnly: () -> Unit,
    onResetForm: () -> Unit,
    onEditServer: (ServerConfig) -> Unit,
    onSwitchServer: (String) -> Unit,
    onDeleteServer: (String) -> Unit,
    onToggleLanImport: () -> Unit,
    onSetPrivacyPin: (String) -> Boolean,
    onRemovePrivacyPin: () -> Boolean,
    onRelockPrivacySession: () -> Unit,
    onToggleServerLocked: (String) -> Unit,
    onRequestUnlockServer: (String?) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(24.dp)
    ) {
        // 左栏：媒体源配置表单（完整保留 NativeSettingsField）
        Column(
            modifier = Modifier
                .weight(1.12f)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = when {
                        editingId != null -> "编辑已保存媒体源"
                        sourceType == SourceType.WEBDAV -> "添加 WebDAV 媒体源"
                        else -> "添加 Emby 服务器"
                    },
                    style = MaterialTheme.typography.titleLarge,
                    color = SpatialPalette.TextPrimary
                )
                Surface(
                    shape = SpatialPalette.PillShape,
                    color = SpatialPalette.SegmentedTrackBg,
                    border = BorderStroke(0.9.dp, SpatialPalette.GlassRimBrush)
                ) {
                    Row(
                        modifier = Modifier.padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        CompactToggleChip(
                            label = "Emby",
                            selected = sourceType == SourceType.EMBY,
                            onClick = { onSourceTypeChange(SourceType.EMBY) }
                        )
                        CompactToggleChip(
                            label = "WebDAV",
                            selected = sourceType == SourceType.WEBDAV,
                            onClick = { onSourceTypeChange(SourceType.WEBDAV) }
                        )
                    }
                }
            }

            val displayNotice = localValidationError ?: state.serverFormNotice
            val isErrorNotice = localValidationError != null || state.serverFormIsError
            if (state.isTestingServer || !displayNotice.isNullOrBlank()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = when {
                        isErrorNotice -> SpatialPalette.DangerRose.copy(alpha = 0.14f)
                        state.isTestingServer -> SpatialPalette.ElevatedGlass
                        else -> SpatialPalette.SuccessMint.copy(alpha = 0.14f)
                    },
                    border = BorderStroke(
                        0.9.dp,
                        when {
                            isErrorNotice -> SpatialPalette.DangerRose.copy(alpha = 0.6f)
                            state.isTestingServer -> SpatialPalette.GlassBorder
                            else -> SpatialPalette.SuccessMint.copy(alpha = 0.6f)
                        }
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (state.isTestingServer) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = SpatialPalette.TextPrimary
                            )
                        }
                        Text(
                            text = displayNotice ?: "正在连接服务器...",
                            fontSize = 13.5.sp,
                            color = if (isErrorNotice) SpatialPalette.DangerRose else SpatialPalette.TextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "协议",
                    style = MaterialTheme.typography.labelLarge,
                    color = SpatialPalette.TextSecondary
                )
                Surface(
                    shape = SpatialPalette.PillShape,
                    color = SpatialPalette.SegmentedTrackBg,
                    border = BorderStroke(0.9.dp, SpatialPalette.GlassRimBrush)
                ) {
                    Row(
                        modifier = Modifier.padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        listOf("http" to "http://", "https" to "https://").forEach { (key, label) ->
                            CompactToggleChip(
                                label = label,
                                selected = scheme == key,
                                onClick = { onSchemeChange(key) }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.weight(1f))

                CompactActionChip(
                    label = "填入子网 $defaultSubnet",
                    accent = SpatialPalette.TextPrimary,
                    onClick = {
                        onHostChange(defaultSubnet)
                        onFocusHost()
                    }
                )
                CompactActionChip(
                    label = "清空地址",
                    accent = SpatialPalette.TextSecondary,
                    onClick = {
                        onHostChange("")
                        onFocusHost()
                    }
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                NativeSettingsField(
                    value = hostText,
                    onValueChange = onHostChange,
                    label = if (sourceType == SourceType.WEBDAV) {
                        "主机名 / IP 及子路径（如 /dav）"
                    } else {
                        "主机名或局域网 IP（可只补末尾）"
                    },
                    placeholder = if (sourceType == SourceType.WEBDAV) {
                        "${defaultSubnet}100/dav 或 nas.example.com/dav"
                    } else {
                        "${defaultSubnet}100 或 emby.example.com"
                    },
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
                    imeOptions = EditorInfo.IME_ACTION_NEXT,
                    onEditTextReady = onHostRefReady,
                    onEditTextRelease = onHostRefRelease,
                    onImeAction = onFocusPort,
                    modifier = Modifier.weight(1.9f)
                )
                NativeSettingsField(
                    value = port,
                    onValueChange = onPortChange,
                    label = "端口",
                    placeholder = if (sourceType == SourceType.WEBDAV) "5244" else "8096",
                    inputType = InputType.TYPE_CLASS_NUMBER,
                    imeOptions = EditorInfo.IME_ACTION_NEXT,
                    onEditTextReady = onPortRefReady,
                    onEditTextRelease = onPortRefRelease,
                    onImeAction = onFocusUser,
                    modifier = Modifier.weight(0.75f)
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                NativeSettingsField(
                    value = username,
                    onValueChange = onUsernameChange,
                    label = "用户名",
                    placeholder = if (sourceType == SourceType.WEBDAV) "WebDAV 账号（匿名可留空）" else "Emby 登录用户名",
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
                    imeOptions = EditorInfo.IME_ACTION_NEXT,
                    onEditTextReady = onUserRefReady,
                    onEditTextRelease = onUserRefRelease,
                    onImeAction = onFocusPass,
                    modifier = Modifier.weight(1f)
                )
                NativeSettingsField(
                    value = password,
                    onValueChange = onPasswordChange,
                    label = "密码",
                    placeholder = "密码（无密码可留空）",
                    isPassword = true,
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
                    imeOptions = EditorInfo.IME_ACTION_NEXT,
                    onEditTextReady = onPassRefReady,
                    onEditTextRelease = onPassRefRelease,
                    onImeAction = onFocusName,
                    modifier = Modifier.weight(1f)
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                NativeSettingsField(
                    value = name,
                    onValueChange = onNameChange,
                    label = "备注名称（选填）",
                    placeholder = "留空自动使用主机名",
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
                    imeOptions = EditorInfo.IME_ACTION_NEXT,
                    onEditTextReady = onNameRefReady,
                    onEditTextRelease = onNameRefRelease,
                    onImeAction = onFocusUa,
                    modifier = Modifier.weight(0.95f)
                )
                NativeSettingsField(
                    value = customUserAgent,
                    onValueChange = onUserAgentChange,
                    label = "自定义 User-Agent（按服务器需要选填）",
                    placeholder = ServerConfig.DEFAULT_USER_AGENT,
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
                    imeOptions = EditorInfo.IME_ACTION_DONE,
                    onEditTextReady = onUaRefReady,
                    onEditTextRelease = onUaRefRelease,
                    onImeAction = onSubmitConnect,
                    modifier = Modifier.weight(1.35f)
                )
            }

            Spacer(modifier = Modifier.height(2.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SpatialPrimaryButton(
                    text = if (editingId == null) "保存并连接" else "保存修改并连接",
                    icon = Icons.Rounded.Add,
                    enabled = !state.isTestingServer,
                    height = 46.dp,
                    horizontalPadding = 22.dp,
                    onClick = onSubmitConnect
                )

                SpatialSecondaryGlassButton(
                    text = "仅保存配置",
                    enabled = !state.isTestingServer,
                    height = 46.dp,
                    horizontalPadding = 18.dp,
                    onClick = onSubmitSaveOnly
                )

                if (editingId != null) {
                    SpatialSecondaryGlassButton(
                        text = "新建其他",
                        height = 46.dp,
                        horizontalPadding = 16.dp,
                        containerColor = Color.Transparent,
                        onClick = onResetForm
                    )
                }
            }
        }

        // 右栏：来源隐私锁（4 位密码）+ 已保存服务器列表（含单源上锁开关）+ 局域网网页导入
        Column(
            modifier = Modifier
                .weight(0.96f)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 卡片 1：来源隐私锁（4 位密码）
            PrivacyLockSettingsCard(
                hasPrivacyPin = state.hasPrivacyPin,
                isPrivacyUnlocked = state.isPrivacyUnlocked,
                onSetPrivacyPin = onSetPrivacyPin,
                onRemovePrivacyPin = onRemovePrivacyPin,
                onRelockPrivacySession = onRelockPrivacySession,
                onRequestUnlock = { onRequestUnlockServer(null) }
            )

            // 卡片 2：已保存服务器列表（每张来源卡内置上锁/未上锁胶囊）
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                color = SpatialPalette.ElevatedGlass,
                border = BorderStroke(0.95.dp, SpatialPalette.GlassRimBrush)
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "已保存服务器",
                            style = MaterialTheme.typography.titleMedium,
                            color = SpatialPalette.TextPrimary
                        )
                        Text(
                            text = "${state.servers.size} 个",
                            style = tabularNumberStyle(MaterialTheme.typography.labelMedium),
                            color = SpatialPalette.TextMuted
                        )
                    }

                    if (state.servers.isEmpty()) {
                        Text(
                            text = "尚未保存任何服务器，可在左侧手动填写或通过下方局域网网页导入。",
                            style = MaterialTheme.typography.bodySmall,
                            color = SpatialPalette.TextMuted
                        )
                    } else {
                        state.servers.forEach { srv ->
                            key(srv.id) {
                                val isRowActive = state.activeServer?.id == srv.id
                                SavedServerRowCard(
                                    server = srv,
                                    isActive = isRowActive,
                                    isConnecting = isRowActive && (state.serverConnectionStatus == ServerConnectionStatus.CONNECTING || state.isTestingServer),
                                    isConnectionFailed = isRowActive && state.serverConnectionStatus == ServerConnectionStatus.FAILED && !state.isTestingServer,
                                    isEditing = editingId == srv.id,
                                    onConnect = { onSwitchServer(srv.id) },
                                    onToggleLocked = { onToggleServerLocked(srv.id) },
                                    onEdit = { onEditServer(srv) },
                                    onDelete = { onDeleteServer(srv.id) }
                                )
                            }
                        }
                    }
                }
            }

            // 卡片 3：局域网网页导入
            val lanActive = state.lanServerUrl != null
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                color = SpatialPalette.ElevatedGlass,
                border = BorderStroke(
                    0.95.dp,
                    if (lanActive) SpatialPalette.SuccessMint.copy(alpha = 0.6f) else SpatialPalette.GlassBorder
                )
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.QrCode2,
                            contentDescription = null,
                            tint = SpatialPalette.TextPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "局域网网页导入",
                            style = MaterialTheme.typography.titleMedium,
                            color = SpatialPalette.TextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        if (lanActive) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(SpatialPalette.SuccessMint)
                            )
                        }
                    }

                    Text(
                        text = "在同一 Wi-Fi 下开启临时本地网页，用手机或电脑浏览器粘贴服务器地址与账号密码。",
                        style = MaterialTheme.typography.bodySmall,
                        color = SpatialPalette.TextSecondary
                    )

                    if (state.lanServerUrl != null) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            color = SpatialPalette.DeepGlass,
                            border = BorderStroke(0.9.dp, SpatialPalette.SuccessMint.copy(alpha = 0.5f))
                        ) {
                            Text(
                                text = state.lanServerUrl,
                                fontSize = 15.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold,
                                color = SpatialPalette.SuccessMint,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                            )
                        }
                    }

                    if (lanActive) {
                        SpatialSecondaryGlassButton(
                            text = "关闭局域网服务",
                            icon = Icons.Rounded.Close,
                            accentColor = SpatialPalette.DangerRose,
                            containerColor = SpatialPalette.DangerRose.copy(alpha = 0.14f),
                            hoverContainerColor = SpatialPalette.DangerRose.copy(alpha = 0.24f),
                            height = 42.dp,
                            onClick = onToggleLanImport
                        )
                    } else {
                        SpatialPrimaryButton(
                            text = "开启局域网导入服务",
                            icon = Icons.Rounded.QrCode2,
                            height = 42.dp,
                            onClick = onToggleLanImport
                        )
                    }
                }
            }
        }
    }
}

/**
 * 分组磨砂玻璃卡：来源隐私锁（4 位密码）+ 内联 VR 圆形数字键盘设置流程。
 */
@Composable
private fun PrivacyLockSettingsCard(
    hasPrivacyPin: Boolean,
    isPrivacyUnlocked: Boolean,
    onSetPrivacyPin: (String) -> Boolean,
    onRemovePrivacyPin: () -> Boolean,
    onRelockPrivacySession: () -> Unit,
    onRequestUnlock: () -> Unit
) {
    var showInlineSetup by remember { mutableStateOf(false) }
    var firstEntry by remember { mutableStateOf("") }
    var confirmEntry by remember { mutableStateOf("") }
    var isConfirmStep by remember { mutableStateOf(false) }
    var setupError by remember { mutableStateOf<String?>(null) }
    var feedbackNotice by remember { mutableStateOf<String?>(null) }

    fun resetSetupFlow(keepOpen: Boolean = false) {
        showInlineSetup = keepOpen
        firstEntry = ""
        confirmEntry = ""
        isConfirmStep = false
        setupError = null
    }

    val statusLabel = when {
        !hasPrivacyPin -> "未设置密码"
        isPrivacyUnlocked -> "已开启 · 本次会话已解锁（关闭应用后自动复锁）"
        else -> "已锁定（输入密码后可修改）"
    }
    val statusColor = when {
        !hasPrivacyPin -> SpatialPalette.TextMuted
        isPrivacyUnlocked -> SpatialPalette.SuccessMint
        else -> SpatialPalette.LockAccentAmber
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = SpatialPalette.ElevatedGlass,
        border = BorderStroke(
            0.95.dp,
            when {
                hasPrivacyPin && !isPrivacyUnlocked -> SpatialPalette.LockAccentAmber.copy(alpha = 0.50f)
                hasPrivacyPin && isPrivacyUnlocked -> SpatialPalette.SuccessMint.copy(alpha = 0.42f)
                else -> SpatialPalette.GlassBorder
            }
        )
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(statusColor.copy(alpha = 0.14f))
                        .border(0.9.dp, statusColor.copy(alpha = 0.45f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (hasPrivacyPin && !isPrivacyUnlocked) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                        contentDescription = null,
                        tint = statusColor,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "来源隐私锁（4 位密码）",
                        style = MaterialTheme.typography.titleMedium,
                        color = SpatialPalette.TextPrimary
                    )
                    Text(
                        text = statusLabel,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = statusColor
                    )
                }
            }

            if (!feedbackNotice.isNullOrBlank()) {
                Text(
                    text = feedbackNotice.orEmpty(),
                    fontSize = 12.5.sp,
                    color = SpatialPalette.SuccessMint
                )
            }

            // 操作胶囊按钮组
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                when {
                    !hasPrivacyPin -> {
                        SpatialPrimaryButton(
                            text = if (showInlineSetup) "收起数字键盘" else "设置 4 位密码",
                            icon = Icons.Rounded.Lock,
                            height = 40.dp,
                            horizontalPadding = 18.dp,
                            onClick = {
                                feedbackNotice = null
                                resetSetupFlow(keepOpen = !showInlineSetup)
                            }
                        )
                    }
                    !isPrivacyUnlocked -> {
                        SpatialPrimaryButton(
                            text = "输入密码解锁",
                            icon = Icons.Rounded.LockOpen,
                            height = 40.dp,
                            horizontalPadding = 18.dp,
                            onClick = onRequestUnlock
                        )
                    }
                    else -> {
                        SpatialSecondaryGlassButton(
                            text = if (showInlineSetup) "取消修改" else "修改密码",
                            icon = Icons.Rounded.Edit,
                            height = 38.dp,
                            horizontalPadding = 15.dp,
                            onClick = {
                                feedbackNotice = null
                                resetSetupFlow(keepOpen = !showInlineSetup)
                            }
                        )
                        SpatialSecondaryGlassButton(
                            text = "立即重新上锁",
                            icon = Icons.Rounded.Lock,
                            accentColor = SpatialPalette.LockAccentAmber,
                            containerColor = SpatialPalette.LockAccentAmber.copy(alpha = 0.14f),
                            hoverContainerColor = SpatialPalette.LockAccentAmber.copy(alpha = 0.24f),
                            height = 38.dp,
                            horizontalPadding = 15.dp,
                            onClick = {
                                resetSetupFlow(keepOpen = false)
                                feedbackNotice = null
                                onRelockPrivacySession()
                            }
                        )
                        SpatialSecondaryGlassButton(
                            text = "清除密码",
                            icon = Icons.Rounded.Delete,
                            accentColor = SpatialPalette.DangerRose,
                            containerColor = SpatialPalette.DangerRose.copy(alpha = 0.14f),
                            hoverContainerColor = SpatialPalette.DangerRose.copy(alpha = 0.24f),
                            height = 38.dp,
                            horizontalPadding = 15.dp,
                            onClick = {
                                resetSetupFlow(keepOpen = false)
                                if (onRemovePrivacyPin()) {
                                    feedbackNotice = "已清除隐私密码"
                                }
                            }
                        )
                    }
                }
            }

            // 内联 VR 友好 4 位圆形数字键盘（设置 / 修改密码）
            AnimatedVisibility(
                visible = showInlineSetup && (!hasPrivacyPin || isPrivacyUnlocked),
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                val activeEntry = if (isConfirmStep) confirmEntry else firstEntry
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    color = SpatialPalette.DeepGlass,
                    border = BorderStroke(0.9.dp, SpatialPalette.GlassRimBrush)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = if (isConfirmStep) "请再次输入 4 位密码以确认" else "请输入新的 4 位数字密码",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = SpatialPalette.TextPrimary
                        )

                        PinDotsRow(
                            filledCount = activeEntry.length,
                            isError = setupError != null && activeEntry.isEmpty()
                        )

                        if (setupError != null) {
                            Text(
                                text = setupError.orEmpty(),
                                fontSize = 12.5.sp,
                                color = SpatialPalette.DangerRose,
                                textAlign = TextAlign.Center
                            )
                        }

                        PinNumericKeypad(
                            keySize = 48.dp,
                            enabled = true,
                            onDigit = { digit ->
                                setupError = null
                                if (!isConfirmStep) {
                                    val next = (firstEntry + digit).take(4)
                                    firstEntry = next
                                    if (next.length == 4) {
                                        isConfirmStep = true
                                        confirmEntry = ""
                                    }
                                } else {
                                    val next = (confirmEntry + digit).take(4)
                                    confirmEntry = next
                                    if (next.length == 4) {
                                        if (next == firstEntry) {
                                            val saved = onSetPrivacyPin(next)
                                            if (saved) {
                                                resetSetupFlow(keepOpen = false)
                                                feedbackNotice = "4 位隐私密码已加密保存并生效"
                                            } else {
                                                setupError = "保存失败，请先解锁后再修改密码"
                                                firstEntry = ""
                                                confirmEntry = ""
                                                isConfirmStep = false
                                            }
                                        } else {
                                            setupError = "两次输入的密码不一致，请重新输入"
                                            firstEntry = ""
                                            confirmEntry = ""
                                            isConfirmStep = false
                                        }
                                    }
                                }
                            },
                            onClear = {
                                setupError = null
                                if (isConfirmStep) confirmEntry = "" else firstEntry = ""
                            },
                            onBackspace = {
                                setupError = null
                                if (isConfirmStep) {
                                    if (confirmEntry.isNotEmpty()) {
                                        confirmEntry = confirmEntry.dropLast(1)
                                    } else {
                                        isConfirmStep = false
                                        firstEntry = firstEntry.dropLast(1)
                                    }
                                } else if (firstEntry.isNotEmpty()) {
                                    firstEntry = firstEntry.dropLast(1)
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SavedServerRowCard(
    server: ServerConfig,
    isActive: Boolean,
    isConnecting: Boolean = false,
    isConnectionFailed: Boolean = false,
    isEditing: Boolean,
    onConnect: () -> Unit,
    onToggleLocked: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val shape = RoundedCornerShape(16.dp)
    val borderColor by animateColorAsState(
        targetValue = when {
            isEditing -> SpatialPalette.GlassBorderActive
            isActive && isConnectionFailed -> SpatialPalette.DangerRose.copy(alpha = 0.65f)
            isActive -> SpatialPalette.SuccessMint.copy(alpha = 0.55f)
            hoverState.isHovered -> SpatialPalette.GlassBorderActive
            else -> SpatialPalette.GlassBorderSubtle
        },
        animationSpec = tween(120),
        label = "savedServerBorder"
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .spatialHoverScale(
                hovered = hoverState.isHovered,
                pressed = hoverState.isPressed,
                targetScale = 1.012f,
                pressedScale = 0.985f
            )
            .clip(shape)
            .background(
                when {
                    isEditing -> SpatialPalette.ActiveNavGlassBg
                    hoverState.isPressed -> SpatialPalette.PressedGlass
                    hoverState.isHovered -> SpatialPalette.HoverGlass
                    else -> SpatialPalette.ObsidianSurfaceSubtle
                }
            )
            .border(0.9.dp, borderColor, shape)
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onEdit
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = if (isActive) Icons.Rounded.CheckCircle else Icons.Rounded.CloudDone,
            contentDescription = null,
            tint = if (isActive) SpatialPalette.SuccessMint else SpatialPalette.TextMuted,
            modifier = Modifier.size(18.dp)
        )

        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = server.name,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = SpatialPalette.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Surface(
                    shape = SpatialPalette.PillShape,
                    color = SpatialPalette.SecondaryButtonBg,
                    border = BorderStroke(0.6.dp, SpatialPalette.GlassBorderSubtle)
                ) {
                    Text(
                        text = if (server.type == SourceType.WEBDAV) "WebDAV" else "Emby",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = SpatialPalette.TextSecondary,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 1.5.dp)
                    )
                }
            }
            Text(
                text = "${server.baseUrl}${if (server.username.isNotBlank()) " · ${server.username}" else ""}",
                fontSize = 12.sp,
                color = SpatialPalette.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        // 单源隐私锁切换胶囊（已上锁 / 未上锁）
        ServerLockTogglePill(
            isLocked = server.isLocked,
            onClick = onToggleLocked
        )

        if (!isActive) {
            CompactActionChip(
                label = "连接",
                accent = SpatialPalette.TextPrimary,
                onClick = onConnect
            )
        } else if (isConnecting) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier.padding(horizontal = 4.dp)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(13.dp),
                    strokeWidth = 1.8.dp,
                    color = SpatialPalette.TextPrimary
                )
                Text(
                    text = "连接中",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = SpatialPalette.TextPrimary
                )
            }
        } else if (isConnectionFailed) {
            CompactActionChip(
                label = "重连",
                accent = SpatialPalette.DangerRose,
                onClick = onConnect
            )
        } else {
            CompactActionChip(
                label = "重连",
                accent = SpatialPalette.SuccessMint,
                onClick = onConnect
            )
        }

        SpatialGlassIconButton(
            icon = Icons.Rounded.Edit,
            contentDescription = "编辑服务器",
            size = 34.dp,
            iconSize = 15.dp,
            shape = CircleShape,
            containerColor = Color.Transparent,
            tint = SpatialPalette.TextSecondary,
            onClick = onEdit
        )
        SpatialGlassIconButton(
            icon = Icons.Rounded.Delete,
            contentDescription = "删除服务器",
            size = 34.dp,
            iconSize = 15.dp,
            shape = CircleShape,
            containerColor = Color.Transparent,
            tint = SpatialPalette.DangerRose,
            onClick = onDelete
        )
    }
}

@Composable
private fun ServerLockTogglePill(
    isLocked: Boolean,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val shape = SpatialPalette.PillShape
    val bgColorState = animateColorAsState(
        targetValue = when {
            isLocked && hoverState.isHovered -> SpatialPalette.LockAccentAmber.copy(alpha = 0.26f)
            isLocked -> SpatialPalette.LockAccentAmber.copy(alpha = 0.16f)
            hoverState.isPressed -> SpatialPalette.SecondaryButtonPressedBg
            hoverState.isHovered -> SpatialPalette.SecondaryButtonHoverBg
            else -> SpatialPalette.SecondaryButtonBg
        },
        animationSpec = tween(110),
        label = "serverLockPillBg"
    )
    val contentColor = if (isLocked) SpatialPalette.LockAccentAmber else SpatialPalette.TextSecondary
    val borderColor = when {
        isLocked -> SpatialPalette.LockAccentAmber.copy(alpha = 0.55f)
        hoverState.isHovered -> SpatialPalette.GlassBorderActive
        else -> SpatialPalette.GlassBorder
    }

    Row(
        modifier = Modifier
            .height(32.dp)
            .spatialHoverScale(
                hovered = hoverState.isHovered,
                pressed = hoverState.isPressed,
                targetScale = 1.032f,
                pressedScale = 0.965f
            )
            .clip(shape)
            .drawBehind { drawRect(bgColorState.value) }
            .border(0.85.dp, borderColor, shape)
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(
            imageVector = if (isLocked) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
            contentDescription = if (isLocked) "已上锁" else "未上锁",
            tint = contentColor,
            modifier = Modifier.size(13.dp)
        )
        Text(
            text = if (isLocked) "已上锁" else "未上锁",
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = contentColor,
            maxLines = 1
        )
    }
}

/**
 * 语音搜索设置页（火山引擎豆包流式 ASR 凭据配置与连通性测试）。
 */
@Composable
private fun VoiceSearchSettingsTab(
    state: CinemaUiState,
    appId: String,
    accessToken: String,
    resourceId: String,
    onAppIdChange: (String) -> Unit,
    onAccessTokenChange: (String) -> Unit,
    onResourceIdChange: (String) -> Unit,
    onSave: () -> Unit,
    onTestConnection: () -> Unit,
    onToggleLanImport: () -> Unit
) {
    val isConfigured = state.volcAsrAccessToken.isNotBlank()
    val lanActive = state.lanServerUrl != null

    Row(
        modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(26.dp)
    ) {
        // 左栏：火山引擎豆包流式 ASR v3 凭据表单
        Column(
            modifier = Modifier
                .weight(1.12f)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "豆包大模型流式语音搜索（火山引擎）",
                    style = MaterialTheme.typography.titleLarge,
                    color = SpatialPalette.TextPrimary
                )
                Surface(
                    shape = SpatialPalette.PillShape,
                    color = if (isConfigured) SpatialPalette.SuccessMint.copy(alpha = 0.14f) else SpatialPalette.ElevatedGlass,
                    border = BorderStroke(
                        0.85.dp,
                        if (isConfigured) SpatialPalette.SuccessMint.copy(alpha = 0.55f) else SpatialPalette.GlassBorder
                    )
                ) {
                    Text(
                        text = if (isConfigured) "已就绪" else "未配置",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isConfigured) SpatialPalette.SuccessMint else SpatialPalette.TextMuted,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.5.dp)
                    )
                }
            }

            Text(
                text = "解决 Meta Quest 3 系统键盘难以输入中文搜索的问题：点搜索框旁麦克风图标，直接说中文片名或演员名即可实时流式转写并筛选全库。新版流式 2.0 直接填 API Key（自动走 x-api-key 鉴权），旧版 1.0 填 APP ID + Access Token，Secret Key 无需填写。",
                style = MaterialTheme.typography.bodySmall,
                color = SpatialPalette.TextSecondary
            )

            if (!state.voiceAsrNotice.isNullOrBlank()) {
                val isErrorNotice = state.voiceAsrNotice.contains("失败") || state.voiceAsrNotice.contains("请先")
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = if (isErrorNotice) SpatialPalette.DangerRose.copy(alpha = 0.14f) else SpatialPalette.ElevatedGlass,
                    border = BorderStroke(
                        0.9.dp,
                        if (isErrorNotice) SpatialPalette.DangerRose.copy(alpha = 0.52f) else SpatialPalette.GlassBorder
                    )
                ) {
                    Text(
                        text = state.voiceAsrNotice,
                        fontSize = 13.sp,
                        color = SpatialPalette.TextPrimary,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                    )
                }
            }

            NativeSettingsField(
                value = appId,
                onValueChange = onAppIdChange,
                label = "火山引擎 APP ID（新版 API Key 模式选填，旧版必填）",
                placeholder = "例如 1234567890",
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
                imeOptions = EditorInfo.IME_ACTION_NEXT
            )

            NativeSettingsField(
                value = accessToken,
                onValueChange = onAccessTokenChange,
                label = "API Key / Access Token（新版填 UUID API Key，自动识别鉴权模式）",
                placeholder = "粘贴火山引擎豆包语音 API Key 或旧版 Access Token",
                isPassword = true,
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
                imeOptions = EditorInfo.IME_ACTION_NEXT
            )

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "流式模型 Resource ID（测试连接时自动适配 2.0 / 1.0 与鉴权头）",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = SpatialPalette.TextSecondary
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CompactToggleChip(
                        label = "豆包流式 2.0（默认）",
                        selected = resourceId.trim() == AppSecretsConfig.SEED_VOLC_ASR_RESOURCE_ID,
                        onClick = { onResourceIdChange(AppSecretsConfig.SEED_VOLC_ASR_RESOURCE_ID) }
                    )
                    CompactToggleChip(
                        label = "豆包流式 1.0（旧版）",
                        selected = resourceId.trim() == AppSecretsConfig.LEGACY_VOLC_ASR_RESOURCE_ID,
                        onClick = { onResourceIdChange(AppSecretsConfig.LEGACY_VOLC_ASR_RESOURCE_ID) }
                    )
                }
                NativeSettingsField(
                    value = resourceId,
                    onValueChange = onResourceIdChange,
                    label = "自定义 Resource ID",
                    placeholder = AppSecretsConfig.DEFAULT_VOLC_ASR_RESOURCE_ID,
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
                    imeOptions = EditorInfo.IME_ACTION_DONE,
                    onImeAction = onSave
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SpatialPrimaryButton(
                    text = "加密保存语音配置",
                    icon = Icons.Rounded.Lock,
                    enabled = !state.isTestingVoiceAsr,
                    height = 46.dp,
                    horizontalPadding = 22.dp,
                    onClick = onSave
                )
                SpatialSecondaryGlassButton(
                    text = if (state.isTestingVoiceAsr) "正在校验..." else "测试连接并保存",
                    icon = Icons.Rounded.CloudDone,
                    enabled = !state.isTestingVoiceAsr,
                    height = 46.dp,
                    horizontalPadding = 20.dp,
                    onClick = onTestConnection
                )
            }
        }

        // 右栏：电脑/手机一键粘贴导入卡片 + 隐私与使用说明
        Column(
            modifier = Modifier
                .weight(0.95f)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                color = SpatialPalette.ElevatedGlass,
                border = BorderStroke(0.95.dp, SpatialPalette.GlassRimBrush)
            ) {
                Column(
                    modifier = Modifier.padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.QrCode2,
                            contentDescription = null,
                            tint = SpatialPalette.TextPrimary,
                            modifier = Modifier.size(21.dp)
                        )
                        Text(
                            text = "推荐：用电脑/手机局域网粘贴密钥",
                            style = MaterialTheme.typography.titleMedium,
                            color = SpatialPalette.TextPrimary
                        )
                    }
                    Text(
                        text = "Token 较长不易在头显手动输入？开启局域网网页导入，在同一 Wi-Fi 下用电脑或手机浏览器直接粘贴 APP ID 与 Access Token，保存后自动加密同步到头显。",
                        style = MaterialTheme.typography.bodySmall,
                        color = SpatialPalette.TextSecondary
                    )
                    if (state.lanServerUrl != null) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            color = SpatialPalette.DeepGlass,
                            border = BorderStroke(1.dp, SpatialPalette.SuccessMint.copy(alpha = 0.5f))
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Text(
                                    text = "在电脑或手机浏览器打开：",
                                    fontSize = 12.sp,
                                    color = SpatialPalette.TextMuted
                                )
                                Text(
                                    text = state.lanServerUrl,
                                    fontSize = 15.5.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold,
                                    color = SpatialPalette.SuccessMint
                                )
                            }
                        }
                    }
                    if (lanActive) {
                        SpatialSecondaryGlassButton(
                            text = "关闭局域网导入服务",
                            icon = Icons.Rounded.Close,
                            accentColor = SpatialPalette.DangerRose,
                            containerColor = SpatialPalette.DangerRose.copy(alpha = 0.14f),
                            hoverContainerColor = SpatialPalette.DangerRose.copy(alpha = 0.24f),
                            height = 42.dp,
                            horizontalPadding = 18.dp,
                            onClick = onToggleLanImport
                        )
                    } else {
                        SpatialPrimaryButton(
                            text = "开启局域网网页导入",
                            icon = Icons.Rounded.QrCode2,
                            height = 42.dp,
                            horizontalPadding = 18.dp,
                            onClick = onToggleLanImport
                        )
                    }
                }
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = SpatialPalette.ObsidianSurfaceSubtle,
                border = BorderStroke(0.85.dp, SpatialPalette.GlassBorderSubtle)
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Info,
                            contentDescription = null,
                            tint = SpatialPalette.TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "安全与语音体验说明",
                            style = MaterialTheme.typography.titleSmall,
                            color = SpatialPalette.TextPrimary
                        )
                    }
                    Text(
                        text = "• 凭据仅存于 Quest 本机 Android Keystore AES-256-GCM 加密存储，开发者不收集任何数据。\n• 首次点击搜索栏麦克风时会请求系统录音权限；授权并发起语音搜索时，实时录音流将直连您配置的火山引擎语音接口完成中文转写，说完停顿 0.8 秒自动收敛搜索并剔除末尾句号。",
                        style = MaterialTheme.typography.bodySmall,
                        color = SpatialPalette.TextSecondary
                    )
                }
            }
        }
    }
}

/**
 * 主界面空间布局、手追微手势与左右手柄独立抗漂移微位移屏蔽设置页（实时生效，无需重启）。
 */
@Composable
private fun ControllerAntiDriftTab(
    config: ControllerAntiDriftConfig,
    handMicrogesturesEnabled: Boolean,
    hideControllersDuringPlayback: Boolean,
    browserDistanceMeters: Float,
    browserScale: Float,
    browserYawDeg: Float,
    browserPitchDeg: Float,
    onUpdateConfig: (ControllerAntiDriftConfig) -> Unit,
    onSetHandMicrogesturesEnabled: (Boolean) -> Unit,
    onSetHideControllersDuringPlayback: (Boolean) -> Unit,
    onUpdateBrowserDistance: (Float) -> Unit,
    onUpdateBrowserScale: (Float) -> Unit,
    onResetBrowserDisplay: () -> Unit
) {
    val isBrowserDefault = abs(browserDistanceMeters - CinemaUiState.DEFAULT_BROWSER_DISTANCE_METERS) < 0.01f &&
        abs(browserScale - CinemaUiState.DEFAULT_BROWSER_SCALE) < 0.01f &&
        abs(browserYawDeg) < 0.5f &&
        abs(browserPitchDeg) < 0.5f

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        // 主界面空间距离与尺寸设置卡片
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            color = SpatialPalette.ElevatedGlass,
            border = BorderStroke(1.dp, SpatialPalette.GlassRimBrush)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "主界面空间布局",
                            style = MaterialTheme.typography.headlineSmall,
                            color = SpatialPalette.TextPrimary
                        )
                        Text(
                            text = "调整主面板与左侧导航栏的观看距离与尺寸，实时生效并自动保存。在主界面按住任一手柄侧扳机即可自由拖拽位置，拖拽时上下推摇杆可实时拉远或拉近。",
                            style = MaterialTheme.typography.bodySmall,
                            color = SpatialPalette.TextSecondary
                        )
                    }
                    Spacer(modifier = Modifier.width(16.dp))
                    SpatialSecondaryGlassButton(
                        text = "复位主界面",
                        icon = Icons.Rounded.Replay,
                        enabled = !isBrowserDefault,
                        height = 40.dp,
                        horizontalPadding = 16.dp,
                        onClick = onResetBrowserDisplay
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(20.dp)
                ) {
                    BrowserSpatialSliderCard(
                        title = "主界面距离",
                        valueText = String.format(Locale.US, "%.2f 米", browserDistanceMeters),
                        value = browserDistanceMeters,
                        valueRange = CinemaUiState.MIN_BROWSER_DISTANCE_METERS..CinemaUiState.MAX_BROWSER_DISTANCE_METERS,
                        step = 0.05f,
                        onValueChange = onUpdateBrowserDistance,
                        modifier = Modifier.weight(1f)
                    )
                    BrowserSpatialSliderCard(
                        title = "主界面尺寸",
                        valueText = "${(browserScale * 100f).roundToInt()}%",
                        value = browserScale,
                        valueRange = CinemaUiState.MIN_BROWSER_SCALE..CinemaUiState.MAX_BROWSER_SCALE,
                        step = 0.05f,
                        onValueChange = onUpdateBrowserScale,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // 播放时不显示手柄开关卡片（使用手柄观影时同时隐藏手柄与虚拟手模型，仅保留交互射线）
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            color = SpatialPalette.ElevatedGlass,
            border = BorderStroke(
                1.dp,
                if (hideControllersDuringPlayback) SpatialPalette.GlassBorderActive.copy(alpha = 0.42f) else SpatialPalette.GlassBorder
            )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(
                        text = "播放时不显示手柄",
                        style = MaterialTheme.typography.headlineSmall,
                        color = SpatialPalette.TextPrimary
                    )
                    Text(
                        text = "使用手柄观影时，播放中不显示手柄与手，仅保留交互射线；退出播放或切换手势追踪时自动恢复显示。",
                        style = MaterialTheme.typography.bodySmall,
                        color = SpatialPalette.TextSecondary
                    )
                }
                Spacer(modifier = Modifier.width(16.dp))
                AntiDriftSwitchPill(
                    enabled = hideControllersDuringPlayback,
                    onClick = { onSetHideControllersDuringPlayback(!hideControllersDuringPlayback) }
                )
            }
        }

        // 手追搓手指微手势开关卡片
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            color = SpatialPalette.ElevatedGlass,
            border = BorderStroke(
                1.dp,
                if (handMicrogesturesEnabled) SpatialPalette.GlassBorderActive.copy(alpha = 0.42f) else SpatialPalette.GlassBorder
            )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(
                        text = "手追搓手指微手势",
                        style = MaterialTheme.typography.headlineSmall,
                        color = SpatialPalette.TextPrimary
                    )
                    Text(
                        text = "手追观影时，大拇指在食指侧面左右滑快进/快退 15 秒，前后滑调节音量，轻点播放/暂停；画面空白处捏住拖拽也可控进度与音量。",
                        style = MaterialTheme.typography.bodySmall,
                        color = SpatialPalette.TextSecondary
                    )
                }
                Spacer(modifier = Modifier.width(16.dp))
                AntiDriftSwitchPill(
                    enabled = handMicrogesturesEnabled,
                    onClick = { onSetHandMicrogesturesEnabled(!handMicrogesturesEnabled) }
                )
            }
        }

        // 非技术化 Apple 风格清晰页头
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "手柄抗漂移（微位移屏蔽）",
                style = MaterialTheme.typography.headlineSmall,
                color = SpatialPalette.TextPrimary
            )
            Text(
                text = "针对 Quest 手柄摇杆老化漂移：可按左右手独立屏蔽微小位移比例，既消除误滚、误快进和点击轻抖，又不影响正常按键与操作。",
                style = MaterialTheme.typography.bodyMedium,
                color = SpatialPalette.TextSecondary
            )
        }

        // 左右手并排空间玻璃卡片
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            HandAntiDriftCard(
                title = "左手手柄防漂移",
                enabled = config.leftEnabled,
                deadzonePercent = config.leftDeadzonePercent,
                onToggleEnabled = { nextEnabled ->
                    onUpdateConfig(config.copy(leftEnabled = nextEnabled).clamped())
                },
                onPercentChange = { nextPercent ->
                    val clamped = nextPercent.coerceIn(0, 100)
                    onUpdateConfig(
                        config.copy(
                            leftEnabled = if (clamped > 0) true else config.leftEnabled,
                            leftDeadzonePercent = clamped
                        ).clamped()
                    )
                },
                modifier = Modifier.weight(1f)
            )

            HandAntiDriftCard(
                title = "右手手柄防漂移",
                enabled = config.rightEnabled,
                deadzonePercent = config.rightDeadzonePercent,
                onToggleEnabled = { nextEnabled ->
                    onUpdateConfig(config.copy(rightEnabled = nextEnabled).clamped())
                },
                onPercentChange = { nextPercent ->
                    val clamped = nextPercent.coerceIn(0, 100)
                    onUpdateConfig(
                        config.copy(
                            rightEnabled = if (clamped > 0) true else config.rightEnabled,
                            rightDeadzonePercent = clamped
                        ).clamped()
                    )
                },
                modifier = Modifier.weight(1f)
            )
        }

        // 底部安心提示胶囊
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = SpatialPalette.ObsidianSurfaceSubtle,
            border = BorderStroke(0.85.dp, SpatialPalette.GlassBorderSubtle)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Info,
                    contentDescription = null,
                    tint = SpatialPalette.TextSecondary,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "所有调整均即时生效且自动加密保存。调至 100% 时仅屏蔽对应手柄的摇杆漂移位移，食指扳机、侧扳机、A/B/X/Y 按键与射线点击均 100% 照常可用。",
                    style = MaterialTheme.typography.bodySmall,
                    color = SpatialPalette.TextSecondary
                )
            }
        }
    }
}

@Composable
private fun BrowserSpatialSliderCard(
    title: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    step: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = SpatialPalette.ObsidianSurfaceSubtle,
        border = BorderStroke(0.9.dp, SpatialPalette.GlassBorder)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = SpatialPalette.TextPrimary
                )
                Text(
                    text = valueText,
                    style = tabularNumberStyle(MaterialTheme.typography.titleMedium),
                    fontWeight = FontWeight.SemiBold,
                    color = SpatialPalette.TextPrimary
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SpatialGlassIconButton(
                    icon = Icons.Rounded.Remove,
                    contentDescription = "减小$title",
                    size = 36.dp,
                    iconSize = 18.dp,
                    enabled = value > valueRange.start + 0.001f,
                    onClick = { onValueChange((value - step).coerceIn(valueRange.start, valueRange.endInclusive)) }
                )
                Slider(
                    value = value.coerceIn(valueRange.start, valueRange.endInclusive),
                    onValueChange = { onValueChange(it.coerceIn(valueRange.start, valueRange.endInclusive)) },
                    valueRange = valueRange,
                    modifier = Modifier.weight(1f),
                    colors = SliderDefaults.colors(
                        thumbColor = SpatialPalette.PrimaryButtonBg,
                        activeTrackColor = SpatialPalette.PrimaryButtonBg,
                        inactiveTrackColor = SpatialPalette.ProgressTrack
                    )
                )
                SpatialGlassIconButton(
                    icon = Icons.Rounded.Add,
                    contentDescription = "增大$title",
                    size = 36.dp,
                    iconSize = 18.dp,
                    enabled = value < valueRange.endInclusive - 0.001f,
                    onClick = { onValueChange((value + step).coerceIn(valueRange.start, valueRange.endInclusive)) }
                )
            }
        }
    }
}

@Composable
private fun HandAntiDriftCard(
    title: String,
    enabled: Boolean,
    deadzonePercent: Int,
    onToggleEnabled: (Boolean) -> Unit,
    onPercentChange: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val clamped = deadzonePercent.coerceIn(0, 100)
    val effectivePercent = if (enabled) clamped else 0
    val modeLabel = when {
        !enabled || clamped == 0 -> "0% 关闭"
        clamped <= 39 -> "轻度微漂"
        clamped <= 79 -> "中重度防漂"
        clamped <= 99 -> "强力死区"
        else -> "仅屏蔽摇杆位移，按键与点击照常"
    }
    val modeAccent = when {
        !enabled || clamped == 0 -> SpatialPalette.TextMuted
        clamped == 100 -> SpatialPalette.LockAccentAmber
        else -> SpatialPalette.SuccessMint
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        color = SpatialPalette.ElevatedGlass,
        border = BorderStroke(
            0.95.dp,
            if (enabled && clamped > 0) SpatialPalette.GlassBorderActive.copy(alpha = 0.42f) else SpatialPalette.GlassBorder
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 卡片顶行：手柄标题 + Apple 风格开启/关闭胶囊开关
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    color = SpatialPalette.TextPrimary
                )
                AntiDriftSwitchPill(
                    enabled = enabled,
                    onClick = { onToggleEnabled(!enabled) }
                )
            }

            // 大号等宽百分比 + 语义模式标签
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "${effectivePercent}%",
                    fontSize = 36.sp,
                    lineHeight = 40.sp,
                    fontWeight = FontWeight.Bold,
                    style = tabularNumberStyle(MaterialTheme.typography.displaySmall),
                    color = if (enabled) SpatialPalette.TextPrimary else SpatialPalette.TextMuted
                )

                Surface(
                    shape = SpatialPalette.PillShape,
                    color = modeAccent.copy(alpha = 0.14f),
                    border = BorderStroke(0.8.dp, modeAccent.copy(alpha = 0.45f))
                ) {
                    Text(
                        text = modeLabel,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = modeAccent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp)
                    )
                }
            }

            // 0% – 100% 顺滑滑条
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Slider(
                    value = clamped.toFloat(),
                    onValueChange = { raw ->
                        onPercentChange(raw.roundToInt().coerceIn(0, 100))
                    },
                    valueRange = 0f..100f,
                    colors = SliderDefaults.colors(
                        thumbColor = Color.White,
                        activeTrackColor = if (enabled) SpatialPalette.ProgressActive else SpatialPalette.TextMuted,
                        inactiveTrackColor = SpatialPalette.ProgressTrack
                    )
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("0%", style = tabularNumberStyle(MaterialTheme.typography.labelSmall), color = SpatialPalette.TextMuted)
                    Text("50%", style = tabularNumberStyle(MaterialTheme.typography.labelSmall), color = SpatialPalette.TextMuted)
                    Text("100%", style = tabularNumberStyle(MaterialTheme.typography.labelSmall), color = SpatialPalette.TextMuted)
                }
            }

            // 4 个一键快捷档位胶囊：25% / 45% / 70% / 100%
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(25, 45, 70, 100).forEach { preset ->
                    val selected = enabled && clamped == preset
                    CompactToggleChip(
                        label = "$preset%",
                        selected = selected,
                        onClick = { onPercentChange(preset) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun AntiDriftSwitchPill(
    enabled: Boolean,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val shape = SpatialPalette.PillShape
    val bgColorState = animateColorAsState(
        targetValue = when {
            enabled -> SpatialPalette.PrimaryButtonBg
            hoverState.isPressed -> SpatialPalette.SecondaryButtonPressedBg
            hoverState.isHovered -> SpatialPalette.SecondaryButtonHoverBg
            else -> SpatialPalette.SegmentedTrackBg
        },
        animationSpec = tween(120),
        label = "antiDriftSwitchBg"
    )
    val textColor = if (enabled) SpatialPalette.PrimaryButtonContent else SpatialPalette.TextSecondary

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
            .drawBehind { drawRect(bgColorState.value) }
            .border(
                width = if (enabled || hoverState.isHovered) 1.2.dp else 0.85.dp,
                brush = if (enabled || hoverState.isHovered) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
                shape = shape
            )
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(if (enabled) SpatialPalette.SuccessMint else SpatialPalette.TextMuted)
        )
        Text(
            text = if (enabled) "已开启" else "已关闭",
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = textColor
        )
    }
}

@Composable
private fun ScraperSettingsTab(
    state: CinemaUiState,
    tmdbApiKey: String,
    aiBaseUrl: String,
    aiModel: String,
    aiApiKey: String,
    onTmdbApiKeyChange: (String) -> Unit,
    onAiBaseUrlChange: (String) -> Unit,
    onAiModelChange: (String) -> Unit,
    onAiApiKeyChange: (String) -> Unit,
    onSave: () -> Unit,
    onIncrementalRescrape: (serverId: String?, libraryId: String?) -> Unit,
    onForceRescrape: (serverId: String?, libraryId: String?) -> Unit,
    onUpdateWebDavScanPolicy: (policy: WebDavScanPolicy, serverId: String?) -> Unit,
    onTriggerWebDavScan: (forceRefresh: Boolean, serverId: String?, libraryId: String?) -> Unit,
    onToggleWholeWebDavAsLibrary: (serverId: String?) -> Unit,
    onCancelActiveTask: () -> Unit,
    onClearWebDavCache: (serverId: String?) -> Unit,
    onOpenScrapeDetailSheet: () -> Unit
) {
    val webDavServers = remember(state.servers) {
        WebDavSettingsTargetPolicy.listWebDavServers(state.servers)
    }
    var selectedDavId by remember { mutableStateOf<String?>(null) }
    val effectiveDavId = remember(state.servers, state.activeServer?.id, selectedDavId) {
        WebDavSettingsTargetPolicy.resolveSelectedServerId(
            servers = state.servers,
            activeServer = state.activeServer,
            currentSelectionId = selectedDavId
        )
    }
    LaunchedEffect(effectiveDavId) {
        if (selectedDavId != effectiveDavId) {
            selectedDavId = effectiveDavId
        }
    }

    val selectedDav = remember(webDavServers, effectiveDavId) {
        webDavServers.firstOrNull { it.id == effectiveDavId }
    }
    val hasSelectedDav = selectedDav != null
    val isWholeDavStarred = remember(selectedDav?.favoriteDirs) {
        WebDavSettingsTargetPolicy.isWholeDavLibraryEnabled(selectedDav)
    }
    val scanScopeOptions = remember(selectedDav?.id, selectedDav?.favoriteDirs) {
        WebDavSettingsTargetPolicy.buildScanScopeOptions(selectedDav)
    }
    var selectedScopeId by remember(effectiveDavId) { mutableStateOf<String?>(null) }
    val effectiveScopeId = remember(scanScopeOptions, selectedScopeId) {
        WebDavSettingsTargetPolicy.resolveSelectedScopeId(scanScopeOptions, selectedScopeId)
    }
    LaunchedEffect(effectiveScopeId) {
        if (selectedScopeId != effectiveScopeId) {
            selectedScopeId = effectiveScopeId
        }
    }

    val selectedDavLastScanMs = selectedDav?.let { dav ->
        state.webDavLastScanByServerId[dav.id]
            ?: if (state.activeServer?.id == dav.id) state.webDavLastScanEpochMs else 0L
    } ?: 0L

    val activeBanner = state.activeTaskBanner
    val isScrapeRunning = state.scrapeProgress != null &&
        state.scrapeProgress.phase != ScrapePhase.IDLE &&
        state.scrapeProgress.phase != ScrapePhase.COMPLETED &&
        state.scrapeProgress.phase != ScrapePhase.FAILED
    val hasActiveTask = activeBanner?.isActive == true || isScrapeRunning
    val currentPolicy = selectedDav?.webDavScanPolicy ?: WebDavScanPolicy.SMART_INCREMENTAL

    Row(
        modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(26.dp)
    ) {
        // 左栏：TMDB + AI Key 加密配置表单（原生 EditText，保留输入法不失焦）
        Column(
            modifier = Modifier
                .weight(1.05f)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "TMDB 与 AI 混合智能刮削密钥",
                style = MaterialTheme.typography.titleLarge,
                color = SpatialPalette.TextPrimary
            )
            Text(
                text = "支持 WebDAV 与 STRM 302 目录：默认严格优先采用现有本地 NFO 与封面，仅对缺失项按需查 TMDB，疑难别名交由 AI 兜底纠偏。也可通过局域网网页导入粘贴长密钥。",
                style = MaterialTheme.typography.bodySmall,
                color = SpatialPalette.TextSecondary
            )

            if (!state.scraperNotice.isNullOrBlank()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = SpatialPalette.ElevatedGlass,
                    border = BorderStroke(0.9.dp, SpatialPalette.GlassBorder)
                ) {
                    Text(
                        text = state.scraperNotice,
                        fontSize = 13.sp,
                        color = SpatialPalette.TextPrimary,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                    )
                }
            }

            NativeSettingsField(
                value = tmdbApiKey,
                onValueChange = onTmdbApiKeyChange,
                label = "TMDB API 密钥（v3 API Key 或 v4 Read Access Token）",
                placeholder = "留空则仅读取 WebDAV 本地 NFO 与海报",
                isPassword = true,
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
                imeOptions = EditorInfo.IME_ACTION_NEXT
            )

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                NativeSettingsField(
                    value = aiBaseUrl,
                    onValueChange = onAiBaseUrlChange,
                    label = "AI 接口地址（OpenAI 兼容 Base URL，选填）",
                    placeholder = "https://api.openai.com/v1",
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
                    imeOptions = EditorInfo.IME_ACTION_NEXT,
                    modifier = Modifier.weight(1.35f)
                )
                NativeSettingsField(
                    value = aiModel,
                    onValueChange = onAiModelChange,
                    label = "AI 模型名称（选填）",
                    placeholder = "gpt-4o-mini",
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
                    imeOptions = EditorInfo.IME_ACTION_NEXT,
                    modifier = Modifier.weight(0.85f)
                )
            }

            NativeSettingsField(
                value = aiApiKey,
                onValueChange = onAiApiKeyChange,
                label = "AI API 密钥（选填，仅疑难片名批量兜底）",
                placeholder = "sk-...",
                isPassword = true,
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
                imeOptions = EditorInfo.IME_ACTION_DONE,
                onImeAction = onSave
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SpatialPrimaryButton(
                    text = "加密保存刮削配置",
                    icon = Icons.Rounded.Lock,
                    height = 46.dp,
                    horizontalPadding = 22.dp,
                    onClick = onSave
                )
            }
        }

        // 右栏：WebDAV 扫库控制 + 智能刮削与 AI 实时监控
        Column(
            modifier = Modifier
                .weight(1.08f)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                color = SpatialPalette.ElevatedGlass,
                border = BorderStroke(0.95.dp, SpatialPalette.GlassRimBrush)
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(9.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Storage,
                                contentDescription = null,
                                tint = SpatialPalette.TextPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = "WebDAV 扫库控制",
                                style = MaterialTheme.typography.titleMedium,
                                color = SpatialPalette.TextPrimary
                            )
                        }
                        Surface(
                            shape = SpatialPalette.PillShape,
                            color = SpatialPalette.DeepGlass,
                            border = BorderStroke(0.8.dp, SpatialPalette.GlassBorderSubtle)
                        ) {
                            Text(
                                text = "上次扫描：${formatChineseScanTimestamp(selectedDavLastScanMs)}",
                                style = tabularNumberStyle(MaterialTheme.typography.labelSmall),
                                color = SpatialPalette.TextSecondary,
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 4.dp)
                            )
                        }
                    }

                    if (webDavServers.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            Text(
                                text = "目标 WebDAV（共 ${webDavServers.size} 个）",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = SpatialPalette.TextSecondary
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                webDavServers.forEach { dav ->
                                    val isChosen = dav.id == selectedDav?.id
                                    val davWhole = WebDavSettingsTargetPolicy.isWholeDavLibraryEnabled(dav)
                                    val favCount = dav.favoriteDirs.distinct().size
                                    val badge = when {
                                        davWhole -> "整盘"
                                        favCount > 0 -> "${favCount}目录"
                                        else -> "未设库"
                                    }
                                    val label = if (state.activeServer?.id == dav.id) {
                                        "${dav.name} · 当前 · $badge"
                                    } else {
                                        "${dav.name} · $badge"
                                    }
                                    CompactToggleChip(
                                        label = label,
                                        selected = isChosen,
                                        onClick = { selectedDavId = dav.id }
                                    )
                                }
                            }
                        }
                    }

                    if (selectedDav != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "整盘媒体库",
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = SpatialPalette.TextSecondary
                            )
                            SpatialSecondaryGlassButton(
                                text = if (isWholeDavStarred) "已整盘设为媒体库（点击取消）" else "将整个 DAV 设为媒体库",
                                icon = if (isWholeDavStarred) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                                accentColor = if (isWholeDavStarred) SpatialPalette.StarGold else SpatialPalette.TextPrimary,
                                containerColor = if (isWholeDavStarred) SpatialPalette.StarGold.copy(alpha = 0.16f) else SpatialPalette.SecondaryButtonBg,
                                hoverContainerColor = if (isWholeDavStarred) SpatialPalette.StarGold.copy(alpha = 0.25f) else SpatialPalette.SecondaryButtonHoverBg,
                                enabled = !hasActiveTask,
                                height = 38.dp,
                                horizontalPadding = 14.dp,
                                onClick = { onToggleWholeWebDavAsLibrary(selectedDav.id) }
                            )
                        }

                        if (scanScopeOptions.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                Text(
                                    text = "扫库与刮削范围",
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = SpatialPalette.TextSecondary
                                )
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    scanScopeOptions.forEach { option ->
                                        CompactToggleChip(
                                            label = option.label,
                                            selected = option.libraryId == effectiveScopeId,
                                            onClick = { selectedScopeId = option.libraryId }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "自动扫库策略",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = SpatialPalette.TextSecondary
                        )
                        Surface(
                            shape = SpatialPalette.PillShape,
                            color = SpatialPalette.SegmentedTrackBg,
                            border = BorderStroke(0.9.dp, SpatialPalette.GlassRimBrush)
                        ) {
                            Row(
                                modifier = Modifier.padding(3.dp),
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                CompactToggleChip(
                                    label = "智能增量（推荐）",
                                    selected = currentPolicy == WebDavScanPolicy.SMART_INCREMENTAL,
                                    onClick = {
                                        if (hasSelectedDav) {
                                            onUpdateWebDavScanPolicy(
                                                WebDavScanPolicy.SMART_INCREMENTAL,
                                                selectedDav?.id
                                            )
                                        }
                                    }
                                )
                                CompactToggleChip(
                                    label = "仅手动扫描",
                                    selected = currentPolicy == WebDavScanPolicy.MANUAL_ONLY,
                                    onClick = {
                                        if (hasSelectedDav) {
                                            onUpdateWebDavScanPolicy(
                                                WebDavScanPolicy.MANUAL_ONLY,
                                                selectedDav?.id
                                            )
                                        }
                                    }
                                )
                            }
                        }
                    }

                    Text(
                        text = when {
                            selectedDav == null -> "尚未添加 WebDAV 服务器。请先在「媒体源与隐私」页添加 WebDAV 后在此选择扫库。"
                            scanScopeOptions.isEmpty() ->
                                "当前选中：${selectedDav.name} · 尚未设置媒体库目录，可点击上方「将整个 DAV 设为媒体库」一键全盘入库，或在文件目录中点星指定目录。"
                            currentPolicy == WebDavScanPolicy.MANUAL_ONLY ->
                                "当前选中：${selectedDav.name} · 仅手动模式：直接秒开本地索引缓存，绝不自动扫网。"
                            else ->
                                "当前选中：${selectedDav.name} · 智能增量：24 小时内命中持久化索引秒开不重扫，仅对新增或变更目录做增量同步。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = SpatialPalette.TextMuted
                    )

                    if (activeBanner != null) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            color = SpatialPalette.DeepGlass,
                            border = BorderStroke(0.9.dp, SpatialPalette.GlassBorder)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 11.dp),
                                verticalArrangement = Arrangement.spacedBy(7.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (activeBanner.isActive) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(13.dp),
                                            strokeWidth = 1.8.dp,
                                            color = SpatialPalette.TextPrimary
                                        )
                                    }
                                    Text(
                                        text = activeBanner.title,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = SpatialPalette.TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    val pct = activeBanner.fraction
                                    if (pct != null) {
                                        Text(
                                            text = "${(pct.coerceIn(0f, 1f) * 100).toInt()}%",
                                            style = tabularNumberStyle(MaterialTheme.typography.labelMedium),
                                            color = SpatialPalette.TextPrimary
                                        )
                                    }
                                    if (activeBanner.isActive) {
                                        SpatialSecondaryGlassButton(
                                            text = "停止",
                                            icon = Icons.Rounded.Stop,
                                            accentColor = SpatialPalette.DangerRose,
                                            containerColor = SpatialPalette.DangerRose.copy(alpha = 0.14f),
                                            hoverContainerColor = SpatialPalette.DangerRose.copy(alpha = 0.24f),
                                            height = 34.dp,
                                            horizontalPadding = 12.dp,
                                            onClick = onCancelActiveTask
                                        )
                                    }
                                }
                                if (activeBanner.detail.isNotBlank()) {
                                    Text(
                                        text = activeBanner.detail,
                                        style = tabularNumberStyle(MaterialTheme.typography.bodySmall),
                                        color = SpatialPalette.TextSecondary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (activeBanner.fraction != null) {
                                    LinearProgressIndicator(
                                        progress = { activeBanner.fraction.coerceIn(0.02f, 1f) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(3.5.dp)
                                            .clip(CircleShape),
                                        color = SpatialPalette.ProgressActive,
                                        trackColor = SpatialPalette.ProgressTrack
                                    )
                                } else if (activeBanner.isActive) {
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

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        SpatialPrimaryButton(
                            text = "增量扫描",
                            icon = Icons.Rounded.Sync,
                            enabled = hasSelectedDav && scanScopeOptions.isNotEmpty() && !hasActiveTask,
                            height = 44.dp,
                            horizontalPadding = 16.dp,
                            onClick = { onTriggerWebDavScan(false, selectedDav?.id, effectiveScopeId) },
                            modifier = Modifier.weight(1f)
                        )
                        SpatialSecondaryGlassButton(
                            text = "强制全量重扫",
                            icon = Icons.Rounded.Refresh,
                            enabled = hasSelectedDav && scanScopeOptions.isNotEmpty() && !hasActiveTask,
                            height = 44.dp,
                            horizontalPadding = 16.dp,
                            onClick = { onTriggerWebDavScan(true, selectedDav?.id, effectiveScopeId) },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    SpatialSecondaryGlassButton(
                        text = if (selectedDav != null) "清除「${selectedDav.name}」缓存与重建索引（保留进度）" else "清除缓存与重建索引（保留观看进度）",
                        icon = Icons.Rounded.DeleteSweep,
                        accentColor = SpatialPalette.WarningAmber,
                        containerColor = SpatialPalette.WarningAmber.copy(alpha = 0.11f),
                        hoverContainerColor = SpatialPalette.WarningAmber.copy(alpha = 0.20f),
                        enabled = hasSelectedDav && !hasActiveTask,
                        height = 42.dp,
                        horizontalPadding = 16.dp,
                        onClick = { onClearWebDavCache(selectedDav?.id) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                color = SpatialPalette.ElevatedGlass,
                border = BorderStroke(0.95.dp, SpatialPalette.GlassRimBrush)
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(9.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                tint = SpatialPalette.TextPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = "智能刮削与 AI 监控",
                                style = MaterialTheme.typography.titleMedium,
                                color = SpatialPalette.TextPrimary
                            )
                        }
                        SpatialSecondaryGlassButton(
                            text = "查看实时刮削与 AI 明细",
                            icon = Icons.Rounded.Info,
                            height = 36.dp,
                            horizontalPadding = 13.dp,
                            onClick = onOpenScrapeDetailSheet
                        )
                    }

                    val aiConfigured = state.aiBaseUrl.isNotBlank() && state.aiApiKey.isNotBlank()
                    val aiModelLabel = when {
                        state.aiModel.isNotBlank() -> state.aiModel
                        aiConfigured -> "默认兼容模型"
                        else -> "未配置"
                    }
                    val progress = state.scrapeProgress
                    val budget = state.aiTokenBudget
                    val usedTokens = budget?.usedTokens ?: 0
                    val dailyLimit = budget?.dailyLimitTokens ?: AiTokenBudgetState.DEFAULT_DAILY_TOKEN_LIMIT
                    val usageFraction = budget?.usageFraction ?: 0f

                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = SpatialPalette.DeepGlass,
                        border = BorderStroke(0.85.dp, SpatialPalette.GlassBorderSubtle)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "AI 辅助状态 · $aiModelLabel",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = SpatialPalette.TextPrimary
                                )
                                Surface(
                                    shape = SpatialPalette.PillShape,
                                    color = when {
                                        (progress?.aiActiveCount ?: 0) > 0 -> SpatialPalette.SuccessMint.copy(alpha = 0.16f)
                                        budget?.isExhausted == true -> SpatialPalette.WarningAmber.copy(alpha = 0.16f)
                                        aiConfigured -> SpatialPalette.SecondaryButtonBg
                                        else -> SpatialPalette.ObsidianSurfaceSubtle
                                    }
                                ) {
                                    Text(
                                        text = when {
                                            (progress?.aiActiveCount ?: 0) > 0 -> "正在解析 ${progress?.aiActiveCount} 部"
                                            budget?.isExhausted == true -> "今日配额已满"
                                            aiConfigured -> "已就绪"
                                            else -> "未配置"
                                        },
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = when {
                                            (progress?.aiActiveCount ?: 0) > 0 -> SpatialPalette.SuccessMint
                                            budget?.isExhausted == true -> SpatialPalette.WarningAmber
                                            aiConfigured -> SpatialPalette.TextPrimary
                                            else -> SpatialPalette.TextMuted
                                        },
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp)
                                    )
                                }
                            }

                            Text(
                                text = progress?.aiLastDetail?.takeIf { it.isNotBlank() }
                                    ?: if (state.scrapeActivityLog.isNotEmpty()) {
                                        val aiHits = state.scrapeActivityLog.count { it.aiInvolved }
                                        "最近一次刮削已追踪 ${state.scrapeActivityLog.size} 部影片（其中 AI 参与 $aiHits 部），点击右上角可查看完整明细。"
                                    } else {
                                        "仅在本地 NFO 与常规 TMDB 搜索均未命中时自动触发 AI 批量解析，最大限度节省 Token。"
                                    },
                                style = MaterialTheme.typography.bodySmall,
                                color = SpatialPalette.TextSecondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "今日 Token 消耗",
                                    fontSize = 12.sp,
                                    color = SpatialPalette.TextMuted
                                )
                                Text(
                                    text = "$usedTokens / $dailyLimit Token（${budget?.requestCount ?: 0} 批）",
                                    style = tabularNumberStyle(MaterialTheme.typography.labelSmall),
                                    color = SpatialPalette.TextSecondary
                                )
                            }
                            LinearProgressIndicator(
                                progress = { usageFraction.coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .clip(CircleShape),
                                color = if (budget?.isExhausted == true) SpatialPalette.WarningAmber else SpatialPalette.ProgressActive,
                                trackColor = SpatialPalette.ProgressTrack
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        SpatialPrimaryButton(
                            text = if (isScrapeRunning) "正在后台刮削..." else "仅补全未刮削",
                            icon = Icons.Rounded.AutoAwesome,
                            enabled = hasSelectedDav && scanScopeOptions.isNotEmpty() && !hasActiveTask,
                            height = 44.dp,
                            horizontalPadding = 16.dp,
                            onClick = { onIncrementalRescrape(selectedDav?.id, effectiveScopeId) },
                            modifier = Modifier.weight(1f)
                        )
                        SpatialSecondaryGlassButton(
                            text = "全量重刮",
                            icon = Icons.Rounded.Refresh,
                            enabled = hasSelectedDav && scanScopeOptions.isNotEmpty() && !hasActiveTask,
                            height = 44.dp,
                            horizontalPadding = 16.dp,
                            onClick = { onForceRescrape(selectedDav?.id, effectiveScopeId) },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Text(
                        text = "影片详情页同时支持「换源匹配」，可手动输入 TMDB ID 精准修正冷门或同名影片。启用在线刮削时，仅会将解析后的片名或相对路径直连发送至您配置的 TMDB / 自定义 AI 接口。",
                        style = MaterialTheme.typography.bodySmall,
                        color = SpatialPalette.TextMuted
                    )

                    Text(
                        text = "TMDB 归属声明：This product uses the TMDB API but is not endorsed or certified by TMDB.（本产品使用 TMDB API，但未获得 TMDB 的认可或认证。）",
                        style = MaterialTheme.typography.labelSmall,
                        color = SpatialPalette.TextMuted
                    )
                }
            }
        }
    }
}

@Composable
private fun SubtitlesPreferencesTab(
    state: CinemaUiState,
    onUpdateSubtitleFontSize: (Float) -> Unit,
    onUpdateSubtitleBgAlpha: (Float) -> Unit,
    onUpdateSubtitleDistance: (Float) -> Unit,
    onUpdateSubtitleVerticalOffset: (Float) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        val previewShape = RoundedCornerShape(24.dp)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(210.dp)
                .clip(previewShape)
                .background(SubtitlePreviewCardBgBrush)
                .border(0.95.dp, SpatialPalette.GlassRimBrush, previewShape)
                .padding(22.dp)
        ) {
            Text(
                text = "实时空间字幕预览",
                fontSize = 12.5.sp,
                color = SpatialPalette.TextMuted,
                modifier = Modifier.align(Alignment.TopStart)
            )
            Text(
                text = "字幕层比例 ${(state.subtitleScale * 100f).roundToInt()}% · 播放时可在「音轨字幕」微调",
                style = tabularNumberStyle(MaterialTheme.typography.labelSmall),
                fontSize = 12.sp,
                color = SpatialPalette.TextMuted,
                modifier = Modifier.align(Alignment.TopEnd)
            )

            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 10.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF08090B).copy(alpha = state.subtitleBgAlpha.coerceIn(0f, 0.95f)))
                    .padding(horizontal = 22.dp, vertical = 10.dp)
            ) {
                Text(
                    text = "空间悬浮字幕预览 · 让每一帧对白清晰悬浮于眼前",
                    fontSize = state.subtitleFontSizeSp.coerceAtMost(32f).sp,
                    lineHeight = (state.subtitleFontSizeSp.coerceAtMost(32f) * 1.35f).sp,
                    color = SpatialPalette.TextPrimary,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Surface(
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(22.dp),
                color = SpatialPalette.ElevatedGlass,
                border = BorderStroke(0.9.dp, SpatialPalette.GlassRimBrush)
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "悬浮字幕字号",
                            style = MaterialTheme.typography.titleMedium,
                            color = SpatialPalette.TextPrimary
                        )
                        Text(
                            text = "${state.subtitleFontSizeSp.roundToInt()} sp",
                            style = tabularNumberStyle(MaterialTheme.typography.titleMedium),
                            color = SpatialPalette.TextPrimary
                        )
                    }

                    Slider(
                        value = state.subtitleFontSizeSp,
                        onValueChange = onUpdateSubtitleFontSize,
                        valueRange = CinemaUiState.MIN_SUBTITLE_FONT_SP..CinemaUiState.MAX_SUBTITLE_FONT_SP,
                        colors = SliderDefaults.colors(
                            thumbColor = Color.White,
                            activeTrackColor = SpatialPalette.ProgressActive,
                            inactiveTrackColor = SpatialPalette.ProgressTrack
                        )
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("小" to 18f, "标准" to 24f, "大" to 30f, "超大" to 36f).forEach { (label, size) ->
                            CompactToggleChip(
                                label = label,
                                selected = abs(state.subtitleFontSizeSp - size) < 1.5f,
                                onClick = { onUpdateSubtitleFontSize(size) }
                            )
                        }
                    }
                }
            }

            Surface(
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(22.dp),
                color = SpatialPalette.ElevatedGlass,
                border = BorderStroke(0.9.dp, SpatialPalette.GlassRimBrush)
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "字幕背景不透明度",
                            style = MaterialTheme.typography.titleMedium,
                            color = SpatialPalette.TextPrimary
                        )
                        Text(
                            text = "${(state.subtitleBgAlpha * 100f).roundToInt()}%",
                            style = tabularNumberStyle(MaterialTheme.typography.titleMedium),
                            color = SpatialPalette.TextPrimary
                        )
                    }

                    Slider(
                        value = state.subtitleBgAlpha,
                        onValueChange = onUpdateSubtitleBgAlpha,
                        valueRange = 0f..0.95f,
                        colors = SliderDefaults.colors(
                            thumbColor = Color.White,
                            activeTrackColor = SpatialPalette.ProgressActive,
                            inactiveTrackColor = SpatialPalette.ProgressTrack
                        )
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("透明" to 0f, "轻纱" to 0.40f, "标准" to 0.65f, "深邃" to 0.88f).forEach { (label, alpha) ->
                            CompactToggleChip(
                                label = label,
                                selected = abs(state.subtitleBgAlpha - alpha) < 0.06f,
                                onClick = { onUpdateSubtitleBgAlpha(alpha) }
                            )
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Surface(
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(22.dp),
                color = SpatialPalette.ElevatedGlass,
                border = BorderStroke(0.9.dp, SpatialPalette.GlassRimBrush)
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "字幕空间景深（远近）",
                            style = MaterialTheme.typography.titleMedium,
                            color = SpatialPalette.TextPrimary
                        )
                        Text(
                            text = String.format(Locale.US, "%.2f 米", state.subtitleDistanceMeters),
                            style = tabularNumberStyle(MaterialTheme.typography.titleMedium),
                            color = SpatialPalette.TextPrimary
                        )
                    }

                    Slider(
                        value = state.subtitleDistanceMeters,
                        onValueChange = onUpdateSubtitleDistance,
                        valueRange = CinemaUiState.MIN_SUBTITLE_DISTANCE_METERS..CinemaUiState.MAX_SUBTITLE_DISTANCE_METERS,
                        colors = SliderDefaults.colors(
                            thumbColor = Color.White,
                            activeTrackColor = SpatialPalette.ProgressActive,
                            inactiveTrackColor = SpatialPalette.ProgressTrack
                        )
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("近" to 1.55f, "标准" to CinemaUiState.DEFAULT_SUBTITLE_DISTANCE_METERS, "偏远" to 2.20f, "远" to 2.50f).forEach { (label, dist) ->
                            CompactToggleChip(
                                label = label,
                                selected = abs(state.subtitleDistanceMeters - dist) < 0.08f,
                                onClick = { onUpdateSubtitleDistance(dist) }
                            )
                        }
                    }
                }
            }

            Surface(
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(22.dp),
                color = SpatialPalette.ElevatedGlass,
                border = BorderStroke(0.9.dp, SpatialPalette.GlassRimBrush)
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "字幕垂直高度（俯仰角）",
                            style = MaterialTheme.typography.titleMedium,
                            color = SpatialPalette.TextPrimary
                        )
                        Text(
                            text = String.format(Locale.US, "%+.1f°", state.subtitleVerticalOffsetDeg),
                            style = tabularNumberStyle(MaterialTheme.typography.titleMedium),
                            color = SpatialPalette.TextPrimary
                        )
                    }

                    Slider(
                        value = state.subtitleVerticalOffsetDeg,
                        onValueChange = onUpdateSubtitleVerticalOffset,
                        valueRange = CinemaUiState.MIN_SUBTITLE_PITCH_OFFSET_DEG..CinemaUiState.MAX_SUBTITLE_PITCH_OFFSET_DEG,
                        colors = SliderDefaults.colors(
                            thumbColor = Color.White,
                            activeTrackColor = SpatialPalette.ProgressActive,
                            inactiveTrackColor = SpatialPalette.ProgressTrack
                        )
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("偏低" to -13.0f, "标准" to CinemaUiState.DEFAULT_SUBTITLE_PITCH_OFFSET_DEG, "居中" to -2.0f, "偏高" to 2.0f).forEach { (label, deg) ->
                            CompactToggleChip(
                                label = label,
                                selected = abs(state.subtitleVerticalOffsetDeg - deg) < 1.2f,
                                onClick = { onUpdateSubtitleVerticalOffset(deg) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiagnosticsLogTab(
    logPreview: String?,
    onExportRedactedLog: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "脱敏诊断日志",
                    style = MaterialTheme.typography.titleLarge,
                    color = SpatialPalette.TextPrimary
                )
                Text(
                    text = "导出日志前已自动隐去域名、IP、访问令牌与媒体文件路径，可放心用于连接与播放排错。",
                    style = MaterialTheme.typography.bodySmall,
                    color = SpatialPalette.TextMuted
                )
            }

            SpatialPrimaryButton(
                text = "导出 / 刷新日志",
                icon = Icons.Rounded.Refresh,
                height = 44.dp,
                onClick = onExportRedactedLog
            )
        }

        val logBoxShape = RoundedCornerShape(20.dp)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(logBoxShape)
                .background(SpatialPalette.DeepGlass)
                .border(0.9.dp, SpatialPalette.GlassBorder, logBoxShape)
                .verticalScroll(rememberScrollState())
                .padding(18.dp)
        ) {
            Text(
                text = logPreview
                    ?: "点击右上角「导出 / 刷新日志」生成自动脱敏后的连接与播放诊断记录。",
                fontSize = 13.5.sp,
                lineHeight = 21.sp,
                fontFamily = FontFamily.Monospace,
                color = if (logPreview != null) SpatialPalette.TextSecondary else SpatialPalette.TextMuted
            )
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = SpatialPalette.ObsidianSurfaceSubtle,
            border = BorderStroke(0.85.dp, SpatialPalette.GlassBorderSubtle)
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "关于 MiruEX · 隐私、TMDB 归属与开源许可声明",
                    style = MaterialTheme.typography.labelLarge,
                    color = SpatialPalette.TextPrimary
                )
                Text(
                    text = "MiruEX 仅为本地与自建媒体服务器播放器客户端，不提供任何影视内容或数据源；开发者不收集任何遥测或用户数据，所有凭据仅加密保存在本机。\n" +
                        "TMDB：This product uses the TMDB API but is not endorsed or certified by TMDB.\n" +
                        "开源与第三方组件：基于 Meta Spatial SDK、AndroidX Media3、Jellyfin Media3 FFmpeg Decoder、libass-android、Jetpack Compose、OkHttp 与 Coil 构建，详见 APK 内 THIRD_PARTY_NOTICES.txt 与仓库 LICENSE / LICENSE-EXCEPTION.md。",
                    style = MaterialTheme.typography.bodySmall,
                    color = SpatialPalette.TextMuted,
                    lineHeight = 18.sp
                )
            }
        }
    }
}

@Composable
private fun CompactToggleChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val hoverState = rememberSpatialHoverState()
    val bgColorState = animateColorAsState(
        targetValue = when {
            selected -> SpatialPalette.PrimaryButtonBg
            hoverState.isPressed -> SpatialPalette.PressedNavGlassBg
            hoverState.isHovered -> SpatialPalette.SecondaryButtonHoverBg
            else -> SpatialPalette.ObsidianSurfaceSubtle
        },
        animationSpec = tween(110),
        label = "compactToggleBg"
    )
    Box(
        modifier = modifier
            .height(34.dp)
            .spatialHoverScale(
                hovered = hoverState.isHovered && !selected,
                pressed = hoverState.isPressed,
                targetScale = 1.028f,
                pressedScale = 0.97f
            )
            .clip(SpatialPalette.PillShape)
            .drawBehind { drawRect(bgColorState.value) }
            .hoverable(hoverState.interactionSource)
            .clickable(
                interactionSource = hoverState.interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 14.dp),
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

@Composable
private fun CompactActionChip(
    label: String,
    accent: Color,
    onClick: () -> Unit
) {
    val hoverState = rememberSpatialHoverState()
    val shape = SpatialPalette.PillShape
    Box(
        modifier = Modifier
            .height(34.dp)
            .spatialHoverScale(
                hovered = hoverState.isHovered,
                pressed = hoverState.isPressed,
                targetScale = 1.028f,
                pressedScale = 0.97f
            )
            .clip(shape)
            .background(
                when {
                    hoverState.isPressed -> SpatialPalette.SecondaryButtonPressedBg
                    hoverState.isHovered -> SpatialPalette.SecondaryButtonHoverBg
                    else -> SpatialPalette.SecondaryButtonBg
                }
            )
            .border(
                width = 0.9.dp,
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
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            color = accent,
            maxLines = 1
        )
    }
}

/**
 * 基于原生 Android `EditText` 的紧凑玻璃搜索胶囊，保证 Quest 3 面板点击搜索框稳定唤起系统虚拟键盘不失焦。
 * 当被详情页或设置弹窗遮罩覆盖时（isInteractive = false），隐藏底层原生 View 避免焦点/射线穿透。
 */
@Composable
internal fun NativeSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    isInteractive: Boolean = true
) {
    var isFocused by remember { mutableStateOf(false) }
    val hoverState = rememberSpatialHoverState()
    val latestOnValueChange = remember { mutableStateOf(onValueChange) }.also { it.value = onValueChange }
    val isProgrammaticUpdate = remember { mutableStateOf(false) }
    val shape = SpatialPalette.PillShape

    Row(
        modifier = modifier
            .height(42.dp)
            .clip(shape)
            .background(
                when {
                    isFocused -> SpatialPalette.HoverGlass
                    hoverState.isHovered -> SpatialPalette.ElevatedGlass
                    else -> SpatialPalette.SegmentedTrackBg
                }
            )
            .border(
                width = if (isFocused || hoverState.isHovered) 1.25.dp else 0.9.dp,
                brush = if (isFocused || hoverState.isHovered) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
                shape = shape
            )
            .hoverable(hoverState.interactionSource, enabled = isInteractive)
            .padding(start = 15.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = null,
            tint = if (isFocused) SpatialPalette.TextPrimary else SpatialPalette.TextMuted,
            modifier = Modifier.size(18.dp)
        )

        AndroidView(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
            factory = { ctx ->
                EditText(ctx).apply {
                    background = null
                    setTextColor(0xFFF5F5F7.toInt())
                    setHintTextColor(0xFF7B8396.toInt())
                    hint = placeholder
                    textSize = 14f
                    isSingleLine = true
                    maxLines = 1
                    setPadding(0, 6, 0, 6)
                    isFocusable = isInteractive
                    isFocusableInTouchMode = isInteractive
                    isEnabled = isInteractive
                    visibility = if (isInteractive) View.VISIBLE else View.INVISIBLE
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    imeOptions = EditorInfo.IME_ACTION_SEARCH
                    transformationMethod = SingleLineTransformationMethod.getInstance()
                    setText(value)
                    setSelection(value.length)

                    setOnFocusChangeListener { _, hasFocus ->
                        isFocused = hasFocus
                    }

                    addTextChangedListener(object : TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                        override fun afterTextChanged(s: Editable?) {
                            if (!isProgrammaticUpdate.value) {
                                latestOnValueChange.value(s?.toString().orEmpty())
                            }
                        }
                    })
                }
            },
            update = { editText ->
                val targetVis = if (isInteractive) View.VISIBLE else View.INVISIBLE
                if (editText.visibility != targetVis) {
                    editText.visibility = targetVis
                }
                if (editText.isEnabled != isInteractive) {
                    editText.isEnabled = isInteractive
                    editText.isFocusable = isInteractive
                    editText.isFocusableInTouchMode = isInteractive
                    if (!isInteractive && editText.hasFocus()) {
                        editText.clearFocus()
                    }
                }
                if (editText.hint?.toString() != placeholder) {
                    editText.hint = placeholder
                }
                val currentText = editText.text?.toString().orEmpty()
                if (currentText != value) {
                    isProgrammaticUpdate.value = true
                    editText.setText(value)
                    editText.setSelection(value.length)
                    isProgrammaticUpdate.value = false
                }
            }
        )

        if (value.isNotEmpty() && isInteractive) {
            val handMode = LocalHandTrackingActive.current
            SpatialGlassIconButton(
                icon = Icons.Rounded.Close,
                contentDescription = "清空搜索",
                size = if (handMode) 44.dp else 32.dp,
                iconSize = if (handMode) 20.dp else 15.dp,
                shape = CircleShape,
                containerColor = if (handMode) SpatialPalette.SecondaryButtonBg else Color.Transparent,
                tint = if (handMode) SpatialPalette.TextPrimary else SpatialPalette.TextSecondary,
                onClick = { onValueChange("") }
            )
        }
    }
}

/**
 * 基于原生 Android `EditText` 的空间面板输入框。
 *
 * 直接绑定 Activity Window 与 Horizon OS `KeyboardInputMethodService`，
 * 彻底规避 Jetpack Compose `OutlinedTextField` 在 Quest 3 弹出系统虚拟键盘时
 * 因覆层窗口焦点切换导致的失焦问题，并原生支持 `IME_ACTION_NEXT` 顺序跳焦。
 */
@Composable
internal fun NativeSettingsField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    modifier: Modifier = Modifier,
    isPassword: Boolean = false,
    inputType: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
    imeOptions: Int = EditorInfo.IME_ACTION_NEXT,
    onEditTextReady: (EditText) -> Unit = {},
    onEditTextRelease: (EditText) -> Unit = {},
    onImeAction: () -> Unit = {}
) {
    var isFocused by remember { mutableStateOf(false) }
    var passwordVisible by remember { mutableStateOf(false) }
    val latestOnValueChange = remember { mutableStateOf(onValueChange) }.also { it.value = onValueChange }
    val latestOnImeAction = remember { mutableStateOf(onImeAction) }.also { it.value = onImeAction }
    val latestOnEditTextRelease = remember { mutableStateOf(onEditTextRelease) }.also { it.value = onEditTextRelease }
    val isProgrammaticUpdate = remember { mutableStateOf(false) }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Text(
            text = label,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            color = if (isFocused) SpatialPalette.TextPrimary else SpatialPalette.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 4.dp)
        )
        val fieldShape = RoundedCornerShape(14.dp)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .clip(fieldShape)
                .background(if (isFocused) SpatialPalette.HoverGlass else SpatialPalette.DeepGlass)
                .border(
                    width = if (isFocused) 1.35.dp else 0.9.dp,
                    brush = if (isFocused) SpatialPalette.FocusRimBrush else SpatialPalette.GlassRimBrush,
                    shape = fieldShape
                )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AndroidView(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    factory = { ctx ->
                        EditText(ctx).apply {
                            background = null
                            setTextColor(0xFFF5F5F7.toInt())
                            setHintTextColor(0xFF7B8396.toInt())
                            hint = placeholder
                            textSize = 14.5f
                            isSingleLine = true
                            maxLines = 1
                            setPadding(0, 6, 0, 6)
                            isFocusable = true
                            isFocusableInTouchMode = true
                            this.inputType = inputType
                            this.imeOptions = imeOptions
                            transformationMethod = if (isPassword && !passwordVisible) {
                                PasswordTransformationMethod.getInstance()
                            } else {
                                SingleLineTransformationMethod.getInstance()
                            }
                            setText(value)
                            setSelection(value.length)

                            setOnFocusChangeListener { _, hasFocus ->
                                isFocused = hasFocus
                                if (hasFocus) {
                                    post {
                                        val len = text?.length ?: 0
                                        if (selectionStart == 0 && selectionEnd == 0 && len > 0) {
                                            setSelection(len)
                                        }
                                    }
                                }
                            }

                            addTextChangedListener(object : TextWatcher {
                                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                                override fun afterTextChanged(s: Editable?) {
                                    if (!isProgrammaticUpdate.value) {
                                        latestOnValueChange.value(s?.toString().orEmpty())
                                    }
                                }
                            })

                            setOnEditorActionListener { _, actionId, event ->
                                val isSubmit = actionId == EditorInfo.IME_ACTION_NEXT ||
                                    actionId == EditorInfo.IME_ACTION_DONE ||
                                    actionId == EditorInfo.IME_ACTION_GO ||
                                    (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_UP)
                                if (isSubmit) {
                                    latestOnImeAction.value()
                                    true
                                } else {
                                    false
                                }
                            }

                            onEditTextReady(this)
                        }
                    },
                    update = { editText ->
                        onEditTextReady(editText)
                        if (editText.hint?.toString() != placeholder) {
                            editText.hint = placeholder
                        }
                        if (editText.inputType != inputType) {
                            val sel = editText.selectionEnd.coerceAtLeast(0)
                            editText.inputType = inputType
                            editText.setSelection(sel.coerceAtMost(editText.text?.length ?: 0))
                        }
                        if (editText.imeOptions != imeOptions) {
                            editText.imeOptions = imeOptions
                        }
                        val desiredMethod = if (isPassword && !passwordVisible) {
                            PasswordTransformationMethod.getInstance()
                        } else {
                            SingleLineTransformationMethod.getInstance()
                        }
                        if (editText.transformationMethod != desiredMethod) {
                            val sel = editText.selectionEnd.coerceAtLeast(0)
                            editText.transformationMethod = desiredMethod
                            editText.setSelection(sel.coerceAtMost(editText.text?.length ?: 0))
                        }
                        val currentText = editText.text?.toString().orEmpty()
                        if (currentText != value) {
                            isProgrammaticUpdate.value = true
                            editText.setText(value)
                            editText.setSelection(value.length)
                            isProgrammaticUpdate.value = false
                        }
                    },
                    onRelease = { editText ->
                        editText.onFocusChangeListener = null
                        editText.setOnEditorActionListener(null)
                        latestOnEditTextRelease.value(editText)
                    }
                )

                if (isPassword) {
                    SpatialGlassIconButton(
                        icon = if (passwordVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        contentDescription = if (passwordVisible) "隐藏密码" else "显示密码",
                        size = 36.dp,
                        iconSize = 18.dp,
                        shape = CircleShape,
                        containerColor = Color.Transparent,
                        tint = SpatialPalette.TextSecondary,
                        onClick = { passwordVisible = !passwordVisible }
                    )
                }
            }
        }
    }
}
