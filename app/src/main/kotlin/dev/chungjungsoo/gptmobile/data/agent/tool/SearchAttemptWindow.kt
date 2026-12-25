package dev.chungjungsoo.gptmobile.data.agent.tool

/** Divide only the remaining foreground search time. Never extend either deadline. */
internal object SearchAttemptWindow {
    fun millis(remaining: Long, engineLimit: Long, hasBackup: Boolean, instant: Boolean, observedLatency: Long?): Long {
        val available = remaining.coerceAtLeast(0)
        val ceiling = minOf(available, engineLimit.coerceAtLeast(0))
        if (!hasBackup || available < 600L) return ceiling
        // A healthy cold provider may need a full 1.8s to establish a connection.
        // Leave 800ms for recovery on a fresh budget and split short windows.
        val reserve = if (instant && observedLatency == null) {
            minOf(available / 2, 800L)
        } else {
            (available / 3).coerceAtMost(3_000L)
        }
        val preferred = if (instant) {
            (observedLatency?.coerceIn(450L, 1_000L)?.times(2L) ?: 2_000L)
        } else {
            engineLimit
        }
        return minOf(ceiling, available - reserve, preferred)
    }

    /** How long Instant waits before asking a second provider. A normal reply never starts one. */
    fun backupDelayMillis(observedLatency: Long?): Long =
        observedLatency?.let { (it.coerceIn(0L, 10_000L) * 3 / 2).coerceIn(500L, 1_000L) } ?: 700L
}
