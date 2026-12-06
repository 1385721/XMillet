package io.github.univers629.millet.system

import android.os.Binder
import io.github.univers629.millet.core.AppUidUtils
import io.github.univers629.millet.core.Logger
import io.github.univers629.millet.core.ModernInvokerCache
import io.github.univers629.millet.core.PrefReader
import io.github.univers629.millet.core.PrefsSnapshot
import io.github.univers629.millet.core.XReflect
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap

/**
 * 把「消息应用」名单里的 UID 注册进 Greeze 原生关注表，冻结后仍保留内核网络唤醒与长连接。
 *
 * - HyperOS 2/3/4（A15–A17）为 `GreezeManagerServiceNative.nAddConcernedUid(int)`（`public static native`）；
 * - MIUI 14 / HyperOS 1–2（A13–A14）为 `GreezeManagerService.nAddConcernedUid(int)`（`private static native`）；
 * - 统一通过 `declaredMethods` 探测并经由 API 102 `ModernInvokerCache.invokeOrigin` 调用；
 * - 撤销走 `clearMonitorNet(int)`；只做差分增删，记录常驻内存且无轮询；
 * - 仅同步活跃消息应用（排除已被 `ignoreNetworkWakeSet` 压制的条目，且主/双开隔离）；
 * - 内核 `millet_pkg` 的 `uid_rec[256]` 为一次性消费（命中一次即 `cas` 摘除），因此在每次冻结成功后
 *   经 [onUidsFrozen] 重新下发 `nAddConcernedUid(uid)`，确保 `XMillet` 主动冻结及任意链路冻结后都能收包唤醒；
 * - 热重载时先撤销旧一代注册的 UID 再清本地记录，避免原生侧残留旧名单。
 */
object MessageAppNetworkWake {

    private const val CLASS_GREEZE_NATIVE = "com.miui.server.greeze.GreezeManagerServiceNative"
    private const val METHOD_ADD = "nAddConcernedUid"
    private const val METHOD_CLEAR = "clearMonitorNet"
    private const val MAX_TRACKED_UIDS = 256
    private const val ERROR_LOG_THROTTLE_MS = 60_000L
    internal const val REARM_COOLDOWN_MS = 300L
    private val REARM_TOKEN = Any()

    private data class ResolvedMethod(
        val method: Method,
        val isStatic: Boolean,
    )

    private data class ActiveUidCache(
        val messageAppSet: Set<String>,
        val ignoreNetworkWakeSet: Set<String>,
        val freezeDualApp: Boolean,
        val uids: Set<Int>,
    ) {
        fun matches(prefs: PrefsSnapshot): Boolean =
            freezeDualApp == prefs.freezeDualApp &&
                messageAppSet == prefs.messageAppSet &&
                ignoreNetworkWakeSet == prefs.ignoreNetworkWakeSet
    }

    @Volatile
    private var activeUidCache: ActiveUidCache? = null

    @Volatile
    private var resolvedAdd: ResolvedMethod? = null

    @Volatile
    private var addProbed: Boolean = false

    @Volatile
    private var resolvedClear: ResolvedMethod? = null

    @Volatile
    private var clearProbed: Boolean = false

    @Volatile
    private var hotReloading: Boolean = false

    @Volatile
    private var lastErrorLogAt: Long = 0L

    private val concernedUids = ConcurrentHashMap<Int, Boolean>()
    private val lastRearmAt = ConcurrentHashMap<Int, Long>()

    fun syncAsync() {
        if (hotReloading) return
        BackgroundMemoryExecutor.post { syncNow() }
    }

    /**
     * 冻结成功后重装内核网络唤醒关注表。
     *
     * 内核 `millet_pkg` 的 `uid_rec[256]` 在命中首个入站 TCP 包后即被一次性摘除，
     * 且 `ForceFreezeBridge` 直接调用 `freezeUids` 会绕过 `ActionExecute#setPkgData`。
     * 在冻结完成后对命中的活跃消息应用 UID 重新调用 `nAddConcernedUid(uid)`（带 300ms 短窗口去重），
     * 避免同一次冻结经 `S18 -> S6 -> ForceFreezeBridge` 重复下发，同时保证每次重新冻结后恢复收包唤醒。
     */
    fun onUidsFrozen(uids: Collection<Int>) {
        if (hotReloading || uids.isEmpty() || !SystemState.isGreezeReady) return
        val prefs = PrefReader.systemPrefs
        if (prefs.messageAppSet.isEmpty()) return
        val activeUids = getCachedActiveMessageAppUids(prefs)
        if (activeUids.isEmpty()) return
        val now = android.os.SystemClock.uptimeMillis()
        val targets = selectRearmCandidates(uids, activeUids, now, lastRearmAt)
        if (targets.isEmpty()) return
        BackgroundMemoryExecutor.post(REARM_TOKEN) {
            rearmNow(targets)
        }
    }

    private fun rearmNow(targets: List<Int>) {
        if (hotReloading || targets.isEmpty()) return
        val greeze = SystemState.greezeService ?: return
        if (!SystemState.isGreezeReady) return
        val addTarget = resolveAddMethod(greeze) ?: return
        val prefs = PrefReader.systemPrefs
        val activeUids = getCachedActiveMessageAppUids(prefs)
        if (activeUids.isEmpty()) return

        var rearmed = 0
        for (uid in targets) {
            if (uid !in activeUids) continue
            if (callAdd(addTarget, greeze, uid)) {
                concernedUids[uid] = true
                rearmed += 1
            }
        }
        if (prefs.isLog && rearmed > 0) {
            Logger.info("冻结后重装消息应用网络唤醒关注 UID: 数量=$rearmed, uids=$targets")
        }
    }

    internal fun selectRearmCandidates(
        uids: Collection<Int>,
        activeUids: Set<Int>,
        nowMs: Long,
        lastRearmMap: MutableMap<Int, Long>,
        cooldownMs: Long = REARM_COOLDOWN_MS,
        maxEntries: Int = MAX_TRACKED_UIDS,
    ): List<Int> {
        if (uids.isEmpty() || activeUids.isEmpty()) return emptyList()
        var result: ArrayList<Int>? = null
        for (uid in uids) {
            if (uid !in activeUids) continue
            val prev = lastRearmMap[uid]
            if (prev != null && nowMs - prev in 0 until cooldownMs) continue
            if (lastRearmMap.size >= maxEntries && !lastRearmMap.containsKey(uid)) {
                val it = lastRearmMap.entries.iterator()
                while (it.hasNext()) {
                    val entry = it.next()
                    if (nowMs - entry.value !in 0 until cooldownMs) {
                        it.remove()
                    }
                }
                if (lastRearmMap.size >= maxEntries) {
                    lastRearmMap.clear()
                }
            }
            lastRearmMap[uid] = nowMs
            val list = result ?: ArrayList<Int>(4).also { result = it }
            list.add(uid)
        }
        return result ?: emptyList()
    }

    /**
     * 差分同步：把活跃消息应用各 UID 加入关注表，把已移出名单或被压制的 UID 撤销。
     */
    fun syncNow() {
        if (hotReloading) return
        val prefs = PrefReader.systemPrefs
        val desired = resolveActiveMessageAppUids(prefs)
            .take(MAX_TRACKED_UIDS)
            .toHashSet()
        activeUidCache = ActiveUidCache(
            messageAppSet = prefs.messageAppSet,
            ignoreNetworkWakeSet = prefs.ignoreNetworkWakeSet,
            freezeDualApp = prefs.freezeDualApp,
            uids = desired,
        )
        val greeze = SystemState.greezeService ?: return
        if (!SystemState.isGreezeReady) return
        val addTarget = resolveAddMethod(greeze) ?: return

        var added = 0
        for (uid in desired) {
            if (concernedUids.containsKey(uid)) continue
            if (callAdd(addTarget, greeze, uid)) {
                concernedUids[uid] = true
                added += 1
            }
        }

        var removed = 0
        for (uid in concernedUids.keys.toList()) {
            if (uid in desired) continue
            callClear(greeze, uid)
            concernedUids.remove(uid)
            lastRearmAt.remove(uid)
            removed += 1
        }

        if (prefs.isLog && (added > 0 || removed > 0)) {
            Logger.info("消息应用网络唤醒关注表更新: 新增=$added, 撤销=$removed, 当前=${concernedUids.size}")
        }
    }

    fun onHotReloading() {
        hotReloading = true
        try {
            BackgroundMemoryExecutor.removeCallbacksAndMessages(REARM_TOKEN)
        } catch (_: Throwable) {
        }
        // 旧一代注册进原生 uid_rec 关注表的 UID 必须主动撤销，否则热重载后原生侧仍保留旧名单
        val greeze = SystemState.greezeService
        var revoked = 0
        if (greeze != null && SystemState.isGreezeReady && concernedUids.isNotEmpty()) {
            for (uid in concernedUids.keys.toList()) {
                try {
                    callClear(greeze, uid)
                    revoked += 1
                } catch (_: Throwable) {
                }
            }
        }
        if (revoked > 0 && runCatching { PrefReader.systemPrefs.isLog }.getOrDefault(false)) {
            Logger.info("热重载撤销网络唤醒关注 UID=$revoked")
        }
        concernedUids.clear()
        lastRearmAt.clear()
        activeUidCache = null
        resolvedAdd = null
        addProbed = false
        resolvedClear = null
        clearProbed = false
        lastErrorLogAt = 0L
    }

    /**
     * 供 `ConnectivityService` 热路径（`S55`）无锁读取活跃消息应用 UID 集合，避免每次冻结/解冻同步查 PMS。
     */
    fun getCachedActiveMessageAppUids(prefs: PrefsSnapshot): Set<Int> {
        if (prefs.messageAppSet.isEmpty()) return emptySet()
        activeUidCache?.takeIf { it.matches(prefs) }?.let { return it.uids }
        val resolved = resolveActiveMessageAppUids(prefs).take(MAX_TRACKED_UIDS).toHashSet()
        activeUidCache = ActiveUidCache(
            messageAppSet = prefs.messageAppSet,
            ignoreNetworkWakeSet = prefs.ignoreNetworkWakeSet,
            freezeDualApp = prefs.freezeDualApp,
            uids = resolved,
        )
        return resolved
    }

    /**
     * 解析当前活跃消息应用（未被 `ignoreNetworkWakeSet` 压制）的受管 UID 列表。
     * 主用户条目仅映射到主用户 UID，`#999` 条目仅在 `freezeDualApp == true` 时映射到双开 UID。
     */
    internal fun resolveActiveMessageAppUids(prefs: PrefsSnapshot): List<Int> {
        val ctx = SystemState.systemContext ?: return emptyList()
        val uids = LinkedHashSet<Int>()
        for (target in prefs.messageAppSet) {
            if (!AppUidUtils.validPolicyTarget(target)) continue
            if (target in prefs.ignoreNetworkWakeSet) continue
            val (packageName, targetUser) = AppUidUtils.decodeQueryTarget(target)
            if (targetUser == AppUidUtils.DUAL_APP_USER_ID && !prefs.freezeDualApp) continue
            val token = Binder.clearCallingIdentity()
            val baseUid = try {
                @Suppress("DEPRECATION")
                ctx.packageManager.getApplicationInfo(packageName, 0).uid
            } catch (_: Throwable) {
                -1
            } finally {
                Binder.restoreCallingIdentity(token)
            }
            if (baseUid <= 0) continue
            if (targetUser == AppUidUtils.DUAL_APP_USER_ID) {
                val dual = AppUidUtils.dualUidOf(baseUid)
                if (dual > 0) uids += dual
            } else {
                uids += baseUid
            }
        }
        return uids.toList()
    }

    private fun resolveAddMethod(greeze: Any): ResolvedMethod? {
        if (addProbed) return resolvedAdd
        val loader = greeze.javaClass.classLoader
        val nativeClass = XReflect.findClassIfExists(CLASS_GREEZE_NATIVE, loader)
        val nativeMethod = nativeClass?.let { findIntMethod(it, METHOD_ADD) }
        val greezeMethod = findIntMethod(greeze.javaClass, METHOD_ADD)
        val chosen = when {
            android.os.Build.VERSION.SDK_INT >= 35 && nativeMethod != null -> nativeMethod
            greezeMethod != null -> greezeMethod
            nativeMethod != null -> nativeMethod
            else -> null
        }
        resolvedAdd = chosen?.let { ResolvedMethod(it, Modifier.isStatic(it.modifiers)) }
        addProbed = true
        return resolvedAdd
    }

    private fun resolveClearMethod(greeze: Any): ResolvedMethod? {
        if (clearProbed) return resolvedClear
        val greezeMethod = findIntMethod(greeze.javaClass, METHOD_CLEAR)
        val nativeMethod = if (greezeMethod == null) {
            XReflect.findClassIfExists(CLASS_GREEZE_NATIVE, greeze.javaClass.classLoader)
                ?.let { findIntMethod(it, METHOD_CLEAR) }
        } else {
            null
        }
        val chosen = greezeMethod ?: nativeMethod
        resolvedClear = chosen?.let { ResolvedMethod(it, Modifier.isStatic(it.modifiers)) }
        clearProbed = true
        return resolvedClear
    }

    private fun findIntMethod(clazz: Class<*>, name: String): Method? {
        var current: Class<*>? = clazz
        while (current != null && current != Any::class.java) {
            val hit = current.declaredMethods.firstOrNull {
                it.name == name &&
                    it.parameterCount == 1 &&
                    it.parameterTypes[0] == Int::class.javaPrimitiveType
            }
            if (hit != null) {
                hit.isAccessible = true
                return hit
            }
            current = current.superclass
        }
        return null
    }

    private fun callAdd(target: ResolvedMethod, greeze: Any, uid: Int): Boolean {
        val token = Binder.clearCallingIdentity()
        return try {
            ModernInvokerCache.invokeOrigin(target.method, if (target.isStatic) null else greeze, uid)
            true
        } catch (t: Throwable) {
            logErrorOnce("注册消息应用网络唤醒关注 UID 失败", t)
            false
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun callClear(greeze: Any, uid: Int) {
        val target = resolveClearMethod(greeze) ?: return
        val token = Binder.clearCallingIdentity()
        try {
            ModernInvokerCache.invokeOrigin(target.method, if (target.isStatic) null else greeze, uid)
        } catch (t: Throwable) {
            logErrorOnce("撤销消息应用网络唤醒关注 UID 失败", t)
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun logErrorOnce(message: String, t: Throwable) {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastErrorLogAt in 0..ERROR_LOG_THROTTLE_MS) return
        lastErrorLogAt = now
        Logger.warn("$message: ${t.javaClass.simpleName}: ${t.message}")
    }
}
