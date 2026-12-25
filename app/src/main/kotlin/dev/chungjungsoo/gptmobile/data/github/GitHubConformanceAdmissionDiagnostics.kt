package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Bounded local incident detail. Never retain selected arguments or connection aliases here. */
internal object GitHubConformanceAdmissionDiagnostics {
    private val reasons = setOf(
        "FIXTURE_CLEANUP", "FIXTURE_CLEANUP_PREREQUISITE", "EXPIRED_PAGE_RECOVERY", "EXPIRING_PENDING_PAGE",
        "ACQUIRED_SCHEMA_READ", "ACQUIRED_SCHEMA_PREPARATION", "WORKFLOW_JOB_PREREQUISITE", "ISSUED_PENDING_PAGE", "FIRST_CATALOG_PAGE",
        "READY_READ_BEFORE_REDISCOVERY", "PENDING_ACTION_SCHEMA", "BOUNDED_SCHEMA_ACQUISITION",
        "BOUNDED_CATALOG_TRAVERSAL", "READY_ACTION", "SCHEMA_ACQUISITION", "CATALOG_TRAVERSAL"
    )

    private val booleans = setOf("remaining_tool_calls_known", "plan_current", "all_remaining_lanes_blocked", "acquisition_allowed", "readiness_is_execution_proof")
    private val counts = setOf("remaining_tool_calls", "cleanup_reserve", "verification_reserve", "admitted_candidate_count", "blocked_candidate_count", "pending_ready_count", "pending_expired_count", "observed_authorized_reads", "observed_discovery_calls")
    private val hashes = setOf("receipt_set_digest", "selected_call_sha256")

    fun retained(value: JsonObject?): JsonObject? {
        if (value?.get("schema") != JsonPrimitive("github.conformance-admission-diagnostic.v1")) return null
        if (value.keys.any { it !in booleans + counts + hashes + setOf("schema", "next_page_expiry_ms", "receipt_set_digest_scheme", "selection_reason") }) return null
        for ((key, item) in value) {
            if (key in booleans && item !in setOf(JsonPrimitive(true), JsonPrimitive(false))) return null
            if (key in counts && number(value, key) == null) return null
            if (key in hashes && ((item as? JsonPrimitive)?.takeIf { it.isString }?.content?.matches(Regex("[a-f0-9]{64}")) != true)) return null
        }
        if ("remaining_tool_calls" in value && value["remaining_tool_calls_known"] != JsonPrimitive(true)) return null
        if (("selection_reason" in value || "selected_call_sha256" in value) && value["plan_current"] != JsonPrimitive(true)) return null
        if ("selection_reason" in value && (value["selection_reason"] as? JsonPrimitive)?.content !in reasons) return null
        if ("receipt_set_digest_scheme" in value && value["receipt_set_digest_scheme"] != JsonPrimitive(GitHubReceiptLedger.DIGEST_SCHEME)) return null
        if ("next_page_expiry_ms" in value && (value["next_page_expiry_ms"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.let { it in 1..9_999_999_999_999L } != true) return null
        if (value["readiness_is_execution_proof"] == JsonPrimitive(true)) return null
        return value
    }

    fun project(snapshot: JsonObject?): JsonObject? {
        if (snapshot?.get("schema") != JsonPrimitive("github.conformance-admission.v1") || snapshot["readiness_is_execution_proof"] == JsonPrimitive(true)) return null
        return buildJsonObject {
            put("schema", "github.conformance-admission-diagnostic.v1")
            for (key in booleans) {
                snapshot[key]?.takeIf { it in setOf(JsonPrimitive(true), JsonPrimitive(false)) }?.let { put(key, it) }
            }
            for (key in listOf("cleanup_reserve", "verification_reserve", "admitted_candidate_count", "blocked_candidate_count", "pending_ready_count", "pending_expired_count", "observed_authorized_reads", "observed_discovery_calls")) {
                number(snapshot, key)?.let { put(key, it) }
            }
            if (snapshot["remaining_tool_calls_known"] == JsonPrimitive(true)) number(snapshot, "remaining_tool_calls")?.let { put("remaining_tool_calls", it) }
            (snapshot["next_page_expiry_ms"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it in 1..9_999_999_999_999L }?.let { put("next_page_expiry_ms", it) }
            (snapshot["receipt_set_digest"] as? JsonPrimitive)?.takeIf { it.isString && it.content.matches(Regex("[a-f0-9]{64}")) }?.let { put("receipt_set_digest", it) }
            snapshot["receipt_set_digest_scheme"]?.takeIf { it == JsonPrimitive(GitHubReceiptLedger.DIGEST_SCHEME) }?.let { put("receipt_set_digest_scheme", it) }
            if (snapshot["plan_current"] == JsonPrimitive(true)) {
                (snapshot["selection_reason"] as? JsonPrimitive)?.takeIf { it.isString && it.content in reasons }?.let { put("selection_reason", it) }
                (snapshot["selected_next_call"] as? JsonObject)?.let { call ->
                    put("selected_call_sha256", GitHubReceiptLedger.fingerprint(call))
                }
            }
        }
    }

    private fun number(source: JsonObject, key: String): Long? =
        (source[key] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it in 0..16_000_000L }
}
