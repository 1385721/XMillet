package io.github.univers629.millet.system

import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock

/**
 * 冻结态 OOM 护命与冻结后原生内存压缩共用的惰性单线程低优先级调度器。
 *
 * 仅在有真实冻结/配置/TOP-adj 事件时按需启动单个 `THREAD_PRIORITY_BACKGROUND` 线程，
 * 绝不执行定时轮询；热重载卸载时清空所有挂起回调并安全退出线程。
 */
internal object BackgroundMemoryExecutor {

    private val lock = Any()

    @Volatile
    private var thread: HandlerThread? = null

    @Volatile
    private var handler: Handler? = null

    @Volatile
    private var hotReloading: Boolean = false

    private fun ensureHandler(): Handler? {
        if (hotReloading) return null
        handler?.let { return it }
        synchronized(lock) {
            if (hotReloading) return null
            handler?.let { return it }
            val created = HandlerThread("XMillet-MemBg", Process.THREAD_PRIORITY_BACKGROUND).apply {
                isDaemon = true
                start()
            }
            val looper = created.looper ?: run {
                try { created.quitSafely() } catch (_: Throwable) {}
                return null
            }
            val createdHandler = Handler(looper)
            thread = created
            handler = createdHandler
            return createdHandler
        }
    }

    fun post(token: Any? = null, task: () -> Unit): Boolean {
        val h = ensureHandler() ?: return false
        return if (token == null) {
            h.post(task)
        } else {
            h.postAtTime(task, token, SystemClock.uptimeMillis())
        }
    }

    fun postDelayed(token: Any, delayMs: Long, task: () -> Unit): Boolean {
        val h = ensureHandler() ?: return false
        val atTime = SystemClock.uptimeMillis() + delayMs.coerceAtLeast(0L)
        return h.postAtTime(task, token, atTime)
    }

    fun removeCallbacksAndMessages(token: Any?) {
        handler?.removeCallbacksAndMessages(token)
    }

    fun onHotReloading() {
        val toQuit: HandlerThread?
        val existingHandler: Handler?
        synchronized(lock) {
            hotReloading = true
            existingHandler = handler
            toQuit = thread
            handler = null
            thread = null
        }
        try { existingHandler?.removeCallbacksAndMessages(null) } catch (_: Throwable) {}
        try { toQuit?.quitSafely() } catch (_: Throwable) {}
        if (toQuit != null && toQuit !== Thread.currentThread()) {
            try { toQuit.join(250L) } catch (_: Throwable) {}
        }
    }
}
