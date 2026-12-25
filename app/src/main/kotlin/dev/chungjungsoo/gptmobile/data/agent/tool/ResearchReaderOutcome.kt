package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolOutcome
import dev.chungjungsoo.gptmobile.data.agent.ToolPayloadMetrics
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.research.SourceContentValidator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

internal fun AgentToolResult.researchRequiresReconciliation(): Boolean = executionReceipt?.get("requires_reconciliation") == JsonPrimitive(true)

internal fun AgentToolResult.researchBudgetSpent(): Boolean = combinedWorkBudgetExhausted ||
    toolCallBudgetExhausted ||
    outputBudgetExhausted ||
    errorCode in setOf("PAGE_EFFORT_EXHAUSTED", "RETRIEVAL_PAGE_BUDGET_EXHAUSTED")

/** Measure retained input, separately from the compact handoff sent to a model. */
internal fun AgentToolResult.researchBytes(): Int = ToolPayloadMetrics.measure("", retainedContent ?: content).resultBytes ?: Int.MAX_VALUE

internal enum class ResearchAccessDisposition { READABLE, CHALLENGE, AUTH_REQUIRED, PREVIEW, EMPTY }

internal fun classifyResearchAccess(text: String): ResearchAccessDisposition {
    val normalized = text.take(12000).lowercase()
    return when {
        text.isBlank() -> ResearchAccessDisposition.EMPTY
        looksLikeConsentOrScriptShell(text) -> ResearchAccessDisposition.CHALLENGE
        text.length < 2000 && listOf("sign in to access", "log in to access", "authentication required", "please sign in to continue").any(normalized::contains) -> ResearchAccessDisposition.AUTH_REQUIRED
        text.length < 12000 && listOf("preview of subscription content", "purchase this article", "access through your institution", "this is a preview", "abstract only").any(normalized::contains) -> ResearchAccessDisposition.PREVIEW
        else -> ResearchAccessDisposition.READABLE
    }
}

private val deniedSourceCodes = setOf("SOURCE_ACCESS_BLOCKED", "SOURCE_PAYMENT_REQUIRED", "ROBOTS_DENIED", "CAPTCHA", "CHALLENGE", "PERMISSION_DENIED", "AUTH_REQUIRED")
private val deniedSourceStatus = setOf("blocked", "permission_denied", "payment_required", "access_denied", "challenge", "auth_required", "preview", "preview_only")
private val excludedContent = setOf("failed", "error", "unavailable", "snippet", "search_snippet", "preview", "abstract", "abstract_only", "metadata", "metadata_only", "discovered", "waiting_capacity", "pending", "running", "rate_limited", "timeout", "offline")
private val targetDenial = Regex("""(?i)\bHTTP\s+(?:401|402|403)\b|access denied|denied access|forbidden|captcha|robots_denied|unsafe DNS|outside allowed domain""")

private val denialPage = Regex("""(?i)^\s*(?:HTTP\s+)?(?:401|402|403)(?:\s|$)|^\s*(?:access denied|forbidden|payment required)(?:[.!]|$)""")

private fun JsonObject.field(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty().trim().lowercase()

/** A target status can only veto acquisition. A reader's own credentials are scoped to that reader. */
internal fun JsonObject.researchTargetDenied(): Boolean = field("status") in deniedSourceStatus ||
    field("retrievalStatus") in deniedSourceStatus ||
    field("failureCode").uppercase() in deniedSourceCodes ||
    (field("status") in setOf("failed", "error") && listOf("error", "message", "content").any { targetDenial.containsMatchIn(field(it).take(2048)) }) ||
    listOf("httpStatus", "sourceHttpStatus", "statusCode").any { (get(it) as? JsonPrimitive)?.intOrNull in setOf(401, 402, 403) }

internal fun AgentToolResult.researchTargetDenied(): Boolean {
    if (errorCode in deniedSourceCodes || executionReceipt?.researchTargetDenied() == true) return true
    if (isError && targetDenial.containsMatchIn(content.researchText().take(2048))) return true
    val payload = when (val result = retainedContent ?: content) {
        is ToolResultContent.Json -> result.value
        is ToolResultContent.Text -> if (result.text.trimStart().firstOrNull() in setOf('{', '[')) runCatching { Json.parseToJsonElement(result.text) }.getOrNull() else null
        else -> null
    }
    val envelope = (if (payload is JsonArray) payload.singleOrNull() else payload) as? JsonObject ?: return false
    return envelope.researchTargetDenied() || ((envelope["results"] as? JsonArray)?.singleOrNull() as? JsonObject)?.researchTargetDenied() == true
}

/** A search preview, status message, or serialized error envelope never becomes a page by falling back to raw JSON. */
internal fun researchPageBody(content: ToolResultContent): String {
    val payload = when (content) {
        is ToolResultContent.ResourceLinks -> return ""
        is ToolResultContent.Json -> content.value
        is ToolResultContent.Text -> {
            val raw = content.text.trimStart()
            val objectArray = raw.startsWith("[") && raw.drop(1).trimStart().startsWith("{")
            if (!raw.startsWith("{") && !objectArray && !raw.startsWith("\"")) {
                return if (raw.trimEnd() in setOf("[]", "null")) "" else content.text
            }
            runCatching { Json.parseToJsonElement(raw) }.getOrNull() ?: return if (raw.startsWith("\"")) content.text else ""
        }
    }
    if (payload is JsonArray && payload.size != 1 && payload.any { it is JsonObject && "url" in it }) return ""
    return capturedBody(payload)
}

private fun capturedBody(payload: JsonElement, depth: Int = 0): String {
    if (depth > 8) return ""
    return when (payload) {
        is JsonPrimitive -> payload.takeIf { it.isString }?.content.orEmpty()
        is JsonArray -> payload.map { capturedBody(it, depth + 1) }.filter(String::isNotBlank).joinToString("\n")
        is JsonObject -> {
            if (payload.researchTargetDenied() ||
                payload["isError"] == JsonPrimitive(true) ||
                payload["success"] == JsonPrimitive(false) ||
                payload.field("failureCode").isNotBlank() ||
                listOf("status", "retrievalStatus", "retrievalQuality", "evidenceKind").any { payload.field(it) in excludedContent }
            ) {
                return ""
            }
            // A single-URL read must not concatenate an engine's list of unrelated hits.
            if ("results" in payload) {
                val one = (payload["results"] as? JsonArray)?.singleOrNull() ?: return ""
                return capturedBody(one, depth + 1)
            }
            listOf("structuredContent", "markdown", "raw_content", "content", "text", "data")
                .firstNotNullOfOrNull { key -> payload[key]?.let { capturedBody(it, depth + 1) }?.takeIf(String::isNotBlank) }.orEmpty()
        }
    }
}

/** A target site's access denial must not disable the provider for other sites. */
internal fun researchReaderOutcome(result: AgentToolResult?, text: String, minimumCharacters: Int = 1): ToolOutcome = when {
    result == null -> ToolOutcome.FAILED
    // An admitted final read may spend the last call and still return valid evidence.
    result.researchRequiresReconciliation() || result.isError && result.researchBudgetSpent() -> ToolOutcome.BUDGET_EXHAUSTED
    result.researchTargetDenied() -> ToolOutcome.BLOCKED
    result.isError && researchReaderAuthFailure(result) -> ToolOutcome.AUTH_FAILED
    result.isError && (result.errorCode == "RATE_LIMITED" || Regex("HTTP 429|rate.?limit|too many requests", RegexOption.IGNORE_CASE).containsMatchIn(result.content.researchText())) -> ToolOutcome.RATE_LIMITED
    result.errorCode in setOf("INVALID_RESPONSE", "MALFORMED_RESPONSE", "PARSE_ERROR") -> ToolOutcome.INVALID_RESPONSE
    result.isError -> ToolOutcome.FAILED
    else -> researchBodyOutcome(text, minimumCharacters)
}

internal fun researchBodyOutcome(text: String, minimumCharacters: Int = 1): ToolOutcome = when (classifyResearchAccess(text)) {
    ResearchAccessDisposition.EMPTY -> ToolOutcome.EMPTY
    ResearchAccessDisposition.AUTH_REQUIRED, ResearchAccessDisposition.CHALLENGE, ResearchAccessDisposition.PREVIEW -> ToolOutcome.BLOCKED
    ResearchAccessDisposition.READABLE -> when {
        text.length < 2000 && denialPage.containsMatchIn(text) -> ToolOutcome.BLOCKED
        text.length < minimumCharacters -> ToolOutcome.EMPTY
        !SourceContentValidator.validate(text.take(12000)).usable -> ToolOutcome.INVALID_RESPONSE
        else -> ToolOutcome.SUCCESS
    }
}

internal fun researchReaderAuthFailure(result: AgentToolResult): Boolean =
    result.errorCode in setOf("AUTH_REQUIRED", "AUTH_FAILED", "UNAUTHORIZED") ||
        Regex("HTTP 401|unauthorized|authentication required|invalid api key", RegexOption.IGNORE_CASE).containsMatchIn(result.content.researchText())

internal fun researchReaderBillingFailure(result: AgentToolResult?): Boolean = result?.let {
    it.isError &&
        !it.researchTargetDenied() &&
        (
            it.errorCode in setOf("BILLING_FAILED", "PAYMENT_REQUIRED", "INSUFFICIENT_CREDITS") ||
                Regex("payment required|insufficient (credits|balance)|billing quota", RegexOption.IGNORE_CASE).containsMatchIn(it.content.researchText())
            )
} == true
