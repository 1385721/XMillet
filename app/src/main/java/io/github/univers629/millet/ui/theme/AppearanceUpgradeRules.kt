package io.github.univers629.millet.ui.theme

import android.content.SharedPreferences
import io.github.univers629.millet.core.UiPrefsKeys

/**
 * 1.6.0 引入外观持久化键之前的旧配置如何映射到新键。
 *
 * 这些规则只服务「从 1.5.1 升级上来的用户」：旧版本只存了
 * `ui_floating_bar` / `ui_floating_bar_blur` / `ui_monet_enabled` 三个布尔，
 * 新版本需要把它们还原成三档底栏样式与取色定制开关，且**不能覆盖**用户已显式设置过的新键。
 *
 * 逻辑从 [UiThemeState] 的初始化里抽出来，是为了能用纯 JVM 测试覆盖每一条升级路径。
 */
internal object AppearanceUpgradeRules {

    /** 1.5.1 的悬浮底栏开关。 */
    const val LEGACY_FLOATING_BAR: String = "ui_floating_bar"

    /** 1.5.1 的悬浮底栏模糊标记（当时等价于「iOS 液态玻璃」）。 */
    const val LEGACY_FLOATING_BAR_BLUR: String = "ui_floating_bar_blur"

    /** 1.5.0 及更早的莫奈取色开关。 */
    const val LEGACY_MONET: String = "ui_monet_enabled"

    /** 默认值沿用 1.5.1 的出厂形态：悬浮底栏开、模糊开。 */
    private const val LEGACY_FLOATING_BAR_DEFAULT = true
    private const val LEGACY_FLOATING_BAR_BLUR_DEFAULT = true

    /** 是否存在 1.6.0 之前的外观配置键，用于宽屏侧栏等新功能的默认值判定。 */
    fun isLegacyAppearanceUser(prefs: SharedPreferences): Boolean =
        prefs.contains(LEGACY_FLOATING_BAR) ||
            prefs.contains(LEGACY_FLOATING_BAR_BLUR) ||
            prefs.contains(LEGACY_MONET)

    /**
     * 解析底栏样式（0 关闭 / 1 Miuix 玻璃 / 2 iOS 液态玻璃）。
     *
     * 新键已写入时以新键为准并做范围收敛；否则按 1.5.1 的两个布尔还原。
     */
    fun resolveFloatingBarStyle(prefs: SharedPreferences): Int {
        if (prefs.contains(UiPrefsKeys.FLOATING_BAR_STYLE)) {
            return prefs.getInt(UiPrefsKeys.FLOATING_BAR_STYLE, 2).coerceIn(0, 2)
        }
        return when {
            !prefs.getBoolean(LEGACY_FLOATING_BAR, LEGACY_FLOATING_BAR_DEFAULT) -> 0
            prefs.getBoolean(LEGACY_FLOATING_BAR_BLUR, LEGACY_FLOATING_BAR_BLUR_DEFAULT) -> 2
            else -> 1
        }
    }

    /**
     * 解析取色定制开关：新键已存在时保持现值，否则继承旧版莫奈开关。
     */
    fun resolveColorCustomization(prefs: SharedPreferences, current: Boolean): Boolean {
        if (prefs.contains(UiPrefsKeys.COLOR_CUSTOMIZATION)) return current
        return prefs.getBoolean(LEGACY_MONET, false)
    }
}
