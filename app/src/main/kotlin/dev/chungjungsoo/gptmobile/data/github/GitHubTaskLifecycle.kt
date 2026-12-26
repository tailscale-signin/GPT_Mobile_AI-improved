package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Task state is persisted alongside its receipts, independently of a provider's terminal frame. */
internal object GitHubTaskLifecycle {
    enum class State { PLANNED, RUNNING, WAITING_FOR_APPROVAL, WAITING_FOR_USER, WAITING_FOR_MEMORY, WAITING_FOR_CONNECTION, REJECTED, BLOCKED, PARTIAL, FAILED, COMPLETED }

    private fun awaitingChoice(failure: ProviderEvent.Failed): Boolean =
        failure.errorCode == "GITHUB_CHOICE_PENDING" &&
            failure.failureDetails?.get("dispatched") != JsonPrimitive(true) &&
            failure.failureDetails?.get("requires_reconciliation") != JsonPrimitive(true)

    fun progress(failure: ProviderEvent.Failed?, receiptCount: Int): State = when {
        failure == null -> State.RUNNING
        failure.errorCode == "WAITING_FOR_APPROVAL" -> State.WAITING_FOR_APPROVAL
        awaitingChoice(failure) -> State.WAITING_FOR_USER
        failure.failureDetails?.get("recovery_state") == JsonPrimitive("WAITING_FOR_MEMORY") -> State.WAITING_FOR_MEMORY
        failure.taskOutcome == "REJECTED" || failure.errorCode == "APPROVAL_REJECTED" -> State.REJECTED
        failure.failureDetails?.get("recovery_state") == JsonPrimitive("WAITING_FOR_CONNECTION") -> State.WAITING_FOR_CONNECTION
        failure.taskOutcome in setOf("BLOCKED", "CONFIGURATION_INVALIDATED") -> State.BLOCKED
        failure.errorCode == "GITHUB_REVIEW_BLOCKED" || failure.errorCode == "REVIEW_INPUT_REQUIRED" -> State.BLOCKED
        ProfileFailureRecord.fromProvider(failure.message, failure.errorCode, failure.failureDetails).isTaskVerification -> State.PARTIAL
        !ProfileFailureRecord.fromProvider(failure.message, failure.errorCode, failure.failureDetails).retryAllowed -> State.BLOCKED
        receiptCount > 0 || failure.taskOutcome == "PARTIAL" -> State.PARTIAL
        else -> State.FAILED
    }

    fun terminal(verdict: JsonObject): State {
        val requested = (verdict["task_outcome"] as? JsonPrimitive)?.contentOrNull
        val checklist = verdict["acceptance_ledger"] as? JsonObject
        val original = verdict["original_failure"] as? JsonObject
        val waitingState = verdict["task_state"] ?: original?.get("task_state")?.takeIf { requested == "BLOCKED" }
        val requiresReconciliation = verdict["requires_reconciliation"] == JsonPrimitive(true) || original?.get("requires_reconciliation") == JsonPrimitive(true)
        return when {
            verdict["blocking_condition"] == JsonPrimitive("WAITING_FOR_APPROVAL") || verdict["task_state"] == JsonPrimitive("WAITING_FOR_APPROVAL") -> State.WAITING_FOR_APPROVAL
            requested == "REJECTED" || verdict["task_state"] == JsonPrimitive("REJECTED") -> State.REJECTED
            requested !in setOf("COMPLETED", "FAILED") && waitingState == JsonPrimitive("WAITING_FOR_USER") && !requiresReconciliation -> State.WAITING_FOR_USER
            requested !in setOf("COMPLETED", "FAILED") && waitingState == JsonPrimitive("WAITING_FOR_MEMORY") -> State.WAITING_FOR_MEMORY
            verdict["recovery_state"] == JsonPrimitive("WAITING_FOR_CONNECTION") -> State.WAITING_FOR_CONNECTION
            requested == "BLOCKED" || requested == "CONFIGURATION_INVALIDATED" -> State.BLOCKED
            requested == "COMPLETED" &&
                verdict["completion_verified"] == JsonPrimitive(true) &&
                verdict["response_delivered"] == JsonPrimitive(true) &&
                checklist?.get("completion_verified") == JsonPrimitive(true) &&
                verdict["evidence_retention_complete"] != JsonPrimitive(false) -> State.COMPLETED
            requested == "FAILED" -> State.FAILED
            else -> State.PARTIAL
        }
    }

    fun configurationInvalidated(policy: dev.chungjungsoo.gptmobile.data.context.DispatchPolicyChangedException): ProviderEvent.Failed = ProviderEvent.Failed(
        policy.message.orEmpty(),
        errorCode = "DISPATCH_POLICY_CHANGED",
        taskOutcome = "CONFIGURATION_INVALIDATED",
        failureDetails = buildJsonObject {
            if (policy.blockedStage == "delivery") {
                // Only a tool receipt can say whether the underlying request was dispatched.
                put("failed_stage", "delivery")
            } else {
                put("failed_stage", "provider_admission")
                put("dispatched", false)
            }
            put("recovery_action", dev.chungjungsoo.gptmobile.data.agent.ToolFailureMetadata.POLICY_RECOVERY)
            put("request_replay_allowed", false)
            put("changed_policy_fields", kotlinx.serialization.json.JsonArray(policy.fields.map(::JsonPrimitive)))
            put("resume_required", true)
            put("recovery", "Revalidate the selected profile, connection and grants, then resume from retained receipts. Reconcile uncertain writes before any mutation.")
        }
    )

    /** Keep the historical event identity separate from the report delivery's current execution. */
    internal fun originalFailureIdentity(verdict: JsonObject): JsonObject = buildJsonObject {
        val original = verdict["original_failure"] as? JsonObject ?: return@buildJsonObject
        val code = (original["code"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            ?.let(dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportCodes::known)
            ?.takeUnless { it == "CHAT_FAILED" }
        if (code != null) put("original_failure_code", code)
        val status = (original["http_status"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
        if (status != null && status in 100..599) put("original_http_status", status)
    }

    /** Retain only the current event's operational facts plus the delivered verdict's bounded diagnostics. */
    internal fun publicationFailureDetails(verdict: JsonObject, current: ProviderEvent.Failed): JsonObject {
        val effective = GitHubEffectiveRecovery.resolve(verdict)
        val cause = GitHubCausalFailure.retained(verdict[GitHubCausalFailure.KEY] as? JsonObject)
            ?: GitHubCausalFailure.capture(verdict)
        return JsonObject(
            GitHubAcceptanceReportDiagnostics.fields(verdict, retainedReport = true) +
                originalFailureIdentity(verdict) + current.failureDetails.orEmpty() + buildJsonObject {
                    put("effective_recovery", effective.json())
                    put("recovery_action", effective.action)
                    put("resume_allowed", effective.continueWork)
                    put("logical_continuation_allowed", effective.continueWork)
                    put("user_verification_retry_allowed", effective.verificationOnly)
                    put("request_replay_allowed", false)
                    cause?.let { put(GitHubCausalFailure.KEY, it) }
                }
        )
    }

    /** Use this exact delivered verdict for fresh and retained reports; never borrow another run. */
    fun acceptanceFailureDetails(verdict: JsonObject, automaticContinuations: Int? = null, retainedReport: Boolean = false): JsonObject = buildJsonObject {
        val originalFailure = verdict["original_failure"] as? JsonObject
        val ledger = verdict["execution_ledger"] as? JsonObject
        val unresolved = (ledger?.get("unresolved_remote_outcomes") as? JsonPrimitive)?.intOrNull?.let { it > 0 } == true
        val extractionCode = (verdict["failure_code"] as? JsonPrimitive)?.contentOrNull
        val extractionFailure = (verdict["verification_failure"] as? JsonObject)?.takeIf { it["failed_stage"] == JsonPrimitive("claim_extraction") }
        if (originalFailure == null) {
            put(
                "failed_stage",
                when {
                    unresolved -> "tool_reconciliation"
                    extractionFailure != null || extractionCode?.startsWith("GITHUB_EXTRACTION_") == true -> "claim_extraction"
                    else -> "acceptance_verification"
                }
            )
        } else {
            // A saved primary cause remains primary. Historical attempt flags do
            // not describe this retained report's current local delivery.
            listOf("failed_stage", "review_stage")
                .forEach { key -> originalFailure[key]?.let { put(key, it) } }
        }
        if (originalFailure == null && !unresolved && extractionFailure != null) {
            extractionFailure["code"]?.let { put("failure_code", it) }
            // The extraction owns these observations. A prior generation or tool
            // receipt cannot supply its attempt facts, nor can saved-report delivery.
            if (!retainedReport) {
                listOf(
                    "invocation_id", "provider_error_code", "provider_kind", "http_status", "retry_after_ms",
                    "dispatched", "retryable", "remote_acceptance", "requires_reconciliation", "resume_allowed",
                    "automatic_retry_allowed", "request_replay_allowed", "logical_continuation_allowed", "cause_types"
                ).forEach { key -> extractionFailure[key]?.let { put(key, it) } }
            }
        }
        extractionFailure?.get("batch")?.let { put("extraction_batch", it) }
        val extractionReason = ((extractionFailure?.get("code") as? JsonPrimitive)?.contentOrNull ?: extractionCode)
            ?.takeIf {
                it in setOf(
                    "GITHUB_EXTRACTION_OUTPUT_LIMIT",
                    "GITHUB_EXTRACTION_INVALID_RESPONSE",
                    "GITHUB_EXTRACTION_TIMEOUT",
                    "GITHUB_EXTRACTION_UNAVAILABLE",
                    "GITHUB_EXTRACTION_FAILED",
                    "GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED",
                    "GITHUB_EXTRACTION_REPAIR_STATE_INVALID",
                    "GITHUB_EXTRACTION_INPUT_LIMIT"
                )
            }
        if (originalFailure == null && !unresolved) extractionReason?.let { put("reason_code", it) }
        listOf("extraction_batches_completed", "extraction_batches_total").forEach { key -> verdict[key]?.let { put(key, it) } }
        val stop = verdict["stop_reason"] as? JsonObject
        put("stop_reason", originalFailure?.get("stop_reason") ?: stop?.get("code") ?: originalFailure?.get("code") ?: JsonPrimitive("UNVERIFIED_ACCEPTANCE_CRITERIA"))
        stop?.let { put("acceptance_stop", it) }
        originalFailure?.get("stall_recovery")?.let { put("stall_recovery", it) }
        val domain = originalFailure?.get("failure_domain") ?: verdict["failure_domain"]
        if (domain != null || originalFailure == null) put("failure_domain", domain ?: JsonPrimitive("APPLICATION_VERIFICATION"))
        val extractionRecovery = extractionFailure?.get("recovery_action").takeIf { originalFailure == null && !unresolved }
        val recovery = if (unresolved) JsonPrimitive("RECONCILE_REMOTE_OUTCOME") else originalFailure?.get("recovery_action") ?: originalFailure?.get("next_action") ?: extractionRecovery ?: stop?.get("recovery_action") ?: ledger?.get("recovery")
        if (recovery != null) put("recorded_recovery_action", recovery)
        val effective = GitHubEffectiveRecovery.resolve(verdict)
        // The acceptance wrapper must not erase a recorded primary transport cause.
        // A cooldown is a recovery observation, not evidence of another dispatch.
        originalFailureIdentity(verdict).forEach { (key, value) -> put(key, value) }
        effective.retryAtMillis?.let { put("retry_not_before_ms", it) }
        (GitHubCausalFailure.retained(verdict[GitHubCausalFailure.KEY] as? JsonObject) ?: GitHubCausalFailure.capture(verdict))?.let { put(GitHubCausalFailure.KEY, it) }
        put("effective_recovery", effective.json())
        put("recovery_action", effective.action)
        put("resume_allowed", effective.continueWork)
        put("user_verification_retry_allowed", effective.verificationOnly)
        put("logical_continuation_allowed", effective.continueWork)
        put("request_replay_allowed", false)
        verdict["retryable_without_new_input"]?.let { put("retryable_without_new_input", it) }
        automaticContinuations?.let { put("automatic_continuations", it) }
        dev.chungjungsoo.gptmobile.data.agent.GitHubNoOutputProgress.retainedDetails(originalFailure)?.let { put("output_progress", it) }
        originalFailure?.get("delivery_state")?.takeIf { it in setOf(JsonPrimitive("PARTIAL_DRAFT"), JsonPrimitive("NO_VISIBLE_ANSWER")) }?.let { put("delivery_state", it) }
        listOf("required_criteria", "verified_criteria", "remaining_criteria").forEach { key -> ledger?.get(key)?.let { put(key, it) } }
        GitHubAcceptanceReportDiagnostics.fields(verdict, retainedReport).forEach { (key, value) -> put(key, value) }
    }

    /** Absence is explicitly unknown; prior tool dispatch does not prove review dispatch. */
    fun failureMetadata(failure: ProviderEvent.Failed): JsonObject {
        val classification = ProfileFailureRecord.fromProvider(failure.message, failure.errorCode, failure.failureDetails)
        val details = failure.failureDetails.orEmpty()
        val review = failure.errorCode?.startsWith("GITHUB_REVIEW_") == true || classification.phase == "answer_review" || details["review_stage"] == JsonPrimitive("answer_review")
        val outcome = buildJsonObject {
            put("schema", "github.failure-outcome.v1")
            put("failure_code", failure.errorCode ?: classification.category)
            if (failure.errorCode in dev.chungjungsoo.gptmobile.data.agent.ProviderRecoveryFailure.CODES) {
                put("current_failure_code", failure.errorCode)
                dev.chungjungsoo.gptmobile.data.agent.ProviderRecoveryFailure.retainedDetails(failure.failureDetails)?.let { put("latest_recovery_failure", it) }
            }
            put("failure_domain", if (classification.isTaskVerification) "TASK_VERIFICATION" else "EXECUTION")
            put("failure_scope", "CURRENT_STAGE")
            if (classification.isTaskVerification) put("continuation_required", true)
            put("failed_stage", details["failed_stage"] ?: JsonPrimitive(if (review) "answer_review" else classification.phase.ifBlank { "stage_not_recorded" }))
            if (review) put("review_stage", "answer_review")
            details["dispatched"]?.let { put("failed_stage_dispatched", it) }
                ?: classification.dispatched?.let { put("failed_stage_dispatched", it) }
            put("retryable_without_new_input", details["retryable_without_new_input"] != JsonPrimitive(false) && failure.taskOutcome !in setOf("BLOCKED", "CONFIGURATION_INVALIDATED") && classification.retryAllowed)
            put("remote_acceptance", classification.remoteAcceptance.name)
            put("remote_acceptance_scope", "CURRENT_STAGE_ONLY_PRIOR_RECEIPTS_UNCHANGED")
            classification.serverRequestId?.let { put("server_request_id", it) }
            classification.generationCompleted?.let { put("generation_completed", it) }
            classification.requestReplayAllowed?.let { put("request_replay_allowed", it) }
            if (classification.causeTypes.isNotEmpty()) put("cause_types", kotlinx.serialization.json.JsonArray(classification.causeTypes.map(::JsonPrimitive)))
            if (failure.errorCode == "WAITING_FOR_APPROVAL") {
                put("user_input_required", true)
                put("blocking_condition", "WAITING_FOR_APPROVAL")
            }
            if (awaitingChoice(failure)) {
                put("task_state", "WAITING_FOR_USER")
                put("user_input_required", true)
                put("recovery_action", "ANSWER_SAVED_CHOICE")
            }
            details["task_state"]?.takeIf {
                it == JsonPrimitive("WAITING_FOR_MEMORY") || (it == JsonPrimitive("WAITING_FOR_USER") && awaitingChoice(failure))
            }?.let { put("task_state", it) }
            details["recovery_state"]?.let { put("recovery_state", it) }
            details["pending_approvals"]?.let { put("pending_approvals", it) }
            details["changed_policy_fields"]?.let { put("changed_policy_fields", it) }
            details["resume_required"]?.let { put("resume_required", it) }
            details["missing_requirements"]?.let { put("missing_requirements", it) }
            details["corrective_actions"]?.let { put("corrective_actions", it) }
            classification.outputProgress?.let { put("output_progress", it) }
            details["delivery_state"]?.takeIf { it in setOf(JsonPrimitive("PARTIAL_DRAFT"), JsonPrimitive("NO_VISIBLE_ANSWER")) }?.let { put("delivery_state", it) }
            listOf(
                "stop_reason", "stall_recovery", "next_action", "resume_allowed", "resume_kind", "user_input_required", "requires_reconciliation",
                "automatic_retry_allowed", "user_resumable", "resume_requires_changed_input_or_configuration",
                "effective_recovery", "recovery_action", "recorded_recovery_action", "logical_continuation_allowed", "user_verification_retry_allowed",
                "pending_invocation_fingerprints", "continuations_used", "continuation_limit", "rounds_used", "round_limit",
                "tool_calls_used", "tool_call_limit", "tool_calls_remaining", "execution_state"
            ).forEach { key -> details[key]?.let { put(key, it) } }
            if (failure.errorCode == "OUTPUT_CONTINUATION_PENDING_TOOLS") {
                put("execution_state", "WAITING_FOR_RECEIPT_RECONCILIATION")
                put("next_action", "RECONCILE_TOOL_RECEIPTS")
                put("resume_allowed", false)
                put("retryable_without_new_input", false)
            }
        }
        return JsonObject(outcome + ("failure_outcome" to outcome))
    }
}
