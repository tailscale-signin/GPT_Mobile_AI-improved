package dev.chungjungsoo.gptmobile.data.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IntelligenceLatencyHistoryTest {
    @Test
    fun insufficientOrDifferentCohortIsUnknown() {
        val history = IntelligenceLatencyHistory(clockMillis = { 10L })
        repeat(4) { history.record("A", 2000L) }
        assertNull(history.estimate("A"))
        history.record("A", 4100L)
        assertEquals(IntelligenceLatencyEstimate(2000L, 4100L, 5), history.estimate("A"))
        assertNull(history.estimate("B"))
    }

    @Test
    fun rollingBoundsExpiryAndUnstableSamples() {
        var now = 0L
        val history = IntelligenceLatencyHistory({ now }, lifetimeMillis = 100L, minimumSamples = 3, maximumSamples = 3, maximumCohorts = 1)
        listOf(100L, 200L, 300L).forEach { history.record("A", it) }
        assertEquals(IntelligenceLatencyEstimate(100L, 300L, 3), history.estimate("A"))
        history.record("A", 400L)
        assertEquals(IntelligenceLatencyEstimate(200L, 400L, 3), history.estimate("A"))
        history.record("A", 5000L)
        assertNull(history.estimate("A"))
        repeat(3) { history.record("B", 300L) }
        assertNull(history.estimate("A"))
        now = 100L
        assertNull(history.estimate("B"))
    }

    @Test
    fun elapsedAdvisoryNeverPretendsOverdueWorkIsNearlyDone() {
        val estimate = IntelligenceLatencyEstimate(2000L, 4100L, 5)
        assertEquals(
            "Recent comparable runs: 2–5s (5) · Elapsed: 0s · Indicative remaining: 2–5s",
            estimate.liveLabel(0L)
        )
        assertEquals(
            "Recent comparable runs: 2–5s (5) · Elapsed: 1s · Indicative remaining: 1–4s",
            estimate.liveLabel(1000L)
        )
        assertEquals(
            "Recent comparable runs: 2–5s (5) · Elapsed: 2s · Within recent range; remaining time uncertain",
            estimate.liveLabel(2000L)
        )
        assertEquals(
            "Recent comparable runs: 2–5s (5) · Elapsed: 4s · At or beyond recent range; remaining time unknown",
            estimate.liveLabel(4100L)
        )
        assertEquals(
            "Recent comparable runs: 2–5s (5) · Elapsed: 120s · At or beyond recent range; remaining time unknown",
            estimate.liveLabel(120_000L)
        )
    }

    @Test
    fun subsecondSamplesAndRemainingRangesKeepTheirMeasuredScale() {
        val fast = IntelligenceLatencyEstimate(100L, 800L, 5)
        assertEquals("Recent comparable runs: 100–800ms (5)", fast.label())
        assertEquals(
            "Recent comparable runs: 100–800ms (5) · Elapsed: 50ms · Indicative remaining: 50–750ms",
            fast.liveLabel(50L)
        )
        assertEquals(
            "Recent comparable runs: 100–800ms (5) · Elapsed: 800ms · At or beyond recent range; remaining time unknown",
            fast.liveLabel(800L)
        )
        assertEquals("Recent comparable runs: 500ms–2s (5)", IntelligenceLatencyEstimate(500L, 1500L, 5).label())
        assertEquals(
            "Recent comparable runs: 2–5s (5) · Elapsed: 1s · Indicative remaining: 100ms–3s",
            IntelligenceLatencyEstimate(2000L, 4100L, 5).liveLabel(1900L)
        )
    }

    @Test
    fun settledIncompleteOutcomeRequiresFreshComparableSuccessfulMeasurements() {
        val history = IntelligenceLatencyHistory(clockMillis = { 10L })
        repeat(5) {
            history.record("A", 2000L)
            history.record("B", 3000L)
        }
        assertEquals(IntelligenceLatencyEstimate(2000L, 2000L, 5), history.estimate("A"))
        history.discard(history.begin("A"))
        assertNull(history.estimate("A"))
        assertEquals(IntelligenceLatencyEstimate(3000L, 3000L, 5), history.estimate("B"))
        repeat(4) { history.record("A", 4000L) }
        assertNull(history.estimate("A"))
        history.record("A", 5000L)
        assertEquals(IntelligenceLatencyEstimate(4000L, 5000L, 5), history.estimate("A"))
        history.discard(history.begin("missing"))
        assertEquals(IntelligenceLatencyEstimate(3000L, 3000L, 5), history.estimate("B"))
    }

    @Test
    fun completionsAdmittedBeforeFailureCannotRestoreTheInvalidatedForecast() {
        val history = IntelligenceLatencyHistory(clockMillis = { 10L })
        repeat(5) {
            history.record("A", 2000L)
            history.record("B", 3000L)
        }
        val stale = List(5) { history.begin("A") }
        assertEquals(5, history.estimate(stale.first())?.sampleCount)
        history.discard(history.begin("A"))
        stale.forEach { history.record(it, 2000L) }
        assertNull(history.estimate("A"))
        repeat(4) { history.record(history.begin("A"), 4000L) }
        assertNull(history.estimate("A"))
        val current = history.begin("A")
        history.record(current, 5000L)
        assertEquals(IntelligenceLatencyEstimate(4000L, 5000L, 5), history.estimate(current))
        stale.forEach { history.record(it, 2000L) }
        assertNull(history.estimate(stale.first()))
        assertEquals(IntelligenceLatencyEstimate(4000L, 5000L, 5), history.estimate("A"))
        assertEquals(IntelligenceLatencyEstimate(3000L, 3000L, 5), history.estimate("B"))
    }

    @Test
    fun expiredAndEvictedAdmissionsCannotCreateFreshTimingHistory() {
        var now = 0L
        val history = IntelligenceLatencyHistory({ now }, lifetimeMillis = 100L, minimumSamples = 3, maximumCohorts = 1)
        val expired = history.begin("A")
        now = 100L
        val evicted = history.begin("A")
        history.record(expired, 100L)
        history.begin("B")
        history.record(evicted, 100L)
        repeat(2) { history.record(history.begin("A"), 200L) }
        history.record(expired, 100L)
        history.record(evicted, 100L)
        assertNull(history.estimate("A"))
        val fresh = history.begin("A")
        history.record(fresh, 300L)
        assertEquals(IntelligenceLatencyEstimate(200L, 300L, 3), history.estimate(fresh))
        assertNull(history.estimate(expired))
        assertNull(history.estimate(evicted))
    }

    @Test
    fun eachAdmittedRunCanContributeAtMostOneTerminalObservation() {
        val history = IntelligenceLatencyHistory(clockMillis = { 10L }, minimumSamples = 3)
        val first = history.begin("A")
        repeat(5) { history.record(first, 100L) }
        assertNull(history.estimate("A"))
        val second = history.begin("A")
        history.record(second, 200L)
        history.discard(first)
        history.record(history.begin("A"), 300L)
        assertEquals(IntelligenceLatencyEstimate(100L, 300L, 3), history.estimate("A"))
        history.record(second, 800L)
        assertEquals(IntelligenceLatencyEstimate(100L, 300L, 3), history.estimate("A"))
    }

    @Test
    fun lateIncompleteOutcomesCannotInvalidateNewlyQualifiedCohorts() {
        var now = 0L
        val history = IntelligenceLatencyHistory({ now }, lifetimeMillis = 100L, minimumSamples = 3, maximumCohorts = 2)
        val expired = history.begin("A")
        now = 100L
        val stale = history.begin("A")
        history.discard(history.begin("A"))
        repeat(3) { history.record("A", 300L) }
        repeat(3) { history.record("B", 400L) }
        history.discard(expired)
        history.discard(stale)
        assertEquals(IntelligenceLatencyEstimate(300L, 300L, 3), history.estimate("A"))
        assertEquals(IntelligenceLatencyEstimate(400L, 400L, 3), history.estimate("B"))
        val evicted = history.begin("C")
        history.begin("D")
        history.begin("A")
        repeat(3) { history.record("C", 500L) }
        history.discard(evicted)
        assertEquals(IntelligenceLatencyEstimate(500L, 500L, 3), history.estimate("C"))
        history.discard(history.begin("C"))
        assertNull(history.estimate("C"))
    }

    @Test
    fun invalidDurationsNeverContribute() {
        val history = IntelligenceLatencyHistory(clockMillis = { 10L }, minimumSamples = 3)
        listOf(-1L, 0L, Long.MAX_VALUE, 100L, 100L).forEach { history.record("A", it) }
        assertNull(history.estimate("A"))
        history.record("A", 100L)
        assertEquals(3, history.estimate("A")?.sampleCount)
    }
}
