package io.github.univers629.millet.ui.screen

import io.github.univers629.millet.ui.util.BarIconButton
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.univers629.millet.ui.component.FlatSquircleRowCard
import io.github.univers629.millet.ui.component.ListLoadingIndicator
import io.github.univers629.millet.ui.component.StatusTagMiuix
import io.github.univers629.millet.ui.component.WarningCard
import io.github.univers629.millet.ui.component.WarningLevel
import io.github.univers629.millet.ui.component.rememberListRevealAlpha
import io.github.univers629.millet.ui.component.rememberTransitionSettledListReady
import io.github.univers629.millet.ui.di.appUiContainer
import io.github.univers629.millet.ui.theme.isInDarkTheme
import io.github.univers629.millet.ui.vm.CloudWhitelistTab
import io.github.univers629.millet.ui.vm.CloudWhitelistUiState
import io.github.univers629.millet.ui.vm.CloudWhitelistViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Next
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.theme.MiuixTheme.isDynamicColor
import top.yukonga.miuix.kmp.utils.PressFeedbackType
import top.yukonga.miuix.kmp.glass.GlassSegmentedTabRow

private val CLOUD_TAB_TITLES: List<String> = CloudWhitelistTab.entries.map { it.title }
private val UninstalledRowInsideMargin = PaddingValues(horizontal = 14.dp, vertical = 11.dp)

/**
 * 官方云白名单子页面入口：连接 [CloudWhitelistViewModel] 与纯展示 [CloudWhitelistContent]。
 */
@Composable
fun CloudWhitelistRoute(
    onBack: () -> Unit,
    onOpenAppProfile: (InstalledAppUiModel) -> Unit,
) {
    val context = LocalContext.current
    val container = remember(context) { context.appUiContainer }
    val vm: CloudWhitelistViewModel = viewModel {
        CloudWhitelistViewModel(
            policyRepo = container.policyRepository,
            runtimeRepo = container.runtimeAndAppsRepository,
        )
    }
    val uiState by vm.uiState.collectAsStateWithLifecycle()

    CloudWhitelistContent(
        uiState = uiState,
        onSelectTab = vm::setSelectedTabIndex,
        onSearchQueryChange = vm::setSearchQuery,
        onToggleShowUninstalled = vm::toggleShowUninstalled,
        onRevealUninstalled = { vm.setShowUninstalled(true) },
        onUpdateCloudDozeEnabled = vm::setCloudDozeEnabled,
        onUpdateCloudFrozenEnabled = vm::setCloudFrozenEnabled,
        onRefresh = vm::refresh,
        onBack = onBack,
        onOpenAppProfile = onOpenAppProfile,
    )
}

@Composable
private fun CloudWhitelistContent(
    uiState: CloudWhitelistUiState,
    onSelectTab: (Int) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onToggleShowUninstalled: () -> Unit,
    onRevealUninstalled: () -> Unit,
    onUpdateCloudDozeEnabled: (Boolean) -> Unit,
    onUpdateCloudFrozenEnabled: (Boolean) -> Unit,
    onRefresh: () -> Unit,
    onBack: () -> Unit,
    onOpenAppProfile: (InstalledAppUiModel) -> Unit,
) {
    val isDark = isInDarkTheme()
    val blockedBg = if (isDynamicColor) {
        colorScheme.tertiaryContainer
    } else if (isDark) {
        Color(0xFF3E2F1B)
    } else {
        Color(0xFFFFF0DB)
    }
    val blockedFg = if (isDynamicColor) {
        colorScheme.onTertiaryContainer
    } else if (isDark) {
        Color(0xFFF5B041)
    } else {
        Color(0xFFB45309)
    }
    val nextIconPainter = rememberSymbolPainter(MiuixIcons.Symbol.Next)

    val effectiveLists = uiState.effectiveLists
    val selectedTabIndex = uiState.selectedTabIndex
    val searchQuery = uiState.searchQuery
    val showUninstalled = uiState.showUninstalled
    val currentTab = CloudWhitelistTab.entries.getOrElse(selectedTabIndex) { CloudWhitelistTab.DOZE }
    val installedMatches = uiState.installedMatches
    val uninstalledMatches = uiState.uninstalledMatches
    val blockCloudDoze = uiState.blockCloudDoze
    val blockCloudFrozen = uiState.blockCloudFrozen
    val isRefreshing = uiState.isRefreshing
    val listReady = rememberTransitionSettledListReady()
    val listAlpha = rememberListRevealAlpha(listReady)

    PolicySubPageScaffold(
        title = "官方云白名单",
        onBack = onBack,
        bottomContent = if (effectiveLists != null) {
            { tabBackdrop, underBar ->
                GlassSegmentedTabRow(
                    tabs = CLOUD_TAB_TITLES,
                    selectedIndex = selectedTabIndex,
                    onSelect = onSelectTab,
                    backdrop = tabBackdrop,
                    surfaceAlpha = if (underBar) 1f else 0f,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(top = 6.dp, bottom = 12.dp),
                )
            }
        } else {
            null
        },
        actions = {
            BarIconButton(
                icon = MiuixIcons.Symbol.Refresh,
                contentDescription = "刷新云端名单",
                onClick = onRefresh,
                enabled = !isRefreshing,
            )
        }
    ) {
        if (effectiveLists == null) {
            item(key = "cloud_unavailable") {
                WarningCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                    message = "尚未读取到 PowerKeeper 云端名单。开机或模块热重载后上报可能晚于首屏到达，请稍候刷新；若持续为空，请在 LSPosed 中确认已勾选「电量与性能」。",
                    level = WarningLevel.Notice
                )
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                    onClick = onRefresh,
                    showIndication = true,
                    pressFeedbackType = PressFeedbackType.Sink
                ) {
                    BasicComponent(
                        title = if (isRefreshing) "正在读取云端名单…" else "点击重新读取",
                        summary = "数据来自 PowerKeeper 本地云端配置，不发起网络请求"
                    )
                }
                SmallTitle(text = "云名单拦截控制")
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp)
                ) {
                    SwitchPreference(
                        title = "启用官方云免冻",
                        summary = if (blockCloudDoze) {
                            "已屏蔽 dozeWhiteListApps 读取与更新，由本地策略接管"
                        } else {
                            "允许系统使用官方云端 Doze 免休眠名单"
                        },
                        checked = !blockCloudDoze,
                        onCheckedChange = onUpdateCloudDozeEnabled
                    )
                    SwitchPreference(
                        title = "启用官方云墓碑白",
                        summary = if (blockCloudFrozen) {
                            "已屏蔽 FrozenNewWhiteList 注入与更新，由本地策略接管（关闭后 GMS 更易被原生冻结，依赖 FCM 推送时建议配合专门模块或将 GMS 加入免冻白名单）"
                        } else {
                            "允许系统按官方云端名单免冻后台应用；本地「强制冻结」仍优先"
                        },
                        checked = !blockCloudFrozen,
                        onCheckedChange = onUpdateCloudFrozenEnabled
                    )
                    BasicComponent(
                        title = "云启动放行（launchRestrict · 只读）",
                        summary = "含输入法、相册、媒体提供器等系统关键组件，不支持整表屏蔽"
                    )
                }
            }
            return@PolicySubPageScaffold
        }

        // 1. 顶部说明与搜索
        item(key = "cloud_header") {
            WarningCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 8.dp),
                message = "以下三条名单由 PowerKeeper 从系统云端配置库读取（只读）；点击已安装应用可进入应用配置页调整本地策略。",
                level = WarningLevel.Notice
            )
            MiuixCapsuleSearchBar(
                query = searchQuery,
                onQueryChange = onSearchQueryChange,
                placeholder = "搜索应用名称或包名..."
            )
            Spacer(Modifier.height(12.dp))
        }

        // 2. 当前名单摘要、总开关与未安装切换
        item(key = "cloud_tab_meta") {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 8.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = currentTab.displayKey,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        when (currentTab) {
                            CloudWhitelistTab.DOZE -> StatusTagMiuix(
                                label = if (blockCloudDoze) "已屏蔽" else "已启用",
                                backgroundColor = if (blockCloudDoze) {
                                    blockedBg
                                } else {
                                    colorScheme.primary.copy(alpha = 0.14f)
                                },
                                contentColor = if (blockCloudDoze) blockedFg else colorScheme.primary,
                                fontSize = 10.sp
                            )

                            CloudWhitelistTab.FROZEN -> StatusTagMiuix(
                                label = if (blockCloudFrozen) "已屏蔽" else "已启用",
                                backgroundColor = if (blockCloudFrozen) {
                                    blockedBg
                                } else {
                                    colorScheme.primary.copy(alpha = 0.14f)
                                },
                                contentColor = if (blockCloudFrozen) blockedFg else colorScheme.primary,
                                fontSize = 10.sp
                            )

                            CloudWhitelistTab.LAUNCH -> StatusTagMiuix(
                                label = "只读",
                                backgroundColor = Color.Transparent,
                                contentColor = colorScheme.onSurfaceVariantSummary,
                                borderColor = colorScheme.outline,
                                fontSize = 10.sp
                            )
                        }
                        StatusTagMiuix(
                            label = "已装 ${uiState.installedPkgCount} / 共 ${uiState.tabPackageCount}",
                            backgroundColor = colorScheme.secondaryContainerVariant,
                            contentColor = colorScheme.onSecondaryContainerVariant,
                            fontSize = 13.sp
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = currentTab.description,
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp,
                        color = colorScheme.onSurfaceVariantSummary
                    )
                }
                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                when (currentTab) {
                    CloudWhitelistTab.DOZE -> SwitchPreference(
                        title = "启用官方云免冻",
                        summary = if (blockCloudDoze) {
                            "已屏蔽官方 Doze 云白名单读取与新下发，由本地省电与 Doze 策略接管"
                        } else {
                            "允许 PowerKeeper 按官方云端名单豁免 Doze 深度休眠"
                        },
                        checked = !blockCloudDoze,
                        onCheckedChange = onUpdateCloudDozeEnabled
                    )

                    CloudWhitelistTab.FROZEN -> SwitchPreference(
                        title = "启用官方云墓碑白",
                        summary = if (blockCloudFrozen) {
                            "已屏蔽官方云墓碑白名单注入与新下发，由本地免冻白名单与冻结策略接管（关闭后 GMS 更易被原生冻结，依赖 FCM 推送时建议配合专门模块或将 GMS 加入免冻白名单）"
                        } else {
                            "允许系统按官方云端名单免冻后台应用；本地「强制冻结」仍优先"
                        },
                        checked = !blockCloudFrozen,
                        onCheckedChange = onUpdateCloudFrozenEnabled
                    )

                    CloudWhitelistTab.LAUNCH -> BasicComponent(
                        title = "该名单仅支持查看",
                        summary = "含输入法、相册、媒体提供器等系统关键组件，整表屏蔽易引发异常；点击下方已安装应用可单独调整策略"
                    )
                }
            }

            if (uiState.uninstalledCount > 0) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PickerChip(
                        text = "显示未安装包名 (${uiState.uninstalledBadgeCount})",
                        selected = showUninstalled,
                        onClick = onToggleShowUninstalled
                    )
                }
            }
        }

        // 3. 本机已安装应用（可点进单应用配置页）
        item(key = "cloud_installed_title") {
            SmallTitle(text = "本机已安装 (${installedMatches.size})")
        }
        if (!listReady || uiState.isComputing) {
            item(key = "cloud_loading", contentType = "loading") {
                ListLoadingIndicator(
                    label = if (uiState.isComputing) "正在整理云白名单…" else null,
                )
            }
        } else if (installedMatches.isEmpty()) {
            item(key = "cloud_installed_empty") {
                val canRevealUninstalled = !showUninstalled && uiState.uninstalledBadgeCount > 0
                val canResetSearch = searchQuery.isNotBlank()
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 10.dp),
                    onClick = {
                        when {
                            canRevealUninstalled -> onRevealUninstalled()
                            canResetSearch -> onSearchQueryChange("")
                        }
                    },
                    showIndication = canRevealUninstalled || canResetSearch,
                    pressFeedbackType = if (canRevealUninstalled || canResetSearch) {
                        PressFeedbackType.Sink
                    } else {
                        PressFeedbackType.None
                    }
                ) {
                    BasicComponent(
                        title = when {
                            canRevealUninstalled -> "已安装应用中无匹配项"
                            canResetSearch -> "没有匹配的应用或包名"
                            uiState.tabPackageCount == 0 -> "该云端名单为空"
                            else -> "本机未安装该名单中的任何应用"
                        },
                        summary = when {
                            canRevealUninstalled -> "另有 ${uiState.uninstalledBadgeCount} 个未安装的云端包名匹配，点击展开查看"
                            canResetSearch -> "点击清空搜索词"
                            uiState.tabPackageCount == 0 -> "PowerKeeper 返回的该项配置当前不包含包名"
                            else -> "可在上方开启「显示未安装包名」查看完整名单"
                        }
                    )
                }
            }
        } else {
            items(
                items = installedMatches,
                key = { "cloud:${currentTab.name}:${it.packageName}:${it.uid}" },
                contentType = { if (it.hasAnyConfig) "cloud_installed_configured" else "cloud_installed_plain" },
            ) { app ->
                CloudInstalledRowCard(
                    app = app,
                    nextIconPainter = nextIconPainter,
                    alphaProvider = { listAlpha.value },
                    onClick = { onOpenAppProfile(app) },
                )
            }
        }

        // 4. 未安装包的原始云端包名（可选展开）
        if (listReady && !uiState.isComputing && showUninstalled && uninstalledMatches.isNotEmpty()) {
            item(key = "cloud_uninstalled_title") {
                SmallTitle(text = "未安装 (${uninstalledMatches.size})")
            }
            items(
                items = uninstalledMatches,
                key = { "cloud_raw:${currentTab.name}:$it" },
                contentType = { "cloud_uninstalled_card" },
            ) { pkg ->
                CloudUninstalledRowCard(pkg = pkg)
            }
        }
    }
}

@Composable
private fun CloudInstalledRowCard(
    app: InstalledAppUiModel,
    nextIconPainter: Painter,
    alphaProvider: () -> Float,
    onClick: () -> Unit,
) {
    PolicyAppRowCard(
        app = app,
        subtitle = if (app.isDualApp) "${app.packageName} · UID ${app.uid}" else app.packageName,
        onClick = onClick,
        modifier = Modifier.graphicsLayer { alpha = alphaProvider() },
        trailing = {
            if (app.hasAnyConfig) {
                StatusTagMiuix(
                    label = "已配置",
                    backgroundColor = colorScheme.primary,
                    contentColor = colorScheme.onPrimary,
                    fontSize = 9.sp
                )
                Spacer(Modifier.width(8.dp))
            }
            Icon(
                painter = nextIconPainter,
                contentDescription = null,
                tint = colorScheme.onSurfaceVariantActions,
                modifier = Modifier
                    .padding(end = 6.dp)
                    .size(16.dp)
            )
        }
    )
}

@Composable
private fun CloudUninstalledRowCard(pkg: String) {
    FlatSquircleRowCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(bottom = 8.dp),
        insideMargin = UninstalledRowInsideMargin,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = pkg,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            StatusTagMiuix(
                label = "未安装",
                backgroundColor = Color.Transparent,
                contentColor = colorScheme.onSurfaceVariantSummary,
                borderColor = colorScheme.outline,
                fontSize = 9.sp
            )
        }
    }
}
