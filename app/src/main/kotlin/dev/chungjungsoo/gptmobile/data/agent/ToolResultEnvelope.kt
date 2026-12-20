package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Model-facing control metadata is never inferred from the provider's prose. */
internal object ToolResultEnvelope {
    val unknownOutcomeCodes = setOf("TIMEOUT_OUTCOME_UNKNOWN", "DISPATCH_OUTCOME_UNKNOWN", "TOOL_OUTCOME_UNKNOWN", "TOOL_RESULT_ID_MISMATCH", "RECONCILIATION_REQUIRED", "GATEWAY_OUTCOME_UNKNOWN", "GATEWAY_TOOL_OUTCOME_UNKNOWN", "REMOTE_OUTCOME_UNKNOWN")

    fun isAuthorizationRejection(code: String?): Boolean = code?.startsWith("PERSONAL_DATA_") == true || code in setOf("AUTH_REQUIRED", "AUTH_FAILED", "UNAUTHORIZED", "FORBIDDEN", "PERMISSION_DENIED", "PERMISSION_REVOKED", "AUTHENTICATION_FAILED", "ACCESS_FORBIDDEN", "GITHUB_ENDPOINT_PERMISSION_REQUIRED", "GITHUB_SSO_REQUIRED", "GITHUB_FORBIDDEN_UNKNOWN")

    fun isPrecheckRejection(code: String?): Boolean = isAuthorizationRejection(code) || code in setOf("INVALID_ARGUMENTS", "SAFE_SEARCH_UNSUPPORTED", "UNSUPPORTED_TOOL_CONTRACT", "UNSUPPORTED_TOOL_SCHEMA", "UNSUPPORTED_OPERATION", "UNKNOWN_TOOL", "DUPLICATE_ACTION", "NOT_DISPATCHED", "TASK_EXCLUSION_BLOCKED")

    fun executionState(result: AgentToolResult): String = when {
        ToolFailureMetadata.waitingForUserChoice(result) -> "WAITING_FOR_USER"
        result.errorCode in unknownOutcomeCodes && !ToolReconciliationEvidence.isProvenReadTransportFailure(result) -> "UNKNOWN_OUTCOME"
        currentGraphIndexUnknown(result) -> "UNKNOWN_OUTCOME"
        searchReceiptState(result) != null -> requireNotNull(searchReceiptState(result))
        result.isError && !result.dispatched -> "PRECHECK_REJECTED"
        result.isError -> "FAILED"
        else -> "COMPLETED"
    }

    /** An unresolved earlier index does not change a status read or unsent guard's current outcome. */
    private fun currentGraphIndexUnknown(result: AgentToolResult): Boolean {
        val receipt = result.executionReceipt ?: return false
        return result.isError &&
            result.dispatched &&
            receipt["schema"] == JsonPrimitive("gptmobile.repository-graph.v1") &&
            receipt["call_id"] == JsonPrimitive(result.callId) &&
            receipt["action"] == JsonPrimitive("index") &&
            receipt["phase"] == JsonPrimitive("UNKNOWN_OUTCOME") &&
            receipt["current_index_outcome_unknown"] == JsonPrimitive(true) &&
            receipt["index_outcome_unknown"] == JsonPrimitive(true) &&
            receipt["requires_reconciliation"] == JsonPrimitive(true)
    }

    /** Only our structured search adapter supplies this receipt; arbitrary payload prose is ignored. */
    private fun searchReceiptState(result: AgentToolResult): String? {
        val receipt = result.executionReceipt ?: return null
        if (receipt["schema"] != JsonPrimitive("gptmobile.search-operation.v1") || receipt["callId"] != JsonPrimitive(result.callId)) return null
        return when {
            !result.isError && receipt["state"] == JsonPrimitive("COMPLETED") -> "COMPLETED"
            result.isError && receipt["state"] == JsonPrimitive("PRECHECK_REJECTED") && receipt["requestSent"] == JsonPrimitive(false) -> "PRECHECK_REJECTED"
            result.isError && receipt["state"] == JsonPrimitive("UNKNOWN_OUTCOME") && receipt["requestSent"] == JsonNull && receipt["bodyReceived"] == JsonPrimitive(false) -> "UNKNOWN_OUTCOME"
            else -> null
        }
    }

    private fun category(code: String): String = when {
        code in unknownOutcomeCodes -> "OUTCOME_UNKNOWN"
        code in setOf("INVALID_ARGUMENTS", "TOOL_BATCH_OVERSIZE", "UNSUPPORTED_TOOL_CONTRACT", "UNSUPPORTED_TOOL_SCHEMA", "TOOL_EXCHANGE_INVALID", "STALE_INVENTORY") -> "CONTRACT"
        code in setOf("DISPATCH_POLICY_CHANGED", "POLICY_STALE") -> "AUTHORIZATION"
        code.startsWith("PERSONAL_DATA_") || code in setOf("PERMISSION_DENIED", "PERMISSION_REVOKED", "AUTH_REQUIRED", "AUTH_FAILED", "UNAUTHORIZED", "FORBIDDEN", "AUTHENTICATION_FAILED", "ACCESS_FORBIDDEN") -> "AUTHORIZATION"
        code in setOf("BUDGET_EXHAUSTED", "COMBINED_BUDGET_EXHAUSTED", "RESULT_BYTE_PREFLIGHT") -> "BUDGET"
        code in setOf("PARSING_ERROR", "SERIALIZATION_ERROR") -> "PARSING"
        code in setOf("DNS_RESOLUTION_FAILED", "NETWORK_TIMEOUT", "NETWORK_DISCONNECTED", "CONNECTION_ABORTED", "TRANSPORT_EOF", "TLS_FAILURE", "DNS_FAILED", "DNS_RECOVERY", "CONNECTION_FAILED", "STREAM_INTERRUPTED", "TIMEOUT") -> "TRANSPORT"
        code in setOf("READ_DEADLINE", "READ_FAILED", "PROVIDER_UNAVAILABLE", "SERVICE_UNAVAILABLE", "UNAVAILABLE", "SEARCH_PROVIDERS_UNAVAILABLE", "RATE_LIMITED") -> "AVAILABILITY"
        else -> "TOOL_FAILURE"
    }

    fun error(callId: String, code: String, message: String, dispatched: Boolean = false): AgentToolResult =
        AgentToolResult(callId, ToolResultContent.Text(message), true, errorCode = code, dispatched = dispatched)

    fun encode(tool: String, result: AgentToolResult): String = document(tool, result).toString()

    /** Structured callers can protect exact data leaves before wire serialization. */
    fun document(tool: String, result: AgentToolResult): JsonObject = ModelCredentialProjection.document(
        buildJsonObject {
            put("schema", "gptmobile.tool-result.v1")
            put("tool", tool)
            put("callId", result.callId)
            put(
                "status",
                if (ToolFailureMetadata.waitingForUserChoice(result, tool)) {
                    "waiting_for_user"
                } else if (result.isError) {
                    "error"
                } else {
                    "success"
                }
            )
            put(
                "execution",
                buildJsonObject {
                    put("dispatched", result.dispatched)
                    put("state", if (ToolFailureMetadata.waitingForUserChoice(result, tool)) "WAITING_FOR_USER" else executionState(result))
                    put("retryable", ToolFailureMetadata.retryable(ToolFailureMetadata.normalize(result)))
                    // Exact GitHub continuation recipes and the content-free audit chain
                    // stay on the original receipt. Repeating their diagnostic hashes
                    // inside a model reply must not consume its source-result allowance.
                    result.executionReceipt?.let { put("receipt", JsonObject(it - "retained_remote_continuations" - "tool_contract_chain" - ToolRepeatAdmissionEvidence.REPORT_FIELD_NAMES - ToolInventoryPaginationEvidence.REPORT_FIELD_NAMES - GitHubSearchValidationEvidence.REPORT_FIELD_NAMES)) }
                    put(
                        "outcome",
                        when {
                            ToolFailureMetadata.waitingForUserChoice(result, tool) -> "waiting_for_user"
                            ToolFailureMetadata.localOperationCompleted(result, tool) -> "completed_locally"
                            executionState(result) == "UNKNOWN_OUTCOME" -> "unknown"
                            !result.dispatched -> "not_executed"
                            result.isError -> "failed"
                            else -> "completed"
                        }
                    )
                }
            )
            if (result.isError) {
                put(
                    "error",
                    buildJsonObject {
                        val code = requireNotNull(ToolFailureMetadata.normalize(result).errorCode)
                        put(
                            "code",
                            code
                        )
                        put("category", category(code))
                        val uncertain = ToolReconciliationEvidence.requiresRetainedReconciliation(result)
                        put("reconciliationRequired", uncertain)
                        put("retryableWithoutChanges", false)
                        if (code == "TOOL_FAILURE" && result.dispatched && ToolFailureMetadata.authorityCode(result) == null) {
                            val receipt = result.executionReceipt.orEmpty()
                            if (receipt.keys.none { it in setOf("recovery_action", "recoveryAction", "repair_action", "next_action") }) {
                                val outcome = ObservedExecutionOutcome.fromJson(receipt[ObservedExecutionOutcome.FIELD] as? JsonObject)
                                val hint = when {
                                    uncertain -> "Reconcile the original receipt before continuing. Do not repeat the operation."
                                    outcome.supported && outcome.effect == ToolOperationEffect.READ_ONLY -> "Keep useful evidence. Use a different authorized read if available, otherwise report the missing evidence."
                                    else -> "Keep successful results. Inspect the original operation before any repeat and report what remains unverified."
                                }
                                put("recoveryHint", hint)
                            }
                        }
                    }
                )
            }
            put("compacted", result.retainedContent != null)
            put("evidenceAllowanceReached", result.outputBudgetExhausted)
            put("data", element(result.content))
            if (result.assistMetadata.isNotEmpty()) put("assist", JsonArray(result.assistMetadata))
        }
    )

    fun element(content: ToolResultContent): JsonElement = when (content) {
        is ToolResultContent.Json -> content.value
        is ToolResultContent.Text -> runCatching { Json.parseToJsonElement(content.text) }.getOrElse { JsonPrimitive(content.text) }
        is ToolResultContent.ResourceLinks -> JsonArray(
            content.links.map { link ->
                buildJsonObject {
                    put("url", link.uri)
                    link.name?.let { put("name", it) }
                }
            }
        )
    }

    /** Prefer useful fields and structural source outlines; never slice serialized JSON. */
    fun compact(content: ToolResultContent, maxBytes: Int): ToolResultContent {
        // Reuse the parsed result and measure without rendering a body-sized JSON string.
        val data = element(content)
        if (ReplayJsonBytes.countUpTo(data, maxBytes) <= maxBytes) return content
        if (content is ToolResultContent.Text && data !is JsonObject && data !is JsonArray) {
            val marker = if (maxBytes >= 128) "\n[Compacted evidence; full result retained.]" else ""
            return ToolResultContent.Text(truncateUtf8(content.text, (maxBytes - marker.length).coerceAtLeast(0)) + marker)
        }
        return ToolResultProjection.compact(data, maxBytes)
    }

    /** Keep periodic public-progress guidance outside source records and inside the byte allowance. */
    fun withProgressCheckpoint(content: ToolResultContent, checkpoint: String, maxBytes: Int): ToolResultContent {
        if (checkpoint.isBlank()) return content
        fun appendIfFits(value: ToolResultContent): ToolResultContent? {
            if (value is ToolResultContent.Text) {
                // UTF-16 length is a lower bound for the UTF-8 representation.
                // Refuse a large concatenation before allocating or scanning it.
                if (value.text.length.toLong() + checkpoint.length > maxBytes) return null
                val bytes = ReplayUtf8.joinedByteCount(value.text, checkpoint)
                return if (bytes <= maxBytes) ToolResultContent.Text(value.text + checkpoint) else null
            }
            val data = element(value)
            val key = "progress_checkpoint"
            val guidance = JsonPrimitive(checkpoint.trim())
            val guidanceBytes = ReplayJsonBytes.countUpTo(guidance, maxBytes)
            val baseBytes: Long
            val hasOtherFields: Boolean
            if (data is JsonObject) {
                baseBytes = ReplayJsonBytes.countWithoutRootFieldUpTo(data, key, maxBytes)
                hasOtherFields = data.size > if (key in data) 1 else 0
            } else {
                // The {"data":...} wrapper contributes nine ASCII bytes.
                baseBytes = ReplayJsonBytes.countUpTo(data, maxBytes) + 9
                hasOtherFields = true
            }
            // Quoted ASCII key, colon and (when needed) a comma.
            val candidateBytes = baseBytes + key.length + 3 + guidanceBytes + if (hasOtherFields) 1 else 0
            if (candidateBytes > maxBytes) return null
            val combined = JsonObject(
                (if (data is JsonObject) data else mapOf("data" to data)) + (key to guidance)
            )
            // Wrapping a non-object can add a nesting level; keep the depth guard.
            return if (ReplayJsonBytes.countUpTo(combined, maxBytes) <= maxBytes) ToolResultContent.Json(combined) else null
        }
        appendIfFits(content)?.let { return it }
        val overhead = ReplayUtf8.byteCount(checkpoint) + 64
        val remaining = maxBytes.toLong() - overhead
        if (remaining < 128) return content
        return appendIfFits(compact(content, remaining.toInt())) ?: content
    }
}
