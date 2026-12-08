// SPDX-License-Identifier: GPL-3.0-only
/*
 * Copyright (C) 2025-2026 XMillet contributors
 *
 * This file is part of XMillet.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, version 3 of the License.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package io.github.univers629.millet.ui.navigation
import android.content.ComponentName
import android.content.pm.PackageManager
import android.content.SharedPreferences
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import android.app.Activity
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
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
import io.github.univers629.millet.ui.navigation.AppNavigation
import io.github.univers629.millet.ui.navigation.BackAnimationMode
import io.github.univers629.millet.ui.navigation.milletNavTransition
import io.github.univers629.millet.ui.navigation.Navigator
import io.github.univers629.millet.ui.navigation.rememberNavigator
import io.github.univers629.millet.ui.navigation.Route
import io.github.univers629.millet.ui.navigation.settingsPaneRoutes
import io.github.univers629.millet.ui.page.MainPage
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
import io.github.univers629.millet.ui.theme.LocalFloatingBottomBarStyle
import io.github.univers629.millet.ui.theme.LocalPopupMaterial
import io.github.univers629.millet.ui.theme.PopupMaterial
import io.github.univers629.millet.ui.theme.UiThemeState
import io.github.univers629.millet.ui.theme.XMilletMiuixTheme
import io.github.univers629.millet.ui.util.AppUpdateController
import io.github.univers629.millet.ui.util.AppUpdateDownloadState
import io.github.univers629.millet.ui.util.calculateDualPaneMasterWidth
import io.github.univers629.millet.ui.util.CardClickLock
import io.github.univers629.millet.ui.util.DualPaneDividerWidth
import io.github.univers629.millet.ui.util.LocalCardClickLock
import io.github.univers629.millet.ui.util.LocalPopupMenuBackdrop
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
import top.yukonga.miuix.kmp.basic.NavigationRailDefaults
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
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
 * 应用级导航壳：开箱向导与主界面的切换，以及根 NavDisplay 的全部路由注册。
 *
 * 对齐 Mishka 的分层——MainActivity 只做 Android 侧接线，导航壳在这里，
 * 主界面骨架在 ui/page/MainPage.kt。
 */
@Composable
fun AppNavigation(
    shellVm: MainShellViewModel,
    activity: Activity,
    themeState: UiThemeState,
    navigator: Navigator,
    isProvisioned: Boolean,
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
    onOobeComplete: () -> Unit,
) {
    // 主界面 Tab 返回首页拦截放在独立子组合中，避免读取 backStack.size 导致壳体随导航重组。
    MainBackNavigationHandler(navigator = navigator, mainPagerState = mainPagerState)
    AnimatedContent(
        targetState = isProvisioned,
                transitionSpec = {
                    val os3SineInOut = CubicBezierEasing(0.37f, 0.0f, 0.63f, 1.0f)
                    (scaleIn(
                        initialScale = 1.3f,
                        animationSpec = spring(dampingRatio = 0.65f, stiffness = 130.5f)
                    ) + fadeIn(
                        animationSpec = tween(
                            durationMillis = 230,
                            delayMillis = 60,
                            easing = os3SineInOut
                        )
                    )).togetherWith(
                        fadeOut(
                            animationSpec = tween(durationMillis = 360, easing = os3SineInOut)
                        )
                    )
                },
                label = "ProvisionStateTransition"
            ) { provisioned ->
                if (!provisioned) {
                    OobeScreenMiuix(isPreview = false, onComplete = onOobeComplete)
                } else {
                    val swipeDismiss =
                        if (!themeState.enableSwipeBack) {
                            NavSwipeDirection.None
                        } else if (LocalLayoutDirection.current == LayoutDirection.Rtl) {
                            NavSwipeDirection.RightToLeft
                        } else {
                            NavSwipeDirection.LeftToRight
                        }

                    val navTransition = remember(themeState.backAnimation, themeState.backExitDirection) {
                        milletNavTransition(
                            mode = themeState.backAnimation,
                            exitDirection = themeState.backExitDirection,
                        )
                    }
                    val cornerClipMode = if (themeState.backAnimation == BackAnimationMode.Scale) {
                        NavCornerClipMode.All
                    } else {
                        NavCornerClipMode.Leading
                    }
                    NavDisplay(
                        backStack = navigator.backStack,
                        effects = NavDisplayEffects(
                            cornerClipRadius = rememberNavSystemCornerRadius(),
                            cornerClipMode = cornerClipMode,
                        ),
                        transition = navTransition,
                        onBack = {
                            if (settingsDetailStack.isNotEmpty()) settingsDetailStack.removeAt(settingsDetailStack.lastIndex) else navigator.pop()
                        },
                        modifier = Modifier.fillMaxSize()
                    ) {
                        entry<Route.Main>(swipeDismiss = NavSwipeDirection.None) {
                        MainPage(
                            shellVm = shellVm,
                            navigator = navigator,
                            themeState = themeState,
                            isActivated = isActivated,
                            isForegroundStarted = isForegroundStarted,
                            serviceAlive = serviceAlive,
                            destinations = destinations,
                            mainPagerState = mainPagerState,
                            navigateTo = navigateTo,
                            openProfileByTarget = openProfileByTarget,
                            processListVm = processListVm,
                            bottomBarBackdrop = bottomBarBackdrop,
                            fallbackBackdrop = fallbackBackdrop,
                            enableBlur = enableBlur,
                            bottomNavPadding = bottomNavPadding,
                            settingsDetailStack = settingsDetailStack,
                        )
                        }

                        entry<Route.Apps>(swipeDismiss = swipeDismiss) {
                            AppsRoute(
                                isCurrentPage = true,
                                bottomInnerPadding = 0.dp,
                                onOpenAppProfile = { app ->
                                    navigator.push(Route.AppProfile(app.packageName, app.uid))
                                },
                                onOpenTemplates = { navigator.push(Route.PolicyTemplates) },
                                onOpenCloudWhitelist = { navigator.push(Route.CloudWhitelist) },
                                onBack = { navigator.pop() },
                            )
                        }

                        entry<Route.Appearance>(swipeDismiss = swipeDismiss) {
                            ThemeSettingsScreenMiuix(
                                themeState = themeState,
                                onBack = { navigator.pop() },
                                isActivated = isActivated,
                            )
                        }

                        entry<Route.AppProfile>(
                            contentKey = { route -> route.packageName to route.uid },
                            swipeDismiss = swipeDismiss,
                        ) { key ->
                            AppProfileRoute(
                                packageName = key.packageName,
                                uid = key.uid,
                                onBack = { navigator.pop() },
                            )
                        }

                        entry<Route.PolicyTemplates>(swipeDismiss = swipeDismiss) {
                            PolicyTemplatesRoute(
                                onBack = { navigator.pop() },
                                onOpenTemplate = { templateId ->
                                    navigator.push(Route.PolicyTemplateDetail(templateId))
                                },
                            )
                        }

                        entry<Route.PolicyTemplateDetail>(swipeDismiss = swipeDismiss) { key ->
                            PolicyTemplateDetailRoute(
                                templateId = key.templateId,
                                onBack = { navigator.pop() },
                                onOpenAppProfile = { app ->
                                    navigator.push(Route.AppProfile(app.packageName, app.uid))
                                },
                            )
                        }

                        entry<Route.CloudWhitelist>(swipeDismiss = swipeDismiss) {
                            CloudWhitelistRoute(
                                onBack = { navigator.pop() },
                                onOpenAppProfile = { app ->
                                    navigator.push(Route.AppProfile(app.packageName, app.uid))
                                },
                            )
                        }

                        entry<Route.Oobe>(swipeDismiss = swipeDismiss) {
                            OobeScreenMiuix(
                                isPreview = true,
                                onBack = { navigator.pop() },
                                onComplete = {
                                    mainPagerState.animateToPage(0)
                                    navigator.pop()
                                }
                            )
                        }

                        entry<Route.About>(swipeDismiss = swipeDismiss) {
                            AboutScreenMiuix(
                                onBack = { navigator.pop() },
                                onOpenKnowledge = { navigator.push(Route.AboutKnowledge) },
                                onOpenRepo = { navigator.push(Route.AboutRepo) },
                                onOpenLicenses = { navigator.push(Route.AboutLicenses) }
                            )
                        }

                        entry<Route.AboutKnowledge>(swipeDismiss = swipeDismiss) {
                            AboutKnowledgeScreenMiuix(onBack = { navigator.pop() })
                        }

                        entry<Route.AboutRepo>(swipeDismiss = swipeDismiss) {
                            AboutRepoScreenMiuix(onBack = { navigator.pop() })
                        }

                        entry<Route.AboutLicenses>(swipeDismiss = swipeDismiss) {
                            AboutLicensesScreenMiuix(onBack = { navigator.pop() })
                        }
                    }
                }
            }
}

    @Composable
    private fun MainBackNavigationHandler(
        navigator: Navigator,
        mainPagerState: MainPagerState,
    ) {
        // 返回栈有子页时也保持启用：NavDisplay 的处理器在 SideEffect 里才切到启用，压栈那一帧
        // 会出现「两边都未启用」的空窗，此时系统按无处理器处理，直接结束 Activity。
        val isBackEnabled by remember(navigator, mainPagerState) {
            derivedStateOf { navigator.backStack.size > 1 || mainPagerState.selectedPage != 0 }
        }
        val mainBackEventState = rememberNavigationEventState(NavigationEventInfo.None)
        NavigationBackHandler(
            state = mainBackEventState,
            isBackEnabled = isBackEnabled,
            onBackCompleted = {
                if (navigator.backStack.size > 1) {
                    navigator.pop()
                } else {
                    mainPagerState.animateToPage(0)
                }
            },
        )
    }
