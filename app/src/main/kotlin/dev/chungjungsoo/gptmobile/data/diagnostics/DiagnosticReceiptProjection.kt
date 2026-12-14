package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

private val diagnosticReceiptIdentifiers = setOf("invocation_id", "run_id", "event_id", "incident_id", "call_id", "checkpoint_call_id", "physical_attempt_id", "physicalAttemptId", "operation_id", "tool", "tool_name", "model_tool_name", "action")
private val diagnosticReceiptBooleans = setOf(
    "dispatched", "checkpoint_dispatched", "checkpoint_shared_result", "retryable", "requires_reconciliation", "replay_safe", "live_read_requested", "live_read_performed",
    "parent_result_successful", "execution_authority", "budget_authority", "http_request_body_completed", "http_response_headers_observed", "http_connection_reused"
)
private val diagnosticReceiptNumbers = setOf(
    "http_status", "elapsed_ms", "read_requests", "read_response_observations", "read_http_failures", "local_request_rejections", "unobserved_read_requests", "cached_read_observations",
    "recovered_read_requests", "mutation_requests", "accepted_mutations", "rejected_mutations", "unknown_mutations", "physical_attempts", "retries_used", "retries_remaining",
    "calls_used", "calls_limit", "retry_count", "deadline_ms", "retry_not_before_ms", "started_at", "completed_at", "page", "per_page", "http_request_body_bytes", "version", "request_limit", "requests_reserved", "deadline_at_ms"
)
private val diagnosticReceiptTokens = setOf(
    "phase", "execution_state", "execution_kind", "remote_dispatch", "error_code", "reason_code", "read_source", "live_read_status", "transport", "handler", "domain", "coverage",
    "task_completion", "dispatch", "dispatch_scope", "acceptance", "effect", "recovery", "recovery_reason", "completion", "delivery", "local_operation_completion", "original_code", "owner", "outcome",
    "http_last_observed_phase", "http_tls_version", "http_protocol", "endpoint_class", "diagnostic_projection", "omissionReason"
)
private val diagnosticReceiptObjects = setOf("observed_outcome", "operation_outcome", "retry_allowance", "resource_context", "tool_trace", "metadata_requests")
private val diagnosticReceiptHash = Regex("[a-fA-F0-9]{40}(?:[a-fA-F0-9]{24})?")
private val diagnosticReceiptId = Regex("[A-Za-z0-9][A-Za-z0-9_.:-]{0,127}")
private val diagnosticReceiptToken = Regex("[A-Z][A-Z0-9_.:-]{0,95}")
private val diagnosticReceiptSchema = Regex("(?:gptmobile|github|gateway|tool|policy|task)\\.[a-z0-9_.-]{1,80}\\.v[0-9]{1,2}")
private val diagnosticMetadataCredential = Regex("(?i)(?:sk-|hf_|ghp_|ghs_|github_pat_)[A-Za-z0-9_-]{8,}|(?:^|[_.:-])(?:authorization|password|api_?key|access_?token|refresh_?token|client_?secret)[_.:-]")
private val diagnosticMetadataAddress = Regex("(?i)(?<![0-9])(?:10\\.(?:\\d{1,3}\\.){2}\\d{1,3}|127\\.(?:\\d{1,3}\\.){2}\\d{1,3}|192\\.168\\.\\d{1,3}\\.\\d{1,3}|172\\.(?:1[6-9]|2\\d|3[01])\\.\\d{1,3}\\.\\d{1,3}|169\\.254\\.\\d{1,3}\\.\\d{1,3}|100\\.(?:6[4-9]|[7-9]\\d|1[01]\\d|12[0-7])\\.\\d{1,3}\\.\\d{1,3})(?![0-9])|(?<![0-9a-f])(?:f[cd][0-9a-f]{2}|fe[89ab][0-9a-f]):|(?<![0-9a-f])::1(?![0-9a-f])")

/** Bounded rejection only: this path must not borrow an unavailable ordinary redaction producer. */
internal fun safeDiagnosticMetadataLabel(value: String, maximumCharacters: Int = 128): Boolean =
    value.length in 1..maximumCharacters && !diagnosticMetadataCredential.containsMatchIn(value) && !diagnosticMetadataAddress.containsMatchIn(value)

/** Diagnostic metadata only. The canonical encrypted execution receipt remains unchanged. */
internal fun diagnosticReceiptProjection(receipt: JsonObject): JsonObject {
    if (receipt.isUnavailableDiagnosticReceipt()) return unavailableDiagnosticReceipt("", receipt.diagnosticText("omissionReason"), (receipt["sourceLength"] as? JsonPrimitive)?.longOrNull)
    var remaining = 56
    var omitted = (receipt["omittedFieldCount"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.coerceIn(0, 1_000_000)?.toInt() ?: 0
    val priority = listOf("schema", "invocation_id", "run_id", "event_id", "incident_id", "call_id", "dispatched", "checkpoint_dispatched", "checkpoint_shared_result", "error_code", "execution_state", "execution_kind", "remote_dispatch", "observed_outcome", "operation_outcome", "phase", "http_status", "retryable", "requires_reconciliation", "read_source", "live_read_performed", "read_requests", "read_response_observations", "read_http_failures", "mutation_requests", "retry_allowance", "resource_context", "api_observations")
    fun project(value: JsonObject, depth: Int): JsonObject = buildJsonObject {
        // Fixed ordering retains outcome and identity before optional transport detail.
        val metadataKeys = setOf("diagnostic_projection", "omittedFieldCount")
        val keys = priority.filter(value::containsKey) + value.keys.asSequence().filterNot { it in priority || it in metadataKeys }.take(96).toList()
        omitted += (value.size - keys.size - metadataKeys.count(value::containsKey)).coerceAtLeast(0)
        for (key in keys) {
            val child = value.getValue(key)
            if (remaining <= 0 || depth > 3) {
                omitted++
                continue
            }
            val primitive = child as? JsonPrimitive
            val safe: JsonElement? = when {
                key == "schema" -> primitive?.contentOrNull?.takeIf { diagnosticReceiptSchema.matches(it) && safeDiagnosticMetadataLabel(it) }?.let(::JsonPrimitive)
                key in diagnosticReceiptIdentifiers -> primitive?.contentOrNull?.takeIf { diagnosticReceiptId.matches(it) && safeDiagnosticMetadataLabel(it) }?.let(::JsonPrimitive)
                key in diagnosticReceiptBooleans -> primitive?.takeUnless { it.isString }?.booleanOrNull?.let(::JsonPrimitive)
                key in diagnosticReceiptNumbers -> primitive?.takeUnless { it.isString || it.content.length > 20 }?.longOrNull?.let(::JsonPrimitive)
                key in setOf("http_tls_version", "http_protocol") -> primitive?.contentOrNull?.takeIf { it.length <= 24 && it in diagnosticTransportProtocolLabels }?.let(::JsonPrimitive)
                key in diagnosticReceiptTokens -> primitive?.contentOrNull?.takeIf { diagnosticReceiptToken.matches(it) && safeDiagnosticMetadataLabel(it) }?.let(::JsonPrimitive)
                key.endsWith("_sha256") || key in setOf("commit_sha", "operation_hash", "attempt_hash", "original_attempt_hash") -> primitive?.contentOrNull?.takeIf(diagnosticReceiptHash::matches)?.let(::JsonPrimitive)
                key in diagnosticReceiptObjects && child is JsonObject -> {
                    remaining--
                    project(child, depth + 1)
                }
                key == "api_observations" && child is JsonArray -> {
                    remaining--
                    omitted += (child.size - 2).coerceAtLeast(0)
                    JsonArray(child.take(2).filterIsInstance<JsonObject>().map { project(it, depth + 1) })
                }
                else -> null
            }
            if (safe == null) {
                omitted++
            } else {
                remaining--
                put(key, safe)
            }
        }
    }
    val metadata = project(receipt, 0)
    return JsonObject(metadata + mapOf("diagnostic_projection" to JsonPrimitive("METADATA_ONLY"), "omittedFieldCount" to JsonPrimitive(omitted)))
}

internal val diagnosticTransportProtocolLabels = setOf("TLSv1", "TLSv1.1", "TLSv1.2", "TLSv1.3", "SSLv3", "http/1.0", "http/1.1", "h2", "h2_prior_knowledge", "quic", "h3")

/** Rejected JSON is represented by a whole typed object, never a raw or partly redacted prefix. */
internal fun unavailableDiagnosticReceipt(source: String, reason: String? = null, originalLength: Long? = source.length.toLong()): JsonObject = buildJsonObject {
    put("schema", "gptmobile.diagnostic-receipt.v1")
    put("diagnostic_projection", "UNAVAILABLE")
    put("omissionReason", reason?.takeIf { it in DiagnosticProcessingBudget.Reason.entries.map { item -> item.name } } ?: diagnosticJsonRejection(source).name)
    put("sourceLength", originalLength)
    put("outcome", "UNKNOWN")
}

internal fun JsonElement?.isUnavailableDiagnosticReceipt(): Boolean = (this as? JsonObject)?.get("diagnostic_projection") == JsonPrimitive("UNAVAILABLE")

internal fun diagnosticMessageWithoutReceipt(message: String, fields: JsonObject): String {
    if (fields["executionReceipt"] !is JsonObject) return message
    val marker = Regex("(?:^| · )executionReceipt=").find(message) ?: return message
    return message.substring(0, marker.range.first) + " · executionReceipt=[typed metadata]"
}

/** A suffix named result is private unless this exact metadata field is an actual Boolean. */
internal fun safeDiagnosticPayloadMetadata(key: String, value: JsonElement): Boolean =
    key in setOf("checkpoint_shared_result", "shared_result") && (value as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull != null
