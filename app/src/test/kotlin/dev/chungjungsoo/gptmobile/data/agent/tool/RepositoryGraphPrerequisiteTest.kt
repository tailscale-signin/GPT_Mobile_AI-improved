package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RepositoryGraphPrerequisiteTest {
    @Test fun missingOrMalformedDiffBaseIsRejectedBeforeRouteSelectionOrQuery() = runTest {
        var sourceSelections = 0
        var queries = 0
        val tool = RepositoryGraphTool("repository_graph__selected", defaultSource = {
            sourceSelections++
            "gateway"
        }) {
            queries++
            buildJsonObject { put("status", "UNEXPECTED_QUERY") }
        }
        val cases = listOf(
            buildJsonObject { put("action", "diff") },
            buildJsonObject {
                put("action", "diff")
                put("options", buildJsonObject {})
            }
        ) + listOf(JsonNull, JsonPrimitive(12), JsonArray(emptyList()), JsonPrimitive("main"), JsonPrimitive("a".repeat(39)), JsonPrimitive("A".repeat(40)), JsonPrimitive("a".repeat(40) + "\n")).map { base ->
            buildJsonObject {
                put("action", "diff")
                put("options", buildJsonObject { put("base_sha", base) })
            }
        }
        for ((index, arguments) in cases.withIndex()) {
            val result = tool.execute("invalid-base-$index", arguments)
            assertTrue(arguments.toString(), result.isError)
            assertEquals("INVALID_ARGUMENTS", result.errorCode)
            assertFalse(result.dispatched)
            assertEquals("invalid-base-$index", result.callId)
            assertTrue((result.content as ToolResultContent.Text).text.contains("options"))
        }
        assertEquals(0, sourceSelections)
        assertEquals(0, queries)
    }

    @Test fun exactBaseAndSelectedGatewayReachTheQueryUnchanged() = runTest {
        val base = "b".repeat(40)
        val observed = mutableListOf<JsonObject>()
        val tool = RepositoryGraphTool("repository_graph__selected", defaultSource = { error("Explicit source must remain selected") }) { request ->
            observed += request
            buildJsonObject { put("base_sha", base) }
        }
        val result = tool.execute(
            "valid-diff",
            buildJsonObject {
                put("action", "diff")
                put("map_source", "gateway")
                put("options", buildJsonObject { put("base_sha", base) })
            }
        )
        assertFalse(result.toString(), result.isError)
        assertEquals(1, observed.size)
        assertEquals(JsonPrimitive(base), observed.single()["base_sha"])
        assertEquals(JsonPrimitive("gateway"), observed.single()["map_source"])
        assertEquals(JsonPrimitive("diff"), observed.single()["action"])
        assertFalse(observed.single().containsKey("commit_sha"))
    }

    @Test fun reachabilityRequiresSelectedPythonPathsAndAGateway() = runTest {
        val observed = mutableListOf<JsonObject>()
        val tool = RepositoryGraphTool("repository_graph", defaultSource = { "gateway" }) { arguments ->
            observed += arguments
            buildJsonObject { put("commit_sha", "a".repeat(40)) }
        }
        fun arguments(route: String) = buildJsonObject {
            put("action", "unreachable")
            put("map_source", route)
            put("options", buildJsonObject { put("paths", JsonArray(listOf(JsonPrimitive("src/app.py")))) })
        }
        assertTrue(tool.execute("missing", buildJsonObject { put("action", "unreachable") }).isError)
        assertEquals("GRAPH_ACTION_REQUIRES_GATEWAY", tool.execute("phone", arguments("phone")).errorCode)
        assertTrue(observed.isEmpty())
        assertFalse(tool.execute("gateway", arguments("gateway")).isError)
        assertEquals(JsonArray(listOf(JsonPrimitive("src/app.py"))), observed.single()["paths"])
    }

    @Test fun statusStillNeedsNoComparisonBaseAndRepairGuidanceRequiresObservedIdentity() = runTest {
        var queries = 0
        val tool = RepositoryGraphTool("repository_graph") {
            queries++
            buildJsonObject { put("status", "NOT_INDEXED") }
        }
        assertFalse(tool.execute("status", buildJsonObject { put("action", "status") }).isError)
        assertEquals(1, queries)
        val arguments = buildJsonObject { put("action", "diff") }
        val guidance = ToolArgumentValidator.repairMessage(tool.definition.name, ToolArgumentValidator.errors(arguments, tool.definition.inputSchema), tool.definition.inputSchema, arguments)
        assertTrue(guidance.contains("options.base_sha"))
        assertTrue(guidance.contains("exact observed"))
        assertTrue(guidance.contains("Do not guess a base"))
    }
}
