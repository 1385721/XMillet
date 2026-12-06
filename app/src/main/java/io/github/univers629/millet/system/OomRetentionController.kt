package io.github.univers629.millet.system

import android.os.SystemClock
import io.github.univers629.millet.core.ActiveImeTracker
import io.github.univers629.millet.core.AppUidUtils
import io.github.univers629.millet.core.BuiltinProtect
import io.github.univers629.millet.core.HookMode
import io.github.univers629.millet.core.HookSpec
import io.github.univers629.millet.core.Logger
import io.github.univers629.millet.core.OomRetentionPolicy
import io.github.univers629.millet.core.PrefReader
import io.github.univers629.millet.core.PrefsSnapshot
import io.github.univers629.millet.core.XReflect
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * 冻结态后台 OOM 优先级留存与 TOP-adj 解冻兜底控制器（S47）。
 *
 * 兼容 Android 13–16（`com.android.server.am.OomAdjuster` + `ProcessRecord.mState`）与
 * Android 17 / HyperOS 4（`com.android.server.am.psc.OomAdjuster` + `ProcessRecord extends ProcessRecordInternal`）。
 *
 * 设计红线：
 * 1. 纯内存、零落盘；仅在目标 UID 已处于官方冻结态且在后台时压低 `mMaxAdj` 并通过 `ProcessList.writeLmkd` 下发；
 * 2. `applyOomAdjLSP` 热路径绝不读 `/proc`、不查 PMS、不触碰 Greeze 锁、不发 LMKD socket 同步写；
 * 3. 解冻、提权前台、进程退出、关闭策略或热重载卸载时立即恢复原始 `mMaxAdj`，并使用弱引用防 `ProcessRecord` 泄漏。
 */
object OomRetentionController {

    private const val CLASS_OOM_ADJUSTER = "com.android.server.am.OomAdjuster"
    private const val CLASS_OOM_ADJUSTER_PSC = "com.android.server.am.psc.OomAdjuster"
    private const val CLASS_PROCESS_LIST = "com.android.server.am.ProcessList"
    private const val LMK_PROCPRIO = 1

    private const val MAX_FROZEN_UID_TRACK = 512
    private const val MAX_ACTIVE_TARGETS = 256
    private const val MAX_FIELD_CACHE = 64
    private const val MAX_TOP_UID_TRACK = 32
    private const val FAST_BG_FREEZE_DELAY_MS = 2_500L
    private const val FAST_BG_FREEZE_REASON = "XMillet force bg"

    private val OOM_TOKEN = Any()
    private val FAST_BG_FREEZE_TOKEN = Any()

    private class MaxAdjHandle(
        targetObj: Any,
        val field: Field,
        val originalMaxAdj: Int,
        val setAdjField: Field?,
    ) {
        val targetRef = WeakReference(targetObj)

        fun apply(adj: Int): Boolean {
            val target = targetRef.get() ?: return false
            return runCatching {
                field.setInt(target, adj)
                true
            }.getOrDefault(false)
        }

        fun restore(): Int? {
            val target = targetRef.get() ?: return null
            try { field.setInt(target, originalMaxAdj) } catch (_: Throwable) {}
            val currentSetAdj = setAdjField?.let { f ->
                runCatching { f.getInt(target) }.getOrNull()
            }
            targetRef.clear()
            return currentSetAdj
        }
    }

    /** 已知当前处于官方冻结态的受管 UID 快速集合（无锁读，供 applyOomAdjLSP 热路径过滤）。 */
    private val knownFrozenUids = ConcurrentHashMap.newKeySet<Int>()

    /** 当前正处于 PROCESS_STATE_TOP 的受管 UID 集合（有界），用于离开前台瞬间为强制冻结应用触发快速回冻。 */
    private val activeTopUids = ConcurrentHashMap.newKeySet<Int>()

    /** uid -> 退后台快速冻结代际号（回到前台立即递增作废旧定时任务）。 */
    private val fastBgFreezeGenerations = ConcurrentHashMap<Int, AtomicInteger>()

    @Volatile
    private var hotReloading: Boolean = false

    /** packed(uid, pid) -> requestedAdj */
    private val activeTargetsByKey = ConcurrentHashMap<Long, Int>()

    /** packed(uid, pid) -> MaxAdjHandle（弱引用宿主对象，避免进程退出后驻留内存） */
    private val activeMaxAdjOverrides = ConcurrentHashMap<Long, MaxAdjHandle>()

    /** packed(uid, pid) -> 最近一次 LMKD 重下发 uptimeMillis */
    private val lastLmkdWriteAt = ConcurrentHashMap<Long, Long>()

    /** uid -> 最近一次 TOP-adj 解冻兜底 uptimeMillis */
    private val lastTopAdjThawAt = ConcurrentHashMap<Int, Long>()

    /** uid -> 窗口内 TOP-adj 解冻时间点（有界，用于抑制与原生冻结互相拉扯） */
    private val topAdjThawTimes = ConcurrentHashMap<Int, MutableList<Long>>()

    private fun topAdjThawHistory(uid: Int, nowMs: Long): MutableList<Long> {
        val times = topAdjThawTimes[uid] ?: return mutableListOf()
        times.removeAll { nowMs >= it && nowMs - it >= OomRetentionPolicy.TOP_ADJ_THAW_WINDOW_MS }
        return times
    }

    private fun recordTopAdjThaw(uid: Int, nowMs: Long, times: MutableList<Long>) {
        if (times.size >= OomRetentionPolicy.TOP_ADJ_THAW_MAX_PER_WINDOW) {
            times.removeAt(0)
        }
        times.add(nowMs)
        if (topAdjThawTimes.size >= MAX_ACTIVE_TARGETS && !topAdjThawTimes.containsKey(uid)) {
            topAdjThawTimes.clear()
        }
        topAdjThawTimes[uid] = times
    }

    private val fieldCache = ConcurrentHashMap<String, Field>()
    private val missingFields = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var processListClass: Class<*>? = null

    @Volatile
    private var writeLmkdMethod: Method? = null

    @Volatile
    private var writeLmkdResolved: Boolean = false

    fun resolveOomAdjusterClassName(classLoader: ClassLoader): String {
        return if (XReflect.findClassIfExists(CLASS_OOM_ADJUSTER_PSC, classLoader) != null) {
            CLASS_OOM_ADJUSTER_PSC
        } else {
            CLASS_OOM_ADJUSTER
        }
    }

    /**
     * S47：OomAdjuster#applyOomAdjLSP（自动适配 Android 13–16 与 Android 17 `psc.OomAdjuster`）。
     */
    fun buildS47OomAdjusterHook(classLoader: ClassLoader): HookSpec {
        processListClass = XReflect.findClassIfExists(CLASS_PROCESS_LIST, classLoader)
        val targetClass = resolveOomAdjusterClassName(classLoader)
        return HookSpec(
            id = "S47_OOM_ADJUSTER",
            name = "OomAdjuster#applyOomAdjLSP",
            targetClass = targetClass,
            methodName = "applyOomAdjLSP",
            paramResolver = { _, clazz ->
                val methods = clazz.declaredMethods.filter { it.name == "applyOomAdjLSP" }
                val chosen = if (clazz.name == CLASS_OOM_ADJUSTER_PSC) {
                    methods.firstOrNull { it.parameterCount == 2 } ?: methods.firstOrNull()
                } else {
                    methods.firstOrNull { it.parameterCount == 6 }
                        ?: methods.firstOrNull { it.parameterCount == 5 }
                        ?: methods.firstOrNull { it.parameterCount == 4 }
                        ?: methods.maxByOrNull { it.parameterCount }
                }
                chosen?.parameterTypes?.toList()
            },
            mode = HookMode.BEFORE_AND_AFTER,
            before = { param ->
                if (activeTargetsByKey.isEmpty()) return@HookSpec
                val proc = param.args.getOrNull(0) ?: return@HookSpec
                reapplyMaxAdjBeforeHot(proc)
            },
            after = { param ->
                val proc = param.args.getOrNull(0) ?: return@HookSpec
                handleApplyOomAdjAfterHot(proc)
            },
        )
    }

    /**
     * 官方冻结回调入口（S6 / S7 / S23）：登记冻结态 UID，并对配置了 OOM 留存的目标异步应用护命优先级。
     */
    fun onUidsFrozen(uids: Collection<Int>) {
        if (!SystemState.isGreezeReady || uids.isEmpty()) return
        val prefs = PrefReader.systemPrefs
        val hasOomTargets = prefs.oomProtectMap.isNotEmpty()
        var pendingApply: ArrayList<Int>? = null
        for (uid in uids) {
            if (!AppUidUtils.isManagedAppUid(uid)) continue
            if (knownFrozenUids.size >= MAX_FROZEN_UID_TRACK) {
                knownFrozenUids.clear()
            }
            knownFrozenUids.add(uid)
            if (!hasOomTargets) continue
            val pkgs = SystemState.getPackagesForUid(uid)
            if (pkgs.isEmpty() || OomRetentionPolicy.resolveTargetAdj(prefs.oomProtectMap, pkgs, uid) != null) {
                val list = pendingApply ?: ArrayList<Int>(4).also { pendingApply = it }
                if (uid !in list) list.add(uid)
            }
        }
        val toApply = pendingApply ?: return
        BackgroundMemoryExecutor.post(OOM_TOKEN) {
            for (uid in toApply) {
                applyForFrozenUid(uid, PrefReader.systemPrefs)
            }
        }
    }

    /**
     * 官方解冻回调入口（S20 / S21 / S22）：立即移除冻结标记并恢复该 UID 全部进程的原始 `mMaxAdj`。
     */
    fun onUidsThawed(uids: Collection<Int>) {
        if (uids.isEmpty()) return
        for (uid in uids) {
            if (uid <= 0) continue
            knownFrozenUids.remove(uid)
            restoreOverridesForUid(uid, writeBackLmkd = false)
        }
    }

    fun onUidThawed(uid: Int) {
        if (uid <= 0) return
        knownFrozenUids.remove(uid)
        restoreOverridesForUid(uid, writeBackLmkd = false)
    }

    /**
     * 全量解冻回调入口（S27 thawAll）：清空冻结追踪并恢复全部活跃 OOM 覆写。
     */
    fun onAllThawed() {
        knownFrozenUids.clear()
        restoreAllOverrides(writeBackLmkd = false)
    }

    /**
     * 进程退出回调入口（S15 removeProcessNameLocked）：清理该进程的全部 OOM 覆写槽位，防止 PID 复用串号。
     */
    fun onProcessRemoved(uid: Int, pid: Int) {
        if (uid <= 0) return
        if (pid > 0) {
            val key = packKey(uid, pid)
            activeTargetsByKey.remove(key)
            lastLmkdWriteAt.remove(key)
            activeMaxAdjOverrides.remove(key)?.restore()
        } else {
            restoreOverridesForUid(uid, writeBackLmkd = false)
        }
    }

    /**
     * 热重载完成后补同步当前已处于官方冻结态的 UID（重建 `knownFrozenUids` 并补下发 OOM 留存）。
     */
    fun onHotReloaded(prefs: PrefsSnapshot) {
        if (!SystemState.isGreezeReady) return
        onConfigReloaded(prefs)
    }

    /**
     * 配置变更热同步（`OOM_PROTECT_SET` / `WHITE_APP_SET` / `*`）：
     * - 被关闭或加入白名单的冻结 UID 立即恢复原生 `mMaxAdj` 并回写当前 `mSetAdj` 至 LMKD；
     * - 已处于冻结态的新增/改档 UID 立即生效新的留存档位。
     */
    fun onConfigReloaded(prefs: PrefsSnapshot) {
        if (!SystemState.isGreezeReady) return
        BackgroundMemoryExecutor.post(OOM_TOKEN) {
            // 1. 撤销不再符合条件的活跃覆写
            val activeKeys = activeTargetsByKey.keys.toList()
            val checkedUids = HashSet<Int>()
            for (key in activeKeys) {
                val uid = unpackUid(key)
                if (!checkedUids.add(uid)) continue
                val pkgs = SystemState.getPackagesForUidBlocking(uid)
                val requestedAdj = OomRetentionPolicy.resolveTargetAdj(prefs.oomProtectMap, pkgs, uid)
                val stillEligible = OomRetentionPolicy.isEligible(
                    isSystemApp = SystemState.isSystemAppUid(uid),
                    isFrozen = SystemState.isUidFrozen(uid),
                    isWhiteListed = AppUidUtils.containsAnyPolicyTarget(prefs.whiteAppSet, pkgs, uid),
                    isBuiltinProtected = pkgs.any { it in BuiltinProtect.FREEZE_EXEMPT_PACKAGES },
                    isForeground = pkgs.any { SystemState.isPackageCurrentlyForeground(it) },
                    requestedAdj = requestedAdj,
                )
                if (!stillEligible) {
                    restoreOverridesForUid(uid, writeBackLmkd = true)
                }
            }

            // 2. 为当前已处于冻结态且配置了 OOM 留存的 UID 补齐或更新档位
            if (prefs.oomProtectMap.isEmpty()) return@post
            val frozenUids = SystemState.getFrozenUidsArray()
            for (uid in frozenUids) {
                if (!AppUidUtils.isManagedAppUid(uid)) continue
                knownFrozenUids.add(uid)
                applyForFrozenUid(uid, prefs)
            }
        }
    }

    /**
     * 热重载卸载前恢复全部活跃 `mMaxAdj` 覆写并清空所有缓存与字段引用。
     */
    fun onHotReloading() {
        hotReloading = true
        try { BackgroundMemoryExecutor.removeCallbacksAndMessages(FAST_BG_FREEZE_TOKEN) } catch (_: Throwable) {}
        restoreAllOverrides(writeBackLmkd = false)
        knownFrozenUids.clear()
        activeTopUids.clear()
        fastBgFreezeGenerations.clear()
        lastLmkdWriteAt.clear()
        lastTopAdjThawAt.clear()
        topAdjThawTimes.clear()
        fieldCache.clear()
        missingFields.clear()
        processListClass = null
        writeLmkdMethod = null
        writeLmkdResolved = false
    }

    // ==================== 热路径（applyOomAdjLSP） ====================

    private fun reapplyMaxAdjBeforeHot(proc: Any) {
        val uid = readUidFast(proc)
        if (uid < 10000) return
        val pid = readPidFast(proc)
        if (pid <= 0) return
        val key = packKey(uid, pid)
        val requestedAdj = activeTargetsByKey[key] ?: return
        if (uid !in knownFrozenUids) {
            restoreAndRemove(key, writeBackLmkd = false)
            return
        }
        activeMaxAdjOverrides[key]?.apply(requestedAdj)
    }

    private fun handleApplyOomAdjAfterHot(proc: Any) {
        if (hotReloading) return
        val uid = readUidFast(proc)
        if (uid < 10000) return
        val curAdj = readCurAdjFast(proc)

        // 1. 前台进出观测：
        //    - 真实进入顶层前台（curAdj == 0 且 curProcState == PROCESS_STATE_TOP）：登记 TOP 状态、取消待执行快冻，
        //      若仍滞留冻结态则触发 TOP-adj 解冻兜底；
        //    - 离开顶层前台：对命中「强制冻结」的应用投递单次 2.5 秒延迟官方冻结（原生 checkAudioGps=true 保护通话与音频）。
        if (curAdj == OomRetentionPolicy.ADJ_FOREGROUND) {
            val curProcState = readCurProcStateFast(proc)
            if (curProcState == OomRetentionPolicy.PROC_STATE_TOP) {
                if (activeTopUids.size >= MAX_TOP_UID_TRACK && uid !in activeTopUids) {
                    activeTopUids.clear()
                }
                activeTopUids.add(uid)
                bumpFastBgGeneration(uid)
                if (uid in knownFrozenUids && !ForegroundState.isScreenOff) {
                    restoreOverridesForUid(uid, writeBackLmkd = false)
                    scheduleTopAdjThaw(uid, curProcState)
                    return
                }
            }
        } else if (curAdj > OomRetentionPolicy.ADJ_FOREGROUND && activeTopUids.remove(uid)) {
            maybeScheduleFastBgFreeze(uid)
        }

        if (activeTargetsByKey.isEmpty()) return
        val pid = readPidFast(proc)
        if (pid <= 0) return
        val key = packKey(uid, pid)
        val requestedAdj = activeTargetsByKey[key] ?: return
        if (uid !in knownFrozenUids || curAdj == OomRetentionPolicy.ADJ_FOREGROUND) {
            restoreAndRemove(key, writeBackLmkd = false)
            return
        }
        if (curAdj > requestedAdj) {
            val now = SystemClock.uptimeMillis()
            val prev = lastLmkdWriteAt[key]
            if (prev != null && now >= prev && now - prev < OomRetentionPolicy.LMKD_REAPPLY_MIN_INTERVAL_MS) {
                return
            }
            if (lastLmkdWriteAt.size >= MAX_ACTIVE_TARGETS && !lastLmkdWriteAt.containsKey(key)) {
                lastLmkdWriteAt.clear()
            }
            lastLmkdWriteAt[key] = now
            activeMaxAdjOverrides[key]?.apply(requestedAdj)
            BackgroundMemoryExecutor.post(OOM_TOKEN) {
                if (activeTargetsByKey[key] == requestedAdj &&
                    uid in knownFrozenUids &&
                    SystemState.isUidFrozen(uid) &&
                    isPidOwnedByUid(pid, uid)
                ) {
                    writeLmkd(pid, uid, requestedAdj)
                }
            }
        }
    }

    private fun scheduleTopAdjThaw(uid: Int, curProcState: Int) {
        val now = SystemClock.uptimeMillis()
        val last = lastTopAdjThawAt[uid]
        val recent = topAdjThawHistory(uid, now)
        if (!OomRetentionPolicy.shouldTriggerTopAdjThaw(
                isScreenOn = !ForegroundState.isScreenOff,
                isUidFrozen = true,
                curAdj = OomRetentionPolicy.ADJ_FOREGROUND,
                curProcState = curProcState,
                nowMs = now,
                lastThawMs = last,
                thawsInWindow = recent.size,
            )
        ) {
            return
        }
        recordTopAdjThaw(uid, now, recent)
        if (lastTopAdjThawAt.size >= MAX_ACTIVE_TARGETS && !lastTopAdjThawAt.containsKey(uid)) {
            lastTopAdjThawAt.clear()
        }
        lastTopAdjThawAt[uid] = now
        BackgroundMemoryExecutor.post(OOM_TOKEN) {
            if (ForegroundState.isScreenOff || !SystemState.isGreezeReady) return@post
            // 系统应用由 Greeze 原生策略全权管理，避免与 Launch Mode / repeat 冻结器对抗
            if (SystemState.isSystemAppUid(uid)) return@post
            // 快照明确判定不可见（瞬时提权已回落）且 Greeze 实时前台也不命中时不再误解冻
            if (ForegroundState.isUidVisible(uid) == false && !SystemState.isUidGreezeForegroundForThaw(uid)) {
                return@post
            }
            if (!SystemState.isUidFrozen(uid)) {
                knownFrozenUids.remove(uid)
                return@post
            }
            val service = SystemState.greezeService ?: return@post
            val thawed = FreezeStatsRecorder.withModuleBatch(listOf(uid)) { accepted ->
                runCatching {
                    val ok = XReflect.callMethod(service, "thawUid", uid, 1000, "XMillet top adj") == true
                    if (ok) accepted.add(uid)
                    ok
                }.getOrDefault(false)
            }
            if (thawed) {
                knownFrozenUids.remove(uid)
                if (PrefReader.systemPrefs.isLog) {
                    Logger.alwaysInfo("TOP-adj 解冻兜底已解冻前台滞留冻结 UID=$uid")
                }
            }
        }
    }

    private fun bumpFastBgGeneration(uid: Int): Int {
        if (fastBgFreezeGenerations.size >= MAX_TOP_UID_TRACK * 2 && !fastBgFreezeGenerations.containsKey(uid)) {
            fastBgFreezeGenerations.clear()
        }
        return fastBgFreezeGenerations.computeIfAbsent(uid) { AtomicInteger(0) }.incrementAndGet()
    }

    private fun maybeScheduleFastBgFreeze(uid: Int) {
        if (hotReloading || !SystemState.isGreezeReady) return
        val prefs = PrefReader.systemPrefs
        if (prefs.forceFreezeSet.isEmpty()) return
        if (!AppUidUtils.isManagedAppUid(uid, prefs.freezeDualApp)) return
        val cachedPkgs = SystemState.getPackagesForUid(uid)
        if (cachedPkgs.isNotEmpty()) {
            if (AppUidUtils.containsAnyPolicyTarget(prefs.whiteAppSet, cachedPkgs, uid)) return
            if (!AppUidUtils.containsAnyPolicyTarget(prefs.forceFreezeSet, cachedPkgs, uid)) return
        }
        val capturedGen = bumpFastBgGeneration(uid)
        BackgroundMemoryExecutor.postDelayed(FAST_BG_FREEZE_TOKEN, FAST_BG_FREEZE_DELAY_MS) {
            executeFastBgFreeze(uid, capturedGen)
        }
    }

    private fun executeFastBgFreeze(uid: Int, capturedGen: Int) {
        if (hotReloading || !SystemState.isGreezeReady) return
        if ((fastBgFreezeGenerations[uid]?.get() ?: 0) != capturedGen) return
        if (uid in activeTopUids) return
        val prefs = PrefReader.systemPrefs
        if (!AppUidUtils.isManagedAppUid(uid, prefs.freezeDualApp)) return
        val pkgs = SystemState.getPackagesForUidBlocking(uid)
        if (pkgs.isEmpty()) return
        if (!AppUidUtils.containsAnyPolicyTarget(prefs.forceFreezeSet, pkgs, uid)) return
        if (AppUidUtils.containsAnyPolicyTarget(prefs.whiteAppSet, pkgs, uid)) return
        if (SystemState.isSystemAppUid(uid)) return
        if (SystemState.isUidFrozen(uid)) return
        if (SystemState.isUidGreezeForegroundForThaw(uid)) return
        if (ForegroundState.isUidVisible(uid) == true) return
        if (pkgs.any { SystemState.isPackageCurrentlyForeground(it) }) return
        if (pkgs.any { it in BuiltinProtect.FREEZE_EXEMPT_PACKAGES }) return
        val ctx = SystemState.systemContext
        if (pkgs.any { ActiveImeTracker.isProtectedSystemServiceApp(ctx, it, prefs, uid) }) return
        if (pkgs.any { SystemState.isActiveLiveWallpaper(uid, it) }) return
        if (AutofillCredentialShield.isUidInActiveSession(uid, pkgs)) return

        val frozen = ForceFreezeBridge.freezeSingleUid(uid, FAST_BG_FREEZE_REASON)
        if (frozen && prefs.isLog) {
            Logger.info("离开前台快速强制冻结: ${pkgs.first()}($uid)")
        }
    }

    // ==================== 后台线程应用与恢复 ====================

    private fun applyForFrozenUid(uid: Int, prefs: PrefsSnapshot) {
        if (!SystemState.isGreezeReady || !AppUidUtils.isManagedAppUid(uid)) return
        val pkgs = SystemState.getPackagesForUidBlocking(uid)
        if (pkgs.isEmpty()) return
        val requestedAdj = OomRetentionPolicy.resolveTargetAdj(prefs.oomProtectMap, pkgs, uid)
        val eligible = OomRetentionPolicy.isEligible(
            isSystemApp = SystemState.isSystemAppUid(uid),
            isFrozen = SystemState.isUidFrozen(uid),
            isWhiteListed = AppUidUtils.containsAnyPolicyTarget(prefs.whiteAppSet, pkgs, uid),
            isBuiltinProtected = pkgs.any { it in BuiltinProtect.FREEZE_EXEMPT_PACKAGES },
            isForeground = pkgs.any { SystemState.isPackageCurrentlyForeground(it) },
            requestedAdj = requestedAdj,
        )
        if (!eligible || requestedAdj == null) {
            restoreOverridesForUid(uid, writeBackLmkd = false)
            return
        }
        val cachedProcs = SystemState.getCachedProcessesForUid(uid)
        if (cachedProcs.isEmpty()) return
        var appliedCount = 0
        for (procState in cachedProcs) {
            if (procState.isSystemApp || procState.isIsolated) continue
            val record = procState.processRecord
            val pid = readPidFast(record)
            if (pid <= 0 || !isPidOwnedByUid(pid, procState.runningUid)) continue
            val key = packKey(procState.runningUid, pid)
            if (activeTargetsByKey.size >= MAX_ACTIVE_TARGETS && !activeTargetsByKey.containsKey(key)) {
                evictDeadEntries()
                if (activeTargetsByKey.size >= MAX_ACTIVE_TARGETS) continue
            }
            val handle = activeMaxAdjOverrides[key] ?: resolveMaxAdjHandle(record)?.also { created ->
                activeMaxAdjOverrides.putIfAbsent(key, created)
            }
            handle?.apply(requestedAdj)
            activeTargetsByKey[key] = requestedAdj
            if (writeLmkd(pid, procState.runningUid, requestedAdj)) {
                lastLmkdWriteAt[key] = SystemClock.uptimeMillis()
                appliedCount++
            }
        }
        if (appliedCount > 0 && prefs.isLog) {
            Logger.info("冻结态 OOM 留存生效: ${pkgs.first()} uid=$uid adj=$requestedAdj (进程=$appliedCount)")
        }
    }

    private fun restoreOverridesForUid(uid: Int, writeBackLmkd: Boolean) {
        if (activeTargetsByKey.isEmpty() && activeMaxAdjOverrides.isEmpty()) return
        val matchingKeys = ArrayList<Long>()
        for (key in activeTargetsByKey.keys) {
            if (unpackUid(key) == uid) matchingKeys.add(key)
        }
        for (key in activeMaxAdjOverrides.keys) {
            if (unpackUid(key) == uid && key !in matchingKeys) matchingKeys.add(key)
        }
        for (key in matchingKeys) {
            restoreAndRemove(key, writeBackLmkd)
        }
    }

    private fun restoreAllOverrides(writeBackLmkd: Boolean) {
        val keys = HashSet<Long>(activeTargetsByKey.keys)
        keys.addAll(activeMaxAdjOverrides.keys)
        for (key in keys) {
            restoreAndRemove(key, writeBackLmkd)
        }
    }

    private fun restoreAndRemove(key: Long, writeBackLmkd: Boolean) {
        activeTargetsByKey.remove(key)
        lastLmkdWriteAt.remove(key)
        val restoredSetAdj = activeMaxAdjOverrides.remove(key)?.restore()
        if (writeBackLmkd && restoredSetAdj != null && restoredSetAdj in OomRetentionPolicy.ADJ_MIN..OomRetentionPolicy.ADJ_MAX) {
            val uid = unpackUid(key)
            val pid = unpackPid(key)
            if (pid > 0 && isPidOwnedByUid(pid, uid)) {
                writeLmkd(pid, uid, restoredSetAdj)
            }
        }
    }

    private fun evictDeadEntries() {
        val it = activeMaxAdjOverrides.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            if (entry.value.targetRef.get() == null) {
                it.remove()
                activeTargetsByKey.remove(entry.key)
                lastLmkdWriteAt.remove(entry.key)
            }
        }
    }

    // ==================== 跨 ROM 反射与 LMKD 通信 ====================

    private fun resolveMaxAdjHandle(processRecord: Any): MaxAdjHandle? {
        // Android 17 (HyperOS 4): ProcessRecord extends ProcessRecordInternal, mMaxAdj 直接在父类上
        val directMax = findFieldCached(processRecord.javaClass, "mMaxAdj")
            ?: findFieldCached(processRecord.javaClass, "maxAdj")
        if (directMax != null && directMax.type == Int::class.javaPrimitiveType) {
            val original = runCatching { directMax.getInt(processRecord) }.getOrNull() ?: return null
            val setAdj = findFieldCached(processRecord.javaClass, "mSetAdj")
            return MaxAdjHandle(processRecord, directMax, original, setAdj)
        }
        // Android 13–16: ProcessRecord.mState (ProcessStateRecord) 持有 mMaxAdj / mSetAdj
        val stateObj = readObjectFast(processRecord, "mState") ?: readObjectFast(processRecord, "state") ?: return null
        val nestedMax = findFieldCached(stateObj.javaClass, "mMaxAdj")
            ?: findFieldCached(stateObj.javaClass, "maxAdj")
            ?: return null
        if (nestedMax.type != Int::class.javaPrimitiveType) return null
        val original = runCatching { nestedMax.getInt(stateObj) }.getOrNull() ?: return null
        val setAdj = findFieldCached(stateObj.javaClass, "mSetAdj")
        return MaxAdjHandle(stateObj, nestedMax, original, setAdj)
    }

    private fun readUidFast(proc: Any): Int {
        val field = findFieldCached(proc.javaClass, "uid") ?: return -1
        return runCatching { field.getInt(proc) }.getOrDefault(-1)
    }

    private fun readPidFast(proc: Any): Int {
        val field = findFieldCached(proc.javaClass, "mPid")
            ?: findFieldCached(proc.javaClass, "pid")
            ?: return -1
        return runCatching { field.getInt(proc) }.getOrDefault(-1)
    }

    private fun readCurAdjFast(proc: Any): Int {
        // Android 17: ProcessRecordInternal.mCurAdj 直接位于继承链上
        val direct = findFieldCached(proc.javaClass, "mCurAdj")
        if (direct != null && direct.type == Int::class.javaPrimitiveType) {
            return runCatching { direct.getInt(proc) }.getOrDefault(-1)
        }
        // Android 13–16: ProcessRecord.mState.mCurAdj
        val state = readObjectFast(proc, "mState") ?: readObjectFast(proc, "state") ?: return -1
        val nested = findFieldCached(state.javaClass, "mCurAdj") ?: return -1
        return runCatching { nested.getInt(state) }.getOrDefault(-1)
    }

    private fun readCurProcStateFast(proc: Any): Int {
        // Android 17: ProcessRecordInternal.mCurProcState 直接位于继承链上
        val direct = findFieldCached(proc.javaClass, "mCurProcState")
        if (direct != null && direct.type == Int::class.javaPrimitiveType) {
            return runCatching { direct.getInt(proc) }.getOrDefault(-1)
        }
        // Android 13–16: ProcessRecord.mState.mCurProcState
        val state = readObjectFast(proc, "mState") ?: readObjectFast(proc, "state") ?: return -1
        val nested = findFieldCached(state.javaClass, "mCurProcState") ?: return -1
        return runCatching { nested.getInt(state) }.getOrDefault(-1)
    }

    private fun readObjectFast(instance: Any, fieldName: String): Any? {
        val field = findFieldCached(instance.javaClass, fieldName) ?: return null
        return runCatching { field.get(instance) }.getOrNull()
    }

    private fun findFieldCached(clazz: Class<*>, fieldName: String): Field? {
        val key = "${clazz.name}:$fieldName"
        fieldCache[key]?.let { return it }
        if (key in missingFields) return null
        var cur: Class<*>? = clazz
        while (cur != null && cur != Any::class.java) {
            val found = runCatching {
                cur.getDeclaredField(fieldName).apply { isAccessible = true }
            }.getOrNull()
            if (found != null) {
                if (fieldCache.size >= MAX_FIELD_CACHE) fieldCache.clear()
                fieldCache[key] = found
                return found
            }
            cur = cur.superclass
        }
        if (missingFields.size >= MAX_FIELD_CACHE) missingFields.clear()
        missingFields.add(key)
        return null
    }

    private fun writeLmkd(pid: Int, uid: Int, adj: Int): Boolean {
        val method = resolveWriteLmkdMethod() ?: return false
        if (pid <= 0 || uid <= 0 || adj !in OomRetentionPolicy.ADJ_MIN..OomRetentionPolicy.ADJ_MAX) return false
        val buf = ByteBuffer.allocate(16)
        buf.putInt(LMK_PROCPRIO)
        buf.putInt(pid)
        buf.putInt(uid)
        buf.putInt(adj)
        return runCatching {
            val res = method.invoke(null, buf, null)
            res !is Boolean || res
        }.getOrDefault(false)
    }

    private fun resolveWriteLmkdMethod(): Method? {
        if (writeLmkdResolved) return writeLmkdMethod
        synchronized(this) {
            if (writeLmkdResolved) return writeLmkdMethod
            val clazz = processListClass
                ?: SystemState.amsInstance?.javaClass?.classLoader?.let {
                    XReflect.findClassIfExists(CLASS_PROCESS_LIST, it)
                }
            if (clazz != null) {
                processListClass = clazz
                writeLmkdMethod = clazz.declaredMethods.firstOrNull { m ->
                    m.name == "writeLmkd" &&
                        m.parameterCount == 2 &&
                        ByteBuffer::class.java.isAssignableFrom(m.parameterTypes[0]) &&
                        ByteBuffer::class.java.isAssignableFrom(m.parameterTypes[1])
                }?.apply { isAccessible = true }
            }
            writeLmkdResolved = true
            return writeLmkdMethod
        }
    }

    internal fun isPidOwnedByUid(pid: Int, expectedUid: Int): Boolean {
        if (pid <= 0 || expectedUid <= 0) return false
        return SystemState.readUidFromProcStatus(pid) == expectedUid
    }

    private fun packKey(uid: Int, pid: Int): Long =
        (uid.toLong() shl 32) or (pid.toLong() and 0xFFFF_FFFFL)

    private fun unpackUid(key: Long): Int = (key ushr 32).toInt()

    private fun unpackPid(key: Long): Int = (key and 0xFFFF_FFFFL).toInt()
}
