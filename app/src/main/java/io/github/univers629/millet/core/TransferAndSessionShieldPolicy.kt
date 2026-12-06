package io.github.univers629.millet.core

/**
 * 按需下载网速防误冻纯 JVM 策略与有界状态机。
 *
 * 严格零后台轮询：仅在官方冻结闸门准备冻结勾选了「下载防误冻」的应用时按需采样一次，
 * 通过两次累计字节计数器的差值计算双向吞吐（rx + tx）：
 * - 首次冷启动无基线时，给予一次性 2.5s 冷探针宽限并安排单次 1s 后置采样（60s 内不重复冷宽限），
 *   防止后台已持续下载的应用在第一次冻结检查时被切流，同时确保空闲应用在 1s 后确认空闲并正常冻结；
 * - 一旦测得速率 >= 100 KB/s，授予 15s 传输保护窗口；窗口内只要维持 >= 25 KB/s 即续期，
 *   连续 3 次空闲采样或窗口自然到期即释放并交回官方冻结。
 */
object DownloadShieldPolicy {

    /** 触发传输保护的起始吞吐阈值：100 KB/s（双向合计）。 */
    const val START_THRESHOLD_BPS: Long = 102_400L

    /** 已有保护窗口内的续期维持阈值：25 KB/s，避免孤立心跳包误续期同时容忍短时网速波动。 */
    const val CONTINUATION_THRESHOLD_BPS: Long = 25_600L

    /** 单次命中后的最大保护窗口时长（15 秒）。 */
    const val HOLD_DURATION_MS: Long = 15_000L

    /** 窗口内连续 3 次测得低于维持阈值即提前释放保护。 */
    const val IDLE_SAMPLES_TO_RELEASE: Int = 3

    /** 无有效基线时的单次冷探针宽限（2.5 秒），用于等待单次 1 秒后置采样结果。 */
    const val COLD_PROBE_GRACE_MS: Long = 2_500L

    /** 单次冷探针后置采样延迟（1 秒）。 */
    const val COLD_PROBE_DELAY_MS: Long = 1_000L

    /** 同一 UID 冷探针宽限的冷却时间（60 秒），防止空闲应用被反复给冷宽限。 */
    const val COLD_PROBE_COOLDOWN_MS: Long = 60_000L

    /** 两次采样最小间隔（300 毫秒），防止极短时间差放大毛刺。 */
    const val MIN_SAMPLE_ELAPSED_MS: Long = 300L

    /** 基线最长有效年龄（90 秒），超过则视为陈旧基线。 */
    const val MAX_BASELINE_AGE_MS: Long = 90_000L

    /** 最大追踪 UID 数量（有界 LRU，避免长期运行内存增长）。 */
    const val MAX_TRACKED_UIDS: Int = 128

    /** 累计字节计数器不可用时的哨兵值（与 `TrafficStats.UNSUPPORTED` 对齐）。 */
    const val UNSUPPORTED_BYTES: Long = -1L

    data class UidTransferState(
        val lastRxBytes: Long = UNSUPPORTED_BYTES,
        val lastTxBytes: Long = UNSUPPORTED_BYTES,
        val lastSampleElapsedMs: Long = -1L,
        val holdUntilElapsedMs: Long = 0L,
        val idleSamples: Int = 0,
        val coldProbeUntilElapsedMs: Long = 0L,
        val lastColdProbeStartedAtMs: Long = -1L,
    ) {
        fun isHoldActive(nowElapsedMs: Long): Boolean = nowElapsedMs < holdUntilElapsedMs

        fun isColdProbeGraceActive(nowElapsedMs: Long): Boolean = nowElapsedMs < coldProbeUntilElapsedMs
    }

    data class SampleDecision(
        val blockFreeze: Boolean,
        val scheduleOneShotProbe: Boolean,
        val measuredBps: Long,
        val nextState: UidTransferState,
    )

    /**
     * 计算两次累计计数器之间的吞吐速率（字节/秒）；计数器回退或时间差无效时返回 0。
     */
    fun bytesPerSecond(previousBytes: Long, currentBytes: Long, elapsedMs: Long): Long {
        if (elapsedMs <= 0L || previousBytes < 0L || currentBytes < 0L) return 0L
        val delta = currentBytes - previousBytes
        if (delta <= 0L) return 0L
        return delta * 1000L / elapsedMs
    }

    /**
     * 冻结闸门按需评估入口：无轮询、纯状态转移。
     */
    fun evaluateOnDemand(
        prev: UidTransferState?,
        nowElapsedMs: Long,
        currentRxBytes: Long,
        currentTxBytes: Long,
    ): SampleDecision {
        val state = prev ?: UidTransferState()
        val countersValid = currentRxBytes >= 0L && currentTxBytes >= 0L
        if (!countersValid) {
            return SampleDecision(
                blockFreeze = state.isHoldActive(nowElapsedMs),
                scheduleOneShotProbe = false,
                measuredBps = 0L,
                nextState = state,
            )
        }

        val elapsedSinceLast = if (state.lastSampleElapsedMs >= 0L) {
            nowElapsedMs - state.lastSampleElapsedMs
        } else {
            -1L
        }

        // 1. 距上次采样不足 MIN_SAMPLE_ELAPSED_MS：直接沿用当前窗口或冷宽限，不重写基线
        if (elapsedSinceLast in 0L until MIN_SAMPLE_ELAPSED_MS) {
            return SampleDecision(
                blockFreeze = state.isHoldActive(nowElapsedMs) || state.isColdProbeGraceActive(nowElapsedMs),
                scheduleOneShotProbe = false,
                measuredBps = 0L,
                nextState = state,
            )
        }

        // 2. 存在有效基线（300ms..90s）：立即算出真实双向吞吐并推进状态机
        if (elapsedSinceLast in MIN_SAMPLE_ELAPSED_MS..MAX_BASELINE_AGE_MS &&
            state.lastRxBytes >= 0L &&
            state.lastTxBytes >= 0L
        ) {
            val rxBps = bytesPerSecond(state.lastRxBytes, currentRxBytes, elapsedSinceLast)
            val txBps = bytesPerSecond(state.lastTxBytes, currentTxBytes, elapsedSinceLast)
            val totalBps = rxBps + txBps
            val wasActive = state.isHoldActive(nowElapsedMs)
            val qualifies = totalBps >= START_THRESHOLD_BPS ||
                (wasActive && totalBps >= CONTINUATION_THRESHOLD_BPS)
            if (qualifies) {
                val updated = state.copy(
                    lastRxBytes = currentRxBytes,
                    lastTxBytes = currentTxBytes,
                    lastSampleElapsedMs = nowElapsedMs,
                    holdUntilElapsedMs = nowElapsedMs + HOLD_DURATION_MS,
                    idleSamples = 0,
                    coldProbeUntilElapsedMs = 0L,
                )
                return SampleDecision(
                    blockFreeze = true,
                    scheduleOneShotProbe = false,
                    measuredBps = totalBps,
                    nextState = updated,
                )
            }
            if (wasActive) {
                val nextIdle = state.idleSamples + 1
                val stillHold = nextIdle < IDLE_SAMPLES_TO_RELEASE
                val updated = state.copy(
                    lastRxBytes = currentRxBytes,
                    lastTxBytes = currentTxBytes,
                    lastSampleElapsedMs = nowElapsedMs,
                    holdUntilElapsedMs = if (stillHold) state.holdUntilElapsedMs else 0L,
                    idleSamples = if (stillHold) nextIdle else 0,
                    coldProbeUntilElapsedMs = 0L,
                )
                return SampleDecision(
                    blockFreeze = stillHold,
                    scheduleOneShotProbe = false,
                    measuredBps = totalBps,
                    nextState = updated,
                )
            }
            val updated = state.copy(
                lastRxBytes = currentRxBytes,
                lastTxBytes = currentTxBytes,
                lastSampleElapsedMs = nowElapsedMs,
                holdUntilElapsedMs = 0L,
                idleSamples = 0,
                coldProbeUntilElapsedMs = 0L,
            )
            return SampleDecision(
                blockFreeze = false,
                scheduleOneShotProbe = false,
                measuredBps = totalBps,
                nextState = updated,
            )
        }

        // 3. 冷启动或基线陈旧：记录新基线；若不在冷宽限冷却期内，授予一次 2.5s 冷宽限并安排单次 1s 后置采样
        val canStartColdProbe = state.lastColdProbeStartedAtMs < 0L ||
            nowElapsedMs - state.lastColdProbeStartedAtMs !in 0L until COLD_PROBE_COOLDOWN_MS
        val updated = state.copy(
            lastRxBytes = currentRxBytes,
            lastTxBytes = currentTxBytes,
            lastSampleElapsedMs = nowElapsedMs,
            holdUntilElapsedMs = 0L,
            idleSamples = 0,
            coldProbeUntilElapsedMs = if (canStartColdProbe) nowElapsedMs + COLD_PROBE_GRACE_MS else 0L,
            lastColdProbeStartedAtMs = if (canStartColdProbe) nowElapsedMs else state.lastColdProbeStartedAtMs,
        )
        return SampleDecision(
            blockFreeze = canStartColdProbe,
            scheduleOneShotProbe = canStartColdProbe,
            measuredBps = 0L,
            nextState = updated,
        )
    }
}

/**
 * 密码管理器（Autofill）与通行密钥（Passkey / CredentialManager）会话期豁免追踪器（纯 JVM）。
 *
 * 严格有界（上限 64 条活跃会话）且带 5 分钟 TTL 兜底过期机制，确保即使异常会话漏发结束回调
 * 也不会造成永久免冻或内存泄漏。
 */
class SessionExemptionTracker<K : Any>(
    private val maxSessions: Int = MAX_ACTIVE_SESSIONS,
    private val sessionTtlMs: Long = DEFAULT_SESSION_TTL_MS,
) {
    companion object {
        const val MAX_ACTIVE_SESSIONS = 64
        const val DEFAULT_SESSION_TTL_MS = 5 * 60_000L
    }

    private data class SessionRecord(
        val userId: Int,
        val packageName: String,
        val startedAtElapsedMs: Long,
    )

    private val sessions = LinkedHashMap<K, SessionRecord>(16, 0.75f, true)

    @Synchronized
    fun startSession(key: K, userId: Int, packageName: String, nowElapsedMs: Long): Boolean {
        if (packageName.isEmpty()) return false
        pruneExpiredLocked(nowElapsedMs)
        val existed = sessions.containsKey(key)
        if (!existed) {
            while (sessions.size >= maxSessions) {
                val eldest = sessions.entries.iterator().next()
                sessions.remove(eldest.key)
            }
        }
        sessions[key] = SessionRecord(userId, packageName, nowElapsedMs)
        return !existed
    }

    @Synchronized
    fun endSession(key: K): Pair<Int, String>? {
        val removed = sessions.remove(key) ?: return null
        return removed.userId to removed.packageName
    }

    @Synchronized
    fun isPackageExempt(userId: Int, packageName: String, nowElapsedMs: Long): Boolean {
        if (sessions.isEmpty() || packageName.isEmpty()) return false
        pruneExpiredLocked(nowElapsedMs)
        for (record in sessions.values) {
            if (record.userId == userId && record.packageName == packageName) {
                return true
            }
        }
        return false
    }

    @Synchronized
    fun isAnyPackageExempt(userId: Int, packages: Collection<String>, nowElapsedMs: Long): Boolean {
        if (sessions.isEmpty() || packages.isEmpty()) return false
        pruneExpiredLocked(nowElapsedMs)
        for (record in sessions.values) {
            if (record.userId == userId && record.packageName in packages) {
                return true
            }
        }
        return false
    }

    @Synchronized
    fun activeCount(nowElapsedMs: Long): Int {
        pruneExpiredLocked(nowElapsedMs)
        return sessions.size
    }

    @Synchronized
    fun clear() {
        sessions.clear()
    }

    private fun pruneExpiredLocked(nowElapsedMs: Long) {
        if (sessions.isEmpty()) return
        val it = sessions.entries.iterator()
        while (it.hasNext()) {
            val age = nowElapsedMs - it.next().value.startedAtElapsedMs
            if (age < 0L || age > sessionTtlMs) {
                it.remove()
            }
        }
    }
}
