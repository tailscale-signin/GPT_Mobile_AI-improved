package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.github.GitHubAcceptanceExplanation
import dev.chungjungsoo.gptmobile.data.github.GitHubRunAcceptance
import dev.chungjungsoo.gptmobile.data.github.GitHubTurnOutcome

/** Flow termination is delivery evidence only. Objective acceptance lives in the task/evidence ledger. */
internal data class AgentRunTerminalDiagnostics(
    val reason: String,
    val stage: String,
    val executionState: String,
    val taskVerification: String = "NOT_MEASURED",
    val dispatched: Boolean? = null,
    val remoteAcceptance: RemoteRequestAcceptance = RemoteRequestAcceptance.UNKNOWN,
    val invocationId: String? = null,
    val recoveryAction: String = "RESUME_UNFINISHED_WORK",
    val taskState: String? = null,
    val stopCode: String? = null,
    val approvalState: String? = null,
    val taskOutcome: String? = null,
    val lastObservedStage: ObservedProgressStage? = null,
    val retryable: Boolean = false,
    val memoryWaitFields: Map<String, Any> = emptyMap()
) {
    /**
     * An ordinary intelligence receipt describes answer delivery, not task
     * acceptance. Keep the committed answer and distinguish outstanding gaps
     * from a clean response flow. Never supersede stronger acceptance evidence.
     */
    fun withOrdinaryIntelligenceDelivery(receipt: AnswerDeliveryReceipt?): AgentRunTerminalDiagnostics {
        if (reason != "RESPONSE_FLOW_COMPLETED" ||
            taskVerification != "NOT_MEASURED" ||
            taskOutcome != null ||
            receipt?.version != 1 ||
            receipt.streamCompleted != true ||
            receipt.observedOutcome?.let { ObservedExecutionOutcome.fromJson(it).completion == ObservedExecutionOutcome.Completion.VERIFIED } == true
        ) {
            return this
        }
        return when (receipt.ordinaryIntelligenceGap()) {
            "ANSWER_WITH_GAPS" -> copy(
                reason = "ANSWER_WITH_GAPS",
                stage = "intelligence_delivery",
                executionState = "RESPONSE_FLOW_COMPLETED",
                taskVerification = "UNVERIFIED",
                taskOutcome = "PARTIAL",
                recoveryAction = "REVIEW_RETAINED_EVIDENCE",
                retryable = false
            )
            "RECONCILIATION_REQUIRED" -> copy(
                reason = "RECONCILIATION_REQUIRED",
                stage = "intelligence_delivery",
                executionState = "UNKNOWN_OUTCOME",
                taskVerification = "UNKNOWN_OUTCOME",
                taskOutcome = "UNKNOWN_OUTCOME",
                recoveryAction = "RECONCILE_TOOL_RECEIPTS",
                retryable = false
            )
            else -> this
        }
    }

    companion object {
        private val settledAcceptance = setOf("VERIFIED", GitHubTurnOutcome.ACCEPTANCE_STATE)

        fun from(status: String, failure: ProfileFailureRecord?, acceptance: GitHubRunAcceptance.Assessment? = null, lastObservedStage: ObservedProgressStage? = null): AgentRunTerminalDiagnostics {
            val completed = status == AgentRunStatus.COMPLETED
            val unknown = failure?.category in setOf("TOOL_OUTCOME_UNKNOWN", "GATEWAY_OUTCOME_UNKNOWN") || acceptance?.verification == "UNKNOWN_OUTCOME"
            val acceptanceIncomplete = acceptance != null && acceptance.verification !in settledAcceptance
            val waitingForApproval = acceptance?.verification == "WAITING_FOR_APPROVAL" || acceptance?.taskOutcome == "WAITING_FOR_APPROVAL" || failure?.category == "WAITING_FOR_APPROVAL"
            val rejectedApproval = acceptance?.verification == "REJECTED" || acceptance?.taskOutcome == "REJECTED" || failure?.category == "APPROVAL_REJECTED"
            // A completed response stream is not a completed engineering task.
            // Retain acceptance blockers and recovery even if an older writer
            // recorded the response flow itself as completed.
            val settledResponse = completed && !acceptanceIncomplete && !unknown && !waitingForApproval && !rejectedApproval
            val causalFailure = acceptance?.causalFailure
            val causalCode = dev.chungjungsoo.gptmobile.data.github.GitHubCausalFailure.text(causalFailure, "code")
                ?.takeUnless { it in setOf("INCOMPLETE", "GITHUB_TASK_INCOMPLETE", "TASK_INCOMPLETE") }
            val causalStage = dev.chungjungsoo.gptmobile.data.github.GitHubCausalFailure.text(causalFailure, "failed_stage")
            val causalRecovery = dev.chungjungsoo.gptmobile.data.github.GitHubCausalFailure.text(causalFailure, "recovery_action")
            val acceptedStage = failure?.phase?.takeIf { it != "stage_not_recorded" && it.matches(Regex("[a-zA-Z0-9_:-]{1,80}")) }
            val acceptedReason = failure?.category?.takeUnless { it in setOf("INCOMPLETE", "GITHUB_TASK_INCOMPLETE", "TASK_INCOMPLETE") }
            val userChoice = !completed &&
                !unknown &&
                !waitingForApproval &&
                !rejectedApproval &&
                (acceptedReason == "GITHUB_CHOICE_PENDING" || acceptance?.taskState == "WAITING_FOR_USER") &&
                failure?.dispatched != true
            val state = when {
                unknown -> "UNKNOWN_OUTCOME"
                userChoice -> "WAITING_FOR_USER"
                waitingForApproval -> "WAITING_FOR_APPROVAL"
                rejectedApproval -> "REJECTED"
                completed -> "COMPLETED"
                failure?.dispatched == false -> "PRECHECK_REJECTED"
                failure?.dispatched == null -> if (acceptance != null) "OBSERVED" else "NOT_RECORDED"
                else -> "FAILED"
            }
            return AgentRunTerminalDiagnostics(
                lastObservedStage = lastObservedStage,
                memoryWaitFields = if (settledResponse) emptyMap() else localMemoryWaitDiagnosticFields(failure?.recoveryDetails),
                retryable = !settledResponse &&
                    !unknown &&
                    causalFailure?.get("retryable") != kotlinx.serialization.json.JsonPrimitive(false) &&
                    failure?.retryAllowed == true,
                reason = if (settledResponse) {
                    "RESPONSE_FLOW_COMPLETED"
                } else {
                    acceptedReason ?: causalCode.takeUnless { unknown || waitingForApproval || rejectedApproval } ?: acceptance?.stopCode?.takeIf { it == "ACCEPTED_TASK_DEADLINE_REACHED" } ?: GitHubAcceptanceExplanation.terminalReason(acceptance?.explanation)?.takeIf { acceptance?.requiredCriteria == 0 && !unknown && !waitingForApproval && !rejectedApproval } ?: when (acceptance?.verification) {
                        "UNKNOWN_OUTCOME" -> "RECONCILIATION_REQUIRED"
                        "WAITING_FOR_APPROVAL" -> "WAITING_FOR_APPROVAL"
                        "REJECTED" -> "APPROVAL_REJECTED"
                        "BLOCKED" -> "GITHUB_ACCEPTANCE_BLOCKED"
                        "FAILED" -> "GITHUB_ACCEPTANCE_FAILED"
                        "PARTIAL", "PARTIAL_EVIDENCE" -> "GITHUB_EVIDENCE_MISSING"
                        else -> failure?.category ?: "TASK_INCOMPLETE"
                    }
                },
                stage = if (settledResponse) "none" else acceptedStage ?: causalStage ?: if (acceptanceIncomplete) "task_acceptance" else "stage_not_recorded",
                executionState = state,
                taskVerification = when {
                    unknown && acceptance != null -> "UNKNOWN_OUTCOME"
                    waitingForApproval -> "WAITING_FOR_APPROVAL"
                    rejectedApproval -> "REJECTED"
                    acceptance?.verification in settledAcceptance && !completed -> "PARTIAL"
                    else -> acceptance?.verification ?: "NOT_MEASURED"
                },
                // A rejected recovery attempt does not prove an earlier remote
                // operation was unsent. Keep that ambiguity in the terminal receipt.
                dispatched = if (unknown) true.takeIf { failure?.dispatched == true } else failure?.dispatched.takeUnless { completed },
                remoteAcceptance = if (unknown || completed) RemoteRequestAcceptance.UNKNOWN else failure?.remoteAcceptance ?: RemoteRequestAcceptance.UNKNOWN,
                invocationId = failure?.invocationId.takeUnless { completed },
                recoveryAction = when {
                    unknown -> "RECONCILE_TOOL_RECEIPTS"
                    userChoice -> "ANSWER_SAVED_CHOICE"
                    settledResponse -> "NONE"
                    else -> causalRecovery.takeIf { acceptedReason == null || acceptedReason == causalCode } ?: failure?.recoveryActions?.firstOrNull() ?: recoveryAction(failure?.category, acceptance)
                },
                taskState = if (userChoice) {
                    "WAITING_FOR_USER"
                } else {
                    acceptance?.taskState ?: when {
                        waitingForApproval -> "WAITING_FOR_APPROVAL"
                        rejectedApproval -> "REJECTED"
                        else -> null
                    }
                },
                stopCode = if (settledResponse) null else acceptance?.stopCode ?: failure?.category?.takeIf { it.startsWith("GITHUB_") || it in setOf("WAITING_FOR_APPROVAL", "APPROVAL_REJECTED", "TOOL_BUDGET_EXHAUSTED", "TASK_BUDGET_EXHAUSTED") },
                approvalState = acceptance?.approvalState ?: when {
                    waitingForApproval -> "WAITING_FOR_APPROVAL"
                    rejectedApproval -> "REJECTED"
                    else -> null
                },
                taskOutcome = acceptance?.taskOutcome ?: when {
                    waitingForApproval -> "WAITING_FOR_APPROVAL"
                    rejectedApproval -> "REJECTED"
                    else -> acceptance?.verification
                }
            )
        }

        private fun recoveryAction(
            reason: String?,
            acceptance: GitHubRunAcceptance.Assessment?
        ): String = when {
            dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringPrerequisites.recoveryAction(reason) != null ->
                requireNotNull(dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringPrerequisites.recoveryAction(reason))
            acceptance?.verification == "WAITING_FOR_APPROVAL" || reason == "WAITING_FOR_APPROVAL" -> "REVIEW_EXISTING_APPROVAL_CARD"
            acceptance?.taskOutcome == "REJECTED" || acceptance?.verification == "REJECTED" || reason == "APPROVAL_REJECTED" -> "RECONCILE_FIXTURE_AFTER_APPROVAL_REJECTION"
            reason == "GITHUB_EXTRACTION_OUTPUT_LIMIT" -> "RESUME_SAVED_BATCH_WITH_SMALLER_CLAIM_LIMIT"
            reason == "GITHUB_EXTRACTION_INVALID_RESPONSE" -> "RESUME_SAVED_BATCH_WITH_STRICT_SCHEMA"
            reason == "GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED" -> "REVIEW_EXTRACTION_CONTRACT_BEFORE_NEW_ATTEMPT"
            reason == "GITHUB_EXTRACTION_REPAIR_STATE_INVALID" -> "INSPECT_SAVED_EXTRACTION_STATE"
            reason == "GITHUB_EXTRACTION_INPUT_LIMIT" -> "UPDATE_EXTRACTION_INPUT_CAPACITY"
            reason == "GITHUB_EXTRACTION_TIMEOUT" -> "RESUME_UNFINISHED_EXTRACTION_BATCHES"
            reason == "GITHUB_EXTRACTION_UNAVAILABLE" || reason == "GITHUB_EXTRACTION_FAILED" -> "RETRY_CLAIM_EXTRACTION_FROM_SAVED_RECEIPTS"
            reason == "GITHUB_VERIFICATION_INTERNAL_ERROR" -> "INSPECT_VERIFICATION_FAILURE"
            acceptance?.requiredCriteria == 0 && GitHubAcceptanceExplanation.terminalReason(acceptance.explanation) in setOf("GITHUB_ACCEPTANCE_CONTRACT_MISSING", "GITHUB_ACCEPTANCE_PLAN_MISSING", "GITHUB_ACCEPTANCE_CRITERIA_MISSING") -> "RESTORE_ACCEPTED_TASK_CRITERIA"
            reason == "PROVIDER_WAIT_OUTCOME_UNKNOWN" -> "RECONCILE_TOOL_RECEIPTS"
            reason in ProviderRecoveryFailure.CODES -> "REVIEW_SAVED_RECOVERY"
            reason == "GITHUB_EVIDENCE_ADVANCED_DURING_VERIFICATION" -> "REFRESH_ONLY_THE_STALE_OBSERVATIONS"
            reason in setOf("GITHUB_TOOL_BUDGET_EXHAUSTED", "GITHUB_TASK_BUDGET_EXHAUSTED", "TOOL_BUDGET_EXHAUSTED", "TASK_BUDGET_EXHAUSTED", "VERIFICATION_RESERVE_REACHED") -> "PUBLISH_RETAINED_EVIDENCE_AND_SAVE_REMAINING_CHECKS"
            reason == "SAVED_VIEW_UNAVAILABLE" -> "REOPEN_PINNED_SOURCE_ONCE"
            reason == "DEPENDENCY_DEFERRED" -> "ADMIT_PREREQUISITE_AND_RETRY_DEPENDENT"
            reason in setOf("COMPLETION_REPAIR_BUDGET_EXHAUSTED", "COMPLETION_REPAIR_BUDGET_UNAVAILABLE", "COMPLETION_REPAIR_USAGE_UNAVAILABLE") -> "RESUME_SAVED_EVIDENCE_WITH_REVISED_OUTPUT_ALLOWANCE"
            else -> "RESUME_UNFINISHED_WORK"
        }
    }
}
