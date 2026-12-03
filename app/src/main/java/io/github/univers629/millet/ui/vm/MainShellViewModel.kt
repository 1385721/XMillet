package io.github.univers629.millet.ui.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.univers629.millet.ui.component.BottomBarDestination
import io.github.univers629.millet.ui.data.PolicyRepository
import io.github.univers629.millet.ui.data.RuntimeAndAppsRepository
import io.github.univers629.millet.ui.theme.UiThemeState
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 主窗口壳层 ViewModel（宿主 Activity 级作用域）：
 * - 跨配置变更 / 澎湃小窗切换保留 [themeState] 与引导完成状态；
 * - 监听 [PolicyRepository.prefsFlow] 自动同步底栏「墓碑统计」Tab 可见性；
 * - 统一调度前景按需刷新与自适应采样间隔（进程页 5 秒，其余页面 15 秒）。
 */
class MainShellViewModel(
    val themeState: UiThemeState,
    initialProvisioned: Boolean,
    policyRepo: PolicyRepository,
    private val runtimeRepo: RuntimeAndAppsRepository,
    private val startupStageDelayMs: Long = STARTUP_STAGE_DELAY_MS,
) : ViewModel() {

    private val foregroundStartMutex = Mutex()

    private val _isProvisioned = MutableStateFlow(initialProvisioned)
    val isProvisioned: StateFlow<Boolean> = _isProvisioned.asStateFlow()

    private val _activeDestination = MutableStateFlow(BottomBarDestination.Home)
    val activeDestination: StateFlow<BottomBarDestination> = _activeDestination.asStateFlow()

    private val _isOnMainRoute = MutableStateFlow(true)
    val isOnMainRoute: StateFlow<Boolean> = _isOnMainRoute.asStateFlow()

    val serviceAliveFlow: StateFlow<Boolean> = runtimeRepo.runtimeStatusFlow
        .map { it.binderAlive }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = runtimeRepo.runtimeStatusFlow.value.binderAlive,
        )

    /**
     * 系统服务是否已激活：首次运行态检测完成前默认按已激活展示，避免冷启动首帧底栏与统计卡片跳变；
     * 首轮探测完成后若确认 Binder 离线或双端未就绪，再收起依赖冻结数据的入口。
     */
    val activatedFlow: StateFlow<Boolean> = combine(
        runtimeRepo.runtimeStatusFlow,
        runtimeRepo.runtimeCheckedFlow,
    ) { status, checked ->
        !checked || (status.binderAlive && (status.greezeReady || status.powerKeeperConnected))
    }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = !runtimeRepo.runtimeCheckedFlow.value || runtimeRepo.runtimeStatusFlow.value.let {
                it.binderAlive && (it.greezeReady || it.powerKeeperConnected)
            },
        )

    init {
        viewModelScope.launch {
            policyRepo.prefsFlow.collect { snapshot ->
                themeState.syncFromSnapshot(snapshot)
            }
        }
    }

    fun markProvisioned() {
        _isProvisioned.value = true
    }

    fun onDestinationSettled(destination: BottomBarDestination) {
        _activeDestination.value = destination
    }

    fun onRouteChanged(onMain: Boolean) {
        _isOnMainRoute.value = onMain
    }

    fun currentPollIntervalMs(): Long =
        if (isOnMainRoute.value && activeDestination.value == BottomBarDestination.Processes) {
            5_000L
        } else {
            15_000L
        }

    /**
     * 前台分阶段错峰启动（必须在 `repeatOnLifecycle(Lifecycle.State.STARTED)` 作用域内调用，
     * 退后台或息屏即自动取消，避免离界面后仍在后台扫 `/proc` 或 `PackageManager`）：
     * 1. 立即执行运行态与进程快照（首屏状态卡与冻结计数最快落地）；
     * 2. 若 `system_server` 已在线而 `PowerKeeper` 尚未握手，与后续阶段并发执行有界宽限与轻量唤醒复查；
     * 3. 错开启动过渡帧（[startupStageDelayMs]）后串行执行单飞内核/后端探针（不与进程 `/proc` 扫描重叠）；
     * 4. 最后再扫描已安装应用元数据（单飞且每进程仅全量扫一次）。
     */
    suspend fun runForegroundStart() {
        if (foregroundStartMutex.isLocked) return
        foregroundStartMutex.withLock {
            runtimeRepo.refreshRuntimeAndProcesses(
                visible = false,
                beginPowerKeeperSettle = true,
            )
            val shouldSettlePk = runtimeRepo.isPowerKeeperSettlingFlow.value
            coroutineScope {
                if (shouldSettlePk) {
                    launch { runtimeRepo.settlePowerKeeperConnection() }
                }
                if (startupStageDelayMs > 0L) delay(startupStageDelayMs)
                runtimeRepo.refreshKernelDiagnostics(force = false)
                runtimeRepo.refreshInstalledPackages(force = false, visible = false)
            }
        }
    }

    companion object {
        internal const val STARTUP_STAGE_DELAY_MS = 180L
    }

    suspend fun runForegroundPolling() {
        runtimeRepo.runForegroundPollingLoop(::currentPollIntervalMs)
    }

    fun resolveTargetUid(
        packageName: String,
        hintUid: Int,
        fallbackUidLookup: (String) -> Int,
    ): Int {
        val target = runtimeRepo.installedAppsFlow.value.find {
            it.packageName == packageName && (hintUid <= 0 || it.uid == hintUid)
        }
        return target?.uid
            ?: if (hintUid > 0) hintUid else fallbackUidLookup(packageName)
    }
}
