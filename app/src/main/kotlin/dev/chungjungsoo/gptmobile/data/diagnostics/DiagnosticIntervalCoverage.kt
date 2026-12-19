package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A bounded union of elapsed intervals from one process clock; overlapping phases count once. */
internal class DiagnosticIntervalCoverage(private val originNanos: Long, private val maximumIntervals: Int = 256) {
    init {
        require(maximumIntervals > 0)
    }
    private var spans = emptyList<Pair<Long, Long>>()
    private var invalidSpans = 0L
    private var omittedSpans = 0L

    @Synchronized
    fun observe(startNanos: Long, endNanos: Long) {
        val start = startNanos - originNanos
        val end = endNanos - originNanos
        if (start < 0 || end < start) {
            invalidSpans++
            return
        }
        if (start == end) return
        val ordered = (spans + (start to end)).sortedBy { it.first }
        val merged = mutableListOf<Pair<Long, Long>>()
        for (span in ordered) {
            val previous = merged.lastOrNull()
            if (previous != null && span.first <= previous.second) {
                merged[merged.lastIndex] = previous.first to maxOf(previous.second, span.second)
            } else {
                merged += span
            }
        }
        if (merged.size <= maximumIntervals) spans = merged else omittedSpans++
    }

    /** Duration input from the existing phase receipt uses the same bounded union. */
    @Synchronized
    fun observeDuration(startNanos: Long, durationNanos: Long) {
        if (durationNanos < 0) {
            invalidSpans++
            return
        }
        val end = runCatching { Math.addExact(startNanos, durationNanos) }.getOrNull()
        if (end == null) invalidSpans++ else observe(startNanos, end)
    }

    val observedNanos: Long
        @Synchronized get() = spans.sumOf { it.second - it.first }

    val complete: Boolean
        @Synchronized get() = invalidSpans == 0L && omittedSpans == 0L

    @Synchronized
    fun json(nowNanos: Long): JsonObject {
        val elapsed = (nowNanos - originNanos).takeIf { it >= 0 && spans.all { span -> span.second <= it } }
        val observed = spans.sumOf { it.second - it.first }
        return buildJsonObject {
            put("clockDomain", "CURRENT_PROCESS_MONOTONIC_NANOS")
            put(
                "coverage",
                when {
                    elapsed == null -> "CLOCK_UNAVAILABLE"
                    omittedSpans > 0 || invalidSpans > 0 -> "RETAINED_INTERVAL_LOWER_BOUND"
                    else -> "OBSERVED_INTERVALS"
                }
            )
            put("elapsedNanos", elapsed)
            put("observedUnionNanos", observed)
            put("unattributedOrOmittedNanos", elapsed?.let { it - observed })
            put("invalidSpans", invalidSpans)
            put("omittedSpans", omittedSpans)
            put("notes", "Completed measurements in this capture attempt only. Overlapping parent and child intervals count once. Gaps include uninstrumented work, scheduling and omitted measurements; they are not attributed to a model, tool, CPU work or earlier process session.")
        }
    }
}
