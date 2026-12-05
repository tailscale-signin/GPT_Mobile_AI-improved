package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolResultPreflightTest {
    @Test fun subMinimumSourceAllowancesNeverDispatchOrSpendALogicalCall() = runTest {
        for (capability in listOf(AgentToolCapability.WEB_SEARCH, AgentToolCapability.PAGE_READER)) {
            for (bytes in listOf(48, 255)) {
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
                assertEquals(0, blocked.toolResultBudgetUsedBytes)
                assertEquals(bytes, blocked.toolResultBudgetLimitBytes)
            }
        }
    }

    @Test fun sixRemainingBytesCannotSpendAnotherSourceRequestOrLogicalCall() = runTest {
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolOutputBytes = 24_576, maxToolCalls = 24))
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
                return AgentToolResult(callId, ToolResultContent.Text("source"), false)
            }
        })
        val blocked = reader.execute("unusable-read", buildJsonObject {})
        assertEquals("RESULT_BYTE_PREFLIGHT", blocked.errorCode)
        assertTrue(blocked.outputBudgetExhausted)
        assertFalse(blocked.dispatched)
        assertEquals(0, dispatched)
        assertEquals(spent, budget.usedCalls())
        assertEquals(6, budget.remainingOutputBytes())
        assertEquals(24_570, blocked.toolResultBudgetUsedBytes)
        assertEquals(24_576, blocked.toolResultBudgetLimitBytes)
    }

    @Test fun aUsefulSourceAllowanceStillDispatchesAndRemainsBounded() = runTest {
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolOutputBytes = 512, maxToolCalls = 2))
        var dispatched = 0
        val reader = budget.bind(object : AgentTool {
            override val definition = AgentToolDefinition("read_url", "Read source", buildJsonObject {}, capabilities = setOf(AgentToolCapability.PAGE_READER))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                dispatched++
                return AgentToolResult(callId, ToolResultContent.Text("Useful evidence"), false)
            }
        })
        val result = reader.execute("useful-read", buildJsonObject {})
        assertFalse(result.isError)
        assertEquals(1, dispatched)
        assertEquals(1, budget.usedCalls())
        assertTrue(budget.remainingOutputBytes() in 1 until 512)
    }
}
