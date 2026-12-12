package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** One bounded passive slice shared by process recovery and WorkManager. No submission port exists. */
internal class GatewayEngineeringObserver(
    private val conditions: () -> GatewayObservationPolicy.Decision,
    private val pendingRequests: suspend () -> List<String>,
    private val select: suspend (List<String>, Int) -> List<String>,
    private val observe: suspend (String, Int) -> Unit,
    private val attempted: suspend (String) -> Unit,
    private val monotonicMillis: () -> Long = { System.nanoTime() / 1_000_000 }
) {
    private val active = Mutex()

    suspend fun synchronize(
        pending: (suspend () -> List<String>)? = null,
        followUp: (suspend () -> Unit)? = null
    ): GatewayObservationPolicy.Observation {
        if (!active.tryLock()) return GatewayObservationPolicy.deferred(GatewayObservationPolicy.Reason.OBSERVER_ACTIVE)
        try {
            val requests = (pending ?: pendingRequests)().distinct()
            if (requests.isEmpty() && followUp == null) return GatewayObservationPolicy.Observation(GatewayObservationPolicy.Status.IDLE, GatewayObservationPolicy.NORMAL_INTERVAL_MILLIS)
            val initial = conditions()
            if (!initial.allowed) return GatewayObservationPolicy.deferred(initial.reason)
            var current = initial
            var count = 0
            var failed = false
            var deferred = false
            var firstFailure: Exception? = null
            val startedAt = monotonicMillis()
            val finished = withTimeoutOrNull(initial.sliceMillis) {
                val selected = select(requests, initial.maxJobs)
                for (requestId in selected) {
                    current = conditions()
                    if (!current.allowed) {
                        deferred = true
                        break
                    }
                    if (count >= current.maxJobs) break
                    val remaining = minOf(initial.sliceMillis, current.sliceMillis) - (monotonicMillis() - startedAt).coerceAtLeast(0)
                    if (remaining <= 0) {
                        if (!failed) deferred = true
                        break
                    }
                    try {
                        count++
                        val requestMillis = if (selected.size > 1) minOf(remaining, MULTI_REQUEST_MILLIS) else remaining
                        if (withTimeoutOrNull(requestMillis) {
                                observe(requestId, minOf(initial.maxPages, current.maxPages))
                                true
                            } != true
                        ) {
                            failed = true
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        failed = true
                        if (firstFailure == null) firstFailure = failure
                    } finally {
                        // Failed or cancelled reads must not starve another saved Gateway.
                        withContext(NonCancellable) { attempted(requestId) }
                    }
                }
                if (followUp != null && !deferred) {
                    current = conditions()
                    val remaining = minOf(initial.sliceMillis, current.sliceMillis) - (monotonicMillis() - startedAt).coerceAtLeast(0)
                    if (!current.allowed || remaining <= 0) {
                        if (!current.allowed || !failed) deferred = true
                    } else {
                        try {
                            if (withTimeoutOrNull(remaining) {
                                    followUp()
                                    true
                                } != true
                            ) {
                                failed = true
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            failed = true
                            if (firstFailure == null) firstFailure = failure
                        }
                    }
                }
                true
            } == true
            val status = when {
                deferred -> GatewayObservationPolicy.Status.DEFERRED
                failed || !finished -> GatewayObservationPolicy.Status.FAILED
                else -> GatewayObservationPolicy.Status.OBSERVED
            }
            return GatewayObservationPolicy.Observation(status, maxOf(initial.nextCheckMillis, current.nextCheckMillis), current.reason, count, firstFailure)
        } finally {
            active.unlock()
        }
    }

    private companion object {
        // Preserve the total resource slice while allowing other registered
        // instances to progress after an unavailable Gateway exhausts its read.
        const val MULTI_REQUEST_MILLIS = 8_000L
    }
}
