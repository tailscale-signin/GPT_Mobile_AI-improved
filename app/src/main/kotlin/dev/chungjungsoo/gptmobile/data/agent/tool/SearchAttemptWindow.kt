package dev.chungjungsoo.gptmobile.data.agent.tool

/** Divide only the remaining foreground search time. Never extend either deadline. */
internal object SearchAttemptWindow {
    fun millis(remaining: Long, engineLimit: Long, hasBackup: Boolean, instant: Boolean, observedLatency: Long?): Long {
        val available = remaining.coerceAtLeast(0)
        val ceiling = minOf(available, engineLimit.coerceAtLeast(0))
        if (!hasBackup || available < 600L) return ceiling
        // An unknown Instant route must leave a usable window for the next
        // authorized provider. A single eligible route still gets all remaining time.
        val reserve = if (instant && observedLatency == null) available / 2 else (available / 3).coerceAtMost(3_000L)
        val preferred = if (instant) {
            (observedLatency?.coerceIn(450L, 1_000L)?.times(2L) ?: 2_000L)
        } else {
            engineLimit
        }
        return minOf(ceiling, available - reserve, preferred)
    }
}
