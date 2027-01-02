package dev.chungjungsoo.gptmobile.data.agent.tool

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Classify an observed HTTP response without depending on exception message wording. */
internal fun readUrlObservedStatusCode(status: Int?): String? = when {
    status == null -> null
    status in setOf(401, 403) -> "SOURCE_ACCESS_BLOCKED"
    status == 402 -> "SOURCE_PAYMENT_REQUIRED"
    status in setOf(404, 405, 410) -> "SOURCE_UNAVAILABLE"
    status == 429 -> "RATE_LIMITED"
    status in 500..599 -> "SOURCE_SERVER_ERROR"
    else -> "SOURCE_HTTP_ERROR"
}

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
    ) + buildMap {
        put("retryable", JsonPrimitive(searchFailureRetryable(code) || readUrlPrecheckRetryable(code)))
        val terminalPage = when (code) {
            "SOURCE_UNAVAILABLE" -> status in setOf(404, 405, 410)
            "SOURCE_PAYMENT_REQUIRED" -> status == 402
            "SOURCE_ACCESS_BLOCKED" -> status in setOf(401, 403)
            else -> false
        }
        if (!dispatched && requestSent == false && code == "READ_DEADLINE") {
            put("request_replay_allowed", JsonPrimitive(false))
            put("retryable", JsonPrimitive(false))
            put("recovery_action", JsonPrimitive("USE_RETAINED_EVIDENCE"))
        }
        if (dispatched && terminalPage) {
            put("request_replay_allowed", JsonPrimitive(false))
            put("recovery_action", JsonPrimitive("USE_RETAINED_EVIDENCE_OR_ANOTHER_AUTHORIZED_SOURCE"))
        }
    }
)

/** Closed categories only. Never return parser text, credentials, a path or a document excerpt. */
internal enum class DocumentReadProblem(val guidance: String) {
    ACCESS("This document restricts access. Use a permitted copy or a different source."),
    PASSWORD("This document is password protected. Use an accessible copy."),
    NO_TEXT("I couldn't read text on these pages. Use a text version or a clearer scan."),
    UNRELATED("The document did not match the requested subject. Check another source."),
    PAGE_LIMIT("The requested document exceeds the page limit. Choose a smaller range."),
    PAGE_BUDGET("Time ran out before I could verify the pages. Keep the available excerpts."),
    UNSUPPORTED("This format is unsupported. Use another representation of the document."),
    INVALID_FILE("I couldn't read the document structure. Check for a complete copy."),
    EXTRACTION("I couldn't extract this range. Keep earlier excerpts and check another source.");

    companion object {
        fun classify(error: Throwable): DocumentReadProblem {
            for (cause in generateSequence(error) { it.cause }.take(8)) {
                when {
                    cause is DocumentReadException -> return cause.problem
                    cause is SecurityException -> return ACCESS
                    cause is java.util.zip.ZipException || cause is java.io.EOFException -> return INVALID_FILE
                    cause is UnsupportedOperationException -> return UNSUPPORTED
                    cause.javaClass.name == "com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException" -> return PASSWORD
                    cause.javaClass.name == "dev.chungjungsoo.gptmobile.util.DocumentTextExtractor\$PdfWithoutText" -> return NO_TEXT
                }
            }
            return EXTRACTION
        }
    }
}

internal class DocumentReadException(val problem: DocumentReadProblem) : Exception(problem.name)

/** A local conversion failed after a completed download. Its short cooldown is not another HTTP attempt. */
internal fun readUrlDocumentFailure(callId: String, cached: Boolean, receivedBytes: Boolean = false): JsonObject = JsonObject(
    readUrlFailureReceipt(callId, dispatched = !cached, requestSent = !cached, code = "READER_FAILED") + mapOf(
        "bodyReceived" to JsonPrimitive(!cached && receivedBytes),
        "reader_refusal" to JsonPrimitive(if (cached) "DOCUMENT_EXTRACTION_COOLDOWN" else "DOCUMENT_EXTRACTION_FAILED"),
        "request_replay_allowed" to JsonPrimitive(false),
        "retryable" to JsonPrimitive(false),
        "recovery_action" to JsonPrimitive("USE_RETAINED_EVIDENCE_OR_ANOTHER_AUTHORIZED_SOURCE")
    )
)

/** A real host circuit is a local admission decision. No HTTP status or new page charge. */
internal fun readUrlHostPause(callId: String): JsonObject = JsonObject(
    readUrlFailureReceipt(callId, dispatched = false, requestSent = false, code = "SOURCE_UNAVAILABLE") + mapOf(
        "source_availability_observation" to JsonPrimitive("HOST_CIRCUIT"),
        "request_replay_allowed" to JsonPrimitive(false),
        "retryable" to JsonPrimitive(false),
        "recovery_action" to JsonPrimitive("USE_RETAINED_EVIDENCE_OR_ANOTHER_AUTHORIZED_SOURCE")
    )
)

internal fun readUrlPrecheckRetryable(code: String?): Boolean = code in setOf("JAVA_HEAP_PRESSURE", "DNS_RECOVERY")

/** Let the native reader close its health lease and record a timeout before its caller cancels it. */
internal class ReadUrlDeadline(timeoutMillis: Long) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ReadUrlDeadline> {
        /** Bound speculative admission using a small fraction of the observed
         * latency. Explicit documents and Instant retain their own deadlines. */
        fun admits(remaining: Long, predicted: Long, explicit: Boolean): Boolean =
            remaining > 0 && (explicit || remaining >= (predicted / 10).coerceIn(40L, 250L))
    }

    private val endNanos = System.nanoTime() + timeoutMillis.coerceIn(0L, 300_000L).let { it - minOf(it / 10, 250L) } * 1_000_000L

    fun remainingMillis(): Long = ((endNanos - System.nanoTime()) / 1_000_000L).coerceAtLeast(0L)
}

/** Only a bound local precheck may leave the physical page slot unused. */
internal fun JsonObject.suppressedPage(expectedId: String, code: String?): Boolean {
    if (code == "READ_DEADLINE") return this == readUrlFailureReceipt(expectedId, false, false, code)
    if (code == "READER_FAILED") return this == readUrlDocumentFailure(expectedId, cached = true)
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
    if (observation == "HOST_CIRCUIT") return code == "SOURCE_UNAVAILABLE" && get("request_replay_allowed") == JsonPrimitive(false)
    return get("reader_refusal") == JsonPrimitive("TURN_DENIAL_CACHE") ||
        observation in setOf("NEGATIVE_CACHE", "TURN_SUPPRESSION", "TIMEOUT_COOLDOWN", "HOST_COOLDOWN")
}
