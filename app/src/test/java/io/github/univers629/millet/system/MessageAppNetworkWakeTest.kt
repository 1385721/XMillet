package io.github.univers629.millet.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageAppNetworkWakeTest {

    @Test
    fun selectsOnlyActiveMessageUids() {
        val lastRearm = HashMap<Int, Long>()
        val selected = MessageAppNetworkWake.selectRearmCandidates(
            uids = listOf(10296, 10300, 99910296),
            activeUids = setOf(10296),
            nowMs = 1_000L,
            lastRearmMap = lastRearm,
        )
        assertEquals(listOf(10296), selected)
        assertEquals(1_000L, lastRearm[10296])
    }

    @Test
    fun deduplicatesBurstWithinCooldownAndRearmsAfterCooldown() {
        val lastRearm = HashMap<Int, Long>()
        val active = setOf(10296)

        val first = MessageAppNetworkWake.selectRearmCandidates(
            uids = listOf(10296, 10296),
            activeUids = active,
            nowMs = 1_000L,
            lastRearmMap = lastRearm,
        )
        assertEquals(listOf(10296), first)

        val burst = MessageAppNetworkWake.selectRearmCandidates(
            uids = listOf(10296),
            activeUids = active,
            nowMs = 1_200L,
            lastRearmMap = lastRearm,
        )
        assertTrue(burst.isEmpty())

        val afterMsgDoneRefreeze = MessageAppNetworkWake.selectRearmCandidates(
            uids = listOf(10296),
            activeUids = active,
            nowMs = 2_500L,
            lastRearmMap = lastRearm,
        )
        assertEquals(listOf(10296), afterMsgDoneRefreeze)
        assertEquals(2_500L, lastRearm[10296])
    }

    @Test
    fun prunesStaleEntriesWhenBounded() {
        val lastRearm = HashMap<Int, Long>()
        lastRearm[10001] = 100L
        lastRearm[10002] = 150L

        val selected = MessageAppNetworkWake.selectRearmCandidates(
            uids = listOf(10296),
            activeUids = setOf(10296),
            nowMs = 1_000L,
            lastRearmMap = lastRearm,
            cooldownMs = 300L,
            maxEntries = 2,
        )
        assertEquals(listOf(10296), selected)
        assertEquals(1, lastRearm.size)
        assertEquals(1_000L, lastRearm[10296])
    }
}
