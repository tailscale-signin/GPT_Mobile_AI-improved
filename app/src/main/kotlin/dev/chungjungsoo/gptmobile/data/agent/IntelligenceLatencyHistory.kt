package dev.chungjungsoo.gptmobile.data.agent

/**
 * Advisory range of observed completed runs, not a deadline, a promise, or an
 * estimate of provider reasoning tokens. Only the configured cohort is known.
 */
data class IntelligenceLatencyEstimate(val minimumMillis: Long, val maximumMillis: Long, val sampleCount: Int) {
    fun label(): String = "Recent comparable runs: ${rangeLabel(minimumMillis, maximumMillis)} ($sampleCount)"

    /** Historical bounds are advisory; never present an overdue run as about to finish. */
    fun liveLabel(elapsedMillis: Long): String {
        require(elapsedMillis >= 0)
        val elapsed = if (minimumMillis < 1000L && elapsedMillis < 1000L) "${elapsedMillis}ms" else "${elapsedMillis / 1000L}s"
        val remaining = when {
            elapsedMillis >= maximumMillis -> "At or beyond recent range; remaining time unknown"
            elapsedMillis >= minimumMillis -> "Within recent range; remaining time uncertain"
            else -> {
                "Indicative remaining: ${rangeLabel(minimumMillis - elapsedMillis, maximumMillis - elapsedMillis)}"
            }
        }
        return "${label()} · Elapsed: $elapsed · $remaining"
    }

    private fun rangeLabel(lowerMillis: Long, upperMillis: Long): String {
        if (upperMillis < 1000L) return "$lowerMillis–${upperMillis}ms"
        val upper = (upperMillis + 999L) / 1000L
        if (lowerMillis < 1000L) return "${lowerMillis}ms–${upper}s"
        return "${lowerMillis / 1000L}–${upper}s"
    }
}

/** Process-local, bounded history. No prompt text, credentials or message identifiers are retained. */
internal class IntelligenceLatencyHistory(
    private val clockMillis: () -> Long = { System.nanoTime() / 1_000_000L },
    private val lifetimeMillis: Long = 3_600_000L,
    private val minimumSamples: Int = 5,
    private val maximumSamples: Int = 16,
    private val maximumCohorts: Int = 64
) {
    init {
        require(lifetimeMillis > 0 && minimumSamples >= 3 && maximumSamples >= minimumSamples && maximumCohorts > 0)
    }

    private data class Observation(val observedAtMillis: Long, val durationMillis: Long)
    private val cohorts = linkedMapOf<String, ArrayDeque<Observation>>()

    @Synchronized
    fun record(key: String, durationMillis: Long) {
        require(key.isNotBlank())
        if (durationMillis !in 1L..86_400_000L) return
        val now = clockMillis()
        prune(now)
        val observations = cohorts.remove(key) ?: ArrayDeque()
        observations.add(Observation(now, durationMillis))
        while (observations.size > maximumSamples) observations.removeFirst()
        cohorts[key] = observations
        while (cohorts.size > maximumCohorts) cohorts.remove(cohorts.keys.first())
    }

    /** A settled run without a useful answer invalidates the success-only forecast. */
    @Synchronized
    fun discard(key: String) {
        cohorts.remove(key)
    }

    @Synchronized
    fun estimate(key: String): IntelligenceLatencyEstimate? {
        prune(clockMillis())
        val observations = cohorts[key] ?: return null
        if (observations.size < minimumSamples) return null
        val minimum = observations.minOf { it.durationMillis }
        val maximum = observations.maxOf { it.durationMillis }
        // Refuse an unstable cohort instead of presenting a misleading forecast.
        if (maximum > minimum * 8L) return null
        return IntelligenceLatencyEstimate(minimum, maximum, observations.size)
    }

    private fun prune(now: Long) {
        val iterator = cohorts.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            entry.value.removeAll { now < it.observedAtMillis || now - it.observedAtMillis >= lifetimeMillis }
            if (entry.value.isEmpty()) iterator.remove()
        }
    }

    companion object {
        val shared = IntelligenceLatencyHistory()

        fun sizeBucket(characters: Long): Int = when {
            characters <= 512L -> 0
            characters <= 2_048L -> 1
            characters <= 8_192L -> 2
            characters <= 32_768L -> 3
            else -> 4
        }
    }
}
