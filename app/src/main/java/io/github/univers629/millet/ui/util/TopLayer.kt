package io.github.univers629.millet.ui.util

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier

/**
 * 应用根层之上的全屏覆盖层。
 *
 * 玻璃弹出菜单是内联合成、用窗口坐标定位的，画在页面里会被顶栏、侧栏、底栏这些 chrome 盖住。
 * 调用方用 [TopLayer] 把这类弹层提升到 [TopLayerHost]，由根层在导航外壳之后统一渲染。
 */
@Stable
class TopLayerState {
    internal val entries = mutableStateListOf<TopLayerEntry>()
    private var nextId = 0

    internal fun allocateId(): Int = nextId++
}

internal class TopLayerEntry(
    val id: Int,
    content: @Composable BoxScope.() -> Unit,
) {
    var content by mutableStateOf(content)
}

val LocalTopLayer = staticCompositionLocalOf<TopLayerState?> { null }

/**
 * 把 [content] 提升到 [TopLayerHost] 渲染；当前上下文没有提供 [LocalTopLayer] 时就地渲染，
 * 这样单独预览或测试页面时也不会失效。
 */
@Composable
fun TopLayer(content: @Composable BoxScope.() -> Unit) {
    val layer = LocalTopLayer.current
    if (layer == null) {
        Box(modifier = Modifier.fillMaxSize(), content = content)
        return
    }
    val entry = remember(layer) { TopLayerEntry(layer.allocateId(), content) }
    entry.content = content
    DisposableEffect(layer, entry) {
        layer.entries.add(entry)
        onDispose { layer.entries.remove(entry) }
    }
}

/** 渲染所有经 [TopLayer] 提升的覆盖层；放在导航外壳之后，层级自然压过侧栏与底栏。 */
@Composable
fun TopLayerHost(
    state: TopLayerState,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.fillMaxSize()) {
        state.entries.forEach { entry ->
            key(entry.id) { entry.content(this) }
        }
    }
}
