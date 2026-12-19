package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.diagnostics.TaskCriterionState
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubCriterionTelemetryTest {
    private val request = GitHubEvidenceBook.digest("Inspect private repository instructions")
    private val receipt = buildJsonObject {
        put("binding", "task")
        put("trusted", true)
        put("success", true)
        put("result", "private repository source")
    }
    private val receipts = mapOf("receipt-1" to receipt)

    private fun observe(previous: JsonObject?, current: JsonObject) = GitHubCriterionTelemetry.transitions(previous, current, receipts)

    @Test fun onlyChangedPersistedStatesAreObservedWithQualifiedEvidenceForPassAndFail() {
        val pending = report(row("NOT_TESTED"))
        assertTrue(observe(null, pending).isEmpty())
        val passed = report(qualified("PASS"))
        val observation = observe(pending, passed).single()
        assertEquals(TaskCriterionState.PASS, observation.criterionState)
        assertEquals(TaskCriterionState.NOT_TESTED, observation.previousCriterionState)
        assertTrue(observation.valid())
        assertFalse(observation.json().toString().contains("private"))
        assertTrue(observe(passed, passed).isEmpty())
        assertTrue(observe(pending, report(row("PASS"))).isEmpty())
        assertTrue(observe(pending, report(row("FAIL"))).isEmpty())
        val failed = observe(passed, report(qualified("FAIL"))).single()
        assertEquals(TaskCriterionState.PASS, failed.previousCriterionState)
        assertEquals(TaskCriterionState.FAIL, failed.criterionState)
    }

    @Test fun preservedAssessmentAndChangedTaskCannotBecomeFreshCriterionProgress() {
        val passed = report(qualified("PASS"))
        val restored = report(JsonObject(qualified("PASS") + ("evaluation_state" to JsonPrimitive("NOT_REEVALUATED"))))
        assertTrue(observe(null, restored).isEmpty())
        val foreign = JsonObject(passed + ("request_digest" to JsonPrimitive("e".repeat(64))))
        assertTrue(observe(null, foreign).isEmpty())
        val blocked = report(row("BLOCKED"))
        val transition = observe(passed, blocked).single()
        assertEquals(TaskCriterionState.PASS, transition.previousCriterionState)
        assertEquals(TaskCriterionState.BLOCKED, transition.criterionState)
        assertEquals(null, transition.evidenceDigest)
    }

    @Test fun scopeMismatchDuplicateCriteriaAndExcludedRowsDoNotAcquireTelemetry() {
        val passed = qualified("PASS")
        val mismatched = JsonObject(report(passed) + ("binding" to JsonPrimitive("foreign")))
        assertTrue(observe(null, mismatched).isEmpty())
        val duplicated = JsonObject(report(passed) + ("requirements" to JsonArray(listOf(passed, passed))))
        assertTrue(observe(null, duplicated).isEmpty())
        assertTrue(observe(null, report(JsonObject(passed + ("required" to JsonPrimitive(false))))).isEmpty())
        val corrupt = JsonObject(passed + (GitHubCriterionContinuity.KEY to JsonPrimitive("not a native proof")))
        assertTrue(observe(null, report(corrupt)).isEmpty())
        assertTrue(GitHubCriterionTelemetry.transitions(null, report(passed), emptyMap()).isEmpty())
        assertTrue(GitHubCriterionTelemetry.transitions(null, report(passed), mapOf("receipt-1" to JsonObject(receipt + ("result" to JsonPrimitive("changed source"))))).isEmpty())
    }

    private fun row(state: String) = buildJsonObject {
        put("id", "criterion-1")
        put("requirement", "Inspect private repository instructions")
        put("status", state)
        put("acceptance_state", state)
    }

    private fun qualified(state: String): JsonObject {
        val row = row(state)
        val basis = buildJsonObject {
            put("schema", "github.criterion-continuity.v1")
            put("authorization", "EVIDENCE_ONLY")
            put("binding", "task")
            put("request_digest", request)
            put("criterion_sha256", GitHubCriterionContinuity.criterionDigest(row))
            put("context_sha256", "a".repeat(64))
            put("receipt_fingerprints", buildJsonObject { put("receipt-1", GitHubReceiptLedger.fingerprint(receipt)) })
        }
        return JsonObject(row + (GitHubCriterionContinuity.KEY to basis) + ("evaluation_state" to JsonPrimitive("EVALUATED")))
    }

    private fun report(row: JsonObject) = buildJsonObject {
        put("binding", "task")
        put("request_digest", request)
        put("requirements", JsonArray(listOf(row)))
    }
}
