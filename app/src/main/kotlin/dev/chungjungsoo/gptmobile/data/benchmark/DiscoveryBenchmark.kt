package dev.chungjungsoo.gptmobile.data.benchmark

import kotlin.math.ceil

/** Ground truth IDs and citation judgments come from curated fixtures, never the writer. */
internal object DiscoveryBenchmark {
    data class Observation(
        val caseId: String,
        val cohort: String,
        val warm: Boolean,
        val cacheHit: Boolean,
        val elapsedMillis: Long,
        val firstAnswerMillis: Long?,
        val providerFailed: Boolean,
        val completed: Boolean,
        val correct: Boolean,
        val words: Int,
        val optionalTokens: Int,
        val claims: List<String>,
        val supported: Set<String>,
        val citedCorrectly: Set<String>
    ) {
        init {
            require(caseId.isNotBlank() && cohort.isNotBlank())
            require(elapsedMillis >= 0 && words >= 0 && optionalTokens >= 0)
            require(firstAnswerMillis == null || firstAnswerMillis in 0..elapsedMillis)
            require(!completed || firstAnswerMillis != null && words > 0)
            require(claims.none { it.isBlank() })
        }

        val key get() = Triple(cohort, caseId, warm)
        val unique get() = claims.toSet().intersect(supported).intersect(citedCorrectly)
        val unsupported get() = claims.toSet() - supported
        val badCitations get() = claims.toSet() - citedCorrectly
        val duplicates get() = claims.size - claims.distinct().size
        val density get() = 100.0 * unique.size / words.coerceAtLeast(1)
    }

    data class Percentiles(val p50: Long, val p90: Long, val p95: Long)
    data class Summary(
        val runs: Int,
        val latency: Percentiles,
        val firstAnswer: Percentiles?,
        val hits: Int,
        val failures: Int,
        val accuracy: Double,
        val completion: Double,
        val uniqueFindings: Int,
        val unsupported: Int,
        val incorrectCitations: Int,
        val duplicateClaims: Int,
        val findingsPerHundredWords: Double,
        val meanOptionalTokens: Double
    )

    private fun distribution(values: List<Long>): Percentiles {
        val sorted = values.sorted()
        fun at(p: Double) = sorted[ceil(p * sorted.size).toInt() - 1]
        return Percentiles(at(.50), at(.90), at(.95))
    }

    fun summarize(rows: List<Observation>) = rows.groupBy { it.cohort to it.warm }.mapValues { (_, runs) ->
        Summary(
            runs.size, distribution(runs.map { it.elapsedMillis }),
            runs.mapNotNull { it.firstAnswerMillis }.takeIf { it.isNotEmpty() }?.let(::distribution),
            runs.count { it.cacheHit }, runs.count { it.providerFailed },
            runs.count { it.correct && it.completed }.toDouble() / runs.size,
            runs.count { it.completed }.toDouble() / runs.size,
            runs.sumOf { it.unique.size }, runs.sumOf { it.unsupported.size },
            runs.sumOf { it.badCitations.size }, runs.sumOf { it.duplicates },
            runs.map { it.density }.average(), runs.map { it.optionalTokens }.average()
        )
    }

    /** Fail closed on missing pairs. More words alone can never qualify a PRO win. */
    fun requireImprovement(before: List<Observation>, after: List<Observation>, discovery: Boolean) {
        val reference = before.associateBy { it.key }
        require(before.isNotEmpty() && reference.size == before.size && before.size == after.size)
        require(reference.keys == after.map { it.key }.toSet())
        for (row in after) {
            val old = reference.getValue(row.key)
            require(!old.completed || row.completed)
            require(!old.correct || row.correct)
            require(!row.providerFailed || old.providerFailed)
            require(row.unsupported.isEmpty() && row.badCitations.isEmpty())
            require(row.unique.containsAll(old.unique))
        }
        val base = summarize(before)
        for ((key, run) in summarize(after)) {
            val old = base.getValue(key)
            require(run.accuracy >= 0.98 && run.completion >= old.completion)
            if (discovery) {
                require(run.uniqueFindings > old.uniqueFindings && run.findingsPerHundredWords >= old.findingsPerHundredWords)
            } else {
                require(run.latency.p50 < old.latency.p50 && run.latency.p95 <= old.latency.p95)
                require(run.latency.p90 <= old.latency.p90)
            }
        }
    }
}
