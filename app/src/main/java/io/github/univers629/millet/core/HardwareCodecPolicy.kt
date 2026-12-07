package io.github.univers629.millet.core

/**
 * Pure-JVM parser and classifier for Android `media.resource_manager` dumps.
 *
 * Identifies active hardware video codec allocations per UID and separates low-latency decoders
 * (used by remote desktop, cloud gaming, and real-time streaming) from regular buffered video
 * decoders. Freezing a process holding a low-latency hardware decoder can prevent vendor media
 * services (e.g. `media.hwcodec`) from releasing indefinite CPU min-frequency perf locks.
 */
internal object HardwareCodecPolicy {

    const val MAX_TRACKED_UIDS = 256
    const val MAX_CODECS_PER_UID = 8

    data class UidCodecSnapshot(
        val lowLatencyCodecs: Set<String> = emptySet(),
        val hwVideoCodecs: Set<String> = emptySet(),
    ) {
        val hasLowLatencyCodec: Boolean
            get() = lowLatencyCodecs.isNotEmpty()

        val hasAnyHwVideoCodec: Boolean
            get() = lowLatencyCodecs.isNotEmpty() || hwVideoCodecs.isNotEmpty()
    }

    /**
     * Returns `true` when [codecName] denotes a low-latency codec across SoC vendors
     * (Qualcomm `*.low_latency`, MediaTek `*.lowlatency`, generic `*-low-latency`).
     */
    fun isLowLatencyCodecName(codecName: String): Boolean {
        val norm = codecName.trim().lowercase()
        if (norm.isEmpty()) return false
        return "low_latency" in norm || "lowlatency" in norm || "low-latency" in norm
    }

    /**
     * Parses `dumpsys media.resource_manager` text into per-UID active hardware video codec sets.
     *
     * Sample block format across Android 13 - 17:
     * ```
     *   Processes:
     *     Pid: 2143
     *     Priority: 0
     *       Client:
     *         Id: ...
     *         Name: c2.qti.hevc.decoder.low_latency
     *         Resources:
     * non-secure-codec/hw-video-codec:[]:1
     * battery/hw-video-codec:[]:1
     * ```
     */
    fun parseResourceManagerDump(
        rawDump: String,
        pidToUid: (Int) -> Int,
    ): Map<Int, UidCodecSnapshot> {
        if (rawDump.isBlank()) return emptyMap()
        val lowLatencyByUid = LinkedHashMap<Int, LinkedHashSet<String>>()
        val hwVideoByUid = LinkedHashMap<Int, LinkedHashSet<String>>()
        val uidCache = HashMap<Int, Int>()

        var inProcessesSection = false
        var currentPid = -1
        var currentClientName: String? = null
        var currentClientHasHwVideo = false

        fun flushClient() {
            val name = currentClientName
            if (currentPid > 0 && !name.isNullOrEmpty() && currentClientHasHwVideo) {
                val uid = uidCache.getOrPut(currentPid) { pidToUid(currentPid) }
                if (AppUidUtils.isManagedAppUid(uid)) {
                    val isLowLatency = isLowLatencyCodecName(name)
                    val targetMap = if (isLowLatency) lowLatencyByUid else hwVideoByUid
                    if (targetMap.containsKey(uid) || (lowLatencyByUid.size + hwVideoByUid.size) < MAX_TRACKED_UIDS) {
                        val set = targetMap.getOrPut(uid) { LinkedHashSet() }
                        if (set.size < MAX_CODECS_PER_UID) {
                            set.add(name)
                        }
                    }
                }
            }
            currentClientName = null
            currentClientHasHwVideo = false
        }

        for (rawLine in rawDump.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue

            if (!inProcessesSection) {
                if (line == "Processes:" || line.startsWith("Processes:")) {
                    inProcessesSection = true
                }
                continue
            }

            // Metrics/event logs follow Processes: section; stop scanning once entered.
            if (line.startsWith("Metrics logs:") || line.startsWith("Event logs:") || line.startsWith("Last ")) {
                flushClient()
                break
            }

            if (line.startsWith("Pid:")) {
                flushClient()
                currentPid = line.substringAfter("Pid:").trim().toIntOrNull() ?: -1
                continue
            }

            if (line == "Client:" || line.startsWith("Client:")) {
                flushClient()
                continue
            }

            if (line.startsWith("Name:")) {
                val parsed = line.substringAfter("Name:").trim()
                if (parsed.isNotEmpty()) {
                    currentClientName = parsed
                }
                continue
            }

            if (currentClientName != null && isHwVideoResourceLine(line)) {
                currentClientHasHwVideo = true
            }
        }
        flushClient()

        if (lowLatencyByUid.isEmpty() && hwVideoByUid.isEmpty()) return emptyMap()
        val allUids = LinkedHashSet<Int>(lowLatencyByUid.size + hwVideoByUid.size)
        allUids.addAll(lowLatencyByUid.keys)
        allUids.addAll(hwVideoByUid.keys)

        val result = LinkedHashMap<Int, UidCodecSnapshot>(allUids.size)
        for (uid in allUids) {
            result[uid] = UidCodecSnapshot(
                lowLatencyCodecs = lowLatencyByUid[uid]?.toSet().orEmpty(),
                hwVideoCodecs = hwVideoByUid[uid]?.toSet().orEmpty(),
            )
        }
        return result
    }

    private fun isHwVideoResourceLine(trimmedLine: String): Boolean {
        val norm = trimmedLine.lowercase()
        return "hw-video-codec" in norm ||
            ("video-codec" in norm && "sw-video-codec" !in norm)
    }
}
