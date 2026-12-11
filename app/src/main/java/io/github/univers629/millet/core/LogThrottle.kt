package io.github.univers629.millet.core

import android.os.SystemClock

/**
 * 同一日志键的重复输出合并。
 *
 * 冻结器会在几秒内对同一批应用重复发出冻结/解冻调用（Check Binder 保护性解冻、
 * Check Binder 扫描后的再次冻结、墓碑状态反复翻转），逐条打印只会把日志淹没。
 * 这里对同一个键在 [WINDOW_MS] 内只输出第一条，期间的重复次数累积，
 * 在下一次真正输出时以「合并 N 条」补上，信息不丢、行数可控。
 *
 * 纯内存、容量上限 [MAX_KEYS]（按最近输出时间淘汰最旧键），热重载由类加载器自然丢弃。
 */
object LogThrottle {

    private const val WINDOW_MS = 60_000L
    private const val MAX_KEYS = 256

    private class Bucket(
        var lastEmitMs: Long,
        var merged: Int,
    )

    private val buckets = java.util.concurrent.ConcurrentHashMap<String, Bucket>()

    /**
     * 记录一次日志键。
     *
     * @return `-1` 表示本窗口内已输出过、本次应抑制；`>= 0` 表示本次应输出，
     *         返回值是自上次输出以来被合并掉的条数（`0` 表示没有合并）。
     */
    fun acquire(key: String): Int {
        val now = SystemClock.elapsedRealtime()
        var result = -1
        buckets.compute(key) { _, old ->
            if (old != null && now - old.lastEmitMs < WINDOW_MS) {
                old.merged += 1
                old
            } else {
                result = old?.merged ?: 0
                Bucket(now, 0)
            }
        }
        if (result >= 0 && buckets.size > MAX_KEYS) {
            evictOldest(over = buckets.size - MAX_KEYS)
        }
        return result
    }

    /** 给需要追加的输出行拼上合并提示；没有合并时返回空串。 */
    fun suffix(merged: Int): String =
        if (merged > 0) "（合并 $merged 条）" else ""

    /** 测试或热重载清理用。 */
    fun clear() {
        buckets.clear()
    }

    private fun evictOldest(over: Int) {
        if (over <= 0) return
        buckets.entries
            .sortedBy { it.value.lastEmitMs }
            .take(over)
            .forEach { buckets.remove(it.key) }
    }
}
