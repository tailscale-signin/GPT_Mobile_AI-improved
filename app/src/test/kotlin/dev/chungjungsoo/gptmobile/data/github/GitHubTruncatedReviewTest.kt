package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentRunEvent
import dev.chungjungsoo.gptmobile.data.agent.AgentRunLimits
import dev.chungjungsoo.gptmobile.data.agent.AgentRunner
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.GitHubOutputContinuationSession
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.diagnostics.AmpleDiagnosticMemory
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class GitHubTruncatedReviewTest {
    @get:Rule val diagnosticMemory = AmpleDiagnosticMemory()

    private val task = "Inspect repository findings and explain the evidence."
    private fun writer(text: String, reason: String = "length") = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) =
            flowOf(ProviderEvent.TextDelta(text), ProviderEvent.Usage(finishReason = reason), ProviderEvent.Completed)
    }

    private suspend fun evidence(): GitHubEvidenceBook {
        val book = GitHubEvidenceBook("b", "o/r", "main", setOf("github_context"), now = { 1000L })
        book.observe(
            ProviderEvent.ToolCall("status", "github_context", buildJsonObject { put("action", "status") }),
            AgentToolResult("status", ToolResultContent.Json(buildJsonObject { put("branch", "main") }), false)
        )
        return book
    }

    @Test fun twoLengthRequestsHandCompleteParagraphsToPrivateVerificationAndKeepTheStop() = runBlocking {
        val book = evidence()
        val receipt = book.snapshot().first.keys.single()
        val source = GitHubOutputContinuationSession(writer("Private observation.\n\n")) { _, _, _ ->
            writer(if (attempt == 1) "Private recommendation.\n\n" else "Unfinished tail")
        }
        val prompts = mutableListOf<String>()
        var published: JsonObject? = null
        val gate = GitHubVerifiedSession(
            source, book, task, { 8192 },
            { prompt ->
                prompts += prompt
                val criterion = GitHubRequestCompletion.id(GitHubRequestCompletion.requirements(task).single())
                writer("""{"claims":[{"kind":"fact","receipt_id":"$receipt","pointer":"/branch","value":"main"}],"requirement_claims":[{"requirement_id":"$criterion","claim_indexes":[0]}]}""", "stop")
            },
            {}, {}, now = { 1000L }, onPublication = { published = it }
        )
        val events = AgentRunner(AgentRunLimits(githubTask = true)).run(gate, emptyList()).toList()
            .filterIsInstance<AgentRunEvent.Provider>().map { it.event }
        assertEquals(events.toString().take(900), 1, prompts.size)
        val candidate = Json.parseToJsonElement(prompts.single()).jsonObject.getValue("candidate").toString()
        assertTrue(candidate.contains("Private recommendation"))
        assertFalse(candidate.contains("Unfinished tail"))
        assertTrue(events.none { it is ProviderEvent.ToolCall || it is ProviderEvent.Completed })
        val text = events.filterIsInstance<ProviderEvent.TextDelta>().single().text
        assertTrue(text, "main" in text)
        assertFalse("Private" in text || "Unfinished tail" in text)
        assertEquals("OUTPUT_CONTINUATION_BUDGET_EXHAUSTED", (events.last() as ProviderEvent.Failed).errorCode)
        assertEquals(JsonPrimitive(false), published?.get("completion_verified"))
        assertEquals(JsonPrimitive(false), published?.get("model_round_finished"))
        assertEquals(JsonPrimitive(true), published?.get("truncated_draft_candidate"))
        assertEquals(JsonPrimitive(true), published?.get("user_input_required"))
        assertEquals(JsonPrimitive(false), published?.get("request_replay_allowed"))
        assertTrue(GitHubEffectiveRecovery.resolve(requireNotNull(published)).label.contains("output limit"))
    }

    @Test fun anInterruptedControlEnvelopeCannotBeExtractedOrDispatched() = runBlocking {
        val source = GitHubOutputContinuationSession(writer("{\"name\":\"github_commit\",\n\n")) { _, _, _ -> writer("fragment $attempt") }
        val gate = GitHubVerifiedSession(source, evidence(), task, { 8192 }, { error("No verification of control frames") }, {}, {}, now = { 1000L })
        val events = gate.streamRound(emptyList(), emptyList()).toList()
        assertTrue(events.none { it is ProviderEvent.ToolCall || it is ProviderEvent.TextDelta || it is ProviderEvent.Completed })
        assertEquals("OUTPUT_CONTINUATION_BUDGET_EXHAUSTED", (events.last() as ProviderEvent.Failed).errorCode)
    }
}
