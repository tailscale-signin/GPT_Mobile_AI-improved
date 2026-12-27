package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AdaptiveBatchWindow
import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.GitHubReplayRecovery
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.IntelligentToolBatch
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.planIntelligentBatch
import dev.chungjungsoo.gptmobile.data.github.GitHubIssueQueue
import dev.chungjungsoo.gptmobile.data.github.GitHubLookupRoute
import dev.chungjungsoo.gptmobile.data.github.firstRead
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubSixLevelIssueTest {
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    private class Backend(private val body: String) : AgentTool {
        override val definition = AgentToolDefinition("github", "fixture", buildJsonObject {})
        val observed = mutableSetOf<Int>()

        override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
            assertEquals(JsonPrimitive("issue_context"), arguments["action"])
            val number = arguments.getValue("issue_number").jsonPrimitive.int
            assertTrue(observed.add(number))
            yield()
            val page = buildJsonObject {
                put(
                    "issue",
                    buildJsonObject {
                        put("number", number)
                        put("title", "Report $number")
                        put("state", "open")
                        put("body", body)
                    }
                )
                put("comments_continuation", JsonObject(arguments + ("action" to JsonPrimitive("issue_comments"))))
                put("history_continuation", JsonObject(arguments + ("action" to JsonPrimitive("issue_events"))))
            }
            return AgentToolResult(callId, ToolResultContent.Json(page), false)
        }
    }

    @Test fun thirteenReportsHaveDistinctReceiptsAndRespectTheAcceptedLevel() = runBlocking {
        val ids = (1..13).toList()
        val cohort = buildJsonObject {
            put("binding", "test")
            put("repository", "owner/repo")
            put("groups", JsonArray(ids.map { json("""{"issue_number":$it}""") }))
        }
        for (effort in IntelligenceEffort.entries) {
            val width = GitHubIssueQueue.evaluateWidth(effort, 65_536)
            val backend = Backend("Steps and observed result")
            val tool = GitHubOperationTool("github_issue", backend, effort.name, "github_issue__test", GitHubResultViews())
            val batch = IntelligentToolBatch(AdaptiveBatchWindow(20, width))
            val receipts = mutableListOf<JsonObject>()
            fun queue() = GitHubIssueQueue(cohort, emptyList(), receipts)
            var peak = 0
            var rounds = 0
            while (receipts.size < ids.size) {
                val queue = queue()
                val pending = queue.pending(queue.intakeCapacity(64 - receipts.size, width))
                assertTrue(pending.isNotEmpty())
                val calls = pending.map { number ->
                    val route = GitHubLookupRoute.Request(GitHubLookupRoute.ISSUE, number, null, null, newestFirst = false, filesOnly = false, patches = false)
                    requireNotNull(route.firstRead(listOf(tool.definition), "owner/repo", null, verifyLive = true)).copy(callId = "issue-$number")
                }
                val nodes = planIntelligentBatch(calls, mapOf(tool.definition.name to tool))
                assertTrue(nodes.all { it.parallelRead && it.dependencies.isEmpty() })
                val results = batch.execute(nodes, { tool.execute(it.callId, it.arguments) }, { _, _ -> }, { peak = maxOf(peak, it.active) })
                assertEquals(calls.map { it.callId }, results.map { it.callId })
                for ((call, result) in calls.zip(results)) {
                    assertFalse(result.isError)
                    val page = requireNotNull(GitHubReplayRecovery.envelope(result.content))
                    assertEquals(call.arguments["issue_number"], page.getValue("data").jsonObject.getValue("issue").jsonObject["number"])
                    receipts += buildJsonObject {
                        put("trusted", true)
                        put("success", true)
                        put("verification_eligible", true)
                        put("binding", "test")
                        put("repository", "owner/repo")
                        put("tool", call.name)
                        put("arguments", call.arguments)
                        put("result", (result.retainedContent as ToolResultContent.Json).value)
                    }
                }
                rounds++
            }
            assertEquals(ids.toSet(), backend.observed)
            assertEquals(width, peak)
            assertEquals((ids.size + width - 1) / width, rounds)
            assertEquals(JsonPrimitive(ids.size), queue().progress(null)["complete_report_receipts"])
        }
    }

    @Test fun oversizedBodyContinuesAtTheFirstUnreadCharacterAfterRestore() = runBlocking {
        val body = "Trace 🎯 \"escaped\"\n".repeat(365)
        val backend = Backend(body)
        val views = GitHubResultViews()
        val name = "github_issue__test"
        val tool = GitHubOperationTool("github_issue", backend, "scope", name, views)
        val read = tool.execute("read", json("""{"action":"context","owner":"owner","repo":"repo","issue_number":2}"""))
        val page = requireNotNull(GitHubReplayRecovery.envelope(read.content))
        val data = page.getValue("data").jsonObject
        assertEquals(JsonPrimitive(true), data["body_truncated"])
        assertEquals(JsonPrimitive(false), page["local_page_complete"])
        assertTrue(page.toString().encodeToByteArray().size <= 8192)
        val prefix = data.getValue("body_preview").jsonPrimitive.content
        assertEquals(JsonPrimitive(prefix.length), data["body_preview_end"])
        val next = page.getValue("continuation_call").jsonObject
        val cursor = next.getValue("arguments").jsonObject.getValue("view_cursor").jsonPrimitive.content
        val checkpoint = requireNotNull(views.checkpoint("scope", read)).second
        val restored = GitHubResultViews()
        assertTrue(restored.restore("scope", "github_issue", name, cursor, checkpoint))
        assertTrue(restored.read("scope", "github_issue", name, cursor, "wrong", json("""{"issue_number":3}""")).isError)
        val local = restored.read("scope", "github_issue", name, cursor, "suffix")
        assertFalse(local.dispatched)
        assertFalse(local.isError)
        val suffix = requireNotNull(GitHubReplayRecovery.envelope(local.content))
        val fragment = suffix.getValue("fragments").jsonArray.first().jsonObject
        assertEquals(JsonPrimitive("/issue/body"), fragment["pointer"])
        assertEquals(JsonPrimitive(prefix.length), fragment["offset"])
        assertEquals(body, prefix + fragment.getValue("value").jsonPrimitive.content)
        assertEquals(JsonPrimitive(2), requireNotNull(local.executionReceipt).getValue("saved_view_source_arguments").jsonObject["issue_number"])
        val omitted = requireNotNull(GitHubReplayRecovery.compact(read.content, 4096, consumed = false))
        assertEquals(page["recovery_call"], requireNotNull(GitHubReplayRecovery.envelope(omitted))["continuation_call"])
        assertEquals(setOf(2), backend.observed)
    }
}
