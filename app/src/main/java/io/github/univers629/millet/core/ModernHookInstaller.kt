package io.github.univers629.millet.core

import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Executable
import java.lang.reflect.Method
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 基于现代化 LibXposed API 102 的 Hook 安装引擎。
 */
object ModernHookInstaller {

    private val installedHandles = CopyOnWriteArrayList<XposedInterface.HookHandle>()
    private val deoptimizedCallers = java.util.Collections.newSetFromMap(
        java.util.concurrent.ConcurrentHashMap<Executable, Boolean>()
    )

    @Volatile
    private var activeSessionInstalled: MutableSet<Pair<String?, Executable>>? = null

    /**
     * 开启一次热重载安装记账会话，收集本轮重新挂载的 `(id, executable)` 以便对旧句柄做无空窗原子替换。
     */
    fun beginHotReloadSession() {
        installedHandles.clear()
        deoptimizedCallers.clear()
        activeSessionInstalled = HashSet()
    }

    /**
     * 热重载卸载旧代前释放本代句柄表引用（不在此处 unhook，由新一代 `finishHotReloadSession` 原子替换）。
     */
    fun clearTrackedHandles() {
        installedHandles.clear()
        deoptimizedCallers.clear()
    }

    /**
     * 卸载自清理时摘除本代已安装的全部 Hook 句柄，配合 `XposedModule#detach()` 释放类加载器可达路径。
     */
    fun unhookAll(): Int {
        val snapshot = installedHandles.toList()
        installedHandles.clear()
        var removed = 0
        for (handle in snapshot) {
            if (runCatching { handle.unhook() }.isSuccess) {
                removed++
            }
        }
        return removed
    }

    /**
     * 结束热重载安装会话：未被新一轮覆盖到的过时旧句柄（例如门控变化或宿主缺失）统一卸载，其余已由 `setId` 原子替换。
     */
    fun finishHotReloadSession(oldHandles: List<XposedInterface.HookHandle>): Int {
        val installed = activeSessionInstalled
        activeSessionInstalled = null
        var removed = 0
        for (handle in oldHandles) {
            val handleId = runCatching { handle.id }.getOrNull()
            val stillReplaced = installed != null && handleId != null &&
                (handleId to handle.executable) in installed
            if (!stillReplaced && runCatching { handle.unhook() }.isSuccess) {
                removed++
            }
        }
        return removed
    }

    /**
     * 按顺序批量安装声明式 Hook 列表。
     */
    fun installAll(xposed: XposedInterface, classLoader: ClassLoader, specs: List<HookSpec>) {
        for (spec in specs) {
            install(xposed, classLoader, spec)
        }
    }

    /**
     * 安装单个 HookSpec。
     * @return 是否实际安装成功
     */
    fun install(xposed: XposedInterface, classLoader: ClassLoader, spec: HookSpec): Boolean {
        val allowed = try {
            spec.gate()
        } catch (t: Throwable) {
            Logger.error("gate check [${spec.id}:${spec.name}] failed", t)
            false
        }
        if (!allowed) {
            HookInstallRegistry.record(spec.id, spec.name, HookInstallRegistry.State.SKIPPED_GATED)
            return false
        }

        return try {
            val clazz = XReflect.findClassIfExists(spec.targetClass, classLoader)
                ?: throw ClassNotFoundException("Target class not found: ${spec.targetClass}")

            val rawParams = spec.paramResolver?.invoke(classLoader, clazz) ?: spec.paramTypes
            val resolvedClasses = Array(rawParams.size) { index ->
                resolveParamClass(rawParams[index], classLoader)
            }

            val executable: Executable = if (spec.methodName == null) {
                XReflect.findConstructorExact(clazz, *resolvedClasses)
            } else {
                XReflect.findMethodExact(clazz, spec.methodName, *resolvedClasses)
            }

            val builder = xposed.hook(executable)
                .setPriority(spec.priority)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            // API 102 起支持 Hook 编号：热重载时框架按编号把旧句柄交给新代码，
            // 同名编号再挂载会原子替换，避免同一个点位叠出两层回调。
            if (xposed.apiVersion >= XposedInterface.API_102) {
                builder.setId(spec.id)
            }
            val handle = builder.intercept(buildHooker(spec))
            installedHandles.add(handle)
            activeSessionInstalled?.add(spec.id to executable)

            // 目标方法可能已被 JIT 内联进调用方，反优化目标方法及显式声明的热点调用方，避免「已安装但不触发」。
            deoptimizeTarget(xposed, executable, spec.id)
            if (spec.deoptimizeCallers.isNotEmpty()) {
                deoptimizeCallers(xposed, classLoader, spec.deoptimizeCallers, spec.id)
            }

            if (!spec.successLog.isNullOrEmpty()) {
                Logger.alwaysWarn(spec.successLog)
            }
            HookInstallRegistry.record(spec.id, spec.name, HookInstallRegistry.State.INSTALLED)
            true
        } catch (t: Throwable) {
            Logger.error("install ${spec.id}(${spec.name}) failed", t)
            if (!spec.failureHint.isNullOrEmpty()) {
                Logger.alwaysWarn(spec.failureHint)
            }
            HookInstallRegistry.record(
                spec.id,
                spec.name,
                HookInstallRegistry.State.FAILED,
                t.javaClass.simpleName
            )
            false
        }
    }

    /**
     * 动态扫描目标类的 declaredMethods 并挂载拦截（专用于 S19 AnrHelper）。
     */
    fun installDeclaredMethods(
        xposed: XposedInterface,
        id: String,
        name: String,
        classLoader: ClassLoader,
        targetClassName: String,
        methodFilter: (Method) -> Boolean,
        hookBuilder: (Method) -> ((UnifiedHookParam) -> Unit)?
    ): Int {
        var hookedCount = 0
        try {
            val clazz = XReflect.findClassIfExists(targetClassName, classLoader)
                ?: throw ClassNotFoundException("Target class not found: $targetClassName")

            for (method in clazz.declaredMethods) {
                if (!methodFilter(method)) continue
                val beforeHandler = hookBuilder(method) ?: continue

                try {
                    val builder = xposed.hook(method)
                        .setPriority(XposedInterface.PRIORITY_DEFAULT)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    val sigKey = method.parameterTypes.joinToString(",") { it.simpleName }
                    val hookId = "$id#${method.name}#$sigKey"
                    if (xposed.apiVersion >= XposedInterface.API_102) {
                        builder.setId(hookId)
                    }
                    val handle = builder.intercept(object : XposedInterface.Hooker {
                            override fun intercept(chain: XposedInterface.Chain): Any? {
                                val param = UnifiedHookParamImpl(
                                    thisObject = chain.thisObject,
                                    args = chain.args.toTypedArray(),
                                    method = chain.executable,
                                    originalInvoker = { chain.proceed() }
                                )
                                try {
                                    beforeHandler(param)
                                } catch (t: Throwable) {
                                    Logger.error("before callback [$id:${method.name}] error", t)
                                }
                                if (param.isSkipped) {
                                    return param.result
                                }
                                return chain.proceed()
                            }
                        })
                    installedHandles.add(handle)
                    activeSessionInstalled?.add(hookId to method)
                    deoptimizeTarget(xposed, method, hookId)
                    hookedCount++
                } catch (inner: Throwable) {
                    Logger.error("install [$id:${method.name}] overload failed", inner)
                }
            }
        } catch (t: Throwable) {
            Logger.error("install $id($name) failed", t)
        }
        // S19 这类「扫一遍 declaredMethods 逐个挂」的入口，只要命中过一个方法就算该点位装机成功，
        // 具体挂载数量写进 detail 供诊断弹窗展示。
        HookInstallRegistry.record(
            id,
            name,
            if (hookedCount > 0) HookInstallRegistry.State.INSTALLED else HookInstallRegistry.State.FAILED,
            if (hookedCount > 0) "${hookedCount} methods" else "no method matched"
        )
        return hookedCount
    }

    /**
     * 对运行期拿到的实例方法挂载拦截（用于服务 Binder 实例上的方法，如 ConnectivityService#handleDestroyFrozenSockets）。
     */
    fun installOnExecutable(
        xposed: XposedInterface,
        id: String,
        name: String,
        executable: Executable,
        beforeHandler: (UnifiedHookParam) -> Unit
    ): Boolean {
        return try {
            val builder = xposed.hook(executable)
                .setPriority(XposedInterface.PRIORITY_DEFAULT)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            if (xposed.apiVersion >= XposedInterface.API_102) {
                builder.setId(id)
            }
            val handle = builder.intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    val param = UnifiedHookParamImpl(
                        thisObject = chain.thisObject,
                        args = chain.args.toTypedArray(),
                        method = chain.executable,
                        originalInvoker = { chain.proceed() }
                    )
                    try {
                        beforeHandler(param)
                    } catch (t: Throwable) {
                        Logger.error("before callback [$id:${executable.name}] error", t)
                    }
                    if (param.isSkipped) {
                        return param.result
                    }
                    return chain.proceed()
                }
            })
            installedHandles.add(handle)
            activeSessionInstalled?.add(id to executable)
            deoptimizeTarget(xposed, executable, id)
            HookInstallRegistry.record(id, name, HookInstallRegistry.State.INSTALLED)
            true
        } catch (t: Throwable) {
            Logger.error("install $id($name) failed", t)
            HookInstallRegistry.record(id, name, HookInstallRegistry.State.FAILED, t.javaClass.simpleName)
            false
        }
    }

    /**
     * 反优化目标方法。
     *
     * 系统框架里的热点方法很容易被 JIT 内联进调用方，此时方法入口不再被走到，
     * 钩子会呈现「已安装但永不触发」的假成功。API 102 起提供 deoptimize，
     * 老框架或反优化失败时只降级为调试日志，不影响装机结果。
     */
    private fun deoptimizeTarget(xposed: XposedInterface, executable: Executable, tag: String) {
        if (xposed.apiVersion < XposedInterface.API_102) return
        try {
            val deoptimized = xposed.deoptimize(executable)
            Logger.debug("deoptimize $tag -> $deoptimized")
        } catch (t: Throwable) {
            Logger.debug("deoptimize $tag failed: ${t.javaClass.simpleName}")
        }
    }

    /**
     * 反优化已知热点调用方方法，防止短小的被勾目标已被 ART AOT 内联进调用方方法体中。
     * 按 [Executable] 去重，缺失类或方法静默跳过，不影响主 Hook 装机结果。
     */
    private fun deoptimizeCallers(
        xposed: XposedInterface,
        classLoader: ClassLoader,
        callers: List<DeoptimizeTarget>,
        tag: String,
    ) {
        if (xposed.apiVersion < XposedInterface.API_102) return
        for (target in callers) {
            val clazz = XReflect.findClassIfExists(target.className, classLoader) ?: continue
            val methods = runCatching {
                clazz.declaredMethods.filter { it.name == target.methodName }
            }.getOrNull().orEmpty()
            for (method in methods) {
                if (!deoptimizedCallers.add(method)) continue
                try {
                    val ok = xposed.deoptimize(method)
                    Logger.debug("deoptimize caller $tag -> ${target.className}#${target.methodName}: $ok")
                } catch (t: Throwable) {
                    Logger.debug(
                        "deoptimize caller $tag -> ${target.className}#${target.methodName} failed: ${t.javaClass.simpleName}"
                    )
                }
            }
        }
    }

    private fun resolveParamClass(raw: Any, classLoader: ClassLoader): Class<*> {
        return when (raw) {
            is Class<*> -> raw
            is String -> XReflect.findClass(raw, classLoader)
            else -> throw IllegalArgumentException("Unsupported param type descriptor: $raw")
        }
    }

    private fun buildHooker(spec: HookSpec): XposedInterface.Hooker {
        return object : XposedInterface.Hooker {
            override fun intercept(chain: XposedInterface.Chain): Any? {
                when (spec.mode) {
                    HookMode.REPLACE -> {
                        var proceeded = false
                        var proceedResult: Any? = null
                        var proceedThrowable: Throwable? = null
                        val param = UnifiedHookParamImpl(
                            thisObject = chain.thisObject,
                            args = chain.args.toTypedArray(),
                            method = chain.executable,
                            originalInvoker = {
                                proceeded = true
                                try {
                                    chain.proceed().also { proceedResult = it }
                                } catch (t: Throwable) {
                                    proceedThrowable = t
                                    throw t
                                }
                            }
                        )
                        val replacer = spec.replace ?: return chain.proceed()
                        return try {
                            replacer(param)
                        } catch (t: Throwable) {
                            if (proceedThrowable != null && t === proceedThrowable) {
                                throw t
                            }
                            Logger.error("replace callback [${spec.id}:${spec.name}] error", t)
                            if (proceeded) {
                                proceedThrowable?.let { throw it }
                                proceedResult
                            } else {
                                chain.proceed()
                            }
                        }
                    }

                    HookMode.BEFORE -> {
                        // 优化 #2：纯透传点位（未声明 before 回调）直接 proceed，
                        // 省掉 List→Array 转换 + 原始参数拷贝两次分配。
                        val before = spec.before
                        if (before == null) {
                            return chain.proceed()
                        }
                        val origArgs = chain.args.toTypedArray()
                        val param = UnifiedHookParamImpl(
                            thisObject = chain.thisObject,
                            args = origArgs.copyOf(),
                            method = chain.executable,
                            originalInvoker = { chain.proceed() }
                        )
                        try {
                            before.invoke(param)
                        } catch (t: Throwable) {
                            Logger.error("before callback [${spec.id}:${spec.name}] error", t)
                        }
                        if (param.isSkipped) {
                            return param.result
                        }
                        return if (!param.args.contentEquals(origArgs)) {
                            chain.proceed(param.args)
                        } else {
                            chain.proceed()
                        }
                    }

                    HookMode.AFTER -> {
                        val result = chain.proceed()
                        val param = UnifiedHookParamImpl(
                            thisObject = chain.thisObject,
                            args = chain.args.toTypedArray(),
                            method = chain.executable,
                            originalInvoker = { chain.proceed() }
                        )
                        param.setResultInternal(result)
                        try {
                            spec.after?.invoke(param)
                        } catch (t: Throwable) {
                            Logger.error("after callback [${spec.id}:${spec.name}] error", t)
                        }
                        return param.result
                    }

                    HookMode.BEFORE_AND_AFTER -> {
                        val before = spec.before
                        val after = spec.after
                        // 优化 #2：before 与 after 都为空时纯透传，省掉两次数组分配。
                        if (before == null && after == null) {
                            return chain.proceed()
                        }
                        val origArgs = chain.args.toTypedArray()
                        val param = UnifiedHookParamImpl(
                            thisObject = chain.thisObject,
                            args = origArgs.copyOf(),
                            method = chain.executable,
                            originalInvoker = { chain.proceed() }
                        )
                        try {
                            before?.invoke(param)
                        } catch (t: Throwable) {
                            Logger.error("before callback [${spec.id}:${spec.name}] error", t)
                        }
                        if (param.isSkipped) {
                            return param.result
                        }
                        var thrown: Throwable? = null
                        val result = try {
                            if (!param.args.contentEquals(origArgs)) {
                                chain.proceed(param.args)
                            } else {
                                chain.proceed()
                            }
                        } catch (t: Throwable) {
                            thrown = t
                            null
                        }
                        if (thrown != null) {
                            param.throwable = thrown
                        } else {
                            param.setResultInternal(result)
                        }
                        try {
                            after?.invoke(param)
                        } catch (t: Throwable) {
                            Logger.error("after callback [${spec.id}:${spec.name}] error", t)
                        }
                        if (thrown != null) {
                            throw thrown
                        }
                        return param.result
                    }
                }
            }
        }
    }
}
