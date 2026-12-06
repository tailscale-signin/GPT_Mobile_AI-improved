package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticExportSummaryTest {
    @Test fun hashedDependencyEvidenceSurvivesActualStructuredRedactionAndExportCounting() {
        val projection = dev.chungjungsoo.gptmobile.data.github.GitHubAcceptanceDependencies.project(
            Json.parseToJsonElement("""{"pending_dependencies":["private-upstream"]}""").jsonObject
        )
        val criterion = JsonObject(
            projection + mapOf("id_sha256" to JsonPrimitive("1".repeat(64)), "required" to JsonPrimitive(true), "state" to JsonPrimitive("BLOCKED"))
        )
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(criterion.toString().toByteArray()).joinToString("") { "%02x".format(it) }
        val head = "a".repeat(64)
        val summary = DiagnosticExportSummary()
        val payloads = listOf(
            """{"schema":"github.acceptance-summary.v1","run_id":"run","criteria_sha256":"$head","total":1,"included":1,"omitted":0,"diagnostics_complete":true}""",
            """{"schema":"github.acceptance-criterion.v1","run_id":"run","criteria_sha256":"$head","criterion_sha256":"$digest","criterion":$criterion}"""
        )
        payloads.forEach { payload ->
            val line = structuredDiagnosticLine("2026-11-28T19:00:00Z I/GitHubAcceptance: " + payload)
            assertFalse(line.contains("private-upstream"))
            summary.accept(line)
        }
        val result = Json.parseToJsonElement(summary.line(0)).jsonObject
        assertEquals(JsonPrimitive(1), result["unresolvedDependencies"])
        assertEquals(JsonPrimitive("COMPLETE_FOR_LATEST_RETAINED_ACCEPTANCE"), result["dependencyCountCoverage"])
    }

    @Test fun structuredTransportRecordsExposePhysicalRetriesSeparatelyFromLogicalInvocationFailure() {
        val summary = DiagnosticExportSummary()
        listOf(
            "2026-11-28T19:00:00Z I/Agent: PROVIDER_TRANSPORT_RECEIPT · invocationId=logical · physicalAttemptId=physical-a · stage=HTTP_CALL_START",
            "2026-11-28T19:00:01Z I/Agent: PROVIDER_TRANSPORT_RECEIPT · invocationId=logical · physicalAttemptId=physical-a · stage=RESPONSE_HEADERS",
            "2026-11-28T19:00:02Z I/Agent: PROVIDER_TRANSPORT_RECEIPT · invocationId=logical · physicalAttemptId=physical-b · stage=HTTP_CALL_START",
            "2026-11-28T19:00:03Z E/Model: INVOCATION_FINISHED · invocationId=logical · status=FAILED"
        ).forEach { summary.accept(structuredDiagnosticLine(it)) }
        val result = Json.parseToJsonElement(summary.line(0)).jsonObject
        assertEquals(JsonPrimitive(1), result["failedModelAttempts"])
        assertEquals(JsonPrimitive(2), result["physicalAttempts"])
        assertEquals(JsonPrimitive(1), result["observedTransmittedPhysicalAttempts"])
        assertEquals(JsonNull, result["unresolvedDependencies"])
        assertEquals(JsonNull, result["independentDefectCount"])
    }

    @Test fun recoveredMetadataIncidentKeepsObservedCountsAndReconciliationWithoutRemainingUnresolved() {
        val rows = listOf(
            "2026-11-12T12:00:00Z D/Network: incident_id=read-a · HTTP call failed: unexpected end of stream",
            "2026-11-12T12:00:01Z I/Gateway: CLIENT_EXCHANGE · incident_id=read-a · transport=TIMEOUT",
            "2026-11-12T12:00:02Z I/Gateway: CLIENT_EXCHANGE · incident_id=read-b · transport=TIMEOUT",
            "2026-11-12T12:00:03Z I/Gateway: METADATA_READ_OUTCOME · incident_id=read-a · outcome=COMPLETED",
            "2026-11-12T12:00:04Z I/Gateway: METADATA_READ_OUTCOME · incident_id=read-b · outcome=ATTEMPT_FAILED"
        )
        val tracker = DiagnosticIncidentTracker()
        rows.forEachIndexed { index, line -> tracker.index(line, "row-$index", null) }
        tracker.finishIndex()
        val summary = DiagnosticExportSummary()
        rows.forEachIndexed { index, line ->
            val association = tracker.accept(line, "row-$index", null)
            summary.accept(structuredDiagnosticLine(line, "current.log", captureIdentity = "row-$index", incidentId = association.id, incidentRoot = association.first, incidentOutcome = association.outcome))
        }
        val counts = Json.parseToJsonElement(summary.line(5)).jsonObject
        assertEquals(JsonPrimitive(3), counts["observedFailureRecords"])
        assertEquals(JsonPrimitive(2), counts["correlatedIncidents"])
        assertEquals(JsonPrimitive(1), counts["recoveredIncidents"])
        assertEquals(JsonPrimitive(1), counts["unresolvedIncidents"])
        assertEquals(JsonPrimitive(true), counts["sourceCountsReconcile"])
    }

    @Test fun failedTypedAdmissionCountsItsExplicitNotDispatchedEvidenceForEachInvocation() {
        val summary = DiagnosticExportSummary()
        repeat(4) { index ->
            val message = structuredDiagnosticEventMessage(
                "INVOCATION_FAILED",
                mapOf("status" to "FAILED", "invocationId" to "invoke-$index", "errorCode" to "REASONING_CAPABILITY_UNAVAILABLE", "failedStage" to "provider_admission", "dispatched" to false)
            )
            val line = structuredDiagnosticLine("2026-11-09T03:37:41Z E/Model: $message")
            summary.accept(line)
            summary.accept(line)
        }
        val counts = Json.parseToJsonElement(summary.line(0)).jsonObject
        assertEquals(JsonPrimitive(4), counts["failedModelAttempts"])
        assertEquals(JsonPrimitive(4), counts["notDispatchedModelAttempts"])
    }

    @Test fun failedStatusOrUnknownOutcomeAloneDoesNotInventAnUnsentRequest() {
        val summary = DiagnosticExportSummary()
        listOf("dispatched=true", "dispatchState=UNKNOWN_OUTCOME", "errorCode=TIMEOUT").forEachIndexed { index, evidence ->
            summary.accept(structuredDiagnosticLine("2026-11-09T03:37:41Z E/Model: INVOCATION_FAILED · invocationId=invoke-$index · status=FAILED · $evidence"))
        }
        val counts = Json.parseToJsonElement(summary.line(0)).jsonObject
        assertEquals(JsonPrimitive(3), counts["failedModelAttempts"])
        assertEquals(JsonPrimitive(0), counts["notDispatchedModelAttempts"])
    }

    @Test fun oneRejectedAttemptRetainsEveryFailureObservationWithoutTriplingIncidentCount() {
        val tracker = DiagnosticIncidentTracker()
        val summary = DiagnosticExportSummary()
        fun event(id: String, tag: String, level: String, name: String, fields: Map<String, Any?>): DiagnosticIncidentTracker.Association {
            val line = "2026-11-08T14:19:40Z $level/$tag: eventId=$id · " + structuredDiagnosticEventMessage(name, fields)
            val association = tracker.accept(line, id, null)
            summary.accept(structuredDiagnosticLine(line, "current.log", captureIdentity = id, incidentId = association.id, incidentRoot = association.first))
            return association
        }
        val readiness = event("readiness", "LocalConnection", "W", "LLAMA_READINESS", mapOf("runId" to "run-1", "invocationId" to "invoke-1", "gatewayReady" to false))
        val model = event("finish", "Model", "W", "INVOCATION_FINISHED", mapOf("runId" to "run-1", "invocationId" to "invoke-1", "incidentId" to "invoke-1", "status" to "NOT_DISPATCHED"))
        val terminal = event("terminal", "Agent", "I", "RUN_TERMINAL", mapOf("runId" to "run-1", "invocationId" to "invoke-1", "causalIncidentId" to "invoke-1", "status" to "FAILED", "reason" to "REASONING_OFF_UNSUPPORTED"))
        assertTrue(readiness.first)
        assertFalse(model.first)
        assertFalse(terminal.first)
        assertEquals(readiness.id, model.id)
        assertEquals(readiness.id, terminal.id)
        summary.accept("""{"kind":"duplicate_reference_batch","referenceCount":1,"references":[]}""")
        val counts = Json.parseToJsonElement(summary.line(4)).jsonObject
        assertEquals(JsonPrimitive(3L), counts["observedFailureRecords"])
        assertEquals(JsonPrimitive(1), counts["correlatedIncidents"])
        assertEquals(JsonPrimitive(1), counts["failedRunAttempts"])
        assertEquals(JsonPrimitive(1), counts["failedModelAttempts"])
        assertEquals(JsonPrimitive(1), counts["notDispatchedModelAttempts"])
        assertEquals(JsonPrimitive(true), counts["sourceCountsReconcile"])
        assertEquals(JsonNull, counts["independentDefectCount"])
    }

    @Test fun separatePhysicalAttemptsStaySeparateAndSimilarTextDoesNotInventACausalLink() {
        val tracker = DiagnosticIncidentTracker()
        fun record(id: String, message: String) = tracker.accept("2026-11-08T14:19:40Z E/Model: $message", id, null)
        val first = record("first", "Segment invoke-1 · status=FAILED · connection failed")
        val finish = record("finish", "Finished invoke-1 · incidentId=invoke-1 · status=FAILED · parentRunId=run-1")
        val second = record("second", "Segment invoke-2 · status=FAILED · connection failed")
        val unlinked = tracker.accept("2026-11-08T14:19:40Z I/Agent: RUN_TERMINAL · runId=run-1 · status=FAILED · reason=CONNECTION", "unlinked", null)
        assertEquals(first.id, finish.id)
        assertFalse(finish.first)
        assertTrue(second.first)
        assertTrue(unlinked.first)
        assertEquals("unlinked", unlinked.id)
    }

    @Test fun identityLimitIsExplicitRatherThanClaimingAnExactFailureCount() {
        val summary = DiagnosticExportSummary(maximumIdentities = 1)
        repeat(2) { index ->
            summary.accept(structuredDiagnosticLine("2026-11-08T14:19:40Z I/Agent: RUN_TERMINAL · runId=run-$index · status=FAILED · reason=CONNECTION"))
        }
        val counts = Json.parseToJsonElement(summary.line(0)).jsonObject
        assertEquals(JsonPrimitive("IDENTITY_LIMIT_LOWER_BOUND"), counts["countCoverage"])
        assertEquals(JsonPrimitive(1), counts["failedRunAttempts"])
    }

    @Test fun missingAttemptIdentitiesAreReportedAsUnknownInsteadOfInventingCounts() {
        val summary = DiagnosticExportSummary()
        summary.accept(structuredDiagnosticLine("2026-11-08T14:19:40Z I/Agent: RUN_TERMINAL · status=FAILED · reason=CONNECTION"))
        summary.accept(structuredDiagnosticLine("2026-11-08T14:19:40Z W/Model: INVOCATION_FINISHED · status=FAILED"))
        val counts = Json.parseToJsonElement(summary.line(0)).jsonObject
        assertEquals(JsonPrimitive("UNIDENTIFIED_ATTEMPTS_LOWER_BOUND"), counts["countCoverage"])
        assertEquals(JsonPrimitive(0), counts["failedRunAttempts"])
        assertEquals(JsonPrimitive(0), counts["failedModelAttempts"])
        assertEquals(JsonPrimitive(1L), counts["unidentifiedFailedRunRecords"])
        assertEquals(JsonPrimitive(1L), counts["unidentifiedFailedModelRecords"])
    }
}
