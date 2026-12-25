package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolCapability
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubDecisionTool
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubDecisionReceiptRecoveryTest {
    private val head = "a".repeat(40)
    private val parent = "b".repeat(40)
    private val task = "Review the selected branch against its base."
    private val tools = listOf(
        AgentToolDefinition("github_context", "Read context", json("""{"type":"object","properties":{"action":{"type":"string"},"ref":{"type":"string"},"base_sha":{"type":"string"},"commit_sha":{"type":"string"}},"required":["action"]}""")),
        AgentToolDefinition("github_decide", "Choose baseline", json("{}"), capabilities = setOf(AgentToolCapability.USER_DECISION))
    )

    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject

    @Test fun answeredChoiceSurvivesPendingReceiptAndRestart() = runTest {
        val stored = linkedMapOf<String, JsonObject>()
        fun book() = GitHubEvidenceBook(
            "decision-test",
            "owner/repo",
            "main",
            setOf("github_context"),
            now = { 1000L },
            load = { stored[it] },
            save = { key, value -> stored[key] = value },
            retainedIds = { stored.filterValues { it["receipt_id"] != null }.keys.toList() }
        )
        val first = book()
        suspend fun read(id: String, args: JsonObject, body: JsonObject) {
            val call = ProviderEvent.ToolCall(id, "github_context", args)
            first.observe(call, AgentToolResult(id, ToolResultContent.Json(body), false))
        }
        read("status", json("""{"action":"status"}"""), json("""{"branch":"main","default_branch":"main","commit_sha":"$head"}"""))
        read("parent", json("""{"action":"commit","ref":"$head"}"""), json("""{"commit_sha":"$head","parents":[{"sha":"$parent"}]}"""))
        val offered = requireNotNull(GitHubReviewComparison.plan(task, tools, first.snapshot().first)?.nextCall)
        first.observe(offered, AgentToolResult(offered.callId, ToolResultContent.Json(json("""{"status":"GITHUB_CHOICE_PENDING"}""")), true, sharedResult = true, dispatched = false, errorCode = GitHubDecisionTool.PENDING))
        first.observe(offered, AgentToolResult(offered.callId, ToolResultContent.Json(json("""{"user_answer":"Before this commit (${parent.take(12)})","cancelled":false,"expected_head_sha":"$head"}""")), false, sharedResult = true, dispatched = false))
        val restored = book()
        restored.restore()
        val receipts = restored.snapshot().first
        assertEquals(2, receipts.values.count { it["tool"] == JsonPrimitive("github_decide") })
        // Even a late replay of the old pending receipt cannot mask the answer.
        val pending = receipts.values.single { it["error_code"] == JsonPrimitive(GitHubDecisionTool.PENDING) }
        val plan = requireNotNull(GitHubReviewComparison.plan(task, tools, receipts + ("late-pending" to pending)))
        val compare = requireNotNull(plan.nextCall)
        assertEquals(JsonPrimitive(parent), compare.arguments["base_sha"])
        assertEquals(JsonPrimitive(head), compare.arguments["commit_sha"])
        assertNotNull(plan.checkpoint["baseline_decision_receipt_id"])
        assertTrue(stored.values.any { it["success"] == JsonPrimitive(true) && it["tool"] == JsonPrimitive("github_decide") })
    }
}
