package io.github.univers629.millet.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HardwareCodecPolicyTest {

    @Test
    fun `isLowLatencyCodecName detects vendor naming conventions`() {
        assertTrue(HardwareCodecPolicy.isLowLatencyCodecName("c2.qti.hevc.decoder.low_latency"))
        assertTrue(HardwareCodecPolicy.isLowLatencyCodecName("c2.qti.avc.decoder.low_latency"))
        assertTrue(HardwareCodecPolicy.isLowLatencyCodecName("c2.mtk.hevc.decoder.lowlatency"))
        assertTrue(HardwareCodecPolicy.isLowLatencyCodecName("OMX.vendor.video.decoder.low-latency"))
        assertFalse(HardwareCodecPolicy.isLowLatencyCodecName("c2.qti.av1.decoder"))
        assertFalse(HardwareCodecPolicy.isLowLatencyCodecName("c2.android.mp3.decoder"))
        assertFalse(HardwareCodecPolicy.isLowLatencyCodecName(""))
    }

    @Test
    fun `parseResourceManagerDump separates low-latency hw decoders from regular video and sw codecs`() {
        val sampleDump = """
            ResourceManagerService: 0xb400007937d82c10
              Policies:
                SupportsMultipleSecureCodecs: 1
              Processes:
                Pid: 2143
                Priority: 0
                  Client:
                    Id: 1001
                    Name: c2.qti.hevc.decoder.low_latency
                    Resources:
            non-secure-codec/hw-video-codec:[]:1
            battery/hw-video-codec:[]:1
                Pid: 9443
                Priority: 0
                  Client:
                    Id: -5476376659650468976
                    Name: c2.qti.av1.decoder
                    Resources:
            non-secure-codec/hw-video-codec:[]:1
            battery/hw-video-codec:[]:1
                Pid: 15202
                Priority: 200
                  Client:
                    Id: 487230705024
                    Name: c2.android.mp3.decoder
                    Resources:
            non-secure-codec/sw-audio-codec:[]:1
                Pid: 16000
                Priority: 0
                  Client:
                    Id: 999
                    Name: c2.android.avc.decoder
                    Resources:
            non-secure-codec/sw-video-codec:[]:1
                Pid: 4234
                Priority: -900
                  Client:
                    Id: 777
                    Name: c2.qti.avc.decoder.low_latency
                    Resources:
            non-secure-codec/hw-video-codec:[]:1
              Metrics logs:
                Current Concurrent Codec Instances:
                  Name: c2.qti.hevc.decoder.low_latency Instances: 1
        """.trimIndent()

        val pidToUid = mapOf(
            2143 to 10412,  // remote desktop holding low_latency hw decoder
            9443 to 10362,  // video player holding regular hw decoder
            15202 to 10315, // sw audio decoder only
            16000 to 10316, // sw video decoder only
            4234 to 1000,   // system_server (ignored)
        )

        val parsed = HardwareCodecPolicy.parseResourceManagerDump(sampleDump) { pid ->
            pidToUid[pid] ?: -1
        }

        val remote = parsed[10412]
        assertTrue(remote?.hasLowLatencyCodec == true)
        assertEquals(setOf("c2.qti.hevc.decoder.low_latency"), remote?.lowLatencyCodecs)
        assertTrue(remote?.hwVideoCodecs?.isEmpty() == true)

        val player = parsed[10362]
        assertFalse(player?.hasLowLatencyCodec == true)
        assertTrue(player?.hasAnyHwVideoCodec == true)
        assertEquals(setOf("c2.qti.av1.decoder"), player?.hwVideoCodecs)

        assertNull(parsed[10315])
        assertNull(parsed[10316])
        assertNull(parsed[1000])
    }

    @Test
    fun `force freeze yields to force list but keeps protecting other apps`() {
        val forced = PrefsSnapshot(
            whiteAppSet = setOf("com.example.white"),
            forceFreezeSet = setOf("com.netease.uuremote"),
        )

        // 强制冻结是用户显式意图：低时延硬件解码器不再否决冻结。
        assertEquals(
            GateReason.ALLOW_FREEZE,
            GateDecision.decideFreeze(
                AppGateContext(
                    uid = 10412,
                    packageName = "com.netease.uuremote",
                    hasActiveLowLatencyCodec = { true },
                ),
                forced,
                checkFgs = true,
            ),
        )

        // 未勾强制冻结时，解码器防护维持原语义。
        assertEquals(
            GateReason.ACTIVE_LOW_LATENCY_CODEC,
            GateDecision.decideFreeze(
                AppGateContext(
                    uid = 10412,
                    packageName = "com.netease.uuremote",
                    hasActiveLowLatencyCodec = { true },
                ),
                forced.copy(forceFreezeSet = emptySet()),
                checkFgs = true,
            ),
        )

        // 免冻白名单始终高于低时延解码器。
        assertEquals(
            GateReason.WHITE_LIST,
            GateDecision.decideFreeze(
                AppGateContext(
                    uid = 10100,
                    packageName = "com.example.white",
                    hasActiveLowLatencyCodec = { true },
                ),
                forced,
                checkFgs = true,
            ),
        )
    }
}
