package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.GitHubOutputContinuationSession
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.provider.GitHubReasoningPolicy
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubExecutionStageTest {
    private val tool = AgentToolDefinition("github_read", "Read the source", JsonObject(emptyMap()))
    private val call = ProviderEvent.ToolCall("one", tool.name, JsonObject(emptyMap()))
    private val result = AgentToolResult(call.callId, ToolResultContent.Text("First check passed."), false)
    private val replay = listOf(AgentToolExchange(listOf(call), listOf(result)))
    private val length = ProviderEvent.Failed("Length", errorCode = "OUTPUT_LIMIT", transportComplete = true)
    private val task = "Check the repository source"

    private fun session(vararg events: ProviderEvent) = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(*events)
    }

    @Test fun everyEffortKeepsVisibleRoomWhenResumingOrReplanningWithinTheSelectedCap() {
        for (effort in IntelligenceEffort.entries.take(6)) {
            val admitted = GitHubStageBudget.resolve(32768, 5379, GitHubStageBudget.CONTINUATION_ROLE, effort, hasDraft = true)
            assertTrue(admitted.output <= 5379)
            for (role in listOf("github-execution-continuation", "github-task-resume")) {
                val reserve = GitHubStageBudget.visibleOutputReserve(admitted.output, role)
                assertEquals(admitted.visibleOutput, reserve)
                // Below the manual minimum the adapter disables thinking.
                if (admitted.output > 1024) {
                    val budget = GitHubReasoningPolicy.manualThinkingBudget(admitted.output, role)
                    assertTrue(budget >= 1024)
                    assertTrue(budget + reserve <= admitted.output)
                }
            }
        }
        assertEquals(2689, GitHubStageBudget.visibleOutputReserve(5379, "github-execution-continuation"))
        assertEquals(0, GitHubStageBudget.visibleOutputReserve(5379, "primary"))
    }

    @Test fun textOnlyReplanAfterReviewKeepsTheWriterAndRequiresANewVerdict() = runBlocking {
        var reviewed = 0
        val evidence = GitHubReviewEvidence().also { it.observe(call, result) }
        val store = mutableMapOf<String, JsonObject>()
        val saved = GitHubReviewCheckpoint(task, store::get) { id, row -> store[id] = row }
        saved.save("Outdated finding", evidence.snapshot())
        saved.reviewed()
        val writer = GitHubOutputContinuationSession(session()) { draft, _, tools ->
            assertEquals("First check", draft)
            assertTrue(tools.isEmpty())
            session(ProviderEvent.TextDelta(" passed."), ProviderEvent.Completed)
        }
        val gate = GitHubReviewedSession(writer, evidence, task, 8192, { prompt, _ ->
            reviewed++
            assertTrue(prompt.contains("First check passed."))
            assertFalse(prompt.contains("Outdated finding"))
            val records = Json.parseToJsonElement(prompt).jsonObject.getValue("records").jsonArray
            val verdict = buildJsonObject {
                put("schema_version", GitHubReviewSchema.VERSION)
                put("verdict", "PASS")
                put("reason", "The saved source supports this result.")
                put("reviewed_ids", JsonArray(records.map { it.jsonObject.getValue("id") }))
                put("issues", JsonArray(emptyList()))
                put("verified_claims", JsonArray(listOf(JsonPrimitive("First check passed."))))
            }
            session(ProviderEvent.TextDelta(verdict.toString()), ProviderEvent.Completed)
        }, {}, checkpoint = saved)
        val reader = gate.githubExecutionStage(session(ProviderEvent.TextDelta("First check"), length))
        val events = reader.streamRound(emptyList(), replay).toList()
        assertTrue(reviewed > 0)
        assertEquals(1, writer.continuationAttemptsUsed())
        assertEquals(listOf("First check passed."), events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
        assertEquals(ProviderEvent.Completed, events.last())
        assertEquals("First check passed.", saved.load()?.draft)
        assertTrue(saved.load()?.reviewed == true)
    }

    @Test fun replanningCannotSkipABlockedReview() = runBlocking {
        val evidence = GitHubReviewEvidence().also { it.observe(call, result) }
        val store = mutableMapOf<String, JsonObject>()
        val saved = GitHubReviewCheckpoint(task, store::get) { id, row -> store[id] = row }
        saved.save("Private candidate", evidence.snapshot())
        saved.failed("GITHUB_REVIEW_INDETERMINATE")
        val writer = GitHubOutputContinuationSession(session()) { _, _, _ -> error("No new request") }
        val gate = GitHubReviewedSession(writer, evidence, task, 8192, { _, _ -> error("No repeated review") }, {}, checkpoint = saved)
        val reader = gate.githubExecutionStage(session(ProviderEvent.TextDelta("Unexpected answer"), ProviderEvent.Completed))
        val events = reader.streamRound(listOf(tool), replay).toList()
        assertEquals("GITHUB_REVIEW_BLOCKED", (events.single() as ProviderEvent.Failed).errorCode)
        assertEquals(0, writer.continuationAttemptsUsed())
    }
}
