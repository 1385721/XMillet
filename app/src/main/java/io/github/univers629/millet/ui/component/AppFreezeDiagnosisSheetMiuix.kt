package io.github.univers629.millet.ui.component

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.univers629.millet.core.AppFreezeDiagnosisItem
import io.github.univers629.millet.core.AppFreezeDiagnosisReport
import io.github.univers629.millet.core.DiagnosisSeverity
import io.github.univers629.millet.core.RootHelper
import io.github.univers629.millet.ui.theme.isInDarkTheme
import io.github.univers629.millet.ui.util.LazySheetMount
import io.github.univers629.millet.ui.util.PopupBackdropHolder
import io.github.univers629.millet.ui.util.SheetHeaderIconButton
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Close2
import top.yukonga.miuix.kmp.icon.symbol.Error1
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.LocalDismissState
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme

private val DIAGNOSIS_TABULAR_STYLE = TextStyle(fontFeatureSettings = "tnum")

/**
 * 单应用策略页右上角雪花按钮弹出的底部面板：
 * - 已冻结应用：仅展示简洁的已冻结状态摘要，不触发系统诊断；
 * - 运行中或未确认状态应用：完全复用首页「运行环境与服务检测」的固定头栏 `Crossfade` 进度条 +
 *   固定高度视口流式呈现机制，面板高度全程锁定，无跳动、无闪烁。
 */
@Composable
fun AppFreezeDiagnosisSheetMiuix(
    show: Boolean,
    appName: String,
    packageName: String,
    uid: Int,
    isFrozen: Boolean,
    appProcesses: List<RootHelper.ProcessRawEntry>,
    hasScannedProcesses: Boolean,
    isDiagnosing: Boolean,
    diagnosisReport: AppFreezeDiagnosisReport?,
    diagnosisError: String?,
    onRunDiagnosis: () -> Unit,
    onDismiss: () -> Unit,
) {
    LazySheetMount(show = show) { onDismissFinished ->
        AppFreezeDiagnosisSheetMounted(
            show = show,
            appName = appName,
            packageName = packageName,
            uid = uid,
            isFrozen = isFrozen,
            appProcesses = appProcesses,
            hasScannedProcesses = hasScannedProcesses,
            isDiagnosing = isDiagnosing,
            diagnosisReport = diagnosisReport,
            diagnosisError = diagnosisError,
            onRunDiagnosis = onRunDiagnosis,
            onDismiss = onDismiss,
            onDismissFinished = onDismissFinished,
        )
    }
}

@Composable
private fun AppFreezeDiagnosisSheetMounted(
    show: Boolean,
    appName: String,
    packageName: String,
    uid: Int,
    isFrozen: Boolean,
    appProcesses: List<RootHelper.ProcessRawEntry>,
    hasScannedProcesses: Boolean,
    isDiagnosing: Boolean,
    diagnosisReport: AppFreezeDiagnosisReport?,
    diagnosisError: String?,
    onRunDiagnosis: () -> Unit,
    onDismiss: () -> Unit,
    onDismissFinished: () -> Unit,
) {
    val latestDiagnosing = rememberUpdatedState(isDiagnosing)
    val latestReport = rememberUpdatedState(diagnosisReport)
    val latestError = rememberUpdatedState(diagnosisError)
    val latestRunDiagnosis = rememberUpdatedState(onRunDiagnosis)

    var runToken by remember { mutableIntStateOf(0) }
    var running by remember { mutableStateOf(false) }
    var buffering by remember { mutableStateOf(false) }
    var revealedCount by remember { mutableIntStateOf(0) }
    var displayedReport by remember { mutableStateOf<AppFreezeDiagnosisReport?>(null) }
    var displayedError by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()

    // 与 HookCheckSheetMiuix 保持一致：弹出落定或手动重检时在后台并发等待 IPC 完成，随后按确定进度逐条呈现。
    LaunchedEffect(show, isFrozen, runToken) {
        if (!show || isFrozen) {
            running = false
            buffering = false
            if (!show && runToken != 0) runToken = 0
            return@LaunchedEffect
        }
        val isManualRefresh = runToken > 0
        running = true
        buffering = true
        revealedCount = 0
        if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0) {
            listState.scrollToItem(0)
        }

        val prevReport = latestReport.value
        val prevError = latestError.value
        latestRunDiagnosis.value.invoke()

        val minDelayMs = if (isManualRefresh) MANUAL_REFRESH_MIN_FEEDBACK_MS else SHEET_SETTLE_DELAY_MS
        coroutineScope {
            val settleJob = launch { delay(minDelayMs) }
            // 等待本次触发的诊断实际开始（或直接产出新结果/错误），再等待诊断收尾，避免读到上一轮旧缓存。
            withTimeoutOrNull(PROBE_WAIT_TIMEOUT_MS) {
                if (!latestDiagnosing.value &&
                    latestReport.value === prevReport &&
                    latestError.value === prevError
                ) {
                    snapshotFlow {
                        latestDiagnosing.value ||
                            latestReport.value !== prevReport ||
                            latestError.value !== prevError
                    }.first { it }
                }
                if (latestDiagnosing.value) {
                    snapshotFlow { latestDiagnosing.value }.first { !it }
                }
            }
            settleJob.join()
        }

        val report = latestReport.value
        val error = latestError.value
        displayedReport = report
        displayedError = error
        buffering = false

        val total = report?.items?.size ?: 0
        for (index in 0 until total) {
            revealedCount = index + 1
            val stepDelay = nextRevealStepDelayMs(index, total)
            if (stepDelay > 0L) delay(stepDelay)
        }
        running = false
    }

    val dismissState = LocalDismissState.current
    val backdrop = PopupBackdropHolder.current
    val dark = isInDarkTheme()
    val configuration = LocalConfiguration.current
    val screenHeight = configuration.screenHeightDp.dp
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val maxListHeight = (screenHeight - navBarBottom - 360.dp).coerceAtLeast(180.dp)
    val listViewportHeight = (screenHeight * 0.36f).coerceIn(180.dp, 360.dp).coerceAtMost(maxListHeight)

    val streamItems = displayedReport?.items.orEmpty()
    val visibleItems = remember(streamItems, revealedCount, running) {
        if (running) streamItems.take(revealedCount) else streamItems
    }

    GlassBottomSheet(
        backdrop = backdrop,
        show = show,
        title = if (isFrozen) "冻结状态" else "未冻结诊断",
        insideMargin = DpSize(16.dp, 8.dp),
        progressiveBlur = false,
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
            if (!isFrozen) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp),
                ) {
                    DiagnosisStreamHeader(
                        running = running,
                        buffering = buffering,
                        checkedCount = revealedCount,
                        streamTotal = streamItems.size,
                        appName = appName,
                        packageName = packageName,
                        uid = uid,
                        appProcesses = appProcesses,
                        hasScannedProcesses = hasScannedProcesses,
                        diagnosisReport = displayedReport,
                        diagnosisError = displayedError,
                        dark = dark,
                    )
                }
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
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (isFrozen) {
                FrozenSimpleSummaryContent(
                    appName = appName,
                    packageName = packageName,
                    uid = uid,
                    appProcesses = appProcesses,
                    dark = dark,
                )
                TextButton(
                    text = "知道了",
                    onClick = {
                        onDismiss()
                        dismissState?.invoke()
                    },
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                FixedViewportDiagnosisBody(
                    items = visibleItems,
                    running = running,
                    buffering = buffering,
                    diagnosisError = displayedError,
                    listState = listState,
                    dark = dark,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(listViewportHeight),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        text = if (running) "诊断中…" else "重新诊断",
                        enabled = !running,
                        onClick = { runToken++ },
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(12.dp))
                    TextButton(
                        text = "完成",
                        onClick = {
                            onDismiss()
                            dismissState?.invoke()
                        },
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun FrozenSimpleSummaryContent(
    appName: String,
    packageName: String,
    uid: Int,
    appProcesses: List<RootHelper.ProcessRawEntry>,
    dark: Boolean,
) {
    val containerColor = if (dark) Color(0xFF152D40) else Color(0xFFE6F3FF)
    val accentColor = colorScheme.primary
    val titleColor = if (dark) Color.White else Color(0xFF0E3A5C)
    val subtitleColor = titleColor.copy(alpha = 0.78f)
    val freezerTypes = appProcesses.map { it.freezerType }
        .filter { it != RootHelper.FreezerType.UNKNOWN }
        .distinct()
        .joinToString("/") { it.label }
    val totalMem = RootHelper.formatMemSize(appProcesses.sumOf { it.rssKb })

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(containerColor)
            .border(1.dp, accentColor.copy(alpha = 0.32f), RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = XMilletIcons.Snowflake,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(30.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "应用已冻结",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = titleColor,
                    )
                    StatusTagMiuix(
                        label = "${appProcesses.size} 个进程",
                        backgroundColor = accentColor.copy(alpha = 0.22f),
                        contentColor = accentColor,
                    )
                }
                Text(
                    text = "$appName · UID $uid",
                    fontSize = 12.sp,
                    color = subtitleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val metaParts = buildList {
                    if (freezerTypes.isNotEmpty()) add("内核 $freezerTypes")
                    if (totalMem.isNotEmpty()) add("占用 $totalMem")
                    add("全部已采集进程均已冻结，无需诊断")
                }
                Text(
                    text = metaParts.joinToString(" · "),
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = subtitleColor,
                )
            }
        }
    }

    Text(
        text = "包名：$packageName",
        fontSize = 12.sp,
        color = colorScheme.onSurfaceVariantSummary,
        modifier = Modifier.padding(horizontal = 4.dp),
    )
}

/**
 * 复用首页 `HookCheckStreamHeader` 规范：检测中与结论态共用完全一致的固定高度与卡片外框，
 * 使用确定进度 `LinearProgressIndicator(progress = animatedProgress)`，切换零高度变化。
 */
@Composable
private fun DiagnosisStreamHeader(
    running: Boolean,
    buffering: Boolean,
    checkedCount: Int,
    streamTotal: Int,
    appName: String,
    packageName: String,
    uid: Int,
    appProcesses: List<RootHelper.ProcessRawEntry>,
    hasScannedProcesses: Boolean,
    diagnosisReport: AppFreezeDiagnosisReport?,
    diagnosisError: String?,
    dark: Boolean,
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
        label = "app_freeze_diagnosis_header_state",
    ) { isRunning ->
        if (isRunning) {
            val targetProgress = if (!buffering && streamTotal > 0) {
                checkedCount.toFloat() / streamTotal.toFloat()
            } else {
                0f
            }
            val animatedProgress by animateFloatAsState(
                targetValue = targetProgress.coerceIn(0f, 1f),
                animationSpec = tween(durationMillis = 140, easing = FastOutSlowInEasing),
                label = "app_freeze_diagnosis_progress",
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
                            text = "正在诊断未冻结原因",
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
                            style = DIAGNOSIS_TABULAR_STYLE,
                        )
                    }
                    LinearProgressIndicator(
                        progress = animatedProgress,
                        modifier = Modifier.fillMaxWidth(),
                        height = 4.dp,
                    )
                    Text(
                        text = if (buffering) {
                            "正在向 system_server 读取官方 Greeze 与策略状态…"
                        } else {
                            "正在整理官方拒冻记录与运行态活跃占用明细…"
                        },
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = colorScheme.onSurfaceVariantSummary,
                        maxLines = 1,
                    )
                }
            }
        } else {
            val runningCount = appProcesses.count { it.freezeState == RootHelper.FreezeState.RUNNING }
            val frozenCount = appProcesses.count { it.freezeState == RootHelper.FreezeState.FROZEN }
            val stateLabel = when {
                !hasScannedProcesses && appProcesses.isEmpty() -> "状态未确认"
                appProcesses.isEmpty() -> "未运行 / 未确认"
                runningCount > 0 && frozenCount > 0 -> "部分运行中 ($runningCount/${appProcesses.size})"
                runningCount > 0 -> "运行中 ($runningCount 个进程)"
                else -> "冻结状态未确认"
            }

            val blockerCount = diagnosisReport?.items?.count { it.severity == DiagnosisSeverity.BLOCKER } ?: 0
            val activeCount = diagnosisReport?.items?.count { it.severity == DiagnosisSeverity.ACTIVE } ?: 0
            val accentColor = when {
                diagnosisError != null || diagnosisReport == null -> Color(0xFFFF9500)
                blockerCount > 0 -> Color(0xFFFF3B30)
                activeCount > 0 -> Color(0xFFFF9500)
                else -> Color(0xFF34C759)
            }
            val headerBg = when {
                diagnosisError != null || diagnosisReport == null -> if (dark) Color(0xFF3E2F1B) else Color(0xFFFFF2DC)
                blockerCount > 0 -> if (dark) Color(0xFF381515) else Color(0xFFFDE4E4)
                activeCount > 0 -> if (dark) Color(0xFF3E2F1B) else Color(0xFFFFF2DC)
                else -> if (dark) Color(0xFF1B3B24) else Color(0xFFE4F8E9)
            }
            val headerTitleColor = if (dark) {
                Color.White
            } else {
                when {
                    diagnosisError != null || diagnosisReport == null -> Color(0xFF7A4A00)
                    blockerCount > 0 -> Color(0xFF8C1D18)
                    activeCount > 0 -> Color(0xFF7A4A00)
                    else -> Color(0xFF164A29)
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(cardShape)
                    .background(headerBg)
                    .border(1.dp, accentColor.copy(alpha = 0.35f), cardShape)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        painter = rememberSymbolPainter(
                            when {
                                diagnosisError != null || diagnosisReport == null -> MiuixIcons.Symbol.Error1
                                blockerCount > 0 -> MiuixIcons.Symbol.Close2
                                activeCount > 0 -> MiuixIcons.Symbol.Error1
                                else -> MiuixIcons.Symbol.Ok
                            }
                        ),
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(30.dp),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = when {
                                    diagnosisError != null -> "诊断未能完成"
                                    diagnosisReport == null -> "未获取到诊断结果"
                                    blockerCount > 0 -> "发现 $blockerCount 项阻止冻结原因"
                                    activeCount > 0 -> "发现 $activeCount 项活跃运行占用"
                                    else -> "未发现明确阻断项"
                                },
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = headerTitleColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            StatusTagMiuix(
                                label = stateLabel,
                                backgroundColor = accentColor.copy(alpha = 0.22f),
                                contentColor = accentColor,
                            )
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "$appName ($packageName) · UID $uid",
                            fontSize = 12.sp,
                            color = headerTitleColor.copy(alpha = 0.76f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FixedViewportDiagnosisBody(
    items: List<AppFreezeDiagnosisItem>,
    running: Boolean,
    buffering: Boolean,
    diagnosisError: String?,
    listState: androidx.compose.foundation.lazy.LazyListState,
    dark: Boolean,
    modifier: Modifier = Modifier,
) {
    val containerBg = if (dark) {
        colorScheme.surfaceContainer.copy(alpha = 0.72f)
    } else {
        colorScheme.surfaceVariant.copy(alpha = 0.36f)
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(containerBg)
            .border(0.8.dp, colorScheme.outline.copy(alpha = 0.16f), RoundedCornerShape(14.dp)),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (items.isNotEmpty()) {
                items(items, key = { it.code }) { item ->
                    DiagnosisItemCard(item = item, dark = dark)
                }
            } else if (!running && diagnosisError != null) {
                item(key = "diagnosis_error") {
                    Text(
                        text = diagnosisError,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(8.dp),
                    )
                }
            } else if (running && buffering) {
                item(key = "diagnosis_buffering") {
                    Text(
                        text = "正在采集系统侧实时状态…",
                        fontSize = 12.sp,
                        color = colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun DiagnosisItemCard(
    item: AppFreezeDiagnosisItem,
    dark: Boolean,
) {
    val badgeColor = when (item.severity) {
        DiagnosisSeverity.BLOCKER -> Color(0xFFFF3B30)
        DiagnosisSeverity.ACTIVE -> Color(0xFFFF9500)
        DiagnosisSeverity.INFO -> colorScheme.primary
    }
    val badgeLabel = when (item.severity) {
        DiagnosisSeverity.BLOCKER -> "阻断"
        DiagnosisSeverity.ACTIVE -> "活跃"
        DiagnosisSeverity.INFO -> "说明"
    }
    val cardBg = if (dark) {
        colorScheme.surfaceContainerHigh
    } else {
        colorScheme.surface.copy(alpha = 0.88f)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(cardBg)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StatusTagMiuix(
                label = badgeLabel,
                backgroundColor = badgeColor.copy(alpha = 0.2f),
                contentColor = badgeColor,
            )
            Text(
                text = item.title,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
        }
        Text(
            text = item.detail,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            color = colorScheme.onSurfaceVariantSummary,
        )
        if (!item.suggestion.isNullOrBlank()) {
            Text(
                text = "建议：${item.suggestion}",
                fontSize = 12.sp,
                lineHeight = 17.sp,
                fontWeight = FontWeight.Medium,
                color = badgeColor,
            )
        }
    }
}
