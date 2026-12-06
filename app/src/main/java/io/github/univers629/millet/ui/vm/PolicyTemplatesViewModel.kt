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
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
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
data class PolicyTemplateDetailUiState(
    val template: PolicyTemplate? = null,
    val allTemplates: List<PolicyTemplate> = emptyList(),
    val apps: List<InstalledAppUiModel> = emptyList(),
    val snapshot: PolicyMembershipSnapshot = PolicyMembershipSnapshot(emptyMap()),
    val users: List<InstalledAppUiModel> = emptyList(),
)

/** 策略模板详情页 ViewModel（按 `templateId` 作用域化），首帧复用预计算模板使用列表避免空卡闪烁。 */
class PolicyTemplateDetailViewModel(
    private val templateId: String,
    private val policyRepo: PolicyRepository,
    private val runtimeRepo: RuntimeAndAppsRepository,
    @Suppress("UNUSED_PARAMETER") computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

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
