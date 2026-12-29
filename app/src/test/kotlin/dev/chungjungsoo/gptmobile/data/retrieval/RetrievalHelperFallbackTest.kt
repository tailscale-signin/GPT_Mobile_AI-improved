package dev.chungjungsoo.gptmobile.data.retrieval

import dev.chungjungsoo.gptmobile.data.agent.AcceptedIntelligenceEffortScope
import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.PluginExecutionSettings
import dev.chungjungsoo.gptmobile.data.model.RetrievalIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileMode
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileSelection
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RetrievalHelperFallbackTest {
    private val search = object : AgentTool {
        override val definition = AgentToolDefinition("web_search", "Search", buildJsonObject {})
        override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
            val preview = buildJsonObject {
                put("url", "https://example.org/record")
                put("title", "Project record")
                put("snippet", "The project finished its review in September.")
            }
            return AgentToolResult(callId, ToolResultContent.Json(buildJsonObject { put("sources", JsonArray(listOf(preview))) }), false)
        }
    }

    @Test fun missingGatewayUsesOnlyAnExplicitAvailableFallbackAcrossEveryEffort() = runBlocking {
        val active = PlatformV2(uid = "active", name = "Active", compatibleType = ClientType.CUSTOM, model = "active-model")
        val local = PlatformV2(uid = "local", name = "Local", compatibleType = ClientType.LITERT_LM, model = "local-model")
        val settings = mockk<SettingRepository>()
        coEvery { settings.fetchPlatformV2s() } returns listOf(active, local)
        coEvery { settings.providerPermissionRevision(active) } returns "current"
        val factory = RetrievalRuntimeFactory(settings, mockk(), mockk(), RetrievalRunStore(mockk()), mockk())
        for (level in IntelligenceEffort.entries) {
            for (explicit in listOf(false, true)) {
                val config = RetrievalIntelligenceSettings(
                    defaultProfile = RetrievalProfileSelection(RetrievalProfileMode.GATEWAY),
                    fallbackProfile = if (explicit) RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, local.uid) else null,
                    caching = false
                )
                val features = AppFeatureSettings(
                    toolPluginStates = mapOf(ToolPluginId.WEB_ACCESS to true, ToolPluginId.WEB_SEARCH to true),
                    pluginExecution = mapOf(ToolPluginId.WEB_SEARCH to PluginExecutionSettings(retrievalIntelligence = config))
                )
                coEvery { settings.getFeatureSettings() } returns features
                val helpers = mutableListOf<String>()
                val tools = factory.attach(
                    listOf(ResolvedAgentTool(search, null, null, "web_search", "web_search")),
                    active, "turn-$level-$explicit", 42, false, "project history", level, null, null,
                    generate = { profile, _, _, _ ->
                        helpers += profile.uid
                        RetrievalModelOutput("{}", profile.uid, profile.model)
                    },
                    progress = {},
                    chatToolPolicy = JsonObject(emptyMap())
                )
                val result = withContext(AcceptedIntelligenceEffortScope(level)) {
                    tools.single().tool.execute("search", buildJsonObject { put("query", "project history") })
                }
                assertFalse(result.isError)
                val payload = (result.content as ToolResultContent.Json).value.jsonObject
                assertEquals(1, (payload.getValue("sources") as JsonArray).size)
                val receipt = payload.getValue("retrieval").jsonObject
                assertEquals(JsonPrimitive("PROFILE_UNAVAILABLE"), receipt["routeConfigurationStatus"])
                assertEquals(JsonPrimitive(explicit), receipt["distinctFallbackAvailable"])
                if (explicit && level != IntelligenceEffort.INSTANT) {
                    assertEquals(setOf(local.uid), helpers.toSet())
                    assertEquals(JsonPrimitive("MODEL_RESPONSE_RECEIVED"), receipt["routeStatus"])
                } else {
                    assertTrue(helpers.isEmpty())
                    assertEquals(JsonPrimitive(0), receipt["requestedWorkerStages"])
                }
                if (!explicit) assertEquals(JsonPrimitive("SOURCES_ONLY"), receipt["helperFallback"])
            }
        }
    }
}
