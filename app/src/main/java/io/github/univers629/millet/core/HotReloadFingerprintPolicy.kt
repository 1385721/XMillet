package io.github.univers629.millet.core

/**
 * LibXposed API 102 热重载跨端常量（不依赖 `compileOnly` 的 `XposedModule`）。
 */
object HotReloadFingerprintPolicy {

    /** 手动触发热重载时传入的强制标记，兼容旧代模块在源码指纹一致时的强制重装。 */
    const val EXTRA_FORCE_HOT_RELOAD = "force_hot_reload"
}
