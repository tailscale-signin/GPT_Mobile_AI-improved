package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.context.ToolExecutionMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class ProviderRoundObservationsTest {
    @Test fun sparseSettingsDoNotRestartTheRoundOrCumulativeUsage() = runBlocking {
        val events = listOf(
            ProviderEvent.RequestConfigured(effectiveOutputTokens = 256),
            ProviderEvent.Usage(outputTokens = 5),
            ProviderEvent.RequestConfigured(toolExecutionMode = ToolExecutionMode.NONE),
            ProviderEvent.Usage(outputTokens = 7),
            ProviderEvent.RequestConfigured(actualRuntime = "LITERT_LM", actualAccelerator = "CPU"),
            ProviderEvent.Usage(outputTokens = 7),
            ProviderEvent.Completed
        )
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flowOf(*events.toTypedArray())
        }
        var starts = 0
        var roundOutput = 0
        var totalOutput = 0
        val observed = session.withRoundStartObservation {
            starts++
            roundOutput = 0
        }
        val first = observed.streamRound(emptyList(), emptyList())
        assertEquals(0, starts)
        repeat(2) {
            val received = mutableListOf<ProviderEvent>()
            first.collect { event ->
                received += event
                if (event is ProviderEvent.Usage) {
                    val next = maxOf(roundOutput, requireNotNull(event.outputTokens))
                    totalOutput += next - roundOutput
                    roundOutput = next
                }
            }
            assertEquals(events, received)
        }
        assertEquals(2, starts)
        assertEquals(14, totalOutput)
    }

    @Test fun retainedCompletionDoesNotStartAnotherProviderRound() = runBlocking {
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = error("No provider call expected")
            override suspend fun completeFromReceipts(exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flowOf(ProviderEvent.Completed)
        }
        var starts = 0
        val observed = session.withRoundStartObservation { starts++ }
        assertEquals(listOf(ProviderEvent.Completed), requireNotNull(observed.completeFromReceipts(emptyList())).toList())
        assertEquals(0, starts)
    }
}
