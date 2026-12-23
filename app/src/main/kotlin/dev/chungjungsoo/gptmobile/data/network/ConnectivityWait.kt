package dev.chungjungsoo.gptmobile.data.network

import kotlinx.coroutines.delay

/**
 * A failed name lookup never leaves the phone, so an immediate second try usually fails the same way.
 * Wait for Android to report a new or newly working network and continue the moment it does.
 */
internal object ConnectivityWait {
    private const val POLL_MILLIS = 250L
    private const val SETTLE_MILLIS = 500L

    /** True when a usable network appeared before the caller's bound, false when the full wait passed. */
    suspend fun untilChanged(
        maximumMillis: Long,
        from: NetworkFailureSnapshot = DeviceNetworkDiagnostics.episodes.current(),
        current: () -> NetworkFailureSnapshot = DeviceNetworkDiagnostics.episodes::current
    ): Boolean {
        var waited = 0L
        while (waited < maximumMillis) {
            val step = minOf(POLL_MILLIS, maximumMillis - waited)
            delay(step)
            waited += step
            val now = current()
            if (now.changeId != from.changeId && now.validation == "VALIDATED") {
                // The resolver can lag the network callback by a moment.
                delay(minOf(SETTLE_MILLIS, maximumMillis - waited))
                return true
            }
        }
        return false
    }

    fun offline(snapshot: NetworkFailureSnapshot = DeviceNetworkDiagnostics.episodes.current()): Boolean = snapshot.validation == "DISCONNECTED"
}
