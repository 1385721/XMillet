package io.github.univers629.millet.ui.util

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import io.github.univers629.millet.ui.theme.LocalBlurMode
import io.github.univers629.millet.ui.theme.LocalEnableProgressiveBlur
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurColors
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.blur.textureBlur
import top.yukonga.miuix.kmp.material.isRenderEffectSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun rememberBlurBackdrop(enableBlur: Boolean): LayerBackdrop? {
    if (!enableBlur || !isRenderEffectSupported()) return null
    return rememberLayerBackdrop(backgroundColor = MiuixTheme.colorScheme.surface)
}

/**
 * 判定页面内容是否需要录制顶栏 / 下拉菜单所需的离屏背景采样源（[LayerBackdrop]）：
 * - 高斯模糊档位（非渐进式）顶栏始终绘整块毛玻璃，需要持续录制；
 * - 渐进式模糊档位在列表停在顶部且无下拉弹窗展开时，顶栏背景带与按钮玻璃均处于透明态，
 *   此时暂停挂载 `Modifier.layerBackdrop(backdrop)` 可省去页面进出场滑移期间的整屏离屏重录。
 */
@Composable
fun rememberNeedsTopBarBackdrop(
    backdrop: LayerBackdrop?,
    listState: LazyListState,
    scrollBehavior: ScrollBehavior? = null,
    overlayActive: Boolean = false,
): Boolean {
    if (backdrop == null) return false
    val progressive = LocalEnableProgressiveBlur.current
    if (!progressive) return true

    var overlayGrace by remember { mutableStateOf(overlayActive) }
    LaunchedEffect(overlayActive) {
        if (overlayActive) {
            overlayGrace = true
        } else if (overlayGrace) {
            delay(400L)
            overlayGrace = false
        }
    }

    val needsCapture by remember(listState, scrollBehavior) {
        derivedStateOf {
            val state = scrollBehavior?.state
            listState.canScrollBackward ||
                (state != null && (state.collapsedFraction > 0f || state.contentOffset < 0f || state.overscrollOffset < 0f))
        }
    }
    return needsCapture || overlayActive || overlayGrace
}

@Composable
fun Modifier.milletMiuixBlurEffect(
    backdrop: LayerBackdrop?,
    enabled: Boolean = true,
    blurRadius: Float = 25f,
    shape: Shape = RectangleShape,
): Modifier {
    // 统一模糊开关：档位为「关闭」时任何调用点都不再绘制毛玻璃。
    val mode = LocalBlurMode.current
    if (!mode.enabled || !enabled || backdrop == null) return this
    val blendColor = MiuixTheme.colorScheme.surface.copy(alpha = 0.8f)
    return this.then(
        Modifier.textureBlur(
            backdrop = backdrop,
            shape = shape,
            blurRadius = blurRadius,
            colors = BlurColors(
                blendColors = listOf(
                    BlendColorEntry(color = blendColor),
                ),
            ),
        ),
    )
}

/**
 * 判定顶栏/底栏外壳是否应绘制整块均匀毛玻璃（textureBlur）：
 * - 顶栏（progressiveSupported = true）在开启渐进式模糊时交由 GlassTopAppBar 自行绘制边缘渐隐；
 * - 经典非悬浮底栏（progressiveSupported = false）参照 Miuix 组件库规范不使用渐进式模糊，开启模糊时保持均匀毛玻璃。
 */
internal fun shouldApplyUniformBarBlur(
    blurActive: Boolean,
    progressiveSupported: Boolean,
    enableProgressiveBlur: Boolean,
    hasBackdrop: Boolean,
): Boolean {
    if (!blurActive || !hasBackdrop) return false
    val progressive = progressiveSupported && enableProgressiveBlur
    return !progressive
}

/**
 * 顶栏/底栏外壳：向内下发背景采样源（[LocalBarBackdrop]）。
 * 支持渐进式模糊的顶栏在开启渐进式模糊时由 GlassTopAppBar 自行绘制，这里不再叠整块 textureBlur；
 * 经典底栏传入 `progressiveSupported = false`，开启背景模糊时始终保持均匀毛玻璃。
 */
@Composable
fun BlurredBar(
    backdrop: LayerBackdrop?,
    blurActive: Boolean = true,
    progressiveSupported: Boolean = true,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val uniformBlur = shouldApplyUniformBarBlur(
        blurActive = blurActive,
        progressiveSupported = progressiveSupported,
        enableProgressiveBlur = LocalEnableProgressiveBlur.current,
        hasBackdrop = backdrop != null,
    )
    CompositionLocalProvider(LocalBarBackdrop provides backdrop) {
        Box(
            modifier = modifier.then(
                if (uniformBlur && backdrop != null) {
                    Modifier.textureBlur(
                        backdrop = backdrop,
                        shape = RectangleShape,
                        blurRadius = 25f,
                        colors = BlurColors(
                            blendColors = listOf(
                                BlendColorEntry(color = MiuixTheme.colorScheme.surface.copy(0.87f)),
                            ),
                        ),
                    )
                } else {
                    Modifier
                }
            ),
        ) {
            content()
        }
    }
}

/**
 * 全局弹窗 / 对话框 / 底部面板的背景采样源（根布局按需录制，不含弹窗自身）。
 * 无弹窗/面板挂载时 [hasActiveConsumers] 为 false，根布局跳过离屏录制以避免页面转场逐帧额外整屏拷贝。
 */
object PopupBackdropHolder {
    var current by mutableStateOf<Backdrop?>(null)
    private var consumerCount by mutableIntStateOf(0)

    val hasActiveConsumers: Boolean
        get() = consumerCount > 0

    fun acquire(): () -> Unit {
        consumerCount++
        var released = false
        return {
            if (!released) {
                released = true
                consumerCount = (consumerCount - 1).coerceAtLeast(0)
            }
        }
    }
}

/** 仅在弹窗 / 底部面板处于挂载态时按需启用根布局离屏背景采样。 */
@Composable
fun rememberActivePopupBackdrop(active: Boolean = true): Backdrop? {
    var graceActive by remember { mutableStateOf(active) }
    LaunchedEffect(active) {
        if (active) {
            graceActive = true
        } else if (graceActive) {
            delay(400L)
            graceActive = false
        }
    }
    val hold = active || graceActive
    DisposableEffect(hold) {
        if (!hold) {
            onDispose {}
        } else {
            val release = PopupBackdropHolder.acquire()
            onDispose { release() }
        }
    }
    return PopupBackdropHolder.current
}
