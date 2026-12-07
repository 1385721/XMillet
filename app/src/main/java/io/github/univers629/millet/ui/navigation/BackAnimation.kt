// SPDX-License-Identifier: GPL-3.0-only
package io.github.univers629.millet.ui.navigation

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.ui.graphics.TransformOrigin
import top.yukonga.miuix.kmp.nav.runtime.NavProgrammaticEasing
import top.yukonga.miuix.kmp.nav.transition.NavGesture
import top.yukonga.miuix.kmp.nav.transition.NavMotion
import top.yukonga.miuix.kmp.nav.transition.NavRole
import top.yukonga.miuix.kmp.nav.transition.NavSettlePhase
import top.yukonga.miuix.kmp.nav.transition.NavSettleSpec
import top.yukonga.miuix.kmp.nav.transition.NavSwipeEdge
import top.yukonga.miuix.kmp.nav.transition.NavTransition
import top.yukonga.miuix.kmp.nav.transition.NavTransitionScope
import top.yukonga.miuix.kmp.nav.transition.NavTransitions
import top.yukonga.miuix.kmp.nav.transition.navDirectionalTransition
import top.yukonga.miuix.kmp.nav.transition.navGraphicsTransition
import kotlin.math.roundToInt

/** 返回动画档位，preferenceIndex 即 ui_back_animation 的持久化值。 */
enum class BackAnimationMode(val preferenceIndex: Int) {
    /** Miuix 默认的层级视差（被盖上页 0.25 宽视差 + 渐隐）。 */
    Miuix(0),

    /** 不做任何位移/缩放，返回时直接切到目标页（保留横移返回手势）。 */
    None(1),

    /** 被盖上页轻微缩小并向手势反方向退出，参考 InstallerX 的 Scale 档。 */
    Scale(2),
    ;

    companion object {
        fun fromPreferenceIndex(index: Int): BackAnimationMode = entries.getOrElse(index) { Miuix }
    }
}

/** Scale 档的退出方向，preferenceIndex 即 ui_back_exit_direction 的持久化值。 */
enum class BackExitDirection(val preferenceIndex: Int) {
    /** 跟随手势起点：左边缘起手向右退，右边缘起手向左退。 */
    FollowGesture(0),
    AlwaysRight(1),
    AlwaysLeft(2),
    ;

    companion object {
        fun fromPreferenceIndex(index: Int): BackExitDirection =
            entries.getOrElse(index) { FollowGesture }
    }
}

/**
 * 按档位构造 NavDisplay 的转场：push 始终沿用 Miuix 默认，只有 pop 路径换实现。
 * 各路由的滑动返回方向由 `MainActivity` 里的 `entry(swipeDismiss = ...)` 独立控制。
 */
fun milletNavTransition(
    mode: BackAnimationMode,
    exitDirection: BackExitDirection,
): NavTransition = when (mode) {
    BackAnimationMode.Miuix -> NavTransitions.MiuixDefault
    BackAnimationMode.None -> instantNavTransition()
    BackAnimationMode.Scale -> scaleNavTransition(exitDirection)
}

private val InstantMotion = NavMotion(
    commit = NavSettleSpec.Tween(durationMillis = 1, easing = NavProgrammaticEasing),
    cancel = NavSettleSpec.Tween(durationMillis = 1, easing = NavProgrammaticEasing),
    programmatic = NavTransitions.MiuixDefault.motion.programmatic,
)

private fun instantNavTransition(): NavTransition {
    val pop = navGraphicsTransition(
        opaqueDepth = 1f,
        motion = InstantMotion,
    ) {
        // 恒等变换：返回时不跟随手势位移，松手后 1ms 完成切换。
    }
    return navDirectionalTransition(
        push = NavTransitions.MiuixDefault,
        pop = pop,
        predictivePop = pop,
    )
}

private val ScaleExitMotion = NavMotion(
    commit = NavSettleSpec.Tween(durationMillis = 200, easing = FastOutSlowInEasing),
    cancel = NavSettleSpec.Spring(stiffness = 1500f),
    programmatic = NavTransitions.MiuixDefault.motion.programmatic,
)

private fun scaleNavTransition(
    exitDirection: BackExitDirection,
): NavTransition {
    val pop = navGraphicsTransition(
        opaqueDepth = 1f,
        motion = ScaleExitMotion,
        scrim = { scope ->
            when {
                scope.settle?.phase == NavSettlePhase.Commit ->
                    (1f - (scope.settle?.elapsedMillis ?: 0f) / 200f).coerceIn(0f, 1f)

                scope.gesture != null -> 1f

                else -> scope.relativeDepth.coerceIn(0f, 1f)
            }
        },
    ) { scope ->
        val depth = scope.relativeDepth
        val widthPx = scope.layoutSize.width.toFloat()
        val heightPx = scope.layoutSize.height.toFloat()
        val gesture = scope.gesture
        val sign = exitDirectionSign(exitDirection, scope)
        val committing = scope.settle?.phase == NavSettlePhase.Commit
        val cancelling = scope.settle?.phase == NavSettlePhase.Cancel
        val outgoingCommit = scope.role == NavRole.Outgoing && committing && gesture != null
        if (depth <= 0f) {
            val progress = (1f + depth).coerceIn(0f, 1f)
            val pageScale = if (outgoingCommit) {
                val releaseProgress = (1f - gesture.progress).coerceAtLeast(0.01f)
                val post = (1f - progress / releaseProgress).coerceIn(0f, 1f)
                val releaseEasedProgress = shapedTopProgress(releaseProgress, gesture)
                val committedScale = 0.85f + (1f - 0.85f) * releaseEasedProgress
                committedScale + (0.85f - committedScale) * post
            } else {
                val easedProgress = shapedTopProgress(progress, gesture)
                0.85f + (1f - 0.85f) * easedProgress
            }
            val pivotX = if (gesture == null || gesture.swipeEdge == NavSwipeEdge.Left) 0.8f else 0.2f
            val pivotY = gesturePivotY(gesture, heightPx)
            scaleX = snapScaleToPixelExtent(pageScale, widthPx)
            scaleY = scaleX
            transformOrigin = TransformOrigin(
                pivotFractionX = pivotX,
                pivotFractionY = pivotY,
            )
            val rawTranslationX = if (gesture != null && (scope.settle == null || cancelling)) {
                0f
            } else if (outgoingCommit) {
                val releaseProgress = (1f - gesture.progress).coerceAtLeast(0.01f)
                val post = (1f - progress / releaseProgress).coerceIn(0f, 1f)
                sign * post * widthPx
            } else {
                sign * (1f - progress) * widthPx
            }
            translationX = snapTranslationToPixelEdge(
                translation = rawTranslationX,
                scale = scaleX,
                extent = widthPx,
                pivotFraction = pivotX,
            )
            translationY = snapTranslationToPixelEdge(
                translation = 0f,
                scale = scaleY,
                extent = heightPx,
                pivotFraction = pivotY,
            )
        }
    }
    return navDirectionalTransition(
        push = NavTransitions.MiuixDefault,
        pop = pop,
        predictivePop = pop,
    )
}

private val BackGestureEasing = CubicBezierEasing(0.1f, 0.1f, 0f, 1f)

private fun shapedTopProgress(progress: Float, gesture: NavGesture?): Float = if (gesture == null) {
    progress
} else {
    1f - BackGestureEasing.transform((1f - progress).coerceIn(0f, 1f))
}

private fun exitDirectionSign(
    direction: BackExitDirection,
    scope: NavTransitionScope,
): Float = when (direction) {
    BackExitDirection.FollowGesture ->
        if (scope.gesture == null || scope.gesture?.swipeEdge == NavSwipeEdge.Left) 1f else -1f

    BackExitDirection.AlwaysRight -> 1f

    BackExitDirection.AlwaysLeft -> -1f
}

private fun gesturePivotY(gesture: NavGesture?, height: Float): Float = if (gesture != null && height > 0f) {
    (gesture.touchY / height).coerceIn(0.1f, 0.9f)
} else {
    0.5f
}

private fun snapScaleToPixelExtent(scale: Float, extent: Float): Float =
    if (extent > 0f) (scale * extent).roundToInt() / extent else scale

private fun snapTranslationToPixelEdge(
    translation: Float,
    scale: Float,
    extent: Float,
    pivotFraction: Float = 0.5f,
): Float {
    if (extent <= 0f) return translation
    val scaledEdgeOffset = extent * pivotFraction * (1f - scale)
    return (translation + scaledEdgeOffset).roundToInt() - scaledEdgeOffset
}
