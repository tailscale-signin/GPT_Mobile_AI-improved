package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.CancellationException

/** Repeated callers share each chat/surface cadence; explicit reads never enter this owner. */
internal class GatewayVisibleObservationCadence(
    private val conditions: () -> GatewayObservationPolicy.Decision,
    private val monotonicMillis: () -> Long = { System.nanoTime() / 1_000_000 }
) {
    private class Attempt(val startedAt: Long, var running: Boolean = true, var failed: Boolean = false)
    private val attempts = linkedMapOf<Pair<Int, Boolean>, Attempt>()

    suspend fun observe(chatId: Int, active: Boolean, conversation: Boolean = false, read: suspend () -> GatewayObservationPolicy.Observation): GatewayObservationPolicy.Observation {
        val decision = conditions()
        if (!decision.allowed) return GatewayObservationPolicy.deferred(decision.reason)
        val now = monotonicMillis()
        val key = chatId to conversation
        val interval = GatewayObservationPolicy.visibleInterval(GatewayObservationPolicy.Observation(GatewayObservationPolicy.Status.OBSERVED, decision.nextCheckMillis, decision.reason), active)
        var deferred: GatewayObservationPolicy.Observation? = null
        val attempt = synchronized(attempts) {
            val previous = attempts[key]
            when {
                previous?.running == true -> deferred = GatewayObservationPolicy.deferred(GatewayObservationPolicy.Reason.OBSERVER_ACTIVE)
                previous != null -> {
                    val remaining = maxOf(interval, if (previous.failed) 30_000L else 0L) - (now - previous.startedAt).coerceAtLeast(0)
                    if (remaining > 0) deferred = GatewayObservationPolicy.Observation(GatewayObservationPolicy.Status.DEFERRED, remaining, GatewayObservationPolicy.Reason.CADENCE)
                }
            }
            if (deferred != null) {
                null
            } else {
                Attempt(now).also {
                    attempts.remove(key)
                    attempts[key] = it
                    while (attempts.size > 256) {
                        val oldest = attempts.entries.firstOrNull { !it.value.running }?.key ?: break
                        attempts.remove(oldest)
                    }
                }
            }
        }
        deferred?.let { return it }
        try {
            val result = read()
            synchronized(attempts) {
                attempt?.running = false
                attempt?.failed = result.status == GatewayObservationPolicy.Status.FAILED
            }
            return result
        } catch (cancelled: CancellationException) {
            synchronized(attempts) { if (attempts[key] === attempt) attempts.remove(key) }
            throw cancelled
        } catch (failure: Exception) {
            synchronized(attempts) {
                attempt?.running = false
                attempt?.failed = true
            }
            return GatewayObservationPolicy.Observation(GatewayObservationPolicy.Status.FAILED, 30_000L, decision.reason, failure = failure)
        }
    }
}
