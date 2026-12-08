package io.github.univers629.millet.ui.data

import android.content.SharedPreferences
import io.github.univers629.millet.core.AppUidUtils
import io.github.univers629.millet.core.OomProtectLevel
import io.github.univers629.millet.core.OomRetentionPolicy
import io.github.univers629.millet.core.PolicyFlag
import io.github.univers629.millet.core.PolicyRules
import io.github.univers629.millet.core.PolicyTemplate
import io.github.univers629.millet.core.PrefReader
import io.github.univers629.millet.core.PrefsDefaults
import io.github.univers629.millet.core.PrefsKeys
import io.github.univers629.millet.core.PrefsSnapshot
import io.github.univers629.millet.ui.util.PolicyTemplateStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * UI 侧配置写入适配器：生产环境委托给 [PrefReader] 与 [PolicyTemplateStore] 同步远程配置并热重载，
 * 单测环境可替换为纯内存实现。
 */
interface PolicyWriter {
    fun putBoolean(key: String, value: Boolean)
    fun putDetailedLogging(enabled: Boolean)
    fun putStringSets(updates: Map<String, Set<String>>, notifyKey: String)
    fun saveCustomTemplate(id: String?, name: String, flags: Set<PolicyFlag>): PolicyTemplate?
    fun saveCustomTemplate(
        id: String?,
        name: String,
        flags: Set<PolicyFlag>,
        oomLevel: OomProtectLevel?,
    ): PolicyTemplate? = saveCustomTemplate(id, name, flags)
    fun deleteCustomTemplate(id: String)
}

class PrefReaderPolicyWriter(private val prefs: SharedPreferences) : PolicyWriter {
    override fun putBoolean(key: String, value: Boolean) {
        PrefReader.putBooleanAndNotify(prefs, key, value)
    }

    override fun putDetailedLogging(enabled: Boolean) {
        PrefReader.editAllAndNotify(prefs) {
            putBoolean(PrefsKeys.IS_LOG, enabled)
            putBoolean(PrefsKeys.LOG_TO_LOCAL, enabled)
            putBoolean(PrefsKeys.BATTERY_CHANGE_OBSERVE, enabled)
            putBoolean(PrefsKeys.DOZE_LOG, enabled)
            putString(PrefsKeys.LOG_LEVEL, PrefsDefaults.LOG_LEVEL)
            putString(PrefsKeys.LOG_TYPE, PrefsDefaults.LOG_TYPE)
        }
    }

    override fun putStringSets(updates: Map<String, Set<String>>, notifyKey: String) {
        PrefReader.putStringSetsAndNotify(prefs, updates, notifyKey)
    }

    override fun saveCustomTemplate(id: String?, name: String, flags: Set<PolicyFlag>): PolicyTemplate? =
        PolicyTemplateStore.saveCustom(prefs, id, name, flags)

    override fun saveCustomTemplate(
        id: String?,
        name: String,
        flags: Set<PolicyFlag>,
        oomLevel: OomProtectLevel?,
    ): PolicyTemplate? = PolicyTemplateStore.saveCustom(prefs, id, name, flags, oomLevel)

    override fun deleteCustomTemplate(id: String) {
        PolicyTemplateStore.deleteCustom(prefs, id)
    }
}

/**
 * UI 层配置的唯一响应式真值源（Single Source of Truth）。
 *
 * 所有写入均在事务内同步刷新 [prefsFlow] 与 [templatesFlow]，确保 Compose 开关零帧回弹；
 * 同时保留强引用监听兜底外部写入（备份导入、恢复默认、模板批量套用等），彻底取代 `configVersion++`。
 */
class PolicyRepository(
    private val prefs: SharedPreferences,
    private val writer: PolicyWriter = PrefReaderPolicyWriter(prefs),
    bindGlobalPrefReaderHook: Boolean = false,
) {

    private val _prefsFlow = MutableStateFlow(PrefReader.readUiSnapshot(prefs))
    val prefsFlow: StateFlow<PrefsSnapshot> = _prefsFlow.asStateFlow()

    private val _templatesFlow = MutableStateFlow(PolicyTemplateStore.loadAll(prefs))
    val templatesFlow: StateFlow<List<PolicyTemplate>> = _templatesFlow.asStateFlow()

    // SharedPreferences 内部以 WeakHashMap 持有监听器，必须保留强引用避免被 GC 回收。
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when {
            key == null -> refreshAllFromPrefs()
            key == PolicyTemplateStore.KEY_CUSTOM_TEMPLATES ->
                _templatesFlow.value = PolicyTemplateStore.loadAll(prefs)
            key in PrefsKeys.ALL_KEYS ->
                _prefsFlow.value = PrefReader.readUiSnapshot(prefs)
        }
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(prefsListener)
        if (bindGlobalPrefReaderHook) {
            PrefReader.onUiPrefsMutated = { mutatedPrefs ->
                if (mutatedPrefs === prefs) {
                    refreshAllFromPrefs()
                }
            }
        }
    }

    fun setBoolean(key: String, value: Boolean) {
        writer.putBoolean(key, value)
        _prefsFlow.value = PrefReader.readUiSnapshot(prefs)
    }

    fun setDetailedLogging(enabled: Boolean) {
        writer.putDetailedLogging(enabled)
        _prefsFlow.value = PrefReader.readUiSnapshot(prefs)
    }

    /**
     * fork 日志等级：off/error/warn/info/debug。
     * [syncIsLog] 为 true 时（下拉选择）同步写入 IS_LOG：选「关闭」关掉 hook 侧门控，避免与等级不一致。
     */
    fun setLogLevel(level: String, syncIsLog: Boolean) {
        if (syncIsLog) {
            val enabled = level.lowercase() !in setOf("off", "o")
            PrefReader.editAllAndNotify(prefs) {
                putString(PrefsKeys.LOG_LEVEL, level)
                putBoolean(PrefsKeys.IS_LOG, enabled)
            }
        } else {
            PrefReader.putStringAndNotify(prefs, PrefsKeys.LOG_LEVEL, level)
        }
        _prefsFlow.value = PrefReader.readUiSnapshot(prefs)
    }

    fun updateAppMemberships(
        packageName: String,
        uid: Int,
        vararg changes: Pair<String, Boolean>,
    ) {
        if (changes.isEmpty()) return
        val policyTarget = AppUidUtils.encodeQueryTarget(packageName, uid)
        val updates = LinkedHashMap<String, Set<String>>(changes.size)
        for ((key, add) in changes) {
            val currentSet = PrefReader.readUiStringSet(prefs, key)
            if (add) currentSet.add(policyTarget) else currentSet.remove(policyTarget)
            updates[key] = currentSet
        }
        writer.putStringSets(updates, changes.first().first)
        _prefsFlow.value = PrefReader.readUiSnapshot(prefs)
    }

    /**
     * 通过 [PolicyRules.toggle] 统一计算互斥/依附关系，仅把发生变化的集合一次性落盘并热重载。
     */
    fun toggleAppPolicy(
        packageName: String,
        uid: Int,
        flag: PolicyFlag,
        enabled: Boolean,
    ) {
        val policyTarget = AppUidUtils.encodeQueryTarget(packageName, uid)
        val snapshot = _prefsFlow.value
        val currentByFlag = mapOf(
            PolicyFlag.WHITE to snapshot.whiteAppSet,
            PolicyFlag.MESSAGE to snapshot.messageAppSet,
            PolicyFlag.NOT_FREEZE_FGS to snapshot.notFreezeWhenHasFgsSet,
            PolicyFlag.FORCE_FREEZE to snapshot.forceFreezeSet,
            PolicyFlag.BLOCK_THAW to snapshot.blockThawSet,
            PolicyFlag.FORBID_SYNC to snapshot.forbidSyncBinderSet,
            PolicyFlag.IGNORE_NETWORK_WAKE to snapshot.ignoreNetworkWakeSet,
            PolicyFlag.DOWNLOAD_PROTECT to snapshot.downloadProtectSet,
        )
        val currentFlags = java.util.EnumSet.noneOf(PolicyFlag::class.java)
        for (entry in PolicyFlag.entries) {
            if (policyTarget in currentByFlag[entry].orEmpty()) {
                currentFlags.add(entry)
            }
        }
        val nextFlags = PolicyRules.toggle(currentFlags, flag, enabled)
        val updates = LinkedHashMap<String, Set<String>>()
        val orderedFlags = buildList {
            add(flag)
            for (item in PolicyFlag.entries) {
                if (item != flag) add(item)
            }
        }
        for (item in orderedFlags) {
            val wasIn = item in currentFlags
            val shouldBeIn = item in nextFlags
            if (wasIn != shouldBeIn) {
                val setCopy = PrefReader.readUiStringSet(prefs, item.key)
                if (shouldBeIn) setCopy.add(policyTarget) else setCopy.remove(policyTarget)
                updates[item.key] = setCopy
            }
        }
        // 开启免冻白名单时同步清除同一目标的冻结态 OOM 留存，保持与 PolicyRules.isValid 一致。
        if (PolicyFlag.WHITE in nextFlags) {
            val currentOom = PrefReader.readUiStringSet(prefs, PrefsKeys.OOM_PROTECT_SET)
            val clearedOom = OomRetentionPolicy.updateEntry(currentOom, packageName, uid, OomProtectLevel.OFF)
            if (clearedOom != currentOom) {
                updates[PrefsKeys.OOM_PROTECT_SET] = clearedOom
            }
        }
        if (updates.isEmpty()) return
        writer.putStringSets(updates, flag.key)
        _prefsFlow.value = PrefReader.readUiSnapshot(prefs)
    }

    /**
     * 设置单应用实例的冻结态后台 OOM 留存档位（关闭 / 适中 500 / 强留存 200）。
     */
    fun setOomProtectLevel(
        packageName: String,
        uid: Int,
        level: OomProtectLevel,
    ) {
        val target = AppUidUtils.encodeQueryTarget(packageName, uid)
        if (level != OomProtectLevel.OFF && target in _prefsFlow.value.whiteAppSet) {
            return
        }
        val current = PrefReader.readUiStringSet(prefs, PrefsKeys.OOM_PROTECT_SET)
        val updated = OomRetentionPolicy.updateEntry(current, packageName, uid, level)
        if (updated == current) return
        writer.putStringSets(mapOf(PrefsKeys.OOM_PROTECT_SET to updated), PrefsKeys.OOM_PROTECT_SET)
        _prefsFlow.value = PrefReader.readUiSnapshot(prefs)
    }

    /**
     * 设置单应用实例是否启用「按需下载网速防误冻」。
     */
    fun setDownloadProtect(
        packageName: String,
        uid: Int,
        enabled: Boolean,
    ) {
        val target = AppUidUtils.encodeQueryTarget(packageName, uid)
        if (!AppUidUtils.validPolicyTarget(target)) return
        val current = PrefReader.readUiStringSet(prefs, PrefsKeys.DOWNLOAD_PROTECT_SET)
        val updated = LinkedHashSet(current)
        val changed = if (enabled) updated.add(target) else updated.remove(target)
        if (!changed) return
        writer.putStringSets(mapOf(PrefsKeys.DOWNLOAD_PROTECT_SET to updated), PrefsKeys.DOWNLOAD_PROTECT_SET)
        _prefsFlow.value = PrefReader.readUiSnapshot(prefs)
    }

    fun saveCustomTemplate(
        id: String?,
        name: String,
        flags: Set<PolicyFlag>,
        oomLevel: OomProtectLevel? = null,
    ): PolicyTemplate? {
        val saved = writer.saveCustomTemplate(id, name, flags, oomLevel)
        if (saved != null) {
            _templatesFlow.value = PolicyTemplateStore.loadAll(prefs)
        }
        return saved
    }

    fun deleteCustomTemplate(id: String) {
        writer.deleteCustomTemplate(id)
        _templatesFlow.value = PolicyTemplateStore.loadAll(prefs)
    }

    fun refreshAllFromPrefs() {
        _prefsFlow.value = PrefReader.readUiSnapshot(prefs)
        _templatesFlow.value = PolicyTemplateStore.loadAll(prefs)
    }
}
