package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.provider.ChatCompletionsEventAssembler
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ChatFunctionDelta
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ChatToolCallDelta
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolRoundAdmissionTest {
    @Test fun completeCallOverflowRetriesOnceWithoutDispatchingRejectedWrites() = runBlocking {
        var rounds = 0
        val executed = mutableListOf<String>()
        val tool = object : AgentTool {
            override val definition = AgentToolDefinition("update_record", "Update an authorized record", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: kotlinx.serialization.json.JsonObject): AgentToolResult {
                executed += callId
                return AgentToolResult(callId, ToolResultContent.Text("Updated once"), false)
            }
        }
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                when (rounds++) {
                    0 -> {
                        val assembler = ChatCompletionsEventAssembler()
                        val rejected = List(32) { index ->
                            ChatToolCallDelta(index, "rejected-$index", function = ChatFunctionDelta("update_record", "{}"))
                        }
                        assembler.accept(null, null, rejected, "tool_calls").forEach { emit(it) }
                    }
                    1 -> {
                        assertTrue(tools.single().description.contains("at most 1 total calls"))
                        assertTrue(exchanges.isEmpty())
                        assertTrue(executed.isEmpty())
                        emit(ProviderEvent.ToolCall("corrected", "update_record", buildJsonObject {}))
                    }
                    else -> {
                        assertEquals(listOf("corrected"), exchanges.flatMap { it.calls }.map { it.callId })
                        emit(ProviderEvent.TextDelta("Updated the authorized record once"))
                    }
                }
                emit(ProviderEvent.Completed)
            }
        }
        val events = AgentRunner(AgentRunLimits(maxToolCallsPerRound = 8)).run(session, listOf(tool)).toList()
        assertEquals(3, rounds)
        assertEquals(listOf("corrected"), executed)
        assertEquals(1, events.filterIsInstance<AgentRunEvent.Notice>().count { "smaller batch" in it.message })
        assertEquals(listOf("corrected"), events.filterIsInstance<AgentRunEvent.ToolFinished>().map { it.call.callId })
    }

    @Test fun oversizedArgumentsReceiveOneCompactRepairBeforeAnyDispatch() = runBlocking {
        var rounds = 0
        val executed = mutableListOf<String>()
        val tool = object : AgentTool {
            override val definition = AgentToolDefinition("lookup", "Lookup", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: kotlinx.serialization.json.JsonObject): AgentToolResult {
                executed += callId
                return AgentToolResult(callId, ToolResultContent.Text("Found"), false)
            }
        }
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                when (rounds++) {
                    0 -> throw ToolBatchOversizeException("ARGUMENT_BYTES_LOWER_BOUND", 16385, 16384, 1)
                    1 -> {
                        assertTrue(executed.isEmpty())
                        assertTrue(exchanges.isEmpty())
                        assertTrue(tools.single().description.contains("compact arguments"))
                        emit(ProviderEvent.ToolCall("compact", "lookup", buildJsonObject {}))
                    }
                    else -> emit(ProviderEvent.TextDelta("Found"))
                }
                emit(ProviderEvent.Completed)
            }
        }
        AgentRunner().run(session, listOf(tool)).toList()
        assertEquals(3, rounds)
        assertEquals(listOf("compact"), executed)
    }

    @Test fun completeCallOverflowChargesObservedCallsBeforeConsideringRepair() = runBlocking {
        var rounds = 0
        val tool = object : AgentTool {
            override val definition = AgentToolDefinition("lookup", "Lookup", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: kotlinx.serialization.json.JsonObject): AgentToolResult = error("No calls fit")
        }
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                if (rounds++ == 0) throw ToolBatchOversizeException("COMPLETE_CALL_COUNT", 32, 8, 32)
                assertTrue(tools.isEmpty())
                assertTrue(exchanges.isEmpty())
                emit(ProviderEvent.TextDelta("The rejected batch exhausted the observed-call allowance"))
                emit(ProviderEvent.Completed)
            }
        }
        val events = AgentRunner(AgentRunLimits(maxObservedToolCalls = 32, maxToolCallsPerRound = 8)).run(session, listOf(tool)).toList()
        assertEquals(2, rounds)
        assertTrue(events.none { it is AgentRunEvent.ToolFinished })
        assertTrue(events.filterIsInstance<AgentRunEvent.Notice>().none { "smaller batch" in it.message })
    }

    @Test fun parserSlotOverflowRetriesOneSmallBatchWithoutExecutingRejectedCalls() = runBlocking {
        var rounds = 0
        var executions = 0
        val tool = object : AgentTool {
            override val definition = AgentToolDefinition("lookup", "Lookup", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: kotlinx.serialization.json.JsonObject): AgentToolResult {
                executions++
                return AgentToolResult(callId, ToolResultContent.Text("Retained source"), false)
            }
        }
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                when (rounds++) {
                    0 -> throw ToolBatchOversizeException("STREAM_TOOL_SLOTS", 33, 32)
                    1 -> {
                        assertTrue(tools.single().description.contains("at most 1 total calls"))
                        assertTrue(exchanges.isEmpty())
                        emit(ProviderEvent.ToolCall("retry", "lookup", buildJsonObject {}))
                    }
                    else -> {
                        assertEquals("retry", exchanges.single().calls.single().callId)
                        emit(ProviderEvent.TextDelta("Evidence answer"))
                    }
                }
                emit(ProviderEvent.Completed)
            }
        }
        val events = AgentRunner().run(session, listOf(tool)).toList()
        assertEquals(3, rounds)
        assertEquals(1, executions)
        assertTrue(events.any { it == AgentRunEvent.Provider(ProviderEvent.Completed) })
    }

    @Test fun repeatedParserOverflowFallsBackOnceAndNeverDispatchesPartialBatches() = runBlocking {
        var rounds = 0
        val tool = object : AgentTool {
            override val definition = AgentToolDefinition("lookup", "Lookup", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: kotlinx.serialization.json.JsonObject): AgentToolResult = error("Rejected calls must not execute")
        }
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                if (rounds++ < 2) throw ToolBatchOversizeException("STREAM_TOOL_SLOTS", 33, 32)
                assertTrue(tools.isEmpty())
                emit(ProviderEvent.TextDelta("Unable to obtain new evidence"))
                emit(ProviderEvent.Completed)
            }
        }
        val events = AgentRunner().run(session, listOf(tool)).toList()
        assertEquals(3, rounds)
        assertTrue(events.none { it is AgentRunEvent.ToolFinished })
        assertEquals(1, events.filterIsInstance<AgentRunEvent.Notice>().count { "smaller batch" in it.message })
    }

    @org.junit.Test fun excerptFooterKeepsOnlyCompleteSourceReferences() {
        val url = "https://example.com/" + "a".repeat(500)
        val input = "x".repeat(1000) + "\n$url\nhttps://example.com/complete"
        val result = ToolObservationRetention.content(ToolResultContent.Text(input), 256) as ToolResultContent.Text
        assertTrue(result.text.toByteArray().size <= 256)
        assertTrue(result.text.contains("https://example.com/complete"))
        assertTrue(!result.text.contains("https://example.com/aaa"))
    }

    @Test fun stormCancelsStreamBeforeMaterializationAndPreservesSuccessfulEvidence() = runBlocking {
        var emitted = 0
        var executed = 0
        var round = 0
        val tool = object : AgentTool {
            override val definition = AgentToolDefinition("web_search", "Search", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: kotlinx.serialization.json.JsonObject): AgentToolResult {
                executed++
                return AgentToolResult(callId, ToolResultContent.Text("Useful source https://example.org/evidence"), false)
            }
        }
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                when (round++) {
                    0 -> emit(ProviderEvent.ToolCall("good", "web_search", buildJsonObject {}))
                    1 -> repeat(3000) {
                        emitted++
                        emit(ProviderEvent.ToolCall("storm-$it", "web_search", buildJsonObject {}))
                    }
                    else -> {
                        assertTrue(tools.isEmpty())
                        assertEquals(listOf("good"), exchanges.flatMap { it.calls }.map { it.callId })
                        assertTrue(exchanges.single().results.single().content.toString().contains("https://example.org/evidence"))
                        emit(ProviderEvent.TextDelta("Saved evidence answer"))
                    }
                }
                emit(ProviderEvent.Completed)
            }
        }
        val events = AgentRunner().run(session, listOf(tool)).toList()
        assertEquals(1, executed)
        assertTrue(emitted <= 33)
        assertEquals(1, events.filterIsInstance<AgentRunEvent.ToolFinished>().size)
        assertEquals(1, events.filterIsInstance<AgentRunEvent.Notice>().count { "oversized" in it.message })
        assertTrue(events.any { it == AgentRunEvent.Provider(ProviderEvent.Completed) })
    }

    @Test fun thirtyThreeIndependentReadsExecuteInBoundedGroupsExactlyOnce() = runBlocking {
        val seen = mutableListOf<String>()
        var rounds = 0
        val tool = object : AgentTool {
            override val definition = AgentToolDefinition("read_url", "Read", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: kotlinx.serialization.json.JsonObject): AgentToolResult {
                seen += callId
                return AgentToolResult(callId, ToolResultContent.Text("Evidence $callId"), false)
            }
        }
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                if (rounds++ == 0) {
                    repeat(33) { emit(ProviderEvent.ToolCall("read-$it", "read_url", buildJsonObject { put("url", "https://example.org/$it") })) }
                } else {
                    assertEquals(33, exchanges.single().results.size)
                    emit(ProviderEvent.TextDelta("Completed using saved evidence"))
                }
                emit(ProviderEvent.Completed)
            }
        }
        val events = AgentRunner(AgentRunLimits(maxToolCallsPerRound = 32)).run(session, listOf(tool)).toList()
        assertEquals(33, seen.size)
        assertEquals(33, seen.distinct().size)
        assertTrue(events.any { it == AgentRunEvent.Provider(ProviderEvent.Completed) })
    }

    @Test fun eightValidCallsFitAndDuplicatesAndHugeArgumentsDoNot() {
        val admission = ToolRoundAdmission()
        repeat(8) { assertTrue(admission.admit(ProviderEvent.ToolCall("c$it", "search", buildJsonObject {}))) }
        assertFalse(admission.admit(ProviderEvent.ToolCall("c0", "read", buildJsonObject {})))
        assertFalse(ToolRoundAdmission().admit(ProviderEvent.ToolCall("large", "search", buildJsonObject { put("query", "界".repeat(20_000)) })))
        assertFalse(ToolRoundAdmission().admit(ProviderEvent.ToolCall("x".repeat(257), "search", buildJsonObject {})))
    }

    @Test fun infiniteConfiguredExecutionStillHasFiniteObservedLimit() {
        val admission = ToolRoundAdmission(Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE)
        var admitted = 0
        repeat(3000) { if (admission.admit(ProviderEvent.ToolCall("c$it", "tool$it", buildJsonObject {}))) admitted++ }
        assertEquals(MAX_BUFFERED_TOOL_CALLS, admitted)
    }

    @Test fun recoveryWrapperCannotBufferTheStormBeforeTheRunner() = runBlocking {
        var emitted = 0
        val source = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                repeat(3000) {
                    emitted++
                    emit(ProviderEvent.ToolCall("c$it", "web_search", buildJsonObject {}))
                }
            }
        }
        val wrapper = OutputLimitRecoverySession(source) { _, _ -> error("No continuation") }
        val failure = runCatching { wrapper.streamRound(emptyList(), emptyList()).toList() }.exceptionOrNull() as ToolBatchOversizeException
        assertEquals("SAME_TOOL_COUNT", failure.threshold)
        assertEquals(17, failure.completeCallIds)
        assertEquals(17, emitted)
    }

    @Test fun wrapperRejectedCompleteCallsConsumeObservedAllowanceWithoutDispatch() = runBlocking {
        var rounds = 0
        var executions = 0
        val tool = object : AgentTool {
            override val definition = AgentToolDefinition("lookup", "Lookup", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: kotlinx.serialization.json.JsonObject): AgentToolResult {
                executions++
                error("A rejected batch must never dispatch")
            }
        }
        val source = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                if (rounds++ == 0) {
                    repeat(17) { emit(ProviderEvent.ToolCall("rejected-$it", "lookup", buildJsonObject {})) }
                } else {
                    assertTrue(tools.isEmpty())
                    assertTrue(exchanges.isEmpty())
                    emit(ProviderEvent.TextDelta("The rejected calls exhausted the observed allowance"))
                }
                emit(ProviderEvent.Completed)
            }
        }
        val wrapper = OutputLimitRecoverySession(source) { _, _ -> error("No continuation") }
        val events = AgentRunner(AgentRunLimits(maxObservedToolCalls = 17)).run(wrapper, listOf(tool)).toList()
        assertEquals(2, rounds)
        assertEquals(0, executions)
        assertTrue(events.none { it is AgentRunEvent.ToolFinished })
        assertTrue(events.filterIsInstance<AgentRunEvent.Notice>().none { "smaller batch" in it.message })
    }

    @Test fun streamGuardCountsMultibyteFragmentsAtExactBoundary() {
        val guard = ToolStreamGuard()
        guard.append("😀".repeat(4095))
        guard.append("界")
        guard.append("a")
        val failure = runCatching { guard.append("b") }.exceptionOrNull() as ToolBatchOversizeException
        assertEquals("ARGUMENT_BYTES_LOWER_BOUND", failure.threshold)
        assertEquals(16385, failure.observedValue)
    }
}
