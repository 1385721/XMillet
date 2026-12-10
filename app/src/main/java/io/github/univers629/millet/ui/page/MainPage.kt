package io.github.univers629.millet.ui.page

// Extracted from the activity shell to mirror the reference navigation layout:
// MainActivity keeps the activity/navigation wiring, this file owns the tab page.

import android.content.ComponentName
import android.content.pm.PackageManager
import android.content.SharedPreferences
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.captionBar
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults.flingBehavior
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import androidx.navigationevent.NavigationEventInfo
import io.github.univers629.millet.BuildConfig
import io.github.univers629.millet.core.OobeManager
import io.github.univers629.millet.ipc.PowerKeeperBinderClient
import io.github.univers629.millet.ui.component.AppUpdateDialogMiuix
import io.github.univers629.millet.ui.component.BottomBarDestination
import io.github.univers629.millet.ui.component.BottomBarMiuix
import io.github.univers629.millet.ui.component.MainPagerState
import io.github.univers629.millet.ui.component.MiuixBasicNavigationRail
import io.github.univers629.millet.ui.component.MiuixConfirmDialog
import io.github.univers629.millet.ui.component.MiuixGlassNavigationRail
import io.github.univers629.millet.ui.component.rememberMainPagerState
import io.github.univers629.millet.ui.di.appUiContainer
import io.github.univers629.millet.ui.navigation.BackAnimationMode
import io.github.univers629.millet.ui.navigation.milletNavTransition
import io.github.univers629.millet.ui.screen.AboutKnowledgeScreenMiuix
import io.github.univers629.millet.ui.screen.AboutLicensesScreenMiuix
import io.github.univers629.millet.ui.screen.AboutRepoScreenMiuix
import io.github.univers629.millet.ui.screen.AboutScreenMiuix
import io.github.univers629.millet.ui.screen.AppProfileRoute
import io.github.univers629.millet.ui.screen.AppsRoute
import io.github.univers629.millet.ui.screen.CloudWhitelistRoute
import io.github.univers629.millet.ui.screen.HomeRoute
import io.github.univers629.millet.ui.screen.OobeScreenMiuix
import io.github.univers629.millet.ui.screen.PolicyTemplateDetailRoute
import io.github.univers629.millet.ui.screen.PolicyTemplatesRoute
import io.github.univers629.millet.ui.screen.ProcessListRoute
import io.github.univers629.millet.ui.screen.SettingsRoute
import io.github.univers629.millet.ui.screen.ThemeSettingsScreenMiuix
import io.github.univers629.millet.ui.screen.TombStatsScreenMiuix
import io.github.univers629.millet.ui.theme.LocalEnableBlur
import io.github.univers629.millet.ui.theme.BlurMode
import io.github.univers629.millet.ui.theme.LocalFloatingBottomBarStyle
import io.github.univers629.millet.ui.theme.LocalPopupMaterial
import io.github.univers629.millet.ui.theme.PopupMaterial
import io.github.univers629.millet.ui.theme.UiThemeState
import io.github.univers629.millet.ui.theme.XMilletMiuixTheme
import io.github.univers629.millet.ui.util.AppUpdateController
import io.github.univers629.millet.ui.util.AppUpdateDownloadState
import io.github.univers629.millet.ui.util.calculateDualPaneMasterWidth
import io.github.univers629.millet.ui.util.CardClickLock
import io.github.univers629.millet.ui.navigation.Navigator
import io.github.univers629.millet.ui.navigation.Route
import io.github.univers629.millet.ui.navigation.rememberNavigator
import io.github.univers629.millet.ui.navigation.settingsPaneRoutes
import io.github.univers629.millet.ui.util.DualPaneDividerWidth
import io.github.univers629.millet.ui.util.LocalCardClickLock
import io.github.univers629.millet.ui.util.LocalPopupMenuBackdrop
import io.github.univers629.millet.ui.util.LocalBarCollapsedRailObstruction
import io.github.univers629.millet.ui.util.LocalBarExtraTopInset
import io.github.univers629.millet.ui.util.LocalRailTitleAlpha
import io.github.univers629.millet.ui.util.PopupBackdropHolder
import io.github.univers629.millet.ui.util.rememberBlurBackdrop
import io.github.univers629.millet.ui.util.SettingsDualPaneMinWidth
import io.github.univers629.millet.ui.vm.MainShellViewModel
import io.github.univers629.millet.ui.vm.ProcessListViewModel
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import top.yukonga.miuix.kmp.anim.folmeSpring
import top.yukonga.miuix.kmp.basic.NavigationRailDefaults
import top.yukonga.miuix.kmp.basic.NavigationRailValue
import top.yukonga.miuix.kmp.basic.rememberNavigationRailState
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassNavigationRailDefaults
import top.yukonga.miuix.kmp.glass.rememberGlassNavigationRailState
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.nav.core.NavBackStack
import top.yukonga.miuix.kmp.nav.core.NavCornerClipMode
import top.yukonga.miuix.kmp.nav.core.NavDisplay
import top.yukonga.miuix.kmp.nav.core.NavDisplayEffects
import top.yukonga.miuix.kmp.nav.core.NavKey
import top.yukonga.miuix.kmp.nav.core.rememberNavBackStack
import top.yukonga.miuix.kmp.nav.core.rememberNavSystemCornerRadius
import top.yukonga.miuix.kmp.nav.transition.NavSwipeDirection
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PagerNavigationSpringSpec


/**
 * The tab host: pager pages, navigation rail / bottom bar and the wide-screen
 * settings master-detail pane. Everything it needs is passed in, so the
 * activity stays a pure wiring layer.
 */
@Composable
fun MainPage(
    shellVm: MainShellViewModel,
    navigator: Navigator,
    themeState: UiThemeState,
    isActivated: Boolean,
    isForegroundStarted: Boolean,
    serviceAlive: Boolean,
    destinations: List<BottomBarDestination>,
    mainPagerState: MainPagerState,
    navigateTo: (BottomBarDestination) -> Unit,
    openProfileByTarget: (String, Int) -> Unit,
    processListVm: ProcessListViewModel,
    bottomBarBackdrop: LayerBackdrop?,
    fallbackBackdrop: LayerBackdrop,
    enableBlur: Boolean,
    bottomNavPadding: Dp,
    settingsDetailStack: SnapshotStateList<NavKey>,
    modifier: Modifier = Modifier,
) {
BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
    // 宽屏侧栏：平板/横屏手机（宽度 ≥ 600dp）且开关打开时替代底部导航栏
    // 玻璃侧栏是覆盖层：折叠后变成顶部居中胶囊、页面恢复满宽；
    // 页面让位在布局阶段读取 progress 计算，避免逐帧重组造成切换卡顿。
    val showRail = themeState.enableWideScreenRail && maxWidth >= 600.dp
    // 侧栏材质跟随背景模糊挡位，与「悬浮底栏」解耦（宽屏下底栏本就不存在，其选项已置灰）：
    // 关闭 / 高斯 → basic 侧栏（高斯档整列 textureBlur 透出页面，关闭档实心）；
    // 渐进式 → glass 侧栏（该挡位才有可采样的页面层与 RuntimeShader 折射）。
    val glassRail = themeState.blurMode == BlurMode.Progressive
    // 侧栏展开状态属于用户偏好：默认值只在从未改过时生效（basic 展开、glass 展开在侧边），
    // 之后由用户操作写回 SharedPreferences，重进页面或旋转都不会被重置。
    val glassRailState = rememberGlassNavigationRailState(initialExpanded = !themeState.glassRailCollapsed)
    val basicRailExpanded = !themeState.basicRailCollapsed
    val basicRailState = rememberNavigationRailState(
        initialValue = if (basicRailExpanded) NavigationRailValue.Expanded else NavigationRailValue.Collapsed,
    )
    LaunchedEffect(glassRailState) {
        snapshotFlow { glassRailState.expanded }.collect { themeState.setGlassRailExpanded(it) }
    }
    // 偏好是持久源，侧栏状态只是它的运行期镜像：外部改动时单向同步进去，
    // 侧栏内部按钮改动时再同步回来，两边不会互相触发。
    LaunchedEffect(basicRailExpanded) {
        if (basicRailState.isExpanded != basicRailExpanded) {
            if (basicRailExpanded) basicRailState.expand() else basicRailState.collapse()
        }
    }
    LaunchedEffect(basicRailState) {
        snapshotFlow { basicRailState.isExpanded }.collect { themeState.setBasicRailExpanded(it) }
    }
    // 侧栏开合进度：1 = 展开，0 = 收起。与 rail 内部同一条弹簧（folmeSpring 1f / 0.35s），
    // 让位与条目形变落在同一条时间线上；只被布局/绘制阶段读取，不参与重组。
    val basicRailProgress = animateFloatAsState(
        targetValue = if (basicRailState.isExpanded) 1f else 0f,
        animationSpec = folmeSpring(damping = 1f, response = 0.35f, visibilityThreshold = 0.001f),
        label = "basicRailProgress",
    )
    // 横屏侧栏专用的采样层：注册在「完整内容区」这个 Box 上（含侧栏覆盖的那一段），
    // 侧栏玻璃从它取样。之前复用 bottomBarBackdrop（注册在 pager 上），侧栏区域没有录制内容，
    // 玻璃只能拿到空层 —— 表现就是侧栏右边一条灰带反复模糊，且白付一次离屏采样。
    val railBackdrop = rememberBlurBackdrop(enableBlur)

    // 横屏适配：在侧栏展开宽度之外还留得下「列表 + 详情」两栏时，设置页拆成分栏（参照 Mishka 的 WindowSize 口径）。
    val expandedRailInset: Dp = when {
        !showRail -> 0.dp
        glassRail -> GlassNavigationRailDefaults.Margin + GlassNavigationRailDefaults.ExpandedWidth
        else -> NavigationRailDefaults.ExpandedWidth
    }
    val isDualPane = showRail && (maxWidth - expandedRailInset) >= SettingsDualPaneMinWidth
    val masterPaneWidth = calculateDualPaneMasterWidth(maxWidth - expandedRailInset)
    val openSettingsDetail: (Route) -> Unit = { route ->
        if (isDualPane) {
            if (settingsDetailStack.size != 1 || settingsDetailStack.firstOrNull() != route) {
                settingsDetailStack.clear(); settingsDetailStack.add(route)
            }
        } else {
            navigator.push(route)
        }
    }
    val pushSettingsDetail: (Route) -> Unit = { route ->
        if (isDualPane) { if (route !in settingsDetailStack) settingsDetailStack.add(route) } else navigator.push(route)
    }
    val popSettingsDetail: () -> Unit = {
        if (settingsDetailStack.isNotEmpty()) settingsDetailStack.removeAt(settingsDetailStack.lastIndex) else navigator.pop()
    }
    LaunchedEffect(isDualPane) {
        if (isDualPane) {
            val suffix = navigator.backStack.drop(1).filterIsInstance<Route>()
            if (suffix.isNotEmpty() && suffix.all { it in settingsPaneRoutes }) {
                settingsDetailStack.clear(); settingsDetailStack.addAll(suffix)
                while (navigator.backStack.size > 1) navigator.pop()
            }
        } else if (settingsDetailStack.isNotEmpty()) {
            settingsDetailStack.forEach { navigator.push(it) }
            settingsDetailStack.clear()
        }
    }
    // 页面让位与 Mishka 的 AppNavigation 同口径：侧栏展开时内容右移一个面板宽、顶部对齐，
    // 收起时恢复满宽。让位只在开合切换时发生一次（侧栏自己做展开动画），
    // 页面不做逐帧重排，因此不会掉帧，也不会出现纵向偏移。
    // Mishka 架构：页面主体不参与侧栏动画 —— pager 始终全宽，侧栏是覆盖层，开合只发生在绘制阶段。
    // 让位几何对齐 Mishka：内容宽度 = 满宽 - 侧栏进度对应宽度，整体右移同宽，
    // 因此右边界始终钉在满宽处（动画中不会从右边「弹出去」），收放与面板同步。
    // 每帧只做 layout，progress 在 layout 阶段读取，不触发重组。
    val railDensity = LocalDensity.current
    // 用 remember 固定实例：否则 MainPage 每次重组（切 tab、状态变化）都会生成新的 layout 节点，
    // 4 个页面在布局阶段全部重新走一遍布局，是侧栏模式下切换变慢的一个来源。
    // Sidebar clearance follows the morph only for the current page: the pager
    // measures its neighbours too, so driving every page from one progress
    // multiplies a single morph into two or three layouts per frame.
    // Other pages use the settled state and relayout once per toggle.
    fun railInsetLayout(progressProvider: () -> Float): Modifier = Modifier.layout { measurable, constraints ->
        val progress = progressProvider().coerceIn(0f, 1f)
        // basic 侧栏收起态仍占一列最小宽，所以让位从最小宽插值到展开宽，
        // 而不是从 0 开始 —— 否则收起后内容会钻到侧栏底下。
        val insetDp = when {
            glassRail -> (GlassNavigationRailDefaults.Margin + GlassNavigationRailDefaults.ExpandedWidth) * progress
            else -> lerp(NavigationRailDefaults.MinWidth, NavigationRailDefaults.ExpandedWidth, progress)
        }
        val inset = with(railDensity) { insetDp.roundToPx() }
        val placeable = measurable.measure(
            constraints.copy(minWidth = 0, maxWidth = (constraints.maxWidth - inset).coerceAtLeast(0)),
        )
        layout(constraints.maxWidth, placeable.height) { placeable.place(inset, 0) }
    }
    val liveRailInsetModifier: Modifier = remember(showRail, glassRail, basicRailExpanded, basicRailState, basicRailProgress, glassRailState, railDensity) {
        if (!showRail) Modifier else railInsetLayout { if (glassRail) glassRailState.progress else basicRailProgress.value }
    }
    val settledRailInsetModifier: Modifier = remember(showRail, glassRail, basicRailExpanded, glassRailState, railDensity) {
        if (!showRail) Modifier else railInsetLayout {
            if (glassRail) {
                if (glassRailState.expanded) 1f else 0f
            } else {
                if (basicRailExpanded) 1f else 0f
            }
        }
    }
    val navInnerPadding = if (showRail) 0.dp else bottomNavPadding
    // 侧栏玻璃的采样层：只录一层纯 surface 底，不包含 pager 内容。
    // 侧栏开合时 pager 只做绘制阶段位移/缩放（不重新测量），采样层保持静止，
    // 玻璃因此不需要每帧重录整屏；采样层只随主题色变化重建。
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MiuixTheme.colorScheme.surface)
            .then(if (railBackdrop != null) Modifier.layerBackdrop(railBackdrop) else Modifier),
    ) {
    // 收起态胶囊会压住顶栏内容：把「遮挡高度」下发给 GlassBars 的顶栏，
    // 参照 Mishka：主 tab 顶栏不下移，只把标题按进度淡出；分栏详情页再整体下移一行。
    // 用 remember 固定 lambda：CompositionLocalProvider 用引用相等比较值，
    // 每次重组新建 lambda 会让整个页面子树（4 个页面的顶栏）全部无效重组。
    val railTitleAlpha: () -> Float = remember(showRail, glassRail, glassRailState) {
        if (showRail && glassRail) {
            { glassRailState.progress }
        } else {
            { 1f }
        }
    }
    val railObstruction: () -> Dp = remember(showRail, glassRail, glassRailState) {
        if (showRail && glassRail) {
            { 56.dp * (1f - glassRailState.progress) }
        } else {
            { 0.dp }
        }
    }
    CompositionLocalProvider(
        LocalRailTitleAlpha provides railTitleAlpha,
        LocalBarCollapsedRailObstruction provides railObstruction,
    ) {
    HorizontalPager(
        state = mainPagerState.pagerState,
        modifier = Modifier
            .fillMaxSize()
            .then(
                if (!showRail && bottomBarBackdrop != null) Modifier.layerBackdrop(bottomBarBackdrop)
                else Modifier
            ),
        // 只预组合相邻 1 页：之前把 4 页全组合，侧栏开合时每帧要重排 4 个页面，是卡顿主因。
        beyondViewportPageCount = 1,
        overscrollEffect = null,
        flingBehavior = flingBehavior(
            state = mainPagerState.pagerState,
            snapAnimationSpec = PagerNavigationSpringSpec,
        ),
    ) { page ->
        Box(
            Modifier
                .fillMaxSize()
                .then(if (mainPagerState.pagerState.currentPage == page) liveRailInsetModifier else settledRailInsetModifier),
        ) {
        when (destinations.getOrNull(page)) {
            BottomBarDestination.Home -> HomeRoute(
                bottomInnerPadding = navInnerPadding,
                onNavigateToTab = navigateTo,
                onNavigateToProcessList = { filterIndex ->
                    processListVm.applyPresetFilter(filterIndex)
                    navigateTo(BottomBarDestination.Processes)
                },
                onOpenAbout = { navigator.push(Route.About) },
                onOpenAppProfile = openProfileByTarget,
                onOpenApps = { navigator.push(Route.Apps) },
                isActivated = isActivated,
            )

            BottomBarDestination.Processes -> {
                val isCurrentPage by remember(mainPagerState, page) {
                    derivedStateOf { mainPagerState.pagerState.settledPage == page }
                }
                ProcessListRoute(
                    isCurrentPage = isCurrentPage,
                    bottomInnerPadding = navInnerPadding,
                    onOpenAppProfile = openProfileByTarget,
                    onOpenApps = { navigator.push(Route.Apps) },
                )
            }

            BottomBarDestination.TombStats -> {
                val isOnMainRoute by shellVm.isOnMainRoute.collectAsStateWithLifecycle()
                val isCurrentPage by remember(mainPagerState, page) {
                    derivedStateOf { mainPagerState.pagerState.settledPage == page }
                }
                TombStatsScreenMiuix(
                    isActive = isCurrentPage && isForegroundStarted && isOnMainRoute,
                    serviceAlive = serviceAlive,
                    statsEnabled = themeState.showTombStatsTab,
                    visibleSections = themeState.tombSections,
                    bottomInnerPadding = navInnerPadding,
                    onEnableStats = { themeState.updateShowTombStatsTab(true) },
                    onOpenAppProfile = openProfileByTarget,
                )
            }

            BottomBarDestination.Settings -> if (isDualPane) {
                val railObstructionNow = LocalBarCollapsedRailObstruction.current
                Row(modifier = Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier
                            .width(masterPaneWidth)
                            .fillMaxHeight()
                            .clipToBounds(),
                    ) {
                        SettingsRoute(
                            themeState = themeState,
                            bottomInnerPadding = navInnerPadding,
                            onOpenAppearance = { openSettingsDetail(Route.Appearance) },
                            onOpenOobe = { openSettingsDetail(Route.Oobe) },
                            onOpenAbout = { openSettingsDetail(Route.About) },
                            isActivated = isActivated,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .width(DualPaneDividerWidth)
                            .fillMaxHeight()
                            .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clipToBounds(),
                    ) {
                        if (settingsDetailStack.isEmpty()) {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "选择左侧任意一项",
                                    fontSize = 15.sp,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                            }
                        } else {
                            CompositionLocalProvider(
                                LocalBarExtraTopInset provides railObstructionNow,
                                // Mishka 的设置子页不隐藏标题：收起侧栏后标题保持可见，只让页面整体下移。
                                LocalRailTitleAlpha provides { 1f },
                            ) {
                                NavDisplay(
                                    backStack = settingsDetailStack,
                                    onBack = { popSettingsDetail() },
                                    modifier = Modifier.fillMaxSize(),
                                ) {
                                    entry<Route.Appearance> {
                                        ThemeSettingsScreenMiuix(
                                            themeState = themeState,
                                            onBack = popSettingsDetail,
                                            isActivated = isActivated,
                                        )
                                    }
                                    entry<Route.Oobe> {
                                        OobeScreenMiuix(
                                            isPreview = true,
                                            onBack = popSettingsDetail,
                                            onComplete = {
                                                mainPagerState.animateToPage(0)
                                                popSettingsDetail()
                                            },
                                        )
                                    }
                                    entry<Route.About> {
                                        AboutScreenMiuix(
                                            onBack = popSettingsDetail,
                                            onOpenKnowledge = { pushSettingsDetail(Route.AboutKnowledge) },
                                            onOpenRepo = { pushSettingsDetail(Route.AboutRepo) },
                                            onOpenLicenses = { pushSettingsDetail(Route.AboutLicenses) },
                                        )
                                    }
                                    entry<Route.AboutKnowledge> {
                                        AboutKnowledgeScreenMiuix(onBack = popSettingsDetail)
                                    }
                                    entry<Route.AboutRepo> {
                                        AboutRepoScreenMiuix(onBack = popSettingsDetail)
                                    }
                                    entry<Route.AboutLicenses> {
                                        AboutLicensesScreenMiuix(onBack = popSettingsDetail)
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                SettingsRoute(
                    themeState = themeState,
                    bottomInnerPadding = navInnerPadding,
                    onOpenAppearance = { navigator.push(Route.Appearance) },
                    onOpenOobe = { navigator.push(Route.Oobe) },
                    onOpenAbout = { navigator.push(Route.About) },
                    isActivated = isActivated,
                )
            }

            null -> Unit
        }
        }
    }
    }

    }
    if (showRail) {
        if (glassRail) {
            MiuixGlassNavigationRail(
                mainState = mainPagerState,
                backdrop = railBackdrop,
                destinations = destinations,
                state = glassRailState,
            )
        } else {
            MiuixBasicNavigationRail(
                mainState = mainPagerState,
                destinations = destinations,
                state = basicRailState,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .fillMaxHeight(),
                // 关闭档：实心列不透传；高斯档：整列采样页面并模糊。
                containerColor = if (themeState.blurMode == BlurMode.Gaussian) Color.Transparent else MiuixTheme.colorScheme.surface,
                blurBackdrop = if (themeState.blurMode == BlurMode.Gaussian) railBackdrop else null,
            )
        }
    } else {
        BottomBarMiuix(
            mainState = mainPagerState,
            blurBackdrop = bottomBarBackdrop,
            backdrop = bottomBarBackdrop ?: fallbackBackdrop,
            destinations = destinations,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }
}
}
