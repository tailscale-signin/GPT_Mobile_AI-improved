package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class DiagnosticIncidentEnvelopeTest {
    @Test fun terminalCauseAndLastReceiptRemainBoundWhenANewerRunExists() {
        val index = buildJsonObject {
            put("run_id", "terminal")
            put("role", "LATEST_TERMINAL_FAILURE")
            put("status", "PARTIAL")
        }
        val summary = buildJsonObject {
            put("run_id", "terminal")
            put("failure_code", "GITHUB_RUN_INTERRUPTED")
            put("tested_sha", JsonNull)
        }
        val receipts = buildJsonObject {
            put("run_id", "terminal")
            put("record_limit", 4)
        }
        val memory = DiagnosticExportMemory(100, 256, 256, 255, 1)
        val captured = DiagnosticIncidentEnvelope.record(index, summary, receipts, memory)
        assertEquals(summary, captured["summary"])
        assertEquals(receipts, captured["last_tool_events"])
        assertEquals(memory.json(), captured["memoryAtCapture"])
        assertEquals(JsonPrimitive("SAME_RUN_RETAINED"), captured["summary_availability"])

        val anotherRun = JsonObject(summary + ("run_id" to JsonPrimitive("new-active")))
        val wrongReceipts = JsonObject(receipts + ("run_id" to JsonPrimitive("unrelated")))
        val unavailable = DiagnosticIncidentEnvelope.record(index, anotherRun, wrongReceipts, memory)
        assertEquals(JsonNull, unavailable["summary"])
        assertEquals(JsonNull, unavailable["last_tool_events"])
        assertEquals(JsonPrimitive("SELECTED_RUN_UNAVAILABLE"), unavailable["summary_availability"])
        assertFalse(unavailable.toString().contains("new-active"))
        assertFalse(unavailable.toString().contains("unrelated"))
    }
}
