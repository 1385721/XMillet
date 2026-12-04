package io.github.univers629.millet.system

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Binder
import android.os.SystemClock
import io.github.univers629.millet.core.ActiveImeTracker
import io.github.univers629.millet.core.AppUidUtils
import io.github.univers629.millet.core.BackgroundServiceWakePolicy
import io.github.univers629.millet.core.BuiltinProtect
import io.github.univers629.millet.core.HookMode
import io.github.univers629.millet.core.HookSpec
import io.github.univers629.millet.core.Logger
import io.github.univers629.millet.core.PrefReader
import java.util.concurrent.ConcurrentHashMap

/**
 * 后台第三方跨包 `Service` 互拉源头拦截（`S49_START_SERVICE` / `S50_BIND_SERVICE`）。
 *
 * 在 `ActiveServices#startServiceLocked` 与 `ActiveServices#bindServiceLocked` 入口处，
 * 仅对「已确认处于后台的第三方非核心调用方」发往「已处于官方冻结态的非豁免托管目标」的
 * 普通跨包服务调用执行静默拦截（分别返回 `null` / `0`），在唤醒链源头阻断全家桶互拉，
 * 不抛异常、不干扰前台应用/系统核心/推送通道/前台服务启动与 URI 授权传递。
 */
object BackgroundServiceWakeGate {

    private const val CLASS_ACTIVE_SERVICES = "com.android.server.am.ActiveServices"
    private const val MAX_CACHE_ENTRIES = 256
    private const val LOG_THROTTLE_MS = 60_000L

    private const val URI_GRANT_FLAGS =
        Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
            Intent.FLAG_GRANT_PREFIX_URI_PERMISSION

    private val systemPackageCache = ConcurrentHashMap<String, Boolean>()
    private val blockLogAt = ConcurrentHashMap<String, Long>()

    fun onHotReloading() {
        systemPackageCache.clear()
        blockLogAt.clear()
    }

    /**
     * S49：`ActiveServices#startServiceLocked`（兼容 Android 13 11 参 与 Android 14–17 14 参）。
     */
    fun buildS49StartServiceHook(): HookSpec = HookSpec(
        id = "S49_START_SERVICE",
        name = "ActiveServices#startServiceLocked",
        targetClass = CLASS_ACTIVE_SERVICES,
        methodName = "startServiceLocked",
        paramTypes = emptyList(),
        paramResolver = { _, clazz ->
            clazz.declaredMethods
                .filter { method ->
                    method.name == "startServiceLocked" &&
                        method.parameterCount >= 11 &&
                        method.parameterTypes[1] == Intent::class.java &&
                        method.parameterTypes[4] == Int::class.javaPrimitiveType &&
                        method.parameterTypes[5] == Boolean::class.javaPrimitiveType &&
                        method.parameterTypes[6] == String::class.java &&
                        method.parameterTypes[8] == Int::class.javaPrimitiveType
                }
                .maxByOrNull { it.parameterCount }
                ?.parameterTypes?.toList()
        },
        mode = HookMode.BEFORE,
        successLog = "后台跨包 startService 拦截钩子注册成功",
        before = { param ->
            val prefs = PrefReader.systemPrefs
            if (!prefs.blockBgServiceWake || !SystemState.isGreezeReady || SystemState.greezeService == null) {
                return@HookSpec
            }
            val intent = param.args.getOrNull(1) as? Intent ?: return@HookSpec
            val callingUid = (param.args.getOrNull(4) as? Int) ?: return@HookSpec
            val fgRequired = (param.args.getOrNull(5) as? Boolean) ?: true
            val callingPackage = param.args.getOrNull(6) as? String
            val userId = (param.args.getOrNull(8) as? Int) ?: AppUidUtils.userIdOf(callingUid)

            if (shouldBlockServiceCall(
                    op = "startService",
                    intent = intent,
                    callingUid = callingUid,
                    callingPackage = callingPackage,
                    fgRequired = fgRequired,
                    userId = userId,
                )
            ) {
                param.result = null
            }
        }
    )

    /**
     * S50：`ActiveServices#bindServiceLocked`（兼容 Android 13 12 参 与 Android 14–17 13 参）。
     */
    fun buildS50BindServiceHook(): HookSpec = HookSpec(
        id = "S50_BIND_SERVICE",
        name = "ActiveServices#bindServiceLocked",
        targetClass = CLASS_ACTIVE_SERVICES,
        methodName = "bindServiceLocked",
        paramTypes = emptyList(),
        paramResolver = { _, clazz ->
            clazz.declaredMethods
                .filter { method ->
                    method.name == "bindServiceLocked" &&
                        method.parameterCount >= 12 &&
                        method.parameterTypes[2] == Intent::class.java &&
                        method.parameterTypes[method.parameterCount - 2] == String::class.java &&
                        method.parameterTypes[method.parameterCount - 1] == Int::class.javaPrimitiveType
                }
                .maxByOrNull { it.parameterCount }
                ?.parameterTypes?.toList()
        },
        mode = HookMode.BEFORE,
        successLog = "后台跨包 bindService 拦截钩子注册成功",
        before = { param ->
            val prefs = PrefReader.systemPrefs
            if (!prefs.blockBgServiceWake || !SystemState.isGreezeReady || SystemState.greezeService == null) {
                return@HookSpec
            }
            val args = param.args
            val intent = args.getOrNull(2) as? Intent ?: return@HookSpec
            val callingPackage = args.getOrNull(args.size - 2) as? String
            val callingUid = Binder.getCallingUid()
            val userId = (args.getOrNull(args.size - 1) as? Int) ?: AppUidUtils.userIdOf(callingUid)

            if (shouldBlockServiceCall(
                    op = "bindService",
                    intent = intent,
                    callingUid = callingUid,
                    callingPackage = callingPackage,
                    fgRequired = false,
                    userId = userId,
                )
            ) {
                param.result = 0
            }
        }
    )

    private fun shouldBlockServiceCall(
        op: String,
        intent: Intent,
        callingUid: Int,
        callingPackage: String?,
        fgRequired: Boolean,
        userId: Int,
    ): Boolean {
        val prefs = PrefReader.systemPrefs
        if (!prefs.blockBgServiceWake || fgRequired) return false
        if (callingUid < BackgroundServiceWakePolicy.FIRST_APPLICATION_UID) return false
        if (callingPackage.isNullOrEmpty()) return false
        if (BackgroundServiceWakePolicy.isTrustedCallerPackage(callingPackage)) return false

        val targetPkg = intent.component?.packageName ?: intent.`package` ?: return false
        if (targetPkg == callingPackage) return false

        val hasUriGrantOrData = intent.data != null ||
            intent.clipData != null ||
            intent.selector != null ||
            (intent.flags and URI_GRANT_FLAGS) != 0
        if (hasUriGrantOrData) return false

        // 仅在调用方明确处于后台时拦截；前台与未知态一律放行
        val callerConfirmedBg = ForegroundState.isForeground(callingPackage) == false &&
            SystemState.lastToFrontPackage != callingPackage &&
            !SystemState.isUidGreezeForegroundForThaw(callingUid)
        if (!callerConfirmedBg) return false

        val callerIsSystem = isSystemOrProtectedCaller(callingPackage, callingUid)
        if (callerIsSystem) return false

        // 只关心处于官方冻结态的托管目标，避免在 AMS 锁内做无关 PM 查询
        val effectiveUserId = if (userId >= 0) userId else AppUidUtils.userIdOf(callingUid)
        val targetUid = findFrozenUidForPackage(targetPkg, effectiveUserId, prefs.freezeDualApp)
            ?: return false

        val targetPackages = SystemState.resolvePackagesForUid(targetUid, targetPkg)
        val targetIsSystem = isSystemPackageCached(targetPkg) ||
            targetPackages.any { it in BuiltinProtect.FREEZE_EXEMPT_PACKAGES }
        if (targetIsSystem) return false
        val suppressed = AppUidUtils.containsAnyPolicyTarget(prefs.blockThawSet, targetPackages, targetUid)
        val isActiveMessage = !suppressed &&
            AppUidUtils.containsAnyPolicyTarget(prefs.messageAppSet, targetPackages, targetUid)
        val targetIsActiveIme = ActiveImeTracker.isProtectedSystemServiceApp(
            SystemState.systemContext, targetPkg, prefs, targetUid,
        )
        val targetIsExempt = AppUidUtils.containsAnyPolicyTarget(prefs.whiteAppSet, targetPackages, targetUid) ||
            isActiveMessage ||
            targetIsActiveIme ||
            targetPackages.any { SystemState.isActiveLiveWallpaper(targetUid, it) }

        val blocked = BackgroundServiceWakePolicy.shouldBlockCrossAppServiceCall(
            enabled = prefs.blockBgServiceWake,
            fgRequired = fgRequired,
            hasUriGrantOrData = hasUriGrantOrData,
            callerUid = callingUid,
            callerPackage = callingPackage,
            callerIsSystemOrCore = callerIsSystem,
            callerIsConfirmedBackground = callerConfirmedBg,
            targetUid = targetUid,
            targetIsSystemOrCore = targetIsSystem,
            targetIsFrozen = true,
            targetIsExempt = targetIsExempt,
        )
        if (blocked && prefs.isLog) {
            logBlockedThrottled(op, callingPackage, targetPkg, targetUid)
        }
        return blocked
    }

    private fun findFrozenUidForPackage(
        targetPkg: String,
        effectiveUserId: Int,
        includeDualApp: Boolean,
    ): Int? {
        val frozenUids = SystemState.getFrozenUidsArray()
        if (frozenUids.isEmpty()) return null
        for (uid in frozenUids) {
            if (!AppUidUtils.isManagedAppUid(uid, includeDualApp)) continue
            if (AppUidUtils.userIdOf(uid) != effectiveUserId) continue
            val pkgs = SystemState.resolvePackagesForUid(uid, null)
            if (targetPkg in pkgs) return uid
        }
        return null
    }

    private fun isSystemOrProtectedCaller(pkg: String, uid: Int): Boolean {
        if (BackgroundServiceWakePolicy.isTrustedCallerPackage(pkg)) return true
        if (pkg in BuiltinProtect.FREEZE_EXEMPT_PACKAGES) return true
        if (ActiveImeTracker.isProtectedSystemServiceApp(
                SystemState.systemContext, pkg, PrefReader.systemPrefs, uid,
            )
        ) return true
        return isSystemPackageCached(pkg)
    }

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

    private fun logBlockedThrottled(op: String, callerPkg: String, targetPkg: String, targetUid: Int) {
        val key = "$op:$callerPkg->$targetPkg#$targetUid"
        val now = SystemClock.uptimeMillis()
        val last = blockLogAt[key]
        if (last == null || now - last !in 0..LOG_THROTTLE_MS) {
            if (blockLogAt.size >= MAX_CACHE_ENTRIES && !blockLogAt.containsKey(key)) {
                blockLogAt.clear()
            }
            blockLogAt[key] = now
            Logger.info("拦截后台跨包 $op: $callerPkg -> 冻结目标 $targetPkg($targetUid)（60 秒内同链路不再重复记录）")
        }
    }
}
