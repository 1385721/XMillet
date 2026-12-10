package io.github.univers629.millet.ui

import android.content.Context
import android.content.SharedPreferences
import io.github.univers629.millet.core.AppUidUtils
import io.github.univers629.millet.core.OomRetentionPolicy
import io.github.univers629.millet.core.PolicyRules
import io.github.univers629.millet.core.PolicyTemplateCodec
import io.github.univers629.millet.core.PrefReader
import io.github.univers629.millet.core.PrefsDefaults
import io.github.univers629.millet.core.PrefsKeys
import io.github.univers629.millet.core.UiPrefsKeys
import io.github.univers629.millet.ui.model.TombSection
import io.github.univers629.millet.ui.navigation.BackAnimationMode
import io.github.univers629.millet.ui.navigation.BackExitDirection
import io.github.univers629.millet.ui.theme.PopupMaterial
import io.github.univers629.millet.ui.util.PolicyTemplateStore
import top.yukonga.miuix.kmp.theme.ThemeColorSpec
import top.yukonga.miuix.kmp.theme.ThemePaletteStyle
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.util.Locale

/**
 * 模块配置与界面外观的 JSON 备份导出、导入恢复与重置工具。
 * 导入先校验全部配置再按完整快照写入；备份中缺省的界面外观键保持本机原值，避免旧备份清空外观设置。
 * 重置写入 [PrefsDefaults] 定义的核心键，并把界面外观恢复为出厂默认值。
 */
object BackupRestoreHelper {

    private const val SCHEMA_KEY = "schemaVersion"
    private const val SCHEMA_VERSION = 2
    private const val CUSTOM_TEMPLATES_KEY = PolicyTemplateStore.KEY_CUSTOM_TEMPLATES

    /** 曾出现在旧版 v1 备份中的已废弃键：导入时兼容忽略并按需迁移，不因未知键拒绝恢复。 */
    private val DEPRECATED_KEYS: Set<String> = setOf(
        "fastScreenOffFreeze",
        "launchModePolicy",
        "dozeEnterDelaySec",
        "strictFrozenBroadcast",
        "blockBgServiceWake",
        "protectAutofillCredentialSession",
    )

    private val BOOLEAN_KEYS: List<String> = listOf(
        PrefsKeys.IS_LOG,
        PrefsKeys.SIMPLIFY_LOG,
        PrefsKeys.DISABLE_KILL,
        PrefsKeys.DISABLE_CHARGE,
        PrefsKeys.DISABLE_SCREEN_ON_THAW,
        PrefsKeys.BLOCK_ADD_POWER_SAVE_WHITELIST_APPS,
        PrefsKeys.BLOCK_CLOUD_DOZE_WHITELIST,
        PrefsKeys.BLOCK_CLOUD_FROZEN_WHITELIST,
        PrefsKeys.BATTERY_CHANGE_OBSERVE,
        PrefsKeys.LOG_TO_LOCAL,
        PrefsKeys.DOZE_LOG,
        PrefsKeys.ENABLE_DOZE,
        PrefsKeys.SKIP_STATE_CHECK,
        PrefsKeys.DISABLE_MOTION_LISTENER,
        PrefsKeys.FREEZE_STATS,
        PrefsKeys.FREEZE_DUAL_APP,
        PrefsKeys.POST_FREEZE_COMPACT,
        PrefsKeys.BLOCK_BG_WAKE,
        PrefsKeys.DEFER_FROZEN_PERIODIC
    )

    private val STRING_SET_KEYS: List<String> = listOf(
        PrefsKeys.WHITE_APP_SET,
        PrefsKeys.MESSAGE_APP_SET,
        PrefsKeys.FORCE_FREEZE_SET,
        PrefsKeys.BLOCK_THAW_SET,
        PrefsKeys.FORBID_SYNC_BINDER_SET,
        PrefsKeys.NOT_FREEZE_WHEN_HAS_FGS_SET,
        PrefsKeys.IGNORE_NETWORK_WAKE_SET,
        PrefsKeys.DOWNLOAD_PROTECT_SET
    )
    /** 界面外观的布尔键与缺省值：与 Hook 配置分开收集，互不覆盖。 */
    private val UI_BOOLEAN_KEYS: Map<String, Boolean> = linkedMapOf(
        UiPrefsKeys.COLOR_CUSTOMIZATION to false,
        UiPrefsKeys.ENABLE_BLUR to true,
        UiPrefsKeys.PROGRESSIVE_BLUR to true,
        UiPrefsKeys.AMOLED_BLACK to false,
        UiPrefsKeys.WIDE_SCREEN_RAIL to true,
        UiPrefsKeys.BASIC_RAIL_COLLAPSED to false,
        UiPrefsKeys.GLASS_RAIL_COLLAPSED to false,
        UiPrefsKeys.SHOW_TOMB_STATS to PrefsDefaults.FREEZE_STATS,
        UiPrefsKeys.PREDICTIVE_BACK to false,
        UiPrefsKeys.SWIPE_BACK to true,
    )

    /** 手动强调色缺省值（小米蓝），与 UiThemeState 保持一致。 */
    private val UI_DEFAULT_CUSTOM_KEY_COLOR = 0xFF2196F3.toInt()

    private val UI_INT_KEYS: Map<String, Int> = linkedMapOf(
        UiPrefsKeys.THEME_DARK_MODE to 0,
        UiPrefsKeys.KEY_COLOR to 0,
        UiPrefsKeys.LAST_CUSTOM_KEY_COLOR to UI_DEFAULT_CUSTOM_KEY_COLOR,
        UiPrefsKeys.FLOATING_BAR_STYLE to 2,
        UiPrefsKeys.POPUP_MATERIAL to PopupMaterial.Glass.preferenceIndex,
        UiPrefsKeys.BACK_ANIMATION to BackAnimationMode.Miuix.preferenceIndex,
        UiPrefsKeys.BACK_EXIT_DIRECTION to BackExitDirection.FollowGesture.preferenceIndex,
    )

    /** 整型 UI 键的合法取值，防止恢复出界面读不懂的档位。 */
    private val UI_INT_RANGES: Map<String, IntRange> = mapOf(
        UiPrefsKeys.THEME_DARK_MODE to 0..6,
        UiPrefsKeys.FLOATING_BAR_STYLE to 0..2,
        UiPrefsKeys.POPUP_MATERIAL to 0..1,
        UiPrefsKeys.BACK_ANIMATION to 0..2,
        UiPrefsKeys.BACK_EXIT_DIRECTION to 0..2,
    )

    private val UI_STRING_KEYS: Map<String, String> = linkedMapOf(
        UiPrefsKeys.PALETTE_STYLE to ThemePaletteStyle.TonalSpot.name,
        UiPrefsKeys.COLOR_SPEC to ThemeColorSpec.Spec2021.name,
    )

    /**
     * 备份覆盖的全部界面外观键（含单独处理的 [UiPrefsKeys.TOMB_SECTIONS]）。
     *
     * 供 [AppearancePrefsSafetyTest] 断言「[UiPrefsKeys] 里的每个键都进了备份」，
     * 将来新增外观键却忘了登记时测试先失败，而不是等用户换机恢复时发现设置丢了。
     */
    internal fun backupUiKeys(): Set<String> = buildSet {
        addAll(UI_BOOLEAN_KEYS.keys)
        addAll(UI_INT_KEYS.keys)
        addAll(UI_STRING_KEYS.keys)
        add(UiPrefsKeys.TOMB_SECTIONS)
    }

    internal data class ParsedBackup(
        val booleans: Map<String, Boolean>,
        val sets: Map<String, Set<String>>,
        val uiBooleans: Map<String, Boolean>,
        val uiInts: Map<String, Int>,
        val uiStrings: Map<String, String>,
        val uiTombSections: Set<String>?,
        val oomProtectSet: Set<String>,
        val logType: String,
        val logLevel: String,
        val customTemplatesEncoded: String?,
    )

    /**
     * 将全部配置键导出为格式化 JSON 字符串。
     */
    fun exportToJson(context: Context): String {
        return exportFromPrefs(PrefReader.openUiPrefs(context))
    }

    internal fun exportFromPrefs(sp: SharedPreferences): String {
        val root = JSONObject()
        root.put(SCHEMA_KEY, SCHEMA_VERSION)

        for (key in BOOLEAN_KEYS) {
            root.put(key, PrefReader.readUiBoolean(sp, key))
        }

        for (key in STRING_SET_KEYS) {
            val rawSet = PrefReader.readUiStringSet(sp, key)
            val cleanArray = JSONArray()
            rawSet.asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .sorted()
                .forEach { cleanArray.put(it) }
            root.put(key, cleanArray)
        }

        val oomArray = JSONArray()
        PrefReader.readUiStringSet(sp, PrefsKeys.OOM_PROTECT_SET)
            .asSequence()
            .sorted()
            .forEach { oomArray.put(it) }
        root.put(PrefsKeys.OOM_PROTECT_SET, oomArray)

        root.put(PrefsKeys.LOG_TYPE, sp.getString(PrefsKeys.LOG_TYPE, PrefsDefaults.LOG_TYPE) ?: PrefsDefaults.LOG_TYPE)
        root.put(PrefsKeys.LOG_LEVEL, sp.getString(PrefsKeys.LOG_LEVEL, PrefsDefaults.LOG_LEVEL) ?: PrefsDefaults.LOG_LEVEL)

        for ((key, default) in UI_BOOLEAN_KEYS) {
            root.put(key, sp.getBoolean(key, default))
        }
        for ((key, default) in UI_INT_KEYS) {
            root.put(key, sp.getInt(key, default))
        }
        for ((key, default) in UI_STRING_KEYS) {
            root.put(key, sp.getString(key, default) ?: default)
        }
        if (sp.contains(UiPrefsKeys.TOMB_SECTIONS)) {
            val tombArray = JSONArray()
            PrefReader.readUiStringSet(sp, UiPrefsKeys.TOMB_SECTIONS).sorted().forEach { tombArray.put(it) }
            root.put(UiPrefsKeys.TOMB_SECTIONS, tombArray)
        }

        val customTemplates = PolicyTemplateStore.loadCustom(sp)
        if (customTemplates.isNotEmpty()) {
            root.put(CUSTOM_TEMPLATES_KEY, PolicyTemplateCodec.encode(customTemplates))
        }

        return root.toString(2)
    }

    /**
     * 完整校验并解析备份 JSON：
     * - 兼容旧版 v1 废弃键，并将旧的 `strictFrozenBroadcast` / `blockBgServiceWake` 迁移至 `blockBgWake`；
     * - 备份中缺省的键按 [PrefsDefaults] 补齐，避免与本机残留策略混并导致误报冲突或遗留旧名单；
     * - 校验 8 项策略集合，并对 `whiteAppSet` 与 `oomProtectSet` 重叠条目做安全优先收敛。
     */
    internal fun parseBackupJson(jsonText: String): ParsedBackup {
        val tokener = JSONTokener(jsonText)
        val root = tokener.nextValue()
        require(root is JSONObject) { "Invalid backup JSON" }
        while (tokener.more()) {
            require(tokener.next() in " \t\r\n") { "Trailing backup JSON content" }
        }
        val version = if (root.has(SCHEMA_KEY)) {
            val value = root.get(SCHEMA_KEY)
            require(value is Int && value in 1..SCHEMA_VERSION) { "Unsupported backup schema" }
            value
        } else {
            0
        }
        val keys = root.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            require(
                key == SCHEMA_KEY ||
                    key in PrefsKeys.ALL_KEYS ||
                    key in UI_BOOLEAN_KEYS ||
                    key in UI_INT_KEYS ||
                    key in UI_STRING_KEYS ||
                    key == UiPrefsKeys.TOMB_SECTIONS ||
                    key in DEPRECATED_KEYS ||
                    key == CUSTOM_TEMPLATES_KEY
            ) { "Unknown backup key: $key" }
        }

        var recognizedFieldCount = 0
        val parsedBooleans = LinkedHashMap<String, Boolean>(BOOLEAN_KEYS.size)
        for (key in BOOLEAN_KEYS) {
            if (root.has(key)) {
                val value = root.get(key)
                require(value is Boolean) { "Expected Boolean for $key" }
                parsedBooleans[key] = value
                recognizedFieldCount++
            }
        }
        // 旧版两项后台唤醒拦截开关合并迁移至 blockBgWake
        if (!root.has(PrefsKeys.BLOCK_BG_WAKE)) {
            val hasLegacyBroadcast = root.has("strictFrozenBroadcast")
            val hasLegacyService = root.has("blockBgServiceWake")
            if (hasLegacyBroadcast || hasLegacyService) {
                val legacyBroadcast = if (hasLegacyBroadcast) {
                    val v = root.get("strictFrozenBroadcast")
                    require(v is Boolean) { "Expected Boolean for strictFrozenBroadcast" }
                    v
                } else {
                    false
                }
                val legacyService = if (hasLegacyService) {
                    val v = root.get("blockBgServiceWake")
                    require(v is Boolean) { "Expected Boolean for blockBgServiceWake" }
                    v
                } else {
                    false
                }
                parsedBooleans[PrefsKeys.BLOCK_BG_WAKE] = legacyBroadcast || legacyService
                recognizedFieldCount++
            }
        }

        val parsedSets = LinkedHashMap<String, Set<String>>(STRING_SET_KEYS.size)
        for (key in STRING_SET_KEYS) {
            if (root.has(key)) {
                parsedSets[key] = parsePolicySet(key, root.get(key), version)
                recognizedFieldCount++
            }
        }

        val parsedUiBooleans = LinkedHashMap<String, Boolean>(UI_BOOLEAN_KEYS.size)
        for ((key, _) in UI_BOOLEAN_KEYS) {
            if (root.has(key)) {
                val value = root.get(key)
                require(value is Boolean) { "Expected Boolean for $key" }
                parsedUiBooleans[key] = value
                recognizedFieldCount++
            }
        }
        val parsedUiInts = LinkedHashMap<String, Int>(UI_INT_KEYS.size)
        for ((key, _) in UI_INT_KEYS) {
            if (root.has(key)) {
                val value = root.get(key)
                require(value is Int) { "Expected Int for $key" }
                val range = UI_INT_RANGES[key]
                if (range != null) {
                    require(value in range) { "Out of range value for $key" }
                }
                parsedUiInts[key] = value
                recognizedFieldCount++
            }
        }
        val parsedUiStrings = LinkedHashMap<String, String>(UI_STRING_KEYS.size)
        for ((key, _) in UI_STRING_KEYS) {
            if (root.has(key)) {
                val value = root.get(key)
                require(value is String) { "Expected String for $key" }
                val valid = when (key) {
                    UiPrefsKeys.PALETTE_STYLE -> runCatching { ThemePaletteStyle.valueOf(value) }.isSuccess
                    UiPrefsKeys.COLOR_SPEC -> runCatching { ThemeColorSpec.valueOf(value) }.isSuccess
                    else -> false
                }
                require(valid) { "Invalid value for $key" }
                parsedUiStrings[key] = value
                recognizedFieldCount++
            }
        }
        val parsedTombSections = if (root.has(UiPrefsKeys.TOMB_SECTIONS)) {
            recognizedFieldCount++
            val raw = root.get(UiPrefsKeys.TOMB_SECTIONS)
            require(raw is JSONArray) { "Expected string array for ${UiPrefsKeys.TOMB_SECTIONS}" }
            val sections = LinkedHashSet<String>()
            for (index in 0 until raw.length()) {
                val item = raw.get(index)
                require(item is String) { "Invalid tomb section at index $index" }
                if (item in TombSection.allIds) {
                    sections.add(item)
                }
            }
            sections
        } else {
            null
        }
        val resolvedOomProtect = if (root.has(PrefsKeys.OOM_PROTECT_SET)) {
            recognizedFieldCount++
            parseOomProtectSet(root.get(PrefsKeys.OOM_PROTECT_SET))
        } else {
            PrefsDefaults.stringSetDefault(PrefsKeys.OOM_PROTECT_SET)
        }

        val resolvedLogType = if (root.has(PrefsKeys.LOG_TYPE)) {
            recognizedFieldCount++
            val value = root.get(PrefsKeys.LOG_TYPE)
            require(value is String && value in setOf("xposed", "file")) { "Invalid logType" }
            value
        } else {
            PrefsDefaults.LOG_TYPE
        }

        val resolvedLogLevel = if (root.has(PrefsKeys.LOG_LEVEL)) {
            recognizedFieldCount++
            val value = root.get(PrefsKeys.LOG_LEVEL)
            require(value is String) { "Expected String for logLevel" }
            when (value.lowercase(Locale.ROOT)) {
                "debug", "d" -> "debug"
                "info", "i", "verbose", "v" -> "info"
                "warn", "w" -> "warn"
                "error", "e" -> "error"
                else -> throw IllegalArgumentException("Invalid logLevel")
            }
        } else {
            PrefsDefaults.LOG_LEVEL
        }

        val customTemplatesEncoded = if (root.has(CUSTOM_TEMPLATES_KEY)) {
            recognizedFieldCount++
            val value = root.get(CUSTOM_TEMPLATES_KEY)
            require(value is String) { "Expected String for $CUSTOM_TEMPLATES_KEY" }
            PolicyTemplateCodec.encode(PolicyTemplateCodec.decode(value))
        } else {
            null
        }

        require(recognizedFieldCount > 0) { "Empty backup" }

        val resolvedBooleans = LinkedHashMap<String, Boolean>(BOOLEAN_KEYS.size)
        for (key in BOOLEAN_KEYS) {
            resolvedBooleans[key] = parsedBooleans[key] ?: PrefsDefaults.booleanDefault(key)
        }
        val resolvedSets = LinkedHashMap<String, Set<String>>(STRING_SET_KEYS.size)
        for (key in STRING_SET_KEYS) {
            resolvedSets[key] = parsedSets[key] ?: PrefsDefaults.stringSetDefault(key)
        }

        val invalidTargets = PolicyRules.findInvalidTargets(resolvedSets)
        require(invalidTargets.isEmpty()) {
            "Conflicting policy target memberships: ${invalidTargets.keys.joinToString(",")}"
        }
        // 安全优先收敛：若旧版或手工备份中同一目标同时存在 whiteAppSet 与 oomProtectSet，
        // 保留免冻白名单并自动剔除冗余的冻结态 OOM 留存条目（与 PrefsSchema.sanitizeSnapshot 一致）。
        val whiteTargets = resolvedSets.getValue(PrefsKeys.WHITE_APP_SET)
        val sanitizedOomProtect = resolvedOomProtect.filterTo(LinkedHashSet()) { entry ->
            val target = OomRetentionPolicy.parseEntry(entry)?.first
            target != null && target !in whiteTargets
        }

        return ParsedBackup(
            booleans = resolvedBooleans,
            sets = resolvedSets,
            uiBooleans = parsedUiBooleans,
            uiInts = parsedUiInts,
            uiStrings = parsedUiStrings,
            uiTombSections = parsedTombSections,
            oomProtectSet = sanitizedOomProtect,
            logType = resolvedLogType,
            logLevel = resolvedLogLevel,
            customTemplatesEncoded = customTemplatesEncoded,
        )
    }

    /**
     * 完整校验后恢复配置；无版本备份兼容旧逗号分隔字符串格式。
     *
     * @return 是否已同步到远程配置并成功通知在线系统服务
     */
    fun importFromJson(context: Context, jsonText: String): Boolean {
        val parsed = parseBackupJson(jsonText)
        val sp = PrefReader.openUiPrefs(context)
        return PrefReader.editAllAndNotify(sp, clearFirst = false) {
            for ((key, value) in parsed.booleans) putBoolean(key, value)
            for ((key, value) in parsed.sets) putStringSet(key, value)
            for ((key, value) in parsed.uiBooleans) putBoolean(key, value)
            for ((key, value) in parsed.uiInts) putInt(key, value)
            for ((key, value) in parsed.uiStrings) putString(key, value)
            parsed.uiTombSections?.let { putStringSet(UiPrefsKeys.TOMB_SECTIONS, it) }
            putStringSet(PrefsKeys.OOM_PROTECT_SET, parsed.oomProtectSet)
            putString(PrefsKeys.LOG_TYPE, parsed.logType)
            putString(PrefsKeys.LOG_LEVEL, parsed.logLevel)
            if (parsed.customTemplatesEncoded != null) {
                putString(CUSTOM_TEMPLATES_KEY, parsed.customTemplatesEncoded)
            }
        }
    }

    private fun parsePolicySet(key: String, raw: Any, version: Int): Set<String> {
        val result = LinkedHashSet<String>()
        when (raw) {
            is JSONArray -> {
                for (index in 0 until raw.length()) {
                    val target = raw.get(index)
                    require(target is String && AppUidUtils.validPolicyTarget(target)) {
                        "Invalid policy target for $key at index $index"
                    }
                    result.add(target)
                }
            }
            is String -> {
                require(version == 0) { "Expected string array for $key" }
                var body = raw.trim()
                if (body.startsWith("[") || body.endsWith("]")) {
                    require(body.startsWith("[") && body.endsWith("]")) { "Invalid legacy set for $key" }
                    body = body.substring(1, body.length - 1).trim()
                }
                if (body.isNotEmpty()) {
                    for (item in body.split(',')) {
                        val target = item.trim()
                        require(AppUidUtils.validPolicyTarget(target)) { "Invalid policy target for $key" }
                        result.add(target)
                    }
                }
            }
            else -> throw IllegalArgumentException("Expected string array for $key")
        }
        return result
    }

    private fun parseOomProtectSet(raw: Any): Set<String> {
        require(raw is JSONArray) { "Expected string array for ${PrefsKeys.OOM_PROTECT_SET}" }
        val entries = ArrayList<String>(raw.length())
        for (index in 0 until raw.length()) {
            val item = raw.get(index)
            require(item is String && OomRetentionPolicy.isValidEntry(item)) {
                "Invalid OOM protect entry at index $index"
            }
            entries.add(item)
        }
        return OomRetentionPolicy.sanitizeEntries(entries)
    }

    /**
     * 恢复出厂默认配置：单事务重置全部 Hook 键为 [PrefsDefaults] 默认值并同步。
     *
     * @return 是否已同步到远程配置并成功通知在线系统服务
     */
    fun resetToDefaults(context: Context): Boolean {
        val sp = PrefReader.openUiPrefs(context)
        return PrefReader.editAllAndNotify(sp, clearFirst = false) {
            for (key in BOOLEAN_KEYS) {
                putBoolean(key, PrefsDefaults.booleanDefault(key))
            }
            for (key in STRING_SET_KEYS) {
                putStringSet(key, PrefsDefaults.stringSetDefault(key))
            }
            for ((key, default) in UI_BOOLEAN_KEYS) {
                putBoolean(key, default)
            }
            for ((key, default) in UI_INT_KEYS) {
                putInt(key, default)
            }
            for ((key, default) in UI_STRING_KEYS) {
                putString(key, default)
            }
            putStringSet(UiPrefsKeys.TOMB_SECTIONS, TombSection.allIds)
            putStringSet(PrefsKeys.OOM_PROTECT_SET, PrefsDefaults.stringSetDefault(PrefsKeys.OOM_PROTECT_SET))
            putString(PrefsKeys.LOG_TYPE, PrefsDefaults.LOG_TYPE)
            putString(PrefsKeys.LOG_LEVEL, PrefsDefaults.LOG_LEVEL)
        }
    }
}
