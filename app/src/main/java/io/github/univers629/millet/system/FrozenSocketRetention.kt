package io.github.univers629.millet.system

import android.content.Context
import android.os.IBinder
import io.github.libxposed.api.XposedInterface
import io.github.univers629.millet.core.FrozenSocketPolicy
import io.github.univers629.millet.core.HookInstallRegistry
import io.github.univers629.millet.core.Logger
import io.github.univers629.millet.core.ModernHookInstaller
import io.github.univers629.millet.core.PrefReader
import io.github.univers629.millet.core.UnifiedHookParam
import io.github.univers629.millet.core.VersionGate
import io.github.univers629.millet.core.XReflect
import java.lang.reflect.Method

/**
 * 冻结消息应用的长连接保护（`S55_FROZEN_SOCKET_RETENTION`）。
 *
 * Android 14+ 的 ConnectivityService 在 UID 被冻结时会调用
 * `handleDestroyFrozenSockets(int[] uids, int[] states)` 销毁该 UID 的 TCP socket，
 * 被冻结的微信/Telegram 会因此掉线；Android 13 无此冻结拆链行为，按版本门控自动跳过。
 *
 * 本 Hook 把活跃消息应用 UID 的冻结态（UID_FROZEN=1）改写成 UID_UNFROZEN=2 后再交给框架，
 * 只清除「冻结」这一个销毁理由；热重载卸载时主动取消未执行的延迟重试并复位状态。
 */
object FrozenSocketRetention {

    private const val CLASS_SERVICE_MANAGER = "android.os.ServiceManager"
    private const val METHOD_DESTROY = "handleDestroyFrozenSockets"

    private const val ID = "S55_FROZEN_SOCKET_RETENTION"
    private const val NAME = "ConnectivityService#handleDestroyFrozenSockets"

    /** ConnectivityService 在框架重启时可能晚于模块挂载注册，用有界退避重试补偿。 */
    private val RETRY_DELAYS_MS = longArrayOf(10_000L, 30_000L, 90_000L)
    private val RETRY_TOKEN = Any()

    @Volatile
    private var installed: Boolean = false

    @Volatile
    private var hotReloading: Boolean = false

    fun install(xposed: XposedInterface, classLoader: ClassLoader): Boolean {
        if (hotReloading) return false
        if (!VersionGate.isSdkAfter33) {
            HookInstallRegistry.record(ID, NAME, HookInstallRegistry.State.SKIPPED_GATED)
            return false
        }
        if (installed) return true
        return attemptInstall(xposed, classLoader, attempt = 0)
    }

    fun onHotReloading() {
        hotReloading = true
        installed = false
        try {
            BackgroundMemoryExecutor.removeCallbacksAndMessages(RETRY_TOKEN)
        } catch (_: Throwable) {
        }
    }

    private fun attemptInstall(
        xposed: XposedInterface,
        classLoader: ClassLoader,
        attempt: Int
    ): Boolean {
        if (hotReloading || installed) return installed
        val blocker = tryInstall(xposed, classLoader)
        if (blocker == null) return true
        if (attempt >= RETRY_DELAYS_MS.size) {
            hookLog("冻结消息应用长连接保护钩子注册失败: $blocker")
            return false
        }
        val delay = RETRY_DELAYS_MS[attempt]
        BackgroundMemoryExecutor.postDelayed(RETRY_TOKEN, delay) {
            attemptInstall(xposed, classLoader, attempt + 1)
        }
        return false
    }

    /** @return null 表示安装成功，否则返回失败原因。 */
    private fun tryInstall(xposed: XposedInterface, classLoader: ClassLoader): String? {
        return try {
            val serviceManager = XReflect.findClassIfExists(CLASS_SERVICE_MANAGER, classLoader)
                ?: return "ClassNotFoundException: $CLASS_SERVICE_MANAGER"
            val binder = XReflect.callStaticMethod(
                serviceManager,
                "getService",
                Context.CONNECTIVITY_SERVICE
            ) as? IBinder ?: return "connectivity binder unavailable"
            val descriptor = binder.interfaceDescriptor ?: return "connectivity descriptor unavailable"
            val service = binder.queryLocalInterface(descriptor)
                ?: return "connectivity service not local"
            val method = findDestroyMethod(service.javaClass)
                ?: return "NoSuchMethodException: $METHOD_DESTROY(int[], int[])"

            val ok = ModernHookInstaller.installOnExecutable(xposed, ID, NAME, method) { param ->
                rewriteSocketStates(param)
            }
            if (!ok) return "hook registration rejected"
            installed = true
            hookLog("冻结消息应用长连接保护钩子注册成功")
            null
        } catch (t: Throwable) {
            "${t.javaClass.simpleName}: ${t.message}"
        }
    }

    private fun findDestroyMethod(clazz: Class<*>): Method? {
        var current: Class<*>? = clazz
        while (current != null) {
            val hit = current.declaredMethods.firstOrNull {
                it.name == METHOD_DESTROY &&
                    it.parameterCount == 2 &&
                    it.parameterTypes[0] == IntArray::class.java &&
                    it.parameterTypes[1] == IntArray::class.java
            }
            if (hit != null) return hit
            current = current.superclass
        }
        return null
    }

    private fun rewriteSocketStates(param: UnifiedHookParam) {
        if (hotReloading) return
        val uids = param.args.getOrNull(0) as? IntArray ?: return
        val states = param.args.getOrNull(1) as? IntArray ?: return
        val keepUids = messageAppUids()
        if (keepUids.isEmpty()) return

        val rewritten = FrozenSocketPolicy.withMessageUidsRetained(uids, states, keepUids) ?: return
        if (rewritten !== states) {
            param.args[1] = rewritten
        }
    }

    private fun messageAppUids(): Set<Int> {
        val prefs = PrefReader.systemPrefs
        return MessageAppNetworkWake.resolveActiveMessageAppUids(prefs).toHashSet()
    }

    private fun hookLog(message: String) {
        try {
            Logger.alwaysWarn(message)
        } catch (_: Throwable) {
        }
    }
}
