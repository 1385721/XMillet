package io.github.univers629.millet.system

import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap

/**
 * 内存有界缓存：按 UID 记录官方 `PolicyMaker` / `AurogonFilterManager` 或模块冻结闸门
 * 最近一次拒绝冻结该应用的原因与时间戳。
 *
 * 零后台线程、零磁盘 IO，仅在现有冻结评估钩子（S33/S45 等）经过时被动写入，
 * 并在热重载卸载时清空。
 */
object FreezeRejectionTracker {

    private const val MAX_ENTRIES = 256

    data class Record(
        val uid: Int,
        val reason: String,
        val source: String,
        val elapsedRealtimeMs: Long,
    )

    private val records = ConcurrentHashMap<Int, Record>()

    fun record(uid: Int, reason: String, source: String) {
        if (uid <= 0 || reason.isBlank()) return
        if (records.size >= MAX_ENTRIES && !records.containsKey(uid)) {
            val oldest = records.values.minByOrNull { it.elapsedRealtimeMs }
            if (oldest != null) {
                records.remove(oldest.uid)
            }
        }
        records[uid] = Record(
            uid = uid,
            reason = reason.trim(),
            source = source,
            elapsedRealtimeMs = SystemClock.elapsedRealtime(),
        )
    }

    fun get(uid: Int): Record? = records[uid]

    fun clear() {
        records.clear()
    }
}
