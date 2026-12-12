package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import java.net.URI
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Retain the bounded continuation and observed read phase without claiming document content was read. */
internal fun documentExtractionHandoff(callId: String, url: URI, includeDomains: List<String>, excludeDomains: List<String>, pageStart: Int, pageLimit: Int, textOffset: Int, expectedSha256: String?, bodyReceived: Boolean) = AgentToolResult(
    callId,
    ToolResultContent.Json(
        buildJsonObject {
            put("outcome", "DOCUMENT_EXTRACTION_REQUIRED")
            put("coverage", "unread")
            put("message", "The inline reader did not retain the complete document. Resume with the bounded extraction arguments below; no full-text evidence has been verified.")
            put("nextTool", "read_url")
            put(
                "arguments",
                buildJsonObject {
                    put("url", url.toString())
                    put("extractDocument", true)
                    put("documentPageStart", pageStart)
                    put("documentPageLimit", pageLimit)
                    if (textOffset > 0) put("documentTextOffset", textOffset)
                    expectedSha256?.let { put("expectedDocumentSha256", it) }
                    put("includeDomains", JsonArray(includeDomains.map(::JsonPrimitive)))
                    put("excludeDomains", JsonArray(excludeDomains.map(::JsonPrimitive)))
                }
            )
        }
    ),
    isError = true,
    errorCode = "DOCUMENT_EXTRACTION_REQUIRED",
    executionReceipt = searchOperationReceipt(callId, "read_url", "RETRIEVAL", true, bodyReceived, "DOCUMENT_EXTRACTION_REQUIRED")
)
