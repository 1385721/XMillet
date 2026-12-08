package io.github.univers629.millet.system

import android.os.BatteryManager
import android.os.SystemClock
import io.github.univers629.millet.core.ActiveImeTracker
import io.github.univers629.millet.core.AppFreezeDiagnosisCodec
import io.github.univers629.millet.core.AppFreezeDiagnosisItem
import io.github.univers629.millet.core.AppFreezeDiagnosisReport
import io.github.univers629.millet.core.AppGateContext
import io.github.univers629.millet.core.AppUidUtils
import io.github.univers629.millet.core.DiagnosisSeverity
import io.github.univers629.millet.core.GateDecision
import io.github.univers629.millet.core.GateReason
import io.github.univers629.millet.core.PrefReader
import io.github.univers629.millet.core.ServiceRoleProtection
import io.github.univers629.millet.core.XReflect
import io.github.univers629.millet.ipc.SystemBinderService

/**
 * system_server 侧单应用「为什么未冻结」按需实时诊断器。
 *
 * 仅在用户在「应用策略配置」页点击未冻结应用的雪花诊断按钮时通过 `TX_DIAGNOSE_APP_FREEZE` 触发，
 * 全程只读系统与模块内存状态，绝不主动冻结/解冻、绝不修改系统配置、绝不阻塞平台锁。
 */
object AppFreezeDiagnoser {

    private const val CLASS_GREEZE_SERVICE_UTILS = "com.miui.server.greeze.GreezeServiceUtils"
    private const val CLASS_LIST_APPS_MANAGER = "com.miui.server.greeze.power.ListAppsManager"

    fun diagnose(uid: Int, packageName: String): AppFreezeDiagnosisReport {
        val blockingPackages = SystemState.getPackagesForUidBlocking(uid)
        val pkg = packageName.trim().ifEmpty { blockingPackages.firstOrNull() ?: SystemState.getPackageNameForUid(uid).orEmpty() }
        val allPackages = when {
            blockingPackages.isEmpty() -> if (pkg.isEmpty()) emptyList() else listOf(pkg)
            pkg.isEmpty() || pkg in blockingPackages -> blockingPackages
            else -> buildList(blockingPackages.size + 1) {
                add(pkg)
                addAll(blockingPackages)
            }
        }
        val greezeReady = SystemState.isGreezeReady && SystemState.greezeService != null
        val uidFrozen = greezeReady && SystemState.isUidFrozen(uid)
        val prefs = PrefReader.systemPrefs
        val items = ArrayList<AppFreezeDiagnosisItem>()

        // 0. 底层服务状态
        if (!greezeReady) {
            items.add(
                AppFreezeDiagnosisItem(
                    code = "greeze_unready",
                    severity = DiagnosisSeverity.BLOCKER,
                    title = "官方 Greeze 服务尚未就绪",
                    detail = "system_server 侧尚未捕获到 GreezeManagerService，请先在首页「运行环境与服务检测」排查冲突模块或服务状态。",
                    suggestion = "返回首页点击右上角雪花图标检查官方 Millet 后端状态",
                )
            )
            return AppFreezeDiagnosisReport(
                uid = uid,
                packageName = pkg,
                greezeReady = false,
                uidInGreezeFrozen = false,
                items = items,
            )
        }

        // 1. 若 Greeze 记账已冻结，但进程快照仍显示运行中/未确认（如部分子进程未冻或快照滞后）
        if (uidFrozen) {
            items.add(
                AppFreezeDiagnosisItem(
                    code = "greeze_frozen_mismatch",
                    severity = DiagnosisSeverity.INFO,
                    title = "Greeze 官方记账已标记为冻结",
                    detail = "官方 Greeze 已将该 UID 记为冻结态，但进程快照中可能存在部分未冻结子进程、瞬时解冻或快照未刷新。",
                    suggestion = "可点击页面内「刷新进程状态」按钮重新核对各进程冻结态",
                )
            )
        }

        // 2. 双开应用未开启双开冻结开关
        val isDualApp = AppUidUtils.isDualAppUid(uid)
        if (isDualApp && !prefs.freezeDualApp) {
            items.add(
                AppFreezeDiagnosisItem(
                    code = "dual_app_disabled",
                    severity = DiagnosisSeverity.BLOCKER,
                    title = "未开启「控制双开应用冻结」总开关",
                    detail = "当前目标为双开空间实例（user 999），XMillet 的双开冻结开关处于关闭状态，官方默认不冻结双开 UID。",
                    suggestion = "前往 XMillet「设置」中开启「控制双开应用冻结」",
                )
            )
        }

        // 3. 模块自身冻结闸门（白名单 / 内置保护 / 默认输入法 / 无障碍 / 活跃前台服务保护）
        // 诊断运行在 Binder 线程，不在平台锁内：使用同步角色读取与严格前景判断，
        // 绝不复用钩子热路径的「缓存过期按可能在前台/未知角色保守阻断」兜底，防止诊断结果抖动。
        val liveForeground = SystemState.isUidGreezeForegroundForThaw(uid) ||
            probeIsAppShowOnWindows(uid) == true ||
            allPackages.any { ForegroundState.isForeground(it) == true }
        val liveCodecSnapshot = HardwareCodecGuard.probeLiveSnapshotForUid(uid)
        val hasLowLatencyCodec = liveCodecSnapshot?.hasLowLatencyCodec == true
        val gateCtx = AppGateContext(
            uid = uid,
            packageName = pkg,
            packageNames = allPackages,
            isGreezeReady = true,
            isUidFrozen = { uidFrozen },
            isCurrentlyForeground = { liveForeground },
            serviceRoleProvider = {
                var resolved = ServiceRoleProtection.NONE
                for (candidate in allPackages) {
                    val role = ActiveImeTracker.resolveServiceRoleProtectionSync(SystemState.systemContext, candidate, uid)
                    if (role.blocksFreeze) {
                        resolved = role
                        break
                    }
                }
                resolved
            },
            hasForegroundService = { SystemState.checkAppFgService(uid) },
            isActiveLiveWallpaper = { allPackages.any { SystemState.isActiveLiveWallpaper(uid, it) } },
            isActiveAutofillService = {
                allPackages.any { ActiveImeTracker.isActiveAutofillService(SystemState.systemContext, it, uid) }
            },
            isInActiveAutofillOrCredentialSession = {
                AutofillCredentialShield.isUidInActiveSession(uid, allPackages)
            },
            isActiveNetworkTransfer = {
                OnDemandDownloadShield.isProtectionActiveReadOnly(uid)
            },
            hasActiveLowLatencyCodec = { hasLowLatencyCodec },
            isForegroundBinderBound = { SystemState.isForegroundBinderBound(uid) },
            isWidgetApp = { allPackages.any { SystemState.isWidgetApp(uid, it) } },
        )
        val gateReason = GateDecision.decideFreeze(gateCtx, prefs, checkFgs = true)
        if (gateReason.blocksFreeze && gateReason != GateReason.UNKNOWN_SERVICE_ROLES) {
            val suggestion = when (gateReason) {
                GateReason.WHITE_LIST -> "如需恢复冻结，请在当前页关闭「免冻白名单」开关"
                GateReason.FOREGROUND_SERVICE -> "如需冻结带前台服务的应用，可关闭「前台服务时不冻结」或开启「强制冻结」"
                GateReason.ACTIVE_LOW_LATENCY_CODEC -> "结束远程桌面、云游戏或实时视频通话后将自动恢复冻结；如需立即释放功耗可先划掉该应用"
                GateReason.ACTIVE_NETWORK_TRANSFER -> "待下载/上传传输结束且宽限窗口到期后将自动恢复冻结；如不需要可关闭「按需下载防误冻」"
                GateReason.AUTOFILL_CREDENTIAL_SESSION -> "待当前自动填充、密码管理器或通行密钥会话结束后将自动恢复冻结"
                GateReason.DEFAULT_IME, GateReason.ACCESSIBILITY_SERVICE, GateReason.BUILTIN_PROTECT ->
                    "属于系统核心交互硬保护，为防卡死不建议冻结"
                else -> null
            }
            val detail = when (gateReason) {
                GateReason.ACTIVE_LOW_LATENCY_CODEC -> {
                    if (liveCodecSnapshot != null) {
                        val codecList = liveCodecSnapshot.lowLatencyCodecs.joinToString("、")
                        "检测到该应用正持有低延迟硬件视频解码器（$codecList）。若直接冻结，媒体服务可能无法释放 CPU 最低频锁频，模块已暂缓冻结。"
                    } else {
                        "XMillet 主动拦截了对该应用的冻结请求（原因：${gateReason.label}）。"
                    }
                }
                GateReason.ACTIVE_NETWORK_TRANSFER ->
                    "检测到该应用处于「按需下载防误冻」传输保护或基线宽限窗口内，为防后台下载断流已暂缓冻结。"
                GateReason.AUTOFILL_CREDENTIAL_SESSION ->
                    "检测到该应用正在参与活跃的自动填充或凭据/通行密钥会话，为防验证超时已暂缓冻结。"
                else -> "XMillet 主动拦截了对该应用的冻结请求（原因：${gateReason.label}）。"
            }
            val severity = when (gateReason) {
                GateReason.ACTIVE_LOW_LATENCY_CODEC,
                GateReason.ACTIVE_NETWORK_TRANSFER,
                GateReason.AUTOFILL_CREDENTIAL_SESSION -> DiagnosisSeverity.ACTIVE
                else -> DiagnosisSeverity.BLOCKER
            }
            items.add(
                AppFreezeDiagnosisItem(
                    code = "module_gate_${gateReason.key}",
                    severity = severity,
                    title = "模块冻结闸门保护：${gateReason.label}",
                    detail = detail,
                    suggestion = suggestion,
                )
            )
        }

        // 4. 系统省电「无限制 (MILLET_NO_RESTRICT_APP)」
        val inForceFreeze = AppUidUtils.containsAnyPolicyTarget(prefs.forceFreezeSet, allPackages, uid)
        val inNoRestrict = allPackages.any { SystemBinderService.isPackageInNoRestrictSnapshot(it) }
        if (inNoRestrict) {
            if (inForceFreeze) {
                items.add(
                    AppFreezeDiagnosisItem(
                        code = "no_restrict_bypassed",
                        severity = DiagnosisSeverity.INFO,
                        title = "系统省电为「无限制」（已配置强制冻结绕过）",
                        detail = "该应用在系统 MILLET_NO_RESTRICT_APP 名单内；因已开启强制冻结，模块会在过滤层与息屏时绕过该无限制豁免。",
                    )
                )
            } else {
                items.add(
                    AppFreezeDiagnosisItem(
                        code = "no_restrict_app",
                        severity = DiagnosisSeverity.BLOCKER,
                        title = "系统省电策略为「无限制」",
                        detail = "应用位于系统 MILLET_NO_RESTRICT_APP 名单中，官方 Greeze 常规流程会跳过冻结。",
                        suggestion = "点击页面下方前往系统省电策略改为「智能限制后台运行」，或在当前页开启「强制冻结」",
                    )
                )
            }
        }

        // 5. 官方云墓碑白名单 / 系统免冻白名单（只读反射，覆盖共享 UID 同组包，不存在时静默跳过）
        if (allPackages.isNotEmpty()) {
            val cloudWhite = allPackages.any { candidate ->
                probeListAppsStaticSetContains(
                    fieldNames = LIST_APPS_CLOUD_FIELDS,
                    fallbackGetter = null,
                    pkg = candidate,
                ) == true
            }
            if (cloudWhite) {
                items.add(
                    AppFreezeDiagnosisItem(
                        code = "official_cloud_white",
                        severity = DiagnosisSeverity.BLOCKER,
                        title = "命中官方云端墓碑白名单",
                        detail = "系统 ListAppsManager 仍将该包记录在官方云控免冻名单中。",
                        suggestion = if (prefs.blockCloudFrozenWhitelist) {
                            "已在云白名单管理中关闭官方云墓碑白，若仍滞留可尝试重启或等待列表刷新"
                        } else {
                            "前往「云白名单管理」关闭「启用官方云墓碑白」即可接管"
                        },
                    )
                )
            }
            val officialWhite = allPackages.any { candidate ->
                probeListAppsStaticSetContains(
                    fieldNames = LIST_APPS_DATA_WHITE_FIELDS,
                    fallbackGetter = "getUseDataWhiteList",
                    pkg = candidate,
                ) == true
            }
            if (officialWhite && gateReason != GateReason.WHITE_LIST) {
                items.add(
                    AppFreezeDiagnosisItem(
                        code = "official_system_white",
                        severity = DiagnosisSeverity.BLOCKER,
                        title = "命中系统原生免冻白名单",
                        detail = "系统 ListAppsManager 静态免冻白名单包含该应用，官方冻结策略会跳过冻结。",
                    )
                )
            }
        }

        // 6. 实时运行态活跃信号（前台可见 / FGS / 音频 / 定位 / 特殊系统角色 / 充电）
        if (liveForeground) {
            items.add(
                AppFreezeDiagnosisItem(
                    code = "active_foreground",
                    severity = DiagnosisSeverity.ACTIVE,
                    title = "当前处于前台或窗口可见",
                    detail = "系统检测到该应用正在前台运行或存在可见窗口（含分屏/小窗），退到后台后才会进入冻结流程。",
                )
            )
        }
        val hasFgs = gateCtx.hasForegroundService()
        if (hasFgs && gateReason != GateReason.FOREGROUND_SERVICE) {
            items.add(
                AppFreezeDiagnosisItem(
                    code = "active_fgs",
                    severity = DiagnosisSeverity.ACTIVE,
                    title = "存在活跃前台服务",
                    detail = "Aurogon 检测到该 UID 当前持有活跃 Foreground Service，官方策略通常会暂缓或跳过冻结。",
                    suggestion = if (!inForceFreeze) "若确认无需常驻，可尝试开启「强制冻结」" else null,
                )
            )
        }
        if (probeGreezeAudioActive(uid) == true) {
            items.add(
                AppFreezeDiagnosisItem(
                    code = "active_audio",
                    severity = DiagnosisSeverity.ACTIVE,
                    title = "正在占用音频播放 / 录制",
                    detail = "官方音频感知接口报告该应用音频活跃，停止播放/录音后即可恢复冻结。",
                )
            )
        }
        if (probeGreezeServiceUtilBoolean("isUidGpsActive", uid) == true) {
            items.add(
                AppFreezeDiagnosisItem(
                    code = "active_gps",
                    severity = DiagnosisSeverity.ACTIVE,
                    title = "正在使用 GPS 定位",
                    detail = "官方定位感知接口报告该应用正在定位，结束定位后即可恢复冻结。",
                )
            )
        }
        if (SystemState.isUseDynamicIsLand(uid)) {
            items.add(
                AppFreezeDiagnosisItem(
                    code = "active_dynamic_island",
                    severity = DiagnosisSeverity.ACTIVE,
                    title = "正在展示超级岛 / 焦点通知",
                    detail = "官方 Greeze 检测到该应用当前处于超级岛或焦点通知活跃态，系统与强制冻结均暂缓冻结。",
                )
            )
        }
        if (hasLowLatencyCodec && gateReason != GateReason.ACTIVE_LOW_LATENCY_CODEC) {
            val codecList = liveCodecSnapshot.lowLatencyCodecs.joinToString("、")
            items.add(
                AppFreezeDiagnosisItem(
                    code = "active_low_latency_codec",
                    severity = DiagnosisSeverity.ACTIVE,
                    title = "正持有低延迟硬件视频解码器",
                    detail = "检测到低延迟硬解实例（$codecList）。若直接冻结，媒体服务可能持续锁高 CPU 最低频。",
                    suggestion = "断开远程连接或划掉该应用后即可释放硬件解码器",
                )
            )
        } else if (liveCodecSnapshot != null && liveCodecSnapshot.hwVideoCodecs.isNotEmpty()) {
            val codecList = liveCodecSnapshot.hwVideoCodecs.joinToString("、")
            items.add(
                AppFreezeDiagnosisItem(
                    code = "active_hw_video_codec",
                    severity = DiagnosisSeverity.INFO,
                    title = "保留硬件视频解码器实例",
                    detail = "当前进程仍持有常规硬解实例（$codecList）；暂停状态不会阻断冻结，但长驻后台可能占用媒体服务资源。",
                )
            )
        }
        val activeSensors = FrozenSensorController.activeSensorCount(uid)
        if (FrozenSensorController.isControlledByModule(uid)) {
            items.add(
                AppFreezeDiagnosisItem(
                    code = "sensor_freeze_linked",
                    severity = DiagnosisSeverity.INFO,
                    title = "已联动暂停硬件传感器",
                    detail = "冻结期间模块已通知 sensorservice 暂停该应用传感器上报，解冻后将自动恢复。",
                )
            )
        } else if (activeSensors > 0) {
            items.add(
                AppFreezeDiagnosisItem(
                    code = "active_hardware_sensors",
                    severity = DiagnosisSeverity.INFO,
                    title = "正持有活跃硬件传感器（$activeSensors 个）",
                    detail = "检测到该应用已注册硬件传感器监听；退到后台冻结后系统与模块将联动 sensorservice 暂停上报。",
                )
            )
        }
        if (gateCtx.isActiveLiveWallpaper()) {
            items.add(
                AppFreezeDiagnosisItem(
                    code = "role_live_wallpaper",
                    severity = DiagnosisSeverity.BLOCKER,
                    title = "当前系统动态壁纸",
                    detail = "该应用正提供当前桌面动态壁纸，系统不会冻结。",
                )
            )
        }
        if (gateCtx.isActiveAutofillService()) {
            items.add(
                AppFreezeDiagnosisItem(
                    code = "role_autofill",
                    severity = DiagnosisSeverity.INFO,
                    title = "当前系统自动填充服务",
                    detail = "该应用已设为系统自动填充服务，亮屏交互期间可能频繁被系统唤醒。",
                )
            )
        }
        if (gateCtx.isForegroundBinderBound()) {
            items.add(
                AppFreezeDiagnosisItem(
                    code = "active_fg_binder",
                    severity = DiagnosisSeverity.ACTIVE,
                    title = "与当前前台应用存在 Binder 绑定",
                    detail = "当前前台进程正持有该 UID 的活跃跨进程绑定，解绑后才可冻结。",
                )
            )
        }
        if (isDeviceCharging() && !prefs.disableCharge) {
            items.add(
                AppFreezeDiagnosisItem(
                    code = "device_charging",
                    severity = DiagnosisSeverity.INFO,
                    title = "设备当前正在充电",
                    detail = "官方策略在充电期间会放宽冻结或触发插电解冻。",
                    suggestion = "如需充电期也保持冻结，可在设置中开启「禁止插电时全量解冻」",
                )
            )
        }

        // 7. 读取最近一次官方拒冻记录（优先模块被动缓存，其次官方 AurogonAppInfo.mCheckReason）
        val tracked = FreezeRejectionTracker.get(uid)
        val aurogonReason = probeAurogonCheckReason(uid)
        val rawReason: String
        val reasonSource: String
        val reasonAgeMs: Long
        if (tracked != null) {
            rawReason = tracked.reason
            reasonSource = tracked.source
            reasonAgeMs = (SystemClock.elapsedRealtime() - tracked.elapsedRealtimeMs).coerceAtLeast(0L)
        } else if (!aurogonReason.isNullOrBlank()) {
            rawReason = aurogonReason
            reasonSource = "AurogonAppInfo"
            reasonAgeMs = -1L
        } else {
            rawReason = ""
            reasonSource = ""
            reasonAgeMs = -1L
        }

        if (rawReason.isNotBlank() && !rawReason.equals("freeze_able", ignoreCase = true)) {
            val ageText = AppFreezeDiagnosisCodec.formatAge(reasonAgeMs)
            val suffix = buildString {
                if (reasonSource.isNotEmpty()) append("来源：$reasonSource")
                if (ageText.isNotEmpty()) {
                    if (isNotEmpty()) append(" · ")
                    append(ageText)
                }
            }
            if (reasonSource == "ModuleGate") {
                val matchedGate = GateReason.entries.firstOrNull {
                    it.key.equals(rawReason, ignoreCase = true) || it.label == rawReason
                }
                val dedupCode = matchedGate?.let { "module_gate_${it.key}" }
                if (dedupCode == null || items.none { it.code == dedupCode }) {
                    val label = matchedGate?.label ?: rawReason
                    val detailText = "XMillet 冻结闸门最近一次拦截了该应用的冻结请求（原因：$label）"
                    val fullDetail = if (suffix.isNotEmpty()) "$detailText（$suffix）" else "$detailText。"
                    items.add(
                        0,
                        AppFreezeDiagnosisItem(
                            code = "recent_module_gate_${(matchedGate?.key ?: rawReason).lowercase()}",
                            severity = DiagnosisSeverity.ACTIVE,
                            title = "模块最近一次保护：$label",
                            detail = fullDetail,
                        )
                    )
                }
            } else {
                val (title, detail, severity) = AppFreezeDiagnosisCodec.translateOfficialReason(rawReason)
                val fullDetail = if (suffix.isNotEmpty()) "$detail（$suffix）" else detail
                // 若与上方已检出的完全同类硬原因不重复，则前置展示官方一手原因
                if (items.none { isEquivalentReason(it.code, rawReason) }) {
                    items.add(
                        0,
                        AppFreezeDiagnosisItem(
                            code = "official_reason_${rawReason.lowercase()}",
                            severity = severity,
                            title = "官方最近一次拒冻：$title",
                            detail = fullDetail,
                        )
                    )
                }
            }
        }

        // 8. 无明确阻断/活跃项时的解释（刚切后台、处于亮屏/息屏延迟冷却期）
        if (items.none { it.severity != DiagnosisSeverity.INFO }) {
            items.add(
                0,
                AppFreezeDiagnosisItem(
                    code = "waiting_schedule",
                    severity = DiagnosisSeverity.INFO,
                    title = "未发现明确拒冻项，正等待系统调度",
                    detail = "当前既未命中白名单/无限制，也未检测到音频、定位或前台占用。应用可能刚退到后台，正处于官方亮屏/息屏冷却窗口内；熄屏或等待片刻后将自动冻结。",
                )
            )
        }

        return AppFreezeDiagnosisReport(
            uid = uid,
            packageName = pkg,
            greezeReady = true,
            uidInGreezeFrozen = uidFrozen,
            lastOfficialReasonRaw = rawReason,
            lastOfficialReasonSource = reasonSource,
            lastOfficialReasonAgeMs = reasonAgeMs,
            items = items,
        )
    }

    private fun isEquivalentReason(itemCode: String, rawOfficial: String): Boolean {
        val norm = rawOfficial.trim().lowercase()
        return when {
            itemCode in setOf("no_restrict_app", "no_restrict_bypassed") && norm == "no_restrict_app" -> true
            itemCode == "official_cloud_white" && norm == "cloudwhite" -> true
            itemCode == "official_system_white" && norm == "whiteapp" -> true
            itemCode == "active_audio" && norm in setOf("active audio", "audio_app") -> true
            itemCode == "active_gps" && norm in setOf("active gps", "gps_app") -> true
            itemCode == "active_foreground" && norm in setOf("visible_app", "top_app") -> true
            itemCode == "active_fgs" && norm in setOf("fgservice", "foreground_service_app", "fgservice_sys", "sys_fgservice") -> true
            itemCode == "active_dynamic_island" && norm == "dynamic_island" -> true
            else -> false
        }
    }

    private fun probeAurogonCheckReason(uid: Int): String? {
        val aurogon = SystemState.aurogonService ?: return null
        return runCatching {
            val appInfo = XReflect.callMethod(aurogon, "getAurogonAppInfo", uid) ?: return@runCatching null
            (XReflect.findFieldOrNull(appInfo.javaClass, "mCheckReason")?.get(appInfo) as? String)
                ?.trim()?.takeIf { it.isNotEmpty() }
                ?: (runCatching { XReflect.callMethod(appInfo, "getCheckReason") as? String }.getOrNull())
                    ?.trim()?.takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    private val LIST_APPS_CLOUD_FIELDS = listOf("USE_CLOUD_WHITE_LIST", "mCloudWhiteList")
    private val LIST_APPS_DATA_WHITE_FIELDS = listOf("USE_DATA_WHITE_LIST", "mUseDataWhiteList")

    /**
     * 音频活跃探测：OS3/OS4 优先调用 `GreezeServiceUtils.isUidAudioActive(uid)`，
     * MIUI 14 / OS1 / OS2 回退至全版本通用的 `GreezeServiceUtils.getAudioUid()` 集合。
     */
    private fun probeGreezeAudioActive(uid: Int): Boolean? {
        probeGreezeServiceUtilBoolean("isUidAudioActive", uid)?.let { return it }
        val loader = SystemState.greezeService?.javaClass?.classLoader ?: return null
        val clazz = XReflect.findClassIfExists(CLASS_GREEZE_SERVICE_UTILS, loader) ?: return null
        return runCatching {
            val method = clazz.getDeclaredMethod("getAudioUid")
            method.isAccessible = true
            val uids = method.invoke(null) as? Collection<*> ?: return@runCatching null
            uid in uids
        }.getOrNull()
    }

    private fun probeGreezeServiceUtilBoolean(methodName: String, uid: Int): Boolean? {
        val loader = SystemState.greezeService?.javaClass?.classLoader ?: return null
        val clazz = XReflect.findClassIfExists(CLASS_GREEZE_SERVICE_UTILS, loader) ?: return null
        return runCatching {
            val m = clazz.getDeclaredMethod(methodName, Int::class.javaPrimitiveType)
            m.isAccessible = true
            m.invoke(null, uid) as? Boolean
        }.getOrNull()
    }

    private fun probeIsAppShowOnWindows(uid: Int): Boolean? {
        val greeze = SystemState.greezeService ?: return null
        return runCatching {
            XReflect.callMethod(greeze, "isAppShowOnWindows", uid) as? Boolean
        }.getOrNull()
    }

    /**
     * 读取 OS3/OS4 `ListAppsManager` 的静态白名单集合（OS3 为 `mCloudWhiteList` / `mUseDataWhiteList`，
     * OS4 为 `USE_CLOUD_WHITE_LIST` / `USE_DATA_WHITE_LIST`），避免依赖不存在的单例字段。
     */
    private fun probeListAppsStaticSetContains(
        fieldNames: List<String>,
        fallbackGetter: String?,
        pkg: String,
    ): Boolean? {
        val greeze = SystemState.greezeService ?: return null
        val loader = greeze.javaClass.classLoader ?: return null
        val clazz = XReflect.findClassIfExists(CLASS_LIST_APPS_MANAGER, loader) ?: return null
        for (fieldName in fieldNames) {
            val field = XReflect.findFieldOrNull(clazz, fieldName) ?: continue
            val set = runCatching { field.get(null) as? Collection<*> }.getOrNull() ?: continue
            return pkg in set
        }
        if (fallbackGetter != null) {
            val set = runCatching {
                val method = clazz.getDeclaredMethod(fallbackGetter)
                method.isAccessible = true
                method.invoke(null) as? Collection<*>
            }.getOrNull()
            if (set != null) return pkg in set
        }
        return null
    }

    private fun isDeviceCharging(): Boolean {
        val ctx = SystemState.systemContext ?: return false
        return runCatching {
            val bm = ctx.getSystemService(BatteryManager::class.java)
            bm?.isCharging == true
        }.getOrDefault(false)
    }
}
