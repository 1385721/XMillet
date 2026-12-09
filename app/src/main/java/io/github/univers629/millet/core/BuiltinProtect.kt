package io.github.univers629.millet.core

/** 内置免冻名单：冻结后会造成指纹支付、系统音效延迟，且日志显示被反复冻结/解冻。 */
object BuiltinProtect {
    /** 模块自身包名：配置 UI 进程长期持有框架侧 binder，被墓碑冻结会与官方链路反复拉锯。 */
    val SELF_PACKAGE: String = "io.github.univers629.millet"

    val FREEZE_EXEMPT_PACKAGES: Set<String> = setOf(
        "com.tencent.soter.soterserver",
        "com.android.musicfx",
    )

    /**
     * 系统推送服务包名。
     *
     * 这些进程被冻结后，应用侧的长连接（FCM 等）会随宿主进程一起失效，息屏期间的推送只能等亮屏补投；
     * 因此它们出现在「消息应用」名单时按免冻处理，而不再只是「收到推送广播时短暂解冻」。
     */
    val SYSTEM_PUSH_PACKAGES: Set<String> = setOf(
        "com.google.android.gms",
        "com.google.android.gsf",
    )
}
