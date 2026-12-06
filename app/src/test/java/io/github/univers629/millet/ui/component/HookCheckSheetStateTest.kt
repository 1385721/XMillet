package io.github.univers629.millet.ui.component

import io.github.univers629.millet.core.RootHelper
import io.github.univers629.millet.core.XposedPrefsBridge
import io.github.univers629.millet.ipc.PowerKeeperBinderClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HookCheckSheetStateTest {

    @Test
    fun buildPreparedHookCheckSnapshot_preparsesAllItemsAndRequiredSummary() {
        val inputKey = HookCheckInputKey(
            runtimeStatus = PowerKeeperBinderClient.RuntimeStatusSnapshot(
                binderAlive = false,
                greezeReady = false,
                powerKeeperConnected = false,
            ),
            kernelFreezer = RootHelper.KernelFreezer.UNKNOWN,
            frameworkState = XposedPrefsBridge.XposedFrameworkState(),
            kernelEvidenceConfirmed = false,
            kernelEvidenceSource = "UNCONFIRMED",
            milletBackendState = "UNCONFIRMED",
        )

        val snapshot = buildPreparedHookCheckSnapshot(
            inputKey = inputKey,
            timestamp = "10:20:30",
        )

        assertEquals(inputKey, snapshot.inputKey)
        assertEquals(snapshot.diagnostics.size, snapshot.items.size)
        assertTrue(snapshot.items.isNotEmpty())
        assertEquals(HookDiagnosticLevel.FAILED, snapshot.overallLevel)
        assertEquals(
            snapshot.diagnostics.count { !it.optional },
            snapshot.requiredTotalCount,
        )
        assertEquals(
            snapshot.diagnostics.count { !it.optional && it.level == HookDiagnosticLevel.PASSED },
            snapshot.requiredPassedCount,
        )
        snapshot.items.forEachIndexed { index, item ->
            val raw = snapshot.diagnostics[index]
            assertEquals(raw.id, item.id)
            assertEquals("10:20:30", item.timestamp)
            assertEquals(parseConsoleDetailRows(raw.consoleLines), item.detailRows)
            if (raw.level == HookDiagnosticLevel.PASSED && !raw.suggestionWhenPassed) {
                assertEquals(null, item.suggestion)
            } else {
                assertEquals(raw.suggestion, item.suggestion)
            }
        }
    }

    @Test
    fun nextRevealStepDelayMs_usesSteadyStreamIntervalAndStopsAtTail() {
        assertEquals(0L, nextRevealStepDelayMs(0, 0))
        assertEquals(0L, nextRevealStepDelayMs(0, 1))
        assertEquals(STREAM_REVEAL_INTERVAL_MS, nextRevealStepDelayMs(0, 10))
        assertEquals(STREAM_REVEAL_INTERVAL_MS, nextRevealStepDelayMs(5, 10))
        assertEquals(STREAM_REVEAL_INTERVAL_MS, nextRevealStepDelayMs(8, 10))
        assertEquals(0L, nextRevealStepDelayMs(9, 10))
        assertEquals(0L, nextRevealStepDelayMs(10, 10))
    }

    @Test
    fun timingConstants_keepInitialSettleLongerThanManualRefresh() {
        assertTrue(SHEET_SETTLE_DELAY_MS > MANUAL_REFRESH_MIN_FEEDBACK_MS)
        assertTrue(PROBE_WAIT_TIMEOUT_MS >= SHEET_SETTLE_DELAY_MS)
        assertTrue(STREAM_REVEAL_INTERVAL_MS in 30L..100L)
        val snapshot = buildPreparedHookCheckSnapshot(
            inputKey = HookCheckInputKey(
                runtimeStatus = PowerKeeperBinderClient.RuntimeStatusSnapshot(
                    binderAlive = true,
                    greezeReady = true,
                    powerKeeperConnected = true,
                ),
                kernelFreezer = RootHelper.KernelFreezer.CGROUP_V2,
                frameworkState = XposedPrefsBridge.XposedFrameworkState(),
                kernelEvidenceConfirmed = true,
                kernelEvidenceSource = "CGROUP_V2",
                milletBackendState = "ACTIVE",
            ),
            timestamp = "12:00:00",
        )
        assertNotNull(snapshot.items.firstOrNull { it.id == "system_server" })
        assertFalse(snapshot.items.all { it.detailRows.isEmpty() })
    }
}
