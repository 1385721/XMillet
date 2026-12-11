package io.github.univers629.millet.system

import android.content.pm.ApplicationInfo
import android.os.Binder
import android.os.SystemClock
import io.github.univers629.millet.core.ActiveImeTracker
import io.github.univers629.millet.core.AlarmRearmHistory
import io.github.univers629.millet.core.AppUidUtils
import io.github.univers629.millet.core.BuiltinProtect
import io.github.univers629.millet.core.FrozenAlarmPolicy
import io.github.univers629.millet.core.HookMode
import io.github.univers629.millet.core.HookSpec
import io.github.univers629.millet.core.Logger
import io.github.univers629.millet.core.ModernInvokerCache
import io.github.univers629.millet.core.PrefReader
import io.github.univers629.millet.core.XReflect
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap

/**
 * 息屏未充电且冻结态下的 Alarm 延后与自重排心跳抑制（`S51_ALARM_DELIVER` / `S52_ALARM_SET_IMPL`）。
 *
 * - 真实闹钟时钟（`alarmClock != null`）始终无条件放行；
 * - 仅在开关开启、息屏、未充电且目标 UID 已处于官方冻结态时，延后普通周期闹钟或已识别的高频自重排单次心跳闹钟；
 * - 亮屏、插电、目标 UID 解冻或关闭开关时，在 `BackgroundMemoryExecutor` 中按原生 `mLock` 锁序回放合并后的最新延后项。
 *
 * 重复闹钟的重排发生在 `AlarmManagerService#triggerAlarmsLocked` 内、早于 `deliverLocked`，
 * 因此跳过投递只会推迟本次触发而不会丢失后续周期；回放时直接调用原生 `deliverLocked` 补发被推迟的那一次。
 * 延后表容量有限，被挤出表项不会静默丢弃而是立刻走一次补偿回放；回放抛异常时同样重新排队重试（上限 2 次），
 * 热重载卸载前则先同步回放再清空追踪记录。
 */
object FrozenAlarmDeferral {

    private const val CLASS_ALARM_MANAGER_SERVICE = "com.android.server.alarm.AlarmManagerService"
    private const val CLASS_DELIVERY_TRACKER = "com.android.server.alarm.AlarmManagerService\$DeliveryTracker"
    private const val CLASS_ALARM = "com.android.server.alarm.Alarm"
    private const val MAX_SYSTEM_CACHE_ENTRIES = 256
    private const val LOG_THROTTLE_MS = 60_000L
    private const val MAX_REPLAY_ATTEMPTS = 2

    private data class AlarmKey(val uid: Int, val tag: String)

    private data class DeferredAlarmEntry(
        val key: AlarmKey,
        val alarm: Any,
        val deliveryTracker: Any,
        val alarmService: Any?,
        val deferredAtElapsedMs: Long,
        val replayAttempts: Int = 0,
    )

    private val rearmHistory = AlarmRearmHistory<AlarmKey>(FrozenAlarmPolicy.MAX_TRACKED_KEYS)
    private val deferredLock = Any()
    private val deferredAlarms = LinkedHashMap<AlarmKey, DeferredAlarmEntry>(16, 0.75f, true)
    private val systemPackageCache = ConcurrentHashMap<String, Boolean>()
    private val deferLogAt = ConcurrentHashMap<String, Long>()

    @Volatile
    private var alarmServiceInstance: Any? = null

    @Volatile
    private var deliverLockedMethod: Method? = null

    @Volatile
    private var hotReloading: Boolean = false

    private val replayingOnThread = ThreadLocal<Boolean>()

    fun onHotReloading() {
        // 旧代 ClassLoader 在卸载前仍可安全调用原生 deliverLocked，先同步回放再清表，避免延后项随热重载丢失
        try {
            replayPendingSynchronously("hot_reload")
        } catch (t: Throwable) {
            Logger.debug("热重载回放延后 Alarm 失败: ${t.javaClass.simpleName}")
        }
        hotReloading = true
        synchronized(deferredLock) {
            deferredAlarms.clear()
        }
        rearmHistory.clear()
        systemPackageCache.clear()
        deferLogAt.clear()
        alarmServiceInstance = null
        deliverLockedMethod = null
    }

    fun onEnabledChanged(enabled: Boolean) {
        if (!enabled) {
            replayAllAsync("toggle_off", keepBlockThawFrozenQueued = true)
        }
    }

    fun onBlockThawSetChanged() {
        if (hotReloading) return
        val prefs = PrefReader.systemPrefs
        val standbyActive = ForegroundState.isScreenOff && !BroadcastAndDozeHooks.isChargingNow()
        if (!prefs.deferFrozenPeriodic || !standbyActive) {
            replayAllAsync("block_thaw_changed", keepBlockThawFrozenQueued = true)
        }
    }

    fun onStandbyExited(reason: String) {
        replayAllAsync(
            reason,
            keepFrozenQueued = keepsFrozenAfterStandbyExit(reason),
            keepBlockThawFrozenQueued = true,
        )
    }

    /**
     * 用户已开启「亮屏时保持冻结」或「禁止插电时全量解冻」时，待机退出并不代表目标解冻，
     * 此时把延后项直接回放等于绕过用户设置主动唤醒应用，因此改为继续排队、等解冻后再交还。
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
        val hasPending = synchronized(deferredLock) {
            deferredAlarms.keys.any { it.uid == uid }
        }
        if (!hasPending) return
        BackgroundMemoryExecutor.post {
            replayForUid(uid)
        }
    }

    fun onUidsThawed(uids: Collection<Int>) {
        if (hotReloading || uids.isEmpty()) return
        val uidSet = uids.toHashSet()
        val hasPending = synchronized(deferredLock) {
            deferredAlarms.keys.any { it.uid in uidSet }
        }
        if (!hasPending) return
        BackgroundMemoryExecutor.post {
            for (uid in uidSet) {
                replayForUid(uid)
            }
        }
    }

    fun onAllThawed() {
        replayAllAsync("all_thawed")
    }

    /**
     * S51：`AlarmManagerService$DeliveryTracker#deliverLocked(Alarm, long)`（MIUI 14–HyperOS 4 签名一致）。
     */
    fun buildS51AlarmDeliverHook(): HookSpec = HookSpec(
        id = "S51_ALARM_DELIVER",
        name = "AlarmManagerService\$DeliveryTracker#deliverLocked",
        targetClass = CLASS_DELIVERY_TRACKER,
        methodName = "deliverLocked",
        paramTypes = listOf(CLASS_ALARM, Long::class.javaPrimitiveType!!),
        mode = HookMode.BEFORE,
        successLog = "冻结态 Alarm 延后钩子注册成功",
        before = { param ->
            if (hotReloading || replayingOnThread.get() == true) return@HookSpec
            if (deliverLockedMethod == null) {
                deliverLockedMethod = param.method as? Method
            }
            val prefs = PrefReader.systemPrefs
            if ((!prefs.deferFrozenPeriodic && prefs.blockThawSet.isEmpty()) ||
                !SystemState.isGreezeReady ||
                SystemState.greezeService == null
            ) {
                return@HookSpec
            }
            val alarm = param.args.getOrNull(0) ?: return@HookSpec
            val nowElapsed = (param.args.getOrNull(1) as? Long) ?: SystemClock.elapsedRealtime()
            val tracker = param.thisObject ?: return@HookSpec
            val service = alarmServiceInstance ?: resolveOuterAlarmService(tracker)

            val creatorUid = readIntField(alarm, "creatorUid", -1)
            if (!AppUidUtils.isManagedAppUid(creatorUid, prefs.freezeDualApp)) return@HookSpec

            val isAlarmClock = readObjectField(alarm, "alarmClock") != null
            if (isAlarmClock) return@HookSpec

            val sourcePackage = readStringField(alarm, "sourcePackage")
                ?: SystemState.resolvePackagesForUid(creatorUid, null).firstOrNull()
                ?: return@HookSpec
            val key = buildAlarmKey(alarm, creatorUid, sourcePackage)

            // 记录本次投递时间戳，供 setImplLocked 识别回调内快速自重排单次心跳
            val repeatInterval = readLongField(alarm, "repeatInterval", 0L)
            val isKnownSelfRearm = rearmHistory.isKnownRapidSelfRearm(key, nowElapsed)

            val isScreenOff = ForegroundState.isScreenOff
            val isCharging = BroadcastAndDozeHooks.isChargingNow()
            if ((!isScreenOff || isCharging) && prefs.blockThawSet.isEmpty()) {
                rearmHistory.recordDelivery(key, nowElapsed)
                return@HookSpec
            }

            val isFrozen = SystemState.isUidFrozen(creatorUid)
            if (!isFrozen) {
                rearmHistory.recordDelivery(key, nowElapsed)
                return@HookSpec
            }

            val packages = SystemState.resolvePackagesForUid(creatorUid, sourcePackage)
            val targetIsSystem = isSystemPackageCached(sourcePackage) ||
                BuiltinProtect.FREEZE_EXEMPT_PACKAGES.contains(sourcePackage)
            val inBlockThaw = AppUidUtils.containsAnyPolicyTarget(prefs.blockThawSet, packages, creatorUid)
            val inIgnoreNet = AppUidUtils.containsAnyPolicyTarget(prefs.ignoreNetworkWakeSet, packages, creatorUid)
            val isActiveMessage = !inIgnoreNet &&
                AppUidUtils.containsAnyPolicyTarget(prefs.messageAppSet, packages, creatorUid)
            val targetIsExempt = AppUidUtils.containsAnyPolicyTarget(prefs.whiteAppSet, packages, creatorUid) ||
                isActiveMessage ||
                ActiveImeTracker.isProtectedSystemServiceApp(
                    SystemState.systemContext, sourcePackage, prefs, creatorUid,
                ) ||
                SystemState.isActiveLiveWallpaper(creatorUid, sourcePackage)

            // 非消息应用开启「禁止后台解冻」后在冻结期间全天候（含亮屏与充电）延后非闹钟 Alarm，
            // 仅在应用被实际解冻时交还回放；「强制冻结」应用在息屏未充电时同样延后单次 Alarm。
            val inForceFreeze = AppUidUtils.containsAnyPolicyTarget(
                prefs.forceFreezeSet, packages, creatorUid,
            )
            val deferSingleShot = repeatInterval <= 0L && !isKnownSelfRearm &&
                (inBlockThaw || inForceFreeze)

            val shouldDefer = FrozenAlarmPolicy.shouldDeferAlarmDelivery(
                enabled = prefs.deferFrozenPeriodic,
                isScreenOff = isScreenOff,
                isCharging = isCharging,
                isAlarmClock = false,
                targetIsFrozen = true,
                targetIsSystemOrCore = targetIsSystem,
                targetIsExempt = targetIsExempt,
                repeatIntervalMs = repeatInterval,
                isRapidSelfRearm = isKnownSelfRearm,
                deferSingleShot = deferSingleShot,
                alwaysDeferWhenFrozen = inBlockThaw && !isActiveMessage,
            )
            if (!shouldDefer) {
                rearmHistory.recordDelivery(key, nowElapsed)
                return@HookSpec
            }

            recordDeferredAlarm(
                DeferredAlarmEntry(
                    key = key,
                    alarm = alarm,
                    deliveryTracker = tracker,
                    alarmService = service,
                    deferredAtElapsedMs = nowElapsed,
                )
            )
            if (prefs.isLog) {
                logDeferredThrottled(
                    sourcePackage, creatorUid, key.tag, repeatInterval, isKnownSelfRearm,
                    isSingleShot = deferSingleShot,
                )
            }
            param.result = null
        }
    )

    /**
     * S52：`AlarmManagerService#setImplLocked(Alarm)`（捕获服务句柄并识别回调内高频自重排心跳）。
     */
    fun buildS52AlarmSetImplHook(): HookSpec = HookSpec(
        id = "S52_ALARM_SET_IMPL",
        name = "AlarmManagerService#setImplLocked",
        targetClass = CLASS_ALARM_MANAGER_SERVICE,
        methodName = "setImplLocked",
        paramTypes = listOf(CLASS_ALARM),
        mode = HookMode.AFTER,
        successLog = "Alarm 自重排心跳观测钩子注册成功",
        after = { param ->
            if (hotReloading) return@HookSpec
            if (alarmServiceInstance == null && param.thisObject != null) {
                alarmServiceInstance = param.thisObject
            }
            val prefs = PrefReader.systemPrefs
            if (!prefs.deferFrozenPeriodic || !SystemState.isGreezeReady) return@HookSpec
            val alarm = param.args.getOrNull(0) ?: return@HookSpec
            val creatorUid = readIntField(alarm, "creatorUid", -1)
            if (!AppUidUtils.isManagedAppUid(creatorUid, prefs.freezeDualApp)) return@HookSpec
            if (readObjectField(alarm, "alarmClock") != null) return@HookSpec

            val repeatInterval = readLongField(alarm, "repeatInterval", 0L)
            if (repeatInterval > 0L) return@HookSpec

            val sourcePackage = readStringField(alarm, "sourcePackage")
                ?: SystemState.resolvePackagesForUid(creatorUid, null).firstOrNull()
                ?: return@HookSpec
            val key = buildAlarmKey(alarm, creatorUid, sourcePackage)
            val triggerElapsed = readLongField(alarm, "whenElapsed", -1L)
            if (triggerElapsed > 0L) {
                val detected = rearmHistory.recordSet(key, triggerElapsed, SystemClock.elapsedRealtime())
                if (detected && prefs.isLog) {
                    Logger.info("识别自重排心跳 Alarm: $sourcePackage($creatorUid) tag=${key.tag}")
                }
            }
        }
    )

    private fun recordDeferredAlarm(entry: DeferredAlarmEntry) {
        val evicted = ArrayList<DeferredAlarmEntry>(2)
        synchronized(deferredLock) {
            if (!deferredAlarms.containsKey(entry.key)) {
                while (deferredAlarms.size >= FrozenAlarmPolicy.MAX_DEFERRED_ALARMS) {
                    val eldest = deferredAlarms.entries.iterator().next()
                    evicted.add(eldest.value)
                    deferredAlarms.remove(eldest.key)
                }
            }
            deferredAlarms[entry.key] = entry
        }
        if (evicted.isNotEmpty()) {
            // 被容量挤出的表项在目标仍处冻结态时回放等于主动唤醒，只能丢弃；已解冻的则补偿回放一次
            BackgroundMemoryExecutor.post {
                deliverBatch(evicted, "capacity_evict", dropIfFrozen = true)
            }
        }
    }

    private fun replayPendingSynchronously(reason: String) {
        val batch = synchronized(deferredLock) {
            if (deferredAlarms.isEmpty()) return
            val copy = ArrayList(deferredAlarms.values)
            deferredAlarms.clear()
            copy
        }
        deliverBatch(batch, reason)
    }

    private fun replayAllAsync(
        reason: String,
        keepFrozenQueued: Boolean = false,
        keepBlockThawFrozenQueued: Boolean = false,
    ) {
        if (hotReloading) return
        val hasAny = synchronized(deferredLock) { deferredAlarms.isNotEmpty() }
        if (!hasAny) return
        BackgroundMemoryExecutor.post {
            if (hotReloading) return@post
            val prefs = PrefReader.systemPrefs
            val batch = synchronized(deferredLock) {
                if (deferredAlarms.isEmpty()) return@post
                if (!keepFrozenQueued && (!keepBlockThawFrozenQueued || prefs.blockThawSet.isEmpty())) {
                    val copy = ArrayList(deferredAlarms.values)
                    deferredAlarms.clear()
                    return@synchronized copy
                }
                // 亮屏/插电后仍需保持冻结的目标或命中「禁止后台解冻」的冻结目标继续排队，等真正解冻再交还
                val copy = ArrayList<DeferredAlarmEntry>()
                val it = deferredAlarms.entries.iterator()
                while (it.hasNext()) {
                    val entry = it.next()
                    val uid = entry.key.uid
                    val frozen = SystemState.isUidFrozen(uid)
                    if (frozen) {
                        if (keepFrozenQueued) continue
                        if (keepBlockThawFrozenQueued) {
                            val pkgs = SystemState.resolvePackagesForUid(uid, null)
                            if (AppUidUtils.containsAnyPolicyTarget(prefs.blockThawSet, pkgs, uid)) continue
                        }
                    }
                    copy.add(entry.value)
                    it.remove()
                }
                copy
            }
            if (batch.isEmpty()) return@post
            deliverBatch(batch, reason)
        }
    }

    private fun replayForUid(uid: Int) {
        if (hotReloading) return
        val batch = synchronized(deferredLock) {
            val matched = ArrayList<DeferredAlarmEntry>()
            val it = deferredAlarms.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                if (entry.key.uid == uid) {
                    matched.add(entry.value)
                    it.remove()
                }
            }
            matched
        }
        if (batch.isNotEmpty()) {
            deliverBatch(batch, "uid_thaw:$uid")
        }
    }

    private fun deliverBatch(batch: List<DeferredAlarmEntry>, reason: String, dropIfFrozen: Boolean = false) {
        val nowElapsed = SystemClock.elapsedRealtime()
        var replayed = 0
        var requeued = 0
        var dropped = 0
        var droppedFrozen = 0
        for (entry in batch) {
            if (hotReloading) return
            if (dropIfFrozen && SystemState.isUidFrozen(entry.key.uid)) {
                droppedFrozen++
                continue
            }
            if (!isEntryReplayable(entry)) {
                dropped++
                continue
            }
            val service = entry.alarmService ?: alarmServiceInstance ?: resolveOuterAlarmService(entry.deliveryTracker)
            val mLock = service?.let { readObjectField(it, "mLock") }
            try {
                replayingOnThread.set(true)
                val deliverMethod = deliverLockedMethod
                if (mLock != null) {
                    synchronized(mLock) {
                        if (deliverMethod != null) {
                            ModernInvokerCache.invokeOrigin(deliverMethod, entry.deliveryTracker, entry.alarm, nowElapsed)
                        } else {
                            XReflect.callMethod(entry.deliveryTracker, "deliverLocked", entry.alarm, nowElapsed)
                        }
                    }
                } else {
                    if (deliverMethod != null) {
                        ModernInvokerCache.invokeOrigin(deliverMethod, entry.deliveryTracker, entry.alarm, nowElapsed)
                    } else {
                        XReflect.callMethod(entry.deliveryTracker, "deliverLocked", entry.alarm, nowElapsed)
                    }
                }
                replayed++
            } catch (t: Throwable) {
                // 投递抛异常时不能静默丢弃：放回延后表，等下一次解冻或待机退出再补发；重排次数用尽才放弃
                val cause = (t as? InvocationTargetException)?.targetException ?: t
                if (requeueFailedReplay(entry)) {
                    requeued++
                    Logger.debug(
                        "回放延后 Alarm 失败，已重新排队(${entry.key.uid}:${entry.key.tag}): " +
                            "${cause.javaClass.simpleName}(${cause.message})"
                    )
                } else {
                    dropped++
                    Logger.warn(
                        "放弃回放延后 Alarm(${entry.key.uid}:${entry.key.tag}): " +
                            "${cause.javaClass.simpleName}(${cause.message})，重试上限或延后表已满"
                    )
                }
            } finally {
                replayingOnThread.set(false)
            }
        }
        if ((replayed > 0 || requeued > 0 || dropped > 0 || droppedFrozen > 0) && PrefReader.systemPrefs.isLog) {
            Logger.info(
                "已回放 $replayed 条延后 Alarm（原因=$reason，失败重排 $requeued 条，失效跳过 $dropped 条，仍冻结丢弃 $droppedFrozen 条）"
            )
        }
    }

    /**
     * 回放失败的条目重新排队，等待下一次解冻/待机退出时再投递。
     *
     * 同键已有更新的延后项时以新项为准（旧项作废）；重排次数达到 [MAX_REPLAY_ATTEMPTS] 或延后表已满时放弃。
     */
    private fun requeueFailedReplay(entry: DeferredAlarmEntry): Boolean {
        if (entry.replayAttempts >= MAX_REPLAY_ATTEMPTS) return false
        synchronized(deferredLock) {
            if (deferredAlarms.containsKey(entry.key)) return false
            if (deferredAlarms.size >= FrozenAlarmPolicy.MAX_DEFERRED_ALARMS) return false
            deferredAlarms[entry.key] = entry.copy(replayAttempts = entry.replayAttempts + 1)
        }
        return true
    }

    /**
     * 延后期间应用可能已撤销 PendingIntent 或注销监听器，回放前先剔除失效项，避免向已取消的目标投递。
     */
    private fun isEntryReplayable(entry: DeferredAlarmEntry): Boolean {
        val operation = readObjectField(entry.alarm, "operation")
        val listener = readObjectField(entry.alarm, "listener")
        if (operation == null && listener == null) return false
        if (operation != null) {
            val canceled = try {
                (XReflect.callMethod(operation, "isCanceled") as? Boolean) == true
            } catch (_: Throwable) {
                false
            }
            if (canceled) return false
        }
        return true
    }

    private fun resolveOuterAlarmService(tracker: Any): Any? {
        val outer = readObjectField(tracker, "this\$0")
        if (outer != null) {
            alarmServiceInstance = outer
        }
        return outer
    }

    private fun buildAlarmKey(alarm: Any, uid: Int, sourcePackage: String): AlarmKey {
        val tag = readStringField(alarm, "statsTag")
            ?: readStringField(alarm, "listenerTag")
            ?: sourcePackage
        return AlarmKey(uid = uid, tag = tag)
    }

    private fun readObjectField(target: Any, field: String): Any? = try {
        XReflect.getObjectField(target, field)
    } catch (_: Throwable) {
        null
    }

    private fun readStringField(target: Any, field: String): String? =
        readObjectField(target, field) as? String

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
        if (systemPackageCache.size >= MAX_SYSTEM_CACHE_ENTRIES) {
            systemPackageCache.clear()
        }
        systemPackageCache[pkg] = result
        return result
    }

    private fun logDeferredThrottled(
        pkg: String,
        uid: Int,
        tag: String,
        repeatInterval: Long,
        isRapidSelfRearm: Boolean,
        isSingleShot: Boolean = false,
    ) {
        val key = "$pkg#$uid:$tag"
        val now = SystemClock.uptimeMillis()
        val last = deferLogAt[key]
        if (last == null || now - last !in 0..LOG_THROTTLE_MS) {
            if (deferLogAt.size >= MAX_SYSTEM_CACHE_ENTRIES && !deferLogAt.containsKey(key)) {
                deferLogAt.clear()
            }
            deferLogAt[key] = now
            val kind = when {
                repeatInterval > 0L -> "周期(${repeatInterval}ms)"
                isRapidSelfRearm -> "自重排心跳"
                isSingleShot -> "完全冻结单次"
                else -> "普通"
            }
            Logger.info("息屏冻结态延后 $kind Alarm: $pkg($uid) tag=$tag（60 秒内同项不再重复记录）")
        }
    }
}
