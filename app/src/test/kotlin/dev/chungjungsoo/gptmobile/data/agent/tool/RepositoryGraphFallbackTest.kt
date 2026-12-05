package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.github.GatewayGraphHttpFailure
import dev.chungjungsoo.gptmobile.data.github.GatewayGraphUnavailableException
import java.io.IOException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RepositoryGraphFallbackTest {
    @Test fun wrappedTlsCancellationAndIncompleteCausesDoNotDispatchNativeFallback() = runTest {
        val cycle = IOException("incomplete cause")
        cycle.initCause(IOException("wrapped", cycle))
        val failures = listOf(
            IOException("wrapped", SSLException("TLS")),
            GatewayGraphUnavailableException("wrapped transport").apply { initCause(SSLException("TLS")) },
            IOException("wrapped", CancellationException("cancelled")),
            cycle
        )
        for (failure in failures) {
            var reads = 0
            val tool = RepositoryGraphTool("repository_graph", nativeStatus = { call ->
                reads++
                AgentToolResult(call, ToolResultContent.Text("native"), false)
            }) { throw failure }
            val result = tool.execute("status", JsonObject(mapOf("map_source" to JsonPrimitive("gateway"), "action" to JsonPrimitive("status"))))
            val body = (result.content as ToolResultContent.Json).value.jsonObject
            assertTrue(result.isError)
            assertEquals(0, reads)
            assertFalse(body.containsKey("native_fallback"))
            assertFalse(body.containsKey("native_read_alternatives"))
            assertEquals(JsonPrimitive(false), result.executionReceipt?.get("request_replay_allowed"))
        }
    }

    @Test fun graphInternalHttp500UsesClosedCodesAndRejectsUntrustedResponseValues() {
        val storage = GatewayGraphHttpFailure.fromResponse(500, null, JsonObject(mapOf("code" to JsonPrimitive("graph_internal_storage_error"))))
        val io = GatewayGraphHttpFailure.fromResponse(500, null, JsonObject(mapOf("code" to JsonPrimitive("graph_internal_io_error"))))
        val other = GatewayGraphHttpFailure.fromResponse(500, null, JsonObject(mapOf("code" to JsonPrimitive("graph_internal_error"))))
        val unknown = GatewayGraphHttpFailure.fromResponse(500, null, JsonObject(mapOf("code" to JsonPrimitive("unrecognized"))))
        val wrongStatus = GatewayGraphHttpFailure.fromResponse(503, null, JsonObject(mapOf("code" to JsonPrimitive("graph_internal_storage_error"))))
        assertEquals("GRAPH_INTERNAL_STORAGE", storage.code)
        assertEquals("GRAPH_INTERNAL_IO", io.code)
        assertEquals("GRAPH_INTERNAL_SERVER", other.code)
        assertEquals("GRAPH_HTTP_REJECTED", unknown.code)
        assertEquals("GRAPH_HTTP_REJECTED", wrongStatus.code)
    }

    @Test fun transportFailureRetainsGraphFailureAndOneIndependentNativeReceipt() = runTest {
        var nativeReads = 0
        val receipt = JsonObject(mapOf("read_requests" to JsonPrimitive(1)))
        val tool = RepositoryGraphTool("repository_graph__active", nativeStatus = { call ->
            nativeReads++
            AgentToolResult(call, ToolResultContent.Json(JsonObject(mapOf("commit_sha" to JsonPrimitive("a".repeat(40))))), false, executionReceipt = receipt)
        }) { throw IOException("gateway unreachable") }
        val result = tool.execute("status", JsonObject(mapOf("map_source" to JsonPrimitive("gateway"), "action" to JsonPrimitive("status"))))
        val root = (result.content as ToolResultContent.Json).value as JsonObject
        val fallback = root["native_fallback"] as JsonObject
        assertTrue(result.isError)
        assertEquals("REPOSITORY_GRAPH_UNAVAILABLE", result.errorCode)
        assertEquals(JsonPrimitive(false), root["graph_complete"])
        assertEquals(JsonPrimitive("github_context__active"), fallback["tool"])
        assertEquals(receipt, fallback["execution_receipt"])
        assertEquals(1, nativeReads)
    }

    @Test fun admissionAndTlsFailuresDoNotDispatchFallback() = runTest {
        for (failure in listOf(IllegalStateException("disabled"), IllegalArgumentException("invalid"), SSLException("TLS"))) {
            var nativeReads = 0
            val tool = RepositoryGraphTool("repository_graph", nativeStatus = { call ->
                nativeReads++
                AgentToolResult(call, ToolResultContent.Text("status"), false)
            }) { throw failure }
            assertTrue(tool.execute("status", JsonObject(mapOf("map_source" to JsonPrimitive("gateway"), "action" to JsonPrimitive("status")))).isError)
            assertEquals(0, nativeReads)
        }
    }

    @Test fun graphReadFailureOffersNativeReadsWithoutDispatchingOrInventingGraphCoverage() = runTest {
        var calls = 0
        val tool = RepositoryGraphTool("repository_graph__selected", nativeStatus = {
            calls++
            error("Only status may run the native probe")
        }) { throw IOException("unreachable") }
        val result = tool.execute("graph-query", JsonObject(mapOf("map_source" to JsonPrimitive("gateway"), "action" to JsonPrimitive("query"))))
        val root = (result.content as ToolResultContent.Json).value as JsonObject
        val alternatives = root["native_read_alternatives"] as kotlinx.serialization.json.JsonArray
        assertTrue(alternatives.toString().contains("github_pr__selected"))
        for (action in listOf("resolve", "branches", "commits", "checks")) assertTrue(alternatives.toString().contains(action))
        assertEquals(JsonPrimitive(false), root["graph_complete"])
        assertEquals(0, calls)
        val denied = RepositoryGraphTool("repository_graph", nativeStatus = { error("No fallback") }) { throw IllegalStateException("permission denied") }
        val rejected = (denied.execute("denied", JsonObject(mapOf("map_source" to JsonPrimitive("gateway"), "action" to JsonPrimitive("query")))).content as ToolResultContent.Json).value as JsonObject
        assertFalse(rejected.containsKey("native_read_alternatives"))
        assertFalse(rejected.containsKey("recovery_call"))
    }

    @Test fun indexingAndCancellationAreNeverReplayed() = runTest {
        var nativeReads = 0
        val queries = mutableListOf<JsonObject>()
        val cancelled = CancellationException("cancel")
        val tool = RepositoryGraphTool("repository_graph", nativeStatus = { call ->
            nativeReads++
            AgentToolResult(call, ToolResultContent.Text("status"), false)
        }) { arguments ->
            queries += arguments
            if (arguments["action"] == JsonPrimitive("status")) throw cancelled else throw IOException("interrupted")
        }
        val index = tool.execute("index", JsonObject(mapOf("map_source" to JsonPrimitive("gateway"), "action" to JsonPrimitive("index"))))
        assertTrue(index.isError)
        assertFalse(((index.content as ToolResultContent.Json).value as JsonObject).containsKey("native_fallback"))
        val propagated = runCatching { tool.execute("status", JsonObject(mapOf("map_source" to JsonPrimitive("gateway"), "action" to JsonPrimitive("status")))) }.exceptionOrNull()
        assertTrue(propagated is CancellationException)
        assertEquals(cancelled.message, propagated?.message)
        // Coroutine stack-trace recovery may copy the exception while retaining its original cause.
        assertTrue("The original cancellation must remain in its cause chain", generateSequence(propagated) { it.cause }.take(16).any { it === cancelled })
        assertEquals(listOf(JsonPrimitive("index"), JsonPrimitive("status")), queries.map { it["action"] })
        assertTrue(queries.all { it["map_source"] == JsonPrimitive("gateway") })
        assertEquals(0, nativeReads)
    }

    @Test fun typedReadinessOutageAllowsOneAuthorizedReadButNeverReplaysIndexing() = runTest {
        var nativeReads = 0
        val tool = RepositoryGraphTool("repository_graph__active", nativeStatus = { call ->
            nativeReads++
            AgentToolResult(call, ToolResultContent.Text("Selected repository status"), false)
        }) { throw dev.chungjungsoo.gptmobile.data.github.GatewayGraphUnavailableException("Graph is unavailable") }
        val status = tool.execute("status", JsonObject(mapOf("map_source" to JsonPrimitive("gateway"), "action" to JsonPrimitive("status"))))
        assertTrue(status.isError)
        assertEquals(1, nativeReads)
        assertTrue(((status.content as ToolResultContent.Json).value as JsonObject).containsKey("native_fallback"))
        tool.execute("index", JsonObject(mapOf("map_source" to JsonPrimitive("gateway"), "action" to JsonPrimitive("index"))))
        assertEquals(1, nativeReads)
    }

    @Test fun localGraphAdmissionRejectionDoesNotPretendDispatchOrGatewayOutage() = runTest {
        for (code in listOf("PERMISSION_DENIED", "PERMISSION_REVOKED", "GRAPH_CONFIGURATION_REQUIRED")) {
            var nativeReads = 0
            val tool = RepositoryGraphTool("repository_graph", nativeStatus = { call ->
                nativeReads++
                AgentToolResult(call, ToolResultContent.Text("native"), false)
            }) { throw dev.chungjungsoo.gptmobile.data.github.GatewayGraphAdmissionException(code, "Restore the selected configuration.") }
            val result = tool.execute("denied", JsonObject(mapOf("map_source" to JsonPrimitive("gateway"), "action" to JsonPrimitive("status"))))
            val body = (result.content as ToolResultContent.Json).value as JsonObject
            assertEquals(code, result.errorCode)
            assertFalse(result.dispatched)
            assertEquals(JsonPrimitive("PRECHECK_REJECTED"), body["state"])
            assertEquals(JsonPrimitive(false), body["automatic_retry"])
            assertFalse(body.containsKey("native_read_alternatives"))
            assertEquals(0, nativeReads)
        }
    }

    @Test fun successfulNativeFallbackKeepsPartialEvidenceWhileOriginalReadWaits() = runTest {
        val tool = RepositoryGraphTool("repository_graph", nativeStatus = { call -> AgentToolResult(call, ToolResultContent.Text("native"), false) }) { throw IOException("transport") }
        val result = tool.execute("status", JsonObject(mapOf("map_source" to JsonPrimitive("gateway"), "action" to JsonPrimitive("status"))))
        val body = (result.content as ToolResultContent.Json).value as JsonObject
        assertTrue(result.isError)
        assertEquals(JsonPrimitive("WAITING"), body["state"])
        assertEquals(JsonPrimitive(false), body["graph_complete"])
        assertTrue((body["next_action"] as JsonPrimitive).content.contains("same map source"))
        assertEquals(JsonPrimitive(true), result.executionReceipt?.get("retryable"))
        assertEquals(JsonPrimitive(true), body.getValue("native_fallback").jsonObject["success"])
    }
}
