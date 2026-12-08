package io.github.univers629.millet.ui.vm

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.univers629.millet.core.CloudListCodec
import io.github.univers629.millet.ui.data.PolicyDerivedSnapshot
import io.github.univers629.millet.ui.data.PolicyRepository
import io.github.univers629.millet.ui.data.RuntimeAndAppsRepository
import io.github.univers629.millet.ui.data.computePolicyDerivedSnapshot
import io.github.univers629.millet.ui.screen.AppCategoryFilter
import io.github.univers629.millet.ui.screen.InstalledAppUiModel
import io.github.univers629.millet.ui.screen.PolicyHubSummary
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

internal const val SEARCH_DEBOUNCE_MS = 150L

@OptIn(FlowPreview::class)
internal fun Flow<String>.debouncedSearchQuery(debounceMs: Long = SEARCH_DEBOUNCE_MS): Flow<String> =
    debounce { query -> if (query.isBlank()) 0L else debounceMs }
        .distinctUntilChanged()

@Immutable
data class AppsUiState(
    val filteredApps: List<InstalledAppUiModel> = emptyList(),
    val categoryCounts: List<Int> = List(AppCategoryFilter.entries.size) { 0 },
    val templateCount: Int = 0,
    val hubSummary: PolicyHubSummary = PolicyHubSummary(
        usageByTemplate = emptyMap(),
        appliedApps = 0,
        cloudInstalledCount = 0,
    ),
    val cloudLists: CloudListCodec.CloudLists? = null,
    val searchQuery: String = "",
    val selectedCategoryIndex: Int = 0,
    val showSystemApps: Boolean = false,
    val isRefreshing: Boolean = false,
    val isInitialLoading: Boolean = false,
)

/**
 * 应用策略页 ViewModel：复用 [RuntimeAndAppsRepository.policyDerivedFlow] 预计算快照，
 * 搜索采用 150ms 防抖在后台线程过滤，同时输入框文本即时回显无延迟。
 */
class AppsViewModel(
    private val policyRepo: PolicyRepository,
    private val runtimeRepo: RuntimeAndAppsRepository,
    computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

    private val searchQueryFlow = MutableStateFlow("")
    private val selectedCategoryIndexFlow = MutableStateFlow(0)
    private val showSystemAppsFlow = MutableStateFlow(false)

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

    private fun buildDefaultInitialState(): AppsUiState {
        val derived = resolveInitialDerived()
        val templates = derived.templates.ifEmpty { policyRepo.templatesFlow.value }
        val isRefreshing = runtimeRepo.isAppsRefreshingFlow.value
        val hasLoaded = runtimeRepo.hasLoadedAppsFlow.value
        return AppsUiState(
            filteredApps = derived.defaultFilteredApps,
            categoryCounts = derived.defaultCategoryCounts,
            templateCount = templates.size,
            hubSummary = derived.hubSummary,
            cloudLists = runtimeRepo.effectiveCloudListsFlow.value,
            searchQuery = "",
            selectedCategoryIndex = 0,
            showSystemApps = false,
            isRefreshing = isRefreshing,
            isInitialLoading = derived.sourceApps.isEmpty() && (!hasLoaded || isRefreshing),
        )
    }

    private val computedStateFlow: Flow<AppsUiState> = combine(
        runtimeRepo.policyDerivedFlow,
        runtimeRepo.effectiveCloudListsFlow,
        runtimeRepo.isAppsRefreshingFlow,
        runtimeRepo.hasLoadedAppsFlow,
        searchQueryFlow.debouncedSearchQuery(),
        selectedCategoryIndexFlow,
        showSystemAppsFlow,
    ) { values ->
        val derived = values[0] as PolicyDerivedSnapshot
        val cloudLists = values[1] as CloudListCodec.CloudLists?
        val isRefreshing = values[2] as Boolean
        val hasLoaded = values[3] as Boolean
        val debouncedQuery = values[4] as String
        val selectedCategoryIndex = values[5] as Int
        val showSystemApps = values[6] as Boolean

        val isDefaultView = debouncedQuery.isBlank() && selectedCategoryIndex == 0 && !showSystemApps
        val filteredApps: List<InstalledAppUiModel>
        val categoryCounts: List<Int>
        if (isDefaultView) {
            filteredApps = derived.defaultFilteredApps
            categoryCounts = derived.defaultCategoryCounts
        } else {
            val apps = derived.sourceApps
            val selectedCategory = AppCategoryFilter.entries.getOrElse(selectedCategoryIndex) { AppCategoryFilter.ALL }
            val q = debouncedQuery.trim()
            filteredApps = apps.filter { app ->
                val sysMatch = showSystemApps || q.isNotEmpty() || !app.isSystem || app.hasAnyConfig
                val catMatch = selectedCategory.matches(app)
                val queryMatch = q.isEmpty() ||
                    app.appName.contains(q, ignoreCase = true) ||
                    app.packageName.contains(q, ignoreCase = true) ||
                    app.uid.toString().contains(q)
                sysMatch && catMatch && queryMatch
            }
            categoryCounts = if (!showSystemApps) {
                derived.defaultCategoryCounts
            } else {
                val counts = IntArray(AppCategoryFilter.entries.size)
                for (app in apps) {
                    for (cat in AppCategoryFilter.entries) {
                        if (cat.matches(app)) counts[cat.ordinal]++
                    }
                }
                counts.toList()
            }
        }
        AppsUiState(
            filteredApps = filteredApps,
            categoryCounts = categoryCounts,
            templateCount = derived.templates.size,
            hubSummary = derived.hubSummary,
            cloudLists = cloudLists,
            searchQuery = debouncedQuery,
            selectedCategoryIndex = selectedCategoryIndex,
            showSystemApps = showSystemApps,
            isRefreshing = isRefreshing,
            isInitialLoading = derived.sourceApps.isEmpty() && (!hasLoaded || isRefreshing),
        )
    }.flowOn(computeDispatcher)

    val uiState: StateFlow<AppsUiState> = combine(
        computedStateFlow,
        searchQueryFlow,
    ) { computed, rawQuery ->
        if (computed.searchQuery == rawQuery) computed else computed.copy(searchQuery = rawQuery)
    }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = buildDefaultInitialState(),
        )

    fun setSearchQuery(query: String) {
        searchQueryFlow.value = query
    }

    fun setSelectedCategoryIndex(index: Int) {
        selectedCategoryIndexFlow.value = index.coerceIn(0, AppCategoryFilter.entries.lastIndex)
    }

    fun toggleShowSystemApps() {
        showSystemAppsFlow.value = !showSystemAppsFlow.value
    }

    fun resetFilters() {
        searchQueryFlow.value = ""
        selectedCategoryIndexFlow.value = 0
    }

    fun refresh() {
        viewModelScope.launch {
            runtimeRepo.refreshInstalledPackages(force = true, visible = true)
        }
    }
}
