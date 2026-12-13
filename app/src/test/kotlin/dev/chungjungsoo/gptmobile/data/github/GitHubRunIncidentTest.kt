package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class GitHubRunIncidentTest {
    private fun json(value: String): JsonObject = Json.parseToJsonElement(value).jsonObject

    private fun failure(id: String = "network", run: String = "run", code: String = "GITHUB_TRANSIENT_NETWORK") = json(
        """{"source_run_id":"$run","trusted":true,"success":false,"receipt_id":"$id","call_id":"$id-call","tool":"github_pr_inspect__api","arguments":{"action":"context","body":"private text"},"error_code":"$code","execution":{"http_status":503,"pr_read_stage":"FILES","pr_completed_stages":["METADATA"],"observed_pr_head_sha":"${"a".repeat(40)}"}}"""
    )

    @Test fun admissionStopDoesNotInheritHistoricalNetworkFailureAsItsCause() {
        val verdict = json("""{"task_outcome":"BLOCKED","stop_reason":{"code":"CANDIDATE_ADMISSION_BLOCKED"},"recovery_action":"RESTORE_CANDIDATE_TOOL_ADMISSION"}""")
        val incident = GitHubRunIncident.project("run", 100, listOf(failure()), verdict)
        assertEquals(JsonPrimitive("CANDIDATE_ADMISSION_BLOCKED"), incident["error_code"])
        assertEquals(JsonPrimitive("CURRENT_VERDICT"), incident["error_code_scope"])
        assertEquals(JsonPrimitive("NOT_ESTABLISHED"), incident["failure_receipt_causality"])
        assertEquals(JsonPrimitive("GITHUB_TRANSIENT_NETWORK"), incident["last_failed_error_code"])
        assertEquals(JsonPrimitive(GitHubEvidenceBook.digest("network")), incident["last_failed_receipt_sha256"])
        assertEquals(JsonPrimitive("HISTORICAL_RUN_OBSERVATION"), incident["last_failed_receipt_scope"])
        for (field in listOf("failed_receipt_sha256", "call_id_sha256", "operation", "action", "http_status", "pr_read_stage", "pr_completed_stages", "observed_pr_head_sha")) {
            assertNull("Historical $field must not become a causal field", incident[field])
        }
        assertFalse(incident.toString().contains("private text"))
    }

    @Test fun explicitBlockingReceiptWinsOverANewerUnrelatedFailure() {
        val verdict = json("""{"task_outcome":"PARTIAL","stop_reason":{"code":"RECORDED_OPERATION_BLOCKERS","blocking_capabilities":[{"receipt_ids":["bound"]}]}}""")
        val incident = GitHubRunIncident.project("run", 100, listOf(failure("bound", code = "GITHUB_TRANSIENT_SERVER"), failure("later")), verdict)
        assertEquals(JsonPrimitive("GITHUB_TRANSIENT_SERVER"), incident["error_code"])
        assertEquals(JsonPrimitive("VERDICT_RECEIPT"), incident["error_code_scope"])
        assertEquals(JsonPrimitive("BOUND_TO_VERDICT"), incident["failure_receipt_causality"])
        assertEquals(JsonPrimitive(GitHubEvidenceBook.digest("bound")), incident["failed_receipt_sha256"])
        assertEquals(JsonPrimitive(GitHubEvidenceBook.digest("later")), incident["last_failed_receipt_sha256"])
        assertEquals(JsonPrimitive("github_pr"), incident["operation"])
        assertEquals(JsonPrimitive(503), incident["http_status"])
        assertEquals(JsonPrimitive("FILES"), incident["pr_read_stage"])
    }

    @Test fun matchingFailureCodeAloneDoesNotProveReceiptCausality() {
        val verdict = json("""{"task_outcome":"BLOCKED","failure_code":"GITHUB_TRANSIENT_NETWORK"}""")
        val incident = GitHubRunIncident.project("run", 100, listOf(failure()), verdict)
        assertEquals(JsonPrimitive("GITHUB_TRANSIENT_NETWORK"), incident["error_code"])
        assertNull(incident["failed_receipt_sha256"])
        assertNull(incident["http_status"])
        assertEquals(JsonPrimitive("NOT_ESTABLISHED"), incident["failure_receipt_causality"])
    }

    @Test fun foreignRunAndMalformedReceiptReferencesCannotBindAnIncident() {
        val verdict = json("""{"task_outcome":"PARTIAL","stop_reason":{"code":"RECORDED_OPERATION_BLOCKERS","blocking_capabilities":[null,{"receipt_ids":["foreign",false,17]},{"receipt_ids":{}}]}}""")
        val incident = GitHubRunIncident.project("run", 100, listOf(failure(), failure("foreign", "other")), verdict)
        assertEquals(JsonPrimitive("RECORDED_OPERATION_BLOCKERS"), incident["error_code"])
        assertNull(incident["failed_receipt_sha256"])
        assertFalse(incident.toString().contains(GitHubEvidenceBook.digest("foreign")))
    }

    @Test fun currentToolFailureRetainsItsOwnTransportEvidence() {
        val incident = GitHubRunIncident.project("run", 100, listOf(failure()), null)
        assertEquals(JsonPrimitive("TOOL_FAILURE"), incident["phase"])
        assertEquals(JsonPrimitive("GITHUB_TRANSIENT_NETWORK"), incident["error_code"])
        assertEquals(JsonPrimitive("CURRENT_TOOL_FAILURE"), incident["error_code_scope"])
        assertEquals(JsonPrimitive(GitHubEvidenceBook.digest("network")), incident["failed_receipt_sha256"])
        assertEquals(JsonPrimitive(503), incident["http_status"])
    }

    @Test fun unknownVerdictCauseStaysUnknownAndLatestSuccessRemainsAvailable() {
        val success = json("""{"source_run_id":"run","success":true,"trusted":true,"receipt_id":"completed"}""")
        val incident = GitHubRunIncident.project("run", 100, listOf(failure(), success), json("""{"task_outcome":"PARTIAL"}"""))
        assertNull(incident["error_code"])
        assertNull(incident["failed_receipt_sha256"])
        assertEquals(JsonPrimitive(GitHubEvidenceBook.digest("completed")), incident["last_successful_receipt_sha256"])
        assertEquals(JsonPrimitive("GITHUB_TRANSIENT_NETWORK"), incident["last_failed_error_code"])
    }
}
