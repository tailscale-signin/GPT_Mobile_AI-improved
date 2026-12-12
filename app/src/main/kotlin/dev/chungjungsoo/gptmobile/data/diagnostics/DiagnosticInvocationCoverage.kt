package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Export observations cannot establish whether an unrecorded model request occurred. */
internal object DiagnosticInvocationCoverage {
    fun table(expectedRows: Long?, inspectedRows: Long?, emittedRows: Long?, omittedValuesOrRows: Long, diagnosticsEnabledAtCapture: Boolean?): JsonObject {
        require(listOfNotNull(expectedRows, inspectedRows, emittedRows).all { it >= 0 } && omittedValuesOrRows >= 0)
        val availability = when {
            expectedRows == null || inspectedRows == null || emittedRows == null -> "SOURCE_UNAVAILABLE"
            omittedValuesOrRows > 0 || inspectedRows != expectedRows || emittedRows != expectedRows -> "PARTIAL_RETAINED_ROWS"
            expectedRows == 0L -> "NO_RETAINED_ROWS"
            else -> "RETAINED_ROWS"
        }
        return buildJsonObject {
            common(availability)
            put("scope", "Selected conversation's model_invocations rows at the captured database boundary; not all model execution.")
            put("expectedRetainedRows", expectedRows?.let(::JsonPrimitive) ?: JsonNull)
            put("inspectedRetainedRows", inspectedRows?.let(::JsonPrimitive) ?: JsonNull)
            put("exportedRetainedRows", emittedRows?.let(::JsonPrimitive) ?: JsonNull)
            put("omittedValuesOrRows", omittedValuesOrRows)
            put("diagnosticsEnabledAtCapture", diagnosticsEnabledAtCapture?.let(::JsonPrimitive) ?: JsonNull)
            put("policyScope", "Current diagnostics setting only. Accounting may retain rows independently; this setting does not establish the recording policy when an earlier request ran.")
        }
    }

    fun stage(row: JsonObject?): JsonObject {
        val records = (row?.get("evidenceRecords") as? JsonPrimitive)?.longOrNull?.takeIf { it >= 0 }
        val status = (row?.get("status") as? JsonPrimitive)?.content
        val omissions = row?.get("omissions") as? JsonObject
        val availability = when {
            row == null -> "NOT_INCLUDED"
            status !in setOf("COMPLETED", "EMPTY") || omissions?.isNotEmpty() == true -> "PARTIAL_OR_UNAVAILABLE"
            records == null -> "UNKNOWN"
            records == 0L -> "NO_RETAINED_EVIDENCE"
            row["sourceReference"] is JsonObject -> "REFERENCED_RETAINED_EVIDENCE"
            else -> "RETAINED_EVIDENCE_PRESENT"
        }
        return buildJsonObject {
            common(availability)
            put("scope", "Invocation section in this diagnostic archive. Its record count describes chunks or projections, not requests or database rows.")
            put("exportEvidenceRecords", records?.let(::JsonPrimitive) ?: JsonNull)
            put("exportRecordUnit", "CHUNKS_OR_PROJECTIONS")
            put("rowCoverageLocation", if (row == null) JsonNull else JsonPrimitive("database_capture_coverage records in the invocation section"))
        }
    }

    private fun kotlinx.serialization.json.JsonObjectBuilder.common(availability: String) {
        put("schema", "diagnostics.invocation-coverage.v1")
        put("availability", availability)
        put("totalModelCalls", JsonNull)
        put("usageCompleteness", "NOT_ESTABLISHED_BY_RECORD_COUNT")
        put("recordingAtExecution", "NOT_ESTABLISHED_BY_EXPORT")
        put("absenceMeaning", "Missing records do not establish zero requests or zero token use. Recording may have been disabled, records may have been deleted or expired, or evidence may be unavailable or outside the capture scope.")
    }
}
