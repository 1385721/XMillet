package io.github.univers629.millet.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class FrozenSocketPolicyTest {

    private val wechat = 10296
    private val telegram = 10304

    @Test
    fun frozenMessageUidStateIsRewrittenToUnfrozen() {
        val uids = intArrayOf(wechat, 10400)
        val states = intArrayOf(FrozenSocketPolicy.UID_FROZEN, FrozenSocketPolicy.UID_FROZEN)

        val rewritten = FrozenSocketPolicy.withMessageUidsRetained(
            uids,
            states,
            setOf(wechat, telegram)
        )!!

        assertArrayEquals(
            intArrayOf(FrozenSocketPolicy.UID_UNFROZEN, FrozenSocketPolicy.UID_FROZEN),
            rewritten
        )
        // 原型数组不能被子类改写
        assertEquals(FrozenSocketPolicy.UID_FROZEN, states[0])
    }

    @Test
    fun nonFrozenOrNonMessageUidsAreUntouched() {
        val uids = intArrayOf(wechat, telegram)
        val states = intArrayOf(FrozenSocketPolicy.UID_UNFROZEN, FrozenSocketPolicy.UID_FROZEN)

        val untouched = FrozenSocketPolicy.withMessageUidsRetained(uids, states, setOf(wechat))!!
        assertSame(states, untouched)
    }

    @Test
    fun mismatchedArraysAndEmptyKeepSetAreNoOps() {
        val states = intArrayOf(FrozenSocketPolicy.UID_FROZEN)
        assertSame(states, FrozenSocketPolicy.withMessageUidsRetained(null, states, setOf(wechat)))
        assertSame(states, FrozenSocketPolicy.withMessageUidsRetained(intArrayOf(wechat, telegram), states, setOf(wechat)))
        assertSame(states, FrozenSocketPolicy.withMessageUidsRetained(intArrayOf(wechat), states, emptySet()))
    }
}
