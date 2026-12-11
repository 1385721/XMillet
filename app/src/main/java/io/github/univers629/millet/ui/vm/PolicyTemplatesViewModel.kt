package io.github.univers629.millet.ui.vm

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.univers629.millet.core.OomProtectLevel
import io.github.univers629.millet.core.PolicyFlag
import io.github.univers629.millet.core.PolicyTemplate
import io.github.univers629.millet.ui.data.PolicyDerivedSnapshot
import io.github.univers629.millet.ui.data.PolicyRepository
import io.github.univers629.millet.ui.data.RuntimeAndAppsRepository
import io.github.univers629.millet.ui.data.computePolicyDerivedSnapshot
import io.github.univers629.millet.ui.screen.InstalledAppUiModel
import io.github.univers629.millet.ui.util.PolicyMembershipSnapshot
import io.github.univers629.millet.ui.util.PolicyTemplateApplier
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@Immutable
data class PolicyTemplatesUiState(
    val templates: List<PolicyTemplate> = emptyList(),
    val usageByTemplate: Map<String, Int> = emptyMap(),
)

/** 策略模板总览页 ViewModel：直接复用仓库预计算派生快照，进场首帧即可显示每个模板的实际使用数。 */
class PolicyTemplatesViewModel(
    private val policyRepo: PolicyRepository,
    private val runtimeRepo: RuntimeAndAppsRepository,
    @Suppress("UNUSED_PARAMETER") computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

    private fun resolveInitialDerived(): PolicyDerivedSnapshot {
        val cached = runtimeRepo.policyDerivedFlow.value
        val currentApps = runtimeRepo.installedAppsFlow.value
        return if (cached.sourceApps === currentApps || currentApps.isEmpty()) {
            cached
        } else {
            computePolicyDerivedSnapshot(
                apps = currentApps,
                prefs = policyRepo.prefsFlow.value,
                templates = policyRepo.templatesFlow.value,
            )
        }
    }

    val uiState: StateFlow<PolicyTemplatesUiState> = runtimeRepo.policyDerivedFlow
        .map { derived ->
            PolicyTemplatesUiState(
                templates = derived.templates.ifEmpty { policyRepo.templatesFlow.value },
                usageByTemplate = derived.hubSummary.usageByTemplate,
            )
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = resolveInitialDerived().let { derived ->
                PolicyTemplatesUiState(
                    templates = derived.templates.ifEmpty { policyRepo.templatesFlow.value },
                    usageByTemplate = derived.hubSummary.usageByTemplate,
                )
            },
        )

    fun createCustomTemplate(
        name: String,
        flags: Set<PolicyFlag>,
        oomLevel: OomProtectLevel? = null,
    ): PolicyTemplate? =
        policyRepo.saveCustomTemplate(id = null, name = name, flags = flags, oomLevel = oomLevel)
}

@Immutable
data class TemplatePickerCandidate(
    val app: InstalledAppUiModel,
    val key: String,
    val stateLabel: String,
    val hasPolicyFlags: Boolean,
    val isConfigured: Boolean,
    val recommended: Boolean = false,
)

/** 内置模板在套用列表里置顶并标「推荐」的应用；其他模板没有推荐位。 */
internal fun recommendedPackageFor(templateId: String): String? = when (templateId) {
    "builtin_message" -> "com.google.android.gms"
    "builtin_force_message" -> "com.tencent.mm"
    "builtin_offline" -> "com.tencent.mobileqq"
    else -> null
}

@Immutable
data class PolicyPickerUiState(
    val candidates: List<TemplatePickerCandidate> = emptyList(),
    val eligibleByKey: Map<String, InstalledAppUiModel> = emptyMap(),
    val query: String = "",
    val includeSystem: Boolean = false,
    val alreadyUsingMatchCount: Int = 0,
    val isLoading: Boolean = false,
    internal val computedRevision: Int = 0,
)

@Immutable
data class PolicyTemplateDetailUiState(
    val template: PolicyTemplate? = null,
    val allTemplates: List<PolicyTemplate> = emptyList(),
    val apps: List<InstalledAppUiModel> = emptyList(),
    val snapshot: PolicyMembershipSnapshot = PolicyMembershipSnapshot(emptyMap()),
    val users: List<InstalledAppUiModel> = emptyList(),
)

internal fun formatPolicyStateLabel(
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

/**
 * 策略模板详情页 ViewModel（按 `templateId` 作用域化）：
 * - 首帧复用仓库预计算模板使用列表；
 * - 批量套用应用选择器在弹窗展开时按需于后台计算线程预排序、预生成状态文案并做 150ms 搜索防抖，
 *   消除弹窗滑出卡顿与列表滚动期主线程字符串拼接开销。
 */
class PolicyTemplateDetailViewModel(
    private val templateId: String,
    private val policyRepo: PolicyRepository,
    private val runtimeRepo: RuntimeAndAppsRepository,
    computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

    private val pickerOpenFlow = MutableStateFlow(false)
    private val pickerRevisionFlow = MutableStateFlow(0)
    private val pickerQueryFlow = MutableStateFlow("")
    private val pickerIncludeSystemFlow = MutableStateFlow(false)

    private fun toDetailState(derived: PolicyDerivedSnapshot): PolicyTemplateDetailUiState {
        val allTemplates = derived.templates.ifEmpty { policyRepo.templatesFlow.value }
        val template = allTemplates.firstOrNull { it.id == templateId }
        return PolicyTemplateDetailUiState(
            template = template,
            allTemplates = allTemplates,
            apps = derived.sourceApps,
            snapshot = derived.membershipSnapshot,
            users = if (template == null) emptyList() else derived.usersByTemplateId[templateId].orEmpty(),
        )
    }

    private fun resolveInitialDerived(): PolicyDerivedSnapshot {
        val cached = runtimeRepo.policyDerivedFlow.value
        val currentApps = runtimeRepo.installedAppsFlow.value
        return if (cached.sourceApps === currentApps || currentApps.isEmpty()) {
            cached
        } else {
            computePolicyDerivedSnapshot(
                apps = currentApps,
                prefs = policyRepo.prefsFlow.value,
                templates = policyRepo.templatesFlow.value,
            )
        }
    }

    val uiState: StateFlow<PolicyTemplateDetailUiState> = runtimeRepo.policyDerivedFlow
        .map(::toDetailState)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = toDetailState(resolveInitialDerived()),
        )

    private class PickerSourcePool(
        val revision: Int,
        val eligible: List<TemplatePickerCandidate>,
        val eligibleByKey: Map<String, InstalledAppUiModel>,
        val alreadyUsing: List<InstalledAppUiModel>,
    )

    private val allEligiblePickerFlow: Flow<PickerSourcePool> =
        combine(
            pickerOpenFlow,
            pickerRevisionFlow,
            runtimeRepo.policyDerivedFlow,
        ) { isOpen, revision, derived ->
            if (!isOpen) {
                return@combine PickerSourcePool(revision, emptyList(), emptyMap(), emptyList())
            }
            val allTemplates = derived.templates.ifEmpty { policyRepo.templatesFlow.value }
            val template = allTemplates.firstOrNull { it.id == templateId }
                ?: return@combine PickerSourcePool(revision, emptyList(), emptyMap(), emptyList())
            val snapshot = derived.membershipSnapshot
            val eligible = ArrayList<TemplatePickerCandidate>()
            val byKey = LinkedHashMap<String, InstalledAppUiModel>()
            val alreadyUsing = ArrayList<InstalledAppUiModel>()
            val recommendedPackage = recommendedPackageFor(template.id)
            for (app in derived.sourceApps) {
                if (!PolicyTemplateApplier.isTargetable(app)) continue
                val flags = snapshot.flagsOf(app)
                val oom = snapshot.oomLevelOf(app)
                if (template.matches(flags, oom)) {
                    alreadyUsing.add(app)
                    continue
                }
                val key = "${app.packageName}:${app.uid}"
                byKey[key] = app
                eligible.add(
                    TemplatePickerCandidate(
                        app = app,
                        key = key,
                        stateLabel = formatPolicyStateLabel(flags, oom, allTemplates),
                        hasPolicyFlags = flags.isNotEmpty(),
                        isConfigured = flags.isNotEmpty() || oom != OomProtectLevel.OFF,
                        recommended = app.packageName == recommendedPackage,
                    )
                )
            }
            eligible.sortWith(
                compareByDescending<TemplatePickerCandidate> { it.recommended }
                    .thenByDescending { it.hasPolicyFlags }
                    .thenBy { it.app.appName.lowercase() }
                    .thenBy { it.app.isDualApp }
            )
            PickerSourcePool(revision, eligible, byKey, alreadyUsing)
        }.flowOn(computeDispatcher)

    private val computedPickerFlow: Flow<PolicyPickerUiState> = combine(
        pickerOpenFlow,
        allEligiblePickerFlow,
        pickerQueryFlow.debouncedSearchQuery(),
        pickerIncludeSystemFlow,
    ) { isOpen, pool, debouncedQuery, includeSystem ->
        if (!isOpen) {
            return@combine PolicyPickerUiState(
                query = debouncedQuery,
                includeSystem = includeSystem,
                isLoading = false,
                computedRevision = pool.revision,
            )
        }
        val q = debouncedQuery.trim()
        val filtered = pool.eligible.filter { item ->
            val sysMatch = includeSystem || q.isNotEmpty() || !item.app.isSystem || item.hasPolicyFlags
            val queryMatch = q.isEmpty() ||
                item.app.appName.contains(q, ignoreCase = true) ||
                item.app.packageName.contains(q, ignoreCase = true) ||
                item.app.uid.toString().contains(q)
            sysMatch && queryMatch
        }
        val alreadyUsingMatchCount = if (q.isEmpty()) {
            0
        } else {
            pool.alreadyUsing.count { app ->
                app.appName.contains(q, ignoreCase = true) ||
                    app.packageName.contains(q, ignoreCase = true) ||
                    app.uid.toString().contains(q)
            }
        }
        PolicyPickerUiState(
            candidates = filtered,
            eligibleByKey = pool.eligibleByKey,
            query = debouncedQuery,
            includeSystem = includeSystem,
            alreadyUsingMatchCount = alreadyUsingMatchCount,
            isLoading = false,
            computedRevision = pool.revision,
        )
    }.flowOn(computeDispatcher)

    val pickerUiState: StateFlow<PolicyPickerUiState> = combine(
        computedPickerFlow,
        pickerOpenFlow,
        pickerRevisionFlow,
        pickerQueryFlow,
    ) { computed, isOpen, targetRevision, rawQuery ->
        val pending = isOpen && computed.computedRevision != targetRevision
        if (computed.query == rawQuery && computed.isLoading == pending) {
            computed
        } else {
            computed.copy(query = rawQuery, isLoading = pending)
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = PolicyPickerUiState(isLoading = false),
    )

    fun setPickerOpen(open: Boolean) {
        if (open) {
            pickerQueryFlow.value = ""
            pickerRevisionFlow.value = pickerRevisionFlow.value + 1
        }
        pickerOpenFlow.value = open
    }

    fun setPickerQuery(query: String) {
        pickerQueryFlow.value = query
    }

    fun togglePickerIncludeSystem() {
        pickerIncludeSystemFlow.value = !pickerIncludeSystemFlow.value
    }

    fun applyTemplate(
        context: Context,
        targets: List<InstalledAppUiModel>,
        flags: Set<PolicyFlag>,
        oomLevel: OomProtectLevel? = null,
    ): PolicyTemplateApplier.Result {
        val appContext = context.applicationContext ?: context
        val result = PolicyTemplateApplier.apply(appContext, targets, flags, oomLevel) {
            policyRepo.refreshAllFromPrefs()
            viewModelScope.launch {
                runtimeRepo.refreshBatteryUnrestricted()
            }
        }
        policyRepo.refreshAllFromPrefs()
        return result
    }

    fun saveCustomTemplate(
        name: String,
        flags: Set<PolicyFlag>,
        oomLevel: OomProtectLevel? = null,
    ): PolicyTemplate? =
        policyRepo.saveCustomTemplate(id = templateId, name = name, flags = flags, oomLevel = oomLevel)

    fun deleteCustomTemplate() {
        policyRepo.deleteCustomTemplate(templateId)
    }
}
