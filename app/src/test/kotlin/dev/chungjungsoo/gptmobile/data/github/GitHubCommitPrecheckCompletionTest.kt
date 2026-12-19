package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubCommitPrecheckCompletionTest {
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject
    private val tool = "github_context__selected"
    private val tools = listOf(GitHubOperationTool.definition("github_context", tool))
    private val task = "Test all GitHub tools ${GitHubChecklistScope.BOUNDED_SCOPE}"
    private val restart = json("""{"action":"commits","owner":"owner","repo":"project","ref":"main","page":1,"per_page":10,"verify_live":true}""")

    // Operation coverage and the exact rejected query's completion are independent proofs.
    private val qualifiedRows = JsonArray(listOf(json("""{"id":"github_context:commits","required":true,"status":"RECOVERED"}""")))

    private fun records(ref: String): Map<String, JsonObject> {
        val rejectedArguments = JsonObject(restart.filterKeys { it != "verify_live" } + ("page" to JsonPrimitive(7)))
        val successfulArguments = JsonObject(restart + ("ref" to JsonPrimitive(ref)))
        return linkedMapOf(
            "rejected" to json("""{"trusted":true,"success":false,"dispatched":false,"tool":"$tool","binding":"task","repository":"owner/project","arguments":$rejectedArguments,"error_code":"GITHUB_PAGINATION_INCOMPLETE","result":{"pagination_complete":false,"last_remote_page":6,"complete":false,"traversal_state":"INCOMPLETE","correction_call":{"tool":"$tool","arguments":$restart}}}"""),
            "success" to json("""{"trusted":true,"success":true,"dispatched":true,"evidence_origin":"LIVE","tool":"$tool","binding":"task","repository":"owner/project","arguments":$successfulArguments,"result":{"items":[],"has_more":false,"complete":true}}""")
        )
    }

    @Test fun boundedCompletionRetainsAnUnresolvedRestartDespiteQualifiedOperationRows() {
        val records = records("another-branch")
        assertEquals(JsonPrimitive(1), GitHubTestChecklist.paginationResume(task, records, tools, 20)["required_pending_count"])
        assertFalse(GitHubTestChecklist.capabilitiesComplete(task, records, tools, evaluatedCapabilities = qualifiedRows))
    }

    @Test fun exactFreshQueryRecoveryAllowsBoundedCompletion() {
        val records = records("main")
        assertEquals(JsonPrimitive(0), GitHubTestChecklist.paginationResume(task, records, tools, 20)["required_pending_count"])
        assertTrue(GitHubTestChecklist.capabilitiesComplete(task, records, tools, evaluatedCapabilities = qualifiedRows))
    }
}
