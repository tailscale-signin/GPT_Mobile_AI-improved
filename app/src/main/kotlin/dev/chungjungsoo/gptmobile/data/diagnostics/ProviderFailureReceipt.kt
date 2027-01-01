package dev.chungjungsoo.gptmobile.data.diagnostics

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringPrerequisites
import dev.chungjungsoo.gptmobile.data.github.GatewayInputRejectionDetails
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayResponseMetadata
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

@Serializable
enum class ProviderFailureStage { ADMISSION, ENGINEERING_GUARD, GENERATION, CONTINUATION, REVIEW_COMPATIBILITY, ANSWER_REVIEW, CLAIM_VERIFICATION, DELIVERY }

@Serializable
enum class ProviderResponseFormat { TEXT, GITHUB_REVIEW_V1, CLAIM_JSON }

@Serializable
enum class ProviderFinishCategory { STOP, TOOL_CALLS, LENGTH, CONTENT_FILTER, OTHER, UNKNOWN }

@Serializable
enum class FailureDomain { PROVIDER, APPROVAL, APPLICATION_VERIFICATION, TOOL_EXECUTION, UNKNOWN }

private val ProviderEvent.Failed.localBudgetRefusal: Boolean
    get() = errorCode == "BUDGET_RESTRICTED" && failureDetails?.get("provider_local_budget_block") == JsonPrimitive(true)

/** Private journal evidence for one invocation. Unknown settings never inherit another call's data. */
@Serializable
data class ProviderInvocationEvidence(
    val role: String?,
    val configured: Int?,
    val requested: Int?,
    val providerCeiling: Int?,
    val admitted: Int?,
    val serialized: Int?,
    val limitObservation: String?,
    val disableReasoningRequested: Boolean?,
    val disableReasoningTransmitted: Boolean?,
    val controlTransmitted: Boolean?,
    val visibleBytes: Long,
    val reasoningBytes: Long,
    val toolChoice: String?,
    val toolCount: Int?,
    val toolCatalogSha256: String?,
    val lastProposedOperationSha256: String?
) {
    internal fun valid(): Boolean =
        (role == null || role in roles) &&
            listOfNotNull(configured, requested, providerCeiling, admitted, serialized).all { it >= 0 } &&
            (limitObservation == null || limitObservation in limits) &&
            visibleBytes in 0L..16_000_001L &&
            reasoningBytes in 0L..16_000_001L &&
            (toolChoice == null || toolChoice in choices) &&
            (toolCount == null || toolCount in 0..512) &&
            listOfNotNull(toolCatalogSha256, lastProposedOperationSha256).all { hash.matches(it) }

    companion object {
        private val hash = Regex("[a-f0-9]{64}")
        private val roles = setOf(
            "primary", "delegate", "contributor", "synthesis", "github-review", "github-review-repair",
            "github-output-continuation", "github-visible-output-continuation", "github-evidence-resume",
            "github-recovery-read", "github-recovery-consult", "github-read-replan", "github-claim-extraction",
            "github-final-explanation", "github-progress-summary", "github-evidence-repair"
        )
        private val limits = setOf("SERIALIZATION_REDUCTION", "PROVIDER_CEILING_MATCH", "ADMISSION_REDUCTION", "REQUEST_REDUCTION", "PROFILE_MATCH", "UNATTRIBUTED")
        private val choices = setOf("NONE", "AUTO", "REQUIRED", "SPECIFIC", "OMITTED", "UNKNOWN")

        // A proposed call is not a dispatch. Do not retain a raw name or arguments.
        internal fun operationHash(call: ProviderEvent.ToolCall): String? {
            val action = (call.arguments["action"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
            if (action.length > 128 || call.name.length > 160) return null
            val family = call.name.substringBefore("__").lowercase()
            return researchHash("provider.proposal.v1|$family|" + action.trim().lowercase())
        }

        internal fun observe(
            role: String,
            settings: ProviderEvent.RequestConfigured?,
            details: JsonObject?,
            visibleBytes: Long,
            reasoningBytes: Long,
            lastProposedOperationSha256: String?
        ): ProviderInvocationEvidence {
            val configured = settings?.configuredProfileOutputTokens?.takeIf { it >= 0 }
            val requested = settings?.requestedOutputTokens?.takeIf { it >= 0 }
            val ceiling = settings?.providerOutputCeiling?.takeIf { it > 0 }
            val admitted = settings?.effectiveOutputTokens?.takeIf { it >= 0 }
            val serialized = settings?.serializedOutputTokens?.takeIf { it >= 0 }
            val effective = serialized ?: admitted
            // Report only observable differences. Equal caps do not prove who set a limit.
            val observation = when {
                effective == null -> null
                serialized != null && admitted != null && serialized < admitted -> "SERIALIZATION_REDUCTION"
                effective == ceiling && requested != null && requested > effective -> "PROVIDER_CEILING_MATCH"
                requested != null && effective < requested -> "ADMISSION_REDUCTION"
                effective == requested && configured != null && effective < configured -> "REQUEST_REDUCTION"
                effective == configured -> "PROFILE_MATCH"
                else -> "UNATTRIBUTED"
            }
            val control = settings?.reasoningControlReceipt
            val rejected = details?.takeIf { it["provider_tool_rejection"] == JsonPrimitive("TOOL_USE_FAILED") }
            fun field(key: String) = (rejected?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            return ProviderInvocationEvidence(
                role.takeIf { it in roles }, configured, requested, ceiling, admitted, serialized, observation,
                control?.disableRequested, control?.transmitsDisable, control?.let { !it.transmittedControl.isNullOrBlank() },
                visibleBytes, reasoningBytes, field("rejected_tool_choice")?.takeIf { it in choices },
                (rejected?.get("rejected_tool_count") as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it in 0..512 },
                field("rejected_tool_catalog_sha256")?.takeIf(hash::matches), lastProposedOperationSha256
            )
        }
    }
}

/** Fixed fields only: no prompt, endpoint, token, raw model/profile name or exception text. */
@Serializable
data class ProviderFailureReceipt(
    val stage: ProviderFailureStage,
    val provider: String,
    val profileHash: String,
    val modelHash: String,
    val responseFormat: ProviderResponseFormat,
    val errorCode: String,
    val finishReason: ProviderFinishCategory,
    val httpStatus: Int? = null,
    val outputLimitReached: Boolean = false,
    val transportComplete: Boolean = false,
    val outputTokens: Int? = null,
    val reasoningTokens: Int? = null,
    val dispatched: Boolean? = null,
    val remoteAcceptance: dev.chungjungsoo.gptmobile.data.agent.RemoteRequestAcceptance = dev.chungjungsoo.gptmobile.data.agent.RemoteRequestAcceptance.UNKNOWN,
    val generationCompleted: Boolean? = null,
    val requestReplayAllowed: Boolean? = null,
    val logicalContinuationAllowed: Boolean? = null,
    val serverRequestId: String? = null,
    val generationId: String? = null,
    val causeTypes: List<String> = emptyList(),
    val failureDomain: FailureDomain = FailureDomain.UNKNOWN,
    val invocationId: String? = null,
    val usageInvocationId: String? = null,
    val outputTokenSource: String? = null,
    val causeStage: String? = null,
    val gatewayAttemptEvidence: JsonObject? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val engineeringRejection: JsonObject? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val recoveryAction: String? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val privacyReasonCode: String? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val privacyStatus: String? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val privacyDispatchOutcome: String? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val configurationHash: String? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val invocationEvidence: ProviderInvocationEvidence? = null
) {
    internal fun valid(): Boolean = provider in setOf("OPENAI", "ANTHROPIC", "GOOGLE", "GROQ", "OPENROUTER", "OLLAMA", "CUSTOM", "LITERT_LM", "LLAMA", "FREE", "NVIDIA") &&
        listOf(profileHash, modelHash).all { it.matches(Regex("[a-f0-9]{64}")) } &&
        (configurationHash == null || configurationHash.matches(Regex("[a-f0-9]{64}"))) &&
        (invocationEvidence == null || invocationId != null && invocationEvidence.valid()) &&
        errorCode in ERROR_CODES &&
        (httpStatus == null || httpStatus in 100..599) &&
        (outputTokens == null || outputTokens >= 0) &&
        (reasoningTokens == null || reasoningTokens >= 0) &&
        (gatewayAttemptEvidence == null || dev.chungjungsoo.gptmobile.data.accounting.GatewayRecoveryEvidence.fromRecovery(gatewayAttemptEvidence) == gatewayAttemptEvidence) &&
        (engineeringRejection == null || errorCode == "ENGINEERING_STATE_OR_INPUT_CHANGED" && GatewayInputRejectionDetails.retained(engineeringRejection) == engineeringRejection) &&
        (recoveryAction == null || recoveryAction == GatewayEngineeringPrerequisites.recoveryAction(errorCode)) &&
        (privacyReasonCode == null || errorCode == PrivacyFailureEvidence.CODE && privacyReasonCode in PrivacyFailureEvidence.reasonCodes) &&
        (privacyStatus == null || errorCode == PrivacyFailureEvidence.CODE && privacyStatus in PrivacyFailureEvidence.statuses) &&
        (privacyDispatchOutcome == null || errorCode == PrivacyFinalRequestFailureEvidence.CODE && privacyDispatchOutcome in PrivacyFinalRequestFailureEvidence.outcomes && stage == ProviderFailureStage.ADMISSION && failureDomain == FailureDomain.APPLICATION_VERIFICATION && requestReplayAllowed == false && logicalContinuationAllowed == false) &&
        listOfNotNull(invocationId, usageInvocationId).all { it.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")) } &&
        (outputTokenSource == null || safeUsageSource(outputTokenSource) != null) &&
        listOfNotNull(serverRequestId, generationId).all { dev.chungjungsoo.gptmobile.data.network.safeProviderRequestIdentity(it) != null } &&
        causeTypes.size <= 16 &&
        causeTypes.all { it.length <= 160 && it.matches(Regex("[A-Za-z0-9_.$]+")) }

    companion object {
        private fun safeUsageSource(value: String?): String? = value?.takeIf {
            it in setOf("provider_reported", "runtime_reported", "gateway_reported", "mixed_reported", "gateway_reported_partial", "estimated", "unavailable") || it.matches(Regex("(?:provider|runtime|gateway|mixed)_reported_(?:initial|interim)"))
        }

        internal val REQUIRED_TOOL_CODES = setOf(
            "REQUIRED_TOOL_ACQUISITION_PENDING",
            "REQUIRED_TOOL_ACQUISITION_TIMED_OUT",
            "REQUIRED_TOOL_ACQUISITION_FAILED",
            "REQUIRED_TOOL_CAPABILITY_UNAVAILABLE",
            "REQUIRED_TOOL_EXECUTOR_UNAVAILABLE",
            "REQUIRED_TOOL_SCHEMA_UNAVAILABLE",
            "REQUIRED_TOOL_AMBIGUOUS_CONFIGURATION",
            "REQUIRED_TOOL_AUTHORIZATION_REQUIRED"
        )

        // Provider error strings are untrusted content, even when they look like an enum.
        private val ERROR_CODES = setOf(
            "PROVIDER_PAYLOAD_ERROR",
            "ANSWER_REQUEST_UNSATISFIED", "ANSWER_REWRITE_UNAVAILABLE", "ANSWER_REWRITE_REQUESTED_TOOLS",
            "MODEL_PREPARATION_INCOMPLETE", "MODEL_PREPARATION_REJECTED", "MODEL_PREPARATION_STORAGE_UNAVAILABLE", "MODEL_PREPARATION_CONNECTION_FAILED",
            "UNCLASSIFIED_PROVIDER_FAILURE", "BUDGET_RESTRICTED", "HTTP_ERROR", "TRANSPORT_ERROR", "OUTPUT_LIMIT", "CONTEXT_CAPACITY_EXCEEDED",
            "LOCAL_STORAGE_FAILURE", "LOCAL_SERVICE_UNREACHABLE", "GATEWAY_OUTCOME_UNKNOWN", "TIMEOUT_OUTCOME_UNKNOWN", "RUN_DEADLINE_REACHED",
            "DISPATCH_POLICY_CHANGED", "SAVED_EVIDENCE_REVOKED", "REPLAY_EVIDENCE_REQUIRED", "NOT_DISPATCHED",
            "GITHUB_REVIEW_INCOMPATIBLE", "GITHUB_REVIEW_INVALID_VERDICT", "GITHUB_REVIEW_INDETERMINATE",
            "GITHUB_REVIEW_REQUIRED", "GITHUB_REVIEW_BLOCKED", "GITHUB_REVIEW_UNAVAILABLE", "GITHUB_REVIEW_CAPACITY",
            "GITHUB_REVIEW_BUDGET_EXHAUSTED",
            "GITHUB_CIRCUIT_OPEN", "GITHUB_COOLDOWN_ACTIVE", "GITHUB_PRIMARY_RATE_LIMITED", "GITHUB_SECONDARY_RATE_LIMITED", "GITHUB_PROFILE_LOCKED", "GITHUB_EVIDENCE_REQUIRED", "GITHUB_EVIDENCE_RETENTION_INCOMPLETE",
            "GITHUB_EXTRACTION_TIMEOUT", "GITHUB_EXTRACTION_INVALID_RESPONSE", "GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED", "GITHUB_EXTRACTION_REPAIR_STATE_INVALID", "GITHUB_EXTRACTION_INPUT_LIMIT", "GITHUB_EXTRACTION_UNAVAILABLE", "GITHUB_EXTRACTION_FAILED", "GITHUB_EXTRACTION_OUTPUT_LIMIT",
            "GITHUB_TOOL_CONTEXT_BUDGET", "GITHUB_OPERATION_BLOCKED", "GITHUB_RUN_INTERRUPTED", "GITHUB_TASK_INCOMPLETE", "GITHUB_TASK_IDENTITY_CHANGED", "GITHUB_UNEXPECTED_RESPONSE", "GITHUB_VERIFICATION_INTERNAL_ERROR",
            "OUTPUT_CONTINUATION_BUDGET_EXHAUSTED", "OUTPUT_CONTINUATION_DISABLED", "OUTPUT_CONTINUATION_NO_PROGRESS",
            "OUTPUT_CONTINUATION_PENDING_TOOLS", "OUTPUT_CONTINUATION_UNAVAILABLE", "OUTPUT_PROTOCOL_INVALID",
            "INVALID_ARGUMENTS", "TOOL_OUTCOME_UNKNOWN", "TOOL_PROTOCOL_INVALID_FRAME", "CLIENT_TOOL_RESULTS_REQUIRED", "TOOL_UNAVAILABLE", "FINAL_RESPONSE_REQUIRED",
            "WAITING_FOR_APPROVAL", "PROVIDER_INVOCATION_FAILED", "INCOMPLETE_PROVIDER_STREAM", "ENGINEERING_STATE_OR_INPUT_CHANGED", "REVIEW_INPUT_REQUIRED", PrivacyFailureEvidence.CODE, PrivacyFinalRequestFailureEvidence.CODE
        ) + REQUIRED_TOOL_CODES + ExecutionCompletionDiagnostics.codes + GatewayEngineeringPrerequisites.codes + dev.chungjungsoo.gptmobile.data.agent.ProviderRecoveryFailure.CODES +
            dev.chungjungsoo.gptmobile.data.context.RequestCapacityException.CODES + setOf(dev.chungjungsoo.gptmobile.data.network.RequestByteBudget.CODE) +
            dev.chungjungsoo.gptmobile.data.network.error.ProviderContractFailure.codes +
            dev.chungjungsoo.gptmobile.data.network.NetworkFailureKind.entries.map { it.code } +
            dev.chungjungsoo.gptmobile.data.github.GatewayAdmissionReason.entries.map { "GATEWAY_${it.name}" }

        fun from(profile: PlatformV2, role: String, failure: ProviderEvent.Failed, usage: ProviderEvent.Usage? = null): ProviderFailureReceipt {
            val status = ((failure.failureDetails?.get("http_status") as? JsonPrimitive)?.intOrNull ?: failure.errorCode?.toIntOrNull())?.takeIf { it in 100..599 }
            val code = failure.errorCode?.uppercase(java.util.Locale.ROOT)?.takeIf { it in ERROR_CODES } ?: if (status != null && status >= 400) "HTTP_ERROR" else "UNCLASSIFIED_PROVIDER_FAILURE"
            val failedStage = (failure.failureDetails?.get("failed_stage") as? JsonPrimitive)?.content
            val reviewStage = (failure.failureDetails?.get("review_stage") as? JsonPrimitive)?.content
            val applicationGuard = code in setOf("WORKSPACE_EVIDENCE_CONFLICT", "GITHUB_REVIEW_COMPARISON_REQUIRED")
            val comparisonPrerequisite = failedStage == "review_comparison"
            val classified = dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord.fromProvider(failure.message, failure.errorCode, failure.failureDetails)
            val requiredToolAdmission = code in REQUIRED_TOOL_CODES && failedStage in setOf("tool_readiness", "tool_admission")
            // The classifier may infer NO from a local readiness phase. An explicit
            // positive or uncertain earlier observation remains authoritative.
            val observedToolAcceptance = if (requiredToolAdmission) {
                when (failure.failureDetails?.get("remote_acceptance")) {
                    JsonPrimitive("YES"), JsonPrimitive("ACCEPTED") -> dev.chungjungsoo.gptmobile.data.agent.RemoteRequestAcceptance.YES
                    JsonPrimitive("UNKNOWN") -> dev.chungjungsoo.gptmobile.data.agent.RemoteRequestAcceptance.UNKNOWN
                    else -> null
                }
            } else {
                null
            }
            val requiredToolOutcomeUncertain = requiredToolAdmission &&
                (
                    observedToolAcceptance == dev.chungjungsoo.gptmobile.data.agent.RemoteRequestAcceptance.UNKNOWN ||
                        classified.category in setOf("GATEWAY_OUTCOME_UNKNOWN", "TOOL_OUTCOME_UNKNOWN") ||
                        (failure.failureDetails?.get("dispatch_state") as? JsonPrimitive)?.contentOrNull?.uppercase(java.util.Locale.ROOT) in setOf("UNKNOWN", "UNKNOWN_OUTCOME") ||
                        failure.failureDetails?.get("requires_reconciliation") == JsonPrimitive(true) ||
                        failure.failureDetails?.get("command_outcome_unknown") == JsonPrimitive(true)
                    )
            // A rejected local schema/admission step is not a provider failure.
            // Require typed negative dispatch evidence and retain any positive
            // or uncertain earlier transport observation without relabelling it.
            val requiredToolAdmissionRejected = requiredToolAdmission &&
                !requiredToolOutcomeUncertain &&
                observedToolAcceptance == null &&
                failure.failureDetails?.get("dispatched") == JsonPrimitive(false) &&
                classified.dispatched == false &&
                classified.remoteAcceptance != dev.chungjungsoo.gptmobile.data.agent.RemoteRequestAcceptance.YES &&
                classified.httpRequestDispatched != true &&
                classified.upstreamInferenceDispatched != true &&
                classified.dispatchState != "DISPATCHED"
            val privacyFinalOutcome = PrivacyFinalRequestFailureEvidence.observedOutcome(failure.errorCode, failure.failureDetails)
            val privacyFinalUnsent = privacyFinalOutcome != null && classified.dispatched == false && classified.remoteAcceptance == dev.chungjungsoo.gptmobile.data.agent.RemoteRequestAcceptance.NO
            val localReservationRejected = code == "LOCAL_STORAGE_FAILURE" &&
                failedStage == "local_reservation" &&
                failure.failureDetails["failure_origin"] == JsonPrimitive("APPLICATION") &&
                classified.dispatched == false &&
                classified.remoteAcceptance == dev.chungjungsoo.gptmobile.data.agent.RemoteRequestAcceptance.NO &&
                classified.httpRequestDispatched != true &&
                classified.upstreamInferenceDispatched != true &&
                classified.dispatchState !in setOf("DISPATCHED", "UNKNOWN", "UNKNOWN_OUTCOME") &&
                failure.failureDetails["requires_reconciliation"] != JsonPrimitive(true) &&
                status == null
            val noProviderUsage = applicationGuard || comparisonPrerequisite || privacyFinalUnsent || requiredToolAdmissionRejected || localReservationRejected
            val invocationId = failure.invocationId ?: classified.invocationId
            val matchingUsage = usage?.takeUnless { failure.localBudgetRefusal || noProviderUsage }?.takeIf {
                if (invocationId != null || it.invocationId != null) invocationId != null && invocationId == it.invocationId else role != "github-delivery"
            }
            val retainedUsage = dev.chungjungsoo.gptmobile.data.accounting.GatewayRecoveryUsage.from(failure.failureDetails)?.event(invocationId)?.takeUnless { noProviderUsage }
            // A finish-only stream frame cannot hide usage already attached to
            // this failure. Never fill it from another invocation's last frame.
            val correlatedUsage = matchingUsage?.copy(
                inputTokens = matchingUsage.inputTokens ?: retainedUsage?.inputTokens,
                outputTokens = matchingUsage.outputTokens ?: retainedUsage?.outputTokens,
                inputSource = if (matchingUsage.inputTokens == null && retainedUsage?.inputTokens != null) retainedUsage.inputSource else matchingUsage.inputSource,
                outputSource = if (matchingUsage.outputTokens == null && retainedUsage?.outputTokens != null) retainedUsage.outputSource else matchingUsage.outputSource
            ) ?: retainedUsage
            val attemptEvidence = dev.chungjungsoo.gptmobile.data.accounting.GatewayRecoveryEvidence.fromDetails(failure.failureDetails)
                ?: dev.chungjungsoo.gptmobile.data.accounting.GatewayRecoveryEvidence.fromRecovery(correlatedUsage?.gatewayRecovery)
            val profileSelectionRejected = code == "GITHUB_PROFILE_LOCKED" &&
                failedStage == "provider_admission" &&
                classified.category !in setOf(dev.chungjungsoo.gptmobile.data.agent.GatewayOutcomeRecovery.ERROR_CODE, "TOOL_OUTCOME_UNKNOWN")
            val githubCooldownActive = code == "GITHUB_COOLDOWN_ACTIVE" &&
                failedStage == "repository_admission" &&
                classified.category !in setOf(dev.chungjungsoo.gptmobile.data.agent.GatewayOutcomeRecovery.ERROR_CODE, "TOOL_OUTCOME_UNKNOWN")
            val githubRateResponse = code in setOf("GITHUB_PRIMARY_RATE_LIMITED", "GITHUB_SECONDARY_RATE_LIMITED") &&
                failedStage == "tool_execution" &&
                status in setOf(403, 429) &&
                classified.category !in setOf(dev.chungjungsoo.gptmobile.data.agent.GatewayOutcomeRecovery.ERROR_CODE, "TOOL_OUTCOME_UNKNOWN")
            val capacityAdmissionRejected = (code in dev.chungjungsoo.gptmobile.data.context.RequestCapacityException.CODES || code == dev.chungjungsoo.gptmobile.data.network.RequestByteBudget.CODE) &&
                failedStage == "provider_admission" &&
                classified.category !in setOf(dev.chungjungsoo.gptmobile.data.agent.GatewayOutcomeRecovery.ERROR_CODE, "TOOL_OUTCOME_UNKNOWN")
            val privacyAdmissionRejected = code == PrivacyFailureEvidence.CODE && failedStage == "provider_admission"
            val stage = when {
                localReservationRejected -> ProviderFailureStage.ADMISSION
                applicationGuard || comparisonPrerequisite -> ProviderFailureStage.ENGINEERING_GUARD
                code == PrivacyFinalRequestFailureEvidence.CODE -> if (privacyFinalOutcome != null) ProviderFailureStage.ADMISSION else ProviderFailureStage.GENERATION
                // The failed preparation stage does not establish whether prior
                // work in this run was dispatched or has an uncertain outcome.
                profileSelectionRejected || githubCooldownActive || capacityAdmissionRejected || privacyAdmissionRejected || failure.localBudgetRefusal || requiredToolAdmissionRejected -> ProviderFailureStage.ADMISSION
                classified.isUserInputRequired || classified.isEngineeringSetup || code == "GITHUB_TASK_IDENTITY_CHANGED" || code.startsWith("MODEL_PREPARATION_") -> ProviderFailureStage.ADMISSION
                code == "ENGINEERING_STATE_OR_INPUT_CHANGED" && failedStage in setOf("request_validation", "provider_admission", "binding_admission", "message_admission", "conversation_admission", "execution_admission") -> ProviderFailureStage.ADMISSION
                code == "ENGINEERING_STATE_OR_INPUT_CHANGED" -> ProviderFailureStage.ENGINEERING_GUARD
                classified.dispatched == false && failedStage in setOf("provider_admission", "connection_preflight", "backend_admission", "request_validation", "message_admission", "conversation_admission") -> ProviderFailureStage.ADMISSION
                failedStage in setOf("tool_continuation", "tool_reconciliation") || code == "OUTPUT_CONTINUATION_PENDING_TOOLS" -> ProviderFailureStage.CONTINUATION
                dev.chungjungsoo.gptmobile.data.github.GitHubReviewCompatibility.isPreflightRole(role) || role.endsWith("-preflight") || reviewStage == "review_compatibility" || failedStage == "review_compatibility" || code == "GITHUB_REVIEW_INCOMPATIBLE" -> ProviderFailureStage.REVIEW_COMPATIBILITY
                role.startsWith("github-review") || reviewStage == "answer_review" || failedStage == "answer_review" || code.startsWith("GITHUB_REVIEW_") -> ProviderFailureStage.ANSWER_REVIEW
                failedStage in setOf("gateway_recovery", "delivery") -> ProviderFailureStage.DELIVERY
                role == "github-claim-extraction" || code.startsWith("GITHUB_EVIDENCE_") || code.startsWith("GITHUB_EXTRACTION_") || code == "GITHUB_VERIFICATION_INTERNAL_ERROR" -> ProviderFailureStage.CLAIM_VERIFICATION
                "continuation" in role -> ProviderFailureStage.CONTINUATION
                role == "github-delivery" -> ProviderFailureStage.DELIVERY
                else -> ProviderFailureStage.GENERATION
            }
            val finish = when (correlatedUsage?.finishReason?.lowercase() ?: dev.chungjungsoo.gptmobile.data.accounting.GatewayRecoveryEvidence.finishReason(attemptEvidence)) {
                null -> ProviderFinishCategory.UNKNOWN
                "stop", "end_turn" -> ProviderFinishCategory.STOP
                "tool_calls", "tool_use" -> ProviderFinishCategory.TOOL_CALLS
                "length", "max_tokens", "output_limit" -> ProviderFinishCategory.LENGTH
                "content_filter" -> ProviderFinishCategory.CONTENT_FILTER
                else -> ProviderFinishCategory.OTHER
            }
            return ProviderFailureReceipt(
                stage, profile.compatibleType.name, researchHash(profile.uid), researchHash(profile.model),
                when {
                    code in IssueReportCodes.answerValidationCauses -> ProviderResponseFormat.TEXT
                    stage in setOf(ProviderFailureStage.REVIEW_COMPATIBILITY, ProviderFailureStage.ANSWER_REVIEW) && !role.endsWith("repair") -> ProviderResponseFormat.GITHUB_REVIEW_V1
                    stage == ProviderFailureStage.CLAIM_VERIFICATION -> ProviderResponseFormat.CLAIM_JSON
                    else -> ProviderResponseFormat.TEXT
                },
                code, finish,
                status,
                finish == ProviderFinishCategory.LENGTH || code in setOf("OUTPUT_LIMIT", "OUTPUT_CONTINUATION_BUDGET_EXHAUSTED", "COMPLETION_REPAIR_BUDGET_EXHAUSTED") || dev.chungjungsoo.gptmobile.data.agent.tool.isProviderOutputLimitFailure(failure.message),
                failure.transportComplete, correlatedUsage?.outputTokens?.takeIf { it >= 0 }, correlatedUsage?.reasoningTokens?.takeIf { it >= 0 },
                dispatched = classified.dispatched,
                remoteAcceptance = observedToolAcceptance ?: if (requiredToolOutcomeUncertain && classified.remoteAcceptance == dev.chungjungsoo.gptmobile.data.agent.RemoteRequestAcceptance.NO) {
                    dev.chungjungsoo.gptmobile.data.agent.RemoteRequestAcceptance.UNKNOWN
                } else {
                    classified.remoteAcceptance
                },
                generationCompleted = classified.generationCompleted,
                requestReplayAllowed = if (requiredToolOutcomeUncertain) false else classified.requestReplayAllowed,
                logicalContinuationAllowed = if (localReservationRejected || requiredToolOutcomeUncertain || code == PrivacyFinalRequestFailureEvidence.CODE || classified.category in setOf("GATEWAY_OUTCOME_UNKNOWN", "TOOL_OUTCOME_UNKNOWN") || failure.failureDetails?.get("requires_reconciliation") == JsonPrimitive(true)) {
                    false
                } else {
                    (failure.failureDetails?.get("logical_continuation_allowed") as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
                },
                serverRequestId = classified.serverRequestId,
                generationId = dev.chungjungsoo.gptmobile.data.network.safeProviderRequestIdentity((failure.failureDetails?.get("generation_id") as? JsonPrimitive)?.contentOrNull),
                causeTypes = classified.causeTypes,
                failureDomain = when {
                    applicationGuard || localReservationRejected -> FailureDomain.APPLICATION_VERIFICATION
                    comparisonPrerequisite -> if (code == "REVIEW_INPUT_REQUIRED") FailureDomain.APPLICATION_VERIFICATION else FailureDomain.TOOL_EXECUTION
                    code == PrivacyFinalRequestFailureEvidence.CODE -> if (privacyFinalOutcome != null) FailureDomain.APPLICATION_VERIFICATION else FailureDomain.UNKNOWN
                    profileSelectionRejected || githubCooldownActive || code == PrivacyFailureEvidence.CODE || failure.localBudgetRefusal || requiredToolAdmissionRejected -> FailureDomain.APPLICATION_VERIFICATION
                    githubRateResponse -> FailureDomain.TOOL_EXECUTION
                    classified.isUserInputRequired || classified.isEngineeringSetup || code == "ENGINEERING_STATE_OR_INPUT_CHANGED" || code.startsWith("MODEL_PREPARATION_") -> FailureDomain.APPLICATION_VERIFICATION
                    code == "WAITING_FOR_APPROVAL" || failedStage == "approval" -> FailureDomain.APPROVAL
                    code in setOf("WORKSPACE_EVIDENCE_CONFLICT", "GITHUB_TASK_INCOMPLETE", "GITHUB_TASK_IDENTITY_CHANGED", "GITHUB_VERIFICATION_INTERNAL_ERROR", "ANSWER_REQUEST_UNSATISFIED", "ANSWER_REWRITE_UNAVAILABLE", "ANSWER_REWRITE_REQUESTED_TOOLS") || failedStage == "acceptance_verification" -> FailureDomain.APPLICATION_VERIFICATION
                    code in dev.chungjungsoo.gptmobile.data.agent.ProviderRecoveryFailure.CODES -> FailureDomain.APPLICATION_VERIFICATION
                    code in setOf("RECONCILIATION_REQUIRED", "TOOL_OUTCOME_UNKNOWN", "INVALID_ARGUMENTS", "TOOL_PROTOCOL_INVALID_FRAME", "TOOL_UNAVAILABLE", "GITHUB_OPERATION_BLOCKED") -> FailureDomain.TOOL_EXECUTION
                    invocationId != null || status != null || code in dev.chungjungsoo.gptmobile.data.context.RequestCapacityException.CODES || code in setOf("TRANSPORT_ERROR", "OUTPUT_LIMIT", "INCOMPLETE_PROVIDER_STREAM", "PROVIDER_INVOCATION_FAILED") -> FailureDomain.PROVIDER
                    else -> FailureDomain.UNKNOWN
                },
                invocationId = invocationId,
                usageInvocationId = correlatedUsage?.invocationId,
                outputTokenSource = correlatedUsage?.let { safeUsageSource(it.outputSource) ?: "unavailable" },
                causeStage = classified.phase.takeUnless { it.isBlank() || it == "stage_not_recorded" },
                gatewayAttemptEvidence = attemptEvidence,
                engineeringRejection = classified.engineeringRejection,
                recoveryAction = GatewayEngineeringPrerequisites.recoveryAction(code),
                privacyReasonCode = PrivacyFailureEvidence.reason(failure.failureDetails?.get("privacy_reason_code")).takeIf { code == PrivacyFailureEvidence.CODE },
                privacyStatus = PrivacyFailureEvidence.status(failure.failureDetails?.get("privacy_status")).takeIf { code == PrivacyFailureEvidence.CODE },
                privacyDispatchOutcome = privacyFinalOutcome,
                configurationHash = ProviderConfigurationIdentity.capture(profile)
            )
        }
    }
}

/** Preserve a minimal failure receipt independently of optional verbose request snapshots. */
internal fun withProviderFailureReceipts(delegate: AgentProviderSession, runId: String, profile: PlatformV2, role: String): AgentProviderSession =
    object : AgentProviderSession by delegate {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
            val owner = currentCoroutineContext()[RequestDispatchContext]?.takeIf { it.diagnosticRunId == runId }
            val invocationId = owner?.diagnosticInvocationId
            var configured: ProviderEvent.RequestConfigured? = null
            var usage: ProviderEvent.Usage? = null
            var metadata: GatewayResponseMetadata? = null
            var lastProposal: String? = null
            var visibleBytes = 0L
            var reasoningBytes = 0L
            delegate.streamRound(tools, exchanges).collect { event ->
                when (event) {
                    is ProviderEvent.RequestConfigured -> if (event.invocationId == null || event.invocationId == invocationId) {
                        // Mode/runtime observations are sparse. Keep the owning
                        // request's observed caps until that owner changes them.
                        configured = event.copy(
                            configuredProfileOutputTokens = event.configuredProfileOutputTokens ?: configured?.configuredProfileOutputTokens,
                            requestedOutputTokens = event.requestedOutputTokens ?: configured?.requestedOutputTokens,
                            providerOutputCeiling = event.providerOutputCeiling ?: configured?.providerOutputCeiling,
                            reasoningControlReceipt = event.reasoningControlReceipt ?: configured?.reasoningControlReceipt,
                            effectiveOutputTokens = event.effectiveOutputTokens ?: configured?.effectiveOutputTokens,
                            serializedOutputTokens = event.serializedOutputTokens ?: configured?.serializedOutputTokens
                        )
                    }
                    is ProviderEvent.ToolCall -> lastProposal = ProviderInvocationEvidence.operationHash(event)
                    is ProviderEvent.GatewayMetadataCaptured -> metadata = event.metadata
                    is ProviderEvent.TextDelta -> visibleBytes = (visibleBytes + event.text.toByteArray(Charsets.UTF_8).size).coerceAtMost(16_000_001L)
                    is ProviderEvent.ThinkingDelta -> reasoningBytes = (reasoningBytes + event.text.toByteArray(Charsets.UTF_8).size).coerceAtMost(16_000_001L)
                    else -> Unit
                }
                if (event is ProviderEvent.Usage) {
                    val observedId = event.invocationId ?: invocationId
                    val prior = usage?.takeIf { it.invocationId == observedId }
                    usage = event.copy(
                        invocationId = observedId,
                        inputTokens = event.inputTokens ?: prior?.inputTokens,
                        outputTokens = event.outputTokens ?: prior?.outputTokens,
                        inputSource = if (event.inputTokens == null && prior?.inputTokens != null) prior.inputSource else event.inputSource,
                        outputSource = if (event.outputTokens == null && prior?.outputTokens != null) prior.outputSource else event.outputSource,
                        reasoningTokens = event.reasoningTokens ?: prior?.reasoningTokens,
                        finishReason = event.finishReason ?: prior?.finishReason,
                        gatewayRecovery = event.gatewayRecovery ?: prior?.gatewayRecovery,
                        providerResponseTiming = event.providerResponseTiming ?: prior?.providerResponseTiming
                    )
                }
                if (event is ProviderEvent.Failed) {
                    val retainedInvocationId = (event.failureDetails?.get("invocation_id") as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                        ?.takeIf { it.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")) }
                    val identifiedFailure = event.copy(invocationId = event.invocationId ?: retainedInvocationId ?: invocationId.takeUnless { role == "github-delivery" })
                    val ownsStream = role != "github-delivery" && invocationId != null && identifiedFailure.invocationId == invocationId && !identifiedFailure.localBudgetRefusal
                    val ownedFailure = if (ownsStream) observedFailure(identifiedFailure, usage, metadata) else identifiedFailure
                    val original = ProviderFailureReceipt.from(profile, role, ownedFailure, usage)
                    val receipt = if (ownsStream && original.invocationId == invocationId && original.failureDomain == FailureDomain.PROVIDER) {
                        original.copy(invocationEvidence = ProviderInvocationEvidence.observe(role, configured, ownedFailure.failureDetails, visibleBytes, reasoningBytes, lastProposal))
                    } else {
                        original
                    }
                    RunDiagnostics.journal?.record(runId, RunDiagnosticKind.FAILURE_RECEIPT, invocationId = receipt.invocationId, successful = false, providerFailure = receipt)
                    // Delivery can wrap review, extraction, approval or a retained verdict. It
                    // cannot replace the original producer's profile or borrow its last usage.
                    if (role != "github-delivery" && (receipt.failureDomain == FailureDomain.PROVIDER || receipt.errorCode in setOf(PrivacyFailureEvidence.CODE, PrivacyFinalRequestFailureEvidence.CODE) || event.failureDetails?.get("provider_local_budget_block") == JsonPrimitive(true)) && (invocationId == null || receipt.invocationId == invocationId) && event.failureDetails?.get("diagnostic_area") == null) {
                        val fields = ProviderFailureReport.fields(
                            runId,
                            ownedFailure,
                            receipt,
                            configured = configured.takeIf { ownsStream },
                            usage = usage.takeUnless { identifiedFailure.localBudgetRefusal },
                            visibleBytes = visibleBytes.takeIf { ownsStream },
                            reasoningBytes = reasoningBytes.takeIf { ownsStream },
                            metadata = metadata.takeIf { ownsStream }
                        )
                        val retained = if (receipt.errorCode == PrivacyFinalRequestFailureEvidence.CODE) {
                            ownedFailure.failureDetails.orEmpty() - PrivacyFinalRequestFailureEvidence.FIELD
                        } else {
                            ownedFailure.failureDetails.orEmpty()
                        }
                        emit(ownedFailure.copy(failureDetails = JsonObject(retained + fields)))
                        return@collect
                    }
                    emit(ownedFailure)
                    return@collect
                }
                emit(event)
            }
        }
    }

/** Local observations from the owning stream supplement absent facts, never a foreign failure. */
private fun observedFailure(failure: ProviderEvent.Failed, usage: ProviderEvent.Usage?, metadata: GatewayResponseMetadata?): ProviderEvent.Failed {
    val timing = usage?.takeIf { failure.invocationId != null && it.invocationId == failure.invocationId }?.providerResponseTiming
    val requestId = dev.chungjungsoo.gptmobile.data.network.safeProviderRequestIdentity(timing?.serverRequestId)
        ?: metadata?.takeIf { it.transportVerified }?.requestId?.let { dev.chungjungsoo.gptmobile.data.network.safeProviderRequestIdentity(it) }
    val status = timing?.httpStatus?.takeIf { it in 100..599 }
    val retained = failure.failureDetails.orEmpty()
    val observed = buildJsonObject {
        status?.let { put("http_status", it) }
        if (status != null || requestId != null) put("dispatched", true)
        when {
            status in 200..299 -> put("remote_acceptance", "YES")
            status in 400..499 && retained["requires_reconciliation"] != JsonPrimitive(true) -> put("remote_acceptance", "NO")
        }
        requestId?.let { put("server_request_id", it) }
        dev.chungjungsoo.gptmobile.data.network.safeProviderRequestIdentity(timing?.generationId)?.let { put("generation_id", it) }
    }
    if (observed.isEmpty()) return failure
    // Header acceptance does not establish generation or transport completion.
    val merged = if (failure.errorCode == PrivacyFinalRequestFailureEvidence.CODE) {
        buildJsonObject {
            retained.forEach { (key, value) -> put(key, value) }
            // Actual owning-stream headers can prove earlier work was sent.
            observed.forEach { (key, value) -> put(key, value) }
            // A last rejected attempt cannot negate an earlier accepted or
            // uncertain operation in this same invocation. Positive headers
            // remain useful even when completion is still unknown.
            if (observed["remote_acceptance"] == JsonPrimitive("NO")) {
                retained["remote_acceptance"]
                    ?.takeIf { it in setOf(JsonPrimitive("UNKNOWN"), JsonPrimitive("YES"), JsonPrimitive("ACCEPTED")) }
                    ?.let { put("remote_acceptance", it) }
            }
        }
    } else {
        // Other failures keep their existing explicit upstream precedence.
        JsonObject(observed + retained)
    }
    return failure.copy(failureDetails = merged)
}
