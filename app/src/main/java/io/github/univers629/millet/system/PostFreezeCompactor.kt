package io.github.univers629.millet.system

import android.os.SystemClock
import io.github.univers629.millet.core.AppUidUtils
import io.github.univers629.millet.core.BuiltinProtect
import io.github.univers629.millet.core.CompactionBackendKind
import io.github.univers629.millet.core.CompactionPolicy
import io.github.univers629.millet.core.CompactionRateLimiter
import io.github.univers629.millet.core.HookMode
import io.github.univers629.millet.core.HookSpec
import io.github.univers629.millet.core.Logger
import io.github.univers629.millet.core.OomRetentionPolicy
import io.github.univers629.millet.core.PrefReader
import io.github.univers629.millet.core.XReflect
import java.io.File
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * 冻结后原生内存压缩执行器（事件驱动、零轮询）。
 *
 * 仅由官方冻结回调（S6 / S7 / S23）驱动：
 * 1. 进程冻结后静置 4 秒，期间若解冻（代际计数递增）或退出则立即取消；
 * 2. 严格执行单 PID 10 分钟冷却与全局 5 秒限速；
 * 3. 分层后端兼容 Android 13–17：
 *    - 优先通过 `CachedAppOptimizer#compactApp(proc, FULL, APP, true)`（A14–A17）或
 *      `compactAppFull(proc, true)`（A13）交由系统原线程异步压缩；
 *    - 若目标应用已设强 OOM 留存（`adj <= 200`，AOSP `MemCompactionHandler` 会跳过队列压缩）
 *      或系统 `use_compaction=false`，自动切至 `CachedAppOptimizer.compactProcess(pid, 3)`
 *      原生 `process_madvise` 通道；
 *    - 最后在旧内核上回退 `/proc/<pid>/reclaim`。
 */
object PostFreezeCompactor {

    private const val CLASS_CACHED_APP_OPTIMIZER = "com.android.server.am.CachedAppOptimizer"
    private const val CLASS_COMPACT_PROFILE = "$CLASS_CACHED_APP_OPTIMIZER\$CompactProfile"
    private const val CLASS_COMPACT_SOURCE = "$CLASS_CACHED_APP_OPTIMIZER\$CompactSource"

    private const val MAX_GENERATION_ENTRIES = 512

    private const val STYLE_NONE = 0
    private const val STYLE_A14_COMPACT_APP = 1
    private const val STYLE_A13_COMPACT_FULL_2 = 2
    private const val STYLE_A12_COMPACT_FULL_1 = 3

    private val COMPACT_TOKEN = Any()

    private val rateLimiter = CompactionRateLimiter()
    private val pendingPids = ConcurrentHashMap.newKeySet<Int>()
    private val uidGenerations = ConcurrentHashMap<Int, AtomicInteger>()
    private val procReclaimAvailable: Boolean by lazy { File("/proc/self/reclaim").isFile }

    @Volatile
    private var optimizerClass: Class<*>? = null

    @Volatile
    private var optimizerInstance: Any? = null

    @Volatile
    private var compactProfileFull: Any? = null

    @Volatile
    private var compactSourceApp: Any? = null

    @Volatile
    private var compactAppMethod: Method? = null

    @Volatile
    private var compactAppStyle: Int = STYLE_NONE

    @Volatile
    private var nativeCompactProcessMethod: Method? = null

    @Volatile
    private var useCompactionMethod: Method? = null

    @Volatile
    private var compactionHandlerField: Field? = null

    @Volatile
    private var procLockField: Field? = null

    @Volatile
    private var methodsResolved: Boolean = false

    /** 导出宿主 `CachedAppOptimizer` 实例用于热重载交接（纯框架对象，不携带模块 ClassLoader）。 */
    fun exportHostHandle(): Any? = optimizerInstance

    /** 接收上一代热重载透传的宿主 `CachedAppOptimizer` 实例。 */
    fun restoreHostHandle(handle: Any?) {
        if (handle == null) return
        optimizerInstance = handle
        optimizerClass = handle.javaClass
    }

    /**
     * S48（可选捕获）：CachedAppOptimizer#<init> 构造后记录实例句柄；
     * 若构造早于模块装配，后续仍会从 `AMS.mCachedAppOptimizer`（A17）或
     * `AMS.mOomAdjuster.mCachedAppOptimizer`（A13–A16）惰性补捕获。
     */
    fun buildS48CachedAppOptimizerInitHook(): HookSpec = HookSpec(
        id = "S48_CACHED_APP_OPTIMIZER",
        name = "CachedAppOptimizer#<init>",
        targetClass = CLASS_CACHED_APP_OPTIMIZER,
        methodName = null,
        paramResolver = { _, clazz ->
            clazz.declaredConstructors.maxByOrNull { it.parameterCount }?.parameterTypes?.toList()
        },
        mode = HookMode.AFTER,
        after = { param ->
            val instance = param.thisObject ?: return@HookSpec
            optimizerInstance = instance
            optimizerClass = instance.javaClass
        },
    )

    /**
     * S6 / S7 官方 UID 冻结成功后调用：在后台线程解析该 UID 存活进程并安排 4 秒后延迟压缩。
     */
    fun onUidsFrozen(uids: Collection<Int>) {
        if (!SystemState.isGreezeReady || uids.isEmpty()) return
        if (!PrefReader.systemPrefs.postFreezeCompact) return
        val managed = ArrayList<Int>(uids.size)
        for (uid in uids) {
            if (AppUidUtils.isManagedAppUid(uid)) managed.add(uid)
        }
        if (managed.isEmpty()) return
        BackgroundMemoryExecutor.post(COMPACT_TOKEN) {
            if (!PrefReader.systemPrefs.postFreezeCompact) return@post
            for (uid in managed) {
                scheduleForUidOnWorker(uid)
            }
        }
    }

    /**
     * S23 官方进程级冻结成功后调用：按冻结成功的 PID 安排 4 秒后延迟压缩。
     */
    fun onPidsFrozen(pids: Collection<Int>) {
        if (!SystemState.isGreezeReady || pids.isEmpty()) return
        if (!PrefReader.systemPrefs.postFreezeCompact) return
        val snapshot = pids.filter { it > 0 }
        if (snapshot.isEmpty()) return
        BackgroundMemoryExecutor.post(COMPACT_TOKEN) {
            if (!PrefReader.systemPrefs.postFreezeCompact) return@post
            for (pid in snapshot) {
                val procState = SystemState.findCachedProcessByPid(pid) ?: continue
                scheduleProcessOnWorker(procState.uid, pid, procState.processRecord, procState.isSystemApp)
            }
        }
    }

    /**
     * 解冻时推进 UID 代际号，立即作废该 UID 尚未执行的 4 秒延迟压缩任务。
     */
    fun onUidThawed(uid: Int) {
        if (uid <= 0) return
        bumpGeneration(uid)
    }

    fun onUidsThawed(uids: Collection<Int>) {
        for (uid in uids) {
            if (uid > 0) bumpGeneration(uid)
        }
    }

    fun onAllThawed() {
        for (counter in uidGenerations.values) {
            counter.incrementAndGet()
        }
        BackgroundMemoryExecutor.removeCallbacksAndMessages(COMPACT_TOKEN)
        pendingPids.clear()
    }

    fun onProcessRemoved(pid: Int) {
        if (pid <= 0) return
        pendingPids.remove(pid)
        rateLimiter.removePid(pid)
    }

    fun onEnabledChanged(enabled: Boolean) {
        if (!enabled) {
            BackgroundMemoryExecutor.removeCallbacksAndMessages(COMPACT_TOKEN)
            pendingPids.clear()
        }
    }

    fun onHotReloading() {
        BackgroundMemoryExecutor.removeCallbacksAndMessages(COMPACT_TOKEN)
        pendingPids.clear()
        uidGenerations.clear()
        rateLimiter.clear()
        optimizerClass = null
        optimizerInstance = null
        compactProfileFull = null
        compactSourceApp = null
        compactAppMethod = null
        compactAppStyle = STYLE_NONE
        nativeCompactProcessMethod = null
        useCompactionMethod = null
        compactionHandlerField = null
        procLockField = null
        methodsResolved = false
    }

    // ==================== 内部调度与分层执行 ====================

    private fun scheduleForUidOnWorker(uid: Int) {
        val prefs = PrefReader.systemPrefs
        val pkgs = SystemState.getPackagesForUidBlocking(uid)
        if (!CompactionPolicy.shouldScheduleCompaction(
                enabled = prefs.postFreezeCompact,
                isSystemApp = SystemState.isSystemAppUid(uid),
                isWhiteListed = AppUidUtils.containsAnyPolicyTarget(prefs.whiteAppSet, pkgs, uid),
                isBuiltinProtected = pkgs.any { it in BuiltinProtect.FREEZE_EXEMPT_PACKAGES },
            )
        ) {
            return
        }
        val procs = SystemState.getCachedProcessesForUid(uid)
        for (procState in procs) {
            if (procState.isSystemApp || procState.isIsolated) continue
            val pid = XReflect.getIntFieldOr(procState.processRecord, "mPid", "pid")
            if (pid > 0) {
                scheduleProcessOnWorker(uid, pid, procState.processRecord, procState.isSystemApp)
            }
        }
    }

    private fun scheduleProcessOnWorker(
        uid: Int,
        pid: Int,
        processRecord: Any?,
        isSystemApp: Boolean,
    ) {
        if (!AppUidUtils.isManagedAppUid(uid) || pid <= 0 || isSystemApp) return
        val prefs = PrefReader.systemPrefs
        val pkgs = SystemState.getPackagesForUidBlocking(uid)
        if (!CompactionPolicy.shouldScheduleCompaction(
                enabled = prefs.postFreezeCompact,
                isSystemApp = SystemState.isSystemAppUid(uid),
                isWhiteListed = AppUidUtils.containsAnyPolicyTarget(prefs.whiteAppSet, pkgs, uid),
                isBuiltinProtected = pkgs.any { it in BuiltinProtect.FREEZE_EXEMPT_PACKAGES },
            )
        ) {
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (!rateLimiter.isPidCooledDown(pid, now)) return
        if (pendingPids.size >= CompactionPolicy.MAX_PENDING_PIDS && pid !in pendingPids) return
        if (!pendingPids.add(pid)) return

        val capturedGen = currentGeneration(uid)
        val recordRef = processRecord?.let { WeakReference(it) }
        val posted = BackgroundMemoryExecutor.postDelayed(COMPACT_TOKEN, CompactionPolicy.POST_FREEZE_DELAY_MS) {
            pendingPids.remove(pid)
            executeCompactionOnWorker(uid, pid, capturedGen, recordRef)
        }
        if (!posted) {
            pendingPids.remove(pid)
        }
    }

    private fun executeCompactionOnWorker(
        uid: Int,
        pid: Int,
        capturedGen: Int,
        recordRef: WeakReference<Any>?,
    ) {
        val prefs = PrefReader.systemPrefs
        if (!prefs.postFreezeCompact || !SystemState.isGreezeReady) return
        if (currentGeneration(uid) != capturedGen) return
        if (!SystemState.isUidFrozen(uid)) return
        val pkgs = SystemState.getPackagesForUidBlocking(uid)
        if (!CompactionPolicy.shouldScheduleCompaction(
                enabled = true,
                isSystemApp = SystemState.isSystemAppUid(uid),
                isWhiteListed = AppUidUtils.containsAnyPolicyTarget(prefs.whiteAppSet, pkgs, uid),
                isBuiltinProtected = pkgs.any { it in BuiltinProtect.FREEZE_EXEMPT_PACKAGES },
            )
        ) {
            return
        }
        if (pkgs.any { SystemState.isPackageCurrentlyForeground(it) }) return
        if (SystemState.readUidFromProcStatus(pid) != uid) return

        val now = SystemClock.elapsedRealtime()
        if (!rateLimiter.tryAcquire(pid, now)) return

        val requestedOomAdj = OomRetentionPolicy.resolveTargetAdj(prefs.oomProtectMap, pkgs, uid)
        val procRecord = recordRef?.get()
        val backend = performTieredCompaction(pid, procRecord, requestedOomAdj)
        if (backend != CompactionBackendKind.NONE && prefs.isLog) {
            Logger.info("冻结后原生内存压缩: ${pkgs.firstOrNull() ?: "uid:$uid"} pid=$pid backend=${backend.label}")
        }
    }

    private fun performTieredCompaction(
        pid: Int,
        processRecord: Any?,
        requestedOomAdj: Int?,
    ): CompactionBackendKind {
        ensureCompactionHandlesResolved()

        // Tier 1: 官方 CachedAppOptimizer#compactApp / compactAppFull（OOM <= 200 时跳过以避开 AOSP 200 阈值丢弃）
        if (processRecord != null && !OomRetentionPolicy.bypassesAmsAppCompactionThrottle(requestedOomAdj)) {
            if (tryCompactViaAmsOptimizer(processRecord)) {
                return CompactionBackendKind.AMS_OPTIMIZER
            }
        }

        // Tier 2: Android 13–17 全系通用的 CachedAppOptimizer.compactProcess(pid, FULL=3)
        if (tryCompactViaNativeMethod(pid)) {
            return CompactionBackendKind.NATIVE_PROCESS
        }

        // Tier 3: 旧内核 /proc/<pid>/reclaim 回退
        if (tryCompactViaProcReclaim(pid)) {
            return CompactionBackendKind.PROC_RECLAIM
        }

        return CompactionBackendKind.NONE
    }

    private fun tryCompactViaAmsOptimizer(processRecord: Any): Boolean {
        val optimizer = optimizerInstance ?: return false
        val method = compactAppMethod ?: return false
        if (compactAppStyle == STYLE_NONE) return false
        val enabled = useCompactionMethod?.let { m ->
            runCatching { m.invoke(optimizer) as? Boolean }.getOrNull()
        }
        if (enabled == false) return false
        val hasHandler = compactionHandlerField?.let { f ->
            runCatching { f.get(optimizer) != null }.getOrDefault(false)
        } ?: true
        if (!hasHandler) return false

        val procLock = procLockField?.let { f -> runCatching { f.get(optimizer) }.getOrNull() }
        val invokeAction = {
            runCatching {
                val res = when (compactAppStyle) {
                    STYLE_A14_COMPACT_APP -> {
                        val profile = compactProfileFull ?: return@runCatching false
                        val source = compactSourceApp ?: return@runCatching false
                        method.invoke(optimizer, processRecord, profile, source, true)
                    }
                    STYLE_A13_COMPACT_FULL_2 -> method.invoke(optimizer, processRecord, true)
                    STYLE_A12_COMPACT_FULL_1 -> method.invoke(optimizer, processRecord)
                    else -> false
                }
                res !is Boolean || res
            }.getOrDefault(false)
        }
        return if (procLock != null) {
            synchronized(procLock) { invokeAction() }
        } else {
            invokeAction()
        }
    }

    private fun tryCompactViaNativeMethod(pid: Int): Boolean {
        val method = nativeCompactProcessMethod ?: return false
        return runCatching {
            method.invoke(null, pid, CompactionPolicy.COMPACT_ACTION_FULL)
            true
        }.getOrDefault(false)
    }

    private fun tryCompactViaProcReclaim(pid: Int): Boolean {
        if (!procReclaimAvailable) return false
        val file = File("/proc/$pid/reclaim")
        if (!file.canWrite()) return false
        return runCatching {
            file.writeText("all")
            true
        }.getOrDefault(false)
    }

    @Suppress("UNCHECKED_CAST")
    private fun ensureCompactionHandlesResolved() {
        if (optimizerInstance == null) {
            captureOptimizerFromAms()
        }
        if (methodsResolved) return
        synchronized(this) {
            if (methodsResolved) return
            val loader = optimizerInstance?.javaClass?.classLoader
                ?: SystemState.amsInstance?.javaClass?.classLoader
                ?: return
            val clazz = optimizerClass
                ?: XReflect.findClassIfExists(CLASS_CACHED_APP_OPTIMIZER, loader)?.also { optimizerClass = it }
                ?: run {
                    methodsResolved = true
                    return
                }

            // 1. 解析 A14–A17 枚举与 4 参 compactApp(ProcessRecord, CompactProfile, CompactSource, boolean)
            val profileCls = XReflect.findClassIfExists(CLASS_COMPACT_PROFILE, loader)
            val sourceCls = XReflect.findClassIfExists(CLASS_COMPACT_SOURCE, loader)
            if (profileCls != null && sourceCls != null && profileCls.isEnum && sourceCls.isEnum) {
                compactProfileFull = runCatching {
                    java.lang.Enum.valueOf(profileCls as Class<out Enum<*>>, "FULL")
                }.getOrNull()
                compactSourceApp = runCatching {
                    java.lang.Enum.valueOf(sourceCls as Class<out Enum<*>>, "APP")
                }.getOrNull()
            }
            if (compactProfileFull != null && compactSourceApp != null) {
                val m = clazz.declaredMethods.firstOrNull { method ->
                    method.name == "compactApp" &&
                        method.parameterCount == 4 &&
                        method.parameterTypes[1].isInstance(compactProfileFull) &&
                        method.parameterTypes[2].isInstance(compactSourceApp) &&
                        method.parameterTypes[3] == Boolean::class.javaPrimitiveType
                }
                if (m != null) {
                    m.isAccessible = true
                    compactAppMethod = m
                    compactAppStyle = STYLE_A14_COMPACT_APP
                }
            }
            // 2. Android 13：2 参 compactAppFull(ProcessRecord, boolean)
            if (compactAppMethod == null) {
                val m = clazz.declaredMethods.firstOrNull { method ->
                    method.name == "compactAppFull" &&
                        method.parameterCount == 2 &&
                        method.parameterTypes[1] == Boolean::class.javaPrimitiveType
                }
                if (m != null) {
                    m.isAccessible = true
                    compactAppMethod = m
                    compactAppStyle = STYLE_A13_COMPACT_FULL_2
                }
            }
            // 3. Android 12 回退：1 参 compactAppFull(ProcessRecord)
            if (compactAppMethod == null) {
                val m = clazz.declaredMethods.firstOrNull { method ->
                    method.name == "compactAppFull" && method.parameterCount == 1
                }
                if (m != null) {
                    m.isAccessible = true
                    compactAppMethod = m
                    compactAppStyle = STYLE_A12_COMPACT_FULL_1
                }
            }

            // 4. 全版本通用原生压缩入口：CachedAppOptimizer.compactProcess(int, int)
            nativeCompactProcessMethod = clazz.declaredMethods.firstOrNull { method ->
                method.name == "compactProcess" &&
                    method.parameterCount == 2 &&
                    method.parameterTypes[0] == Int::class.javaPrimitiveType &&
                    method.parameterTypes[1] == Int::class.javaPrimitiveType
            }?.apply { isAccessible = true }

            useCompactionMethod = clazz.methods.firstOrNull { method ->
                method.name == "useCompaction" && method.parameterCount == 0
            }?.apply { isAccessible = true }
            compactionHandlerField = XReflect.findFieldOrNull(clazz, "mCompactionHandler")
            procLockField = XReflect.findFieldOrNull(clazz, "mProcLock")
            methodsResolved = true
        }
    }

    private fun captureOptimizerFromAms() {
        val ams = SystemState.amsInstance ?: return
        // HyperOS 4 / Android 17: AMS.mCachedAppOptimizer 直接挂在 AMS 上
        val direct = runCatching { XReflect.getObjectField(ams, "mCachedAppOptimizer") }.getOrNull()
        if (direct != null) {
            optimizerInstance = direct
            optimizerClass = direct.javaClass
            return
        }
        // MIUI 14 – HyperOS 3 / Android 13–16: AMS.mOomAdjuster.mCachedAppOptimizer
        val oomAdjuster = runCatching { XReflect.getObjectField(ams, "mOomAdjuster") }.getOrNull() ?: return
        val nested = runCatching { XReflect.getObjectField(oomAdjuster, "mCachedAppOptimizer") }.getOrNull() ?: return
        optimizerInstance = nested
        optimizerClass = nested.javaClass
    }

    private fun currentGeneration(uid: Int): Int =
        uidGenerations[uid]?.get() ?: 0

    private fun bumpGeneration(uid: Int) {
        if (uidGenerations.size >= MAX_GENERATION_ENTRIES && !uidGenerations.containsKey(uid)) {
            uidGenerations.clear()
        }
        uidGenerations.computeIfAbsent(uid) { AtomicInteger(0) }.incrementAndGet()
    }
}
