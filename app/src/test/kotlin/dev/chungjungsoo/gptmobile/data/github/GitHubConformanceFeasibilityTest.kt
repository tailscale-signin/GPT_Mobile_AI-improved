package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubConformanceFeasibilityTest {
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject
    private val dependencies = json("""{"mode":"FULL_CONFORMANCE","nodes":[{"capability":"github_context:repository","required":true,"readiness":"READY_NOW","required_fixture":"NOT_REQUIRED"},{"capability":"github_ci:logs","required":true,"readiness":"REQUIRES_READ_IDENTIFIER","required_fixture":"NOT_REQUIRED"},{"capability":"github_commit:branch","required":true,"readiness":"REQUIRES_APPROVAL","required_fixture":"TASK_OWNED_CONTENT_FIXTURE"}]}""")

    @Test fun elevenPreparedReadsRemainUsefulWhileAnUnapprovedWorkflowFixtureStaysBlocked() {
        val result = GitHubConformanceFeasibility.snapshot(dependencies, json("""{"cleanup_reserve":0,"verification_reserve":2}"""), 24, 11, 27, false, "MISSING_EXECUTED_JOB")
        assertEquals(JsonPrimitive("INDEPENDENT_READS_AVAILABLE"), result["state"])
        assertEquals(JsonPrimitive(22), result["read_allowance_after_reserves"])
        assertEquals(JsonPrimitive(0), result["ready_read_call_shortfall"])
        assertEquals(JsonPrimitive(3), result["fixture_call_shortfall"])
        assertEquals(JsonPrimitive("MISSING_EXECUTED_JOB"), result["workflow_dependency_observation"])
        assertEquals(JsonPrimitive(false), result["fixture_creation_admissible"])
        assertEquals(JsonPrimitive("FULL_CONFORMANCE"), result["accepted_mode"])
        assertEquals(JsonPrimitive(false), result["execution_verified"])
        assertEquals(JsonPrimitive(2), result["externally_blocked_count"])
        assertTrue(result["blocked_capabilities"].toString().contains("github_ci:logs"))
    }

    @Test fun absentBudgetRemainsUnknownInsteadOfBecomingExhaustedOrProvenSufficient() {
        val result = GitHubConformanceFeasibility.snapshot(dependencies, json("{}"), null, 11, 27, false, "MISSING_EXECUTED_JOB")
        assertEquals(JsonPrimitive(false), result["remaining_calls_known"])
        assertEquals(JsonNull, result["remaining_calls"])
        assertEquals(JsonNull, result["read_allowance_after_reserves"])
        assertEquals(JsonNull, result["fixture_call_shortfall"])
        assertEquals(JsonPrimitive("INDEPENDENT_READS_AVAILABLE"), result["state"])
        assertFalse(result.containsKey("qualified"))
    }

    @Test fun deadlineAndCleanupReservePreventCandidateCountsFromPretendingThereIsSpendableBudget() {
        val budget = json("""{"cleanup_reserve":4,"verification_reserve":2}""")
        val reserved = GitHubConformanceFeasibility.snapshot(dependencies, budget, 6, 11, 27, false, null)
        assertEquals(JsonPrimitive("RESERVED_OBLIGATIONS_ONLY"), reserved["state"])
        assertEquals(JsonPrimitive(0), reserved["read_allowance_after_reserves"])
        assertEquals(JsonPrimitive(11), reserved["ready_read_call_shortfall"])
        val expired = GitHubConformanceFeasibility.snapshot(dependencies, json("""{"stop_reason":"ACCEPTED_TASK_DEADLINE_REACHED"}"""), 100, 11, 27, true, null)
        assertEquals(JsonPrimitive("ACCEPTED_WINDOW_EXPIRED"), expired["state"])
        assertEquals(JsonPrimitive(true), expired["accepted_scope_unchanged"])
    }
}
