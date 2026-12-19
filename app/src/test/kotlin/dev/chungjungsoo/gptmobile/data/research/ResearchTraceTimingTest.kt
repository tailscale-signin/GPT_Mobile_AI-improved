package dev.chungjungsoo.gptmobile.data.research

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchTraceTimingTest {
    @Test
    fun bodyHeadersAndCompletionRetainTheirOwnEventsWithoutReplacingFirstTransmission() {
        val trace = ResearchStageTrace("root", "work", "stage")
        trace.prepared("physical", "invocation")
        trace.transportPhase("physical", "HTTP_CALL_START", 2)
        trace.transportPhase("physical", "REQUEST_BODY_END", 12)
        trace.transportPhase("physical", "RESPONSE_HEADERS", 94)
        trace.transportPhase("physical", "REQUEST_BODY_END", 100)
        trace.transportFinished("physical", true, 250)
        val transport = trace.snapshot().transports.single()
        assertEquals(2L, transport.httpCallStartedMillis)
        assertEquals(12L, transport.elapsedMillis)
        assertEquals(12L, transport.requestBodyCompletedMillis)
        assertEquals(94L, transport.responseHeadersMillis)
        assertEquals(250L, transport.transportCompletedMillis)
        assertEquals("HTTP_ATTEMPT_MONOTONIC", transport.clockDomain)
        assertEquals("COMPLETE", transport.transportOutcome)
        assertEquals("TRANSMITTED", transport.state)
        val snapshot = trace.snapshot()
        assertEquals(snapshot, Json.decodeFromString<ResearchStageMetrics>(Json.encodeToString(snapshot)))
    }

    @Test
    fun transportCompletionDoesNotAcceptInvalidStructuredOutput() {
        val trace = ResearchStageTrace("root", "work", "stage")
        trace.prepared("physical", "invocation")
        trace.transportPhase("physical", "RESPONSE_HEADERS", 10)
        trace.transportFinished("physical", true, 20)
        trace.phase(ResearchTracePhase.SCHEMA_VALIDATION, ResearchTraceOutcome.INVALID, "invocation", elapsedMillis = 30, clock = ResearchTraceClock.STAGE_MONOTONIC)
        trace.phase(ResearchTracePhase.ACCEPTANCE, ResearchTraceOutcome.REJECTED, "invocation", elapsedMillis = 31, clock = ResearchTraceClock.STAGE_MONOTONIC)
        val phases = trace.snapshot().phases.associateBy { it.phase }
        assertEquals(ResearchTraceOutcome.COMPLETED, phases[ResearchTracePhase.TRANSPORT]?.outcome)
        assertEquals(ResearchTraceOutcome.INVALID, phases[ResearchTracePhase.SCHEMA_VALIDATION]?.outcome)
        assertEquals(ResearchTraceOutcome.REJECTED, phases[ResearchTracePhase.ACCEPTANCE]?.outcome)
        assertNull(trace.snapshot().usage.firstOrNull()?.firstTextMillis)
    }

    @Test
    fun queuedCancellationAndMissingTransportEventsRemainUnsentOrUnknown() {
        val trace = ResearchStageTrace("root", "work", "stage")
        trace.phase(ResearchTracePhase.QUEUE, ResearchTraceOutcome.STARTED)
        trace.phase(ResearchTracePhase.QUEUE, ResearchTraceOutcome.CANCELLED, elapsedMillis = 50, clock = ResearchTraceClock.STAGE_MONOTONIC)
        assertEquals(1, trace.snapshot().phases.size)
        assertEquals(ResearchTraceOutcome.CANCELLED, trace.snapshot().phases.single().outcome)
        assertTrue(trace.snapshot().transports.isEmpty())
        trace.prepared("physical", "invocation")
        trace.transportPhase("physical", "HTTP_CALL_START", 0)
        trace.notDispatched("physical")
        assertEquals("NOT_DISPATCHED", trace.snapshot().transports.single().state)
        assertNull(trace.snapshot().transports.single().requestBodyCompletedMillis)
        assertNull(trace.snapshot().transports.single().responseHeadersMillis)
        assertNull(trace.snapshot().transports.single().transportCompletedMillis)
    }

    @Test
    fun invalidTimingIsRetainedAndExcludedInsteadOfClampedIntoAValidMeasurement() {
        val trace = ResearchStageTrace("root", "work", "stage")
        trace.usage(ResearchUsageObservation("invocation", firstTextMillis = 110, durationMillis = 100))
        trace.phase(ResearchTracePhase.QUEUE, ResearchTraceOutcome.COMPLETED, elapsedMillis = -1, clock = ResearchTraceClock.STAGE_MONOTONIC)
        val snapshot = trace.snapshot()
        assertEquals(110L, snapshot.usage.single().firstTextMillis)
        assertEquals("LOGICAL_TIMING_ORDER_INVALID", snapshot.usage.single().timingExclusionReason)
        assertNull(snapshot.phases.single().elapsedMillis)
        assertEquals("NEGATIVE_ELAPSED_DURATION", snapshot.phases.single().timingExclusionReason)
    }

    @Test
    fun telemetryRetentionIsBoundedAndDoesNotPresentTheTruncatedHistoryAsComplete() {
        val trace = ResearchStageTrace("root", "work", "stage")
        repeat(ResearchStageTrace.MAX_OBSERVATIONS_PER_KIND + 1) { trace.prepared("physical-$it", "invocation", "QUEUE_POLL", "job") }
        val snapshot = trace.snapshot()
        assertEquals(ResearchStageTrace.MAX_OBSERVATIONS_PER_KIND, snapshot.transports.size)
        assertEquals(ResearchStageTrace.MAX_OBSERVATIONS_PER_KIND, snapshot.phases.size)
        assertTrue(snapshot.omittedObservationCount > 0)
        assertEquals(listOf("invocation"), snapshot.invocationIds)
    }
}
