package io.github.univers629.millet.system

import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.SystemClock
import io.github.univers629.millet.core.AppUidUtils
import io.github.univers629.millet.core.HookMode
import io.github.univers629.millet.core.HookSpec
import io.github.univers629.millet.core.Logger
import io.github.univers629.millet.core.PrefReader
import io.github.univers629.millet.core.SessionExemptionTracker
import io.github.univers629.millet.core.VersionGate
import io.github.univers629.millet.core.XReflect

/**
 * 密码管理器（Autofill）与通行密钥（Passkey / CredentialManager）会话期豁免。
 *
 * - `S57_AUTOFILL_START` / `S58_AUTOFILL_END`（A13–A17 全部支持）：监控 `AutofillManagerServiceImpl`
 *   的 `startSessionLocked` 与 `removeSessionLocked`；
 * - `S59_CREDENTIAL_START` / `S60_CREDENTIAL_END`（A14–A17 支持，A13 无 CredentialManager API 自动门控跳过）：
 *   监控 `CredentialManagerServiceImpl#initiateProviderSessionForRequestLocked` 与 `RequestSession#finishSession`；
 * - 会话开始时若密码管理器正处于官方冻结态，立刻通过官方 `GreezeManagerService#thawUid` 短时解冻并在会话期内免冻；
 * - 会话结束或超过 5 分钟 TTL 兜底后立即撤回豁免，绝不永久占坑，纯事件驱动、热重载完整清空。
 */
object AutofillCredentialShield {

    private const val CLASS_AUTOFILL_SERVICE_IMPL = "com.android.server.autofill.AutofillManagerServiceImpl"
    private const val CLASS_CREDENTIAL_SERVICE_IMPL = "com.android.server.credentials.CredentialManagerServiceImpl"
    private const val CLASS_REQUEST_SESSION = "com.android.server.credentials.RequestSession"

    private const val FAILED_AUTOFILL_SESSION_ID = 0x7fff_ffff
    private const val THAW_REASON_AUTOFILL = "XMillet autofill session"
    private const val THAW_REASON_CREDENTIAL = "XMillet credential session"

    private data class SessionKey(
        val kind: Int, // 1 = autofill, 2 = credential
        val userId: Int,
        val token: Int,
    )

    private val tracker = SessionExemptionTracker<SessionKey>()

    @Volatile
    private var hotReloading: Boolean = false

    fun onHotReloading() {
        hotReloading = true
        tracker.clear()
    }

    fun onEnabledChanged(enabled: Boolean) {
        if (!enabled) {
            tracker.clear()
        }
    }

    /**
     * 供冻结闸门（`GateDecision.decideFreeze`）查询目标 UID/包组当前是否正处于活跃自动填充或通行密钥会话。
     */
    fun isUidInActiveSession(uid: Int, packages: Collection<String>): Boolean {
        if (hotReloading || !PrefReader.systemPrefs.protectAutofillCredentialSession) return false
        val userId = AppUidUtils.userIdOf(uid)
        if (userId < 0) return false
        return tracker.isAnyPackageExempt(userId, packages, SystemClock.elapsedRealtime())
    }

    /**
     * S57：`AutofillManagerServiceImpl#startSessionLocked(...)`（兼容 A13–A16 12 参 与 A17 13 参）。
     */
    fun buildS57AutofillStartHook(): HookSpec = HookSpec(
        id = "S57_AUTOFILL_START",
        name = "AutofillManagerServiceImpl#startSessionLocked",
        targetClass = CLASS_AUTOFILL_SERVICE_IMPL,
        methodName = "startSessionLocked",
        paramTypes = emptyList(),
        paramResolver = { _, clazz ->
            clazz.declaredMethods
                .filter { it.name == "startSessionLocked" && it.returnType == Long::class.javaPrimitiveType }
                .maxByOrNull { it.parameterCount }
                ?.parameterTypes?.toList()
        },
        mode = HookMode.AFTER,
        successLog = "自动填充会话开始钩子注册成功",
        after = { param ->
            if (hotReloading || !PrefReader.systemPrefs.protectAutofillCredentialSession) return@HookSpec
            if (param.throwable != null) return@HookSpec
            val rawResult = param.result as? Long ?: return@HookSpec
            val sessionId = (rawResult and 0xffff_ffffL).toInt()
            if (sessionId == 0 || sessionId == FAILED_AUTOFILL_SESSION_ID) return@HookSpec
            val manager = param.thisObject ?: return@HookSpec
            val userId = readUserId(manager)
            val providerPkg = readProviderPackage(manager) ?: return@HookSpec
            val added = tracker.startSession(
                key = SessionKey(kind = 1, userId = userId, token = sessionId),
                userId = userId,
                packageName = providerPkg,
                nowElapsedMs = SystemClock.elapsedRealtime(),
            )
            if (added) {
                thawFrozenProviderAsync(providerPkg, userId, THAW_REASON_AUTOFILL)
            }
        }
    )

    /**
     * S58：`AutofillManagerServiceImpl#removeSessionLocked(int)`（A13–A17 签名一致）。
     */
    fun buildS58AutofillEndHook(): HookSpec = HookSpec(
        id = "S58_AUTOFILL_END",
        name = "AutofillManagerServiceImpl#removeSessionLocked",
        targetClass = CLASS_AUTOFILL_SERVICE_IMPL,
        methodName = "removeSessionLocked",
        paramTypes = listOf(Int::class.javaPrimitiveType!!),
        mode = HookMode.AFTER,
        successLog = "自动填充会话结束钩子注册成功",
        after = { param ->
            if (hotReloading) return@HookSpec
            val sessionId = param.args.getOrNull(0) as? Int ?: return@HookSpec
            val manager = param.thisObject ?: return@HookSpec
            val userId = readUserId(manager)
            val removed = tracker.endSession(SessionKey(kind = 1, userId = userId, token = sessionId))
            if (removed != null && PrefReader.systemPrefs.isLog) {
                Logger.info("自动填充会话结束，恢复正常冻结: ${removed.second}(user=${removed.first})")
            }
        }
    )

    /**
     * S59：`CredentialManagerServiceImpl#initiateProviderSessionForRequestLocked(RequestSession, List)`（A14–A17）。
     */
    fun buildS59CredentialStartHook(): HookSpec = HookSpec(
        id = "S59_CREDENTIAL_START",
        name = "CredentialManagerServiceImpl#initiateProviderSessionForRequestLocked",
        targetClass = CLASS_CREDENTIAL_SERVICE_IMPL,
        methodName = "initiateProviderSessionForRequestLocked",
        paramTypes = listOf(CLASS_REQUEST_SESSION, List::class.java),
        paramResolver = { _, clazz ->
            clazz.declaredMethods
                .filter { it.name == "initiateProviderSessionForRequestLocked" }
                .maxByOrNull { it.parameterCount }
                ?.parameterTypes?.toList()
        },
        mode = HookMode.AFTER,
        gate = { VersionGate.isSdkAfter33 },
        successLog = "通行密钥会话开始钩子注册成功",
        after = { param ->
            if (hotReloading || !PrefReader.systemPrefs.protectAutofillCredentialSession) return@HookSpec
            if (param.throwable != null) return@HookSpec
            val providerSession = param.result ?: return@HookSpec
            val manager = param.thisObject ?: return@HookSpec
            val userId = readUserId(manager)
            val providerPkg = readProviderPackage(manager) ?: return@HookSpec
            val token = System.identityHashCode(providerSession)
            val added = tracker.startSession(
                key = SessionKey(kind = 2, userId = userId, token = token),
                userId = userId,
                packageName = providerPkg,
                nowElapsedMs = SystemClock.elapsedRealtime(),
            )
            if (added) {
                thawFrozenProviderAsync(providerPkg, userId, THAW_REASON_CREDENTIAL)
            }
        }
    )

    /**
     * S60：`RequestSession#finishSession(boolean[, int])`（A14 1 参 / A15–A17 2 参）。
     */
    fun buildS60CredentialEndHook(): HookSpec = HookSpec(
        id = "S60_CREDENTIAL_END",
        name = "RequestSession#finishSession",
        targetClass = CLASS_REQUEST_SESSION,
        methodName = "finishSession",
        paramTypes = listOf(Boolean::class.javaPrimitiveType!!),
        paramResolver = { _, clazz ->
            clazz.declaredMethods
                .filter { it.name == "finishSession" }
                .maxByOrNull { it.parameterCount }
                ?.parameterTypes?.toList()
        },
        mode = HookMode.BEFORE,
        gate = { VersionGate.isSdkAfter33 },
        successLog = "通行密钥会话结束钩子注册成功",
        before = { param ->
            if (hotReloading) return@HookSpec
            val session = param.thisObject ?: return@HookSpec
            val userId = readUserId(session)
            val providersMap = try {
                XReflect.getObjectField(session, "mProviders") as? Map<*, *>
            } catch (_: Throwable) {
                null
            } ?: return@HookSpec
            for (providerSession in providersMap.values) {
                if (providerSession == null) continue
                val token = System.identityHashCode(providerSession)
                val removed = tracker.endSession(SessionKey(kind = 2, userId = userId, token = token))
                if (removed != null && PrefReader.systemPrefs.isLog) {
                    Logger.info("通行密钥会话结束，恢复正常冻结: ${removed.second}(user=${removed.first})")
                }
            }
        }
    )

    private fun readUserId(target: Any): Int {
        return try {
            XReflect.getIntField(target, "mUserId")
        } catch (_: Throwable) {
            try {
                (XReflect.callMethod(target, "getUserId") as? Int) ?: AppUidUtils.PRIMARY_USER_ID
            } catch (_: Throwable) {
                AppUidUtils.PRIMARY_USER_ID
            }
        }
    }

    private fun readProviderPackage(manager: Any): String? {
        return try {
            val info = XReflect.getObjectField(manager, "mInfo") ?: return null
            val serviceInfo = XReflect.callMethod(info, "getServiceInfo") as? ServiceInfo ?: return null
            serviceInfo.packageName?.takeIf { it.isNotEmpty() }
        } catch (_: Throwable) {
            null
        }
    }

    private fun thawFrozenProviderAsync(packageName: String, userId: Int, reason: String) {
        if (hotReloading || !SystemState.isGreezeReady) return
        BackgroundMemoryExecutor.post {
            if (hotReloading || !SystemState.isGreezeReady) return@post
            val greeze = SystemState.greezeService ?: return@post
            val uid = resolveUidForUser(packageName, userId) ?: return@post
            if (!AppUidUtils.isManagedAppUid(uid, PrefReader.systemPrefs.freezeDualApp)) return@post
            if (!SystemState.isUidFrozen(uid)) return@post
            val thawed = try {
                XReflect.callMethod(greeze, "thawUid", uid, 1000, reason) == true
            } catch (_: Throwable) {
                false
            }
            if (thawed && PrefReader.systemPrefs.isLog) {
                Logger.info("会话期临时解冻密码/通行密钥提供方: $packageName($uid) [$reason]")
            }
        }
    }

    private fun resolveUidForUser(packageName: String, userId: Int): Int? {
        val ctx = SystemState.systemContext ?: return null
        val token = Binder.clearCallingIdentity()
        val baseUid = try {
            @Suppress("DEPRECATION")
            ctx.packageManager.getApplicationInfo(packageName, 0).uid
        } catch (_: Throwable) {
            -1
        } finally {
            Binder.restoreCallingIdentity(token)
        }
        if (baseUid < AppUidUtils.MIN_APP_ID) return null
        return when (userId) {
            AppUidUtils.PRIMARY_USER_ID -> baseUid
            AppUidUtils.DUAL_APP_USER_ID -> AppUidUtils.dualUidOf(baseUid).takeIf { it > 0 }
            else -> userId * AppUidUtils.PER_USER_RANGE + AppUidUtils.appIdOf(baseUid)
        }
    }
}
