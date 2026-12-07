package io.github.univers629.millet.ui.vm

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.univers629.millet.core.CloudListCodec
import io.github.univers629.millet.core.PrefsDefaults
import io.github.univers629.millet.core.PrefsKeys
import io.github.univers629.millet.ui.data.PolicyRepository
import io.github.univers629.millet.ui.data.RuntimeAndAppsRepository
import io.github.univers629.millet.ui.screen.InstalledAppUiModel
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

/** PowerKeeper 云端配置库的三条白名单分类。 */
enum class CloudWhitelistTab(
    val title: String,
    val configKey: String,
    /** 界面上展示的名单键名：首字母大写（系统云端配置库里是驼峰 / 小驼峰）。 */
    val displayKey: String,
    val description: String,
) {
    DOZE(
        title = "云免冻",
        configKey = "dozeWhiteListApps",
        displayKey = "DozeWhiteListApps",
        description = "Doze 深度休眠云端白名单：进入深度休眠时由系统豁免的应用。",
    ),
    FROZEN(
        title = "云墓碑白",
        configKey = "FrozenNewWhiteList",
        displayKey = "FrozenNewWhiteList",
        description = "新版墓碑云端白名单：PowerKeeper / Greezer 官方默认免冻结名单。",
    ),
    LAUNCH(
        title = "云启动放行",
        configKey = "launchRestrict",
        displayKey = "LaunchRestrict",
        description = "启动限制云端放行名单：受限时段内仍允许后台启动的应用。",
    );

    fun packagesOf(lists: CloudListCodec.CloudLists): Set<String> = when (this) {
        DOZE -> lists.dozeWhiteList
        FROZEN -> lists.frozenNewWhiteList
        LAUNCH -> lists.launchRestrict
    }
}

@Immutable
data class CloudWhitelistUiState(
    val effectiveLists: CloudListCodec.CloudLists? = null,
    val selectedTabIndex: Int = 0,
    val searchQuery: String = "",
    val showUninstalled: Boolean = false,
    val tabPackageCount: Int = 0,
    val installedPkgCount: Int = 0,
    val uninstalledCount: Int = 0,
    val uninstalledBadgeCount: Int = 0,
    val installedMatches: List<InstalledAppUiModel> = emptyList(),
    val uninstalledMatches: List<String> = emptyList(),
    val blockCloudDoze: Boolean = PrefsDefaults.BLOCK_CLOUD_DOZE_WHITELIST,
    val blockCloudFrozen: Boolean = PrefsDefaults.BLOCK_CLOUD_FROZEN_WHITELIST,
    val isRefreshing: Boolean = false,
    val isComputing: Boolean = false,
)

/**
 * 官方云白名单子页面 ViewModel：将包名索引、已安装/未安装排序与 150ms 防抖搜索全部下沉至后台计算线程，
 * 避免进场、切换分类或展开上千条未安装包名时阻塞主线程。
 */
class CloudWhitelistViewModel(
    private val policyRepo: PolicyRepository,
    private val runtimeRepo: RuntimeAndAppsRepository,
    computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

    private val selectedTabIndexFlow = MutableStateFlow(0)
    private val searchQueryFlow = MutableStateFlow("")
    private val showUninstalledFlow = MutableStateFlow(false)

    private val appsIndexFlow: Flow<Pair<List<InstalledAppUiModel>, Map<String, List<InstalledAppUiModel>>>> =
        runtimeRepo.installedAppsFlow
            .map { apps -> apps to apps.groupBy { it.packageName } }
            .flowOn(computeDispatcher)

    private val computedStateFlow: Flow<CloudWhitelistUiState> = combine(
        runtimeRepo.effectiveCloudListsFlow,
        appsIndexFlow,
        policyRepo.prefsFlow,
        runtimeRepo.isAppsRefreshingFlow,
        runtimeRepo.isProcessesRefreshingFlow,
        selectedTabIndexFlow,
        searchQueryFlow.debouncedSearchQuery(),
        showUninstalledFlow,
    ) { values ->
        val cloudLists = values[0] as CloudListCodec.CloudLists?
        @Suppress("UNCHECKED_CAST")
        val (apps, appsByPackage) = values[1] as Pair<List<InstalledAppUiModel>, Map<String, List<InstalledAppUiModel>>>
        val prefs = values[2] as io.github.univers629.millet.core.PrefsSnapshot
        val appsRefreshing = values[3] as Boolean
        val procsRefreshing = values[4] as Boolean
        val selectedTabIndex = values[5] as Int
        val debouncedQuery = values[6] as String
        val showUninstalled = values[7] as Boolean

        val effectiveLists = if (cloudLists != null && !cloudLists.isEmpty) {
            cloudLists
        } else {
            val fromApps = CloudListCodec.CloudLists(
                dozeWhiteList = apps.asSequence().filter { it.inCloudDozeWhite }.map { it.packageName }.toSet(),
                frozenNewWhiteList = apps.asSequence().filter { it.inCloudFrozenWhite }.map { it.packageName }.toSet(),
                launchRestrict = apps.asSequence().filter { it.inCloudLaunchAllow }.map { it.packageName }.toSet(),
            )
            fromApps.takeUnless { it.isEmpty }
        }

        val currentTab = CloudWhitelistTab.entries.getOrElse(selectedTabIndex) { CloudWhitelistTab.DOZE }
        val tabPackages = effectiveLists?.let { currentTab.packagesOf(it) }.orEmpty()
        val q = debouncedQuery.trim()

        val installedList = ArrayList<InstalledAppUiModel>()
        var uninstalledCount = 0
        val uninstalledList = if (showUninstalled || q.isNotEmpty()) ArrayList<String>() else null

        for (pkg in tabPackages) {
            val installedForPkg = appsByPackage[pkg]
            if (installedForPkg != null && installedForPkg.isNotEmpty()) {
                for (app in installedForPkg) {
                    if (q.isEmpty() ||
                        app.appName.contains(q, ignoreCase = true) ||
                        app.packageName.contains(q, ignoreCase = true) ||
                        app.uid.toString().contains(q)
                    ) {
                        installedList.add(app)
                    }
                }
            } else {
                uninstalledCount++
                if (uninstalledList != null && (q.isEmpty() || pkg.contains(q, ignoreCase = true))) {
                    uninstalledList.add(pkg)
                }
            }
        }

        installedList.sortWith(
            compareByDescending<InstalledAppUiModel> { it.hasAnyConfig }
                .thenBy { it.appName.lowercase() }
                .thenBy { it.packageName }
                .thenBy { it.isDualApp }
        )
        uninstalledList?.sort()

        val uninstalledMatches = uninstalledList ?: emptyList()
        val uninstalledBadgeCount = if (q.isEmpty()) uninstalledCount else uninstalledMatches.size

        CloudWhitelistUiState(
            effectiveLists = effectiveLists,
            selectedTabIndex = selectedTabIndex,
            searchQuery = debouncedQuery,
            showUninstalled = showUninstalled,
            tabPackageCount = tabPackages.size,
            installedPkgCount = (tabPackages.size - uninstalledCount).coerceAtLeast(0),
            uninstalledCount = uninstalledCount,
            uninstalledBadgeCount = uninstalledBadgeCount,
            installedMatches = installedList,
            uninstalledMatches = uninstalledMatches,
            blockCloudDoze = prefs.blockCloudDozeWhitelist,
            blockCloudFrozen = prefs.blockCloudFrozenWhitelist,
            isRefreshing = appsRefreshing || procsRefreshing,
            isComputing = false,
        )
    }.flowOn(computeDispatcher)

    val uiState: StateFlow<CloudWhitelistUiState> = combine(
        computedStateFlow,
        searchQueryFlow,
    ) { computed, rawQuery ->
        if (computed.searchQuery == rawQuery) computed else computed.copy(searchQuery = rawQuery)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = CloudWhitelistUiState(
            effectiveLists = runtimeRepo.effectiveCloudListsFlow.value,
            blockCloudDoze = policyRepo.prefsFlow.value.blockCloudDozeWhitelist,
            blockCloudFrozen = policyRepo.prefsFlow.value.blockCloudFrozenWhitelist,
            isRefreshing = runtimeRepo.isAppsRefreshingFlow.value || runtimeRepo.isProcessesRefreshingFlow.value,
            isComputing = true,
        ),
    )

    fun setSelectedTabIndex(index: Int) {
        selectedTabIndexFlow.value = index.coerceIn(0, CloudWhitelistTab.entries.lastIndex)
    }

    fun setSearchQuery(query: String) {
        searchQueryFlow.value = query
    }

    fun toggleShowUninstalled() {
        showUninstalledFlow.value = !showUninstalledFlow.value
    }

    fun setShowUninstalled(show: Boolean) {
        showUninstalledFlow.value = show
    }

    fun setCloudDozeEnabled(enabled: Boolean) {
        policyRepo.setBoolean(PrefsKeys.BLOCK_CLOUD_DOZE_WHITELIST, !enabled)
    }

    fun setCloudFrozenEnabled(enabled: Boolean) {
        policyRepo.setBoolean(PrefsKeys.BLOCK_CLOUD_FROZEN_WHITELIST, !enabled)
    }

    fun refresh() {
        viewModelScope.launch {
            runtimeRepo.refreshRuntimeAndProcesses(visible = true)
            runtimeRepo.refreshInstalledPackages(force = true, visible = true)
        }
    }
}
