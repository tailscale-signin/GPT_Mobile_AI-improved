package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.context.isSelectedModelBlocker
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringPrerequisites
import dev.chungjungsoo.gptmobile.data.github.GatewayInputRejectionDetails
import java.time.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** Durable classification. Legacy text is parsed once at the boundary, not by each dialog. */
@Serializable
data class ProfileFailureRecord(
    val category: String,
    val retryAllowed: Boolean,
    val retryAfterMillis: Long? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val dispatched: Boolean? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val remoteAcceptance: RemoteRequestAcceptance = RemoteRequestAcceptance.UNKNOWN,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val phase: String = "",
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val resourceKeys: Set<String> = emptySet(),
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val invocationId: String? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val serverRequestId: String? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val generationCompleted: Boolean? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val requestReplayAllowed: Boolean? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val causeTypes: List<String> = emptyList(),
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val dispatchState: String? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val recoveryActions: List<String> = emptyList(),
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val recoveryDetails: JsonObject? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val engineeringRejection: JsonObject? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val providerFailure: JsonObject? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val persistenceFailure: JsonObject? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val outputProgress: JsonObject? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val toolReconciliation: JsonObject? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val httpRequestDispatched: Boolean? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val upstreamInferenceDispatched: Boolean? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val dispatchScope: String? = null,
    /** Historical timing is diagnostic evidence, never a deadline authorizing another request. */
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val observedRetryAtMillis: Long? = null
) {
    val isUserInputRequired: Boolean get() = dispatched == false &&
        (
            category == "REVIEW_INPUT_REQUIRED" &&
                phase == "review_comparison" &&
                "SELECT_REVIEW_BASELINE" in recoveryActions ||
                category == "GITHUB_CHOICE_PENDING" &&
                phase == "user_decision" &&
                "ANSWER_SAVED_CHOICE" in recoveryActions
            )

    /** An expired local view needs its original source receipt, never a generic cursor retry. */
    val isSavedViewUnavailable: Boolean get() = category == "SAVED_VIEW_UNAVAILABLE"
    val isEngineeringSetup: Boolean get() = category in engineeringPreflightCodes
    val isTaskVerification: Boolean get() = category in setOf("TASK_INCOMPLETE", "EVIDENCE_REQUIRED") ||
        category.startsWith("GITHUB_EXTRACTION_") ||
        category in setOf(
            "GITHUB_EVIDENCE_ADVANCED_DURING_VERIFICATION",
            "GITHUB_VERIFICATION_INTERNAL_ERROR",
            "GITHUB_TOOL_BUDGET_EXHAUSTED",
            "GITHUB_TASK_BUDGET_EXHAUSTED",
            "TOOL_BUDGET_EXHAUSTED",
            "TASK_BUDGET_EXHAUSTED",
            "VERIFICATION_RESERVE_REACHED"
        )
    val isUnsentSetup: Boolean get() = dispatched == false &&
        remoteAcceptance == RemoteRequestAcceptance.NO &&
        (
            phase == "connection_preflight" &&
                category.startsWith("GATEWAY_ENGINEERING_") ||
                phase == "provider_admission" &&
                category.isSelectedModelBlocker() ||
                phase == "model_preparation" &&
                category in modelPreparationCodes ||
                isEngineeringSetup &&
                phase in GatewayEngineeringPrerequisites.stages
            )

    companion object {
        fun reviewRetryBlock(details: String?): String? {
            if (details == null) return null
            return when (classify(details).category) {
                "GITHUB_CHOICE_PENDING" -> "Answer the saved choice to continue its original task. The prompt remains available after reopening this conversation."
                "REVIEW_INPUT_REQUIRED" -> if (details.contains("SELECT_REVIEW_BASELINE") || details.contains("REVIEW_INPUT_REQUIRED") && details.contains("review_comparison")) {
                    "Choose a baseline for this branch review. Send the review request again with Baseline: <commit, tag or branch>. The saved draft and tool results are retained."
                } else {
                    "This saved review requires an updated request or new evidence. Send an updated prompt; the saved draft and tool results are retained."
                }
                else -> null
            }
        }

        private val phases = setOf("application_persistence", "admission", "model_preparation", "planning", "repository_admission", "provider_admission", "engineering_guard", "request_validation", "message_admission", "conversation_admission", "backend_admission", "binding_admission", "execution_admission", "connection_preflight", "dns_resolution", "dns", "connection", "response_stream", "tls", "cancelled", "transport", "provider_generation", "model_invocation", "tool_precheck", "tool_readiness", "tool_admission", "task_budget", "inventory_pagination", "tool_dispatch", "tool_execution", "tool_continuation", "tool_reconciliation", "backend_template", "gateway_recovery", "gateway_dispatch", "review_compatibility", "answer_review", "review_comparison", "acceptance_verification", "claim_extraction", "claim_verification", "verification", "final_synthesis", "delivery", "lifecycle", "user_decision")
        private val executionCode = Regex("EXECUTION_[A-Z0-9_]{1,72}")
        private val repositoryAdmissionCodes = setOf("GITHUB_REPOSITORY_UNAVAILABLE", "GITHUB_REF_UNAVAILABLE")
        private val githubSchemaAdmissionCodes = setOf("GITHUB_TOOL_CONTEXT_BUDGET", "GITHUB_TOOL_CONTRACT_UNSUPPORTED")
        private val capacityCodes = dev.chungjungsoo.gptmobile.data.context.RequestCapacityException.CODES + dev.chungjungsoo.gptmobile.data.network.RequestByteBudget.CODE
        private val readinessCodes = setOf("REQUIRED_TOOL_ACQUISITION_PENDING", "REQUIRED_TOOL_ACQUISITION_TIMED_OUT", "REQUIRED_TOOL_ACQUISITION_FAILED", "REQUIRED_TOOL_CAPABILITY_UNAVAILABLE", "REQUIRED_TOOL_EXECUTOR_UNAVAILABLE", "REQUIRED_TOOL_SCHEMA_UNAVAILABLE", "REQUIRED_TOOL_AMBIGUOUS_CONFIGURATION", "REQUIRED_TOOL_AUTHORIZATION_REQUIRED")
        private val engineeringPreflightCodes = GatewayEngineeringPrerequisites.codes
        private val engineeringPreflightCode = Regex(
            "(?<![\\p{L}\\p{N}_])(?:${engineeringPreflightCodes.joinToString("|", transform = Regex::escape)})(?![\\p{L}\\p{N}_])",
            RegexOption.IGNORE_CASE
        )
        private val gatewayAdmissionCodes = dev.chungjungsoo.gptmobile.data.github.GatewayAdmissionReason.entries.mapTo(hashSetOf()) { "GATEWAY_${it.name}" }
        private val continuationCodes = setOf("OUTPUT_CONTINUATION_PENDING_TOOLS", "OUTPUT_CONTINUATION_NO_PROGRESS", "OUTPUT_CONTINUATION_BUDGET_EXHAUSTED", "OUTPUT_CONTINUATION_UNAVAILABLE", "FINAL_RESPONSE_REQUIRED")
        private val modelPreparationCodes = setOf("MODEL_PREPARATION_INCOMPLETE", "MODEL_PREPARATION_REJECTED", "MODEL_PREPARATION_STORAGE_UNAVAILABLE", "MODEL_PREPARATION_CONNECTION_FAILED")
        private val providerStreamCodes = setOf("BILLING_UNAVAILABLE", "PROVIDER_CONTENT_POLICY", "PROVIDER_GENERATION_FAILED", "PROVIDER_PAYLOAD_ERROR")
        private val answerValidationCodes = setOf("ANSWER_REQUEST_UNSATISFIED", "ANSWER_REWRITE_UNAVAILABLE", "ANSWER_REWRITE_REQUESTED_TOOLS")
        private val deliveryLimits = setOf("OUTPUT_LIMIT", "REASONING_BUDGET_EXHAUSTED")
        private val routeRejections = setOf("ROUTE_UNAVAILABLE", "SAMPLING_PARAMETER_REJECTED")
        private val typedCodes = deliveryLimits + routeRejections + modelPreparationCodes + providerStreamCodes + answerValidationCodes + dev.chungjungsoo.gptmobile.data.repository.ProviderReadinessFailure.entries.map { it.name } + setOf("CONTEXT_SUBJECT_INCOMPLETE", "GITHUB_CHOICE_PENDING", "GITHUB_TASK_IDENTITY_CHANGED", "WORKSPACE_EVIDENCE_CONFLICT", "REVIEW_INPUT_REQUIRED", "GITHUB_REVIEW_COMPARISON_REQUIRED", "PRIVACY_CONFIGURATION", "PRIVACY_PROVIDER_INELIGIBLE", "PRIVACY_FINAL_REQUEST_REJECTED", "PROVIDER_PRIVACY_RESTRICTED", "GITHUB_REPOSITORY_TARGET_REQUIRED", "GITHUB_REPOSITORY_TARGET_AMBIGUOUS", "REQUEST_REJECTED", "CIRCUIT_BREAKER_OPEN", "DNS_RESOLUTION_FAILED", "NETWORK_TIMEOUT", "NETWORK_DISCONNECTED", "CONNECTION_ABORTED", "TRANSPORT_EOF", "TLS_FAILURE", "CLIENT_CANCELLED", "AUTHENTICATION_FAILED", "ACCESS_FORBIDDEN", "ENDPOINT_RETIRED", "MODEL_UNAVAILABLE", "DISPATCH_POLICY_CHANGED", "POLICY_STALE", "STALE_INVENTORY", "SERIALIZATION_ERROR", "PARSING_ERROR", "SERVICE_UNAVAILABLE", "PROVIDER_UNAVAILABLE", "GITHUB_TASK_INCOMPLETE", "GITHUB_VERIFICATION_INTERNAL_ERROR", "GITHUB_EVIDENCE_REQUIRED", "GITHUB_EVIDENCE_RETENTION_INCOMPLETE", "GITHUB_EVIDENCE_ADVANCED_DURING_VERIFICATION", "GITHUB_EXTRACTION_OUTPUT_LIMIT", "GITHUB_EXTRACTION_INVALID_RESPONSE", "GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED", "GITHUB_EXTRACTION_REPAIR_STATE_INVALID", "GITHUB_EXTRACTION_INPUT_LIMIT", "GITHUB_EXTRACTION_TIMEOUT", "GITHUB_EXTRACTION_UNAVAILABLE", "GITHUB_EXTRACTION_FAILED", "GITHUB_TOOL_BUDGET_EXHAUSTED", "GITHUB_TASK_BUDGET_EXHAUSTED", "TOOL_BUDGET_EXHAUSTED", "TASK_BUDGET_EXHAUSTED", "VERIFICATION_RESERVE_REACHED", "SAVED_VIEW_UNAVAILABLE", "SAVED_VIEW_WRONG_OPERATION", "SAVED_VIEW_CURSOR_ALTERED", "DEPENDENCY_DEFERRED", "REPLAY_EVIDENCE_REQUIRED", "TOOL_OUTCOME_UNKNOWN", "TIMEOUT_OUTCOME_UNKNOWN", "DISPATCH_OUTCOME_UNKNOWN", "TOOL_RESULT_ID_MISMATCH", "RECONCILIATION_REQUIRED", "GATEWAY_OUTCOME_UNKNOWN", "GATEWAY_TOOL_OUTCOME_UNKNOWN", "REMOTE_OUTCOME_UNKNOWN")

        internal fun retainedProviderCode(value: String?): String? = value?.uppercase(java.util.Locale.ROOT)?.takeIf {
            it in setOf("WAITING_FOR_APPROVAL", "LOCAL_STORAGE_FAILURE", "PROVIDER_INVOCATION_FAILED", "REVIEW_INPUT_REQUIRED", "ENGINEERING_STATE_OR_INPUT_CHANGED") || it in ProviderRecoveryFailure.CODES || executionCode.matches(it) || it in continuationCodes || it in typedCodes || it in repositoryAdmissionCodes || it in githubSchemaAdmissionCodes || it in capacityCodes || it in gatewayAdmissionCodes || it in engineeringPreflightCodes || it in readinessCodes || it in dev.chungjungsoo.gptmobile.data.github.GitHubFailurePolicy.codes || it in dev.chungjungsoo.gptmobile.data.network.error.ProviderContractFailure.codes
        }

        /** Preserve typed stage/dispatch facts; arbitrary provider text is never promoted to evidence. */
        fun fromProvider(message: String, errorCode: String? = null, details: JsonObject? = null): ProfileFailureRecord {
            val invocationId = (details?.get("invocation_id") as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf {
                it.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}"))
            }
            val rejectedStatus = (details?.get("http_status") as? JsonPrimitive)?.contentOrNull in setOf("409", "422")
            // A current structured provider response may refine a generic failure.
            val providerStatusCode = if (details?.get("failed_stage") in setOf(JsonPrimitive("model_invocation"), JsonPrimitive("provider_generation"), JsonPrimitive("response_stream"))) {
                when (details?.get("http_status")) {
                    JsonPrimitive(400) -> "SAMPLING_PARAMETER_REJECTED".takeIf {
                        details?.get("payload_contract") == JsonPrimitive("CHAT_COMPLETIONS") &&
                            details?.get("provider_parameter") in setOf(JsonPrimitive("top_p"), JsonPrimitive("temperature"))
                    }
                    JsonPrimitive(403) -> "ACCESS_FORBIDDEN"
                    JsonPrimitive(502), JsonPrimitive(503), JsonPrimitive(504) -> "SERVICE_UNAVAILABLE"
                    JsonPrimitive(410) -> "ENDPOINT_RETIRED"
                    // No matching host is distinct from a missing model, account restriction or expired gateway job.
                    JsonPrimitive(404) -> when {
                        details?.get("payload_contract") == JsonPrimitive("GATEWAY_GENERATION") ||
                            details?.get("provider_rejection_category") == JsonPrimitive("PERMISSION") ||
                            message.contains("POLICY_RESTRICTED") -> null
                        details?.get("payload_contract") == JsonPrimitive("CHAT_COMPLETIONS") &&
                            details?.get("provider_rejection_category") == JsonPrimitive("UNAVAILABLE") -> "ROUTE_UNAVAILABLE"
                        else -> "MODEL_UNAVAILABLE"
                    }
                    else -> null
                }
            } else {
                null
            }
            val retainedCode = retainedProviderCode(errorCode)
            val code = providerStatusCode?.takeIf {
                retainedCode == null ||
                    it != "SERVICE_UNAVAILABLE" &&
                    retainedCode in setOf("PROVIDER_INVOCATION_FAILED", "PROVIDER_GENERATION_FAILED") ||
                    it in routeRejections &&
                    retainedCode == "REQUEST_REJECTED"
            }
                ?: retainedCode ?: "REQUEST_REJECTED".takeIf { rejectedStatus }
                ?: "429".takeIf { errorCode == "429" || details?.get("http_status") == JsonPrimitive(429) }
            // Check the original prefix before adding the current provider code.
            // A later refusal cannot settle an earlier remote command.
            val observed = if (code == "EXECUTION_OPERATION_UNKNOWN_OUTCOME" || GatewayOutcomeRecovery.requiresReconciliation(message, code)) {
                classify(GatewayOutcomeRecovery.ERROR_CODE)
            } else {
                classify(listOfNotNull(code, message).joinToString(": "))
            }
            val serverRequestId = dev.chungjungsoo.gptmobile.data.network.safeProviderRequestIdentity((details?.get("server_request_id") as? JsonPrimitive)?.contentOrNull)
            val generationCompleted = (details?.get("generation_completed") as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
            val causeTypes = (details?.get("cause_types") as? JsonArray).orEmpty().take(16).mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf { value -> value.length <= 160 && value.matches(Regex("[A-Za-z0-9_.$]+")) } }
            val recoveryActions = (listOfNotNull(details?.get("recovery_action") ?: details?.get("next_action")) + ((details?.get("recovery_actions") ?: details?.get("allowed_recovery_actions")) as? JsonArray).orEmpty()).mapNotNull { item ->
                (item as? JsonPrimitive)?.contentOrNull?.uppercase(java.util.Locale.ROOT)?.takeIf { it in GatewayEngineeringPrerequisites.recoveryActions || it in setOf("RESTORE_REQUESTED_CONVERSATION", "ANSWER_SAVED_CHOICE", "REFRESH_REPOSITORY_ACCESS", "REFRESH_TOOL_CATALOG", "CHANGE_REPOSITORY", "SELECT_REF", "OPEN_ACTIVE_JOB", "RETURN_CLIENT_TOOL_RESULTS", "WAIT_FOR_ACTIVE_JOB", "QUEUE_INSTRUCTION", "RESOLVE_ACTIVE_JOB", "RETRY_AFTER_CONFIGURATION_CHANGE", "RESUME_UNFINISHED_WORK", "RECONCILE_REMOTE_OUTCOME", "SELECT_REVIEW_BASELINE", "SELECT_REVIEW_PULL_REQUEST", "RESTORE_REVIEW_COMPARISON_EVIDENCE", "RESUME_VERIFICATION", "RESTORE_AUTHORIZED_CONFIGURATION", "WAIT_PROVIDER_DEADLINE", "INSPECT_VERIFICATION_FAILURE", "INSPECT_CONTINUATION_FAILURE", "REPLAN_REQUEST_BUDGET", "SEND_ORIGINAL_REQUEST", "REVIEW_SAVED_RECOVERY", "RECONCILE_TOOL_RECEIPTS", "REVIEW_APPLICATION_EVIDENCE", "RESTORE_ACCEPTED_TASK_CONTRACT", "RESTORE_ACCEPTED_TASK_CRITERIA", "AUTHORIZE_NEW_TIME_WINDOW", "UPDATE_OUTPUT_CAPACITY_OR_REMAINING_REQUEST", "INSPECT_SAVED_PROVIDER_ATTEMPT", "REVIEW_EXTRACTION_CONTRACT_BEFORE_NEW_ATTEMPT", "INSPECT_SAVED_EXTRACTION_STATE", "UPDATE_EXTRACTION_INPUT_CAPACITY") }
            }.distinct()
            val dispatchScope = (details?.get("dispatch_scope") as? JsonPrimitive)?.contentOrNull?.takeIf { it in setOf("HTTP_REQUEST", "UPSTREAM_INFERENCE") }
            val httpRequestDispatched = (details?.get("http_request_dispatched") as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
            val upstreamInferenceDispatched = (details?.get("upstream_inference_dispatched") as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
            // A local rejection must not replace an already ambiguous remote operation.
            if (observed.category in setOf(GatewayOutcomeRecovery.ERROR_CODE, "TOOL_OUTCOME_UNKNOWN")) {
                // Positive acceptance and identity are useful observations, not proof
                // that uncertain tool work finished. A later negative admission
                // receipt cannot establish that the earlier operation was never sent.
                return observed.copy(
                    retryAllowed = false,
                    httpRequestDispatched = httpRequestDispatched,
                    upstreamInferenceDispatched = upstreamInferenceDispatched?.takeIf { it },
                    dispatchScope = if (upstreamInferenceDispatched == true) "UPSTREAM_INFERENCE" else "HTTP_REQUEST".takeIf { httpRequestDispatched == true },
                    dispatchState = "UNKNOWN",
                    dispatched = true.takeIf { observed.category == GatewayOutcomeRecovery.ERROR_CODE || details?.get("dispatched") == JsonPrimitive(true) },
                    remoteAcceptance = if ((details?.get("remote_acceptance") as? JsonPrimitive)?.contentOrNull in setOf("YES", "ACCEPTED")) RemoteRequestAcceptance.YES else observed.remoteAcceptance,
                    invocationId = invocationId,
                    serverRequestId = serverRequestId,
                    generationCompleted = generationCompleted,
                    requestReplayAllowed = false,
                    causeTypes = causeTypes,
                    recoveryActions = recoveryActions,
                    recoveryDetails = ProviderRecoveryFailure.retainedDetails(details),
                    providerFailure = dev.chungjungsoo.gptmobile.data.network.error.ProviderStreamFailure.retained(details),
                    toolReconciliation = ToolReconciliationEvidence.retained(code, details)
                )
            }
            val authoritative = code?.let {
                when {
                    it == "WORKSPACE_EVIDENCE_CONFLICT" || it == "LOCAL_STORAGE_FAILURE" -> ProfileFailureRecord(it, retryAllowed = false, phase = "application_persistence")
                    it in providerStreamCodes -> ProfileFailureRecord(it, retryAllowed = false, phase = "response_stream")
                    it in answerValidationCodes -> ProfileFailureRecord(it, retryAllowed = false, phase = "answer_review")
                    it in modelPreparationCodes -> ProfileFailureRecord(it, retryAllowed = false, phase = "model_preparation")
                    it in engineeringPreflightCodes -> ProfileFailureRecord(it, retryAllowed = false, phase = "admission")
                    it == "ENGINEERING_STATE_OR_INPUT_CHANGED" -> ProfileFailureRecord(it, retryAllowed = false, phase = "engineering_guard")
                    it == "PROVIDER_INVOCATION_FAILED" -> ProfileFailureRecord(it, retryAllowed = false, phase = "model_invocation")
                    it == "GITHUB_VERIFICATION_INTERNAL_ERROR" -> ProfileFailureRecord(it, retryAllowed = false, phase = "verification")
                    it in setOf("PRIVACY_PROVIDER_INELIGIBLE", "PRIVACY_FINAL_REQUEST_REJECTED") -> ProfileFailureRecord(it, retryAllowed = false)
                    it in ProviderRecoveryFailure.CODES -> ProfileFailureRecord(it, retryAllowed = false, phase = "lifecycle")
                    executionCode.matches(it) -> ProfileFailureRecord(it, retryAllowed = false, phase = "provider_admission")
                    else -> classify(it)
                }
            }
            val legacy = if (code in setOf("LOCAL_STORAGE_FAILURE", "PROVIDER_INVOCATION_FAILED", "PRIVACY_PROVIDER_INELIGIBLE", "PRIVACY_FINAL_REQUEST_REJECTED", "GITHUB_VERIFICATION_INTERNAL_ERROR") || code in ProviderRecoveryFailure.CODES || code in answerValidationCodes) {
                // An unknown model exception or privacy gate contributes no dispatch
                // or cooldown facts from prose. Structured observations apply below.
                requireNotNull(authoritative)
            } else if (authoritative != null) {
                // The current typed failure outranks incidental codes in provider
                // prose. Preserve any additional retry restriction and timing facts.
                observed.copy(
                    category = authoritative.category,
                    retryAllowed = authoritative.retryAllowed && observed.retryAllowed,
                    phase = authoritative.phase.takeUnless { it == "stage_not_recorded" } ?: observed.phase,
                    retryAfterMillis = if (authoritative.isTaskVerification) null else observed.retryAfterMillis
                )
            } else {
                observed
            }
            val stage = (details?.get("failed_stage") as? JsonPrimitive)?.contentOrNull?.takeIf { it == "approval" || it in phases }
            val configurationBlocked = code == legacy.category && (code in routeRejections || code in setOf("ACCESS_FORBIDDEN", "ENDPOINT_RETIRED"))
            val claimCheckpoint = legacy.category == "RATE_LIMIT" && ProviderWaitSchedulingResult.claimExtractionCheckpoint(details)
            val dispatchFact = details?.get("dispatched")
                ?: details?.get("inference_dispatched")?.takeIf { stage == "connection_preflight" }
            val dispatchState = (details?.get("dispatch_state") as? JsonPrimitive)?.contentOrNull?.lowercase(java.util.Locale.ROOT)
            val finalRequestRefusal = code == "PRIVACY_FINAL_REQUEST_REJECTED"
            val finalRequestPriorAcceptance = finalRequestRefusal && details?.get("remote_acceptance") in setOf(JsonPrimitive("YES"), JsonPrimitive("ACCEPTED"))
            val finalRequestPriorDispatch = finalRequestRefusal && (details?.get("dispatched") == JsonPrimitive(true) || dispatchState == "dispatched")
            val finalRequestUncertain = finalRequestRefusal &&
                (
                    details?.get("requires_reconciliation") == JsonPrimitive(true) ||
                        details?.get("command_outcome_unknown") == JsonPrimitive(true) ||
                        details?.get("remote_acceptance") == JsonPrimitive("UNKNOWN") ||
                        dispatchState in setOf("unknown", "unknown_outcome")
                    )
            // This validation refused the current request. Its negative fields
            // cannot erase an earlier attempt's positive or uncertain evidence.
            val dispatched = true.takeIf { finalRequestPriorAcceptance || finalRequestPriorDispatch }
                ?: (dispatchFact as? JsonPrimitive)?.takeUnless { it.isString || finalRequestUncertain }?.booleanOrNull
                ?: false.takeIf { dispatchState in setOf("not_dispatched", "precheck_rejected") }
                ?: true.takeIf { dispatchState == "dispatched" }
                ?: true.takeIf { details?.get("remote_acceptance") in setOf(JsonPrimitive("YES"), JsonPrimitive("ACCEPTED")) }
                ?: legacy.dispatched
            val localCircuitRejection = legacy.category == "CIRCUIT_BREAKER_OPEN" && stage == "provider_admission" && dispatched == false
            val authorityPrecheck = legacy.category == "POLICY_STALE" && stage in setOf("provider_admission", "tool_precheck") && dispatched == false
            val catalogPrecheck = dispatched == false && (legacy.category == "STALE_INVENTORY" && stage in setOf("inventory_pagination", "tool_precheck") || legacy.category in readinessCodes && stage == "tool_readiness")
            val repositoryPrecheck = dispatched == false && legacy.category in repositoryAdmissionCodes && stage == "repository_admission"
            val retryAfter = (details?.get("retry_after_ms") as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it in 0L..86_400_000L }
            val retryAt = (details?.get("retry_at_ms") as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it > 0 }
            val upstreamCooldown = legacy.category == "UPSTREAM_UNAVAILABLE" &&
                providerStatusCode == "SERVICE_UNAVAILABLE" &&
                dispatched == true &&
                details?.get("requires_reconciliation") != JsonPrimitive(true)
            val typedProviderCooldown = legacy.category == "RATE_LIMIT" &&
                (stage in setOf("model_invocation", "provider_admission", "response_stream") || claimCheckpoint) &&
                (
                    (details?.get("http_status") as? JsonPrimitive)?.takeUnless { it.isString }?.contentOrNull == "429" ||
                        code == "429" &&
                        details?.get("provider_failure_kind") == JsonPrimitive("RATE_LIMIT") &&
                        details["provider_semantic_status"] == JsonPrimitive(429) &&
                        (details["provider_cooldown_scope_hash"] as? JsonPrimitive)?.contentOrNull?.matches(Regex("[a-f0-9]{64}")) == true ||
                        dispatchState == "precheck_rejected"
                    )
            val observedAcceptance = when ((details?.get("remote_acceptance") as? JsonPrimitive)?.contentOrNull) {
                "YES", "ACCEPTED" -> RemoteRequestAcceptance.YES
                "NO", "NOT_ACCEPTED" -> RemoteRequestAcceptance.NO
                else -> legacy.remoteAcceptance
            }
            val rejectedTool = errorCode == "PROVIDER_PAYLOAD_ERROR" && details?.get("provider_tool_rejection") == JsonPrimitive("TOOL_USE_FAILED")
            val logicalContinuation = code in setOf("CONNECTION_ABORTED", "NETWORK_TIMEOUT", "NETWORK_DISCONNECTED", "DNS_RESOLUTION_FAILED", "TRANSPORT_EOF") &&
                details?.get("logical_continuation_allowed") == JsonPrimitive(true) &&
                details["requires_reconciliation"] != JsonPrimitive(true)
            return legacy.copy(
                phase = stage ?: legacy.phase.ifBlank { "stage_not_recorded" },
                retryAllowed = !claimCheckpoint && legacy.retryAllowed && (logicalContinuation || details?.get("retryable") != JsonPrimitive(false)),
                dispatched = dispatched.takeUnless { finalRequestUncertain && it == false },
                httpRequestDispatched = httpRequestDispatched,
                upstreamInferenceDispatched = upstreamInferenceDispatched.takeUnless { finalRequestUncertain && it == false },
                dispatchScope = dispatchScope,
                remoteAcceptance = when {
                    finalRequestPriorAcceptance -> RemoteRequestAcceptance.YES
                    finalRequestUncertain -> RemoteRequestAcceptance.UNKNOWN
                    finalRequestPriorDispatch || finalRequestRefusal && details?.get("remote_acceptance") == JsonPrimitive("UNKNOWN") -> observedAcceptance
                    localCircuitRejection || authorityPrecheck || catalogPrecheck || repositoryPrecheck || dispatchState in setOf("not_dispatched", "precheck_rejected") -> RemoteRequestAcceptance.NO
                    else -> observedAcceptance
                },
                retryAfterMillis = if (configurationBlocked) {
                    null
                } else if (legacy.category == "BILLING_UNAVAILABLE" && details?.get("provider_budget_kind") == JsonPrimitive("IN_FLIGHT_BUDGET") && details["provider_budget_retry"] == JsonPrimitive("MANUAL_AFTER_PROVIDER_DELAY")) {
                    retryAt ?: retryAfter?.let { System.currentTimeMillis() + it }
                } else if (typedProviderCooldown || upstreamCooldown) {
                    retryAt ?: retryAfter?.let { System.currentTimeMillis() + it } ?: legacy.retryAfterMillis
                } else if ((localCircuitRejection || repositoryPrecheck) && retryAfter != null) {
                    System.currentTimeMillis() + retryAfter
                } else {
                    legacy.retryAfterMillis
                },
                observedRetryAtMillis = if (configurationBlocked) legacy.retryAfterMillis else legacy.observedRetryAtMillis,
                invocationId = invocationId,
                serverRequestId = serverRequestId,
                generationCompleted = generationCompleted,
                requestReplayAllowed = false.takeIf { rejectedTool || code == "LOCAL_STORAGE_FAILURE" || code in answerValidationCodes || configurationBlocked || claimCheckpoint || code in modelPreparationCodes || code in setOf("GITHUB_TASK_IDENTITY_CHANGED", "PROVIDER_INVOCATION_FAILED", "PRIVACY_PROVIDER_INELIGIBLE", "PRIVACY_FINAL_REQUEST_REJECTED", "ENGINEERING_STATE_OR_INPUT_CHANGED", "REVIEW_INPUT_REQUIRED", "GITHUB_VERIFICATION_INTERNAL_ERROR") }
                    ?: (details?.get("request_replay_allowed") as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull,
                causeTypes = causeTypes,
                dispatchState = when {
                    finalRequestPriorAcceptance || finalRequestPriorDispatch -> "DISPATCHED"
                    finalRequestUncertain -> "UNKNOWN"
                    else -> dispatchState?.uppercase(java.util.Locale.ROOT)?.takeIf { it in setOf("NOT_DISPATCHED", "PRECHECK_REJECTED", "DISPATCHED", "FAILED", "COMPLETED", "UNKNOWN") }
                },
                recoveryActions = when {
                    claimCheckpoint -> listOf("RESUME_UNFINISHED_EXTRACTION_BATCHES_AFTER_RETRY_AT")
                    configurationBlocked && recoveryActions.isEmpty() && details?.get("requires_reconciliation") != JsonPrimitive(true) -> listOf("RETRY_AFTER_CONFIGURATION_CHANGE")
                    recoveryActions.isEmpty() &&
                        details.orEmpty().keys.none { it in setOf("recovery_action", "next_action", "recovery_actions", "allowed_recovery_actions") } &&
                        details?.get("requires_reconciliation") != JsonPrimitive(true) &&
                        !finalRequestUncertain -> listOfNotNull(IntelligenceRecovery.reviewAction(errorCode, rejectedTool))
                    else -> recoveryActions
                },
                recoveryDetails = if (claimCheckpoint) {
                    JsonObject(details.orEmpty().filterKeys { it in setOf("failed_stage", "review_stage", "recovery_action", "provider_wait_no_wait_reason", "provider_wait_decision_state", "provider_wait_scheduler_state", "provider_wait_persisted") })
                } else {
                    val retained = ProviderRecoveryFailure.retainedDetails(details)
                    val noWaitReason = ProviderWaitSchedulingResult.retainedNoWaitReason(details)
                    if (retained != null || noWaitReason != null) {
                        JsonObject(retained.orEmpty() + listOfNotNull(noWaitReason?.let { "provider_wait_no_wait_reason" to JsonPrimitive(it.name) }).toMap())
                    } else {
                        null
                    }
                },
                engineeringRejection = if (errorCode.equals("ENGINEERING_STATE_OR_INPUT_CHANGED", ignoreCase = true)) GatewayInputRejectionDetails.retained(details) else null,
                providerFailure = dev.chungjungsoo.gptmobile.data.network.error.ProviderStreamFailure.retained(details),
                persistenceFailure = dev.chungjungsoo.gptmobile.data.workspace.WorkspaceEvidenceConflict.retainedDetails(details),
                outputProgress = GitHubNoOutputProgress.retainedDetails(details),
                toolReconciliation = ToolReconciliationEvidence.retained(code, details)
            )
        }

        /** The typed code, or the app's own sentences in runs that were saved before the code existed. */
        private val missingModel = Regex(
            "(?<![A-Z_])MODEL_UNAVAILABLE\\b|OpenRouter (?:returned HTTP 404 for chat generation|could not serve the selected model)"
        )

        private val httpStatus = Regex("""(?i)\b(?:HTTP(?:/\d(?:\.\d)?)?(?:\s+(?:error|status)(?:\s+code)?)?|status(?:\s+code)?|statusCode|responseCode)["']?(?:\s*[:=]\s*|\s+)(\d{3})\b""")

        fun classify(details: String, demoExcluded: Boolean = false, nowMillis: Long = System.currentTimeMillis()): ProfileFailureRecord {
            if (GatewayOutcomeRecovery.requiresReconciliation(details)) {
                return ProfileFailureRecord(GatewayOutcomeRecovery.ERROR_CODE, retryAllowed = false, dispatched = true, remoteAcceptance = RemoteRequestAcceptance.UNKNOWN, phase = "gateway_dispatch")
            }
            val epoch = Regex("(?i)rate limited until ([0-9]{10,16})").find(details)?.groupValues?.get(1)?.toLongOrNull()
                ?.let { if (it < 100_000_000_000L) it * 1000 else it }
            val iso = Regex("(?i)next eligible retry:\\s*([^\\s]+)").find(details)?.groupValues?.get(1)
                ?.let { runCatching { Instant.parse(it.trimEnd('.', ',', ';')).toEpochMilli() }.getOrNull() }
            val circuit = details.contains("CIRCUIT_BREAKER_OPEN", true) || details.contains("GITHUB_CIRCUIT_OPEN", true) || details.contains("Circuit breaker", true)
            val cooldown = Regex("(?i)(?:retryAfterMs\\s*[=:]\\s*|cooldown remaining:\\s*)([0-9]+)").find(details)?.groupValues?.get(1)?.toLongOrNull()
            val retryAt = iso ?: epoch ?: cooldown?.let { nowMillis + it.coerceIn(0, 86_400_000) }
            val unavailablePolicy = details.contains("POLICY_SNAPSHOT_", true)
            val incompatible = demoExcluded || listOf("Serializer for subclass", "Serializer for class", "enforceable", "unsupported", "budget-blocked", "demo exclusion", "demo endpoint", "demo model", "demo provider", "TOOL_CHOICE_MISMATCH", "RESEARCH_CONFIGURATION_CHANGED", "COMBINED_OUTPUT_ALLOWANCE_CHANGED", "Profile is disabled", "PROFILE_DISABLED", "PROFILE_REMOVED", "PROFILE_CONFIGURATION_CHANGED", "PROFILE_IDENTITY_AMBIGUOUS", "GITHUB_PROFILE_LOCKED", "DISPATCH_POLICY_CHANGED", "Unknown Free route").any { details.contains(it, true) }
            val statuses = httpStatus.findAll(details).map { it.groupValues[1] }.toSet()
            val permanentEndpoint = details.contains("ENDPOINT_RETIRED", true) || "410" in statuses || details.trim() == "410" || Regex("(?i)\\b410\\s+Gone\\b|endpoint.{0,40}(?:retired|removed|gone)|model.{0,30}(?:decommissioned|retired)").containsMatchIn(details)
            val billing = "402" in statuses || details.trim() == "402" || details.contains("BILLING_UNAVAILABLE", true) || Regex("(?i)no credits remaining|credit balance|insufficient (?:credits|funds|balance)|billing.{0,30}(?:required|disabled|exhausted)|payment required").containsMatchIn(details)
            val reviewBlocked = details.contains("GITHUB_REPOSITORY_TARGET_REQUIRED", true) || details.contains("GITHUB_REPOSITORY_TARGET_AMBIGUOUS", true) || details.contains("GITHUB_REVIEW_INCOMPATIBLE", true) || details.contains("GITHUB_REVIEW_INDETERMINATE", true) || details.contains("REVIEW_INPUT_REQUIRED", true) || details.contains("GITHUB_REVIEW_COMPARISON_REQUIRED", true) || details.contains("Saved review requires new evidence", true) || details.contains("GITHUB_REVIEW_BLOCKED", true) || details.contains("unchanged draft will not be reviewed again", true)
            val privacyBlocked = listOf("PRIVACY_CONFIGURATION", "PROVIDER_PRIVACY_RESTRICTED", "POLICY_RESTRICTED", "PERSONAL_DATA_LOCAL_ONLY").any { details.contains(it, true) }
            val reviewBudgetExhausted = details.contains("GITHUB_REVIEW_BUDGET_EXHAUSTED", true)
            val githubCode = dev.chungjungsoo.gptmobile.data.github.GitHubFailurePolicy.recordedCode(details)
            val contract = dev.chungjungsoo.gptmobile.data.network.error.ProviderContractFailure.find(details)
            val engineeringPreflight = engineeringPreflightCode.find(details)?.value?.uppercase(java.util.Locale.ROOT)
            val gatewayAdmission = gatewayAdmissionCodes.firstOrNull { details.contains(it, true) }
            val readinessCode = readinessCodes.firstOrNull { details.contains(it, true) }
            val repositoryAdmission = repositoryAdmissionCodes.firstOrNull { details.contains(it, true) }
            val githubSchemaAdmission = githubSchemaAdmissionCodes.firstOrNull { details.contains(it, true) }
                ?: "GITHUB_TOOL_CONTEXT_BUDGET".takeIf { details.contains("GITHUB_REQUIRED_TOOL_CONTEXT_BUDGET", true) }
            val capacityCode = capacityCodes.firstOrNull { details.contains(it, true) }
            val answerValidationCode = answerValidationCodes.firstOrNull { details.contains(it, true) }
            val continuationCode = continuationCodes.firstOrNull { details.contains(it, true) }
            val verificationCode = typedCodes.firstOrNull { code ->
                details.contains(code, true) &&
                    (
                        code.startsWith("GITHUB_EXTRACTION_") ||
                            code in setOf(
                                "GITHUB_EVIDENCE_ADVANCED_DURING_VERIFICATION",
                                "GITHUB_VERIFICATION_INTERNAL_ERROR",
                                "GITHUB_TOOL_BUDGET_EXHAUSTED",
                                "GITHUB_TASK_BUDGET_EXHAUSTED",
                                "TOOL_BUDGET_EXHAUSTED",
                                "TASK_BUDGET_EXHAUSTED",
                                "VERIFICATION_RESERVE_REACHED",
                                "SAVED_VIEW_UNAVAILABLE",
                                "SAVED_VIEW_WRONG_OPERATION",
                                "SAVED_VIEW_CURSOR_ALTERED",
                                "DEPENDENCY_DEFERRED"
                            )
                        )
            }
            val category = when {
                dev.chungjungsoo.gptmobile.data.repository.ProviderReadinessFailure.entries.any { details.startsWith(it.name + ":") || details == it.name } ->
                    dev.chungjungsoo.gptmobile.data.repository.ProviderReadinessFailure.entries.first { details.startsWith(it.name + ":") || details == it.name }.name
                listOf("TOOL_OUTCOME_UNKNOWN", "TIMEOUT_OUTCOME_UNKNOWN", "DISPATCH_OUTCOME_UNKNOWN", "TOOL_RESULT_ID_MISMATCH", "RECONCILIATION_REQUIRED", "GATEWAY_TOOL_OUTCOME_UNKNOWN").any { details.contains(it, true) } -> "TOOL_OUTCOME_UNKNOWN"
                details.contains("CONTEXT_SUBJECT_INCOMPLETE", true) -> "CONTEXT_SUBJECT_INCOMPLETE"
                details.contains("GITHUB_TASK_IDENTITY_CHANGED", true) -> "GITHUB_TASK_IDENTITY_CHANGED"
                details.contains("WORKSPACE_EVIDENCE_CONFLICT", true) -> "WORKSPACE_EVIDENCE_CONFLICT"
                details.contains("PROVIDER_CONTENT_POLICY", true) -> "PROVIDER_CONTENT_POLICY"
                details.contains("PROVIDER_GENERATION_FAILED", true) -> "PROVIDER_GENERATION_FAILED"
                details.contains("PRIVACY_PROVIDER_INELIGIBLE", true) -> "PRIVACY_PROVIDER_INELIGIBLE"
                details.contains("PRIVACY_FINAL_REQUEST_REJECTED", true) -> "PRIVACY_FINAL_REQUEST_REJECTED"
                details.contains("DISPATCH_POLICY_CHANGED", true) || details.contains("POLICY_STALE", true) -> "POLICY_STALE"
                details.contains("STALE_INVENTORY", true) -> "STALE_INVENTORY"
                readinessCode != null -> readinessCode
                repositoryAdmission != null -> repositoryAdmission
                githubSchemaAdmission != null -> githubSchemaAdmission
                capacityCode != null -> capacityCode
                details.contains("GITHUB_CHOICE_PENDING", true) -> "GITHUB_CHOICE_PENDING"
                details.contains("WAITING_FOR_APPROVAL", true) -> "WAITING_FOR_APPROVAL"
                answerValidationCode != null -> answerValidationCode
                continuationCode != null -> continuationCode
                verificationCode != null -> verificationCode
                contract != null -> contract.code
                engineeringPreflight != null -> engineeringPreflight
                gatewayAdmission != null -> gatewayAdmission
                githubCode != null -> when {
                    githubCode == "AUTH_REQUIRED" -> "AUTHENTICATION_FAILED"
                    dev.chungjungsoo.gptmobile.data.github.GitHubFailurePolicy.isRateLimited(githubCode) -> "RATE_LIMIT"
                    githubCode == "GITHUB_TRANSIENT_SERVER" -> "UPSTREAM_UNAVAILABLE"
                    githubCode in setOf("PERMISSION_DENIED", "PERMISSION_REVOKED", "GITHUB_SSO_REQUIRED", "GITHUB_ENDPOINT_PERMISSION_REQUIRED", "GITHUB_FORBIDDEN_UNKNOWN", "GITHUB_BRANCH_RULES_BLOCKED") -> "ACCESS_FORBIDDEN"
                    else -> githubCode
                }
                details.contains("REQUEST_REJECTED", true) || statuses.any { it in setOf("409", "422") } -> "REQUEST_REJECTED"
                circuit -> "CIRCUIT_BREAKER_OPEN"
                reviewBlocked || reviewBudgetExhausted -> "REVIEW_INPUT_REQUIRED"
                details.contains("GITHUB_REVIEW_", true) -> "ANSWER_REVIEW"
                details.contains("GITHUB_TASK_INCOMPLETE", true) -> "TASK_INCOMPLETE"
                listOf("GITHUB_EVIDENCE_REQUIRED", "GITHUB_EVIDENCE_RETENTION_INCOMPLETE", "REPLAY_EVIDENCE_REQUIRED").any { details.contains(it, true) } -> "EVIDENCE_REQUIRED"
                details.contains("TLS_FAILURE", true) -> "TLS_FAILURE"
                details.contains("CONNECTION_ABORTED", true) -> "CONNECTION_ABORTED"
                details.contains("CLIENT_CANCELLED", true) -> "CLIENT_CANCELLED"
                details.contains("AUTHENTICATION_FAILED", true) -> "AUTHENTICATION_FAILED"
                details.contains("ACCESS_FORBIDDEN", true) -> "ACCESS_FORBIDDEN"
                details.contains("SERIALIZATION_ERROR", true) || details.contains("PARSING_ERROR", true) -> "SERIALIZATION_ERROR"
                privacyBlocked -> "PRIVACY_CONFIGURATION"
                details.startsWith("ROUTE_UNAVAILABLE") || details.contains("OpenRouter found no matching provider endpoint") -> "ROUTE_UNAVAILABLE"
                details.startsWith("SAMPLING_PARAMETER_REJECTED") || details.contains("top_p is controlled by reasoning_effort for this model", true) -> "SAMPLING_PARAMETER_REJECTED"
                details == "OUTPUT_LIMIT" || details.startsWith("OUTPUT_LIMIT:") || details.startsWith("The response reached its output limit.") -> "OUTPUT_LIMIT"
                missingModel.containsMatchIn(details) -> "MODEL_UNAVAILABLE"
                permanentEndpoint -> "ENDPOINT_RETIRED"
                billing -> "BILLING_UNAVAILABLE"
                details.contains("QUEUE_JOB_PENDING", true) -> "QUEUED_JOB"
                details.contains("CACHED_UNUSABLE_RESPONSE", true) -> "CACHED_UNUSABLE_RESPONSE"
                details.contains("STREAM_DEGRADED", true) -> "STREAM_DEGRADED"
                unavailablePolicy -> "SAVED_POLICY_UNAVAILABLE"
                details.contains("TOOL_CHOICE_MISMATCH", true) -> "TOOL_CHOICE_MISMATCH"
                details.contains("PROVIDER_PAYLOAD_ERROR", true) -> "PROVIDER_PAYLOAD_ERROR"
                details.contains("ADMISSION_EXPIRED", true) -> "ADMISSION_EXPIRED"
                dev.chungjungsoo.gptmobile.data.network.error.isOutputProtocolFailure(details) -> "OUTPUT_PROTOCOL_INVALID"
                incompatible -> "INCOMPATIBLE_CONFIGURATION"
                details.contains("ForegroundService", true) || details.contains("mAllowStartForeground", true) || details.startsWith("APP_EXECUTION_") -> "APP_EXECUTION"
                details.contains("REASONING_BUDGET_EXHAUSTED", true) || details.contains("COMBINED_WRITER_STALLED", true) -> "REASONING_BUDGET_EXHAUSTED"
                details.contains("NO_VISIBLE_ANSWER", true) || details.contains("COMBINED_EMPTY_OUTPUT", true) -> "NO_VISIBLE_ANSWER"
                details.contains("HOSTED_GENERATION_FAILED", true) -> "HOSTED_GENERATION_FAILED"
                retryAt != null || Regex("(?i)429|rate.?limit|cooldown|quota").containsMatchIn(details) -> "RATE_LIMIT"
                Regex("(?i)DNS|UnknownHostException|unable to resolve host|host cannot be resolved|name or service not known").containsMatchIn(details) -> "DNS_RESOLUTION_FAILED"
                Regex("(?i)timeout|timed out|NETWORK_TIMEOUT").containsMatchIn(details) -> "TIMEOUT"
                Regex("(?i)unexpected end of stream|TRANSPORT_EOF|EOFException").containsMatchIn(details) -> "TRANSPORT_EOF"
                Regex("(?i)\\b50[234]\\b").containsMatchIn(details) || details.contains("SERVICE_UNAVAILABLE", true) || details.contains("PROVIDER_UNAVAILABLE", true) -> "UPSTREAM_UNAVAILABLE"
                details.contains("connection", true) || details.contains("NETWORK_DISCONNECTED", true) -> "CONNECTION"
                else -> "INCOMPLETE"
            }
            return ProfileFailureRecord(
                category,
                category !in routeRejections &&
                    category !in deliveryLimits &&
                    category !in dev.chungjungsoo.gptmobile.data.repository.ProviderReadinessFailure.entries.map { it.name } &&
                    !incompatible &&
                    !unavailablePolicy &&
                    answerValidationCode == null &&
                    engineeringPreflight == null &&
                    repositoryAdmission == null &&
                    githubSchemaAdmission == null &&
                    capacityCode == null &&
                    gatewayAdmission == null &&
                    (continuationCode == null || continuationCode == "OUTPUT_CONTINUATION_UNAVAILABLE") &&
                    verificationCode == null &&
                    (readinessCode == null || readinessCode == "REQUIRED_TOOL_ACQUISITION_TIMED_OUT") &&
                    contract == null &&
                    githubCode?.let { dev.chungjungsoo.gptmobile.data.github.GitHubFailurePolicy.requiresCorrection(it) } != true &&
                    category !in setOf("CONTEXT_SUBJECT_INCOMPLETE", "GITHUB_CHOICE_PENDING", "GITHUB_TASK_IDENTITY_CHANGED", "WORKSPACE_EVIDENCE_CONFLICT", "PROVIDER_CONTENT_POLICY", "PROVIDER_GENERATION_FAILED", "PROVIDER_PAYLOAD_ERROR", "TASK_INCOMPLETE", "EVIDENCE_REQUIRED", "REQUEST_REJECTED", "POLICY_STALE", "STALE_INVENTORY", "REVIEW_INPUT_REQUIRED", "PRIVACY_CONFIGURATION", "PRIVACY_PROVIDER_INELIGIBLE", "PRIVACY_FINAL_REQUEST_REJECTED", "QUEUED_JOB", "CACHED_UNUSABLE_RESPONSE", "ENDPOINT_RETIRED", "BILLING_UNAVAILABLE", "TOOL_OUTCOME_UNKNOWN", "TLS_FAILURE", "CLIENT_CANCELLED", "AUTHENTICATION_FAILED", "ACCESS_FORBIDDEN", "SERIALIZATION_ERROR", "WAITING_FOR_APPROVAL"),
                retryAt.takeUnless { category in setOf("TASK_INCOMPLETE", "EVIDENCE_REQUIRED", "PRIVACY_PROVIDER_INELIGIBLE", "PRIVACY_FINAL_REQUEST_REJECTED") },
                dispatched = false.takeIf { !circuit && category !in setOf("POLICY_STALE", "STALE_INVENTORY", "PRIVACY_PROVIDER_INELIGIBLE", "PRIVACY_FINAL_REQUEST_REJECTED") && (details.contains("dispatched=false", true) || details.contains("No request was dispatched", true)) },
                phase = when {
                    category == "CONTEXT_SUBJECT_INCOMPLETE" -> "planning"
                    category == "GITHUB_TASK_IDENTITY_CHANGED" -> "admission"
                    category == "WORKSPACE_EVIDENCE_CONFLICT" -> "application_persistence"
                    category in providerStreamCodes -> "response_stream"
                    category in answerValidationCodes -> "answer_review"
                    repositoryAdmission != null -> "repository_admission"
                    githubSchemaAdmission != null -> "provider_admission"
                    capacityCode != null -> "provider_admission"
                    details.contains("GITHUB_REPOSITORY_TARGET_", true) -> "planning"
                    contract != null -> contract.phase
                    engineeringPreflight != null -> "admission"
                    gatewayAdmission != null -> "connection_preflight"
                    category == "DNS_RESOLUTION_FAILED" -> "dns_resolution"
                    category == "TLS_FAILURE" -> "tls"
                    category == "CONNECTION_ABORTED" -> "response_stream"
                    category == "CLIENT_CANCELLED" -> "cancelled"
                    category in setOf("CONNECTION", "TIMEOUT", "TRANSPORT_EOF") -> "transport"
                    category == "TOOL_OUTCOME_UNKNOWN" -> "tool_dispatch"
                    category == "GITHUB_CHOICE_PENDING" -> "user_decision"
                    category == "WAITING_FOR_APPROVAL" -> "tool_continuation"
                    category == "OUTPUT_CONTINUATION_PENDING_TOOLS" -> "tool_reconciliation"
                    category.startsWith("GITHUB_EXTRACTION_") -> "claim_extraction"
                    category in setOf("GITHUB_VERIFICATION_INTERNAL_ERROR", "GITHUB_EVIDENCE_ADVANCED_DURING_VERIFICATION", "GITHUB_TOOL_BUDGET_EXHAUSTED", "GITHUB_TASK_BUDGET_EXHAUSTED", "TOOL_BUDGET_EXHAUSTED", "TASK_BUDGET_EXHAUSTED", "VERIFICATION_RESERVE_REACHED") -> "verification"
                    category == "DEPENDENCY_DEFERRED" -> "tool_admission"
                    category.startsWith("SAVED_VIEW_") -> "inventory_pagination"
                    continuationCode != null -> "final_synthesis"
                    category == "STALE_INVENTORY" -> "inventory_pagination"
                    category in readinessCodes -> "tool_readiness"
                    category in setOf("TASK_INCOMPLETE", "EVIDENCE_REQUIRED") -> "verification"
                    category in setOf("ANSWER_REVIEW", "REVIEW_INPUT_REQUIRED") -> "answer_review"
                    category == "APP_EXECUTION" -> "lifecycle"
                    category in setOf("REQUEST_REJECTED", "POLICY_STALE", "PRIVACY_CONFIGURATION", "SAVED_POLICY_UNAVAILABLE", "INCOMPATIBLE_CONFIGURATION", "ADMISSION_EXPIRED", "AUTHENTICATION_FAILED", "ACCESS_FORBIDDEN") -> "provider_admission"
                    category in routeRejections -> "model_invocation"
                    category == "OUTPUT_LIMIT" -> "response_stream"
                    category == "NO_VISIBLE_ANSWER" -> "delivery"
                    category in setOf("REASONING_BUDGET_EXHAUSTED", "OUTPUT_PROTOCOL_INVALID") -> "final_synthesis"
                    else -> "stage_not_recorded"
                },
                requestReplayAllowed = false.takeIf { category in setOf("PRIVACY_PROVIDER_INELIGIBLE", "PRIVACY_FINAL_REQUEST_REJECTED") }
            )
        }
    }
}

/** Local dispatch does not establish whether a remote service accepted a request. */
@Serializable
enum class RemoteRequestAcceptance { YES, NO, UNKNOWN }
