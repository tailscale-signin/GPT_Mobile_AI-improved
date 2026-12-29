package dev.chungjungsoo.gptmobile.presentation.ui.chat

/**
 * A stop belongs to the gesture that reached it, including any inertial tail.
 * A new drag must start at that stop and actually move toward history to cross it.
 * Automatic positioning, taps and direction changes cannot unlock the boundary.
 */
internal class ChatPromptBoundary {
    private var stopped = false
    private var canCross = false
    private var crossing = false
    private var lastInputMillis: Long? = null

    fun beginGesture() {
        canCross = stopped
        crossing = false
    }

    fun recordInput(pointerActive: Boolean, nowMillis: Long) {
        // A wheel has no down/up pair. Keep closely spaced ticks in the same gesture.
        val previous = lastInputMillis
        if (!pointerActive && (previous == null || nowMillis - previous > 200L)) beginGesture()
        lastInputMillis = nowMillis
    }

    /** Return only the excess to consume. Positive deltas move toward older turns. */
    fun consume(delta: Float, distancePx: Int, userInput: Boolean): Float {
        if (!delta.isFinite() || delta == 0f) return 0f
        if (distancePx != 0 || delta < 0f) {
            stopped = false
            canCross = false
            crossing = false
        }
        if (delta < 0f || distancePx < 0 || crossing) return 0f
        if (canCross && userInput) {
            crossing = true
            stopped = false
            canCross = false
            return 0f
        }
        if (delta < distancePx) return 0f
        reachedPrompt()
        return delta - distancePx
    }

    fun reachedPrompt() {
        stopped = true
    }

    fun stopFling(velocity: Float): Boolean = velocity > 0f && stopped && !crossing
}
