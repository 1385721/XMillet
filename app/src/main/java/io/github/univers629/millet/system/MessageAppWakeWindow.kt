package io.github.univers629.millet.system

import android.annotation.SuppressLint
import android.app.Notification
import android.net.ConnectivityManager
import android.net.Network
import android.os.PowerManager
import android.os.SystemClock
import io.github.libxposed.api.XposedInterface
import io.github.univers629.millet.core.ActiveImeTracker
import io.github.univers629.millet.core.AppUidUtils
import io.github.univers629.millet.core.Logger
import io.github.univers629.millet.core.ModernHookInstaller
import io.github.univers629.millet.core.PrefReader
import io.github.univers629.millet.core.WakeWindowPolicy
import io.github.univers629.millet.core.XReflect
import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentHashMap

/**
 * 消息应用的「网络唤醒窗口」。
 *
 * 切网短解冻：在 system_server 注册 [ConnectivityManager.NetworkCallback]，网络可用时对
 * 处于官方冻结态、且受「消息应用」策略管理的 UID 做一次 3 秒短解冻，让它重建长连接；
 * 窗口结束后若应用仍不可见则交回官方冻结。
 *
 * 推送到达即收尾：Hook `NotificationManagerService#enqueueNotificationInternal` 最长实现重载
 * （A13 9 参 / A14 10–11 参 / A15 11 参 / A16–A17 12 参，参数下标 `0=pkg, 2=callingUid` 全代一致），
 * 消息应用在窗口内弹出通知即视为已交付，把剩余驻留时间收短到 0.8 秒。
 *
 * 只在事件发生时工作、无定时轮询；窗口与冷却表均有上限；热重载时反注册回调、取消重试并清空状态。
 */
object MessageAppWakeWindow {

    private const val WINDOW_MS = WakeWindowPolicy.WINDOW_MS
    private const val DELIVERED_GRACE_MS = 800L
    private const val FAST_MESSAGE_REFREEZE_MS = 1_500L
    private const val REGISTER_ECHO_SUPPRESS_MS = 2_000L
    private const val MAX_TRACKED_UIDS = 128

    private const val THAW_REASON = "XMillet network switch"
    private const val FREEZE_REASON = "XMillet wake window"
    private const val FAST_MSG_FREEZE_REASON = "XMillet msg done"

    private const val ID_NOTIFICATION = "S56_NOTIFICATION_POSTED"
    private const val NAME_NOTIFICATION = "NotificationManagerService#enqueueNotificationInternal"

    private val TOKEN = Any()
    private val FAST_MSG_TOKEN = Any()
    private val MONITOR_RETRY_TOKEN = Any()
    private val lock = Any()
    private val pendingFastRefreezeUids = ConcurrentHashMap.newKeySet<Int>()

    /** 框架启动早期 Context / 连接服务可能尚未就绪，按有界延迟重试注册，不做轮询。 */
    private val MONITOR_RETRY_DELAYS_MS = longArrayOf(10_000L, 30_000L, 90_000L)

    private val monitorAttempts = java.util.concurrent.atomic.AtomicInteger(0)

    /** uid → 窗口截止时间（uptime），窗口存在即代表该 UID 由本模块解冻。 */
    private val windows = LinkedHashMap<Int, Long>()

    /** uid → 上次短解冻时间（有界 LRU），避免频繁切网把同一个应用反复叫醒。 */
    private val lastThawAt = LinkedHashMap<Int, Long>(32, 0.75f, true)

    /**
     * 窗口期间持有短时 PARTIAL_WAKE_LOCK，避免深睡时收尾定时器随 CPU 挂起被推迟，
     * 导致消息应用被解冻后长时间挂在后台。超时兜底，窗口清空即释放。
     */
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var lastDefaultNetworkHandle: Long = -1L

    @Volatile
    private var monitorRegisteredAtMs: Long = 0L

    @Volatile
    private var notificationHookInstalled: Boolean = false

    @Volatile
    private var hotReloading: Boolean = false

    @SuppressLint("MissingPermission")
    fun installNetworkMonitor() {
        if (networkCallback != null || hotReloading) return
        val context = SystemState.systemContext
        if (context == null) {
            scheduleMonitorRetry("系统 Context 未就绪")
            return
        }
        try {
            val manager = context.getSystemService(ConnectivityManager::class.java) ?: run {
                scheduleMonitorRetry("连接服务未就绪")
                return
            }
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (hotReloading) return
                    val handle = network.networkHandle
                    val prev = lastDefaultNetworkHandle
                    lastDefaultNetworkHandle = handle
                    // 注册瞬间系统会立即回抛当前已在线默认网络，不视为真实切网；同一句柄重复回调也不唤醒
                    if (prev == handle) return
                    val elapsedSinceRegister = SystemClock.uptimeMillis() - monitorRegisteredAtMs
                    if (prev == -1L && elapsedSinceRegister in 0..REGISTER_ECHO_SUPPRESS_MS) return
                    BackgroundMemoryExecutor.post(TOKEN) { openOnNetworkSwitch() }
                }

                override fun onLost(network: Network) {
                    if (lastDefaultNetworkHandle == network.networkHandle) {
                        lastDefaultNetworkHandle = -1L
                    }
                }
            }
            lastDefaultNetworkHandle = -1L
            monitorRegisteredAtMs = SystemClock.uptimeMillis()
            manager.registerDefaultNetworkCallback(callback)
            networkCallback = callback
            monitorAttempts.set(0)
            Logger.alwaysWarn("切网短解冻监听已注册")
        } catch (t: Throwable) {
            Logger.warn("切网短解冻监听注册失败:${t.javaClass.simpleName}:${t.message}")
            scheduleMonitorRetry("注册异常")
        }
    }

    private fun scheduleMonitorRetry(reason: String) {
        if (hotReloading) return
        val attempt = monitorAttempts.getAndIncrement()
        val delay = MONITOR_RETRY_DELAYS_MS.getOrNull(attempt)
        if (delay == null) {
            Logger.alwaysWarn("切网短解冻监听注册放弃($reason): 已重试${MONITOR_RETRY_DELAYS_MS.size}次")
            return
        }
        val posted = BackgroundMemoryExecutor.postDelayed(MONITOR_RETRY_TOKEN, delay) {
            installNetworkMonitor()
        }
        if (!posted) {
            Logger.alwaysWarn("切网短解冻监听重试排程失败($reason)")
        }
    }

    /**
     * 挂载通知投递观测，选取参数最多的 `enqueueNotificationInternal` 真实内部实现重载（A13–A17 通用），
     * 直接读取参数 `args[0]=pkg` 与 `args[2]=callingUid`，零 PM IPC，同时支持双开实例。
     */
    fun installNotificationHook(xposed: XposedInterface, classLoader: ClassLoader) {
        if (notificationHookInstalled || hotReloading) return
        try {
            val serviceClass = XReflect.findClassIfExists(
                "com.android.server.notification.NotificationManagerService",
                classLoader
            ) ?: XReflect.findClassIfExists(
                "com.android.server.notification.NotificationManagerServiceImpl",
                classLoader
            ) ?: return
            val method = serviceClass.declaredMethods
                .filter { candidate ->
                    candidate.name == "enqueueNotificationInternal" &&
                        candidate.parameterCount >= 8 &&
                        candidate.parameterTypes[0] == String::class.java &&
                        candidate.parameterTypes[2] == Int::class.javaPrimitiveType
                }
                .maxByOrNull { it.parameterCount }
                ?: run {
                    Logger.alwaysWarn("消息应用推送到达观测挂钩失败: 未找到 enqueueNotificationInternal")
                    return
                }
            val installed = ModernHookInstaller.installOnExecutable(
                xposed,
                ID_NOTIFICATION,
                NAME_NOTIFICATION,
                method
            ) { param ->
                if (hotReloading) return@installOnExecutable
                try {
                    val uid = (param.args.getOrNull(2) as? Int) ?: return@installOnExecutable
                    if (uid < AppUidUtils.MIN_APP_ID) return@installOnExecutable
                    val packageName = (param.args.getOrNull(0) as? String).orEmpty()
                    val hasWindow = synchronized(lock) { windows.containsKey(uid) }
                    if (hasWindow) {
                        onNotificationPosted(uid, packageName)
                        return@installOnExecutable
                    }
                    // 对同时开启「强制冻结 + 消息应用」的后台非通话普通通知，投递后 1.5 秒快速回冻（秒冻秒解）
                    val prefs = PrefReader.systemPrefs
                    if (prefs.forceFreezeSet.isEmpty() || prefs.messageAppSet.isEmpty()) return@installOnExecutable
                    if (!AppUidUtils.isManagedAppUid(uid, prefs.freezeDualApp)) return@installOnExecutable
                    val notification = param.args.getOrNull(6) as? Notification ?: return@installOnExecutable
                    if (isOngoingOrCallNotification(notification)) return@installOnExecutable
                    val pkgs = SystemState.resolvePackagesForUid(uid, packageName)
                    if (pkgs.isEmpty()) return@installOnExecutable
                    if (AppUidUtils.containsAnyPolicyTarget(prefs.whiteAppSet, pkgs, uid) ||
                        AppUidUtils.containsAnyPolicyTarget(prefs.ignoreNetworkWakeSet, pkgs, uid)
                    ) {
                        return@installOnExecutable
                    }
                    if (AppUidUtils.containsAnyPolicyTarget(prefs.forceFreezeSet, pkgs, uid) &&
                        AppUidUtils.containsAnyPolicyTarget(prefs.messageAppSet, pkgs, uid)
                    ) {
                        scheduleFastMessageRefreeze(uid)
                    }
                } catch (_: Throwable) {
                    // 通知链路上任何异常都不能影响系统投递
                }
            }
            notificationHookInstalled = installed
            if (!installed) {
                Logger.alwaysWarn("消息应用推送到达观测挂钩失败: enqueueNotificationInternal")
            } else {
                Logger.alwaysWarn("消息推送到达观测已安装: enqueueNotificationInternal(${method.parameterTypes.size} 参)")
            }
        } catch (t: Throwable) {
            Logger.alwaysWarn("消息应用推送到达观测安装异常:${t.javaClass.simpleName}:${t.message}")
        }
    }

    /**
     * 网络可用时，对冻结中的消息应用做一次有冷却的短解冻。
     */
    internal fun openOnNetworkSwitch() {
        if (hotReloading) return
        val prefs = PrefReader.systemPrefs
        if (prefs.messageAppSet.isEmpty() || !SystemState.isGreezeReady) return
        val service = SystemState.greezeService ?: return
        val frozen = SystemState.getFrozenUidsArrayOrNull() ?: return
        if (frozen.isEmpty()) return

        val now = SystemClock.uptimeMillis()
        var opened = 0
        for (uid in frozen) {
            val packages = SystemState.getPackagesForUidBlocking(uid)
            if (!AppUidUtils.containsAnyPolicyTarget(prefs.messageAppSet, packages, uid)) continue
            if (AppUidUtils.containsAnyPolicyTarget(prefs.ignoreNetworkWakeSet, packages, uid)) continue
            if (!tryBeginWindow(uid, now)) continue
            val thawed = try {
                XReflect.callMethod(service, "thawUid", uid, 1000, THAW_REASON)
            } catch (_: Throwable) {
                false
            }
            if (thawed != true) {
                cancelWindow(uid)
                continue
            }
            opened++
            if (prefs.isLog) {
                Logger.info("切网窗口已开: uid=$uid, packages=$packages")
            }
            scheduleClose(uid, WINDOW_MS)
        }
        if (opened > 0 && prefs.isLog) {
            Logger.info("切网短解冻: 数量=$opened, 窗口=${WINDOW_MS}ms")
        }
    }

    /**
     * 窗口内收到推送通知即视为已交付，提前收尾。
     */
    internal fun onNotificationPosted(uid: Int, packageName: String) {
        if (hotReloading) return
        val open = synchronized(lock) { windows.containsKey(uid) }
        if (!open) return
        val prefs = PrefReader.systemPrefs
        if (packageName.isNotEmpty() &&
            !AppUidUtils.containsAnyPolicyTarget(prefs.messageAppSet, listOf(packageName), uid)
        ) {
            return
        }
        BackgroundMemoryExecutor.postDelayed(TOKEN, DELIVERED_GRACE_MS) {
            closeWindow(uid, delivered = true)
        }
    }

    private fun tryBeginWindow(uid: Int, now: Long): Boolean {
        synchronized(lock) {
            if (!WakeWindowPolicy.canOpenWindow(now, lastThawAt[uid], windows.containsKey(uid))) return false
            if (windows.size >= MAX_TRACKED_UIDS) {
                val eldest = windows.keys.firstOrNull() ?: return false
                windows.remove(eldest)
            }
            if (!lastThawAt.containsKey(uid) && lastThawAt.size >= MAX_TRACKED_UIDS) {
                val eldest = lastThawAt.keys.firstOrNull()
                if (eldest != null) lastThawAt.remove(eldest)
            }
            windows[uid] = now + WINDOW_MS
            lastThawAt[uid] = now
            acquireWindowLock()
            return true
        }
    }

    private fun cancelWindow(uid: Int) {
        synchronized(lock) {
            windows.remove(uid)
            releaseWindowLockIfIdle()
        }
    }

    @SuppressLint("MissingPermission")
    private fun acquireWindowLock() {
        val context = SystemState.systemContext ?: return
        val lock = wakeLock ?: runCatching {
            context.getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "XMillet:wake-window")
                .apply { setReferenceCounted(false) }
        }.getOrNull()?.also { wakeLock = it } ?: return
        try {
            lock.acquire(WINDOW_MS + 5_000L)
        } catch (_: Throwable) {
        }
    }

    private fun releaseWindowLockIfIdle() {
        if (windows.isNotEmpty()) return
        val lock = wakeLock ?: return
        if (lock.isHeld) {
            try {
                lock.release()
            } catch (_: Throwable) {
            }
        }
    }

    private fun scheduleClose(uid: Int, delayMs: Long) {
        BackgroundMemoryExecutor.postDelayed(TOKEN, delayMs) {
            closeWindow(uid, delivered = false)
        }
    }

    private fun closeWindow(uid: Int, delivered: Boolean) {
        val existed = synchronized(lock) {
            val removed = windows.remove(uid) != null
            releaseWindowLockIfIdle()
            removed
        }
        if (!existed || hotReloading) return
        val prefs = PrefReader.systemPrefs
        val context = SystemState.systemContext ?: return
        val packages = SystemState.getPackagesForUidBlocking(uid)
        if (!AppUidUtils.containsAnyPolicyTarget(prefs.messageAppSet, packages, uid)) return
        if (AppUidUtils.containsAnyPolicyTarget(prefs.whiteAppSet, packages, uid)) return
        // 前台、实时顶层或前台快照不可用时绝不回冻，防止用户刚好打开消息应用被收尾误冻
        if (ForegroundState.isUidVisible(uid) != false) return
        if (SystemState.isUidGreezeForegroundForThaw(uid)) return
        if (packages.any { SystemState.isPackageCurrentlyForeground(it) }) return
        if (SystemState.isUidFrozen(uid)) return
        if (SystemState.isSystemAppUid(uid)) return
        if (packages.any { ActiveImeTracker.isProtectedSystemServiceApp(context, it, prefs, uid) }) return

        val frozen = ForceFreezeBridge.freezeSingleUid(uid, FREEZE_REASON)
        if (prefs.isLog) {
            if (delivered) {
                Logger.info("推送已交付, 唤醒窗口提前收尾: uid=$uid, 冻结=$frozen")
            } else if (frozen) {
                Logger.info("切网唤醒窗口结束, 已交回冻结: uid=$uid")
            } else {
                Logger.warn("切网唤醒窗口结束但未能回冻: uid=$uid")
            }
        }
    }

    private fun isOngoingOrCallNotification(notification: Notification): Boolean {
        if ((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0) return true
        if (notification.category == Notification.CATEGORY_CALL) return true
        if (notification.fullScreenIntent != null) return true
        return false
    }

    private fun scheduleFastMessageRefreeze(uid: Int) {
        if (hotReloading) return
        if (pendingFastRefreezeUids.size >= MAX_TRACKED_UIDS && uid !in pendingFastRefreezeUids) return
        if (!pendingFastRefreezeUids.add(uid)) return
        val posted = BackgroundMemoryExecutor.postDelayed(FAST_MSG_TOKEN, FAST_MESSAGE_REFREEZE_MS) {
            pendingFastRefreezeUids.remove(uid)
            executeFastMessageRefreeze(uid)
        }
        if (!posted) {
            pendingFastRefreezeUids.remove(uid)
        }
    }

    private fun executeFastMessageRefreeze(uid: Int) {
        if (hotReloading || !SystemState.isGreezeReady) return
        val prefs = PrefReader.systemPrefs
        val context = SystemState.systemContext ?: return
        val packages = SystemState.getPackagesForUidBlocking(uid)
        if (packages.isEmpty()) return
        if (!AppUidUtils.containsAnyPolicyTarget(prefs.forceFreezeSet, packages, uid)) return
        if (!AppUidUtils.containsAnyPolicyTarget(prefs.messageAppSet, packages, uid)) return
        if (AppUidUtils.containsAnyPolicyTarget(prefs.whiteAppSet, packages, uid)) return
        if (ForegroundState.isUidVisible(uid) != false) return
        if (SystemState.isUidGreezeForegroundForThaw(uid)) return
        if (packages.any { SystemState.isPackageCurrentlyForeground(it) }) return
        if (SystemState.isUidFrozen(uid)) return
        if (SystemState.isSystemAppUid(uid)) return
        if (packages.any { ActiveImeTracker.isProtectedSystemServiceApp(context, it, prefs, uid) }) return
        if (AutofillCredentialShield.isUidInActiveSession(uid, packages)) return

        val frozen = ForceFreezeBridge.freezeSingleUid(uid, FAST_MSG_FREEZE_REASON)
        if (frozen && prefs.isLog) {
            Logger.info("强冻消息通知已交付，快速回冻: uid=$uid, packages=$packages")
        }
    }

    fun onHotReloading() {
        hotReloading = true
        try {
            val callback = networkCallback
            networkCallback = null
            if (callback != null) {
                SystemState.systemContext
                    ?.getSystemService(ConnectivityManager::class.java)
                    ?.unregisterNetworkCallback(callback)
            }
        } catch (_: Throwable) {
        }
        try { BackgroundMemoryExecutor.removeCallbacksAndMessages(TOKEN) } catch (_: Throwable) {}
        try { BackgroundMemoryExecutor.removeCallbacksAndMessages(FAST_MSG_TOKEN) } catch (_: Throwable) {}
        try { BackgroundMemoryExecutor.removeCallbacksAndMessages(MONITOR_RETRY_TOKEN) } catch (_: Throwable) {}
        pendingFastRefreezeUids.clear()
        synchronized(lock) {
            windows.clear()
            lastThawAt.clear()
            releaseWindowLockIfIdle()
            wakeLock = null
        }
        lastDefaultNetworkHandle = -1L
        monitorRegisteredAtMs = 0L
        notificationHookInstalled = false
    }
}
