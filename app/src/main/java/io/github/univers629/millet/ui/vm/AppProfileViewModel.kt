package io.github.univers629.millet.ui.vm

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.PowerManager
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.univers629.millet.core.AppFreezeDiagnosisReport
import io.github.univers629.millet.core.AppUidUtils
import io.github.univers629.millet.core.BatteryPolicyHelper
import io.github.univers629.millet.core.HookDecisions
import io.github.univers629.millet.core.OomProtectLevel
import io.github.univers629.millet.core.OomRetentionPolicy
import io.github.univers629.millet.core.PolicyFlag
import io.github.univers629.millet.core.PrefsSnapshot
import io.github.univers629.millet.core.RootHelper
import io.github.univers629.millet.core.SystemBatteryOptimizationHelper
import io.github.univers629.millet.ipc.PowerKeeperBinderClient
import io.github.univers629.millet.ui.data.PolicyRepository
import io.github.univers629.millet.ui.data.RuntimeAndAppsRepository
import io.github.univers629.millet.ui.model.AppIconSource
import io.github.univers629.millet.ui.screen.InstalledAppUiModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 根据系统省电记录、AOSP 电池优化忽略状态以及活跃消息应用深睡白名单状态，生成单应用页展示文案。
 */
internal fun resolveSystemBatteryPolicyLabel(
    noRestrict: Boolean,
    ignoringBatteryOptimizations: Boolean,
    isMessageDozeActive: Boolean,
): String = when {
    noRestrict -> "无限制（系统将跳过常规冻结）"
    ignoringBatteryOptimizations && isMessageDozeActive ->
        "深睡网络可达（仅 AOSP 白名单，不影响正常墓碑冻结）"
    ignoringBatteryOptimizations -> "已忽略电池优化（AOSP 白名单）"
    else -> "智能优化（未设为无限制）"
}

/**
 * 单应用策略页的系统交互桥接（进程快照扫描与系统省电策略读写，支持纯 JVM 测试替换）。
 */
interface AppProfileSystemBridge {
    suspend fun scanAppProcesses(uid: Int): List<RootHelper.ProcessRawEntry>?
    suspend fun readSystemBatteryPolicy(packageName: String): Pair<Boolean, String>
    suspend fun isIgnoringBatteryOptimizations(packageName: String): Boolean = false
    suspend fun setIgnoringBatteryOptimization(packageName: String): Boolean
    suspend fun restoreBatteryOptimization(packageName: String): Boolean
    suspend fun diagnoseAppFreeze(uid: Int, packageName: String): AppFreezeDiagnosisReport? = null
    fun buildFallbackAppModel(packageName: String, uid: Int): InstalledAppUiModel
}

internal class AndroidAppProfileSystemBridge(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AppProfileSystemBridge {

    private val appContext: Context = context.applicationContext ?: context

    override suspend fun scanAppProcesses(uid: Int): List<RootHelper.ProcessRawEntry>? =
        withContext(ioDispatcher) {
            val snapshot = PowerKeeperBinderClient.queryProcessSnapshot() ?: return@withContext null
            RootHelper.sortProcessEntries(snapshot.entries.filter { it.uid == uid })
        }

    override suspend fun readSystemBatteryPolicy(packageName: String): Pair<Boolean, String> =
        withContext(ioDispatcher) {
            val noRestrict = BatteryPolicyHelper.isPackageNoRestrict(appContext, packageName)
            val ignoring = appContext.getSystemService(PowerManager::class.java)
                ?.isIgnoringBatteryOptimizations(packageName) == true
            val label = resolveSystemBatteryPolicyLabel(
                noRestrict = noRestrict,
                ignoringBatteryOptimizations = ignoring,
                isMessageDozeActive = false,
            )
            noRestrict to label
        }

    override suspend fun isIgnoringBatteryOptimizations(packageName: String): Boolean =
        withContext(ioDispatcher) {
            appContext.getSystemService(PowerManager::class.java)
                ?.isIgnoringBatteryOptimizations(packageName) == true
        }

    override suspend fun setIgnoringBatteryOptimization(packageName: String): Boolean =
        SystemBatteryOptimizationHelper.setAppIgnoringBatteryOptimization(appContext, packageName)

    override suspend fun restoreBatteryOptimization(packageName: String): Boolean =
        SystemBatteryOptimizationHelper.restoreAppBatteryOptimizationToDefault(appContext, packageName)

    override suspend fun diagnoseAppFreeze(uid: Int, packageName: String): AppFreezeDiagnosisReport? =
        withContext(ioDispatcher) {
            PowerKeeperBinderClient.diagnoseAppFreeze(uid, packageName)
        }

    override fun buildFallbackAppModel(packageName: String, uid: Int): InstalledAppUiModel {
        val pm = appContext.packageManager
        val info = runCatching { pm.getApplicationInfo(packageName, 0) }.getOrNull()
        val label = info?.let { runCatching { pm.getApplicationLabel(it).toString() }.getOrNull() }
        val pkgInfo = runCatching { pm.getPackageInfo(packageName, 0) }.getOrNull()
        return InstalledAppUiModel(
            appName = label ?: packageName,
            packageName = packageName,
            uid = if (uid > 0) uid else (info?.uid ?: 0),
            versionName = pkgInfo?.versionName.orEmpty(),
            versionCode = pkgInfo?.longVersionCode ?: 0L,
            isSystem = ((info?.flags ?: 0) and ApplicationInfo.FLAG_SYSTEM) != 0,
            iconSource = AppIconSource.fromOrNull(info),
            inWhiteSet = false,
            inMessageSet = false,
            inForceFreezeSet = false,
            inBlockThawSet = false,
            inForbidSyncSet = false,
            inNotFreezeFgsSet = false,
            inBatteryWhiteSet = false,
        )
    }
}

@Immutable
data class AppProfileUiState(
    val app: InstalledAppUiModel,
    val isDualApp: Boolean,
    val inWhite: Boolean = false,
    val inMessage: Boolean = false,
    val inForceFreeze: Boolean = false,
    val inBlockThaw: Boolean = false,
    val inForbidSync: Boolean = false,
    val inNotFreezeFgs: Boolean = false,
    val inIgnoreNetworkWake: Boolean = false,
    val oomProtectLevel: OomProtectLevel = OomProtectLevel.OFF,
    val inDownloadProtect: Boolean = false,
    val postFreezeCompactEnabled: Boolean = false,
    val appProcesses: List<RootHelper.ProcessRawEntry> = emptyList(),
    val isScanningProcesses: Boolean = false,
    val processSnapshotUnavailable: Boolean = false,
    val hasScannedProcesses: Boolean = false,
    val systemUnrestricted: Boolean = false,
    val systemPolicyLabel: String = "读取中…",
    val isAppFrozen: Boolean = false,
    val isDiagnosingFreeze: Boolean = false,
    val freezeDiagnosisReport: AppFreezeDiagnosisReport? = null,
    val freezeDiagnosisError: String? = null,
)

private data class LocalProfileState(
    val appProcesses: List<RootHelper.ProcessRawEntry> = emptyList(),
    val isScanningProcesses: Boolean = false,
    val processSnapshotUnavailable: Boolean = false,
    val hasScannedProcesses: Boolean = false,
    val systemPolicyLoaded: Boolean = false,
    val systemUnrestricted: Boolean = false,
    val systemIgnoringBatteryOpt: Boolean = false,
    val systemPolicyLabel: String = "读取中…",
    val isDiagnosingFreeze: Boolean = false,
    val freezeDiagnosisReport: AppFreezeDiagnosisReport? = null,
    val freezeDiagnosisError: String? = null,
)

/**
 * 单应用策略详情页 ViewModel（通过 [NavEntryStoreRegistry] 按 `(packageName, uid)` 隔离作用域）。
 *
 * - 策略开关直连 [PolicyRepository.prefsFlow]，互斥/依附联动与系统省电策略失败自动回滚全部可纯 JVM 单测；
 * - 进程快照保留 460ms 转场延迟，命中 [AppProcessSnapshotCache] 时立即展示避免布局跳变。
 */
class AppProfileViewModel(
    private val packageName: String,
    private val uid: Int,
    private val policyRepo: PolicyRepository,
    private val runtimeRepo: RuntimeAndAppsRepository,
    private val bridge: AppProfileSystemBridge,
    private val scanDelayMs: Long = PROCESS_SCAN_DELAY_MS,
) : ViewModel() {

    private val cacheKey = "$packageName:$uid"
    private val isDualApp = AppUidUtils.isDualAppUid(uid)
    private val fallbackApp: InstalledAppUiModel by lazy { bridge.buildFallbackAppModel(packageName, uid) }
    private val initialApp: InstalledAppUiModel =
        runtimeRepo.installedAppsFlow.value.find { it.packageName == packageName && it.uid == uid }
            ?: fallbackApp

    private val localState = MutableStateFlow(
        LocalProfileState(
            appProcesses = AppProcessSnapshotCache.get(cacheKey).orEmpty(),
            hasScannedProcesses = AppProcessSnapshotCache.get(cacheKey) != null,
            systemUnrestricted = !isDualApp && initialApp.inBatteryWhiteSet,
        )
    )

    private val toastChannel = Channel<String>(Channel.BUFFERED)
    val toastEvents: Flow<String> = toastChannel.receiveAsFlow()

    val uiState: StateFlow<AppProfileUiState> = combine(
        runtimeRepo.installedAppsFlow,
        runtimeRepo.runningProcessesFlow,
        policyRepo.prefsFlow,
        localState,
    ) { apps, runningProcs, prefs, local ->
        val resolved = apps.find { it.packageName == packageName && it.uid == uid } ?: fallbackApp
        val repoFrozen = runningProcs.any { it.packageName == packageName && it.uid == uid && it.isFrozen }
        buildUiState(resolved, prefs, local, repoFrozen)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = buildUiState(
            initialApp,
            policyRepo.prefsFlow.value,
            localState.value,
            runtimeRepo.runningProcessesFlow.value.any {
                it.packageName == packageName && it.uid == uid && it.isFrozen
            },
        ),
    )

    init {
        viewModelScope.launch {
            if (scanDelayMs > 0L) delay(scanDelayMs)
            launch { refreshSystemPolicy() }
            launch { scanProcesses() }
        }
    }

    fun refreshProcesses() {
        viewModelScope.launch {
            scanProcesses()
        }
    }

    /**
     * 仅针对运行中或未确认状态的应用，异步向 `system_server` 请求未冻结诊断。
     */
    fun diagnoseFreeze() {
        if (localState.value.isDiagnosingFreeze) return
        viewModelScope.launch {
            localState.update {
                it.copy(
                    isDiagnosingFreeze = true,
                    freezeDiagnosisError = null,
                )
            }
            try {
                val report = bridge.diagnoseAppFreeze(uid, packageName)
                if (report == null) {
                    localState.update {
                        it.copy(
                            freezeDiagnosisReport = null,
                            freezeDiagnosisError = "无法连接到系统服务诊断接口：请确认模块已激活且 system_server 已重载到最新版本。",
                        )
                    }
                } else {
                    localState.update {
                        it.copy(
                            freezeDiagnosisReport = report,
                            freezeDiagnosisError = null,
                        )
                    }
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                localState.update {
                    it.copy(
                        freezeDiagnosisReport = null,
                        freezeDiagnosisError = "诊断异常：${t.message ?: t.javaClass.simpleName}",
                    )
                }
            } finally {
                localState.update { it.copy(isDiagnosingFreeze = false) }
            }
        }
    }

    fun setWhiteList(checked: Boolean) {
        policyRepo.toggleAppPolicy(packageName, uid, PolicyFlag.WHITE, checked)
        if (!isDualApp) {
            viewModelScope.launch {
                val ok = if (checked) {
                    bridge.setIgnoringBatteryOptimization(packageName)
                } else {
                    bridge.restoreBatteryOptimization(packageName)
                }
                refreshSystemPolicy()
                runtimeRepo.refreshBatteryUnrestricted()
                if (!ok) {
                    policyRepo.toggleAppPolicy(packageName, uid, PolicyFlag.WHITE, !checked)
                    toastChannel.trySend(
                        if (checked) {
                            "系统省电策略写入失败：需要模块在线或 Root 授权"
                        } else {
                            "恢复系统省电策略失败：需要模块在线或 Root 授权"
                        }
                    )
                } else if (checked) {
                    runtimeRepo.refreshRuntimeAndProcesses(visible = false)
                    scanProcesses()
                }
            }
        } else if (checked) {
            viewModelScope.launch {
                runtimeRepo.refreshRuntimeAndProcesses(visible = false)
                scanProcesses()
            }
        }
    }

    fun setMessageApp(checked: Boolean) {
        policyRepo.toggleAppPolicy(packageName, uid, PolicyFlag.MESSAGE, checked)
    }

    fun setNotFreezeWhenHasFgs(checked: Boolean) {
        policyRepo.toggleAppPolicy(packageName, uid, PolicyFlag.NOT_FREEZE_FGS, checked)
    }

    fun setOomProtectLevel(level: OomProtectLevel) {
        policyRepo.setOomProtectLevel(packageName, uid, level)
    }

    fun setDownloadProtect(enabled: Boolean) {
        policyRepo.toggleAppPolicy(packageName, uid, PolicyFlag.DOWNLOAD_PROTECT, enabled)
    }

    fun setForceFreeze(checked: Boolean) {
        policyRepo.toggleAppPolicy(packageName, uid, PolicyFlag.FORCE_FREEZE, checked)
    }

    fun setBlockThaw(checked: Boolean) {
        policyRepo.toggleAppPolicy(packageName, uid, PolicyFlag.BLOCK_THAW, checked)
    }

    fun setForbidSyncBinder(checked: Boolean) {
        policyRepo.toggleAppPolicy(packageName, uid, PolicyFlag.FORBID_SYNC, checked)
    }

    fun setIgnoreNetworkWake(checked: Boolean) {
        policyRepo.toggleAppPolicy(packageName, uid, PolicyFlag.IGNORE_NETWORK_WAKE, checked)
    }

    private suspend fun scanProcesses() {
        if (localState.value.isScanningProcesses) return
        localState.update { it.copy(isScanningProcesses = true) }
        try {
            val list = bridge.scanAppProcesses(uid)
            if (list == null) {
                localState.update {
                    it.copy(
                        processSnapshotUnavailable = true,
                        hasScannedProcesses = true,
                    )
                }
                return
            }
            AppProcessSnapshotCache.put(cacheKey, list)
            localState.update {
                it.copy(
                    appProcesses = list,
                    processSnapshotUnavailable = false,
                    hasScannedProcesses = true,
                )
            }
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            localState.update {
                it.copy(
                    processSnapshotUnavailable = true,
                    hasScannedProcesses = true,
                )
            }
        } finally {
            localState.update { it.copy(isScanningProcesses = false) }
        }
    }

    private suspend fun refreshSystemPolicy() {
        runCatching {
            val (unrestricted, label) = bridge.readSystemBatteryPolicy(packageName)
            val ignoring = bridge.isIgnoringBatteryOptimizations(packageName)
            Triple(unrestricted, ignoring, label)
        }.onSuccess { (unrestricted, ignoring, label) ->
            localState.update {
                it.copy(
                    systemPolicyLoaded = true,
                    systemUnrestricted = unrestricted,
                    systemIgnoringBatteryOpt = ignoring,
                    systemPolicyLabel = label,
                )
            }
        }
    }

    private fun buildUiState(
        app: InstalledAppUiModel,
        prefs: PrefsSnapshot,
        local: LocalProfileState,
        repoFrozen: Boolean = false,
    ): AppProfileUiState {
        val isMessageDozeActive = packageName in HookDecisions.resolveMessageDozePackages(prefs)
        val resolvedPolicyLabel = if (
            local.systemPolicyLoaded && !local.systemUnrestricted && local.systemIgnoringBatteryOpt
        ) {
            resolveSystemBatteryPolicyLabel(
                noRestrict = false,
                ignoringBatteryOptimizations = true,
                isMessageDozeActive = isMessageDozeActive,
            )
        } else {
            local.systemPolicyLabel
        }
        val isAppFrozen = when {
            local.appProcesses.isNotEmpty() ->
                local.appProcesses.all { it.freezeState == RootHelper.FreezeState.FROZEN }
            !local.hasScannedProcesses -> repoFrozen
            else -> false
        }
        return AppProfileUiState(
            app = app,
            isDualApp = isDualApp,
            inWhite = AppUidUtils.containsPolicyTarget(prefs.whiteAppSet, packageName, uid),
            inMessage = AppUidUtils.containsPolicyTarget(prefs.messageAppSet, packageName, uid),
            inForceFreeze = AppUidUtils.containsPolicyTarget(prefs.forceFreezeSet, packageName, uid),
            inBlockThaw = AppUidUtils.containsPolicyTarget(prefs.blockThawSet, packageName, uid),
            inForbidSync = AppUidUtils.containsPolicyTarget(prefs.forbidSyncBinderSet, packageName, uid),
            inNotFreezeFgs = AppUidUtils.containsPolicyTarget(prefs.notFreezeWhenHasFgsSet, packageName, uid),
            inIgnoreNetworkWake = AppUidUtils.containsPolicyTarget(prefs.ignoreNetworkWakeSet, packageName, uid),
            oomProtectLevel = OomProtectLevel.fromAdj(
                OomRetentionPolicy.resolveTargetAdj(prefs.oomProtectMap, packageName, uid)
            ),
            inDownloadProtect = AppUidUtils.containsPolicyTarget(prefs.downloadProtectSet, packageName, uid),
            postFreezeCompactEnabled = prefs.postFreezeCompact,
            appProcesses = local.appProcesses,
            isScanningProcesses = local.isScanningProcesses,
            processSnapshotUnavailable = local.processSnapshotUnavailable,
            hasScannedProcesses = local.hasScannedProcesses,
            systemUnrestricted = local.systemUnrestricted,
            systemPolicyLabel = resolvedPolicyLabel,
            isAppFrozen = isAppFrozen,
            isDiagnosingFreeze = local.isDiagnosingFreeze,
            freezeDiagnosisReport = local.freezeDiagnosisReport,
            freezeDiagnosisError = local.freezeDiagnosisError,
        )
    }

    companion object {
        /**
         * 进程扫描启动延迟，确保扫描落点稳定在转场动画结束之后。
         */
        const val PROCESS_SCAN_DELAY_MS = 460L
    }
}

private object AppProcessSnapshotCache {
    private const val MAX_ENTRIES = 8

    private val entries =
        object : LinkedHashMap<String, List<RootHelper.ProcessRawEntry>>(16, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, List<RootHelper.ProcessRawEntry>>?,
            ): Boolean = size > MAX_ENTRIES
        }

    @Synchronized
    fun get(cacheKey: String): List<RootHelper.ProcessRawEntry>? = entries[cacheKey]

    @Synchronized
    fun put(cacheKey: String, processes: List<RootHelper.ProcessRawEntry>) {
        entries[cacheKey] = processes
    }
}
