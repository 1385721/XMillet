package io.github.univers629.millet.ui.screen

import io.github.univers629.millet.core.HookInstallRegistry
import io.github.univers629.millet.ipc.HookCoverage
import io.github.univers629.millet.ipc.PowerKeeperBinderClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 校验主页顶部状态卡三态映射（双端就绪 / 单端降级 / 未激活）。
 */
class HomeStatusPresentationTest {

    private fun coverageWithInstalled(sysInstalled: Int, pkInstalled: Int): HookCoverage =
        HookCoverage(
            sys = HookInstallRegistry.Wire(
                installed = sysInstalled,
                total = sysInstalled,
                unsupported = emptyList(),
                gated = emptyList(),
                failed = emptyList(),
            ),
            pk = HookInstallRegistry.Wire(
                installed = pkInstalled,
                total = pkInstalled,
                unsupported = emptyList(),
                gated = emptyList(),
                failed = emptyList(),
            ),
        )

    @Test
    fun bothServicesReady_showsWorkingStatus() {
        val status = resolveHomeStatusPresentation(
            PowerKeeperBinderClient.RuntimeStatusSnapshot(
                binderAlive = true,
                greezeReady = true,
                powerKeeperConnected = true,
                hookCoverage = coverageWithInstalled(42, 18),
            )
        )

        assertEquals(HomeStatusLevel.WORKING, status.level)
        assertEquals("工作中", status.title)
        assertEquals("Greeze • PowerKeeper", status.modeLabel)
        assertEquals("60 Hooks", status.badgeLabel)
        assertTrue(status.showVersionSubtitle)
    }

    @Test
    fun greezeReadyWithoutPowerKeeper_showsPartialDegradedStatus() {
        val status = resolveHomeStatusPresentation(
            PowerKeeperBinderClient.RuntimeStatusSnapshot(
                binderAlive = true,
                greezeReady = true,
                powerKeeperConnected = false,
                hookCoverage = coverageWithInstalled(42, 0),
            )
        )

        assertEquals(HomeStatusLevel.PARTIAL, status.level)
        assertEquals("部分工作", status.title)
        assertEquals("Greeze 已就绪 • PowerKeeper 未连接", status.modeLabel)
        assertEquals("42 Hooks", status.badgeLabel)
        assertTrue(status.showVersionSubtitle)
    }

    @Test
    fun powerKeeperConnectedWithoutGreeze_showsPartialDegradedStatus() {
        val status = resolveHomeStatusPresentation(
            PowerKeeperBinderClient.RuntimeStatusSnapshot(
                binderAlive = true,
                greezeReady = false,
                powerKeeperConnected = true,
            )
        )

        assertEquals(HomeStatusLevel.PARTIAL, status.level)
        assertEquals("部分工作", status.title)
        assertEquals("PowerKeeper 已连接 • Greeze 待就绪", status.modeLabel)
        assertEquals("部分就绪", status.badgeLabel)
        assertTrue(status.showVersionSubtitle)
    }

    @Test
    fun binderOfflineOrNeitherSideReady_showsInactiveStatus() {
        val offline = resolveHomeStatusPresentation(
            PowerKeeperBinderClient.RuntimeStatusSnapshot(
                binderAlive = false,
                greezeReady = true,
                powerKeeperConnected = true,
            )
        )
        assertEquals(HomeStatusLevel.INACTIVE, offline.level)
        assertEquals("未激活", offline.title)
        assertEquals("服务未连接", offline.modeLabel)
        assertEquals("未就绪", offline.badgeLabel)
        assertFalse(offline.showVersionSubtitle)

        val neither = resolveHomeStatusPresentation(
            PowerKeeperBinderClient.RuntimeStatusSnapshot(
                binderAlive = true,
                greezeReady = false,
                powerKeeperConnected = false,
            )
        )
        assertEquals(HomeStatusLevel.INACTIVE, neither.level)
        assertEquals("未激活", neither.title)
        assertFalse(neither.showVersionSubtitle)
    }
}
