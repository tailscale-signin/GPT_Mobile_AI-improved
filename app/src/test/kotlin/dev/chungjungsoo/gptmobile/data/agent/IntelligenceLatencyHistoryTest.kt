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
    fun invalidDurationsNeverContribute() {
        val history = IntelligenceLatencyHistory(clockMillis = { 10L }, minimumSamples = 3)
        listOf(-1L, 0L, Long.MAX_VALUE, 100L, 100L).forEach { history.record("A", it) }
        assertNull(history.estimate("A"))
        history.record("A", 100L)
        assertEquals(3, history.estimate("A")?.sampleCount)
    }
}
