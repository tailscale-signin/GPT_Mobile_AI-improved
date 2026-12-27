package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.context.TextTokenEstimate
import dev.chungjungsoo.gptmobile.data.rag.FactRecall
import dev.chungjungsoo.gptmobile.data.rag.FactVaultSettings
import dev.chungjungsoo.gptmobile.data.rag.MemoryDepth
import dev.chungjungsoo.gptmobile.data.rag.MemoryLearning
import dev.chungjungsoo.gptmobile.data.rag.VaultFact
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectedMemoryRecallTest {
    private val config = FactVaultSettings(allowCloudRecall = true, externalRecallEnabled = true, externalMemoryConnections = setOf("mem0", "supermemory", "graphiti"))
    private fun tool(provider: String, name: String, fields: String, required: String = "\"query\""): ResolvedAgentTool {
        val schema = Json.parseToJsonElement("""{"properties":{"query":{"type":"string"},$fields},"required":[$required]}""").jsonObject
        val tool = object : AgentTool {
            override val definition = AgentToolDefinition(name, "", schema)
            override suspend fun execute(callId: String, arguments: JsonObject) = AgentToolResult(callId, ToolResultContent.Text("Memory evidence"), false)
        }
        return ResolvedAgentTool(tool, provider, provider, name, "${provider}_$name")
    }
    private val mem0 get() = tool("mem0", "search_memories", "\"user_id\":{\"type\":\"string\"},\"limit\":{\"type\":\"integer\"}")
    private val supermemory get() = tool("supermemory", "search_memory", "\"containerTag\":{\"type\":\"string\"}")
    private val graphiti get() = tool("graphiti", "search_memory_facts", "\"group_ids\":{\"anyOf\":[{\"type\":\"array\"},{\"type\":\"null\"}]},\"max_facts\":{\"type\":\"integer\"}")

    @Test fun assistantKeepsScopedSearchOutOfModelDelegationAndColdDiscovery() {
        val local = mem0.copy(connectionUid = null, realToolName = "memory")
        val public = mem0.copy(connectionUid = "calendar", realToolName = "calendar_today")
        val selected = mem0
        val tools = listOf(local, public, selected, graphiti.copy(connectionUid = "unselected"), selected.copy(realToolName = "write"))
        fun catalog(settings: FactVaultSettings? = config, privateChat: Boolean = false) =
            ConnectedMemoryRecall.catalog(tools, settings, assistant = true, privateConversation = privateChat, excluded = false)
        assertEquals(listOf(public), catalog().model)
        assertEquals(listOf(selected), catalog().automatic)
        assertTrue(catalog(privateChat = true).automatic.isEmpty())
        assertEquals(listOf(public), catalog(privateChat = true).model)
        for (settings in listOf(config.copy(sameChatOnly = true), config.copy(reviewBeforeRecall = true), config.copy(externalRecallEnabled = false))) {
            val scoped = catalog(settings)
            assertEquals(listOf(public), scoped.model)
            assertTrue(scoped.automatic.isEmpty())
        }
        val ordinary = ConnectedMemoryRecall.catalog(tools, config, assistant = false, privateConversation = false, excluded = false)
        assertEquals(tools, ordinary.model)
        assertTrue(ordinary.automatic.isEmpty())
        val skipped = ConnectedMemoryRecall.catalog(tools, config, assistant = false, privateConversation = false, excluded = true)
        assertFalse(local in skipped.model)
        assertTrue(public in skipped.model)
    }

    @Test fun lateDiscoveryRechecksBothPublishedSchemasAndExecutableTools() = runTest {
        val allowed = mem0.copy(connectionUid = "calendar", realToolName = "calendar_today")
        val search = mem0
        val local = mem0.copy(connectionUid = null, realToolName = "memory")
        val scope = ConnectedMemoryRecall.Scope(assistant = true, privateConversation = false, excluded = false) { config }
        var discovered = listOf(allowed)
        val directory = allowed.copy(connectionUid = null, realToolName = "discover_available_tools", dynamicTools = { discovered })
        val (captured, tools) = kotlinx.coroutines.withContext(scope) {
            val policy = requireNotNull(kotlinx.coroutines.currentCoroutineContext()[ConnectedMemoryRecall.Scope])
            policy to policy.split(listOf(directory, local, search))
        }
        assertEquals(listOf(search), tools.automatic)
        val load = requireNotNull(tools.model.single().dynamicTools)
        assertEquals(listOf(allowed), load())
        discovered = listOf(local, allowed, search, search.copy(realToolName = "write"))
        assertEquals(listOf(allowed), captured.visible(discovered))
        assertEquals(listOf(allowed), load())
        val excluded = ConnectedMemoryRecall.Scope(assistant = false, privateConversation = false, excluded = true) { config }
        assertFalse(local in requireNotNull(excluded.visible(listOf(directory)).single().dynamicTools).invoke())
    }

    @Test fun sixLevelsShareOneConnectorBudgetAndPreserveUserConsent() = runTest {
        val connectors = listOf(mem0, graphiti, tool("supermemory", "search_memory", "\"top_k\":{\"type\":\"integer\"}"))
        for (level in IntelligenceEffort.entries) {
            val depth = MemoryDepth.forEffort(level)
            for (settings in listOf(config, config.copy(maxRecall = 1, recallTokens = 128))) {
                val limits = mutableListOf<Int>()
                val available = requireNotNull(ConnectedMemoryRecall.remaining(settings, level, FactRecall()))
                val result = ConnectedMemoryRecall.recall(connectors, "Recall my preferences", available, "turn", { true }) { _, id, arguments ->
                    limits += arguments.filterKeys { it != "query" }.values.single().jsonPrimitive.content.toInt()
                    AgentToolResult(id, ToolResultContent.Text("Résumé 🏠".repeat(1000)), false)
                }
                val bound = depth.constrain(settings)
                assertEquals(level.title, bound.maxRecall, limits.sum())
                assertTrue(limits.all { it > 0 })
                assertTrue(result.toByteArray().size <= bound.recallTokens * 3)
                assertTrue(result.contains("Résumé"))
                assertFalse(result.contains('�'))
            }
        }
    }

    @Test fun localEvidenceAndConnectorsShareTheSameTurnLimit() = runTest {
        val fact = VaultFact("local", MemoryLearning.observation("I prefer short answers"))
        val local = FactRecall(listOf(fact))
        val used = TextTokenEstimate.estimate(local.prefix())
        for (level in IntelligenceEffort.entries) {
            val depth = MemoryDepth.forEffort(level)
            val available = requireNotNull(ConnectedMemoryRecall.remaining(config, level, local))
            assertEquals(depth.items - 1, available.maxRecall)
            assertEquals(depth.tokens - used, available.recallTokens)
            val result = ConnectedMemoryRecall.recall(listOf(mem0), "preferences", available, "turn", { true }) { _, id, args ->
                assertEquals(available.maxRecall.toString(), args.getValue("limit").jsonPrimitive.content)
                AgentToolResult(id, ToolResultContent.Text("Concise. ".repeat(1000)), false)
            }
            assertTrue(used + TextTokenEstimate.estimate(result) <= depth.tokens)
            assertNull(ConnectedMemoryRecall.remaining(config.copy(maxRecall = 1), level, local))
            assertNull(ConnectedMemoryRecall.remaining(config.copy(recallTokens = used + 127), level, local))
        }
    }

    @Test fun connectorMinimumCannotIncreaseTheApprovedRequest() {
        val large = tool("mem0", "search_memories", "\"limit\":{\"type\":\"integer\",\"minimum\":8}")
        assertNull(ConnectedMemoryRecall.arguments(large, "question", "", 2))
        assertEquals("8", ConnectedMemoryRecall.arguments(large, "question", "", 8)!!.getValue("limit").jsonPrimitive.content)
    }

    @Test fun `provider arguments honor chosen namespace and discovered required fields`() {
        assertEquals("user", ConnectedMemoryRecall.arguments(mem0, "query", "user", 5)!!.getValue("user_id").jsonPrimitive.content)
        assertEquals("space", ConnectedMemoryRecall.arguments(supermemory, "query", "space", 5)!!.getValue("containerTag").jsonPrimitive.content)
        assertEquals("project", ConnectedMemoryRecall.arguments(graphiti, "query", "project", 5)!!.getValue("group_ids").jsonArray.single().jsonPrimitive.content)
        assertNull(ConnectedMemoryRecall.arguments(tool("mem0", "search_memories", "\"account\":{\"type\":\"string\"}", "\"query\",\"account\""), "query", "", 5))
        assertNull(ConnectedMemoryRecall.arguments(tool("mem0", "search_memories", "\"limit\":{\"type\":\"integer\"}"), "query", "must-not-disappear", 5))
    }

    @Test fun `recall preserves full query and namespace rather than changing authority or intent`() {
        val query = "context ".repeat(100) + "final requirement"
        val namespace = "private-project-".repeat(30)
        val args = ConnectedMemoryRecall.arguments(mem0, query, namespace, 5)!!
        assertEquals(query, args.getValue("query").jsonPrimitive.content)
        assertEquals(namespace, args.getValue("user_id").jsonPrimitive.content)
    }

    @Test fun `revocation during connected recall discards captured evidence`() = runTest {
        var enabled = true
        val result = ConnectedMemoryRecall.recall(listOf(mem0), "query", config, "turn", { enabled }) { _, id, _ ->
            enabled = false
            AgentToolResult(id, ToolResultContent.Text("revoked fact"), false)
        }
        assertEquals("", result)
    }

    @Test fun `automatic recall requires explicit selection and all memory privacy gates`() {
        val tools = listOf(mem0, supermemory, graphiti, tool("other", "search_memory", "\"limit\":{\"type\":\"integer\"}"))
        assertEquals(3, ConnectedMemoryRecall.select(tools, config).size)
        for (settings in listOf(config.copy(externalRecallEnabled = false), config.copy(externalMemoryConnections = emptySet()), config.copy(allowCloudRecall = false), config.copy(recallEnabled = false), config.copy(sameChatOnly = true), config.copy(reviewBeforeRecall = true))) assertTrue(ConnectedMemoryRecall.select(tools, settings).isEmpty())
    }

    @Test fun `one provider failure retains other evidence within budget and no writes are invoked`() = runTest {
        val calls = mutableListOf<String>()
        val result = ConnectedMemoryRecall.recall(listOf(mem0, supermemory, graphiti), "What are my preferences?", config.copy(recallTokens = 512), "turn", { true }) { tool, id, _ ->
            calls += tool.realToolName
            if (tool.connectionUid == "mem0") error("Unavailable")
            AgentToolResult(id, ToolResultContent.Text("Concise replies. ".repeat(1000)), false)
        }
        assertEquals(listOf("search_memories", "search_memory", "search_memory_facts"), calls)
        assertTrue(result.toByteArray().size <= 512 * 3)
        assertTrue(result.contains("Concise replies"))
        assertFalse(Json.parseToJsonElement(result).jsonObject.getValue("limitations").jsonArray.isEmpty())
        assertTrue(runCatching { ConnectedMemoryRecall.recall(listOf(mem0), "query", config, "turn", { true }) { _, _, _ -> throw CancellationException("Stop") } }.exceptionOrNull() is CancellationException)
    }
}
