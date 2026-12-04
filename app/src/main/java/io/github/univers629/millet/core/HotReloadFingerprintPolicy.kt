package io.github.univers629.millet.core

/**
 * LibXposed API 102 热重载源码指纹判定与跨端常量（不依赖 `compileOnly` 的 `XposedModule`）。
 */
object HotReloadFingerprintPolicy {

    /** 手动触发热重载时传入的强制标记（跳过源码指纹比对）。 */
    const val EXTRA_FORCE_HOT_RELOAD = "force_hot_reload"

    /** APK 内随构建期生成的 Hook 源码 SHA-256 指纹资产路径。 */
    const val HOOK_FINGERPRINT_ASSET = "assets/hook_fingerprint.txt"

    /**
     * 判定本次热重载是否需要继续执行：
     * - 显式强制重载（诊断页手动点击）始终放行；
     * - 无法读取新 APK 指纹或任一侧指纹为空时保守放行；
     * - 仅当新旧 Hook 侧源码指纹完全一致且非强制时跳过。
     */
    fun shouldProceedHotReload(
        runningFingerprint: String,
        incomingFingerprint: String?,
        forceReload: Boolean,
    ): Boolean {
        if (forceReload) return true
        val incoming = incomingFingerprint?.trim().orEmpty()
        val running = runningFingerprint.trim()
        if (incoming.isEmpty() || running.isEmpty()) return true
        return incoming != running
    }
}
