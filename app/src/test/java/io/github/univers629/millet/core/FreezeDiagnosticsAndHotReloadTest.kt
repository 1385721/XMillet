package io.github.univers629.millet.core

import io.github.univers629.millet.ipc.HookCoverage
import io.github.univers629.millet.ipc.PowerKeeperBinderClient
import io.github.univers629.millet.ui.component.HookDiagnosticLevel
import io.github.univers629.millet.ui.component.generateHookDiagnostics
import io.github.univers629.millet.ui.screen.HomeStatusLevel
import io.github.univers629.millet.ui.screen.resolveHomeStatusPresentation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FreezeDiagnosticsAndHotReloadTest {

    private fun healthyRuntime(): PowerKeeperBinderClient.RuntimeStatusSnapshot {
        val wire = HookInstallRegistry.Wire(installed = 20, total = 20)
        return PowerKeeperBinderClient.RuntimeStatusSnapshot(
            binderAlive = true,
            greezeReady = true,
            aurogonReady = true,
            dozeReady = true,
            powerKeeperConnected = true,
            hookCoverage = HookCoverage(
                sys = wire,
                pk = wire,
                capabilities = mapOf(
                    "greeze_registered" to true,
                    "controller_registered" to true,
                    HookCoverage.CAP_CONTROLLER to true,
                ),
            ),
        )
    }

    private fun healthyKernelReport(): PowerKeeperBinderClient.KernelFreezerReport =
        PowerKeeperBinderClient.KernelFreezerReport(
            mode = RootHelper.KernelFreezer.CGROUP_V2,
            evidence = "CGROUP_V2_FROZEN",
            backend = "READY",
        )

    @Test
    fun conflictDetector_detectsDisabledMilletPropertiesAsCritical() {
        val report = ConflictEnvironmentDetector.evaluate(
            properties = mapOf(
                "persist.sys.gz.enable" to "false",
                "persist.sys.powmillet.enable" to "false",
                "persist.sys.brightmillet.enable" to "false",
                "persist.sys.greeze.freezebinder" to "false",
                "persist.sys.millet.handshake" to "true",
            ),
            enabledPackages = emptySet(),
            rootModules = emptyList(),
            scannedRootModules = false,
        )
        assertTrue(report.hasCritical)
        assertEquals(1, report.items.size)
        assertEquals(ConflictCategory.PROPERTY, report.items[0].category)
        assertTrue(report.items[0].detail.contains("persist.sys.gz.enable=false"))
        assertTrue(report.items[0].detail.contains("persist.sys.millet.handshake=true"))

        val diagnostics = generateHookDiagnostics(
            runtimeStatus = healthyRuntime(),
            kernelFreezer = RootHelper.KernelFreezer.CGROUP_V2,
            kernelEvidenceConfirmed = true,
            kernelEvidenceSource = "CGROUP_V2_FROZEN",
            milletBackendState = "READY",
            conflictReport = report,
        )
        val conflictEntry = diagnostics.first { it.id == "conflict_env" }
        assertEquals(HookDiagnosticLevel.FAILED, conflictEntry.level)
        assertFalse(conflictEntry.optional)

        val homeStatus = resolveHomeStatusPresentation(
            runtimeStatus = healthyRuntime(),
            kernelReport = healthyKernelReport(),
            conflictReport = report,
            romRecognized = true,
        )
        assertEquals(HomeStatusLevel.INACTIVE, homeStatus.level)
        assertEquals("检测到冲突模块或属性 · 点击查看检测", homeStatus.modeLabel)
    }

    @Test
    fun conflictDetector_detectsKnownAppsAndRootModulesAndUnknownScriptDisablers() {
        val parsed = ConflictEnvironmentDetector.parseRootModuleScanOutput(
            listOf(
                "lib_tombstone|墓碑附加模块|persist.sys.gz.enable,persist.sys.powmillet.enable",
                "custom_tweak|某优化模块|persist.sys.greeze.freezebinder",
                "universal-gms-doze|Universal GMS Doze|",
                "rekernel_x|ReKernel-X|",
            )
        )
        assertEquals(4, parsed.size)

        val report = ConflictEnvironmentDetector.evaluate(
            properties = emptyMap(),
            enabledPackages = setOf(
                "nep.timeline.cfreezer",
                "cn.myflv.noactive",
                // 非墓碑/不直接冲突的工具必须保持零误报
                "com.ghostlock.app",
                "com.hchen.appretention",
                "com.venus.backgroundopt",
                "com.kooritea.fcmfix",
                "io.github.howard20181.hyperos.fcmlive",
            ),
            rootModules = parsed,
            scannedRootModules = true,
            lsposedModules = mapOf(
                "nep.timeline.cfreezer" to LsposedModuleState(enabled = true, scope = setOf("system")),
                "cn.myflv.noactive" to LsposedModuleState(enabled = true, scope = setOf("android")),
            ),
        )
        assertTrue(report.hasCritical)
        assertTrue(report.hasWarning)
        assertTrue(report.items.any { it.id == "root_mod_lib_tombstone" && it.severity == ConflictSeverity.CRITICAL })
        assertTrue(report.items.any { it.id == "root_mod_script_custom_tweak" && it.severity == ConflictSeverity.CRITICAL })
        assertTrue(report.items.any { it.id == "root_mod_universal-gms-doze" && it.severity == ConflictSeverity.WARNING })
        assertTrue(report.items.any { it.id == "app_nep.timeline.cfreezer" && it.severity == ConflictSeverity.WARNING })
        assertTrue(report.items.any { it.id == "app_cn.myflv.noactive" && it.severity == ConflictSeverity.WARNING })
        assertFalse(report.items.any { it.id.contains("ghostlock") })
        assertFalse(report.items.any { it.id.contains("appretention") })
        assertFalse(report.items.any { it.id.contains("backgroundopt") })
        assertFalse(report.items.any { it.id.contains("fcmfix") })
        assertFalse(report.items.any { it.id.contains("fcmlive") })
        assertFalse(report.items.any { it.id.contains("rekernel") })
    }

    @Test
    fun conflictDetector_warningOnlyDowngradesHomeStatusToPartial() {
        val report = ConflictEnvironmentDetector.evaluate(
            properties = emptyMap(),
            enabledPackages = setOf("nep.timeline.cirno"),
            rootModules = emptyList(),
            lsposedModules = mapOf(
                "nep.timeline.cirno" to LsposedModuleState(enabled = true, scope = setOf("system")),
            ),
        )
        assertFalse(report.hasCritical)
        assertTrue(report.hasWarning)

        val homeStatus = resolveHomeStatusPresentation(
            runtimeStatus = healthyRuntime(),
            kernelReport = healthyKernelReport(),
            conflictReport = report,
            romRecognized = true,
        )
        assertEquals(HomeStatusLevel.PARTIAL, homeStatus.level)
        assertEquals("检测到潜在冲突模块 · 点击查看检测", homeStatus.modeLabel)
    }

    @Test
    fun conflictDetector_unverifiedLsposedInfoDoesNotDowngradeHomeStatus() {
        val report = ConflictEnvironmentDetector.evaluate(
            properties = emptyMap(),
            enabledPackages = setOf("cn.myflv.noactive"),
            rootModules = emptyList(),
            lsposedModules = null,
        )
        assertFalse(report.hasCritical)
        assertFalse(report.hasWarning)
        assertTrue(report.hasInfo)

        val homeStatus = resolveHomeStatusPresentation(
            runtimeStatus = healthyRuntime(),
            kernelReport = healthyKernelReport(),
            conflictReport = report,
            romRecognized = true,
        )
        assertEquals(HomeStatusLevel.WORKING, homeStatus.level)
    }

    @Test
    fun appFreezeDiagnosisCodec_roundTripAndOfficialReasonTranslation() {
        assertEquals("AUDIO_APP", AppFreezeDiagnosisCodec.filterMaskToReasonName(2))
        assertEquals("NO_RESTRICT_APP", AppFreezeDiagnosisCodec.filterMaskToReasonName(64))
        assertEquals("DYNAMIC_ISLAND", AppFreezeDiagnosisCodec.filterMaskToReasonName(33554432))

        val (title, _, severity) = AppFreezeDiagnosisCodec.translateOfficialReason("cloudwhite")
        assertTrue(title.contains("云墓碑白名单"))
        assertEquals(DiagnosisSeverity.BLOCKER, severity)

        val original = AppFreezeDiagnosisReport(
            uid = 10234,
            packageName = "com.tencent.mm",
            greezeReady = true,
            uidInGreezeFrozen = false,
            lastOfficialReasonRaw = "NO_RESTRICT_APP",
            lastOfficialReasonSource = "AurogonFilter",
            lastOfficialReasonAgeMs = 12_000L,
            items = listOf(
                AppFreezeDiagnosisItem(
                    code = "no_restrict_app",
                    severity = DiagnosisSeverity.BLOCKER,
                    title = "系统省电策略为「无限制」",
                    detail = "包含分隔符|与\n换行测试",
                    suggestion = "改为智能限制后台运行",
                ),
                AppFreezeDiagnosisItem(
                    code = "active_audio",
                    severity = DiagnosisSeverity.ACTIVE,
                    title = "正在占用音频播放",
                    detail = "音频活跃",
                ),
            ),
        )
        val decoded = AppFreezeDiagnosisCodec.decode(AppFreezeDiagnosisCodec.encode(original))
        assertNotNull(decoded)
        assertEquals(10234, decoded!!.uid)
        assertEquals("com.tencent.mm", decoded.packageName)
        assertEquals(true, decoded.greezeReady)
        assertEquals(false, decoded.uidInGreezeFrozen)
        assertEquals("NO_RESTRICT_APP", decoded.lastOfficialReasonRaw)
        assertEquals("AurogonFilter", decoded.lastOfficialReasonSource)
        assertEquals(12_000L, decoded.lastOfficialReasonAgeMs)
        assertEquals(2, decoded.items.size)
        assertEquals(DiagnosisSeverity.BLOCKER, decoded.items[0].severity)
        assertFalse(decoded.items[0].detail.contains('|'))
        assertFalse(decoded.items[0].detail.contains('\n'))
        assertEquals("改为智能限制后台运行", decoded.items[0].suggestion)
        assertEquals(null, decoded.items[1].suggestion)
    }

    @Test
    fun hotReloadFingerprint_skipsIdenticalUnlessForced() {
        val fp = "a".repeat(64)
        val otherFp = "b".repeat(64)
        assertFalse(HotReloadFingerprintPolicy.shouldProceedHotReload(fp, fp, forceReload = false))
        assertTrue(HotReloadFingerprintPolicy.shouldProceedHotReload(fp, fp, forceReload = true))
        assertTrue(HotReloadFingerprintPolicy.shouldProceedHotReload(fp, otherFp, forceReload = false))
        assertTrue(HotReloadFingerprintPolicy.shouldProceedHotReload(fp, null, forceReload = false))
        assertTrue(HotReloadFingerprintPolicy.shouldProceedHotReload(fp, "", forceReload = false))
        assertTrue(HotReloadFingerprintPolicy.shouldProceedHotReload("", fp, forceReload = false))
    }

    @Test
    fun powerKeeperBootstrap_onlyMatchesMainProcessFirstPackage() {
        assertTrue(
            HookDecisions.shouldBootstrapPowerKeeper(
                packageName = "com.miui.powerkeeper",
                processName = "com.miui.powerkeeper",
                isFirstPackage = true,
            )
        )
        assertTrue(
            HookDecisions.shouldBootstrapPowerKeeper(
                packageName = "com.miui.powerkeeper",
                processName = null,
                isFirstPackage = true,
            )
        )
        assertFalse(
            HookDecisions.shouldBootstrapPowerKeeper(
                packageName = "com.miui.powerkeeper",
                processName = "com.miui.powerkeeper:ui",
                isFirstPackage = true,
            )
        )
        assertFalse(
            HookDecisions.shouldBootstrapPowerKeeper(
                packageName = "com.miui.powerkeeper",
                processName = "com.android.settings",
                isFirstPackage = false,
            )
        )
        assertFalse(
            HookDecisions.shouldBootstrapPowerKeeper(
                packageName = "com.miui.powerkeeper",
                processName = "com.miui.powerkeeper",
                isFirstPackage = false,
            )
        )
    }

    @Test
    fun sharedUid_whitelistAndAurogonFilterMatchSiblingPackages() {
        val uid = 10376
        val siblings = listOf("com.termux.gui", "com.termux.styling", "com.termux")
        val prefs = PrefsSnapshot(
            whiteAppSet = setOf("com.termux"),
            forceFreezeSet = setOf("com.termux.gui"),
        )
        try {
            UidPackageCache.clear()
            UidPackageCache.putAllForTest(uid, siblings)
            assertEquals("com.termux.gui", UidPackageCache.lookup(uid))
            assertEquals(siblings, UidPackageCache.lookupAll(uid))

            assertTrue(AppUidUtils.containsAnyPolicyTarget(prefs.whiteAppSet, siblings, uid))
            assertFalse(AppUidUtils.containsAnyPolicyTarget(prefs.whiteAppSet, siblings, 99910376))

            val ctx = AppGateContext(
                uid = uid,
                packageName = "com.termux.gui",
                packageNames = siblings,
                isUidFrozen = { true },
            )
            assertEquals(GateReason.WHITE_LIST, GateDecision.decideFreeze(ctx, prefs, checkFgs = true))
            assertEquals(
                ThawGateVerdict.Allow(ThawAllowReason.WHITE_LIST),
                GateDecision.decideThaw(ctx, "screen on", prefs),
            )
            assertTrue(
                io.github.univers629.millet.system.FreezeGateHooks.shouldInterceptAurogonFilter(
                    uid = uid,
                    packages = siblings,
                    policy = io.github.univers629.millet.system.FreezeGateHooks.POLICY_CANNOT_FREEZE,
                    prefs = prefs,
                )
            )
            assertFalse(
                io.github.univers629.millet.system.FreezeGateHooks.shouldClearNoRestrictBitInAurogonFilter(
                    uid = uid,
                    packages = siblings,
                    policy = io.github.univers629.millet.system.FreezeGateHooks.POLICY_CANNOT_FREEZE,
                    prefs = prefs,
                )
            )
        } finally {
            UidPackageCache.clear()
        }
    }

    @Test
    fun conflictDetector_ignoresFreezerDisabledOrUnscopedInLsposed() {
        val report = ConflictEnvironmentDetector.evaluate(
            properties = emptyMap(),
            enabledPackages = setOf(
                "nep.timeline.cfreezer",
                "cn.myflv.noactive",
                "io.github.jark006.freezeit",
            ),
            rootModules = emptyList(),
            lsposedModules = mapOf(
                // 模块管理器里停用：APK 仍 enabled，但已不参与注入
                "nep.timeline.cfreezer" to LsposedModuleState(enabled = false, scope = setOf("system")),
                // 模块仍启用但被移出 system 作用域：也不会接管冻结
                "cn.myflv.noactive" to LsposedModuleState(
                    enabled = true,
                    scope = setOf("com.android.settings"),
                ),
            ),
        )
        assertTrue(report.items.none { it.id == "app_nep.timeline.cfreezer" })
        assertTrue(report.items.none { it.id == "app_cn.myflv.noactive" })
        // Freezeit 是独立守护进程而非 LSPosed 模块，没有状态数据时保持原有判定
        assertTrue(report.items.any { it.id == "app_io.github.jark006.freezeit" })
    }

    @Test
    fun conflictDetector_keepsFreezerThatStillHooksSystemServer() {
        val report = ConflictEnvironmentDetector.evaluate(
            properties = emptyMap(),
            enabledPackages = setOf("cn.myflv.noactive"),
            rootModules = emptyList(),
            lsposedModules = mapOf(
                "cn.myflv.noactive" to LsposedModuleState(enabled = true, scope = setOf("system")),
            ),
        )
        val item = report.items.first { it.id == "app_cn.myflv.noactive" }
        assertEquals(ConflictSeverity.WARNING, item.severity)
        assertTrue(item.detail.contains("GreezeHook"))
    }

    @Test
    fun conflictDetector_ignoresLsposedModuleAbsentFromReadDatabase() {
        val report = ConflictEnvironmentDetector.evaluate(
            properties = emptyMap(),
            enabledPackages = setOf("cn.myflv.noactive", "nep.timeline.cfreezer"),
            rootModules = emptyList(),
            lsposedModules = mapOf(
                "io.github.univers629.millet" to LsposedModuleState(enabled = true, scope = setOf("system")),
            ),
        )
        assertTrue(report.lsposedStateVerified)
        assertTrue(report.isClean)
    }

    @Test
    fun conflictDetector_withoutLsposedDataMarksLsposedFreezerAsInfoOnly() {
        val report = ConflictEnvironmentDetector.evaluate(
            properties = emptyMap(),
            enabledPackages = setOf("cn.myflv.noactive", "io.github.jark006.freezeit"),
            rootModules = emptyList(),
            lsposedModules = null,
        )
        assertFalse(report.lsposedStateVerified)
        val noActive = report.items.first { it.id == "app_cn.myflv.noactive" }
        assertEquals(ConflictSeverity.INFO, noActive.severity)
        val freezeit = report.items.first { it.id == "app_io.github.jark006.freezeit" }
        assertEquals(ConflictSeverity.WARNING, freezeit.severity)

        val noActiveOnly = ConflictEnvironmentDetector.evaluate(
            properties = emptyMap(),
            enabledPackages = setOf("cn.myflv.noactive"),
            rootModules = emptyList(),
            lsposedModules = null,
        )
        assertFalse(noActiveOnly.hasCritical)
        assertFalse(noActiveOnly.hasWarning)
        assertTrue(noActiveOnly.hasInfo)
    }

    @Test
    fun conflictDetector_disabledPropertiesIncludeExactResetpropCleanupSuggestion() {
        val report = ConflictEnvironmentDetector.evaluate(
            properties = mapOf(
                "persist.sys.gz.enable" to "false",
                "persist.sys.brightmillet.enable" to "false",
                "persist.sys.greeze.freezebinder" to "false",
                "persist.sys.millet.handshake" to "true",
            ),
            enabledPackages = emptySet(),
            rootModules = emptyList(),
        )
        val item = report.items.first { it.id == "prop_millet_disabled" }
        assertEquals(ConflictSeverity.CRITICAL, item.severity)
        assertTrue(item.suggestion.contains("resetprop --delete persist.sys.gz.enable"))
        assertTrue(item.suggestion.contains("resetprop --delete persist.sys.brightmillet.enable"))
        assertTrue(item.suggestion.contains("resetprop --delete persist.sys.greeze.freezebinder"))
        assertTrue(item.suggestion.contains("完整重启"))
    }

    @Test
    fun kernelBackendDetail_formatsUnderlyingFieldsClearly() {
        val detail = io.github.univers629.millet.system.KernelFreezerDetector.formatBackendDetail(
            milletEnabled = false,
            greezeEnabled = true,
            powerEnabled = true,
            registeredMonitor = 0,
            requiredMask = 7,
        )
        assertEquals("milletEnable=false, powerMillet=true, sEnable=true, monitor=0/7", detail)
    }
}
