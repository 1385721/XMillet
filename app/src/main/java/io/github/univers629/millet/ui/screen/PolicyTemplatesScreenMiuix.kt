package io.github.univers629.millet.ui.screen
import io.github.univers629.millet.ui.util.GlassOverlayListPopup
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import io.github.univers629.millet.ui.util.PopupBackdropHolder
import io.github.univers629.millet.ui.util.MilletTopAppBar
import io.github.univers629.millet.ui.util.BarIconButton
import io.github.univers629.millet.ui.util.LazySheetMount
import io.github.univers629.millet.ui.util.rememberSheetProgressiveBlur
import io.github.univers629.millet.ui.util.sheetScrollOffsetPx

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.maxLengthTrim
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.univers629.millet.core.OomProtectLevel
import io.github.univers629.millet.core.PolicyFlag
import io.github.univers629.millet.core.PolicyRules
import io.github.univers629.millet.core.PolicyTemplate
import io.github.univers629.millet.core.PolicyTemplateCodec
import io.github.univers629.millet.ui.component.AppIconImage
import io.github.univers629.millet.ui.component.DropdownItem
import io.github.univers629.millet.ui.component.FlatSquircleRowCard
import io.github.univers629.millet.ui.component.ListPopupDefaults
import io.github.univers629.millet.ui.component.MiuixConfirmDialog
import io.github.univers629.millet.ui.component.StatusTagMiuix
import io.github.univers629.millet.ui.component.WarningCard
import io.github.univers629.millet.ui.component.WarningLevel
import io.github.univers629.millet.ui.component.rememberListRevealAlpha
import io.github.univers629.millet.ui.component.rememberTransitionSettledListReady
import io.github.univers629.millet.ui.di.appUiContainer
import io.github.univers629.millet.ui.theme.LocalEnableBlur
import io.github.univers629.millet.ui.util.BlurredBar
import io.github.univers629.millet.ui.util.PolicyMembershipSnapshot
import io.github.univers629.millet.ui.util.PolicyTemplateApplier
import io.github.univers629.millet.ui.util.rememberBlurBackdrop
import io.github.univers629.millet.ui.util.rememberNeedsTopBarBackdrop
import io.github.univers629.millet.ui.vm.PolicyTemplateDetailViewModel
import io.github.univers629.millet.ui.vm.PolicyTemplatesViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import io.github.univers629.millet.ui.util.ListPopupColumn
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.PopupPositionProvider
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.ListView
import top.yukonga.miuix.kmp.icon.symbol.MoreCircle
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.LocalDismissState
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.derivedStateOf
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop

// ============================================================================================
// 通用二级页骨架
// ============================================================================================

/**
 * 策略相关二级页的统一骨架：毛玻璃顶栏 + 返回键 + 可滚动列表。
 *
 * 与 `AppProfileScreenMiuix` 的结构保持一致，转场与侧滑返回仍由宿主的 `NavDisplay` 负责。
 */
@Composable
internal fun PolicySubPageScaffold(
    title: String,
    onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    bottomContent: (@Composable (backdrop: Backdrop, contentUnderTopBar: Boolean) -> Unit)? = null,
    content: LazyListScope.() -> Unit,
) {
    val scrollBehavior = MiuixScrollBehavior()
    val subPageListState = rememberLazyListState()
    // 这一页内容常不满一屏，列表本身滚不动；此时「正在拖动」是页面唯一能提供的重叠信号，
    // 与 OOBE 权限页同一套兜底：已滚过顶部 || 正在拖动，静止时仍是纯图标。
    // 但只认「向上推内容」这一侧：下拉（含顶部回弹）时顶栏按钮不该浮起圆形液态玻璃。
    // 方向由挂在列表上的探针从 nested scroll 的 preScroll 里读，探针只观察不消费。
    var dragUp by remember { mutableStateOf(false) }
    val dragDirectionProbe = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput) {
                    if (available.y < 0f) dragUp = true else if (available.y > 0f) dragUp = false
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset = Offset.Zero
        }
    }
    val contentScrolled = {
        subPageListState.canScrollBackward || (subPageListState.isScrollInProgress && dragUp)
    }
    val enableBlur = LocalEnableBlur.current
    val backdrop = rememberBlurBackdrop(enableBlur)
    val blurActive = backdrop != null
    val barColor = if (blurActive) Color.Transparent else colorScheme.surface
    val fallbackTabBackdrop = if (bottomContent != null && backdrop == null) rememberLayerBackdrop() else null
    val captureBackdrop = rememberNeedsTopBarBackdrop(
        backdrop = backdrop,
        listState = subPageListState,
        scrollBehavior = scrollBehavior,
        overlayActive = subPageListState.isScrollInProgress && dragUp,
    )

    Scaffold(
        topBar = {
            BlurredBar(backdrop, blurActive) {
                MilletTopAppBar(
                    color = barColor,
                    title = title,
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
                    },
                    actions = actions,
                    scrollBehavior = scrollBehavior,
                    contentScrolledSignal = contentScrolled,
                    bottomContent = {
                        if (bottomContent != null) {
                            val contentUnderTopBar by remember(subPageListState) {
                                derivedStateOf { contentScrolled() }
                            }
                            val tabBackdrop = backdrop ?: fallbackTabBackdrop!!
                            bottomContent.invoke(tabBackdrop, blurActive && contentUnderTopBar)
                        }
                    },
                )
            }
        },
        contentWindowInsets = WindowInsets.systemBars.add(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal)
    ) { innerPadding ->
        Box(modifier = if (captureBackdrop && backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier) {
            LazyColumn(
                state = subPageListState,
                modifier = Modifier
                    .fillMaxHeight()
                    .padding(top = 12.dp)
                    .scrollEndHaptic()
                    .overScrollVertical()
                    .nestedScroll(scrollBehavior.nestedScrollConnection)
                    // 探针放在链条最内层：先于任何父级消费看到完整的用户位移，方向判断不受 overscroll /
                    // scrollBehavior 的消费影响；它自身不消费（全部返回 Offset.Zero）。
                    .nestedScroll(dragDirectionProbe),
                contentPadding = innerPadding,
                overscrollEffect = null
            ) {
                content()
                item(key = "policy_sub_page_bottom") {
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
}

/** 应用行：图标 + 名称 + 副标题 + 可选尾随内容，策略页内统一使用。 */
@Composable
internal fun PolicyAppRowCard(
    app: InstalledAppUiModel,
    subtitle: String,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val cardModifier = modifier
        .fillMaxWidth()
        .padding(horizontal = 12.dp)
        .padding(bottom = 10.dp)
    val cardMargin = PaddingValues(start = 12.dp, end = 8.dp, top = 10.dp, bottom = 10.dp)
    val rowContent: @Composable () -> Unit = {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AppIconImage(
                iconSource = app.iconSource,
                label = app.appName,
                modifier = Modifier
                    .padding(end = 12.dp)
                    .size(42.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = app.appName,
                        fontWeight = FontWeight(550),
                        color = colorScheme.onSurface,
                        maxLines = 1,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (app.isDualApp) {
                        Spacer(Modifier.width(6.dp))
                        StatusTagMiuix(
                            label = "双开",
                            backgroundColor = colorScheme.tertiaryContainer,
                            contentColor = colorScheme.onTertiaryContainer
                        )
                    }
                }
                Text(
                    text = subtitle,
                    fontSize = 12.sp,
                    color = colorScheme.onSurfaceVariantSummary,
                    maxLines = 1
                )
            }
            trailing()
        }
    }
    FlatSquircleRowCard(
        modifier = cardModifier,
        onClick = onClick,
        insideMargin = cardMargin,
    ) {
        rowContent()
    }
}

private fun policyStateLabel(
    flags: Set<PolicyFlag>,
    oomLevel: OomProtectLevel,
    templates: List<PolicyTemplate>,
): String {
    if (flags.isEmpty()) return if (oomLevel == OomProtectLevel.OFF) "未配置" else "仅后台留存（${oomLevel.shortLabel}）"
    val matched = templates.firstOrNull { it.matches(flags, oomLevel) }
    return if (matched != null) {
        "当前：${matched.name}"
    } else {
        "当前：自定义组合（${PolicyFlag.describe(flags, oomLevel.takeIf { it != OomProtectLevel.OFF })}）"
    }
}

private fun oomTemplateLabel(level: OomProtectLevel?): String = when (level) {
    null -> "不改动"
    OomProtectLevel.OFF -> OomProtectLevel.OFF.label
    OomProtectLevel.MODERATE -> OomProtectLevel.MODERATE.shortLabel
    OomProtectLevel.STRONG -> OomProtectLevel.STRONG.shortLabel
}

private fun applyResultMessage(
    describeChanged: (Int) -> String,
    result: PolicyTemplateApplier.Result,
): String = buildString {
    append(describeChanged(result.changed))
    if (result.unchanged > 0) append("，${result.unchanged} 个无需变更")
    if (result.skipped > 0) append("，${result.skipped} 个不受模块管理已跳过")
    if (result.pendingBatterySync > 0) append("；正在后台同步 ${result.pendingBatterySync} 个应用的系统省电策略")
}

// ============================================================================================
// 模板总览页
// ============================================================================================

/**
 * 策略模板总览页入口：连接 [PolicyTemplatesViewModel] 与纯展示 [PolicyTemplatesContent]。
 */
@Composable
fun PolicyTemplatesRoute(
    onBack: () -> Unit,
    onOpenTemplate: (String) -> Unit,
) {
    val context = LocalContext.current
    val container = remember(context) { context.appUiContainer }
    val vm: PolicyTemplatesViewModel = viewModel {
        PolicyTemplatesViewModel(
            policyRepo = container.policyRepository,
            runtimeRepo = container.runtimeAndAppsRepository,
        )
    }
    val uiState by vm.uiState.collectAsStateWithLifecycle()

    PolicyTemplatesContent(
        templates = uiState.templates,
        usageByTemplate = uiState.usageByTemplate,
        onBack = onBack,
        onOpenTemplate = onOpenTemplate,
        onSaveNewTemplate = { name, flags, oomLevel ->
            val saved = vm.createCustomTemplate(name, flags, oomLevel)
            if (saved != null) {
                Toast.makeText(context, "已创建模板「${saved.name}」", Toast.LENGTH_SHORT).show()
                onOpenTemplate(saved.id)
            } else {
                Toast.makeText(context, "模板保存失败：名称或策略组合无效", Toast.LENGTH_SHORT).show()
            }
        },
    )
}

@Composable
fun PolicyTemplatesContent(
    templates: List<PolicyTemplate>,
    usageByTemplate: Map<String, Int>,
    onBack: () -> Unit,
    onOpenTemplate: (String) -> Unit,
    onSaveNewTemplate: (name: String, flags: Set<PolicyFlag>, oomLevel: OomProtectLevel?) -> Unit,
) {
    var showEditor by remember { mutableStateOf(false) }
    val builtInTemplates = remember(templates) { templates.filter { it.builtIn } }
    val customTemplates = remember(templates) { templates.filterNot { it.builtIn } }

    PolicySubPageScaffold(
        title = "策略模板",
        onBack = onBack,
        actions = {
            BarIconButton(
                icon = MiuixIcons.Symbol.Add,
                contentDescription = "新建自定义模板",
                onClick = { showEditor = true },
            )
        }
    ) {
        item(key = "presets") {
            SmallTitle(text = "预设模板")
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp)
            ) {
                builtInTemplates.forEach { template ->
                    TemplateArrowRow(
                        template = template,
                        usage = usageByTemplate[template.id] ?: 0,
                        onClick = { onOpenTemplate(template.id) }
                    )
                }
            }
        }

        item(key = "customs") {
            SmallTitle(text = "自定义模板")
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp)
            ) {
                customTemplates.forEach { template ->
                    TemplateArrowRow(
                        template = template,
                        usage = usageByTemplate[template.id] ?: 0,
                        onClick = { onOpenTemplate(template.id) }
                    )
                }
                ArrowPreference(
                    startAction = {
                        Icon(
                            painter = rememberSymbolPainter(MiuixIcons.Symbol.Add),
                            contentDescription = null,
                            modifier = Modifier
                                .padding(end = 8.dp)
                                .size(24.dp),
                            tint = colorScheme.primary
                        )
                    },
                    title = "新建自定义模板",
                    summary = "命名并勾选需要的策略，之后可批量套用到应用",
                    onClick = { showEditor = true }
                )
            }
        }
    }

    PolicyTemplateEditorSheet(
        show = showEditor,
        initial = null,
        existingTemplates = templates,
        onDismiss = { showEditor = false },
        onSave = { name, flags, oomLevel ->
            showEditor = false
            onSaveNewTemplate(name, flags, oomLevel)
        }
    )
}

@Composable
private fun TemplateArrowRow(
    template: PolicyTemplate,
    usage: Int,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = rememberSymbolPainter(MiuixIcons.Symbol.ListView),
            contentDescription = null,
            modifier = Modifier
                .padding(end = 16.dp)
                .size(24.dp),
            tint = colorScheme.onBackground,
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = template.name,
                    fontSize = MiuixTheme.textStyles.headline1.fontSize,
                    fontWeight = FontWeight.Medium,
                    color = colorScheme.onSurface,
                    maxLines = 1,
                    modifier = Modifier.weight(1f, fill = false),
                )
                template.badge?.let { badge ->
                    StatusTagMiuix(
                        label = badge,
                        backgroundColor = colorScheme.primaryContainer,
                        contentColor = colorScheme.onPrimaryContainer,
                        fontSize = 10.sp,
                    )
                }
            }
            Text(
                text = PolicyFlag.describe(template.flags, template.oomLevel),
                fontSize = MiuixTheme.textStyles.body2.fontSize,
                color = colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Text(
            text = if (usage > 0) "$usage 个应用" else "未使用",
            fontSize = 13.sp,
            color = if (usage > 0) colorScheme.primary else colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.padding(end = 4.dp),
        )
        Icon(
            painter = rememberSymbolPainter(MiuixIcons.Symbol.ChevronForward),
            contentDescription = null,
            tint = colorScheme.onSurfaceVariantActions,
            modifier = Modifier.size(16.dp),
        )
    }
}

// ============================================================================================
// 模板子页面
// ============================================================================================

/**
 * 策略模板详情页入口：连接按 `templateId` 作用域化的 [PolicyTemplateDetailViewModel]。
 */
@Composable
fun PolicyTemplateDetailRoute(
    templateId: String,
    onBack: () -> Unit,
    onOpenAppProfile: (InstalledAppUiModel) -> Unit,
) {
    val context = LocalContext.current
    val container = remember(context) { context.appUiContainer }
    val vm: PolicyTemplateDetailViewModel = viewModel(key = templateId) {
        PolicyTemplateDetailViewModel(
            templateId = templateId,
            policyRepo = container.policyRepository,
            runtimeRepo = container.runtimeAndAppsRepository,
        )
    }
    val uiState by vm.uiState.collectAsStateWithLifecycle()

    PolicyTemplateDetailContent(
        template = uiState.template,
        allTemplates = uiState.allTemplates,
        apps = uiState.apps,
        snapshot = uiState.snapshot,
        users = uiState.users,
        onBack = onBack,
        onOpenAppProfile = onOpenAppProfile,
        onApplyFlags = { targets, flags, oomLevel -> vm.applyTemplate(context, targets, flags, oomLevel) },
        onSaveTemplate = vm::saveCustomTemplate,
        onDeleteTemplate = vm::deleteCustomTemplate,
    )
}

@Composable
private fun PolicyTemplateDetailContent(
    template: PolicyTemplate?,
    allTemplates: List<PolicyTemplate>,
    apps: List<InstalledAppUiModel>,
    snapshot: PolicyMembershipSnapshot,
    users: List<InstalledAppUiModel>,
    onBack: () -> Unit,
    onOpenAppProfile: (InstalledAppUiModel) -> Unit,
    onApplyFlags: (List<InstalledAppUiModel>, Set<PolicyFlag>, OomProtectLevel?) -> PolicyTemplateApplier.Result,
    onSaveTemplate: (name: String, flags: Set<PolicyFlag>, oomLevel: OomProtectLevel?) -> PolicyTemplate?,
    onDeleteTemplate: () -> Unit,
) {
    val context = LocalContext.current

    if (template == null) {
        PolicySubPageScaffold(title = "策略模板", onBack = onBack) {
            item(key = "missing") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    onClick = onBack,
                    showIndication = true
                ) {
                    BasicComponent(
                        title = "模板不存在",
                        summary = "该自定义模板可能已被删除，点击返回"
                    )
                }
            }
        }
        return
    }

    var showPicker by remember { mutableStateOf(false) }
    var showEditor by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var pendingRemoval by remember { mutableStateOf<List<InstalledAppUiModel>?>(null) }
    var pendingResync by remember { mutableStateOf<Triple<List<InstalledAppUiModel>, Set<PolicyFlag>, OomProtectLevel?>?>(null) }
    val usersReady = rememberTransitionSettledListReady()
    val usersAlpha = rememberListRevealAlpha(usersReady)

    fun applyTo(
        targets: List<InstalledAppUiModel>,
        flags: Set<PolicyFlag>,
        oomLevel: OomProtectLevel?,
        describeChanged: (Int) -> String,
    ) {
        if (targets.isEmpty()) return
        val result = onApplyFlags(targets, flags, oomLevel)
        Toast.makeText(context, applyResultMessage(describeChanged, result), Toast.LENGTH_LONG).show()
    }

    PolicySubPageScaffold(
        title = template.name,
        onBack = onBack,
        actions = {
            if (!template.builtIn) {
                val showTopPopup = remember { mutableStateOf(false) }
                BarIconButton(
                    icon = MiuixIcons.Symbol.MoreCircle,
                    contentDescription = "模板操作",
                    onClick = { showTopPopup.value = true },
                    holdDownState = showTopPopup.value,
                )
                GlassOverlayListPopup(
                    show = showTopPopup.value,
                    popupPositionProvider = ListPopupDefaults.MenuPositionProvider,
                    alignment = PopupPositionProvider.Align.TopEnd,
                    onDismissRequest = { showTopPopup.value = false },
                    content = {
                        ListPopupColumn {
                            val items = listOf("编辑模板", "删除模板")
                            items.forEachIndexed { idx, text ->
                                DropdownItem(
                                    text = text,
                                    optionSize = items.size,
                                    index = idx,
                                    onSelectedIndexChange = {
                                        showTopPopup.value = false
                                        when (idx) {
                                            0 -> showEditor = true
                                            1 -> showDeleteConfirm = true
                                        }
                                    }
                                )
                            }
                        }
                    }
                )
            }
        }
    ) {
        // 1. 模板头部
        item(key = "header") {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp),
                insideMargin = PaddingValues(16.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(colorScheme.secondaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = rememberSymbolPainter(MiuixIcons.Symbol.ListView),
                            contentDescription = null,
                            tint = colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = template.name,
                                fontSize = 17.sp,
                                fontWeight = FontWeight(600),
                                color = colorScheme.onSurface,
                                maxLines = 1,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            template.badge?.let { badge ->
                                StatusTagMiuix(
                                    label = badge,
                                    backgroundColor = colorScheme.primaryContainer,
                                    contentColor = colorScheme.onPrimaryContainer,
                                    fontSize = 10.sp,
                                )
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            StatusTagMiuix(
                                label = if (template.builtIn) "预设" else "自定义",
                                backgroundColor = colorScheme.secondaryContainer,
                                contentColor = colorScheme.onSecondaryContainer
                            )
                            StatusTagMiuix(
                                label = "${users.size} 个应用在用",
                                backgroundColor = if (users.isEmpty()) Color.Transparent else colorScheme.primary,
                                contentColor = if (users.isEmpty()) colorScheme.onSurfaceVariantSummary else colorScheme.onPrimary,
                                borderColor = if (users.isEmpty()) colorScheme.outline else null
                            )
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = template.description,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    color = colorScheme.onSurfaceVariantSummary
                )
            }
        }

        // 2. 风险提示
        item(key = "warnings") {
            if (PolicyFlag.WHITE in template.flags) {
                WarningCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                    message = "套用后主用户应用会同步把系统省电策略设为无限制；移除或改套其他模板时恢复为智能推荐。需要模块在线或 Root 授权，失败会自动回滚。",
                    level = WarningLevel.Notice
                )
            }
            if (PolicyFlag.IGNORE_NETWORK_WAKE in template.flags) {
                WarningCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                    message = "该模板包含「忽略网络唤醒」：冻结会保持到手动打开，聊天类应用的消息会明显延迟。",
                    level = WarningLevel.Notice
                )
            }
        }

        // 3. 包含的策略
        item(key = "flags") {
            SmallTitle(text = "包含的策略")
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 6.dp)
            ) {
                PolicyFlag.entries.forEach { flag ->
                    val on = flag in template.flags
                    BasicComponent(
                        title = flag.label,
                        summary = flag.summary,
                        endActions = {
                            StatusTagMiuix(
                                label = if (on) "开启" else "关闭",
                                backgroundColor = if (on) colorScheme.primary else Color.Transparent,
                                contentColor = if (on) colorScheme.onPrimary else colorScheme.onSurfaceVariantSummary,
                                borderColor = if (on) null else colorScheme.outline,
                                fontSize = 10.sp
                            )
                        }
                    )
                }
                BasicComponent(
                    title = "后台留存优先级",
                    summary = if (template.oomLevel == null) {
                        "套用时保留应用原有的后台留存优先级"
                    } else {
                        "套用时将冻结态后台留存优先级设为「${oomTemplateLabel(template.oomLevel)}」"
                    },
                    endActions = {
                        val specifiesOom = template.oomLevel != null
                        StatusTagMiuix(
                            label = oomTemplateLabel(template.oomLevel),
                            backgroundColor = if (specifiesOom) colorScheme.secondaryContainer else Color.Transparent,
                            contentColor = if (specifiesOom) colorScheme.onSecondaryContainer else colorScheme.onSurfaceVariantSummary,
                            borderColor = if (specifiesOom) null else colorScheme.outline,
                            fontSize = 10.sp
                        )
                    }
                )
            }
            Text(
                text = "套用时，标为「关闭」的策略会从应用上移除。",
                fontSize = 12.sp,
                color = colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp)
            )
            Spacer(Modifier.height(8.dp))
        }

        // 4. 批量操作
        item(key = "actions") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                TextButton(
                    text = "全部移除",
                    onClick = { pendingRemoval = users },
                    enabled = users.isNotEmpty(),
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = { showPicker = true },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColorsPrimary()
                ) {
                    Text(
                        text = "批量套用",
                        color = colorScheme.onPrimary,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // 5. 正在使用的应用
        item(key = "users_title") {
            SmallTitle(text = "正在使用 (${users.size})")
        }
        if (!usersReady) {
            // 转场期间暂不渲染下方应用行，落定后整批淡入。
        } else if (users.isEmpty()) {
            item(key = "users_empty") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    onClick = { showPicker = true },
                    showIndication = true
                ) {
                    BasicComponent(
                        title = "暂无应用使用此模板",
                        summary = "点击选择应用并一键套用"
                    )
                }
            }
        } else {
            items(
                items = users,
                key = { "user:${it.packageName}:${it.uid}" },
                contentType = { "template_user_card" },
            ) { app ->
                PolicyAppRowCard(
                    app = app,
                    subtitle = if (app.isDualApp) "${app.packageName} · UID ${app.uid}" else app.packageName,
                    onClick = { onOpenAppProfile(app) },
                    modifier = Modifier.graphicsLayer { alpha = usersAlpha.value },
                    trailing = {
                        IconButton(
                            onClick = { pendingRemoval = listOf(app) },
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                painter = rememberSymbolPainter(MiuixIcons.Symbol.Close1),
                                contentDescription = "移除策略",
                                tint = colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                )
            }
        }
    }

    PolicyAppPickerSheet(
        show = showPicker,
        template = template,
        apps = apps,
        snapshot = snapshot,
        templates = allTemplates,
        onDismiss = { showPicker = false },
        onConfirm = { selected ->
            showPicker = false
            applyTo(selected, template.flags, template.oomLevel) { "已将「${template.name}」套用到 $it 个应用" }
        }
    )

    PolicyTemplateEditorSheet(
        show = showEditor,
        initial = template,
        existingTemplates = allTemplates,
        onDismiss = { showEditor = false },
        onSave = { name, flags, oomLevel ->
            showEditor = false
            val previousUsers = users
            val saved = onSaveTemplate(name, flags, oomLevel)
            if (saved == null) {
                Toast.makeText(context, "模板保存失败：名称或策略组合无效", Toast.LENGTH_SHORT).show()
            } else {
                if ((saved.flags != template.flags || saved.oomLevel != template.oomLevel) && previousUsers.isNotEmpty()) {
                    // 组合变了：已套用旧组合的应用不会自动跟随，交给用户决定是否同步。
                    pendingResync = Triple(previousUsers, saved.flags, saved.oomLevel)
                } else {
                    Toast.makeText(context, "模板已保存", Toast.LENGTH_SHORT).show()
                }
            }
        }
    )

    val removal = pendingRemoval
    MiuixConfirmDialog(
        show = removal != null,
        title = "移除策略",
        message = buildString {
            append("将关闭 ${removal?.size ?: 0} 个应用的全部 8 项策略，恢复为未配置状态。")
            if (template.oomLevel != null && template.oomLevel != OomProtectLevel.OFF) {
                append("后台留存优先级也会恢复为默认。")
            }
            if (PolicyFlag.WHITE in template.flags) append("主用户应用的系统省电策略会恢复为智能推荐。")
        },
        confirmText = "移除",
        onConfirm = {
            val targets = removal.orEmpty()
            pendingRemoval = null
            val resetOom = if (template.oomLevel != null && template.oomLevel != OomProtectLevel.OFF) {
                OomProtectLevel.OFF
            } else {
                null
            }
            applyTo(targets, emptySet(), resetOom) { "已移除 $it 个应用的全部策略" }
        },
        onDismiss = { pendingRemoval = null }
    )

    val resync = pendingResync
    MiuixConfirmDialog(
        show = resync != null,
        title = "同步到已套用的应用？",
        message = "模板组合已变更。是否把新组合同步到之前使用该模板的 ${resync?.first?.size ?: 0} 个应用？不同步则它们保持原状态。",
        confirmText = "同步",
        dismissText = "暂不",
        onConfirm = {
            val pending = resync
            pendingResync = null
            if (pending != null) {
                applyTo(pending.first, pending.second, pending.third) { "已将新组合同步到 $it 个应用" }
            }
        },
        onDismiss = { pendingResync = null }
    )

    MiuixConfirmDialog(
        show = showDeleteConfirm,
        title = "删除模板",
        message = "删除「${template.name}」不会改动已套用应用的策略，它们之后会显示为自定义组合。",
        confirmText = "删除",
        onConfirm = {
            showDeleteConfirm = false
            onDeleteTemplate()
            onBack()
        },
        onDismiss = { showDeleteConfirm = false }
    )
}

// ============================================================================================
// 编辑器 BottomSheet
// ============================================================================================

/**
 * 自定义模板编辑器。
 *
 * 开关联动全部经由 [PolicyRules.toggle]，与应用配置页逐条一致；依附强制冻结的三项
 * 在强制冻结关闭时禁用，和配置页的折叠区行为对应。
 */
@Composable
internal fun PolicyTemplateEditorSheet(
    show: Boolean,
    initial: PolicyTemplate?,
    existingTemplates: List<PolicyTemplate>,
    onDismiss: () -> Unit,
    onSave: (name: String, flags: Set<PolicyFlag>, oomLevel: OomProtectLevel?) -> Unit,
) {
    LazySheetMount(show = show) { onDismissFinished ->
        PolicyTemplateEditorSheetMounted(
            show = show,
            initial = initial,
            existingTemplates = existingTemplates,
            onDismiss = onDismiss,
            onDismissFinished = onDismissFinished,
            onSave = onSave,
        )
    }
}

@Composable
private fun PolicyTemplateEditorSheetMounted(
    show: Boolean,
    initial: PolicyTemplate?,
    existingTemplates: List<PolicyTemplate>,
    onDismiss: () -> Unit,
    onDismissFinished: () -> Unit,
    onSave: (name: String, flags: Set<PolicyFlag>, oomLevel: OomProtectLevel?) -> Unit,
) {
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var flags by remember { mutableStateOf(initial?.flags.orEmpty()) }
    var oomLevel by remember { mutableStateOf(initial?.oomLevel) }
    LaunchedEffect(show, initial?.id) {
        if (show) {
            name = initial?.name.orEmpty()
            flags = initial?.flags.orEmpty()
            oomLevel = initial?.oomLevel
        }
    }

    val effectiveOom = if (PolicyFlag.WHITE in flags && oomLevel != null && oomLevel != OomProtectLevel.OFF) {
        OomProtectLevel.OFF
    } else {
        oomLevel
    }
    val trimmed = name.trim()
    val others = existingTemplates.filter { it.id != initial?.id }
    val duplicateName = others.firstOrNull { it.name == trimmed }
    val sameCombo = others.firstOrNull { flags.isNotEmpty() && it.flags == flags && it.oomLevel == effectiveOom }
    val blockingError = when {
        trimmed.isEmpty() -> "请输入模板名称"
        duplicateName != null -> "名称与「${duplicateName.name}」重复"
        flags.isEmpty() -> "至少开启一项策略"
        else -> null
    }
    val navBottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() +
        WindowInsets.captionBar.asPaddingValues().calculateBottomPadding()
    val scrollState = rememberScrollState()
    LaunchedEffect(show) {
        if (show) scrollState.scrollTo(0)
    }
    val backdrop = PopupBackdropHolder.current
    val progressiveBlur = rememberSheetProgressiveBlur(backdrop)

    GlassBottomSheet(
        backdrop = backdrop,
        show = show,
        title = if (initial == null) "新建自定义模板" else "编辑模板",
        insideMargin = DpSize(16.dp, 0.dp),
        progressiveBlur = progressiveBlur,
        scrollOffset = { scrollState.value.toFloat() },
        onDismissRequest = onDismiss,
        onDismissFinished = onDismissFinished,
    ) { innerPadding ->
        val dismissState = LocalDismissState.current
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = navBottomPadding + 16.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(scrollState)
                    .padding(innerPadding)
            ) {
                TemplateNameField(
                    value = name,
                    onValueChange = { name = it }
                )
                SmallTitle(text = "冻结豁免与保活")
                Card(modifier = Modifier.fillMaxWidth()) {
                    listOf(
                        PolicyFlag.WHITE,
                        PolicyFlag.MESSAGE,
                        PolicyFlag.NOT_FREEZE_FGS,
                        PolicyFlag.DOWNLOAD_PROTECT,
                    ).forEach { flag ->
                        SwitchPreference(
                            title = flag.label,
                            summary = flag.summary,
                            checked = flag in flags,
                            onCheckedChange = { checked ->
                                val nextFlags = PolicyRules.toggle(flags, flag, checked)
                                flags = nextFlags
                                if (PolicyFlag.WHITE in nextFlags && oomLevel != null && oomLevel != OomProtectLevel.OFF) {
                                    oomLevel = OomProtectLevel.OFF
                                }
                            }
                        )
                    }
                }
                SmallTitle(text = "强力冻结与唤醒压制")
                Card(modifier = Modifier.fillMaxWidth()) {
                    listOf(
                        PolicyFlag.FORCE_FREEZE,
                        PolicyFlag.BLOCK_THAW,
                        PolicyFlag.FORBID_SYNC,
                        PolicyFlag.IGNORE_NETWORK_WAKE,
                    ).forEach { flag ->
                        val enabled = !flag.dependsOnForceFreeze || PolicyFlag.FORCE_FREEZE in flags
                        SwitchPreference(
                            title = flag.label,
                            summary = flag.summary,
                            checked = flag in flags,
                            enabled = enabled,
                            onCheckedChange = { checked -> flags = PolicyRules.toggle(flags, flag, checked) }
                        )
                    }
                }
                SmallTitle(text = "后台留存优先级（可选）")
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    insideMargin = PaddingValues(12.dp),
                ) {
                    val oomChoices: List<Pair<OomProtectLevel?, String>> = listOf(
                        null to "不改动",
                        OomProtectLevel.OFF to OomProtectLevel.OFF.label,
                        OomProtectLevel.MODERATE to OomProtectLevel.MODERATE.label,
                        OomProtectLevel.STRONG to OomProtectLevel.STRONG.label,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        for ((choice, label) in oomChoices) {
                            val allowed = PolicyFlag.WHITE !in flags || choice == null || choice == OomProtectLevel.OFF
                            PickerChip(
                                text = label,
                                selected = effectiveOom == choice,
                                onClick = { if (allowed) oomLevel = choice }
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = if (PolicyFlag.WHITE in flags) {
                            "免冻白名单应用不进入冻结态，无法设置中/高后台留存优先级"
                        } else {
                            "选「不改动」时，套用模板会保留每个应用原有的后台留存优先级"
                        },
                        fontSize = 11.sp,
                        color = colorScheme.onSurfaceVariantSummary,
                    )
                }
                Spacer(Modifier.height(6.dp))
            }
            val hint = when {
                blockingError != null -> blockingError
                sameCombo != null -> "与「${sameCombo.name}」组合相同，套用效果一致"
                initial != null && (flags != initial.flags || effectiveOom != initial.oomLevel) ->
                    "修改组合后，可选择是否同步到已套用的应用"
                else -> "已选：${PolicyFlag.describe(flags, effectiveOom)}"
            }
            Text(
                text = hint,
                fontSize = 12.sp,
                color = if (blockingError != null) colorScheme.error else colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 10.dp)
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                TextButton(
                    text = "取消",
                    onClick = {
                        onDismiss()
                        dismissState?.invoke()
                    },
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    text = "保存",
                    onClick = {
                        onSave(trimmed, flags, effectiveOom)
                        dismissState?.invoke()
                    },
                    enabled = blockingError == null,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary()
                )
            }
        }
    }
}

@Composable
private fun TemplateNameField(
    value: String,
    onValueChange: (String) -> Unit,
) {
    // 输入框自己持有文本，外层 value 只在外部重置（切换模板/重新打开）时同步进来
    val state = rememberTextFieldState(value)
    LaunchedEffect(value) {
        if (state.text.toString() != value) state.setTextAndPlaceCursorAtEnd(value)
    }
    LaunchedEffect(state) {
        snapshotFlow { state.text.toString() }.collect { onValueChange(it) }
    }
    BasicTextField(
        state = state,
        lineLimits = TextFieldLineLimits.SingleLine,
        // 长度上限交给输入变换，超出部分直接截断而不是让调用方再 take 一次
        inputTransformation = InputTransformation.maxLengthTrim(PolicyTemplateCodec.MAX_NAME_LENGTH),
        textStyle = TextStyle(
            fontWeight = FontWeight.Medium,
            fontSize = 16.sp,
            color = colorScheme.onSurface
        ),
        cursorBrush = SolidColor(colorScheme.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .heightIn(min = 48.dp)
            .background(colorScheme.surfaceContainerHigh, RoundedCornerShape(14.dp)),
        decorator = TextFieldDecorator { innerTextField ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (state.text.isEmpty()) {
                    Text(
                        text = "模板名称（最多 ${PolicyTemplateCodec.MAX_NAME_LENGTH} 字）",
                        fontSize = 15.sp,
                        color = colorScheme.onSurfaceVariantSummary
                    )
                }
                innerTextField()
            }
        }
    )
}

// ============================================================================================
// 应用选择 BottomSheet
// ============================================================================================

@Composable
private fun PolicyAppPickerSheet(
    show: Boolean,
    template: PolicyTemplate,
    apps: List<InstalledAppUiModel>,
    snapshot: PolicyMembershipSnapshot,
    templates: List<PolicyTemplate>,
    onDismiss: () -> Unit,
    onConfirm: (List<InstalledAppUiModel>) -> Unit,
) {
    LazySheetMount(show = show) { onDismissFinished ->
        PolicyAppPickerSheetMounted(
            show = show,
            template = template,
            apps = apps,
            snapshot = snapshot,
            templates = templates,
            onDismiss = onDismiss,
            onDismissFinished = onDismissFinished,
            onConfirm = onConfirm,
        )
    }
}

@Composable
private fun PolicyAppPickerSheetMounted(
    show: Boolean,
    template: PolicyTemplate,
    apps: List<InstalledAppUiModel>,
    snapshot: PolicyMembershipSnapshot,
    templates: List<PolicyTemplate>,
    onDismiss: () -> Unit,
    onDismissFinished: () -> Unit,
    onConfirm: (List<InstalledAppUiModel>) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var includeSystem by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    LaunchedEffect(show) {
        if (show) {
            query = ""
            selected = emptySet()
        }
    }

    // 全部可套用对象（不含已处于该组合的应用）；按搜索词切换时不丢失此前勾选项。
    val allEligible = remember(apps, snapshot, template) {
        apps.asSequence()
            .filter { PolicyTemplateApplier.isTargetable(it) }
            .map { Triple(it, snapshot.flagsOf(it), snapshot.oomLevelOf(it)) }
            .filter { (_, flags, oom) -> !template.matches(flags, oom) }
            .sortedWith(
                compareByDescending<Triple<InstalledAppUiModel, Set<PolicyFlag>, OomProtectLevel>> {
                    it.second.isNotEmpty()
                }
                    .thenBy { it.first.appName.lowercase() }
                    .thenBy { it.first.isDualApp }
            )
            .toList()
    }
    // 当前列表可见候选：系统应用默认隐藏，但已有配置的始终可见。
    val candidates = remember(allEligible, query, includeSystem) {
        val q = query.trim().lowercase()
        allEligible.filter { (app, flags, _) ->
            (includeSystem || !app.isSystem || flags.isNotEmpty()) &&
                (q.isEmpty() ||
                    app.appName.lowercase().contains(q) ||
                    app.packageName.lowercase().contains(q))
        }
    }
    val keyOf: (InstalledAppUiModel) -> String = { "${it.packageName}:${it.uid}" }
    val chosenApps = remember(allEligible, selected) {
        allEligible.map { it.first }.filter { keyOf(it) in selected }
    }
    val listMaxHeight = (LocalConfiguration.current.screenHeightDp * 0.5f).dp
    val navBottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() +
        WindowInsets.captionBar.asPaddingValues().calculateBottomPadding()
    val listState = rememberLazyListState()
    LaunchedEffect(show) {
        if (show) listState.scrollToItem(0)
    }
    val backdrop = PopupBackdropHolder.current
    val progressiveBlur = rememberSheetProgressiveBlur(backdrop)

    GlassBottomSheet(
        backdrop = backdrop,
        show = show,
        title = "套用「${template.name}」",
        insideMargin = DpSize(16.dp, 0.dp),
        progressiveBlur = progressiveBlur,
        scrollOffset = { if (candidates.isEmpty()) 0f else listState.sheetScrollOffsetPx() },
        headerBottomContent = {
            Column(modifier = Modifier.fillMaxWidth()) {
                MiuixCapsuleSearchBar(
                    query = query,
                    onQueryChange = { query = it },
                    placeholder = "搜索应用名称或包名..."
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PickerChip(
                        text = "含系统应用",
                        selected = includeSystem,
                        onClick = { includeSystem = !includeSystem }
                    )
                    Spacer(Modifier.weight(1f))
                    PickerChip(
                        text = "全选结果",
                        selected = false,
                        onClick = { selected = selected + candidates.map { keyOf(it.first) } }
                    )
                    PickerChip(
                        text = "清空",
                        selected = false,
                        onClick = { selected = emptySet() }
                    )
                }
            }
        },
        onDismissRequest = onDismiss,
        onDismissFinished = onDismissFinished,
    ) { innerPadding ->
        val dismissState = LocalDismissState.current
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = navBottomPadding + 16.dp)
        ) {
            if (candidates.isEmpty()) {
                Text(
                    text = if (query.isBlank()) "没有可套用的应用" else "没有匹配的应用",
                    fontSize = 14.sp,
                    color = colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier
                        .padding(innerPadding)
                        .padding(horizontal = 12.dp, vertical = 24.dp)
                )
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = innerPadding,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = listMaxHeight + innerPadding.calculateTopPadding())
                ) {
                    items(candidates, key = { "pick:${keyOf(it.first)}" }) { (app, flags, oom) ->
                        val key = keyOf(app)
                        val checked = key in selected
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { selected = if (checked) selected - key else selected + key }
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            SelectionIndicator(checked = checked)
                            AppIconImage(
                                iconSource = app.iconSource,
                                label = app.appName,
                                modifier = Modifier
                                    .padding(start = 12.dp, end = 12.dp)
                                    .size(38.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (app.isDualApp) "${app.appName}（双开）" else app.appName,
                                    fontWeight = FontWeight(550),
                                    color = colorScheme.onSurface,
                                    maxLines = 1,
                                )
                                Text(
                                    text = policyStateLabel(flags, oom, templates),
                                    fontSize = 12.sp,
                                    color = if (flags.isEmpty() && oom == OomProtectLevel.OFF) {
                                        colorScheme.onSurfaceVariantSummary
                                    } else {
                                        colorScheme.primary
                                    },
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
            Text(
                text = if (template.oomLevel != null) {
                    "所选应用现有的 8 项策略与后台留存优先级会被替换为「${template.name}」的组合。"
                } else {
                    "所选应用现有的 8 项策略会被替换为「${template.name}」的组合（原有后台留存优先级保持不变）。"
                },
                fontSize = 12.sp,
                color = colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
            )
            Button(
                onClick = {
                    onConfirm(chosenApps)
                    dismissState?.invoke()
                },
                enabled = chosenApps.isNotEmpty(),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                colors = ButtonDefaults.buttonColorsPrimary()
            ) {
                Text(
                    text = if (chosenApps.isNotEmpty()) "套用到 ${chosenApps.size} 个应用" else "请选择应用",
                    color = colorScheme.onPrimary,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
internal fun PickerChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(if (selected) colorScheme.primary else colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(
            text = text,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = if (selected) colorScheme.onPrimary else colorScheme.onSurfaceVariantSummary
        )
    }
}

/** 自绘勾选指示器：不依赖 Miuix `Checkbox` 的签名（不同版本差异较大）。 */
@Composable
private fun SelectionIndicator(checked: Boolean) {
    Box(
        modifier = Modifier
            .size(22.dp)
            .clip(CircleShape)
            .background(if (checked) colorScheme.primary else Color.Transparent)
            .then(
                if (checked) Modifier else Modifier.border(1.5.dp, colorScheme.outline, CircleShape)
            ),
        contentAlignment = Alignment.Center
    ) {
        if (checked) {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.Ok),
                contentDescription = null,
                tint = colorScheme.onPrimary,
                modifier = Modifier.size(14.dp)
            )
        }
    }
}
