package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolResultPreflightTest {
    @Test fun reportedThreeByteRemainderAfterFiveCallsCannotStarveTwoSearches() = runTest {
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolOutputBytes = 24_576, maxToolCalls = 64))
        val sizes = listOf(8192, 8192, 4096, 2048, 2045)
        val ordinary = budget.bind(object : AgentTool {
            override val definition = AgentToolDefinition("retained_evidence", "Ordinary evidence", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject) =
                AgentToolResult(callId, ToolResultContent.Text("e".repeat(sizes[callId.toInt()])), false)
        })
        sizes.indices.forEach { assertFalse(ordinary.execute(it.toString(), buildJsonObject {}).isError) }
        assertEquals(5, budget.usedCalls())
        assertEquals(3, budget.remainingOutputBytes())
        var searches = 0
        val search = budget.bind(object : AgentTool {
            override val definition = AgentToolDefinition("web_search", "Search sources", buildJsonObject {}, capabilities = setOf(AgentToolCapability.WEB_SEARCH))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                searches++
                return AgentToolResult(callId, ToolResultContent.Text("Source evidence. ".repeat(2000)), false)
            }
        })
        repeat(2) { index ->
            val result = search.execute("source-$index", buildJsonObject {})
            assertFalse(result.isError)
            assertFalse(result.outputBudgetExhausted)
            assertTrue(result.dispatched)
            assertNull(result.toolResultBudgetUsedBytes)
            assertNull(result.toolResultBudgetLimitBytes)
            assertTrue((result.content as ToolResultContent.Text).text.toByteArray(Charsets.UTF_8).size <= 16 * 1024)
        }
        assertEquals(2, searches)
        assertEquals(7, budget.usedCalls())
        assertEquals(24_576, budget.remainingOutputBytes())
    }

    @Test fun subMinimumSourceAllowancesNeverDispatchOrSpendALogicalCall() = runTest {
        for (capability in listOf(AgentToolCapability.WEB_SEARCH, AgentToolCapability.PAGE_READER)) {
            for (bytes in listOf(0, 48, 255)) {
                val budget = ToolExecutionBudget(AgentRunLimits(maxToolOutputBytes = bytes, maxToolCalls = 4))
                var dispatched = 0
                val reader = budget.bind(object : AgentTool {
                    override val definition = AgentToolDefinition("current_reader", "Read source", buildJsonObject {}, capabilities = setOf(capability))
                    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                        dispatched++
                        return AgentToolResult(callId, ToolResultContent.Text("Useful evidence"), false)
                    }
                })

                val blocked = reader.execute("unusable-read", buildJsonObject {})

                assertTrue(blocked.isError)
                assertEquals("RESULT_BYTE_PREFLIGHT", blocked.errorCode)
                assertTrue(blocked.outputBudgetExhausted)
                assertFalse(blocked.dispatched)
                assertEquals(0, dispatched)
                assertEquals(0, budget.usedCalls())
                assertEquals(bytes, budget.remainingOutputBytes())
                assertEquals(if (bytes == 0) 0 else null, blocked.toolResultBudgetUsedBytes)
                assertEquals(if (bytes == 0) 0 else null, blocked.toolResultBudgetLimitBytes)
                assertFalse(reader.hasIndependentSourceAllowance)
            }
        }
    }

    @Test fun sixRemainingBytesCannotSpendAnotherSourceRequestOrLogicalCall() = runTest {
        // Retain the existing CI selector: six ordinary bytes no longer consume a source's projection.
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolOutputBytes = 24_576, maxToolCalls = 4))
        val filler = budget.bind(object : AgentTool {
            override val definition = AgentToolDefinition("saved_evidence", "Existing evidence", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject) =
                AgentToolResult(callId, ToolResultContent.Text("x".repeat(if (callId == "first") 16_384 else 8_186)), false)
        })
        assertFalse(filler.execute("first", buildJsonObject {}).isError)
        assertFalse(filler.execute("second", buildJsonObject {}).isError)
        assertEquals(6, budget.remainingOutputBytes())
        val spent = budget.usedCalls()
        var dispatched = 0
        val reader = budget.bind(object : AgentTool {
            override val definition = AgentToolDefinition("read_url", "Read source", buildJsonObject {}, capabilities = setOf(AgentToolCapability.PAGE_READER))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                dispatched++
                return AgentToolResult(callId, ToolResultContent.Text("Useful source evidence. ".repeat(2000)), false)
            }
        })
        val result = reader.execute("independent-read", buildJsonObject {})
        assertFalse(result.isError)
        assertFalse(result.outputBudgetExhausted)
        assertTrue(result.dispatched)
        assertEquals(1, dispatched)
        assertEquals(spent + 1, budget.usedCalls())
        assertEquals(24_576, budget.remainingOutputBytes())
        assertNull(result.toolResultBudgetUsedBytes)
        assertNull(result.toolResultBudgetLimitBytes)
        assertTrue((result.content as ToolResultContent.Text).text.toByteArray(Charsets.UTF_8).size <= 16 * 1024)
        assertTrue((result.retainedContent as ToolResultContent.Text).text.toByteArray(Charsets.UTF_8).size <= 64 * 1024)
        val ordinary = filler.execute("ordinary-remainder", buildJsonObject {})
        assertTrue(ordinary.outputBudgetExhausted)
        assertEquals(24_576, ordinary.toolResultBudgetUsedBytes)
        assertEquals(24_576, ordinary.toolResultBudgetLimitBytes)
        val blocked = reader.execute("over-call-cap", buildJsonObject {})
        assertFalse(blocked.dispatched)
        assertTrue(blocked.toolCallBudgetExhausted)
        assertFalse(blocked.outputBudgetExhausted)
        assertEquals(4, budget.usedCalls())
        assertEquals(1, dispatched)
    }

    @Test fun aUsefulSourceAllowanceStillDispatchesAndRemainsBounded() = runTest {
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolOutputBytes = 512, maxToolCalls = 2))
        var dispatched = 0
        val evidence = "Useful evidence. ".repeat(1500)
        val reader = budget.bind(object : AgentTool {
            override val definition = AgentToolDefinition("read_url", "Read source", buildJsonObject {}, capabilities = setOf(AgentToolCapability.PAGE_READER))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                dispatched++
                return AgentToolResult(callId, ToolResultContent.Text(evidence), false)
            }
        })
        val result = reader.execute("useful-read", buildJsonObject {})
        assertFalse(result.isError)
        assertEquals(1, dispatched)
        assertEquals(1, budget.usedCalls())
        assertEquals(512, budget.remainingOutputBytes())
        assertNull(result.toolResultBudgetUsedBytes)
        assertNull(result.toolResultBudgetLimitBytes)
        assertTrue((result.content as ToolResultContent.Text).text.toByteArray(Charsets.UTF_8).size <= 512)
        assertEquals(evidence, (result.retainedContent as ToolResultContent.Text).text)
        assertTrue((result.retainedContent as ToolResultContent.Text).text.toByteArray(Charsets.UTF_8).size <= 64 * 1024)
        assertTrue(reader.hasIndependentSourceAllowance)
        val last = reader.execute("last-read", buildJsonObject {})
        assertFalse(last.isError)
        assertFalse(last.outputBudgetExhausted)
        assertTrue(last.toolCallBudgetExhausted)
        assertFalse(reader.hasIndependentSourceAllowance)
        assertEquals(2, budget.usedCalls())
        assertFalse(reader.execute("blocked-read", buildJsonObject {}).dispatched)
        assertEquals(2, dispatched)
    }

    @Test fun ordinaryResultExhaustionKeepsItsScopeAndRequiresIndependentSourceCapacity() = runTest {
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolOutputBytes = 512, maxToolCalls = 4))
        val ordinary = budget.bind(object : AgentTool {
            override val definition = AgentToolDefinition("saved_evidence", "Ordinary evidence", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject) =
                AgentToolResult(callId, ToolResultContent.Text("x".repeat(512)), false)
        })
        val source = budget.bind(object : AgentTool {
            override val definition = AgentToolDefinition("current_reader", "Independent source", buildJsonObject {}, capabilities = setOf(AgentToolCapability.PAGE_READER))
            override suspend fun execute(callId: String, arguments: JsonObject) =
                AgentToolResult(callId, ToolResultContent.Text("Source evidence"), false)
        })
        val exhausted = ordinary.execute("ordinary", buildJsonObject {})
        assertTrue(exhausted.outputBudgetExhausted)
        assertEquals(ToolOutputBudgetScope.ORDINARY_RESULTS, exhausted.outputBudgetScope)
        assertEquals(512, exhausted.toolResultBudgetUsedBytes)
        assertEquals(512, exhausted.toolResultBudgetLimitBytes)
        assertFalse(ordinary.hasIndependentSourceAllowance)
        assertTrue(source.hasIndependentSourceAllowance)
        assertFalse(exhausted.exhaustsRunOutputBudget(source.hasIndependentSourceAllowance))
        assertTrue(exhausted.exhaustsRunOutputBudget(false))
        val legacy = AgentToolResult("legacy", ToolResultContent.Text("Unscoped budget refusal"), true, outputBudgetExhausted = true)
        assertEquals(ToolOutputBudgetScope.RUN, legacy.outputBudgetScope)
        assertTrue(legacy.exhaustsRunOutputBudget(source.hasIndependentSourceAllowance))
        assertTrue(legacy.exhaustsRunOutputBudget(false))
        assertFalse(exhausted.copy(outputBudgetExhausted = false).exhaustsRunOutputBudget(false))
        assertTrue(exhausted.outputBudgetExhausted)
        assertEquals(1, budget.usedCalls())
    }
}
