package io.github.univers629.millet.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OomRetentionAndCompactionTest {

    @Test
    fun oomRetentionPolicy_parsesSanitizesAndIsolatesDualAppTargets() {
        assertEquals("com.tencent.mm" to 500, OomRetentionPolicy.parseEntry("com.tencent.mm=500"))
        assertEquals("com.tencent.mm#999" to 200, OomRetentionPolicy.parseEntry("com.tencent.mm#999=200"))
        assertNull(OomRetentionPolicy.parseEntry("com.tencent.mm=0"))
        assertNull(OomRetentionPolicy.parseEntry("com.tencent.mm=999"))
        assertNull(OomRetentionPolicy.parseEntry("com.tencent.mm"))
        assertNull(OomRetentionPolicy.parseEntry("invalid pkg=500"))

        val sanitized = OomRetentionPolicy.sanitizeEntries(
            listOf(
                "com.tencent.mm=500",
                "com.tencent.mm=200",
                "com.tencent.mm#999=500",
                "bad=123",
            )
        )
        assertEquals(setOf("com.tencent.mm=200", "com.tencent.mm#999=500"), sanitized)

        val map = OomRetentionPolicy.parseMap(sanitized)
        assertEquals(200, OomRetentionPolicy.resolveTargetAdj(map, "com.tencent.mm", 10200))
        assertEquals(500, OomRetentionPolicy.resolveTargetAdj(map, "com.tencent.mm", 99910200))
        assertNull(OomRetentionPolicy.resolveTargetAdj(map, "com.example.other", 10201))
    }

    @Test
    fun oomRetentionPolicy_sharedUidPicksStrongestRetentionAndUpdateIsolatesUsers() {
        var entries: Set<String> = emptySet()
        entries = OomRetentionPolicy.updateEntry(entries, "com.termux", 10376, OomProtectLevel.MODERATE)
        entries = OomRetentionPolicy.updateEntry(entries, "com.termux.gui", 10376, OomProtectLevel.STRONG)
        entries = OomRetentionPolicy.updateEntry(entries, "com.termux", 99910376, OomProtectLevel.MODERATE)

        val map = OomRetentionPolicy.parseMap(entries)
        assertEquals(
            200,
            OomRetentionPolicy.resolveTargetAdj(map, listOf("com.termux", "com.termux.gui"), 10376)
        )
        assertEquals(
            500,
            OomRetentionPolicy.resolveTargetAdj(map, listOf("com.termux", "com.termux.gui"), 99910376)
        )

        entries = OomRetentionPolicy.updateEntry(entries, "com.termux.gui", 10376, OomProtectLevel.OFF)
        val updatedMap = OomRetentionPolicy.parseMap(entries)
        assertEquals(500, OomRetentionPolicy.resolveTargetAdj(updatedMap, listOf("com.termux", "com.termux.gui"), 10376))
        assertEquals(500, OomRetentionPolicy.resolveTargetAdj(updatedMap, "com.termux", 99910376))
    }

    @Test
    fun oomRetentionPolicy_eligibilityAndTopAdjThawCooldown() {
        assertTrue(
            OomRetentionPolicy.isEligible(
                isSystemApp = false,
                isFrozen = true,
                isWhiteListed = false,
                isBuiltinProtected = false,
                isForeground = false,
                requestedAdj = 500,
            )
        )
        assertFalse(
            OomRetentionPolicy.isEligible(
                isSystemApp = false,
                isFrozen = false,
                isWhiteListed = false,
                isBuiltinProtected = false,
                isForeground = false,
                requestedAdj = 500,
            )
        )
        assertFalse(
            OomRetentionPolicy.isEligible(
                isSystemApp = false,
                isFrozen = true,
                isWhiteListed = true,
                isBuiltinProtected = false,
                isForeground = false,
                requestedAdj = 200,
            )
        )
        assertFalse(
            OomRetentionPolicy.isEligible(
                isSystemApp = false,
                isFrozen = true,
                isWhiteListed = false,
                isBuiltinProtected = false,
                isForeground = true,
                requestedAdj = 200,
            )
        )

        assertTrue(OomRetentionPolicy.bypassesAmsAppCompactionThrottle(200))
        assertFalse(OomRetentionPolicy.bypassesAmsAppCompactionThrottle(500))
        assertFalse(OomRetentionPolicy.bypassesAmsAppCompactionThrottle(null))

        assertTrue(
            OomRetentionPolicy.shouldTriggerTopAdjThaw(
                isScreenOn = true,
                isUidFrozen = true,
                curAdj = 0,
                curProcState = OomRetentionPolicy.PROC_STATE_TOP,
                nowMs = 10_000L,
                lastThawMs = null,
            )
        )
        // 后台绑定到桌面小组件或前台应用的服务（adj=0 但 procState=BOUND_TOP(3)/FGS(4)）绝不能触发 TOP 解冻兜底
        assertFalse(
            OomRetentionPolicy.shouldTriggerTopAdjThaw(
                isScreenOn = true,
                isUidFrozen = true,
                curAdj = 0,
                curProcState = 3,
                nowMs = 10_000L,
                lastThawMs = null,
            )
        )
        assertFalse(
            OomRetentionPolicy.shouldTriggerTopAdjThaw(
                isScreenOn = true,
                isUidFrozen = true,
                curAdj = 0,
                curProcState = 4,
                nowMs = 10_000L,
                lastThawMs = null,
            )
        )
        assertFalse(
            OomRetentionPolicy.shouldTriggerTopAdjThaw(
                isScreenOn = true,
                isUidFrozen = true,
                curAdj = 0,
                curProcState = OomRetentionPolicy.PROC_STATE_TOP,
                nowMs = 11_000L,
                lastThawMs = 10_000L,
            )
        )
        assertTrue(
            OomRetentionPolicy.shouldTriggerTopAdjThaw(
                isScreenOn = true,
                isUidFrozen = true,
                curAdj = 0,
                curProcState = OomRetentionPolicy.PROC_STATE_TOP,
                nowMs = 12_000L,
                lastThawMs = 10_000L,
            )
        )
        assertFalse(
            OomRetentionPolicy.shouldTriggerTopAdjThaw(
                isScreenOn = false,
                isUidFrozen = true,
                curAdj = 0,
                curProcState = OomRetentionPolicy.PROC_STATE_TOP,
                nowMs = 20_000L,
                lastThawMs = null,
            )
        )
        assertFalse(
            OomRetentionPolicy.shouldTriggerTopAdjThaw(
                isScreenOn = true,
                isUidFrozen = true,
                curAdj = 900,
                curProcState = OomRetentionPolicy.PROC_STATE_TOP,
                nowMs = 20_000L,
                lastThawMs = null,
            )
        )
        // 同一 UID 在窗口内已被兜底解冻 3 次后不再参与，避免与原生冻结反复拉扯
        assertFalse(
            OomRetentionPolicy.shouldTriggerTopAdjThaw(
                isScreenOn = true,
                isUidFrozen = true,
                curAdj = 0,
                curProcState = OomRetentionPolicy.PROC_STATE_TOP,
                nowMs = 30_000L,
                lastThawMs = 1_000L,
                thawsInWindow = OomRetentionPolicy.TOP_ADJ_THAW_MAX_PER_WINDOW,
            )
        )
        assertTrue(
            OomRetentionPolicy.shouldTriggerTopAdjThaw(
                isScreenOn = true,
                isUidFrozen = true,
                curAdj = 0,
                curProcState = OomRetentionPolicy.PROC_STATE_TOP,
                nowMs = 30_000L,
                lastThawMs = 1_000L,
                thawsInWindow = OomRetentionPolicy.TOP_ADJ_THAW_MAX_PER_WINDOW - 1,
            )
        )
    }

    @Test
    fun compactionRateLimiter_enforcesPerPidCooldownGlobalIntervalAndBound() {
        val limiter = CompactionRateLimiter(
            perPidCooldownMs = 10 * 60_000L,
            globalIntervalMs = 5_000L,
            maxPidEntries = 3,
        )

        assertTrue(limiter.tryAcquire(pid = 1001, nowMs = 1_000L))
        // 同 PID 10 分钟冷却期内拒绝
        assertFalse(limiter.isPidCooledDown(pid = 1001, nowMs = 300_000L))
        assertFalse(limiter.tryAcquire(pid = 1001, nowMs = 300_000L))
        // 不同 PID 在全局 5 秒限速期内拒绝
        assertFalse(limiter.tryAcquire(pid = 1002, nowMs = 4_000L))
        // 超过 5 秒全局限速后允许新 PID
        assertTrue(limiter.tryAcquire(pid = 1002, nowMs = 6_000L))
        // 超过 10 分钟后原 PID 恢复可压缩
        assertTrue(limiter.tryAcquire(pid = 1001, nowMs = 601_000L))

        // 验证有界容量淘汰
        assertTrue(limiter.tryAcquire(pid = 1003, nowMs = 610_000L))
        assertTrue(limiter.tryAcquire(pid = 1004, nowMs = 620_000L))
        assertEquals(3, limiter.trackedPidCount())

        // 进程退出清理后可立即重新进入
        limiter.removePid(1004)
        assertTrue(limiter.isPidCooledDown(1004, 621_000L))
    }

    @Test
    fun prefsDefaultsAndSchema_keepUpgradeSafeDefaultsAndSanitizeOomSet() {
        assertTrue(PrefsKeys.POST_FREEZE_COMPACT in PrefsKeys.ALL_KEYS)
        assertTrue(PrefsKeys.OOM_PROTECT_SET in PrefsKeys.ALL_KEYS)
        assertEquals(PrefGroup.MILLET_FLAGS, PrefGroup.fromKey(PrefsKeys.POST_FREEZE_COMPACT))
        assertEquals(PrefGroup.APP_SETS, PrefGroup.fromKey(PrefsKeys.OOM_PROTECT_SET))
        assertFalse(PrefsDefaults.POST_FREEZE_COMPACT)
        assertTrue(PrefsDefaults.OOM_PROTECT_SET.isEmpty())

        val sanitized = PrefsSchema.sanitizeSnapshot(
            PrefsSnapshot(
                oomProtectSet = setOf("com.tencent.mm=500", "bad_entry", "com.tencent.mm#999=200")
            )
        )
        assertTrue(sanitized.modified)
        assertEquals(setOf("com.tencent.mm=500", "com.tencent.mm#999=200"), sanitized.snapshot.oomProtectSet)
        assertEquals(500, sanitized.snapshot.oomProtectMap["com.tencent.mm"])
        assertEquals(200, sanitized.snapshot.oomProtectMap["com.tencent.mm#999"])
    }
}
