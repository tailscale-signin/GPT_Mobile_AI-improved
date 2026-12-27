package dev.chungjungsoo.gptmobile.presentation

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** One process-wide signal. Only optional work waits for UI, never the other way round. */
internal class StartupDisplay {
    private val drawn = CompletableDeferred<Unit>()

    fun onDrawn() {
        drawn.complete(Unit)
    }

    suspend fun awaitIfVisible(visible: Boolean) {
        if (!visible || drawn.isCompleted) return
        // Setup, migration, deep links and interrupted activities can have no draw report.
        // Give those routes a bounded head start, then release all optional observers.
        if (withTimeoutOrNull(2_000L) { drawn.await() } == null) drawn.complete(Unit)
    }
}
