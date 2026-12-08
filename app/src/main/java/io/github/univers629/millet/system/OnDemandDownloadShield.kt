package io.github.univers629.millet.system

import android.net.TrafficStats
import android.os.SystemClock
import io.github.univers629.millet.core.DownloadShieldPolicy
import io.github.univers629.millet.core.Logger
import io.github.univers629.millet.core.PrefReader
import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentHashMap

/**
 * 按需下载网速防误冻（A13–A17 全代通用，零后台轮询、零反射）。
 *
 * 仅在官方冻结闸门准备冻结勾选了「下载防误冻」的应用时，通过公开 SDK `TrafficStats.getUidRxBytes` /
 * `getUidTxBytes` 做微秒级按需采样；冷启动无基线时最多安排一次单发 1 秒后置采样（不递归、不循环），
 * 防止网盘/浏览器/游戏后台更新被冻结断流。
 */
object OnDemandDownloadShield {

    private const val LOG_THROTTLE_MS = 30_000L

    private val PROBE_TOKEN = Any()
    private val lock = Any()
    private val uidStates = LinkedHashMap<Int, DownloadShieldPolicy.UidTransferState>(32, 0.75f, true)
    private val logAt = ConcurrentHashMap<Int, Long>()

    @Volatile
    private var hotReloading: Boolean = false

    fun onHotReloading() {
        hotReloading = true
        try {
            BackgroundMemoryExecutor.removeCallbacksAndMessages(PROBE_TOKEN)
        } catch (_: Throwable) {
        }
        synchronized(lock) {
            uidStates.clear()
        }
        logAt.clear()
    }

    /**
     * 供冻结闸门（`GateDecision.decideFreeze`）惰性调用：仅当应用命中 `downloadProtectSet` 时执行。
     */
    fun isActivelyTransferring(uid: Int): Boolean {
        if (hotReloading || uid < 10_000) return false
        val rx = readUidRxBytes(uid)
        val tx = readUidTxBytes(uid)
        val now = SystemClock.elapsedRealtime()
        val decision = synchronized(lock) {
            val prev = uidStates[uid]
            val result = DownloadShieldPolicy.evaluateOnDemand(prev, now, rx, tx)
            putBoundedLocked(uid, result.nextState)
            result
        }
        if (decision.scheduleOneShotProbe && !hotReloading) {
            BackgroundMemoryExecutor.postDelayed(PROBE_TOKEN, DownloadShieldPolicy.COLD_PROBE_DELAY_MS) {
                runOneShotColdProbe(uid)
            }
        }
        if (decision.blockFreeze && PrefReader.systemPrefs.isLog) {
            logShieldThrottled(uid, decision.measuredBps, decision.scheduleOneShotProbe)
        }
        return decision.blockFreeze
    }

    /**
     * 只读查询当前是否处于下载传输保护窗口或冷探针宽限期：不修改状态机、不安排冷探针，供未冻结诊断使用。
     */
    fun isProtectionActiveReadOnly(uid: Int): Boolean {
        if (hotReloading || uid < 10_000) return false
        val now = SystemClock.elapsedRealtime()
        return synchronized(lock) {
            val state = uidStates[uid] ?: return@synchronized false
            state.isHoldActive(now) || state.isColdProbeGraceActive(now)
        }
    }

    private fun runOneShotColdProbe(uid: Int) {
        if (hotReloading) return
        val rx = readUidRxBytes(uid)
        val tx = readUidTxBytes(uid)
        val now = SystemClock.elapsedRealtime()
        val decision = synchronized(lock) {
            val prev = uidStates[uid] ?: return
            val result = DownloadShieldPolicy.evaluateOnDemand(prev, now, rx, tx)
            putBoundedLocked(uid, result.nextState)
            result
        }
        if (decision.blockFreeze && PrefReader.systemPrefs.isLog) {
            logShieldThrottled(uid, decision.measuredBps, isColdProbe = false)
        }
    }

    private fun putBoundedLocked(uid: Int, state: DownloadShieldPolicy.UidTransferState) {
        if (!uidStates.containsKey(uid)) {
            while (uidStates.size >= DownloadShieldPolicy.MAX_TRACKED_UIDS) {
                val eldest = uidStates.entries.iterator().next()
                uidStates.remove(eldest.key)
            }
        }
        uidStates[uid] = state
    }

    private fun readUidRxBytes(uid: Int): Long = try {
        TrafficStats.getUidRxBytes(uid)
    } catch (_: Throwable) {
        DownloadShieldPolicy.UNSUPPORTED_BYTES
    }

    private fun readUidTxBytes(uid: Int): Long = try {
        TrafficStats.getUidTxBytes(uid)
    } catch (_: Throwable) {
        DownloadShieldPolicy.UNSUPPORTED_BYTES
    }

    private fun logShieldThrottled(uid: Int, bps: Long, isColdProbe: Boolean) {
        val now = SystemClock.uptimeMillis()
        val last = logAt[uid]
        if (last == null || now - last !in 0..LOG_THROTTLE_MS) {
            if (logAt.size >= DownloadShieldPolicy.MAX_TRACKED_UIDS && !logAt.containsKey(uid)) {
                logAt.clear()
            }
            logAt[uid] = now
            val detail = if (isColdProbe) "首次基线采样宽限" else "${bps / 1024} KB/s"
            Logger.info("下载传输防误冻生效: uid=$uid ($detail)")
        }
    }
}
