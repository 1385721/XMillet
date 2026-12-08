package io.github.univers629.millet.ui.screen

import io.github.univers629.millet.ui.util.MilletTopAppBar
import io.github.univers629.millet.ui.util.BarIconButton

import android.app.Activity
import android.content.ComponentName
import android.content.pm.PackageManager
import android.app.Application
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.captionBar
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.univers629.millet.core.PredictiveBackController
import io.github.univers629.millet.ui.component.FoldablePreferenceSection
import io.github.univers629.millet.ui.component.MilletDropdownPreference
import io.github.univers629.millet.ui.component.MiuixColorPickerSheet
import io.github.univers629.millet.ui.model.TombSection
import io.github.univers629.millet.ui.navigation.BackAnimationMode
import io.github.univers629.millet.ui.navigation.BackExitDirection
import io.github.univers629.millet.ui.theme.BlurMode
import io.github.univers629.millet.ui.theme.LocalEnableBlur
import io.github.univers629.millet.ui.theme.PopupMaterial
import io.github.univers629.millet.ui.theme.UiThemeState
import io.github.univers629.millet.ui.theme.supportsPredictiveBack
import io.github.univers629.millet.ui.util.BlurredBar
import io.github.univers629.millet.ui.util.rememberBlurBackdrop
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Album1
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.icon.symbol.Background
import top.yukonga.miuix.kmp.icon.symbol.BottomSplitScreen1
import top.yukonga.miuix.kmp.icon.symbol.ChevronBackward
import top.yukonga.miuix.kmp.icon.symbol.NoSunProtectionNeeded
import top.yukonga.miuix.kmp.icon.symbol.DigitalStatistics
import top.yukonga.miuix.kmp.icon.symbol.FlipRight
import top.yukonga.miuix.kmp.icon.symbol.Hd
import top.yukonga.miuix.kmp.icon.symbol.ListView
import top.yukonga.miuix.kmp.icon.symbol.MoreCircle
import top.yukonga.miuix.kmp.icon.symbol.Reset
import top.yukonga.miuix.kmp.icon.symbol.Show
import top.yukonga.miuix.kmp.icon.symbol.Sidebar
import top.yukonga.miuix.kmp.icon.symbol.SlowMotion
import top.yukonga.miuix.kmp.icon.symbol.Theme
import top.yukonga.miuix.kmp.icon.symbol.ThemeCategories
import top.yukonga.miuix.kmp.icon.symbol.Wallpaper
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.theme.ThemeColorSpec
import top.yukonga.miuix.kmp.theme.ThemePaletteStyle
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

@Composable
fun ThemeSettingsScreenMiuix(
    themeState: UiThemeState,
    onBack: () -> Unit,
    /** 系统服务是否已激活；未激活时隐藏「墓碑统计」开关及其显示板块（底栏也没有该页）。 */
    isActivated: Boolean = true,
) {
    val context = LocalContext.current
    val scrollBehavior = MiuixScrollBehavior()
    val scope = rememberCoroutineScope()
    val pageListState = rememberLazyListState()
    val enableBlur = LocalEnableBlur.current
    val backdrop = rememberBlurBackdrop(enableBlur)
    val blurActive = backdrop != null
    val barColor = if (blurActive) Color.Transparent else colorScheme.surface

    // 横屏适配在宽屏窗口下用侧栏取代底栏，底栏三档此时不参与渲染
    val wideRailActive = themeState.enableWideScreenRail &&
        LocalConfiguration.current.screenWidthDp >= 600

    // 当前强调色：keyColor 为 0（跟随系统）或遗留的纯黑种子时回退到主题主色，
    // 避免取色面板把 0 / 黑色当成初始值。
    val currentSeedColor = when (themeState.keyColor and 0xFFFFFF) {
        0 -> colorScheme.primary
        else -> Color(themeState.keyColor or 0xFF000000.toInt())
    }
    var showColorPicker by remember { mutableStateOf(false) }

    val launcherAlias = remember {
        ComponentName(context.packageName, "${context.packageName}.ui.MainActivityAlias")
    }
    var showLauncherIcon by remember {
        val componentState = context.packageManager.getComponentEnabledSetting(launcherAlias)
        mutableStateOf(componentState != PackageManager.COMPONENT_ENABLED_STATE_DISABLED)
    }

    val paletteStyles = ThemePaletteStyle.entries
    val paletteLabels = listOf(
        "TonalSpot (标准柔和)",
        "Neutral (中性淡雅)",
        "Vibrant (鲜艳活力)",
        "Expressive (表现力)",
        "Rainbow (彩虹色盘)",
        "FruitSalad (缤纷果色)",
        "Monochrome (单色极简)",
        "Fidelity (高保真)",
        "Content (内容原色)",
        "CMF (Nothing 风格)"
    )

    val colorSpecs = ThemeColorSpec.entries
    val colorSpecLabels = listOf(
        "Material Spec 2021",
        "Material Spec 2025"
    )

    val backAnimationModes = BackAnimationMode.entries
    val backAnimationLabels = listOf(
        "Miuix 默认",
        "无动画",
        "缩放 (Scale)"
    )

    val backExitDirections = BackExitDirection.entries
    val backExitDirectionLabels = listOf(
        "跟随手势",
        "始终向右",
        "始终向左"
    )

    Scaffold(
        topBar = {
            BlurredBar(backdrop, blurActive) {
                MilletTopAppBar(
                    color = barColor,
                    title = "外观个性化",
                    scrollBehavior = scrollBehavior,
                    contentScrolledSignal = { pageListState.canScrollBackward },
                    navigationIcon = {
                        BarIconButton(onClick = onBack) {
                            val layoutDirection = LocalLayoutDirection.current
                            Icon(
                                modifier = Modifier
                                    .size(28.dp)
                                    .graphicsLayer {
                                        if (layoutDirection == LayoutDirection.Rtl) scaleX = -1f
                                    },
                                painter = rememberSymbolPainter(MiuixIcons.Symbol.Back),
                                contentDescription = "返回",
                                tint = colorScheme.onBackground
                            )
                        }
                    }
                )
            }
        },
        contentWindowInsets = WindowInsets.systemBars.add(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal)
    ) { innerPadding ->
        Box(modifier = if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier) {
            LazyColumn(
                state = pageListState,
                modifier = Modifier
                    .fillMaxHeight()
                    .scrollEndHaptic()
                    .overScrollVertical()
                    .nestedScroll(scrollBehavior.nestedScrollConnection),
                contentPadding = innerPadding,
                overscrollEffect = null
            ) {
                item {
                    SmallTitle(
                        text = "底栏与材质",
                        modifier = Modifier.padding(top = 6.dp)
                    )
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .padding(bottom = 12.dp)
                    ) {
                        MilletDropdownPreference(
                            startAction = {
                                Icon(
                                    painter = rememberSymbolPainter(MiuixIcons.Symbol.BottomSplitScreen1),
                                    contentDescription = null,
                                    modifier = Modifier
                                        .padding(end = 8.dp)
                                        .size(24.dp),
                                    tint = colorScheme.onBackground
                                )
                            },
                            title = "悬浮底栏",
                            summary = if (wideRailActive) "宽屏下由侧栏取代底栏，此项不生效" else "关闭或选择不同样式的悬浮底栏",
                            items = listOf("关闭", "Miuix 样式", "iOS 样式"),
                            selectedIndex = themeState.floatingBottomBarStyle,
                            onSelectedIndexChange = { themeState.updateFloatingBottomBarStyle(it) },
                            enabled = !wideRailActive,
                        )

                        SwitchPreference(
                            startAction = {
                                Icon(
                                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Sidebar),
                                    contentDescription = null,
                                    modifier = Modifier
                                        .padding(end = 8.dp)
                                        .size(24.dp),
                                    tint = colorScheme.onBackground
                                )
                            },
                            title = "横屏适配",
                            summary = "宽度 ≥ 600dp 时用侧边栏导航，子页面按层级分栏显示",
                            checked = themeState.enableWideScreenRail,
                            onCheckedChange = { themeState.setWideScreenRail(it) }
)

                        MilletDropdownPreference(
                            startAction = {
                                Icon(
                                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Wallpaper),
                                    contentDescription = null,
                                    modifier = Modifier
                                        .padding(end = 8.dp)
                                        .size(24.dp),
                                    tint = colorScheme.onBackground
                                )
                            },
                            title = "背景模糊",
                            summary = "统一控制顶栏、底栏、弹窗与卡片玻璃",
                            items = listOf("关闭", "高斯模糊", "渐进式模糊"),
                            selectedIndex = themeState.blurMode.preferenceIndex,
                            onSelectedIndexChange = { idx ->
                                themeState.updateBlurMode(BlurMode.fromPreferenceIndex(idx))
                            },
                        )

                        MilletDropdownPreference(
                            startAction = {
                                Icon(
                                    painter = rememberSymbolPainter(MiuixIcons.Symbol.MoreCircle),
                                    contentDescription = null,
                                    modifier = Modifier
                                        .padding(end = 8.dp)
                                        .size(24.dp),
                                    tint = colorScheme.onBackground
                                )
                            },
                            title = "弹出菜单材质",
                            summary = "玻璃面板或经典纯色面板",
                            items = listOf("玻璃", "经典"),
                            selectedIndex = themeState.popupMaterial.preferenceIndex,
                            // 切换材质会让 MilletDropdownPreference 改走另一条实现分支，展开中的菜单会被销毁重建，
                            // 重建帧以默认位置绘制菜单。先记住选择，等菜单收起后再落库，菜单不会被替换。
                            onSelectedIndexChange = { idx ->
                                val pending = PopupMaterial.fromPreferenceIndex(idx)
                                scope.launch {
                                    delay(420)
                                    themeState.updatePopupMaterial(pending)
                                }
                            },
                        )
                    }

                    SmallTitle(text = "取色与风格")
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .padding(bottom = 12.dp)
                    ) {
                        SwitchPreference(
                            startAction = {
                                Icon(
                                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Theme),
                                    contentDescription = null,
                                    modifier = Modifier
                                        .padding(end = 8.dp)
                                        .size(24.dp),
                                    tint = colorScheme.onBackground
                                )
                            },
                            title = "启用取色定制",
                            summary = "开启后可自定义取色",
                            checked = themeState.colorCustomizationEnabled,
                            onCheckedChange = { themeState.updateColorCustomization(it) }
                        )

                        AnimatedVisibility(
                            visible = themeState.colorCustomizationEnabled,
                            enter = fadeIn() + expandVertically(),
                            exit = fadeOut() + shrinkVertically()
                        ) {
                            Column {
                                SwitchPreference(
                                    startAction = {
                                        Icon(
                                            painter = rememberSymbolPainter(MiuixIcons.Symbol.NoSunProtectionNeeded),
                                            contentDescription = null,
                                            modifier = Modifier
                                                .padding(end = 8.dp)
                                                .size(24.dp),
                                            tint = colorScheme.onBackground
                                        )
                                    },
                                    title = "AMOLED 纯黑背景",
                                    summary = "把页面底色压到纯黑，仅深色模式生效",
                                    checked = themeState.amoledBlack,
                                    onCheckedChange = { themeState.updateAmoledBlack(it) }
                                )

                                SwitchPreference(
                                    startAction = {
                                        Icon(
                                            painter = rememberSymbolPainter(MiuixIcons.Symbol.Album1),
                                            contentDescription = null,
                                            modifier = Modifier
                                                .padding(end = 8.dp)
                                                .size(24.dp),
                                            tint = colorScheme.onBackground
                                        )
                                    },
                                    title = "动态取色",
                                    summary = "从壁纸生成强调色",
                                    checked = themeState.dynamicColor,
                                    onCheckedChange = { themeState.setDynamicColor(it) }
                                )

                                MilletDropdownPreference(
                                    startAction = {
                                        Icon(
                                            painter = rememberSymbolPainter(MiuixIcons.Symbol.Hd),
                                            contentDescription = null,
                                            modifier = Modifier
                                                .padding(end = 8.dp)
                                                .size(24.dp),
                                            tint = colorScheme.onBackground
                                        )
                                    },
                                    title = "调色板风格 (PaletteStyle)",
                                    items = paletteLabels,
                                    selectedIndex = paletteStyles.indexOf(themeState.paletteStyle).coerceAtLeast(0),
                                    onSelectedIndexChange = { idx ->
                                        themeState.updatePaletteStyle(
                                            paletteStyles.getOrElse(idx) { ThemePaletteStyle.TonalSpot }
                                        )
                                    },
                                )

                                MilletDropdownPreference(
                                    startAction = {
                                        Icon(
                                            painter = rememberSymbolPainter(MiuixIcons.Symbol.ThemeCategories),
                                            contentDescription = null,
                                            modifier = Modifier
                                                .padding(end = 8.dp)
                                                .size(24.dp),
                                            tint = colorScheme.onBackground
                                        )
                                    },
                                    title = "色彩规范版本 (ColorSpec)",
                                    items = colorSpecLabels,
                                    selectedIndex = colorSpecs.indexOf(themeState.colorSpec).coerceAtLeast(0),
                                    onSelectedIndexChange = { idx ->
                                        themeState.updateColorSpec(
                                            colorSpecs.getOrElse(idx) { ThemeColorSpec.Spec2021 }
                                        )
                                    },
                                )

                                if (!themeState.dynamicColor) {
                                    Spacer(Modifier.height(4.dp))
                                    ArrowPreference(
                                        startAction = {
                                            Icon(
                                                painter = rememberSymbolPainter(MiuixIcons.Symbol.Background),
                                                contentDescription = null,
                                                modifier = Modifier
                                                    .padding(end = 8.dp)
                                                    .size(24.dp),
                                                tint = colorScheme.onBackground
                                            )
                                        },
                                        title = "选择强调色",
                                        summary = "手动选择强调色",
                                        onClick = { showColorPicker = true }
                                    )
                                }
                            }
                        }
                    }

                    SmallTitle(text = "界面元素")
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .padding(bottom = 12.dp)
                    ) {
                        if (isActivated) {
                            SwitchPreference(
                                startAction = {
                                    Icon(
                                        painter = rememberSymbolPainter(MiuixIcons.Symbol.DigitalStatistics),
                                        contentDescription = null,
                                        modifier = Modifier
                                            .padding(end = 8.dp)
                                            .size(24.dp),
                                        tint = colorScheme.onBackground
                                    )
                                },
                                title = "墓碑统计",
                                summary = "在底栏显示墓碑统计页：冻结、唤醒与拦截次数",
                                checked = themeState.showTombStatsTab,
                                onCheckedChange = { themeState.updateShowTombStatsTab(it) }
                            )

                            if (themeState.showTombStatsTab) {
                                FoldablePreferenceSection(
                                    title = "墓碑统计显示板块",
                                    summary = "已显示 ${themeState.tombSections.size}/${TombSection.entries.size} 个板块",
                                    icon = MiuixIcons.Symbol.ListView,
                                ) {
                                    TombSection.entries.forEach { section ->
                                        SwitchPreference(
                                            title = section.label,
                                            checked = section.id in themeState.tombSections,
                                            onCheckedChange = { themeState.updateTombSection(section.id, it) },
                                        )
                                    }
                                }
                            }
                        }

                        SwitchPreference(
                            startAction = {
                                Icon(
                                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Show),
                                    contentDescription = null,
                                    modifier = Modifier
                                        .padding(end = 8.dp)
                                        .size(24.dp),
                                    tint = colorScheme.onBackground
                                )
                            },
                            title = "显示桌面启动图标",
                            summary = "关闭后可从 LSPosed 管理器的模块设置中打开 XMillet",
                            checked = showLauncherIcon,
                            onCheckedChange = { visible ->
                                showLauncherIcon = visible
                                context.packageManager.setComponentEnabledSetting(
                                    launcherAlias,
                                    if (visible) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                                    else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                                    PackageManager.DONT_KILL_APP
                                )
                            }
                        )
                    }

                    SmallTitle(text = "返回与动效")
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .padding(bottom = 12.dp)
                    ) {
                        // 与 KernelSU 一致：只有 Android 14 及以上才有预测动画，13 上不显示这一项。
                        if (supportsPredictiveBack) {
                            SwitchPreference(
                                startAction = {
                                    Icon(
                                        painter = rememberSymbolPainter(MiuixIcons.Symbol.ChevronBackward),
                                        contentDescription = null,
                                        modifier = Modifier
                                            .padding(end = 8.dp)
                                            .size(24.dp),
                                        tint = colorScheme.onBackground
                                    )
                                },
                                title = "启用预测性返回手势的支持",
                                summary = "使用系统预测返回动画",
                                checked = themeState.enablePredictiveBack,
                                onCheckedChange = { enabled ->
                                    themeState.updateEnablePredictiveBack(enabled)
                                    // 返回通道的位值只在窗口创建时读取，需要重建 Activity 才生效。
                                    (context.applicationContext as? Application)?.let { app ->
                                        PredictiveBackController.applyPredictiveBackEnabled(app, enabled)
                                        (context as? Activity)?.recreate()
                                    }
                                }
                            )
                        }

                        SwitchPreference(
                            startAction = {
                                Icon(
                                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Reset),
                                    contentDescription = null,
                                    modifier = Modifier
                                        .padding(end = 8.dp)
                                        .size(24.dp),
                                    tint = colorScheme.onBackground
                                )
                            },
                            title = "横移返回手势",
                            summary = "边缘横滑返回上一级",
                            checked = themeState.enableSwipeBack,
                            onCheckedChange = { themeState.updateEnableSwipeBack(it) }
                        )

                        MilletDropdownPreference(
                            startAction = {
                                Icon(
                                    painter = rememberSymbolPainter(MiuixIcons.Symbol.SlowMotion),
                                    contentDescription = null,
                                    modifier = Modifier
                                        .padding(end = 8.dp)
                                        .size(24.dp),
                                    tint = colorScheme.onBackground
                                )
                            },
                            title = "返回动画",
                            summary = "子页切换动效",
                            items = backAnimationLabels,
                            selectedIndex = backAnimationModes.indexOf(themeState.backAnimation).coerceAtLeast(0),
                            onSelectedIndexChange = { idx ->
                                themeState.updateBackAnimation(
                                    backAnimationModes.getOrElse(idx) { BackAnimationMode.Miuix }
                                )
                            },
                        )

                        if (themeState.backAnimation == BackAnimationMode.Scale) {
                            MilletDropdownPreference(
                                startAction = {
                                    Icon(
                                        painter = rememberSymbolPainter(MiuixIcons.Symbol.FlipRight),
                                        contentDescription = null,
                                        modifier = Modifier
                                            .padding(end = 8.dp)
                                            .size(24.dp),
                                        tint = colorScheme.onBackground
                                    )
                                },
                                title = "退出方向",
                                summary = "仅缩放档生效",
                                items = backExitDirectionLabels,
                                selectedIndex = backExitDirections
                                    .indexOf(themeState.backExitDirection)
                                    .coerceAtLeast(0),
                                onSelectedIndexChange = { idx ->
                                    themeState.updateBackExitDirection(
                                        backExitDirections.getOrElse(idx) { BackExitDirection.FollowGesture }
                                    )
                                },
                            )
                        }
                    }

                    Spacer(
                        Modifier.height(
                            WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() +
                                WindowInsets.captionBar.asPaddingValues().calculateBottomPadding() +
                                24.dp
                        )
                    )
                }
            }
        }
    }

    MiuixColorPickerSheet(
        show = showColorPicker,
        initialColor = currentSeedColor,
        onDismiss = { showColorPicker = false },
        onConfirm = { argb ->
            themeState.updateKeyColor(argb)
            showColorPicker = false
        }
    )
}

