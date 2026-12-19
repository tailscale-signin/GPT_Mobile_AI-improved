package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.SourceToolPolicyIdentity
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceSharedSearchPolicyTest {
    @Test fun filterPolicyAndNativeCapabilitiesPartitionSharedIdentity() {
        val modes = setOf("OFF", "MODERATE", "STRICT")
        val off = SourceToolPolicyIdentity.build(null, "web_search", "OFF", modes)
        val strict = SourceToolPolicyIdentity.build(null, "web_search", "STRICT", modes)
        assertNotEquals(off, strict)
        assertNotEquals(strict, SourceToolPolicyIdentity.build(null, "web_search", "STRICT", setOf("MODERATE")))
        assertEquals(strict, SourceToolPolicyIdentity.build(null, "web_search", "STRICT", modes.reversed().toSet()))
        assertEquals("builtin:read_url", SourceToolPolicyIdentity.build(null, "read_url", null, null))
    }

    @Test fun tighteningPolicyOnTheSameTurnCannotReuseWeakerSearchResults() = runBlocking {
        val broker = SharedToolCallBroker()
        var requests = 0
        val arguments = buildJsonObject { put("query", "the same query") }
        suspend fun execute(mode: String, callId: String) = broker.executeShared(
            "same-chat-and-message",
            SourceToolPolicyIdentity.build("selected", "web_search", mode, setOf("OFF", "MODERATE", "STRICT")),
            callId,
            arguments
        ) {
            requests++
            AgentToolResult(
                callId,
                ToolResultContent.Text("results for $mode"),
                false,
                executionReceipt = buildJsonObject {
                    put("safeSearchRequested", mode)
                    put("safeSearchStatus", "applied_to_provider_request")
                }
            )
        }
        val off = execute("OFF", "first")
        val strict = execute("STRICT", "second")
        val sharedStrict = execute("STRICT", "third")
        assertEquals(2, requests)
        assertFalse(off.sharedResult)
        assertFalse(strict.sharedResult)
        assertTrue(sharedStrict.sharedResult)
        assertEquals(JsonPrimitive("STRICT"), strict.executionReceipt?.get("safeSearchRequested"))
        assertEquals(strict.content, sharedStrict.content)
        assertEquals(JsonPrimitive("STRICT"), sharedStrict.executionReceipt?.get("safeSearchRequested"))
    }

    @Test fun unsupportedFilterFailuresAreNotReusedAsFilteredResults() = runBlocking {
        val broker = SharedToolCallBroker()
        val identity = SourceToolPolicyIdentity.build("selected", "web_search", "STRICT", null)
        var attempts = 0
        repeat(2) { index ->
            val result = broker.executeShared("turn", identity, "failure-$index", buildJsonObject { put("query", "query") }) {
                attempts++
                AgentToolResult("failure-$index", ToolResultContent.Text("Strict filtering is unsupported"), true, errorCode = "SAFE_SEARCH_UNSUPPORTED", dispatched = false)
            }
            assertTrue(result.isError)
            assertFalse(result.sharedResult)
            assertFalse(result.dispatched)
        }
        assertEquals(2, attempts)
    }
}
