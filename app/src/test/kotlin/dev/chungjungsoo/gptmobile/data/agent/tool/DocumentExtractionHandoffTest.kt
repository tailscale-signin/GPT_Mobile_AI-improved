package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import java.net.URI
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentExtractionHandoffTest {
    @Test fun earlyEofBeforeAnyBodyByteDoesNotClaimAReceivedDocument() {
        val result = documentExtractionHandoff("empty-body", URI("https://example.test/file.pdf"), emptyList(), emptyList(), 1, 100, 0, null, bodyReceived = false)
        val receipt = requireNotNull(result.executionReceipt)
        assertEquals(JsonPrimitive(true), receipt["requestSent"])
        assertEquals(JsonPrimitive(false), receipt["bodyReceived"])
        assertEquals(JsonPrimitive("FAILED"), receipt["state"])
        val payload = (result.content as ToolResultContent.Json).value.jsonObject
        assertEquals(JsonPrimitive("unread"), payload["coverage"])
        assertFalse(payload.getValue("message").toString().contains("exceeds"))
    }

    @Test fun oversizedDocumentRetainsExactContinuationAndObservedReadPhase() {
        val result = documentExtractionHandoff("document-call", URI("https://example.test/private-document.pdf"), listOf("example.test"), emptyList(), 4, 2, 900, "a".repeat(64), bodyReceived = true)
        assertTrue(result.isError)
        assertTrue(result.dispatched)
        assertEquals("DOCUMENT_EXTRACTION_REQUIRED", result.errorCode)
        assertFalse(result.outputBudgetExhausted)
        val payload = (result.content as ToolResultContent.Json).value.jsonObject
        assertEquals(JsonPrimitive("unread"), payload["coverage"])
        assertEquals(JsonPrimitive("read_url"), payload["nextTool"])
        val arguments = payload.getValue("arguments").jsonObject
        assertEquals(JsonPrimitive("https://example.test/private-document.pdf"), arguments["url"])
        assertEquals(JsonPrimitive(true), arguments["extractDocument"])
        assertEquals(JsonPrimitive(4), arguments["documentPageStart"])
        assertEquals(JsonPrimitive(2), arguments["documentPageLimit"])
        assertEquals(JsonPrimitive(900), arguments["documentTextOffset"])
        assertEquals(JsonPrimitive("a".repeat(64)), arguments["expectedDocumentSha256"])
        assertEquals(JsonArray(listOf(JsonPrimitive("example.test"))), arguments["includeDomains"])
        val receipt = requireNotNull(result.executionReceipt)
        assertEquals(JsonPrimitive("gptmobile.search-operation.v1"), receipt["schema"])
        assertEquals(JsonPrimitive("document-call"), receipt["callId"])
        assertEquals(JsonPrimitive("read_url"), receipt["provider"])
        assertEquals(JsonPrimitive("RETRIEVAL"), receipt["phase"])
        assertEquals(JsonPrimitive("FAILED"), receipt["state"])
        assertEquals(JsonPrimitive(true), receipt["requestSent"])
        assertEquals(JsonPrimitive(true), receipt["bodyReceived"])
        assertEquals(JsonPrimitive(false), receipt["retryable"])
        assertFalse(receipt.containsKey("httpStatus"))
        assertFalse(receipt.toString().contains("private-document"))
        assertFalse(receipt.toString().contains("example.test"))
    }

    @Test fun firstDocumentWindowDoesNotInventAnOffsetOrDigest() {
        val result = documentExtractionHandoff("first", URI("https://example.test/file.pdf"), emptyList(), listOf("blocked.test"), 1, 100, 0, null, bodyReceived = true)
        val arguments = (result.content as ToolResultContent.Json).value.jsonObject.getValue("arguments").jsonObject
        assertFalse(arguments.containsKey("documentTextOffset"))
        assertFalse(arguments.containsKey("expectedDocumentSha256"))
        assertEquals(JsonArray(listOf(JsonPrimitive("blocked.test"))), arguments["excludeDomains"])
        assertEquals(JsonPrimitive("DOCUMENT_EXTRACTION_REQUIRED"), result.executionReceipt?.get("errorCode"))
    }
}
