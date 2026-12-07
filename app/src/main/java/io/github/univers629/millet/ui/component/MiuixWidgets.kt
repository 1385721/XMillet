package io.github.univers629.millet.ui.component
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.glass.GlassPopupItem

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.univers629.millet.ui.theme.isInDarkTheme
import kotlin.math.abs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.DropdownColors
import top.yukonga.miuix.kmp.basic.DropdownDefaults
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.PopupPositionProvider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.nav.core.LocalNavTransitionScope
import top.yukonga.miuix.kmp.theme.LocalDismissState
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.theme.MiuixTheme.isDynamicColor
import top.yukonga.miuix.kmp.utils.PressFeedbackType
import top.yukonga.miuix.kmp.utils.SinkFeedback
import top.yukonga.miuix.kmp.utils.pressable

enum class WarningLevel {
    Error,
    Notice
}

private val StatusTagShape = RoundedCornerShape(4.dp)
private val StatusTagDefaultPadding = PaddingValues(horizontal = 4.dp, vertical = 1.dp)
private val ListRowCardClipShape = RoundedCornerShape(CardDefaults.CornerRadius)
private val SharedSinkFeedback = SinkFeedback()

/**
 * 面向高频重复列表项（进程列表 / 应用策略 / 模板用户 / 云白名单）的轻量圆角卡片：
 *
 * 标准 Miuix `Card` 内部调用 `squircleSurface`（离屏 FBO + AGSL DstIn 蒙版），
 * 逐行 `squircleBackground` 在 OpenGL Skia 上也会按卡片触发多次自定义 RuntimeShader 程序切换。
 * 列表项改用纯硬件批处理的 `RoundedCornerShape(16.dp)` 背景与按压下沉反馈，消除同屏 20+ 卡片时的渲染命令提交尖峰。
 */
@Composable
fun FlatSquircleRowCard(
    modifier: Modifier = Modifier,
    insideMargin: PaddingValues = CardDefaults.InsideMargin,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val containerColor = colorScheme.surfaceContainer
    if (onClick != null) {
        val interactionSource = remember { MutableInteractionSource() }
        val indication = LocalIndication.current
        Column(
            modifier = modifier
                .pressable(
                    interactionSource = interactionSource,
                    indication = SharedSinkFeedback,
                    delay = null,
                )
                .clip(ListRowCardClipShape)
                .background(containerColor)
                .clickable(
                    interactionSource = interactionSource,
                    indication = indication,
                    onClick = onClick,
                )
                .padding(insideMargin),
            content = content,
        )
    } else {
        Column(
            modifier = modifier
                .background(containerColor, ListRowCardClipShape)
                .padding(insideMargin),
            content = content,
        )
    }
}

/**
 * 等待 `NavDisplay` 进场滑移基本落定后再一次性呈现应用列表，避免首帧同步组合整屏重型应用卡片
 * 阻塞滑入动画，同时避免用固定高度骨架占位替换变高卡片时产生纵向高度波动。
 *
 * 首次展开后状态保持为 `true`，后续搜索、切换分类或从更深子页返回均即时展示。
 */
@Composable
fun rememberTransitionSettledListReady(): Boolean {
    val transitionScope = LocalNavTransitionScope.current
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(transitionScope) {
        if (ready) return@LaunchedEffect
        // 留出首帧让 NavDisplay 的 animateTopTo 启动，随后在滑移落定（剩余位移 < 2%）时立即展开；
        // 附加 450ms 超时兜底，防止异常打断或无转场宿主导致列表长期空白。
        withFrameNanos { }
        withTimeoutOrNull(450L) {
            snapshotFlow { !transitionScope.isRunning && abs(transitionScope.relativeDepth) < 0.02f }
                .first { it }
        }
        ready = true
    }
    return ready
}

/** 与 [rememberTransitionSettledListReady] 配合的短时长透明度渐入（只读于 `graphicsLayer` 绘制阶段，零重组）。 */
@Composable
fun rememberListRevealAlpha(ready: Boolean): State<Float> = animateFloatAsState(
    targetValue = if (ready) 1f else 0f,
    animationSpec = tween(durationMillis = 120),
    label = "ListRevealAlpha",
)

/**
 * 列表首次加载或页面转场期间展示的轻量级居中绕圈指示器。
 */
@Composable
fun ListLoadingIndicator(
    modifier: Modifier = Modifier,
    label: String? = "正在加载列表…",
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        InfiniteProgressIndicator(color = colorScheme.primary)
        if (!label.isNullOrEmpty()) {
            Text(
                text = label,
                fontSize = 12.sp,
                color = colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}

@Composable
fun StatusTagMiuix(
    label: String,
    modifier: Modifier = Modifier,
    backgroundColor: Color = colorScheme.primary.copy(alpha = 0.85f),
    contentColor: Color = colorScheme.onPrimary,
    fontSize: androidx.compose.ui.unit.TextUnit = 8.sp,
    paddingValues: PaddingValues = StatusTagDefaultPadding,
    // 非 null 时画描边而不填充实底，用于把「次要/依附性」标签和「强调」标签区分开
    borderColor: Color? = null
) {
    Box(
        modifier = modifier
            .background(color = backgroundColor, shape = StatusTagShape)
            .then(
                if (borderColor != null) Modifier.border(1.dp, borderColor, StatusTagShape)
                else Modifier
            )
    ) {
        Text(
            modifier = Modifier.padding(paddingValues),
            text = label,
            color = contentColor,
            fontSize = fontSize,
            fontWeight = FontWeight(750),
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
fun WarningCard(
    message: String,
    modifier: Modifier = Modifier,
    level: WarningLevel = WarningLevel.Error,
    onClick: (() -> Unit)? = null,
    action: (@Composable () -> Unit)? = null,
) {
    val isDark = isInDarkTheme()
    val containerColor = when {
        isDynamicColor -> when (level) {
            WarningLevel.Error -> colorScheme.errorContainer
            WarningLevel.Notice -> colorScheme.tertiaryContainer
        }
        isDark -> when (level) {
            WarningLevel.Error -> Color(0xFF310808)
            WarningLevel.Notice -> Color(0xFF3E2F1B)
        }
        else -> when (level) {
            WarningLevel.Error -> Color(0xFFF8E2E2)
            WarningLevel.Notice -> Color(0xFFFFF0DB)
        }
    }
    val contentColor = when {
        isDynamicColor -> when (level) {
            WarningLevel.Error -> colorScheme.onErrorContainer
            WarningLevel.Notice -> colorScheme.onTertiaryContainer
        }
        else -> when (level) {
            WarningLevel.Error -> Color(0xFFF72727)
            WarningLevel.Notice -> Color(0xFFF5A623)
        }
    }

    Card(
        modifier = modifier,
        onClick = { onClick?.invoke() },
        colors = CardDefaults.defaultColors(
            color = containerColor,
            contentColor = contentColor,
        ),
        showIndication = onClick != null,
        pressFeedbackType = PressFeedbackType.Sink
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = message,
                fontSize = 14.sp,
                modifier = Modifier.weight(1f)
            )
            action?.invoke()
        }
    }
}

@Composable
fun DropdownItem(
    modifier: Modifier = Modifier,
    text: String,
    optionSize: Int,
    index: Int,
    dropdownColors: DropdownColors = DropdownDefaults.dropdownColors(),
    onSelectedIndexChange: (Int) -> Unit
) {
    // OS4 玻璃菜单项：按压即时高亮、松手渐隐，与 GlassPopup 动效一致
    GlassPopupItem(
        text = text,
        modifier = modifier,
        onClick = { onSelectedIndexChange(index) },
    )
}

object ListPopupDefaults {
    val MenuPositionProvider = object : PopupPositionProvider {
        override fun calculatePosition(
            anchorBounds: IntRect,
            windowBounds: IntRect,
            layoutDirection: LayoutDirection,
            popupContentSize: IntSize,
            popupMargin: IntRect,
            alignment: PopupPositionProvider.Align,
        ): IntOffset {
            val offsetX = anchorBounds.right - popupContentSize.width - popupMargin.right
            val offsetY = anchorBounds.bottom + popupMargin.top
            return IntOffset(
                x = offsetX.coerceIn(
                    windowBounds.left,
                    (windowBounds.right - popupContentSize.width - popupMargin.right).coerceAtLeast(windowBounds.left),
                ),
                y = offsetY.coerceIn(
                    (windowBounds.top + popupMargin.top).coerceAtMost(windowBounds.bottom - popupContentSize.height - popupMargin.bottom),
                    windowBounds.bottom - popupContentSize.height - popupMargin.bottom,
                ),
            )
        }

        override fun getMargins(): PaddingValues = PaddingValues(start = 20.dp)
    }
}

@Composable
fun MiuixConfirmDialog(
    show: Boolean,
    title: String,
    message: String,
    confirmText: String = "确定",
    dismissText: String? = "取消",
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    OverlayDialog(
        show = show,
        modifier = Modifier.windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Top)),
        onDismissRequest = onDismiss,
        content = {
            DialogBackHandler { onDismiss() }
            val dismissState = LocalDismissState.current
            ProgressiveDialogLayout(
                title = title,
                footerPadding = PaddingValues(top = 18.dp),
                footer = {
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (dismissText != null) {
                    TextButton(
                        text = dismissText,
                        onClick = {
                            onDismiss()
                            dismissState?.invoke()
                        },
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(16.dp))
                }
                TextButton(
                    text = confirmText,
                    onClick = {
                        onConfirm()
                        dismissState?.invoke()
                    },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary()
                )
            }
                },
            ) {
                Text(
                    text = message,
                    color = colorScheme.onSurfaceVariantSummary,
                    fontSize = 14.sp
                )
            }
        }
    )
}
