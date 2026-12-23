package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.network.NetworkFailureKind
import dev.chungjungsoo.gptmobile.data.network.isLocalPrivacyPolicyRejection
import dev.chungjungsoo.gptmobile.data.network.networkFailureKind
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Credential-local transient-failure admission; one recovery probe after a bounded cooldown. */
internal class GitHubRequestCircuit(
    private val threshold: Int = 3,
    private val cooldownMillis: Long = 30_000,
    private val now: () -> Long = { System.nanoTime() / 1_000_000L }
) {
    init {
        require(threshold > 0 && cooldownMillis > 0)
    }
    data class Permit(val generation: Long, val probe: Boolean)
    class Open(val retryAfterMs: Long) : IllegalStateException("GITHUB_CIRCUIT_OPEN: GitHub transport is cooling down; retryAfterMs=$retryAfterMs. No request was dispatched.")

    private var generation = 0L
    private var failures = 0

    // Cooldowns are elapsed durations, not wall-clock dates. A nullable start
    // also permits zero and negative monotonic clock readings.
    private var openedAt: Long? = null
    private var probing = false

    @Synchronized fun admit(readOnly: Boolean = true): Permit {
        if (openedAt == null) return Permit(generation, false)
        val remaining = retryAfterMillis()
        if (remaining > 0 || probing || !readOnly) throw Open(maxOf(1000, remaining))
        generation++
        probing = true
        return Permit(generation, true)
    }

    @Synchronized fun succeeded(permit: Permit) {
        if (permit.generation != generation || permit.probe && !probing) return
        if (permit.probe) generation++
        failures = 0
        openedAt = null
        probing = false
    }

    @Synchronized fun failed(permit: Permit, failure: Throwable, countFailure: Boolean = true) {
        if (permit.generation != generation || permit.probe && !probing) return
        if (failure is CancellationException) {
            if (permit.probe) probing = false
            return
        }
        val transient = !failure.isLocalPrivacyPolicyRejection() &&
            failure is IOException &&
            // A failed name lookup describes the phone's connection, not GitHub's health.
            networkFailureKind(failure) !in setOf(NetworkFailureKind.TLS, NetworkFailureKind.CANCELLED, NetworkFailureKind.DNS) &&
            (failure !is GitHubReadRetry.HttpFailure || GitHubReadRetry.transientStatus(failure.status))
        if (!transient) {
            // Only an observed HTTP response proves reachability. Local validation,
            // cancellation and TLS failures must neither trip nor heal the circuit.
            if (failure is GitHubReadRetry.HttpFailure || failure is GitHubRequestRejected && failure.status in 400..499 && failure.status != 408) {
                succeeded(permit)
            } else if (permit.probe) {
                probing = false
            }
            return
        }
        // A retry loop may make several physical attempts for one immutable read.
        // Count that logical read once. A failed half-open probe always reopens the
        // circuit because it is the circuit's dedicated recovery observation.
        if (!countFailure && !permit.probe) return
        failures++
        if (permit.probe || failures >= threshold) {
            openedAt = now()
            probing = false
            generation++
        }
    }

    @Synchronized fun retryAfterMillis(): Long {
        val started = openedAt ?: return 0L
        val elapsed = (now() - started).coerceIn(0L, cooldownMillis)
        return cooldownMillis - elapsed
    }

    @Synchronized fun metrics() = buildJsonObject {
        put(
            "state",
            if (openedAt == null) {
                "CLOSED"
            } else if (probing) {
                "HALF_OPEN"
            } else {
                "OPEN"
            }
        )
        put("consecutive_transient_failures", failures)
        put("retry_after_ms", retryAfterMillis())
        put("probe_in_flight", probing)
    }
}
