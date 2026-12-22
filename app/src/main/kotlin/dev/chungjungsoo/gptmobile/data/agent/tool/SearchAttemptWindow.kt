package dev.chungjungsoo.gptmobile.data.agent.tool

/** Divide only the remaining foreground search time. Never extend either deadline. */
internal object SearchAttemptWindow {
    fun millis(remaining: Long, engineLimit: Long, hasBackup: Boolean, instant: Boolean, observedLatency: Long?): Long {
        val available = remaining.coerceAtLeast(0)
        val ceiling = minOf(available, engineLimit.coerceAtLeast(0))
        if (!hasBackup || available < 600L) return ceiling
        val reserve = (available / 3).coerceAtMost(3_000L)
        val preferred = if (instant) {
            (observedLatency?.coerceIn(450L, 1_000L)?.times(2L) ?: 2_000L)
        } else {
            engineLimit
        }
        return minOf(ceiling, available - reserve, preferred)
    }
}
