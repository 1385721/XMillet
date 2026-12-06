package io.github.univers629.millet.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PolicyTemplatesTest {

    @Test
    fun `built-in presets are valid and distinct`() {
        val presets = PolicyTemplatePresets.ALL
        assertTrue(presets.isNotEmpty())
        assertEquals(presets.size, presets.map { it.id }.toSet().size)
        assertEquals(presets.size, presets.map { it.name }.toSet().size)
        assertEquals(presets.size, presets.map { it.flags }.toSet().size)
        for (preset in presets) {
            assertTrue("preset ${preset.id} should be marked builtIn", preset.builtIn)
            assertTrue("preset ${preset.id} should have non-empty flags", preset.flags.isNotEmpty())
            assertTrue("preset ${preset.id} should be valid", PolicyRules.isValid(preset.flags))
            assertNotNull(PolicyTemplatePresets.find(preset.id))
        }
    }

    @Test
    fun `toggle WHITE clears all conflicting flags`() {
        val initial = setOf(
            PolicyFlag.FORCE_FREEZE,
            PolicyFlag.BLOCK_THAW,
            PolicyFlag.FORBID_SYNC,
            PolicyFlag.IGNORE_NETWORK_WAKE,
        )
        assertEquals(setOf(PolicyFlag.WHITE), PolicyRules.toggle(initial, PolicyFlag.WHITE, true))
        assertEquals(emptySet<PolicyFlag>(), PolicyRules.toggle(setOf(PolicyFlag.WHITE), PolicyFlag.WHITE, false))
    }

    @Test
    fun `toggle MESSAGE clears WHITE and IGNORE_NETWORK_WAKE`() {
        assertEquals(
            setOf(PolicyFlag.MESSAGE),
            PolicyRules.toggle(setOf(PolicyFlag.WHITE), PolicyFlag.MESSAGE, true),
        )
        val offline = setOf(
            PolicyFlag.FORCE_FREEZE,
            PolicyFlag.BLOCK_THAW,
            PolicyFlag.IGNORE_NETWORK_WAKE,
        )
        assertEquals(
            setOf(PolicyFlag.FORCE_FREEZE, PolicyFlag.BLOCK_THAW, PolicyFlag.MESSAGE),
            PolicyRules.toggle(offline, PolicyFlag.MESSAGE, true),
        )
    }

    @Test
    fun `toggle FORCE_FREEZE and its dependent flags enforce dependency and cascade off`() {
        // 未开强制冻结时，依附项不可单独开启
        assertEquals(emptySet<PolicyFlag>(), PolicyRules.toggle(emptySet(), PolicyFlag.BLOCK_THAW, true))
        assertEquals(emptySet<PolicyFlag>(), PolicyRules.toggle(emptySet(), PolicyFlag.FORBID_SYNC, true))
        assertEquals(emptySet<PolicyFlag>(), PolicyRules.toggle(emptySet(), PolicyFlag.IGNORE_NETWORK_WAKE, true))

        // 开强制冻结会关闭白名单与前台服务不冻结
        assertEquals(
            setOf(PolicyFlag.FORCE_FREEZE),
            PolicyRules.toggle(setOf(PolicyFlag.WHITE), PolicyFlag.FORCE_FREEZE, true),
        )
        assertEquals(
            setOf(PolicyFlag.FORCE_FREEZE),
            PolicyRules.toggle(setOf(PolicyFlag.NOT_FREEZE_FGS), PolicyFlag.FORCE_FREEZE, true),
        )

        // 开强制冻结后可开启依附项；忽略网络唤醒会关闭消息应用
        var state = setOf(PolicyFlag.FORCE_FREEZE, PolicyFlag.MESSAGE)
        state = PolicyRules.toggle(state, PolicyFlag.BLOCK_THAW, true)
        state = PolicyRules.toggle(state, PolicyFlag.FORBID_SYNC, true)
        state = PolicyRules.toggle(state, PolicyFlag.IGNORE_NETWORK_WAKE, true)
        assertEquals(
            setOf(
                PolicyFlag.FORCE_FREEZE,
                PolicyFlag.BLOCK_THAW,
                PolicyFlag.FORBID_SYNC,
                PolicyFlag.IGNORE_NETWORK_WAKE,
            ),
            state,
        )

        // 关闭强制冻结时连带清空三个依附项
        assertEquals(emptySet<PolicyFlag>(), PolicyRules.toggle(state, PolicyFlag.FORCE_FREEZE, false))
    }

    @Test
    fun `toggle NOT_FREEZE_FGS clears WHITE and FORCE_FREEZE cascade`() {
        assertEquals(
            setOf(PolicyFlag.NOT_FREEZE_FGS),
            PolicyRules.toggle(setOf(PolicyFlag.WHITE), PolicyFlag.NOT_FREEZE_FGS, true),
        )
        val offline = setOf(
            PolicyFlag.FORCE_FREEZE,
            PolicyFlag.BLOCK_THAW,
            PolicyFlag.FORBID_SYNC,
            PolicyFlag.IGNORE_NETWORK_WAKE,
        )
        assertEquals(
            setOf(PolicyFlag.NOT_FREEZE_FGS),
            PolicyRules.toggle(offline, PolicyFlag.NOT_FREEZE_FGS, true),
        )
    }

    @Test
    fun `isValid rejects illegal combinations and every toggle result stays valid`() {
        assertFalse(PolicyRules.isValid(setOf(PolicyFlag.WHITE, PolicyFlag.MESSAGE)))
        assertFalse(PolicyRules.isValid(setOf(PolicyFlag.BLOCK_THAW)))
        assertFalse(PolicyRules.isValid(setOf(PolicyFlag.FORBID_SYNC)))
        assertFalse(PolicyRules.isValid(setOf(PolicyFlag.IGNORE_NETWORK_WAKE)))
        assertFalse(PolicyRules.isValid(setOf(PolicyFlag.FORCE_FREEZE, PolicyFlag.NOT_FREEZE_FGS)))
        assertFalse(PolicyRules.isValid(setOf(PolicyFlag.FORCE_FREEZE, PolicyFlag.MESSAGE, PolicyFlag.IGNORE_NETWORK_WAKE)))

        val maxMask = 1 shl PolicyFlag.entries.size
        for (mask in 0 until maxMask) {
            val state = PolicyFlag.fromMask(mask)
            if (!PolicyRules.isValid(state)) continue
            for (flag in PolicyFlag.entries) {
                assertTrue(PolicyRules.isValid(PolicyRules.toggle(state, flag, true)))
                assertTrue(PolicyRules.isValid(PolicyRules.toggle(state, flag, false)))
            }
        }
    }

    @Test
    fun `codec round-trips custom templates and skips built-in or malformed entries`() {
        val custom1 = PolicyTemplateCodec.custom(
            id = "custom_1",
            name = "夜间;强冻",
            flags = setOf(PolicyFlag.FORCE_FREEZE, PolicyFlag.BLOCK_THAW),
            oomLevel = OomProtectLevel.MODERATE,
        )
        val custom2 = PolicyTemplateCodec.custom(
            id = "custom_2",
            name = "音乐与下载",
            flags = setOf(PolicyFlag.MESSAGE, PolicyFlag.NOT_FREEZE_FGS, PolicyFlag.DOWNLOAD_PROTECT),
        )
        val encoded = PolicyTemplateCodec.encode(PolicyTemplatePresets.ALL + listOf(custom1, custom2))
        assertTrue(encoded.startsWith("v2"))
        val decoded = PolicyTemplateCodec.decode(encoded)
        assertEquals(listOf(custom1, custom2), decoded)

        // v1 旧版自定义模板可无损解码（OOM 默认为 null 不改动），坏头/非法组合/非法 OOM/重复 ID 丢弃
        val invalidMask = PolicyFlag.toMask(setOf(PolicyFlag.WHITE, PolicyFlag.FORCE_FREEZE))
        val validMask = PolicyFlag.toMask(setOf(PolicyFlag.MESSAGE))
        val encodedName = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString("测试".toByteArray(Charsets.UTF_8))
        val encodedDup = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString("重复".toByteArray(Charsets.UTF_8))
        val dirtyV1 = buildString {
            appendLine("v1")
            appendLine("builtin_fake;$validMask;$encodedName")
            appendLine("custom_bad_combo;$invalidMask;$encodedName")
            appendLine("custom_empty_name;$validMask;")
            appendLine("custom_ok;$validMask;$encodedName")
            appendLine("custom_ok;$validMask;$encodedDup")
            appendLine("malformed_line")
        }
        val cleanedV1 = PolicyTemplateCodec.decode(dirtyV1)
        assertEquals(1, cleanedV1.size)
        assertEquals("custom_ok", cleanedV1.first().id)
        assertEquals("测试", cleanedV1.first().name)
        assertEquals(setOf(PolicyFlag.MESSAGE), cleanedV1.first().flags)
        assertEquals(null, cleanedV1.first().oomLevel)

        // v2 非法 OOM 码与白名单配 OOM 500 都会被拒绝
        val whiteMask = PolicyFlag.toMask(setOf(PolicyFlag.WHITE))
        val dirtyV2 = buildString {
            appendLine("v2")
            appendLine("custom_bad_oom;$validMask;$encodedName;999")
            appendLine("custom_white_oom;$whiteMask;$encodedName;500")
            appendLine("custom_ok_v2;$validMask;$encodedName;200")
        }
        val cleanedV2 = PolicyTemplateCodec.decode(dirtyV2)
        assertEquals(1, cleanedV2.size)
        assertEquals("custom_ok_v2", cleanedV2.first().id)
        assertEquals(OomProtectLevel.STRONG, cleanedV2.first().oomLevel)

        assertTrue(PolicyTemplateCodec.decode("v99\ncustom_ok;$validMask;$encodedName").isEmpty())
        assertTrue(PolicyTemplateCodec.decode(null).isEmpty())
    }

    @Test
    fun `download protect mutex rules and new presets work properly`() {
        assertEquals(7, PolicyTemplatePresets.ALL.size)
        val forceMessage = requireNotNull(PolicyTemplatePresets.find("builtin_force_message"))
        assertEquals(
            setOf(
                PolicyFlag.FORCE_FREEZE,
                PolicyFlag.BLOCK_THAW,
                PolicyFlag.FORBID_SYNC,
                PolicyFlag.MESSAGE,
            ),
            forceMessage.flags,
        )
        assertNotNull(PolicyTemplatePresets.find("builtin_download"))
        assertEquals(
            setOf(PolicyFlag.DOWNLOAD_PROTECT),
            PolicyRules.toggle(
                setOf(PolicyFlag.FORCE_FREEZE, PolicyFlag.BLOCK_THAW),
                PolicyFlag.DOWNLOAD_PROTECT,
                true,
            ),
        )
        assertEquals(
            setOf(PolicyFlag.FORCE_FREEZE),
            PolicyRules.toggle(setOf(PolicyFlag.DOWNLOAD_PROTECT), PolicyFlag.FORCE_FREEZE, true),
        )
        assertFalse(PolicyRules.isValid(setOf(PolicyFlag.FORCE_FREEZE, PolicyFlag.DOWNLOAD_PROTECT)))
        assertFalse(PolicyRules.isValid(setOf(PolicyFlag.WHITE), OomProtectLevel.STRONG))
        assertTrue(PolicyRules.isValid(setOf(PolicyFlag.WHITE), OomProtectLevel.OFF))
        assertTrue(RecommendedMessageApps.matches("com.tencent.mm"))
        assertTrue(RecommendedMessageApps.matches("org.telegram.messenger"))
        assertFalse(RecommendedMessageApps.matches("com.example.game"))
    }

    @Test
    fun `template matches requires exact flag equality`() {
        val battery = requireNotNull(PolicyTemplatePresets.find("builtin_battery"))
        assertTrue(battery.matches(setOf(PolicyFlag.FORCE_FREEZE, PolicyFlag.BLOCK_THAW, PolicyFlag.FORBID_SYNC)))
        assertFalse(battery.matches(setOf(PolicyFlag.FORCE_FREEZE)))
        assertFalse(
            battery.matches(
                setOf(
                    PolicyFlag.FORCE_FREEZE,
                    PolicyFlag.BLOCK_THAW,
                    PolicyFlag.FORBID_SYNC,
                    PolicyFlag.IGNORE_NETWORK_WAKE,
                )
            )
        )
    }
}
