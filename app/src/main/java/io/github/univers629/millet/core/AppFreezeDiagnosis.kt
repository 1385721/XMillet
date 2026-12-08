package io.github.univers629.millet.core

/**
 * 单应用「为什么未冻结」诊断条目严重度。
 */
enum class DiagnosisSeverity {
    /** 明确阻止官方冻结的硬原因（白名单、无限制、云白名单、系统角色保护等）。 */
    BLOCKER,

    /** 当前运行态活跃占用（前台可见、音频、定位、前台服务等，结束后可恢复冻结）。 */
    ACTIVE,

    /** 辅助说明或上下文信息。 */
    INFO,
}

/**
 * 单条应用未冻结诊断项。
 */
data class AppFreezeDiagnosisItem(
    val code: String,
    val severity: DiagnosisSeverity,
    val title: String,
    val detail: String,
    val suggestion: String? = null,
)

/**
 * system_server 按需返回的单应用未冻结实时诊断报告。
 */
data class AppFreezeDiagnosisReport(
    val uid: Int,
    val packageName: String,
    val greezeReady: Boolean,
    val uidInGreezeFrozen: Boolean,
    val lastOfficialReasonRaw: String = "",
    val lastOfficialReasonSource: String = "",
    val lastOfficialReasonAgeMs: Long = -1L,
    val items: List<AppFreezeDiagnosisItem> = emptyList(),
)

/**
 * 官方 HyperOS `GreezeReason` 与 `AurogonFilterManager.mContinueReason` 翻译表及轻量编解码器。
 */
object AppFreezeDiagnosisCodec {

    private const val WIRE_VERSION = "v1"

    /**
     * 将 `AurogonFilterManager.mContinueReason` 整数位掩码映射为官方标准原因名。
     */
    fun filterMaskToReasonName(mask: Int): String = when (mask) {
        2 -> "AUDIO_APP"
        4 -> "DOWNLOAD_APP"
        8 -> "GPS_APP"
        16 -> "BLUETOOTH_APP"
        32 -> "VISIBLE_APP"
        64 -> "NO_RESTRICT_APP"
        128 -> "ROMOTE_VIEW_APP"
        256 -> "NO_ICON_APP"
        512 -> "TOP_APP"
        1024 -> "BACKUP_APP"
        2048 -> "IME_APP"
        4096 -> "VIBRATOR_APP"
        8192 -> "WIDGET_APP"
        16384 -> "VPN_APP"
        32768 -> "MUTIWINDOW_APP"
        65536 -> "FG_CONNECTION_APP"
        131072 -> "VALID_APP"
        262144 -> "CONTROLLER_APP"
        524288 -> "FOREGROUND_SERVICE_APP"
        1048576 -> "VIRTUAL_DISPLAY_APP"
        2097152 -> "ZYGOTE_APP"
        4194304 -> "INSTRUMENTATION_APP"
        8388608 -> "BROADCAST_LAUNCH_APP"
        16777216 -> "CAMERA_APP"
        33554432 -> "DYNAMIC_ISLAND"
        67108864 -> "WINDOW_OVERLAY"
        134217728 -> "TTS_APP"
        268435456 -> "APP_FUNCTION"
        536870912 -> "CARWITH_CAST"
        1073741824 -> "BIND_SYSTEMUI_APP"
        else -> if (mask > 0) "FILTER_MASK_$mask" else ""
    }

    /**
     * 将官方拒冻原因字符串转为人类可读的「标题 + 解释 + 严重度」。
     */
    fun translateOfficialReason(raw: String): Triple<String, String, DiagnosisSeverity> {
        val normalized = raw.trim()
        return when (normalized.lowercase()) {
            "no_restrict_app" -> Triple(
                "系统省电策略为无限制 (NO_RESTRICT_APP)",
                "应用在系统省电设置中被标记为「无限制」或处于临时白名单，官方冻结流程会直接跳过。",
                DiagnosisSeverity.BLOCKER,
            )
            "cloudwhite" -> Triple(
                "命中官方云墓碑白名单 (cloudwhite)",
                "应用位于小米官方云控免冻名单内，系统默认跳过冻结。",
                DiagnosisSeverity.BLOCKER,
            )
            "whiteapp" -> Triple(
                "命中官方免冻白名单 (whiteapp)",
                "应用位于系统或模块同步的免冻白名单中。",
                DiagnosisSeverity.BLOCKER,
            )
            "brightwhite", "brightwhite_app" -> Triple(
                "命中亮屏白名单 (brightwhite)",
                "亮屏期间系统对该应用放宽冻结，熄屏后将恢复正常冻结。",
                DiagnosisSeverity.ACTIVE,
            )
            "active audio", "audio_app" -> Triple(
                "正在使用音频焦点 (AUDIO)",
                "检测到应用正在播放或录制音频（含短时切歌宽限期），系统暂不冻结。",
                DiagnosisSeverity.ACTIVE,
            )
            "active gps", "gps_app" -> Triple(
                "正在使用定位服务 (GPS)",
                "应用当前持有活跃定位请求，系统暂不冻结以防导航断流。",
                DiagnosisSeverity.ACTIVE,
            )
            "download_app", "dlpkg" -> Triple(
                "正在后台下载 (DOWNLOAD)",
                "官方下载感知器检测到活跃网络下载或下载通知，暂缓冻结。",
                DiagnosisSeverity.ACTIVE,
            )
            "dynamic_island" -> Triple(
                "存在超级岛 / 焦点通知 (DYNAMIC_ISLAND)",
                "应用当前在超级岛或焦点通知中展示实时状态，系统暂不冻结。",
                DiagnosisSeverity.ACTIVE,
            )
            "window_overlay" -> Triple(
                "存在悬浮窗 (WINDOW_OVERLAY)",
                "应用当前显示悬浮窗或覆盖层窗口，系统跳过冻结。",
                DiagnosisSeverity.ACTIVE,
            )
            "visible_app", "top_app" -> Triple(
                "应用当前可见或位于前台 ($normalized)",
                "应用处于顶层前台或窗口可见状态，退到后台后才会进入冻结评估。",
                DiagnosisSeverity.ACTIVE,
            )
            "mutiwindow_app" -> Triple(
                "处于分屏或小窗模式 (MUTIWINDOW)",
                "应用处于多窗口模式，退出小窗/分屏后才会冻结。",
                DiagnosisSeverity.ACTIVE,
            )
            "fgservice", "foreground_service_app", "fgservice_sys", "sys_fgservice" -> Triple(
                "存在活跃前台服务 ($normalized)",
                "应用当前运行着前台服务，系统暂缓或跳过冻结。",
                DiagnosisSeverity.ACTIVE,
            )
            "fg_connection_app", "fg_perceptible" -> Triple(
                "与前台应用存在绑定关联 ($normalized)",
                "当前前台应用正通过 Binder / Service 与该应用通信，系统暂不冻结。",
                DiagnosisSeverity.ACTIVE,
            )
            "vpn_app" -> Triple(
                "正在提供 VPN 通道 (VPN)",
                "应用当前作为活跃 VPN 服务运行，系统跳过冻结。",
                DiagnosisSeverity.BLOCKER,
            )
            "bluetooth_app", "bluetooth" -> Triple(
                "正在使用蓝牙连接 (BLUETOOTH)",
                "应用当前与蓝牙设备保持活跃连接，系统暂缓冻结。",
                DiagnosisSeverity.ACTIVE,
            )
            "camera_app" -> Triple(
                "正在使用相机 (CAMERA)",
                "应用当前占用相机设备，系统跳过冻结。",
                DiagnosisSeverity.ACTIVE,
            )
            "ime_app", "sys_ime_screenon" -> Triple(
                "当前输入法保护 ($normalized)",
                "应用为系统输入法，为避免输入卡顿系统跳过冻结。",
                DiagnosisSeverity.BLOCKER,
            )
            "widget_app", "romote_view_app" -> Triple(
                "桌面小组件 / 远程视图保护 ($normalized)",
                "系统识别到该应用关联桌面小组件或远程视图，亮屏期可能暂缓冻结。",
                DiagnosisSeverity.ACTIVE,
            )
            "wallpaper" -> Triple(
                "当前壁纸应用 (wallpaper)",
                "应用正在提供系统动态壁纸服务，系统跳过冻结。",
                DiagnosisSeverity.BLOCKER,
            )
            "accessibility" -> Triple(
                "已启用无障碍服务 (accessibility)",
                "应用正在运行无障碍服务，系统与模块均自动免冻。",
                DiagnosisSeverity.BLOCKER,
            )
            "deviceowner" -> Triple(
                "设备管理员 / DeviceOwner",
                "应用拥有设备所有者权限，系统默认免冻。",
                DiagnosisSeverity.BLOCKER,
            )
            "importantapp", "holdon" -> Triple(
                "系统标记为重要/保活应用 ($normalized)",
                "应用处于系统任务锁定或重要进程保护名单中。",
                DiagnosisSeverity.BLOCKER,
            )
            "systemapp" -> Triple(
                "系统核心应用免冻 (systemapp)",
                "该系统应用不在官方可冻结管控列表内。",
                DiagnosisSeverity.BLOCKER,
            )
            "systemblack", "sysblack_plugged" -> Triple(
                "充电期系统保护名单 ($normalized)",
                "充电期间系统放宽该类应用的冻结限制。",
                DiagnosisSeverity.ACTIVE,
            )
            "googleapp" -> Triple(
                "国际版 Google 服务豁免 (googleapp)",
                "系统策略对 Google 核心服务免冻。",
                DiagnosisSeverity.BLOCKER,
            )
            "virtual_display_app", "carwith_cast" -> Triple(
                "投屏 / 虚拟显示或车联活跃 ($normalized)",
                "应用正在使用虚拟显示或 CarWith 投屏，系统暂不冻结。",
                DiagnosisSeverity.ACTIVE,
            )
            "backup_app" -> Triple(
                "正在执行系统备份 / 换机 (BACKUP)",
                "系统检测到备份或换机任务进行中，暂缓冻结。",
                DiagnosisSeverity.ACTIVE,
            )
            "tts_app" -> Triple(
                "正在使用语音播报 (TTS)",
                "应用正通过文本转语音服务播放音频，暂缓冻结。",
                DiagnosisSeverity.ACTIVE,
            )
            "no_icon_app" -> Triple(
                "无桌面图标组件豁免 (NO_ICON_APP)",
                "系统默认跳过无启动图标的后台服务型应用。",
                DiagnosisSeverity.BLOCKER,
            )
            "bind_systemui_app" -> Triple(
                "与系统界面绑定 (BIND_SYSTEMUI)",
                "应用正与 SystemUI 保持绑定，暂缓冻结。",
                DiagnosisSeverity.ACTIVE,
            )
            "broadcast_launch_app" -> Triple(
                "广播拉起宽限期 (BROADCAST_LAUNCH)",
                "应用刚因广播被拉起，处于短暂宽限窗口。",
                DiagnosisSeverity.ACTIVE,
            )
            "vibrator_app" -> Triple(
                "正在使用振动反馈 (VIBRATOR)",
                "应用当前持有活跃振动器请求，系统暂缓冻结。",
                DiagnosisSeverity.ACTIVE,
            )
            "valid_app" -> Triple(
                "系统有效活跃保护 (VALID_APP)",
                "应用处于系统判定有效活跃期内，暂不冻结。",
                DiagnosisSeverity.ACTIVE,
            )
            "controller_app" -> Triple(
                "媒体或控制会话活跃 (CONTROLLER_APP)",
                "应用存在活跃媒体控制或系统控制器会话，系统暂缓冻结。",
                DiagnosisSeverity.ACTIVE,
            )
            "zygote_app" -> Triple(
                "系统孵化进程保护 (ZYGOTE_APP)",
                "进程关联系统孵化/预加载上下文，官方过滤层跳过冻结。",
                DiagnosisSeverity.BLOCKER,
            )
            "instrumentation_app" -> Triple(
                "自动化测试 / 调试保护 (INSTRUMENTATION)",
                "应用当前挂载了 Instrumentation 调试或自动化测试进程，系统跳过冻结。",
                DiagnosisSeverity.BLOCKER,
            )
            "app_function" -> Triple(
                "正在执行应用功能回调 (APP_FUNCTION)",
                "应用当前正在响应系统 AppFunction 能力调用，完成后恢复冻结。",
                DiagnosisSeverity.ACTIVE,
            )
            "freeze_able" -> Triple(
                "官方上次评估允许冻结 (freeze_able)",
                "官方策略层已放行，可能正在等待冷却时间或下一次冻结调度。",
                DiagnosisSeverity.INFO,
            )
            else -> Triple(
                "官方拒冻码：$normalized",
                "官方 Greeze / PolicyMaker 最近一次拒绝冻结该应用时返回了原因码 $normalized。",
                DiagnosisSeverity.ACTIVE,
            )
        }
    }

    fun formatAge(ageMs: Long): String {
        if (ageMs < 0L) return ""
        val sec = ageMs / 1_000L
        return when {
            sec < 5L -> "刚刚"
            sec < 60L -> "${sec}秒前"
            sec < 3_600L -> "${sec / 60L}分钟前"
            else -> "${sec / 3_600L}小时前"
        }
    }

    fun encode(report: AppFreezeDiagnosisReport): String = buildString {
        append(WIRE_VERSION)
            .append('|').append(report.uid)
            .append('|').append(sanitize(report.packageName))
            .append('|').append(if (report.greezeReady) 1 else 0)
            .append('|').append(if (report.uidInGreezeFrozen) 1 else 0)
            .append('|').append(sanitize(report.lastOfficialReasonRaw))
            .append('|').append(sanitize(report.lastOfficialReasonSource))
            .append('|').append(report.lastOfficialReasonAgeMs)
        for (item in report.items) {
            append('\n')
                .append(sanitize(item.code))
                .append('|').append(item.severity.name)
                .append('|').append(sanitize(item.title))
                .append('|').append(sanitize(item.detail))
                .append('|').append(sanitize(item.suggestion.orEmpty()))
        }
    }

    fun decode(raw: String?): AppFreezeDiagnosisReport? {
        if (raw.isNullOrBlank()) return null
        val lines = raw.split('\n')
        val header = lines.firstOrNull()?.split('|') ?: return null
        if (header.size < 8 || header[0] != WIRE_VERSION) return null
        val uid = header[1].toIntOrNull() ?: return null
        val pkg = header[2]
        val greezeReady = header[3] == "1"
        val uidFrozen = header[4] == "1"
        val lastRaw = header[5]
        val lastSource = header[6]
        val lastAgeMs = header[7].toLongOrNull() ?: -1L
        val items = ArrayList<AppFreezeDiagnosisItem>()
        for (i in 1 until lines.size) {
            val line = lines[i]
            if (line.isBlank()) continue
            val parts = line.split('|')
            if (parts.size < 4) continue
            val severity = runCatching { DiagnosisSeverity.valueOf(parts[1]) }
                .getOrDefault(DiagnosisSeverity.INFO)
            val suggestion = parts.getOrNull(4)?.takeIf { it.isNotBlank() }
            items.add(
                AppFreezeDiagnosisItem(
                    code = parts[0],
                    severity = severity,
                    title = parts[2],
                    detail = parts[3],
                    suggestion = suggestion,
                )
            )
        }
        return AppFreezeDiagnosisReport(
            uid = uid,
            packageName = pkg,
            greezeReady = greezeReady,
            uidInGreezeFrozen = uidFrozen,
            lastOfficialReasonRaw = lastRaw,
            lastOfficialReasonSource = lastSource,
            lastOfficialReasonAgeMs = lastAgeMs,
            items = items,
        )
    }

    private fun sanitize(input: String): String =
        input.replace('|', '/').replace('\n', ' ').replace('\r', ' ').trim()
}
