package dev.chungjungsoo.gptmobile.presentation.ui.chat

import kotlin.math.exp

/**
 * The glide that keeps new text in view. It behaves like a critically damped spring: the speed changes gradually,
 * never overshoots and never reverses. Text that arrives during the glide only moves the target, so there is no
 * queue to fall behind and no animation to restart.
 */
internal class ChatFollowMotion {
    /** Pixels per second. */
    var velocity = 0f
        private set

    /** Returns how far to scroll now. The result is never negative and never more than [distance]. */
    fun advance(distance: Float, viewport: Float, elapsedNanos: Long): Float {
        if (!viewport.isFinite() || viewport <= 0f || !distance.isFinite() || distance <= 0f || elapsedNanos <= 0L) {
            rest()
            return 0f
        }
        // After a dropped frame, continue at the same pace. Catching up on lost time would show as a leap.
        val seconds = elapsedNanos.coerceAtMost(MAX_FRAME_NANOS) / 1_000_000_000f
        // One line glides gently. The further the end is, the firmer the pull, so fast replies stay on screen.
        val pull = PULL_PER_SECOND * (1f + distance / (viewport * NEAR_FRACTION).coerceAtLeast(1f)).coerceAtMost(MAX_PULL)
        // A lazy-list estimate may include many unseen turns. Bound velocity before integrating
        // so a single large change cannot fling the reader several screens ahead.
        val target = minOf(distance, viewport)
        val approach = pull * target - velocity
        val decay = exp(-pull * seconds)
        val remaining = (target + approach * seconds) * decay
        if (remaining <= 0f) {
            rest()
            return target
        }
        velocity = ((velocity + pull * approach * seconds) * decay).coerceAtLeast(0f)
        return (target - remaining).coerceIn(0f, target)
    }

    fun rest() {
        velocity = 0f
    }

    private companion object {
        const val PULL_PER_SECOND = 4.5f
        const val MAX_PULL = 4f
        const val NEAR_FRACTION = 0.35f
        const val MAX_FRAME_NANOS = 34_000_000L
    }
}
