package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubCommitPrecheckRecoveryTest {
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject
    private val tool = "github_context__selected"
    private val tools = listOf(GitHubOperationTool.definition("github_context", tool))
    private val task = "Test all GitHub tools and complete remaining pagination"
    private val request = json("""{"action":"commits","owner":"owner","repo":"project","ref":"main","page":7,"per_page":10}""")
    private val restart = JsonObject(request + mapOf("page" to JsonPrimitive(1), "verify_live" to JsonPrimitive(true)))
    private val recipe = json("""{"tool":"$tool","arguments":$restart}""")

    private fun rejected(page: Int = 7): JsonObject {
        val arguments = JsonObject(request + ("page" to JsonPrimitive(page)))
        return json("""{"trusted":true,"success":false,"dispatched":false,"tool":"$tool","binding":"task","repository":"owner/project","arguments":$arguments,"error_code":"GITHUB_PAGINATION_INCOMPLETE","result":{"pagination_complete":false,"last_remote_page":6,"complete":false,"traversal_state":"INCOMPLETE","correction_call":$recipe}}""")
    }

    private fun restarted(success: Boolean, binding: String = "task", repository: String = "owner/project", arguments: JsonObject = restart): JsonObject =
        json("""{"trusted":true,"success":$success,"dispatched":true,"tool":"$tool","binding":"$binding","repository":"$repository","arguments":$arguments,"result":{"items":[],"has_more":false,"complete":true}}""")

    @Test fun rejectedCommitPageRemainsPendingWithItsExecutableRestart() {
        val state = GitHubTestChecklist.paginationResume(task, mapOf("rejected" to rejected()), tools, 20)
        assertEquals(JsonPrimitive(false), state["complete"])
        assertEquals(JsonPrimitive(1), state["pending_count"])
        assertEquals(JsonPrimitive(1), state["pending_restart_count"])
        assertEquals(JsonPrimitive(1), state["required_pending_count"])
        assertEquals(recipe, state["next_call"])
        assertTrue(state.getValue("next_action").toString().contains("next_call"))
    }

    @Test fun undispatchedCommitRejectionsDoNotExhaustRemoteSampleAllowance() {
        val records = linkedMapOf("first" to rejected(), "second" to rejected(8))
        val state = GitHubTestChecklist.paginationResume("Test all GitHub tools with sampled pagination", records, tools, 20)
        assertEquals(JsonPrimitive(0), state["remote_samples_spent"])
        assertEquals(recipe, state["next_call"])
        assertEquals(JsonPrimitive(1), state["pending_restart_count"])
        assertEquals(JsonPrimitive(false), state["complete"])
    }

    @Test fun failedRestartKeepsTheBlockerWithoutRepeatingTheRead() {
        val records = linkedMapOf("rejected" to rejected(), "restart" to restarted(false))
        val state = GitHubTestChecklist.paginationResume(task, records, tools, 20)
        assertEquals(JsonPrimitive(false), state["complete"])
        assertEquals(JsonPrimitive(1), state["pending_restart_count"])
        assertFalse("next_call" in state)
        assertTrue(state.getValue("next_action").toString().contains("blocker"))
    }

    @Test fun onlySuccessfulRestartOnTheSameTaskRepositoryAndQueryRetiresTheBlocker() {
        for (unrelated in listOf(
            restarted(true, binding = "other-task"),
            restarted(true, repository = "owner/other"),
            restarted(true, arguments = JsonObject(restart + ("ref" to JsonPrimitive("another-branch")))),
            JsonObject(restarted(true) + ("tool" to JsonPrimitive("github_context__other"))),
            JsonObject(restarted(true) + ("verification_eligible" to JsonPrimitive(false)))
        )) {
            val state = GitHubTestChecklist.paginationResume(task, linkedMapOf("rejected" to rejected(), "unrelated" to unrelated), tools, 20)
            assertEquals(unrelated.toString(), JsonPrimitive(false), state["complete"])
            assertEquals(JsonPrimitive(1), state["pending_restart_count"])
        }
        val recovered = linkedMapOf("rejected" to rejected(), "restart" to restarted(true))
        val state = GitHubTestChecklist.paginationResume(task, recovered, tools, 20)
        assertEquals(JsonPrimitive(true), state["complete"])
        assertEquals(JsonPrimitive(0), state["pending_restart_count"])
        assertEquals(JsonPrimitive(0), state["pending_count"])
        assertFalse("next_call" in state)
        assertEquals(JsonPrimitive("retrieval complete at observation"), GitHubTestChecklist.inventoryCoverage(recovered).single().jsonObject["coverage"])
    }

    @Test fun restartRetainsTheBlockerWhenToolOrCallBudgetIsUnavailable() {
        val records = mapOf("rejected" to rejected())
        for (state in listOf(
            GitHubTestChecklist.paginationResume(task, records, emptyList(), 20),
            GitHubTestChecklist.paginationResume(task, records, tools, 0)
        )) {
            assertEquals(JsonPrimitive(false), state["complete"])
            assertEquals(JsonPrimitive(1), state["pending_restart_count"])
            assertFalse("next_call" in state)
        }
    }
}
