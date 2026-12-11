package io.github.univers629.millet.ui.vm

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.univers629.millet.ui.data.RuntimeAndAppsRepository
import io.github.univers629.millet.ui.screen.RunningProcessUiModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class ProcessFilterMode(val label: String) {
    ALL("全部"),
    FROZEN("已冻结"),
    RUNNING("运行中"),
    PARTIAL("部分冻结"),
    UNKNOWN("待确认"),
}

@Immutable
data class ProcessListUiState(
    val filteredProcesses: List<RunningProcessUiModel> = emptyList(),
    val totalProcessCount: Int = 0,
    val frozenCount: Int = 0,
    val runningCount: Int = 0,
    val partialCount: Int = 0,
    val filterIndex: Int = 0,
    val searchQuery: String = "",
    val showSystemApps: Boolean = true,
    val isRefreshing: Boolean = false,
    val snapshotUnavailable: Boolean = false,
    val isInitialLoading: Boolean = false,
)

/**
 * 进程列表 ViewModel：在后台线程完成单趟冻结态统计与 150ms 防抖搜索过滤，并跨配置变更保留筛选条件。
 */
class ProcessListViewModel(
    private val runtimeRepo: RuntimeAndAppsRepository,
    computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

    private val filterIndexFlow = MutableStateFlow(0)
    private val searchQueryFlow = MutableStateFlow("")
    private val showSystemAppsFlow = MutableStateFlow(true)

    private val computedStateFlow: Flow<ProcessListUiState> = combine(
        runtimeRepo.runningProcessesFlow,
        runtimeRepo.isProcessesRefreshingFlow,
        runtimeRepo.hasLoadedProcessesFlow,
        runtimeRepo.processSnapshotUnavailableFlow,
        filterIndexFlow,
        searchQueryFlow.debouncedSearchQuery(),
        showSystemAppsFlow,
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val procs = values[0] as List<RunningProcessUiModel>
        val refreshing = values[1] as Boolean
        val hasLoaded = values[2] as Boolean
        val unavailable = values[3] as Boolean
        val filterIndex = values[4] as Int
        val query = values[5] as String
        val showSystem = values[6] as Boolean

        val currentFilter = ProcessFilterMode.entries.getOrElse(filterIndex) { ProcessFilterMode.ALL }
        var frozenCount = 0
        var runningCount = 0
        var partialCount = 0
        val q = query.trim()
        val filtered = ArrayList<RunningProcessUiModel>(procs.size)
        for (proc in procs) {
            val isRunningPure = !proc.isFrozen && proc.frozenCount == 0 && proc.unknownCount == 0
            val isPartial = !proc.isFrozen && proc.frozenCount > 0
            if (proc.isFrozen) frozenCount++
            if (isRunningPure) runningCount++
            if (isPartial) partialCount++

            if (!showSystem && proc.isSystem) continue
            val filterMatch = when (currentFilter) {
                ProcessFilterMode.ALL -> true
                ProcessFilterMode.FROZEN -> proc.isFrozen
                ProcessFilterMode.RUNNING -> isRunningPure
                ProcessFilterMode.PARTIAL -> isPartial
                ProcessFilterMode.UNKNOWN -> proc.unknownCount > 0
            }
            if (!filterMatch) continue
            val queryMatch = q.isEmpty() ||
                proc.appName.contains(q, ignoreCase = true) ||
                proc.packageName.contains(q, ignoreCase = true) ||
                proc.uid.toString().contains(q) ||
                proc.pids.any { it.toString().contains(q) } ||
                (proc.isDualApp && "双开".contains(q))
            if (queryMatch) {
                filtered.add(proc)
            }
        }
        ProcessListUiState(
            filteredProcesses = filtered,
            totalProcessCount = procs.size,
            frozenCount = frozenCount,
            runningCount = runningCount,
            partialCount = partialCount,
            filterIndex = filterIndex,
            searchQuery = query,
            showSystemApps = showSystem,
            isRefreshing = refreshing,
            snapshotUnavailable = unavailable,
            isInitialLoading = procs.isEmpty() && !unavailable && (!hasLoaded || refreshing),
        )
    }.flowOn(computeDispatcher)

    val uiState: StateFlow<ProcessListUiState> = combine(
        computedStateFlow,
        searchQueryFlow,
    ) { computed, rawQuery ->
        if (computed.searchQuery == rawQuery) computed else computed.copy(searchQuery = rawQuery)
    }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = runtimeRepo.runningProcessesFlow.value.let { procs ->
                var frozen = 0
                var running = 0
                var partial = 0
                for (proc in procs) {
                    if (proc.isFrozen) frozen++
                    if (!proc.isFrozen && proc.frozenCount == 0 && proc.unknownCount == 0) running++
                    if (!proc.isFrozen && proc.frozenCount > 0) partial++
                }
                val refreshing = runtimeRepo.isProcessesRefreshingFlow.value
                val unavailable = runtimeRepo.processSnapshotUnavailableFlow.value
                val hasLoaded = runtimeRepo.hasLoadedProcessesFlow.value
                ProcessListUiState(
                    filteredProcesses = procs,
                    totalProcessCount = procs.size,
                    frozenCount = frozen,
                    runningCount = running,
                    partialCount = partial,
                    isRefreshing = refreshing,
                    snapshotUnavailable = unavailable,
                    isInitialLoading = procs.isEmpty() && !unavailable && (!hasLoaded || refreshing),
                )
            },
        )

    fun setFilterIndex(index: Int) {
        filterIndexFlow.value = index.coerceIn(0, ProcessFilterMode.entries.lastIndex)
    }

    fun applyPresetFilter(index: Int) {
        setFilterIndex(index)
        viewModelScope.launch {
            runtimeRepo.refreshRuntimeAndProcesses(visible = false)
        }
    }

    fun setSearchQuery(query: String) {
        searchQueryFlow.value = query
    }

    fun toggleShowSystemApps() {
        showSystemAppsFlow.value = !showSystemAppsFlow.value
    }

    fun refresh() {
        viewModelScope.launch {
            runtimeRepo.refreshRuntimeAndProcesses(visible = true)
        }
    }

    fun thawAll() {
        viewModelScope.launch {
            runtimeRepo.thawAllFrozenUids()
        }
    }
}
