package io.github.univers629.millet.ui

import io.github.univers629.millet.core.UiPrefsKeys
import io.github.univers629.millet.ui.data.InMemorySharedPreferences
import io.github.univers629.millet.ui.navigation.BackAnimationMode
import io.github.univers629.millet.ui.navigation.BackExitDirection
import io.github.univers629.millet.ui.theme.AppearanceUpgradeRules
import io.github.univers629.millet.ui.theme.BlurMode
import io.github.univers629.millet.ui.theme.PopupMaterial
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier

/**
 * 外观配置在版本演进中的安全性：备份覆盖与枚举存档契约。
 *
 * 这两点对应两类「升级后才被发现」的丢设置问题：
 * 1. 新增 [UiPrefsKeys] 键却忘记登记进备份，用户换机恢复后少了那一项；
 * 2. 外观档位枚举重排或插入新值，老用户存的 preferenceIndex 指向了别的档位。
 */
class AppearancePrefsSafetyTest {

    @Test
    fun everyUiPrefsKeyIsIncludedInBackup() {
        val declared = UiPrefsKeys::class.java.declaredFields
            .filter { Modifier.isStatic(it.modifiers) && it.type == String::class.java }
            .onEach { it.isAccessible = true }
            .map { it.get(null) as String }
            .toSet()
        assertTrue("UiPrefsKeys 应当声明至少一个键", declared.isNotEmpty())

        val missing = declared - BackupRestoreHelper.backupUiKeys()
        assertEquals(
            "以下界面键没有进入备份，换机恢复后会丢设置：$missing",
            emptySet<String>(),
            missing,
        )
    }

    @Test
    fun appearanceEnumIndexesAreUniqueAndContiguous() {
        assertIndexContract("BlurMode", BlurMode.entries.map { it.preferenceIndex })
        assertIndexContract("PopupMaterial", PopupMaterial.entries.map { it.preferenceIndex })
        assertIndexContract("BackAnimationMode", BackAnimationMode.entries.map { it.preferenceIndex })
        assertIndexContract("BackExitDirection", BackExitDirection.entries.map { it.preferenceIndex })
    }

    @Test
    fun appearanceEnumRoundTripsThroughStoredIndex() {
        for (mode in BlurMode.entries) {
            assertEquals(mode, BlurMode.fromPreferenceIndex(mode.preferenceIndex))
        }
        for (material in PopupMaterial.entries) {
            assertEquals(material, PopupMaterial.fromPreferenceIndex(material.preferenceIndex))
        }
        for (mode in BackAnimationMode.entries) {
            assertEquals(mode, BackAnimationMode.fromPreferenceIndex(mode.preferenceIndex))
        }
        for (direction in BackExitDirection.entries) {
            assertEquals(direction, BackExitDirection.fromPreferenceIndex(direction.preferenceIndex))
        }
    }

    @Test
    fun everyTrackedTombSectionKeyIsIncludedInBackup() {
        // ui_tomb_sections 单独走 TombSection 白名单校验，不在上面三个映射里，容易被漏掉。
        assertTrue(
            "ui_tomb_sections 必须在备份覆盖范围内",
            UiPrefsKeys.TOMB_SECTIONS in BackupRestoreHelper.backupUiKeys(),
        )
    }

    @Test
    fun legacyFloatingBarBooleansMapToStyle() {
        // 1.5.1 只有「悬浮底栏开/关」与「模糊开/关」两个布尔，升级后要还原成三档样式。
        assertEquals(0, AppearanceUpgradeRules.resolveFloatingBarStyle(prefsOf(
            AppearanceUpgradeRules.LEGACY_FLOATING_BAR to false,
        )))
        assertEquals(2, AppearanceUpgradeRules.resolveFloatingBarStyle(prefsOf(
            AppearanceUpgradeRules.LEGACY_FLOATING_BAR to true,
            AppearanceUpgradeRules.LEGACY_FLOATING_BAR_BLUR to true,
        )))
        assertEquals(1, AppearanceUpgradeRules.resolveFloatingBarStyle(prefsOf(
            AppearanceUpgradeRules.LEGACY_FLOATING_BAR to true,
            AppearanceUpgradeRules.LEGACY_FLOATING_BAR_BLUR to false,
        )))
        // 全新安装（无旧键）沿用出厂形态：悬浮底栏 + 液态玻璃。
        assertEquals(2, AppearanceUpgradeRules.resolveFloatingBarStyle(prefsOf()))
    }

    @Test
    fun storedStyleWinsOverLegacyKeysAndIsCoerced() {
        assertEquals(1, AppearanceUpgradeRules.resolveFloatingBarStyle(prefsOf(
            UiPrefsKeys.FLOATING_BAR_STYLE to 1,
            AppearanceUpgradeRules.LEGACY_FLOATING_BAR to false,
        )))
        assertEquals(2, AppearanceUpgradeRules.resolveFloatingBarStyle(prefsOf(
            UiPrefsKeys.FLOATING_BAR_STYLE to 99,
        )))
    }

    @Test
    fun legacyMonetMapsToColorCustomization() {
        assertEquals(true, AppearanceUpgradeRules.resolveColorCustomization(prefsOf(
            AppearanceUpgradeRules.LEGACY_MONET to true,
        ), current = false))
        assertEquals(false, AppearanceUpgradeRules.resolveColorCustomization(prefsOf(
            AppearanceUpgradeRules.LEGACY_MONET to false,
        ), current = false))
        // 新键已存在时以新键为准，不被旧开关覆盖。
        assertEquals(false, AppearanceUpgradeRules.resolveColorCustomization(prefsOf(
            UiPrefsKeys.COLOR_CUSTOMIZATION to false,
            AppearanceUpgradeRules.LEGACY_MONET to true,
        ), current = false))
    }

    @Test
    fun legacyAppearanceUserDetection() {
        assertEquals(false, AppearanceUpgradeRules.isLegacyAppearanceUser(prefsOf()))
        assertEquals(true, AppearanceUpgradeRules.isLegacyAppearanceUser(prefsOf(
            AppearanceUpgradeRules.LEGACY_FLOATING_BAR to true,
        )))
        assertEquals(true, AppearanceUpgradeRules.isLegacyAppearanceUser(prefsOf(
            AppearanceUpgradeRules.LEGACY_MONET to true,
        )))
    }

    private fun prefsOf(vararg entries: Pair<String, Any>): InMemorySharedPreferences =
        InMemorySharedPreferences().apply {
            val editor = edit()
            for ((key, value) in entries) {
                when (value) {
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is String -> editor.putString(key, value)
                    else -> error("unsupported test value: $value")
                }
            }
            editor.commit()
        }

    private fun assertIndexContract(enumName: String, indexes: List<Int>) {
        assertEquals("$enumName 的 preferenceIndex 不能重复", indexes.size, indexes.toSet().size)
        assertEquals("$enumName 的 preferenceIndex 必须从 0 连续递增", (0 until indexes.size).toList(), indexes)
    }
}
