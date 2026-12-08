package io.github.univers629.millet.ui.vm

import android.content.SharedPreferences
import io.github.univers629.millet.core.CloudListCodec
import io.github.univers629.millet.core.PolicyFlag
import io.github.univers629.millet.core.PolicyTemplate
import io.github.univers629.millet.ipc.PowerKeeperBinderClient
import io.github.univers629.millet.ui.MainDispatcherRule
import io.github.univers629.millet.ui.data.InMemorySharedPreferences
import io.github.univers629.millet.ui.data.InstalledPackageSource
import io.github.univers629.millet.ui.data.PolicyRepository
import io.github.univers629.millet.ui.data.PolicyWriter
import io.github.univers629.millet.ui.data.RawPackageMeta
import io.github.univers629.millet.ui.data.RuntimeAndAppsRepository
import io.github.univers629.millet.ui.data.RuntimeEnvironmentSource
import io.github.univers629.millet.ui.screen.RunningProcessUiModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CloudAndTemplatePickerViewModelTest {

    @get:Rule
    val mainRule = MainDispatcherRule(StandardTestDispatcher())

    private class DirectWriter(private val prefs: SharedPreferences) : PolicyWriter {
        override fun putBoolean(key: String, value: Boolean) {
            prefs.edit().putBoolean(key, value).apply()
        }
        override fun putDetailedLogging(enabled: Boolean) = Unit
        override fun putStringSets(updates: Map<String, Set<String>>, notifyKey: String) {
            val editor = prefs.edit()
            for ((k, v) in updates) editor.putStringSet(k, LinkedHashSet(v))
            editor.apply()
        }
        override fun saveCustomTemplate(id: String?, name: String, flags: Set<PolicyFlag>): PolicyTemplate? = null
        override fun deleteCustomTemplate(id: String) = Unit
    }

    private class FakePackageSource : InstalledPackageSource {
        override suspend fun loadPrimaryPackages(): List<RawPackageMeta> = listOf(
            RawPackageMeta("微信", "com.tencent.mm", 10123, "8.0", 1L, isSystem = false),
            RawPackageMeta("淘宝", "com.taobao.taobao", 10124, "10.0", 1L, isSystem = false),
            RawPackageMeta("系统相册", "com.miui.gallery", 10045, "1.0", 1L, isSystem = true),
        )

        override suspend fun loadDualPackages(primaryByPackage: Map<String, RawPackageMeta>) =
            emptyList<RawPackageMeta>() to false
    }

    private class FakeRuntimeSource(
        private val processes: List<RunningProcessUiModel> = emptyList(),
    ) : RuntimeEnvironmentSource {
        override suspend fun queryRuntimeStatus() = PowerKeeperBinderClient.RuntimeStatusSnapshot(
            binderAlive = true,
            cloudLists = CloudListCodec.CloudLists(
                dozeWhiteList = setOf("com.taobao.taobao", "com.example.uninstalled.a", "com.example.uninstalled.b"),
                frozenNewWhiteList = setOf("com.tencent.mm"),
                launchRestrict = setOf("com.miui.gallery"),
            ),
        )
        override suspend fun queryRunningProcesses(): List<RunningProcessUiModel> = processes
        override suspend fun loadFallbackCloudLists(): CloudListCodec.CloudLists? = null
        override suspend fun readBatteryUnrestrictedPackages(): Set<String> = emptySet()
        override suspend fun thawAllFrozenUids(): Int = 0
    }

    @Test
    fun cloudWhitelistViewModelComputesTabsAndDebouncedSearchOffMain() = runTest(mainRule.dispatcher) {
        val prefs = InMemorySharedPreferences()
        val policyRepo = PolicyRepository(prefs, DirectWriter(prefs))
        val repoScope = CoroutineScope(SupervisorJob() + mainRule.dispatcher)
        val runtimeRepo = RuntimeAndAppsRepository(
            policyRepository = policyRepo,
            packageSource = FakePackageSource(),
            environmentSource = FakeRuntimeSource(),
            scope = repoScope,
            computeDispatcher = mainRule.dispatcher,
        )
        val vm = CloudWhitelistViewModel(policyRepo, runtimeRepo, computeDispatcher = mainRule.dispatcher)
        val collector = launch { vm.uiState.collect() }

        runtimeRepo.refreshRuntimeAndProcesses()
        runtimeRepo.refreshInstalledPackages()
        testScheduler.advanceUntilIdle()

        val dozeState = vm.uiState.value
        assertFalse(dozeState.isComputing)
        assertEquals(3, dozeState.tabPackageCount)
        assertEquals(1, dozeState.installedPkgCount)
        assertEquals(2, dozeState.uninstalledCount)
        assertEquals(listOf("com.taobao.taobao"), dozeState.installedMatches.map { it.packageName })
        assertTrue(dozeState.uninstalledMatches.isEmpty())

        // Expand uninstalled package list
        vm.toggleShowUninstalled()
        testScheduler.advanceUntilIdle()
        assertEquals(
            listOf("com.example.uninstalled.a", "com.example.uninstalled.b"),
            vm.uiState.value.uninstalledMatches,
        )

        // Debounced search filters uninstalled list while echoing raw query immediately
        vm.setSearchQuery("uninstalled.b")
        testScheduler.advanceUntilIdle()
        assertEquals("uninstalled.b", vm.uiState.value.searchQuery)
        assertTrue(vm.uiState.value.installedMatches.isEmpty())
        assertEquals(listOf("com.example.uninstalled.b"), vm.uiState.value.uninstalledMatches)
        assertEquals(1, vm.uiState.value.uninstalledBadgeCount)

        // Switch tab to FROZEN and clear search
        vm.setSearchQuery("")
        vm.setSelectedTabIndex(CloudWhitelistTab.FROZEN.ordinal)
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("com.tencent.mm"), vm.uiState.value.installedMatches.map { it.packageName })
        assertEquals(0, vm.uiState.value.uninstalledCount)

        collector.cancel()
        repoScope.cancel()
    }

    @Test
    fun templateDetailPickerComputesCandidatesLazilyWithPreformattedLabels() = runTest(mainRule.dispatcher) {
        val prefs = InMemorySharedPreferences()
        val policyRepo = PolicyRepository(prefs, DirectWriter(prefs))
        val repoScope = CoroutineScope(SupervisorJob() + mainRule.dispatcher)
        val runtimeRepo = RuntimeAndAppsRepository(
            policyRepository = policyRepo,
            packageSource = FakePackageSource(),
            environmentSource = FakeRuntimeSource(),
            scope = repoScope,
            computeDispatcher = mainRule.dispatcher,
        )
        runtimeRepo.refreshRuntimeAndProcesses()
        runtimeRepo.refreshInstalledPackages()
        policyRepo.toggleAppPolicy("com.taobao.taobao", 10124, PolicyFlag.WHITE, true)
        testScheduler.advanceUntilIdle()

        val vm = PolicyTemplateDetailViewModel(
            templateId = "builtin_unrestricted",
            policyRepo = policyRepo,
            runtimeRepo = runtimeRepo,
            computeDispatcher = mainRule.dispatcher,
        )
        val collector = launch { vm.pickerUiState.collect() }
        testScheduler.advanceUntilIdle()

        // Closed picker keeps candidates empty
        assertTrue(vm.pickerUiState.value.candidates.isEmpty())

        // Opening picker excludes already-matched Taobao and hides unconfigured system Gallery by default
        vm.setPickerOpen(true)
        testScheduler.advanceUntilIdle()
        val openState = vm.pickerUiState.value
        assertFalse(openState.isLoading)
        assertEquals(listOf("com.tencent.mm"), openState.candidates.map { it.app.packageName })
        assertEquals("未配置", openState.candidates.first().stateLabel)

        // Configuring MESSAGE on WeChat updates its preformatted label off main thread
        policyRepo.toggleAppPolicy("com.tencent.mm", 10123, PolicyFlag.MESSAGE, true)
        testScheduler.advanceUntilIdle()
        assertTrue(vm.pickerUiState.value.candidates.first().stateLabel.startsWith("当前："))

        // Including system apps reveals Gallery
        vm.togglePickerIncludeSystem()
        testScheduler.advanceUntilIdle()
        assertEquals(
            setOf("com.tencent.mm", "com.miui.gallery"),
            vm.pickerUiState.value.candidates.map { it.app.packageName }.toSet(),
        )

        // Search filters by name
        vm.setPickerQuery("相册")
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("com.miui.gallery"), vm.pickerUiState.value.candidates.map { it.app.packageName })

        collector.cancel()
        repoScope.cancel()
    }

    @Test
    fun templatePickerMergesRunningPrimarySystemAppAndSurfacesAlreadyUsingHint() = runTest(mainRule.dispatcher) {
        val prefs = InMemorySharedPreferences()
        val policyRepo = PolicyRepository(prefs, DirectWriter(prefs))
        val repoScope = CoroutineScope(SupervisorJob() + mainRule.dispatcher)
        val runningMarket = RunningProcessUiModel(
            packageName = "com.xiaomi.market",
            appName = "应用商店",
            uid = 10168,
            pids = listOf(4200),
            isFrozen = false,
            isSystem = true,
            processCount = 1,
            memSizeKb = 4096L,
            formattedMemSize = "4.0 MB",
        )
        val runtimeRepo = RuntimeAndAppsRepository(
            policyRepository = policyRepo,
            packageSource = FakePackageSource(),
            environmentSource = FakeRuntimeSource(processes = listOf(runningMarket)),
            scope = repoScope,
            computeDispatcher = mainRule.dispatcher,
        )
        runtimeRepo.refreshRuntimeAndProcesses()
        runtimeRepo.refreshInstalledPackages()
        policyRepo.toggleAppPolicy("com.taobao.taobao", 10124, PolicyFlag.WHITE, true)
        testScheduler.advanceUntilIdle()

        val vm = PolicyTemplateDetailViewModel(
            templateId = "builtin_unrestricted",
            policyRepo = policyRepo,
            runtimeRepo = runtimeRepo,
            computeDispatcher = mainRule.dispatcher,
        )
        val collector = launch { vm.pickerUiState.collect() }
        vm.setPickerOpen(true)
        testScheduler.advanceUntilIdle()

        // By default (includeSystem=false, blank query), unconfigured system Market is hidden
        assertFalse(vm.pickerUiState.value.includeSystem)
        assertEquals(listOf("com.tencent.mm"), vm.pickerUiState.value.candidates.map { it.app.packageName })

        // Non-blank search by name auto-includes system apps, including running primary apps absent from PackageManager
        vm.setPickerQuery("应用商店")
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("com.xiaomi.market"), vm.pickerUiState.value.candidates.map { it.app.packageName })

        // Non-blank search by UID also matches running system app
        vm.setPickerQuery("10168")
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("com.xiaomi.market"), vm.pickerUiState.value.candidates.map { it.app.packageName })

        // Toggling includeSystem with blank query includes Market alongside Gallery and WeChat
        vm.setPickerQuery("")
        vm.togglePickerIncludeSystem()
        testScheduler.advanceUntilIdle()
        assertTrue(vm.pickerUiState.value.candidates.any { it.app.packageName == "com.xiaomi.market" })

        // Searching an app already using the template surfaces alreadyUsingMatchCount
        vm.setPickerQuery("淘宝")
        testScheduler.advanceUntilIdle()
        assertTrue(vm.pickerUiState.value.candidates.isEmpty())
        assertEquals(1, vm.pickerUiState.value.alreadyUsingMatchCount)

        collector.cancel()
        repoScope.cancel()
    }
}
