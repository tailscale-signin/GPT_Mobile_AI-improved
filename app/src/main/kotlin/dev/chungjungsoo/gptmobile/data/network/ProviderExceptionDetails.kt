package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.dto.openai.response.ErrorDetail
import dev.chungjungsoo.gptmobile.data.network.error.ProviderFailure
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Retain known response/admission evidence before considering an exception a transport failure. */
internal fun providerExceptionDetails(
    error: Exception,
    partialOutput: Boolean,
    nowMillis: Long = System.currentTimeMillis(),
    monotonicMillis: Long = System.nanoTime() / 1_000_000
): ErrorDetail? {
    val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Throwable, Boolean>())
    var candidate: Throwable? = error
    repeat(8) { depth ->
        val current = candidate ?: return null
        if (!seen.add(current) || current is java.util.concurrent.CancellationException || current is VirtualMachineError || current is ThreadDeath) return null
        if (current is Exception) {
            providerExceptionDetailsDirect(current, partialOutput, nowMillis, monotonicMillis)?.let { detail ->
                if (depth == 0) return detail
                return detail.copy(
                    failureDetails = JsonObject(
                        detail.failureDetails.orEmpty() + buildJsonObject {
                            put("exception_cause_depth", depth)
                            put("exception_wrapped", true)
                            put("exception_lineage", "TYPED_CAUSE_PRESERVED")
                        }
                    )
                )
            }
        }
        candidate = current.cause
    }
    return null
}

private fun providerExceptionDetailsDirect(error: Exception, partialOutput: Boolean, nowMillis: Long, monotonicMillis: Long): ErrorDetail? {
    if (error is dev.chungjungsoo.gptmobile.data.network.gateway.GatewayTurnRejected) {
        return ErrorDetail(
            message = error.reason.guidance,
            type = "local_admission",
            code = error.reason.code,
            retryable = false,
            failureDetails = error.details()
        )
    }
    if (error is RequestByteLimitException) {
        return ErrorDetail(
            message = requireNotNull(error.message),
            type = "local_admission",
            code = RequestByteBudget.CODE,
            retryable = false,
            failureDetails = JsonObject(
                RequestByteBudget.fields(error.budget, error.limit) + buildJsonObject {
                    put("code", RequestByteBudget.CODE)
                    put("provider_failure_code", RequestByteBudget.CODE)
                    put("failed_stage", "provider_admission")
                    put("provider_failure_stage", "ADMISSION")
                    put("failure_origin", "APPLICATION")
                    put("diagnostic_area", "PROVIDER")
                    put("diagnostic_capture_mode", "INCIDENT")
                    put("attempt_dispatch_state", "NOT_DISPATCHED")
                    put("request_replay_allowed", false)
                    put("payload_replan_allowed", true)
                    put("recovery_action", "REPLAN_REQUEST_BUDGET")
                }
            )
        )
    }
    toolEvidenceAdmissionFailure(error)?.let { return it }
    if (error is dev.chungjungsoo.gptmobile.data.github.GitHubRequestRejected && error.status == 0) {
        val cooldown = error.cause as? dev.chungjungsoo.gptmobile.data.github.GitHubCooldownActive
        if (cooldown != null) return providerExceptionDetails(cooldown, partialOutput, nowMillis, monotonicMillis)
    }
    if (error is dev.chungjungsoo.gptmobile.data.github.GitHubRequestRejected && error.status in setOf(403, 429)) {
        val code = (error.evidence?.get("code") as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        if (code in setOf("GITHUB_PRIMARY_RATE_LIMITED", "GITHUB_SECONDARY_RATE_LIMITED")) {
            return ErrorDetail(
                message = "GitHub rejected this request because of its rate limit. Wait for the recorded reset time or check GitHub's current rate-limit status before resuming. Preserve saved results and reconcile any uncertain operation before repeating it.",
                type = "github_rate_limit_response",
                code = code,
                retryable = false,
                failureDetails = buildJsonObject {
                    for (key in setOf("github_cooldown_resource", "github_cooldown_basis", "github_cooldown_delay_ms", "github_cooldown_deadline_ms", "github_cooldown_observed_at_ms", "github_cooldown_remaining_requests", "retry_after_ms")) {
                        error.evidence?.get(key)?.let { put(key, it) }
                    }
                    put("code", code)
                    put("diagnostic_area", "PROVIDER")
                    put("diagnostic_capture_mode", "INCIDENT")
                    put("failed_stage", "tool_execution")
                    put("provider_failure_code", code)
                    put("provider_failure_domain", "TOOL_EXECUTION")
                    put("failure_origin", "TOOL")
                    put("http_status", error.status)
                    put("retryable", false)
                    put("request_replay_allowed", false)
                    put("recovery_action", "RETRY_AFTER_BACKOFF")
                    // This GitHub response cannot establish the acceptance or
                    // replay state of earlier operations in the retained run.
                }
            )
        }
    }
    if (error is dev.chungjungsoo.gptmobile.data.github.GitHubCooldownActive) {
        return ErrorDetail(
            message = requireNotNull(error.message),
            type = "github_local_cooldown",
            code = error.errorCode,
            retryable = false,
            failureDetails = buildJsonObject {
                error.failureFields().forEach { (key, value) -> put(key, value) }
                put("code", error.errorCode)
                put("diagnostic_area", "PROVIDER")
                put("diagnostic_capture_mode", "INCIDENT")
                put("failed_stage", "repository_admission")
                put("provider_failure_stage", "ADMISSION")
                put("provider_failure_code", error.errorCode)
                put("failure_origin", "APPLICATION")
                put("retryable", false)
                put("request_replay_allowed", false)
                put("recovery_action", "RETRY_AFTER_BACKOFF")
                error.delayMillis.takeIf { it in 0L..86_400_000L }?.let { put("retry_after_ms", it) }
                // This guard describes a refused local check. Neither a fresh
                // collection nor partialOutput establishes earlier run dispatch,
                // remote acceptance, an HTTP status or authority to replay.
            }
        )
    }
    if (error is dev.chungjungsoo.gptmobile.data.context.GitHubProfileSelectionRejected) {
        return ErrorDetail(
            message = requireNotNull(error.message),
            type = "local_admission",
            code = error.errorCode,
            retryable = false,
            failureDetails = buildJsonObject {
                error.failureFields().forEach { (key, value) -> put(key, value) }
                put("code", error.errorCode)
                put("diagnostic_area", "PROVIDER")
                put("diagnostic_capture_mode", "INCIDENT")
                put("failed_stage", "provider_admission")
                put("provider_failure_stage", "ADMISSION")
                put("provider_failure_code", error.errorCode)
                put("failure_origin", "APPLICATION")
                put("retryable", false)
                put("request_replay_allowed", false)
                put("recovery_action", "RETRY_AFTER_CONFIGURATION_CHANGE")
                // A resumed run starts a fresh collection/fence. Neither this
                // rejection nor partialOutput establishes its earlier dispatch.
                // Do not emit attempt_dispatch_state either: the public context
                // currently promotes that alias into aggregate dispatch facts.
            }
        )
    }
    if (error is dev.chungjungsoo.gptmobile.data.agent.CombinedBudgetExceeded && !partialOutput) {
        return ErrorDetail(
            message = "The Combined turn could not admit another provider attempt within its saved limits.",
            type = "local_admission",
            code = "BUDGET_RESTRICTED",
            retryable = false,
            failureDetails = buildJsonObject {
                put("failed_stage", "provider_admission")
                put("attempt_dispatch_state", "NOT_DISPATCHED")
                put("request_replay_allowed", false)
                put("provider_local_budget_block", true)
            }
        )
    }
    if (error is dev.chungjungsoo.gptmobile.data.context.ConversationContextIncompleteException) {
        return ErrorDetail(
            message = requireNotNull(error.message),
            type = "local_admission",
            code = error.code,
            retryable = false,
            failureDetails = buildJsonObject {
                put("code", error.code)
                put("failed_stage", "planning")
                put("attempt_dispatch_state", "NOT_DISPATCHED")
                put("retryable", false)
                put("request_replay_allowed", false)
                put("recovery_action", "RESTORE_REQUESTED_CONVERSATION")
                put("partial_output_preserved", partialOutput)
                put("context_subject", error.manifest.subject)
                put("context_manifest_scope", if (error.sourcePreparationNotice == null) "PREPARED_REQUEST" else "SOURCE_PREPARATION")
                put("context_request_digest", error.manifest.requestDigest)
                put("context_missing_source", error.manifest.missingReferencedConversation)
                put("context_required_missing_count", error.manifest.missingRequiredTurnDigests.size)
                put("context_turn_count", error.manifest.rows.size)
                put("context_missing_turn_digests", kotlinx.serialization.json.JsonArray(error.manifest.missingRequiredTurnDigests.take(128).map(::JsonPrimitive)))
                put("context_missing_list_complete", error.manifest.missingRequiredTurnDigests.size <= 128)
                put("failure_origin", "APPLICATION")
            }
        )
    }
    if (error is dev.chungjungsoo.gptmobile.data.context.RequestCapacityException) {
        return ErrorDetail(
            message = requireNotNull(error.message),
            type = "local_admission",
            code = error.code,
            retryable = false,
            failureDetails = buildJsonObject {
                put("code", error.code)
                put("failed_stage", "provider_admission")
                put("attempt_dispatch_state", "NOT_DISPATCHED")
                put("retryable", false)
                put("request_replay_allowed", false)
                put("repair", "REPLAN_REQUEST_BUDGET")
                put("recovery_action", "REPLAN_REQUEST_BUDGET")
                put("prompt_tokens", error.promptTokens)
                put("safety_tokens", error.safetyTokens)
                error.outputTokens?.let { put("output_allowance", it) }
                error.capacityTokens?.let { put("capacity_tokens", it) }
                put("measurement", error.measurement.name)
                put("diagnostic_area", "PROVIDER")
                put("diagnostic_capture_mode", "INCIDENT")
                put("provider_failure_stage", "ADMISSION")
                put("provider_failure_code", error.code)
                put("failure_origin", "APPLICATION")
                put("admission_prompt_tokens", error.promptTokens)
                put("admission_safety_tokens", error.safetyTokens)
                error.outputTokens?.let { put("admission_output_tokens", it) }
                error.capacityTokens?.let { put("admission_capacity_tokens", it) }
                put("admission_measurement", error.measurement.name)
                error.planningToolResultReserveTokens?.let { put("admission_tool_result_reserve_tokens", it) }
                capacityAdmissionEvidence(error, monotonicMillis).forEach { (key, value) -> put(key, value) }
                error.budget?.let { budget ->
                    put("admission_tool_result_reserve_tokens", budget.toolResultReserveTokens)
                    put("admission_attachment_reserve_tokens", budget.attachmentReserveTokens)
                    put("admission_tool_schema_tokens", budget.components.firstOrNull { it.name == "tool_schemas" }?.tokens ?: 0)
                    budget.dominantComponent?.let {
                        val component = if (it.name == "attachment_reserve") "attachments" else it.name
                        put("admission_dominant_component", component)
                        put("admission_dominant_tokens", it.tokens)
                    }
                }
                put("partial_output_preserved", partialOutput)
                // A rejected continuation cannot prove that an earlier physical
                // request was unsent. Invocation accounting retains that history.
                if (!partialOutput) {
                    put("dispatched", false)
                    put("dispatch_state", "PRECHECK_REJECTED")
                    put("remote_acceptance", "NO")
                }
            }
        )
    }
    if (error is dev.chungjungsoo.gptmobile.data.github.GitHubRequestCircuit.Open) {
        return ErrorDetail(
            message = "GitHub is temporarily cooling down. Resume the saved request after the retry time.",
            type = "github_transport_admission",
            code = "GITHUB_CIRCUIT_OPEN",
            retryable = true,
            failureDetails = buildJsonObject {
                put("failed_stage", "repository_admission")
                put("attempt_dispatch_state", "NOT_DISPATCHED")
                put("retry_after_ms", error.retryAfterMs)
                put("retry_not_before_ms", nowMillis + error.retryAfterMs)
                put("partial_output_preserved", partialOutput)
                if (!partialOutput) {
                    put("dispatch_state", "PRECHECK_REJECTED")
                    put("dispatched", false)
                    put("remote_acceptance", "NO")
                }
            }
        )
    }
    if (error is dev.chungjungsoo.gptmobile.data.agent.GitHubToolContextBudgetException) {
        val failure = error.providerFailure()
        return ErrorDetail(
            message = failure.message,
            type = "local_admission",
            code = failure.errorCode,
            retryable = false,
            failureDetails = buildJsonObject {
                failure.failureDetails.orEmpty().forEach { (key, value) -> if (!partialOutput || key != "dispatched") put(key, value) }
                put("attempt_dispatch_state", "NOT_DISPATCHED")
                if (!partialOutput) {
                    put("dispatch_state", "PRECHECK_REJECTED")
                    put("remote_acceptance", "NO")
                }
                put("partial_output_preserved", partialOutput)
            }
        )
    }
    if (error is dev.chungjungsoo.gptmobile.data.github.GitHubReadValidation) {
        return ErrorDetail(
            message = error.message.orEmpty(),
            type = "github_read_validation",
            code = error.code,
            retryable = false,
            failureDetails = buildJsonObject {
                error.details.forEach { (key, value) ->
                    // A refused dependent read cannot establish that an earlier model
                    // request was unsent after its output has already been observed.
                    if (!partialOutput || key !in setOf("dispatched", "dispatch_state", "remote_acceptance")) put(key, value)
                }
                put("code", error.code)
                put("retryable", false)
                put("partial_output_preserved", partialOutput)
            }
        )
    }
    if (error is dev.chungjungsoo.gptmobile.data.network.gateway.GatewayCapabilityDiscoveryException) {
        return ErrorDetail(
            message = requireNotNull(error.message),
            type = "gateway_capability",
            code = error.code,
            retryable = false,
            failureDetails = dev.chungjungsoo.gptmobile.data.network.gateway.GatewayCapabilityFailureEvidence.failureDetails(error, partialOutput)
        )
    }
    if (error is dev.chungjungsoo.gptmobile.data.context.GatewayModelPreparationException) {
        return ErrorDetail(
            message = requireNotNull(error.message),
            type = "model_preparation",
            code = error.code,
            retryable = false,
            failureDetails = buildJsonObject {
                put("code", error.code)
                put("failed_stage", "model_preparation")
                put("attempt_dispatch_state", "NOT_DISPATCHED")
                put("retryable", false)
                put("partial_output_preserved", partialOutput)
                // This describes the dependent inference, never the model-load POST.
                if (!partialOutput) {
                    put("dispatched", false)
                    put("dispatch_state", "NOT_DISPATCHED")
                    put("remote_acceptance", "NO")
                }
                put("request_replay_allowed", false)
                put("logical_continuation_allowed", false)
                error.state.operationId?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,128}")) }?.let { put("operation_id", it) }
                error.state.transportCode?.takeIf { code -> NetworkFailureKind.entries.any { it.code == code } }?.let { put("transport_code", it) }
                error.state.observation?.safeReasonCode?.takeIf { it.matches(Regex("[A-Z][A-Z0-9_]{0,95}")) }?.let { put("reason_code", it) }
            }
        )
    }
    if (error is dev.chungjungsoo.gptmobile.data.github.GatewayAdmissionException) {
        val unsent = error.dispatchState == dev.chungjungsoo.gptmobile.data.github.GatewayAdmissionDispatchState.NOT_DISPATCHED
        val code = "GATEWAY_${error.reason.name}"
        return ErrorDetail(
            message = requireNotNull(error.message),
            type = "gateway_admission",
            code = code,
            retryable = false,
            failureDetails = buildJsonObject {
                put("code", code)
                put("failed_stage", if (error.phase == dev.chungjungsoo.gptmobile.data.github.GatewayAdmissionPhase.PRECHECK) "connection_preflight" else "gateway_recovery")
                put("attempt_dispatch_state", if (unsent) "NOT_DISPATCHED" else "UNKNOWN")
                if (error.preparationPost) put("preparation_exchange", "POST_OUTCOME_UNKNOWN")
                error.operationId?.let {
                    put("operation_id", it)
                    put("incident_id", it)
                }
                put("repair", error.repair.name)
                put("retryable", false)
                put("partial_output_preserved", partialOutput)
                error.httpStatus?.let { put("http_status", it) }
                // Only this preflight is known unsent. Earlier attempts and saved
                // command outcomes remain the invocation owner's responsibility.
            }
        )
    }
    if (error is dev.chungjungsoo.gptmobile.data.context.SelectedModelUnavailableException) {
        return ErrorDetail(
            message = requireNotNull(error.message),
            type = "local_admission",
            code = error.reason.name,
            retryable = false,
            failureDetails = buildJsonObject {
                put("code", error.reason.name)
                put("failed_stage", "provider_admission")
                put("attempt_dispatch_state", "NOT_DISPATCHED")
                put("retryable", false)
                put("partial_output_preserved", partialOutput)
                error.observation.failureFields().forEach { (name, value) -> put(name, value) }
            }
        )
    }
    if (error is dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityUnavailableException) {
        return ErrorDetail(
            message = requireNotNull(error.message),
            type = "local_admission",
            code = error.code,
            retryable = false,
            failureDetails = buildJsonObject {
                put("code", error.code)
                put("failed_stage", "provider_admission")
                put("attempt_dispatch_state", "NOT_DISPATCHED")
                put("retryable", false)
                put("repair", "CHECK_CONNECTION")
                put("partial_output_preserved", partialOutput)
                error.requested?.let { requested ->
                    put("reasoning_requested_mode", requested.name)
                    if (requested != dev.chungjungsoo.gptmobile.data.context.ReasoningMode.AUTO) {
                        put("reasoning_admission_basis", "NO_VERIFIED_CONTROL")
                        put("reasoning_control_state", error.gatewayFailure?.reasoningControlState ?: "UNVERIFIED")
                    }
                }
                if (error.gatewayFailure != null) put("reasoning_route_kind", "GATEWAY")
                put(
                    "reasoning_probe_observation",
                    when {
                        error.gatewayFailure != null -> "GATEWAY_OBSERVATION_AVAILABLE"
                        error.code == "REASONING_CAPABILITY_TIMEOUT" -> "DEADLINE_WITHOUT_GATEWAY_OBSERVATION"
                        else -> "NO_GATEWAY_OBSERVATION"
                    }
                )
                error.gatewayFailure?.failureFields()?.forEach { (name, value) -> put(name, value) }
                error.gatewayFailure?.reasoningFailureFields()?.forEach { (name, value) -> put(name, value) }
            }
        )
    }
    if (error is dev.chungjungsoo.gptmobile.data.context.ReasoningAdmissionException) {
        val code = "REASONING_${error.requested}_UNSUPPORTED"
        return ErrorDetail(
            message = requireNotNull(error.message),
            type = "local_admission",
            code = code,
            retryable = false,
            failureDetails = buildJsonObject {
                put("code", code)
                put("failed_stage", "provider_admission")
                put("attempt_dispatch_state", "NOT_DISPATCHED")
                put("retryable", false)
                put("reasoning_requested_mode", error.requested.name)
                put("reasoning_admission_basis", "NO_VERIFIED_CONTROL")
                put("reasoning_recovery_action", "CHOOSE_AUTO_OR_QUALIFIED_MODEL")
                error.gatewayRoute?.let { put("reasoning_route_kind", if (it) "GATEWAY" else "DIRECT") }
                error.gatewayObservation?.reasoningFailureFields()?.forEach { (name, value) -> put(name, value) }
                error.gatewayObservation?.modelState?.let { put("reasoning_model_state", it) }
                error.gatewayObservation?.reasoningControlState?.let { put("reasoning_control_state", it) }
                dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportContext.identifierHash("reasoning-template", error.templateRevision)
                    ?.let { put("reasoning_template_hash", it) }
                put("repair", "CHANGE_REASONING_SETTINGS")
                put("partial_output_preserved", partialOutput)
                // This exception qualifies this preflight only. Invocation accounting owns
                // the proof that every earlier physical attempt was also unsent.
            }
        )
    }
    if (error is dev.chungjungsoo.gptmobile.data.network.error.CircuitBreakerOpenException) {
        val classified = dev.chungjungsoo.gptmobile.data.network.error.ErrorClassification.classify(error)
        val gatewayUnknown = dev.chungjungsoo.gptmobile.data.agent.GatewayOutcomeRecovery.requiresReconciliation(error.message.orEmpty(), classified.errorCode)
        return ErrorDetail(
            message = if (gatewayUnknown) error.message ?: classified.userMessage else classified.userMessage,
            code = if (gatewayUnknown) "GATEWAY_OUTCOME_UNKNOWN" else "CIRCUIT_BREAKER_OPEN",
            retryable = false,
            failureDetails = when {
                gatewayUnknown -> buildJsonObject {
                    put("failed_stage", "gateway_dispatch")
                    put("outcome", "unknown")
                    put("replay_safe", false)
                }
                else -> error.failureDetails(partialOutput)
            }
        )
    }
    val httpFailure = error as? ProviderHttpFailure
    val http = httpFailure?.let { ProviderFailure.parse(it.status, retryAfterMillis = it.retryAfterMs) }
    val rateLimit = error as? FreeAiRateLimitException
    val free = error as? FreeProviderException
    val category = free?.category ?: rateLimit?.let(::freeFailureCategory)
    if (http == null && category == null) return null
    val localLimit = category in setOf(FreeFailureCategory.LOCAL_COOLDOWN_ACTIVE, FreeFailureCategory.LOCAL_ALLOWANCE_EXHAUSTED)
    val localBlock = rateLimit?.localBlock == true || free != null && localLimit || httpFailure?.beforeDispatch == true
    val responded = http != null && httpFailure?.beforeDispatch != true || rateLimit?.localBlock == false
    val retryAt = rateLimit?.retryAt ?: free?.providerLimit?.retryAt
    val observedHttpStatus = httpFailure?.takeUnless { it.beforeDispatch && it.consecutiveRejections == 0 }
        ?.let { it.observedHttpStatus?.takeIf { status -> status in 100..599 } ?: it.status }
    val observedRetryAt = httpFailure?.takeIf { it.retrySource != null }?.retryAtMillis
    val retryable = !partialOutput &&
        (
            http?.let { it.retryable && httpFailure?.waitRefusal == null }
                ?: (retryAt != null && (localLimit || category == FreeFailureCategory.PROVIDER_RATE_LIMITED))
            )
    val code = http?.status?.toString() ?: requireNotNull(category).name
    return ErrorDetail(
        message = http?.message() ?: error.message.orEmpty(),
        type = if (http != null) "http_error" else category?.name,
        code = code,
        retryable = retryable,
        providerLimit = free?.providerLimit?.takeIf { category in setOf(FreeFailureCategory.LOCAL_COOLDOWN_ACTIVE, FreeFailureCategory.LOCAL_ALLOWANCE_EXHAUSTED, FreeFailureCategory.PROVIDER_RATE_LIMITED) }?.let { decision ->
            if (partialOutput) decision.copy(knownNotAccepted = false, checkpointContinuationAllowed = false, gitHubCheckpoint = null, continuationPrefixDigest = null) else decision
        },
        failureDetails = buildJsonObject {
            put("code", code)
            put(
                "failed_stage",
                if (responded) {
                    "model_invocation"
                } else if (localBlock) {
                    "provider_admission"
                } else {
                    "stage_not_recorded"
                }
            )
            if (responded || localBlock) {
                put("dispatched", responded)
                put("dispatch_state", if (responded) "FAILED" else "PRECHECK_REJECTED")
            }
            (observedHttpStatus ?: rateLimit?.cooldown?.status)
                ?.let { put(if (responded) "http_status" else "originating_http_status", it) }
            if (responded && httpFailure?.status == 429 && httpFailure.cooldownScope?.removePrefix("provider:")?.matches(Regex("[a-f0-9]{64}")) == true) {
                put("provider_failure_kind", "RATE_LIMIT")
                put("provider_semantic_status", 429)
            }
            if (responded) safeProviderRequestIdentity(httpFailure?.serverRequestId)?.let { put("server_request_id", it) }
            rateLimit?.cooldown?.providerCode?.let { put(if (responded) "provider_code" else "originating_provider_code", it) }
            (http?.retryAfterMillis ?: retryAt?.let { ProviderRetryPolicy.remainingMillis(it, nowMillis) })?.let { put("retry_after_ms", it) }
            (retryAt ?: observedRetryAt)?.let { put("retry_at_ms", it) }
            httpFailure?.retrySource?.let { put("retry_source", it) }
            httpFailure?.limitSource?.let { put("provider_limit_source", it) }
            httpFailure?.cooldownScope?.removePrefix("provider:")?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }?.let { put("provider_cooldown_scope_hash", it) }
            httpFailure?.consecutiveRejections?.takeIf { it > 0 }?.let { put("consecutive_rejections", it) }
            httpFailure?.errorOrigin?.let { put("provider_error_origin", it) }
            httpFailure?.errorType?.let { put("provider_error_type", it) }
            httpFailure?.waitRefusal?.let { put("provider_wait_no_wait_reason", it.name) }
            put("retryable", retryable)
            put("partial_output_preserved", partialOutput)
        }
    )
}
