package io.github.univers629.millet

import android.app.Application
import android.util.Log
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import io.github.univers629.millet.core.HookDecisions
import io.github.univers629.millet.core.HookInstallRegistry
import io.github.univers629.millet.core.Logger
import io.github.univers629.millet.core.ModernBridge
import io.github.univers629.millet.core.ModernHookInstaller
import io.github.univers629.millet.core.PrefReader
import io.github.univers629.millet.ipc.MilletIpcContract
import io.github.univers629.millet.ipc.SystemBinderService
import io.github.univers629.millet.powerkeeper.PowerKeeperHooks
import io.github.univers629.millet.powerkeeper.PowerKeeperState
import io.github.univers629.millet.system.BroadcastAndDozeHooks
import io.github.univers629.millet.system.FreezeStatsRecorder
import io.github.univers629.millet.system.ModuleCleanupManager
import io.github.univers629.millet.system.OomRetentionController
import io.github.univers629.millet.system.PostFreezeCompactor
import io.github.univers629.millet.system.SystemHooks
import io.github.univers629.millet.system.SystemState

/**
 * 现代化 Modern LSPosed / LibXposed (API 102) 模块主入口。
 *
 * 规范：
 * 1. 继承 [io.github.libxposed.api.XposedModule]；
 * 2. 由 META-INF/xposed/java_init.list 显式声明；
 * 3. 在 [onSystemServerStarting] 中拦截 system_server（"android"）并注入系统侧 Hook；
 * 4. 在 [onPackageReady] 中拦截 com.miui.powerkeeper 并注入电量与性能侧 Hook；
 * 5. 支持 API 102 热重载：旧一代句柄全部卸载后按原角色重装，免去改一行代码就重启手机。
 */
class ModernHookEntry : XposedModule() {

    override fun onModuleLoaded(param: XposedModuleInterface.ModuleLoadedParam) {
        loadedProcessName = param.processName
        isSystemServerProcess = param.isSystemServer
    }

    override fun onSystemServerStarting(param: XposedModuleInterface.SystemServerStartingParam) {
        val classLoader = param.classLoader
        role = ROLE_SYSTEM_SERVER
        roleClassLoader = classLoader
        bootstrapSystemServer(classLoader, "API 102")
    }

    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        val pkgName = param.packageName
        if (pkgName == SCOPE_POWERKEEPER) {
            val processName = loadedProcessName ?: resolveCurrentProcessName()
            if (!HookDecisions.shouldBootstrapPowerKeeper(pkgName, processName, param.isFirstPackage)) {
                // 不调用 detach()：LSPosed API 102 不会把已 detach 的进程从 runningTargets 移除，
                // 后续自动或手动热重载都会在该子进程上固定报 "The old module has already detached its entry"。
                // 改为标记 ROLE_IGNORED 空载待命，既不安装任何 Hook，也能在热重载时正常收口为 UP_TO_DATE。
                if (role == null) {
                    role = ROLE_IGNORED
                    log(
                        Log.WARN,
                        Logger.TAG,
                        "跳过非主电量与性能进程 (process=${processName ?: "unknown"}, isFirst=${param.isFirstPackage})，保持空载待命"
                    )
                }
                return
            }
            role = ROLE_POWERKEEPER
            roleClassLoader = param.classLoader
            bootstrapPowerKeeper(param.classLoader)
        } else if (pkgName == SCOPE_ANDROID || pkgName == SCOPE_SYSTEM) {
            // 仅当确实位于 system_server 且尚未通过 onSystemServerStarting 装机时才走兜底，
            // 避免 system_server 启动早期重复装机，也避免手动勾选 "android" 时误注入 android:ui。
            if (role == null && isSystemServerProcess && SystemState.greezeService == null) {
                role = ROLE_PACKAGE_SYSTEM
                roleClassLoader = param.classLoader
                bootstrapSystemServer(param.classLoader, "API 102 - PackageReady Fallback")
            } else if (role == null && !isSystemServerProcess) {
                role = ROLE_IGNORED
                log(Log.WARN, Logger.TAG, "跳过非 system_server 的 $pkgName 进程，保持空载待命")
            }
        } else {
            // 静态作用域下 system 同 uid 进程（如 com.android.providers.settings）同样会收到 PackageReady。
            // 仅在尚未确立装机角色时标记空载待命，不调用 detach()，避免影响自身或同进程后续热重载。
            if (role == null) {
                role = ROLE_IGNORED
                log(Log.WARN, Logger.TAG, "模块被注入非目标进程 $pkgName，保持空载待命")
            }
        }
    }

    /**
     * 接受热重载。
     *
     * 只在能确认上一代的装机角色与类加载器时才放行：新一代代码拿不到目标类所在的
     * 类加载器，就无法重装 Hook，此时放弃热重载比留下一个「看似装好、实际为空」
     * 的进程更安全。
     *
     * 传给新一代的只有角色名与类加载器两个框架对象，不携带任何模块类加载器创建的
     * 实例，符合 API 102 对热重载状态的要求。
     */
    override fun onHotReloading(param: XposedModuleInterface.HotReloadingParam): Boolean {
        val savedRole = role
        val currentProc = loadedProcessName ?: resolveCurrentProcessName()
        if (savedRole == ROLE_IGNORED ||
            (savedRole == null && currentProc != null && !HookDecisions.isCoreTargetProcess(currentProc))
        ) {
            param.setSavedInstanceState(arrayOf<Any?>(ROLE_IGNORED, null, null, null, null))
            Logger.onHotReloading()
            return true
        }
        val savedLoader = roleClassLoader
        if (savedRole == null || savedLoader == null) {
            Logger.alwaysWarn("XMillet 热重载：缺少上一代装机上下文，放弃本次热重载，请重启设备")
            return false
        }
        // LibXposed API 102 将 onHotReloading 返回 false 视为热重载失败（status=1 / FAILED）并弹出失败通知，
        // 不再按 Hook 源码指纹拒载自动热重载，统一执行无空窗重装以保持目标进程状态与版本号同步。
        // powerkeeper / App 的注册信息与 PowerKeeper 宿主实例句柄一起带过去（均为宿主或框架对象，不携带模块类实例）：
        // system_server 侧重装后通知客户端重绑新 Binder；powerkeeper 侧保留 MilletPolicy 等启动期构造器句柄，避免热重载后失联。
        val carriedSnapshot = when (savedRole) {
            ROLE_SYSTEM_SERVER, ROLE_PACKAGE_SYSTEM ->
                runCatching { SystemBinderService.exportRegistrationSnapshot() }.getOrNull()
            ROLE_POWERKEEPER -> arrayOf(
                PowerKeeperState.milletPolicyInstance,
                PowerKeeperState.powerKeeperManagerInstance,
                PowerKeeperState.brightScenarioInstance
            )
            else -> null
        }
        val projectedDozePkgs = when (savedRole) {
            ROLE_SYSTEM_SERVER, ROLE_PACKAGE_SYSTEM ->
                runCatching { BroadcastAndDozeHooks.snapshotProjectedMessageDozePackages() }.getOrNull()
            else -> null
        }
        val carriedCompactHandle = when (savedRole) {
            ROLE_SYSTEM_SERVER, ROLE_PACKAGE_SYSTEM -> PostFreezeCompactor.exportHostHandle()
            else -> null
        }
        param.setSavedInstanceState(
            arrayOf<Any?>(savedRole, savedLoader, carriedSnapshot, projectedDozePkgs, carriedCompactHandle)
        )
        Logger.alwaysWarn("XMillet 热重载：接受重装请求（$savedRole）")

        when (savedRole) {
            ROLE_SYSTEM_SERVER, ROLE_PACKAGE_SYSTEM -> SystemHooks.onHotReloading()
            ROLE_POWERKEEPER -> try { PowerKeeperHooks.onHotReloading() } catch (_: Throwable) {}
        }
        ModernHookInstaller.clearTrackedHandles()
        Logger.onHotReloading()
        return true
    }

    override fun onHotReloaded(param: XposedModuleInterface.HotReloadedParam) {
        loadedProcessName = param.processName
        val saved = param.savedInstanceState as? Array<*>
        val savedRole = saved?.getOrNull(0) as? String
        val savedLoader = saved?.getOrNull(1) as? ClassLoader
        val carriedSnapshot = saved?.getOrNull(2) as? Array<*>
        val carriedProjectedDoze = saved?.getOrNull(3) as? Array<*>
        val carriedCompactHandle = saved?.getOrNull(4)

        // 新一代代码有全新的静态字段，这里必须先挂上模块实例，
        // 否则它之前的日志会落在「模块实例为 null」的空档里丢掉。
        ModernBridge.xposedModule = this
        HookInstallRegistry.clear()

        if (savedRole == ROLE_IGNORED) {
            role = ROLE_IGNORED
            roleClassLoader = null
            for (handle in param.oldHookHandles) {
                try { handle.unhook() } catch (_: Throwable) {}
            }
            return
        }

        if (savedRole == null || savedLoader == null) {
            var removed = 0
            for (handle in param.oldHookHandles) {
                if (runCatching { handle.unhook() }.isSuccess) removed++
            }
            Logger.alwaysWarn("XMillet 热重载：已卸载 $removed 个旧 Hook，但没有可复用的类加载器，需重启设备恢复")
            return
        }

        role = savedRole
        roleClassLoader = savedLoader
        ModernHookInstaller.beginHotReloadSession()
        try {
            when (savedRole) {
                ROLE_SYSTEM_SERVER, ROLE_PACKAGE_SYSTEM -> {
                    // 先把框架服务句柄拿回来，否则新一代的闸门会因为 isGreezeReady=false 全部放行
                    val servicesReady = SystemState.reacquireFrameworkServices()
                    Logger.alwaysWarn(
                        "XMillet 热重载：greeze=${SystemState.greezeService != null}, " +
                            "aurogon=${SystemState.aurogonService != null}, " +
                            "doze=${SystemState.deviceIdleController != null}"
                    )
                    if (!servicesReady) {
                        Logger.alwaysWarn("XMillet 热重载：未能重新获取 Greezer 服务，Hook 会装上但闸门保持放行，请重启设备")
                    }
                    BroadcastAndDozeHooks.restoreProjectedMessageDozePackages(carriedProjectedDoze)
                    PostFreezeCompactor.restoreHostHandle(carriedCompactHandle)
                    bootstrapSystemServer(savedLoader, "热重载")
                    // 热重载会清空进程缓存，主动从 AMS 回填在跑应用，避免 ANR 屏蔽、OOM 护命与冻结后压缩失效
                    val reseeded = try { SystemState.reseedProcessCacheFromAms() } catch (_: Throwable) { 0 }
                    if (reseeded > 0) {
                        Logger.alwaysWarn("XMillet 热重载：已回填 $reseeded 个在跑进程缓存")
                    }
                    // 热重载不会重放启动期构造器/onStart 钩子，主动补齐内存名单、OOM 冻结追踪与深睡网络可达投射
                    try { SystemState.syncMessageAppsToAurogon() } catch (_: Throwable) {}
                    try { BroadcastAndDozeHooks.scheduleMessageDozeSync() } catch (_: Throwable) {}
                    try { SystemState.syncDualAppSupportToAurogon(PrefReader.systemPrefs.freezeDualApp) } catch (_: Throwable) {}
                    try { SystemState.syncUserWhiteListToListAppsManager() } catch (_: Throwable) {}
                    try {
                        SystemState.syncCloudFrozenWhiteListToListAppsManager(
                            PrefReader.systemPrefs.blockCloudFrozenWhitelist
                        )
                    } catch (_: Throwable) {}
                    try { OomRetentionController.onHotReloaded(PrefReader.systemPrefs) } catch (_: Throwable) {}
                    try { SystemBinderService.restoreRegistrationSnapshot(carriedSnapshot) } catch (_: Throwable) {}
                }
                ROLE_POWERKEEPER -> {
                    PowerKeeperState.reacquireApplicationContext()
                    PowerKeeperState.restoreHostHandles(carriedSnapshot)
                    bootstrapPowerKeeper(savedLoader)
                    try { PowerKeeperState.applyMessageAndWhiteLists() } catch (_: Throwable) {}
                    try { PowerKeeperState.syncDualAppSupport(PrefReader.powerKeeperPrefs.freezeDualApp) } catch (_: Throwable) {}
                    try { PowerKeeperState.syncFastScreenOffFreeze(true) } catch (_: Throwable) {}
                }
                else -> Logger.alwaysWarn("XMillet 热重载：未知装机角色 $savedRole，跳过重装")
            }
        } catch (t: Throwable) {
            Logger.error("XMillet 热重载重装失败（$savedRole）: ${t.message}", t)
        } finally {
            // 新一代按 id 原子替换同点位后，再摘掉不再安装的过时旧句柄，消除中间空窗期
            val staleRemoved = ModernHookInstaller.finishHotReloadSession(param.oldHookHandles)
            Logger.alwaysWarn(
                "XMillet 热重载：按 $savedRole 无空窗重装完成（旧句柄 ${param.oldHookHandles.size} 个，清理过时句柄 $staleRemoved 个）"
            )
        }
    }

    /** system_server 侧装配：Binder 通道 → 配置快照 → 日志轮转 → 全部 Hook。 */
    private fun bootstrapSystemServer(classLoader: ClassLoader, scene: String) {
        ModernBridge.xposedModule = this
        try {
            // 1. 注册 system_server 侧跨进程 Binder 服务端实例
            SystemBinderService.registerToChannel(MilletIpcContract.BINDER_KEY_SYSTEM)

            // 2. 初始化并加载 system_server 侧配置快照，冷启动轮转本地日志文件并恢复墓碑统计
            PrefReader.initSystemPrefs(this)
            Logger.initSystemLogRotation(rotateExisting = scene != "热重载")
            FreezeStatsRecorder.init()

            // 3. 输出装配启动标志日志
            Logger.alwaysWarn("开始XMillet Modern Hook [$scene]")
            logPrefsSelfCheck("system_server")

            // 4. 安装 system_server 侧全部安装点
            SystemHooks.installAllModern(this, classLoader)

            // 5. 热重载会摘掉广播接收器，重装后立刻补回来，避免亮灭屏、充电与卸载清理事件断链，并触发旧键迁移
            SystemState.systemContext?.let { ctx ->
                val activePrefs = PrefReader.systemPrefs
                try { BroadcastAndDozeHooks.registerScreenStatusReceiver(ctx) } catch (_: Throwable) {}
                try { BroadcastAndDozeHooks.updateBatteryObservation(activePrefs.isLog || activePrefs.batteryChangeObserve) } catch (_: Throwable) {}
                try { FreezeStatsRecorder.registerScreenReceiver(ctx) } catch (_: Throwable) {}
                try { ModuleCleanupManager.registerUninstallReceiver(ctx) } catch (_: Throwable) {}
                try { ModuleCleanupManager.scheduleLegacyMigration(ctx) } catch (_: Throwable) {}
            }
        } catch (t: Throwable) {
            Logger.error("Modern Hook bootstrapSystemServer Failure [$scene]: ${t.message}", t)
        }
    }

    /** com.miui.powerkeeper 侧装配：类加载器与配置快照 → 全部 Hook。 */
    private fun bootstrapPowerKeeper(classLoader: ClassLoader) {
        ModernBridge.xposedModule = this
        try {
            // 1. 记录 powerkeeper 类加载器并加载配置快照
            PowerKeeperState.appClassLoader = classLoader
            PrefReader.initPowerKeeperPrefs(this)
            logPrefsSelfCheck("powerkeeper")

            // 2. 安装 com.miui.powerkeeper 侧全部安装点
            PowerKeeperHooks.installAllModern(this, classLoader)

            // 3. 补回 system_server 链路（P1 只在应用启动时触发一次，热重载后必须重连）
            PowerKeeperHooks.ensureBinderLink()

            // 3.1 插电状态纠正：热重载时若标志已置为「暂停新冻结」，则纠正回可冻结状态
            try { PowerKeeperHooks.healChargingFreezeGate() } catch (_: Throwable) {}
        } catch (t: Throwable) {
            Logger.error("Modern Hook bootstrapPowerKeeper Failure: ${t.message}", t)
        }
    }

    /**
     * 配置读取自检：Hook 进程到底有没有读到 App 写入的 `Settings.xml`。
     *
     * Hook 进程读不到 App 写入的配置时，开关会退回默认值而不生效。
     * 每次装配打一行真实读数，让这类问题在日志里一眼可辨。
     */
    private fun logPrefsSelfCheck(scene: String) {
        try {
            val prefs = PrefReader.activePrefs()
            Logger.alwaysWarn(
                "配置自检[$scene]: isLog=${prefs.isLog}, simplifyLog=${prefs.simplifyLog}, " +
                    "disableKill=${prefs.disableKill}, disableCharge=${prefs.disableCharge}, " +
                    "blockCloudDoze=${prefs.blockCloudDozeWhitelist}, " +
                    "blockCloudFrozen=${prefs.blockCloudFrozenWhitelist}, " +
                    "freezeStats=${prefs.freezeStats}, " +
                    "enableDoze=${prefs.enableDoze}, " +
                    "messageAppSet=${prefs.messageAppSet.size}, " +
                    "whiteAppSet=${prefs.whiteAppSet.size}, ignoreNetworkWake=${prefs.ignoreNetworkWakeSet.size}"
            )
        } catch (t: Throwable) {
            Logger.error("配置自检失败[$scene]: ${t.message}", t)
        }
    }

    companion object {
        const val SCOPE_ANDROID = "android"
        const val SCOPE_SYSTEM = "system"
        const val SCOPE_POWERKEEPER = "com.miui.powerkeeper"

        private const val ROLE_SYSTEM_SERVER = "system_server"
        private const val ROLE_PACKAGE_SYSTEM = "package_system"
        private const val ROLE_POWERKEEPER = "powerkeeper"
        private const val ROLE_IGNORED = "ignored"

        /**
         * 已装机角色与目标类加载器。
         *
         * 由旧一代代码在 [onHotReloading] 中读取并转交给新一代；新一代在
         * [onHotReloaded] 重新赋值，保证连续多次热重载也能拿到上下文。
         */
        @Volatile
        private var role: String? = null

        @Volatile
        private var roleClassLoader: ClassLoader? = null

        @Volatile
        private var loadedProcessName: String? = null

        @Volatile
        private var isSystemServerProcess: Boolean = false

        private fun resolveCurrentProcessName(): String? =
            runCatching { Application.getProcessName() }.getOrNull()?.takeIf { it.isNotBlank() }
    }
}
