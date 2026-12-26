package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** One derived decision for task recovery. A provider checkpoint never grants mutation replay. */
internal object GitHubEffectiveRecovery {
    enum class Kind { NONE, CONTINUE_WORK, VERIFY_SAVED_RESULTS, WAIT_FOR_PROVIDER, REFRESH_AUTHORITY, RECONCILE_REMOTE_OUTCOME, REVIEW_APPROVAL, INSPECT_FAILURE }

    data class Decision(val kind: Kind, val action: String, val label: String, val retryAtMillis: Long? = null) {
        val verificationOnly: Boolean get() = kind == Kind.VERIFY_SAVED_RESULTS
        val continueWork: Boolean get() = kind == Kind.CONTINUE_WORK

        fun json(): JsonObject = buildJsonObject {
            put("schema", "github.effective-recovery.v1")
            put("kind", kind.name)
            put("action", action)
            put("verification_only", verificationOnly)
            put("resume_allowed", continueWork)
            put("user_verification_retry_allowed", verificationOnly)
            put("request_replay_allowed", false)
            retryAtMillis?.let { put("retry_not_before_ms", it) }
        }
    }

    fun resolve(report: JsonObject): Decision {
        val ledger = report["execution_ledger"] as? JsonObject
        val original = (report["original_failure"] as? JsonObject) ?: (report["blocked_reason"] as? JsonObject)
        val failure = report["verification_failure"] as? JsonObject
        val gatewayFailure = (original ?: failure ?: report)["failure_classification"]
        val gatewayClassification = GitHubCausalFailure.gatewayClassification(gatewayFailure as? JsonObject)
        val recoveryAttempt = (report["latest_recovery_failure"] as? JsonObject)
            ?: failure?.takeIf { it["failure_origin"] == JsonPrimitive("local_recovery") }
            ?: original?.takeIf { it["failure_origin"] == JsonPrimitive("local_recovery") }
        val currentRecoveryCode = report.text("current_failure_code").ifBlank { recoveryAttempt.text("recovery_code").ifBlank { recoveryAttempt.text("code") } }.ifBlank { report.text("failure_code") }
            .takeIf { it in dev.chungjungsoo.gptmobile.data.agent.ProviderRecoveryFailure.CODES }
        val layers = listOfNotNull(report, ledger, original, failure, recoveryAttempt)
        val code = original.text("code").ifBlank { original.text("error_code") }.ifBlank { report.text("original_failure_code") }.ifBlank { report.text("failure_code") }.ifBlank { report.text("error_code") }.ifBlank { report.text("errorCode") }.ifBlank { report.text("reason_code") }.ifBlank { failure.text("code") }.ifBlank { failure.text("error_code") }
        val codeCandidates = listOf(
            original.text("code"),
            original.text("error_code"),
            report.text("original_failure_code"),
            report.text("failure_code"),
            report.text("error_code"),
            report.text("errorCode"),
            report.text("reason_code"),
            failure.text("code"),
            failure.text("error_code"),
            failure.text("reason_code")
        ).filter(String::isNotBlank)
        // Final synthesis may wrap a typed transport failure in a generic incomplete-task verdict.
        // Only a current typed cause can select transport recovery; never infer one from prose.
        val transportCode = code.takeIf { it in GitHubTransportRecovery.codes }
            ?: codeCandidates.firstOrNull { it in GitHubTransportRecovery.codes }.takeIf { code == "GITHUB_TASK_INCOMPLETE" }
        val gatewayTaskAction = GatewayEngineeringPrerequisites.taskRecoveryAction(code)
            ?: codeCandidates.firstNotNullOfOrNull(GatewayEngineeringPrerequisites::taskRecoveryAction).takeIf { code == "GITHUB_TASK_INCOMPLETE" }
        val blockedExtractionAction = (listOf(report.text("current_failure_code"), report.text("failure_code"), report.text("reason_code"), failure.text("code")) + codeCandidates)
            .firstNotNullOfOrNull(blockedExtractionActions::get)
        val rejectedPlanAction = if (original == null) {
            when (GitHubAcceptancePublicationEvidence.fields(report).text("acceptance_extraction_observation")) {
                "PLAN_INPUT_LIMIT", "PLAN_LIMIT_CHANGED" -> "UPDATE_EXTRACTION_INPUT_CAPACITY"
                "PLAN_BATCH_LIMIT" -> "REVIEW_EXTRACTION_CONTRACT_BEFORE_NEW_ATTEMPT"
                else -> null
            }
        } else {
            null
        }
        val stop = report["stop_reason"] as? JsonObject
        val revisionInvalidated = stop.text("code") == "REVISION_CONTEXT_INVALIDATED"
        val primaryFailure = GitHubExecutionLedger.hasPrimaryFailure(report)
        val action = sequenceOf(
            original.text("recovery_action"),
            original.text("next_action"),
            // The execution ledger has already reconciled the current failure
            // with pending/rejected approvals. Older presentation actions cannot
            // replace that failure's next stage.
            if (primaryFailure) ledger.text("recovery") else "",
            if (original == null) failure.text("recovery_action") else "",
            report.text("recovery_action"),
            report.text("recorded_recovery_action"),
            original.text("recorded_recovery_action"),
            stop.text("recovery_action"),
            ledger.text("recovery")
        )
            .firstOrNull(String::isNotBlank).orEmpty()
        fun anyTrue(key: String) = layers.any { it[key] == JsonPrimitive(true) }
        fun anyFalse(key: String) = layers.any { it[key] == JsonPrimitive(false) }
        val retryAt = layers.mapNotNull { (it["retry_not_before_ms"] as? JsonPrimitive)?.longOrNull }.filter { it > 0 }.maxOrNull()
        val pendingApproval = layers.any { (it["pending_approvals"] as? JsonArray)?.isNotEmpty() == true } ||
            code == "WAITING_FOR_APPROVAL" ||
            report.text("recovery_action") == "WAITING_FOR_APPROVAL" ||
            action == "WAITING_FOR_APPROVAL"
        val completedClaimExtractionRepair =
            codeCandidates.any { it in setOf("GITHUB_EXTRACTION_OUTPUT_LIMIT", "OUTPUT_LIMIT") } &&
                action in setOf("RESUME_THIS_BATCH_WITH_A_SMALLER_CLAIM_LIMIT", "RESUME_SAVED_BATCH_WITH_SMALLER_CLAIM_LIMIT") &&
                layers.any { it.text("stage").equals("claim_extraction", ignoreCase = true) || it.text("failed_stage").equals("claim_extraction", ignoreCase = true) } &&
                (anyTrue("transport_complete") || anyTrue("generation_completed")) &&
                layers.any { it.text("remote_acceptance").equals("YES", ignoreCase = true) || it.text("remote_acceptance").equals("ACCEPTED", ignoreCase = true) } &&
                (anyTrue("evidence_retention_complete") || layers.any { (it["batch"] as? JsonObject)?.isNotEmpty() == true || (it["extraction_batch"] as? JsonObject)?.isNotEmpty() == true }) &&
                !anyFalse("automatic_retry_allowed")
        val verifiedCompletion = report["completion_verified"] == JsonPrimitive(true) &&
            report["response_delivered"] == JsonPrimitive(true) &&
            !pendingApproval &&
            !anyFalse("evidence_retention_complete") &&
            !anyTrue("user_input_required") &&
            report.text("task_outcome") !in setOf("PARTIAL", "BLOCKED", "REJECTED", "WAITING_PROVIDER_LIMIT", "WAITING_FOR_CONNECTION") &&
            (ledger == null || ledger.text("requested_task") == "VERIFIED_COMPLETE")
        val capacityBlocked = report.text("current_failure_code") == "CONTEXT_CAPACITY_EXCEEDED" &&
            report["resume_allowed"] == JsonPrimitive(false) &&
            (report["output_checkpoint"] as? JsonObject)?.let { output ->
                output["state"] == JsonPrimitive("BLOCKED_CONTEXT_CAPACITY") &&
                    output["task_binding"] == report["binding"]
            } == true
        // Configuration-gated GitHub admission needs an authority review, not a
        // verifier retry or a generic provider failure. Keep this scoped to the
        // recorded GitHub stage; unrelated provider configuration errors differ.
        val blockedGitHubAdmission = report.text("task_outcome") == "BLOCKED" &&
            action == "RETRY_AFTER_CONFIGURATION_CHANGE" &&
            (original.text("failed_stage").ifBlank { report.text("failed_stage") }) in setOf("tool_readiness", "tool_admission")
        val admissionCode = if (code == "GITHUB_TASK_INCOMPLETE" && report.text("task_outcome") == "BLOCKED") {
            report.text("current_failure_code").ifBlank { report.text("failure_code") }
        } else {
            code
        }
        return when {
            (ledger?.get("unresolved_remote_outcomes") as? JsonPrimitive)?.longOrNull?.let { it > 0 } == true ||
                anyTrue("requires_reconciliation") ||
                (gatewayFailure as? JsonObject)?.get("requires_reconciliation") == JsonPrimitive(true) ||
                action == "RECONCILE_REMOTE_OUTCOME" ||
                code in GitHubCausalFailure.uncertainOutcomeCodes ->
                Decision(Kind.RECONCILE_REMOTE_OUTCOME, "RECONCILE_REMOTE_OUTCOME", "Review uncertain write")
            blockedGitHubAdmission ||
                report["task_outcome"] == JsonPrimitive("CONFIGURATION_INVALIDATED") ||
                gatewayClassification.text("category") in setOf("AUTHENTICATION", "AUTHORIZATION") ||
                code in setOf("DISPATCH_POLICY_CHANGED", "PERMISSION_REVOKED", "PERMISSION_DENIED", "AUTH_REQUIRED", "AUTH_FAILED", "AUTH_FAILURE") ||
                action in setOf("RESTORE_AUTHORIZED_CONFIGURATION", "REFRESH_CHANGED_AUTHORITY") ->
                Decision(Kind.REFRESH_AUTHORITY, "RESTORE_AUTHORIZED_CONFIGURATION", "Review changed authority")
            // A current checklist stop can outlive an earlier resumable failure.
            // Keep its time-grant boundary through recovery projection as well.
            original.text("stop_reason") == "ACCEPTED_TASK_DEADLINE_REACHED" ||
                stop.text("code") == "ACCEPTED_TASK_DEADLINE_REACHED" ||
                dev.chungjungsoo.gptmobile.data.agent.GitHubNextActionPolicy.admissionStop(report) == "AUTHORIZE_NEW_TIME_WINDOW" ->
                Decision(Kind.INSPECT_FAILURE, "AUTHORIZE_NEW_TIME_WINDOW", "Authorize a new execution window")
            pendingApproval && (!primaryFailure || revisionInvalidated) -> Decision(Kind.REVIEW_APPROVAL, "WAITING_FOR_APPROVAL", "Review approval")
            currentRecoveryCode != null && !completedClaimExtractionRepair ->
                if (currentRecoveryCode == "PROVIDER_WAIT_OUTCOME_UNKNOWN") Decision(Kind.RECONCILE_REMOTE_OUTCOME, "RECONCILE_REMOTE_OUTCOME", "Review uncertain write") else inspection(recoveryAttempt.text("next_action").ifBlank { "REVIEW_SAVED_RECOVERY" })
            capacityBlocked -> inspection("CHANGE_CONTEXT_PLAN")
            // An immutable suite cannot resume against a new revision. A generic
            // original acceptance failure must not override its cleanup/restart
            // boundary or promote saved observations into current qualification.
            revisionInvalidated -> Decision(Kind.INSPECT_FAILURE, "CLEANUP_THEN_START_NEW_REVISION_LOCKED_SUITE", "Clean up owned fixtures and start a new suite at the current revision")
            // Durable completion supersedes a retained provider cooldown. Current
            // authority, approval and uncertain-outcome blockers above still win.
            verifiedCompletion -> Decision(Kind.NONE, "NONE", "Completed")
            // Use the current blocked failure, not arbitrary older verification
            // failures. Typed prerequisites never grant provider replay.
            admissionCode == "PRIVACY_CONFIGURATION" ->
                Decision(Kind.INSPECT_FAILURE, "RETRY_AFTER_CONFIGURATION_CHANGE", "Review the selected provider's privacy configuration")
            admissionCode == "REPOSITORY_TARGET_UNVERIFIED" ->
                Decision(Kind.INSPECT_FAILURE, "CHANGE_REPOSITORY", "Verify the authorized repository and branch")
            admissionCode == "CONTEXT_CAPACITY_EXCEEDED" ->
                Decision(Kind.INSPECT_FAILURE, "CHANGE_CONTEXT_PLAN", "Review the request context budget")
            // Host failure classifications describe retained work; they cannot
            // grant a fresh dispatch, time window, model fallback or mutation replay.
            gatewayTaskAction != null -> inspection(gatewayTaskAction)
            gatewayFailure != null && gatewayClassification == null -> inspection("REVIEW_RETAINED_EVIDENCE")
            gatewayClassification != null -> inspection(gatewayClassification.text("recovery_action"))
            // A retained earlier extraction failure cannot renew a current blocked
            // repair or replace its concrete next action with generic verification.
            blockedExtractionAction != null -> inspection(blockedExtractionAction)
            rejectedPlanAction != null -> inspection(rejectedPlanAction)
            action == "INSPECT_THE_RECORDED_PROVIDER_FAILURE" -> inspection(action)
            transportCode != null && (retryAt != null || transportCode == "GITHUB_CIRCUIT_OPEN") ->
                Decision(Kind.WAIT_FOR_PROVIDER, "WAIT_PROVIDER_DEADLINE", "Review GitHub transport cooldown", retryAt)
            retryAt != null &&
                original == null &&
                failure?.get("failed_stage") == JsonPrimitive("claim_extraction") &&
                action == "RESUME_UNFINISHED_EXTRACTION_BATCHES_AFTER_RETRY_AT" &&
                failure["provider_wait_no_wait_reason"] == JsonPrimitive("CLAIM_EXTRACTION_CHECKPOINT_REQUIRED") &&
                failure["provider_wait_decision_state"] == JsonPrimitive("NOT_SCHEDULED") &&
                failure["provider_wait_scheduler_state"] == JsonPrimitive("NOT_SCHEDULED") &&
                failure["provider_wait_persisted"] == JsonPrimitive(false) ->
                Decision(Kind.WAIT_FOR_PROVIDER, action, "Resume unfinished claim verification after the provider deadline", retryAt)
            retryAt != null || action == "WAIT_PROVIDER_DEADLINE" || code in setOf("PROVIDER_RATE_LIMITED", "GITHUB_RATE_LIMITED") ->
                Decision(Kind.WAIT_FOR_PROVIDER, "WAIT_PROVIDER_DEADLINE", "Review provider deadline", retryAt)
            pendingApproval ||
                anyTrue("user_input_required") ||
                anyFalse("evidence_retention_complete") ||
                report["task_outcome"] in setOf(JsonPrimitive("BLOCKED"), JsonPrimitive("REJECTED")) ->
                inspection(action, code)
            original != null &&
                code == "GITHUB_TASK_INCOMPLETE" &&
                action == "RESUME_UNFINISHED_WORK" &&
                original["pending_review_inventory"] == JsonPrimitive(true) &&
                original["resume_allowed"] == JsonPrimitive(true) &&
                !anyFalse("resume_allowed") &&
                !anyFalse("retryable_without_new_input") &&
                GitHubReviewComparison.resumableInventoryCheckpoint(original) ->
                Decision(Kind.CONTINUE_WORK, "RESUME_UNFINISHED_WORK", "Continue the saved PR inventory")
            completedClaimExtractionRepair ->
                Decision(Kind.CONTINUE_WORK, action, "Resume claim extraction with a smaller batch without replaying the completed provider request.")
            report["evidence_retention_complete"] == JsonPrimitive(true) &&
                GitHubVerificationCheckpoint.canVerify(report) &&
                (original == null || original.text("code") in verificationCodes) &&
                (code in verificationCodes || action == "RESUME_VERIFICATION") ->
                // Explicit user action starts one verifier-only pass. This never permits
                // automatic provider replay or reopening tool acquisition.
                Decision(Kind.VERIFY_SAVED_RESULTS, "RESUME_VERIFICATION", "Resume verification")
            transportCode != null && (action != "RESUME_UNFINISHED_WORK" || anyFalse("resume_allowed") || anyFalse("retryable_without_new_input") || anyFalse("logical_continuation_allowed")) ->
                Decision(Kind.INSPECT_FAILURE, "INSPECT_EXECUTION_FAILURE", "Restore GitHub connectivity and review saved work")
            anyFalse("resume_allowed") || anyFalse("retryable_without_new_input") || anyFalse("logical_continuation_allowed") ->
                inspection(action, code)
            action == "RESUME_UNVERIFIED_REQUIREMENTS" &&
                stop != null &&
                GitHubIntegrationReport.resumableReads(stop) &&
                original == null &&
                "verification_failure" !in report &&
                code in setOf("", "GITHUB_TASK_INCOMPLETE") &&
                report["task_outcome"] == JsonPrimitive("PARTIAL") &&
                report["completion_verified"] == JsonPrimitive(false) &&
                report["evidence_retention_complete"] == JsonPrimitive(true) &&
                ledger?.get("recovery") == JsonPrimitive("RESUME_UNFINISHED_WORK") &&
                ledger["unresolved_remote_outcomes"] == JsonPrimitive(0) ->
                Decision(Kind.CONTINUE_WORK, "RESUME_UNFINISHED_WORK", "Recheck permissions and continue prepared reads")
            action == "RESUME_UNFINISHED_WORK" ->
                Decision(Kind.CONTINUE_WORK, action, "Resume unfinished work")
            else -> inspection(action, code)
        }
    }

    /** Read the current child only from the same protected task store; its completion cannot finish acceptance. */
    fun withOutputCheckpoint(report: JsonObject, output: JsonObject?, binding: String): JsonObject {
        if (report["binding"] != JsonPrimitive(binding) || (output?.get("context") as? JsonObject)?.get("task_binding") != JsonPrimitive(binding)) return attach(report)
        val current = requireNotNull(output)
        val code = current.text("current_failure_code").takeIf { it in dev.chungjungsoo.gptmobile.data.agent.ProviderRecoveryFailure.CODES }
        val attempt = current["latest_recovery_failure"] as? JsonObject
        val projection = buildJsonObject {
            current["state"]?.let { put("state", it) }
            current["resume_allowed"]?.let { put("resume_allowed", it) }
            put("task_binding", binding)
        }
        val refusal = when {
            current["state"] == JsonPrimitive("BLOCKED_RECOVERY") &&
                code != null &&
                (attempt?.get("checkpoint_binding") == null || attempt["checkpoint_binding"] == JsonPrimitive(binding)) -> {
                buildJsonObject {
                    put("current_failure_code", code)
                    attempt?.let { put("latest_recovery_failure", it) }
                    put("task_outcome", "BLOCKED")
                    put("completion_verified", false)
                    put("resume_allowed", false)
                }
            }
            current["state"] == JsonPrimitive("BLOCKED_CONTEXT_CAPACITY") &&
                current["resume_allowed"] == JsonPrimitive(false) &&
                current["failure_code"] == JsonPrimitive("CONTEXT_CAPACITY_EXCEEDED") -> {
                buildJsonObject {
                    put("current_failure_code", "CONTEXT_CAPACITY_EXCEEDED")
                    put("recovery_action", "CHANGE_CONTEXT_PLAN")
                    put("task_outcome", "BLOCKED")
                    put("completion_verified", false)
                    put("resume_allowed", false)
                }
            }
            else -> JsonObject(emptyMap())
        }
        return attach(JsonObject(report + refusal + ("output_checkpoint" to projection)))
    }

    fun attach(report: JsonObject): JsonObject {
        val decision = resolve(report)
        val pending = (report["remaining_requirements"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().mapNotNull { it["id"] }
        val output = report["output_checkpoint"] as? JsonObject
        val scheduler = report.text("provider_wait_scheduler_state")
        val wakeOwner = when {
            decision.kind == Kind.NONE -> "NONE"
            decision.kind == Kind.WAIT_FOR_PROVIDER && report["provider_wait_persisted"] == JsonPrimitive(true) && scheduler == "ENQUEUED" -> "PROVIDER_WAIT_SCHEDULER"
            decision.kind == Kind.WAIT_FOR_PROVIDER && report["provider_wait_persisted"] == JsonPrimitive(true) -> "PROVIDER_WAIT_REATTACHMENT"
            decision.continueWork || decision.kind == Kind.WAIT_FOR_PROVIDER -> "UNCONFIRMED"
            else -> "USER_ACTION"
        }
        val checkpoint = buildJsonObject {
            put("schema", "github.task-recovery-checkpoint.v1")
            put("decision_scope", "TASK")
            report["binding"]?.let { put("binding", it) }
            report["request_digest"]?.let { put("request_digest", it) }
            report["observed_at_ms"]?.let { put("observed_at_ms", it) }
            put("task_complete", decision.kind == Kind.NONE && report["completion_verified"] == JsonPrimitive(true))
            put("response_delivered", report["response_delivered"] == JsonPrimitive(true))
            output?.get("state")?.let { put("output_attempt_state", it) }
            put("pending_requirement_ids", JsonArray(pending))
            put("effective_recovery", decision.json())
            put("wake_owner", wakeOwner)
            put("user_action_required", wakeOwner == "USER_ACTION")
            put("request_replay_allowed", false)
        }
        // This projection is saved inside the same verdict as pending work. A child
        // output checkpoint cannot retire acceptance or invent a registered wake.
        val canonical = buildJsonObject {
            report["recovery_action"]?.takeIf { it != JsonPrimitive(decision.action) && "recorded_recovery_action" !in report }?.let { put("recorded_recovery_action", it) }
            // Some saved reports carry the approval gate only as their current
            // action. Keep that gate when a primary failure becomes the headline.
            if (report.text("recovery_action") == "WAITING_FOR_APPROVAL") put("user_input_required", true)
            if (decision.kind == Kind.INSPECT_FAILURE && decision.action == "UPDATE_OUTPUT_CAPACITY_OR_REMAINING_REQUEST") {
                put("user_input_required", true)
                put("retryable_without_new_input", false)
            }
            put("recovery_action", decision.action)
            put("resume_allowed", decision.continueWork)
            put("user_verification_retry_allowed", decision.verificationOnly)
            put("user_action_required", wakeOwner == "USER_ACTION")
            put("request_replay_allowed", false)
            put("effective_recovery", decision.json())
            put("task_recovery_checkpoint", checkpoint)
            (report["execution_ledger"] as? JsonObject)?.let { ledger ->
                put(
                    "execution_ledger",
                    JsonObject(
                        ledger + buildJsonObject {
                            ledger["recovery"]?.takeIf { it != JsonPrimitive(decision.action) && "recorded_recovery" !in ledger }?.let { put("recorded_recovery", it) }
                            put("recovery", decision.action)
                            put("user_action_required", wakeOwner == "USER_ACTION")
                        }
                    )
                )
            }
        }
        return JsonObject(report + canonical)
    }

    fun publicationText(text: String, report: JsonObject, receipts: Map<String, JsonObject>): String {
        val decision = resolve(report)
        val original = report["original_failure"] as? JsonObject ?: return text
        if (decision.kind != Kind.INSPECT_FAILURE || decision.action != "INSPECT_EXECUTION_FAILURE") return text
        val invocation = original.text("invocation_id").takeIf { it.matches(Regex("[A-Za-z0-9_.:-]{1,128}")) }
        val reads = receipts.values.count {
            it["trusted"] == JsonPrimitive(true) &&
                it["success"] == JsonPrimitive(true) &&
                (it["arguments"] as? JsonObject)?.let { args -> dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isReplayableRead(it.text("tool"), args) } == true
        }
        // Both receipt renderers use one-line actions; retain all following evidence.
        val beforeAction = text.lineSequence()
            .filterNot { it.startsWith("**Next action:** ") || it.startsWith("**Next action** · ") }
            .joinToString("\n")
            .trimEnd()
        val unknownAcceptance = original["remote_acceptance"] == JsonPrimitive("UNKNOWN") && original["dispatched"] != JsonPrimitive(false)
        if (!unknownAcceptance &&
            original.text("stop_reason") == "NO_PROGRESS" &&
            original["dispatched"] == JsonPrimitive(false) &&
            original.text("failed_stage") == "execution_boundary"
        ) {
            val checklist = report["test_checklist"] as? JsonObject
            val pages = (checklist?.get("pending_pages") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            val budget = checklist?.get("stage_budget") as? JsonObject
            val remaining = (budget?.get("remaining_calls") as? JsonPrimitive)?.longOrNull?.takeIf { it >= 0 }
            return buildString {
                append(beforeAction)
                append("\n\n**Next action** · Review the saved checklist. The scheduler stopped after $reads successful reads. This stop does not identify a failed API call.")
                remaining?.let { append(" The last checkpoint had $it calls left.") }
                if (pages.isNotEmpty()) {
                    append(" ${pages.size} continuation requests remain. Recheck the repository revision, tool permissions and page expiry before resuming them.")
                } else {
                    append(" Recheck the first unverified operation’s required inputs and available schema before continuing.")
                }
            }
        }
        return buildString {
            append(beforeAction)
            append(if (unknownAcceptance) "\n\n**Next action** · Review the failed provider request" else "\n\n**Next action** · Inspect the recorded failure")
            invocation?.let { append(" `$it`") }
            append(" and $reads retained successful read receipts.")
            if (unknownAcceptance) {
                append(" Check remote acceptance before starting a fresh task from the saved evidence. The failed request remains paused.")
            } else if (original.text("code") == "REPLAY_EVIDENCE_REQUIRED") {
                append(
                    when (original.text("replay_budget_state")) {
                        "SAVED_PAGE_BODY_UNAVAILABLE", "SAVED_PAGE_DELIVERY_MISMATCH" -> " Reopen the original read from its saved repository revision and verify the returned page against its receipt."
                        "SAVED_PAGE_EXCEEDS_ALLOWANCE", "NO_CONTINUATION_ALLOWANCE", "COMPACTED_IDENTITIES_EXCEED_ALLOWANCE" -> " Reduce the requested range or increase the available context, then continue with the saved receipts."
                        else -> when (original.text("replay_missing_record")) {
                            "AUTHORIZED_REOPEN", "CHECKPOINT_IDENTITY" -> " Reopen the original authorized revision and match its source to the saved checkpoint."
                            "NOTE_LIMIT", "READING_NOTES" -> " Resume the private read with a short note on the first relevant finding."
                            "UNSUPPORTED_OUTPUT", "FRESH_PROVIDER_COMPLETION" -> " Resume the private read and wait for the selected model to finish its reading notes."
                            else -> " Follow the saved-page recovery details from this checkpoint."
                        }
                    }
                )
            }
        }
    }

    private fun inspection(action: String, code: String = ""): Decision = Decision(
        Kind.INSPECT_FAILURE,
        when (action) {
            // A recognized resumable verification stage remains visible while
            // its evidence prerequisites are missing. A generic ledger hint
            // cannot give an unrelated retained failure that recovery action.
            "RESUME_VERIFICATION" -> if (code in verificationCodes) action else "INSPECT_VERIFICATION_FAILURE"
            "", "NONE", "RESUME_UNFINISHED_WORK", "CONTINUE_FROM_THE_FIRST_UNVERIFIED_CRITERION" -> "INSPECT_EXECUTION_FAILURE"
            else -> action
        },
        when (action) {
            "RESOLVE_CAPABILITY_PREREQUISITE" -> "Resolve missing execution capability"
            "RESOLVE_AUTHORITATIVE_CONFORMANCE_GAPS" -> "Review missing operation proof at the saved revision"
            "RESTORE_REVIEW_COMPARISON_EVIDENCE" -> "Restore the revision-bound review comparison"
            "RETRY_AFTER_CONFIGURATION_CHANGE" -> "Review the required configuration"
            "CHANGE_CONTEXT_PLAN", "REPLAN_REQUEST_BUDGET" -> "Review the request context budget"
            "UPDATE_OUTPUT_CAPACITY_OR_REMAINING_REQUEST" -> "Narrow the remaining request or increase the output limit"
            "CHANGE_REPOSITORY" -> "Verify the authorized repository and branch"
            else -> "Review recovery details"
        }
    )

    private val verificationCodes = setOf(
        "GITHUB_VERIFICATION_INTERNAL_ERROR",
        "GITHUB_EVIDENCE_ADVANCED_DURING_VERIFICATION",
        "GITHUB_EXTRACTION_TIMEOUT",
        "GITHUB_EXTRACTION_UNAVAILABLE",
        "GITHUB_EXTRACTION_FAILED"
    )

    private val blockedExtractionActions = mapOf(
        "GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED" to "REVIEW_EXTRACTION_CONTRACT_BEFORE_NEW_ATTEMPT",
        "GITHUB_EXTRACTION_REPAIR_STATE_INVALID" to "INSPECT_SAVED_EXTRACTION_STATE",
        "GITHUB_EXTRACTION_INPUT_LIMIT" to "UPDATE_EXTRACTION_INPUT_CAPACITY"
    )

    private fun JsonObject?.text(key: String): String = (this?.get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
