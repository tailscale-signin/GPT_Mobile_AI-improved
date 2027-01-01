package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class AgentRunTerminalDiagnosticsTest {
    @Test fun memoryWaitRefusalRemainsVisibleWithoutGrantingRetryOrDispatch() {
        val details = kotlinx.serialization.json.Json.parseToJsonElement("""{"memory_wait_no_wait_reason":"RESEARCH_MEMORY_CHECKPOINT_REQUIRED","memory_wait_scheduler_state":"NOT_SCHEDULED","memory_wait_persisted":false,"message":"private failure text"}""") as kotlinx.serialization.json.JsonObject
        val failure = ProfileFailureRecord("LOCAL_MEMORY_WAIT", false, phase = "tool_replay", recoveryDetails = details)
        val terminal = AgentRunTerminalDiagnostics.from(AgentRunStatus.BLOCKED, failure)
        assertEquals("RESEARCH_MEMORY_CHECKPOINT_REQUIRED", terminal.memoryWaitFields["memory_wait_no_wait_reason"])
        assertEquals("NOT_SCHEDULED", terminal.memoryWaitFields["memory_wait_scheduler_state"])
        assertEquals(false, terminal.memoryWaitFields["memory_wait_persisted"])
        assertEquals(3, terminal.memoryWaitFields.size)
        assertEquals(false, terminal.retryable)
        assertEquals(null, terminal.dispatched)
        assertEquals(RemoteRequestAcceptance.UNKNOWN, terminal.remoteAcceptance)
        assertEquals(emptyMap<String, Any>(), AgentRunTerminalDiagnostics.from(AgentRunStatus.COMPLETED, failure).memoryWaitFields)
    }

    @Test fun internalVerificationFailureKeepsItsOwnTerminalReasonAndInspectionAction() {
        val failure = ProfileFailureRecord.classify("GITHUB_VERIFICATION_INTERNAL_ERROR")
        val terminal = AgentRunTerminalDiagnostics.from(AgentRunStatus.PARTIAL, failure)
        assertEquals("GITHUB_VERIFICATION_INTERNAL_ERROR", terminal.reason)
        assertEquals("verification", terminal.stage)
        assertEquals("INSPECT_VERIFICATION_FAILURE", terminal.recoveryAction)
        assertEquals(null, terminal.dispatched)
        assertEquals(RemoteRequestAcceptance.UNKNOWN, terminal.remoteAcceptance)
    }

    @Test fun legacyValidationFailurePointsToHostRepairWithoutInventingDispatch() {
        val failure = ProfileFailureRecord.classify("VALIDATION_POLICY_REQUIRED: validation is not configured")
        val result = AgentRunTerminalDiagnostics.from(AgentRunStatus.BLOCKED, failure)
        assertEquals("VALIDATION_POLICY_REQUIRED", result.reason)
        assertEquals("CONFIGURE_VALIDATION_POLICY", result.recoveryAction)
        assertEquals(null, result.dispatched)
        assertEquals(RemoteRequestAcceptance.UNKNOWN, result.remoteAcceptance)
    }

    @Test fun lastProgressEvidenceIsKeptSeparateFromAnUnprovenFailureStage() {
        val result = AgentRunTerminalDiagnostics.from(
            AgentRunStatus.PARTIAL,
            ProfileFailureRecord("INCOMPLETE", false, phase = "stage_not_recorded"),
            lastObservedStage = ObservedProgressStage.TOOL
        )
        assertEquals("stage_not_recorded", result.stage)
        assertEquals(ObservedProgressStage.TOOL, result.lastObservedStage)
    }

    @Test fun completionRepairExhaustionResumesSavedEvidenceWithAnExplicitAllowance() {
        val result = AgentRunTerminalDiagnostics.from(AgentRunStatus.PARTIAL, ProfileFailureRecord.classify("COMPLETION_REPAIR_BUDGET_EXHAUSTED"))
        assertEquals("provider_generation", result.stage)
        assertEquals("RESUME_SAVED_EVIDENCE_WITH_REVISED_OUTPUT_ALLOWANCE", result.recoveryAction)
    }

    @Test fun completedResponseDoesNotClaimVerifiedObjectiveCompletion() {
        val result = AgentRunTerminalDiagnostics.from(AgentRunStatus.COMPLETED, null)
        assertEquals("RESPONSE_FLOW_COMPLETED", result.reason)
        assertEquals("COMPLETED", result.executionState)
        assertEquals("NOT_MEASURED", result.taskVerification)
        assertEquals("none", result.stage)
    }

    @Test fun completedFlowWithIncompleteAcceptanceKeepsTheRecoveryAndStopCode() {
        for (verification in listOf("PARTIAL", "PARTIAL_EVIDENCE", "BLOCKED", "FAILED")) {
            val acceptance = dev.chungjungsoo.gptmobile.data.github.GitHubRunAcceptance.Assessment(
                verification = verification,
                evidenceId = "receipt",
                requiredCriteria = 4,
                verifiedCriteria = 1,
                unresolvedOutcomes = 0,
                taskState = "PARTIAL",
                stopCode = "GITHUB_TASK_INCOMPLETE",
                taskOutcome = "PARTIAL"
            )
            val result = AgentRunTerminalDiagnostics.from(AgentRunStatus.COMPLETED, null, acceptance)
            assertEquals("COMPLETED", result.executionState)
            assertEquals(verification, result.taskVerification)
            assertEquals("task_acceptance", result.stage)
            assertEquals("PARTIAL", result.taskOutcome)
            assertEquals("GITHUB_TASK_INCOMPLETE", result.stopCode)
            assertEquals("RESUME_UNFINISHED_WORK", result.recoveryAction)
            assertEquals(null, result.dispatched)
            assertEquals(RemoteRequestAcceptance.UNKNOWN, result.remoteAcceptance)
        }
    }

    @Test fun completedFlowWithUnknownRemoteOutcomeRequiresReconciliation() {
        val acceptance = dev.chungjungsoo.gptmobile.data.github.GitHubRunAcceptance.Assessment(
            verification = "UNKNOWN_OUTCOME",
            evidenceId = "receipt",
            requiredCriteria = 2,
            verifiedCriteria = 1,
            unresolvedOutcomes = 1,
            stopCode = "RECONCILIATION_REQUIRED"
        )
        val result = AgentRunTerminalDiagnostics.from(AgentRunStatus.COMPLETED, null, acceptance)
        assertEquals("UNKNOWN_OUTCOME", result.executionState)
        assertEquals("UNKNOWN_OUTCOME", result.taskVerification)
        assertEquals("RECONCILIATION_REQUIRED", result.reason)
        assertEquals("RECONCILIATION_REQUIRED", result.stopCode)
        assertEquals("RECONCILE_TOOL_RECEIPTS", result.recoveryAction)
        assertEquals(null, result.dispatched)
    }

    @Test fun rejectedDispatchIsDistinguishedFromFailedDispatch() {
        val rejected = AgentRunTerminalDiagnostics.from(AgentRunStatus.FAILED, ProfileFailureRecord("DNS_RESOLUTION_FAILED", true, dispatched = false, phase = "dns"))
        val failed = AgentRunTerminalDiagnostics.from(AgentRunStatus.FAILED, ProfileFailureRecord("CONNECTION", true, dispatched = true, phase = "response_stream"))
        assertEquals("PRECHECK_REJECTED", rejected.executionState)
        assertEquals("dns", rejected.stage)
        assertEquals("FAILED", failed.executionState)
        assertEquals("response_stream", failed.stage)
    }

    @Test fun uncertainPreviousWriteStaysUnknownEvenWhenRecoveryDidNotRedispatch() {
        val result = AgentRunTerminalDiagnostics.from(AgentRunStatus.PARTIAL, ProfileFailureRecord("TOOL_OUTCOME_UNKNOWN", false, dispatched = false, phase = "tool_dispatch"))
        assertEquals("UNKNOWN_OUTCOME", result.executionState)
        assertEquals("tool_dispatch", result.stage)
        assertEquals("NOT_MEASURED", result.taskVerification)
        assertEquals(null, result.dispatched)
        assertEquals(RemoteRequestAcceptance.UNKNOWN, result.remoteAcceptance)
    }

    @Test fun rejectedAttemptKeepsItsPhysicalIdentityAndRemoteAcceptanceEvidence() {
        val failure = ProfileFailureRecord("REASONING_OFF_UNSUPPORTED", false, dispatched = false, remoteAcceptance = RemoteRequestAcceptance.NO, phase = "provider_admission", invocationId = "invocation-one")
        val result = AgentRunTerminalDiagnostics.from(AgentRunStatus.FAILED, failure)
        assertEquals(false, result.dispatched)
        assertEquals(RemoteRequestAcceptance.NO, result.remoteAcceptance)
        assertEquals("invocation-one", result.invocationId)
        val completed = AgentRunTerminalDiagnostics.from(AgentRunStatus.COMPLETED, failure)
        assertEquals(null, completed.dispatched)
        assertEquals(null, completed.invocationId)
        assertEquals("NONE", completed.recoveryAction)
        assertEquals(null, completed.stopCode)
    }

    @Test fun absentStageEvidenceIsNeverPresentedAsAnObservedProviderPhase() {
        val unclassified = ProfileFailureRecord.fromProvider("The task stopped without a stage receipt")
        assertEquals("stage_not_recorded", unclassified.phase)
        assertEquals("stage_not_recorded", AgentRunTerminalDiagnostics.from(AgentRunStatus.FAILED, null).stage)
    }

    @Test fun retainedMissingAcceptanceIdentifiesItsOwnStageWithoutInventingDispatch() {
        val acceptance = dev.chungjungsoo.gptmobile.data.github.GitHubRunAcceptance.Assessment("PARTIAL", "receipt", 3, 0, 0)
        val result = AgentRunTerminalDiagnostics.from(AgentRunStatus.PARTIAL, ProfileFailureRecord("INCOMPLETE", true), acceptance)
        assertEquals("GITHUB_EVIDENCE_MISSING", result.reason)
        assertEquals("task_acceptance", result.stage)
        assertEquals("PARTIAL", result.taskVerification)
        assertEquals(null, result.dispatched)
        assertEquals(RemoteRequestAcceptance.UNKNOWN, result.remoteAcceptance)
    }

    @Test fun extractionFailuresKeepStageAndPointToSmallerSavedBatch() {
        val failure = ProfileFailureRecord("GITHUB_EXTRACTION_OUTPUT_LIMIT", false, dispatched = true, phase = "claim_extraction", invocationId = "extract-4")
        val result = AgentRunTerminalDiagnostics.from(AgentRunStatus.PARTIAL, failure)
        assertEquals("GITHUB_EXTRACTION_OUTPUT_LIMIT", result.reason)
        assertEquals("claim_extraction", result.stage)
        assertEquals("extract-4", result.invocationId)
        assertEquals("RESUME_SAVED_BATCH_WITH_SMALLER_CLAIM_LIMIT", result.recoveryAction)
    }

    @Test fun stoppedClaimRepairRetainsItsSpecificRecoveryAction() {
        val cases = mapOf(
            "GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED" to "REVIEW_EXTRACTION_CONTRACT_BEFORE_NEW_ATTEMPT",
            "GITHUB_EXTRACTION_REPAIR_STATE_INVALID" to "INSPECT_SAVED_EXTRACTION_STATE",
            "GITHUB_EXTRACTION_INPUT_LIMIT" to "UPDATE_EXTRACTION_INPUT_CAPACITY"
        )
        for ((code, action) in cases) {
            val failure = ProfileFailureRecord(code, false, phase = "claim_extraction")
            val result = AgentRunTerminalDiagnostics.from(AgentRunStatus.PARTIAL, failure)
            assertEquals(code, result.reason)
            assertEquals(action, result.recoveryAction)
            assertEquals("claim_extraction", result.stage)
        }
    }

    @Test fun waitingApprovalRetainsIndependentApprovalStateAndRecoveryAction() {
        val acceptance = dev.chungjungsoo.gptmobile.data.github.GitHubRunAcceptance.Assessment(
            verification = "WAITING_FOR_APPROVAL",
            evidenceId = "receipt",
            requiredCriteria = 2,
            verifiedCriteria = 1,
            unresolvedOutcomes = 0,
            taskState = "WAITING_FOR_APPROVAL",
            stopCode = "NATIVE_APPROVAL_REQUIRED",
            approvalState = "PENDING",
            taskOutcome = "WAITING_FOR_APPROVAL"
        )
        val result = AgentRunTerminalDiagnostics.from(
            AgentRunStatus.WAITING_FOR_APPROVAL,
            ProfileFailureRecord("WAITING_FOR_APPROVAL", false, phase = "tool_continuation"),
            acceptance
        )
        assertEquals("WAITING_FOR_APPROVAL", result.taskState)
        assertEquals("WAITING_FOR_APPROVAL", result.executionState)
        assertEquals("NATIVE_APPROVAL_REQUIRED", result.stopCode)
        assertEquals("PENDING", result.approvalState)
        assertEquals("WAITING_FOR_APPROVAL", result.taskOutcome)
        assertEquals("REVIEW_EXISTING_APPROVAL_CARD", result.recoveryAction)
    }

    @Test fun exactUserRejectionHasItsOwnTerminalStateAndCleanupAction() {
        val acceptance = dev.chungjungsoo.gptmobile.data.github.GitHubRunAcceptance.Assessment(
            verification = "REJECTED",
            evidenceId = "receipt",
            requiredCriteria = 2,
            verifiedCriteria = 1,
            unresolvedOutcomes = 0,
            taskState = "REJECTED",
            stopCode = "APPROVAL_REJECTED",
            approvalState = "REJECTED",
            taskOutcome = "REJECTED"
        )
        val result = AgentRunTerminalDiagnostics.from(AgentRunStatus.PARTIAL, null, acceptance)
        assertEquals("REJECTED", result.executionState)
        assertEquals("REJECTED", result.taskVerification)
        assertEquals("APPROVAL_REJECTED", result.reason)
        assertEquals("RECONCILE_FIXTURE_AFTER_APPROVAL_REJECTION", result.recoveryAction)
        assertEquals("REJECTED", result.taskState)
        assertEquals("REJECTED", result.approvalState)
    }

    @Test fun completedOrdinaryDeliveryReportsOutstandingResearchGaps() {
        val terminal = AgentRunTerminalDiagnostics.from(AgentRunStatus.COMPLETED, null)
        val receipt = intelligenceDelivery("ANSWER_WITH_GAPS")
        val degraded = terminal.withOrdinaryIntelligenceDelivery(receipt)
        assertEquals("ANSWER_WITH_GAPS", degraded.reason)
        assertEquals("RESPONSE_FLOW_COMPLETED", degraded.executionState)
        assertEquals("PARTIAL", degraded.taskOutcome)
        assertEquals("UNVERIFIED", degraded.taskVerification)
        assertEquals("REVIEW_RETAINED_EVIDENCE", degraded.recoveryAction)
        assertEquals(false, degraded.retryable)
        assertEquals(terminal, terminal.withOrdinaryIntelligenceDelivery(intelligenceDelivery("ANSWER_EMITTED")))
        assertEquals(terminal, terminal.withOrdinaryIntelligenceDelivery(receipt.copy(streamCompleted = false)))
        assertEquals(terminal, terminal.withOrdinaryIntelligenceDelivery(receipt.copy(version = 2)))
    }

    @Test fun ordinaryUnsettledOperationPreservesReconciliationAndStrongerAcceptance() {
        val receipt = intelligenceDelivery("RECONCILIATION_REQUIRED")
        val terminal = AgentRunTerminalDiagnostics.from(AgentRunStatus.COMPLETED, null)
        val unresolved = terminal.withOrdinaryIntelligenceDelivery(receipt)
        assertEquals("UNKNOWN_OUTCOME", unresolved.taskOutcome)
        assertEquals("RECONCILE_TOOL_RECEIPTS", unresolved.recoveryAction)
        assertEquals(false, unresolved.retryable)
        val verified = terminal.copy(taskVerification = "VERIFIED", taskOutcome = "FULFILLED")
        assertEquals(verified, verified.withOrdinaryIntelligenceDelivery(receipt))
        val failed = AgentRunTerminalDiagnostics.from(AgentRunStatus.FAILED, null)
        assertEquals(failed, failed.withOrdinaryIntelligenceDelivery(receipt))
    }

    private fun intelligenceDelivery(outcome: String) = AnswerDeliveryReceipt(
        runId = "run",
        streamCompleted = true,
        intelligence = kotlinx.serialization.json.buildJsonObject {
            put("schema", kotlinx.serialization.json.JsonPrimitive("engine21.delivery.v1"))
            put("owner", kotlinx.serialization.json.JsonPrimitive("ORDINARY"))
            put("outcome", kotlinx.serialization.json.JsonPrimitive(outcome))
            put("acceptance_authority", kotlinx.serialization.json.JsonPrimitive(false))
        }
    )

    @Test fun parkedChoiceHasAnActionableStateWithoutBecomingARejectedOperation() {
        val failure = ProfileFailureRecord("GITHUB_CHOICE_PENDING", false, dispatched = false, phase = "user_decision")
        val result = AgentRunTerminalDiagnostics.from(AgentRunStatus.BLOCKED, failure)
        assertEquals("WAITING_FOR_USER", result.executionState)
        assertEquals("WAITING_FOR_USER", result.taskState)
        assertEquals("ANSWER_SAVED_CHOICE", result.recoveryAction)
        assertEquals(false, result.retryable)
        assertEquals("FAILED", AgentRunTerminalDiagnostics.from(AgentRunStatus.BLOCKED, failure.copy(dispatched = true)).executionState)
    }
}
