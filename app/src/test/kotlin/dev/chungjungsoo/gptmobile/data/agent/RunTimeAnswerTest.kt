package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationArguments
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubResultViews
import dev.chungjungsoo.gptmobile.data.github.GitHubActionIdentity
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Replays the four reports that the phone filed from the test build of 29 December. */
class RunTimeAnswerTest {
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    private class Run(val offered: List<Int>, val instructed: Boolean, val answer: String, val last: ProviderEvent)

    /** The model asks for the next page of a long file for as long as it may use a tool. */
    private fun readingRun(remaining: Long): Run = runBlocking {
        val name = "github_read"
        val views = GitHubResultViews()
        val source = buildJsonObject {
            put("commit_sha", "a".repeat(40))
            put(
                "items",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("path", "src/Implementation.kt")
                            put("sha", "b".repeat(40))
                            put("start_line", 1)
                            put("content", (1..4000).joinToString("\n") { "fun implementation$it() = \"source observation for behavior $it\"" })
                        }
                    )
                )
            )
        }
        val first = requireNotNull(GitHubReplayRecovery.envelope(views.present("scope", name, name, AgentToolResult("source", ToolResultContent.Json(source), false), buildJsonObject { put("commit_sha", "a".repeat(40)) }).content))
        var cursor = first.getValue("continuation_call").jsonObject.getValue("arguments").jsonObject
        val reader = object : AgentTool {
            override val definition = GitHubOperationTool.definition(name, name)
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                val page = views.read("scope", name, name, arguments.getValue("view_cursor").jsonPrimitive.content, callId)
                (GitHubReplayRecovery.envelope(page.content)?.get("continuation_call") as? JsonObject)?.let { cursor = it.getValue("arguments").jsonObject }
                return page
            }
        }
        val offered = mutableListOf<Int>()
        var instructed = false
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                offered += tools.size
                instructed = instructed || exchanges.toString().contains("The time limit of this task is close.")
                if (tools.isEmpty() || offered.size > 4) emit(ProviderEvent.TextDelta("The first pages define the numbered behaviors.")) else emit(ProviderEvent.ToolCall("page-${offered.size}", name, cursor))
                emit(ProviderEvent.Completed)
            }
        }
        val events = AgentRunner(
            AgentRunLimits(githubTask = true, githubTaskRequest = "Explain the saved implementation source", maxReplayTokens = 64_000, maxReplayResultTokens = 32_000, maxRounds = 24, maxToolCalls = 24, runTimeoutMillis = 60_000),
            remainingTaskMillis = { remaining }
        ).run(provider, listOf(reader)).toList().filterIsInstance<AgentRunEvent.Provider>().map { it.event }
        Run(offered, instructed, events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text }, events.last())
    }

    @Test fun aFileReadPageByPageStillLeavesTimeForTheAnswer() {
        val ending = readingRun(remaining = 5_500)
        assertTrue(ending.offered.toString(), ending.offered.first() > 0)
        assertEquals(listOf(0), ending.offered.drop(1))
        assertEquals("The first pages define the numbered behaviors.", ending.answer)
        assertEquals(ProviderEvent.Completed, ending.last)

        // With enough time left, the same run keeps reading.
        val open = readingRun(remaining = Long.MAX_VALUE)
        assertTrue(open.offered.toString(), open.offered.take(4).all { it > 0 })
        assertFalse(open.instructed)
    }

    @Test fun aLongTaskKeepsATenthOfItsTimeForTheAnswer() {
        val policy = GitHubIntegrationFinalization
        val twentyMinutes = 1_200_000L
        assertFalse(policy.inAnswerWindow(twentyMinutes, 1_079_999))
        assertTrue(policy.inAnswerWindow(twentyMinutes, 1_080_000))
        // A round of 40 seconds may no longer start when it would run into that time.
        assertFalse(policy.inAnswerWindow(twentyMinutes, 1_039_999, previousRoundMillis = 40_000))
        assertTrue(policy.inAnswerWindow(twentyMinutes, 1_040_000, previousRoundMillis = 40_000))
        // Two hours do not reserve more than two minutes.
        assertFalse(policy.inAnswerWindow(7_200_000, 7_079_999))
        assertTrue(policy.inAnswerWindow(7_200_000, 7_080_000))
    }

    @Test fun aHeaderReadIgnoresTheInventoryOptionsOfAnotherAction() {
        val call = json("""{"action":"headers","owner":"o","repo":"r","pull_number":4362,"review_inventory":true,"include_checks":true,"include_files":true}""")
        assertTrue(GitHubOperationArguments.errors("github_pr", call).isNotEmpty())
        val canonical = GitHubActionIdentity.canonicalArguments("github_pr__selected", call)
        assertEquals(call - "review_inventory", canonical)
        assertEquals(emptyList<String>(), GitHubOperationArguments.errors("github_pr", canonical))
        assertEquals(emptyList<String>(), ToolArgumentValidator.errors(canonical, GitHubOperationTool.definition("github_pr", "github_pr__selected").inputSchema))
        // The inventory itself and every write keep their exact arguments and rules.
        for (kept in listOf(
            """{"action":"context","owner":"o","repo":"r","pull_number":4362,"review_inventory":true}""",
            """{"action":"merge","owner":"o","repo":"r","pull_number":4362,"review_inventory":true}"""
        )) {
            assertEquals(json(kept), GitHubActionIdentity.canonicalArguments("github_pr", json(kept)))
            assertTrue(GitHubOperationArguments.errors("github_pr", json(kept)).isNotEmpty())
        }
    }

    /** Page two repeats one of the 16 runs, exactly as the phone saw it. */
    private fun overlap(total: Int = 16): Pair<AgentToolExchange, AgentToolDefinition> = runBlocking {
        val backend = object : AgentTool {
            override val definition = AgentToolDefinition("github", "test", JsonObject(emptyMap()))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                val second = arguments["page"] == JsonPrimitive(2)
                val data = buildJsonObject {
                    put("workflow_runs", JsonArray((if (second) 10..15 else 1..10).map { id -> buildJsonObject { put("id", id) } }))
                    put("has_more", !second)
                    put("total_count", total)
                }
                return AgentToolResult(callId, ToolResultContent.Json(data), false)
            }
        }
        val tool = GitHubOperationTool("github_ci", backend, "phone-report", "github_ci__selected")
        val first = json("""{"action":"runs","owner":"o","repo":"r","ref":"main","per_page":10,"page":1}""")
        tool.execute("first", first)
        val call = ProviderEvent.ToolCall("second", "github_ci__selected", JsonObject(first + ("page" to JsonPrimitive(2))))
        val failed = tool.execute(call.callId, call.arguments)
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", failed.errorCode)
        val progress = (failed.content as ToolResultContent.Json).value.jsonObject.getValue("pagination_progress").jsonObject
        assertEquals(JsonPrimitive(15), progress["unique_records_observed"])
        val receipt = buildJsonObject {
            put("schema", "github.dispatch.v1")
            put("phase", "OBSERVED")
            put("parent_result_successful", true)
            put("read_response_observations", 1)
            put("resource_context", json("""{"owner":"o","repo":"r","page":2,"per_page":10}"""))
            put("pagination_progress", progress)
        }
        AgentToolExchange(listOf(call), listOf(failed.copy(dispatched = true, executionReceipt = receipt))) to tool.definition
    }

    @Test fun overlappingRunPagesAreReadOnceMoreAsOnePage() {
        val (exchange, tool) = overlap()
        val next = requireNotNull(GitHubReplayRecovery.nextRemoteRead(listOf(exchange), listOf(tool)))
        assertEquals(json("""{"action":"runs","owner":"o","repo":"r","ref":"main","per_page":100,"page":1,"verify_live":true}"""), next.arguments)
        // Once only, never in a bounded suite, and only with the native proof of the overlap.
        assertNull(GitHubReplayRecovery.nextRemoteRead(listOf(exchange, AgentToolExchange(listOf(next), emptyList())), listOf(tool)))
        assertNull(GitHubReplayRecovery.nextRemoteRead(listOf(exchange), listOf(tool), allowPageRecovery = false))
        val result = exchange.results.single()
        for (untrusted in listOf(
            result.copy(sharedResult = true),
            result.copy(executionReceipt = null),
            result.copy(executionReceipt = JsonObject(result.executionReceipt!! + ("resource_context" to json("""{"owner":"o","repo":"other"}"""))))
        )) {
            assertNull(GitHubReplayRecovery.nextRemoteRead(listOf(exchange.copy(results = listOf(untrusted))), listOf(tool)))
        }
        assertNull(GitHubReplayRecovery.nextRemoteRead(listOf(overlap(total = 140).first), listOf(tool)))
    }
}
