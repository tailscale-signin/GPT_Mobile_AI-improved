package dev.chungjungsoo.gptmobile.data.agent.tool

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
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

/** Let the native reader close its health lease and record a timeout before its caller cancels it. */
internal class ReadUrlDeadline(timeoutMillis: Long) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ReadUrlDeadline>

    private val endNanos = System.nanoTime() + timeoutMillis.coerceIn(0L, 300_000L).let { it - minOf(it / 10, 250L) } * 1_000_000L

    fun remainingMillis(): Long = ((endNanos - System.nanoTime()) / 1_000_000L).coerceAtLeast(0L)
}

/** Only a bound local precheck may leave the physical page slot unused. */
internal fun JsonObject.suppressedPage(expectedId: String, code: String?): Boolean {
    if (code !in setOf("SOURCE_ACCESS_BLOCKED", "SOURCE_PAYMENT_REQUIRED", "SOURCE_UNAVAILABLE", "RATE_LIMITED", "SOURCE_SERVER_ERROR")) return false
    if (get("schema") != JsonPrimitive("gptmobile.search-operation.v1") ||
        get("callId") != JsonPrimitive(expectedId) ||
        get("provider") != JsonPrimitive("read_url") ||
        get("state") != JsonPrimitive("PRECHECK_REJECTED") ||
        get("requestSent") != JsonPrimitive(false) ||
        get("errorCode") != JsonPrimitive(code)
    ) {
        return false
    }
    val observation = (get("source_availability_observation") as? JsonPrimitive)?.content
    return get("reader_refusal") == JsonPrimitive("TURN_DENIAL_CACHE") ||
        observation in setOf("NEGATIVE_CACHE", "TURN_SUPPRESSION", "TIMEOUT_COOLDOWN", "HOST_COOLDOWN")
}
