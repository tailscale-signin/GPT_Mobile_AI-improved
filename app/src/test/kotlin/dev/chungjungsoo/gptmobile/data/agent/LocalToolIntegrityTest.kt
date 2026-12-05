package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalToolIntegrityTest {
    private val schema = Json.parseToJsonElement("""{"type":"object","properties":{"id":{"type":"string","minLength":1}},"required":["id"],"additionalProperties":false}""") as JsonObject

    @Test
    fun missingIdentifierNeverDispatches() = runBlocking {
        var dispatched = 0
        val tool = object : AgentTool {
            override val definition = AgentToolDefinition("unsubscribe", "Mutation fixture", schema)
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                dispatched++
                return AgentToolResult(callId, ToolResultContent.Text("sent"), false)
            }
        }
        val result = ToolExecutionBudget(AgentRunLimits()).bind(tool).execute("bad", JsonObject(emptyMap()))
        assertEquals(0, dispatched)
        assertEquals("INVALID_ARGUMENTS", result.errorCode)
        assertFalse(result.dispatched)
        assertTrue(ToolResultEnvelope.encode("unsubscribe", result).contains("not_executed"))
    }

    @Test
    fun invalidCallsStayUnsentAndCorrectedCallsPreserveEvidence() = runBlocking {
        var dispatches = 0
        val small = ToolResultContent.Text("Exact observation")
        val bound = ToolExecutionBudget(AgentRunLimits()).bind(object : AgentTool {
            override val definition = AgentToolDefinition("unsubscribe", "Mutation fixture", schema)
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                dispatches++
                return AgentToolResult(callId, small, false)
            }
        })
        val arguments = JsonObject(emptyMap())
        repeat(4) { attempt ->
            val rejected = bound.execute("invalid-$attempt", arguments)
            assertEquals("INVALID_ARGUMENTS", rejected.errorCode)
            assertFalse(rejected.dispatched)
            assertEquals("PRECHECK_REJECTED", ToolResultEnvelope.executionState(rejected))
        }
        assertEquals(0, dispatches)
        val corrected = bound.execute("corrected", buildJsonObject { put("id", "entry") })
        assertEquals(1, dispatches)
        assertFalse(corrected.isError)
        assertTrue(corrected.dispatched)
        assertEquals(small, corrected.content)
        assertEquals(small, ToolResultEnvelope.compact(small, 1024))
    }

    @Test
    fun largeJsonThenSecondToolPreservesWholeEvidence() = runBlocking {
        val payload = buildJsonObject {
            put("indexedFallback", true)
            put("notice", "Prices and availability are unconfirmed")
            put(
                "results",
                JsonArray(
                    (0..30).map { index ->
                        buildJsonObject {
                            put("id", index)
                            put("url", "https://example.org/$index")
                            put("text", "evidence ".repeat(80))
                        }
                    }
                )
            )
        }
        var executions = 0
        val tool = object : AgentTool {
            override val definition = AgentToolDefinition("search", "Search fixture", buildJsonObject { put("type", "object") })
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                executions++
                return AgentToolResult(callId, ToolResultContent.Json(payload), false)
            }
        }
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolOutputBytes = 512 * 1024), evidenceBytesPerResult = 4096)
        val bound = budget.bind(tool)
        val first = bound.execute("first", JsonObject(emptyMap()))
        val second = bound.execute("second", JsonObject(emptyMap()))
        assertEquals(2, executions)
        assertFalse(first.isError)
        assertFalse(second.isError)
        val originals = (payload.getValue("results") as JsonArray).map { it.jsonObject }.associateBy { it.getValue("id") }
        for (result in listOf(first, second)) {
            assertEquals(ToolResultContent.Json(payload), result.retainedContent)
            val projection = ToolResultEnvelope.element(result.content).jsonObject
            assertTrue(projection.toString().toByteArray().size <= 4096)
            assertEquals(JsonPrimitive(true), projection["projection_only"])
            assertEquals(JsonPrimitive(false), projection["evidence_complete"])
            val value = projection.getValue("data").jsonObject
            assertEquals(payload["notice"], value["notice"])
            assertEquals(JsonPrimitive(true), value["indexedFallback"])
            val rows = (value.getValue("results") as JsonArray).map { it.jsonObject }
            assertTrue(rows.isNotEmpty())
            assertTrue(rows.size < originals.size)
            assertTrue(rows.any { it in originals.values })
            for (row in rows) {
                val original = originals.getValue(row.getValue("id"))
                row["url"]?.let { assertEquals(original["url"], it) }
                row["text"]?.let { assertEquals(original["text"], it) }
                row["text_excerpt"]?.jsonObject?.let { excerpt ->
                    assertEquals(JsonPrimitive(true), excerpt["truncated"])
                    assertTrue(original.getValue("text").jsonPrimitive.content.startsWith(excerpt.getValue("excerpt").jsonPrimitive.content))
                }
            }
            Json.parseToJsonElement(ToolResultEnvelope.encode("search", result))
        }
        Unit
    }

    @Test
    fun timeoutAfterDispatchRemainsUnknown() = runTest {
        var executions = 0
        val tool = object : AgentTool {
            override val definition = AgentToolDefinition("send", "Mutation fixture", buildJsonObject { put("type", "object") })
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                executions++
                delay(100)
                return AgentToolResult(callId, ToolResultContent.Text("done"), false)
            }
        }
        // Virtual time guarantees dispatch happens before the deadline, even on a busy CI runner.
        val bound = ToolExecutionBudget(AgentRunLimits(toolTimeoutMillis = 1)).bind(tool)
        val arguments = JsonObject(emptyMap())
        val result = bound.execute("write", arguments)
        assertEquals(1, executions)
        assertEquals("TIMEOUT_OUTCOME_UNKNOWN", result.errorCode)
        assertTrue(result.dispatched)
        assertTrue(ToolResultEnvelope.encode("send", result).contains("unknown"))

        val retry = bound.execute("write-retry", arguments)
        assertEquals("RECONCILIATION_REQUIRED", retry.errorCode)
        assertFalse(retry.dispatched)
        assertEquals(1, executions)
    }

    @Test
    fun schemaRejectsWrongTypesAndUndeclaredFields() {
        assertTrue(ToolArgumentValidator.errors(buildJsonObject { put("id", 5) }, schema).isNotEmpty())
        assertTrue(
            ToolArgumentValidator.errors(
                buildJsonObject {
                    put("id", "x")
                    put("extra", true)
                },
                schema
            ).isNotEmpty()
        )
        assertTrue(ToolArgumentValidator.errors(buildJsonObject { put("id", "x") }, schema).isEmpty())
    }
}
