package io.github.univers629.millet.ui.screen

import io.github.univers629.millet.core.HookInstallRegistry
import io.github.univers629.millet.core.RootHelper
import io.github.univers629.millet.core.XposedPrefsBridge
import io.github.univers629.millet.ipc.HookCoverage
import io.github.univers629.millet.ipc.PowerKeeperBinderClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 校验主页顶部状态卡绿/黄/红三态与诊断引擎的一致性。
 */
class HomeStatusPresentationTest {

    private fun healthyCoverage(
        sysInstalled: Int = 39,
        pkInstalled: Int = 22,
        sysFailed: List<String> = emptyList(),
        pkFailed: List<String> = emptyList(),
        greezeRegistered: Boolean = true,
        controllerRegistered: Boolean = true,
    ): HookCoverage = HookCoverage(
        sys = HookInstallRegistry.Wire(
            installed = sysInstalled,
            total = sysInstalled + sysFailed.size,
            unsupported = emptyList(),
            gated = emptyList(),
            failed = sysFailed,
        ),
        pk = HookInstallRegistry.Wire(
            installed = pkInstalled,
            total = pkInstalled + pkFailed.size,
            unsupported = emptyList(),
            gated = emptyList(),
            failed = pkFailed,
        ),
        capabilities = mapOf(
            "greeze_registered" to greezeRegistered,
            "controller_registered" to controllerRegistered,
            HookCoverage.CAP_CONTROLLER to true,
        ),
    )

    private fun healthyRuntime(
        coverage: HookCoverage = healthyCoverage(),
        aurogonReady: Boolean = true,
        dozeReady: Boolean = true,
    ): PowerKeeperBinderClient.RuntimeStatusSnapshot = PowerKeeperBinderClient.RuntimeStatusSnapshot(
        binderAlive = true,
        greezeReady = true,
        aurogonReady = aurogonReady,
        dozeReady = dozeReady,
        powerKeeperConnected = true,
        hookCoverage = coverage,
    )

    private fun healthyKernelReport(): PowerKeeperBinderClient.KernelFreezerReport =
        PowerKeeperBinderClient.KernelFreezerReport(
            mode = RootHelper.KernelFreezer.CGROUP_V2,
            evidence = "CGROUP_V2_FROZEN",
            backend = "READY",
        )

    @Test
    fun allChecksPassed_showsGreenWorkingStatus() {
        val status = resolveHomeStatusPresentation(
            runtimeStatus = healthyRuntime(),
            kernelReport = healthyKernelReport(),
            romRecognized = true,
        )

        assertEquals(HomeStatusLevel.WORKING, status.level)
        assertEquals("工作中", status.title)
        assertEquals("Greeze • PowerKeeper", status.modeLabel)
        assertEquals("61 Hooks", status.badgeLabel)
        assertTrue(status.showVersionSubtitle)
    }

    @Test
    fun hookInstallFailure_downgradesToYellowPartialStatus() {
        val status = resolveHomeStatusPresentation(
            runtimeStatus = healthyRuntime(
                coverage = healthyCoverage(sysFailed = listOf("S45_AUROGON_FILTER"))
            ),
            kernelReport = healthyKernelReport(),
            romRecognized = true,
        )

        assertEquals(HomeStatusLevel.PARTIAL, status.level)
        assertEquals("部分工作", status.title)
        assertEquals("1 个点位安装失败 · 点击查看检测", status.modeLabel)
        assertEquals("1 项告警", status.badgeLabel)
        assertTrue(status.showVersionSubtitle)
    }

    @Test
    fun unconfirmedOfficialRegistrationOrMissingSubService_downgradesToYellow() {
        val unconfirmedChain = resolveHomeStatusPresentation(
            runtimeStatus = healthyRuntime(
                coverage = healthyCoverage(controllerRegistered = false)
            ),
            kernelReport = healthyKernelReport(),
            romRecognized = true,
        )
        assertEquals(HomeStatusLevel.PARTIAL, unconfirmedChain.level)
        assertEquals("官方策略链路待确认 · 点击查看检测", unconfirmedChain.modeLabel)

        val missingDoze = resolveHomeStatusPresentation(
            runtimeStatus = healthyRuntime(dozeReady = false),
            kernelReport = healthyKernelReport(),
            romRecognized = true,
        )
        assertEquals(HomeStatusLevel.PARTIAL, missingDoze.level)
        assertEquals("部分系统服务待捕获 · 点击查看检测", missingDoze.modeLabel)
    }

    @Test
    fun milletBackendDisabledOrMonitorsUnready_showsRedErrorStatus() {
        val disabled = resolveHomeStatusPresentation(
            runtimeStatus = healthyRuntime(),
            kernelReport = PowerKeeperBinderClient.KernelFreezerReport(
                mode = RootHelper.KernelFreezer.CGROUP_V2,
                evidence = "CGROUP_V2_FROZEN",
                backend = "DISABLED",
            ),
            romRecognized = true,
        )
        assertEquals(HomeStatusLevel.INACTIVE, disabled.level)
        assertEquals("运行异常", disabled.title)
        assertEquals("Millet 后端未启用 · 点击查看检测", disabled.modeLabel)
        assertEquals("1 项异常", disabled.badgeLabel)
        assertTrue(disabled.showVersionSubtitle)

        val monitorsUnready = resolveHomeStatusPresentation(
            runtimeStatus = healthyRuntime(),
            kernelReport = PowerKeeperBinderClient.KernelFreezerReport(
                mode = RootHelper.KernelFreezer.CGROUP_V2,
                evidence = "CGROUP_V2_FROZEN",
                backend = "MONITORS_UNREADY",
            ),
            romRecognized = true,
        )
        assertEquals(HomeStatusLevel.INACTIVE, monitorsUnready.level)
        assertEquals("运行异常", monitorsUnready.title)
        assertEquals("Millet Monitors 未注册 · 点击查看检测", monitorsUnready.modeLabel)
    }

    @Test
    fun frameworkMissingRemotePrefsIsRed_andMissingScopeOrStaleTargetIsYellow() {
        val noRemote = resolveHomeStatusPresentation(
            runtimeStatus = healthyRuntime(),
            kernelReport = healthyKernelReport(),
            frameworkState = XposedPrefsBridge.XposedFrameworkState(
                isServiceConnected = true,
                apiVersion = 102,
                supportsSystemHook = true,
                supportsRemotePrefs = false,
                scope = listOf("system", "com.miui.powerkeeper"),
            ),
            romRecognized = true,
        )
        assertEquals(HomeStatusLevel.INACTIVE, noRemote.level)
        assertEquals("运行异常", noRemote.title)
        assertEquals("框架缺少远程配置能力 · 点击查看检测", noRemote.modeLabel)

        val missingScope = resolveHomeStatusPresentation(
            runtimeStatus = healthyRuntime(),
            kernelReport = healthyKernelReport(),
            frameworkState = XposedPrefsBridge.XposedFrameworkState(
                isServiceConnected = true,
                apiVersion = 102,
                supportsSystemHook = true,
                supportsRemotePrefs = true,
                scope = listOf("system"),
            ),
            romRecognized = true,
        )
        assertEquals(HomeStatusLevel.PARTIAL, missingScope.level)
        assertEquals("LSPosed 作用域缺失 1 项 · 点击查看检测", missingScope.modeLabel)
    }

    @Test
    fun kernelEvidenceUnconfirmed_showsYellowAfterProbe_butDoesNotFlickerBeforeProbe() {
        val beforeProbe = resolveHomeStatusPresentation(
            runtimeStatus = healthyRuntime(),
            kernelReport = null,
            romRecognized = true,
        )
        assertEquals(HomeStatusLevel.WORKING, beforeProbe.level)

        val afterProbeUnconfirmed = resolveHomeStatusPresentation(
            runtimeStatus = healthyRuntime(),
            kernelReport = PowerKeeperBinderClient.KernelFreezerReport(
                mode = RootHelper.KernelFreezer.UNKNOWN,
                evidence = "UNCONFIRMED",
                backend = "READY",
            ),
            romRecognized = true,
        )
        assertEquals(HomeStatusLevel.PARTIAL, afterProbeUnconfirmed.level)
        assertEquals("内核冻结证据待确认 · 点击查看检测", afterProbeUnconfirmed.modeLabel)
    }

    @Test
    fun singleSideDegraded_showsYellowPartialStatus() {
        val greezeOnly = resolveHomeStatusPresentation(
            runtimeStatus = PowerKeeperBinderClient.RuntimeStatusSnapshot(
                binderAlive = true,
                greezeReady = true,
                aurogonReady = true,
                dozeReady = true,
                powerKeeperConnected = false,
                hookCoverage = healthyCoverage(sysInstalled = 39, pkInstalled = 0, controllerRegistered = false),
            ),
            romRecognized = true,
        )
        assertEquals(HomeStatusLevel.PARTIAL, greezeOnly.level)
        assertEquals("部分工作", greezeOnly.title)
        assertEquals("Greeze 已就绪 • PowerKeeper 未连接", greezeOnly.modeLabel)
        assertTrue(greezeOnly.showVersionSubtitle)

        val pkOnly = resolveHomeStatusPresentation(
            runtimeStatus = PowerKeeperBinderClient.RuntimeStatusSnapshot(
                binderAlive = true,
                greezeReady = false,
                powerKeeperConnected = true,
            ),
            romRecognized = true,
        )
        assertEquals(HomeStatusLevel.PARTIAL, pkOnly.level)
        assertEquals("部分工作", pkOnly.title)
        assertEquals("PowerKeeper 已连接 • Greeze 待就绪", pkOnly.modeLabel)
        assertTrue(pkOnly.showVersionSubtitle)
    }

    @Test
    fun beforeInitialRuntimeCheck_defaultsToGreenWorkingWithoutRedFlash() {
        val preCheck = resolveHomeStatusPresentation(
            runtimeStatus = PowerKeeperBinderClient.RuntimeStatusSnapshot(),
            kernelReport = null,
            romRecognized = true,
            runtimeChecked = false,
        )

        assertEquals(HomeStatusLevel.WORKING, preCheck.level)
        assertEquals("工作中", preCheck.title)
        assertEquals("Greeze • PowerKeeper", preCheck.modeLabel)
        assertEquals("已就绪", preCheck.badgeLabel)
        assertTrue(preCheck.showVersionSubtitle)
    }

    @Test
    fun powerKeeperSettling_keepsGreenDuringGraceWindow_andExposesRealFailuresOrPostSettlePartial() {
        val transientMissingPk = PowerKeeperBinderClient.RuntimeStatusSnapshot(
            binderAlive = true,
            greezeReady = true,
            aurogonReady = true,
            dozeReady = true,
            powerKeeperConnected = false,
            hookCoverage = healthyCoverage(sysInstalled = 40, pkInstalled = 0, controllerRegistered = false),
        )

        val settling = resolveHomeStatusPresentation(
            runtimeStatus = transientMissingPk,
            kernelReport = null,
            romRecognized = true,
            runtimeChecked = true,
            powerKeeperSettling = true,
        )
        assertEquals(HomeStatusLevel.WORKING, settling.level)
        assertEquals("工作中", settling.title)
        assertEquals("Greeze • PowerKeeper", settling.modeLabel)

        val settledStillDisconnected = resolveHomeStatusPresentation(
            runtimeStatus = transientMissingPk,
            kernelReport = null,
            romRecognized = true,
            runtimeChecked = true,
            powerKeeperSettling = false,
        )
        assertEquals(HomeStatusLevel.PARTIAL, settledStillDisconnected.level)
        assertEquals("Greeze 已就绪 • PowerKeeper 未连接", settledStillDisconnected.modeLabel)

        val settlingWithSysHookFailure = resolveHomeStatusPresentation(
            runtimeStatus = transientMissingPk.copy(
                hookCoverage = healthyCoverage(
                    sysInstalled = 39,
                    pkInstalled = 0,
                    sysFailed = listOf("S46_DOZE_WHITELIST_APPIDS"),
                    controllerRegistered = false,
                )
            ),
            kernelReport = null,
            romRecognized = true,
            runtimeChecked = true,
            powerKeeperSettling = true,
        )
        assertEquals(HomeStatusLevel.PARTIAL, settlingWithSysHookFailure.level)
    }

    @Test
    fun binderOfflineOrNeitherSideReady_showsRedInactiveStatus() {
        val offline = resolveHomeStatusPresentation(
            PowerKeeperBinderClient.RuntimeStatusSnapshot(
                binderAlive = false,
                greezeReady = true,
                powerKeeperConnected = true,
            ),
            romRecognized = true,
        )
        assertEquals(HomeStatusLevel.INACTIVE, offline.level)
        assertEquals("未激活", offline.title)
        assertEquals("服务未连接", offline.modeLabel)
        assertEquals("未就绪", offline.badgeLabel)
        assertFalse(offline.showVersionSubtitle)

        val neither = resolveHomeStatusPresentation(
            PowerKeeperBinderClient.RuntimeStatusSnapshot(
                binderAlive = true,
                greezeReady = false,
                powerKeeperConnected = false,
            ),
            romRecognized = true,
        )
        assertEquals(HomeStatusLevel.INACTIVE, neither.level)
        assertEquals("未激活", neither.title)
        assertFalse(neither.showVersionSubtitle)
    }
}
