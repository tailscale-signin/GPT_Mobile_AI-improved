package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticInvocationCoverageTest {
    @Test fun emptyRetainedTableNeverMeansZeroCallsEvenWhenDiagnosticsAreCurrentlyOff() {
        val off = DiagnosticInvocationCoverage.table(0, 0, 0, 0, false)
        val on = DiagnosticInvocationCoverage.table(0, 0, 0, 0, true)
        for (row in listOf(off, on)) {
            assertEquals(JsonPrimitive("NO_RETAINED_ROWS"), row["availability"])
            assertEquals(JsonNull, row["totalModelCalls"])
            assertEquals(JsonPrimitive("NOT_ESTABLISHED_BY_EXPORT"), row["recordingAtExecution"])
            assertEquals(JsonPrimitive(0L), row["exportedRetainedRows"])
        }
        assertNotEquals(off["diagnosticsEnabledAtCapture"], on["diagnosticsEnabledAtCapture"])
    }

    @Test fun retainedRecordsPartialProjectionAndUnavailableSourceAreDistinct() {
        assertEquals(JsonPrimitive("RETAINED_ROWS"), DiagnosticInvocationCoverage.table(2, 2, 2, 0, null)["availability"])
        assertEquals(JsonPrimitive("PARTIAL_RETAINED_ROWS"), DiagnosticInvocationCoverage.table(2, 2, 2, 1, true)["availability"])
        assertEquals(JsonPrimitive("PARTIAL_RETAINED_ROWS"), DiagnosticInvocationCoverage.table(2, 1, 1, 0, true)["availability"])
        val unavailable = DiagnosticInvocationCoverage.table(null, null, null, 1, false)
        assertEquals(JsonPrimitive("SOURCE_UNAVAILABLE"), unavailable["availability"])
        assertEquals(JsonNull, unavailable["expectedRetainedRows"])
        assertEquals(JsonNull, unavailable["exportedRetainedRows"])
    }

    @Test fun missingSectionFailedSectionAndMetadataOnlySectionDoNotCollapseToZero() {
        assertEquals(JsonPrimitive("NOT_INCLUDED"), DiagnosticInvocationCoverage.stage(null)["availability"])
        assertEquals(JsonNull, DiagnosticInvocationCoverage.stage(null)["exportEvidenceRecords"])
        assertEquals(JsonPrimitive("NO_RETAINED_EVIDENCE"), DiagnosticInvocationCoverage.stage(stage("COMPLETED", 0))["availability"])
        assertEquals(JsonPrimitive("PARTIAL_OR_UNAVAILABLE"), DiagnosticInvocationCoverage.stage(stage("FAILED", 0))["availability"])
        val omitted = JsonObject(stage("COMPLETED", 0) + ("omissions" to buildJsonObject { put("SOURCE_UNAVAILABLE", 1) }))
        assertEquals(JsonPrimitive("PARTIAL_OR_UNAVAILABLE"), DiagnosticInvocationCoverage.stage(omitted)["availability"])
    }

    @Test fun chunksAndReferencedEvidenceAreNotReportedAsInvocations() {
        val row = stage("COMPLETED", 8)
        val coverage = DiagnosticInvocationCoverage.stage(row)
        assertEquals(JsonPrimitive("RETAINED_EVIDENCE_PRESENT"), coverage["availability"])
        assertEquals(JsonPrimitive(8L), coverage["exportEvidenceRecords"])
        assertEquals(JsonPrimitive("CHUNKS_OR_PROJECTIONS"), coverage["exportRecordUnit"])
        assertEquals(JsonNull, coverage["totalModelCalls"])
        val referenced = DiagnosticInvocationCoverage.stage(JsonObject(row + ("sourceReference" to buildJsonObject { put("stage", "invocations") })))
        assertEquals(JsonPrimitive("REFERENCED_RETAINED_EVIDENCE"), referenced["availability"])
    }

    @Test fun invalidOrMissingCountersRemainUnknownRatherThanBecomingZero() {
        assertEquals(JsonPrimitive("UNKNOWN"), DiagnosticInvocationCoverage.stage(buildJsonObject { put("status", "COMPLETED") })["availability"])
        assertEquals(JsonNull, DiagnosticInvocationCoverage.stage(stage("COMPLETED", -1))["exportEvidenceRecords"])
        assertTrue(runCatching { DiagnosticInvocationCoverage.table(-1, 0, 0, 0, null) }.exceptionOrNull() is IllegalArgumentException)
    }

    private fun stage(status: String, count: Long) = buildJsonObject {
        put("status", status)
        put("evidenceRecords", count)
        put("omissions", buildJsonObject {})
    }
}
