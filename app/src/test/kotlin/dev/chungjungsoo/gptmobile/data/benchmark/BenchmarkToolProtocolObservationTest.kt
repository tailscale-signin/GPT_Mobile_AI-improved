package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.context.ToolExecutionMode
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkToolProtocolObservationTest {
    private suspend fun lookup(modes: List<ToolExecutionMode?>, splitProtocol: Boolean = false): BenchmarkSample {
        var round = 0
        val runner = BenchmarkRunner({ _, _ ->
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    val mode = modes[round++]
                    emit(ProviderEvent.RequestConfigured(actualRuntime = "litert_lm", advertisedToolCount = tools.size, requestedOutputTokens = 2048, effectiveOutputTokens = 1024, toolExecutionMode = mode.takeUnless { splitProtocol }))
                    if (splitProtocol) {
                        emit(ProviderEvent.Usage(inputTokens = 17, outputTokens = 2))
                        emit(ProviderEvent.RequestConfigured(toolExecutionMode = mode))
                    }
                    // Sparse budget or reasoning observations must not erase the protocol.
                    emit(ProviderEvent.RequestConfigured(serializedOutputTokens = 512))
                    if (exchanges.isEmpty()) {
                        emit(ProviderEvent.ToolCall("lookup", "benchmark_lookup", buildJsonObject { put("key", "parcel") }))
                    } else {
                        emit(ProviderEvent.TextDelta((exchanges.last().results.single().content as ToolResultContent.Text).text))
                    }
                    emit(ProviderEvent.Completed)
                }
            }
        })
        return runner.run(BenchmarkCase("tool-protocol", "Tool protocol", "tools", "Look up parcel"), true)
    }

    @Test fun passingBridgeToolProbeRetainsActualProtocolThroughSparseSettings() = runTest {
        val result = lookup(listOf(ToolExecutionMode.PROMPT_BRIDGE, ToolExecutionMode.PROMPT_BRIDGE))
        assertEquals(BenchmarkOutcome.PASSED, result.outcome)
        assertEquals("PROMPT_BRIDGE", result.adapterRequestSettings["toolExecutionMode"])
        assertEquals("512", result.adapterRequestSettings["serializedOutputTokens"])
        assertEquals(2, result.rounds.size)
        result.rounds.forEach { round ->
            assertEquals(ToolExecutionMode.PROMPT_BRIDGE, round.requestSettings.first().toolExecutionMode)
            assertEquals("PROMPT_BRIDGE", round.requestSettings.first().fields["toolExecutionMode"])
            assertNull(round.requestSettings.last().toolExecutionMode)
            assertNull(round.settingsConfirmedByProvider)
        }
    }

    @Test fun changedProtocolRemainsAttachedToItsOwnRound() = runTest {
        val result = lookup(listOf(ToolExecutionMode.NATIVE, ToolExecutionMode.PROMPT_BRIDGE))
        assertEquals(BenchmarkOutcome.PASSED, result.outcome)
        assertEquals(listOf(ToolExecutionMode.NATIVE, ToolExecutionMode.PROMPT_BRIDGE), result.rounds.map { it.requestSettings.first().toolExecutionMode })
        assertEquals("PROMPT_BRIDGE", result.adapterRequestSettings["toolExecutionMode"])
    }

    @Test fun modeOnlyObservationDoesNotRestartRoundsOrEraseUsageAndCaps() = runTest {
        val result = lookup(listOf(ToolExecutionMode.PROMPT_BRIDGE, ToolExecutionMode.PROMPT_BRIDGE), splitProtocol = true)
        assertEquals(BenchmarkOutcome.PASSED, result.outcome)
        assertEquals(2, result.rounds.size)
        assertEquals(2048, result.requestedOutputTokens)
        assertEquals(1024, result.effectiveRequestOutputTokens)
        assertEquals("2048", result.adapterRequestSettings["requestedOutputTokens"])
        assertEquals("1024", result.adapterRequestSettings["effectiveOutputTokens"])
        result.rounds.forEach { round ->
            assertEquals(17, round.inputTokens)
            assertEquals(2, round.outputTokens)
            assertEquals(3, round.requestSettings.size)
            assertEquals(ToolExecutionMode.PROMPT_BRIDGE, round.requestSettings[1].toolExecutionMode)
        }
    }

    @Test fun successfulToolCallAndRuntimeNameDoNotInventUnobservedProtocol() = runTest {
        val result = lookup(listOf(null, null))
        assertEquals(BenchmarkOutcome.PASSED, result.outcome)
        assertNull(result.adapterRequestSettings["toolExecutionMode"])
        assertTrue(result.rounds.flatMap { it.requestSettings }.all { it.toolExecutionMode == null && "toolExecutionMode" !in it.fields })
    }
}
