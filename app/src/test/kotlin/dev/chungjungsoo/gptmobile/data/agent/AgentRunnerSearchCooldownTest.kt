package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch
import dev.chungjungsoo.gptmobile.data.agent.tool.MeasuredAgentTool
import dev.chungjungsoo.gptmobile.data.agent.tool.MultiEngineSearchTool
import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentRunnerSearchCooldownTest {
    @Test fun refusedSearchStopsForThisResponseAndLeavesIndependentToolsAvailable() = runBlocking {
        val policy = AdaptiveWebSearch(IntelligenceEffort.PRO, 4, 2, 10, 4000)
        val blocked = object : AgentTool {
            override val definition = AgentToolDefinition("engine", "Web search", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = error("Engine is cooling down")
        }
        val engine = ResolvedAgentTool(blocked, "fixture", "Fixture", "web_search", "engine", operationEffect = ToolOperationEffect.READ_ONLY, searchPreflight = { "cooldown" })
        val search = MeasuredAgentTool(MultiEngineSearchTool(listOf(engine)))
        val reader = object : AgentTool {
            override val definition = AgentToolDefinition("reader", "Read page", buildJsonObject { put("type", "object") }, capabilities = setOf(AgentToolCapability.PAGE_READER))
            override suspend fun execute(callId: String, arguments: JsonObject) = AgentToolResult(callId, ToolResultContent.Text("Independent report"), false)
        }
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                val names = tools.map { it.name }
                assertTrue("reader" in names)
                assertEquals(exchanges.isEmpty(), "web_search" in names)
                when (exchanges.size) {
                    0 -> emit(ProviderEvent.ToolCall("search", "web_search", buildJsonObject { put("query", "fixture") }))
                    1 -> emit(ProviderEvent.ToolCall("page", "reader", buildJsonObject {}))
                    else -> emit(ProviderEvent.TextDelta("Independent report"))
                }
                emit(ProviderEvent.Completed)
            }
        }
        val events = withContext(policy) {
            AgentRunner(AgentRunLimits(maxRounds = 4)).run(provider, listOf(search, reader), dynamicTools = { listOf(search) }).toList()
        }
        val finished = events.filterIsInstance<AgentRunEvent.ToolFinished>()
        assertEquals(listOf("search", "page"), finished.map { it.call.callId })
        assertEquals("PROVIDER_COOLDOWN", finished.first().result.errorCode)
        assertFalse(finished.first().result.dispatched)
        assertFalse(finished.last().result.isError)
        assertEquals(0, policy.usedSearches)
        assertEquals(AgentRunEvent.Provider(ProviderEvent.Completed), events.last())
    }

    @Test fun aReaderThatRanOutOfPagesIsNotOfferedAgain() = runBlocking {
        var reads = 0
        val reader = object : AgentTool {
            override val definition = AgentToolDefinition("read_url", "Read page", buildJsonObject { put("type", "object") }, capabilities = setOf(AgentToolCapability.PAGE_READER))
            override suspend fun execute(callId: String, arguments: JsonObject) = if (++reads == 1) {
                AgentToolResult(callId, ToolResultContent.Text("First page"), false)
            } else {
                AgentToolResult(callId, ToolResultContent.Text("No pages left"), true, errorCode = "RETRIEVAL_PAGE_BUDGET_EXHAUSTED", dispatched = false)
            }
        }
        val other = object : AgentTool {
            override val definition = AgentToolDefinition("calculator", "Calculate", buildJsonObject { put("type", "object") })
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = error("Not called")
        }
        val offered = mutableListOf<List<String>>()
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                offered += tools.map { it.name }
                // A model that keeps asking while the tool is on offer, as the affected chats did.
                if (tools.any { it.name == "read_url" }) {
                    emit(ProviderEvent.ToolCall("page-${exchanges.size}", "read_url", buildJsonObject { put("url", "https://example.org/${exchanges.size}") }))
                } else {
                    emit(ProviderEvent.TextDelta("Answer from the first page"))
                }
                emit(ProviderEvent.Completed)
            }
        }
        val events = AgentRunner(AgentRunLimits(maxRounds = 8)).run(provider, listOf(reader, other), dynamicTools = { listOf(reader, other) }).toList()
        assertEquals(2, reads)
        assertEquals(listOf(listOf("read_url", "calculator"), listOf("read_url", "calculator"), listOf("calculator")), offered)
        assertEquals("Answer from the first page", events.filterIsInstance<AgentRunEvent.Provider>().map { it.event }.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
        assertEquals(AgentRunEvent.Provider(ProviderEvent.Completed), events.last())
    }
}
