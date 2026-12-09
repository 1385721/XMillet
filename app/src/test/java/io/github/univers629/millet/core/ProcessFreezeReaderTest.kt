package io.github.univers629.millet.core

import org.junit.Assert.assertEquals
import org.junit.Test

class ProcessFreezeReaderTest {

    private val mountInfo = """
        564 562 0:25 / /dev/cg2_bpf rw,nosuid,nodev,noexec,relatime master:15 - cgroup2 none rw
        581 580 0:62 / /sys/fs/cgroup/freezer rw,relatime master:61 - cgroup none rw,freezer
    """.trimIndent()

    private val mounts = ProcessFreezeReader.mounts(mountInfo)

    private fun inspect(cgroup: String, files: Map<String, String>): RootHelper.FreezeState =
        ProcessFreezeReader.inspect(
            cgroup = cgroup,
            state = "S",
            wchan = "0",
            mounts = mounts,
            readText = { files[it] }
        ).state

    @Test
    fun rootMemberOfV1HierarchyIsRunning() {
        // HyperOS 2 及更早的混合内核：进程在 v1 freezer 根组，根组没有 freezer.state，
        // cgroup2 也只有 populated 行。旧实现会误判为 UNKNOWN。
        val state = inspect(
            "5:freezer:/\n0::/uid_0/pid_123",
            mapOf("/dev/cg2_bpf/uid_0/pid_123/cgroup.events" to "populated 1")
        )
        assertEquals(RootHelper.FreezeState.RUNNING, state)
    }

    @Test
    fun frozenPerfSubgroupIsFrozen() {
        val state = inspect(
            "5:freezer:/perf/frozen",
            mapOf("/sys/fs/cgroup/freezer/perf/frozen/freezer.state" to "FROZEN")
        )
        assertEquals(RootHelper.FreezeState.FROZEN, state)
    }

    @Test
    fun thawedPerfSubgroupIsRunning() {
        val state = inspect(
            "5:freezer:/perf/thawed",
            mapOf("/sys/fs/cgroup/freezer/perf/thawed/freezer.state" to "THAWED")
        )
        assertEquals(RootHelper.FreezeState.RUNNING, state)
    }

    @Test
    fun rootGroupWithThawedStateIsRunning() {
        val state = inspect(
            "5:freezer:/",
            mapOf("/sys/fs/cgroup/freezer/freezer.state" to "THAWED")
        )
        assertEquals(RootHelper.FreezeState.RUNNING, state)
    }

    @Test
    fun unreadableChildGroupStaysUnknown() {
        // 子组读不到状态时仍不能猜测为运行中，只有根组才可直接判定。
        val state = inspect("5:freezer:/perf/frozen", emptyMap())
        assertEquals(RootHelper.FreezeState.UNKNOWN, state)
    }

    @Test
    fun v2FrozenStillDetected() {
        val state = inspect(
            "0::/uid_0/pid_9",
            mapOf("/dev/cg2_bpf/uid_0/pid_9/cgroup.events" to "populated 1\nfrozen 1")
        )
        assertEquals(RootHelper.FreezeState.FROZEN, state)
    }

    @Test
    fun killStopStateRemainsFrozen() {
        val evidence = ProcessFreezeReader.inspect(
            cgroup = "5:freezer:/",
            state = "T",
            wchan = "0",
            mounts = mounts,
            readText = { null }
        )
        assertEquals(RootHelper.FreezeState.FROZEN, evidence.state)
        assertEquals(RootHelper.FreezerType.KILL, evidence.type)
    }
}
