package io.github.univers629.millet.ui.theme

import android.content.SharedPreferences
import android.content.res.Resources
import android.os.Build
import android.window.BackEvent
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.OnBackCompletedFallback
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.findViewTreeNavigationEventDispatcherOwner
import androidx.navigationevent.setViewTreeNavigationEventDispatcherOwner
import androidx.navigationevent.toNavigationEvent
import io.github.univers629.millet.ui.model.TombSection
import io.github.univers629.millet.ui.navigation.BackAnimationMode
import io.github.univers629.millet.ui.navigation.BackExitDirection
import io.github.univers629.millet.ui.util.CardClickLock
import io.github.univers629.millet.ui.util.LocalCardClickLock
import io.github.univers629.millet.core.PrefReader
import io.github.univers629.millet.core.PrefsDefaults
import io.github.univers629.millet.core.PrefsKeys
import io.github.univers629.millet.core.UiPrefsKeys
import io.github.univers629.millet.core.PrefsSnapshot
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.Colors
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeColorSpec
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.theme.ThemePaletteStyle

val LocalColorMode = staticCompositionLocalOf { 0 }
val LocalEnableBlur = compositionLocalOf { true }

/** 0 = 关闭，1 = Miuix 悬浮底栏，2 = iOS 液态玻璃。 */
val LocalFloatingBottomBarStyle = compositionLocalOf { 1 }
val LocalEnableProgressiveBlur = compositionLocalOf { true }

@Composable
@ReadOnlyComposable
fun isInDarkTheme(): Boolean {
    return when (LocalColorMode.current) {
        1, 4 -> false
        2, 5, 6 -> true
        else -> isSystemInDarkTheme()
    }
}

/**
 * XMillet 界面主题与视觉特效配置状态（持久化于 SharedPreferences，不污染 20 个核心 Hook 键）。
 */
@Stable
class UiThemeState(private val prefs: SharedPreferences) {

    companion object {
        private const val KEY_THEME_DARK_MODE = UiPrefsKeys.THEME_DARK_MODE // 0: 跟随系统, 1: 浅色, 2: 深色
        private const val KEY_LAST_CUSTOM_KEY_COLOR = UiPrefsKeys.LAST_CUSTOM_KEY_COLOR // 手动强调色（关闭动态取色时恢复）
        private val DEFAULT_CUSTOM_KEY_COLOR = 0xFF2196F3.toInt() // 默认强调色（小米蓝）
        private const val KEY_KEY_COLOR = UiPrefsKeys.KEY_COLOR             // 0: 系统壁纸取色, 其余为 ARGB
        private const val KEY_PALETTE_STYLE = UiPrefsKeys.PALETTE_STYLE      // ThemePaletteStyle.name
        private const val KEY_COLOR_CUSTOMIZATION = UiPrefsKeys.COLOR_CUSTOMIZATION // 取色定制总开关
        private const val KEY_COLOR_SPEC = UiPrefsKeys.COLOR_SPEC           // ThemeColorSpec.name
        private const val KEY_ENABLE_BLUR = UiPrefsKeys.ENABLE_BLUR         // 顶栏/底栏毛玻璃
        private const val KEY_FLOATING_BAR = AppearanceUpgradeRules.LEGACY_FLOATING_BAR // 1.5.1 悬浮底栏开关（保留写回，方便降级）
        private const val KEY_SHOW_TOMB_STATS = UiPrefsKeys.SHOW_TOMB_STATS   // 底栏显示「墓碑统计」，默认开启
    private const val KEY_FLOATING_BAR_STYLE = UiPrefsKeys.FLOATING_BAR_STYLE // 悬浮底栏样式（0 关闭 / 1 Miuix 玻璃 / 2 iOS 液态玻璃）
        private const val KEY_PREDICTIVE_BACK = UiPrefsKeys.PREDICTIVE_BACK   // 预测性返回（OnBackInvoked 通道），默认关闭
        private const val KEY_SWIPE_BACK = UiPrefsKeys.SWIPE_BACK             // 横移返回手势，默认开启
        private const val KEY_PROGRESSIVE_BLUR = UiPrefsKeys.PROGRESSIVE_BLUR // 顶栏/底栏渐进式模糊
        private const val KEY_POPUP_MATERIAL = UiPrefsKeys.POPUP_MATERIAL     // 弹出菜单材质（0 玻璃 / 1 纯色）
        private const val KEY_AMOLED_BLACK = UiPrefsKeys.AMOLED_BLACK         // AMOLED 纯黑背景，默认关闭
    private const val KEY_WIDE_SCREEN_RAIL = UiPrefsKeys.WIDE_SCREEN_RAIL  // 宽屏（平板/横屏手机）用侧栏替代底栏，默认开启
private const val KEY_BASIC_RAIL_COLLAPSED = UiPrefsKeys.BASIC_RAIL_COLLAPSED  // 横屏侧栏（basic）收起状态，默认展开
private const val KEY_GLASS_RAIL_COLLAPSED = UiPrefsKeys.GLASS_RAIL_COLLAPSED  // 横屏侧栏（glass）收起状态，默认展开在侧边
        private const val KEY_TOMB_SECTIONS = UiPrefsKeys.TOMB_SECTIONS       // 墓碑统计页显示的板块
        private const val KEY_BACK_ANIMATION = UiPrefsKeys.BACK_ANIMATION     // 返回动画（0 Miuix 默认 / 1 无动画 / 2 Scale）
        private const val KEY_BACK_EXIT_DIRECTION = UiPrefsKeys.BACK_EXIT_DIRECTION // Scale 档的退出方向（0 跟随手势 / 1 向右 / 2 向左）
        private const val KEY_COLOR_CUSTOMIZATION_V2 = "ui_color_customization_v2" // 旧版莫奈开关迁移标记
        private const val KEY_TOMB_SECTIONS_V2 = "ui_tomb_sections_v2" // 板块偏好迁移标记（新增「深睡归因」后置位）
        private const val KEY_TOMB_SECTIONS_V3 = "ui_tomb_sections_v3" // 板块偏好迁移标记（补回「系统记录」后置位）
    }

    /**
     * 底栏是否显示「墓碑统计」页（与模块配置键 [PrefsKeys.FREEZE_STATS] 保持同步，
     * 切换时同步通知 system_server 启停统计采集）。
     */
    var showTombStatsTab by mutableStateOf(
        if (prefs.contains(PrefsKeys.FREEZE_STATS)) {
            PrefReader.readUiBoolean(prefs, PrefsKeys.FREEZE_STATS)
        } else {
            prefs.getBoolean(KEY_SHOW_TOMB_STATS, PrefsDefaults.FREEZE_STATS)
        }
    )
        private set

        fun updateShowTombStatsTab(enabled: Boolean) {
        showTombStatsTab = enabled
        prefs.edit().putBoolean(KEY_SHOW_TOMB_STATS, enabled).apply()
        PrefReader.putBooleanAndNotify(prefs, PrefsKeys.FREEZE_STATS, enabled)
    }

    fun syncTombStatsFromPrefs() {
        val synced = PrefReader.readUiBoolean(prefs, PrefsKeys.FREEZE_STATS)
        showTombStatsTab = synced
        prefs.edit().putBoolean(KEY_SHOW_TOMB_STATS, synced).apply()
    }

    /** 墓碑统计页里允许显示的板块（未设置时全部显示）。 */
    var tombSections by mutableStateOf(
        TombSection.parse(prefs.getStringSet(KEY_TOMB_SECTIONS, null)?.toSet())
    )
        private set

    init {
        // 旧版本保存的板块集合不含后加的「深睡归因」：迁移时补上并置位，之后尊重用户的开关
        if (!prefs.getBoolean(KEY_TOMB_SECTIONS_V2, false)) {
            val next = tombSections + TombSection.DOZE.id
            tombSections = next
            prefs.edit()
                .putStringSet(KEY_TOMB_SECTIONS, next)
                .putBoolean(KEY_TOMB_SECTIONS_V2, true)
                .apply()
        }
        // 旧版本移除了该板块，已保存的集合可能缺少该 id：迁移时补回一次，之后以用户开关为准
        if (!prefs.getBoolean(KEY_TOMB_SECTIONS_V3, false)) {
            val next = tombSections + TombSection.NATIVE_RECORDS.id
            tombSections = next
            prefs.edit()
                .putStringSet(KEY_TOMB_SECTIONS, next)
                .putBoolean(KEY_TOMB_SECTIONS_V3, true)
                .apply()
        }
    }

    fun updateTombSection(id: String, enabled: Boolean) {
        val next = tombSections.toMutableSet()
        if (enabled) next.add(id) else next.remove(id)
        tombSections = next.toSet()
        prefs.edit().putStringSet(KEY_TOMB_SECTIONS, next).apply()
    }

    fun syncFromSnapshot(snapshot: PrefsSnapshot) {
        if (showTombStatsTab != snapshot.freezeStats) {
            showTombStatsTab = snapshot.freezeStats
            prefs.edit().putBoolean(KEY_SHOW_TOMB_STATS, snapshot.freezeStats).apply()
        }
    }

    var darkMode by mutableIntStateOf(prefs.getInt(KEY_THEME_DARK_MODE, 0))
        private set

    var lastCustomKeyColor by mutableIntStateOf(prefs.getInt(KEY_LAST_CUSTOM_KEY_COLOR, DEFAULT_CUSTOM_KEY_COLOR))
        private set

    var keyColor by mutableIntStateOf(prefs.getInt(KEY_KEY_COLOR, 0))
        private set

    var paletteStyle by mutableStateOf(
        runCatching {
            ThemePaletteStyle.valueOf(
                prefs.getString(KEY_PALETTE_STYLE, ThemePaletteStyle.TonalSpot.name)
                    ?: ThemePaletteStyle.TonalSpot.name
            )
        }.getOrDefault(ThemePaletteStyle.TonalSpot)
    )
        private set

    var colorSpec by mutableStateOf(
        runCatching {
            ThemeColorSpec.valueOf(
                prefs.getString(KEY_COLOR_SPEC, ThemeColorSpec.Spec2021.name)
                    ?: ThemeColorSpec.Spec2021.name
            )
        }.getOrDefault(ThemeColorSpec.Spec2021)
    )
        private set

    /** 取色定制总开关：默认关闭（不使用莫奈取色，沿用默认品牌色）。 */
    var colorCustomizationEnabled by mutableStateOf(
        prefs.getBoolean(KEY_COLOR_CUSTOMIZATION, false)
    )
        private set

    init {
        if (!prefs.getBoolean(KEY_COLOR_CUSTOMIZATION_V2, false)) {
            val editor = prefs.edit().putBoolean(KEY_COLOR_CUSTOMIZATION_V2, true)
            if (!prefs.contains(KEY_COLOR_CUSTOMIZATION)) {
                // 继承 1.5.0 及更早的莫奈开关；新键已存在时保持现值，不覆盖用户设置。
                if (AppearanceUpgradeRules.resolveColorCustomization(prefs, colorCustomizationEnabled)) {
                    colorCustomizationEnabled = true
                    editor.putBoolean(KEY_COLOR_CUSTOMIZATION, true)
                }
            }
            val existingKeyColor = prefs.getInt(KEY_KEY_COLOR, 0)
            if (existingKeyColor != 0 && !prefs.contains(KEY_LAST_CUSTOM_KEY_COLOR)) {
                lastCustomKeyColor = existingKeyColor
                editor.putInt(KEY_LAST_CUSTOM_KEY_COLOR, existingKeyColor)
            }
            editor.apply()
        }
    }

    var enableBlur by mutableStateOf(prefs.getBoolean(KEY_ENABLE_BLUR, true))
        private set

    /** 悬浮底栏样式：0 = 关闭（经典底栏），1 = Miuix 悬浮底栏，2 = iOS 液态玻璃。 */
    var floatingBottomBarStyle by mutableIntStateOf(
        AppearanceUpgradeRules.resolveFloatingBarStyle(prefs)
    )
        private set

    /**
     * 宽屏（平板/横屏手机）是否用左侧导航栏替代底部导航栏；样式跟随 [floatingBottomBarStyle]。
     *
     * 1.6.0 之前没有这个开关，升级用户沿用 1.5.1 的「只有底栏」形态，因此默认关闭；
     * 但小屏宽 ≥600dp 的设备（平板、折叠屏）本来就是宽屏形态，升级后默认开启。
     * 全新安装保持开启，首次解析后写回，之后以用户开关为准。
     */
    var enableWideScreenRail by mutableStateOf(resolveWideScreenRailDefault())
        private set
    var basicRailCollapsed by mutableStateOf(prefs.getBoolean(KEY_BASIC_RAIL_COLLAPSED, false))
        private set
    var glassRailCollapsed by mutableStateOf(prefs.getBoolean(KEY_GLASS_RAIL_COLLAPSED, false))
        private set

    init {
        // 首次启动把解析结果落盘，之后 reload 与用户开关都以存储值为准。
        if (!prefs.contains(KEY_WIDE_SCREEN_RAIL)) {
            prefs.edit().putBoolean(KEY_WIDE_SCREEN_RAIL, enableWideScreenRail).apply()
        }
    }

    private fun resolveWideScreenRailDefault(): Boolean = when {
        prefs.contains(KEY_WIDE_SCREEN_RAIL) -> prefs.getBoolean(KEY_WIDE_SCREEN_RAIL, true)
        !isLegacyAppearanceUser() -> true
        else -> runCatching {
            Resources.getSystem().configuration.smallestScreenWidthDp
        }.getOrDefault(0) >= 600
    }

    /** 1.6.0 之前的外观配置键：存在说明是从旧版本升级上来的用户。 */
    private fun isLegacyAppearanceUser(): Boolean = AppearanceUpgradeRules.isLegacyAppearanceUser(prefs)

    val enableFloatingBottomBar: Boolean
        get() = floatingBottomBarStyle != 0

    /** 是否让返回事件走系统的 OnBackInvoked 通道（关闭后退回传统 onBackPressed 通道）。 */
    var enablePredictiveBack by mutableStateOf(prefs.getBoolean(KEY_PREDICTIVE_BACK, false))
        private set

    /** 是否启用子页的横移返回手势。 */
    var enableSwipeBack by mutableStateOf(prefs.getBoolean(KEY_SWIPE_BACK, true))
        private set

    /** 子页返回动画档位，默认跟随 Miuix 官方转场。 */
    var backAnimation by mutableStateOf(
        BackAnimationMode.fromPreferenceIndex(
            prefs.getInt(KEY_BACK_ANIMATION, BackAnimationMode.Miuix.preferenceIndex)
        )
    )
        private set

    /** Scale 档的退出方向，仅在该档生效。 */
    var backExitDirection by mutableStateOf(
        BackExitDirection.fromPreferenceIndex(
            prefs.getInt(KEY_BACK_EXIT_DIRECTION, BackExitDirection.FollowGesture.preferenceIndex)
        )
    )
        private set

    var enableProgressiveBlur by mutableStateOf(prefs.getBoolean(KEY_PROGRESSIVE_BLUR, true))
        private set

    /**
     * 统一模糊档位：关闭 / 高斯 / 渐进。由 [enableBlur] 与 [enableProgressiveBlur] 两个持久化键推导，
     * 写入统一走 [updateBlurMode]，保证界面各处读到的是同一个值。
     */
    val blurMode: BlurMode
        get() = when {
            !enableBlur -> BlurMode.Off
            enableProgressiveBlur -> BlurMode.Progressive
            else -> BlurMode.Gaussian
        }

    fun updateBlurMode(mode: BlurMode) {
        enableBlur = mode.enabled
        enableProgressiveBlur = mode.progressive
        prefs.edit()
            .putBoolean(KEY_ENABLE_BLUR, mode.enabled)
            .putBoolean(KEY_PROGRESSIVE_BLUR, mode.progressive)
            .apply()
    }
    /**
     * 从 SharedPreferences 重新读取全部界面外观设置。
     *
     * 备份恢复、恢复默认值等外部写入不经过本类的 setter，因此需要显式同步内存状态。
     */
    fun reloadFromPrefs() {
        darkMode = prefs.getInt(KEY_THEME_DARK_MODE, 0)
        lastCustomKeyColor = prefs.getInt(KEY_LAST_CUSTOM_KEY_COLOR, DEFAULT_CUSTOM_KEY_COLOR)
        keyColor = prefs.getInt(KEY_KEY_COLOR, 0)
        paletteStyle = runCatching {
            ThemePaletteStyle.valueOf(
                prefs.getString(KEY_PALETTE_STYLE, ThemePaletteStyle.TonalSpot.name)
                    ?: ThemePaletteStyle.TonalSpot.name
            )
        }.getOrDefault(ThemePaletteStyle.TonalSpot)
        colorSpec = runCatching {
            ThemeColorSpec.valueOf(
                prefs.getString(KEY_COLOR_SPEC, ThemeColorSpec.Spec2021.name)
                    ?: ThemeColorSpec.Spec2021.name
            )
        }.getOrDefault(ThemeColorSpec.Spec2021)
        colorCustomizationEnabled = prefs.getBoolean(KEY_COLOR_CUSTOMIZATION, false)
        enableBlur = prefs.getBoolean(KEY_ENABLE_BLUR, true)
        enableProgressiveBlur = prefs.getBoolean(KEY_PROGRESSIVE_BLUR, true)
        floatingBottomBarStyle = AppearanceUpgradeRules.resolveFloatingBarStyle(prefs)
        enableWideScreenRail = resolveWideScreenRailDefault()
        basicRailCollapsed = prefs.getBoolean(KEY_BASIC_RAIL_COLLAPSED, false)
        glassRailCollapsed = prefs.getBoolean(KEY_GLASS_RAIL_COLLAPSED, false)
        enablePredictiveBack = prefs.getBoolean(KEY_PREDICTIVE_BACK, false)
        enableSwipeBack = prefs.getBoolean(KEY_SWIPE_BACK, true)
        backAnimation = BackAnimationMode.fromPreferenceIndex(
            prefs.getInt(KEY_BACK_ANIMATION, BackAnimationMode.Miuix.preferenceIndex)
        )
        backExitDirection = BackExitDirection.fromPreferenceIndex(
            prefs.getInt(KEY_BACK_EXIT_DIRECTION, BackExitDirection.FollowGesture.preferenceIndex)
        )
        amoledBlack = prefs.getBoolean(KEY_AMOLED_BLACK, false)
        popupMaterial = PopupMaterial.fromPreferenceIndex(
            prefs.getInt(KEY_POPUP_MATERIAL, PopupMaterial.Glass.preferenceIndex)
        )
        tombSections = TombSection.parse(prefs.getStringSet(KEY_TOMB_SECTIONS, null)?.toSet())
        showTombStatsTab = syncTombStatsValue()
    }

    private fun syncTombStatsValue(): Boolean =
        if (prefs.contains(PrefsKeys.FREEZE_STATS)) {
            PrefReader.readUiBoolean(prefs, PrefsKeys.FREEZE_STATS)
        } else {
            prefs.getBoolean(KEY_SHOW_TOMB_STATS, PrefsDefaults.FREEZE_STATS)
        }

    init {
        // 备份恢复与恢复默认值会绕过本类直接写 SharedPreferences；
        // 监听 ui_* 键把内存状态同步回来，避免设置页停留在旧值。
        prefs.registerOnSharedPreferenceChangeListener { _, key ->
            if (key != null && key.startsWith("ui_")) reloadFromPrefs()
        }
    }

    /**
     * AMOLED 纯黑背景：仅在深色模式下生效，把背景与表面压到纯黑、容器保留最小台阶，
     * 让 OLED 屏省电并得到干净的纯黑观感。
     */
    var amoledBlack by mutableStateOf(prefs.getBoolean(KEY_AMOLED_BLACK, false))
        private set

    fun updateAmoledBlack(enabled: Boolean) {
        amoledBlack = enabled
        prefs.edit().putBoolean(KEY_AMOLED_BLACK, enabled).apply()
    }

    /** 弹出菜单材质：玻璃（从按钮变形展开）或纯色（Miuix 经典 ListPopup 面板）。 */
    var popupMaterial by mutableStateOf(
        PopupMaterial.fromPreferenceIndex(
            prefs.getInt(KEY_POPUP_MATERIAL, PopupMaterial.Glass.preferenceIndex)
        )
    )
        private set

    fun updatePopupMaterial(material: PopupMaterial) {
        popupMaterial = material
        prefs.edit().putInt(KEY_POPUP_MATERIAL, material.preferenceIndex).apply()
    }

    fun updateDarkMode(mode: Int) {
        darkMode = mode.coerceIn(0, 2)
        prefs.edit().putInt(KEY_THEME_DARK_MODE, darkMode).apply()
    }

    fun updateColorCustomization(enabled: Boolean) {
        colorCustomizationEnabled = enabled
        prefs.edit().putBoolean(KEY_COLOR_CUSTOMIZATION, enabled).apply()
    }

    /** 强调色是否来自壁纸取色（keyColor == 0 即动态取色）。 */
    val dynamicColor: Boolean
        get() = keyColor == 0

    /** 在「动态取色（壁纸）」与「上次手动选择的强调色」之间切换。 */
    fun setDynamicColor(enabled: Boolean) {
        updateKeyColor(if (enabled) 0 else lastCustomKeyColor)
    }

    fun updateKeyColor(colorArgb: Int) {
        keyColor = colorArgb
        val editor = prefs.edit().putInt(KEY_KEY_COLOR, colorArgb)
        if (colorArgb != 0) {
            lastCustomKeyColor = colorArgb
            editor.putInt(KEY_LAST_CUSTOM_KEY_COLOR, colorArgb)
        }
        editor.apply()
    }

    fun updatePaletteStyle(style: ThemePaletteStyle) {
        paletteStyle = style
        prefs.edit().putString(KEY_PALETTE_STYLE, style.name).apply()
    }

    fun updateColorSpec(spec: ThemeColorSpec) {
        colorSpec = spec
        prefs.edit().putString(KEY_COLOR_SPEC, spec.name).apply()
    }

    fun updateFloatingBottomBarStyle(style: Int) {
        val resolved = style.coerceIn(0, 2)
        floatingBottomBarStyle = resolved
        prefs.edit()
            .putInt(KEY_FLOATING_BAR_STYLE, resolved)
            .putBoolean(KEY_FLOATING_BAR, resolved != 0)
            .apply()
    }

    fun setBasicRailExpanded(expanded: Boolean) {
        basicRailCollapsed = !expanded
        prefs.edit().putBoolean(KEY_BASIC_RAIL_COLLAPSED, !expanded).apply()
    }

    fun setGlassRailExpanded(expanded: Boolean) {
        glassRailCollapsed = !expanded
        prefs.edit().putBoolean(KEY_GLASS_RAIL_COLLAPSED, !expanded).apply()
    }

    fun setWideScreenRail(enabled: Boolean) {
        enableWideScreenRail = enabled
        prefs.edit().putBoolean(KEY_WIDE_SCREEN_RAIL, enabled).apply()
    }

    fun updateEnablePredictiveBack(enabled: Boolean) {
        enablePredictiveBack = enabled
        prefs.edit().putBoolean(KEY_PREDICTIVE_BACK, enabled).apply()
    }

    fun updateEnableSwipeBack(enabled: Boolean) {
        enableSwipeBack = enabled
        prefs.edit().putBoolean(KEY_SWIPE_BACK, enabled).apply()
    }

    fun updateBackAnimation(mode: BackAnimationMode) {
        backAnimation = mode
        prefs.edit().putInt(KEY_BACK_ANIMATION, mode.preferenceIndex).apply()
    }

    fun updateBackExitDirection(direction: BackExitDirection) {
        backExitDirection = direction
        prefs.edit().putInt(KEY_BACK_EXIT_DIRECTION, direction.preferenceIndex).apply()
    }

    /**
     * 计算传给 Miuix ThemeController 的 ColorSchemeMode 编码：
     * 关闭取色定制时不使用莫奈（保持默认品牌蓝），开启后使用对应莫奈模式。
     */
    val effectiveColorMode: Int
        get() = if (colorCustomizationEnabled) {
            when (darkMode) {
                1 -> 4 // MonetLight
                2 -> 5 // MonetDark
                else -> 3 // MonetSystem
            }
        } else {
            when (darkMode) {
                1 -> 1 // Light
                2 -> 2 // Dark
                else -> 0 // System
            }
        }
}

/** 预测性返回只在 Android 14 及以上可用：13 上 ROM 的兼容回调会与自建回调互相触发。 */
internal val supportsPredictiveBack: Boolean
    get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

/**
 * 注册常驻的 OnBackInvokedCallback，把系统返回转发进 [dispatcher]。
 *
 * 不能用 navigationevent 的 OnBackInvokedInput：它只在存在启用中的 handler 时注册，
 * 根页面或返回处理器短暂为空时会注销，让位给 framework 的 CompatOnBackInvokedCallback，
 * 后者把返回重新合成成 BACK 键事件，合成事件又被 NativePreImeInputStage 拦回
 * onBackInvoked，形成自循环，返回键事件在输入阶段持续堆积直至 ANR。
 *
 * @return 注册的回调与它投喂的 dispatcher 输入，供调用方在销毁时成对注销。
 */
@androidx.annotation.RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
private fun registerPredictiveBackInput(
    activity: ComponentActivity,
    dispatcher: NavigationEventDispatcher,
): Pair<OnBackInvokedCallback, DirectNavigationEventInput> {
    val input = DirectNavigationEventInput()
    dispatcher.addInput(input, NavigationEventDispatcher.PRIORITY_DEFAULT)
    val callback = object : OnBackAnimationCallback {
        override fun onBackStarted(backEvent: BackEvent) {
            input.backStarted(backEvent.toNavigationEvent())
        }

        override fun onBackProgressed(backEvent: BackEvent) {
            input.backProgressed(backEvent.toNavigationEvent())
        }

        override fun onBackInvoked() {
            input.backCompleted()
        }

        override fun onBackCancelled() {
            input.backCancelled()
        }
    }
    activity.onBackInvokedDispatcher.registerOnBackInvokedCallback(
        OnBackInvokedDispatcher.PRIORITY_DEFAULT,
        callback,
    )
    return callback to input
}

/**
 * XMillet 全局 Miuix 主题包装器（默认品牌蓝，开启取色定制后支持莫奈壁纸取色、16 色种子、PaletteStyle 与 ColorSpec）。
 */
@Composable
fun XMilletMiuixTheme(
    themeState: UiThemeState,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val systemDark = isSystemInDarkTheme()
    val colorMode = themeState.effectiveColorMode
    val isDark = when (colorMode) {
        1, 4 -> false
        2, 5, 6 -> true
        else -> systemDark
    }
    // 全局卡片点击锁：跳转与折叠动画期间忽略其它卡片点击，避免连点触发多次跳转。
    val cardClickLock = remember { CardClickLock() }

    val customizationOn = themeState.colorCustomizationEnabled
    val seedKeyColor = if (customizationOn) themeState.keyColor else 0
    val effectivePaletteStyle = if (customizationOn) themeState.paletteStyle else ThemePaletteStyle.TonalSpot
    val effectiveColorSpec = if (customizationOn) themeState.colorSpec else ThemeColorSpec.Spec2021

    val dynamicSeedColor: Color? = if (!customizationOn) {
        null
    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (seedKeyColor == 0) {
            val dynamicScheme = if (isDark) {
                dynamicDarkColorScheme(context)
            } else {
                dynamicLightColorScheme(context)
            }
            dynamicScheme.primary
        } else {
            Color(seedKeyColor)
        }
    } else if (seedKeyColor != 0) {
        Color(seedKeyColor)
    } else {
        Color(0xFF2196F3)
    }

    val controller = remember(
        colorMode,
        dynamicSeedColor,
        isDark,
        effectivePaletteStyle,
        effectiveColorSpec
    ) {
        when (colorMode) {
            1 -> ThemeController(ColorSchemeMode.Light)
            2 -> ThemeController(ColorSchemeMode.Dark)
            3 -> ThemeController(
                ColorSchemeMode.MonetSystem,
                keyColor = dynamicSeedColor,
                isDark = isDark,
                paletteStyle = effectivePaletteStyle,
                colorSpec = effectiveColorSpec,
            )
            4 -> ThemeController(
                ColorSchemeMode.MonetLight,
                keyColor = dynamicSeedColor,
                isDark = false,
                paletteStyle = effectivePaletteStyle,
                colorSpec = effectiveColorSpec,
            )
            5 -> ThemeController(
                ColorSchemeMode.MonetDark,
                keyColor = dynamicSeedColor,
                isDark = true,
                paletteStyle = effectivePaletteStyle,
                colorSpec = effectiveColorSpec,
            )
            else -> ThemeController(ColorSchemeMode.System)
        }
    }

    MiuixTheme(controller = controller) {
        // AMOLED 纯黑在 MiuixTheme(controller) 内部读取 colorScheme，避免外层重复触发整套莫奈色板计算。
        // 纯黑背景属于取色定制的一部分：关闭定制时沿用 miuix 默认底色，避免开关被折叠后仍暗中生效。
        val amoledColors = if (isDark && themeState.colorCustomizationEnabled && themeState.amoledBlack) {
            MiuixTheme.colorScheme.amoledPalette()
        } else {
            null
        }
        AmoledColors(amoledColors) {
            LaunchedEffect(isDark) {
                val activity = context as? ComponentActivity ?: return@LaunchedEffect
                val statusBarStyle = if (isDark) {
                    SystemBarStyle.dark(Color.Transparent.toArgb())
                } else {
                    SystemBarStyle.light(Color.Transparent.toArgb(), Color.Transparent.toArgb())
                }
                val navigationBarStyle = if (isDark) {
                    SystemBarStyle.dark(Color.Transparent.toArgb())
                } else {
                    SystemBarStyle.light(Color.Transparent.toArgb(), Color.Transparent.toArgb())
                }
                activity.enableEdgeToEdge(
                    statusBarStyle = statusBarStyle,
                    navigationBarStyle = navigationBarStyle,
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    activity.window?.isNavigationBarContrastEnforced = false
                }
            }

            val view = LocalView.current
            val activity = context as? ComponentActivity
            // 只在首次组合时决定返回事件分发器的归属，并在 activity/view 不变期间保持稳定。
            // 旧实现每次重组都重新读取 LocalNavigationEventDispatcherOwner：首次组合后自建分发器会被
            // 挂到 decorView 上，下一次重组（例如切换外观开关）就会把它误判为「宿主已提供」，
            // 进而移除返回输入并清空 ViewTree 归属，导致返回手势直接退到桌面；
            // 再次切换开关时又会新建分发器，使返回导航随开关切换交替失效。
            val (navOwner, ownsDispatcher) = remember(activity, view) {
                val existing = (activity as? NavigationEventDispatcherOwner)
                    ?: view.findViewTreeNavigationEventDispatcherOwner()
                if (existing != null) {
                    existing to false
                } else {
                    // 没有任何处理器消费返回时，交回 Activity 的默认行为（结束当前页面）。
                    val dispatcher = NavigationEventDispatcher(
                        onBackCompletedFallback = OnBackCompletedFallback { activity?.finish() }
                    )
                    val owner: NavigationEventDispatcherOwner = object : NavigationEventDispatcherOwner {
                        override val navigationEventDispatcher: NavigationEventDispatcher = dispatcher
                    }
                    owner to true
                }
            }
            if (ownsDispatcher) {
                DisposableEffect(navOwner, activity, view, themeState.enablePredictiveBack) {
                    val targetView = activity?.window?.decorView ?: view
                    if (targetView.findViewTreeNavigationEventDispatcherOwner() == null) {
                        targetView.setViewTreeNavigationEventDispatcherOwner(navOwner)
                    }
                    val dispatcher = navOwner.navigationEventDispatcher
                    // Android 14 及以上且开关开启时才走 OnBackInvoked 通道：注册一个常驻回调
                    // （而不是交给 navigationevent 的 OnBackInvokedInput，后者只在存在启用中的
                    // handler 时才注册，空档期会让位给 framework 的 CompatOnBackInvokedCallback，
                    // 该回调把返回重新合成成 BACK 键事件，又被 NativePreImeInputStage 拦回
                    // onBackInvoked，形成自循环）。13 上没有预测动画，且 ROM 的兼容回调会与自建
                    // 回调互相触发，因此始终走下面的 onBackPressed 通道。
                    val predictiveInput =
                        if (activity != null && supportsPredictiveBack && themeState.enablePredictiveBack) {
                            registerPredictiveBackInput(activity, dispatcher)
                        } else {
                            null
                        }
                    // 其余情况 framework 不会把返回键交给 OnBackInvoked 通道，需要自己把
                    // onBackPressed 通道的事件转发成导航事件，浮层与 NavDisplay 才能继续仲裁。
                    val legacyCallback = if (activity != null && predictiveInput == null) {
                        val bridge = DirectNavigationEventInput()
                        dispatcher.addInput(bridge, NavigationEventDispatcher.PRIORITY_DEFAULT)
                        val callback = object : OnBackPressedCallback(true) {
                            override fun handleOnBackPressed() {
                                bridge.backCompleted()
                            }
                        }
                        activity.onBackPressedDispatcher.addCallback(activity, callback)
                        (bridge to callback)
                    } else {
                        null
                    }
                    onDispose {
                        predictiveInput?.let { (callback, bridge) ->
                            try { activity?.onBackInvokedDispatcher?.unregisterOnBackInvokedCallback(callback) } catch (_: Throwable) {}
                            try { dispatcher.removeInput(bridge) } catch (_: Throwable) {}
                        }
                        legacyCallback?.let { (bridge, callback) ->
                            callback.remove()
                            try { dispatcher.removeInput(bridge) } catch (_: Throwable) {}
                        }
                        if (targetView.findViewTreeNavigationEventDispatcherOwner() === navOwner) {
                            targetView.setViewTreeNavigationEventDispatcherOwner(null)
                        }
                    }
                }
            }

            CompositionLocalProvider(
                LocalNavigationEventDispatcherOwner provides navOwner,
                LocalColorMode provides colorMode,
                LocalBlurMode provides themeState.blurMode,
                LocalCardClickLock provides cardClickLock,
                LocalEnableBlur provides themeState.blurMode.enabled,
                LocalFloatingBottomBarStyle provides themeState.floatingBottomBarStyle,
                LocalEnableProgressiveBlur provides themeState.blurMode.progressive,
                LocalPopupMaterial provides themeState.popupMaterial,
            ) {
                content()
            }
        }
    }
}

/** 在同一层级稳定套用 AMOLED 纯黑配色或沿用当前主题配色，避免分支重建子树。 */
@Composable
private fun AmoledColors(colors: Colors?, content: @Composable () -> Unit) {
    // 结构必须保持稳定：无论是否开启 AMOLED 都走同一层 MiuixTheme(colors = …)。
    // 若按 colors 是否为 null 分支，切换时 Compose 会把整棵子树重建，
    // 导致页面栈丢失并重置回主页。
    MiuixTheme(colors = colors ?: MiuixTheme.colorScheme, content = content)
}

/**
 * AMOLED 纯黑：只把页面底色压到纯黑。
 *
 * 卡片（surfaceContainer）、容器（surfaceContainerHigh/Highest/Variant）与
 * 选中态沿用原暗色配色，卡片和侧栏选中项因此保留正常对比度。
 */
private fun Colors.amoledPalette(): Colors = copy(
    background = Color.Black,
    surface = Color.Black,
)

