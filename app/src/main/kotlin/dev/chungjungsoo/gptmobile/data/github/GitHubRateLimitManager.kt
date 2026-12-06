package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.network.ProviderRetryPolicy
import io.ktor.http.Headers
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Tracks the latest GitHub rate-limit headers and exposes a compact snapshot to
 * diagnostics and agent tools. Scheduling stays cancellation-aware in callers.
 */
class GitHubRateLimitManager(private val clockMillis: () -> Long = System::currentTimeMillis) {
    data class Snapshot(
        val resource: String? = null,
        val limit: Long? = null,
        val remaining: Long? = null,
        val used: Long? = null,
        val resetEpochSeconds: Long? = null,
        val retryAfterSeconds: Long? = null,
        val observedAtMillis: Long = System.currentTimeMillis(),
        val retryAfterDeadlineMillis: Long? = null
    )

    @Volatile
    private var latest: Snapshot = Snapshot()
    private var latestRecorded = false
    private val resources = java.util.concurrent.ConcurrentHashMap<String, Snapshot>()

    private val secondaryUntil = java.util.concurrent.atomic.AtomicLong()
    fun cooldown(seconds: Long, nowMillis: Long = clockMillis()) {
        secondaryUntil.updateAndGet { maxOf(it, ProviderRetryPolicy.deadlineMillis(nowMillis, secondsToMillis(seconds))) }
    }

    @Synchronized
    fun record(headers: Headers, status: Int = 200, nowMillis: Long = clockMillis()) {
        val retryAfterMillis = ProviderRetryPolicy.retryAfterMillis(headers["Retry-After"].orEmpty(), nowMillis)
        val state = Snapshot(
            resource = headers["X-RateLimit-Resource"],
            limit = headers["X-RateLimit-Limit"]?.toLongOrNull(),
            remaining = headers["X-RateLimit-Remaining"]?.toLongOrNull(),
            used = headers["X-RateLimit-Used"]?.toLongOrNull(),
            resetEpochSeconds = headers["X-RateLimit-Reset"]?.toLongOrNull(),
            retryAfterSeconds = retryAfterMillis?.let(::ceilingSeconds),
            observedAtMillis = nowMillis,
            retryAfterDeadlineMillis = retryAfterMillis?.let { ProviderRetryPolicy.deadlineMillis(nowMillis, it) }
        )
        val retryDeadline = state.retryAfterDeadlineMillis
        if (retryDeadline != null) {
            secondaryUntil.updateAndGet { maxOf(it, retryDeadline) }
        } else if (status == 429) {
            cooldown(60, nowMillis)
        }
        if (!latestRecorded || nowMillis >= latest.observedAtMillis) {
            latest = state
            latestRecorded = true
        }
        val resource = state.resource ?: "core"
        val previous = resources[resource]
        // An older observation or incomplete quota header cannot erase a
        // still-active resource reset. Retry-After is independently retained
        // by the shared deadline, even when the response has no quota fields.
        if (previous == null || nowMillis >= previous.observedAtMillis) {
            val incompleteQuota = if (previous == null) {
                false
            } else {
                val missingRemaining = state.remaining == null && previous.remaining != null
                val missingReset = state.remaining == 0L &&
                    previous.remaining == 0L &&
                    state.resetEpochSeconds == null
                missingRemaining || missingReset
            }
            if (!incompleteQuota && (state.remaining != null || retryDeadline != null)) {
                resources[resource] = state
            }
        }
    }

    fun requireAvailable(resource: String = "core") = requireAvailableAtMillis(resource, clockMillis())

    /** Retain the explicit epoch-second API used by callers with a recorded observation. */
    fun requireAvailable(resource: String = "core", nowEpochSeconds: Long) = requireAvailableAtMillis(resource, secondsToMillis(nowEpochSeconds))

    private fun requireAvailableAtMillis(resource: String, nowMillis: Long) {
        val secondaryDeadline = secondaryUntil.get()
        val secondaryDelay = ProviderRetryPolicy.remainingMillis(secondaryDeadline, nowMillis)
        val state = resources[resource]
        val retryAfterDeadline = retryAfterDeadline(state)
        val resetDeadline = resetDeadline(state)
        val retryAfterDelay = ProviderRetryPolicy.remainingMillis(retryAfterDeadline, nowMillis)
        val resetDelay = ProviderRetryPolicy.remainingMillis(resetDeadline, nowMillis)
        val resourceDeadline = maxOf(retryAfterDeadline, resetDeadline)
        val delayMillis = ProviderRetryPolicy.remainingMillis(resourceDeadline, nowMillis)
        // Compare the original absolute deadlines, not rounded waits. Receipts
        // must retain the server's reset even when checked between whole seconds.
        if (secondaryDelay > 0L && secondaryDeadline >= resourceDeadline) {
            throw GitHubCooldownActive(
                GitHubCooldownActive.resource(resource),
                GitHubCooldownActive.Basis.SECONDARY_DEADLINE,
                secondaryDelay,
                secondaryDeadline
            )
        }
        if (delayMillis > 0L) {
            throw GitHubCooldownActive(
                GitHubCooldownActive.resource(resource),
                when {
                    retryAfterDelay > 0 && resetDelay > 0 -> GitHubCooldownActive.Basis.RESOURCE_RESET_AND_RETRY_AFTER
                    retryAfterDelay > 0 -> GitHubCooldownActive.Basis.RESOURCE_RETRY_AFTER
                    else -> GitHubCooldownActive.Basis.RESOURCE_RESET
                },
                delayMillis,
                resourceDeadline,
                state?.observedAtMillis,
                state?.remaining
            )
        }
    }

    fun snapshot(): Snapshot = latest

    /** Aggregate diagnostic view; per-resource admission remains independent. */
    fun shouldBackOff(): Boolean = retryDelayMillis() > 0L

    fun shouldBackOff(nowEpochSeconds: Long): Boolean = retryDelayMillis(nowEpochSeconds) > 0L

    fun retryDelayMillis(): Long = aggregateDelay(clockMillis())

    fun retryDelayMillis(nowEpochSeconds: Long): Long = aggregateDelay(secondsToMillis(nowEpochSeconds))

    private fun aggregateDelay(nowMillis: Long): Long {
        val resourceDeadline = resources.values.maxOfOrNull { maxOf(resetDeadline(it), retryAfterDeadline(it)) } ?: 0L
        return ProviderRetryPolicy.remainingMillis(maxOf(secondaryUntil.get(), resourceDeadline), nowMillis)
    }

    private fun retryAfterDeadline(state: Snapshot?): Long = state?.retryAfterDeadlineMillis
        ?: state?.retryAfterSeconds?.let { ProviderRetryPolicy.deadlineMillis(state.observedAtMillis, secondsToMillis(it)) }
        ?: 0L

    private fun resetDeadline(state: Snapshot?): Long = if (state?.remaining == 0L) {
        state.resetEpochSeconds?.let(::secondsToMillis) ?: 0L
    } else {
        0L
    }

    private fun secondsToMillis(seconds: Long): Long = when {
        seconds <= 0 -> 0
        seconds > Long.MAX_VALUE / 1000 -> Long.MAX_VALUE
        else -> seconds * 1000
    }
    private fun ceilingSeconds(millis: Long): Long = millis / 1000 + if (millis % 1000 == 0L) 0 else 1

    fun toJson(): JsonObject = buildJsonObject {
        val state = latest
        state.resource?.let { put("resource", it) }
        state.limit?.let { put("limit", it) }
        state.remaining?.let { put("remaining", it) }
        state.used?.let { put("used", it) }
        state.resetEpochSeconds?.let { put("reset_epoch_seconds", it) }
        state.retryAfterSeconds?.let { put("retry_after_seconds", it) }
        put("backoff_recommended", JsonPrimitive(shouldBackOff()))
        put("secondary_until_ms", secondaryUntil.get())
        put(
            "resources",
            JsonObject(
                resources.mapValues { (_, value) ->
                    buildJsonObject {
                        value.remaining?.let { put("remaining", it) }
                        value.resetEpochSeconds?.let { put("reset_epoch_seconds", it) }
                    }
                }
            )
        )
    }
}
