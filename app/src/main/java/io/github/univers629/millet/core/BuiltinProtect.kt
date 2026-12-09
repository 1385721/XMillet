package io.github.univers629.millet.core

/** 内置免冻名单：冻结后会造成指纹支付、系统音效延迟，且日志显示被反复冻结/解冻。 */
object BuiltinProtect {
    /** 模块自身包名：配置 UI 进程长期持有框架侧 binder，被墓碑冻结会与官方链路反复拉锯。 */
    val SELF_PACKAGE: String = "io.github.univers629.millet"

    val FREEZE_EXEMPT_PACKAGES: Set<String> = setOf(
        "com.tencent.soter.soterserver",
        "com.android.musicfx",
    )
}
