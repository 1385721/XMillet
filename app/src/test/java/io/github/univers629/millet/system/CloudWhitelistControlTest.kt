package io.github.univers629.millet.system

import io.github.univers629.millet.core.PrefGroup
import io.github.univers629.millet.core.PrefsDefaults
import io.github.univers629.millet.core.PrefsKeys
import io.github.univers629.millet.core.PrefsSnapshot
import io.github.univers629.millet.powerkeeper.PowerKeeperCloudLists
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 覆盖云白名单独立总开关配置真值与 OS3/OS4 `ListAppsManager` 热同步（屏蔽与恢复）逻辑。
 */
class CloudWhitelistControlTest {

    /** 模拟 HyperOS 3 `ListAppsManager` 字段布局（`mCloudWhiteList` / `mUseDataWhiteList`）。 */
    @Suppress("unused")
    private class FakeOs3ListAppsManager {
        companion object {
            @JvmField
            val mDataWhiteList: MutableList<String> = arrayListOf("com.builtin.shared")

            @JvmField
            val mMiDataWhiteList: MutableList<String> = arrayListOf("com.xiaomi.builtin")

            @JvmField
            val mSleepModeList: MutableList<String> = arrayListOf("com.sleep.keep")

            @JvmField
            val mCloudWhiteList: MutableSet<String> = LinkedHashSet()

            @JvmField
            val mUseDataWhiteList: MutableSet<String> = LinkedHashSet()

            @JvmStatic
            var dealCalls: Int = 0

            @JvmStatic
            fun dealCloudWhiteList(values: String?) {
                dealCalls++
                if (values.isNullOrBlank()) return
                for (name in values.split(";")) {
                    if (name.length > 5) {
                        mCloudWhiteList.add(name)
                        mUseDataWhiteList.add(name)
                    }
                }
            }

            fun reset() {
                mCloudWhiteList.clear()
                mUseDataWhiteList.clear()
                dealCalls = 0
            }
        }
    }

    /** 模拟 HyperOS 4 `ListAppsManager` 字段布局（`USE_CLOUD_WHITE_LIST` / `USE_DATA_WHITE_LIST`）。 */
    @Suppress("unused")
    private class FakeOs4ListAppsManager {
        companion object {
            @JvmField
            val USE_CLOUD_WHITE_LIST: MutableSet<String> = LinkedHashSet()

            @JvmField
            val USE_DATA_WHITE_LIST: MutableSet<String> = LinkedHashSet()

            @JvmStatic
            fun getUseDataWhiteList(): MutableSet<String> = USE_DATA_WHITE_LIST

            @JvmStatic
            fun dealCloudWhiteList(values: String?) {
                if (values.isNullOrBlank()) return
                for (name in values.split(";")) {
                    if (name.length > 5) {
                        USE_CLOUD_WHITE_LIST.add(name)
                        USE_DATA_WHITE_LIST.add(name)
                    }
                }
            }

            fun reset() {
                USE_CLOUD_WHITE_LIST.clear()
                USE_DATA_WHITE_LIST.clear()
            }
        }
    }

    @Before
    fun setUp() {
        SystemState.resetCloudFrozenWhiteListCacheForTest()
        FakeOs3ListAppsManager.reset()
        FakeOs4ListAppsManager.reset()
    }

    @After
    fun tearDown() {
        SystemState.resetCloudFrozenWhiteListCacheForTest()
        FakeOs3ListAppsManager.reset()
        FakeOs4ListAppsManager.reset()
    }

    @Test
    fun prefsKeysAndDefaults_areConsistentAndIndependentFromPowerSaveSwitch() {
        assertTrue(PrefsKeys.BLOCK_CLOUD_DOZE_WHITELIST in PrefsKeys.ALL_KEYS)
        assertTrue(PrefsKeys.BLOCK_CLOUD_FROZEN_WHITELIST in PrefsKeys.ALL_KEYS)
        assertEquals(PrefGroup.MILLET_FLAGS, PrefGroup.fromKey(PrefsKeys.BLOCK_CLOUD_DOZE_WHITELIST))
        assertEquals(PrefGroup.MILLET_FLAGS, PrefGroup.fromKey(PrefsKeys.BLOCK_CLOUD_FROZEN_WHITELIST))

        assertTrue(PrefsDefaults.BLOCK_CLOUD_DOZE_WHITELIST)
        assertTrue(PrefsDefaults.BLOCK_CLOUD_FROZEN_WHITELIST)
        assertTrue(PrefsDefaults.booleanDefault(PrefsKeys.BLOCK_CLOUD_DOZE_WHITELIST))
        assertTrue(PrefsDefaults.booleanDefault(PrefsKeys.BLOCK_CLOUD_FROZEN_WHITELIST))

        val snapshot = PrefsSnapshot()
        assertTrue(snapshot.blockCloudDozeWhitelist)
        assertTrue(snapshot.blockCloudFrozenWhitelist)
        assertTrue(snapshot.blockAddPowerSaveWhitelistApps)
        assertFalse(PowerKeeperCloudLists.isBypassingFilter())
    }

    @Test
    fun os3ListAppsManager_blockRemovesCloudOnlyAndPreservesBuiltInVoiceAssistAndUserWhite() {
        FakeOs3ListAppsManager.mUseDataWhiteList.addAll(
            listOf(
                "com.builtin.shared",
                "com.xiaomi.builtin",
                "com.sleep.keep",
                "com.miui.voiceassist",
                "com.user.white",
                "com.cloud.only.a",
                "com.cloud.only.b"
            )
        )
        FakeOs3ListAppsManager.mCloudWhiteList.addAll(
            listOf(
                "com.builtin.shared",
                "com.xiaomi.builtin",
                "com.sleep.keep",
                "com.miui.voiceassist",
                "com.user.white",
                "com.cloud.only.a",
                "com.cloud.only.b"
            )
        )

        val removed = SystemState.syncListAppsManagerClass(
            clazz = FakeOs3ListAppsManager::class.java,
            block = true,
            userWhitePackages = setOf("com.user.white")
        )

        assertEquals(7, removed)
        assertTrue(FakeOs3ListAppsManager.mCloudWhiteList.isEmpty())
        assertFalse("com.cloud.only.a" in FakeOs3ListAppsManager.mUseDataWhiteList)
        assertFalse("com.cloud.only.b" in FakeOs3ListAppsManager.mUseDataWhiteList)
        assertTrue("com.builtin.shared" in FakeOs3ListAppsManager.mUseDataWhiteList)
        assertTrue("com.xiaomi.builtin" in FakeOs3ListAppsManager.mUseDataWhiteList)
        assertTrue("com.sleep.keep" in FakeOs3ListAppsManager.mUseDataWhiteList)
        assertTrue("com.miui.voiceassist" in FakeOs3ListAppsManager.mUseDataWhiteList)
        assertTrue("com.user.white" in FakeOs3ListAppsManager.mUseDataWhiteList)

        // 未捕获原始串时（例如热重载后），恢复应回填此前快照缓存的云名单条目。
        val restored = SystemState.syncListAppsManagerClass(
            clazz = FakeOs3ListAppsManager::class.java,
            block = false,
            userWhitePackages = setOf("com.user.white")
        )
        assertEquals(7, restored)
        assertEquals(0, FakeOs3ListAppsManager.dealCalls)
        assertTrue("com.cloud.only.a" in FakeOs3ListAppsManager.mCloudWhiteList)
        assertTrue("com.cloud.only.a" in FakeOs3ListAppsManager.mUseDataWhiteList)
        assertTrue("com.cloud.only.b" in FakeOs3ListAppsManager.mUseDataWhiteList)
    }

    @Test
    fun os3ListAppsManager_unblockReplaysCapturedRawStringViaDealCloudWhiteList() {
        SystemState.recordCloudFrozenWhiteListRaw(
            FakeOs3ListAppsManager::class.java,
            "com.cloud.replayed.one;com.cloud.replayed.two;short"
        )
        // 空串不会覆盖已捕获的有效原始串
        SystemState.recordCloudFrozenWhiteListRaw(FakeOs3ListAppsManager::class.java, "")

        val restored = SystemState.syncListAppsManagerClass(
            clazz = FakeOs3ListAppsManager::class.java,
            block = false
        )
        assertEquals(2, restored)
        assertEquals(1, FakeOs3ListAppsManager.dealCalls)
        assertEquals(
            setOf("com.cloud.replayed.one", "com.cloud.replayed.two"),
            FakeOs3ListAppsManager.mCloudWhiteList
        )
        assertEquals(
            setOf("com.cloud.replayed.one", "com.cloud.replayed.two"),
            FakeOs3ListAppsManager.mUseDataWhiteList
        )
    }

    @Test
    fun os4ListAppsManager_blockAndRestoreUseUppercaseStaticSets() {
        FakeOs4ListAppsManager.USE_DATA_WHITE_LIST.addAll(
            listOf("com.miui.voiceassist", "com.os4.cloud.app", "com.os4.user.white")
        )
        FakeOs4ListAppsManager.USE_CLOUD_WHITE_LIST.addAll(
            listOf("com.miui.voiceassist", "com.os4.cloud.app", "com.os4.user.white")
        )

        val removed = SystemState.syncListAppsManagerClass(
            clazz = FakeOs4ListAppsManager::class.java,
            block = true,
            userWhitePackages = setOf("com.os4.user.white")
        )
        assertEquals(3, removed)
        assertTrue(FakeOs4ListAppsManager.USE_CLOUD_WHITE_LIST.isEmpty())
        assertFalse("com.os4.cloud.app" in FakeOs4ListAppsManager.USE_DATA_WHITE_LIST)
        assertTrue("com.miui.voiceassist" in FakeOs4ListAppsManager.USE_DATA_WHITE_LIST)
        assertTrue("com.os4.user.white" in FakeOs4ListAppsManager.USE_DATA_WHITE_LIST)

        val restored = SystemState.syncListAppsManagerClass(
            clazz = FakeOs4ListAppsManager::class.java,
            block = false,
            userWhitePackages = setOf("com.os4.user.white")
        )
        assertEquals(3, restored)
        assertTrue("com.os4.cloud.app" in FakeOs4ListAppsManager.USE_CLOUD_WHITE_LIST)
        assertTrue("com.os4.cloud.app" in FakeOs4ListAppsManager.USE_DATA_WHITE_LIST)
    }

    @Test
    fun os4ListAppsManager_userWhiteDifferentialSyncAddsAndRemovesWithoutTouchingBuiltInOrCloud() {
        FakeOs4ListAppsManager.USE_DATA_WHITE_LIST.addAll(
            listOf("com.miui.voiceassist", "com.os4.active.cloud")
        )
        FakeOs4ListAppsManager.USE_CLOUD_WHITE_LIST.add("com.os4.active.cloud")

        // 1. 新增用户免冻白名单（含已存在于云名单与内置名单的包）
        val first = SystemState.syncUserWhiteListToListAppsManagerClass(
            clazz = FakeOs4ListAppsManager::class.java,
            desiredUserWhitePackages = setOf("com.user.a", "com.user.b", "com.miui.voiceassist", "com.os4.active.cloud")
        )
        assertEquals(2 to 0, first)
        assertTrue("com.user.a" in FakeOs4ListAppsManager.USE_DATA_WHITE_LIST)
        assertTrue("com.user.b" in FakeOs4ListAppsManager.USE_DATA_WHITE_LIST)

        // 2. 取消 com.user.b、com.miui.voiceassist 与 com.os4.active.cloud：
        // 仅移除非内置且不在活跃云名单中的 com.user.b，保留内置与活跃云名单条目
        val second = SystemState.syncUserWhiteListToListAppsManagerClass(
            clazz = FakeOs4ListAppsManager::class.java,
            desiredUserWhitePackages = setOf("com.user.a")
        )
        assertEquals(0 to 1, second)
        assertTrue("com.user.a" in FakeOs4ListAppsManager.USE_DATA_WHITE_LIST)
        assertFalse("com.user.b" in FakeOs4ListAppsManager.USE_DATA_WHITE_LIST)
        assertTrue("com.miui.voiceassist" in FakeOs4ListAppsManager.USE_DATA_WHITE_LIST)
        assertTrue("com.os4.active.cloud" in FakeOs4ListAppsManager.USE_DATA_WHITE_LIST)

        // 3. 屏蔽云名单后若用户也移除了 com.user.a，应从 USE_DATA_WHITE_LIST 移除无粘滞残留
        FakeOs4ListAppsManager.USE_CLOUD_WHITE_LIST.clear()
        val third = SystemState.syncUserWhiteListToListAppsManagerClass(
            clazz = FakeOs4ListAppsManager::class.java,
            desiredUserWhitePackages = emptySet()
        )
        assertEquals(0 to 1, third)
        assertFalse("com.user.a" in FakeOs4ListAppsManager.USE_DATA_WHITE_LIST)
    }

    @Test
    fun s45AurogonFilter_onlyInterceptsNoRestrictMaskAndIsolatesMessageAndDualApps() {
        val primaryUid = 10387
        val dualUid = 999 * 100_000 + 10387
        val prefs = PrefsSnapshot(
            whiteAppSet = setOf("com.white.primary", "com.white.dual#999"),
            messageAppSet = setOf("com.msg.only", "com.msg.only#999")
        )

        // 含 NO_RESTRICT(64) 掩码且命中主用户白名单：允许拦截
        assertTrue(
            FreezeGateHooks.shouldInterceptAurogonFilter(
                uid = primaryUid,
                pkg = "com.white.primary",
                policy = FreezeGateHooks.POLICY_CANNOT_FREEZE,
                prefs = prefs
            )
        )
        // 不含 64 位的可见性(32)或动态岛+下载(33554436)调用：不得拦截
        assertFalse(
            FreezeGateHooks.shouldInterceptAurogonFilter(
                uid = primaryUid,
                pkg = "com.white.primary",
                policy = 32,
                prefs = prefs
            )
        )
        assertFalse(
            FreezeGateHooks.shouldInterceptAurogonFilter(
                uid = primaryUid,
                pkg = "com.white.primary",
                policy = 33554436,
                prefs = prefs
            )
        )
        // 仅在 messageAppSet 中（未入免冻白名单）：不得在过滤层免冻
        assertFalse(
            FreezeGateHooks.shouldInterceptAurogonFilter(
                uid = primaryUid,
                pkg = "com.msg.only",
                policy = FreezeGateHooks.POLICY_CANNOT_FREEZE,
                prefs = prefs
            )
        )
        assertFalse(
            FreezeGateHooks.shouldInterceptAurogonFilter(
                uid = dualUid,
                pkg = "com.msg.only",
                policy = FreezeGateHooks.POLICY_CANNOT_FREEZE,
                prefs = prefs
            )
        )
        // 主用户与双开按 UID 严格隔离
        assertFalse(
            FreezeGateHooks.shouldInterceptAurogonFilter(
                uid = dualUid,
                pkg = "com.white.primary",
                policy = FreezeGateHooks.POLICY_CANNOT_FREEZE,
                prefs = prefs
            )
        )
        assertTrue(
            FreezeGateHooks.shouldInterceptAurogonFilter(
                uid = dualUid,
                pkg = "com.white.dual",
                policy = FreezeGateHooks.POLICY_CANNOT_FREEZE,
                prefs = prefs
            )
        )
        assertFalse(
            FreezeGateHooks.shouldInterceptAurogonFilter(
                uid = primaryUid,
                pkg = "com.white.dual",
                policy = FreezeGateHooks.POLICY_CANNOT_FREEZE,
                prefs = prefs
            )
        )
        // 非受管系统 UID：不得拦截
        assertFalse(
            FreezeGateHooks.shouldInterceptAurogonFilter(
                uid = 1000,
                pkg = "com.white.primary",
                policy = FreezeGateHooks.POLICY_CANNOT_FREEZE,
                prefs = prefs
            )
        )
    }

    @Test
    fun `shouldClearNoRestrictBitInAurogonFilter strips bit 64 only for forceFreezeSet targets`() {
        val primaryUid = 10387
        val dualUid = 999 * 100_000 + 10387
        val prefs = PrefsSnapshot(
            whiteAppSet = setOf("com.white.primary"),
            messageAppSet = setOf("com.tencent.mm"),
            forceFreezeSet = setOf("com.tencent.mm", "com.forced.dual#999"),
        )

        // 消息应用 + 强制冻结且掩码含 NO_RESTRICT(64)：清除 bit 64
        assertTrue(
            FreezeGateHooks.shouldClearNoRestrictBitInAurogonFilter(
                uid = primaryUid,
                pkg = "com.tencent.mm",
                policy = FreezeGateHooks.POLICY_CANNOT_FREEZE,
                prefs = prefs,
            )
        )
        assertTrue(
            FreezeGateHooks.shouldClearNoRestrictBitInAurogonFilter(
                uid = primaryUid,
                pkg = "com.tencent.mm",
                policy = FreezeGateHooks.MSG_FILTER_NO_RESTRICT_CASE,
                prefs = prefs,
            )
        )
        // 不含 bit 64 的掩码不改写
        assertFalse(
            FreezeGateHooks.shouldClearNoRestrictBitInAurogonFilter(
                uid = primaryUid,
                pkg = "com.tencent.mm",
                policy = 32,
                prefs = prefs,
            )
        )
        // 免冻白名单与普通应用不清除 bit 64
        assertFalse(
            FreezeGateHooks.shouldClearNoRestrictBitInAurogonFilter(
                uid = primaryUid,
                pkg = "com.white.primary",
                policy = FreezeGateHooks.POLICY_CANNOT_FREEZE,
                prefs = prefs,
            )
        )
        assertFalse(
            FreezeGateHooks.shouldClearNoRestrictBitInAurogonFilter(
                uid = primaryUid,
                pkg = "com.example.other",
                policy = FreezeGateHooks.POLICY_CANNOT_FREEZE,
                prefs = prefs,
            )
        )
        // 主用户与双开按 UID 严格隔离
        assertFalse(
            FreezeGateHooks.shouldClearNoRestrictBitInAurogonFilter(
                uid = dualUid,
                pkg = "com.tencent.mm",
                policy = FreezeGateHooks.POLICY_CANNOT_FREEZE,
                prefs = prefs,
            )
        )
        assertTrue(
            FreezeGateHooks.shouldClearNoRestrictBitInAurogonFilter(
                uid = dualUid,
                pkg = "com.forced.dual",
                policy = FreezeGateHooks.POLICY_CANNOT_FREEZE,
                prefs = prefs,
            )
        )
        assertFalse(
            FreezeGateHooks.shouldClearNoRestrictBitInAurogonFilter(
                uid = primaryUid,
                pkg = "com.forced.dual",
                policy = FreezeGateHooks.POLICY_CANNOT_FREEZE,
                prefs = prefs,
            )
        )
        // 系统 UID 不改写
        assertFalse(
            FreezeGateHooks.shouldClearNoRestrictBitInAurogonFilter(
                uid = 1000,
                pkg = "com.tencent.mm",
                policy = FreezeGateHooks.POLICY_CANNOT_FREEZE,
                prefs = prefs,
            )
        )
    }

    @Test
    fun `shouldClearWidgetBitInAurogonFilter strips bit 8192 only for forceFreezeSet targets`() {
        val uid = 10295
        val prefs = PrefsSnapshot(
            whiteAppSet = setOf("com.white.primary"),
            messageAppSet = setOf("com.ss.android.ugc.aweme.lite"),
            forceFreezeSet = setOf("com.ss.android.ugc.aweme.lite"),
        )

        // 强冻目标且掩码含 WIDGET_APP(8192)：允许剥离
        assertTrue(
            FreezeGateHooks.shouldClearWidgetBitInAurogonFilter(
                uid = uid,
                pkg = "com.ss.android.ugc.aweme.lite",
                policy = FreezeGateHooks.MSG_FILTER_WIDGET_CASE,
                prefs = prefs,
            )
        )
        // 掩码不含 bit 8192：不改写
        assertFalse(
            FreezeGateHooks.shouldClearWidgetBitInAurogonFilter(
                uid = uid,
                pkg = "com.ss.android.ugc.aweme.lite",
                policy = FreezeGateHooks.MSG_FILTER_NO_RESTRICT_CASE,
                prefs = prefs,
            )
        )
        // 白名单与普通应用不剥离
        assertFalse(
            FreezeGateHooks.shouldClearWidgetBitInAurogonFilter(
                uid = uid,
                pkg = "com.white.primary",
                policy = FreezeGateHooks.MSG_FILTER_WIDGET_CASE,
                prefs = prefs,
            )
        )
        assertFalse(
            FreezeGateHooks.shouldClearWidgetBitInAurogonFilter(
                uid = uid,
                pkg = "com.example.other",
                policy = FreezeGateHooks.MSG_FILTER_WIDGET_CASE,
                prefs = prefs,
            )
        )
        // 系统与内置保护包不剥离
        assertFalse(
            FreezeGateHooks.shouldClearWidgetBitInAurogonFilter(
                uid = 1000,
                pkg = "com.ss.android.ugc.aweme.lite",
                policy = FreezeGateHooks.MSG_FILTER_WIDGET_CASE,
                prefs = prefs,
            )
        )
    }
}
