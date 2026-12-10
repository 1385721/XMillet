package io.github.univers629.millet.system

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class PushProxyNotifyStoreTest {

    private val dir: File = Files.createTempDirectory("push-proxy-store").toFile()

    @Test
    fun `mark persists and survives restart`() {
        val file = File(dir, "push_proxy.v1")
        PersistentStore(file, ttlMs = 60_000L, maxEntries = 8).mark(10123, "com.xiaomi.mipush.RECEIVE_MESSAGE")
        // 新实例模拟进程重启：从磁盘重新加载。
        assertTrue(PersistentStore(file, ttlMs = 60_000L, maxEntries = 8).isCovered(10123))
    }

    @Test
    fun `expired entry is reported uncovered and pruned`() {
        val file = File(dir, "push_proxy.v1")
        var now = 1_000L
        val store = PersistentStore(file, ttlMs = 100L, maxEntries = 8, clock = { now })
        store.mark(10123, "action")
        assertTrue(store.isCovered(10123))
        now += 101L
        assertFalse(store.isCovered(10123))
        now = 5_000L
        // 过期项已被清掉：重新加载后不残留。
        assertFalse(PersistentStore(file, ttlMs = 100L, maxEntries = 8, clock = { now }).isCovered(10123))
    }

    @Test
    fun `entries beyond capacity evict the soonest expiry`() {
        val file = File(dir, "push_proxy.v1")
        var now = 1_000L
        val store = PersistentStore(file, ttlMs = 10_000L, maxEntries = 2, clock = { now })
        store.mark(1, "a")
        now += 10L
        store.mark(2, "b")
        now += 10L
        store.mark(3, "c")
        assertFalse(store.isCovered(1))
        assertTrue(store.isCovered(2))
        assertTrue(store.isCovered(3))
    }

    @Test
    fun `mark refreshes expiry so repeatedly notified apps stay covered`() {
        val file = File(dir, "push_proxy.v1")
        var now = 1_000L
        val store = PersistentStore(file, ttlMs = 100L, maxEntries = 8, clock = { now })
        store.mark(10123, "action")
        now += 80L
        store.mark(10123, "action")
        now += 80L
        assertTrue(store.isCovered(10123))
    }
}
