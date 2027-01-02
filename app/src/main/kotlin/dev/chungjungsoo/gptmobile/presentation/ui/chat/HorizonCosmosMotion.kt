package dev.chungjungsoo.gptmobile.presentation.ui.chat

import kotlin.math.exp

/** Draw-time phase: slowing a delivered cosmos never restarts or reverses its orbit. */
internal class HorizonCosmosMotion {
    private var previousMillis: Long? = null
    private var cycleMillis = 0.0
    private var speed = 1.0

    fun phase(millis: Long, generating: Boolean, animated: Boolean): Float {
        val target = if (generating) 1.0 else IDLE_SPEED
        val previous = previousMillis
        val current = maxOf(millis, previous ?: 0L)
        previousMillis = current
        if (previous == null) {
            speed = target
        } else if (animated) {
            val elapsed = (current - previous).toDouble()
            val decay = exp(-elapsed / SETTLE_MILLIS)
            // Integrate the easing curve, rather than multiplying by its endpoint speed.
            val travel = target * elapsed + (speed - target) * SETTLE_MILLIS * (1.0 - decay)
            cycleMillis = (cycleMillis + travel) % CYCLE_MILLIS
            speed = target + (speed - target) * decay
        }
        return (cycleMillis / CYCLE_MILLIS).toFloat()
    }

    private companion object {
        const val CYCLE_MILLIS = 8_000.0
        const val IDLE_SPEED = .125
        const val SETTLE_MILLIS = 650.0
    }
}
