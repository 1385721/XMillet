package io.github.univers629.millet.core

import android.content.Context
import android.os.Binder
import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * UID → 包名的无锁缓存（供 system_server 钩子使用）。
 *
 * 钩子可能运行在持有 AMS / WindowManagerGlobalLock / Greeze 锁的线程上；直接从这些线程调用
 * PackageManager 会产生跨进程同步调用并反向争抢平台锁（曾导致 AMS↔WMS 的 ABBA 死锁而被
 * watchdog 重启）。因此钩子路径只读缓存，未命中时投递后台解析并返回 null（调用方按放行处理）。
 */
object UidPackageCache {

    /** 解析失败（无对应包）后的重试间隔。 */
    private const val NEGATIVE_RETRY_MS = 10 * 60_000L
    private const val MAX_CACHE_ENTRIES = 1024

    private val cache = ConcurrentHashMap<Int, List<String>>()
    private val resolvedAt = ConcurrentHashMap<Int, Long>()
    private val inFlight = ConcurrentHashMap.newKeySet<Int>()

    @Volatile
    private var executor: ExecutorService? = null

    @Volatile
    private var hotReloading: Boolean = false

    private val executorLock = Any()

    /** 仅读缓存（主包名）；未命中时返回 null。 */
    fun lookup(uid: Int): String? {
        if (uid <= 0) return null
        return cache[uid]?.firstOrNull()
    }

    /**
     * 仅读缓存（该 UID 下全部共享包名）；未命中返回 null，负缓存返回空表。
     *
     * Android `sharedUserId`（如 Termux + Termux:GUI + Termux:Styling）下同一 UID 绑定多个包名，
     * `getPackagesForUid(uid)[0]` 顺序并不稳定；策略判定必须检查整份共享包列表。
     */
    fun lookupAll(uid: Int): List<String>? {
        if (uid <= 0) return null
        return cache[uid]
    }

    /** 未命中且超过重试间隔时投递一次后台解析；context 为空或正在热重载时跳过。 */
    fun requestResolve(uid: Int, context: Context?) {
        if (hotReloading || uid <= 0) return
        val ctx = context ?: return
        val now = SystemClock.elapsedRealtime()
        val last = resolvedAt[uid]
        if (last != null && now - last in 0 until NEGATIVE_RETRY_MS) return
        val exec = ensureExecutor() ?: return
        if (!inFlight.add(uid)) return
        runCatching {
            exec.execute {
                try {
                    val pkgs = queryAll(ctx, uid)
                    putBounded(uid, pkgs, SystemClock.elapsedRealtime())
                } catch (_: Throwable) {
                } finally {
                    inFlight.remove(uid)
                }
            }
        }.onFailure {
            inFlight.remove(uid)
        }
    }

    /**
     * 同步解析主包名；只允许在没有持有平台锁的调用路径使用（UI/IPC、启动窗口、遥测导出）。
     */
    fun resolveBlocking(context: Context?, uid: Int): String? =
        resolveAllBlocking(context, uid).firstOrNull()

    /**
     * 同步解析该 UID 下全部共享包名；只允许在没有持有平台锁的调用路径使用。
     */
    fun resolveAllBlocking(context: Context?, uid: Int): List<String> {
        if (uid <= 0) return emptyList()
        val ctx = context ?: return emptyList()
        val pkgs = queryAll(ctx, uid)
        putBounded(uid, pkgs, SystemClock.elapsedRealtime())
        return pkgs
    }

    private fun putBounded(uid: Int, pkgs: List<String>, timestampMs: Long) {
        if (cache.size >= MAX_CACHE_ENTRIES && !cache.containsKey(uid)) {
            cache.clear()
            resolvedAt.clear()
        }
        cache[uid] = pkgs
        resolvedAt[uid] = timestampMs
    }

    fun clear() {
        cache.clear()
        resolvedAt.clear()
        inFlight.clear()
    }

    /** 热重载前回收解析线程并封堵新投递，避免旧代线程与 ClassLoader 驻留。 */
    fun shutdown() {
        val toShutdown: ExecutorService?
        synchronized(executorLock) {
            hotReloading = true
            toShutdown = executor
            executor = null
        }
        try { toShutdown?.shutdownNow() } catch (_: Throwable) {}
        clear()
    }

    private fun queryAll(context: Context, uid: Int): List<String> {
        val token = Binder.clearCallingIdentity()
        return try {
            context.packageManager.getPackagesForUid(uid)
                ?.asSequence()
                ?.filter { it.isNotBlank() }
                ?.distinct()
                ?.toList()
                ?: emptyList()
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun ensureExecutor(): ExecutorService? {
        if (hotReloading) return null
        executor?.let { return it }
        synchronized(executorLock) {
            if (hotReloading) return null
            executor?.let { return it }
            val created = Executors.newSingleThreadExecutor { task ->
                Thread(task, "XMillet-UidPackage").apply { isDaemon = true }
            }
            executor = created
            return created
        }
    }

    internal fun putForTest(uid: Int, pkg: String?) {
        cache[uid] = if (pkg.isNullOrBlank()) emptyList() else listOf(pkg)
        resolvedAt[uid] = 0L
    }

    internal fun putAllForTest(uid: Int, pkgs: List<String>) {
        cache[uid] = pkgs.filter { it.isNotBlank() }.distinct()
        resolvedAt[uid] = 0L
    }
}