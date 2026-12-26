package dev.chungjungsoo.gptmobile.data.diagnostics

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.CombinedRecordCheckpoint
import dev.chungjungsoo.gptmobile.data.agent.CombinedRecordProtocol
import dev.chungjungsoo.gptmobile.data.agent.CombinedRecordRecoverySession
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ProviderRecoveryFailure
import dev.chungjungsoo.gptmobile.data.github.GitHubCooldownActive
import dev.chungjungsoo.gptmobile.data.github.GitHubRateLimitManager
import dev.chungjungsoo.gptmobile.data.github.GitHubRateLimitResponseEvidence
import dev.chungjungsoo.gptmobile.data.github.GitHubRequestRejected
import dev.chungjungsoo.gptmobile.data.network.error.ErrorCategory
import dev.chungjungsoo.gptmobile.data.network.error.ErrorClassification
import dev.chungjungsoo.gptmobile.data.network.error.ProviderContractFailure
import io.ktor.http.headersOf
import java.io.File
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class IssueReportIncidentsTest {
    @get:Rule val diagnosticMemory = AmpleDiagnosticMemory()

    @Test fun emptyAnswerAtDeliveryUsesTheObservedCauseWithoutGuessingProviderStatus() {
        LocalDiagnosticsPolicy.setEnabled(true)
        IssueReportIncidents.chatFailure(
            "FINAL_RESPONSE_REQUIRED",
            false,
            null,
            buildJsonObject {
                put("provider_kind", "OPENROUTER")
                put("failed_stage", "delivery")
                put("reason_code", "NO_VISIBLE_ANSWER")
                put("failure_origin", "APPLICATION")
                put("failed_event_provider_text_seen", true)
                put("failed_event_answer_emitted", false)
            },
            invocationId = "attempt-no-visible-answer"
        )
        val report = IssueReportIncidents.pending.value.single()
        assertEquals("NO_VISIBLE_ANSWER", report.errorCode)
        assertEquals("delivery", report.context?.stage)
        assertNull(report.context?.httpStatus)
        assertNull(report.context?.dispatched)
        assertFalse(report.approvedPayload().contains("attempt-no-visible-answer"))
    }

    private fun failedAgentEvent(run: String) = buildJsonObject {
        put("run_id", run)
        put("provider_kind", "OPENROUTER")
        put("incident_capture_site", "AGENT_FAILED_EVENT")
        put("incident_phase_provenance", "CAPTURE_BOUNDARY_ONLY")
        put("failed_event_provider_text_seen", true)
        put("failed_event_answer_emitted", false)
        put("failed_event_invocation_present", false)
        put("failed_event_details_present", false)
        put("failed_event_code_present", true)
    }

    @Test fun terminalAgentFailuresKeepPublicCategoriesWithoutInventingProviderFacts() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val categories = mapOf(
            "FINAL_RESPONSE_REQUIRED" to "NO_VISIBLE_ANSWER",
            "RUN_DEADLINE_REACHED" to "RESOURCE_DEADLINE",
            "OUTPUT_CONTINUATION_DISABLED" to "OUTPUT_CONTINUATION_UNAVAILABLE",
            "OUTPUT_CONTINUATION_BUDGET_EXHAUSTED" to "OUTPUT_LIMIT",
            "GITHUB_EVIDENCE_ADVANCED_DURING_VERIFICATION" to "GITHUB_EVIDENCE_REQUIRED",
            "GITHUB_EVIDENCE_RETENTION_INCOMPLETE" to "GITHUB_TASK_INCOMPLETE",
            "GITHUB_REVIEW_REQUIRED" to "GITHUB_TASK_INCOMPLETE",
            "COMBINED_RECORD_INCOMPLETE" to "COMBINED_REQUIREMENTS_UNMET",
            "COMBINED_WRITER_STALLED" to "OUTPUT_CONTINUATION_NO_PROGRESS",
            "COMBINED_EMPTY_OUTPUT" to "NO_VISIBLE_ANSWER",
            "COMBINED_LENGTH_REQUIREMENT_UNMET" to "COMBINED_REQUIREMENTS_UNMET",
            "COMBINED_OUTPUT_LIMIT_EXCEEDED" to "OUTPUT_LIMIT"
        )
        for ((code, category) in categories) {
            IssueReportIncidents.chatFailure(code, false, null, failedAgentEvent("private-run-$code"))
            val report = IssueReportIncidents.pending.value.last()
            assertEquals(code, category, report.errorCode)
            val observed = requireNotNull(report.context)
            val values = requireNotNull(observed.diagnostics).values
            assertEquals(JsonPrimitive(IssueReportContext.identifierHash("chat-error-code", code)), values["original_error_code_hash"])
            assertEquals(JsonPrimitive(false), values["failed_event_answer_emitted"])
            assertEquals(JsonPrimitive("CAUSAL_EVIDENCE_UNAVAILABLE"), values["incident_evidence_status"])
            assertNull(observed.stage)
            assertNull(observed.httpStatus)
            assertNull(observed.dispatched)
            assertNull(observed.remoteAcceptance)
            assertNull(observed.invocationIdHash)
            assertNull(observed.retryable)
            assertNull(observed.resumeAllowed)
            assertFalse(report.approvedPayload().contains("private-run"))
            assertFalse(report.approvedPayload().contains("UNRECOGNIZED"))
        }
    }

    @Test fun reviewFailuresRetainOnlyTheCategoryAndObservedStage() {
        LocalDiagnosticsPolicy.setEnabled(true)
        for ((code, category) in mapOf(
            "GITHUB_REVIEW_BLOCKED" to "REVIEW_INPUT_REQUIRED",
            "GITHUB_REVIEW_INVALID_VERDICT" to "OUTPUT_PROTOCOL_INVALID",
            "GITHUB_REVIEW_INDETERMINATE" to "GITHUB_EVIDENCE_REQUIRED",
            "GITHUB_REVIEW_BUDGET_EXHAUSTED" to "BUDGET_RESTRICTED"
        )) {
            val fields = failedAgentEvent("private-run-$code") + buildJsonObject {
                put("failed_event_details_present", true)
                put("failed_stage", "answer_review")
                put("stage_owner", "github_review")
                put("private_detail", "private-data")
            }
            IssueReportIncidents.chatFailure(code, false, null, fields)
            val report = IssueReportIncidents.pending.value.last()
            assertEquals(code, category, report.errorCode)
            assertEquals("answer_review", report.context?.stage)
            assertNull(report.context?.remoteAcceptance)
            assertFalse(report.approvedPayload().contains("private-"))
        }
    }

    @Test fun agentFailureAliasesRequireTypedEvidenceAndNeverReplaceUncertainOutcomes() {
        LocalDiagnosticsPolicy.setEnabled(true)
        for ((index, pair) in listOf(
            "FINAL_RESPONSE_REQUIRED" to mapOf("failed_event_answer_emitted" to true),
            "FINAL_RESPONSE_REQUIRED" to mapOf("failed_event_details_present" to true),
            "FINAL_RESPONSE_REQUIRED" to mapOf("failed_event_answer_emitted" to "false"),
            "RUN_DEADLINE_REACHED" to mapOf("failed_event_code_present" to false),
            "RUN_DEADLINE_REACHED" to mapOf("incident_capture_site" to "CHAT_REPOSITORY_ERROR_VALUE"),
            "RUN_DEADLINE_REACHED" to mapOf("requires_reconciliation" to true),
            "RUN_DEADLINE_REACHED" to mapOf("remote_acceptance" to "UNKNOWN"),
            "RUN_DEADLINE_REACHED" to mapOf("http_status" to 503),
            "GITHUB_REVIEW_INVALID_VERDICT" to mapOf("failed_stage" to "provider_generation"),
            "GITHUB_REVIEW_BLOCKED" to mapOf("failed_stage" to "answer_review", "failed_event_details_present" to true),
            "GITHUB_REVIEW_BLOCKED" to mapOf("failed_stage" to "answer_review", "stage_owner" to "github_review"),
            "COMBINED_RECORD_INCOMPLETE: private-data" to emptyMap()
        ).withIndex()) {
            val fields = failedAgentEvent("private-run-$index") + pair.second
            IssueReportIncidents.chatFailure(pair.first, false, null, fields)
            val report = IssueReportIncidents.pending.value.last()
            assertEquals(pair.first, "CHAT_FAILED", report.errorCode)
            assertFalse(report.approvedPayload().contains("private-"))
        }
        IssueReportIncidents.chatFailure("RUN_DEADLINE_REACHED", true, null, failedAgentEvent("private-run-limited"))
        assertEquals("PROVIDER_RATE_LIMITED", IssueReportIncidents.pending.value.last().errorCode)
    }

    @Test fun unboundExecutorRetainsItsInventoryAndPreciseCauseWithinTheExistingReportSchema() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val code = "REQUIRED_TOOL_EXECUTOR_UNAVAILABLE"
        val fields = mapOf(
            "run_id" to "unbound-executor",
            "failed_stage" to "tool_readiness",
            "failure_origin" to "APPLICATION",
            "dispatched" to false,
            "remote_acceptance" to "NO",
            "retryable" to false,
            "recovery_action" to "REFRESH_TOOL_CATALOG",
            "github_prerequisite_observation" to "CATALOG_EXECUTOR_NOT_BOUND",
            "github_authorized_tool_count" to 14,
            "github_advertised_tool_count" to 0,
            "github_executable_tool_count" to 0
        )
        IssueReportIncidents.chatFailure(code, false, null, fields)
        val report = IssueReportIncidents.pending.value.single()
        assertEquals("REQUIRED_TOOL_CAPABILITY_UNAVAILABLE", report.errorCode)
        val context = requireNotNull(report.context)
        assertEquals(false, context.dispatched)
        assertEquals(false, context.retryable)
        assertEquals("RETRY_AFTER_CONFIGURATION_CHANGE", context.recoveryAction)
        val values = requireNotNull(context.diagnostics).values
        assertEquals(JsonPrimitive("CATALOG_EXECUTOR_NOT_BOUND"), values["github_prerequisite_observation"])
        assertEquals(JsonPrimitive(14), values["github_authorized_tool_count"])
        assertEquals(JsonPrimitive(0), values["github_executable_tool_count"])
        assertEquals(JsonPrimitive(IssueReportContext.identifierHash("chat-error-code", code)), values["original_error_code_hash"])
        assertTrue(IssueReportContext.validDiagnosticsIn(IssueReport.json.encodeToJsonElement(IssueReportContext.serializer(), context)))
    }

    @Test fun reviewCapacityRetainsItsCauseAndObservedPhaseWithoutInventingTransport() {
        LocalDiagnosticsPolicy.setEnabled(true)
        IssueReportIncidents.chatFailure(
            "GITHUB_REVIEW_CAPACITY",
            false,
            null,
            mapOf("run_id" to "review-capacity", "failed_stage" to "answer_review")
        )
        val report = IssueReportIncidents.pending.value.single()
        assertEquals("REVIEW_INPUT_REQUIRED", report.errorCode)
        assertEquals("answer_review", report.context?.stage)
        assertNull(report.context?.dispatched)
        assertNull(report.context?.remoteAcceptance)
        assertEquals(
            JsonPrimitive(IssueReportContext.identifierHash("chat-error-code", "GITHUB_REVIEW_CAPACITY")),
            report.context?.diagnostics?.values?.get("original_error_code_hash")
        )
        assertFalse(report.approvedPayload().contains("UNRECOGNIZED"))
    }

    @Test fun reviewCapacityKeepsAnObservedUnsentAttemptDistinctFromUnknownTransport() {
        LocalDiagnosticsPolicy.setEnabled(true)
        IssueReportIncidents.chatFailure(
            "GITHUB_REVIEW_CAPACITY",
            false,
            null,
            mapOf("run_id" to "unsent-review-capacity", "failed_stage" to "answer_review", "dispatched" to false)
        )
        val report = IssueReportIncidents.pending.value.single()
        assertEquals("REVIEW_INPUT_REQUIRED", report.errorCode)
        assertEquals(false, report.context?.dispatched)
        assertNull(report.context?.remoteAcceptance)
    }

    @Test fun applicationOwnedAppendUncertaintyKeepsItsReviewEvidenceAndUnknownTransport() = runBlocking {
        LocalDiagnosticsPolicy.setEnabled(true)
        val checkpoint = CombinedRecordCheckpoint(snapshotDigest = "private-snapshot", revisionId = "private-revision", lastAttemptOutcome = "UNKNOWN")
        val forbidden = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> { error("Unknown completion must not dispatch") }
        }
        val session = CombinedRecordRecoverySession(
            forbidden,
            CombinedRecordProtocol(checkpoint, emptySet(), emptySet(), emptySet(), 10_000),
            1,
            restored = true,
            acceptedAppend = true,
            validateAccess = {},
            save = { error("The guard must retain the saved cursor unchanged") }
        ) { _, _ -> error("Unknown completion must not append") }
        val failure = session.streamRound(emptyList(), emptyList()).toList().last() as ProviderEvent.Failed
        IssueReportIncidents.chatFailure(failure.errorCode, false, null, failure.failureDetails.orEmpty() + mapOf("provider" to "OPENROUTER", "run_id" to "private-run"))
        val report = IssueReportIncidents.pending.value.single()
        val context = requireNotNull(report.context)
        val diagnostics = requireNotNull(context.diagnostics)
        assertEquals("REMOTE_OUTCOME_UNKNOWN", report.errorCode)
        assertEquals("final_synthesis", context.stage)
        assertEquals("REVIEW_SAVED_RECOVERY", context.recoveryAction)
        assertEquals(true, context.requiresReconciliation)
        assertEquals(false, context.retryable)
        assertEquals(false, context.resumeAllowed)
        assertEquals("INCIDENT", diagnostics.area)
        assertEquals(JsonPrimitive("APPLICATION"), diagnostics.values["incident_origin"])
        assertEquals(JsonPrimitive("TYPED_EVIDENCE"), diagnostics.values["incident_evidence_status"])
        assertEquals(JsonPrimitive("EXPLICIT_CAUSE"), diagnostics.values["causal_provenance"])
        assertEquals(JsonPrimitive("COMBINED_APPEND_REMOTE_COMPLETION_UNKNOWN"), diagnostics.values["causal_failure_code"])
        assertTrue(IssueReportCodes.APPLICATION_FAILURE_CAUSES_FEATURE in diagnostics.requiredServiceFeatures())
        assertEquals(JsonPrimitive(IssueReportContext.identifierHash("incident-cause:EXPLICIT_CAUSE", "private-snapshot:private-revision:0")), diagnostics.values["causal_id_hash"])
        assertEquals(JsonPrimitive(IssueReportContext.identifierHash("chat-error-code", failure.errorCode)), diagnostics.values["original_error_code_hash"])
        assertNull(context.dispatched)
        assertNull(context.remoteAcceptance)
        assertNull(context.httpStatus)
        assertNull(context.invocationIdHash)
        assertTrue(context.unavailableFields.containsAll(listOf("dispatched", "remoteAcceptance", "httpStatus", "invocationIdHash")))
        assertTrue(IssueReportContext.validDiagnosticsIn(IssueReport.json.encodeToJsonElement(IssueReportContext.serializer(), context)))
        assertFalse(report.approvedPayload().contains("private-"))
    }

    @Test fun anUnownedAppendCodeCannotInventTheApplicationReviewClassification() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val fields = mapOf(
            "failed_stage" to "final_synthesis",
            "failure_origin" to "APPLICATION",
            "requires_reconciliation" to true,
            "retryable" to false,
            "resume_allowed" to false,
            "request_replay_allowed" to false,
            "recovery_action" to "REVIEW_SAVED_RECOVERY"
        )
        for ((index, incomplete) in listOf(emptyMap(), fields - "failure_origin", fields + ("failure_origin" to "PROVIDER"), fields + ("retryable" to true), fields + ("requires_reconciliation" to false)).withIndex()) {
            IssueReportIncidents.chatFailure("COMBINED_APPEND_REMOTE_COMPLETION_UNKNOWN", false, null, incomplete + ("run_id" to "incomplete-$index"))
            val report = IssueReportIncidents.pending.value.last()
            assertEquals("COMBINED_APPEND_REMOTE_COMPLETION_UNKNOWN", report.errorCode)
            assertFalse(report.errorCode == "REMOTE_OUTCOME_UNKNOWN")
            val context = requireNotNull(report.context)
            assertEquals(incomplete["recovery_action"], context.recoveryAction)
            assertEquals(incomplete["retryable"], context.retryable)
            assertEquals(incomplete["resume_allowed"], context.resumeAllowed)
            assertEquals(incomplete["requires_reconciliation"], context.requiresReconciliation)
            assertEquals(JsonPrimitive("UNAVAILABLE"), context.diagnostics?.values?.get("causal_provenance"))
            assertNull(context.dispatched)
            assertNull(context.remoteAcceptance)
            assertNull(context.httpStatus)
            assertNull(context.invocationIdHash)
        }
    }

    @Test fun groupedQuotaReportsKeepImmutableApprovalSnapshotsAndLaterOccurrences() = runBlocking {
        LocalDiagnosticsPolicy.setEnabled(true)
        val fields = mapOf(
            "diagnostic_area" to "PROVIDER",
            "provider" to "OPENAI",
            "failed_stage" to "provider_generation",
            "profile_hash" to "a".repeat(64),
            "model_hash" to "b".repeat(64),
            "provider_configuration_hash" to "e".repeat(64),
            "provider_failure_kind" to "BUDGET",
            "provider_budget_kind" to "UNKNOWN",
            "provider_budget_retry" to "AFTER_CONFIGURATION_CHANGE",
            "request_replay_allowed" to false
        )
        IssueReportIncidents.chatFailure("SOURCE_PAYMENT_REQUIRED", false, null, fields + ("run_id" to "quota-run-1"), "quota-invocation-1")
        val preview = IssueReportIncidents.pending.value.single()
        IssueReportIncidents.retainCorrelation(preview)
        IssueReportIncidents.chatFailure("SOURCE_PAYMENT_REQUIRED", false, null, fields + ("run_id" to "quota-run-2"), "quota-invocation-2")
        val grouped = IssueReportIncidents.pending.value.single()
        assertNotEquals(preview.reportId, grouped.reportId)
        assertEquals(JsonPrimitive(2), grouped.context?.diagnostics?.values?.get("provider_quota_occurrences"))
        IssueReportIncidents.retainCorrelation(grouped)
        // Completing a Send from an older open preview cannot dismiss newer evidence.
        IssueReportIncidents.retainCorrelation(preview)
        IssueReportIncidents.dismiss(preview.reportId)
        assertEquals(grouped, IssueReportIncidents.pending.value.single())
        IssueReportIncidents.chatFailure("SOURCE_PAYMENT_REQUIRED", false, null, fields + ("run_id" to "quota-run-3"), "quota-invocation-3")
        val latest = IssueReportIncidents.pending.value.single()
        assertNotEquals(grouped.reportId, latest.reportId)
        assertEquals(JsonPrimitive(3), latest.context?.diagnostics?.values?.get("provider_quota_occurrences"))
        IssueReportIncidents.retainCorrelation(latest)
        val retained = IssueReportIncidents.correlationSnapshot().associateBy { it["reportId"] }
        assertTrue(retained.containsKey(JsonPrimitive(preview.reportId)))
        assertTrue(retained.containsKey(JsonPrimitive(grouped.reportId)))
        assertTrue(retained.containsKey(JsonPrimitive(latest.reportId)))
    }

    @Test fun missingSavedReplayPageRetainsTheBoundedSubtypeThroughIncidentCaptureAndRestore() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val fields = mapOf(
            "failed_stage" to "planning",
            "failure_origin" to "APPLICATION",
            "dispatched" to false,
            "replay_budget_state" to "REQUIRED_SAVED_PAGE_NOT_PRESENT",
            "pending_saved_page_count" to 1,
            "replay_allowance" to 24000,
            "replay_tokens" to 9728,
            "replay_exchange_count" to 11,
            "saved_page_body" to "PRIVATE_SOURCE_BODY"
        )
        IssueReportIncidents.chatFailure("REPLAY_EVIDENCE_REQUIRED", false, null, fields)
        val report = IssueReportIncidents.pending.value.single()
        val diagnostics = requireNotNull(report.context?.diagnostics)
        val restored = requireNotNull(IssueReportDiagnostics.fromJson(IssueReport.json.encodeToJsonElement(IssueReportDiagnostics.serializer(), diagnostics)))
        assertEquals(JsonPrimitive("REQUIRED_SAVED_PAGE_NOT_PRESENT"), restored.values["replay_budget_state"])
        assertEquals(JsonPrimitive(1), restored.values["pending_saved_page_count"])
        assertEquals(JsonPrimitive(9728), restored.values["replay_tokens"])
        assertEquals(JsonPrimitive(24000), restored.values["replay_allowance"])
        assertEquals(JsonPrimitive(11), restored.values["replay_exchange_count"])
        assertTrue(IssueReportDiagnostics.SAVED_PAGE_REPLAY_FEATURE in restored.requiredServiceFeatures())
        assertFalse(report.approvedPayload().contains("PRIVATE_SOURCE_BODY"))
        for (wrong in listOf(fields + ("dispatched" to true), fields + ("failed_stage" to "tool_precheck"), fields + ("failure_origin" to "PROVIDER"))) {
            val other = IssueReportIncidentCapsule.fields(ReportFeature.CHAT, "CHAT_FAILURE", "REPLAY_EVIDENCE_REQUIRED", wrong)
            assertTrue(IssueReportDiagnostics.replayBudgetFields.none { it in other })
        }
    }

    @Test fun verificationReserveStopKeepsTheTypedReasonWithoutRenewingOrExhaustingTheBudget() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val fields = mapOf(
            "failed_stage" to "acceptance_verification",
            "diagnostic_area" to "ACCEPTANCE",
            "diagnostic_capture_mode" to "INCIDENT",
            "reason_code" to "UNVERIFIED_ACCEPTANCE_CRITERIA",
            "resume_allowed" to false,
            "required_criteria" to 4,
            "verified_criteria" to 0,
            "remaining_criteria" to 4,
            "effective_call_limit" to 64,
            "used_calls" to 62,
            "remaining_calls" to 2,
            "verification_reserve" to 2,
            "message" to "private task and source"
        )
        IssueReportIncidents.chatFailure("VERIFICATION_RESERVE_REACHED", false, null, fields)
        val report = IssueReportIncidents.pending.value.single()
        assertEquals("GITHUB_TASK_INCOMPLETE", report.errorCode)
        val captured = requireNotNull(report.context)
        assertEquals("VERIFICATION_RESERVE_REACHED", captured.reasonCode)
        assertEquals("acceptance_verification", captured.stage)
        assertEquals(false, captured.resumeAllowed)
        assertEquals(0, captured.verifiedCriteria)
        assertEquals(4, captured.remainingCriteria)
        assertNull(captured.dispatched)
        assertNull(captured.remoteAcceptance)
        assertEquals(JsonPrimitive(62), captured.diagnostics?.values?.get("used_calls"))
        assertEquals(JsonPrimitive(2), captured.diagnostics?.values?.get("remaining_calls"))
        assertEquals(JsonPrimitive(2), captured.diagnostics?.values?.get("verification_reserve"))
        assertTrue(IssueReportContext.validDiagnosticsIn(IssueReport.json.encodeToJsonElement(IssueReportContext.serializer(), captured).jsonObject))
        assertFalse(report.approvedPayload().contains("private task"))
    }

    @Test fun reserveCodeDoesNotReplaceProviderOrUnknownOutcomeEvidence() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val variants = listOf(
            mapOf<String, Any?>("failed_stage" to "provider_generation"),
            mapOf("failed_stage" to "acceptance_verification", "dispatched" to true),
            mapOf("failed_stage" to "acceptance_verification", "requires_reconciliation" to true),
            mapOf("failed_stage" to "acceptance_verification", "remote_acceptance" to "UNKNOWN"),
            mapOf("failed_stage" to "acceptance_verification", "remote_acceptance" to "YES")
        )
        variants.forEachIndexed { index, fields ->
            IssueReportIncidents.chatFailure("VERIFICATION_RESERVE_REACHED", false, null, fields + ("run_id" to "private-run-$index"))
            val report = IssueReportIncidents.pending.value.last()
            assertEquals("CHAT_FAILED", report.errorCode)
            assertFalse(report.context?.reasonCode == "VERIFICATION_RESERVE_REACHED")
        }
        IssueReportIncidents.chatFailure(null, false, null, mapOf("run_id" to "private-lookalike", "failed_stage" to "acceptance_verification", "message" to "VERIFICATION_RESERVE_REACHED"))
        assertEquals("CHAT_FAILED", IssueReportIncidents.pending.value.last().errorCode)
    }

    @Test fun internalVerificationFaultPublishesSafeCauseAndApplicationFramesInsteadOfEvidenceMissing() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val fault = dev.chungjungsoo.gptmobile.data.github.GitHubVerificationFault.partial(
            ClassCastException("private evidence and credential"),
            dev.chungjungsoo.gptmobile.data.github.GitHubVerificationFault.Phase.CLAIM_PLANNING,
            emptyMap(),
            null
        ).failure
        IssueReportIncidents.chatFailure(fault.errorCode, false, null, requireNotNull(fault.failureDetails))
        val report = IssueReportIncidents.pending.value.single()
        assertEquals("GITHUB_VERIFICATION_INTERNAL_ERROR", report.errorCode)
        assertEquals("ClassCastException", report.errorType)
        assertTrue(report.frames.any { it.contains("IssueReportIncidentsTest") })
        assertEquals(JsonPrimitive("CLAIM_PLANNING"), report.context?.diagnostics?.values?.get("verification_phase"))
        assertEquals("INSPECT_VERIFICATION_FAILURE", report.context?.recoveryAction)
        assertTrue(report.context?.exceptionFingerprint != null)
        assertFalse(report.approvedPayload().contains("private evidence"))
    }

    @Test fun checkpointMismatchAndPayloadRejectionKeepDistinctPublicCauses() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val expected = dev.chungjungsoo.gptmobile.data.network.GitHubProviderCheckpoint("a".repeat(64), "b".repeat(64))
        val observed = buildJsonObject {
            put("state", "TOOL_RESULTS_READY")
            put("private_field", "private checkpoint body")
        }
        val mismatch = ProviderRecoveryFailure("PROVIDER_WAIT_CHECKPOINT_CHANGED", correlation = ProviderRecoveryFailure.checkpointCorrelation(expected, observed)).event()
        IssueReportIncidents.chatFailure(mismatch.errorCode, false, null, requireNotNull(mismatch.failureDetails))
        val report = IssueReportIncidents.pending.value.single()
        assertEquals("PROVIDER_WAIT_CHECKPOINT_CHANGED", report.errorCode)
        val values = requireNotNull(report.context?.diagnostics?.values)
        assertEquals(JsonPrimitive("STATE_CHANGED"), values["checkpoint_mismatch_reason"])
        assertEquals(JsonPrimitive("TOOL_RESULTS_READY"), values["observed_checkpoint_state"])
        assertTrue(values["provider_wait_observed_checkpoint_hash"] != null)
        assertFalse(report.approvedPayload().contains("private checkpoint body"))
        assertFalse(report.approvedPayload().contains("b".repeat(64)))

        val rejected = dev.chungjungsoo.gptmobile.data.agent.OutputContinuationFailure.opening(
            dev.chungjungsoo.gptmobile.data.network.ProviderHttpFailure(413, null, knownNotAccepted = true),
            dev.chungjungsoo.gptmobile.data.agent.ContinuationTrigger.RESTORED_DRAFT,
            100,
            1,
            6144
        )
        IssueReportIncidents.chatFailure(rejected.errorCode, false, null, requireNotNull(rejected.failureDetails) + ("provider" to JsonPrimitive("OPENROUTER")))
        val payload = IssueReportIncidents.pending.value.single { it.errorCode == "PROVIDER_PAYLOAD_ERROR" }
        assertEquals(413, payload.context?.httpStatus)
        assertEquals(JsonPrimitive("HTTP_REJECTED"), payload.context?.diagnostics?.values?.get("continuation_cause"))
        assertEquals("REPLAN_REQUEST_BUDGET", payload.context?.recoveryAction)
    }

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    @After
    fun reset() {
        IssueReportIncidents.initialize(context)
        LocalDiagnosticsPolicy.setEnabled(false)
        IssueReportIncidents.privacyChanged(false)
        IssueReportIncidents.debugPreferenceChanged(false)
        IssueReportIncidents.clearRecent()
    }

    private fun selectionError() = dev.chungjungsoo.gptmobile.data.context.GitHubProfileSelectionRejected(
        profileMatches = false,
        registeredProfilePresent = true,
        modelMatches = false,
        requestedProfileHash = "a".repeat(64),
        requestedModelHash = "b".repeat(64),
        selectedProfileHash = "c".repeat(64),
        registeredModelHash = "d".repeat(64)
    )

    private fun assertCollectedSelectionDispatchUnavailable(report: IssueReport) {
        val context = requireNotNull(report.context)
        val diagnostic = requireNotNull(context.diagnostics)
        assertEquals("GITHUB_PROFILE_LOCKED", report.errorCode)
        assertEquals("provider_admission", context.stage)
        assertNull(context.dispatched)
        assertNull(context.remoteAcceptance)
        assertTrue("dispatched" in context.unavailableFields)
        assertTrue("remoteAcceptance" in context.unavailableFields)
        assertEquals(false, context.retryable)
        assertEquals("RETRY_AFTER_CONFIGURATION_CHANGE", context.recoveryAction)
        assertEquals("PROVIDER", diagnostic.area)
        assertEquals(JsonPrimitive("ADMISSION"), diagnostic.values["provider_failure_stage"])
        assertEquals(JsonPrimitive("GITHUB_PROFILE_LOCKED"), diagnostic.values["provider_failure_code"])
        assertEquals(JsonPrimitive("APPLICATION"), diagnostic.values["incident_origin"])
        assertEquals(JsonPrimitive(false), diagnostic.values["request_replay_allowed"])
        for ((key, value) in selectionError().failureFields()) assertEquals(key, value, diagnostic.values[key])
        assertTrue("PROFILE_SELECTION_EVIDENCE_V1" in diagnostic.requiredServiceFeatures())
        assertFalse(diagnostic.values.containsKey("chat_failure_code_state"))
        val payload = report.approvedPayload()
        val serialized = IssueReport.json.parseToJsonElement(payload).jsonObject.getValue("context").jsonObject
        assertFalse(serialized.containsKey("dispatched"))
        assertFalse(serialized.containsKey("remoteAcceptance"))
        assertTrue(setOf("attempt_dispatch_state", "dispatch_state", "execution_dispatch_state", "dispatched", "remote_acceptance", "partial_output_preserved").none { it in diagnostic.values })
        assertFalse(payload.contains("PRIVATE_"))
    }

    @Test fun actualProfileSelectionProjectionKeepsDispatchUnavailableForBothInputs() {
        LocalDiagnosticsPolicy.setEnabled(true)
        for (partial in listOf(false, true)) {
            val error = selectionError()
            val detail = requireNotNull(dev.chungjungsoo.gptmobile.data.network.providerExceptionDetails(error, partial))
            val fields = requireNotNull(detail.failureDetails)
            assertTrue(setOf("attempt_dispatch_state", "dispatch_state", "dispatchState", "executionState", "dispatched", "inference_dispatched", "remote_acceptance", "remoteAcceptance", "partial_output_preserved").none { it in fields })
            IssueReportIncidents.chatFailure(
                detail.code,
                false,
                error,
                fields + mapOf("provider_kind" to "LLAMA", "run_id" to "selection-$partial", "raw_profile_uid" to "PRIVATE_PROFILE", "raw_model" to "PRIVATE_MODEL")
            )
            assertCollectedSelectionDispatchUnavailable(IssueReportIncidents.pending.value.last())
        }
    }

    @Test fun resumedSelectionCollectorKeepsEarlierZeroOutput429ReportSeparateFromFreshFence() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val earlierFence = dev.chungjungsoo.gptmobile.data.context.PreparationReplayFence()
        earlierFence.dispatched()
        IssueReportIncidents.chatFailure(
            "PROVIDER_RATE_LIMITED",
            true,
            null,
            mapOf("run_id" to "retained-run", "provider_kind" to "LLAMA", "diagnostic_area" to "PROVIDER", "failed_stage" to "provider_generation", "http_status" to 429, "dispatched" to earlierFence.hasAttempted, "remote_acceptance" to "NO", "output_tokens" to 0)
        )
        val earlier = IssueReportIncidents.pending.value.single()
        val approvedEarlier = earlier.approvedPayload()
        val resumedFence = dev.chungjungsoo.gptmobile.data.context.PreparationReplayFence()
        assertTrue(earlierFence.hasAttempted)
        assertFalse(resumedFence.hasAttempted)
        val error = selectionError()
        val detail = requireNotNull(dev.chungjungsoo.gptmobile.data.network.providerExceptionDetails(error, resumedFence.hasAttempted))
        IssueReportIncidents.chatFailure(detail.code, false, error, requireNotNull(detail.failureDetails) + mapOf("run_id" to "retained-run", "provider_kind" to "LLAMA"))
        assertEquals(2, IssueReportIncidents.pending.value.size)
        assertCollectedSelectionDispatchUnavailable(IssueReportIncidents.pending.value.last())
        val retained = IssueReportIncidents.pending.value.first()
        assertEquals(earlier, retained)
        assertEquals(approvedEarlier, retained.approvedPayload())
        assertEquals(true, retained.context?.dispatched)
        assertEquals("NO", retained.context?.remoteAcceptance)
        assertEquals(429, retained.context?.httpStatus)
        assertEquals(JsonPrimitive(0), retained.context?.diagnostics?.values?.get("output_tokens"))
    }

    private fun cooldownError(secondary: Boolean = false): GitHubCooldownActive {
        val manager = GitHubRateLimitManager()
        manager.record(headersOf("X-RateLimit-Resource" to listOf("core"), "X-RateLimit-Remaining" to listOf("0"), "X-RateLimit-Reset" to listOf("130")), nowMillis = 100_000L)
        if (secondary) manager.cooldown(30L, 100_000L)
        return runCatching { manager.requireAvailable(if (secondary) "search" else "core", 110L) }.exceptionOrNull() as GitHubCooldownActive
    }

    private fun assertCollectedCooldownDispatchUnavailable(report: IssueReport, error: GitHubCooldownActive) {
        val context = requireNotNull(report.context)
        val diagnostic = requireNotNull(context.diagnostics)
        assertEquals("GITHUB_COOLDOWN_ACTIVE", report.errorCode)
        assertEquals("repository_admission", context.stage)
        assertNull(context.dispatched)
        assertNull(context.remoteAcceptance)
        assertNull(context.httpStatus)
        assertTrue(context.unavailableFields.containsAll(listOf("dispatched", "remoteAcceptance", "httpStatus")))
        assertEquals(false, context.retryable)
        assertEquals(20_000L, context.retryAfterMillis)
        assertEquals("RETRY_AFTER_BACKOFF", context.recoveryAction)
        assertEquals("PROVIDER", diagnostic.area)
        assertEquals(JsonPrimitive("ADMISSION"), diagnostic.values["provider_failure_stage"])
        assertEquals(JsonPrimitive("GITHUB_COOLDOWN_ACTIVE"), diagnostic.values["provider_failure_code"])
        assertEquals(JsonPrimitive("APPLICATION"), diagnostic.values["incident_origin"])
        assertEquals(JsonPrimitive(false), diagnostic.values["request_replay_allowed"])
        for (key in IssueReportDiagnostics.githubCooldownFields) assertEquals(key, error.failureFields()[key], diagnostic.values[key])
        assertTrue("GH_COOLDOWN_V1" in diagnostic.requiredServiceFeatures())
        assertFalse(diagnostic.values.containsKey("chat_failure_code_state"))
        val payload = report.approvedPayload()
        val serialized = IssueReport.json.parseToJsonElement(payload).jsonObject.getValue("context").jsonObject
        assertTrue(listOf("dispatched", "remoteAcceptance", "httpStatus").none { it in serialized })
        assertTrue(setOf("attempt_dispatch_state", "dispatch_state", "execution_dispatch_state", "dispatched", "remote_acceptance", "partial_output_preserved").none { it in diagnostic.values })
        assertFalse(payload.contains("PRIVATE_"))
    }

    @Test fun actualCooldownCollectorKeepsOptionalSnapshotAndAggregateFactsUnavailable() {
        LocalDiagnosticsPolicy.setEnabled(true)
        for (secondary in listOf(false, true)) {
            val error = cooldownError(secondary)
            for ((wrapped, captured) in listOf(error, GitHubRequestRejected(0, "PRIVATE_WRAPPER").apply { initCause(error) }).withIndex()) {
                for (partial in listOf(false, true)) {
                    val detail = requireNotNull(dev.chungjungsoo.gptmobile.data.network.providerExceptionDetails(captured, partial))
                    val fields = requireNotNull(detail.failureDetails)
                    assertTrue(setOf("attempt_dispatch_state", "dispatch_state", "dispatchState", "executionState", "dispatched", "inference_dispatched", "remote_acceptance", "remoteAcceptance", "partial_output_preserved", "http_status").none { it in fields })
                    IssueReportIncidents.chatFailure(
                        detail.code,
                        false,
                        captured,
                        fields + mapOf("provider_kind" to "LLAMA", "run_id" to "cooldown-$secondary-$wrapped-$partial", "raw_resource" to "PRIVATE_RESOURCE", "raw_headers" to "PRIVATE_HEADERS_TOKEN")
                    )
                    assertCollectedCooldownDispatchUnavailable(IssueReportIncidents.pending.value.last(), error)
                }
            }
        }
    }

    @Test fun resumedCooldownCollectorKeepsEarlierZeroOutput429SeparateFromFreshFence() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val earlierFence = dev.chungjungsoo.gptmobile.data.context.PreparationReplayFence()
        earlierFence.dispatched()
        IssueReportIncidents.chatFailure(
            "PROVIDER_RATE_LIMITED",
            true,
            null,
            mapOf("run_id" to "retained-run", "provider_kind" to "LLAMA", "diagnostic_area" to "PROVIDER", "failed_stage" to "provider_generation", "http_status" to 429, "dispatched" to earlierFence.hasAttempted, "remote_acceptance" to "NO", "output_tokens" to 0)
        )
        val earlier = IssueReportIncidents.pending.value.single()
        val approvedEarlier = earlier.approvedPayload()
        val resumedFence = dev.chungjungsoo.gptmobile.data.context.PreparationReplayFence()
        assertTrue(earlierFence.hasAttempted)
        assertFalse(resumedFence.hasAttempted)
        val error = cooldownError()
        val detail = requireNotNull(dev.chungjungsoo.gptmobile.data.network.providerExceptionDetails(error, resumedFence.hasAttempted))
        IssueReportIncidents.chatFailure(detail.code, false, error, requireNotNull(detail.failureDetails) + mapOf("run_id" to "retained-run", "provider_kind" to "LLAMA"))
        assertEquals(2, IssueReportIncidents.pending.value.size)
        assertCollectedCooldownDispatchUnavailable(IssueReportIncidents.pending.value.last(), error)
        val retained = IssueReportIncidents.pending.value.first()
        assertEquals(earlier, retained)
        assertEquals(approvedEarlier, retained.approvedPayload())
        assertEquals(true, retained.context?.dispatched)
        assertEquals("NO", retained.context?.remoteAcceptance)
        assertEquals(429, retained.context?.httpStatus)
        assertEquals(JsonPrimitive(0), retained.context?.diagnostics?.values?.get("output_tokens"))
    }

    @Test fun actualGitHubRateResponseCollectorKeepsItsHttpSourceAndMissingDeadlineDistinct() {
        LocalDiagnosticsPolicy.setEnabled(true)
        for (code in listOf("GITHUB_PRIMARY_RATE_LIMITED", "GITHUB_SECONDARY_RATE_LIMITED")) {
            val status = if (code == "GITHUB_PRIMARY_RATE_LIMITED") 403 else 429
            for (measured in listOf(false, true)) {
                val headers = if (measured) headersOf("X-RateLimit-Resource" to listOf("core"), "X-RateLimit-Remaining" to listOf("0"), "X-RateLimit-Reset" to listOf("130")) else headersOf()
                val responseEvidence = requireNotNull(GitHubRateLimitResponseEvidence.fromResponse(status, code, headers, 100_000L))
                val error = GitHubRequestRejected(status, "PRIVATE_HTTP_BODY_TOKEN", responseEvidence)
                for (partial in listOf(false, true)) {
                    val detail = requireNotNull(dev.chungjungsoo.gptmobile.data.network.providerExceptionDetails(error, partial, nowMillis = 999_000L))
                    IssueReportIncidents.chatFailure(detail.code, false, error, requireNotNull(detail.failureDetails) + mapOf("run_id" to "$code-$measured-$partial", "provider_kind" to "LLAMA"))
                    val report = IssueReportIncidents.pending.value.last()
                    val context = requireNotNull(report.context)
                    val capture = requireNotNull(context.diagnostics)
                    assertEquals(code, report.errorCode)
                    assertEquals("LLAMA", context.provider)
                    assertEquals("tool_execution", context.stage)
                    assertEquals(status, context.httpStatus)
                    assertNull(context.dispatched)
                    assertNull(context.remoteAcceptance)
                    assertTrue(context.unavailableFields.containsAll(listOf("dispatched", "remoteAcceptance")))
                    assertEquals(false, context.retryable)
                    assertEquals("RETRY_AFTER_BACKOFF", context.recoveryAction)
                    assertEquals(if (measured) 30_000L else null, context.retryAfterMillis)
                    assertEquals(JsonPrimitive(code), capture.values["provider_failure_code"])
                    assertEquals(JsonPrimitive("TOOL_EXECUTION"), capture.values["provider_failure_domain"])
                    assertEquals(JsonPrimitive("TOOL"), capture.values["incident_origin"])
                    assertEquals(JsonPrimitive(false), capture.values["request_replay_allowed"])
                    for (key in IssueReportDiagnostics.githubCooldownFields) assertEquals(key, responseEvidence[key], capture.values[key])
                    assertTrue("GH_COOLDOWN_V1" in capture.requiredServiceFeatures())
                    val payload = report.approvedPayload()
                    val serialized = IssueReport.json.parseToJsonElement(payload).jsonObject.getValue("context").jsonObject
                    assertFalse(serialized.containsKey("dispatched"))
                    assertFalse(serialized.containsKey("remoteAcceptance"))
                    assertTrue(setOf("attempt_dispatch_state", "dispatch_state", "execution_dispatch_state", "dispatched", "remote_acceptance", "partial_output_preserved").none { it in capture.values })
                    assertFalse(payload.contains("PRIVATE_"))
                }
            }
        }
    }

    @Test
    fun baselineQuestionIsNotAProviderFailureIncident() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val fields = mapOf("failed_stage" to "review_comparison", "dispatched" to false, "next_action" to "SELECT_REVIEW_BASELINE")
        IssueReportIncidents.chatFailure("REVIEW_INPUT_REQUIRED", false, null, fields)
        assertTrue(IssueReportIncidents.pending.value.isEmpty())
        IssueReportIncidents.chatFailure("GITHUB_REVIEW_COMPARISON_REQUIRED", false, null, fields)
        assertEquals(1, IssueReportIncidents.pending.value.size)
    }

    @Test
    fun debugOptInProducesOneReportForTheSameObservedAttemptAndOnlyProjectedLogs() {
        IssueReportIncidents.chatFailure("LOCAL_PREFILL_TIMEOUT", false)
        assertTrue(IssueReportIncidents.pending.value.isEmpty())

        LocalDiagnosticsPolicy.setEnabled(true)
        IssueReportIncidents.log("Android", "E", tracking = true)
        IssueReportIncidents.log("VoiceEngine", "I", tracking = false)
        repeat(2) { IssueReportIncidents.chatFailure("LOCAL_PREFILL_TIMEOUT", false, null, mapOf("run_id" to "owned-run", "invocation_id" to "owned-attempt")) }
        val report = IssueReportIncidents.pending.value.single()
        assertEquals("LOCAL_PREFILL_TIMEOUT", report.errorCode)
        assertEquals("chat", report.feature)
        assertTrue(report.events.any { it.endsWith("I voice") })
        assertTrue(report.events.any { it.endsWith("E chat LOCAL_PREFILL_TIMEOUT") })
        assertFalse(report.events.any { "Android" in it })
    }

    @Test
    fun temporarySessionSuppressesLogsAndDebugReports() {
        LocalDiagnosticsPolicy.setEnabled(true)
        IssueReportIncidents.log("VoiceEngine", "I", tracking = false)
        IssueReportIncidents.privacyChanged(true)
        IssueReportIncidents.chatFailure(null, false)
        IssueReportIncidents.log("VoiceEngine", "E", tracking = true)
        assertTrue(IssueReportIncidents.pending.value.isEmpty())
        assertTrue(IssueReportIncidents.recentEvents().isEmpty())
    }

    @Test
    fun nonfatalFailureRetainsSpecificCodeAndSafeFramesWithoutPrivateExceptionText() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val error = SecurityException("private microphone request details")
        error.stackTrace = arrayOf(
            StackTraceElement("dev.chungjungsoo.gptmobile.data.voice.MoonshineVoiceRecognizer", "capture", "MoonshineVoiceRecognizer.kt", 204),
            StackTraceElement("other.custom.PrivateClass", "method", "Private.java", 12)
        )

        IssueReportIncidents.failure(ReportFeature.VOICE, "VOICE_MICROPHONE_PERMISSION_REQUIRED", error)

        val report = IssueReportIncidents.pending.value.single()
        assertEquals("VOICE_MICROPHONE_PERMISSION_REQUIRED", report.errorCode)
        assertEquals("SecurityException", report.errorType)
        assertEquals(listOf("dev.chungjungsoo.gptmobile.data.voice.MoonshineVoiceRecognizer.capture:204"), report.frames)
        val raw = IssueReport.json.encodeToString(IssueReport.serializer(), report)
        assertFalse(raw.contains("private microphone request details"))
        assertFalse(raw.contains("PrivateClass"))
    }

    @Test fun replayCapacityFailureReportsOnlyCurrentPlanningEvidence() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val fields = mapOf(
            "failed_stage" to "planning",
            "failure_origin" to "APPLICATION",
            "dispatched" to false,
            "replay_budget_state" to "NO_CONTINUATION_ALLOWANCE",
            "replay_allowance" to 0,
            "replay_exchange_count" to 2
        )
        IssueReportIncidents.chatFailure("REPLAY_EVIDENCE_REQUIRED", false, null, fields)
        val report = IssueReportIncidents.pending.value.single()
        assertEquals("REPLAY_EVIDENCE_REQUIRED", report.errorCode)
        val diagnostics = requireNotNull(report.context?.diagnostics)
        assertEquals(JsonPrimitive("NO_CONTINUATION_ALLOWANCE"), diagnostics.values["replay_budget_state"])
        assertEquals(JsonPrimitive(0), diagnostics.values["replay_allowance"])
        assertEquals(JsonPrimitive(2), diagnostics.values["replay_exchange_count"])
        assertFalse("replay_tokens" in diagnostics.values)
        assertTrue("REPLAY_BUDGET_EVIDENCE_V1" in diagnostics.requiredServiceFeatures())
        val other = IssueReportIncidentCapsule.fields(ReportFeature.CHAT, "CHAT_FAILURE", "CHAT_FAILED", fields)
        assertTrue(IssueReportDiagnostics.replayBudgetFields.none { it in other })
    }

    @Test fun genericTerminalFailurePreservesSanitizedApplicationFramesAcrossTheFlowBoundary() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val error = IllegalArgumentException("PRIVATE_PROMPT https://private.example/token")
        error.stackTrace = arrayOf(
            StackTraceElement("dev.chungjungsoo.gptmobile.data.agent.ToolCatalogAdmissionKt", "planAuthorizedToolContext", "PRIVATE_FILE", 77),
            StackTraceElement("outside.PRIVATE_CLASS", "secret", "PRIVATE_FILE", 1)
        )
        val captured = IssueReportIncidentCapsule.exceptionFields(error, IssueReportIncidentCapsule.ExceptionCaptureSite.CHAT_REPOSITORY_TERMINAL_CATCH)
        IssueReportIncidents.chatFailure("UNKNOWN", false, null, captured + ("run_id" to "private-run"))
        val report = IssueReportIncidents.pending.value.single()
        assertEquals("CHAT_FAILED", report.errorCode)
        assertEquals("IllegalArgumentException", report.errorType)
        assertEquals(listOf("dev.chungjungsoo.gptmobile.data.agent.ToolCatalogAdmissionKt.planAuthorizedToolContext:77"), report.frames)
        assertEquals(IssueReportContext.exceptionFingerprint(error), report.context?.exceptionFingerprint)
        assertNull(report.context?.stage)
        assertNull(report.context?.dispatched)
        assertNull(report.context?.retryable)
        val approved = report.approvedPayload()
        assertFalse(approved.contains("PRIVATE_"))
        assertFalse(approved.contains("private.example"))
        assertFalse(approved.contains("exception_application_frames"))
        assertFalse(approved.contains("exception_report_type"))
    }

    @Test fun transportedExceptionMetadataCannotPublishArbitraryFrameTextOrUnobservedCaptureSites() {
        val report = IssueReport.debug(ReportFeature.CHAT, "CHAT_FAILED", emptyList())
        val fields = mapOf(
            "incident_capture_site" to "CHAT_REPOSITORY_TERMINAL_CATCH",
            "incident_phase_provenance" to "CAPTURE_BOUNDARY_ONLY",
            "exception_report_type" to "private exception text",
            "exception_application_frames" to JsonArray(
                listOf("outside.private.Class.method:1", "https://private.example/token", "dev.melo.gptmobile.Invalid method:3", "dev.melo.gptmobile.Valid.method:42").map(::JsonPrimitive)
            )
        )
        val projected = report.withCapturedException(fields)
        assertNull(projected.errorType)
        assertEquals(listOf("dev.melo.gptmobile.Valid.method:42"), projected.frames)
        assertEquals(report, report.withCapturedException(fields + ("incident_capture_site" to "private-site")))
        assertEquals(report, report.withCapturedException(fields - "incident_phase_provenance"))
        val bounded = fields + ("exception_application_frames" to JsonArray((1..40).map { JsonPrimitive("dev.melo.gptmobile.Valid.method:$it") }))
        assertEquals(8, report.withCapturedException(bounded).frames.size)
    }

    @Test
    fun differentGenericChatFailureStagesAreNotSuppressedByTheSameErrorCode() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val admission = mapOf("failed_stage" to "provider_admission")
        val synthesis = mapOf("failed_stage" to "final_synthesis")
        IssueReportIncidents.chatFailure("UNRECOGNIZED_CAUSE", false, null, admission)
        IssueReportIncidents.chatFailure("UNRECOGNIZED_CAUSE", false, null, synthesis)
        IssueReportIncidents.chatFailure("UNRECOGNIZED_CAUSE", false, null, admission)

        val reports = IssueReportIncidents.pending.value
        assertEquals(3, reports.size)
        assertEquals(listOf("CHAT_FAILED", "CHAT_FAILED", "CHAT_FAILED"), reports.map { it.errorCode })
        assertEquals(listOf("provider_admission", "final_synthesis", "provider_admission"), reports.map { it.context?.stage })
    }

    @Test
    fun differentSanitizedExceptionFingerprintsAreNotSuppressedByTheSameErrorCode() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val first = IllegalArgumentException("PRIVATE_FIRST_EXCEPTION")
        val second = IllegalStateException("PRIVATE_SECOND_EXCEPTION")
        IssueReportIncidents.chatFailure("UNRECOGNIZED_CAUSE", false, first)
        IssueReportIncidents.chatFailure("UNRECOGNIZED_CAUSE", false, second)
        IssueReportIncidents.chatFailure("UNRECOGNIZED_CAUSE", false, first)

        val reports = IssueReportIncidents.pending.value
        assertEquals(3, reports.size)
        assertEquals(listOf("CHAT_FAILED", "CHAT_FAILED", "CHAT_FAILED"), reports.map { it.errorCode })
        assertTrue(reports.mapNotNull { it.context?.exceptionFingerprint }.distinct().size == 2)
        assertFalse(reports.any { "PRIVATE_" in it.approvedPayload() })
    }

    @Test
    fun distinctKnownChatFailuresAreNotCollapsedIntoOneGenericIncident() {
        LocalDiagnosticsPolicy.setEnabled(true)
        IssueReportIncidents.chatFailure("GATEWAY_ENGINEERING_GITHUB_REQUIRED", false)
        IssueReportIncidents.chatFailure("GATEWAY_REMOTE_SURFACE_NOT_ADMITTED", false)
        IssueReportIncidents.chatFailure("GATEWAY_ENGINEERING_GITHUB_REQUIRED", false)

        assertEquals(
            listOf("GATEWAY_ENGINEERING_GITHUB_REQUIRED", "GATEWAY_REMOTE_SURFACE_NOT_ADMITTED", "GATEWAY_ENGINEERING_GITHUB_REQUIRED"),
            IssueReportIncidents.pending.value.map { it.errorCode }
        )
    }

    @Test
    fun classifiedChatFailuresKeepTheirCodesWithoutExceptionText() {
        LocalDiagnosticsPolicy.setEnabled(true)
        for (message in listOf("BACKEND_TEMPLATE_INVALID: private details", "HTTP 503 private details", "HTTP 401 private details")) {
            val classification = ErrorClassification.classify(IllegalStateException(message))
            IssueReportIncidents.chatFailure(classification.errorCode, false)
        }

        val reports = IssueReportIncidents.pending.value
        assertEquals(listOf("BACKEND_TEMPLATE_INVALID", "SERVICE_UNAVAILABLE", "AUTHENTICATION_FAILED"), reports.map { it.errorCode })
        assertFalse(reports.flatMap { it.events }.any { "private details" in it })

        val adaptiveCode = "GITHUB_ADAPTIVE_PLAN_INCOMPLETE"
        assertEquals("7dcc41180d2d8404c252ea5aaaecf5eb76db4f3a7742187f29e117e0cb6c7663", IssueReportContext.identifierHash("chat-error-code", adaptiveCode))
        IssueReportIncidents.chatFailure(adaptiveCode, false, null, mapOf("failed_stage" to "planning", "operation" to "github_decide", "exception_fingerprint" to "a".repeat(64)))
        val planning = IssueReportIncidents.pending.value.single { it.errorCode == "GITHUB_TASK_INCOMPLETE" }
        assertEquals("planning", planning.context?.stage)
        assertEquals("github_decide", planning.context?.operation)
        assertEquals(JsonPrimitive(IssueReportContext.identifierHash("chat-error-code", adaptiveCode)), planning.context?.diagnostics?.values?.get("original_error_code_hash"))
        assertEquals("a".repeat(64), planning.context?.exceptionFingerprint)
        assertNull(planning.context?.retryable)
    }

    @Test
    fun observedProvider403KeepsPermissionCauseAndDisablesAutomaticRetry() {
        LocalDiagnosticsPolicy.setEnabled(true)
        IssueReportIncidents.chatFailure(
            "HTTP_ERROR",
            false,
            null,
            mapOf(
                "run_id" to "private-permission-run",
                "provider" to "OPENROUTER",
                "failed_stage" to "model_invocation",
                "http_status" to 403,
                "dispatched" to true,
                "remote_acceptance" to "NO",
                "provider_rejection_category" to "PERMISSION",
                "diagnostic_area" to "PROVIDER",
                "message" to "private provider response body"
            )
        )
        val report = IssueReportIncidents.pending.value.single()
        val context = requireNotNull(report.context)
        assertEquals("SOURCE_ACCESS_BLOCKED", report.errorCode)
        assertEquals(403, context.httpStatus)
        assertEquals("OPENROUTER", context.provider)
        assertEquals(true, context.dispatched)
        assertEquals(false, context.retryable)
        assertEquals("RETRY_AFTER_CONFIGURATION_CHANGE", context.recoveryAction)
        assertEquals(JsonPrimitive("PERMISSION"), context.diagnostics?.values?.get("provider_rejection_category"))
        assertFalse(report.approvedPayload().contains("private provider response body"))
        assertFalse(report.approvedPayload().contains("private-permission-run"))

        IssueReportIncidents.chatFailure(
            "HTTP_ERROR",
            false,
            null,
            mapOf(
                "provider" to "OPENROUTER",
                "failed_stage" to "model_invocation",
                "http_status" to 403,
                "remote_acceptance" to "UNKNOWN",
                "provider_rejection_category" to "PERMISSION",
                "run_id" to "unverified-permission"
            )
        )
        assertEquals("CHAT_FAILED", IssueReportIncidents.pending.value.last().errorCode)
    }

    @Test
    fun rejectedProviderResponsesWithoutLegacyStageKeepOnlyTheObservedCause() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val fields = mapOf<String, Any?>(
            "provider" to "OPENROUTER",
            "diagnostic_area" to "PROVIDER",
            "provider_failure_domain" to "PROVIDER",
            "provider_failure_stage" to "GENERATION",
            "provider_failure_code" to "HTTP_ERROR",
            "dispatched" to true,
            "remote_acceptance" to "NO"
        )
        val cases = listOf(
            mapOf("http_status" to 401) to "AUTHENTICATION_FAILED",
            mapOf("http_status" to 400) to "SOURCE_HTTP_ERROR",
            mapOf("http_status" to 404, "provider_rejection_category" to "NOT_FOUND") to "SOURCE_UNAVAILABLE",
            mapOf("http_status" to 404, "provider_rejection_category" to "PERMISSION") to "SOURCE_ACCESS_BLOCKED",
            mapOf("http_status" to 404, "provider_rejection_category" to "UNAVAILABLE") to "SOURCE_UNAVAILABLE",
            mapOf("http_status" to 404, "provider_rejection_category" to "MODEL_UNAVAILABLE") to "SELECTED_MODEL_NOT_AVAILABLE",
            mapOf("failed_stage" to "claim_extraction", "provider_failure_stage" to "CLAIM_VERIFICATION", "http_status" to 400, "provider_rejection_category" to "INVALID_REQUEST") to "PROVIDER_PAYLOAD_ERROR",
            mapOf("failed_stage" to "claim_extraction", "provider_failure_domain" to "APPLICATION_VERIFICATION", "provider_failure_stage" to "CLAIM_VERIFICATION", "http_status" to 400) to "CHAT_FAILED",
            mapOf("http_status" to 404, "remote_acceptance" to "UNKNOWN") to "CHAT_FAILED",
            mapOf("http_status" to 422, "provider_rejection_category" to "INVALID_REQUEST") to "PROVIDER_PAYLOAD_ERROR",
            mapOf("http_status" to 401, "remote_acceptance" to "UNKNOWN", "requires_reconciliation" to true) to "CHAT_FAILED"
        )
        for ((index, case) in cases.withIndex()) {
            IssueReportIncidents.chatFailure("HTTP_ERROR", false, null, fields + case.first + ("run_id" to "rejection-$index"))
            val incident = IssueReportIncidents.pending.value.last()
            assertEquals(case.second, incident.errorCode)
            if (case.second == "AUTHENTICATION_FAILED") assertEquals(false, incident.context?.retryable)
        }
    }

    @Test
    fun freeGenerationOutageAndConfirmedUnsentFailureKeepSeparateRecoveryFacts() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val fields = mapOf<String, Any?>(
            "provider" to "FREE",
            "diagnostic_area" to "PROVIDER",
            "provider_failure_domain" to "PROVIDER",
            "provider_failure_stage" to "GENERATION",
            "provider_failure_code" to "HTTP_ERROR",
            "failed_stage" to "model_invocation",
            "http_status" to 503,
            "retry_after_ms" to 5000L,
            "dispatched" to true,
            "remote_acceptance" to "UNKNOWN",
            "retryable" to false,
            "run_id" to "outage"
        )
        IssueReportIncidents.chatFailure("503", false, null, fields)
        val outage = IssueReportIncidents.pending.value.last()
        assertEquals("SERVICE_UNAVAILABLE", outage.errorCode)
        assertEquals("UNKNOWN", outage.context?.remoteAcceptance)
        assertEquals(5000L, outage.context?.retryAfterMillis)
        assertEquals(false, outage.context?.retryable)
        IssueReportIncidents.chatFailure("503", false, null, fields + mapOf("run_id" to "uncertain", "requires_reconciliation" to true))
        assertEquals("CHAT_FAILED", IssueReportIncidents.pending.value.last().errorCode)
        val unsent = (fields - "http_status" - "failed_stage" - "retry_after_ms") + mapOf(
            "provider_failure_code" to "UNCLASSIFIED_PROVIDER_FAILURE",
            "dispatched" to false,
            "remote_acceptance" to "NO",
            "request_replay_allowed" to false,
            "run_id" to "unsent"
        )
        IssueReportIncidents.chatFailure("CHAT_FAILED", false, null, unsent)
        val failure = IssueReportIncidents.pending.value.last()
        assertEquals("PROVIDER_INVOCATION_FAILED", failure.errorCode)
        assertEquals(false, failure.context?.dispatched)
        assertEquals(false, failure.context?.retryable)
    }

    @Test
    fun rejectedProviderRateLimitKeepsItsCauseWithoutAResumableWait() {
        LocalDiagnosticsPolicy.setEnabled(true)
        IssueReportIncidents.chatFailure(
            "429",
            false,
            null,
            mapOf(
                "failed_stage" to JsonPrimitive("model_invocation"),
                "provider" to JsonPrimitive("OPENROUTER"),
                "http_status" to JsonPrimitive(429),
                "retry_after_ms" to JsonPrimitive(30156L),
                "dispatched" to JsonPrimitive(true),
                "retryable" to JsonPrimitive(true),
                "remote_acceptance" to JsonPrimitive("NO"),
                "message" to "private provider response"
            )
        )

        val report = IssueReportIncidents.pending.value.single()
        assertEquals("PROVIDER_RATE_LIMITED", report.errorCode)
        assertEquals("model_invocation", report.context?.stage)
        assertEquals("OPENROUTER", report.context?.provider)
        assertEquals(429, report.context?.httpStatus)
        assertEquals(30156L, report.context?.retryAfterMillis)
        assertEquals(true, report.context?.dispatched)
        assertEquals(true, report.context?.retryable)
        assertEquals("NO", report.context?.remoteAcceptance)
        assertEquals(null, report.context?.resumeAllowed)
        assertFalse(report.approvedPayload().contains("private provider response"))
    }

    @Test
    fun typedLocalRecoveryFailureRetainsItsCauseWithoutReusingTheOriginalRateLimitOrInvocation() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val original = buildJsonObject {
            put("code", "429")
            put(
                "details",
                buildJsonObject {
                    put("http_status", 429)
                    put("dispatched", true)
                    put("invocation_id", "private-original-invocation")
                    put("message", "private provider reply")
                }
            )
        }
        val correlation = buildJsonObject {
            put("checkpoint_binding", "a".repeat(64))
            put("checkpoint_digest", "b".repeat(64))
            put("resume_claim_id", "11111111-1111-4111-8111-111111111111")
            put("ownership_fence", 3)
            put("run_id", "private-recovery-run")
        }
        val failure = ProviderRecoveryFailure("PROVIDER_WAIT_EVIDENCE_UNAVAILABLE", original, correlation).event()
        IssueReportIncidents.chatFailure(failure.errorCode, true, null, requireNotNull(failure.failureDetails))
        val report = IssueReportIncidents.pending.value.single()
        val context = requireNotNull(report.context)
        assertEquals("PROVIDER_WAIT_EVIDENCE_UNAVAILABLE", report.errorCode)
        assertEquals(7, context.schemaVersion)
        assertEquals("lifecycle", context.stage)
        assertEquals("PROVIDER_WAIT_EVIDENCE_UNAVAILABLE", context.reasonCode)
        assertEquals("REVIEW_SAVED_RECOVERY", context.recoveryAction)
        assertEquals("PROVIDER_RATE_LIMITED", context.originalFailureCode)
        assertEquals(429, context.originalHttpStatus)
        assertEquals(null, context.httpStatus)
        assertEquals(false, context.dispatched)
        assertEquals(false, context.retryable)
        assertEquals(false, context.resumeAllowed)
        assertEquals("NO", context.remoteAcceptance)
        assertEquals(null, context.invocationIdHash)
        assertEquals(3L, context.ownershipFence)
        assertEquals(IssueReportContext.identifierHash("run", "private-recovery-run"), context.runIdHash)
        for (privateValue in listOf("private-original-invocation", "private provider reply", "private-recovery-run", "a".repeat(64), "b".repeat(64), "11111111-1111-4111-8111-111111111111")) assertFalse(report.approvedPayload().contains(privateValue))
    }

    @Test
    fun blockedContinuationKeepsReconciliationEvidenceInTheApprovedReport() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val identity = "a".repeat(64)
        IssueReportIncidents.chatFailure(
            "OUTPUT_CONTINUATION_PENDING_TOOLS",
            false,
            null,
            mapOf(
                "run_id" to "pending-run",
                "failed_stage" to "tool_reconciliation",
                "dispatched" to false,
                "requires_reconciliation" to true,
                "recovery_action" to "RECONCILE_OUTCOME",
                "pending_tool_count" to 2,
                "pending_tool_identity_hashes" to listOf(identity),
                "pending_tool_receipt_state" to "SOME_TERMINAL_RECEIPTS_MISSING",
                "pending_invocation_fingerprints" to listOf("private-invocation")
            )
        )
        val report = IssueReportIncidents.pending.value.single()
        assertEquals("RECONCILIATION_REQUIRED", report.errorCode)
        val context = requireNotNull(report.context)
        assertEquals("RECONCILE_OUTCOME", context.recoveryAction)
        assertTrue("RUN_FAILURE_EVIDENCE_V1" in requireNotNull(context.diagnostics).requiredServiceFeatures())
        assertTrue(report.approvedPayload().contains(identity))
        assertFalse(report.approvedPayload().contains("private-invocation"))
    }

    @Test
    fun providerRateLimitFallbackDoesNotReplaceSpecificFailuresOrUnknownOutcomes() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val fields = mapOf<String, Any?>(
            "failed_stage" to "model_invocation",
            "provider" to "OPENROUTER",
            "http_status" to 429,
            "remote_acceptance" to "NO"
        )
        IssueReportIncidents.chatFailure("COMPLETION_REPAIR_BUDGET_EXHAUSTED", false, null, fields)
        IssueReportIncidents.chatFailure("RECONCILIATION_REQUIRED", false, null, fields)
        IssueReportIncidents.chatFailure("429", false, null, fields + mapOf("requires_reconciliation" to true, "run_id" to "reconciliation-run"))
        IssueReportIncidents.chatFailure("429", false, null, fields + mapOf("remote_acceptance" to "UNKNOWN", "run_id" to "unknown-run"))

        assertEquals(
            listOf("COMPLETION_REPAIR_BUDGET_EXHAUSTED", "RECONCILIATION_REQUIRED", "CHAT_FAILED", "CHAT_FAILED"),
            IssueReportIncidents.pending.value.map { it.errorCode }
        )
    }

    @Test
    fun rateLimitFallbackRequiresTypedProviderRejectionEvidence() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val fields = mapOf<String, Any?>(
            "failed_stage" to "model_invocation",
            "provider" to "OPENROUTER",
            "http_status" to 429,
            "remote_acceptance" to "NO"
        )
        val unrelated = listOf(
            fields + ("failed_stage" to "tool_execution"),
            fields - "provider",
            fields + ("http_status" to "429"),
            fields - "remote_acceptance",
            mapOf("message" to "HTTP 429 private provider response")
        )
        unrelated.forEachIndexed { index, evidence ->
            IssueReportIncidents.chatFailure(null, false, null, evidence + ("run_id" to "unrelated-$index"))
        }

        val reports = IssueReportIncidents.pending.value
        assertEquals(unrelated.size, reports.size)
        assertTrue(reports.all { it.errorCode == "CHAT_FAILED" })
        assertTrue(reports.none { it.approvedPayload().contains("private provider response") })
    }

    @Test
    fun exclusiveRouteChangeReportsReadOnlyAdmissionAndKeepsUncertainOutcomesSeparate() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val code = "GATEWAY_EXCLUSIVE_ROUTE_CHANGED"
        IssueReportIncidents.chatFailure(code, false)
        val report = IssueReportIncidents.pending.value.single()
        assertEquals("GATEWAY_CONVERSATION_READ_ONLY", report.errorCode)
        assertEquals("provider_admission", report.context?.stage)
        assertEquals("RETRY_AFTER_CONFIGURATION_CHANGE", report.context?.recoveryAction)
        assertEquals(false, report.context?.retryable)
        assertEquals(JsonPrimitive(IssueReportContext.identifierHash("chat-error-code", code)), report.context?.diagnostics?.values?.get("original_error_code_hash"))
        IssueReportIncidents.chatFailure(code, false, null, mapOf("remote_acceptance" to "UNKNOWN", "requires_reconciliation" to true))
        val unknown = IssueReportIncidents.pending.value.single { it.context?.requiresReconciliation == true }
        assertEquals("CHAT_FAILED", unknown.errorCode)
        assertNull(unknown.context?.retryable)
    }

    @Test
    fun activeGatewayJobAndExecutionSelectionFailuresKeepDistinctSafeReportCodes() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val conflict = ErrorClassification.classify(IllegalStateException("code=conversation_conflict active_job_id=private-job"))
        IssueReportIncidents.chatFailure(conflict.errorCode, false)
        IssueReportIncidents.chatFailure("EXECUTION_SELECTION_INVALID", false)

        assertEquals(listOf("CONVERSATION_CONFLICT", "EXECUTION_SELECTION_INVALID"), IssueReportIncidents.pending.value.map { it.errorCode })
        assertFalse(IssueReportIncidents.pending.value.flatMap { it.events }.any { "private-job" in it || "active_job_id" in it })
    }

    @Test
    fun reportAllowlistCoversProviderContractsAndSpecificErrorCategories() {
        val specificCategories = ErrorCategory.entries.map { it.name }.toSet() - setOf("CLIENT_CANCELLED", "UNKNOWN")
        val missing = (ProviderContractFailure.codes + specificCategories) - IssueReportCodes.allowed
        assertEquals(emptySet<String>(), missing)
    }

    @Test
    fun typedApplicationRejectionsRemainActionableWithoutChangingUnknownRemoteOutcome() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val codes = listOf("COMBINED_APPEND_REMOTE_COMPLETION_UNKNOWN", "GATEWAY_CONVERSATION_READ_ONLY", "TOOL_BATCH_REJECTED", "TOOL_BATCH_OVERSIZE")
        for (code in codes) {
            IssueReportIncidents.chatFailure(
                code,
                false,
                null,
                mapOf("run_id" to "private-$code", "requires_reconciliation" to true, "remote_acceptance" to "UNKNOWN", "message" to "private provider body")
            )
        }
        val reports = IssueReportIncidents.pending.value
        assertEquals(codes, reports.map { it.errorCode })
        for (report in reports) {
            assertEquals(true, report.context?.requiresReconciliation)
            assertEquals("UNKNOWN", report.context?.remoteAcceptance)
            assertNull(report.context?.retryable)
            assertNull(report.context?.resumeAllowed)
            assertEquals(JsonPrimitive(report.errorCode), report.context?.diagnostics?.values?.get("causal_failure_code"))
            assertFalse(report.toString().contains("private provider body"))
            assertFalse(report.toString().contains("private-${report.errorCode}"))
        }
    }

    @Test
    fun toolFailureRetainsOnlyAnAllowlistedCodeAndNeverTheRawProviderCode() {
        LocalDiagnosticsPolicy.setEnabled(true)
        IssueReportIncidents.log("Tool", "E", tracking = false, code = "INVALID_ARGUMENTS")
        IssueReportIncidents.log("Tool", "E", tracking = false, code = "PRIVATE_PROVIDER_TOKEN_VALUE")
        IssueReportIncidents.chatFailure("PRIVATE_PROVIDER_TOKEN_VALUE", true)

        assertEquals(
            listOf("INVALID_ARGUMENTS", "APP_ERROR", "PROVIDER_RATE_LIMITED"),
            IssueReportIncidents.pending.value.map { it.errorCode }
        )
        assertFalse(IssueReportIncidents.recentEvents().any { "PRIVATE_PROVIDER_TOKEN_VALUE" in it })
    }

    @Test
    fun privateSessionSuppressesDetailedFailureMetadata() {
        LocalDiagnosticsPolicy.setEnabled(true)
        IssueReportIncidents.privacyChanged(true)
        IssueReportIncidents.failure(ReportFeature.VOICE, "VOICE_RECOGNIZER_FAILED", IllegalStateException("private"))
        IssueReportIncidents.log("Tool", "E", tracking = true, code = "INVALID_ARGUMENTS", error = IllegalStateException("private"))

        assertTrue(IssueReportIncidents.pending.value.isEmpty())
        assertTrue(IssueReportIncidents.recentEvents().isEmpty())
    }

    @Test
    fun privacyEligibilityFailuresKeepTypedReasonsOnlyWhenCaptureIsPermitted() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val fields = mapOf(
            "run_id" to "PRIVATE_RUN",
            "failed_stage" to "provider_generation",
            "provider_kind" to "OPENROUTER",
            "privacy_reason_code" to "VERIFICATION_UNAVAILABLE",
            "privacy_status" to "NOT_VERIFIED",
            "dispatched" to true,
            "remote_acceptance" to "UNKNOWN",
            "request_replay_allowed" to false,
            "logical_continuation_allowed" to false,
            "message" to "PRIVATE_PROVIDER_BODY"
        )
        IssueReportIncidents.privacyChanged(true)
        IssueReportIncidents.chatFailure(PrivacyFailureEvidence.CODE, false, null, fields)
        assertTrue(IssueReportIncidents.pending.value.isEmpty())
        assertTrue(IssueReportIncidents.recentEvents().isEmpty())
        assertNull(IssueReportIncidents.diagnosticSnapshot("PROVIDER"))

        IssueReportIncidents.privacyChanged(false)
        IssueReportIncidents.chatFailure(PrivacyFailureEvidence.CODE, false, null, fields)
        val report = IssueReportIncidents.pending.value.single()
        val context = requireNotNull(report.context)
        val diagnostic = requireNotNull(context.diagnostics)
        assertEquals(PrivacyFailureEvidence.CODE, report.errorCode)
        assertEquals("provider_generation", context.stage)
        assertEquals(true, context.dispatched)
        assertEquals("UNKNOWN", context.remoteAcceptance)
        assertEquals(JsonPrimitive("GENERATION"), diagnostic.values["provider_failure_stage"])
        assertEquals(JsonPrimitive("VERIFICATION_UNAVAILABLE"), diagnostic.values["privacy_reason_code"])
        assertEquals(JsonPrimitive("NOT_VERIFIED"), diagnostic.values["privacy_status"])
        assertTrue(PrivacyFailureEvidence.FEATURE in diagnostic.requiredServiceFeatures())
        assertFalse(report.approvedPayload().contains("PRIVATE_"))
    }

    @Test
    fun toolTransportCodesSurviveTheRecorderAndRepeatedMcpFailureIsOneIncident() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val codes = listOf("DNS_RESOLUTION_FAILED", "NETWORK_DISCONNECTED", "CONNECTION_ABORTED", "NETWORK_TIMEOUT", "TLS_FAILURE")
        for (code in codes) {
            val fields = mapOf("run_id" to "transport-run", "call_id" to "transport-$code", "phase" to "tool_execution")
            AppLogRecorder.record("MCP", "private connection details", "E", reportCode = code, reportFields = fields)
            AppLogRecorder.record("Tool", "private tool details", "E", reportCode = code, reportFields = fields)
        }

        assertEquals(codes, IssueReportIncidents.pending.value.map { it.errorCode })
        assertTrue(IssueReportIncidents.pending.value.all { it.context?.operation == "mcp" })
        assertFalse(IssueReportIncidents.recentEvents().any { "private" in it })
    }

    @Test
    fun githubAndModelBlockersRemainDistinctAcrossToolAndChatReports() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val codes = listOf(
            "GITHUB_CIRCUIT_OPEN",
            "GITHUB_PRIMARY_RATE_LIMITED",
            "GITHUB_ENDPOINT_PERMISSION_REQUIRED",
            "GITHUB_LIVE_OBSERVATION_REQUIRED",
            "MCP_INITIALIZATION_SCHEMA_INVALID",
            "SELECTED_MODEL_NOT_LOADED"
        )
        for (code in codes) {
            AppLogRecorder.record("Tool", "private operation context", "E", reportCode = code)
            IssueReportIncidents.chatFailure(code, false)
        }

        assertEquals(codes.flatMap { listOf(it, it) }, IssueReportIncidents.pending.value.map { it.errorCode })
        assertFalse(IssueReportIncidents.pending.value.any { it.errorCode in setOf("APP_ERROR", "CHAT_FAILED") })
        assertFalse(IssueReportIncidents.recentEvents().any { "private" in it })
    }

    @Test
    fun structuredFailureKeepsOnlyTheAllowlistedCodeAndWarningCause() {
        LocalDiagnosticsPolicy.setEnabled(true)
        AppLogRecorder.recordEvent(
            "MCP",
            "private event name",
            mapOf("errorCode" to "MCP_AUTHENTICATION_REQUIRED", "connection" to "private connection"),
            "W"
        )
        AppLogRecorder.recordEvent(
            "Tool",
            "private error event",
            mapOf("error_code" to "GITHUB_CIRCUIT_OPEN", "message" to "private message"),
            "E"
        )

        val report = IssueReportIncidents.pending.value.single()
        assertEquals("GITHUB_CIRCUIT_OPEN", report.errorCode)
        assertTrue(report.events.any { it.endsWith("W tools MCP_AUTHENTICATION_REQUIRED") })
        assertTrue(report.events.any { it.endsWith("E tools GITHUB_CIRCUIT_OPEN") })
        assertFalse(IssueReport.json.encodeToString(IssueReport.serializer(), report).contains("private"))
    }

    @Test
    fun interruptedRunAndUnavailableContinuationKeepTheirDistinctPublicCodes() {
        LocalDiagnosticsPolicy.setEnabled(true)
        for (code in listOf("GITHUB_RUN_INTERRUPTED", "OUTPUT_CONTINUATION_UNAVAILABLE", "OUTPUT_CONTINUATION_NO_PROGRESS", "PROVIDER_INVOCATION_FAILED")) {
            IssueReportIncidents.chatFailure(code, false)
            val report = IssueReportIncidents.pending.value.single { it.errorCode == code }
            assertEquals("chat", report.feature)
            assertTrue(report.events.last().endsWith("E chat $code"))
            assertTrue(report.approvedPayload().contains(code))
        }
    }

    @Test
    fun busyToolTrafficRetainsDistinctCodedWarningsInTheApprovedReport() {
        LocalDiagnosticsPolicy.setEnabled(true)
        IssueReportIncidents.log("MCP", "W", true, "MCP_AUTHENTICATION_REQUIRED")
        repeat(48) {
            IssueReportIncidents.log("Tool", "W", true, "GITHUB_CIRCUIT_OPEN")
            IssueReportIncidents.log("Tool", "I", true, "private-message")
        }
        IssueReportIncidents.failure(ReportFeature.CHAT, "CHAT_FAILED")
        val report = IssueReportIncidents.pending.value.single()
        assertEquals(IssueReport.EVENT_LIMIT, report.events.size)
        assertTrue(report.events.first().endsWith("W tools MCP_AUTHENTICATION_REQUIRED"))
        assertTrue(report.events.any { it.endsWith("W tools GITHUB_CIRCUIT_OPEN") })
        assertTrue(report.events.last().endsWith("E chat CHAT_FAILED"))
        assertFalse(report.approvedPayload().contains("private-message"))
        IssueReportIncidents.privacyChanged(true)
        IssueReportIncidents.privacyChanged(false)
        assertTrue(IssueReportIncidents.recentEvents().isEmpty())
    }

    @Test
    fun structuredFailureNeverInfersACodeFromMessagesOrNonStringFields() {
        LocalDiagnosticsPolicy.setEnabled(true)
        AppLogRecorder.recordEvent(
            "Tool",
            "GITHUB_CIRCUIT_OPEN",
            mapOf("errorCode" to listOf("GITHUB_CIRCUIT_OPEN"), "message" to "GITHUB_CIRCUIT_OPEN", "failure_code" to "PRIVATE_PROVIDER_TOKEN_VALUE"),
            "E"
        )

        val report = IssueReportIncidents.pending.value.single()
        assertEquals("APP_ERROR", report.errorCode)
        assertFalse(report.events.any { "GITHUB_CIRCUIT_OPEN" in it || "PRIVATE_PROVIDER_TOKEN_VALUE" in it })
    }

    @Test
    fun differentRunsAreNotCollapsedOrBorrowedIntoAContextlessFailure() {
        LocalDiagnosticsPolicy.setEnabled(true)
        IssueReportIncidents.chatFailure("CONVERSATION_CONFLICT", false, null, mapOf("run_id" to "first-run", "invocation_id" to "untrusted-alias", "http_status" to 409), "first-invocation")
        IssueReportIncidents.chatFailure("CONVERSATION_CONFLICT", false, null, mapOf("run_id" to "second-run"), "second-invocation")
        IssueReportIncidents.chatFailure("CONVERSATION_CONFLICT", false)

        val reports = IssueReportIncidents.pending.value
        assertEquals(3, reports.size)
        assertEquals(3, reports.map { it.reportId }.distinct().size)
        assertEquals(IssueReportContext.identifierHash("run", "first-run"), reports[0].context?.runIdHash)
        assertEquals(IssueReportContext.identifierHash("invocation", "first-invocation"), reports[0].context?.invocationIdHash)
        assertEquals(IssueReportContext.identifierHash("run", "second-run"), reports[1].context?.runIdHash)
        assertEquals(null, reports[2].context?.runIdHash)
        assertEquals(null, reports[2].context?.invocationIdHash)
        assertEquals(null, reports[2].context?.httpStatus)
        assertTrue(reports[2].context!!.unavailableFields.containsAll(listOf("runIdHash", "invocationIdHash", "httpStatus")))
    }

    @Test
    fun sourceOwnedToolResultPhasePreservesExecutionBoundaryWithoutInventingTheRemoteCause() {
        LocalDiagnosticsPolicy.setEnabled(true)
        for ((index, phase) in listOf("READ_FAILED", JsonPrimitive("OBSERVED")).withIndex()) {
            IssueReportIncidents.failure(
                ReportFeature.TOOLS,
                "APP_ERROR",
                null,
                mapOf(
                    "run_id" to "private-run-$index",
                    "call_id" to "private-call-$index",
                    "tool" to "github_pr",
                    "tool_action" to "context",
                    "tool_dispatch_phase" to phase,
                    "http_status" to 200
                ),
                "TOOL_RESULT"
            )
            val report = IssueReportIncidents.pending.value.last()
            assertEquals("tool_execution", report.context?.stage)
            assertEquals(200, report.context?.httpStatus)
            assertEquals(JsonPrimitive("tool_execution"), report.context?.diagnostics?.values?.get("incident_phase"))
            assertEquals(JsonPrimitive("TOOL_CALL"), report.context?.diagnostics?.values?.get("causal_provenance"))
            assertEquals(JsonPrimitive("TYPED_EVIDENCE"), report.context?.diagnostics?.values?.get("incident_evidence_status"))
            assertFalse(report.approvedPayload().contains("private-run"))
            assertFalse(report.approvedPayload().contains("private-call"))
        }
    }

    @Test
    fun toolPrecheckAndGenericStructuredEventsMustNotInheritAResultExecutionStage() {
        LocalDiagnosticsPolicy.setEnabled(true)
        IssueReportIncidents.failure(
            ReportFeature.TOOLS,
            "APP_ERROR",
            null,
            mapOf("tool_dispatch_phase" to "PRECHECK_REJECTED", "run_id" to "precheck-run", "call_id" to "precheck-call"),
            "TOOL_RESULT"
        )
        IssueReportIncidents.failure(
            ReportFeature.TOOLS,
            "APP_ERROR",
            null,
            mapOf("tool_dispatch_phase" to "READ_FAILED", "run_id" to "structured-run", "call_id" to "structured-call"),
            "STRUCTURED_EVENT"
        )
        val reports = IssueReportIncidents.pending.value
        assertEquals(2, reports.size)
        assertNull(reports[0].context?.stage)
        assertNull(reports[1].context?.stage)
        assertEquals(JsonPrimitive("unknown"), reports[0].context?.diagnostics?.values?.get("incident_phase"))
        assertEquals(JsonPrimitive("unknown"), reports[1].context?.diagnostics?.values?.get("incident_phase"))
    }

    @Test
    fun deterministicCallIdsAreScopedToTheirRunWhileExactIncidentDuplicatesCollapse() {
        LocalDiagnosticsPolicy.setEnabled(true)
        for (run in listOf("first-run", "second-run")) {
            repeat(2) {
                IssueReportIncidents.failure(
                    ReportFeature.TOOLS,
                    "GITHUB_CIRCUIT_OPEN",
                    null,
                    mapOf("run_id" to run, "call_id" to "same-deterministic-checklist-call", "tool" to "github_read"),
                    "TOOL_RESULT"
                )
            }
        }

        val reports = IssueReportIncidents.pending.value
        assertEquals(2, reports.size)
        assertEquals(2, reports.map { it.reportId }.distinct().size)
        assertEquals(listOf("first-run", "second-run").map { IssueReportContext.identifierHash("run", it) }, reports.map { it.context?.runIdHash })
        assertEquals(1, reports.map { it.context?.callIdHash }.distinct().size)
        assertEquals(IssueReportContext.identifierHash("call", "same-deterministic-checklist-call"), reports.first().context?.callIdHash)
    }

    @Test fun originalOperationAndCurrentAttemptPreventDistinctRefusalsFromDisappearing() {
        LocalDiagnosticsPolicy.setEnabled(true)
        fun fields(attempt: String, dispatched: Boolean) = mapOf(
            "run_id" to "owned-run",
            "call_id" to "retained-call",
            "dispatched" to dispatched,
            "requires_reconciliation" to true,
            "observed_outcome" to buildJsonObject {
                put("schema", "gptmobile.observed-outcome.v1")
                put("version", 1)
                put("execution_authority", false)
                put("budget_authority", false)
                put("operation_hash", "a".repeat(64))
                put("original_attempt_hash", "b".repeat(64))
                put("attempt_hash", attempt.repeat(64))
            }
        )
        IssueReportIncidents.failure(ReportFeature.TOOLS, "TOOL_RECONCILIATION_REQUIRED", null, fields("b", true), "TOOL_RESULT")
        val original = IssueReportIncidents.pending.value.single()
        val approved = original.approvedPayload()
        repeat(2) { IssueReportIncidents.failure(ReportFeature.TOOLS, "TOOL_RECONCILIATION_REQUIRED", null, fields("c", false), "TOOL_RESULT") }
        val reports = IssueReportIncidents.pending.value
        assertEquals(2, reports.size)
        assertEquals(approved, reports.first().approvedPayload())
        assertEquals(true, reports.first().context?.dispatched)
        assertEquals(false, reports.last().context?.dispatched)
        assertTrue(reports.all { it.context?.requiresReconciliation == true })
        assertEquals(reports.first().context?.diagnostics?.values?.get("incident_episode_hash"), reports.last().context?.diagnostics?.values?.get("incident_episode_hash"))
        assertNotEquals(reports.first().context?.diagnostics?.values?.get("incident_attempt_hash"), reports.last().context?.diagnostics?.values?.get("incident_attempt_hash"))
    }

    @Test
    fun explicitToolCauseSuppressesItsChatPropagationWithoutRewritingTheFirstReport() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val toolFields = mapOf("run_id" to "owned-run", "call_id" to "owned-call", "tool" to "github_context", "phase" to "tool_execution", "http_status" to 422)
        IssueReportIncidents.failure(ReportFeature.TOOLS, "GITHUB_VALIDATION_FAILED", null, toolFields, "TOOL_RESULT")
        val first = IssueReportIncidents.pending.value.single()
        val approved = first.approvedPayload()
        val propagated = mapOf("run_id" to "owned-run", "causal_id" to "owned-call", "causal_provenance" to "TOOL_CALL", "causal_failure_code" to "GITHUB_VALIDATION_FAILED", "failed_stage" to "review_comparison")
        IssueReportIncidents.chatFailure("GITHUB_VALIDATION_FAILED", false, null, propagated)
        assertEquals(listOf(first), IssueReportIncidents.pending.value)
        assertEquals(approved, first.approvedPayload())
        IssueReportIncidents.chatFailure("GITHUB_VALIDATION_FAILED", false, null, propagated + ("causal_id" to "different-call"))
        assertEquals(2, IssueReportIncidents.pending.value.size)
        IssueReportIncidents.chatFailure("GITHUB_VALIDATION_FAILED", false, null, propagated - "causal_id")
        assertEquals(3, IssueReportIncidents.pending.value.size)
    }

    @Test
    fun callAllowancePrecheckReportsBudgetInsteadOfUnexplainedToolFailure() {
        LocalDiagnosticsPolicy.setEnabled(true)
        IssueReportIncidents.log(
            "Tools",
            "E",
            tracking = false,
            code = "TOOL_FAILURE",
            fields = mapOf(
                "run_id" to "owned-call-allowance-run",
                "call_id" to "owned-precheck-call",
                "failed_stage" to "tool_precheck",
                "dispatched" to false,
                "dependency_admission_reasons" to listOf("CALL_ALLOWANCE")
            ),
            source = "TOOL_RESULT"
        )
        val report = IssueReportIncidents.pending.value.single()
        assertEquals("TOOL_BUDGET_EXHAUSTED", report.errorCode)
        assertEquals(false, report.context?.dispatched)
        assertEquals("tool_precheck", report.context?.stage)

        IssueReportIncidents.log(
            "Tools",
            "E",
            tracking = false,
            code = "TOOL_FAILURE",
            fields = mapOf("run_id" to "different-run", "failed_stage" to "tool_precheck", "dispatched" to false),
            source = "TOOL_RESULT"
        )
        assertEquals("TOOL_FAILURE", IssueReportIncidents.pending.value.last().errorCode)
    }

    @Test
    fun genericChatFailureRetainsOnlyHashedThrowableCauseTypes() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val error = IllegalStateException("PRIVATE_PROVIDER_EXCEPTION_MESSAGE", java.io.IOException("PRIVATE_CAUSE"))
        IssueReportIncidents.chatFailure(
            "UNRECOGNIZED_ERROR_CODE",
            false,
            error,
            mapOf("run_id" to "private-generic-run")
        )

        val report = IssueReportIncidents.pending.value.single()
        val diagnostic = requireNotNull(report.context?.diagnostics)
        val expected = dev.chungjungsoo.gptmobile.data.network.sanitizedCauseTypes(error)
            .take(4).mapNotNull { IssueReportContext.identifierHash("exception-type", it) }
        assertTrue(expected.isNotEmpty())
        val retained = (diagnostic.values["exception_type_hashes"] as? JsonArray)
            ?.map { (it as JsonPrimitive).content }
        assertEquals(expected, retained)
        assertEquals(JsonPrimitive("CAUSAL_EVIDENCE_UNAVAILABLE"), diagnostic.values["incident_evidence_status"])
        assertFalse(report.approvedPayload().contains("PRIVATE_PROVIDER_EXCEPTION_MESSAGE"))
        assertFalse(report.approvedPayload().contains("PRIVATE_CAUSE"))
    }

    @Test
    fun laterProviderWaitObservationRetainsExplicitPersistenceForFollowupOnly() {
        LocalDiagnosticsPolicy.setEnabled(true)
        IssueReportIncidents.chatFailure("PROVIDER_RATE_LIMITED", true, null, mapOf("run_id" to "owned-run", "provider" to "OPENROUTER", "failed_stage" to "model_invocation", "http_status" to 429))
        val first = IssueReportIncidents.pending.value.single()
        val approved = first.approvedPayload()
        val observation = mapOf("run_id" to "owned-run", "profile_id" to "private-profile", "model" to "private-model", "stage" to "provider_wait", "provider_wait_state" to "WAITING_PROVIDER_LIMIT", "provider_wait_persisted" to true, "recovery_observation" to "RETRY_SCHEDULED", "retry_delay_ms" to 30_000L, "recovery_authority" to "VALID")
        IssueReportIncidents.providerRecoveryObservation(observation)
        val snapshot = requireNotNull(IssueReportIncidents.diagnosticSnapshot("PROVIDER"))
        assertEquals(JsonPrimitive(true), snapshot.values["provider_wait_persisted"])
        assertEquals(JsonPrimitive("provider_wait"), snapshot.values["incident_phase"])
        assertNull(snapshot.values["request_replay_allowed"])
        assertEquals(listOf(first), IssueReportIncidents.pending.value)
        assertEquals(approved, first.approvedPayload())
        assertFalse(snapshot.toString().contains("private"))
        IssueReportIncidents.privacyChanged(true)
        IssueReportIncidents.providerRecoveryObservation(observation)
        assertNull(IssueReportIncidents.diagnosticSnapshot("PROVIDER"))
    }

    @Test
    fun structuredRecorderRetainsTypedOperationFactsWithoutRawPayloadOrIdentifiers() {
        LocalDiagnosticsPolicy.setEnabled(true)
        AppLogRecorder.recordEvent(
            "Tool",
            "Private operation name",
            mapOf("error_code" to "GITHUB_CIRCUIT_OPEN", "tool" to "github_read__github_api", "run_id" to "recorded-run", "call_id" to "recorded-call", "phase" to "tool_precheck", "dispatched" to false, "retry_after_ms" to 5000L, "url" to "https://private.example", "message" to "private result"),
            "E"
        )
        val report = IssueReportIncidents.pending.value.single()
        assertEquals("STRUCTURED_EVENT", report.context?.source)
        assertEquals("github_read", report.context?.operation)
        assertEquals("tool_precheck", report.context?.stage)
        assertEquals(false, report.context?.dispatched)
        assertEquals(5000L, report.context?.retryAfterMillis)
        assertEquals(IssueReportContext.identifierHash("call", "recorded-call"), report.context?.callIdHash)
        val raw = report.approvedPayload()
        assertFalse(raw.contains("private", ignoreCase = true))
        assertFalse(raw.contains("recorded-run"))
        assertFalse(raw.contains("recorded-call"))
    }

    @Test
    fun crashPersistsOnlySafeFramesWithoutTheExceptionMessage() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val error = IllegalStateException("private exception payload")
        error.stackTrace = arrayOf(
            StackTraceElement("dev.chungjungsoo.gptmobile.data.voice.VoiceSession", "update", "VoiceSession.kt", 162),
            StackTraceElement("other.custom.PrivateClass", "method", "Private.java", 12)
        )
        IssueReportIncidents.crash(error)
        val file = File(context.noBackupFilesDir, "pending_issue_crashes").listFiles().orEmpty().single()
        val raw = file.readText()
        val report = IssueReport.json.decodeFromString(IssueReport.serializer(), raw)
        assertEquals("JVM_CRASH", report.errorCode)
        assertEquals("IllegalStateException", report.errorType)
        assertEquals("APP", report.context?.diagnostics?.area)
        assertEquals(JsonPrimitive("JVM_CRASH"), report.context?.diagnostics?.values?.get("app_exit_kind"))
        assertEquals(listOf("dev.chungjungsoo.gptmobile.data.voice.VoiceSession.update:162"), report.frames)
        assertFalse(raw.contains("private exception payload"))
    }

    @Test
    fun diagnosticSnapshotUsesOnlyItsIncidentAndContextlessFailureDoesNotBorrowIt() {
        LocalDiagnosticsPolicy.setEnabled(true)
        IssueReportIncidents.chatFailure(
            "CHAT_FAILED",
            false,
            null,
            mapOf("diagnostic_area" to "PROVIDER", "run_id" to "owned-run", "model_hash" to "a".repeat(64), "output_tokens" to 27)
        )
        val first = IssueReportIncidents.pending.value.single()
        assertEquals(first.context?.diagnostics, IssueReportIncidents.diagnosticSnapshot("PROVIDER"))
        assertNull(IssueReportIncidents.diagnosticSnapshot("VOICE"))

        IssueReportIncidents.chatFailure("CHAT_FAILED", false)
        val second = IssueReportIncidents.pending.value.last()
        val generic = requireNotNull(second.context?.diagnostics)
        assertEquals(7, second.context?.schemaVersion)
        assertEquals(3, generic.schemaVersion)
        assertEquals("INCIDENT", generic.area)
        assertEquals(JsonPrimitive("unknown"), generic.values["incident_phase"])
        assertEquals(JsonPrimitive("UNAVAILABLE"), generic.values["causal_provenance"])
        assertEquals(JsonPrimitive("CAUSAL_EVIDENCE_UNAVAILABLE"), generic.values["incident_evidence_status"])
        for (field in listOf("causal_id_hash", "run_id_hash", "invocation_id_hash", "call_id_hash", "job_id_hash", "model_hash", "output_tokens")) {
            assertFalse(field in generic.values)
        }
        assertNull(second.context?.runIdHash)
        assertNull(second.context?.invocationIdHash)
        assertNull(second.context?.callIdHash)
        assertNull(second.context?.jobIdHash)
        assertEquals(first.context?.diagnostics, IssueReportIncidents.diagnosticSnapshot("PROVIDER"))
        assertFalse(first.approvedPayload().contains("owned-run"))
    }

    @Test
    fun privacyAndDebugOptOutClearSnapshotsEvenWhenGeneralLoggingRemainsEnabled() {
        LocalDiagnosticsPolicy.setEnabled(true)
        IssueReportIncidents.failure(ReportFeature.APP, "STARTUP_FAILED")
        assertEquals(JsonPrimitive("STARTUP_FAILED"), IssueReportIncidents.diagnosticSnapshot("APP")?.values?.get("app_exit_kind"))
        IssueReportIncidents.privacyChanged(true)
        assertNull(IssueReportIncidents.diagnosticSnapshot("APP"))
        IssueReportIncidents.privacyChanged(false)
        assertNull(IssueReportIncidents.diagnosticSnapshot("APP"))

        IssueReportIncidents.failure(ReportFeature.APP, "STARTUP_FAILED")
        assertTrue(IssueReportIncidents.diagnosticSnapshot("APP") != null)
        val wasEnabled = AppLogRecorder.enabled.value
        try {
            AppLogRecorder.setEnabled(true)
            LocalDiagnosticsPolicy.setEnabled(false)
            IssueReportIncidents.debugPreferenceChanged(false)
            LocalDiagnosticsPolicy.setEnabled(true)
            assertNull(IssueReportIncidents.diagnosticSnapshot("APP"))
        } finally {
            AppLogRecorder.setEnabled(wasEnabled)
        }
    }
}
