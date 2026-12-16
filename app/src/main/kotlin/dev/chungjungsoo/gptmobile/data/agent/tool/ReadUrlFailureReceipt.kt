package dev.chungjungsoo.gptmobile.data.agent.tool

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Retry policy never establishes that a failed reader received a response body. */
internal fun readUrlFailureReceipt(
    callId: String,
    dispatched: Boolean,
    requestSent: Boolean?,
    code: String,
    status: Int? = null
): JsonObject = JsonObject(
    searchOperationReceipt(
        callId = callId,
        provider = "read_url",
        phase = if (dispatched) "RETRIEVAL" else "PRECHECK",
        requestSent = requestSent,
        bodyReceived = false,
        code = code,
        status = status,
        effect = dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect.READ_ONLY
    ) + ("retryable" to JsonPrimitive(searchFailureRetryable(code) || readUrlPrecheckRetryable(code)))
)

internal fun readUrlPrecheckRetryable(code: String?): Boolean = code in setOf("JAVA_HEAP_PRESSURE", "DNS_RECOVERY")
