package io.github.univers629.millet.system

import android.app.job.JobInfo
import android.content.pm.ApplicationInfo
import android.os.Binder
import android.os.PersistableBundle
import android.os.SystemClock
import android.util.ArraySet
import io.github.univers629.millet.core.ActiveImeTracker
import io.github.univers629.millet.core.AppUidUtils
import io.github.univers629.millet.core.BuiltinProtect
import io.github.univers629.millet.core.FrozenJobAndSyncPolicy
import io.github.univers629.millet.core.HookMode
import io.github.univers629.millet.core.HookSpec
import io.github.univers629.millet.core.Logger
import io.github.univers629.millet.core.PrefReader
import io.github.univers629.millet.core.SelfRescheduledJobHistory
import io.github.univers629.millet.core.XReflect
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap

/**
 * 息屏未充电冻结态周期/链式 Job 与自动账号同步延后（`S53_JOB_READY` / `S54_JOB_COMPLETED`）。
 *
 * - 利用 Android 所有账号同步经由 `android/com.android.server.content.SyncJobService` 调度的原生通道，
 *   通过单一 `JobSchedulerService#isReadyToBeExecutedLocked` 入口统一治理普通周期 Job、链式自重排 Job 与自动账号同步；
 * - 始终放行加急（expedited）、用户发起（user-initiated）、高优先级（>= PRIORITY_HIGH）、失败重试以及手动/加急同步；
 * - 亮屏、插电、目标 UID 解冻或关闭开关时，在 `BackgroundMemoryExecutor` 中调用系统原生
 *   `JobSchedulerService#onControllerStateChanged(ArraySet)` 唤醒延后任务。
 *
 * 延后表只持有 `JobStatus` 的弱引用，避免强持系统调度对象；被容量挤出的任务同样走一次补偿唤醒，
 * 热重载卸载前先在旧代 ClassLoader 内同步交回系统调度再清表。
 */
object FrozenJobAndSyncDeferral {

    private const val CLASS_JOB_SCHEDULER_SERVICE = "com.android.server.job.JobSchedulerService"
    private const val CLASS_JOB_STATUS = "com.android.server.job.controllers.JobStatus"
    private const val MAX_CACHE_ENTRIES = 256
    private const val LOG_THROTTLE_MS = 60_000L

    /** 交回调度后短时间内不再重新延后，避免系统异步重评估把刚放行的任务立刻收回形成乒乓。 */
    private const val RESUME_GRACE_MS = 3_000L

    private data class HeldJobEntry(
        val uid: Int,
        val jobId: Int,
        val ref: WeakReference<Any>,
    )

    private val selfRescheduledHistory = SelfRescheduledJobHistory(FrozenJobAndSyncPolicy.MAX_TRACKED_JOBS)
    private val heldLock = Any()
    private val heldJobs = LinkedHashMap<Long, HeldJobEntry>(32, 0.75f, true)
    private val systemPackageCache = ConcurrentHashMap<String, Boolean>()
    private val deferLogAt = ConcurrentHashMap<String, Long>()

    @Volatile
    private var jobSchedulerInstance: Any? = null

    @Volatile
    private var hotReloading: Boolean = false

    @Volatile
    private var resumeGraceUntil: Long = 0L

    fun onHotReloading() {
        // 先置位再交回：交回会触发系统异步重评估，若此时仍可延后会把刚放行的任务重新扣下并随清表丢失
        hotReloading = true
        try {
            val refs = synchronized(heldLock) {
                val collected = ArrayList<Any>(heldJobs.size)
                for (entry in heldJobs.values) {
                    entry.ref.get()?.let { collected.add(it) }
                }
                heldJobs.clear()
                collected
            }
            notifyControllerStateChanged(refs, "hot_reload", force = true)
        } catch (t: Throwable) {
            Logger.debug("热重载交回延后 Job 失败: ${t.javaClass.simpleName}")
        }
        synchronized(heldLock) {
            heldJobs.clear()
        }
        selfRescheduledHistory.clear()
        systemPackageCache.clear()
        deferLogAt.clear()
        jobSchedulerInstance = null
    }

    fun onEnabledChanged(enabled: Boolean) {
        if (!enabled) {
            resumeAllAsync("toggle_off")
        }
    }

    fun onStandbyExited(reason: String) {
        resumeAllAsync(reason, keepFrozenQueued = keepsFrozenAfterStandbyExit(reason))
    }

    /**
     * 用户已开启「亮屏时保持冻结」或「禁止插电时全量解冻」时，待机退出并不代表目标解冻，
     * 此时交还 Job 等于绕过用户设置主动唤醒应用，因此改为继续排队、等解冻后再交还。
     */
    private fun keepsFrozenAfterStandbyExit(reason: String): Boolean {
        val prefs = PrefReader.systemPrefs
        return when (reason) {
            "screen" -> prefs.disableScreenOnThaw
            "charging" -> prefs.disableCharge
            else -> false
        }
    }

    fun onUidThawed(uid: Int) {
        if (hotReloading) return
        val hasPending = synchronized(heldLock) {
            heldJobs.values.any { it.uid == uid }
        }
        if (!hasPending) return
        BackgroundMemoryExecutor.post {
            resumeForUids(setOf(uid), "uid_thaw:$uid")
        }
    }

    fun onUidsThawed(uids: Collection<Int>) {
        if (hotReloading || uids.isEmpty()) return
        val uidSet = uids.toHashSet()
        val hasPending = synchronized(heldLock) {
            heldJobs.values.any { it.uid in uidSet }
        }
        if (!hasPending) return
        BackgroundMemoryExecutor.post {
            resumeForUids(uidSet, "uids_thaw:${uidSet.size}")
        }
    }

    fun onAllThawed() {
        resumeAllAsync("all_thawed")
    }

    /**
     * S53：`JobSchedulerService#isReadyToBeExecutedLocked(JobStatus, boolean)`（MIUI 14–HyperOS 4 签名一致）。
     */
    fun buildS53JobReadyHook(): HookSpec = HookSpec(
        id = "S53_JOB_READY",
        name = "JobSchedulerService#isReadyToBeExecutedLocked",
        targetClass = CLASS_JOB_SCHEDULER_SERVICE,
        methodName = "isReadyToBeExecutedLocked",
        paramTypes = listOf(CLASS_JOB_STATUS, Boolean::class.javaPrimitiveType!!),
        mode = HookMode.BEFORE,
        successLog = "冻结态 Job 与自动账号同步延后钩子注册成功",
        before = { param ->
            if (hotReloading || SystemClock.elapsedRealtime() < resumeGraceUntil) return@HookSpec
            if (jobSchedulerInstance == null && param.thisObject != null) {
                jobSchedulerInstance = param.thisObject
            }
            val prefs = PrefReader.systemPrefs
            if (!prefs.deferFrozenPeriodic ||
                !SystemState.isGreezeReady ||
                SystemState.greezeService == null ||
                !ForegroundState.isScreenOff ||
                BroadcastAndDozeHooks.isChargingNow()
            ) {
                return@HookSpec
            }

            val jobStatus = param.args.getOrNull(0) ?: return@HookSpec
            val jobInfo = readObjectField(jobStatus, "job") as? JobInfo ?: return@HookSpec

            val serviceComp = jobInfo.service
            val isSyncService = serviceComp.packageName == "android" &&
                serviceComp.className == FrozenJobAndSyncPolicy.SYNC_JOB_SERVICE_CLASS

            val targetUid: Int
            val targetPkg: String
            var isAutomaticAccountSync = false
            var isManualOrExpeditedSync = false

            if (isSyncService) {
                val extras = try { jobInfo.extras } catch (_: Throwable) { null } ?: return@HookSpec
                if (!extras.getBoolean("SyncManagerJob", false)) return@HookSpec
                targetUid = extras.getInt("owningUid", -1)
                targetPkg = extras.getString("owningPackage")
                    ?: SystemState.resolvePackagesForUid(targetUid, null).firstOrNull()
                    ?: return@HookSpec
                val exemption = extras.getInt("syncExemptionFlag", 0)
                val source = extras.getInt("source", -1)
                val syncExtras: PersistableBundle? = try {
                    extras.getPersistableBundle("syncExtras")
                } catch (_: Throwable) {
                    null
                }
                isManualOrExpeditedSync = FrozenJobAndSyncPolicy.isManualOrExpeditedSync(
                    syncExemptionFlag = exemption,
                    syncSource = source,
                    extraForce = syncExtras?.getBoolean("force", false) == true,
                    extraExpedited = syncExtras?.getBoolean("expedited", false) == true,
                    extraIgnoreBackoff = syncExtras?.getBoolean("ignore_backoff", false) == true,
                )
                isAutomaticAccountSync = !isManualOrExpeditedSync
            } else {
                targetUid = readJobSourceUid(jobStatus)
                targetPkg = readJobSourcePackage(jobStatus, jobInfo)
                    ?: SystemState.resolvePackagesForUid(targetUid, null).firstOrNull()
                    ?: return@HookSpec
            }

            if (!AppUidUtils.isManagedAppUid(targetUid, prefs.freezeDualApp)) return@HookSpec
            if (!SystemState.isUidFrozen(targetUid)) return@HookSpec

            val packages = SystemState.resolvePackagesForUid(targetUid, targetPkg)
            val targetIsSystem = isSystemPackageCached(targetPkg) ||
                BuiltinProtect.FREEZE_EXEMPT_PACKAGES.contains(targetPkg)
            val suppressed = AppUidUtils.containsAnyPolicyTarget(prefs.blockThawSet, packages, targetUid)
            val isActiveMessage = !suppressed &&
                AppUidUtils.containsAnyPolicyTarget(prefs.messageAppSet, packages, targetUid)
            val targetIsExempt = AppUidUtils.containsAnyPolicyTarget(prefs.whiteAppSet, packages, targetUid) ||
                isActiveMessage ||
                ActiveImeTracker.isProtectedSystemServiceApp(
                    SystemState.systemContext, targetPkg, PrefReader.systemPrefs, targetUid,
                ) ||
                SystemState.isActiveLiveWallpaper(targetUid, targetPkg)

            val isExpedited = try {
                jobInfo.isExpedited ||
                    (XReflect.callMethod(jobStatus, "shouldTreatAsExpeditedJob") as? Boolean) == true
            } catch (_: Throwable) {
                false
            }
            val isUserInitiated = try {
                (XReflect.callMethod(jobStatus, "shouldTreatAsUserInitiatedJob") as? Boolean) == true
            } catch (_: Throwable) {
                false
            }
            val priority = try {
                (XReflect.callMethod(jobStatus, "getEffectivePriority") as? Int) ?: 300
            } catch (_: Throwable) {
                300
            }
            val numFailures = readIntField(jobStatus, "numFailures", 0)
            val isPeriodic = jobInfo.isPeriodic
            val jobId = jobInfo.id
            val nowElapsed = SystemClock.elapsedRealtime()
            val enqueueElapsed = readLongField(jobStatus, "enqueueTime", -1L)
            val isChained = !isSyncService && !isPeriodic && enqueueElapsed > 0L &&
                selfRescheduledHistory.isChainedSelfReschedule(targetUid, jobId, enqueueElapsed, nowElapsed)

            val shouldDefer = FrozenJobAndSyncPolicy.shouldDeferJob(
                enabled = prefs.deferFrozenPeriodic,
                isScreenOff = true,
                isCharging = false,
                targetIsFrozen = true,
                targetIsSystemOrCore = targetIsSystem,
                targetIsExempt = targetIsExempt,
                isExpedited = isExpedited,
                isUserInitiated = isUserInitiated,
                priority = priority,
                numFailures = numFailures,
                isPeriodic = isPeriodic,
                isChainedSelfReschedule = isChained,
                isAutomaticAccountSync = isAutomaticAccountSync,
                isManualOrExpeditedSync = isManualOrExpeditedSync,
            )
            if (!shouldDefer) return@HookSpec

            trackHeldJob(targetUid, jobId, jobStatus)
            if (prefs.isLog) {
                val kind = when {
                    isAutomaticAccountSync -> "自动账号同步"
                    isPeriodic -> "周期 Job"
                    else -> "链式自重排 Job"
                }
                logDeferredThrottled(targetPkg, targetUid, jobId, kind)
            }
            param.result = false
        }
    )

    /**
     * S54：`JobSchedulerService#onJobCompletedLocked`（记录刚完成的 Job，识别链式自重排保活任务）。
     */
    fun buildS54JobCompletedHook(): HookSpec = HookSpec(
        id = "S54_JOB_COMPLETED",
        name = "JobSchedulerService#onJobCompletedLocked",
        targetClass = CLASS_JOB_SCHEDULER_SERVICE,
        methodName = "onJobCompletedLocked",
        paramTypes = listOf(
            CLASS_JOB_STATUS,
            Int::class.javaPrimitiveType!!,
            Int::class.javaPrimitiveType!!,
            Boolean::class.javaPrimitiveType!!,
        ),
        paramResolver = { _, clazz ->
            clazz.declaredMethods
                .filter { method ->
                    method.name == "onJobCompletedLocked" &&
                        method.parameterCount >= 3 &&
                        method.parameterTypes[0].name == CLASS_JOB_STATUS
                }
                .maxByOrNull { it.parameterCount }
                ?.parameterTypes?.toList()
        },
        mode = HookMode.AFTER,
        successLog = "链式 Job 自重排观测钩子注册成功",
        after = { param ->
            if (hotReloading) return@HookSpec
            val prefs = PrefReader.systemPrefs
            if (!prefs.deferFrozenPeriodic || !SystemState.isGreezeReady) return@HookSpec
            val jobStatus = param.args.getOrNull(0) ?: return@HookSpec
            val jobInfo = readObjectField(jobStatus, "job") as? JobInfo ?: return@HookSpec
            if (jobInfo.isPeriodic) return@HookSpec
            val uid = readJobSourceUid(jobStatus)
            if (!AppUidUtils.isManagedAppUid(uid, prefs.freezeDualApp)) return@HookSpec
            selfRescheduledHistory.recordCompleted(uid, jobInfo.id, SystemClock.elapsedRealtime())
        }
    )

    private fun trackHeldJob(uid: Int, jobId: Int, jobStatus: Any) {
        val compositeKey = (uid.toLong() shl 32) or (jobId.toLong() and 0xFFFF_FFFFL)
        val evicted = ArrayList<Any>(2)
        synchronized(heldLock) {
            if (!heldJobs.containsKey(compositeKey)) {
                while (heldJobs.size >= FrozenJobAndSyncPolicy.MAX_HELD_JOBS) {
                    val eldest = heldJobs.entries.iterator().next()
                    eldest.value.ref.get()?.let { evicted.add(it) }
                    heldJobs.remove(eldest.key)
                }
            }
            heldJobs[compositeKey] = HeldJobEntry(uid, jobId, WeakReference(jobStatus))
        }
        if (evicted.isNotEmpty()) {
            // 被容量挤出的任务若目标仍处冻结态，交回调度会立刻被 S53 重新延后并形成抖动，只能丢弃
            BackgroundMemoryExecutor.post {
                val deliverable = evicted.filterNot { job ->
                    val uid = readJobSourceUid(job)
                    uid >= 0 && SystemState.isUidFrozen(uid)
                }
                val discarded = evicted.size - deliverable.size
                if (discarded > 0 && PrefReader.systemPrefs.isLog) {
                    Logger.info("容量挤出 $discarded 项延后 Job 仍处冻结态，直接丢弃避免反向唤醒")
                }
                if (deliverable.isNotEmpty()) {
                    notifyControllerStateChanged(deliverable, "capacity_evict")
                }
            }
        }
    }

    private fun resumeAllAsync(reason: String, keepFrozenQueued: Boolean = false) {
        if (hotReloading) return
        val hasAny = synchronized(heldLock) { heldJobs.isNotEmpty() }
        if (!hasAny) return
        BackgroundMemoryExecutor.post {
            if (hotReloading) return@post
            val refs = synchronized(heldLock) {
                if (heldJobs.isEmpty()) return@post
                if (!keepFrozenQueued) {
                    val collected = ArrayList<Any>(heldJobs.size)
                    for (entry in heldJobs.values) {
                        entry.ref.get()?.let { collected.add(it) }
                    }
                    heldJobs.clear()
                    return@synchronized collected
                }
                // 用户要求亮屏/插电后继续保持冻结时，仍冻结的目标继续排队，等真正解冻再交还
                val collected = ArrayList<Any>()
                val it = heldJobs.entries.iterator()
                while (it.hasNext()) {
                    val entry = it.next()
                    if (SystemState.isUidFrozen(entry.value.uid)) continue
                    entry.value.ref.get()?.let { collected.add(it) }
                    it.remove()
                }
                collected
            }
            notifyControllerStateChanged(refs, reason)
        }
    }

    private fun resumeForUids(uids: Set<Int>, reason: String) {
        if (hotReloading) return
        val refs = synchronized(heldLock) {
            val collected = ArrayList<Any>()
            val it = heldJobs.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                if (entry.value.uid in uids) {
                    entry.value.ref.get()?.let { collected.add(it) }
                    it.remove()
                }
            }
            collected
        }
        if (refs.isNotEmpty()) {
            notifyControllerStateChanged(refs, reason)
        }
    }

    private fun notifyControllerStateChanged(jobs: List<Any>, reason: String, force: Boolean = false) {
        if (jobs.isEmpty() || (hotReloading && !force)) return
        val jss = jobSchedulerInstance
        if (jss == null) {
            Logger.debug("恢复延后 Job 失败($reason): 未捕获 JobSchedulerService")
            return
        }
        try {
            val changed = ArraySet<Any>(jobs.size)
            for (job in jobs) changed.add(job)
            XReflect.callMethod(jss, "onControllerStateChanged", changed)
            resumeGraceUntil = SystemClock.elapsedRealtime() + RESUME_GRACE_MS
            if (PrefReader.systemPrefs.isLog) {
                Logger.info("已交回 ${changed.size} 项延后 Job/自动同步至系统调度（原因=$reason）")
            }
        } catch (t: Throwable) {
            Logger.debug("恢复延后 Job 失败($reason): ${t.javaClass.simpleName}")
        }
    }

    private fun readJobSourceUid(jobStatus: Any): Int {
        return try {
            (XReflect.callMethod(jobStatus, "getSourceUid") as? Int)
                ?: readIntField(jobStatus, "callingUid", -1)
        } catch (_: Throwable) {
            readIntField(jobStatus, "callingUid", -1)
        }
    }

    private fun readJobSourcePackage(jobStatus: Any, jobInfo: JobInfo): String? {
        return try {
            (XReflect.callMethod(jobStatus, "getSourcePackageName") as? String)
                ?: jobInfo.service.packageName
        } catch (_: Throwable) {
            jobInfo.service.packageName
        }
    }

    private fun readObjectField(target: Any, field: String): Any? = try {
        XReflect.getObjectField(target, field)
    } catch (_: Throwable) {
        null
    }

    private fun readIntField(target: Any, field: String, default: Int): Int = try {
        XReflect.getIntField(target, field)
    } catch (_: Throwable) {
        default
    }

    private fun readLongField(target: Any, field: String, default: Long): Long =
        (readObjectField(target, field) as? Number)?.toLong() ?: default

    private fun isSystemPackageCached(pkg: String): Boolean {
        systemPackageCache[pkg]?.let { return it }
        val result = try {
            val ctx = SystemState.systemContext
            if (ctx == null) {
                false
            } else {
                val token = Binder.clearCallingIdentity()
                try {
                    @Suppress("DEPRECATION")
                    val info = ctx.packageManager.getApplicationInfo(pkg, 0)
                    (info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
                } finally {
                    Binder.restoreCallingIdentity(token)
                }
            }
        } catch (_: Throwable) {
            false
        }
        if (systemPackageCache.size >= MAX_CACHE_ENTRIES) {
            systemPackageCache.clear()
        }
        systemPackageCache[pkg] = result
        return result
    }

    private fun logDeferredThrottled(pkg: String, uid: Int, jobId: Int, kind: String) {
        val key = "$pkg#$uid:$jobId"
        val now = SystemClock.uptimeMillis()
        val last = deferLogAt[key]
        if (last == null || now - last !in 0..LOG_THROTTLE_MS) {
            if (deferLogAt.size >= MAX_CACHE_ENTRIES && !deferLogAt.containsKey(key)) {
                deferLogAt.clear()
            }
            deferLogAt[key] = now
            Logger.info("息屏冻结态延后$kind: $pkg($uid) jobId=$jobId（60 秒内同项不再重复记录）")
        }
    }
}
