package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

/** Restores observation after startup/sleep; accepted Gateway work remains the sole execution owner. */
internal class GatewayEngineeringRecoveryObserver(
    scope: CoroutineScope,
    private val awaitReady: suspend () -> Unit,
    private val restorePeriodic: suspend () -> Unit,
    private val observe: suspend () -> GatewayObservationPolicy.Observation,
    private val onFailure: (Exception) -> Unit = {}
) {
    private val routeAvailable = MutableStateFlow(false)
    private val wakeups = Channel<Unit>(Channel.CONFLATED)

    init {
        scope.launch {
            awaitReady()
            wakeups.trySend(Unit)
            for (ignored in wakeups) {
                var failures = 0
                while (true) {
                    val result = try {
                        // Restore a missing/cancelled periodic registration even while offline.
                        val registrationFailed = try {
                            withTimeoutOrNull(10_000L) { restorePeriodic() }
                                ?: error("Timed out restoring periodic Gateway observation")
                            false
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            // A WorkManager outage must not prevent a read of an already accepted job.
                            onFailure(failure)
                            true
                        }
                        val observed = if (routeAvailable.value) whileRouteAvailable() else null
                        if (registrationFailed && (observed == null || !observed.pending)) {
                            GatewayObservationPolicy.Observation(GatewayObservationPolicy.Status.FAILED, GatewayObservationPolicy.NORMAL_INTERVAL_MILLIS)
                        } else {
                            observed ?: break
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        onFailure(failure)
                        GatewayObservationPolicy.Observation(GatewayObservationPolicy.Status.FAILED, GatewayObservationPolicy.NORMAL_INTERVAL_MILLIS)
                    }
                    if (!result.pending) break
                    // Wakeups received during a read share that observation. A later
                    // foreground or route event can interrupt the following cadence wait.
                    wakeups.tryReceive()
                    failures = if (result.status == GatewayObservationPolicy.Status.FAILED) failures + 1 else 0
                    if (failures >= GatewayObservationPolicy.MAX_IMMEDIATE_RETRIES) break
                    withTimeoutOrNull(result.nextCheckMillis) { wakeups.receive() }
                }
            }
        }
    }

    fun routeChanged(available: Boolean) {
        routeAvailable.value = available
        wake()
    }

    fun wake() {
        wakeups.trySend(Unit)
    }

    private suspend fun whileRouteAvailable(): GatewayObservationPolicy.Observation? = coroutineScope {
        if (!routeAvailable.value) return@coroutineScope null
        val disconnected = async(start = CoroutineStart.UNDISPATCHED) { routeAvailable.first { !it } }
        val read = async { if (routeAvailable.value) observe() else null }
        try {
            select {
                disconnected.onAwait { null }
                read.onAwait { it }
            }
        } finally {
            read.cancel()
            disconnected.cancel()
        }
    }
}
