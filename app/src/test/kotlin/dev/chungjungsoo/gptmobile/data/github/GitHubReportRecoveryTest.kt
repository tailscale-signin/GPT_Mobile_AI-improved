package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubReportRecoveryTest {
    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject

    @Test fun actualFailedResourceDeterminesRecoveryEvenWhenManyCallsRemain() {
        val report = json("""{"stage_budget":{"remaining_calls":202},"remaining_requirements":[{"id":"accepted","acceptance_mismatch":"ACCEPTANCE_MAPPING_REQUIRED"}]}""")
        val cases = mapOf(
            "REPLAY_EVIDENCE_REQUIRED" to "SAVED_PAGE_NOTES",
            "ARGUMENT_REPAIR_EXHAUSTED" to "TOOL_ARGUMENTS",
            "REQUIRED_TOOL_CAPABILITY_UNAVAILABLE" to "AUTHORIZED_TOOL_CAPABILITY",
            "GITHUB_TOOL_CONTEXT_BUDGET" to "CONTEXT_CAPACITY",
            "GITHUB_EVIDENCE_REQUIRED" to "ACCEPTANCE_MAPPING"
        )
        for ((code, resource) in cases) {
            val guidance = GitHubReportRecovery.guidance(code, report)!!
            assertEquals(resource, guidance.resource)
            assertFalse(guidance.action.contains("BUDGET_EXHAUSTED"))
            val fields = GitHubReportRecovery.diagnostics(guidance, report)
            assertEquals(JsonPrimitive("TASK_ACCEPTANCE"), fields["state_scope"])
            assertEquals(JsonPrimitive("TASK_ACCEPTANCE"), fields["resume_scope"])
            assertEquals(JsonPrimitive("accepted"), fields["next_requirement_id"])
            assertEquals(JsonPrimitive(false), fields["provider_output_evaluated"])
            assertFalse("resume_allowed" in fields)
            assertFalse("completion_verified" in fields)
        }
    }

    @Test fun unknownFailuresAndRealBudgetCodesKeepTheirExistingOwner() {
        for (code in listOf("UNRECOGNIZED_PROVIDER_FAILURE", "GITHUB_TASK_BUDGET_EXHAUSTED", "GITHUB_EXTRACTION_OUTPUT_LIMIT")) {
            assertNull(GitHubReportRecovery.guidance(code))
        }
        val proof = GitHubReportRecovery.guidance("GITHUB_EVIDENCE_REQUIRED")!!
        assertEquals("ACCEPTANCE_PROOF", proof.resource)
        assertTrue(proof.description.contains("does not complete"))
    }
}
