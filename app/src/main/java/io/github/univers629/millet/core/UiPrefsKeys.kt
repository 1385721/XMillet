package io.github.univers629.millet.core

/**
 * 界面外观设置的持久化键。
 *
 * 这些键与 [PrefsKeys] 定义的模块配置同存于一个 SharedPreferences 文件，但属于界面层状态，
 * 不参与 Hook 配置下发。集中在此是为了让持久化、备份恢复与默认值重置共用同一份键定义，
 * 避免字符串散落各处后出现「新增了键却没有进入备份」的遗漏。
 */
object UiPrefsKeys {

    const val THEME_DARK_MODE = "ui_theme_dark_mode"
    const val KEY_COLOR = "ui_key_color"
    const val LAST_CUSTOM_KEY_COLOR = "ui_last_custom_key_color"
    const val PALETTE_STYLE = "ui_palette_style"
    const val COLOR_SPEC = "ui_color_spec"
    const val COLOR_CUSTOMIZATION = "ui_color_customization"
    const val ENABLE_BLUR = "ui_enable_blur"
    const val PROGRESSIVE_BLUR = "ui_progressive_blur"
    const val FLOATING_BAR_STYLE = "ui_floating_bar_style"
    const val POPUP_MATERIAL = "ui_popup_material"
    const val AMOLED_BLACK = "ui_amoled_black"
    const val WIDE_SCREEN_RAIL = "ui_wide_screen_rail"
    const val BASIC_RAIL_COLLAPSED = "ui_basic_rail_collapsed"
    const val GLASS_RAIL_COLLAPSED = "ui_glass_rail_collapsed"
    const val SHOW_TOMB_STATS = "ui_show_tomb_stats"
    const val TOMB_SECTIONS = "ui_tomb_sections"
    const val PREDICTIVE_BACK = "ui_predictive_back"
    const val SWIPE_BACK = "ui_swipe_back"
    const val BACK_ANIMATION = "ui_back_animation"
    const val BACK_EXIT_DIRECTION = "ui_back_exit_direction"
}
