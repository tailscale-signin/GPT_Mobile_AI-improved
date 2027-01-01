package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedTurnSearchTest {
    private val arguments = buildJsonObject { put("query", "reference material") }
    private val preview = ToolResultContent.Json(
        buildJsonObject {
            put(
                "results",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("url", "https://example.org/reference")
                            put("title", "Reference")
                            put("snippet", "Useful source text")
                        }
                    )
                )
            )
        }
    )

    @Test fun reviewedQueriesAndDateFiltersPartitionPreviewsAcrossAllLevels() = runBlocking {
        val sharing = SharedTurnSearch(SharedToolCallBroker(), "turn") { true }
        var calls = 0
        suspend fun request(level: IntelligenceEffort, rules: WebTurnRules): AgentToolResult =
            withContext(requireNotNull(AdaptiveWebSearch.forEffort(level, rules = rules))) {
                sharing.acquire("call-$calls", arguments) {
                    calls++
                    AgentToolResult("original-$calls", preview, false)
                }
            }
        val rules = WebTurnRules(publicQuery = "reviewed query")
        for (level in IntelligenceEffort.entries.take(6)) {
            assertFalse(request(level, rules).sharedResult)
            assertTrue(request(level, rules).sharedResult)
            assertFalse(request(level, rules.copy(publicQuery = "other query")).sharedResult)
            assertFalse(request(level, rules.copy(firstDate = LocalDate.parse("2026-01-01"))).sharedResult)
            assertFalse(request(level, rules.copy(includeUndated = false)).sharedResult)
            assertFalse(request(level, rules.copy(allowedLinks = emptySet())).sharedResult)
        }
        assertEquals(5 * IntelligenceEffort.entries.take(6).size, calls)
    }

    @Test fun reviewedLiveAndNonReusableQueriesBypassCompletedResultsAtBothLayers() = runBlocking {
        val broker = SharedToolCallBroker()
        val sharing = SharedTurnSearch(broker, "turn") { true }
        var calls = 0
        val tool = object : AgentTool {
            override val definition = AgentToolDefinition("web_search", "Search", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                calls++
                return AgentToolResult(callId, preview, false)
            }
        }
        val bound = broker.wrapScoped({ webReadScope("turn") }, "builtin:web_search", tool, ::sharedSearchFreshness) { true }
        for (query in listOf("live weather", "github branch")) {
            val rules = WebTurnRules(publicQuery = query)
            withContext(requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.FAST, rules = rules))) {
                repeat(2) {
                    val result = sharing.acquire("preview-$calls", arguments) { bound.execute("request-$calls", arguments) }
                    assertFalse(result.sharedResult)
                }
            }
        }
        assertEquals(4, calls)
    }

    @Test fun boundReaderUsesLivePermissionsAndQuestionWhenLookingUpResults() = runBlocking {
        var reads = 0
        val tool = object : AgentTool {
            override val definition = AgentToolDefinition("web_search", "Search", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                reads++
                return AgentToolResult(callId, preview, false)
            }
        }
        val bound = SharedToolCallBroker().wrapScoped({ webReadScope("turn") }, "builtin:web_search", tool) { true }
        suspend fun request(pages: Boolean, question: String) = withContext(
            requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.FAST, pagesAllowed = pages)) + PassageSelection(question)
        ) {
            bound.execute("call-$reads", arguments)
        }
        assertFalse(request(true, "first").sharedResult)
        assertTrue(request(true, "first").sharedResult)
        assertFalse(request(false, "first").sharedResult)
        assertFalse(request(true, "second").sharedResult)
        assertEquals(3, reads)
    }
}
