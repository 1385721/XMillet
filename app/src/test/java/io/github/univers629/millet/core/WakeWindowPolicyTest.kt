package io.github.univers629.millet.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeWindowPolicyTest {

    @Test
    fun `never opened window can open`() {
        assertTrue(WakeWindowPolicy.canOpenWindow(1_000L, null, false))
    }

    @Test
    fun `already open window cannot open again`() {
        assertFalse(WakeWindowPolicy.canOpenWindow(1_000L, null, true))
    }

    @Test
    fun `thaw inside cooldown is refused`() {
        val now = 10_000_000L
        assertFalse(WakeWindowPolicy.canOpenWindow(now, now - WakeWindowPolicy.THAW_COOLDOWN_MS + 1, false))
    }

    @Test
    fun `thaw after cooldown is allowed`() {
        val now = 10_000_000L
        assertTrue(WakeWindowPolicy.canOpenWindow(now, now - WakeWindowPolicy.THAW_COOLDOWN_MS, false))
    }
}
