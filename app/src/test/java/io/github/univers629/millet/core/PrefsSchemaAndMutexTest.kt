package io.github.univers629.millet.core

import io.github.univers629.millet.system.SystemState
import io.github.univers629.millet.ui.data.InMemorySharedPreferences
import io.github.univers629.millet.ui.data.PolicyRepository
import io.github.univers629.millet.ui.data.PolicyWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrefsSchemaAndMutexTest {

    @Test
    fun `sanitizeFlags produces valid idempotent flag sets for all 128 bitmasks`() {
        for (mask in 0 until (1 shl PolicyFlag.entries.size)) {
            val raw = PolicyFlag.fromMask(mask)
            val sanitized = PolicyRules.sanitizeFlags(raw)
            assertTrue("mask=$mask -> $sanitized", PolicyRules.isValid(sanitized))
            assertEquals("idempotence mask=$mask", sanitized, PolicyRules.sanitizeFlags(sanitized))
        }
    }

    @Test
    fun `sanitizeFlags enforces safety-first priority`() {
        // WHITE beats everything else
        assertEquals(
            setOf(PolicyFlag.WHITE),
            PolicyRules.sanitizeFlags(
                setOf(PolicyFlag.WHITE, PolicyFlag.FORCE_FREEZE, PolicyFlag.BLOCK_THAW),
            ),
        )
        // NOT_FREEZE_FGS beats FORCE_FREEZE, which strips orphan FORCE_DEPENDENTs
        assertEquals(
            setOf(PolicyFlag.NOT_FREEZE_FGS),
            PolicyRules.sanitizeFlags(
                setOf(PolicyFlag.NOT_FREEZE_FGS, PolicyFlag.FORCE_FREEZE, PolicyFlag.BLOCK_THAW, PolicyFlag.FORBID_SYNC),
            ),
        )
        // MESSAGE beats IGNORE_NETWORK_WAKE while keeping FORCE_FREEZE
        assertEquals(
            setOf(PolicyFlag.MESSAGE, PolicyFlag.FORCE_FREEZE, PolicyFlag.BLOCK_THAW),
            PolicyRules.sanitizeFlags(
                setOf(PolicyFlag.MESSAGE, PolicyFlag.FORCE_FREEZE, PolicyFlag.BLOCK_THAW, PolicyFlag.IGNORE_NETWORK_WAKE),
            ),
        )
        // Orphan FORCE_DEPENDENT without FORCE_FREEZE is stripped
        assertEquals(
            emptySet<PolicyFlag>(),
            PolicyRules.sanitizeFlags(setOf(PolicyFlag.BLOCK_THAW, PolicyFlag.FORBID_SYNC)),
        )
    }

    @Test
    fun `PrefsSchema sanitizeSnapshot cleans dirty sets and invalid log values`() {
        val dirty = PrefsSnapshot(
            whiteAppSet = setOf("com.example.a", "bad target"),
            forceFreezeSet = setOf("com.example.a", "com.example.b"),
            blockThawSet = setOf("com.example.c"),
            messageAppSet = setOf("com.example.b"),
            ignoreNetworkWakeSet = setOf("com.example.b"),
            oomProtectSet = setOf("com.example.a=300", "com.example.b=500"),
            logType = "INVALID_TYPE",
            logLevel = "V",
        )
        val result = PrefsSchema.sanitizeSnapshot(dirty)
        assertTrue(result.modified)
        val clean = result.snapshot
        assertEquals(setOf("com.example.a"), clean.whiteAppSet)
        assertEquals(setOf("com.example.b"), clean.forceFreezeSet)
        assertTrue(clean.blockThawSet.isEmpty())
        assertEquals(setOf("com.example.b"), clean.messageAppSet)
        assertTrue(clean.ignoreNetworkWakeSet.isEmpty())
        assertEquals(setOf("com.example.b=500"), clean.oomProtectSet)
        assertEquals(PrefsDefaults.LOG_TYPE, clean.logType)
        assertEquals("info", clean.logLevel)
        assertFalse(PrefsSchema.sanitizeSnapshot(clean).modified)
    }

    @Test
    fun `PrefReader ensureUiPrefsSchema migrates dirty local prefs once`() {
        val sp = InMemorySharedPreferences()
        sp.edit()
            .putStringSet(PrefsKeys.WHITE_APP_SET, setOf("com.example.app"))
            .putStringSet(PrefsKeys.FORCE_FREEZE_SET, setOf("com.example.app"))
            .putString(PrefsKeys.LOG_LEVEL, "W")
            .apply()

        PrefReader.ensureUiPrefsSchema(sp)
        assertEquals(PrefsSchema.CURRENT_VERSION, sp.getInt(PrefsSchema.KEY_SCHEMA_VERSION, 0))
        val snap = PrefReader.readUiSnapshot(sp)
        assertEquals(setOf("com.example.app"), snap.whiteAppSet)
        assertTrue(snap.forceFreezeSet.isEmpty())
        assertEquals("warn", snap.logLevel)
        assertTrue(snap.blockCloudDozeWhitelist)
        assertTrue(snap.blockCloudFrozenWhitelist)
    }

    @Test
    fun `ensureUiPrefsSchema migrates retired presets into custom templates once`() {
        val sp = InMemorySharedPreferences()
        sp.edit()
            .putStringSet(PrefsKeys.FORCE_FREEZE_SET, setOf("com.example.battery"))
            .putStringSet(PrefsKeys.BLOCK_THAW_SET, setOf("com.example.battery"))
            .putStringSet(PrefsKeys.FORBID_SYNC_BINDER_SET, setOf("com.example.battery"))
            .apply()

        PrefReader.ensureUiPrefsSchema(sp)

        val once = sp.getString(RetiredTemplateMigration.KEY_CUSTOM_TEMPLATES, null)
        val templates = PolicyTemplateCodec.decode(once)
        assertEquals(1, templates.size)
        assertEquals("省电优先", templates.single().name)
        assertTrue(sp.getBoolean(RetiredTemplateMigration.KEY_MIGRATED, false))

        PrefReader.ensureUiPrefsSchema(sp)
        assertEquals(once, sp.getString(RetiredTemplateMigration.KEY_CUSTOM_TEMPLATES, null))
    }

    @Test
    fun `PrefReader ensureUiPrefsSchema upgrades v1 cloud switches to blocked once without overriding v2 manual choices`() {
        val v1Prefs = InMemorySharedPreferences()
        v1Prefs.edit()
            .putInt(PrefsSchema.KEY_SCHEMA_VERSION, 1)
            .putBoolean(PrefsKeys.BLOCK_CLOUD_DOZE_WHITELIST, false)
            .putBoolean(PrefsKeys.BLOCK_CLOUD_FROZEN_WHITELIST, false)
            .apply()

        PrefReader.ensureUiPrefsSchema(v1Prefs)
        assertEquals(PrefsSchema.CURRENT_VERSION, v1Prefs.getInt(PrefsSchema.KEY_SCHEMA_VERSION, 0))
        val migrated = PrefReader.readUiSnapshot(v1Prefs)
        assertTrue(migrated.blockCloudDozeWhitelist)
        assertTrue(migrated.blockCloudFrozenWhitelist)

        // 升级到 v2 后若用户再次手动开启官方云名单，下次进程冷启动不再覆盖用户的显式选择
        val v2ManualPrefs = InMemorySharedPreferences()
        v2ManualPrefs.edit()
            .putInt(PrefsSchema.KEY_SCHEMA_VERSION, PrefsSchema.VERSION_CLOUD_WHITELIST_DEFAULT_OFF)
            .putBoolean(PrefsKeys.BLOCK_CLOUD_DOZE_WHITELIST, false)
            .putBoolean(PrefsKeys.BLOCK_CLOUD_FROZEN_WHITELIST, false)
            .apply()

        PrefReader.ensureUiPrefsSchema(v2ManualPrefs)
        val preserved = PrefReader.readUiSnapshot(v2ManualPrefs)
        assertFalse(preserved.blockCloudDozeWhitelist)
        assertFalse(preserved.blockCloudFrozenWhitelist)
    }

    @Test
    fun `PolicyRepository toggleAppPolicy delegates mutex rules cleanly`() {
        val sp = InMemorySharedPreferences()
        val writer = object : PolicyWriter {
            override fun putBoolean(key: String, value: Boolean) = Unit
            override fun putDetailedLogging(enabled: Boolean) = Unit
            override fun putStringSets(updates: Map<String, Set<String>>, notifyKey: String) {
                val ed = sp.edit()
                for ((k, v) in updates) ed.putStringSet(k, LinkedHashSet(v))
                ed.apply()
            }
            override fun saveCustomTemplate(id: String?, name: String, flags: Set<PolicyFlag>): PolicyTemplate? = null
            override fun deleteCustomTemplate(id: String) = Unit
        }
        val repo = PolicyRepository(sp, writer)
        repo.toggleAppPolicy("com.example.chat", 10100, PolicyFlag.FORCE_FREEZE, true)
        repo.toggleAppPolicy("com.example.chat", 10100, PolicyFlag.BLOCK_THAW, true)
        repo.toggleAppPolicy("com.example.chat", 10100, PolicyFlag.NOT_FREEZE_FGS, true)

        val snap = repo.prefsFlow.value
        assertTrue("com.example.chat" in snap.notFreezeWhenHasFgsSet)
        assertFalse("com.example.chat" in snap.forceFreezeSet)
        assertFalse("com.example.chat" in snap.blockThawSet)
    }

    @Test
    fun `SystemState applyReversibleListProjection adds removes and restores alarm allowlist`() {
        val alarmList = mutableListOf("com.android.deskclock", "com.tencent.mm")

        SystemState.applyReversibleListProjection(
            alarmList,
            additions = setOf("com.example.todo"),
            removals = setOf("com.tencent.mm"),
        )
        assertTrue("com.android.deskclock" in alarmList)
        assertTrue("com.example.todo" in alarmList)
        assertFalse("com.tencent.mm" in alarmList)

        SystemState.applyReversibleListProjection(
            alarmList,
            additions = emptySet(),
            removals = emptySet(),
        )
        assertEquals(listOf("com.android.deskclock", "com.tencent.mm"), alarmList)
    }
}
