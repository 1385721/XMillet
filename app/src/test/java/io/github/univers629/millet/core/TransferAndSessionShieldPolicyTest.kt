package io.github.univers629.millet.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferAndSessionShieldPolicyTest {

    @Test
    fun `bytesPerSecond handles normal delta, zero elapsed, and counter reset`() {
        assertEquals(200_000L, DownloadShieldPolicy.bytesPerSecond(1_000_000L, 1_200_000L, 1_000L))
        assertEquals(0L, DownloadShieldPolicy.bytesPerSecond(1_000_000L, 1_200_000L, 0L))
        assertEquals(0L, DownloadShieldPolicy.bytesPerSecond(1_000_000L, 900_000L, 1_000L))
        assertEquals(0L, DownloadShieldPolicy.bytesPerSecond(-1L, 100_000L, 1_000L))
    }

    @Test
    fun `cold start grants one-shot probe grace then confirms active download or idle`() {
        // 首次冷启动无基线：授予一次 2.5s 冷宽限并安排单次后置采样
        val first = DownloadShieldPolicy.evaluateOnDemand(
            prev = null,
            nowElapsedMs = 10_000L,
            currentRxBytes = 1_000_000L,
            currentTxBytes = 10_000L,
        )
        assertTrue(first.blockFreeze)
        assertTrue(first.scheduleOneShotProbe)

        // 1 秒后后置采样：增量 200 KB/s >= 100 KB/s -> 进入 15s 传输保护
        val active = DownloadShieldPolicy.evaluateOnDemand(
            prev = first.nextState,
            nowElapsedMs = 11_000L,
            currentRxBytes = 1_200_000L,
            currentTxBytes = 10_000L,
        )
        assertTrue(active.blockFreeze)
        assertFalse(active.scheduleOneShotProbe)
        assertEquals(200_000L, active.measuredBps)
        assertTrue(active.nextState.isHoldActive(20_000L))

        // 窗口内维持 30 KB/s (>= 25 KB/s) 继续续期
        val cont = DownloadShieldPolicy.evaluateOnDemand(
            prev = active.nextState,
            nowElapsedMs = 12_000L,
            currentRxBytes = 1_230_000L,
            currentTxBytes = 10_000L,
        )
        assertTrue(cont.blockFreeze)
        assertEquals(0, cont.nextState.idleSamples)

        // 连续 3 次低速空闲后释放保护
        val idle1 = DownloadShieldPolicy.evaluateOnDemand(cont.nextState, 13_000L, 1_231_000L, 10_000L)
        assertTrue(idle1.blockFreeze)
        assertEquals(1, idle1.nextState.idleSamples)

        val idle2 = DownloadShieldPolicy.evaluateOnDemand(idle1.nextState, 14_000L, 1_232_000L, 10_000L)
        assertTrue(idle2.blockFreeze)
        assertEquals(2, idle2.nextState.idleSamples)

        val idle3 = DownloadShieldPolicy.evaluateOnDemand(idle2.nextState, 15_000L, 1_233_000L, 10_000L)
        assertFalse(idle3.blockFreeze)
        assertFalse(idle3.nextState.isHoldActive(15_000L))
    }

    @Test
    fun `idle app is not granted repeated cold probe grace within cooldown`() {
        val first = DownloadShieldPolicy.evaluateOnDemand(null, 10_000L, 500_000L, 0L)
        assertTrue(first.blockFreeze)
        assertTrue(first.scheduleOneShotProbe)

        // 1 秒后确认空闲（0 B/s）
        val idle = DownloadShieldPolicy.evaluateOnDemand(first.nextState, 11_000L, 500_000L, 0L)
        assertFalse(idle.blockFreeze)

        // 再次检查（5 秒后仍空闲）直接放行冻结
        val stillIdle = DownloadShieldPolicy.evaluateOnDemand(idle.nextState, 16_000L, 500_500L, 0L)
        assertFalse(stillIdle.blockFreeze)
        assertFalse(stillIdle.scheduleOneShotProbe)
    }

    @Test
    fun `session exemption tracker enforces end, ttl expiry, and bounded capacity`() {
        val tracker = SessionExemptionTracker<Int>(maxSessions = 2, sessionTtlMs = 5_000L)
        assertTrue(tracker.startSession(1, 0, "com.x8bit.bitwarden", 1_000L))
        assertTrue(tracker.isPackageExempt(0, "com.x8bit.bitwarden", 2_000L))
        assertFalse(tracker.isPackageExempt(999, "com.x8bit.bitwarden", 2_000L))

        // 超时自动失效，绝不永久免冻
        assertFalse(tracker.isPackageExempt(0, "com.x8bit.bitwarden", 7_000L))
        assertEquals(0, tracker.activeCount(7_000L))

        // 达到上限淘汰最旧会话
        tracker.startSession(10, 0, "com.pkg.one", 10_000L)
        tracker.startSession(11, 0, "com.pkg.two", 10_100L)
        tracker.startSession(12, 0, "com.pkg.three", 10_200L)
        assertEquals(2, tracker.activeCount(10_300L))
        assertFalse(tracker.isPackageExempt(0, "com.pkg.one", 10_300L))
        assertTrue(tracker.isPackageExempt(0, "com.pkg.two", 10_300L))
        assertTrue(tracker.isPackageExempt(0, "com.pkg.three", 10_300L))

        // 结束会话立即撤回豁免
        assertNotNull(tracker.endSession(11))
        assertNull(tracker.endSession(11))
        assertFalse(tracker.isPackageExempt(0, "com.pkg.two", 10_400L))
    }

    @Test
    fun `gate decision applies autofill session and download transfer shields with correct precedence`() {
        val prefs = PrefsSnapshot(
            downloadProtectSet = setOf("com.example.downloader", "com.example.forced"),
            forceFreezeSet = setOf("com.example.forced"),
        )

        // Autofill/Passkey 活跃会话内置防误冻（无需独立开关）
        val autofillCtx = AppGateContext(
            uid = 10200,
            packageName = "com.x8bit.bitwarden",
            isInActiveAutofillOrCredentialSession = { true },
        )
        assertEquals(
            GateReason.AUTOFILL_CREDENTIAL_SESSION,
            GateDecision.decideFreeze(autofillCtx, prefs, checkFgs = true),
        )

        // 非活跃会话时恢复正常冻结裁决
        val idleAutofillCtx = AppGateContext(
            uid = 10200,
            packageName = "com.x8bit.bitwarden",
            isInActiveAutofillOrCredentialSession = { false },
        )
        assertEquals(
            GateReason.ALLOW_FREEZE,
            GateDecision.decideFreeze(idleAutofillCtx, prefs, checkFgs = true),
        )

        // 名单内活跃下载阻止冻结
        val dlCtx = AppGateContext(
            uid = 10201,
            packageName = "com.example.downloader",
            isActiveNetworkTransfer = { true },
        )
        assertEquals(
            GateReason.ACTIVE_NETWORK_TRANSFER,
            GateDecision.decideFreeze(dlCtx, prefs, checkFgs = true),
        )

        // 强制冻结名单优先于下载防误冻
        val forcedCtx = AppGateContext(
            uid = 10202,
            packageName = "com.example.forced",
            isActiveNetworkTransfer = { true },
        )
        assertEquals(
            GateReason.ALLOW_FREEZE,
            GateDecision.decideFreeze(forcedCtx, prefs, checkFgs = true),
        )
    }

    @Test
    fun `download and consolidated wake prefs keys and defaults are registered properly`() {
        assertTrue(PrefsKeys.BLOCK_BG_WAKE in PrefsKeys.ALL_KEYS)
        assertTrue(PrefsKeys.DEFER_FROZEN_PERIODIC in PrefsKeys.ALL_KEYS)
        assertTrue(PrefsKeys.DOWNLOAD_PROTECT_SET in PrefsKeys.ALL_KEYS)
        assertEquals(PrefGroup.MILLET_FLAGS, PrefGroup.fromKey(PrefsKeys.BLOCK_BG_WAKE))
        assertEquals(PrefGroup.MILLET_FLAGS, PrefGroup.fromKey(PrefsKeys.DEFER_FROZEN_PERIODIC))
        assertEquals(PrefGroup.APP_SETS, PrefGroup.fromKey(PrefsKeys.DOWNLOAD_PROTECT_SET))
        assertTrue(PrefsDefaults.BLOCK_BG_WAKE)
        assertTrue(PrefsDefaults.booleanDefault(PrefsKeys.BLOCK_BG_WAKE))
        assertTrue(PrefsDefaults.DEFER_FROZEN_PERIODIC)
        assertTrue(PrefsDefaults.booleanDefault(PrefsKeys.DEFER_FROZEN_PERIODIC))
        assertFalse(PrefsDefaults.POST_FREEZE_COMPACT)
        assertTrue(PrefsDefaults.OOM_PROTECT_SET.isEmpty())
        assertTrue(PrefsDefaults.DOWNLOAD_PROTECT_SET.isEmpty())
    }
}
