package io.github.univers629.millet.system

import android.os.Binder
import android.os.IBinder
import io.github.univers629.millet.core.AppUidUtils
import io.github.univers629.millet.core.FrozenSensorState
import io.github.univers629.millet.core.HookMode
import io.github.univers629.millet.core.HookSpec
import io.github.univers629.millet.core.Logger
import io.github.univers629.millet.core.PrefReader
import io.github.univers629.millet.core.XReflect
import java.io.FileDescriptor
import java.lang.reflect.Method

/**
 * Cross-ROM frozen-app hardware sensor linkage and active sensor tracker.
 *
 * - On MIUI 14 - HyperOS 2, `GreezeManagerService` never sends `sensorsControl` commands to
 *   `sensorservice` (only PowerKeeper's `FreezeBinder` does).
 * - On HyperOS 3 - 4, `ActionExecute.frozen` sends `ExternalInterface.setAppSensorsControlPolicy`,
 *   but `ForceFreezeBridge` invokes `GreezeManagerService.freezeUids` directly and bypasses it.
 *
 * This controller closes both gaps asynchronously on [BackgroundMemoryExecutor] (FIFO single
 * thread, zero polling), re-verifies freeze state and generation stamp before pausing sensors,
 * and guarantees resume on thaw, process exit, and hot-reload/uninstall.
 */
object FrozenSensorController {

    private const val CLASS_EXTERNAL_INTERFACE = "com.miui.server.greeze.power.ExternalInterface"
    private const val CLASS_BATTERY_STATS_SERVICE = "com.android.server.am.BatteryStatsService"

    private val SENSOR_TOKEN = Any()
    private val serviceLock = Any()
    private val dispatchLock = Any()
    private val state = FrozenSensorState()

    @Volatile
    private var hotReloading: Boolean = false

    @Volatile
    private var externalInterfaceResolved: Boolean = false

    @Volatile
    private var externalInterfaceMethod: Method? = null

    @Volatile
    private var sensorServiceBinder: IBinder? = null

    @Volatile
    private var sensorControlUnsupported: Boolean = false

    /**
     * S64: BatteryStatsService#noteStartSensor(int uid, int sensor)
     * Passively tracks active hardware sensor handles per managed UID for on-demand diagnosis.
     */
    fun buildS64NoteStartSensorHook(): HookSpec = HookSpec(
        id = "S64",
        name = "BatteryStatsService#noteStartSensor",
        targetClass = CLASS_BATTERY_STATS_SERVICE,
        methodName = "noteStartSensor",
        paramTypes = listOf(Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!),
        mode = HookMode.AFTER,
        after = { param ->
            if (hotReloading || param.throwable != null || param.isSkipped) return@HookSpec
            val uid = param.args.getOrNull(0) as? Int ?: return@HookSpec
            val sensor = param.args.getOrNull(1) as? Int ?: return@HookSpec
            if (AppUidUtils.isManagedAppUid(uid)) {
                state.onSensorStarted(uid, sensor)
            }
        },
    )

    /**
     * S65: BatteryStatsService#noteStopSensor(int uid, int sensor)
     */
    fun buildS65NoteStopSensorHook(): HookSpec = HookSpec(
        id = "S65",
        name = "BatteryStatsService#noteStopSensor",
        targetClass = CLASS_BATTERY_STATS_SERVICE,
        methodName = "noteStopSensor",
        paramTypes = listOf(Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!),
        mode = HookMode.AFTER,
        after = { param ->
            if (hotReloading || param.throwable != null || param.isSkipped) return@HookSpec
            val uid = param.args.getOrNull(0) as? Int ?: return@HookSpec
            val sensor = param.args.getOrNull(1) as? Int ?: return@HookSpec
            if (AppUidUtils.isManagedAppUid(uid)) {
                state.onSensorStopped(uid, sensor)
            }
        },
    )

    fun onUidsFrozen(
        uids: Collection<Int>,
        fromXMilletBridge: Boolean = false,
        fromFreezeAction: Boolean = false,
        fromWho: Int = 1,
        reason: String = "",
    ) {
        if (hotReloading || sensorControlUnsupported || uids.isEmpty()) return
        val hasNativeExternal = hasNativeExternalInterface()
        for (uid in uids) {
            if (!AppUidUtils.isManagedAppUid(uid)) continue
            val shouldLink = FrozenSensorState.shouldLinkSensorFreeze(
                hasNativeGreezeExternalInterface = hasNativeExternal,
                fromXMilletBridge = fromXMilletBridge,
                fromFreezeAction = fromFreezeAction,
                isDualApp = AppUidUtils.isDualAppUid(uid),
                fromWho = fromWho,
                reason = reason,
            )
            if (!shouldLink) continue
            val gen = state.onFreezeQueued(uid) ?: continue
            BackgroundMemoryExecutor.post(SENSOR_TOKEN) {
                if (hotReloading || sensorControlUnsupported) return@post
                if (SystemState.isSystemAppUid(uid)) return@post
                val stillFrozen = SystemState.isUidFrozen(uid)
                val dispatched = synchronized(dispatchLock) {
                    if (hotReloading || sensorControlUnsupported) return@post
                    if (!state.shouldApplyStop(uid, gen, stillFrozen)) return@post
                    dispatchSensorsControl(uid, allow = false)
                }
                if (!dispatched) {
                    state.onStopDispatchFailed(uid)
                } else if (PrefReader.systemPrefs.isLog) {
                    Logger.info("传感器冻结联动已暂停: uid=$uid reason=$reason")
                }
            }
        }
    }

    fun onUidThawed(uid: Int) {
        if (hotReloading || !AppUidUtils.isManagedAppUid(uid)) return
        if (!state.onThaw(uid)) return
        BackgroundMemoryExecutor.post(SENSOR_TOKEN) {
            if (state.consumeStoppedForResume(uid)) {
                dispatchSensorsControl(uid, allow = true)
            }
        }
    }

    fun onUidsThawed(uids: Collection<Int>) {
        if (hotReloading || uids.isEmpty()) return
        for (uid in uids) {
            onUidThawed(uid)
        }
    }

    fun onAllThawed() {
        if (hotReloading) return
        val toResume = state.onAllThawed()
        if (toResume.isEmpty()) return
        BackgroundMemoryExecutor.post(SENSOR_TOKEN) {
            for (uid in toResume) {
                if (state.consumeStoppedForResume(uid)) {
                    dispatchSensorsControl(uid, allow = true)
                }
            }
        }
    }

    fun onProcessRemoved(uid: Int) {
        if (hotReloading || !AppUidUtils.isManagedAppUid(uid)) return
        if (!state.isStopped(uid) && state.activeSensorCount(uid) == 0) return
        BackgroundMemoryExecutor.post(SENSOR_TOKEN) {
            if (hotReloading) return@post
            if (!SystemState.isUidFrozen(uid)) {
                val shouldResume = state.onThaw(uid) && state.consumeStoppedForResume(uid)
                if (shouldResume) {
                    synchronized(dispatchLock) {
                        dispatchSensorsControl(uid, allow = true)
                    }
                }
                state.clearUidSensors(uid)
            }
        }
    }

    fun isControlledByModule(uid: Int): Boolean = state.isStopped(uid)

    fun activeSensorCount(uid: Int): Int = state.activeSensorCount(uid)

    fun onHotReloading() {
        val toResume = synchronized(dispatchLock) {
            hotReloading = true
            try {
                BackgroundMemoryExecutor.removeCallbacksAndMessages(SENSOR_TOKEN)
            } catch (_: Throwable) {
            }
            state.drainAllStoppedForCleanup()
        }
        for (uid in toResume) {
            try { dispatchSensorsControl(uid, allow = true) } catch (_: Throwable) {}
        }
        synchronized(serviceLock) {
            externalInterfaceMethod = null
            externalInterfaceResolved = false
            sensorServiceBinder = null
        }
    }

    private fun hasNativeExternalInterface(): Boolean = resolveExternalInterfaceMethod() != null

    private fun resolveExternalInterfaceMethod(): Method? {
        if (externalInterfaceResolved) return externalInterfaceMethod
        val loader = SystemState.greezeService?.javaClass?.classLoader ?: return null
        synchronized(serviceLock) {
            if (externalInterfaceResolved) return externalInterfaceMethod
            val method = runCatching {
                val clazz = XReflect.findClassIfExists(CLASS_EXTERNAL_INTERFACE, loader) ?: return@runCatching null
                XReflect.findMethodExact(
                    clazz,
                    "setAppSensorsControlPolicy",
                    Int::class.javaPrimitiveType!!,
                    Boolean::class.javaPrimitiveType!!,
                )
            }.getOrNull()
            externalInterfaceMethod = method
            externalInterfaceResolved = true
            return method
        }
    }

    private fun resolveSensorServiceBinder(): IBinder? {
        val cached = sensorServiceBinder
        if (cached != null && cached.isBinderAlive) return cached
        synchronized(serviceLock) {
            val existing = sensorServiceBinder
            if (existing != null && existing.isBinderAlive) return existing
            val resolved = runCatching {
                Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String::class.java)
                    .invoke(null, "sensorservice") as? IBinder
            }.getOrNull()
            sensorServiceBinder = resolved
            return resolved
        }
    }

    private fun dispatchSensorsControl(uid: Int, allow: Boolean): Boolean {
        if (sensorControlUnsupported) return false
        val token = Binder.clearCallingIdentity()
        return try {
            val nativeMethod = resolveExternalInterfaceMethod()
            if (nativeMethod != null) {
                nativeMethod.invoke(null, uid, allow)
                return true
            }
            val binder = resolveSensorServiceBinder() ?: return false
            val cmd = if (allow) "resume" else "stop"
            binder.dump(FileDescriptor.out, arrayOf("sensorsControl", cmd, uid.toString()))
            true
        } catch (e: SecurityException) {
            sensorControlUnsupported = true
            Logger.alwaysWarn("sensorservice 联动不可用(SecurityException): ${e.message}")
            false
        } catch (e: UnsupportedOperationException) {
            sensorControlUnsupported = true
            Logger.alwaysWarn("sensorservice 联动不可用(UnsupportedOperationException): ${e.message}")
            false
        } catch (t: Throwable) {
            val cause = t.cause ?: t
            if (cause is SecurityException || cause is UnsupportedOperationException) {
                sensorControlUnsupported = true
                Logger.alwaysWarn("sensorservice 联动不可用: ${cause.javaClass.simpleName}")
            } else {
                Logger.warn("sensorservice 联动调用失败(uid=$uid, allow=$allow): ${cause.javaClass.simpleName}")
            }
            false
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }
}
