package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch
import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.dto.ApiState
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IntelligenceSearchReplayTest {
    @Test fun retainedEvidenceSurvivesCooldownAcrossAllFiveLevels() = runBlocking {
        var dispatches = 0
        val engine = object : AgentTool {
            override val coordinatesChildWork = true
            override val definition = AgentToolDefinition("web_search", "Fixture", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                dispatches++
                if (dispatches > 1) {
                    return AgentToolResult(callId, ToolResultContent.Text("Provider cooling down"), true, errorCode = "PROVIDER_COOLDOWN", dispatched = false)
                }
                val sources = Json.parseToJsonElement(
                    """{"results":[{"title":"Orion Example has died","url":"https://apnews.com/one","snippet":"Orion Example has died at age 71, according to his family."},{"title":"Orion Example dies at 71","url":"https://reuters.com/two","snippet":"The family confirmed today that Orion Example has died."}]}"""
                )
                return AgentToolResult(callId, ToolResultContent.Json(sources), false)
            }
        }
        val trace = mockk<ToolTraceSession>()
        coEvery { trace.start(any()) } returns mockk<ToolEvent>(relaxed = true)
        coEvery { trace.finish(any(), any()) } returns null
        val access = AppAssistedSearch.CacheAccess(java.util.UUID.randomUUID().toString()) { true }
        val tool = ResolvedAgentTool(engine, null, "Web", "web_search", "web_search")
        val levels = listOf(
            IntelligenceEffort.INSTANT, IntelligenceEffort.FAST, IntelligenceEffort.BALANCED,
            IntelligenceEffort.DEEP, IntelligenceEffort.PRO, IntelligenceEffort.INSTANT,
            IntelligenceEffort.DEEP, IntelligenceEffort.PRO
        )
        for ((index, level) in levels.withIndex()) {
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(level))
            val events = mutableListOf<ApiState>()
            val state = AppSearchContext()
            val packet = withContext(policy + state) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = "Is Orion Example dead?", platformType = null)),
                    listOf(tool), trace, "replay-$index", 8_000, { events += it }, policy, access
                )
            }
            assertTrue(requireNotNull(packet).contains("https://apnews.com/one"))
            assertTrue(events.none { it is ApiState.Error })
            if (index > 0) assertEquals(1, policy.cacheHits)
        }
        assertEquals(1, dispatches)
    }
}
