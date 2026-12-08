package io.github.univers629.millet.core

/**
 * 钩子里纯判定的集中处。
 *
 * Hook 主体只能在设备上跑（反射、系统字段、无 Android 单测环境），
 * 把「要不要短路、短路成什么」这类不含副作用的判断抽出来，
 * 才能在 JVM 单元测试里锁住行为，避免回归时只能靠真机复现。
 */
object HookDecisions {

    /** DeviceIdleController 的 QUICK_DOZE_DELAY 状态值（OS3/OS4 独有，AOSP 只有 0..6）。 */
    const val STATE_QUICK_DOZE_DELAY = 7

    /** DeviceIdleController 的 INACTIVE 状态值（熄屏后进入浅睡前的等待态）。 */
    const val STATE_INACTIVE = 1

    /** DeviceIdleController 的 LOCATING 状态值（进入 IDLE 前的最后前置态）。 */
    const val STATE_LOCATING = 4

    /** DeviceIdleController 的 IDLE_MAINTENANCE 状态值（深睡维护态）。 */
    const val STATE_IDLE_MAINTENANCE = 6

    /** AlarmManagerService 中标记 `DeviceIdleController.deep` 的 `FLAG_IDLE_UNTIL` 位（1 << 4）。 */
    const val ALARM_FLAG_IDLE_UNTIL = 16

    /**
     * S14：`moveToStateLocked(IDLE_PENDING)` 的跳过目标状态。
     *
     * `resetIdleManagementLocked()` 会把 `mNextIdleDelay` 与 `mNextIdlePendingDelay` 清零。
     * 强制推进期间改写到 `LOCATING(4)`，后续 `stepIdleStateLocked` 经 `case 4` 重新初始化
     * `IDLE_TIMEOUT` 再进入 `IDLE(5)`，避免从 `case 6` 以 0ms 立即弹回 `IDLE_MAINTENANCE`。
     * 非强制路径仍改写到 `IDLE_MAINTENANCE(6)`，由调用方补回超时字段。
     */
    fun skipIdlePendingTargetState(forceIdle: Boolean?): Int =
        if (forceIdle == true) STATE_LOCATING else STATE_IDLE_MAINTENANCE

    /**
     * S34：`DeviceIdleController#isUpcomingAlarmClock` 是否短路为 false。
     *
     * `force-idle deep` 在循环中反复调用 `stepIdleStateLocked` 推进状态机（1 → 2/6 → … → 5）。
     * 仅在单个状态短路会导致后续迭代再次命中 `isUpcomingAlarmClock()`、将状态打回 `ACTIVE → INACTIVE`
     * 并在推进循环内死锁。强制推进（`mForceIdle == true`）期间全状态短路可消除该循环；
     * 紧急呼叫判定位于此方法之前不受影响，且系统闹钟携带 `FLAG_WAKE_FROM_IDLE`，在深睡状态下仍按时触发。
     * 非强制路径保持 ROM 原逻辑。
     */
    fun bypassUpcomingAlarmWhileForced(forceIdle: Boolean?, state: Int? = null): Boolean =
        forceIdle == true

    /**
     * S41：`AlarmManagerService#adjustIdleUntilTime` 是否跳过对 `FLAG_IDLE_UNTIL` 的提前裁切。
     *
     * 进入深睡后，`AlarmManagerService` 会在距下一次 `FLAG_WAKE_FROM_IDLE` 闹钟 2～15 分钟时
     * 将 `mPendingIdleUntil` 提前触发（≤ 2 分钟时设为立即触发），使设备很快切入 `IDLE_MAINTENANCE`。
     * 仅在模块强制深睡且启用 Doze 增强时跳过该裁切，保持 `IDLE(5)` 直至闹钟按时触发。
     */
    fun bypassAlarmIdleUntilFuzz(
        forceIdle: Boolean?,
        dozeEnabled: Boolean,
        alarmFlags: Int?,
    ): Boolean = forceIdle == true &&
        dozeEnabled &&
        alarmFlags != null &&
        (alarmFlags and ALARM_FLAG_IDLE_UNTIL) != 0

    /**
     * S42：强制推进经过前置阶段（`INACTIVE`～`LOCATING`，状态 1..4）时清零阻塞约束计数。
     *
     * `stepIdleStateLocked` 在无运动传感器回退分支检查 `mNumBlockingConstraints != 0` 且未豁免
     * `mForceIdle`，强制推进期间清零该计数可避免状态机停滞在前置阶段；非强制路径与已进入 `IDLE` 后不干预。
     */
    fun clearBlockingConstraintsWhileForced(
        forceIdle: Boolean?,
        dozeEnabled: Boolean,
        state: Int?,
    ): Boolean = forceIdle == true && dozeEnabled && state != null && state in 1..4

    /**
     * S40：`DeviceIdleController#addEvent` 的事件码折算成深度睡眠状态。
     *
     * `EVENT_DEEP_IDLE(4)` 与 `EVENT_DEEP_MAINTENANCE(5)` 是 ROM 自己记录的深度事件，
     * `EVENT_NORMAL(1)` 表示回到活动态；浅睡事件（2/3）与空事件（0）不需要参与深度统计，
     * 返回 null 让调用方直接丢弃。
     */
    fun dozeEventToState(eventCode: Int): Int? = when (eventCode) {
        4 -> 5
        5 -> 6
        1 -> 0
        else -> null
    }

    /** 深睡网络可达性需保留在 Doze 白名单内的系统核心推送通道包名。 */
    val DOZE_PROTECTED_SYSTEM_PACKAGES: Set<String> = setOf(
        "com.xiaomi.xmsf",
    )

    /**
     * P7/P8：PowerKeeper 同步 Doze 白名单时，在 15s 手动租约之外是否放行这一次改动。
     *
     * - 移除（`isAdd = false`，P8）：默认拦截租约外移除，保护在 AOSP 原生电池优化页手动设为
     *   「无限制」的应用与核心推送服务不被还原；仅当目标处于 `forceFreezeSet`（且不在白名单/系统推送）
     *   且配置库并非「无限制」时放行移除，避免强制冻结目标滞留在持久化 AOSP 白名单。
     * - 添加（`isAdd = true`，P7）：放行需要保留持久化白名单的包（`whiteAppSet` / 系统推送
     *   `com.xiaomi.xmsf`），以及在 PowerKeeper 配置库中明确为「无限制」的包；活跃消息应用的
     *   深睡网络可达性由纯内存 `mPowerSaveWhitelistApps` 投射承担，不放行写入持久化用户白名单。
     */
    fun allowPowerSaveMutation(
        isAdd: Boolean,
        unrestrictedInDatabase: Boolean?,
        keepDozeReachable: Boolean = false,
        allowForceFreezeRemoval: Boolean = false,
    ): Boolean {
        if (!isAdd) {
            return allowForceFreezeRemoval && !keepDozeReachable && unrestrictedInDatabase != true
        }
        return keepDozeReachable || unrestrictedInDatabase == true
    }

    /**
     * P31/P32：判断 `PowerSaveConfigureManager#getPowerSaveAppConfigure` 内部重入调用
     * `setPowerSaveAppConfigure` 时是否应阻止其将 `miuiAuto` 自动升格为 `no_restrict`。
     *
     * HyperOS 1–4 在首次读取 `miuiAuto` 应用配置时，若检测到 `isIgnoringBatteryOptimizations == true`
     * （例如活跃消息应用处于深睡白名单），会自动把配置库改写为 `noRestrict` 并同步进
     * `MILLET_NO_RESTRICT_APP`，导致 Greeze 将该应用跳过冻结。仅对非 `whiteAppSet` 包拦截该重入升格，
     * 用户在系统设置中主动点击「无限制」（非重入）照常放行。
     */
    fun shouldBlockAutoPromoteNoRestrict(
        packageName: String?,
        config: String?,
        insideGetPowerSaveConfigure: Boolean,
        prefs: PrefsSnapshot,
    ): Boolean {
        if (!insideGetPowerSaveConfigure) return false
        if (config != "no_restrict" || packageName.isNullOrBlank()) return false
        return packageName !in AppUidUtils.policyPackagesForUser(prefs.whiteAppSet, AppUidUtils.PRIMARY_USER_ID)
    }

    /**
     * 计算应保持深睡网络可达（仅投射进 `DeviceIdleController` 内存白名单、不写入系统无限制键）的
     * 活跃消息应用包名集合：支持主用户与双开实例，仅剔除同一实例被「忽略网络唤醒」压制的条目。
     * 同时开启「消息应用 + 强制冻结 / 禁止后台解冻」时保留深睡网络可达性，保障强冻消息模板在深睡下秒收消息与来电。
     */
    fun resolveMessageDozePackages(prefs: PrefsSnapshot): LinkedHashSet<String> {
        val result = LinkedHashSet<String>()
        for (raw in prefs.messageAppSet) {
            if (!AppUidUtils.validPolicyTarget(raw)) continue
            if (raw in prefs.ignoreNetworkWakeSet) {
                continue
            }
            val (pkg, _) = AppUidUtils.decodeQueryTarget(raw)
            result.add(pkg)
        }
        return result
    }

    /**
     * 判断包名是否需要保留在持久化 AOSP Doze 用户白名单中（供 P7/P8 判定使用）：
     * - 系统核心推送服务（如 `com.xiaomi.xmsf`）
     * - 模块免冻白名单（`whiteAppSet`）
     *
     * 消息应用的深睡网络可达由纯内存 `mPowerSaveWhitelistApps` 投射保障，不再写入持久化用户白名单。
     */
    fun isDozeKeepReachablePackage(packageName: String?, prefs: PrefsSnapshot): Boolean {
        if (packageName.isNullOrBlank()) return false
        if (packageName in DOZE_PROTECTED_SYSTEM_PACKAGES) return true
        return packageName in AppUidUtils.policyPackagesForUser(prefs.whiteAppSet, AppUidUtils.PRIMARY_USER_ID)
    }

    /**
     * S9 / S10：目标冻结进程是否应豁免「跳过动态广播」：
     * 系统应用、免冻白名单，以及未被「忽略网络唤醒」压制的活跃消息应用，
     * 交回系统原路径（再由 S24 `isAllowBroadcast` 与 `blockBgWake` 统一裁决），避免冻结态丢失推送或语音来电广播。
     */
    fun isFrozenBroadcastExempt(
        packageName: String?,
        uid: Int,
        isSystemApp: Boolean,
        prefs: PrefsSnapshot,
    ): Boolean {
        if (isSystemApp) return true
        if (packageName.isNullOrEmpty()) return false
        if (AppUidUtils.containsPolicyTarget(prefs.whiteAppSet, packageName, uid)) return true
        val muted = AppUidUtils.containsPolicyTarget(prefs.ignoreNetworkWakeSet, packageName, uid)
        return !muted && AppUidUtils.containsPolicyTarget(prefs.messageAppSet, packageName, uid)
    }

    /**
     * P34：`AppClusterController#isControlApp(int)` 的接管结果。
     *
     * 返回 null 表示不接管、交回 ROM 判定（主用户应用都是这种情况）；
     * 双开 uid（999xxxxx）恒被 ROM 的 `uid <= 19999` 拒绝，这里改由偏好开关决定。
     */
    fun clusterControlResult(uid: Int, freezeDualApp: Boolean): Boolean? =
        if (AppUidUtils.isDualAppUid(uid)) freezeDualApp else null

    /**
     * powerkeeper 上报的 Hook 账本是否该覆盖服务端已缓存的那一份。
     *
     * 热重载时 `HookInstallRegistry.clear()` 之后账本是一条条重新写回的，此刻读出来的
     * [HookInstallRegistry.Wire.total] 只是「已记到第几条」，比完整账本小。而服务端
     * `restoreRegistrationSnapshot` 会把上一代的账本塞回去并触发一次重绑上报，
     * 两条上报的先后顺序不确定 —— 先到完整、后到残缺时，界面显示的点位数会偏少。
     *
     * 因此按 total 单调递增采纳：残缺账本的 total 必然小于完整账本，丢弃它即可；
     * total 相同说明规格表已经走完，此时 installed 的差异是真实的安装结果，照常采纳。
     */
    fun acceptLedgerReport(
        incoming: HookInstallRegistry.Wire,
        current: HookInstallRegistry.Wire
    ): Boolean {
        if (!incoming.hasData) return true
        if (!current.hasData) return true
        return incoming.total >= current.total
    }

    /**
     * 冻结态广播跳过策略中需放行的核心网络状态变更动作。
     *
     * 丢弃这些动作会导致应用解冻回前台后无法重建网络状态；交回系统原路径处理。
     */
    val NETWORK_STATE_BROADCAST_ACTIONS: Set<String> = setOf(
        "android.net.conn.CONNECTIVITY_CHANGE",
        "android.net.wifi.STATE_CHANGE",
        "android.net.wifi.WIFI_STATE_CHANGED",
        "android.net.conn.INET_CONDITION_ACTION",
    )

    /** 判断广播动作是否属于核心网络状态变更。 */
    fun isNetworkStateBroadcastAction(action: String?): Boolean =
        !action.isNullOrEmpty() && action in NETWORK_STATE_BROADCAST_ACTIONS

    /**
     * S9 / S10：目标进程处于冻结态时，是否跳过本次动态广播投递。
     *
     * 核心网络状态广播返回 false（交回系统处理），其余广播返回 true（照常跳过）。
     */
    fun shouldSkipFrozenBroadcast(action: String?): Boolean =
        !isNetworkStateBroadcastAction(action)

    /** 息屏快速冻结钳位阈值：将 OS1–OS3 原生 62,000ms 延迟缩短至 5,000ms。 */
    const val FAST_SCREEN_OFF_FREEZE_MS = 5_000

    /**
     * P35/P36：将超过 5,000ms 的息屏延迟钳位至 5,000ms，更短的延迟原样返回。
     *
     * [fastScreenOffFreeze] 为 false 时直接返回原延迟。
     */
    fun clampScreenOffFreezeDelayMs(delayMs: Int, fastScreenOffFreeze: Boolean = true): Int =
        if (fastScreenOffFreeze && delayMs > FAST_SCREEN_OFF_FREEZE_MS) FAST_SCREEN_OFF_FREEZE_MS else delayMs

    /**
     * 判断当前包加载事件是否属于 `com.miui.powerkeeper` 主后台进程。
     *
     * MIUI 14 至 HyperOS 4 的电量与性能均存在短生命周期 `:ui` 子进程（承载省电策略设置页等），
     * 若在 `:ui` 子进程或其它 `android.uid.system` 进程二次加载包时安装 Hook 并注册 `PowerKeeper`
     * 回调，子进程被系统回收后会触发 `DeathRecipient` 清空 `system_server` 侧的电量连接与账本。
     */
    fun shouldBootstrapPowerKeeper(
        packageName: String,
        processName: String?,
        isFirstPackage: Boolean,
    ): Boolean {
        if (packageName != "com.miui.powerkeeper" || !isFirstPackage) return false
        return processName.isNullOrBlank() || processName == "com.miui.powerkeeper"
    }

    /**
     * 判断进程名是否属于模块实际挂载 Hook 的核心目标进程（`system_server` 与 `com.miui.powerkeeper` 主进程）。
     *
     * 同一作用域下的短命辅助子进程（如 `com.miui.powerkeeper:ui`）不承载任何业务 Hook，
     * 诊断与热重载判定应忽略这类辅助子进程。
     */
    fun isCoreTargetProcess(processName: String?): Boolean =
        processName == "system" ||
            processName == "android" ||
            processName == "system_server" ||
            processName == "com.miui.powerkeeper"
}
