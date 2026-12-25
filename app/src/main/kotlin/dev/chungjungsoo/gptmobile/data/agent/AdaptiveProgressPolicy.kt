package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.Serializable

@Serializable
data class ProgressDeadlineSettings(
    val firstProgressMillis: Long? = null,
    val meaningfulIdleMillis: Long? = null,
    val queueMillis: Long? = null,
    val loadMillis: Long? = null,
    val roundDeadlineMillis: Long? = null,
    val adaptiveFirstProgress: Boolean = true,
    val connectMillis: Long? = null
) {
    init {
        require(listOfNotNull(firstProgressMillis, meaningfulIdleMillis, queueMillis, loadMillis, roundDeadlineMillis, connectMillis).all { it > 0 })
    }
}

@Serializable
enum class ObservedProgressStage { WAITING_FOR_MODEL, QUEUED, LOADING, PREFILL, REASONING, ANSWER, TOOL }

@Serializable
data class ProgressDeadlineOutcome(
    val deadline: String,
    val stage: ObservedProgressStage,
    val elapsedMillis: Long,
    val lastProgressAgeMillis: Long,
    val visibleOutputObserved: Boolean,
    val completedToolTransitions: Int,
    val savedWorkStatus: String = "PERSISTENCE_UNVERIFIED",
    val cleanup: String = "CANCELLATION_REQUESTED"
)

/** Bounded observations are keyed by the admitted runtime, role, policy and prompt-size bucket. */
internal class AdaptiveProgressHistory(private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L }) {
    private data class Sample(val observedAtMillis: Long, val firstProgressMillis: Long)

    private val observations = linkedMapOf<String, ArrayDeque<Sample>>()
    private val recordedAttempts = linkedMapOf<String, Long>()

    private fun pruneExpired(now: Long) {
        recordedAttempts.entries.removeAll { now - it.value !in 0 until SAMPLE_LIFETIME_MILLIS }
        val cohorts = observations.values.iterator()
        while (cohorts.hasNext()) {
            val samples = cohorts.next()
            samples.removeAll { now - it.observedAtMillis !in 0 until SAMPLE_LIFETIME_MILLIS }
            if (samples.isEmpty()) cohorts.remove()
        }
    }

    @Synchronized
    fun record(key: String, firstProgressMillis: Long, attemptIdentity: String) {
        if (firstProgressMillis <= 0 || attemptIdentity.isBlank()) return
        val now = nowMillis()
        pruneExpired(now)
        // A replay under another dispatch owner is still the same physical measurement.
        // Fail closed at capacity instead of evicting an unexpired replay fence.
        if (attemptIdentity in recordedAttempts || recordedAttempts.size >= MAX_RECORDED_ATTEMPTS) return
        recordedAttempts[attemptIdentity] = now
        // Evict the least recently observed cohort, not an active cohort created long ago.
        val samples = observations.remove(key) ?: ArrayDeque<Sample>()
        observations[key] = samples
        samples.add(Sample(now, firstProgressMillis))
        while (samples.size > 8) samples.removeFirst()
        while (observations.size > 128) observations.remove(observations.keys.first())
    }

    @Synchronized
    fun firstProgressMillis(key: String?, fallback: Long, settings: ProgressDeadlineSettings): Long {
        settings.firstProgressMillis?.let { return it }
        if (!settings.adaptiveFirstProgress || key == null) return fallback
        pruneExpired(nowMillis())
        val samples = observations[key] ?: return fallback
        if (samples.size < 3) return fallback
        val observed = samples.maxOf { it.firstProgressMillis }.coerceAtMost(450_000L) * 2
        // Observations may extend the conservative default, never shorten it or create an infinite wait.
        return maxOf(fallback, observed.coerceAtMost(900_000L))
    }

    companion object {
        // A stale runtime observation cannot keep extending the watchdog indefinitely.
        private const val SAMPLE_LIFETIME_MILLIS = 30 * 60 * 1000L
        private const val MAX_RECORDED_ATTEMPTS = 4096
        val shared = AdaptiveProgressHistory()
    }
}
