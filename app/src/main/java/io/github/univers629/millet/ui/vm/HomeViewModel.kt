package io.github.univers629.millet.ui.vm

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.univers629.millet.core.ConflictReport
import io.github.univers629.millet.ipc.PowerKeeperBinderClient
import io.github.univers629.millet.ui.data.RuntimeAndAppsRepository
import io.github.univers629.millet.ui.screen.RunningProcessUiModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Immutable
data class HomeUiState(
    val runtimeStatus: PowerKeeperBinderClient.RuntimeStatusSnapshot = PowerKeeperBinderClient.RuntimeStatusSnapshot(),
    val runtimeChecked: Boolean = false,
    val isPowerKeeperSettling: Boolean = false,
    val configuredRuleCount: Int = 0,
    val runningProcesses: List<RunningProcessUiModel> = emptyList(),
    val snapshotUnavailable: Boolean = false,
    val kernelReport: PowerKeeperBinderClient.KernelFreezerReport? = null,
    val conflictReport: ConflictReport = ConflictReport.EMPTY,
    val isKernelProbing: Boolean = false,
)

/**
 * 主页 ViewModel：将已配置应用计数等衍生计算移出组合阶段，并复用仓库级单飞内核/后端诊断流。
 */
class HomeViewModel(
    private val runtimeRepo: RuntimeAndAppsRepository,
    computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

    private var refreshJob: Job? = null

    private val configuredRuleCountFlow = runtimeRepo.installedAppsFlow
        .map { apps ->
            apps.asSequence()
                .filter { it.hasAnyConfig }
                .map { "${it.packageName}:${it.uid}" }
                .distinct()
                .count()
        }
        .distinctUntilChanged()
        .flowOn(computeDispatcher)

    private val baseStateFlow = combine(
        runtimeRepo.runtimeStatusFlow,
        runtimeRepo.runtimeCheckedFlow,
        configuredRuleCountFlow,
        runtimeRepo.runningProcessesFlow,
        runtimeRepo.processSnapshotUnavailableFlow,
    ) { status, runtimeChecked, ruleCount, procs, unavailable ->
        HomeUiState(
            runtimeStatus = status,
            runtimeChecked = runtimeChecked,
            configuredRuleCount = ruleCount,
            runningProcesses = procs,
            snapshotUnavailable = unavailable,
        )
    }

    val uiState: StateFlow<HomeUiState> = combine(
        baseStateFlow,
        runtimeRepo.isPowerKeeperSettlingFlow,
        runtimeRepo.kernelReportFlow,
        runtimeRepo.conflictReportFlow,
        runtimeRepo.isKernelProbingFlow,
    ) { base, pkSettling, kernelReport, conflictReport, probing ->
        base.copy(
            isPowerKeeperSettling = pkSettling,
            kernelReport = kernelReport,
            conflictReport = conflictReport,
            isKernelProbing = probing,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = HomeUiState(
            runtimeStatus = runtimeRepo.runtimeStatusFlow.value,
            runtimeChecked = runtimeRepo.runtimeCheckedFlow.value,
            isPowerKeeperSettling = runtimeRepo.isPowerKeeperSettlingFlow.value,
            runningProcesses = runtimeRepo.runningProcessesFlow.value,
            snapshotUnavailable = runtimeRepo.processSnapshotUnavailableFlow.value,
            kernelReport = runtimeRepo.kernelReportFlow.value,
            conflictReport = runtimeRepo.conflictReportFlow.value,
            isKernelProbing = runtimeRepo.isKernelProbingFlow.value,
        ),
    )

    fun refresh() {
        if (refreshJob?.isActive == true) return
        refreshJob = viewModelScope.launch {
            runtimeRepo.refreshRuntimeAndProcesses(visible = true)
            runtimeRepo.refreshKernelDiagnostics(force = true)
            runtimeRepo.refreshInstalledPackages(force = true, visible = true)
        }
    }

    fun probeDiagnostics(force: Boolean = true) {
        viewModelScope.launch {
            runtimeRepo.refreshKernelDiagnostics(force = force)
        }
    }

    fun thawAll() {
        viewModelScope.launch {
            runtimeRepo.thawAllFrozenUids()
        }
    }

    /**
     * 启用并拉起「电量与性能」。
     *
     * 只解决「包被 pm disable / 进程被清掉」这一类断链；系统服务本身没连上时返回 null。
     */
    suspend fun ensurePowerKeeper(): Int? = withContext(Dispatchers.IO) {
        PowerKeeperBinderClient.ensurePowerKeeperAlive()
    }
}
