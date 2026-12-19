package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticIntervalCoverageTest {
    @Test fun overlappingPhasesDoNotHideTheUnattributedPartOfASynthetic480SecondWindow() {
        val coverage = DiagnosticIntervalCoverage(0)
        val second = 1_000_000_000L
        coverage.observe(10 * second, 110 * second)
        coverage.observe(30 * second, 90 * second)
        coverage.observe(100 * second, 200 * second)
        coverage.observe(300 * second, 400 * second)
        val result = coverage.json(480 * second)
        assertEquals(290 * second, result.getValue("observedUnionNanos").jsonPrimitive.long)
        assertEquals(190 * second, result.getValue("unattributedOrOmittedNanos").jsonPrimitive.long)
    }

    @Test fun clockResetIsUnavailableAndCannotProduceNegativeMissingTime() {
        val coverage = DiagnosticIntervalCoverage(100)
        coverage.observe(100, 120)
        val result = coverage.json(90)
        assertEquals("CLOCK_UNAVAILABLE", result.getValue("coverage").jsonPrimitive.content)
        assertEquals(JsonNull, result.getValue("elapsedNanos"))
        assertEquals(JsonNull, result.getValue("unattributedOrOmittedNanos"))
    }

    @Test fun boundedRetentionKeepsAnExplicitLowerBoundAndLaterEnclosingSpanCanMergeIt() {
        val coverage = DiagnosticIntervalCoverage(0, maximumIntervals = 2)
        coverage.observe(0, 10)
        coverage.observe(20, 30)
        coverage.observe(40, 50)
        val limited = coverage.json(60)
        assertEquals(1L, limited.getValue("omittedSpans").jsonPrimitive.long)
        assertEquals(20L, limited.getValue("observedUnionNanos").jsonPrimitive.long)
        assertEquals("RETAINED_INTERVAL_LOWER_BOUND", limited.getValue("coverage").jsonPrimitive.content)
        coverage.observe(5, 45)
        assertEquals(45L, coverage.json(60).getValue("observedUnionNanos").jsonPrimitive.long)
    }

    @Test fun captureTimingsExposeGapsWithoutAddingNestedPhaseDurations() {
        var time = 0L
        val timings = DiagnosticCaptureTimings { time }
        time = 10
        timings.measure(DiagnosticCaptureTimings.Phase.PROTECTED_HYDRATION) {
            time = 20
            timings.measure(DiagnosticCaptureTimings.Phase.PROTECTED_JSON_PARSE) { time = 30 }
            time = 40
        }
        time = 60
        val result = timings.json().getValue("elapsedCoverage").jsonObject
        assertEquals(30L, result.getValue("observedUnionNanos").jsonPrimitive.long)
        assertEquals(30L, result.getValue("unattributedOrOmittedNanos").jsonPrimitive.long)
    }

    @Test fun invalidIntervalsRemainVisibleWithoutContributingInventedDuration() {
        val coverage = DiagnosticIntervalCoverage(-100)
        coverage.observe(-110, -80)
        coverage.observe(-90, -95)
        val result = coverage.json(-50)
        assertEquals(2L, result.getValue("invalidSpans").jsonPrimitive.long)
        assertEquals(0L, result.getValue("observedUnionNanos").jsonPrimitive.long)
        assertEquals(50L, result.getValue("unattributedOrOmittedNanos").jsonPrimitive.long)
    }

    @Test fun durationReceiptsUseTheExistingUnionWithoutDroppingNestedOrAdjacentWork() {
        val coverage = DiagnosticIntervalCoverage(50)
        coverage.observeDuration(100, 100)
        coverage.observeDuration(125, 25)
        coverage.observeDuration(150, 100)
        coverage.observeDuration(50, 75)
        assertEquals(200L, coverage.observedNanos)
        assertTrue(coverage.complete)
        coverage.observeDuration(250, 20)
        coverage.observeDuration(500, 30)
        assertEquals(250L, coverage.observedNanos)
    }

    @Test fun durationOverflowNeverProducesAnInventedCompleteUnion() {
        val coverage = DiagnosticIntervalCoverage(0, maximumIntervals = 2)
        coverage.observeDuration(0, 10)
        coverage.observeDuration(20, 10)
        coverage.observeDuration(40, 10)
        assertFalse(coverage.complete)
        assertEquals(20L, coverage.observedNanos)
        val overflow = DiagnosticIntervalCoverage(Long.MAX_VALUE - 2)
        overflow.observeDuration(Long.MAX_VALUE - 2, 10)
        assertFalse(overflow.complete)
        assertEquals(0L, overflow.observedNanos)
    }
}
