package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.ToolOutputAllowance
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RepositoryGraphBudgetTest {
    @Test fun graphAcquisitionStopsBeforeAnyQueryWhenRuntimeAllowanceCannotHoldIdentity() = runTest {
        var requests = 0
        val tool = RepositoryGraphTool("repository_graph", defaultSource = { error("No route selection under exhausted output allowance") }) {
            requests++
            buildJsonObject {}
        }
        val result = withContext(ToolOutputAllowance(8000, 900)) {
            tool.execute(
                "small",
                buildJsonObject {
                    put("action", "query")
                    put("options", buildJsonObject { put("remaining_tool_bytes", 100000) })
                }
            )
        }
        assertEquals("OUTPUT_LIMIT", result.errorCode)
        assertFalse(result.dispatched)
        assertEquals(0, requests)
    }

    @Test fun callerOptionsCanOnlyReduceCurrentRuntimeBudgetAndRetainQuerySelectors() = runTest {
        val observed = mutableListOf<JsonObject>()
        val tool = RepositoryGraphTool("repository_graph") { arguments ->
            observed += arguments
            buildJsonObject { put("status", "PARTIALLY_INDEXED") }
        }
        for ((requested, expected) in listOf(12000 to 6000, 4096 to 4096)) {
            val result = withContext(ToolOutputAllowance(8000, 6000)) {
                tool.execute(
                    "bounded-$requested",
                    buildJsonObject {
                        put("action", "query")
                        put("query", "class")
                        put(
                            "options",
                            buildJsonObject {
                                put("budget_bytes", requested)
                                put("result_cursor", "exact-issued-cursor")
                                put("indexed_only", false)
                            }
                        )
                    }
                )
            }
            assertTrue(!result.isError)
            assertEquals(JsonPrimitive(expected), observed.last()["budget_bytes"])
            assertEquals(JsonPrimitive(expected), observed.last()["remaining_tool_bytes"])
            assertEquals(JsonPrimitive("exact-issued-cursor"), observed.last()["result_cursor"])
            assertEquals(JsonPrimitive(false), observed.last()["indexed_only"])
        }
    }
}
