package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubFinalExplanationSessionTest {
    private val task = "Fix all issues on the GitHub repo."
    private val tool = GitHubOperationTool.definition("github_issue", "github_issue__selected")
    private val unavailablePrimary = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("Receipt-only intake does not need primary generation")
    }
    private val reply = """{"explanations":[{"text":"The recorded outcome explains why no further repair is needed for this request.","source_ids":["verdict"]}]}"""

    private suspend fun seeded(): GitHubEvidenceBook {
        val rows = mutableMapOf<String, JsonObject>()
        val book = GitHubEvidenceBook("summary-task", "owner/repo", "main", setOf(tool.name), now = { 1000L }, load = { rows[it] }, save = { key, value -> rows[key] = value })
        book.retainTaskContract(task, 1, listOf(tool), 24)
        val session = GitHubVerifiedSession(unavailablePrimary, book, task, { 8192 }, { error("No extraction") }, {}, {}, now = { 1000L }, authorizedTools = listOf(tool), remainingToolCalls = { 24 })
        val call = session.streamRound(listOf(tool), emptyList()).toList().filterIsInstance<ProviderEvent.ToolCall>().single()
        val data = Json.parseToJsonElement("""{"resource_type":"issue","items":[],"returned":0,"total_count":0,"page":1,"has_more":false,"complete":true,"traversal_state":"COMPLETE"}""")
        book.observe(call, AgentToolResult(call.callId, ToolResultContent.Json(data), false, dispatched = true))
        return book
    }

    private fun session(book: GitHubEvidenceBook, output: Int = 512, publish: suspend (JsonObject) -> Unit = {}, open: suspend (String) -> AgentProviderSession) = GitHubVerifiedSession(
        unavailablePrimary, book, task, { 8192 }, { error("No extraction") }, {}, {}, now = { 1000L }, authorizedTools = listOf(tool), remainingToolCalls = { 24 },
        finalAnswerPolicy = FinalGitHubAnswerPolicy.MODEL_SUMMARY,
        openFinalExplanation = open,
        finalExplanationInputLimit = { 4096 },
        finalExplanationOutputAllowance = { output },
        onPublication = publish
    )

    @Test fun optionalNaturalSummaryUsesNoToolsAndKeepsTheCanonicalVerdictAcrossResume() = runBlocking {
        val book = seeded()
        var invocations = 0
        var verdict: JsonObject? = null
        val execution = dev.chungjungsoo.gptmobile.data.context.ExecutionRequestDetails("summary-invocation", "github-final-explanation", 1, admitted = true)
        fun reader() = session(book, publish = { verdict = it }) { prompt ->
            invocations++
            assertTrue(prompt.contains("completion_verified"))
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    assertTrue(tools.isEmpty())
                    assertTrue(exchanges.isEmpty())
                    emit(
                        ProviderEvent.GatewayMetadataCaptured(
                            dev.chungjungsoo.gptmobile.data.network.gateway.GatewayResponseMetadata(
                                jobId = "auxiliary-job",
                                requestId = "auxiliary-request",
                                gatewayId = "gateway",
                                principalId = "principal",
                                conversationId = "conversation",
                                commandId = "command",
                                detachSafe = true,
                                transportVerified = true
                            )
                        )
                    )
                    emit(ProviderEvent.Notice("Private stage prose", persistent = true, executionRequest = execution))
                    emit(ProviderEvent.TextDelta(reply, OutputLineage(OutputOrigin.MODEL_TEXT, "summary-invocation")))
                    emit(ProviderEvent.Completed)
                }
            }
        }
        val first = reader().streamRound(listOf(tool), emptyList()).toList()
        assertEquals(1, invocations)
        assertEquals(listOf(ProviderEvent.Notice("", executionRequest = execution)), first.filterIsInstance<ProviderEvent.Notice>())
        assertFalse(first.toString().contains("Private stage prose"))
        assertEquals(
            dev.chungjungsoo.gptmobile.data.network.gateway.GatewayResponseMetadata(transportVerified = true),
            first.filterIsInstance<ProviderEvent.GatewayMetadataCaptured>().single().metadata
        )
        assertTrue(first.filterIsInstance<ProviderEvent.TextDelta>().any { it.lineage.origin == OutputOrigin.APPLICATION_REPORT && "0 open issues" in it.text })
        assertEquals("summary-invocation", first.filterIsInstance<ProviderEvent.TextDelta>().single { it.lineage.origin == OutputOrigin.MODEL_TEXT }.lineage.invocationId)
        assertEquals(JsonPrimitive(true), verdict?.get("completion_verified"))
        assertEquals(JsonPrimitive("COMPLETE"), (verdict?.get("final_explanation") as? JsonObject)?.get("status"))
        val resumed = reader().streamRound(listOf(tool), emptyList()).toList()
        assertEquals(1, invocations)
        assertTrue(resumed.filterIsInstance<ProviderEvent.TextDelta>().any { it.lineage.origin == OutputOrigin.RETAINED_CONTENT })
        assertTrue(resumed.filterIsInstance<ProviderEvent.TextDelta>().none { it.lineage.origin == OutputOrigin.MODEL_TEXT })
    }

    @Test fun aNewEvidenceBookCannotReplayAnInterruptedOptionalAttempt() = runBlocking {
        val rows = mutableMapOf<String, JsonObject>()
        fun restored() = GitHubEvidenceBook("checkpoint-task", "owner/repo", "main", emptySet(), load = { rows[it] }, save = { key, value -> rows[key] = value })
        val input = GitHubEvidenceBook.digest("the same frozen verdict")
        val first = restored().reserveFinalExplanation(input, 0, emptySet())
        assertTrue(first.first)
        val recovered = restored().reserveFinalExplanation(input, 0, emptySet())
        assertFalse(recovered.first)
        assertEquals(first.second, recovered.second)
        assertEquals(JsonPrimitive("STARTED"), recovered.second["status"])
        val requested = restored().reserveFinalExplanation(input, 0, emptySet(), explicitRetryKey = "chat:next-user-message")
        assertTrue(requested.first)
        assertFalse(restored().reserveFinalExplanation(input, 0, emptySet(), explicitRetryKey = "chat:next-user-message").first)
        assertFalse(restored().reserveFinalExplanation(input, 0, emptySet()).first)
        val different = restored().reserveFinalExplanation(GitHubEvidenceBook.digest("a different verified report"), 0, emptySet())
        assertTrue(different.first)
        assertFalse(restored().finishFinalExplanation(first.second, JsonObject(mapOf("status" to JsonPrimitive("INVALID_RESPONSE"))), 0, emptySet()))
    }

    @Test fun insufficientOutputPublishesAnExplicitFallbackWithoutInvokingTheModel() = runBlocking {
        val events = session(seeded(), output = 128) { error("The final stage cannot be admitted") }.streamRound(listOf(tool), emptyList()).toList()
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().any { "AI explanation unavailable" in it.text })
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().none { it.lineage.origin == OutputOrigin.MODEL_TEXT })
        assertEquals(ProviderEvent.Completed, events.last())
    }

    @Test fun aSummaryToolCallIsNeverForwardedOrAllowedToChangeTheVerifiedResult() = runBlocking {
        var verdict: JsonObject? = null
        val events = session(seeded(), publish = { verdict = it }) {
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    emit(ProviderEvent.ToolCall("unauthorized-summary-write", "github_pr", JsonObject(mapOf("action" to JsonPrimitive("merge")))))
                    emit(ProviderEvent.Completed)
                }
            }
        }.streamRound(listOf(tool), emptyList()).toList()
        assertFalse(events.any { it is ProviderEvent.ToolCall })
        assertFalse(events.filterIsInstance<ProviderEvent.TextDelta>().any { it.lineage.origin == OutputOrigin.MODEL_TEXT })
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().any { "AI explanation unavailable" in it.text })
        assertEquals(JsonPrimitive(true), verdict?.get("completion_verified"))
        assertEquals(JsonPrimitive("INVALID_RESPONSE"), (verdict?.get("final_explanation") as? JsonObject)?.get("status"))
    }

    @Test fun interruptedExplanationRemainsDurableAndDoesNotAutomaticallySpendAnotherInvocation() = runBlocking {
        val book = seeded()
        var calls = 0
        val interrupted = session(book) {
            calls++
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> { throw CancellationException("process interrupted") }
            }
        }
        var cancelled = false
        try {
            interrupted.streamRound(listOf(tool), emptyList()).toList()
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
        val resumed = session(book) {
            calls++
            error("An interrupted optional stage cannot replay automatically")
        }.streamRound(listOf(tool), emptyList()).toList()
        assertEquals(1, calls)
        assertTrue(resumed.filterIsInstance<ProviderEvent.TextDelta>().any { "earlier explanation attempt was interrupted" in it.text })
        assertFalse(resumed.any { it is ProviderEvent.ToolCall })
    }
}
