package io.github.univers629.millet.ui.vm

import android.content.SharedPreferences
import io.github.univers629.millet.core.AppFreezeDiagnosisItem
import io.github.univers629.millet.core.AppFreezeDiagnosisReport
import io.github.univers629.millet.core.CloudListCodec
import io.github.univers629.millet.core.DiagnosisSeverity
import io.github.univers629.millet.core.PolicyFlag
import io.github.univers629.millet.core.PolicyTemplate
import io.github.univers629.millet.core.RootHelper
import io.github.univers629.millet.ipc.PowerKeeperBinderClient
import io.github.univers629.millet.ui.MainDispatcherRule
import io.github.univers629.millet.ui.data.InMemorySharedPreferences
import io.github.univers629.millet.ui.data.InstalledPackageSource
import io.github.univers629.millet.ui.data.PolicyRepository
import io.github.univers629.millet.ui.data.PolicyWriter
import io.github.univers629.millet.ui.data.RawPackageMeta
import io.github.univers629.millet.ui.data.RuntimeAndAppsRepository
import io.github.univers629.millet.ui.data.RuntimeEnvironmentSource
import io.github.univers629.millet.ui.screen.InstalledAppUiModel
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
class AppProfileViewModelTest {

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
        override suspend fun loadPrimaryPackages(): List<RawPackageMeta> = emptyList()
        override suspend fun loadDualPackages(primaryByPackage: Map<String, RawPackageMeta>) =
            emptyList<RawPackageMeta>() to false
    }

    private class FakeRuntimeSource : RuntimeEnvironmentSource {
        override suspend fun queryRuntimeStatus() = PowerKeeperBinderClient.RuntimeStatusSnapshot()
        override suspend fun queryRunningProcesses(): List<RunningProcessUiModel> = emptyList()
        override suspend fun loadFallbackCloudLists(): CloudListCodec.CloudLists? = null
        override suspend fun readBatteryUnrestrictedPackages(): Set<String> = emptySet()
        override suspend fun thawAllFrozenUids(): Int = 0
    }

    private class FakeBridge : AppProfileSystemBridge {
        var setBatteryCalls = 0
        var batteryWriteResult = true
        var ignoringBatteryOpt = false
        var scannedProcesses: List<RootHelper.ProcessRawEntry> = emptyList()
        var diagnoseCalls = 0
        var diagnoseResult: AppFreezeDiagnosisReport? = null
        var fallbackBuildCalls = 0

        override suspend fun scanAppProcesses(uid: Int): List<RootHelper.ProcessRawEntry> = scannedProcesses
        override suspend fun readSystemBatteryPolicy(packageName: String) = false to "智能推荐"
        override suspend fun isIgnoringBatteryOptimizations(packageName: String): Boolean = ignoringBatteryOpt
        override suspend fun setIgnoringBatteryOptimization(packageName: String): Boolean {
            setBatteryCalls++
            return batteryWriteResult
        }
        override suspend fun restoreBatteryOptimization(packageName: String): Boolean = true
        override suspend fun diagnoseAppFreeze(uid: Int, packageName: String): AppFreezeDiagnosisReport? {
            diagnoseCalls++
            return diagnoseResult
        }
        override fun buildFallbackAppModel(packageName: String, uid: Int): InstalledAppUiModel {
            fallbackBuildCalls++
            return InstalledAppUiModel(
                appName = packageName,
                packageName = packageName,
                uid = uid,
                versionName = "1.0",
                versionCode = 1L,
                isSystem = false,
                iconSource = null,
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

    @Test
    fun mutualExclusionAndBatteryRollbackWorkCorrectly() = runTest(mainRule.dispatcher) {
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
        val bridge = FakeBridge()
        val vm = AppProfileViewModel(
            packageName = "com.example.chat",
            uid = 10200,
            policyRepo = policyRepo,
            runtimeRepo = runtimeRepo,
            bridge = bridge,
            scanDelayMs = 0L,
        )
        val collector = launch { vm.uiState.collect() }
        val toasts = ArrayList<String>()
        val toastCollector = launch { vm.toastEvents.collect { toasts.add(it) } }
        testScheduler.advanceUntilIdle()

        // 开启强力冻结及其子项，再关闭强力冻结应连带清空子项
        vm.setForceFreeze(true)
        vm.setBlockThaw(true)
        vm.setForbidSyncBinder(true)
        vm.setIgnoreNetworkWake(true)
        testScheduler.advanceUntilIdle()
        assertTrue(vm.uiState.value.inForceFreeze)
        assertTrue(vm.uiState.value.inBlockThaw)
        assertTrue(vm.uiState.value.inForbidSync)
        assertTrue(vm.uiState.value.inIgnoreNetworkWake)

        vm.setForceFreeze(false)
        testScheduler.advanceUntilIdle()
        assertFalse(vm.uiState.value.inForceFreeze)
        assertFalse(vm.uiState.value.inBlockThaw)
        assertFalse(vm.uiState.value.inForbidSync)
        assertFalse(vm.uiState.value.inIgnoreNetworkWake)

        // 主用户开启白名单时，若系统省电写入失败则自动回滚并发送提示
        bridge.batteryWriteResult = false
        vm.setWhiteList(true)
        testScheduler.advanceUntilIdle()
        assertEquals(1, bridge.setBatteryCalls)
        assertFalse(vm.uiState.value.inWhite)
        assertEquals(1, toasts.size)

        collector.cancel()
        toastCollector.cancel()
        repoScope.cancel()
    }

    @Test
    fun dualAppSkipsSystemBatterySync() = runTest(mainRule.dispatcher) {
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
        val bridge = FakeBridge()
        val vm = AppProfileViewModel(
            packageName = "com.tencent.mm",
            uid = 99910123,
            policyRepo = policyRepo,
            runtimeRepo = runtimeRepo,
            bridge = bridge,
            scanDelayMs = 0L,
        )
        val collector = launch { vm.uiState.collect() }
        testScheduler.advanceUntilIdle()

        vm.setWhiteList(true)
        testScheduler.advanceUntilIdle()
        assertTrue(vm.uiState.value.inWhite)
        assertEquals(0, bridge.setBatteryCalls)

        collector.cancel()
        repoScope.cancel()
    }

    @Test
    fun resolveSystemBatteryPolicyLabelDistinguishesUnrestrictedMessageDozeAndAospWhitelist() {
        assertEquals(
            "无限制（系统将跳过常规冻结）",
            resolveSystemBatteryPolicyLabel(
                noRestrict = true,
                ignoringBatteryOptimizations = true,
                isMessageDozeActive = true,
            )
        )
        assertEquals(
            "深睡网络可达（仅 AOSP 白名单，不影响正常墓碑冻结）",
            resolveSystemBatteryPolicyLabel(
                noRestrict = false,
                ignoringBatteryOptimizations = true,
                isMessageDozeActive = true,
            )
        )
        assertEquals(
            "已忽略电池优化（AOSP 白名单）",
            resolveSystemBatteryPolicyLabel(
                noRestrict = false,
                ignoringBatteryOptimizations = true,
                isMessageDozeActive = false,
            )
        )
        assertEquals(
            "智能优化（未设为无限制）",
            resolveSystemBatteryPolicyLabel(
                noRestrict = false,
                ignoringBatteryOptimizations = false,
                isMessageDozeActive = false,
            )
        )
    }

    @Test
    fun messageDozeLabelUpdatesDynamicallyWhenIgnoringBatteryOptimizations() = runTest(mainRule.dispatcher) {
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
        val bridge = FakeBridge().apply { ignoringBatteryOpt = true }
        val vm = AppProfileViewModel(
            packageName = "com.example.chat",
            uid = 10201,
            policyRepo = policyRepo,
            runtimeRepo = runtimeRepo,
            bridge = bridge,
            scanDelayMs = 0L,
        )
        val collector = launch { vm.uiState.collect() }
        testScheduler.advanceUntilIdle()

        assertEquals("已忽略电池优化（AOSP 白名单）", vm.uiState.value.systemPolicyLabel)

        vm.setMessageApp(true)
        testScheduler.advanceUntilIdle()
        assertEquals("深睡网络可达（仅 AOSP 白名单，不影响正常墓碑冻结）", vm.uiState.value.systemPolicyLabel)

        // 同时开启强制冻结时仍保持深睡网络可达文案
        vm.setForceFreeze(true)
        testScheduler.advanceUntilIdle()
        assertEquals("深睡网络可达（仅 AOSP 白名单，不影响正常墓碑冻结）", vm.uiState.value.systemPolicyLabel)

        // 开启忽略网络唤醒（互斥关闭消息应用）后回落为普通 AOSP 白名单文案
        vm.setIgnoreNetworkWake(true)
        testScheduler.advanceUntilIdle()
        assertEquals("已忽略电池优化（AOSP 白名单）", vm.uiState.value.systemPolicyLabel)

        collector.cancel()
        repoScope.cancel()
    }

    @Test
    fun freezeStatusAndAsyncDiagnosisWorkForFrozenAndRunningApps() = runTest(mainRule.dispatcher) {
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

        // 1. 全部进程已冻结 -> isAppFrozen == true
        val frozenBridge = FakeBridge().apply {
            scannedProcesses = listOf(
                RootHelper.ProcessRawEntry(
                    uid = 10301,
                    pid = 1001,
                    rssKb = 4096L,
                    vszKb = 8192L,
                    wchan = "do_freezer_trap",
                    elapsedStr = "2分钟",
                    processName = "com.example.frozen",
                    packageName = "com.example.frozen",
                    status = "S",
                    freezerType = RootHelper.FreezerType.V2,
                    freezeState = RootHelper.FreezeState.FROZEN,
                )
            )
        }
        val frozenVm = AppProfileViewModel(
            packageName = "com.example.frozen",
            uid = 10301,
            policyRepo = policyRepo,
            runtimeRepo = runtimeRepo,
            bridge = frozenBridge,
            scanDelayMs = 0L,
        )
        val c1 = launch { frozenVm.uiState.collect() }
        testScheduler.advanceUntilIdle()
        assertTrue(frozenVm.uiState.value.isAppFrozen)
        assertEquals(0, frozenBridge.diagnoseCalls)
        c1.cancel()

        // 2. 运行中应用 -> isAppFrozen == false，调用 diagnoseFreeze 异步拿到报告
        val runningBridge = FakeBridge().apply {
            scannedProcesses = listOf(
                RootHelper.ProcessRawEntry(
                    uid = 10302,
                    pid = 2001,
                    rssKb = 8192L,
                    vszKb = 16384L,
                    wchan = "ep_poll",
                    elapsedStr = "1分钟",
                    processName = "com.example.running",
                    packageName = "com.example.running",
                    status = "S",
                    freezerType = RootHelper.FreezerType.UNKNOWN,
                    freezeState = RootHelper.FreezeState.RUNNING,
                )
            )
            diagnoseResult = AppFreezeDiagnosisReport(
                uid = 10302,
                packageName = "com.example.running",
                greezeReady = true,
                uidInGreezeFrozen = false,
                items = listOf(
                    AppFreezeDiagnosisItem(
                        code = "no_restrict_app",
                        severity = DiagnosisSeverity.BLOCKER,
                        title = "系统省电策略为「无限制」",
                        detail = "系统跳过冻结",
                    )
                ),
            )
        }
        val runningVm = AppProfileViewModel(
            packageName = "com.example.running",
            uid = 10302,
            policyRepo = policyRepo,
            runtimeRepo = runtimeRepo,
            bridge = runningBridge,
            scanDelayMs = 0L,
        )
        val c2 = launch { runningVm.uiState.collect() }
        testScheduler.advanceUntilIdle()
        assertFalse(runningVm.uiState.value.isAppFrozen)
        assertEquals(0, runningBridge.diagnoseCalls)

        runningVm.diagnoseFreeze()
        testScheduler.advanceUntilIdle()
        assertEquals(1, runningBridge.diagnoseCalls)
        assertFalse(runningVm.uiState.value.isDiagnosingFreeze)
        assertEquals(1, runningVm.uiState.value.freezeDiagnosisReport?.items?.size)
        assertEquals(null, runningVm.uiState.value.freezeDiagnosisError)

        c2.cancel()
        repoScope.cancel()
    }

    @Test
    fun initialProfileReusesLoadedAppWithoutSynchronousFallbackIpc() = runTest(mainRule.dispatcher) {
        val prefs = InMemorySharedPreferences()
        val policyRepo = PolicyRepository(prefs, DirectWriter(prefs))
        val repoScope = CoroutineScope(SupervisorJob() + mainRule.dispatcher)
        val packageSource = object : InstalledPackageSource {
            override suspend fun loadPrimaryPackages(): List<RawPackageMeta> = listOf(
                RawPackageMeta("微信", "com.tencent.mm", 10123, "8.0.50", 2800L, isSystem = false)
            )
            override suspend fun loadDualPackages(primaryByPackage: Map<String, RawPackageMeta>) =
                emptyList<RawPackageMeta>() to false
        }
        val runtimeSource = object : RuntimeEnvironmentSource {
            override suspend fun queryRuntimeStatus() = PowerKeeperBinderClient.RuntimeStatusSnapshot()
            override suspend fun queryRunningProcesses(): List<RunningProcessUiModel> = emptyList()
            override suspend fun loadFallbackCloudLists(): CloudListCodec.CloudLists? = null
            override suspend fun readBatteryUnrestrictedPackages(): Set<String> = setOf("com.tencent.mm")
            override suspend fun thawAllFrozenUids(): Int = 0
        }
        val runtimeRepo = RuntimeAndAppsRepository(
            policyRepository = policyRepo,
            packageSource = packageSource,
            environmentSource = runtimeSource,
            scope = repoScope,
            computeDispatcher = mainRule.dispatcher,
        )
        runtimeRepo.refreshInstalledPackages()
        testScheduler.advanceUntilIdle()

        val bridge = FakeBridge()
        val vm = AppProfileViewModel(
            packageName = "com.tencent.mm",
            uid = 10123,
            policyRepo = policyRepo,
            runtimeRepo = runtimeRepo,
            bridge = bridge,
            scanDelayMs = AppProfileViewModel.PROCESS_SCAN_DELAY_MS,
        )

        // 命中仓库缓存时不得调用同步 PackageManager 兜底，且首帧即保留系统无限制提示避免转场中段跳变
        assertEquals(0, bridge.fallbackBuildCalls)
        assertEquals("微信", vm.uiState.value.app.appName)
        assertTrue(vm.uiState.value.systemUnrestricted)

        repoScope.cancel()
    }
}
