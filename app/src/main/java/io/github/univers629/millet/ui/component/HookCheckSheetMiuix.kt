package io.github.univers629.millet.ui.component
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import io.github.univers629.millet.ui.util.LazySheetMount
import io.github.univers629.millet.ui.util.PopupBackdropHolder
import io.github.univers629.millet.ui.util.SheetHeaderIconButton

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.univers629.millet.BuildConfig
import io.github.univers629.millet.core.ConflictReport
import io.github.univers629.millet.core.RomCapabilities
import io.github.univers629.millet.core.RootHelper
import io.github.univers629.millet.core.VersionGate
import io.github.univers629.millet.core.XposedPrefsBridge
import io.github.univers629.millet.ipc.PowerKeeperBinderClient
import io.github.univers629.millet.ui.theme.isInDarkTheme
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Close2
import top.yukonga.miuix.kmp.icon.symbol.Copy
import top.yukonga.miuix.kmp.icon.symbol.Error1
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.LocalDismissState
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme

private val DETAIL_LABEL_WIDTH = 62.dp
private val STREAM_CONTENT_INDENT = 26.dp
private val STREAM_EDGE_FADE_HEIGHT = 24.dp
private const val WORD_JOINER = "\u2060"
private val TABULAR_STYLE = TextStyle(fontFeatureSettings = "tnum")
private val WHITESPACE_REGEX = Regex("\\s+")

/** BottomSheet 弹出弹簧动画（SheetMotion.Glass response = 0.38s）落定缓冲时长。 */
internal const val SHEET_SETTLE_DELAY_MS = 340L

/** 面板已展开状态下点击「重新检测」时的最小进度反馈时长。 */
internal const val MANUAL_REFRESH_MIN_FEEDBACK_MS = 120L

/** 等待外部 IO 探针完成的最大超时，避免异常 IPC 阻塞检测结果呈现。 */
internal const val PROBE_WAIT_TIMEOUT_MS = 1_500L

/** 流式逐项输出的相邻条目节拍时长。 */
internal const val STREAM_REVEAL_INTERVAL_MS = 65L

/**
 * 顶部设备与宿主环境指纹的结构化展示模型，同时支持导出为纯文本行供复制报告使用。
 */
@Immutable
private data class EnvFingerprintInfo(
    val appVersion: String,
    val powerKeeperVersion: String,
    val deviceModel: String,
    val romIncremental: String,
    val romDescription: String,
    val kernelVersion: String,
) {
    fun toPlainLines(): List<String> = listOf(
        "XMillet $appVersion | $deviceModel | $romIncremental",
        "$romDescription | PK $powerKeeperVersion",
        "Kernel: $kernelVersion",
    )
}

/**
 * 检测明细区单条键值对行，用于以固定标签列对齐展示，避免折行错位。
 */
@Immutable
internal data class ConsoleDetailRow(
    val label: String,
    val value: String,
    val isAlert: Boolean = false,
    val isSubRow: Boolean = false,
)

/**
 * 流式检测逐条输出的一条结构化记录，明细行已在后台线程完成预解析。
 */
@Immutable
internal data class HookCheckStreamItem(
    val id: String,
    val timestamp: String,
    val title: String,
    val summary: String,
    val level: HookDiagnosticLevel,
    val detailRows: List<ConsoleDetailRow> = emptyList(),
    val suggestion: String? = null,
)

/** 诊断快照的输入指纹，用于区分数据真实变化与界面状态切换。 */
@Immutable
internal data class HookCheckInputKey(
    val runtimeStatus: PowerKeeperBinderClient.RuntimeStatusSnapshot,
    val kernelFreezer: RootHelper.KernelFreezer,
    val frameworkState: XposedPrefsBridge.XposedFrameworkState,
    val kernelEvidenceConfirmed: Boolean,
    val kernelEvidenceSource: String,
    val milletBackendState: String,
    val milletBackendDetail: String = "",
    val conflictReport: ConflictReport = ConflictReport.EMPTY,
)

/** 后台预计算并缓冲完成的整批诊断快照。 */
@Immutable
internal data class PreparedHookCheckSnapshot(
    val inputKey: HookCheckInputKey,
    val diagnostics: List<HookDiagnosticEntry>,
    val items: List<HookCheckStreamItem>,
    val requiredTotalCount: Int,
    val requiredPassedCount: Int,
    val overallLevel: HookDiagnosticLevel,
)

/**
 * 在后台线程一次性生成诊断条目并预解析所有键值明细，避免主线程流式渲染与滚动期间重复拆分字符串。
 */
internal fun buildPreparedHookCheckSnapshot(
    inputKey: HookCheckInputKey,
    timestamp: String,
): PreparedHookCheckSnapshot {
    val diagnostics = generateHookDiagnostics(
        runtimeStatus = inputKey.runtimeStatus,
        kernelFreezer = inputKey.kernelFreezer,
        frameworkState = inputKey.frameworkState,
        kernelEvidenceConfirmed = inputKey.kernelEvidenceConfirmed,
        kernelEvidenceSource = inputKey.kernelEvidenceSource,
        milletBackendState = inputKey.milletBackendState,
        milletBackendDetail = inputKey.milletBackendDetail,
        conflictReport = inputKey.conflictReport,
    )
    val requiredDiagnostics = diagnostics.filterNot { it.optional }
    val overallLevel = when {
        requiredDiagnostics.all { it.level == HookDiagnosticLevel.PASSED } -> HookDiagnosticLevel.PASSED
        requiredDiagnostics.any { it.level == HookDiagnosticLevel.FAILED } -> HookDiagnosticLevel.FAILED
        else -> HookDiagnosticLevel.WARNING
    }
    val items = diagnostics.map { item ->
        HookCheckStreamItem(
            id = item.id,
            timestamp = timestamp,
            title = item.title,
            summary = item.summaryText,
            level = item.level,
            detailRows = parseConsoleDetailRows(item.consoleLines),
            suggestion = item.suggestion.takeIf {
                item.level != HookDiagnosticLevel.PASSED || item.suggestionWhenPassed
            },
        )
    }
    return PreparedHookCheckSnapshot(
        inputKey = inputKey,
        diagnostics = diagnostics,
        items = items,
        requiredTotalCount = requiredDiagnostics.size,
        requiredPassedCount = requiredDiagnostics.count { it.level == HookDiagnosticLevel.PASSED },
        overallLevel = overallLevel,
    )
}

/**
 * 计算流式呈现相邻条目的间隔时长，末尾项返回 0 立即收尾。
 */
internal fun nextRevealStepDelayMs(revealedIndex: Int, totalCount: Int): Long = when {
    totalCount <= 0 || revealedIndex >= totalCount - 1 -> 0L
    else -> STREAM_REVEAL_INTERVAL_MS
}

/**
 * 首页「运行环境与服务检测」底部面板：
 * - 遵循 miuix 0.9.5-rc03 `GlassBottomSheet` 规范，通过 `headerBottomContent` 固定顶部状态卡与设备指纹卡；
 * - 弹出动画期间与外部 IO 探针并行在后台预计算全部诊断项与明细键值并缓冲，待弹出落定后再逐条流式输出；
 * - 检测结果区使用固定视口高度的 `LazyColumn` 虚拟化按需渲染，并在流式输出期间平滑跟进至最新条目（用户手动拖动时立即交出滚动权）。
 */
@Composable
fun HookCheckSheetMiuix(
    show: Boolean,
    runtimeStatus: PowerKeeperBinderClient.RuntimeStatusSnapshot,
    kernelFreezer: RootHelper.KernelFreezer = RootHelper.KernelFreezer.UNKNOWN,
    frameworkState: XposedPrefsBridge.XposedFrameworkState = XposedPrefsBridge.XposedFrameworkState(),
    onRequestScope: (() -> Unit)? = null,
    onHotReloadStale: (() -> Unit)? = null,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
    kernelEvidenceConfirmed: Boolean = false,
    kernelEvidenceSource: String = "UNCONFIRMED",
    milletBackendState: String = "UNCONFIRMED",
    milletBackendDetail: String = "",
    conflictReport: ConflictReport = ConflictReport.EMPTY,
    isExternalProbing: Boolean = false,
) {
    LazySheetMount(show = show) { onDismissFinished ->
        HookCheckSheetMounted(
            show = show,
            runtimeStatus = runtimeStatus,
            kernelFreezer = kernelFreezer,
            frameworkState = frameworkState,
            onRequestScope = onRequestScope,
            onHotReloadStale = onHotReloadStale,
            onRefresh = onRefresh,
            onDismiss = onDismiss,
            onDismissFinished = onDismissFinished,
            kernelEvidenceConfirmed = kernelEvidenceConfirmed,
            kernelEvidenceSource = kernelEvidenceSource,
            milletBackendState = milletBackendState,
            milletBackendDetail = milletBackendDetail,
            conflictReport = conflictReport,
            isExternalProbing = isExternalProbing,
        )
    }
}

@Composable
private fun HookCheckSheetMounted(
    show: Boolean,
    runtimeStatus: PowerKeeperBinderClient.RuntimeStatusSnapshot,
    kernelFreezer: RootHelper.KernelFreezer = RootHelper.KernelFreezer.UNKNOWN,
    frameworkState: XposedPrefsBridge.XposedFrameworkState = XposedPrefsBridge.XposedFrameworkState(),
    onRequestScope: (() -> Unit)? = null,
    onHotReloadStale: (() -> Unit)? = null,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
    onDismissFinished: () -> Unit,
    kernelEvidenceConfirmed: Boolean = false,
    kernelEvidenceSource: String = "UNCONFIRMED",
    milletBackendState: String = "UNCONFIRMED",
    milletBackendDetail: String = "",
    conflictReport: ConflictReport = ConflictReport.EMPTY,
    isExternalProbing: Boolean = false,
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val screenHeight = configuration.screenHeightDp.dp
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val maxListHeight = (screenHeight - navBarBottom - 410.dp).coerceAtLeast(180.dp)
    val listViewportHeight = (screenHeight * 0.40f).coerceIn(180.dp, 400.dp).coerceAtMost(maxListHeight)

    var envFingerprint by remember { mutableStateOf(buildInstantEnvFingerprintInfo()) }
    var envFingerprintResolved by remember { mutableStateOf(false) }
    LaunchedEffect(show) {
        if (show && !envFingerprintResolved) {
            val resolvedPk = withContext(Dispatchers.IO) { resolvePowerKeeperVersion(context) }
            envFingerprint = envFingerprint.copy(powerKeeperVersion = resolvedPk)
            envFingerprintResolved = true
        }
    }

    val currentInputKey = remember(
        runtimeStatus,
        kernelFreezer,
        frameworkState,
        kernelEvidenceConfirmed,
        kernelEvidenceSource,
        milletBackendState,
        milletBackendDetail,
        conflictReport,
    ) {
        HookCheckInputKey(
            runtimeStatus = runtimeStatus,
            kernelFreezer = kernelFreezer,
            frameworkState = frameworkState,
            kernelEvidenceConfirmed = kernelEvidenceConfirmed,
            kernelEvidenceSource = kernelEvidenceSource,
            milletBackendState = milletBackendState,
            milletBackendDetail = milletBackendDetail,
            conflictReport = conflictReport,
        )
    }
    val latestInputKey = rememberUpdatedState(currentInputKey)
    val latestExternalProbing = rememberUpdatedState(isExternalProbing)

    var runToken by remember { mutableIntStateOf(0) }
    var preparedSnapshot by remember { mutableStateOf<PreparedHookCheckSnapshot?>(null) }
    var revealedCount by remember { mutableIntStateOf(0) }
    var running by remember { mutableStateOf(false) }
    var buffering by remember { mutableStateOf(false) }
    var autoFollowStream by remember(show, runToken) { mutableStateOf(false) }
    var userInteractedWithList by remember(show, runToken) { mutableStateOf(false) }
    val revealTimestamps = remember { mutableStateListOf<String>() }
    val animatedIds = remember(show, runToken) { HashSet<String>() }
    val clock = remember { DateTimeFormatter.ofPattern("HH:mm:ss") }
    val listState = rememberLazyListState()

    // 用户手动拖动列表时立即停止自动滚底，避免与手势冲突。
    LaunchedEffect(listState, show, runToken) {
        if (!show) return@LaunchedEffect
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) {
                userInteractedWithList = true
                autoFollowStream = false
            }
        }
    }

    // 面板打开或点击「重新检测」时：弹出动画落定与后台 IO 探针、诊断预计算并行执行，落定后逐项流式输出。
    LaunchedEffect(show, runToken) {
        if (!show) {
            running = false
            buffering = false
            autoFollowStream = false
            if (runToken != 0) runToken = 0
            return@LaunchedEffect
        }
        val isManualRefresh = runToken > 0
        running = true
        buffering = true
        autoFollowStream = true
        revealedCount = 0
        revealTimestamps.clear()
        if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0) {
            listState.scrollToItem(0)
        }

        val minDelayMs = if (isManualRefresh) MANUAL_REFRESH_MIN_FEEDBACK_MS else SHEET_SETTLE_DELAY_MS
        val snapshot = coroutineScope {
            val settleJob = launch { delay(minDelayMs) }
            if (latestExternalProbing.value) {
                withTimeoutOrNull(PROBE_WAIT_TIMEOUT_MS) {
                    snapshotFlow { latestExternalProbing.value }.first { !it }
                }
            }
            var built = withContext(Dispatchers.Default) {
                buildPreparedHookCheckSnapshot(
                    inputKey = latestInputKey.value,
                    timestamp = LocalTime.now().format(clock),
                )
            }
            settleJob.join()
            val refreshedKey = latestInputKey.value
            if (refreshedKey != built.inputKey) {
                built = withContext(Dispatchers.Default) {
                    buildPreparedHookCheckSnapshot(
                        inputKey = refreshedKey,
                        timestamp = LocalTime.now().format(clock),
                    )
                }
            }
            built
        }

        preparedSnapshot = snapshot
        buffering = false
        val total = snapshot.items.size
        for (index in 0 until total) {
            revealTimestamps += LocalTime.now().format(clock)
            revealedCount = index + 1
            val stepDelay = nextRevealStepDelayMs(index, total)
            if (stepDelay > 0L) delay(stepDelay)
        }
        running = false
    }

    // 流式输出阶段自动平滑跟进至最新条目（仅在最新条目超出可视底边时滚动）；用户拖动后交出控制权。
    LaunchedEffect(show, runToken, revealedCount, autoFollowStream, userInteractedWithList) {
        if (show && autoFollowStream && revealedCount > 0 && !userInteractedWithList) {
            val targetIndex = (revealedCount - 1).coerceAtLeast(0)
            val layoutInfo = listState.layoutInfo
            val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()
            val needsScroll = lastVisible == null ||
                lastVisible.index < targetIndex ||
                (lastVisible.index == targetIndex && lastVisible.offset + lastVisible.size > layoutInfo.viewportEndOffset)
            if (needsScroll) {
                listState.animateScrollToItem(index = targetIndex)
            }
        }
    }

    // 面板展开且流式呈现结束后，如外部状态（作用域授权、热重载或快照刷新）更新，则在后台静默刷新。
    LaunchedEffect(show, running, currentInputKey) {
        if (!show || running) return@LaunchedEffect
        val existing = preparedSnapshot ?: return@LaunchedEffect
        if (existing.inputKey == currentInputKey) return@LaunchedEffect
        autoFollowStream = false
        val updated = withContext(Dispatchers.Default) {
            buildPreparedHookCheckSnapshot(
                inputKey = currentInputKey,
                timestamp = LocalTime.now().format(clock),
            )
        }
        preparedSnapshot = updated
        revealedCount = updated.items.size
    }

    val snapshot = preparedSnapshot
    val totalStreamCount = snapshot?.items?.size ?: 0
    val visibleItems = remember(snapshot, revealedCount, revealTimestamps.size) {
        if (snapshot == null || revealedCount <= 0) {
            emptyList()
        } else {
            val count = revealedCount.coerceAtMost(snapshot.items.size)
            List(count) { index ->
                val base = snapshot.items[index]
                val liveStamp = revealTimestamps.getOrNull(index)
                if (liveStamp != null && liveStamp != base.timestamp) {
                    base.copy(timestamp = liveStamp)
                } else {
                    base
                }
            }
        }
    }
    val overallLevel = snapshot?.overallLevel ?: HookDiagnosticLevel.WARNING
    val passedCount = snapshot?.requiredPassedCount ?: 0
    val totalCount = snapshot?.requiredTotalCount ?: 0

    // BottomSheet 的关闭动画由 DismissState 驱动，提前取出供各按钮复用。
    val dismissState = LocalDismissState.current
    val backdrop = PopupBackdropHolder.current

    GlassBottomSheet(
        backdrop = backdrop,
        show = show,
        title = "运行环境与服务检测",
        insideMargin = DpSize(16.dp, 8.dp),
        // 使用 miuix 0.9.5-rc03 默认栈式头栏（progressiveBlur = false）配合 headerBottomContent 固定双卡，
        // 完整保留液态玻璃面板材质与 SheetMotion.Glass 弹出动效，同时避免滚动条目穿透标题栏与双卡间隙，
        // 并省去整面板离屏图层采样与逐帧模糊着色开销。
        progressiveBlur = false,
        startAction = {
            SheetHeaderIconButton(
                progressiveBlur = false,
                icon = MiuixIcons.Symbol.Copy,
                contentDescription = "复制检测结果",
                onClick = {
                    val reportDiagnostics = snapshot?.diagnostics ?: generateHookDiagnostics(
                        runtimeStatus = runtimeStatus,
                        kernelFreezer = kernelFreezer,
                        frameworkState = frameworkState,
                        kernelEvidenceConfirmed = kernelEvidenceConfirmed,
                        kernelEvidenceSource = kernelEvidenceSource,
                        milletBackendState = milletBackendState,
                        milletBackendDetail = milletBackendDetail,
                        conflictReport = conflictReport,
                    )
                    val report = buildHookCheckReportText(
                        envLines = envFingerprint.toPlainLines(),
                        diagnostics = reportDiagnostics,
                        rawCoverageWire = runtimeStatus.hookCoverage.encode(),
                    )
                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                    clipboard?.setPrimaryClip(ClipData.newPlainText("XMillet 诊断报告", report))
                    Toast.makeText(context, "已复制完整诊断报告", Toast.LENGTH_SHORT).show()
                },
            )
        },
        endAction = {
            SheetHeaderIconButton(
                progressiveBlur = false,
                icon = MiuixIcons.Symbol.Close1,
                contentDescription = "关闭",
                onClick = {
                    onDismiss()
                    dismissState?.invoke()
                },
            )
        },
        headerBottomContent = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                HookCheckStreamHeader(
                    running = running,
                    buffering = buffering,
                    level = overallLevel,
                    checkedCount = revealedCount,
                    streamTotal = totalStreamCount,
                    passedCount = passedCount,
                    totalCount = totalCount,
                )

                EnvFingerprintCard(info = envFingerprint)
            }
        },
        onDismissRequest = {
            onDismiss()
            dismissState?.invoke()
        },
        onDismissFinished = onDismissFinished,
    ) { _ ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 12.dp),
        ) {
            HookCheckStreamContainer(
                runToken = runToken,
                items = visibleItems,
                running = running,
                buffering = buffering,
                listState = listState,
                animatedIds = animatedIds,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(listViewportHeight),
            )

            val showRequestScopeAction = onRequestScope != null &&
                frameworkState.isServiceConnected &&
                frameworkState.missingScopes.isNotEmpty()
            val showHotReloadAction = onHotReloadStale != null &&
                frameworkState.canManualHotReload
            val hotReloadButtonLabel = if (frameworkState.staleTargets.isNotEmpty()) {
                "热重载 (${frameworkState.staleTargets.size})"
            } else {
                "热重载"
            }
            if (showRequestScopeAction || showHotReloadAction) {
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (showRequestScopeAction) {
                        TextButton(
                            text = "授权作用域",
                            onClick = onRequestScope,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (showHotReloadAction) {
                        TextButton(
                            text = hotReloadButtonLabel,
                            onClick = onHotReloadStale,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (running) {
                    TextButton(
                        text = if (buffering) "正在准备检测…" else "正在检测…",
                        onClick = {},
                        enabled = false,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    TextButton(
                        text = "重新检测",
                        onClick = {
                            runToken++
                            onRefresh()
                        },
                        modifier = Modifier.weight(1f),
                    )

                    Spacer(Modifier.width(12.dp))

                    TextButton(
                        text = "完成",
                        onClick = {
                            onDismiss()
                            dismissState?.invoke()
                        },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                    )
                }
            }
        }
    }
}

/**
 * 固定顶部状态卡片：检测中与结论态共用完全一致的固定高度、圆角、描边与内边距规格，
 * 结束切换时不产生任何像素级高度变化或下方布局跳动。
 */
@Composable
private fun HookCheckStreamHeader(
    running: Boolean,
    buffering: Boolean,
    level: HookDiagnosticLevel,
    checkedCount: Int,
    streamTotal: Int,
    passedCount: Int,
    totalCount: Int,
) {
    val fontScale = LocalDensity.current.fontScale.coerceIn(1f, 1.4f)
    val fixedCardHeight = 32.dp + 60.dp * fontScale
    val cardShape = RoundedCornerShape(16.dp)

    Crossfade(
        targetState = running,
        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
        modifier = Modifier
            .fillMaxWidth()
            .height(fixedCardHeight),
        label = "hook_check_header_state",
    ) { isRunning ->
        if (!isRunning) {
            OverallStatusHeader(
                level = level,
                passedCount = passedCount,
                totalCount = totalCount,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            val targetProgress = if (!buffering && streamTotal > 0) {
                checkedCount.toFloat() / streamTotal.toFloat()
            } else {
                0f
            }
            val animatedProgress by animateFloatAsState(
                targetValue = targetProgress.coerceIn(0f, 1f),
                animationSpec = tween(durationMillis = 140, easing = FastOutSlowInEasing),
                label = "hook_check_progress",
            )

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(cardShape)
                    .background(colorScheme.surfaceContainerHigh)
                    .border(1.dp, colorScheme.dividerLine.copy(alpha = 0.35f), cardShape)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "正在检测系统环境",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = colorScheme.onSurface,
                            maxLines = 1,
                        )
                        Text(
                            text = if (buffering || streamTotal <= 0) "准备中" else "$checkedCount / $streamTotal",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colorScheme.primary,
                            style = TABULAR_STYLE,
                        )
                    }
                    LinearProgressIndicator(
                        progress = animatedProgress,
                        modifier = Modifier.fillMaxWidth(),
                        height = 4.dp,
                    )
                    Text(
                        text = if (buffering) {
                            "正在后台采集运行环境与 Hook 覆盖账本…"
                        } else {
                            "正在按序核对框架作用域、宿主能力与 Hook 覆盖明细…"
                        },
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = colorScheme.onSurfaceVariantSummary,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * 设备与宿主环境指纹卡片：固定于顶部状态卡下方，以对齐标签列展示机型、系统与内核指纹。
 */
@Composable
private fun EnvFingerprintCard(info: EnvFingerprintInfo) {
    val rows = remember(info) {
        listOf(
            ConsoleDetailRow("应用", "XMillet ${info.appVersion} · PK ${info.powerKeeperVersion}"),
            ConsoleDetailRow("设备", "${info.deviceModel} · ${info.romIncremental}"),
            ConsoleDetailRow("系统", info.romDescription),
            ConsoleDetailRow("内核", info.kernelVersion),
        )
    }
    SelectionContainer {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(colorScheme.surfaceContainerHigh)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            rows.forEach { row ->
                DetailKeyValueRow(
                    row = row,
                    alertColor = colorScheme.onSurface,
                )
            }
        }
    }
}

/**
 * 独立可滚动检测结果容器：始终挂载 `LazyColumn` 避免 `scrollToItem` 挂起；
 * 外层容器仅在存在可滚动溢出内容时启用轻量 `DstIn` Alpha 羽化渐隐（流式阶段固定关闭底部羽化，
 * 避免每新增一项时底边闪烁），并关闭拉伸回弹以防止与离屏合成层冲突。
 */
@Composable
private fun HookCheckStreamContainer(
    runToken: Int,
    items: List<HookCheckStreamItem>,
    running: Boolean,
    buffering: Boolean,
    listState: LazyListState,
    animatedIds: MutableSet<String>,
    modifier: Modifier = Modifier,
) {
    val dark = isInDarkTheme()
    val viewportShape = remember { RoundedCornerShape(14.dp) }
    val cardShape = remember { RoundedCornerShape(14.dp) }
    val detailShape = remember { RoundedCornerShape(10.dp) }
    val okPainter = rememberSymbolPainter(MiuixIcons.Symbol.Ok)
    val warnPainter = rememberSymbolPainter(MiuixIcons.Symbol.Error1)
    val failPainter = rememberSymbolPainter(MiuixIcons.Symbol.Close2)

    val showTopFade by remember(listState) { derivedStateOf { listState.canScrollBackward } }
    val showBottomFade by remember(listState, running) {
        derivedStateOf { !running && listState.canScrollForward }
    }
    val topFadeAlpha = animateFloatAsState(
        targetValue = if (showTopFade) 1f else 0f,
        animationSpec = tween(durationMillis = 150, easing = FastOutSlowInEasing),
        label = "stream_top_edge_fade",
    )
    val bottomFadeAlpha = animateFloatAsState(
        targetValue = if (showBottomFade) 1f else 0f,
        animationSpec = tween(durationMillis = 150, easing = FastOutSlowInEasing),
        label = "stream_bottom_edge_fade",
    )

    Box(
        modifier = modifier
            .clip(viewportShape)
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                val fadePx = STREAM_EDGE_FADE_HEIGHT.toPx().coerceAtMost(size.height * 0.35f)
                if (fadePx <= 0f) return@drawWithContent
                val topStrength = topFadeAlpha.value
                if (topStrength > 0.001f) {
                    drawRect(
                        brush = Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 1f - topStrength),
                            1f to Color.Black,
                            startY = 0f,
                            endY = fadePx,
                        ),
                        topLeft = Offset.Zero,
                        size = Size(size.width, fadePx),
                        blendMode = BlendMode.DstIn,
                    )
                }
                val bottomStrength = bottomFadeAlpha.value
                if (bottomStrength > 0.001f) {
                    val startY = size.height - fadePx
                    drawRect(
                        brush = Brush.verticalGradient(
                            0f to Color.Black,
                            1f to Color.Black.copy(alpha = 1f - bottomStrength),
                            startY = startY,
                            endY = size.height,
                        ),
                        topLeft = Offset(0f, startY),
                        size = Size(size.width, fadePx),
                        blendMode = BlendMode.DstIn,
                    )
                }
            },
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 2.dp, bottom = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            overscrollEffect = null,
        ) {
            itemsIndexed(
                items = items,
                key = { _, item -> "$runToken:${item.id}" },
                contentType = { _, _ -> "diagnostic_item" },
            ) { _, item ->
                val iconPainter = when (item.level) {
                    HookDiagnosticLevel.PASSED -> okPainter
                    HookDiagnosticLevel.WARNING -> warnPainter
                    HookDiagnosticLevel.FAILED -> failPainter
                }
                HookCheckStreamItemCard(
                    item = item,
                    dark = dark,
                    iconPainter = iconPainter,
                    cardShape = cardShape,
                    detailShape = detailShape,
                    animateEntry = running && item.id !in animatedIds,
                    onEntryAnimated = { animatedIds.add(item.id) },
                )
            }
        }

        if (items.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colorScheme.surfaceContainerHigh)
                    .padding(horizontal = 14.dp, vertical = 16.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = when {
                        buffering -> "正在采集诊断数据，稍候展示检测项…"
                        running -> "正在等待首项检测结果…"
                        else -> "点击「重新检测」开始"
                    },
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                    color = colorScheme.onSurfaceVariantSummary,
                )
            }
        }
    }
}

@Composable
private fun HookCheckStreamItemCard(
    item: HookCheckStreamItem,
    dark: Boolean,
    iconPainter: androidx.compose.ui.graphics.painter.Painter,
    cardShape: RoundedCornerShape,
    detailShape: RoundedCornerShape,
    animateEntry: Boolean,
    onEntryAnimated: () -> Unit,
) {
    // 仅在首次流式出现时执行一次轻入场动画（起始透明度 0.35 避免空白闪烁），滚动复用零动画开销。
    val shouldAnimate = remember(item.id) { animateEntry }
    val revealModifier = if (shouldAnimate) {
        val density = LocalDensity.current
        val initialOffsetPx = with(density) { 4.dp.toPx() }
        val revealProgress = remember(item.id) { Animatable(0f) }
        LaunchedEffect(item.id) {
            onEntryAnimated()
            revealProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 120, easing = FastOutSlowInEasing),
            )
        }
        Modifier.graphicsLayer {
            alpha = 0.35f + 0.65f * revealProgress.value
            translationY = (1f - revealProgress.value) * initialOffsetPx
        }
    } else {
        Modifier
    }

    val iconTint = iconColorForLevel(item.level, dark)
    val summaryTint = textColorForLevel(item.level, dark)
    val detailBoxBg = colorScheme.surface.copy(alpha = if (dark) 0.52f else 0.72f)
    val detailBoxBorder = colorScheme.dividerLine.copy(alpha = if (dark) 0.4f else 0.55f)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(revealModifier)
            .clip(cardShape)
            .background(colorScheme.surfaceContainerHigh)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // 标题行：左侧固定状态图标，中间标题，右侧等宽数字时间戳
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                painter = iconPainter,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier
                    .padding(top = 1.dp)
                    .size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = item.title,
                fontSize = 13.5.sp,
                lineHeight = 19.sp,
                fontWeight = FontWeight.SemiBold,
                color = colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = item.timestamp,
                fontSize = 10.5.sp,
                lineHeight = 19.sp,
                color = colorScheme.onSurfaceVariantSummary.copy(alpha = 0.7f),
                style = TABULAR_STYLE,
            )
        }

        // 结论摘要：与标题左缘严格对齐
        Text(
            text = item.summary,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            fontWeight = FontWeight.Medium,
            color = summaryTint,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = STREAM_CONTENT_INDENT),
        )

        // 技术明细子块：独立圆角容器 + 固定标签列对齐
        if (item.detailRows.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = STREAM_CONTENT_INDENT, top = 2.dp)
                    .clip(detailShape)
                    .background(detailBoxBg)
                    .border(0.5.dp, detailBoxBorder, detailShape)
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalArrangement = Arrangement.spacedBy(3.5.dp),
            ) {
                item.detailRows.forEach { row ->
                    DetailKeyValueRow(
                        row = row,
                        alertColor = summaryTint,
                    )
                }
            }
        }

        // 排查/操作建议卡：独立柔和底色 + 悬挂缩进对齐
        val hint = item.suggestion
        if (hint != null) {
            val hintBg = suggestionBgForLevel(item.level, dark)
            val hintBorder = iconTint.copy(alpha = if (dark) 0.28f else 0.22f)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = STREAM_CONTENT_INDENT, top = 2.dp)
                    .clip(detailShape)
                    .background(hintBg)
                    .border(0.5.dp, hintBorder, detailShape)
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Text(
                    text = "建议",
                    fontSize = 10.5.sp,
                    lineHeight = 16.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = summaryTint,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = hint,
                    fontSize = 11.5.sp,
                    lineHeight = 16.5.sp,
                    color = summaryTint,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun DetailKeyValueRow(
    row: ConsoleDetailRow,
    alertColor: Color,
) {
    val labelText = if (row.isSubRow) "· ${row.label}" else row.label
    val labelColor = when {
        row.isAlert -> alertColor
        row.isSubRow -> colorScheme.onSurfaceVariantSummary.copy(alpha = 0.8f)
        else -> colorScheme.onSurfaceVariantSummary
    }
    val valueColor = if (row.isAlert) {
        alertColor
    } else {
        colorScheme.onSurface.copy(alpha = 0.86f)
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .width(DETAIL_LABEL_WIDTH)
                .padding(start = if (row.isSubRow) 2.dp else 0.dp),
        ) {
            Text(
                text = labelText,
                fontSize = 10.5.sp,
                lineHeight = 16.sp,
                fontWeight = if (row.isAlert) FontWeight.SemiBold else FontWeight.Medium,
                color = labelColor,
            )
        }
        Spacer(Modifier.width(6.dp))
        Text(
            text = row.value,
            fontSize = 11.sp,
            lineHeight = 16.sp,
            fontWeight = if (row.isAlert) FontWeight.Medium else FontWeight.Normal,
            color = valueColor,
            style = TABULAR_STYLE,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * 将 `HookDiagnosticEntry.consoleLines` 解析为结构化的对齐键值行，
 * 保留全部技术点位、能力位与缺口信息，同时优化逗号与键值分隔符的断行可读性。
 */
internal fun parseConsoleDetailRows(details: List<String>): List<ConsoleDetailRow> {
    val rows = ArrayList<ConsoleDetailRow>()
    for (rawLine in details) {
        val line = rawLine.trim()
        if (line.isEmpty()) continue

        // 1. 两侧 Hook 安装点覆盖：系统侧 / 电量侧
        if (line.startsWith("系统侧:") || line.startsWith("电量侧:")) {
            val segments = splitPipeSegments(line)
            val head = segments.first()
            val colonIdx = head.indexOf(':')
            val sideLabel = head.substring(0, colonIdx).trim()
            val sideValue = head.substring(colonIdx + 1).trim()
            rows += ConsoleDetailRow(
                label = sideLabel,
                value = sideValue,
                isAlert = sideValue == "未上报",
            )
            for (seg in segments.drop(1)) {
                val eqIdx = seg.indexOf('=')
                if (eqIdx > 0) {
                    val key = seg.substring(0, eqIdx).trim()
                    val value = formatCommaList(seg.substring(eqIdx + 1))
                    rows += ConsoleDetailRow(
                        label = key,
                        value = value,
                        isAlert = key == "失败",
                        isSubRow = true,
                    )
                } else {
                    rows += ConsoleDetailRow(label = "说明", value = seg, isSubRow = true)
                }
            }
            continue
        }

        // 2. 缺口告警行（可能附带失败点位与宿主缺失点位）
        if (line.startsWith("缺口:")) {
            val segments = splitPipeSegments(line)
            val head = segments.first()
            rows += ConsoleDetailRow(
                label = "缺口",
                value = head.substringAfter(':').trim(),
                isAlert = true,
            )
            for (seg in segments.drop(1)) {
                val eqIdx = seg.indexOf('=')
                if (eqIdx > 0) {
                    val key = seg.substring(0, eqIdx).trim()
                    val rawVal = seg.substring(eqIdx + 1)
                    val formatted = if (key == "失败") {
                        formatMultiLineList(rawVal)
                    } else {
                        formatCommaList(rawVal)
                    }
                    rows += ConsoleDetailRow(
                        label = key,
                        value = formatted,
                        isAlert = true,
                        isSubRow = true,
                    )
                } else {
                    rows += ConsoleDetailRow(label = "明细", value = seg, isAlert = true, isSubRow = true)
                }
            }
            continue
        }

        // 3. 安装失败目标清单（每个目标单独占一行便于截图定位）
        if (line.startsWith("失败目标:")) {
            rows += ConsoleDetailRow(
                label = "失败目标",
                value = formatMultiLineList(line.substringAfter(':')),
                isAlert = true,
            )
            continue
        }

        // 4. LibXposed 目标进程快照（每进程占一行）
        if (line.startsWith("目标进程:")) {
            rows += ConsoleDetailRow(
                label = "进程",
                value = formatMultiLineList(line.substringAfter(':')),
            )
            continue
        }

        // 5. 常规管道分隔技术明细
        val segments = splitPipeSegments(line)
        if (segments.size >= 4 && segments.all { '=' in it && ':' !in it }) {
            rows += ConsoleDetailRow(
                label = "状态",
                value = segments.joinToString(" · ") { protectEqualsPair(it) },
            )
            continue
        }

        segments.forEachIndexed { idx, seg ->
            val colonIdx = seg.indexOf(':')
            val eqIdx = seg.indexOf('=')
            when {
                colonIdx > 0 && (eqIdx < 0 || colonIdx < eqIdx) -> {
                    val key = seg.substring(0, colonIdx).trim()
                    val rawVal = seg.substring(colonIdx + 1).trim()
                    val value = if (',' !in rawVal && '=' in rawVal && ' ' in rawVal) {
                        formatEqualsTokenGroup(rawVal)
                    } else {
                        rawVal
                    }
                    rows += ConsoleDetailRow(label = key, value = value)
                }
                eqIdx > 0 -> {
                    val key = seg.substring(0, eqIdx).trim()
                    val rawVal = seg.substring(eqIdx + 1).trim()
                    val value = when (key) {
                        "作用域" -> formatCommaList(rawVal)
                        "云名单" -> rawVal.replace("/", " / ")
                        else -> rawVal
                    }
                    rows += ConsoleDetailRow(label = key, value = value)
                }
                else -> {
                    val label = if (idx == 0 && seg.contains("API ")) "框架" else "信息"
                    rows += ConsoleDetailRow(label = label, value = seg)
                }
            }
        }
    }
    return rows
}

private fun splitPipeSegments(line: String): List<String> =
    line.split(" | ").map { it.trim() }.filter { it.isNotEmpty() }

private fun formatCommaList(raw: String): String =
    raw.trim()
        .removePrefix("[")
        .removeSuffix("]")
        .split(',')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .joinToString(", ")

private fun formatMultiLineList(raw: String): String =
    raw.trim()
        .split(',')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .joinToString("\n")

private fun protectEqualsPair(token: String): String =
    token.trim().replace("=", "$WORD_JOINER=$WORD_JOINER")

private fun formatEqualsTokenGroup(raw: String): String =
    raw.trim()
        .split(WHITESPACE_REGEX)
        .filter { it.isNotEmpty() }
        .joinToString("  ") { protectEqualsPair(it) }

private fun buildInstantEnvFingerprintInfo(): EnvFingerprintInfo {
    val kernel = runCatching { System.getProperty("os.version") }.getOrNull().orEmpty().ifBlank { "unknown" }
    val model = Build.MODEL.orEmpty().ifBlank { "unknown" }
    val incremental = Build.VERSION.INCREMENTAL.orEmpty().ifBlank { "unknown" }
    return EnvFingerprintInfo(
        appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
        powerKeeperVersion = "…",
        deviceModel = model,
        romIncremental = incremental,
        romDescription = VersionGate.describeRom(),
        kernelVersion = kernel,
    )
}

private fun resolvePowerKeeperVersion(context: Context): String = runCatching {
    val info = context.packageManager.getPackageInfo(RomCapabilities.POWERKEEPER_PACKAGE, 0)
    "${info.versionName} (${info.longVersionCode})"
}.getOrDefault("unknown")

private fun iconColorForLevel(level: HookDiagnosticLevel, dark: Boolean): Color = when (level) {
    HookDiagnosticLevel.PASSED -> if (dark) Color(0xFF34C759) else Color(0xFF24A148)
    HookDiagnosticLevel.WARNING -> if (dark) Color(0xFFFFA928) else Color(0xFFD97706)
    HookDiagnosticLevel.FAILED -> if (dark) Color(0xFFFF4D4F) else Color(0xFFDC2626)
}

private fun textColorForLevel(level: HookDiagnosticLevel, dark: Boolean): Color = when (level) {
    HookDiagnosticLevel.PASSED -> if (dark) Color(0xFF5AD87A) else Color(0xFF1B7A3B)
    HookDiagnosticLevel.WARNING -> if (dark) Color(0xFFFFB74D) else Color(0xFFB45309)
    HookDiagnosticLevel.FAILED -> if (dark) Color(0xFFFF6B6B) else Color(0xFFC62828)
}

private fun suggestionBgForLevel(level: HookDiagnosticLevel, dark: Boolean): Color = when (level) {
    HookDiagnosticLevel.PASSED -> if (dark) Color(0xFF1B3523) else Color(0xFFE8F7EC)
    HookDiagnosticLevel.WARNING -> if (dark) Color(0xFF3A2C19) else Color(0xFFFFF4E0)
    HookDiagnosticLevel.FAILED -> if (dark) Color(0xFF391919) else Color(0xFFFDECEC)
}

private fun glyphOf(level: HookDiagnosticLevel): String = when (level) {
    HookDiagnosticLevel.PASSED -> "✓"
    HookDiagnosticLevel.WARNING -> "!"
    HookDiagnosticLevel.FAILED -> "×"
}

/** 构造可供用户一键复制/反馈的完整文本诊断报告（含环境指纹、逐项明细与原始账本串）。 */
internal fun buildHookCheckReportText(
    envLines: List<String>,
    diagnostics: List<HookDiagnosticEntry>,
    rawCoverageWire: String = "",
    timestamp: LocalDateTime = LocalDateTime.now(),
): String = buildString {
    appendLine("XMillet 运行环境与服务检测")
    appendLine(timestamp.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")))
    if (envLines.isNotEmpty()) {
        envLines.forEach { appendLine(it) }
    }
    if (rawCoverageWire.isNotBlank()) {
        appendLine("Wire: $rawCoverageWire")
    }
    diagnostics.forEach { item ->
        appendLine()
        appendLine("${glyphOf(item.level)} ${item.title} · ${item.summaryText}")
        appendLine("目标：${item.targetClassOrMethod}")
        item.consoleLines.forEach { appendLine("  · $it") }
        appendLine(item.detailText)
        item.suggestion?.let { appendLine("建议：$it") }
    }
}
