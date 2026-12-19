package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A same-run causal capsule, committed before optional history or a newer run can hide its cause. */
internal object DiagnosticIncidentEnvelope {
    const val MAXIMUM_EVIDENCE_BYTES = 32 * 1024

    fun record(index: JsonObject, summary: JsonObject, receipts: JsonObject, memory: DiagnosticExportMemory): JsonObject {
        val runId = index["run_id"] as? JsonPrimitive
        require(runId != null && runId != JsonNull && runId.isString && runId.content.isNotBlank())
        require(index["role"] in setOf(JsonPrimitive("LATEST_TERMINAL_FAILURE"), JsonPrimitive("LATEST_ACTIVE_RUN")))
        val summaryMatches = summary["run_id"] == runId
        val receiptsMatch = receipts["run_id"] == runId
        return buildJsonObject {
            put("kind", "diagnostic_incident_envelope")
            put("schema", "gptmobile.diagnostic-incident.v1")
            put("run_id", runId)
            put("role", index.getValue("role"))
            put("run_observation", index)
            put("summary_availability", if (summaryMatches) "SAME_RUN_RETAINED" else "SELECTED_RUN_UNAVAILABLE")
            put("summary", if (summaryMatches) summary else JsonNull)
            put("receipt_index_availability", if (receiptsMatch) "SAME_RUN_RETAINED" else "SELECTED_RUN_UNAVAILABLE")
            put("last_tool_events", if (receiptsMatch) receipts else JsonNull)
            put("maximumEvidenceSourceBytes", MAXIMUM_EVIDENCE_BYTES)
            put("memoryAtCapture", memory.json())
            put("scope", "Exact selected conversation/run only; independently read observations are not a transaction snapshot. Missing cause, result body, delivery and tested revision remain unknown.")
        }
    }
}
