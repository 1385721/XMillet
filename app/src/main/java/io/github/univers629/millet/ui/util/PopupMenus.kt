package io.github.univers629.millet.ui.util

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.PopupPositionProvider as ComposePopupPositionProvider
import io.github.univers629.millet.ui.theme.LocalPopupMaterial
import io.github.univers629.millet.ui.theme.PopupMaterial
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.DropdownImpl
import top.yukonga.miuix.kmp.basic.ListPopupColumn as MiuixListPopupColumn
import top.yukonga.miuix.kmp.basic.ListPopupDefaults
import top.yukonga.miuix.kmp.glass.GlassPopupAnchor
import top.yukonga.miuix.kmp.glass.GlassPopupItem
import top.yukonga.miuix.kmp.glass.GlassTransformPopup
import top.yukonga.miuix.kmp.glass.rememberGlassPopupAnchor
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.MiuixPopupUtils.Companion.PopupLayout

/** 纯色菜单与触发按钮之间的垂直间距。 */
private val MenuPopupGap = 6.dp

/** 纯色菜单面板距屏幕边缘的安全留白。 */
private val MenuPopupEdgeMargin = 12.dp

/** 纯色菜单面板的圆角，与 Miuix ListPopup 保持一致。 */
private val MenuPopupCornerRadius = 16.dp

/** 纯色菜单关闭淡出期间屏蔽二次点击。 */
private val LocalMenuInteractive = compositionLocalOf { true }

/**
 * 顶栏按钮与其弹出菜单之间显式共享的锚点。
 *
 * 由 [rememberMenuAnchor] 创建，同时交给 [BarIconButton] 与其后的 [MilletListPopup]：
 * - 玻璃材质用它做「从按钮变形展开」的库内锚点；
 * - 纯色材质用它记录的窗口像素边界，把经典菜单面板对齐到按钮下缘。
 */
class MenuAnchor internal constructor(val glass: GlassPopupAnchor) {
    /** 按钮在窗口坐标系里的像素边界（纯色菜单定位用）。 */
    internal var bounds: Rect by mutableStateOf(Rect.Zero)

    /** 按钮当前的图标内容（玻璃菜单从按钮展开时的锚点内容）。 */
    internal var icon: @Composable () -> Unit by mutableStateOf({})
}

/** 创建一组「按钮 + 弹出菜单」共享的锚点。 */
@Composable
fun rememberMenuAnchor(): MenuAnchor {
    val glass = rememberGlassPopupAnchor()
    return remember(glass) { MenuAnchor(glass) }
}

/**
 * 弹出菜单：按 [LocalPopupMaterial] 分派玻璃菜单或经典纯色菜单。
 *
 * 调用方只需要提供 [anchor]，定位与收起行为由这里统一处理，不再依赖「紧跟在按钮之后调用」之类的约定。
 */
@Composable
fun MilletListPopup(
    show: Boolean,
    anchor: MenuAnchor,
    onDismissRequest: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    when (LocalPopupMaterial.current) {
        PopupMaterial.Glass -> GlassListPopup(show, anchor, onDismissRequest, content)
        PopupMaterial.Solid -> SolidListPopup(show, anchor, onDismissRequest, content)
    }
}

/** 玻璃菜单：从触发按钮变形展开，收起时缩回按钮本身。 */
@Composable
private fun GlassListPopup(
    show: Boolean,
    anchor: MenuAnchor,
    onDismissRequest: (() -> Unit)?,
    content: @Composable () -> Unit,
) {
    val mounted = remember { mutableStateOf(false) }
    LaunchedEffect(show) {
        if (show) {
            mounted.value = true
        } else if (mounted.value) {
            // 留出收起弹簧动画时间后尽快卸载全屏拦截层，避免长期吞掉触摸。
            delay(480)
            mounted.value = false
        }
    }
    if (!mounted.value) return
    val popupBackdrop = LocalPopupMenuBackdrop.current
    PopupLayout(
        visible = mounted,
        enableWindowDim = false,
        enableBackHandler = false,
        enterTransition = EnterTransition.None,
        exitTransition = ExitTransition.None,
    ) {
        // 库的 updateTransition 首次组合即取目标值；先以关闭态挂载一帧，展开才会走动画。
        val entered = remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { entered.value = true }
        Box(modifier = Modifier.fillMaxSize()) {
            GlassTransformPopup(
                show = show && entered.value,
                onDismissRequest = { onDismissRequest?.invoke() },
                anchor = anchor.glass,
                backdrop = popupBackdrop,
                anchorContent = { anchor.icon() },
            ) {
                content()
            }
        }
    }
}

/**
 * 纯色菜单：Miuix 风格的面板，带阴影与细边框区分卡片背景，用独立窗口（[Popup]）渲染。
 */
@Composable
private fun SolidListPopup(
    show: Boolean,
    anchor: MenuAnchor,
    onDismissRequest: (() -> Unit)?,
    content: @Composable () -> Unit,
) {
    val mounted = remember { mutableStateOf(false) }
    LaunchedEffect(show) {
        if (show) {
            mounted.value = true
        } else if (mounted.value) {
            // 留出收起淡出时间，结束后移除窗口。
            delay(200)
            mounted.value = false
        }
    }
    if (!mounted.value) return

    val density = LocalDensity.current
    val gapPx = with(density) { MenuPopupGap.roundToPx() }
    val edgeMarginPx = with(density) { MenuPopupEdgeMargin.roundToPx() }
    val positionProvider = remember(anchor, gapPx, edgeMarginPx) {
        AnchorWindowPositionProvider(anchor, gapPx, edgeMarginPx)
    }
    val entered = remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered.value = true }
    val fraction by animateFloatAsState(
        targetValue = if (show && entered.value) 1f else 0f,
        animationSpec = ListPopupDefaults.FractionAnimationSpec,
    )
    val alpha by animateFloatAsState(
        targetValue = if (show && entered.value) 1f else 0f,
        animationSpec = tween(durationMillis = if (show) 200 else 150),
    )
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val panelShape = RoundedCornerShape(MenuPopupCornerRadius)

    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = { onDismissRequest?.invoke() },
        properties = PopupProperties(focusable = show),
    ) {
        Box(
            modifier = Modifier
                .graphicsLayer {
                    this.alpha = alpha
                    val scale = 0.15f + 0.85f * fraction
                    scaleX = scale
                    scaleY = scale
                    transformOrigin = TransformOrigin(if (isRtl) 0f else 1f, 0f)
                }
                .shadow(
                    elevation = 10.dp,
                    shape = panelShape,
                    clip = false,
                )
                .clip(panelShape)
                .background(MiuixTheme.colorScheme.surfaceContainer)
                .border(
                    width = 0.5.dp,
                    color = MiuixTheme.colorScheme.outline.copy(alpha = 0.28f),
                    shape = panelShape,
                ),
        ) {
            CompositionLocalProvider(LocalMenuInteractive provides show) {
                MiuixListPopupColumn { content() }
            }
        }
    }
}

/**
 * 纯色菜单定位：LTR 对齐按钮右缘下方，RTL 对齐按钮左缘下方，并保留屏幕边缘安全留白。
 */
private class AnchorWindowPositionProvider(
    private val anchor: MenuAnchor,
    private val gapPx: Int,
    private val edgeMarginPx: Int,
) : ComposePopupPositionProvider {

    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val bounds = anchor.bounds
        val hasBounds = bounds.width > 0f && bounds.height > 0f
        val rawX = if (layoutDirection == LayoutDirection.Rtl) {
            if (hasBounds) bounds.left.toInt() else anchorBounds.left
        } else {
            (if (hasBounds) bounds.right.toInt() else anchorBounds.right) - popupContentSize.width
        }
        val rawY = (if (hasBounds) bounds.bottom.toInt() else anchorBounds.bottom) + gapPx
        val maxX = (windowSize.width - popupContentSize.width - edgeMarginPx).coerceAtLeast(edgeMarginPx)
        val maxY = (windowSize.height - popupContentSize.height - edgeMarginPx).coerceAtLeast(edgeMarginPx)
        return IntOffset(
            x = rawX.coerceIn(edgeMarginPx.coerceAtMost(maxX), maxX),
            y = rawY.coerceIn(edgeMarginPx.coerceAtMost(maxY), maxY),
        )
    }
}

/** 菜单项：玻璃材质走库的玻璃菜单项，纯色材质走经典 Dropdown 项。 */
@Composable
fun MilletMenuItem(
    text: String,
    isSelected: Boolean = false,
    optionSize: Int = 1,
    index: Int = 0,
    onSelectedIndexChange: (Int) -> Unit,
) {
    val interactive = LocalMenuInteractive.current
    val guardedOnSelect: (Int) -> Unit = { idx ->
        if (interactive) onSelectedIndexChange(idx)
    }
    when (LocalPopupMaterial.current) {
        PopupMaterial.Glass -> GlassPopupItem(
            text = text,
            selected = isSelected,
            onClick = { guardedOnSelect(index) },
        )
        PopupMaterial.Solid -> DropdownImpl(
            text = text,
            optionSize = optionSize,
            isSelected = isSelected,
            index = index,
            onSelectedIndexChange = guardedOnSelect,
        )
    }
}
