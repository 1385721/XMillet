package io.github.univers629.millet.core

import java.util.Base64
import java.util.EnumSet

/**
 * 策略集合角色分类：将应用级七项策略收敛为四类角色，统一指导 UI、模板、导入校验与配置净化。
 *
 * @property isExemption 是否属于保护/豁免类角色（脏数据收敛时安全优先于强冻限制）
 */
enum class PolicyRole(val isExemption: Boolean) {
    EXCLUSIVE_EXEMPTION(true),
    SOFT_EXEMPTION(true),
    FORCE_ROOT(false),
    FORCE_DEPENDENT(false),
}

/**
 * 应用级八项布尔策略的统一描述（前七项位次固定以兼容 v1 模板掩码，第八项为下载防误冻）。
 *
 * 每一项直接对应 [PrefsKeys] 里的一个集合键；模板与批量套用都只读写策略集合与可选 OOM 留存，
 * 不引入新的 Hook 侧存储结构。
 */
enum class PolicyFlag(
    val key: String,
    val label: String,
    val summary: String,
    val role: PolicyRole,
) {
    WHITE(
        PrefsKeys.WHITE_APP_SET,
        "免冻白名单",
        "永不冻结；主用户应用会同步把系统省电策略设为无限制",
        PolicyRole.EXCLUSIVE_EXEMPTION,
    ),
    MESSAGE(
        PrefsKeys.MESSAGE_APP_SET,
        "消息应用",
        "冻结态保留长连接并在收到推送或切网时短暂解冻处理消息",
        PolicyRole.SOFT_EXEMPTION,
    ),
    NOT_FREEZE_FGS(
        PrefsKeys.NOT_FREEZE_WHEN_HAS_FGS_SET,
        "前台服务时不冻结",
        "检测到活跃前台服务（播放、导航、下载）时阻止冻结",
        PolicyRole.SOFT_EXEMPTION,
    ),
    FORCE_FREEZE(
        PrefsKeys.FORCE_FREEZE_SET,
        "强制冻结",
        "向官方链路请求冻结并限制已适配的后台豁免",
        PolicyRole.FORCE_ROOT,
    ),
    BLOCK_THAW(
        PrefsKeys.BLOCK_THAW_SET,
        "禁止后台解冻",
        "仅放行前台打开，并全天候延后该冻结应用的非闹钟 Alarm（依附强制冻结）",
        PolicyRole.FORCE_DEPENDENT,
    ),
    FORBID_SYNC(
        PrefsKeys.FORBID_SYNC_BINDER_SET,
        "阻止同步 Binder 唤醒",
        "拦截 Sync / Check Binder 与 MilletHandler 唤醒（依附强制冻结）",
        PolicyRole.FORCE_DEPENDENT,
    ),
    IGNORE_NETWORK_WAKE(
        PrefsKeys.IGNORE_NETWORK_WAKE_SET,
        "忽略网络唤醒",
        "推送与网络变化不再唤醒，消息会延迟到手动打开（依附强制冻结）",
        PolicyRole.FORCE_DEPENDENT,
    ),
    DOWNLOAD_PROTECT(
        PrefsKeys.DOWNLOAD_PROTECT_SET,
        "按需下载防误冻",
        "准备冻结时采样双向网速，≥ 100 KB/s 时暂缓冻结防断流",
        PolicyRole.SOFT_EXEMPTION,
    );

    val bit: Int
        get() = 1 shl ordinal

    /** 是否只能在强制冻结开启时出现；与配置页「强力冻结」卡片内的折叠区一致。 */
    val dependsOnForceFreeze: Boolean
        get() = role == PolicyRole.FORCE_DEPENDENT

    companion object {
        fun fromMask(mask: Int): Set<PolicyFlag> =
            entries.filterTo(EnumSet.noneOf(PolicyFlag::class.java)) { (mask and it.bit) != 0 }

        fun toMask(flags: Set<PolicyFlag>): Int = flags.fold(0) { acc, flag -> acc or flag.bit }

        /** 按枚举顺序输出中文标签，供摘要行使用。 */
        fun describe(flags: Set<PolicyFlag>, oomLevel: OomProtectLevel? = null): String {
            val base = entries.filter { it in flags }.map { it.label }
            val oomSuffix = when (oomLevel) {
                null -> null
                OomProtectLevel.OFF -> if (PolicyFlag.WHITE in flags) null else "默认留存"
                OomProtectLevel.MODERATE -> "留存中优先"
                OomProtectLevel.STRONG -> "留存高优先"
            }
            val parts = if (oomSuffix != null) base + oomSuffix else base
            return if (parts.isEmpty()) "未配置" else parts.joinToString(" · ")
        }
    }
}

/**
 * 策略模板：八项布尔策略与可选 OOM 后台留存档位的合法组合。
 *
 * 套用时会把目标应用在八个集合中的成员关系一次性写成 [flags]，不在 [flags] 里的策略一律关闭；
 * [oomLevel] 为 null 时保留应用当前的后台留存档位，非 null 时一并写入目标档位。
 */
data class PolicyTemplate(
    val id: String,
    val name: String,
    val flags: Set<PolicyFlag>,
    val description: String,
    val builtIn: Boolean,
    val oomLevel: OomProtectLevel? = null,
) {
    /** 应用当前策略集合与模板完全一致（若模板指定了 OOM 档位则一并比对）才算「在用」。 */
    fun matches(current: Set<PolicyFlag>, currentOom: OomProtectLevel? = null): Boolean {
        if (current != flags) return false
        if (oomLevel == null || currentOom == null) return true
        return currentOom == oomLevel
    }
}

/**
 * 七项策略的互斥与依附规则。
 *
 * 以 `AppProfileScreenMiuix` 中各开关的 `onCheckedChange` 为权威实现逐条复刻，
 * 模板编辑器只能通过 [toggle] 改变组合，所以模板能到达的状态与配置页完全一致，
 * 套用模板与在配置页逐个拨动开关的落盘结果等价。
 */
object PolicyRules {

    /** 模拟在配置页上把 [flag] 拨到 [checked] 后的完整状态。 */
    fun toggle(current: Set<PolicyFlag>, flag: PolicyFlag, checked: Boolean): Set<PolicyFlag> {
        val next = EnumSet.noneOf(PolicyFlag::class.java).apply { addAll(current) }
        if (!checked) {
            next.remove(flag)
            if (flag == PolicyFlag.FORCE_FREEZE) {
                // 关闭强制冻结时，依附项随折叠区一起清空。
                next.remove(PolicyFlag.BLOCK_THAW)
                next.remove(PolicyFlag.FORBID_SYNC)
                next.remove(PolicyFlag.IGNORE_NETWORK_WAKE)
            }
            return next
        }
        when (flag) {
            PolicyFlag.WHITE -> {
                next.clear()
                next.add(PolicyFlag.WHITE)
            }

            PolicyFlag.MESSAGE -> {
                next.add(PolicyFlag.MESSAGE)
                next.remove(PolicyFlag.WHITE)
                next.remove(PolicyFlag.IGNORE_NETWORK_WAKE)
            }

            PolicyFlag.NOT_FREEZE_FGS, PolicyFlag.DOWNLOAD_PROTECT -> {
                next.add(flag)
                next.remove(PolicyFlag.WHITE)
                if (PolicyFlag.FORCE_FREEZE in current) {
                    next.remove(PolicyFlag.FORCE_FREEZE)
                    next.remove(PolicyFlag.BLOCK_THAW)
                    next.remove(PolicyFlag.FORBID_SYNC)
                    next.remove(PolicyFlag.IGNORE_NETWORK_WAKE)
                }
            }

            PolicyFlag.FORCE_FREEZE -> {
                next.add(PolicyFlag.FORCE_FREEZE)
                next.remove(PolicyFlag.WHITE)
                next.remove(PolicyFlag.NOT_FREEZE_FGS)
                next.remove(PolicyFlag.DOWNLOAD_PROTECT)
            }

            PolicyFlag.BLOCK_THAW, PolicyFlag.FORBID_SYNC -> {
                // 配置页上这两个开关只在强制冻结展开后可见。
                if (PolicyFlag.FORCE_FREEZE in next) next.add(flag)
            }

            PolicyFlag.IGNORE_NETWORK_WAKE -> {
                if (PolicyFlag.FORCE_FREEZE in next) {
                    next.add(PolicyFlag.IGNORE_NETWORK_WAKE)
                    next.remove(PolicyFlag.MESSAGE)
                }
            }
        }
        return next
    }

    /** 判断组合能否在配置页上被拨出来；用于校验持久化的自定义模板。 */
    fun isValid(flags: Set<PolicyFlag>, oomLevel: OomProtectLevel? = null): Boolean {
        if (PolicyFlag.WHITE in flags && flags.size != 1) return false
        if (PolicyFlag.WHITE in flags && oomLevel != null && oomLevel != OomProtectLevel.OFF) return false
        if (flags.any { it.dependsOnForceFreeze } && PolicyFlag.FORCE_FREEZE !in flags) return false
        if (PolicyFlag.FORCE_FREEZE in flags &&
            (PolicyFlag.NOT_FREEZE_FGS in flags || PolicyFlag.DOWNLOAD_PROTECT in flags)
        ) {
            return false
        }
        if (PolicyFlag.MESSAGE in flags && PolicyFlag.IGNORE_NETWORK_WAKE in flags) return false
        return true
    }

    /**
     * 安全优先收敛：当持久化配置中出现非法组合时（例如手工改 XML 或历史脏数据），
     * 按「独占豁免 > 软豁免 > 强冻约束」收敛成合法且幂等的 [PolicyFlag] 集合。
     */
    fun sanitizeFlags(flags: Set<PolicyFlag>): Set<PolicyFlag> {
        if (PolicyFlag.WHITE in flags) return EnumSet.of(PolicyFlag.WHITE)
        val next = EnumSet.noneOf(PolicyFlag::class.java).apply { addAll(flags) }
        if ((PolicyFlag.NOT_FREEZE_FGS in next || PolicyFlag.DOWNLOAD_PROTECT in next) &&
            PolicyFlag.FORCE_FREEZE in next
        ) {
            next.remove(PolicyFlag.FORCE_FREEZE)
        }
        if (PolicyFlag.FORCE_FREEZE !in next) {
            next.removeIf { it.role == PolicyRole.FORCE_DEPENDENT }
        }
        if (PolicyFlag.MESSAGE in next && PolicyFlag.IGNORE_NETWORK_WAKE in next) {
            next.remove(PolicyFlag.IGNORE_NETWORK_WAKE)
        }
        return next
    }

    /**
     * 对 7 个策略集合做全量清洗与互斥收敛，返回规范化后的集合映射与是否发生修改。
     */
    fun sanitizePolicySets(setsByKey: Map<String, Set<String>>): Pair<Map<String, LinkedHashSet<String>>, Boolean> {
        var modified = false
        val allTargets = LinkedHashSet<String>()
        val validRawSets = LinkedHashMap<PolicyFlag, LinkedHashSet<String>>(PolicyFlag.entries.size)
        for (flag in PolicyFlag.entries) {
            val raw = setsByKey[flag.key].orEmpty()
            val cleaned = LinkedHashSet<String>(raw.size)
            for (target in raw) {
                if (AppUidUtils.validPolicyTarget(target)) {
                    cleaned.add(target)
                    allTargets.add(target)
                } else {
                    modified = true
                }
            }
            validRawSets[flag] = cleaned
        }

        val sanitizedSets = LinkedHashMap<String, LinkedHashSet<String>>(PolicyFlag.entries.size)
        for (flag in PolicyFlag.entries) {
            sanitizedSets[flag.key] = LinkedHashSet()
        }

        for (target in allTargets) {
            val current = EnumSet.noneOf(PolicyFlag::class.java)
            for (flag in PolicyFlag.entries) {
                if (target in validRawSets[flag].orEmpty()) current.add(flag)
            }
            val cleanFlags = sanitizeFlags(current)
            if (cleanFlags != current) modified = true
            for (flag in cleanFlags) {
                sanitizedSets.getValue(flag.key).add(target)
            }
        }
        return sanitizedSets to modified
    }

    /**
     * 找出跨 7 个策略集合中存在非法组合的策略目标（用于 JSON 备份导入的严格校验）。
     */
    fun findInvalidTargets(setsByKey: Map<String, Set<String>>): Map<String, Set<PolicyFlag>> {
        val allTargets = LinkedHashSet<String>()
        for (flag in PolicyFlag.entries) {
            allTargets.addAll(setsByKey[flag.key].orEmpty())
        }
        val invalid = LinkedHashMap<String, Set<PolicyFlag>>()
        for (target in allTargets) {
            val current = EnumSet.noneOf(PolicyFlag::class.java)
            for (flag in PolicyFlag.entries) {
                if (target in setsByKey[flag.key].orEmpty()) current.add(flag)
            }
            if (!isValid(current)) {
                invalid[target] = current
            }
        }
        return invalid
    }
}

/**
 * 批量套用消息类模板时的常见即时通讯与邮件应用推荐包名表（仅作勾选快捷入口，不自动写入任何策略）。
 */
object RecommendedMessageApps {
    val PACKAGES: Set<String> = linkedSetOf(
        "com.tencent.mm",
        "com.tencent.mobileqq",
        "com.tencent.tim",
        "com.tencent.wework",
        "com.alibaba.android.rimet",
        "com.ss.android.lark",
        "org.telegram.messenger",
        "org.telegram.messenger.web",
        "org.thunderdog.challegram",
        "tw.nekomimi.nekogram",
        "com.whatsapp",
        "com.discord",
        "jp.naver.line.android",
        "org.thoughtcrime.securesms",
        "com.facebook.orca",
        "com.Slack",
        "com.tencent.androidqqmail",
        "com.netease.mobimail",
        "com.microsoft.office.outlook",
        "com.google.android.gm",
    )

    fun matches(packageName: String): Boolean = packageName in PACKAGES
}

/** 内置预设模板，ID 固定，便于路由与跨代迁移。 */
object PolicyTemplatePresets {

    val ALL: List<PolicyTemplate> = listOf(
        PolicyTemplate(
            id = "builtin_unrestricted",
            name = "完全放行",
            flags = setOf(PolicyFlag.WHITE),
            description = "永不冻结并清除后台留存覆写。适合输入法、桌面插件、自动化工具等必须常驻的应用；主用户应用会同步系统省电策略为无限制。",
            builtIn = true,
            oomLevel = OomProtectLevel.OFF,
        ),
        PolicyTemplate(
            id = "builtin_message",
            name = "消息保活",
            flags = setOf(PolicyFlag.MESSAGE),
            description = "正常冻结，保留长连接并在收到推送或切网时短暂解冻处理消息。适合微信、QQ、Telegram 等主力聊天与邮件应用。",
            builtIn = true,
        ),
        PolicyTemplate(
            id = "builtin_force_message",
            name = "强冻消息唤醒",
            flags = setOf(
                PolicyFlag.FORCE_FREEZE,
                PolicyFlag.BLOCK_THAW,
                PolicyFlag.FORBID_SYNC,
                PolicyFlag.MESSAGE,
            ),
            description = "离开前台快速冻结，压制同步 Binder、后台服务等非消息唤醒；保留深睡网络、长连接保活、内核网络包与官方推送唤醒，保障息屏与深睡下消息和来电秒冻秒解。",
            builtIn = true,
        ),
        PolicyTemplate(
            id = "builtin_fgs",
            name = "前台保活",
            flags = setOf(PolicyFlag.NOT_FREEZE_FGS),
            description = "有活跃前台服务时不冻结。适合音乐、导航、运动记录、录音等后台持续工作的应用。",
            builtIn = true,
        ),
        PolicyTemplate(
            id = "builtin_download",
            name = "下载传输保活",
            flags = setOf(PolicyFlag.NOT_FREEZE_FGS, PolicyFlag.DOWNLOAD_PROTECT),
            description = "存在前台服务或活跃下载网速（≥ 100 KB/s）时暂缓冻结，下载完成后闲置自动冻结。适合网盘、浏览器、下载器与游戏更新。",
            builtIn = true,
        ),
        PolicyTemplate(
            id = "builtin_battery",
            name = "省电优先",
            flags = setOf(PolicyFlag.FORCE_FREEZE, PolicyFlag.BLOCK_THAW, PolicyFlag.FORBID_SYNC),
            description = "强冻结并压制后台解冻、同步 Binder 与冻结态非闹钟 Alarm，基本只在打开时运行。适合偶尔使用、爱自启的应用。",
            builtIn = true,
        ),
        PolicyTemplate(
            id = "builtin_offline",
            name = "离线冻结",
            flags = setOf(
                PolicyFlag.FORCE_FREEZE,
                PolicyFlag.BLOCK_THAW,
                PolicyFlag.FORBID_SYNC,
                PolicyFlag.IGNORE_NETWORK_WAKE,
            ),
            description = "在省电优先基础上忽略网络唤醒并全天候延后自身非闹钟 Alarm，冻结持续到手动打开或系统级 FCM/MiPush 广播到达。",
            builtIn = true,
        ),
    )

    fun find(id: String): PolicyTemplate? = ALL.firstOrNull { it.id == id }
}

/**
 * 自定义模板的持久化编码（v2，向下无损兼容 v1）。
 *
 * - `v1` 行格式：`id;mask;base64url(name)`（低 7 位策略掩码，OOM 档位视为不改动 `null`）；
 * - `v2` 行格式：`id;mask;base64url(name);oomCode`（8 位策略掩码；`oomCode` 为空表示不改动，`0`/`500`/`200` 分别对应默认/中/高优先级）。
 * 名称做 Base64 避开分隔符与换行，非法行在解码时丢弃，保证 UI 拿到的模板都能被配置页复现。
 */
object PolicyTemplateCodec {

    private const val HEADER_V1 = "v1"
    private const val HEADER_V2 = "v2"
    const val CUSTOM_ID_PREFIX = "custom_"
    const val MAX_NAME_LENGTH = 16

    fun encode(templates: List<PolicyTemplate>): String = buildString {
        append(HEADER_V2)
        for (template in templates) {
            if (template.builtIn) continue
            append('\n')
            append(template.id)
            append(';')
            append(PolicyFlag.toMask(template.flags))
            append(';')
            append(
                Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(template.name.toByteArray(Charsets.UTF_8))
            )
            append(';')
            append(encodeOomCode(template.oomLevel))
        }
    }

    fun decode(raw: String?): List<PolicyTemplate> {
        if (raw.isNullOrBlank()) return emptyList()
        val lines = raw.split('\n')
        val header = lines.firstOrNull()?.trim() ?: return emptyList()
        if (header != HEADER_V1 && header != HEADER_V2) return emptyList()
        val result = ArrayList<PolicyTemplate>()
        val seenIds = HashSet<String>()
        for (line in lines.drop(1)) {
            val trimmedLine = line.trim()
            if (trimmedLine.isEmpty()) continue
            val parts = trimmedLine.split(';')
            val validParts = when (header) {
                HEADER_V1 -> parts.size == 3
                HEADER_V2 -> parts.size == 3 || parts.size == 4
                else -> false
            }
            if (!validParts) continue
            val id = parts[0]
            if (!id.startsWith(CUSTOM_ID_PREFIX) || !seenIds.add(id)) continue
            val mask = parts[1].toIntOrNull() ?: continue
            val flags = PolicyFlag.fromMask(mask)
            val oomPair = if (parts.size == 4) decodeOomCode(parts[3]) else (true to null)
            if (!oomPair.first) continue
            val oomLevel = oomPair.second
            if (flags.isEmpty() || !PolicyRules.isValid(flags, oomLevel)) continue
            val name = runCatching {
                String(Base64.getUrlDecoder().decode(parts[2]), Charsets.UTF_8)
            }.getOrNull()?.trim().orEmpty()
            if (name.isEmpty()) continue
            result.add(custom(id, name.take(MAX_NAME_LENGTH), flags, oomLevel))
        }
        return result
    }

    /** 构造自定义模板；描述由组合自动生成，避免手写说明与实际策略不一致。 */
    fun custom(
        id: String,
        name: String,
        flags: Set<PolicyFlag>,
        oomLevel: OomProtectLevel? = null,
    ): PolicyTemplate = PolicyTemplate(
        id = id,
        name = name,
        flags = flags,
        description = "自定义组合：${PolicyFlag.describe(flags, oomLevel)}",
        builtIn = false,
        oomLevel = oomLevel,
    )

    private fun encodeOomCode(level: OomProtectLevel?): String = when (level) {
        null -> ""
        OomProtectLevel.OFF -> "0"
        OomProtectLevel.MODERATE -> OomProtectLevel.MODERATE.adj.toString()
        OomProtectLevel.STRONG -> OomProtectLevel.STRONG.adj.toString()
    }

    /** @return Pair(valid, decodedLevel) */
    private fun decodeOomCode(raw: String): Pair<Boolean, OomProtectLevel?> = when (raw.trim()) {
        "" -> true to null
        "0" -> true to OomProtectLevel.OFF
        "500" -> true to OomProtectLevel.MODERATE
        "200" -> true to OomProtectLevel.STRONG
        else -> false to null
    }
}
