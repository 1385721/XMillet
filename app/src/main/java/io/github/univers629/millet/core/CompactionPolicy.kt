package io.github.univers629.millet.core

/**
 * 冻结后原生内存压缩后端类型。
 */
enum class CompactionBackendKind(val label: String) {
    /** A14–A17 `CachedAppOptimizer#compactApp(proc, FULL, APP, true)` 或 A13 `compactAppFull(proc, true)`。 */
    AMS_OPTIMIZER("ams_compact"),

    /** A13–A17 通用 `CachedAppOptimizer.compactProcess(pid, 3)` 原生 `process_madvise` 入口。 */
    NATIVE_PROCESS("native_compact"),

    /** 旧内核回退：写入 `/proc/<pid>/reclaim`。 */
    PROC_RECLAIM("proc_reclaim"),

    /** 当前环境不可用。 */
    NONE("none"),
}

/**
 * 冻结后原生内存压缩策略与限速器（纯 JVM 可测，严格事件驱动、零轮询）。
 */
object CompactionPolicy {

    /** 进程冻结后延迟触发压缩的静置窗口（4 秒，避开瞬时冻结抖动）。 */
    const val POST_FREEZE_DELAY_MS = 4_000L

    /** 单 PID 压缩冷却期（10 分钟），防止反复唤醒重冻场景重复压缩同一批冷页。 */
    const val PER_PID_COOLDOWN_MS = 10 * 60 * 1000L

    /** 全局串行限速间隔（5 秒），控制瞬时 ZRAM 与 CPU 峰值。 */
    const val GLOBAL_MIN_INTERVAL_MS = 5_000L

    /** 待执行压缩队列上限，防止批量冻结时堆积无界任务。 */
    const val MAX_PENDING_PIDS = 64

    /** 单 PID 冷却记录表上限，超限时淘汰最旧条目防止内存泄漏。 */
    const val MAX_COOLDOWN_ENTRIES = 512

    /** `CachedAppOptimizer.compactProcess(pid, action)` 的 FULL 动作掩码（FILE=1 | ANON=2）。 */
    const val COMPACT_ACTION_FULL = 3

    fun shouldScheduleCompaction(
        enabled: Boolean,
        isSystemApp: Boolean,
        isWhiteListed: Boolean,
        isBuiltinProtected: Boolean,
    ): Boolean = enabled && !isSystemApp && !isWhiteListed && !isBuiltinProtected
}

/**
 * 结合单 PID 冷却（10 分钟）与全局限速（5 秒）的有界压缩限流器。
 */
class CompactionRateLimiter(
    private val perPidCooldownMs: Long = CompactionPolicy.PER_PID_COOLDOWN_MS,
    private val globalIntervalMs: Long = CompactionPolicy.GLOBAL_MIN_INTERVAL_MS,
    private val maxPidEntries: Int = CompactionPolicy.MAX_COOLDOWN_ENTRIES,
) {
    private val lastPidCompactAt = LinkedHashMap<Int, Long>()
    private var lastGlobalCompactAt: Long = -1L

    /**
     * 检查但不消耗配额：常用于在投递延迟任务前快速过滤仍处于冷却中的 PID。
     */
    @Synchronized
    fun isPidCooledDown(pid: Int, nowMs: Long): Boolean {
        if (pid <= 0) return false
        val previous = lastPidCompactAt[pid] ?: return true
        return nowMs < previous || nowMs - previous >= perPidCooldownMs
    }

    /**
     * 原子检查单 PID 冷却与全局限速；两者同时满足时记录本次时间戳并返回 true。
     */
    @Synchronized
    fun tryAcquire(pid: Int, nowMs: Long): Boolean {
        if (pid <= 0) return false
        val pidPrev = lastPidCompactAt[pid]
        if (pidPrev != null && nowMs >= pidPrev && nowMs - pidPrev < perPidCooldownMs) {
            return false
        }
        if (lastGlobalCompactAt >= 0L && nowMs >= lastGlobalCompactAt && nowMs - lastGlobalCompactAt < globalIntervalMs) {
            return false
        }
        if (lastPidCompactAt.size >= maxPidEntries && !lastPidCompactAt.containsKey(pid)) {
            val oldestKey = lastPidCompactAt.entries.firstOrNull()?.key
            if (oldestKey != null) {
                lastPidCompactAt.remove(oldestKey)
            }
        }
        lastPidCompactAt.remove(pid)
        lastPidCompactAt[pid] = nowMs
        lastGlobalCompactAt = nowMs
        return true
    }

    @Synchronized
    fun removePid(pid: Int) {
        lastPidCompactAt.remove(pid)
    }

    @Synchronized
    fun clear() {
        lastPidCompactAt.clear()
        lastGlobalCompactAt = -1L
    }

    @Synchronized
    fun trackedPidCount(): Int = lastPidCompactAt.size
}
