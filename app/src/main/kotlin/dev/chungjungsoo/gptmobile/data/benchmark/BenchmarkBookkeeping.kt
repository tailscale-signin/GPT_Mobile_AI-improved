package dev.chungjungsoo.gptmobile.data.benchmark

import kotlin.math.sqrt
import kotlinx.serialization.Serializable

@Serializable
data class BenchmarkBookkeepingPhase(
    val count: Long = 0,
    val totalMs: Double = 0.0,
    val minimumMs: Double? = null,
    val maximumMs: Double? = null,
    val meanMs: Double? = null,
    val squaredDeviation: Double = 0.0
) {
    val standardDeviationMs: Double? get() = if (count > 1) sqrt((squaredDeviation / (count - 1)).coerceAtLeast(0.0)) else null

    internal fun observe(elapsedMs: Double): BenchmarkBookkeepingPhase {
        if (!elapsedMs.isFinite() || elapsedMs < 0) return this
        val nextCount = count + 1
        val oldMean = meanMs ?: 0.0
        val delta = elapsedMs - oldMean
        val nextMean = oldMean + delta / nextCount
        return BenchmarkBookkeepingPhase(nextCount, totalMs + elapsedMs, minOf(minimumMs ?: elapsedMs, elapsedMs), maxOf(maximumMs ?: elapsedMs, elapsedMs), nextMean, squaredDeviation + delta * (elapsedMs - nextMean))
    }
}

/** Fixed phase keys and online moments bound retained telemetry independently of case count. */
@Serializable
data class BenchmarkBookkeepingSummary(
    val phases: Map<String, BenchmarkBookkeepingPhase> = emptyMap(),
    val policy: String = "benchmark-bookkeeping-v1",
    val scope: String = "client monotonic elapsed intervals; persistence, aggregation and state publication are independent; final receipt flush is excluded"
) {
    internal fun observe(phase: String, elapsedMs: Double): BenchmarkBookkeepingSummary {
        require(phase in PHASES)
        return copy(phases = phases + (phase to (phases[phase] ?: BenchmarkBookkeepingPhase()).observe(elapsedMs)))
    }

    internal companion object {
        val PHASES = setOf("canonical_persistence", "score_aggregation", "state_publication", "backup_mirror", "result_presentation")
    }
}

/** Replaces only changed records; callers have already committed the canonical transaction. */
internal fun benchmarkUpdatedHistory(history: List<BenchmarkRun>, changed: List<BenchmarkRun>): List<BenchmarkRun> {
    if (changed.isEmpty()) return history
    val replacements = changed.associateBy { it.id }
    val known = history.map { it.id }.toSet()
    return (history.map { replacements[it.id] ?: it } + replacements.values.filter { it.id !in known })
        .sortedByDescending { it.startedAt }
}

/** Room is canonical; the optional whole-history preference mirror waits for an idle queue. */
internal fun benchmarkMirrorMayRun(batches: List<BenchmarkBatch>): Boolean = batches.none { it.state in setOf(BenchmarkBatchState.RUNNING, BenchmarkBatchState.QUEUED) }
