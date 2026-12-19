package dev.chungjungsoo.gptmobile.data.delegation

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UltraToolSessionTest {
    @Test fun oneReadAndOneReauthorizedAnswerNeverChargeAThirdRound() = runTest {
        val tool = AgentToolDefinition("read_url", "Read", buildJsonObject {})
        val call = ProviderEvent.ToolCall("read", tool.name, buildJsonObject {})
        val result = AgentToolResult(call.callId, ToolResultContent.Text("Read page"), false)
        val history = listOf(AgentToolExchange(listOf(call), listOf(result)))
        for (allowed in listOf(true, false)) {
            val counts = mutableListOf<Int>()
            val provider = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> {
                    counts += tools.size
                    return flowOf(ProviderEvent.Completed)
                }
            }
            val scope = UltraAgentDispatch("crawler", true)
            var checked = 0
            scope.reserveAnswer = {
                checked++
                allowed
            }
            val child = UltraToolSession(provider, scope)
            assertEquals(ProviderEvent.Completed, child.streamRound(listOf(tool), emptyList()).single())
            val second = child.streamRound(listOf(tool), history).single()
            assertEquals(allowed, second is ProviderEvent.Completed)
            assertTrue(child.streamRound(listOf(tool), history).single() is ProviderEvent.Failed)
            assertEquals(1, checked)
            assertEquals(if (allowed) listOf(1, 0) else listOf(1), counts)
        }
    }
}
