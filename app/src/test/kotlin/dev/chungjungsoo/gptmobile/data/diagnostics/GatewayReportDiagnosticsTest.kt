package dev.chungjungsoo.gptmobile.data.diagnostics

import android.app.Application
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringJob
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayModelPreparationFailure
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayModelPreparationReceipt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class GatewayReportDiagnosticsTest {
    private val run = AgentRun(
        runId = "private-owned-run", chatId = 1, userMessageId = 2, assistantMessageId = 3,
        profileUid = "private-profile", providerSnapshot = "LLAMA", modelSnapshot = "private-model",
        status = "INTERRUPTED", gatewayJobId = "private-owned-job", gatewayLastSequence = 9, ownershipFence = 4
    )

    @Test fun modelPreparationOperationRemainsSeparateFromInvocationOrJobIdentity() {
        val snapshot = requireNotNull(
            GatewayReportDiagnostics.admission(
                "profile",
                "model",
                stage = "model_preparation",
                ready = false,
                failureCode = "MODEL_PREPARATION_INCOMPLETE",
                reasonCode = "SELECTED_MODEL_NOT_LOADED",
                operationId = "private-load-operation",
                capturedAtMillis = 1_000_000
            )
        )
        assertEquals(JsonPrimitive("model_preparation"), snapshot.values["gateway_failure_phase"])
        assertEquals(JsonPrimitive("SELECTED_MODEL_NOT_LOADED"), snapshot.values["gateway_reason_code"])
        assertEquals(JsonPrimitive(IssueReportContext.identifierHash("gateway-operation", "private-load-operation")), snapshot.values["gateway_operation_id_hash"])
        assertNull(snapshot.values["invocation_id_hash"])
        assertNull(snapshot.values["job_id_hash"])
        assertNull(snapshot.values["gateway_http_status"])
        assertFalse(snapshot.toString().contains("private-load-operation"))
    }

    @Test fun admissionSnapshotNeedsNoJobAndManualApprovalRetainsTheSameObservation() {
        val snapshot = requireNotNull(
            GatewayReportDiagnostics.admission(
                "private-profile", "private-model", "sha256:" + "a".repeat(64), "16.0.0", 1,
                "request_validation", 409, false, "ENGINEERING_STATE_OR_INPUT_CHANGED", "ENGINEERING_TASK_SCOPE_REQUIRED", 1_000_000
            )
        )
        assertEquals(2, snapshot.schemaVersion)
        assertEquals(JsonPrimitive("a".repeat(64)), snapshot.values["gateway_manifest_hash"])
        assertEquals(JsonPrimitive(false), snapshot.values["gateway_admission_ready"])
        assertEquals(JsonPrimitive(409), snapshot.values["gateway_http_status"])
        assertTrue("job_id_hash" in snapshot.unavailableFields)
        assertNull(snapshot.values["job_id_hash"])
        assertNull(snapshot.values["request_replay_allowed"])
        val report = IssueReport("11111111-1111-4111-8111-111111111111", "manual", "1.0", 1, "abcdef0", "16", 36, "Fixture")
        val preview = IssueReportManualCapture.preview(report, true, "GATEWAY", snapshot, emptyList(), 1_000_001)
        val approved = IssueReportManualCapture.submission(preview, "Gateway admission", "A request was rejected", true)
        assertEquals(6, approved.context?.schemaVersion)
        assertEquals(snapshot.copy(captureMode = "SELECTED_CAPTURE"), approved.context?.diagnostics)
        val payload = approved.approvedPayload()
        assertFalse(payload.contains("private-profile"))
        assertFalse(payload.contains("private-model"))
        assertTrue(IssueReportContext.validDiagnosticsIn(IssueReport.json.parseToJsonElement(payload).let { (it as kotlinx.serialization.json.JsonObject)["context"] }))
        val stale = IssueReportManualCapture.preview(report, true, "GATEWAY", snapshot, emptyList(), 1_600_001)
        assertEquals("NO_CAPTURE", stale.context?.diagnostics?.captureMode)
        assertEquals(payload, approved.approvedPayload())
    }

    @Test fun admissionSnapshotRedactsPrivateValuesWithoutInventingGatewayReadiness() {
        val snapshot = requireNotNull(
            GatewayReportDiagnostics.admission(
                "profile", "model", "private-host", "16.0.0 private-path", -1,
                "private-stage", 999, null, "private-error", "private-reason", 1_000_000
            )
        )
        assertEquals(2, snapshot.schemaVersion)
        assertNull(snapshot.values["gateway_manifest_hash"])
        assertNull(snapshot.values["gateway_version"])
        assertNull(snapshot.values["gateway_protocol_version"])
        assertNull(snapshot.values["gateway_failure_phase"])
        assertNull(snapshot.values["gateway_http_status"])
        assertNull(snapshot.values["gateway_admission_ready"])
        assertNull(snapshot.values["gateway_reason_code"])
        assertFalse(Json.encodeToString(IssueReportDiagnostics.serializer(), snapshot).contains("private"))
        assertNull(GatewayReportDiagnostics.admission(null, null, capturedAtMillis = 1_000_000))
    }

    @Test fun savedResultTransportFailureCanBeIncludedWithoutClaimingJobOutcome() {
        val snapshot = requireNotNull(
            GatewayReportDiagnostics.savedResultReadFailure("private-profile", "private-job", "NETWORK_TIMEOUT", "connect_timeout", 1_000_000)
        )
        assertEquals("SELECTED_CAPTURE", snapshot.captureMode)
        assertEquals(JsonPrimitive("gateway_recovery"), snapshot.values["gateway_failure_phase"])
        assertEquals(JsonPrimitive("connect_timeout"), snapshot.values["gateway_failure_category"])
        assertEquals(JsonPrimitive(false), snapshot.values["transport_complete"])
        assertEquals(JsonPrimitive(IssueReportContext.identifierHash("job", "private-job")), snapshot.values["job_id_hash"])
        assertNull(snapshot.values["gateway_state"])
        assertNull(snapshot.values["request_replay_allowed"])
        assertNull(snapshot.values["gateway_http_status"])
        assertTrue(snapshot.isValid())
        assertFalse(Json.encodeToString(IssueReportDiagnostics.serializer(), snapshot).contains("private-"))
    }

    @Test fun observedEngineeringWaitCapturesRetryWithoutPrivateJobDetails() {
        val job = GatewayEngineeringJob(
            id = "eng_" + "a".repeat(32),
            repository = "private-owner/repository",
            branch = "private-branch",
            state = "PLAN",
            revision = 4,
            createdAt = 1.0,
            deadline = 4000.0,
            message = "private-token",
            serverNow = 100.0,
            providerRetryAt = 180.0,
            providerRetrySource = "TRANSIENT_TRANSPORT",
            providerRetryAttempts = 16,
            detachSafe = true
        )
        val snapshot = requireNotNull(
            GatewayReportDiagnostics.engineeringWait(job, "private-profile", "private-model", 1_000_000)
        )
        assertEquals(JsonPrimitive("RETRY_SCHEDULED"), snapshot.values["recovery_observation"])
        assertEquals(JsonPrimitive(80_000), snapshot.values["retry_delay_ms"])
        assertEquals(JsonPrimitive("LOCAL_BACKOFF"), snapshot.values["retry_delay_source"])
        assertEquals(JsonPrimitive(16), snapshot.values["recovery_attempt_count"])
        assertEquals(JsonPrimitive(true), snapshot.values["provider_wait_persisted"])
        assertEquals(JsonPrimitive(IssueReportContext.identifierHash("job", job.id)), snapshot.values["job_id_hash"])
        assertTrue(snapshot.isValid())
        assertFalse(Json.encodeToString(IssueReportDiagnostics.serializer(), snapshot).contains("private-"))
        assertNull(GatewayReportDiagnostics.engineeringWait(job.copy(providerRetryAt = Double.NaN), "profile", "model", 1_000_000))
        assertNull(GatewayReportDiagnostics.engineeringWait(job.copy(serverNow = null), "profile", "model", 1_000_000))
    }

    @Test fun ownedRecoveryPreservesRemoteStateAndCheckpointWithoutInventingReplayAuthority() {
        val snapshot = requireNotNull(GatewayReportDiagnostics.recovery(run, "private-owned-job", "completed", 1_000_000))
        assertEquals("GATEWAY", snapshot.area)
        assertEquals(JsonPrimitive("COMPLETED"), snapshot.values["gateway_state"])
        assertEquals(JsonPrimitive(IssueReportContext.identifierHash("job", "private-owned-job")), snapshot.values["job_id_hash"])
        assertEquals(JsonPrimitive(IssueReportContext.identifierHash("gateway-checkpoint", "private-owned-run:4:9")), snapshot.values["checkpoint_hash"])
        assertNull(snapshot.values["transport_complete"])
        assertNull(snapshot.values["request_replay_allowed"])
        assertNull(snapshot.values["logical_continuation_allowed"])
        assertTrue("transport_complete" in snapshot.unavailableFields)
        assertFalse(Json.encodeToString(IssueReportDiagnostics.serializer(), snapshot).contains("private"))
        assertEquals("INTERRUPTED", run.status)
    }

    @Test fun aDifferentJobAndAbsentRemoteObservationNeverAcquireSavedJobFacts() {
        assertNull(GatewayReportDiagnostics.recovery(run, "another-job", "completed", 1_000_000))
        val unobserved = requireNotNull(GatewayReportDiagnostics.recovery(run.copy(gatewayLastSequence = -1), "private-owned-job", "unobserved", 1_000_000))
        assertNull(unobserved.values["gateway_state"])
        assertNull(unobserved.values["checkpoint_hash"])
        assertTrue(unobserved.isValid())
    }

    @Test fun exactModelPreparationRetainsRejectionForManualCaptureWithoutRawIdentifiers() {
        val receipt = GatewayModelPreparationReceipt(
            "gptmobile.gateway.model-preparation.v1", "private-operation", "private-model", "LOAD_REJECTED", "DISPATCHED",
            false, 1, "SLEEPING", preparationAction = "WAKE",
            failure = GatewayModelPreparationFailure("BACKEND_METADATA_DENIED", "EXECUTION_METADATA_DENIED", "denied", "selected_model", 403, "INVALID_API_KEY")
        )
        val snapshot = requireNotNull(GatewayReportDiagnostics.modelPreparation("private-profile", "private-model", receipt, 1_000_000))
        assertEquals(JsonPrimitive("LOAD_REJECTED"), snapshot.values["model_preparation_state"])
        assertEquals(JsonPrimitive("WAKE"), snapshot.values["model_preparation_action"])
        assertEquals(JsonPrimitive(false), snapshot.values["model_preparation_load_accepted"])
        assertEquals(JsonPrimitive(403), snapshot.values["gateway_upstream_status"])
        assertEquals(JsonPrimitive("INVALID_API_KEY"), snapshot.values["gateway_upstream_message_code"])
        assertNull(snapshot.values["gateway_state"])
        assertNull(snapshot.values["transport_complete"])
        assertFalse(Json.encodeToString(IssueReportDiagnostics.serializer(), snapshot).contains("private"))
        val cache = ReportDiagnosticSnapshotCache(clock = { 1_000_000 })
        cache.retain(snapshot)
        assertEquals(snapshot, cache.latest("GATEWAY"))
        assertNull(GatewayReportDiagnostics.modelPreparation("private-profile", "different-model", receipt, 1_000_000))
    }

    @Test fun unknownAcceptanceAndUnallowlistedFailureNeverBecomeInventedOrPrivateFacts() {
        val receipt = GatewayModelPreparationReceipt(
            "gptmobile.gateway.model-preparation.v1", "private-operation", "private-model", "LOAD_OUTCOME_UNKNOWN", "DISPATCHED",
            null, 1, "UNKNOWN", preparationAction = "WAKE",
            failure = GatewayModelPreparationFailure("private reason", "private code", "private category", "private path", 999, "private upstream text")
        )
        val snapshot = requireNotNull(GatewayReportDiagnostics.modelPreparation(null, "private-model", receipt, 1_000_000))
        assertNull(snapshot.values["model_preparation_load_accepted"])
        assertNull(snapshot.values["gateway_upstream_status"])
        assertNull(snapshot.values["original_error_code_hash"])
        assertFalse(Json.encodeToString(IssueReportDiagnostics.serializer(), snapshot).contains("private"))
        assertTrue(snapshot.isValid())
    }

    @Test fun preflightRejectionIsRetainedEvenWhenHttpSucceeded() {
        val snapshot = requireNotNull(GatewayReportDiagnostics.preflight("private-profile", "private-model", false, listOf("VALIDATION_POLICY_REQUIRED"), 1000, policyState = "NOT_CONFIGURED"))
        assertEquals(JsonPrimitive(false), snapshot.values["gateway_admission_ready"])
        assertEquals(JsonPrimitive("VALIDATION_POLICY_REQUIRED"), snapshot.values["gateway_preflight_reason"])
        assertEquals(JsonPrimitive("NOT_CONFIGURED"), snapshot.values["gateway_validation_policy_state"])
        assertEquals(JsonPrimitive("provider_admission"), snapshot.values["gateway_failure_phase"])
        assertTrue("ADMISSION_DIAGNOSTICS_V1" in snapshot.requiredServiceFeatures())
        assertFalse(snapshot.toString().contains("private-profile"))
    }

    @Test fun typedPreflightCausesAndActionsRequireUpdatedReporterWithoutChangingLegacyReports() {
        val pairs = mapOf("TYPED_ACCEPTANCE_PRODUCER_REQUIRED" to "CONFIGURE_TYPED_ACCEPTANCE_PRODUCER", "VERIFICATION_PR_REQUIRED" to "SELECT_EXACT_PULL_REQUEST")
        for ((code, action) in pairs) {
            val snapshot = requireNotNull(GatewayReportDiagnostics.preflight(null, null, false, listOf(code), 1000, recoveryActions = listOf(action)))
            assertEquals(JsonPrimitive(code), snapshot.values["gateway_preflight_reason"])
            assertEquals(kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive(action))), snapshot.values["gateway_preflight_recovery_actions"])
            assertTrue(snapshot.isValid())
            assertTrue(IssueReportCodes.TYPED_ACCEPTANCE_FEATURE in snapshot.requiredServiceFeatures())
        }
        val legacy = requireNotNull(GatewayReportDiagnostics.preflight(null, null, false, listOf("VALIDATION_POLICY_REQUIRED"), 1000))
        assertFalse(IssueReportCodes.TYPED_ACCEPTANCE_FEATURE in legacy.requiredServiceFeatures())
    }

    @Test fun preflightCollectsAllClosedRecoveryCodesAndRealDiscoveryCounts() {
        val snapshot =
            requireNotNull(
                GatewayReportDiagnostics.preflight(
                    "private-profile",
                    "private-model",
                    false,
                    listOf("ACCEPTANCE_CONTRACT_REQUIRED", "VALIDATION_RUNTIME_UNAVAILABLE"),
                    capturedAtMillis = 1_000_000,
                    policyState = "VALIDATED",
                    recoveryActions = listOf("DEFINE_ACCEPTANCE_REQUIREMENTS", "PROVISION_VALIDATION_RUNTIME"),
                    discoveryState = "REVIEW_REQUIRED",
                    candidateCount = 3
                )
            )
        assertEquals(JsonPrimitive(2), snapshot.values["gateway_preflight_blocker_count"])
        assertEquals(JsonPrimitive(3), snapshot.values["gateway_preflight_candidate_count"])
        assertEquals(JsonPrimitive("REVIEW_REQUIRED"), snapshot.values["gateway_preflight_discovery_state"])
        assertEquals(
            kotlinx.serialization.json.JsonArray(
                listOf(
                    JsonPrimitive("ACCEPTANCE_CONTRACT_REQUIRED"),
                    JsonPrimitive("VALIDATION_RUNTIME_UNAVAILABLE")
                )
            ),
            snapshot.values["gateway_preflight_blocker_codes"]
        )
        assertEquals(
            kotlinx.serialization.json.JsonArray(
                listOf(
                    JsonPrimitive("DEFINE_ACCEPTANCE_REQUIREMENTS"),
                    JsonPrimitive("PROVISION_VALIDATION_RUNTIME")
                )
            ),
            snapshot.values["gateway_preflight_recovery_actions"]
        )
        assertTrue(snapshot.isValid())
        assertFalse(snapshot.toString().contains("private-"))

        val hostile =
            requireNotNull(
                GatewayReportDiagnostics.preflight(
                    "private-profile",
                    "private-model",
                    false,
                    listOf("secret-error-name"),
                    capturedAtMillis = 1_000_000,
                    recoveryActions = listOf("RUN_UNTRUSTED_CODE"),
                    discoveryState = "private",
                    candidateCount = 1000
                )
            )
        assertNull(hostile.values["gateway_preflight_blocker_codes"])
        assertNull(hostile.values["gateway_preflight_recovery_actions"])
        assertNull(hostile.values["gateway_preflight_discovery_state"])
        assertNull(hostile.values["gateway_preflight_candidate_count"])
        assertTrue(hostile.isValid())
    }

    @Test fun queueSnapshotExplainsSerialLeaseWithoutClaimingServerCapacity() {
        val snapshot = requireNotNull(GatewayReportDiagnostics.queue("ACTIVE_LEASE", 1, 0, 2, 0, 1, 1000))
        assertEquals(JsonPrimitive(1), snapshot.values["queue_concurrency_limit"])
        assertEquals(JsonPrimitive(2), snapshot.values["queue_unsettled_submissions"])
        assertNull(snapshot.values["gateway_admission_ready"])
        assertTrue("job_id_hash" in snapshot.unavailableFields)
        val hostile = requireNotNull(GatewayReportDiagnostics.queue("private prompt", -1, 0, 0, 0, 0, 1000))
        assertNull(hostile.values["queue_blocker"])
        assertNull(hostile.values["queue_active_leases"])
    }
}
