package io.github.univers629.millet.system

import android.os.Binder
import io.github.univers629.millet.core.AppUidUtils
import io.github.univers629.millet.core.Logger
import io.github.univers629.millet.core.PrefReader
import io.github.univers629.millet.core.XReflect
import java.util.concurrent.ConcurrentHashMap

/**
 * 把「消息应用」名单里的 UID 注册进 Greeze 原生关注表，冻结后仍保留内核网络唤醒与长连接。
 *
 * - HyperOS/A15+ 为静态 `GreezeManagerServiceNative.nAddConcernedUid(int)`；
 * - A14 及更早多为实例方法 `GreezeManagerService#nAddConcernedUid(int)`，按运行时探测二选一并缓存；
 * - 撤销走 `clearMonitorNet(int)`；只做差分增删，记录常驻内存且无轮询；
 * - 热重载时先撤销旧一代注册的 UID 再清本地记录，避免原生侧残留旧名单。
 */
object MessageAppNetworkWake {

    private const val CLASS_GREEZE_NATIVE = "com.miui.server.greeze.GreezeManagerServiceNative"
    private const val METHOD_ADD = "nAddConcernedUid"
    private const val METHOD_CLEAR = "clearMonitorNet"
    private const val MAX_TRACKED_UIDS = 256
    private const val ERROR_LOG_THROTTLE_MS = 60_000L

    internal enum class CallStyle { STATIC, INSTANCE, UNSUPPORTED }

    @Volatile
    private var callStyle: CallStyle? = null

    @Volatile
    private var hotReloading: Boolean = false

    @Volatile
    private var lastErrorLogAt: Long = 0L

    private val concernedUids = ConcurrentHashMap<Int, Boolean>()

    fun syncAsync() {
        if (hotReloading) return
        BackgroundMemoryExecutor.post { syncNow() }
    }

    /**
     * 差分同步：把消息应用各 UID 加入关注表，把已移出名单的 UID 撤销并解除网络唤醒保留。
     */
    fun syncNow() {
        if (hotReloading) return
        val greeze = SystemState.greezeService ?: return
        if (!SystemState.isGreezeReady) return
        if (effectiveStyle(greeze) == CallStyle.UNSUPPORTED) return

        val prefs = PrefReader.systemPrefs
        val desired = resolveMessageAppUids(prefs.messageAppSet, prefs.freezeDualApp)
            .take(MAX_TRACKED_UIDS)
            .toHashSet()

        var added = 0
        for (uid in desired) {
            if (concernedUids.containsKey(uid)) continue
            if (callAdd(greeze, uid)) {
                concernedUids[uid] = true
                added += 1
            }
        }

        var removed = 0
        for (uid in concernedUids.keys.toList()) {
            if (uid in desired) continue
            callClear(greeze, uid)
            concernedUids.remove(uid)
            removed += 1
        }

        if (prefs.isLog && (added > 0 || removed > 0)) {
            Logger.info("消息应用网络唤醒关注表更新: 新增=${added}, 撤销=${removed}, 当前=${concernedUids.size}")
        }
    }

    fun onHotReloading() {
        hotReloading = true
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
            Logger.info("热重载撤销网络唤醒关注 UID=${revoked}")
        }
        concernedUids.clear()
        callStyle = null
        lastErrorLogAt = 0L
    }

    internal fun resolveMessageAppUids(messageAppSet: Set<String>, freezeDualApp: Boolean): List<Int> {
        val ctx = SystemState.systemContext ?: return emptyList()
        val uids = LinkedHashSet<Int>()
        for (target in messageAppSet) {
            if (!AppUidUtils.validPolicyTarget(target)) continue
            val (packageName, targetUser) = AppUidUtils.decodeQueryTarget(target)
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
            when {
                targetUser == AppUidUtils.DUAL_APP_USER_ID -> {
                    val dual = AppUidUtils.dualUidOf(baseUid)
                    if (dual > 0) uids += dual
                }
                freezeDualApp -> {
                    uids += baseUid
                    val dual = AppUidUtils.dualUidOf(baseUid)
                    if (dual > 0) uids += dual
                }
                else -> uids += baseUid
            }
        }
        return uids.toList()
    }

    private fun effectiveStyle(greeze: Any): CallStyle {
        callStyle?.let { return it }
        val resolved = detectStyle(greeze)
        callStyle = resolved
        return resolved
    }

    private fun detectStyle(greeze: Any): CallStyle {
        val loader = greeze.javaClass.classLoader
        val native = XReflect.findClassIfExists(CLASS_GREEZE_NATIVE, loader)
        val staticSupported = native?.methods?.any {
            it.name == METHOD_ADD && it.parameterCount == 1
        } == true
        val instanceSupported = greeze.javaClass.methods.any {
            it.name == METHOD_ADD && it.parameterCount == 1
        }
        return when {
            android.os.Build.VERSION.SDK_INT >= 35 && staticSupported -> CallStyle.STATIC
            instanceSupported -> CallStyle.INSTANCE
            staticSupported -> CallStyle.STATIC
            else -> CallStyle.UNSUPPORTED
        }
    }

    private fun callAdd(greeze: Any, uid: Int): Boolean {
        val token = Binder.clearCallingIdentity()
        return try {
            when (effectiveStyle(greeze)) {
                CallStyle.STATIC -> {
                    val native = XReflect.findClassIfExists(CLASS_GREEZE_NATIVE, greeze.javaClass.classLoader)
                        ?: return false
                    XReflect.callStaticMethod(native, METHOD_ADD, uid)
                    true
                }

                CallStyle.INSTANCE -> {
                    XReflect.callMethod(greeze, METHOD_ADD, uid)
                    true
                }

                CallStyle.UNSUPPORTED -> false
            }
        } catch (t: Throwable) {
            logErrorOnce("注册消息应用网络唤醒关注 UID 失败", t)
            false
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun callClear(greeze: Any, uid: Int) {
        val token = Binder.clearCallingIdentity()
        try {
            XReflect.callMethod(greeze, METHOD_CLEAR, uid)
            return
        } catch (_: Throwable) {
            // 部分版本把撤销放在 native 静态类上
        } finally {
            Binder.restoreCallingIdentity(token)
        }
        val token2 = Binder.clearCallingIdentity()
        try {
            val native = XReflect.findClassIfExists(CLASS_GREEZE_NATIVE, greeze.javaClass.classLoader)
                ?: return
            XReflect.callStaticMethod(native, METHOD_CLEAR, uid)
        } catch (t: Throwable) {
            logErrorOnce("撤销消息应用网络唤醒关注 UID 失败", t)
        } finally {
            Binder.restoreCallingIdentity(token2)
        }
    }

    private fun logErrorOnce(message: String, t: Throwable) {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastErrorLogAt in 0..ERROR_LOG_THROTTLE_MS) return
        lastErrorLogAt = now
        Logger.warn("$message: ${t.javaClass.simpleName}: ${t.message}")
    }
}
