package dev.chungjungsoo.gptmobile.data.diagnostics

import dev.chungjungsoo.gptmobile.presentation.ui.chat.processHeapSummary
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RunHeapTrackerTest {
    @Test fun observedPeaksAreScopedToTheRunWithNoCrossTalkOrPerTokenSampling() {
        val points = ArrayDeque(
            listOf(
                RunHeapPoint(100, 25),
                RunHeapPoint(80, null),
                RunHeapPoint(150, 65),
                RunHeapPoint(85, 44),
                RunHeapPoint(115, null)
            )
        )
        val tracker = RunHeapTracker { points.removeFirst() }
        assertNull(tracker.observe("a", RunDiagnosticKind.INPUT_PERSISTED, 0))
        tracker.observe("b", RunDiagnosticKind.INPUT_PERSISTED, 0)
        repeat(100) { tracker.observe("a", RunDiagnosticKind.REDUCER_CHECKPOINT, it.toLong()) }
        tracker.observe("a", RunDiagnosticKind.TOOL_RESULT, 1_000_000_000)
        assertEquals(RunHeapUsage(2, 80, 85, 85, null, 44, 44), tracker.observe("b", RunDiagnosticKind.RUN_TERMINAL, 1_000_000_001))
        assertEquals(RunHeapUsage(3, 100, 150, 115, 25, 65, null), tracker.observe("a", RunDiagnosticKind.RUN_TERMINAL, 1_000_000_002))
        assertTrue(points.isEmpty())
        assertNull(tracker.observe("a", RunDiagnosticKind.RUN_TERMINAL, 2_000_000_000))
    }

    @Test fun clearsAndRevocationDiscardTheBaselineAndMissingCountersAreNeverZeroFilled() {
        val tracker = RunHeapTracker { RunHeapPoint(1_048_576, null) }
        tracker.observe("a", RunDiagnosticKind.INPUT_PERSISTED, 0)
        tracker.remove("a")
        assertNull(tracker.observe("a", RunDiagnosticKind.RUN_TERMINAL, 10))
        tracker.observe("b", RunDiagnosticKind.INPUT_PERSISTED, 0)
        tracker.clear()
        assertNull(tracker.observe("b", RunDiagnosticKind.RUN_TERMINAL, 10))
        tracker.observe("c", RunDiagnosticKind.INPUT_PERSISTED, 0)
        val result = requireNotNull(tracker.observe("c", RunDiagnosticKind.RUN_TERMINAL, 10))
        val summary = processHeapSummary(result)
        assertTrue(summary.contains("Java · 1.0 / 1.0 / 1.0"))
        assertTrue(summary.contains("Native allocated · unavailable / unavailable / unavailable"))
    }

    @Test fun legacyJournalsRemainReadableAndNonterminalRecordsStayCompact() {
        val event = Json.decodeFromString<RunDiagnosticEvent>(
            """{"schema":10,"eventId":"e","processSession":"s","runId":"r","streamId":"s:r","sequence":1,"capturedAtMillis":1,"kind":"RUN_TERMINAL","role":"UNKNOWN"}"""
        )
        assertNull(event.processHeapDuringRun)
        val json = Json { encodeDefaults = true }
        assertFalse(json.encodeToString(event).contains("processHeapDuringRun"))
        val enriched = event.copy(schema = RUN_EVENT_SCHEMA, processHeapDuringRun = RunHeapUsage(2, 1, 4, 4, null, null, null))
        assertEquals(enriched, json.decodeFromString<RunDiagnosticEvent>(json.encodeToString(enriched)))
    }

    @Test fun optionalMeasurementFailureCannotAbortRunAccounting() {
        val tracker = RunHeapTracker { throw IllegalStateException("unsupported counter") }
        assertNull(tracker.observe("a", RunDiagnosticKind.INPUT_PERSISTED, 1))
        assertNull(tracker.observe("a", RunDiagnosticKind.RUN_TERMINAL, 2))
    }
}
