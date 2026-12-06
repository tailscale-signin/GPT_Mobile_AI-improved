package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubDiagnosisLedgerTest {
    private val head = "a".repeat(40)
    private val contract = json("""{"binding":"task","repository":"owner/repo","source_message_id":7,"requested_actions":"Diagnose the failed test"}""")
    private val empty = JsonObject(emptyMap())

    @Test fun publicObservationAndInterpretationRemainDifferentAfterRestartAndEmptyExtraction() {
        val receipts = mapOf("ev_first" to receipt("ev_first", """{"status":"failure"}"""))
        val report = json("""{"claims":[{"kind":"fact","status":"VERIFIED","receipt_id":"ev_first","pointer":"/status","observed":"failure"},{"kind":"inferred","status":"INFERRED","text":"The failing stage may explain the interrupted task.","sources":[{"status":"VERIFIED","receipt_id":"ev_first","pointer":"/status","observed":"failure"}]}]}""")
        val first = GitHubDiagnosisLedger.project(report, receipts, contract, null, 10)
        val restored = GitHubDiagnosisLedger.project(empty, receipts, contract, Json.parseToJsonElement(first.toString()).jsonObject, 20)
        val rows = entries(restored)
        assertEquals(setOf(JsonPrimitive("OBSERVATION"), JsonPrimitive("INFERENCE")), rows.map { it["kind"] }.toSet())
        val hypothesis = rows.single { it["kind"] == JsonPrimitive("INFERENCE") }
        assertEquals(JsonPrimitive("UNTESTED_HYPOTHESIS"), hypothesis["state"])
        assertEquals(JsonPrimitive("REQUIRED_NOT_RUN"), hypothesis.getValue("disconfirming_check").jsonObject["state"])
        assertEquals(JsonPrimitive("NOT_ESTABLISHED"), hypothesis["causal_reproduction"])
        assertEquals(entries(first), rows)
        assertEquals(JsonPrimitive(false), restored["execution_authority"])
    }

    @Test fun successfulLaterAttemptIsRetainedAsCounterevidenceWithoutClaimingCauseOrFix() {
        val receipts = linkedMapOf("ev_log" to nativeDiagnosis())
        val first = GitHubDiagnosisLedger.project(empty, receipts, contract, null, 10)
        receipts["ev_run"] = receipt("ev_run", """{"workflow_runs":[{"id":42,"run_attempt":2,"head_sha":"$head","status":"completed","conclusion":"success"}]}""")
        val later = GitHubDiagnosisLedger.project(empty, receipts, contract, first, 20)
        val hypotheses = entries(later).filter { it["kind"] == JsonPrimitive("INFERENCE") }
        assertEquals(1, hypotheses.size)
        val row = hypotheses.single()
        assertEquals(JsonPrimitive("COUNTEREVIDENCE_REQUIRES_REVIEW"), row["state"])
        val opposing = (row.getValue("opposing_evidence") as JsonArray).single().jsonObject
        assertEquals(JsonPrimitive("ev_run"), opposing["receipt_id"])
        assertEquals(JsonPrimitive("/workflow_runs/0/conclusion"), opposing["pointer"])
        assertEquals(JsonPrimitive(false), row.getValue("disconfirming_check").jsonObject["controlled_causal_comparison_complete"])
        assertEquals(JsonPrimitive("NOT_ESTABLISHED"), row["causal_reproduction"])
        assertFalse(later.toString().contains("REPRODUCED_CAUSE"))
        val unavailable = GitHubDiagnosisLedger.project(empty, mapOf("ev_log" to nativeDiagnosis()), contract, later, 30)
        val retained = entries(unavailable).single { it["kind"] == JsonPrimitive("INFERENCE") }
        assertEquals(row["opposing_evidence"], retained["opposing_evidence"])
        assertEquals(JsonPrimitive(0), retained["opposing_evidence_available"])
        assertEquals(JsonPrimitive("RECORDED_COUNTEREVIDENCE_UNAVAILABLE"), retained.getValue("disconfirming_check").jsonObject["state"])
    }

    @Test fun otherRevisionRunOrNonLaterAttemptCannotDisconfirmBoundHypothesis() {
        val cases = listOf(
            """{"id":42,"run_attempt":2,"head_sha":"${"b".repeat(40)}","status":"completed","conclusion":"success"}""",
            """{"id":43,"run_attempt":2,"head_sha":"$head","status":"completed","conclusion":"success"}""",
            """{"id":42,"run_attempt":1,"head_sha":"$head","status":"completed","conclusion":"success"}""",
            """{"id":42,"run_attempt":2,"head_sha":"$head","status":"in_progress","conclusion":"success"}"""
        )
        for (value in cases) {
            val ledger = GitHubDiagnosisLedger.project(empty, mapOf("ev_log" to nativeDiagnosis(), "ev_other" to receipt("ev_other", value)), contract, null, 10)
            assertTrue(entries(ledger).all { (it.getValue("opposing_evidence") as JsonArray).isEmpty() })
        }
    }

    @Test fun missingOrRevokedEvidencePreservesHypothesisOnlyAsUnavailable() {
        val first = GitHubDiagnosisLedger.project(empty, mapOf("ev_log" to nativeDiagnosis()), contract, null, 10)
        val revoked = JsonObject(nativeDiagnosis() + ("verification_eligible" to JsonPrimitive(false)))
        for (receipts in listOf(emptyMap(), mapOf("ev_log" to revoked))) {
            val next = GitHubDiagnosisLedger.project(empty, receipts, contract, first, 20)
            assertTrue(entries(next).isNotEmpty())
            assertTrue(entries(next).all { it["state"] == JsonPrimitive("SOURCE_EVIDENCE_UNAVAILABLE") && it["source_evidence_available"] == JsonPrimitive(false) })
        }
    }

    @Test fun anotherTaskCannotInheritHypothesesAndForgedPromotionDoesNotSurvive() {
        val receipts = mapOf("ev_log" to nativeDiagnosis())
        val first = GitHubDiagnosisLedger.project(empty, receipts, contract, null, 10)
        val changed = JsonObject(contract + ("binding" to JsonPrimitive("another-task")))
        assertTrue(entries(GitHubDiagnosisLedger.project(empty, receipts, changed, first, 20)).isEmpty())
        val forged = JsonObject(first + ("entries" to JsonArray(entries(first).map { JsonObject(it + ("kind" to JsonPrimitive("REPRODUCED_CAUSE"))) })))
        assertTrue(entries(GitHubDiagnosisLedger.project(empty, emptyMap(), contract, forged, 20)).isEmpty())
    }

    @Test fun observedValueAndReceiptEligibilityAreCheckedBeforeRetainingPublicInference() {
        val source = receipt("ev_first", """{"status":"failure"}""")
        val report = json("""{"claims":[{"kind":"inferred","status":"INFERRED","text":"The model was slow.","sources":[{"status":"VERIFIED","receipt_id":"ev_first","pointer":"/model_latency_ms","observed":9}]}]}""")
        assertTrue(entries(GitHubDiagnosisLedger.project(report, mapOf("ev_first" to source), contract, null, 10)).isEmpty())
        val valid = json("""{"claims":[{"kind":"inferred","status":"INFERRED","text":"A failure is recorded.","sources":[{"status":"VERIFIED","receipt_id":"ev_first","pointer":"/status","observed":"failure"}]}]}""")
        for (field in listOf("trusted", "success", "verification_eligible")) {
            assertTrue(entries(GitHubDiagnosisLedger.project(valid, mapOf("ev_first" to JsonObject(source + (field to JsonPrimitive(false)))), contract, null, 10)).isEmpty())
        }
    }

    @Test fun largeClaimSetAndNativeHistoryStayWithinPublishedLedgerCapacity() {
        val receipts = mapOf("ev_first" to receipt("ev_first", """{"status":"failure"}"""))
        val claims = JsonArray(List(128) { index -> json("""{"kind":"inferred","status":"INFERRED","text":"Hypothesis $index ${"x".repeat(1000)}","sources":[{"status":"VERIFIED","receipt_id":"ev_first","pointer":"/status","observed":"failure"}]}""") })
        val ledger = GitHubDiagnosisLedger.project(buildJsonObject { put("claims", claims) }, receipts, contract, null, 10)
        assertTrue(entries(ledger).size <= 32)
        assertTrue(ledger.toString().encodeToByteArray().size <= 64 * 1024)
        assertTrue((ledger.getValue("omitted_entries") as JsonPrimitive).content.toInt() > 0)
    }

    private fun nativeDiagnosis() = receipt("ev_log", """{"head_sha":"$head","run_id":42,"run_attempt":1,"job_id":7,"diagnosis":[{"source":"JOB_LOG","category":"CODE_OR_TEST","confidence":"LOG_PATTERN_HYPOTHESIS_NOT_CONFIRMED_ROOT_CAUSE","matching_changed_paths":["src/Test.kt"]}]}""")

    private fun receipt(id: String, result: String) = buildJsonObject {
        put("schema", "github.evidence.v1")
        put("receipt_id", id)
        put("binding", "task")
        put("repository", "owner/repo")
        put("trusted", true)
        put("success", true)
        put("verification_eligible", true)
        put("tool", "github_ci")
        put("result", Json.parseToJsonElement(result))
    }

    private fun entries(ledger: JsonObject) = (ledger.getValue("entries") as JsonArray).map { it.jsonObject }
    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject
}
