package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubResultViews
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentRunnerSavedPageResizeTest {
    @Test fun runnerDeliversIssuedSmallerNativeSourcePagesBeforeContinuingTheAnswer() = runBlocking {
        val name = "github_read"
        val views = GitHubResultViews()
        val request = buildJsonObject { put("commit_sha", "a".repeat(40)) }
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
                            put("content", (1..180).joinToString("\n") { "fun implementation$it() = \"source observation for behavior $it\"" })
                        }
                    )
                )
            )
        }
        val retained = views.present("scope", name, name, AgentToolResult("source", ToolResultContent.Json(source), false), request)
        val firstPage = requireNotNull(GitHubReplayRecovery.envelope(retained.content))
        val originalArguments = firstPage.getValue("recovery_options").jsonArray.last().jsonObject.getValue("arguments").jsonObject
        val original = ProviderEvent.ToolCall("original-large-page", name, originalArguments)
        val executions = mutableListOf<ProviderEvent.ToolCall>()
        val nativeBodies = mutableMapOf<String, ToolResultContent>()
        val reader = object : AgentTool {
            override val definition = GitHubOperationTool.definition(name, name)
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                executions += ProviderEvent.ToolCall(callId, name, arguments)
                val result = views.read("scope", name, name, arguments.getValue("view_cursor").jsonPrimitive.content, callId)
                assertFalse(result.isError)
                assertFalse(result.dispatched)
                nativeBodies[callId] = result.content
                return result
            }
        }
        var requested = false
        var privateReads = 0
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = SavedPageDeliveryRound.providerRound(
                exchanges,
                flow {
                    if (!requested) {
                        requested = true
                        emit(original)
                    } else if (currentCoroutineContext()[SavedPageDeliveryRound] != null) {
                        privateReads++
                        assertTrue(tools.isEmpty())
                        val pages = exchanges.flatMap { it.results }.filter { it.callId in nativeBodies }
                        assertTrue(pages.isNotEmpty())
                        pages.forEach { assertEquals(nativeBodies[it.callId], it.content) }
                        assertTrue(SavedPageReading.projectionTokens(exchanges, ToolExchangeCompactor.RenderCache()) <= 2285)
                        emit(ProviderEvent.TextDelta("The retained source implements the numbered behaviors."))
                    } else {
                        emit(ProviderEvent.TextDelta("The requested source pages were read within the current allowance."))
                    }
                    emit(ProviderEvent.Completed)
                }
            )
        }
        val events = AgentRunner(AgentRunLimits(githubTask = true, githubTaskRequest = "Read the saved implementation source", maxReplayTokens = 2285, maxReplayResultTokens = 2285, maxRounds = 24, maxToolCalls = 24))
            .run(provider, listOf(reader)).toList()
        val failures = events.filterIsInstance<AgentRunEvent.Provider>().mapNotNull { it.event as? ProviderEvent.Failed }
        assertTrue(failures.toString(), failures.isEmpty())
        assertEquals(1, executions.count { it.arguments == originalArguments })
        assertTrue(executions.any { it.callId.startsWith("saved-result-consume-resize-") })
        assertTrue(privateReads > 0)
        assertTrue((events.last() as AgentRunEvent.Provider).event is ProviderEvent.Completed)
    }
}
