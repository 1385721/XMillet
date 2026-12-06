package io.github.univers629.millet.core

/**
 * 冻结消息应用长连接保护的纯策略。
 *
 * `ConnectivityService#handleDestroyFrozenSockets(int[] uids, int[] states)` 按 UID 给出
 * socket 销毁理由，`UID_FROZEN` 表示「因为该 UID 被冻结」。把消息应用 UID 的那一项改写为
 * `UID_UNFROZEN` 只取消这个理由，防火墙等其他理由保持原样。
 */
object FrozenSocketPolicy {

    const val UID_FROZEN = 1
    const val UID_UNFROZEN = 2

    /**
     * @return 需要交给框架的状态数组；没有命中时原样返回（同一引用，不分配）。
     */
    fun withMessageUidsRetained(
        uids: IntArray?,
        states: IntArray?,
        keepUids: Set<Int>
    ): IntArray? {
        if (uids == null || states == null) return states
        if (uids.size != states.size || states.isEmpty() || keepUids.isEmpty()) return states

        var rewritten: IntArray? = null
        for (index in states.indices) {
            if (states[index] != UID_FROZEN || uids[index] !in keepUids) continue
            if (rewritten == null) rewritten = states.copyOf()
            rewritten[index] = UID_UNFROZEN
        }
        return rewritten ?: states
    }
}
