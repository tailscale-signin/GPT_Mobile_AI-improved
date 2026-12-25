package dev.chungjungsoo.gptmobile.data.retrieval

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

internal enum class RetrievalGatewayState { LOCAL_GUARD_CONFIRMED, LOCAL_GUARD_UNAVAILABLE, CAPABILITY_UNAVAILABLE, CAPABILITY_TIMEOUT }

/** Failed probes stop for the turn; successful admission uses the API's own fresh, coalesced cache. */
internal class RetrievalGatewayReadiness(private val timeoutMillis: Long = 1_000) {
    private val lock = Mutex()
    private val observations = linkedMapOf<String, RetrievalGatewayState>()

    suspend fun observe(revision: String, probe: suspend () -> Boolean): RetrievalGatewayState = lock.withLock {
        observations[revision]?.let { return@withLock it }
        val state = try {
            withTimeoutOrNull(timeoutMillis) {
                if (probe()) RetrievalGatewayState.LOCAL_GUARD_CONFIRMED else RetrievalGatewayState.LOCAL_GUARD_UNAVAILABLE
            } ?: RetrievalGatewayState.CAPABILITY_TIMEOUT
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            RetrievalGatewayState.CAPABILITY_UNAVAILABLE
        }
        // The Gateway API owns positive freshness and runtime/network invalidation.
        // Memoizing a success here would silently extend its local-only guard TTL.
        if (state != RetrievalGatewayState.LOCAL_GUARD_CONFIRMED) observations[revision] = state
        state
    }
}
