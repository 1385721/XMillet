package io.github.univers629.millet.ui.theme

import androidx.compose.runtime.compositionLocalOf

/**
 * 弹出菜单（顶栏「更多」菜单、设置项下拉、筛选下拉）的材质档位，
 * 对应「外观个性化 → 弹出菜单」的两个选项。
 *
 * 全应用通过 [LocalPopupMaterial] 决定菜单走 Miuix 玻璃菜单（[top.yukonga.miuix.kmp.glass.GlassTransformPopup]）
 * 还是经典纯色面板（与「背景模糊」开关相互独立）。
 */
enum class PopupMaterial(val preferenceIndex: Int) {
    /** 玻璃：从触发按钮变形展开，采样背景并绘制描边/阴影；与背景模糊开关解耦。 */
    Glass(0),

    /** 纯色：经典不透明面板，带阴影与边界区分，不采样背景、不跑玻璃 shader。 */
    Solid(1);

    companion object {
        /** 按设置项索引（0 玻璃 / 1 纯色）解析，越界回退到玻璃。 */
        fun fromPreferenceIndex(index: Int): PopupMaterial =
            entries.getOrElse(index) { Glass }
    }
}

/** 当前生效的弹出菜单材质；默认玻璃，与旧版恒为玻璃菜单的行为一致。 */
val LocalPopupMaterial = compositionLocalOf { PopupMaterial.Glass }
