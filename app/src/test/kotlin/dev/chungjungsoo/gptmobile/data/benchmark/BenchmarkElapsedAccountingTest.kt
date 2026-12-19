package dev.chungjungsoo.gptmobile.data.benchmark

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BenchmarkElapsedAccountingTest {
    @Test fun nestedSpansAreUnionedAndExecutionEnvelopeCannotConcealUnattributedTime() {
        val sample = BenchmarkSample(
            "case",
            "Case",
            "tools",
            BenchmarkOutcome.PASSED,
            endToEndDurationMs = 100,
            measurementOffsetMs = 10,
            enclosingPhaseIntervals = listOf(BenchmarkPhaseInterval("admission_wait", 0, 10), BenchmarkPhaseInterval("fixture_orchestration", 10, 80), BenchmarkPhaseInterval("cleanup", 90, 10)),
            phaseIntervals = listOf(BenchmarkPhaseInterval("provider_request", 0, 50), BenchmarkPhaseInterval("fixture_tools", 40, 30))
        )
        val result = benchmarkElapsedAccounting(sample)
        assertEquals(90L, result.coveredMs)
        assertEquals(10L, result.unattributedMs)
        assertEquals(10L, result.overlappingSpanMs)
        assertEquals(50L, result.inclusivePhaseMs["provider_request"])
        assertEquals(result.windowMs, result.coveredMs!! + result.unattributedMs!!)
    }

    @Test fun malformedSpansStayVisibleAndUnknownOriginDoesNotInventAttribution() {
        val result = benchmarkElapsedAccounting(100, listOf(BenchmarkPhaseInterval("negative", -1, 2), BenchmarkPhaseInterval("overflow", Long.MAX_VALUE, 1), BenchmarkPhaseInterval("clipped", 90, 20)))
        assertEquals(2, result.invalidIntervals)
        assertEquals(1, result.clippedIntervals)
        assertEquals(10L, result.coveredMs)
        assertEquals(90L, result.unattributedMs)
        val legacy = BenchmarkSample("case", "Case", "speed", BenchmarkOutcome.PASSED, endToEndDurationMs = 100, phaseIntervals = listOf(BenchmarkPhaseInterval("provider", 0, 60)))
        assertEquals(100L, benchmarkElapsedAccounting(legacy).unattributedMs)
        assertNull(benchmarkElapsedAccounting(null, emptyList()).coveredMs)
    }

    @Test fun joinedMonotonicWindowIncludesPersistenceAndKeepsPrimaryDurationSeparate() {
        var clock = 1_000L
        val timeline = BenchmarkPhaseTimeline(clock) { clock }
        timeline.transition("admission_wait")
        clock += 10
        timeline.transition("fixture_orchestration")
        clock += 80
        timeline.transition("terminal_checkpoint")
        clock += 10
        val sample = BenchmarkSample("case", "Case", "task", BenchmarkOutcome.FAILED, durationMs = 50, measurementStartedMonotonicMs = 1_010, phaseIntervals = listOf(BenchmarkPhaseInterval("provider", 0, 50), BenchmarkPhaseInterval("assisted_repair", 50, 30)))
            .withEnclosingTiming(1_000, clock, timeline, "admission_to_terminal_checkpoint_return")
        assertEquals(50L, sample.durationMs)
        assertEquals(100L, sample.endToEndDurationMs)
        assertEquals(10L, sample.measurementOffsetMs)
        assertEquals(0L, benchmarkElapsedAccounting(sample).unattributedMs)
        assertEquals(10L, benchmarkElapsedAccounting(sample).inclusivePhaseMs["terminal_checkpoint"])
    }
}
