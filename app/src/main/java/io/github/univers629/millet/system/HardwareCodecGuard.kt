package io.github.univers629.millet.system

import android.os.Binder
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import io.github.univers629.millet.core.AppUidUtils
import io.github.univers629.millet.core.HardwareCodecPolicy
import io.github.univers629.millet.core.HookMode
import io.github.univers629.millet.core.HookSpec
import io.github.univers629.millet.core.Logger
import io.github.univers629.millet.core.PrefReader
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Event-driven active hardware video codec tracker and low-latency decoder freeze guard.
 *
 * Uses `BatteryStatsService#noteStartVideo` / `noteStopVideo` / `noteResetVideo` (present on
 * Android 13 - 17, invoked by `media.resource_manager`'s `BatteryNotifier` when hardware video
 * codecs start/stop) as zero-polling triggers to refresh an immutable in-memory snapshot from
 * `media.resource_manager` on [BackgroundMemoryExecutor].
 *
 * Freeze hooks query [hasActiveLowLatencyCodec] in O(1) without locks or Binder IPC, preventing
 * processes holding low-latency hardware decoders (e.g. `c2.qti.hevc.decoder.low_latency`) from
 * being frozen while `media.hwcodec` holds an indefinite CPU min-frequency perf lock.
 */
object HardwareCodecGuard {

    private const val CLASS_BATTERY_STATS_SERVICE = "com.android.server.am.BatteryStatsService"
    private const val PROBE_DEBOUNCE_MS = 150L
    private const val DUMP_READ_TIMEOUT_MS = 600L
    private const val DUMP_JOIN_TIMEOUT_MS = 250L
    private const val HOT_RELOAD_JOIN_TIMEOUT_MS = 200L
    private const val MAX_DUMP_BYTES = 256 * 1024

    private val PROBE_TOKEN = Any()
    private val binderLock = Any()
    private val snapshotLock = Any()
    private val dumpLifecycleLock = Any()
    private val dumpInFlight = AtomicBoolean(false)
    private val activeVideoCounts = ConcurrentHashMap<Int, AtomicInteger>()

    @Volatile
    private var activeDumpThread: Thread? = null

    @Volatile
    private var activeReadEnd: ParcelFileDescriptor? = null

    @Volatile
    private var activeWriteEnd: ParcelFileDescriptor? = null

    @Volatile
    private var snapshotByUid: Map<Int, HardwareCodecPolicy.UidCodecSnapshot> = emptyMap()

    @Volatile
    private var resourceManagerBinder: IBinder? = null

    @Volatile
    private var resourceManagerDumpUnsupported: Boolean = false

    @Volatile
    private var hotReloading: Boolean = false

    /**
     * S61: BatteryStatsService#noteStartVideo(int uid)
     */
    fun buildS61NoteStartVideoHook(): HookSpec = HookSpec(
        id = "S61",
        name = "BatteryStatsService#noteStartVideo",
        targetClass = CLASS_BATTERY_STATS_SERVICE,
        methodName = "noteStartVideo",
        paramTypes = listOf(Int::class.javaPrimitiveType!!),
        mode = HookMode.AFTER,
        after = { param ->
            if (hotReloading || param.throwable != null || param.isSkipped) return@HookSpec
            val uid = param.args.getOrNull(0) as? Int ?: return@HookSpec
            onVideoStarted(uid)
        },
    )

    /**
     * S62: BatteryStatsService#noteStopVideo(int uid)
     */
    fun buildS62NoteStopVideoHook(): HookSpec = HookSpec(
        id = "S62",
        name = "BatteryStatsService#noteStopVideo",
        targetClass = CLASS_BATTERY_STATS_SERVICE,
        methodName = "noteStopVideo",
        paramTypes = listOf(Int::class.javaPrimitiveType!!),
        mode = HookMode.AFTER,
        after = { param ->
            if (hotReloading || param.throwable != null || param.isSkipped) return@HookSpec
            val uid = param.args.getOrNull(0) as? Int ?: return@HookSpec
            onVideoStopped(uid)
        },
    )

    /**
     * S63: BatteryStatsService#noteResetVideo()
     */
    fun buildS63NoteResetVideoHook(): HookSpec = HookSpec(
        id = "S63",
        name = "BatteryStatsService#noteResetVideo",
        targetClass = CLASS_BATTERY_STATS_SERVICE,
        methodName = "noteResetVideo",
        paramTypes = emptyList(),
        mode = HookMode.AFTER,
        after = { param ->
            if (hotReloading || param.throwable != null || param.isSkipped) return@HookSpec
            activeVideoCounts.clear()
            snapshotByUid = emptyMap()
            scheduleRefresh()
        },
    )

    fun onProcessRemoved(uid: Int) {
        if (hotReloading || !AppUidUtils.isManagedAppUid(uid)) return
        val hadTracked = activeVideoCounts.containsKey(uid) || snapshotByUid.containsKey(uid)
        if (!hadTracked) return
        scheduleRefresh()
    }

    /** O(1) lock-free lookup safe for freeze-gate hot paths. */
    fun hasActiveLowLatencyCodec(uid: Int): Boolean {
        if (hotReloading || !AppUidUtils.isManagedAppUid(uid)) return false
        return snapshotByUid[uid]?.hasLowLatencyCodec == true
    }

    /** Cached snapshot lookup for a UID. */
    internal fun cachedSnapshotForUid(uid: Int): HardwareCodecPolicy.UidCodecSnapshot? =
        if (hotReloading || !AppUidUtils.isManagedAppUid(uid)) null else snapshotByUid[uid]

    /**
     * On-demand live refresh for [AppFreezeDiagnoser] (called on a Binder thread outside
     * platform locks). Falls back to cached snapshot if dump is unavailable or busy.
     */
    internal fun probeLiveSnapshotForUid(uid: Int): HardwareCodecPolicy.UidCodecSnapshot? {
        if (hotReloading || !AppUidUtils.isManagedAppUid(uid)) return null
        val fresh = refreshSnapshotNow()
        return if (fresh != null) fresh[uid] else snapshotByUid[uid]
    }

    fun onHotReloading() {
        hotReloading = true
        try {
            BackgroundMemoryExecutor.removeCallbacksAndMessages(PROBE_TOKEN)
        } catch (_: Throwable) {
        }
        val threadToJoin: Thread?
        val readToClose: ParcelFileDescriptor?
        val writeToClose: ParcelFileDescriptor?
        synchronized(dumpLifecycleLock) {
            threadToJoin = activeDumpThread
            readToClose = activeReadEnd
            writeToClose = activeWriteEnd
        }
        try { readToClose?.close() } catch (_: Throwable) {}
        try { writeToClose?.close() } catch (_: Throwable) {}
        if (threadToJoin != null && threadToJoin !== Thread.currentThread()) {
            try { threadToJoin.interrupt() } catch (_: Throwable) {}
            try { threadToJoin.join(HOT_RELOAD_JOIN_TIMEOUT_MS) } catch (_: Throwable) {}
        }
        activeVideoCounts.clear()
        synchronized(snapshotLock) {
            snapshotByUid = emptyMap()
        }
        synchronized(binderLock) {
            resourceManagerBinder = null
        }
    }

    private fun onVideoStarted(uid: Int) {
        if (!AppUidUtils.isManagedAppUid(uid)) return
        if (activeVideoCounts.size < HardwareCodecPolicy.MAX_TRACKED_UIDS || activeVideoCounts.containsKey(uid)) {
            activeVideoCounts.computeIfAbsent(uid) { AtomicInteger(0) }.incrementAndGet()
        }
        scheduleRefresh()
    }

    private fun onVideoStopped(uid: Int) {
        if (!AppUidUtils.isManagedAppUid(uid)) return
        val counter = activeVideoCounts[uid]
        val remaining = counter?.decrementAndGet() ?: 0
        if (remaining <= 0) {
            activeVideoCounts.remove(uid)
            synchronized(snapshotLock) {
                val current = snapshotByUid
                if (current.containsKey(uid)) {
                    snapshotByUid = current - uid
                }
            }
        }
        if (activeVideoCounts.isNotEmpty() || snapshotByUid.isNotEmpty()) {
            scheduleRefresh()
        }
    }

    private fun scheduleRefresh() {
        if (hotReloading || resourceManagerDumpUnsupported) return
        BackgroundMemoryExecutor.removeCallbacksAndMessages(PROBE_TOKEN)
        BackgroundMemoryExecutor.postDelayed(PROBE_TOKEN, PROBE_DEBOUNCE_MS) {
            if (hotReloading || resourceManagerDumpUnsupported) return@postDelayed
            refreshSnapshotNow()
        }
    }

    private fun refreshSnapshotNow(): Map<Int, HardwareCodecPolicy.UidCodecSnapshot>? {
        if (hotReloading || resourceManagerDumpUnsupported) return null
        val raw = dumpMediaResourceManager() ?: return null
        val parsed = HardwareCodecPolicy.parseResourceManagerDump(raw) { pid ->
            SystemState.readUidFromProcStatus(pid)
        }
        val previous = synchronized(snapshotLock) {
            if (hotReloading) return null
            val prev = snapshotByUid
            snapshotByUid = parsed
            prev
        }
        if (PrefReader.systemPrefs.isLog) {
            for ((uid, snap) in parsed) {
                if (snap.hasLowLatencyCodec && previous[uid]?.lowLatencyCodecs != snap.lowLatencyCodecs) {
                    Logger.info("检测到活跃低延迟硬解: uid=$uid codecs=${snap.lowLatencyCodecs.joinToString(",")}")
                }
            }
        }
        return parsed
    }

    private fun resolveResourceManagerBinder(): IBinder? {
        val cached = resourceManagerBinder
        if (cached != null && cached.isBinderAlive) return cached
        synchronized(binderLock) {
            val existing = resourceManagerBinder
            if (existing != null && existing.isBinderAlive) return existing
            val resolved = runCatching {
                Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String::class.java)
                    .invoke(null, "media.resource_manager") as? IBinder
            }.getOrNull()
            resourceManagerBinder = resolved
            return resolved
        }
    }

    private fun dumpMediaResourceManager(): String? {
        if (hotReloading || resourceManagerDumpUnsupported || !dumpInFlight.compareAndSet(false, true)) return null
        if (hotReloading) {
            dumpInFlight.set(false)
            return null
        }
        var readEnd: ParcelFileDescriptor? = null
        var writeEnd: ParcelFileDescriptor? = null
        var dumper: Thread? = null
        return try {
            val binder = resolveResourceManagerBinder() ?: return null
            val pipe = ParcelFileDescriptor.createPipe()
            readEnd = pipe[0]
            writeEnd = pipe[1]
            val writerFd = writeEnd
            val dumpError = AtomicReference<Throwable?>(null)
            val worker = Thread(
                {
                    val token = Binder.clearCallingIdentity()
                    try {
                        binder.dump(writerFd.fileDescriptor, emptyArray())
                    } catch (t: Throwable) {
                        dumpError.set(t)
                    } finally {
                        Binder.restoreCallingIdentity(token)
                        try { writerFd.close() } catch (_: Throwable) {}
                    }
                },
                "XMillet-CodecDump",
            ).apply {
                isDaemon = true
            }
            synchronized(dumpLifecycleLock) {
                if (hotReloading) return null
                activeDumpThread = worker
                activeReadEnd = readEnd
                activeWriteEnd = writeEnd
            }
            dumper = worker
            worker.start()

            val output = ByteArrayOutputStream(8192)
            val pollFds = arrayOf(
                StructPollfd().apply {
                    fd = readEnd.fileDescriptor
                    events = OsConstants.POLLIN.toShort()
                }
            )
            val deadlineMs = SystemClock.elapsedRealtime() + DUMP_READ_TIMEOUT_MS
            var timedOut = false
            FileInputStream(readEnd.fileDescriptor).use { input ->
                val buffer = ByteArray(4096)
                var total = 0
                while (total < MAX_DUMP_BYTES && !hotReloading) {
                    val remainingMs = (deadlineMs - SystemClock.elapsedRealtime()).toInt()
                    if (remainingMs <= 0) {
                        timedOut = true
                        break
                    }
                    pollFds[0].revents = 0
                    val ready = Os.poll(pollFds, remainingMs)
                    if (ready == 0) {
                        timedOut = true
                        break
                    }
                    val revents = pollFds[0].revents.toInt()
                    if ((revents and OsConstants.POLLIN) != 0) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        val toWrite = minOf(read, MAX_DUMP_BYTES - total)
                        output.write(buffer, 0, toWrite)
                        total += toWrite
                    } else if ((revents and (OsConstants.POLLHUP or OsConstants.POLLERR or OsConstants.POLLNVAL)) != 0) {
                        break
                    }
                }
            }
            // Close readEnd before joining dumper so truncated or timed-out dumps trigger EPIPE immediately.
            try { readEnd.close() } catch (_: Throwable) {}
            readEnd = null
            if (timedOut || hotReloading) {
                try { writeEnd.close() } catch (_: Throwable) {}
                writeEnd = null
                try { worker.interrupt() } catch (_: Throwable) {}
            }
            worker.join(DUMP_JOIN_TIMEOUT_MS)
            if (timedOut || hotReloading) return null

            val err = dumpError.get()
            if (err != null) {
                val cause = err.cause ?: err
                if (cause is SecurityException || cause is UnsupportedOperationException) {
                    resourceManagerDumpUnsupported = true
                    Logger.alwaysWarn("media.resource_manager 读取不可用: ${cause.javaClass.simpleName}")
                }
                return null
            }
            output.toString(Charsets.UTF_8.name())
        } catch (t: Throwable) {
            if (t is SecurityException || t is UnsupportedOperationException) {
                resourceManagerDumpUnsupported = true
            }
            null
        } finally {
            synchronized(dumpLifecycleLock) {
                if (activeDumpThread === dumper) {
                    activeDumpThread = null
                }
                activeReadEnd = null
                activeWriteEnd = null
            }
            try { readEnd?.close() } catch (_: Throwable) {}
            try { writeEnd?.close() } catch (_: Throwable) {}
            dumpInFlight.set(false)
        }
    }
}
