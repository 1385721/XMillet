package io.github.univers629.millet.ui.util

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 横屏适配的分栏尺寸口径，参照 Mishka 的 `WindowSize.kt`：
 * 列表栏在 360~400dp 之间谈宽度比例取 36%，详情栏至少 400dp，
 * 两者相加（再留 1dp 分隔线）才允许分栏，否则保持单栏。
 */
val DualPaneMasterMinWidth: Dp = 360.dp
val DualPaneMasterMaxWidth: Dp = 400.dp
val DualPaneDetailMinWidth: Dp = 400.dp
val DualPaneDividerWidth: Dp = 1.dp

/** 允许分栏的最小内容宽度（不含侧边栏让位与安全区）。 */
val SettingsDualPaneMinWidth: Dp = DualPaneMasterMinWidth + DualPaneDividerWidth + DualPaneDetailMinWidth

/** 列表栏宽度：内容宽度的 36%，夹在 [DualPaneMasterMinWidth] 与 [DualPaneMasterMaxWidth] 之间。 */
fun calculateDualPaneMasterWidth(availableWidth: Dp): Dp =
    (availableWidth * 0.36f).coerceIn(DualPaneMasterMinWidth, DualPaneMasterMaxWidth)