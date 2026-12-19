package dev.chungjungsoo.gptmobile.data.benchmark

import kotlinx.serialization.Serializable

/** Inclusive spans may overlap. Only interval unions contribute to covered wall time. */
@Serializable
data class BenchmarkElapsedAccounting(
    val windowMs: Long?,
    val coveredMs: Long?,
    val unattributedMs: Long?,
    val overlappingSpanMs: Long?,
    val inclusivePhaseMs: Map<String, Long>,
    val invalidIntervals: Int,
    val clippedIntervals: Int,
    val truncated: Boolean,
    val scope: String,
    val policy: String = "benchmark-elapsed-union-v1"
)

internal fun benchmarkElapsedAccounting(sample: BenchmarkSample): BenchmarkElapsedAccounting {
    val offset = sample.measurementOffsetMs?.takeIf { it >= 0 }
    val inner = if (offset == null) {
        emptyList()
    } else {
        sample.phaseIntervals.map { span ->
            span.copy(startedElapsedMs = if (span.startedElapsedMs > Long.MAX_VALUE - offset) -1 else span.startedElapsedMs + offset)
        }
    }
    // The enclosing execution span establishes the boundary, not a measured provider
    // or tool hotspot. Its detailed residual stays unattributed.
    val detailed = sample.enclosingPhaseIntervals.filterNot { it.phase == "fixture_orchestration" } + inner
    return benchmarkElapsedAccounting(
        sample.endToEndDurationMs,
        detailed,
        sample.enclosingPhaseIntervalsTruncated || sample.phaseIntervalsTruncated,
        sample.endToEndScope
    )
}

internal fun benchmarkElapsedAccounting(windowMs: Long?, spans: List<BenchmarkPhaseInterval>, truncated: Boolean = false, scope: String = "explicit_monotonic_window"): BenchmarkElapsedAccounting {
    val window = windowMs?.takeIf { it >= 0 }
    if (window == null) return BenchmarkElapsedAccounting(null, null, null, null, emptyMap(), 0, 0, truncated, scope)
    var invalid = 0
    var clipped = 0
    val intervals = spans.mapNotNull { span ->
        if (span.startedElapsedMs < 0 || span.durationMs < 0 || span.phase.isBlank() || span.startedElapsedMs > Long.MAX_VALUE - span.durationMs) {
            invalid++
            null
        } else {
            val end = span.startedElapsedMs + span.durationMs
            if (end > window) clipped++
            Triple(span.phase, span.startedElapsedMs.coerceAtMost(window), end.coerceAtMost(window))
        }
    }
    fun union(parts: List<Pair<Long, Long>>): Long {
        var covered = 0L
        var end = 0L
        for ((start, next) in parts.sortedBy { it.first }) {
            if (next > end) covered += next - maxOf(start, end)
            end = maxOf(end, next)
        }
        return covered
    }
    val covered = union(intervals.map { it.second to it.third })
    val inclusive = intervals.groupBy { it.first }.mapValues { (_, values) -> union(values.map { it.second to it.third }) }
    val sum = intervals.fold(0L) { total, span ->
        val duration = span.third - span.second
        if (duration > Long.MAX_VALUE - total) Long.MAX_VALUE else total + duration
    }
    return BenchmarkElapsedAccounting(window, covered, window - covered, sum - covered, inclusive, invalid, clipped, truncated, scope)
}

internal fun BenchmarkSample.withEnclosingTiming(started: Long, ended: Long, timeline: BenchmarkPhaseTimeline, scope: String): BenchmarkSample = copy(
    endToEndDurationMs = (ended - started).coerceAtLeast(0),
    measurementOffsetMs = measurementStartedMonotonicMs?.takeIf { it in started..ended }?.minus(started),
    enclosingPhaseIntervals = timeline.snapshot(ended),
    enclosingPhaseIntervalsTruncated = timeline.truncated,
    endToEndScope = scope
)
