package io.github.univers629.millet.ui.screen
import io.github.univers629.millet.ui.util.GlassOverlayListPopup
import io.github.univers629.millet.ui.util.MilletTopAppBar
import io.github.univers629.millet.ui.util.BarIconButton

import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import io.github.univers629.millet.BuildConfig
import io.github.univers629.millet.R
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.univers629.millet.core.ConflictReport
import io.github.univers629.millet.core.RootHelper
import io.github.univers629.millet.core.SoftRebootHelper
import io.github.univers629.millet.core.VersionGate
import io.github.univers629.millet.core.XposedPrefsBridge
import io.github.univers629.millet.ipc.PowerKeeperBinderClient
import io.github.univers629.millet.ui.component.DropdownItem
import io.github.univers629.millet.ui.component.HookCheckSheetMiuix
import io.github.univers629.millet.ui.component.HookDiagnosticLevel
import io.github.univers629.millet.ui.component.ListPopupDefaults
import io.github.univers629.millet.ui.component.StatusTagMiuix
import io.github.univers629.millet.ui.component.WarningCard
import io.github.univers629.millet.ui.component.WarningLevel
import io.github.univers629.millet.ui.component.generateHookDiagnostics
import io.github.univers629.millet.ui.di.appUiContainer
import io.github.univers629.millet.ui.model.AppIconSource
import io.github.univers629.millet.ui.theme.LocalEnableBlur
import io.github.univers629.millet.ui.vm.HomeViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.univers629.millet.ui.theme.isInDarkTheme
import io.github.univers629.millet.ui.util.BlurredBar
import io.github.univers629.millet.ui.util.rememberBlurBackdrop
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import io.github.univers629.millet.ui.util.ListPopupColumn
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.PopupPositionProvider
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.icon.MiuixIcons
import io.github.univers629.millet.ui.component.XMilletIcons
import top.yukonga.miuix.kmp.icon.symbol.Filter
import top.yukonga.miuix.kmp.icon.symbol.Info
import top.yukonga.miuix.kmp.icon.symbol.MoreCircle
import top.yukonga.miuix.kmp.icon.symbol.MyDevice
import top.yukonga.miuix.kmp.icon.symbol.Next
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.theme.MiuixTheme.isDynamicColor
import top.yukonga.miuix.kmp.utils.PressFeedbackType
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

/** 「电量与性能」宿主包名，与模块作用域 `com.miui.powerkeeper` 保持一致。 */
private const val POWER_KEEPER_PACKAGE = "com.miui.powerkeeper"

@Immutable
data class RunningProcessUiModel(
    val appName: String,
    val packageName: String,
    val uid: Int,
    val pids: List<Int>,
    val isFrozen: Boolean,
    val freezerTypes: Set<RootHelper.FreezerType> = emptySet(),
    val processCount: Int = 1,
    val frozenCount: Int = 0,
    val unknownCount: Int = 0,
    val memSizeKb: Long = 0L,
    val formattedMemSize: String = "",
    val isSystem: Boolean = false,
    val isDualApp: Boolean = false,
    val iconSource: AppIconSource? = null,
)

/**
 * 主页入口：连接 [HomeViewModel] 与纯展示 [HomeScreenMiuix]。
 */
@Composable
fun HomeRoute(
    bottomInnerPadding: Dp,
    onNavigateToTab: (io.github.univers629.millet.ui.component.BottomBarDestination) -> Unit,
    onNavigateToProcessList: (filterIndex: Int) -> Unit,
    onOpenAbout: () -> Unit,
    onOpenAppProfile: (packageName: String, uid: Int) -> Unit,
    onOpenApps: () -> Unit = {},
    /** 系统服务是否已激活；未激活时主页只留状态卡与提示卡，隐藏依赖冻结数据的统计看板。 */
    isActivated: Boolean = true,
) {
    val context = LocalContext.current
    val runtimeRepo = remember(context) { context.appUiContainer.runtimeAndAppsRepository }
    val vm: HomeViewModel = viewModel { HomeViewModel(runtimeRepo) }
    val uiState by vm.uiState.collectAsStateWithLifecycle()
    val repairScope = rememberCoroutineScope()
    var repairing by remember { mutableStateOf(false) }
    var pkProbeGeneration by remember { mutableStateOf(0) }

    // 仅在用户点击提示卡时请求 system_server 重新启用并拉起电量与性能，不在进入主页时静默修改系统包状态。
    val ensurePowerKeeper: () -> Unit = remember(context, vm) {
        {
            if (!repairing) {
                repairing = true
                repairScope.launch {
                    try {
                        val bits = vm.ensurePowerKeeper()
                        val message = when {
                            bits == null -> "未连接到 XMillet 系统服务，请检查 LSPosed 作用域"
                            bits == 0 -> "启用或拉起电量与性能失败，请检查系统日志"
                            bits and io.github.univers629.millet.ipc.MilletIpcContract.ENSURE_PK_BIT_CONNECTED != 0 ->
                                "电量与性能已连接"
                            bits and io.github.univers629.millet.ipc.MilletIpcContract.ENSURE_PK_BIT_ENABLED != 0 ->
                                "已重新启用并请求拉起电量与性能"
                            else -> "已请求拉起电量与性能，等待双向握手"
                        }
                        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                        pkProbeGeneration++
                        kotlinx.coroutines.delay(1_500L)
                        vm.refresh()
                        pkProbeGeneration++
                    } finally {
                        repairing = false
                    }
                }
            }
        }
    }

    HomeScreenMiuix(
        runtimeStatus = uiState.runtimeStatus,
        runtimeChecked = uiState.runtimeChecked,
        isPowerKeeperSettling = uiState.isPowerKeeperSettling,
        configuredRuleCount = uiState.configuredRuleCount,
        runningProcesses = uiState.runningProcesses,
        kernelReport = uiState.kernelReport,
        conflictReport = uiState.conflictReport,
        isKernelProbing = uiState.isKernelProbing,
        bottomInnerPadding = bottomInnerPadding,
        onRefresh = {
            pkProbeGeneration++
            vm.refresh()
        },
        onProbeDiagnostics = { force ->
            vm.probeDiagnostics(force = force)
        },
        onThawAll = vm::thawAll,
        onEnsurePowerKeeper = ensurePowerKeeper,
        pkProbeGeneration = pkProbeGeneration,
        onNavigateToTab = onNavigateToTab,
        onNavigateToProcessList = onNavigateToProcessList,
        onOpenApps = onOpenApps,
        onOpenAbout = onOpenAbout,
        onOpenAppProfile = onOpenAppProfile,
        snapshotUnavailable = uiState.snapshotUnavailable,
        isActivated = isActivated,
    )
}

@Composable
fun HomeScreenMiuix(
    runtimeStatus: PowerKeeperBinderClient.RuntimeStatusSnapshot,
    configuredRuleCount: Int,
    runningProcesses: List<RunningProcessUiModel>,
    bottomInnerPadding: Dp,
    onRefresh: () -> Unit,
    runtimeChecked: Boolean = true,
    isPowerKeeperSettling: Boolean = false,
    kernelReport: PowerKeeperBinderClient.KernelFreezerReport? = null,
    conflictReport: ConflictReport = ConflictReport.EMPTY,
    isKernelProbing: Boolean = false,
    onProbeDiagnostics: (force: Boolean) -> Unit = {},
    onThawAll: () -> Unit = {},
    /** 启用并拉起「电量与性能」；仅在电量侧未连接时由提示卡点击触发。 */
    onEnsurePowerKeeper: () -> Unit = {},
    /** 刷新电量与性能组件启用态探针的版本号。 */
    pkProbeGeneration: Int = 0,
    onNavigateToTab: (io.github.univers629.millet.ui.component.BottomBarDestination) -> Unit,
    onNavigateToProcessList: (filterIndex: Int) -> Unit = {
        onNavigateToTab(io.github.univers629.millet.ui.component.BottomBarDestination.Processes)
    },
    onOpenAbout: () -> Unit = {},
    onOpenAppProfile: (packageName: String, uid: Int) -> Unit = { _, _ -> },
    onOpenApps: () -> Unit = {},
    snapshotUnavailable: Boolean = false,
    /** 系统服务是否已激活；未激活时不展示依赖冻结统计的「当前已冻结 / 已配置策略」看板。 */
    isActivated: Boolean = true,
) {
    val scrollBehavior = MiuixScrollBehavior()
    val pageListState = rememberLazyListState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val enableBlur = LocalEnableBlur.current
    val backdrop = rememberBlurBackdrop(enableBlur)
    val blurActive = backdrop != null
    val barColor = if (blurActive) Color.Transparent else colorScheme.surface

    var showTopPopup by remember { mutableStateOf(false) }
    var showHookCheckDialog by remember { mutableStateOf(false) }
    val frameworkState by XposedPrefsBridge.frameworkState.collectAsState()

    // 应用全部已采集进程确认冻结时计入；主应用与双开分别统计，记账不替代快照。
    val frozenApps = remember(runningProcesses) {
        runningProcesses.filter { it.isFrozen }
    }
    val frozenAppCount = remember(frozenApps) {
        frozenApps.map { "${it.packageName}:${it.uid}" }.distinct().size
    }

    val effectiveKernelReport = if (runtimeStatus.binderAlive) kernelReport else null
    val homeStatus = remember(
        runtimeStatus,
        runtimeChecked,
        isPowerKeeperSettling,
        effectiveKernelReport,
        conflictReport,
        frameworkState,
    ) {
        resolveHomeStatusPresentation(
            runtimeStatus = runtimeStatus,
            kernelReport = effectiveKernelReport,
            conflictReport = conflictReport,
            frameworkState = frameworkState,
            runtimeChecked = runtimeChecked,
            powerKeeperSettling = isPowerKeeperSettling,
        )
    }

    Scaffold(
        topBar = {
            BlurredBar(backdrop, blurActive) {
                MilletTopAppBar(
                    color = barColor,
                    title = "XMillet",
                    actions = {
                        BarIconButton(
                            icon = XMilletIcons.Snowflake,
                            contentDescription = "运行环境与服务检测",
                            tint = when (homeStatus.level) {
                                HomeStatusLevel.WORKING -> colorScheme.primary
                                HomeStatusLevel.PARTIAL -> Color(0xFFFF9500)
                                HomeStatusLevel.INACTIVE -> Color(0xFFFF3B30)
                            },
                            onClick = {
                                onProbeDiagnostics(false)
                                showHookCheckDialog = true
                            },
                        )
                        BarIconButton(
                            icon = MiuixIcons.Symbol.MoreCircle,
                            contentDescription = "更多操作",
                            onClick = { showTopPopup = true },
                            holdDownState = showTopPopup,
                        )
                        GlassOverlayListPopup(
                            show = showTopPopup,
                            popupPositionProvider = ListPopupDefaults.MenuPositionProvider,
                            alignment = PopupPositionProvider.Align.TopEnd,
                            onDismissRequest = { showTopPopup = false },
                            content = {
                                val menuItems = listOf("软重启", "刷新状态")
                                ListPopupColumn {
                                    menuItems.forEachIndexed { idx, text ->
                                        DropdownItem(
                                            text = text,
                                            optionSize = menuItems.size,
                                            index = idx,
                                            onSelectedIndexChange = {
                                                showTopPopup = false
                                                when (idx) {
                                                    0 -> {
                                                        scope.launch {
                                                            val granted = RootHelper.isRootGranted ||
                                                                RootHelper.requestRoot(20_000L)
                                                            val started = granted && SoftRebootHelper.softReboot()
                                                            withContext(Dispatchers.Main) {
                                                                Toast.makeText(
                                                                    context,
                                                                    if (started) "正在软重启，系统服务将重新拉起"
                                                                    else "软重启需要先授予 Root 权限",
                                                                    Toast.LENGTH_SHORT
                                                                ).show()
                                                            }
                                                        }
                                                    }
                                                    1 -> onRefresh()
                                                }
                                            }
                                        )
                                    }
                                }
                            }
                        )
                    },
                    scrollBehavior = scrollBehavior,
                    contentScrolledSignal = { pageListState.canScrollBackward },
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
                    .nestedScroll(scrollBehavior.nestedScrollConnection)
                    .padding(horizontal = 12.dp),
                contentPadding = innerPadding,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                overscrollEffect = null,
            ) {
                item {
                    Spacer(Modifier.height(0.dp))
                }

                // 1. 顶部状态卡片（对齐 KernelSU HomeMiuix 绿/黄/红三态卡片）
                item {
                    StatusCardMiuix(
                        status = homeStatus,
                        onClick = {
                            if (homeStatus.level == HomeStatusLevel.WORKING) {
                                onRefresh()
                            } else {
                                onProbeDiagnostics(false)
                                onRefresh()
                                showHookCheckDialog = true
                            }
                        }
                    )
                }

                // 2. 统计看板卡片组
                if (snapshotUnavailable) {
                    item {
                        WarningCard(
                            message = "进程快照不可用，保留上次结果；冻结统计暂不代表当前状态。",
                            level = WarningLevel.Notice,
                            onClick = onRefresh
                        )
                    }
                }
                if (isActivated) {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            DataSummaryCard(
                                title = if (snapshotUnavailable) "上次已冻结" else "当前已冻结",
                                count = frozenAppCount,
                                unit = "应用",
                                modifier = Modifier.weight(1f),
                                onClick = { onNavigateToProcessList(1) }
                            )
                            DataSummaryCard(
                                title = "已配置策略",
                                count = configuredRuleCount,
                                unit = "应用",
                                modifier = Modifier.weight(1f),
                                onClick = onOpenApps
                            )
                        }
                    }
                }

                // 2. 首轮检测与 PowerKeeper 握手宽限结束后，若仍未连接，按成因区分：缺失作用域 / 包被禁用 / 仅未运行
                if (runtimeChecked && !isPowerKeeperSettling && runtimeStatus.binderAlive && !runtimeStatus.powerKeeperConnected) {
                    item {
                        val missingPkScope = frameworkState.isServiceConnected && !frameworkState.hasPowerKeeperScope
                        val pkDisabled = remember(runtimeStatus.powerKeeperConnected, pkProbeGeneration) {
                            runCatching {
                                context.packageManager.getApplicationEnabledSetting(POWER_KEEPER_PACKAGE)
                            }.getOrNull()?.let { state ->
                                state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
                                    state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER ||
                                    state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED
                            } ?: false
                        }
                        WarningCard(
                            message = when {
                                missingPkScope ->
                                    "LSPosed 作用域尚未勾选「电量与性能 (com.miui.powerkeeper)」。点按此处请求授权作用域。"
                                pkDisabled ->
                                    "「电量与性能 (PowerKeeper)」已被禁用，模块无法注入电量侧 Hook。点按此处由系统服务重新启用并拉起。"
                                else ->
                                    "「电量与性能 (PowerKeeper)」尚未连接到系统服务。点按此处尝试拉起；也可重启电量与性能进程或亮灭屏一次等待双向握手。"
                            },
                            level = if (missingPkScope || pkDisabled) WarningLevel.Error else WarningLevel.Notice,
                            onClick = {
                                if (missingPkScope) {
                                    XposedPrefsBridge.requestMissingScopes { _, message ->
                                        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                                        onRefresh()
                                    }
                                } else {
                                    onEnsurePowerKeeper()
                                }
                            }
                        )
                    }
                } else if (runtimeChecked && !runtimeStatus.binderAlive) {
                    item {
                        WarningCard(
                            message = "XMillet 系统服务未连接。请确认已在 LSPosed 中勾选启用 XMillet（作用域：系统框架 + 电量与性能）并重启系统。",
                            level = WarningLevel.Error,
                            onClick = onRefresh
                        )
                    }
                }

                // 3. 系统基本信息卡片（复刻 KernelSU InfoCard 样式，带左侧 24.dp 图标）
                item {
                    SystemInfoCard(
                        runtimeStatus = runtimeStatus,
                        runtimeChecked = runtimeChecked,
                    )
                }

                // 4. 核心服务状态独立卡片（复刻 KernelSU SELinux/Seccomp 独立安全卡片规范，带左侧 24.dp 图标）
                item {
                    CoreServicesStatusCard(
                        runtimeStatus = runtimeStatus,
                        runtimeChecked = runtimeChecked,
                        isPowerKeeperSettling = isPowerKeeperSettling,
                    )
                }

                // 5. 关于 XMillet 卡片（与设置页底部关于卡片完全对齐）
                item {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        ArrowPreference(
                            startAction = {
                                Icon(
                                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Info),
                                    contentDescription = null,
                                    modifier = Modifier
                                        .padding(end = 8.dp)
                                        .size(24.dp),
                                    tint = colorScheme.onBackground
                                )
                            },
                            title = "关于 XMillet",
                            summary = "${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE})",
                            onClick = onOpenAbout
                        )
                    }
                }

                item {
                    Spacer(Modifier.height(bottomInnerPadding))
                }
            }

            val sheetKernelReport = effectiveKernelReport ?: PowerKeeperBinderClient.KernelFreezerReport()
            HookCheckSheetMiuix(
                show = showHookCheckDialog,
                runtimeStatus = runtimeStatus,
                kernelFreezer = sheetKernelReport.mode,
                kernelEvidenceConfirmed = sheetKernelReport.confirmed,
                kernelEvidenceSource = sheetKernelReport.evidence,
                milletBackendState = sheetKernelReport.backend,
                milletBackendDetail = sheetKernelReport.backendDetail,
                conflictReport = conflictReport,
                isExternalProbing = isKernelProbing,
                frameworkState = frameworkState,
                onRequestScope = {
                    XposedPrefsBridge.requestMissingScopes { _, message ->
                        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                        onRefresh()
                    }
                },
                onHotReloadStale = {
                    XposedPrefsBridge.hotReloadStaleTargets { _, _, summary ->
                        Toast.makeText(context, summary, Toast.LENGTH_SHORT).show()
                        onRefresh()
                    }
                },
                onRefresh = {
                    onProbeDiagnostics(true)
                    onRefresh()
                },
                onDismiss = { showHookCheckDialog = false }
            )
        }
    }
}

internal enum class HomeStatusLevel {
    WORKING,
    PARTIAL,
    INACTIVE,
}

internal data class HomeStatusPresentation(
    val level: HomeStatusLevel,
    val title: String,
    val modeLabel: String,
    val badgeLabel: String,
    val showVersionSubtitle: Boolean,
)

/**
 * 依据运行时快照、内核/后端探针与 LibXposed 框架状态计算主页顶部状态卡的绿/黄/红三态模型，
 * 与「运行环境与服务检测」复用同一套 [generateHookDiagnostics] 判定源：
 * - 红色（[HomeStatusLevel.INACTIVE]）：Binder 离线、双端均未就绪，或存在任意 FAILED 诊断项
 *   （如官方 Millet 后端未启用 / Monitors 未完整注册 / 框架缺少远程配置能力）；
 * - 黄色（[HomeStatusLevel.PARTIAL]）：单端降级，或存在任意 WARNING 诊断项
 *   （如 Hook 安装报错、账本/官方注册链路未齐、Aurogon/Doze 待捕获、作用域缺失、待热重载、内核冻结证据未确认）；
 * - 绿色（[HomeStatusLevel.WORKING]）：双端就绪且所有已探测诊断项均为 PASSED。
 */
internal fun resolveHomeStatusPresentation(
    runtimeStatus: PowerKeeperBinderClient.RuntimeStatusSnapshot,
    kernelReport: PowerKeeperBinderClient.KernelFreezerReport? = null,
    conflictReport: ConflictReport = ConflictReport.EMPTY,
    frameworkState: XposedPrefsBridge.XposedFrameworkState = XposedPrefsBridge.XposedFrameworkState(),
    romRecognized: Boolean = VersionGate.romTier != null,
    runtimeChecked: Boolean = true,
    powerKeeperSettling: Boolean = false,
): HomeStatusPresentation {
    // 首次异步运行态探测返回前默认呈现正常状态卡片，避免冷启动首帧闪现红卡与布局跳变；
    // 探测到离线、单端降级、告警或异常后再按诊断结果切换状态。
    if (!runtimeChecked && !runtimeStatus.binderAlive) {
        return HomeStatusPresentation(
            level = HomeStatusLevel.WORKING,
            title = "工作中",
            modeLabel = "Greeze • PowerKeeper",
            badgeLabel = "已就绪",
            showVersionSubtitle = true,
        )
    }

    val installedHooks = runtimeStatus.installedHooks
    val greezeReady = runtimeStatus.binderAlive && runtimeStatus.greezeReady
    val pkConnected = runtimeStatus.binderAlive && runtimeStatus.powerKeeperConnected
    if (!runtimeStatus.binderAlive || (!greezeReady && !pkConnected)) {
        return HomeStatusPresentation(
            level = HomeStatusLevel.INACTIVE,
            title = "未激活",
            modeLabel = "服务未连接",
            badgeLabel = "未就绪",
            showVersionSubtitle = false,
        )
    }

    val rawDiagnostics = generateHookDiagnostics(
        runtimeStatus = runtimeStatus,
        kernelFreezer = kernelReport?.mode ?: RootHelper.KernelFreezer.UNKNOWN,
        frameworkState = frameworkState,
        kernelEvidenceConfirmed = kernelReport?.confirmed == true,
        kernelEvidenceSource = kernelReport?.evidence ?: "UNCONFIRMED",
        milletBackendState = kernelReport?.backend ?: "UNCONFIRMED",
        milletBackendDetail = kernelReport?.backendDetail.orEmpty(),
        conflictReport = conflictReport,
    )
    val suppressTransientPkWarning = powerKeeperSettling && greezeReady && !pkConnected
    val effectiveDiagnostics = rawDiagnostics.mapNotNull { entry ->
        when {
            kernelReport == null && (entry.id == "millet_backend" || entry.id == "kernel_freezer") -> null
            suppressTransientPkWarning &&
                entry.level == HookDiagnosticLevel.WARNING &&
                (entry.id == "powerkeeper" || (entry.id == "hook_coverage" && runtimeStatus.hookCoverage.failedIds.isEmpty())) -> null
            entry.id == "run_env" && romRecognized && entry.level == HookDiagnosticLevel.WARNING ->
                entry.copy(level = HookDiagnosticLevel.PASSED)
            entry.id == "run_env" && !romRecognized && entry.level == HookDiagnosticLevel.PASSED ->
                entry.copy(level = HookDiagnosticLevel.WARNING)
            else -> entry
        }
    }

    val failedEntries = effectiveDiagnostics.filter { it.level == HookDiagnosticLevel.FAILED }
    if (failedEntries.isNotEmpty()) {
        val primaryFailure = failedEntries.first()
        val modeLabel = when {
            primaryFailure.id == "conflict_env" ->
                "检测到冲突模块或属性 · 点击查看检测"
            primaryFailure.id == "millet_backend" && kernelReport?.backend == "DISABLED" ->
                "Millet 后端未启用 · 点击查看检测"
            primaryFailure.id == "millet_backend" && kernelReport?.backend == "MONITORS_UNREADY" ->
                "Millet Monitors 未注册 · 点击查看检测"
            primaryFailure.id == "libxposed_service" ->
                "框架缺少远程配置能力 · 点击查看检测"
            else -> "${primaryFailure.title}异常 · 点击查看检测"
        }
        return HomeStatusPresentation(
            level = HomeStatusLevel.INACTIVE,
            title = "运行异常",
            modeLabel = modeLabel,
            badgeLabel = "${failedEntries.size} 项异常",
            showVersionSubtitle = true,
        )
    }

    val warningEntries = effectiveDiagnostics.filter { it.level == HookDiagnosticLevel.WARNING }
    if (warningEntries.isNotEmpty()) {
        val failedHookCount = runtimeStatus.hookCoverage.failedIds.size
        val modeLabel = when {
            greezeReady && !pkConnected -> "Greeze 已就绪 • PowerKeeper 未连接"
            pkConnected && !greezeReady -> "PowerKeeper 已连接 • Greeze 待就绪"
            failedHookCount > 0 -> "$failedHookCount 个点位安装失败 · 点击查看检测"
            warningEntries.any { it.id == "conflict_env" } ->
                "检测到潜在冲突模块 · 点击查看检测"
            frameworkState.isServiceConnected && frameworkState.missingScopes.isNotEmpty() ->
                "LSPosed 作用域缺失 ${frameworkState.missingScopes.size} 项 · 点击查看检测"
            frameworkState.isServiceConnected && frameworkState.staleTargets.isNotEmpty() ->
                "${frameworkState.staleTargets.size} 个进程待热重载 · 点击查看检测"
            !runtimeStatus.aurogonReady || !runtimeStatus.dozeReady ->
                "部分系统服务待捕获 · 点击查看检测"
            warningEntries.any { it.id in setOf("system_server", "powerkeeper", "greeze_service", "hook_coverage") } ->
                "官方策略链路待确认 · 点击查看检测"
            warningEntries.any { it.id == "millet_backend" } ->
                "Millet 后端状态待确认 · 点击查看检测"
            warningEntries.any { it.id == "kernel_freezer" } ->
                "内核冻结证据待确认 · 点击查看检测"
            warningEntries.any { it.id == "run_env" } ->
                "系统版本未识别 · 点击查看检测"
            else -> "${warningEntries.size} 项检测待确认 · 点击查看检测"
        }
        return HomeStatusPresentation(
            level = HomeStatusLevel.PARTIAL,
            title = "部分工作",
            modeLabel = modeLabel,
            badgeLabel = "${warningEntries.size} 项告警",
            showVersionSubtitle = true,
        )
    }

    return HomeStatusPresentation(
        level = HomeStatusLevel.WORKING,
        title = "工作中",
        modeLabel = "Greeze • PowerKeeper",
        badgeLabel = if (installedHooks > 0) "$installedHooks Hooks" else "已就绪",
        showVersionSubtitle = true,
    )
}

@Composable
private fun StatusCardMiuix(
    status: HomeStatusPresentation,
    onClick: () -> Unit,
) {
    val isDark = isInDarkTheme()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.defaultColors(
                color = when (status.level) {
                    HomeStatusLevel.WORKING -> when {
                        isDynamicColor -> colorScheme.secondaryContainer
                        isDark -> Color(0xFF1A3825)
                        else -> Color(0xFFDFFAE4)
                    }
                    HomeStatusLevel.PARTIAL -> if (isDark) Color(0xFF3E2F1B) else Color(0xFFFFF0DB)
                    HomeStatusLevel.INACTIVE -> when {
                        isDynamicColor -> colorScheme.errorContainer
                        isDark -> Color(0xFF310808)
                        else -> Color(0xFFF8E2E2)
                    }
                }
            ),
            onClick = onClick,
            showIndication = true,
            pressFeedbackType = PressFeedbackType.Tilt
        ) {
            Box {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        // 还原原项目：右下角超出卡片裁切的 110dp 大号状态图标
                        .offset(27.dp, 31.dp),
                    contentAlignment = Alignment.BottomEnd
                ) {
                    Icon(
                        modifier = Modifier.size(110.dp),
                        imageVector = if (status.level == HomeStatusLevel.WORKING) {
                            XMilletIcons.StatusOkOutline
                        } else {
                            XMilletIcons.StatusErrorOutline
                        },
                        tint = when (status.level) {
                            HomeStatusLevel.WORKING -> if (isDynamicColor) colorScheme.primary.copy(alpha = 0.8f) else Color(0xFF36D167)
                            HomeStatusLevel.PARTIAL -> Color(0xFFF5A623)
                            HomeStatusLevel.INACTIVE -> if (isDynamicColor) colorScheme.error.copy(alpha = 0.85f) else Color(0xFFF72727)
                        },
                        contentDescription = null
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp, 12.dp),
                    contentAlignment = Alignment.BottomStart,
                ) {
                    Text(
                        text = status.modeLabel,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = when (status.level) {
                            HomeStatusLevel.WORKING -> when {
                                isDynamicColor -> colorScheme.onSecondaryContainer.copy(alpha = 0.85f)
                                isDark -> Color(0xFFB8E8C5)
                                else -> Color(0xFF164A29)
                            }
                            HomeStatusLevel.PARTIAL -> if (isDark) Color(0xFFFFD8A8) else Color(0xFF7A4A00)
                            HomeStatusLevel.INACTIVE -> when {
                                isDynamicColor -> colorScheme.onErrorContainer.copy(alpha = 0.85f)
                                isDark -> Color(0xFFFFB4AB)
                                else -> Color(0xFFBA1A1A)
                            }
                        }
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp, 14.dp),
                    contentAlignment = Alignment.TopStart,
                ) {
                    Column {
                        Text(
                            text = status.title,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = when (status.level) {
                                HomeStatusLevel.WORKING -> when {
                                    isDynamicColor -> colorScheme.onSecondaryContainer
                                    isDark -> Color.White
                                    else -> Color(0xFF164A29)
                                }
                                HomeStatusLevel.PARTIAL -> if (isDark) Color.White else Color(0xFF7A4A00)
                                HomeStatusLevel.INACTIVE -> when {
                                    isDynamicColor -> colorScheme.onErrorContainer
                                    isDark -> Color.White
                                    else -> Color(0xFFBA1A1A)
                                }
                            }
                        )
                        Spacer(Modifier.height(2.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = if (status.showVersionSubtitle) {
                                    "${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE})"
                                } else {
                                    "点击重新检测系统服务连接"
                                },
                                modifier = Modifier.weight(1f, fill = false),
                                fontSize = 12.sp,
                                color = when (status.level) {
                                    HomeStatusLevel.WORKING -> when {
                                        isDynamicColor -> colorScheme.onSecondaryContainer.copy(alpha = 0.85f)
                                        isDark -> Color(0xFFB8E8C5).copy(alpha = 0.85f)
                                        else -> Color(0xFF164A29).copy(alpha = 0.85f)
                                    }
                                    HomeStatusLevel.PARTIAL -> if (isDark) {
                                        Color(0xFFFFD8A8).copy(alpha = 0.85f)
                                    } else {
                                        Color(0xFF7A4A00).copy(alpha = 0.85f)
                                    }
                                    HomeStatusLevel.INACTIVE -> when {
                                        isDynamicColor -> colorScheme.onErrorContainer.copy(alpha = 0.85f)
                                        isDark -> Color(0xFFFFB4AB).copy(alpha = 0.85f)
                                        else -> Color(0xFFBA1A1A).copy(alpha = 0.85f)
                                    }
                                }
                            )
                            Spacer(Modifier.width(6.dp))
                            StatusTagMiuix(
                                label = status.badgeLabel,
                                contentColor = when (status.level) {
                                    HomeStatusLevel.WORKING -> when {
                                        isDynamicColor -> colorScheme.onTertiaryContainer
                                        isDark -> Color(0xFFB8E8C5)
                                        else -> Color(0xFF164A29)
                                    }
                                    HomeStatusLevel.PARTIAL -> if (isDark) Color(0xFFFFD8A8) else Color(0xFF7A4A00)
                                    HomeStatusLevel.INACTIVE -> when {
                                        isDynamicColor -> colorScheme.onErrorContainer
                                        isDark -> Color(0xFFFFDAD6)
                                        else -> Color(0xFFBA1A1A)
                                    }
                                },
                                backgroundColor = when (status.level) {
                                    HomeStatusLevel.WORKING -> when {
                                        isDynamicColor -> colorScheme.tertiaryContainer
                                        isDark -> Color(0xFF315D3E)
                                        else -> Color(0xFFB8E8C5)
                                    }
                                    HomeStatusLevel.PARTIAL -> if (isDark) Color(0xFF5C4321) else Color(0xFFFFDFA8)
                                    HomeStatusLevel.INACTIVE -> when {
                                        isDynamicColor -> colorScheme.errorContainer
                                        isDark -> Color(0xFF601410)
                                        else -> Color(0xFFFFDAD6)
                                    }
                                }
                            )
                        }
                        Spacer(Modifier.height(28.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun DataSummaryCard(
    title: String,
    count: Int,
    unit: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
        onClick = onClick,
        showIndication = true,
        pressFeedbackType = PressFeedbackType.Tilt
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = title,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = colorScheme.onSurfaceVariantSummary
                )
                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = count.toString(),
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        color = colorScheme.onSurface
                    )
                    Text(
                        text = unit,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(bottom = 3.dp)
                    )
                }
            }
            Icon(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(16.dp),
                painter = rememberSymbolPainter(MiuixIcons.Symbol.Next),
                contentDescription = null,
                tint = colorScheme.onSurfaceVariantActions
            )
        }
    }
}

@Composable
private fun InfoText(
    icon: VariableSymbol,
    title: String,
    content: String,
    bottomPadding: Dp = 24.dp,
    contentColor: Color = colorScheme.onSurfaceVariantSummary,
) {
    InfoTextRow(
        icon = {
            Icon(
                painter = rememberSymbolPainter(icon),
                contentDescription = title,
                modifier = Modifier
                    .padding(end = 12.dp)
                    .size(24.dp),
                tint = colorScheme.onSurface,
            )
        },
        title = title,
        content = content,
        bottomPadding = bottomPadding,
        contentColor = contentColor,
    )
}

@Composable
private fun InfoText(
    icon: ImageVector,
    title: String,
    content: String,
    bottomPadding: Dp = 24.dp,
    contentColor: Color = colorScheme.onSurfaceVariantSummary,
) {
    InfoTextRow(
        icon = {
            Icon(
                imageVector = icon,
                contentDescription = title,
                modifier = Modifier
                    .padding(end = 12.dp)
                    .size(24.dp),
                tint = colorScheme.onSurface,
            )
        },
        title = title,
        content = content,
        bottomPadding = bottomPadding,
        contentColor = contentColor,
    )
}

@Composable
private fun InfoTextRow(
    icon: @Composable () -> Unit,
    title: String,
    content: String,
    bottomPadding: Dp,
    contentColor: Color,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = bottomPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon()
        Column {
            Text(
                text = title,
                fontSize = MiuixTheme.textStyles.headline1.fontSize,
                fontWeight = FontWeight.Medium,
                color = colorScheme.onSurface,
            )
            Text(
                text = content,
                fontSize = MiuixTheme.textStyles.body2.fontSize,
                color = contentColor,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

@Composable
private fun SystemInfoCard(
    runtimeStatus: PowerKeeperBinderClient.RuntimeStatusSnapshot,
    runtimeChecked: Boolean = true,
) {
    val kernelVer = remember {
        runCatching { System.getProperty("os.version") ?: "unknown" }.getOrDefault("unknown")
    }
    val deviceDesc = remember {
        val marketName = VersionGate.getSystemProperty("ro.product.marketname").ifEmpty { null }
        val model = Build.MODEL ?: ""
        val manufacturer = Build.MANUFACTURER ?: ""
        val name = marketName ?: if (model.startsWith(manufacturer, ignoreCase = true)) model else "$manufacturer $model".trim()
        val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a"
        "$name ($abi)"
    }
    // 未连接时没有可信框架版本信息；首次运行态检测完成前先显示「检测中...」
    val xposedStatus = when {
        runtimeStatus.binderAlive -> "libxposed API ${runtimeStatus.frameworkApiVersion}"
        !runtimeChecked -> "检测中..."
        else -> "未连接"
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            InfoText(
                icon = ImageVector.vectorResource(R.drawable.ic_xposed),
                title = "Xposed API 版本",
                content = xposedStatus,
            )
            InfoText(
                icon = ImageVector.vectorResource(R.drawable.ic_linux),
                title = "内核版本",
                content = kernelVer,
            )
            InfoText(
                icon = MiuixIcons.Symbol.MyDevice,
                title = "设备型号",
                content = deviceDesc,
                bottomPadding = 0.dp,
            )
        }
    }
}

@Composable
private fun CoreServicesStatusCard(
    runtimeStatus: PowerKeeperBinderClient.RuntimeStatusSnapshot,
    runtimeChecked: Boolean = true,
    isPowerKeeperSettling: Boolean = false,
) {
    val greezeReady = runtimeStatus.greezeReady
    val aurogonReady = runtimeStatus.aurogonReady
    val pkConnected = runtimeStatus.powerKeeperConnected
    val pendingCheck = !runtimeChecked && !runtimeStatus.binderAlive

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            InfoText(
                icon = XMilletIcons.Snowflake,
                title = "GreezeManager",
                content = when {
                    greezeReady -> "已就绪"
                    pendingCheck -> "检测中..."
                    else -> "未就绪"
                },
            )
            InfoText(
                icon = MiuixIcons.Symbol.Filter,
                title = "Aurogon",
                content = when {
                    aurogonReady -> "已就绪"
                    pendingCheck -> "检测中..."
                    else -> "未就绪"
                },
            )
            InfoText(
                icon = XMilletIcons.ProcessBolt,
                title = "PowerKeeper",
                content = when {
                    pkConnected -> "已连接"
                    pendingCheck || isPowerKeeperSettling -> "检测中..."
                    else -> "未连接"
                },
                bottomPadding = 0.dp,
            )
        }
    }
}
