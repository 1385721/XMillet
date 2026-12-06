package io.github.univers629.millet.core

/**
 * 单应用冻结态 OOM 优先级留存档位。
 *
 * 仅在目标 UID 已处于官方冻结态且位于后台时生效；解冻、进前台、退出或模块热重载卸载后恢复原生 adj。
 */
enum class OomProtectLevel(
    val adj: Int,
    val label: String,
    val shortLabel: String,
) {
    OFF(-1, "关闭", "关闭"),
    MODERATE(500, "适中", "留存 500"),
    STRONG(200, "强力", "留存 200");

    companion object {
        fun fromAdj(adj: Int?): OomProtectLevel = when (adj) {
            MODERATE.adj -> MODERATE
            STRONG.adj -> STRONG
            else -> OFF
        }

        fun fromIndex(index: Int): OomProtectLevel =
            entries.getOrElse(index) { OFF }
    }
}

/**
 * 纯 JVM 可测的冻结态 OOM 优先级留存编解码与裁决规则。
 *
 * `Settings.xml` / JSON 备份以 `Set<String>` 形式存储条目，格式为 `<policyTarget>=<adj>`
 * （例如 `com.tencent.mm=500` 或双开 `com.tencent.mm#999=200`），保持与现有策略集合一致的双开隔离语义。
 */
object OomRetentionPolicy {

    const val ADJ_MIN = 0
    const val ADJ_MAX = 999
    const val ADJ_FOREGROUND = 0
    /** AOSP `ActivityManager.PROCESS_STATE_TOP`（仅真实顶层可见 Activity，排除 `BOUND_TOP=3` / `FGS=4` 等后台绑定服务）。 */
    const val PROC_STATE_TOP = 2
    const val TOP_ADJ_THAW_COOLDOWN_MS = 2_000L
    const val TOP_ADJ_THAW_WINDOW_MS = 600_000L
    const val TOP_ADJ_THAW_MAX_PER_WINDOW = 3
    const val LMKD_REAPPLY_MIN_INTERVAL_MS = 5_000L

    /** 当前预设允许写入的 OOM 留存档位值集合。 */
    val ALLOWED_PRESET_ADJS: Set<Int> = setOf(
        OomProtectLevel.MODERATE.adj,
        OomProtectLevel.STRONG.adj,
    )

    fun isValidPresetAdj(adj: Int): Boolean = adj in ALLOWED_PRESET_ADJS

    fun encodeEntry(policyTarget: String, adj: Int): String {
        require(AppUidUtils.validPolicyTarget(policyTarget)) { "Invalid OOM policy target: $policyTarget" }
        require(isValidPresetAdj(adj)) { "Invalid OOM protect adj: $adj" }
        return "$policyTarget=$adj"
    }

    /**
     * 解析单条 `<policyTarget>=<adj>` 编码；格式非法或档位不在白名单内时返回 null。
     */
    fun parseEntry(raw: String): Pair<String, Int>? {
        val trimmed = raw.trim()
        val sep = trimmed.indexOf('=')
        if (sep <= 0 || sep != trimmed.lastIndexOf('=') || sep == trimmed.lastIndex) return null
        val target = trimmed.substring(0, sep)
        if (!AppUidUtils.validPolicyTarget(target)) return null
        val adj = trimmed.substring(sep + 1).toIntOrNull() ?: return null
        if (!isValidPresetAdj(adj)) return null
        return target to adj
    }

    fun isValidEntry(raw: String): Boolean = parseEntry(raw) != null

    /**
     * 净化并按目标去重（同一目标重复出现时以更低/更强留存档位为准）。
     */
    fun sanitizeEntries(rawEntries: Collection<String>): LinkedHashSet<String> {
        val deduped = LinkedHashMap<String, Int>()
        for (item in rawEntries) {
            val (target, adj) = parseEntry(item) ?: continue
            val existing = deduped[target]
            if (existing == null || adj < existing) {
                deduped[target] = adj
            }
        }
        val result = LinkedHashSet<String>(deduped.size)
        for ((target, adj) in deduped) {
            result.add("$target=$adj")
        }
        return result
    }

    /**
     * 将净化后的条目集合解析为 `policyTarget -> adj` 映射表。
     */
    fun parseMap(entries: Collection<String>): Map<String, Int> {
        if (entries.isEmpty()) return emptyMap()
        val map = LinkedHashMap<String, Int>(entries.size)
        for (item in entries) {
            val (target, adj) = parseEntry(item) ?: continue
            val existing = map[target]
            if (existing == null || adj < existing) {
                map[target] = adj
            }
        }
        return map
    }

    /**
     * 更新单个应用实例的 OOM 留存档位，返回新的集合副本。
     */
    fun updateEntry(
        currentEntries: Set<String>,
        packageName: String,
        uid: Int,
        level: OomProtectLevel,
    ): LinkedHashSet<String> {
        val target = AppUidUtils.encodeQueryTarget(packageName, uid)
        val map = LinkedHashMap(parseMap(currentEntries))
        if (level == OomProtectLevel.OFF) {
            map.remove(target)
        } else if (AppUidUtils.validPolicyTarget(target)) {
            map[target] = level.adj
        }
        val result = LinkedHashSet<String>(map.size)
        for ((k, v) in map) {
            result.add("$k=$v")
        }
        return result
    }

    /**
     * 解析目标 UID 关联包集合对应的有效 OOM 保护值（共享 UID 多包命中时取最低/最强留存值）。
     */
    fun resolveTargetAdj(
        oomProtectMap: Map<String, Int>,
        packageNames: Collection<String>,
        uid: Int,
    ): Int? {
        if (oomProtectMap.isEmpty() || packageNames.isEmpty() || !AppUidUtils.isManagedAppUid(uid)) {
            return null
        }
        var best: Int? = null
        for (pkg in packageNames) {
            if (pkg.isEmpty()) continue
            val adj = oomProtectMap[AppUidUtils.encodeQueryTarget(pkg, uid)] ?: continue
            if (!isValidPresetAdj(adj)) continue
            if (best == null || adj < best) {
                best = adj
            }
        }
        return best
    }

    fun resolveTargetAdj(
        oomProtectMap: Map<String, Int>,
        packageName: String,
        uid: Int,
    ): Int? = resolveTargetAdj(oomProtectMap, listOf(packageName), uid)

    /**
     * 判断指定进程当前是否允许应用冻结态 OOM 保护。
     */
    fun isEligible(
        isSystemApp: Boolean,
        isFrozen: Boolean,
        isWhiteListed: Boolean,
        isBuiltinProtected: Boolean,
        isForeground: Boolean,
        requestedAdj: Int?,
    ): Boolean {
        if (requestedAdj == null || !isValidPresetAdj(requestedAdj)) return false
        return !isSystemApp && isFrozen && !isWhiteListed && !isBuiltinProtected && !isForeground
    }

    /**
     * 判断是否应触发 TOP-adj 解冻兜底：亮屏状态下，某处于冻结态的受管 UID 被 OomAdjuster 提权至
     * 真实顶层前台（`mCurAdj == 0` 且 `mCurProcState == PROCESS_STATE_TOP(2)`）且已超过冷却期时，
     * 触发一次官方解冻防止前台卡死或白屏；排除仅因桌面小组件/前台绑定而拿到 `adj=0` 的后台服务
     * （如 `PROCESS_STATE_BOUND_TOP=3` / `FGS=4`），避免与 Greeze 反复冻结解冻拉扯。
     */
    fun shouldTriggerTopAdjThaw(
        isScreenOn: Boolean,
        isUidFrozen: Boolean,
        curAdj: Int,
        curProcState: Int,
        nowMs: Long,
        lastThawMs: Long?,
        thawsInWindow: Int = 0,
        cooldownMs: Long = TOP_ADJ_THAW_COOLDOWN_MS,
    ): Boolean {
        if (!isScreenOn || !isUidFrozen || curAdj != ADJ_FOREGROUND || curProcState != PROC_STATE_TOP) return false
        if (thawsInWindow >= TOP_ADJ_THAW_MAX_PER_WINDOW) return false
        if (lastThawMs != null && nowMs >= lastThawMs && nowMs - lastThawMs < cooldownMs) return false
        return true
    }

    /**
     * 判断 OOM 保护开启在 200 及以下时是否会命中 AOSP `MemCompactionHandler#shouldOomAdjThrottleCompaction`
     * （该阈值 `setAdj <= 200` 会跳过 `CompactSource.APP` 队列压缩，需走 `CachedAppOptimizer.compactProcess` 直压）。
     */
    fun bypassesAmsAppCompactionThrottle(requestedAdj: Int?): Boolean =
        requestedAdj != null && requestedAdj in ADJ_MIN..200
}
