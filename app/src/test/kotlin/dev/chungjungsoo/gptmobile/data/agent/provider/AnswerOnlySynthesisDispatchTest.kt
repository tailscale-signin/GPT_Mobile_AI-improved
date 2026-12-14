package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerOnlySynthesisDispatchTest {
    @Test fun answerSynthesisRetainsTheSelectedRouteAndDisablesBothToolChannelsBeforeOpeningTheAdapter() = runBlocking {
        val opened = mutableListOf<Pair<PlatformV2, RequestConstraints>>()
        val catalogs = mutableListOf<List<AgentToolDefinition>>()
        val factory = RemoteProviderSessionFactory { _, profile, constraints ->
            opened += profile to constraints
            object : AgentProviderSession {
                override val supportsIntelligenceRunControl = true
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = kotlinx.coroutines.flow.flow<ProviderEvent> {
                    catalogs += tools
                }
            }
        }
        val selected = PlatformV2(name = "Original", compatibleType = ClientType.OPENAI, model = "original-model", apiUrl = "https://api.openai.com/v1")
        val dispatcher = ProviderSessionDispatcher(factory, factory, factory, factory) { _, _, _, _ -> error("No local fallback") }
        val session = dispatcher.openSession(emptyList(), selected, RequestConstraints(allowTools = true, allowGatewayLocalTools = true, nextToolResultReserveTokens = 128))
        assertTrue(session.supportsAnswerOnlySynthesis)
        withContext(dev.chungjungsoo.gptmobile.data.agent.AnswerOnlySynthesisScope()) { session.streamRound(emptyList(), emptyList()).toList() }
        assertEquals(2, opened.size)
        assertTrue(opened.all { it.first === selected })
        assertFalse(opened.last().second.allowTools)
        assertFalse(opened.last().second.allowGatewayLocalTools)
        assertEquals(0, opened.last().second.nextToolResultReserveTokens)
        assertEquals(listOf(emptyList<AgentToolDefinition>()), catalogs)
    }

    @Test fun opaqueGatewayAndLocalSessionsCannotClaimAnswerOnlySynthesisSupport() = runBlocking {
        val factory = RemoteProviderSessionFactory { _, _, _ ->
            object : AgentProviderSession {
                override val supportsIntelligenceRunControl = true
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = emptyFlow<ProviderEvent>()
            }
        }
        val dispatcher = ProviderSessionDispatcher(factory, factory, factory, factory) { _, _, _, _ -> factory.open(emptyList(), PlatformV2(name = "Local"), RequestConstraints()) }
        for (type in listOf(ClientType.LLAMA, ClientType.LITERT_LM, ClientType.CUSTOM, ClientType.OLLAMA, ClientType.FREE)) {
            val session = dispatcher.openSession(emptyList(), PlatformV2(name = "Original", compatibleType = type), RequestConstraints())
            assertFalse(session.supportsAnswerOnlySynthesis)
            withContext(dev.chungjungsoo.gptmobile.data.agent.AnswerOnlySynthesisScope()) {
                assertTrue(runCatching { session.streamRound(emptyList(), emptyList()).toList() }.isFailure)
            }
        }
    }
}
