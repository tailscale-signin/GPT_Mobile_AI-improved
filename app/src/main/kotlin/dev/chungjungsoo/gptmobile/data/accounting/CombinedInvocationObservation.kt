package dev.chungjungsoo.gptmobile.data.accounting

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Logical and physical elapsed values keep separate origins; wall time is correlation only. */
internal data class CombinedInvocationTiming(
    val logicalDurationMillis: Long,
    val logicalFirstTextMillis: Long?,
    val preparationMillis: Long?,
    val physicalDurationMillis: Long?,
    val physicalFirstTextMillis: Long?,
    val exclusionReason: String?
)

internal fun combinedInvocationTiming(
    logicalStartedNanos: Long?,
    physicalStartedNanos: Long?,
    finishedNanos: Long,
    logicalDurationMillis: Long,
    logicalFirstTextMillis: Long?,
    singleAttempt: Boolean
): CombinedInvocationTiming {
    fun elapsed(start: Long?, end: Long): Long? = start?.let {
        runCatching { Math.subtractExact(end, it) }.getOrNull()?.takeIf { nanos -> nanos >= 0 }?.div(1_000_000)
    }
    val duration = elapsed(physicalStartedNanos, finishedNanos)
    val preparation = physicalStartedNanos?.let { elapsed(logicalStartedNanos, it) }
    val invalidLogical = logicalDurationMillis < 0 || logicalFirstTextMillis?.let { it < 0 || it > logicalDurationMillis } == true
    val first = logicalFirstTextMillis?.takeIf { singleAttempt && !invalidLogical }?.let { value ->
        preparation?.let { offset -> (value - offset).takeIf { it >= 0 && duration != null && it <= duration } }
    }
    val exclusion = when {
        invalidLogical -> "LOGICAL_TIMING_ORDER_INVALID"
        duration == null || preparation == null -> "MONOTONIC_ORIGIN_UNAVAILABLE"
        !singleAttempt -> "FIRST_TEXT_PHYSICAL_ATTEMPT_UNATTRIBUTED"
        logicalFirstTextMillis != null && first == null -> "FIRST_TEXT_OUTSIDE_PHYSICAL_INTERVAL"
        else -> null
    }
    return CombinedInvocationTiming(logicalDurationMillis, logicalFirstTextMillis, preparation, duration, first, exclusion)
}

/** A retry aggregate is retained once as logical evidence, never relabelled as each attempt's usage. */
internal fun combinedInvocationUsageEvidence(
    logical: ModelInvocation,
    physical: ModelInvocation,
    attemptId: String,
    attemptCount: Int,
    measuredPhysicalUsage: Boolean,
    timing: CombinedInvocationTiming,
    reservation: ModelInvocation = physical
): String = buildJsonObject {
    val originalEvidence = logical.usageEvidenceJson
    val candidate = originalEvidence?.takeIf { it.length <= 1_048_576 }?.let { raw ->
        runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
    }
    val retained = candidate?.takeIf { (it["invocation_id"] as? JsonPrimitive)?.contentOrNull == logical.id }
    if (attemptCount == 1) {
        retained?.forEach { (name, value) -> put(name, value) }
    } else if (physical.id == logical.id && retained != null) {
        put("logical_usage_evidence", retained)
        // Error consumers join the logical invocation; retain its causal record at that owner only.
        retained["failure"]?.let { put("failure", it) }
        retained["github_source_delivery"]?.let { put("github_source_delivery", it) }
    }
    put("schema_version", 2)
    put("invocation_id", physical.id)
    put("logical_invocation_id", logical.id)
    put("parent_run_id", logical.parentRunId)
    put("root_budget_id", logical.turnKey)
    put("physical_attempt_id", attemptId)
    put("physical_attempt_count", attemptCount)
    put(
        "logical_usage_retention",
        when {
            retained != null -> "RETAINED"
            originalEvidence == null -> "UNAVAILABLE"
            originalEvidence.length > 1_048_576 -> "OMITTED_SIZE_BOUND"
            candidate == null -> "INVALID_JSON"
            else -> "INVOCATION_ID_MISMATCH"
        }
    )
    put("physical_input_reservation", reservation.inputTokens)
    put("physical_output_reservation", reservation.outputTokens)
    put("cost_reserved_at_admission_micros", reservation.costMicros?.let(::JsonPrimitive) ?: JsonNull)
    put("usage_scope", if (attemptCount == 1) "SINGLE_PHYSICAL_ATTEMPT" else "UNSEPARATED_PHYSICAL_RESERVATION")
    put("final_usage_complete", measuredPhysicalUsage)
    val provenNoCharge = physical.status == "NOT_DISPATCHED" && physical.costMicros == 0L
    put("cost_confirmed", provenNoCharge)
    put(
        "cost_basis",
        if (provenNoCharge) {
            "not_dispatched"
        } else if (physical.costMicros != null) {
            "token_price_estimate"
        } else {
            "unknown"
        }
    )
    put("provider_reported_cost_confirmed", attemptCount == 1 && retained?.get("provider_reported_cost_confirmed") == JsonPrimitive(true))
    put(
        "cost_state",
        when {
            provenNoCharge -> "NOT_DISPATCHED"
            measuredPhysicalUsage && physical.costMicros != null -> "TOKEN_PRICE_ESTIMATE"
            physical.costMicros != null -> "RESERVED_UNRESOLVED"
            else -> "UNKNOWN_PRICE"
        }
    )
    put("cost_measured_micros", physical.costMicros?.takeIf { provenNoCharge }?.let(::JsonPrimitive) ?: JsonNull)
    put("cost_estimated_micros", physical.costMicros?.takeIf { measuredPhysicalUsage && !provenNoCharge }?.let(::JsonPrimitive) ?: JsonNull)
    put("cost_reserved_unresolved_micros", physical.costMicros?.takeUnless { measuredPhysicalUsage }?.let(::JsonPrimitive) ?: JsonNull)
    if (attemptCount > 1) {
        for ((name, source) in listOf("input" to physical.inputTokenSource, "output" to physical.outputTokenSource)) {
            put(
                name,
                buildJsonObject {
                    put("source", source)
                    put("selected", JsonNull)
                    put("final_confirmed", false)
                    put("logical_source", if (name == "input") logical.inputTokenSource else logical.outputTokenSource)
                }
            )
        }
    }
    put(
        "timing",
        buildJsonObject {
            put("schema_version", 2)
            put("clock_domain", "PROCESS_MONOTONIC")
            put("row_scope", "PHYSICAL_RESERVATION_TO_LOGICAL_COMPLETION")
            put("physical_reserved_at_millis", physical.startedAt)
            put("logical_started_at_millis", logical.startedAt)
            put("logical_duration_millis", timing.logicalDurationMillis)
            put("logical_first_text_millis", timing.logicalFirstTextMillis?.let(::JsonPrimitive) ?: JsonNull)
            put("logical_to_reservation_millis", timing.preparationMillis?.let(::JsonPrimitive) ?: JsonNull)
            put("physical_reservation_to_logical_completion_millis", timing.physicalDurationMillis?.let(::JsonPrimitive) ?: JsonNull)
            put("physical_reservation_to_first_text_millis", timing.physicalFirstTextMillis?.let(::JsonPrimitive) ?: JsonNull)
            put("physical_transport_completion_millis", JsonNull)
            put("timing_exclusion_reason", timing.exclusionReason?.let(::JsonPrimitive) ?: JsonNull)
            put("aggregation", "Concurrent or retry intervals are not additive task wall time")
        }
    )
}.toString()
