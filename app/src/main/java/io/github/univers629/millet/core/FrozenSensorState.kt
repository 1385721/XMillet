package io.github.univers629.millet.core

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Pure-JVM state machine coordinating sensor pause/resume linkage across freeze/thaw events
 * and tracking active hardware sensor counts per UID.
 *
 * Uses per-UID monotonic generation tokens so an async stop task scheduled before a rapid thaw
 * cannot execute after thaw and leave sensors suppressed.
 */
internal class FrozenSensorState(
    private val maxTrackedUids: Int = MAX_TRACKED_UIDS,
    private val maxSensorsPerUid: Int = MAX_SENSORS_PER_UID,
) {
    private val generationSeq = AtomicLong(0L)
    private val uidGenerations = ConcurrentHashMap<Int, Long>()
    private val trackedUids = ConcurrentHashMap.newKeySet<Int>()
    private val stoppedUids = ConcurrentHashMap.newKeySet<Int>()
    private val activeSensorsByUid = ConcurrentHashMap<Int, MutableSet<Int>>()

    /**
     * Marks [uid] as queued for sensor pause and returns its generation stamp.
     * Returns `null` if [uid] is not a managed app UID or tracking capacity is full.
     */
    fun onFreezeQueued(uid: Int): Long? {
        if (!AppUidUtils.isManagedAppUid(uid)) return null
        if (trackedUids.size >= maxTrackedUids && uid !in trackedUids) return null
        val gen = generationSeq.incrementAndGet()
        if (uidGenerations.size >= maxTrackedUids * 2 && !uidGenerations.containsKey(uid)) {
            pruneStaleGenerations()
        }
        uidGenerations[uid] = gen
        trackedUids.add(uid)
        return gen
    }

    /**
     * Verifies whether a queued stop task for [uid] with [expectedGen] is still current and needed.
     * Clears stale tracking when rejected.
     */
    fun shouldApplyStop(uid: Int, expectedGen: Long, stillFrozen: Boolean): Boolean {
        if (!stillFrozen || uidGenerations[uid] != expectedGen) {
            if (uid !in stoppedUids && uidGenerations[uid] == expectedGen) {
                trackedUids.remove(uid)
            }
            return false
        }
        if (!stoppedUids.add(uid)) {
            return false
        }
        return true
    }

    /** Reverts [stoppedUids] state if dispatching the stop command failed. */
    fun onStopDispatchFailed(uid: Int) {
        stoppedUids.remove(uid)
        trackedUids.remove(uid)
    }

    /**
     * Marks [uid] as thawed and bumps its generation stamp.
     * Returns `true` only if a stop was queued or applied and an async resume must be scheduled.
     */
    fun onThaw(uid: Int): Boolean {
        if (!AppUidUtils.isManagedAppUid(uid)) return false
        if (uid in trackedUids || uid in stoppedUids) {
            uidGenerations[uid] = generationSeq.incrementAndGet()
        }
        val wasTracked = trackedUids.remove(uid)
        return wasTracked || uid in stoppedUids
    }

    /** Consumes the stopped mark on the FIFO worker before dispatching resume. */
    fun consumeStoppedForResume(uid: Int): Boolean = stoppedUids.remove(uid)

    /** Returns all UIDs that were tracked or stopped and marks them thawed for batch resume. */
    fun onAllThawed(): List<Int> {
        val snapshot = LinkedHashSet<Int>()
        snapshot.addAll(trackedUids)
        snapshot.addAll(stoppedUids)
        for (uid in snapshot) {
            uidGenerations[uid] = generationSeq.incrementAndGet()
            trackedUids.remove(uid)
        }
        return snapshot.toList()
    }

    /** Drains all currently stopped UIDs for synchronous hot-reload / uninstall cleanup. */
    fun drainAllStoppedForCleanup(): List<Int> {
        val snapshot = stoppedUids.toList()
        stoppedUids.clear()
        trackedUids.clear()
        uidGenerations.clear()
        activeSensorsByUid.clear()
        return snapshot
    }

    fun isStopped(uid: Int): Boolean = uid in stoppedUids

    fun onSensorStarted(uid: Int, sensorHandle: Int) {
        if (!AppUidUtils.isManagedAppUid(uid)) return
        if (activeSensorsByUid.size >= maxTrackedUids && !activeSensorsByUid.containsKey(uid)) return
        val set = activeSensorsByUid.computeIfAbsent(uid) { ConcurrentHashMap.newKeySet() }
        if (set.size < maxSensorsPerUid) {
            set.add(sensorHandle)
        }
    }

    fun onSensorStopped(uid: Int, sensorHandle: Int) {
        val set = activeSensorsByUid[uid] ?: return
        set.remove(sensorHandle)
        if (set.isEmpty()) {
            activeSensorsByUid.remove(uid, set)
        }
    }

    fun clearUidSensors(uid: Int) {
        activeSensorsByUid.remove(uid)
    }

    fun activeSensorCount(uid: Int): Int = activeSensorsByUid[uid]?.size ?: 0

    private fun pruneStaleGenerations() {
        val iterator = uidGenerations.keys.iterator()
        while (iterator.hasNext()) {
            val key = iterator.next()
            if (key !in trackedUids && key !in stoppedUids) {
                iterator.remove()
            }
        }
    }

    companion object {
        const val MAX_TRACKED_UIDS = 512
        const val MAX_SENSORS_PER_UID = 32
        private const val FROM_WHO_MILLET = 1

        /**
         * Determines whether XMillet should issue `sensorsControl stop` for a freeze event.
         *
         * - ForceFreezeBridge (`fromXMilletBridge == true`) bypasses both PowerKeeper's
         *   `FreezeBinder` (MIUI 14 - HyperOS 2) and `ActionExecute.frozen` (HyperOS 3 - 4),
         *   so sensor linkage is always required.
         * - Dual-app UIDs (`user 999`) are ignored by legacy PowerKeeper rules and require linkage.
         * - On MIUI 14 - HyperOS 2 (`!hasNativeGreezeExternalInterface`), `GreezeManagerService`
         *   never invokes `sensorsControl`, so `freezeAction` and non-PowerKeeper `freezeUids`
         *   callers require linkage.
         * - On HyperOS 3 - 4 (`hasNativeGreezeExternalInterface`), standard `ActionExecute` freezes
         *   (`fromWho == 1`, primary user, non-bridge) already invoke `ExternalInterface`, so
         *   duplicating the Binder call is skipped.
         */
        fun shouldLinkSensorFreeze(
            hasNativeGreezeExternalInterface: Boolean,
            fromXMilletBridge: Boolean,
            fromFreezeAction: Boolean,
            isDualApp: Boolean,
            fromWho: Int,
            reason: String,
        ): Boolean {
            if (fromXMilletBridge || isDualApp) return true
            if (reason.startsWith("XMillet")) return true
            if (!hasNativeGreezeExternalInterface) {
                return fromFreezeAction || fromWho != FROM_WHO_MILLET
            }
            return fromWho != FROM_WHO_MILLET
        }
    }
}
