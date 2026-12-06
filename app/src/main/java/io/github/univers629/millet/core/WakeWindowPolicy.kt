package io.github.univers629.millet.core

/**
 * 消息应用网络唤醒窗口的纯判定逻辑，供系统侧 [io.github.univers629.millet.system.MessageAppWakeWindow]
 * 与单元测试共用。
 */
object WakeWindowPolicy {

    /** 短解冻窗口长度：够建连，又不让应用长期驻留。 */
    const val WINDOW_MS = 3_000L

    /** 同一 UID 两次短解冻的最小间隔，避免频繁切网把应用反复叫醒。 */
    const val THAW_COOLDOWN_MS = 30_000L

    /**
     * 是否允许为 [uid] 打开新的唤醒窗口。
     *
     * @param now 当前 uptime
     * @param lastThawAt 上次短解冻时间；从未解冻过传 null
     * @param alreadyOpen 该 UID 是否已有未结束的窗口
     */
    fun canOpenWindow(now: Long, lastThawAt: Long?, alreadyOpen: Boolean): Boolean {
        if (alreadyOpen) return false
        val last = lastThawAt ?: return true
        return now - last >= THAW_COOLDOWN_MS
    }
}
