package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubRecoveryProjectionTest {
    @Test fun explicitApprovalActionSurvivesExtractionProjectionWithoutReopeningWork() {
        val blocked = buildJsonObject {
            put("failure_code", "GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED")
            put("evidence_retention_complete", true)
            put("retryable_without_new_input", false)
            put("recovery_action", "WAITING_FOR_APPROVAL")
            put(
                "verification_failure",
                buildJsonObject {
                    put("code", "GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED")
                    put("failed_stage", "claim_extraction")
                    put("recovery_action", "REVIEW_EXTRACTION_CONTRACT_BEFORE_NEW_ATTEMPT")
                }
            )
        }
        val cases = listOf(
            blocked to GitHubEffectiveRecovery.Kind.REVIEW_APPROVAL,
            JsonObject(blocked + ("requires_reconciliation" to JsonPrimitive(true))) to GitHubEffectiveRecovery.Kind.RECONCILE_REMOTE_OUTCOME,
            JsonObject(blocked + ("task_outcome" to JsonPrimitive("CONFIGURATION_INVALIDATED"))) to GitHubEffectiveRecovery.Kind.REFRESH_AUTHORITY
        )
        for ((report, kind) in cases) {
            val projected = GitHubEffectiveRecovery.attach(report)
            assertEquals(kind, GitHubEffectiveRecovery.resolve(projected).kind)
            assertEquals(report["verification_failure"], projected["verification_failure"])
            assertFalse(GitHubEffectiveRecovery.resolve(projected).continueWork)
            assertFalse(GitHubEffectiveRecovery.resolve(projected).verificationOnly)
            assertEquals(JsonPrimitive(false), projected["request_replay_allowed"])
            assertEquals(projected, GitHubEffectiveRecovery.attach(projected))
        }
        val primary = buildJsonObject {
            put("original_failure", buildJsonObject { put("code", "GITHUB_EXTRACTION_TIMEOUT") })
            put("evidence_retention_complete", true)
            put("recovery_action", "WAITING_FOR_APPROVAL")
            put("execution_ledger", buildJsonObject { put("recovery", "RESUME_VERIFICATION") })
        }
        val projected = GitHubEffectiveRecovery.attach(primary)
        assertEquals(GitHubEffectiveRecovery.Kind.INSPECT_FAILURE, GitHubEffectiveRecovery.resolve(projected).kind)
        assertEquals(JsonPrimitive("RESUME_VERIFICATION"), projected["recovery_action"])
        assertEquals(JsonPrimitive("WAITING_FOR_APPROVAL"), projected["recorded_recovery_action"])
        assertEquals(JsonPrimitive(true), projected["user_input_required"])
        assertEquals(JsonPrimitive(false), projected["resume_allowed"])
        assertEquals(JsonPrimitive(false), projected["user_verification_retry_allowed"])
        assertEquals(projected, GitHubEffectiveRecovery.attach(projected))
    }

    @Test fun unrelatedRetainedReviewFailureCannotAcquireAResumableExtractionAction() {
        for (retention in listOf(null, false, true)) {
            val report = buildJsonObject {
                put(
                    "original_failure",
                    buildJsonObject {
                        put("code", "GITHUB_REVIEW_UNAVAILABLE")
                        put("failed_stage", "answer_review")
                        put("dispatched", true)
                        put("retryable", false)
                        put("remote_acceptance", "YES")
                    }
                )
                retention?.let { put("evidence_retention_complete", it) }
                put("execution_ledger", buildJsonObject { put("recovery", "RESUME_VERIFICATION") })
            }
            val projected = GitHubEffectiveRecovery.attach(report)
            assertEquals(GitHubEffectiveRecovery.Kind.INSPECT_FAILURE, GitHubEffectiveRecovery.resolve(projected).kind)
            assertEquals(JsonPrimitive("INSPECT_VERIFICATION_FAILURE"), projected["recovery_action"])
            assertEquals(JsonPrimitive("RESUME_VERIFICATION"), projected.getValue("execution_ledger").jsonObject["recorded_recovery"])
            assertEquals(report["original_failure"], projected["original_failure"])
            assertEquals(JsonPrimitive(false), projected["resume_allowed"])
            assertEquals(JsonPrimitive(false), projected["user_verification_retry_allowed"])
            assertEquals(JsonPrimitive(false), projected["request_replay_allowed"])
            assertEquals(projected, GitHubEffectiveRecovery.attach(projected))
        }
    }

    @Test fun currentFailureKeepsPendingAndRejectedApprovalActionsSecondary() {
        for (olderAction in listOf("WAITING_FOR_APPROVAL", "RECONCILE_FIXTURE_AFTER_APPROVAL_REJECTION")) {
            val pending = if (olderAction == "WAITING_FOR_APPROVAL") JsonArray(listOf(buildJsonObject { put("task_id", "approval-42") })) else JsonArray(emptyList())
            val report = buildJsonObject {
                put("task_outcome", "PARTIAL")
                put("failure_code", "429")
                put("original_failure", buildJsonObject { put("code", "429") })
                put("recovery_action", olderAction)
                put("pending_approvals", pending)
                put("retryable_without_new_input", false)
                put(
                    "execution_ledger",
                    buildJsonObject {
                        put("recovery", "INSPECT_EXECUTION_FAILURE")
                        put("pending_approvals", pending)
                    }
                )
            }
            val projected = GitHubEffectiveRecovery.attach(report)
            assertEquals(JsonPrimitive("INSPECT_EXECUTION_FAILURE"), projected["recovery_action"])
            assertEquals(projected["recovery_action"], projected.getValue("execution_ledger").jsonObject["recovery"])
            assertEquals(report["pending_approvals"], projected["pending_approvals"])
            assertEquals(report["original_failure"], projected["original_failure"])
            assertEquals(JsonPrimitive(olderAction), projected["recorded_recovery_action"])
            assertEquals(projected, GitHubEffectiveRecovery.attach(projected))
            assertFalse(GitHubEffectiveRecovery.resolve(projected).continueWork)
            assertFalse(GitHubEffectiveRecovery.resolve(projected).verificationOnly)
        }
    }

    @Test fun taskDeadlinePrecedesAnOlderApprovalButNeverUncertainRemoteWrites() {
        val report = buildJsonObject {
            put("task_outcome", "BLOCKED")
            put(
                "original_failure",
                buildJsonObject {
                    put("code", "GITHUB_TASK_INCOMPLETE")
                    put("stop_reason", "ACCEPTED_TASK_DEADLINE_REACHED")
                    put("recovery_action", "AUTHORIZE_NEW_TIME_WINDOW")
                }
            )
            put("pending_approvals", JsonArray(listOf(buildJsonObject { put("task_id", "approval-42") })))
            put("execution_ledger", buildJsonObject { put("recovery", "AUTHORIZE_NEW_TIME_WINDOW") })
        }
        val projected = GitHubEffectiveRecovery.attach(report)
        assertEquals(JsonPrimitive("AUTHORIZE_NEW_TIME_WINDOW"), projected["recovery_action"])
        assertEquals(projected["recovery_action"], projected.getValue("execution_ledger").jsonObject["recovery"])
        assertEquals(JsonPrimitive(false), projected["resume_allowed"])
        assertEquals(JsonPrimitive(false), projected["request_replay_allowed"])
        assertEquals(projected, GitHubEffectiveRecovery.attach(projected))
        assertEquals("RECONCILE_REMOTE_OUTCOME", GitHubEffectiveRecovery.resolve(JsonObject(report + ("requires_reconciliation" to JsonPrimitive(true)))).action)
    }

    @Test fun legacyPendingApprovalsCannotGrantAdmissionWhenPrimaryFailureFlagsAreMissing() {
        for ((code, action) in listOf("GITHUB_EXTRACTION_TIMEOUT" to "RESUME_VERIFICATION", "GITHUB_TASK_INCOMPLETE" to "RESUME_UNFINISHED_WORK")) {
            val report = buildJsonObject {
                put("task_outcome", "PARTIAL")
                put("original_failure", buildJsonObject { put("code", code) })
                put("pending_approvals", JsonArray(listOf(buildJsonObject { put("task_id", "approval-42") })))
                put("evidence_retention_complete", true)
                put("execution_ledger", buildJsonObject { put("recovery", action) })
            }
            val projected = GitHubEffectiveRecovery.attach(report)
            assertEquals(JsonPrimitive(if (action == "RESUME_VERIFICATION") action else "INSPECT_EXECUTION_FAILURE"), projected["recovery_action"])
            assertEquals(GitHubEffectiveRecovery.Kind.INSPECT_FAILURE, GitHubEffectiveRecovery.resolve(projected).kind)
            assertFalse(GitHubEffectiveRecovery.resolve(projected).verificationOnly)
            assertFalse(GitHubEffectiveRecovery.resolve(projected).continueWork)
            assertEquals(JsonPrimitive(false), projected["request_replay_allowed"])
            assertEquals(projected, GitHubEffectiveRecovery.attach(projected))
            val staleCompletion = JsonObject(
                report + buildJsonObject {
                    put("task_outcome", "SUCCESS")
                    put("completion_verified", true)
                    put("response_delivered", true)
                    put(
                        "execution_ledger",
                        buildJsonObject {
                            put("recovery", action)
                            put("requested_task", "VERIFIED_COMPLETE")
                        }
                    )
                }
            )
            assertEquals(GitHubEffectiveRecovery.Kind.INSPECT_FAILURE, GitHubEffectiveRecovery.resolve(staleCompletion).kind)
        }
    }

    @Test fun interruptedExtractionKeepsItsInspectionActionDespiteRetainedCompletedBatches() {
        val report = buildJsonObject {
            put("task_outcome", "PARTIAL")
            put("failure_code", "GITHUB_EXTRACTION_TIMEOUT")
            put("evidence_retention_complete", true)
            put("recovery_action", "RESUME_VERIFICATION")
            put(
                "verification_failure",
                buildJsonObject {
                    put("code", "GITHUB_EXTRACTION_TIMEOUT")
                    put("failed_stage", "claim_extraction")
                    put("transport_complete", false)
                    put("remote_acceptance", "UNKNOWN")
                    put("logical_continuation_allowed", false)
                    put("recovery_action", "INSPECT_THE_RECORDED_PROVIDER_FAILURE")
                }
            )
            put("execution_ledger", buildJsonObject { put("recovery", "RESUME_VERIFICATION") })
        }
        val projected = GitHubEffectiveRecovery.attach(report)
        assertEquals(JsonPrimitive("INSPECT_THE_RECORDED_PROVIDER_FAILURE"), projected["recovery_action"])
        assertEquals(projected["recovery_action"], projected.getValue("execution_ledger").jsonObject["recovery"])
        assertEquals(projected, GitHubEffectiveRecovery.attach(projected))
        assertFalse(GitHubEffectiveRecovery.resolve(projected).verificationOnly)
        assertFalse(GitHubEffectiveRecovery.resolve(projected).continueWork)
        assertEquals(JsonPrimitive(false), projected["request_replay_allowed"])
    }

    @Test fun aRetainedVerificationStageDoesNotGrantAdmissionUntilItsEvidenceIsVerified() {
        val report = buildJsonObject {
            put("task_outcome", "PARTIAL")
            put("failure_code", "GITHUB_EXTRACTION_TIMEOUT")
            put("response_delivered", true)
            put("execution_ledger", buildJsonObject { put("recovery", "RESUME_VERIFICATION") })
        }
        val projected = GitHubEffectiveRecovery.attach(report)
        assertEquals(JsonPrimitive("RESUME_VERIFICATION"), projected["recovery_action"])
        assertEquals(projected["recovery_action"], projected.getValue("execution_ledger").jsonObject["recovery"])
        assertFalse(GitHubEffectiveRecovery.resolve(projected).verificationOnly)
        assertEquals(JsonPrimitive(false), projected["user_verification_retry_allowed"])
        assertEquals(JsonPrimitive(false), projected["request_replay_allowed"])
        assertEquals(projected, GitHubEffectiveRecovery.attach(projected))
        val retained = JsonObject(projected + ("evidence_retention_complete" to JsonPrimitive(true)))
        assertFalse("Retention alone does not prove useful verification input", GitHubEffectiveRecovery.resolve(retained).verificationOnly)
        assertTrue(GitHubEffectiveRecovery.resolve(GitHubVerificationInputFixture.withSavedRead(retained)).verificationOnly)
    }

    @Test fun capturedReplayBlockerPublishesOneActionWhilePreservingHistoricalFields() {
        val original = buildJsonObject {
            put("code", "REPLAY_EVIDENCE_REQUIRED")
            put("replay_budget_state", "SAVED_PAGE_EXCEEDS_ALLOWANCE")
            put("source_allowance", 2285)
            put("resume_allowed", false)
            put("dispatched", false)
        }
        val report = buildJsonObject {
            put("task_outcome", "BLOCKED")
            put("original_failure", original)
            put("recovery_action", "CONTINUE_FROM_THE_FIRST_UNVERIFIED_CRITERION")
            put("resume_allowed", true)
            put("user_input_required", false)
            put("execution_ledger", buildJsonObject { put("recovery", "RESUME_UNFINISHED_WORK") })
        }
        val projected = GitHubEffectiveRecovery.attach(report)
        val effective = projected.getValue("effective_recovery").jsonObject
        assertEquals(JsonPrimitive("INSPECT_EXECUTION_FAILURE"), projected["recovery_action"])
        assertEquals(effective["action"], projected["recovery_action"])
        assertEquals(effective["action"], projected.getValue("execution_ledger").jsonObject["recovery"])
        assertEquals(JsonPrimitive(false), projected["resume_allowed"])
        assertEquals(JsonPrimitive(false), projected["request_replay_allowed"])
        assertEquals(JsonPrimitive(true), projected["user_action_required"])
        assertEquals(JsonPrimitive(false), projected["user_input_required"])
        assertEquals(JsonPrimitive("CONTINUE_FROM_THE_FIRST_UNVERIFIED_CRITERION"), projected["recorded_recovery_action"])
        assertEquals(original, projected["original_failure"])
        assertEquals(projected, GitHubEffectiveRecovery.attach(projected))
        assertFalse(GitHubEffectiveRecovery.resolve(projected).continueWork)
    }

    @Test fun canonicalProjectionDoesNotInventResumeReplayOrSchedulerOwnership() {
        val continuation = buildJsonObject {
            put("task_outcome", "PARTIAL")
            put("recovery_action", "RESUME_UNFINISHED_WORK")
        }
        val uncertain = JsonObject(continuation + ("requires_reconciliation" to JsonPrimitive(true)))
        val revoked = JsonObject(continuation + ("failure_code" to JsonPrimitive("PERMISSION_REVOKED")))
        val cooldown = JsonObject(
            continuation + buildJsonObject {
                put("failure_code", "GITHUB_RATE_LIMITED")
                put("retry_not_before_ms", 5000L)
                put("provider_wait_persisted", true)
                put("provider_wait_scheduler_state", "ENQUEUED")
            }
        )
        for (report in listOf(continuation, uncertain, revoked, cooldown)) {
            val decision = GitHubEffectiveRecovery.resolve(report)
            val projected = GitHubEffectiveRecovery.attach(report)
            assertEquals(decision, GitHubEffectiveRecovery.resolve(projected))
            assertEquals(projected, GitHubEffectiveRecovery.attach(projected))
            assertEquals(JsonPrimitive(false), projected["request_replay_allowed"])
        }
        assertEquals(JsonPrimitive("PROVIDER_WAIT_SCHEDULER"), GitHubEffectiveRecovery.attach(cooldown).getValue("task_recovery_checkpoint").jsonObject["wake_owner"])
        assertEquals(JsonPrimitive("RECONCILE_REMOTE_OUTCOME"), GitHubEffectiveRecovery.attach(uncertain)["recovery_action"])
        assertEquals(JsonPrimitive(false), GitHubEffectiveRecovery.attach(revoked)["resume_allowed"])
    }
}
