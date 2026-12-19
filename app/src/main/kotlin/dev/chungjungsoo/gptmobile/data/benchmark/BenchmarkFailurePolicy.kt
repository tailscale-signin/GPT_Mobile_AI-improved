package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.network.FreeAiRateLimitException
import dev.chungjungsoo.gptmobile.data.network.FreeProviderException
import dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision
import dev.chungjungsoo.gptmobile.data.security.DiagnosticRedactor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Typed pre-dispatch denial; its message must never enter fixture answer grading. */
internal class BenchmarkPolicyBlockedException(message: String) : IllegalStateException(message)

/** Keep adapter outcomes typed through stream collection instead of reparsing UI prose. */
internal class BenchmarkProviderFailureException(
    message: String,
    val errorCode: String? = null,
    val providerLimit: ProviderLimitDecision? = null,
    val failureDetails: JsonObject? = null,
    val responseSchemaDigest: String? = null
) : IllegalStateException(message)

internal class BenchmarkUnsupportedConfigurationException(message: String) : IllegalStateException(message)

private val unsupportedReasoning = setOf("REASONING_OFF_UNSUPPORTED", "REASONING_ON_UNSUPPORTED")
private val modelLoadBlockers = setOf("SELECTED_MODEL_NOT_LOADED", "SELECTED_MODEL_LOADING", "SELECTED_MODEL_NOT_AVAILABLE")
private val reasoningChecks = setOf("REASONING_CAPABILITY_UNVERIFIED", "REASONING_CAPABILITY_UNAVAILABLE", "REASONING_CAPABILITY_TIMEOUT")
private val retiredFixtureFailures = setOf(
    BENCHMARK_TOOL_CALL_LIMIT, BENCHMARK_TOOL_NO_PROGRESS, "MODEL_TOOL_SELECTION", "MODEL_TOOL_SCHEMA_INVALID",
    "MODEL_TOOL_ARGUMENT_VALUE_MISMATCH", "MODEL_TOOL_ORDER_INVALID", "MODEL_TOOL_RECEIPT_MISMATCH",
    "MODEL_TOOL_AUTHORIZATION_BLOCKED", "MODEL_TOOL_STRICT_CONTRACT", "MODEL_OUTPUT_FORMAT"
)

internal fun BenchmarkFailure.retryCondition(): String = when {
    code == BENCHMARK_OUTPUT_BUDGET_EXHAUSTED -> "Qualify a sufficient visible-answer budget, then start a new run; the original attempt remains recorded"
    code in setOf("ADMISSION_DEADLINE_EXCEEDED", "ADMISSION_CAPACITY") -> "Let the active inference finish, or stop it, then retry this benchmark"
    code == "BENCHMARK_RESPONSE_SCHEMA_REJECTED" || code == "FIXTURE_INVALID" -> "Run the current benchmark suite after its fixture configuration is corrected"
    code in modelLoadBlockers -> "After the selected model is available and loaded"
    code == "CLIENT_TOOL_RESULTS_REQUIRED" -> "Resume the exact saved gateway job with verified pending results; never rerun completed tools"
    code in unsupportedReasoning || code in reasoningChecks -> "After changing the reasoning mode or checking model support"
    code in setOf("HTTP_400", "HTTP_ERROR_400", "INVALID_REQUEST", "PROVIDER_PAYLOAD_ERROR", "UNSUPPORTED_OUTPUT_CONTRACT") -> "After correcting the request configuration"
    nextEligibleAt != null -> "After the provider cooldown"
    retryable -> "Start a new run when the connection or service recovers"
    else -> "Review the recorded failure before starting a new run"
}

/** An availability failure stops one profile; a completed wrong answer never does. */
internal fun benchmarkFailure(error: Throwable, stage: String = "request"): BenchmarkFailure {
    val message = DiagnosticRedactor.redact(error.message ?: error.javaClass.simpleName).take(500)
    val causes = generateSequence(error) { it.cause }.toList()
    val providerFailure = causes.filterIsInstance<BenchmarkProviderFailureException>().firstOrNull()
    val freeFailure = causes.filterIsInstance<FreeProviderException>().firstOrNull()
    val limit = providerFailure?.providerLimit ?: freeFailure?.providerLimit
    val rateLimit = causes.filterIsInstance<FreeAiRateLimitException>().firstOrNull()
    val providerCode = (providerFailure?.errorCode ?: freeFailure?.category?.name ?: rateLimit?.let { dev.chungjungsoo.gptmobile.data.network.freeFailureCategory(it).name })?.uppercase()
    val details = benchmarkProviderFailureDetails(providerFailure?.failureDetails, providerFailure?.responseSchemaDigest)
    val schemaRejected = providerFailure?.responseSchemaDigest != null &&
        details?.get("provider_schema_rejection") == JsonPrimitive(true) &&
        details["http_status"] == JsonPrimitive(400) &&
        details["payload_contract"] in setOf(JsonPrimitive("CHAT_COMPLETIONS"), JsonPrimitive("OPENAI_RESPONSES"))
    val auditFailure = causes.filterIsInstance<dev.chungjungsoo.gptmobile.data.audit.AppAuditModelQualificationException>().firstOrNull()
    val effectiveStage = if (auditFailure != null) {
        if (auditFailure.beforeDispatch) "admission" else "qualification"
    } else if (providerCode in unsupportedReasoning || providerCode in modelLoadBlockers || providerCode in reasoningChecks || causes.any { it is BenchmarkPolicyBlockedException || it is BenchmarkUnsupportedConfigurationException }) {
        "admission"
    } else {
        causes.filterIsInstance<dev.chungjungsoo.gptmobile.data.localruntime.QnnRuntimeFailure>().firstOrNull()?.stage?.name?.lowercase() ?: stage
    }
    val text = causes.joinToString(" ") { "${it.javaClass.simpleName} ${it.message.orEmpty()}" }.lowercase()
    val code = when {
        auditFailure != null -> auditFailure.code
        schemaRejected -> "BENCHMARK_RESPONSE_SCHEMA_REJECTED"
        error is BenchmarkDeadlineExceededException -> "${error.stage.uppercase()}_DEADLINE_EXCEEDED"
        causes.any { it is dev.chungjungsoo.gptmobile.data.localruntime.AdmissionExpiredException } -> "ADMISSION_DEADLINE_EXCEEDED"
        causes.any { it is dev.chungjungsoo.gptmobile.data.localruntime.AdmissionCapacityException } -> "ADMISSION_CAPACITY"
        causes.any { it is BenchmarkPolicyBlockedException } || providerCode == "POLICY_BLOCKED" -> "POLICY_BLOCKED"
        causes.any { it is BenchmarkUnsupportedConfigurationException } -> "UNSUPPORTED_OUTPUT_CONTRACT"
        error is TimeoutCancellationException -> "${effectiveStage.uppercase()}_DEADLINE_EXCEEDED"
        error is CancellationException -> "CHILD_OPERATION_ABORTED"
        providerCode == "QUEUE_JOB_PENDING" -> "REMOTE_JOB_PENDING"
        providerCode == "LOCAL_COOLDOWN_ACTIVE" -> "COOLDOWN_ACTIVE"
        providerCode == "LOCAL_ALLOWANCE_EXHAUSTED" -> "LOCAL_ALLOWANCE_BLOCKED"
        providerCode == "PROVIDER_RATE_LIMITED" -> "QUOTA_BLOCKED"
        providerCode in setOf("400", "HTTP_400", "HTTP_ERROR_400") -> "HTTP_400"
        providerCode in setOf("CACHED_UNUSABLE_RESPONSE", "STREAM_DEGRADED", "HOSTED_GENERATION_FAILED", "PROVIDER_PAYLOAD_ERROR", "REASONING_BUDGET_EXHAUSTED", "NO_VISIBLE_ANSWER") -> requireNotNull(providerCode)
        providerFailure?.errorCode?.matches(Regex("[A-Z][A-Z0-9_]{0,79}")) == true -> requireNotNull(providerFailure.errorCode)
        "memory_admission" in text -> "RESOURCE_ADMISSION"
        "quarantin" in text -> "NATIVE_QUARANTINED"
        "binding" in text && ("expired" in text || "unavailable" in text) -> "SERVICE_BINDING_EXPIRED"
        "profile_unavailable" in text -> "PROFILE_UNAVAILABLE"
        "battery" in text || "thermal" in text -> "ENVIRONMENT_BLOCKED"
        "cooldown" in text || "next eligible" in text -> "COOLDOWN_ACTIVE"
        "429" in text || "quota" in text || "rate limit" in text || "free allowance" in text -> "QUOTA_BLOCKED"
        "unknownhost" in text || "unable to resolve host" in text -> "DNS_FAILURE"
        "401" in text || "403" in text || "invalid api key" in text -> "AUTHENTICATION_FAILED"
        "404" in text -> "ENDPOINT_UNAVAILABLE"
        "output_protocol_invalid" in text -> "OUTPUT_PROTOCOL_INVALID"
        "no_visible_answer" in text || "no answer" in text || "reasoning-only" in text -> "NO_VISIBLE_ANSWER"
        "input" in text && ("too large" in text || "limit" in text || "transport" in text) -> "UNSUPPORTED_INPUT_BAND"
        "context" in text && ("token" in text || "window" in text) -> "UNSUPPORTED_INPUT_BAND"
        "unsupported" in text || "disabled" in text || "chat-only" in text -> "UNSUPPORTED_CAPABILITY"
        "timeout" in text || "deadline" in text -> "${effectiveStage.uppercase()}_DEADLINE_EXCEEDED"
        "fixture_invalid" in text -> "FIXTURE_INVALID"
        "native" in text || "load" in text || "qnn" in text -> "NATIVE_EXECUTION_FAILED"
        else -> "EXECUTION_FAILED"
    }
    val next = limit?.retryAt ?: causes.filterIsInstance<FreeAiRateLimitException>().firstOrNull()?.retryAt ?: retryTimestampFromLegacyMessage(message)
    val admissionFailure = causes.filterIsInstance<dev.chungjungsoo.gptmobile.data.localruntime.AdmissionExpiredException>().firstOrNull()
    val detail = if (admissionFailure != null) {
        val limit = admissionFailure.request.queueTimeoutMillis?.div(1000)?.let { " after ${it}s" }.orEmpty()
        "Benchmark resources remained busy$limit. This operation did not dispatch a provider request. Let the active inference finish, or stop it, then retry the benchmark."
    } else {
        message
    }
    val owner = when {
        code in setOf("ADMISSION_DEADLINE_EXCEEDED", "ADMISSION_CAPACITY") -> "scheduler"
        schemaRejected || code == "FIXTURE_INVALID" -> "benchmark"
        else -> "profile"
    }
    return BenchmarkFailure(code, effectiveStage, detail, owner = owner, retryable = !schemaRejected && !code.startsWith("AUDIT_MODEL_") && !code.startsWith("UNSUPPORTED_") && code !in unsupportedReasoning && code !in modelLoadBlockers && code !in reasoningChecks && code !in setOf("FIXTURE_INVALID", "POLICY_BLOCKED", "CACHED_UNUSABLE_RESPONSE", "HOSTED_GENERATION_FAILED", "HTTP_400", "INVALID_REQUEST", "PROVIDER_PAYLOAD_ERROR", "BENCHMARK_ENDPOINT_REDACTED", "CLIENT_TOOL_RESULTS_REQUIRED", "PROFILE_CONFIGURATION_INVALID"), nextEligibleAt = next, providerFailureDetails = details)
}

/** Preserve closed rejection facts across the exception boundary without exporting provider prose. */
private fun benchmarkProviderFailureDetails(details: JsonObject?, schemaDigest: String?): JsonObject? {
    val allowed = setOf("http_status", "payload_contract", "provider_schema_rejection", "provider_request_rejected", "provider_rejection_category", "provider_parameter", "requires_reconciliation", "remote_acceptance", "attempt_dispatch_state", "dispatched", "retryable", "recovery_action")
    val fields = details.orEmpty().filter { (key, value) -> key in allowed && value is JsonPrimitive && value.content.length <= 128 }.toMutableMap()
    schemaDigest?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }?.let { fields["benchmark_response_schema_digest"] = JsonPrimitive(it) }
    return fields.takeIf { it.isNotEmpty() }?.let(::JsonObject)
}

/** A closed HTTP rejection is distinct from a completed model generation. */
internal fun BenchmarkSample.confirmedSchemaRequestRejection(): Boolean {
    val details = failure?.providerFailureDetails ?: return false
    return failure?.code == "BENCHMARK_RESPONSE_SCHEMA_REJECTED" &&
        details["provider_schema_rejection"] == JsonPrimitive(true) &&
        details["provider_request_rejected"] == JsonPrimitive(true) &&
        details["http_status"] == JsonPrimitive(400) &&
        providerHttpStatus == 400 &&
        details["requires_reconciliation"] != JsonPrimitive(true) &&
        details["remote_acceptance"] !in setOf(JsonPrimitive("YES"), JsonPrimitive("UNKNOWN")) &&
        details["attempt_dispatch_state"] != JsonPrimitive("NOT_DISPATCHED") &&
        requestDispatched == true &&
        requestAdmitted == false &&
        cleanupReceipt == "not_required" &&
        runtimeCleanup == null &&
        runtimeExecutions.isEmpty() &&
        gatewayJobIdHash == null &&
        outputCharacters == 0 &&
        chunks == 0 &&
        toolCalls == 0 &&
        rounds.isEmpty()
}

/** The recorded stop owner takes precedence over an implementation-specific coroutine exception. */
internal fun benchmarkTerminationFailure(error: Throwable, stage: String, origin: BenchmarkStopOrigin?, eventId: String): BenchmarkFailure = when (origin) {
    BenchmarkStopOrigin.USER_STOP -> BenchmarkFailure("USER_STOP", stage, "Stopped by user.", owner = "user", scope = "batch", failureScope = BenchmarkFailureScope.USER, recoveryAction = BenchmarkRecoveryAction.HONOR_USER_STOP)
    BenchmarkStopOrigin.USER_SKIP -> BenchmarkFailure("USER_SKIP", stage, "Skipped by user.", owner = "user", failureScope = BenchmarkFailureScope.USER, recoveryAction = BenchmarkRecoveryAction.HONOR_USER_STOP)
    BenchmarkStopOrigin.SERVICE_INTERRUPTION, BenchmarkStopOrigin.PROCESS_INTERRUPTION -> BenchmarkFailure(origin.name, stage, "Benchmark interrupted; committed measurements are retained.", owner = "lifecycle", scope = "batch", failureScope = BenchmarkFailureScope.BATCH, recoveryAction = BenchmarkRecoveryAction.STOP_BATCH)
    else -> if (error is TimeoutCancellationException) BenchmarkFailure("CHILD_OPERATION_ABORTED", stage, "A child operation timed out before the benchmark deadline.", retryable = true) else benchmarkFailure(error, stage)
}.copy(eventId = eventId)

/** Compatibility for older persisted failures; punctuation is never part of an ISO instant. */
internal fun retryTimestampFromLegacyMessage(message: String): Long? =
    Regex("next eligible retry:\\s*(\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:\\.\\d{1,9})?(?:Z|[+-]\\d{2}:\\d{2}))", RegexOption.IGNORE_CASE)
        .find(message)?.groupValues?.getOrNull(1)?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() }

internal fun BenchmarkFailure.outcome(): BenchmarkOutcome = when {
    code == "USER_SKIP" -> BenchmarkOutcome.SKIPPED
    code in setOf("USER_STOP", "SERVICE_INTERRUPTION", "PROCESS_INTERRUPTION") -> BenchmarkOutcome.CANCELED
    code == "POLICY_BLOCKED" -> BenchmarkOutcome.POLICY_BLOCKED
    code in setOf("QUOTA_BLOCKED", "COOLDOWN_ACTIVE", "LOCAL_ALLOWANCE_BLOCKED") -> BenchmarkOutcome.QUOTA_BLOCKED
    code in setOf("REMOTE_JOB_PENDING", "STREAM_DEGRADED") -> BenchmarkOutcome.PARTIAL
    code.startsWith("UNSUPPORTED_") || code in unsupportedReasoning -> BenchmarkOutcome.UNSUPPORTED
    code.endsWith("DEADLINE_EXCEEDED") -> BenchmarkOutcome.TIMED_OUT
    else -> BenchmarkOutcome.ERROR
}

internal fun BenchmarkSample.executionFailure(): Boolean = outcome in setOf(BenchmarkOutcome.ERROR, BenchmarkOutcome.TIMED_OUT, BenchmarkOutcome.QUOTA_BLOCKED, BenchmarkOutcome.POLICY_BLOCKED, BenchmarkOutcome.CANCELED, BenchmarkOutcome.PARTIAL)

/** Case scheduling depends on positive cleanup facts, not on a model-quality grade. */
internal fun BenchmarkSample.recoveryAction(allowConfirmedRecovery: Boolean = true): BenchmarkRecoveryAction {
    if (engineeringCleanupPending()) return BenchmarkRecoveryAction.STOP_BATCH
    if (runtimeCleanup?.safeForSuccessor == false || cleanupReceipt == "cleanup_unconfirmed_local_blocked") return BenchmarkRecoveryAction.QUARANTINE_RUNTIME
    if (failure?.code in setOf("SERVICE_INTERRUPTION", "PROCESS_INTERRUPTION")) return BenchmarkRecoveryAction.STOP_BATCH
    if (outcome == BenchmarkOutcome.CANCELED || failure?.owner == "user") return BenchmarkRecoveryAction.HONOR_USER_STOP
    if (failureCategory?.startsWith("AUDIT_MODEL_") == true || failure?.code?.startsWith("AUDIT_MODEL_") == true) return BenchmarkRecoveryAction.STOP_PROFILE
    if (failureCategory in unsupportedReasoning || failure?.code in unsupportedReasoning) return BenchmarkRecoveryAction.STOP_PROFILE
    if (allowConfirmedRecovery && confirmedSchemaRequestRejection()) return BenchmarkRecoveryAction.CONTINUE_INDEPENDENT_CASES
    if (!executionFailure() || failureCategory == "FIXTURE_INVALID") return BenchmarkRecoveryAction.CONTINUE_INDEPENDENT_CASES
    if (outcome in setOf(BenchmarkOutcome.QUOTA_BLOCKED, BenchmarkOutcome.POLICY_BLOCKED)) return BenchmarkRecoveryAction.STOP_PROFILE
    if (allowConfirmedRecovery && remoteOutputBudgetRetired()) return BenchmarkRecoveryAction.CONTINUE_INDEPENDENT_CASES
    if (allowConfirmedRecovery &&
        failureCategory in retiredFixtureFailures &&
        terminalReceived == true &&
        (runtimeCleanup?.safeForSuccessor == true || fixtureRoundRetired == true && cleanupReceipt == "not_required" && runtimeExecutions.isEmpty() && runtimeCleanup == null)
    ) {
        return BenchmarkRecoveryAction.CONTINUE_INDEPENDENT_CASES
    }
    if (allowConfirmedRecovery && runtimeCleanup?.safeForSuccessor == true) {
        if (outcome == BenchmarkOutcome.PARTIAL && (terminalReceived == true || runtimeExecutions.lastOrNull()?.hasNativeTerminal == true)) return BenchmarkRecoveryAction.CONTINUE_INDEPENDENT_CASES
        if (outcome in setOf(BenchmarkOutcome.TIMED_OUT, BenchmarkOutcome.ERROR) && runtimeExecutions.isNotEmpty()) return BenchmarkRecoveryAction.CONTINUE_INDEPENDENT_CASES
    }
    return BenchmarkRecoveryAction.STOP_PROFILE
}

internal fun BenchmarkSample.withFailureScope(allowConfirmedRecovery: Boolean): BenchmarkSample {
    val action = recoveryAction(allowConfirmedRecovery)
    val scope = when (action) {
        BenchmarkRecoveryAction.CONTINUE_INDEPENDENT_CASES -> BenchmarkFailureScope.REQUEST
        BenchmarkRecoveryAction.SKIP_DEPENDENTS -> BenchmarkFailureScope.DEPENDENCY
        BenchmarkRecoveryAction.QUARANTINE_RUNTIME -> BenchmarkFailureScope.RUNTIME
        BenchmarkRecoveryAction.STOP_BATCH -> BenchmarkFailureScope.BATCH
        BenchmarkRecoveryAction.HONOR_USER_STOP -> BenchmarkFailureScope.USER
        else -> BenchmarkFailureScope.PROFILE
    }
    val original = failure ?: if (outcome in setOf(BenchmarkOutcome.PASSED, BenchmarkOutcome.UNSUPPORTED, BenchmarkOutcome.SKIPPED) && action == BenchmarkRecoveryAction.CONTINUE_INDEPENDENT_CASES) return this else BenchmarkFailure(failureCategory ?: "EXECUTION_FAILED", runtimeStage ?: "request", error ?: "The case did not complete successfully.")
    return copy(failure = original.copy(failureScope = scope, recoveryAction = action, scope = scope.name.lowercase(), owner = if (scope == BenchmarkFailureScope.RUNTIME) "runtime" else original.owner, eventId = original.eventId ?: attemptId?.takeUnless { dispositionOnly }?.let { "$it:failure" }))
}
