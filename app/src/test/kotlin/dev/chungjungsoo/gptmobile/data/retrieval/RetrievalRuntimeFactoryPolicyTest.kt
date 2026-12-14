package dev.chungjungsoo.gptmobile.data.retrieval

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.CrawlerIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.PluginExecutionSettings
import dev.chungjungsoo.gptmobile.data.model.ProfileBehaviorSettings
import dev.chungjungsoo.gptmobile.data.model.RetrievalIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RetrievalRuntimeFactoryPolicyTest {
    private val profile = ProfileBehaviorSettings(crawlersEnabled = true, crawlerToolIds = setOf(":read_url"), maxCrawlPages = 5, toolPluginStates = mapOf(ToolPluginId.CRAWLERS to true))
    private val crawler = PluginExecutionSettings(crawlerMaxPages = 7, retrievalIntelligence = RetrievalIntelligenceSettings(inferenceSlots = 1))
    private val features = AppFeatureSettings(
        pluginExecution = mapOf(ToolPluginId.CRAWLERS to crawler, ToolPluginId.WEB_SEARCH to PluginExecutionSettings()),
        profileBehavior = mapOf("active" to profile),
        toolPluginStates = mapOf(ToolPluginId.CRAWLERS to true)
    )

    @Test fun dedicatedCrawlerCreatesNoGenericRuntimeWhileDefaultWebSearchRemainsSelected() {
        val tools = listOf(tool("crawler"), tool("web_search"))
        val policies = RetrievalRuntimeFactory.configuredPolicies(features, "active", tools)
        assertEquals(setOf(ToolPluginId.WEB_SEARCH), policies.keys)
        assertEquals(2, policies.values.minOf { it.config.inferenceSlots })
        val generic = features.copy(pluginExecution = features.pluginExecution + (ToolPluginId.CRAWLERS to crawler.copy(crawlerIntelligence = CrawlerIntelligenceSettings(enabled = false))))
        val both = RetrievalRuntimeFactory.configuredPolicies(generic, "active", tools)
        assertEquals(setOf(ToolPluginId.WEB_SEARCH, ToolPluginId.CRAWLERS), both.keys)
        assertEquals(5, both.getValue(ToolPluginId.CRAWLERS).config.maxPages)
        assertEquals(1, both.values.minOf { it.config.inferenceSlots })
    }

    @Test fun liveEffectivePageOwnerAndPermissionChangesInvalidateCapturedGenericPolicy() {
        val generic = features.copy(pluginExecution = features.pluginExecution + (ToolPluginId.CRAWLERS to crawler.copy(crawlerIntelligence = CrawlerIntelligenceSettings(enabled = false))))
        val captured = requireNotNull(RetrievalRuntimeFactory.effectivePolicy(generic, "active", ToolPluginId.CRAWLERS))
        assertEquals(5, captured.config.maxPages)
        val lowerService = generic.copy(pluginExecution = generic.pluginExecution + (ToolPluginId.CRAWLERS to captured.plugin.copy(crawlerMaxPages = 3)))
        assertEquals(captured.plugin.retrievalIntelligence, lowerService.pluginExecution.getValue(ToolPluginId.CRAWLERS).retrievalIntelligence)
        assertEquals(3, RetrievalRuntimeFactory.effectivePolicy(lowerService, "active", ToolPluginId.CRAWLERS)!!.config.maxPages)
        val lowerProfile = generic.copy(profileBehavior = mapOf("active" to profile.copy(maxCrawlPages = 2)))
        assertNotEquals(captured, RetrievalRuntimeFactory.effectivePolicy(lowerProfile, "active", ToolPluginId.CRAWLERS))
        val changedReaders = generic.copy(profileBehavior = mapOf("active" to profile.copy(crawlerToolIds = setOf("connected:reader"))))
        assertNotEquals(captured, RetrievalRuntimeFactory.effectivePolicy(changedReaders, "active", ToolPluginId.CRAWLERS))
        assertNull(RetrievalRuntimeFactory.effectivePolicy(generic.copy(toolPluginStates = mapOf(ToolPluginId.CRAWLERS to false)), "active", ToolPluginId.CRAWLERS))
        assertNull(RetrievalRuntimeFactory.effectivePolicy(features, "active", ToolPluginId.CRAWLERS))
    }

    @Test fun profileDedicatedOverrideAndServiceDisableChooseExactlyOneOwner() {
        val override = features.copy(profileBehavior = mapOf("active" to profile.copy(crawlerIntelligence = CrawlerIntelligenceSettings(enabled = false))))
        assertTrue(RetrievalRuntimeFactory.configuredPolicies(override, "active", listOf(tool("crawler"))).containsKey(ToolPluginId.CRAWLERS))
        val disabled = override.copy(pluginExecution = override.pluginExecution + (ToolPluginId.CRAWLERS to crawler.copy(retrievalIntelligence = RetrievalIntelligenceSettings(enabled = false))))
        assertTrue(RetrievalRuntimeFactory.configuredPolicies(disabled, "active", listOf(tool("crawler"))).isEmpty())
    }

    private fun tool(name: String): ResolvedAgentTool {
        val implementation = object : AgentTool {
            override val definition = AgentToolDefinition(name, "test", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = error("Policy selection must not invoke a source")
        }
        return ResolvedAgentTool(implementation, null, "Test", name, name)
    }
}
