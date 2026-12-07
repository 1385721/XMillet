package io.github.univers629.millet.ui.data

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.Immutable
import io.github.univers629.millet.core.AppUidUtils
import io.github.univers629.millet.core.CloudConfigReader
import io.github.univers629.millet.core.CloudListCodec
import io.github.univers629.millet.core.ConflictEnvironmentDetector
import io.github.univers629.millet.core.ConflictReport
import io.github.univers629.millet.core.Logger
import io.github.univers629.millet.core.PolicyTemplate
import io.github.univers629.millet.core.PrefsSnapshot
import io.github.univers629.millet.core.RootHelper
import io.github.univers629.millet.core.SETTING_MILLET_NO_RESTRICT_APP
import io.github.univers629.millet.core.XposedPrefsBridge
import io.github.univers629.millet.ipc.MilletIpcContract
import io.github.univers629.millet.ipc.PowerKeeperBinderClient
import io.github.univers629.millet.ui.model.AppIconSource
import io.github.univers629.millet.ui.screen.AppCategoryFilter
import io.github.univers629.millet.ui.screen.InstalledAppUiModel
import io.github.univers629.millet.ui.screen.PolicyHubSummary
import io.github.univers629.millet.ui.screen.RunningProcessUiModel
import io.github.univers629.millet.ui.util.AppIconCache
import io.github.univers629.millet.ui.util.PolicyMembershipSnapshot
import io.github.univers629.millet.ui.util.PolicyTemplateApplier
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * 慢流包元数据（仅随应用安装/卸载/下拉刷新变化，与策略集合解耦）。
 */
data class RawPackageMeta(
    val appName: String,
    val packageName: String,
    val uid: Int,
    val versionName: String,
    val versionCode: Long,
    val isSystem: Boolean,
    val iconSource: AppIconSource? = null,
)

/**
 * 应用策略与模板子页共享的预计算派生快照（在后台计算线程随应用/策略变化增量维护）。
 *
 * 进入「应用策略」「策略模板」「模板详情」子页时直接以 O(1) 读取当前值作为首帧初始状态，
 * 避免新进场 ViewModel 以空列表冷启动导致的首帧闪烁与转场中段布局抖动。
 */
@Immutable
data class PolicyDerivedSnapshot(
    val sourceApps: List<InstalledAppUiModel> = emptyList(),
    val defaultFilteredApps: List<InstalledAppUiModel> = emptyList(),
    val defaultCategoryCounts: List<Int> = List(AppCategoryFilter.entries.size) { 0 },
    val templates: List<PolicyTemplate> = emptyList(),
    val membershipSnapshot: PolicyMembershipSnapshot = PolicyMembershipSnapshot(emptyMap()),
    val hubSummary: PolicyHubSummary = PolicyHubSummary(
        usageByTemplate = emptyMap(),
        appliedApps = 0,
        cloudInstalledCount = 0,
    ),
    val usersByTemplateId: Map<String, List<InstalledAppUiModel>> = emptyMap(),
)

internal fun computePolicyDerivedSnapshot(
    apps: List<InstalledAppUiModel>,
    prefs: PrefsSnapshot,
    templates: List<PolicyTemplate>,
): PolicyDerivedSnapshot {
    val defaultFiltered = ArrayList<InstalledAppUiModel>(apps.size)
    val categoryCounts = IntArray(AppCategoryFilter.entries.size)
    val cloudPackages = HashSet<String>()
    val snapshot = PolicyMembershipSnapshot.fromSnapshot(prefs)
    val usersByTemplate = HashMap<String, ArrayList<InstalledAppUiModel>>(templates.size)
    for (template in templates) {
        usersByTemplate[template.id] = ArrayList()
    }
    val usageCounts = HashMap<String, Int>(templates.size)
    var appliedApps = 0

    for (app in apps) {
        if (!app.isSystem || app.hasAnyConfig) {
            defaultFiltered.add(app)
            for (cat in AppCategoryFilter.entries) {
                if (cat.matches(app)) {
                    categoryCounts[cat.ordinal]++
                }
            }
        }
        if (app.inCloudDozeWhite || app.inCloudFrozenWhite || app.inCloudLaunchAllow) {
            cloudPackages.add(app.packageName)
        }
        val flags = snapshot.flagsOf(app)
        if (flags.isNotEmpty()) {
            val oom = snapshot.oomLevelOf(app)
            val targetable = PolicyTemplateApplier.isTargetable(app)
            var matchedAny = false
            for (template in templates) {
                if (template.matches(flags, oom)) {
                    usageCounts[template.id] = (usageCounts[template.id] ?: 0) + 1
                    matchedAny = true
                    if (targetable) {
                        usersByTemplate[template.id]?.add(app)
                    }
                }
            }
            if (matchedAny) appliedApps++
        }
    }

    val usageMap = LinkedHashMap<String, Int>(templates.size)
    val sortedUsersByTemplate = HashMap<String, List<InstalledAppUiModel>>(templates.size)
    for (template in templates) {
        usageMap[template.id] = usageCounts[template.id] ?: 0
        val users = usersByTemplate[template.id].orEmpty()
        sortedUsersByTemplate[template.id] = if (users.size <= 1) {
            users
        } else {
            users.sortedWith(compareBy<InstalledAppUiModel> { it.appName.lowercase() }.thenBy { it.isDualApp })
        }
    }

    return PolicyDerivedSnapshot(
        sourceApps = apps,
        defaultFilteredApps = defaultFiltered,
        defaultCategoryCounts = categoryCounts.toList(),
        templates = templates,
        membershipSnapshot = snapshot,
        hubSummary = PolicyHubSummary(
            usageByTemplate = usageMap,
            appliedApps = appliedApps,
            cloudInstalledCount = cloudPackages.size,
        ),
        usersByTemplateId = sortedUsersByTemplate,
    )
}

/** 已安装应用与双开包扫描数据源（支持纯 JVM 测试替身）。 */
interface InstalledPackageSource {
    suspend fun loadPrimaryPackages(): List<RawPackageMeta>
    suspend fun loadDualPackages(primaryByPackage: Map<String, RawPackageMeta>): Pair<List<RawPackageMeta>, Boolean>
    suspend fun prewarmTopIcons(apps: List<InstalledAppUiModel>) = Unit
}

/** 运行态、进程快照、云名单与系统省电策略数据源（支持纯 JVM 测试替身）。 */
interface RuntimeEnvironmentSource {
    suspend fun queryRuntimeStatus(): PowerKeeperBinderClient.RuntimeStatusSnapshot
    suspend fun queryRunningProcesses(): List<RunningProcessUiModel>?
    suspend fun loadFallbackCloudLists(): CloudListCodec.CloudLists?
    suspend fun readBatteryUnrestrictedPackages(): Set<String>
    suspend fun thawAllFrozenUids(): Int
    suspend fun queryKernelFreezerReport(): PowerKeeperBinderClient.KernelFreezerReport? = null
    suspend fun scanConflictEnvironment(allowRootPrompt: Boolean = false): ConflictReport =
        ConflictReport.EMPTY
    suspend fun refreshFrameworkState() = Unit
    suspend fun isPowerKeeperSilentWakeEligible(): Boolean = false
    suspend fun wakePowerKeeperIfEnabled(): Int? = null
    fun updatePackageMetaCache(packages: List<RawPackageMeta>) = Unit
}

internal class AndroidInstalledPackageSource(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : InstalledPackageSource {

    private val appContext: Context = context.applicationContext ?: context

    override suspend fun loadPrimaryPackages(): List<RawPackageMeta> = withContext(ioDispatcher) {
        val pm = appContext.packageManager
        // 单次 getInstalledPackages(0) 批量取得 versionName / versionCode / ApplicationInfo，
        // 避免逐包调用 getPackageInfo 产生 400+ 次同步 Binder IPC。
        val pkgInfos = runCatching {
            @Suppress("DEPRECATION")
            pm.getInstalledPackages(0)
        }.getOrNull()
        if (pkgInfos != null) {
            val result = ArrayList<RawPackageMeta>(pkgInfos.size)
            val seenKeys = HashSet<String>(pkgInfos.size)
            for (pInfo in pkgInfos) {
                val info = pInfo.applicationInfo ?: continue
                val pkg = pInfo.packageName.ifEmpty { info.packageName ?: continue }
                if (!seenKeys.add("$pkg:${info.uid}")) continue
                val isSys = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                val label = runCatching { pm.getApplicationLabel(info).toString() }.getOrNull().orEmpty().ifEmpty { pkg }
                val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    pInfo.longVersionCode
                } else {
                    @Suppress("DEPRECATION")
                    pInfo.versionCode.toLong()
                }
                result.add(
                    RawPackageMeta(
                        appName = label,
                        packageName = pkg,
                        uid = info.uid,
                        versionName = pInfo.versionName.orEmpty(),
                        versionCode = versionCode,
                        isSystem = isSys,
                        iconSource = AppIconSource.fromOrNull(info),
                    )
                )
            }
            return@withContext result
        }
        @Suppress("DEPRECATION")
        val installedList = pm.getInstalledApplications(0)
        val result = ArrayList<RawPackageMeta>(installedList.size)
        val seenKeys = HashSet<String>(installedList.size)
        for (info in installedList) {
            val pkg = info.packageName ?: continue
            if (!seenKeys.add("$pkg:${info.uid}")) continue
            val isSys = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            result.add(buildMeta(pm, pkg, info.uid, info, isSys))
        }
        result
    }

    override suspend fun loadDualPackages(
        primaryByPackage: Map<String, RawPackageMeta>,
    ): Pair<List<RawPackageMeta>, Boolean> = withContext(ioDispatcher) {
        val pm = appContext.packageManager
        val dualEntries = PowerKeeperBinderClient.queryDualApps() ?: return@withContext emptyList<RawPackageMeta>() to false
        val result = ArrayList<RawPackageMeta>(dualEntries.size)
        val seenKeys = HashSet<String>(dualEntries.size)
        for (entry in dualEntries) {
            if (!seenKeys.add("${entry.packageName}:${entry.uid}")) continue
            val primary = primaryByPackage[entry.packageName]
            val info = primary?.iconSource?.applicationInfo ?: runCatching {
                pm.getApplicationInfo(entry.packageName, 0)
            }.getOrNull()
            val isSys = (entry.flags and ApplicationInfo.FLAG_SYSTEM) != 0 ||
                (primary?.isSystem == true) ||
                (((info?.flags ?: 0) and ApplicationInfo.FLAG_SYSTEM) != 0)
            result.add(buildMeta(pm, entry.packageName, entry.uid, info, isSys, primary))
        }
        result to true
    }

    override suspend fun prewarmTopIcons(apps: List<InstalledAppUiModel>) {
        if (apps.isEmpty()) return
        val sources = apps.asSequence().mapNotNull { it.iconSource }.take(14).toList()
        if (sources.isEmpty()) return
        val sizePx = (48f * appContext.resources.displayMetrics.density).roundToInt().coerceAtLeast(1)
        AppIconCache.prewarmIcons(appContext, sources, sizePx, maxCount = 14)
    }

    private fun buildMeta(
        pm: PackageManager,
        pkg: String,
        uid: Int,
        info: ApplicationInfo?,
        isSystem: Boolean,
        primaryMeta: RawPackageMeta? = null,
    ): RawPackageMeta {
        val label = primaryMeta?.appName ?: info?.let {
            runCatching { pm.getApplicationLabel(it).toString() }.getOrNull()
        } ?: pkg
        val versionName: String
        val versionCode: Long
        if (primaryMeta != null) {
            versionName = primaryMeta.versionName
            versionCode = primaryMeta.versionCode
        } else {
            val pInfo = runCatching { pm.getPackageInfo(pkg, 0) }.getOrNull()
            versionName = pInfo?.versionName.orEmpty()
            versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pInfo?.longVersionCode ?: 0L
            } else {
                @Suppress("DEPRECATION")
                (pInfo?.versionCode ?: 0).toLong()
            }
        }
        return RawPackageMeta(
            appName = label,
            packageName = pkg,
            uid = uid,
            versionName = versionName,
            versionCode = versionCode,
            isSystem = isSystem,
            iconSource = AppIconSource.fromOrNull(info),
        )
    }
}

internal class AndroidRuntimeEnvironmentSource(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : RuntimeEnvironmentSource {

    private class CachedPkgLabel(
        val appName: String,
        val isSystem: Boolean,
        val iconSource: AppIconSource?,
    )

    private val appContext: Context = context.applicationContext ?: context

    @Volatile
    private var primaryPkgCache: Map<String, CachedPkgLabel> = emptyMap()
    private val fallbackPkgCache = ConcurrentHashMap<String, CachedPkgLabel>()

    override fun updatePackageMetaCache(packages: List<RawPackageMeta>) {
        if (packages.isEmpty()) {
            primaryPkgCache = emptyMap()
            fallbackPkgCache.clear()
            return
        }
        val next = HashMap<String, CachedPkgLabel>(packages.size)
        for (meta in packages) {
            if (!AppUidUtils.isDualAppUid(meta.uid) || !next.containsKey(meta.packageName)) {
                next[meta.packageName] = CachedPkgLabel(
                    appName = meta.appName,
                    isSystem = meta.isSystem,
                    iconSource = meta.iconSource,
                )
            }
        }
        primaryPkgCache = next
        fallbackPkgCache.clear()
    }

    override suspend fun queryRuntimeStatus(): PowerKeeperBinderClient.RuntimeStatusSnapshot =
        withContext(ioDispatcher) {
            if (!PowerKeeperBinderClient.pingAlive()) {
                PowerKeeperBinderClient.bindFromApp(appContext)
            }
            PowerKeeperBinderClient.queryRuntimeStatus()
        }

    override suspend fun queryRunningProcesses(): List<RunningProcessUiModel>? =
        withContext(ioDispatcher) {
            val pm = appContext.packageManager
            val snapshot = PowerKeeperBinderClient.queryProcessSnapshot() ?: return@withContext null
            val byPkgUid = LinkedHashMap<String, MutableList<RootHelper.ProcessRawEntry>>()
            for (raw in snapshot.entries) {
                if (raw.packageName.isBlank()) continue
                byPkgUid.getOrPut("${raw.packageName}:${raw.uid}") { ArrayList() }.add(raw)
            }
            if (byPkgUid.isEmpty()) return@withContext emptyList()
            byPkgUid.values.mapNotNull { rawEntries ->
                val first = rawEntries.firstOrNull() ?: return@mapNotNull null
                val pkg = first.packageName
                val uid = first.uid
                if (pkg == appContext.packageName) return@mapNotNull null
                if (!AppUidUtils.isManagedAppUid(uid, includeDualApp = true)) {
                    return@mapNotNull null
                }
                val cached = primaryPkgCache[pkg] ?: fallbackPkgCache[pkg]
                val label: String
                val isSys: Boolean
                val iconSource: AppIconSource?
                if (cached != null) {
                    label = cached.appName
                    isSys = cached.isSystem
                    iconSource = cached.iconSource
                } else {
                    val appInfo = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
                    label = appInfo?.let {
                        runCatching { pm.getApplicationLabel(it).toString().trim() }.getOrNull()
                    }.orEmpty().ifEmpty { pkg }
                    isSys = ((appInfo?.flags ?: 0) and ApplicationInfo.FLAG_SYSTEM) != 0
                    iconSource = AppIconSource.fromOrNull(appInfo)
                    if (appInfo != null && fallbackPkgCache.size < 128) {
                        fallbackPkgCache[pkg] = CachedPkgLabel(label, isSys, iconSource)
                    }
                }
                val pids = rawEntries.map { it.pid }
                val totalMemKb = rawEntries.sumOf { it.rssKb }
                val fTypes = rawEntries.map { it.freezerType }
                    .filter { it != RootHelper.FreezerType.UNKNOWN }.toSet()
                val kernelFrozenCount = rawEntries.count { it.freezeState == RootHelper.FreezeState.FROZEN }
                val unknownCount = rawEntries.count { it.freezeState == RootHelper.FreezeState.UNKNOWN }

                RunningProcessUiModel(
                    appName = label,
                    packageName = pkg,
                    uid = uid,
                    pids = pids,
                    isFrozen = kernelFrozenCount == rawEntries.size,
                    freezerTypes = fTypes,
                    processCount = rawEntries.size,
                    frozenCount = kernelFrozenCount,
                    unknownCount = unknownCount,
                    memSizeKb = totalMemKb,
                    formattedMemSize = RootHelper.formatMemSize(totalMemKb),
                    isSystem = isSys,
                    isDualApp = AppUidUtils.isDualAppUid(uid),
                    iconSource = iconSource,
                )
            }.sortedWith(
                compareByDescending<RunningProcessUiModel> { it.isFrozen }
                    .thenByDescending { it.memSizeKb }
                    .thenBy { it.appName.lowercase() }
            )
        }

    override suspend fun loadFallbackCloudLists(): CloudListCodec.CloudLists? =
        withContext(ioDispatcher) {
            val cloudConfig = CloudConfigReader.load(appContext, force = true)
            if (cloudConfig.isEmpty) {
                null
            } else {
                CloudListCodec.CloudLists(
                    dozeWhiteList = cloudConfig.dozeWhiteList,
                    frozenNewWhiteList = cloudConfig.frozenNewWhiteList,
                    launchRestrict = cloudConfig.launchRestrict,
                )
            }
        }

    override suspend fun readBatteryUnrestrictedPackages(): Set<String> =
        withContext(ioDispatcher) {
            runCatching {
                Settings.System.getString(
                    appContext.contentResolver,
                    SETTING_MILLET_NO_RESTRICT_APP,
                )
            }.getOrNull()
                ?.split(',')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.toHashSet()
                ?: emptySet()
        }

    override suspend fun thawAllFrozenUids(): Int = withContext(ioDispatcher) {
        PowerKeeperBinderClient.thawAllFrozenUids()
    }

    override suspend fun queryKernelFreezerReport(): PowerKeeperBinderClient.KernelFreezerReport? =
        withContext(ioDispatcher) {
            PowerKeeperBinderClient.queryKernelFreezerReport()
        }

    override suspend fun scanConflictEnvironment(allowRootPrompt: Boolean): ConflictReport =
        withContext(ioDispatcher) {
            ConflictEnvironmentDetector.scan(appContext, allowRootPrompt = allowRootPrompt)
        }

    override suspend fun refreshFrameworkState() {
        withContext(ioDispatcher) {
            XposedPrefsBridge.refreshFrameworkState()
        }
    }

    override suspend fun isPowerKeeperSilentWakeEligible(): Boolean = withContext(ioDispatcher) {
        val fw = XposedPrefsBridge.frameworkState.value
        if (fw.isServiceConnected && !fw.hasPowerKeeperScope) return@withContext false
        val state = runCatching {
            appContext.packageManager.getApplicationEnabledSetting(MilletIpcContract.PACKAGE_POWER_KEEPER)
        }.getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
        state != PackageManager.COMPONENT_ENABLED_STATE_DISABLED &&
            state != PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER &&
            state != PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED
    }

    override suspend fun wakePowerKeeperIfEnabled(): Int? = withContext(ioDispatcher) {
        PowerKeeperBinderClient.ensurePowerKeeperAlive(allowEnable = false)
    }
}

/**
 * 运行态、进程快照与已安装应用列表的响应式仓库。
 *
 * 将慢速变动的 `PackageManager` 元数据扫描与高频变动的策略集合（[PolicyRepository.prefsFlow]）、
 * 云端名单和系统省电无限制名单解耦：
 * - 并发冷启动/恢复请求通过 [packageScanMutex] 单飞合并，避免多倍重复 IPC；
 * - 修改任意应用策略开关时仅在内存合成 [installedAppsFlow]，0 次 `PackageManager` IPC；
 * - Binder 晚于首屏连上时仅增量补充双开列表，不重扫全机主用户包。
 */
class RuntimeAndAppsRepository(
    policyRepository: PolicyRepository,
    private val packageSource: InstalledPackageSource,
    private val environmentSource: RuntimeEnvironmentSource,
    private val scope: CoroutineScope,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val powerKeeperSettleDelaysMs: List<Long> = DEFAULT_POWER_KEEPER_SETTLE_DELAYS_MS,
) {
    private val packageScanMutex = Mutex()
    private val runtimeRefreshMutex = Mutex()
    private val kernelProbeMutex = Mutex()
    private val pkSettleMutex = Mutex()

    private var hasLoadedPrimaryPackages = false
    private var dualAppsSyncedFromBinder = false
    private var fallbackCloudAttempted = false
    private var lastKernelProbeAtMs = 0L

    private val _rawPackagesFlow = MutableStateFlow<List<RawPackageMeta>>(emptyList())
    private val _batteryUnrestrictedFlow = MutableStateFlow<Set<String>>(emptySet())
    private val _resolvedCloudListsFlow = MutableStateFlow<CloudListCodec.CloudLists?>(null)

    private val _runtimeStatusFlow = MutableStateFlow(PowerKeeperBinderClient.RuntimeStatusSnapshot())
    val runtimeStatusFlow: StateFlow<PowerKeeperBinderClient.RuntimeStatusSnapshot> =
        _runtimeStatusFlow.asStateFlow()

    private val _runtimeCheckedFlow = MutableStateFlow(false)
    val runtimeCheckedFlow: StateFlow<Boolean> = _runtimeCheckedFlow.asStateFlow()

    private val _isPowerKeeperSettlingFlow = MutableStateFlow(false)
    val isPowerKeeperSettlingFlow: StateFlow<Boolean> = _isPowerKeeperSettlingFlow.asStateFlow()

    private val _kernelReportFlow = MutableStateFlow<PowerKeeperBinderClient.KernelFreezerReport?>(null)
    val kernelReportFlow: StateFlow<PowerKeeperBinderClient.KernelFreezerReport?> =
        _kernelReportFlow.asStateFlow()

    private val _conflictReportFlow = MutableStateFlow(ConflictReport.EMPTY)
    val conflictReportFlow: StateFlow<ConflictReport> = _conflictReportFlow.asStateFlow()

    private var hasScannedConflicts = false

    private val _isKernelProbingFlow = MutableStateFlow(false)
    val isKernelProbingFlow: StateFlow<Boolean> = _isKernelProbingFlow.asStateFlow()

    private val _runningProcessesFlow = MutableStateFlow<List<RunningProcessUiModel>>(emptyList())
    val runningProcessesFlow: StateFlow<List<RunningProcessUiModel>> =
        _runningProcessesFlow.asStateFlow()

    private val _processSnapshotUnavailableFlow = MutableStateFlow(false)
    val processSnapshotUnavailableFlow: StateFlow<Boolean> =
        _processSnapshotUnavailableFlow.asStateFlow()

    private data class RunningAppIdentity(
        val packageName: String,
        val uid: Int,
        val appName: String,
        val isSystem: Boolean,
        val iconSource: AppIconSource?,
    )

    private val _isAppsRefreshingFlow = MutableStateFlow(false)
    val isAppsRefreshingFlow: StateFlow<Boolean> = _isAppsRefreshingFlow.asStateFlow()

    private val _hasLoadedAppsFlow = MutableStateFlow(false)
    val hasLoadedAppsFlow: StateFlow<Boolean> = _hasLoadedAppsFlow.asStateFlow()

    private val _isProcessesRefreshingFlow = MutableStateFlow(false)
    val isProcessesRefreshingFlow: StateFlow<Boolean> = _isProcessesRefreshingFlow.asStateFlow()

    private val _hasLoadedProcessesFlow = MutableStateFlow(false)
    val hasLoadedProcessesFlow: StateFlow<Boolean> = _hasLoadedProcessesFlow.asStateFlow()

    @Volatile
    private var lastPrewarmedSignature: List<String> = emptyList()

    val effectiveCloudListsFlow: StateFlow<CloudListCodec.CloudLists?> = combine(
        _runtimeStatusFlow,
        _resolvedCloudListsFlow,
    ) { status, fallback ->
        status.cloudLists?.takeUnless { it.isEmpty } ?: fallback
    }.stateIn(scope, SharingStarted.Eagerly, null)

    // 提取运行中受管应用身份并去重：既能补全被 PackageManager 列表权限或可见性遗漏的系统/双开应用，
    // 又避免 5 秒进程轮询因内存/冻结数变动反复触发全量应用重算。
    private val runningAppIdentitiesFlow = _runningProcessesFlow
        .map { procs ->
            procs.map { proc ->
                RunningAppIdentity(
                    packageName = proc.packageName,
                    uid = proc.uid,
                    appName = proc.appName,
                    isSystem = proc.isSystem,
                    iconSource = proc.iconSource,
                )
            }
        }
        .distinctUntilChanged()

    val installedAppsFlow: StateFlow<List<InstalledAppUiModel>> = combine(
        _rawPackagesFlow,
        policyRepository.prefsFlow,
        effectiveCloudListsFlow,
        _batteryUnrestrictedFlow,
        runningAppIdentitiesFlow,
    ) { rawPackages, prefs, cloudLists, batteryUnrestricted, runningApps ->
        assembleInstalledApps(
            rawPackages = rawPackages,
            prefs = prefs,
            cloudLists = cloudLists,
            batteryUnrestricted = batteryUnrestricted,
            runningApps = runningApps,
        )
    }
        .flowOn(computeDispatcher)
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    val policyDerivedFlow: StateFlow<PolicyDerivedSnapshot> = combine(
        installedAppsFlow,
        policyRepository.prefsFlow,
        policyRepository.templatesFlow,
    ) { apps, prefs, templates ->
        computePolicyDerivedSnapshot(apps, prefs, templates)
    }
        .flowOn(computeDispatcher)
        .stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = PolicyDerivedSnapshot(templates = policyRepository.templatesFlow.value),
        )

    init {
        scope.launch {
            policyDerivedFlow.collect { derived ->
                val topApps = derived.defaultFilteredApps.take(14)
                if (topApps.isEmpty()) return@collect
                val sig = topApps.map { "${it.packageName}:${it.uid}" }
                if (sig == lastPrewarmedSignature) return@collect
                lastPrewarmedSignature = sig
                try {
                    packageSource.prewarmTopIcons(topApps)
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Throwable) {
                }
            }
        }
    }

    suspend fun refreshInstalledPackages(force: Boolean = false, visible: Boolean = false) {
        if (visible) _isAppsRefreshingFlow.value = true
        try {
            // 始终顺便刷新系统包名级「无限制」名单（单次 Settings.System 字符串读取）
            refreshBatteryUnrestricted()
            packageScanMutex.withLock {
                if (hasLoadedPrimaryPackages && !force) {
                    syncDualAppsLocked()
                    return
                }
                val primary = packageSource.loadPrimaryPackages()
                val primaryByPkg = primary.associateBy { it.packageName }
                val (dual, dualLoaded) = packageSource.loadDualPackages(primaryByPkg)
                val merged = mergeRawPackages(primary, dual)
                environmentSource.updatePackageMetaCache(merged)
                _rawPackagesFlow.value = merged
                hasLoadedPrimaryPackages = true
                _hasLoadedAppsFlow.value = true
                if (dualLoaded) {
                    dualAppsSyncedFromBinder = true
                }
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            _hasLoadedAppsFlow.value = true
            Logger.error("加载应用策略失败", t)
        } finally {
            if (visible) _isAppsRefreshingFlow.value = false
        }
    }

    suspend fun refreshBatteryUnrestricted() {
        runCatching { environmentSource.readBatteryUnrestrictedPackages() }
            .onSuccess { _batteryUnrestrictedFlow.value = it }
    }

    suspend fun refreshRuntimeAndProcesses(
        visible: Boolean = false,
        beginPowerKeeperSettle: Boolean = false,
    ) {
        if (runtimeRefreshMutex.isLocked && !visible) return
        if (visible) _isProcessesRefreshingFlow.value = true
        try {
            runtimeRefreshMutex.withLock {
                val status = environmentSource.queryRuntimeStatus()
                val shouldEnterPkSettle = beginPowerKeeperSettle &&
                    status.binderAlive &&
                    status.greezeReady &&
                    !status.powerKeeperConnected
                if (shouldEnterPkSettle) {
                    _isPowerKeeperSettlingFlow.value = true
                } else if (!status.binderAlive || !status.greezeReady || status.powerKeeperConnected) {
                    _isPowerKeeperSettlingFlow.value = false
                }
                applyRuntimeStatusSnapshot(status)
                _runtimeCheckedFlow.value = true

                if (!status.binderAlive && status.cloudLists?.takeUnless { it.isEmpty } == null && !fallbackCloudAttempted) {
                    fallbackCloudAttempted = true
                    runCatching { environmentSource.loadFallbackCloudLists() }
                        .getOrNull()
                        ?.let { _resolvedCloudListsFlow.value = it }
                }

                if (status.binderAlive && hasLoadedPrimaryPackages && !dualAppsSyncedFromBinder) {
                    scope.launch {
                        packageScanMutex.withLock { syncDualAppsLocked() }
                    }
                }

                val procs = environmentSource.queryRunningProcesses()
                if (procs != null) {
                    _runningProcessesFlow.value = procs
                }
                _processSnapshotUnavailableFlow.value = procs == null
                _hasLoadedProcessesFlow.value = true

                if (!status.binderAlive) {
                    _kernelReportFlow.value = null
                    lastKernelProbeAtMs = 0L
                } else {
                    val currentReport = _kernelReportFlow.value
                    // 若上次内核证据尚未确认且当前已出现冻结记账 UID，在本次进程快照完成后顺延补测一次。
                    if (currentReport != null && !currentReport.confirmed && status.frozenUids.isNotEmpty()) {
                        scope.launch {
                            refreshKernelDiagnostics(force = false)
                        }
                    }
                }
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            _isPowerKeeperSettlingFlow.value = false
            _runtimeCheckedFlow.value = true
            _processSnapshotUnavailableFlow.value = true
            _hasLoadedProcessesFlow.value = true
            Logger.error("刷新进程快照失败", t)
        } finally {
            if (visible) _isProcessesRefreshingFlow.value = false
        }
    }

    /**
     * 冷启动或切回前台时若 `system_server` 已在线而 `PowerKeeper` 尚未完成回调握手，
     * 在有界宽限期内先刷新框架作用域状态、在未禁用且作用域完整时触发不改写启用态的轻量唤醒，
     * 再按短间隔复查 `queryRuntimeStatus()`；连上后立刻收敛并退出，避免首屏误闪黄卡。
     */
    suspend fun settlePowerKeeperConnection() {
        if (pkSettleMutex.isLocked) return
        pkSettleMutex.withLock {
            val initial = _runtimeStatusFlow.value
            if (!initial.binderAlive || !initial.greezeReady || initial.powerKeeperConnected) {
                _isPowerKeeperSettlingFlow.value = false
                return
            }
            _isPowerKeeperSettlingFlow.value = true
            try {
                try {
                    environmentSource.refreshFrameworkState()
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Throwable) {
                }

                if (!environmentSource.isPowerKeeperSilentWakeEligible()) {
                    return
                }

                val wakeBits = try {
                    environmentSource.wakePowerKeeperIfEnabled()
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Throwable) {
                    null
                }

                if (wakeBits != null && (wakeBits and MilletIpcContract.ENSURE_PK_BIT_CONNECTED) != 0) {
                    val latest = environmentSource.queryRuntimeStatus()
                    applyRuntimeStatusSnapshot(latest)
                    if (latest.powerKeeperConnected || !latest.binderAlive || !latest.greezeReady) {
                        return
                    }
                }

                for (waitMs in powerKeeperSettleDelaysMs) {
                    if (waitMs > 0L) delay(waitMs)
                    val latest = environmentSource.queryRuntimeStatus()
                    applyRuntimeStatusSnapshot(latest)
                    if (latest.powerKeeperConnected || !latest.binderAlive || !latest.greezeReady) {
                        return
                    }
                }
            } finally {
                _isPowerKeeperSettlingFlow.value = false
            }
        }
    }

    private fun applyRuntimeStatusSnapshot(status: PowerKeeperBinderClient.RuntimeStatusSnapshot) {
        _runtimeStatusFlow.value = status
        val wireCloud = status.cloudLists?.takeUnless { it.isEmpty }
        if (wireCloud != null) {
            _resolvedCloudListsFlow.value = wireCloud
        }
    }

    /**
     * 单飞探测内核冻结器证据、官方 Millet 后端与 XposedService 框架状态。
     *
     * 非强制路径（首页冷启动/自动补测）：
     * - 并发调用直接合并；
     * - 已有确认通过（`confirmed && backend == "READY"`）结果或距上次探测不足 10 秒时直接跳过，避免重复 `/proc` 扫描。
     * 强制路径（手动点击刷新或打开「运行环境与服务检测」）：串行等待互斥锁后执行最新探测。
     */
    suspend fun refreshKernelDiagnostics(force: Boolean = false) {
        if (!_runtimeStatusFlow.value.binderAlive) {
            _kernelReportFlow.value = null
            lastKernelProbeAtMs = 0L
            if (force || !hasScannedConflicts) {
                kernelProbeMutex.withLock {
                    if (force || !hasScannedConflicts) {
                        _isKernelProbingFlow.value = true
                        try {
                            runCatching {
                                environmentSource.scanConflictEnvironment(allowRootPrompt = false)
                            }
                                .onSuccess {
                                    _conflictReportFlow.value = it
                                    hasScannedConflicts = true
                                }
                        } finally {
                            _isKernelProbingFlow.value = false
                        }
                    }
                }
            }
            return
        }
        if (!force && (kernelProbeMutex.isLocked || shouldSkipBackgroundKernelProbe())) return
        kernelProbeMutex.withLock {
            if (!_runtimeStatusFlow.value.binderAlive) {
                _kernelReportFlow.value = null
                lastKernelProbeAtMs = 0L
                return
            }
            if (!force && shouldSkipBackgroundKernelProbe()) return
            _isKernelProbingFlow.value = true
            try {
                try {
                    environmentSource.refreshFrameworkState()
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Throwable) {
                }
                if (force || !hasScannedConflicts) {
                    try {
                        _conflictReportFlow.value =
                            environmentSource.scanConflictEnvironment(allowRootPrompt = force)
                        hasScannedConflicts = true
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Throwable) {
                    }
                }
                val report = try {
                    environmentSource.queryKernelFreezerReport()
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Throwable) {
                    PowerKeeperBinderClient.KernelFreezerReport()
                }
                _kernelReportFlow.value = report
                lastKernelProbeAtMs = clockMs()
            } finally {
                _isKernelProbingFlow.value = false
            }
        }
    }

    private fun shouldSkipBackgroundKernelProbe(): Boolean {
        val current = _kernelReportFlow.value ?: return false
        if (current.confirmed && current.backend == "READY") return true
        val elapsed = clockMs() - lastKernelProbeAtMs
        return elapsed in 0 until KERNEL_PROBE_MIN_INTERVAL_MS
    }

    companion object {
        internal const val KERNEL_PROBE_MIN_INTERVAL_MS = 10_000L
        internal val DEFAULT_POWER_KEEPER_SETTLE_DELAYS_MS: List<Long> = listOf(300L, 500L, 800L, 1_200L)
    }

    suspend fun thawAllFrozenUids(): Int {
        val count = environmentSource.thawAllFrozenUids()
        refreshRuntimeAndProcesses(visible = false)
        return count
    }

    /**
     * 仅在前台生命周期（`Lifecycle.State.STARTED`）内调用：退后台或息屏立即由调用方协程取消。
     */
    suspend fun runForegroundPollingLoop(intervalMsProvider: () -> Long) {
        while (currentCoroutineContext().isActive) {
            delay(intervalMsProvider())
            refreshRuntimeAndProcesses(visible = false)
        }
    }

    private suspend fun syncDualAppsLocked() {
        if (dualAppsSyncedFromBinder || !hasLoadedPrimaryPackages || !_runtimeStatusFlow.value.binderAlive) return
        val current = _rawPackagesFlow.value
        val primaryOnly = current.filterNot { AppUidUtils.isDualAppUid(it.uid) }
        val primaryByPkg = primaryOnly.associateBy { it.packageName }
        val (dual, dualLoaded) = packageSource.loadDualPackages(primaryByPkg)
        if (dualLoaded) {
            _rawPackagesFlow.value = mergeRawPackages(primaryOnly, dual)
            dualAppsSyncedFromBinder = true
        }
    }

    private fun mergeRawPackages(
        primary: List<RawPackageMeta>,
        dual: List<RawPackageMeta>,
    ): List<RawPackageMeta> {
        if (dual.isEmpty()) return primary
        val seen = HashSet<String>(primary.size + dual.size)
        val merged = ArrayList<RawPackageMeta>(primary.size + dual.size)
        for (item in primary) {
            if (seen.add("${item.packageName}:${item.uid}")) merged.add(item)
        }
        for (item in dual) {
            if (seen.add("${item.packageName}:${item.uid}")) merged.add(item)
        }
        return merged
    }

    private fun assembleInstalledApps(
        rawPackages: List<RawPackageMeta>,
        prefs: PrefsSnapshot,
        cloudLists: CloudListCodec.CloudLists?,
        batteryUnrestricted: Set<String>,
        runningApps: List<RunningAppIdentity>,
    ): List<InstalledAppUiModel> {
        if (rawPackages.isEmpty() && runningApps.isEmpty()) return emptyList()
        val seenKeys = HashSet<String>(rawPackages.size + 16)
        val primaryByPkg = HashMap<String, RawPackageMeta>(rawPackages.size)
        val result = ArrayList<InstalledAppUiModel>(rawPackages.size + 16)

        fun toUiModel(meta: RawPackageMeta): InstalledAppUiModel {
            val pkg = meta.packageName
            val uid = meta.uid
            return InstalledAppUiModel(
                appName = meta.appName,
                packageName = pkg,
                uid = uid,
                versionName = meta.versionName,
                versionCode = meta.versionCode,
                isSystem = meta.isSystem,
                iconSource = meta.iconSource,
                inWhiteSet = AppUidUtils.containsPolicyTarget(prefs.whiteAppSet, pkg, uid),
                inMessageSet = AppUidUtils.containsPolicyTarget(prefs.messageAppSet, pkg, uid),
                inForceFreezeSet = AppUidUtils.containsPolicyTarget(prefs.forceFreezeSet, pkg, uid),
                inBlockThawSet = AppUidUtils.containsPolicyTarget(prefs.blockThawSet, pkg, uid),
                inForbidSyncSet = AppUidUtils.containsPolicyTarget(prefs.forbidSyncBinderSet, pkg, uid),
                inNotFreezeFgsSet = AppUidUtils.containsPolicyTarget(prefs.notFreezeWhenHasFgsSet, pkg, uid),
                inBatteryWhiteSet = !AppUidUtils.isDualAppUid(uid) && pkg in batteryUnrestricted,
                inCloudDozeWhite = cloudLists != null && pkg in cloudLists.dozeWhiteList,
                inCloudFrozenWhite = cloudLists != null && pkg in cloudLists.frozenNewWhiteList,
                inCloudLaunchAllow = cloudLists != null && pkg in cloudLists.launchRestrict,
                oomProtectAdj = io.github.univers629.millet.core.OomRetentionPolicy.resolveTargetAdj(
                    prefs.oomProtectMap,
                    pkg,
                    uid,
                ),
                inDownloadProtectSet = AppUidUtils.containsPolicyTarget(prefs.downloadProtectSet, pkg, uid),
            )
        }

        for (meta in rawPackages) {
            if (!AppUidUtils.isDualAppUid(meta.uid)) {
                primaryByPkg[meta.packageName] = meta
            }
            if (!seenKeys.add("${meta.packageName}:${meta.uid}")) continue
            result.add(toUiModel(meta))
        }

        for (proc in runningApps) {
            if (!AppUidUtils.isManagedAppUid(proc.uid)) continue
            if (!seenKeys.add("${proc.packageName}:${proc.uid}")) continue
            val primary = primaryByPkg[proc.packageName]
            val fallbackMeta = RawPackageMeta(
                appName = primary?.appName ?: proc.appName,
                packageName = proc.packageName,
                uid = proc.uid,
                versionName = primary?.versionName.orEmpty(),
                versionCode = primary?.versionCode ?: 0L,
                isSystem = primary?.isSystem ?: proc.isSystem,
                iconSource = primary?.iconSource ?: proc.iconSource,
            )
            result.add(toUiModel(fallbackMeta))
        }

        result.sortWith(
            compareByDescending<InstalledAppUiModel> { it.hasAnyConfig }
                .thenBy { it.appName.lowercase() }
                .thenBy { it.packageName }
                .thenBy { it.isDualApp }
        )
        return result
    }
}
