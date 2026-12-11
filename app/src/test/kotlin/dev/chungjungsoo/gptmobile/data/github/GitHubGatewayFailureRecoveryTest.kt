package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubGatewayFailureRecoveryTest {
    private fun classification(category: String, condition: String, action: String): JsonObject = buildJsonObject {
        put("schema_version", 1)
        put("category", category)
        put("condition", condition)
        put("recovery_action", action)
        put("requires_reconciliation", category == "MUTATION_OUTCOME")
        put("authorizes_retry", false)
        put("requires_original_criterion_verification", true)
    }

    private fun blocked(code: String, classification: JsonObject? = null): JsonObject = buildJsonObject {
        put("task_outcome", "BLOCKED")
        put("recovery_action", "RESUME_UNFINISHED_WORK")
        put("retryable", true)
        put("resume_allowed", true)
        put(
            "blocked_reason",
            buildJsonObject {
                put("code", code)
                put("failed_stage", "IMPLEMENT")
                classification?.let { put("failure_classification", it) }
            }
        )
    }

    @Test fun acceptedJobStallRetainsItsStageWithoutBecomingAnUnsentSetupOrRetry() {
        val code = "ENGINEERING_NO_SUBSTANTIVE_PROGRESS"
        assertFalse(code in GatewayEngineeringPrerequisites.codes)
        assertTrue(code in GatewayEngineeringPrerequisites.taskCodes)
        assertEquals("REVIEW_NEXT_STRATEGY", GatewayEngineeringPrerequisites.recoveryAction(code))
        val report = blocked(code)
        val decision = GitHubEffectiveRecovery.resolve(report)
        assertEquals(GitHubEffectiveRecovery.Kind.INSPECT_FAILURE, decision.kind)
        assertEquals("REVIEW_NEXT_STRATEGY", decision.action)
        val cause = requireNotNull(GitHubCausalFailure.capture(report))
        val nullableOriginal = JsonObject(report + ("original_failure" to JsonNull))
        assertEquals(decision, GitHubEffectiveRecovery.resolve(nullableOriginal))
        assertEquals(cause, GitHubCausalFailure.capture(nullableOriginal))
        assertEquals(JsonPrimitive(code), cause["code"])
        assertEquals(JsonPrimitive("IMPLEMENT"), cause["failed_stage"])
        for (key in listOf("retryable", "resume_allowed", "request_replay_allowed", "user_verification_retry_allowed")) assertEquals(JsonPrimitive(false), cause[key])
        assertEquals(cause, GitHubCausalFailure.retained(cause))
        assertNull(GitHubCausalFailure.retained(JsonObject(cause + ("resume_allowed" to JsonPrimitive(true)))))
        val guidance = requireNotNull(ExecutionRecoveryGuidance.from(code))
        assertEquals(ExecutionRecoveryGuidance.Action.INSPECT_CHECKPOINT, guidance.action)
        assertTrue(guidance.explanation.contains("original task's limits"))
        assertEquals(guidance, ExecutionRecoveryGuidance.from(null, "$code: stopped"))
    }

    @Test fun storageFailureKeepsTheOriginalCheckpointAndRejectsRepeatedSubmission() {
        val code = "ENGINEERING_DURABLE_STORAGE_UNAVAILABLE"
        val classification = classification("DURABLE_STORAGE", "PREREQUISITE", "RESTORE_DURABLE_STORAGE")
        val report = blocked(code, classification)
        assertFalse(code in GatewayEngineeringPrerequisites.codes)
        assertEquals("RESTORE_DURABLE_STORAGE", GitHubEffectiveRecovery.resolve(report).action)
        val cause = requireNotNull(GitHubCausalFailure.capture(report))
        assertEquals(classification, cause["failure_classification"])
        assertEquals(cause, GitHubCausalFailure.retained(cause))
        val guidance = requireNotNull(ExecutionRecoveryGuidance.from(code))
        assertEquals(ExecutionRecoveryGuidance.Action.SETTINGS, guidance.action)
        assertTrue(guidance.explanation.contains("verify its retained checkpoint"))
        assertTrue(guidance.explanation.contains("do not start a replacement job"))
    }

    @Test fun knownGatewayClassificationsAreDiagnosticAndNeverGrantContinuation() {
        val cases = listOf(
            Triple("MUTATION_OUTCOME", "UNKNOWN", "RECONCILE_REMOTE_OUTCOME"),
            Triple("HOST_LIFECYCLE", "TEMPORARY", "RESUME_SAVED_STAGE"),
            Triple("PROVIDER_QUOTA", "TEMPORARY", "WAIT_FOR_PROVIDER_CAPACITY"),
            Triple("MODEL_READINESS", "TEMPORARY", "WAIT_FOR_SELECTED_MODEL"),
            Triple("INFERENCE_TRANSPORT", "TEMPORARY", "WAIT_FOR_SELECTED_BACKEND"),
            Triple("DURABLE_STORAGE", "PREREQUISITE", "RESTORE_DURABLE_STORAGE"),
            Triple("AUTHENTICATION", "PREREQUISITE", "RESTORE_SELECTED_ACCOUNT_AUTHENTICATION"),
            Triple("PROVIDER_CREDITS", "PREREQUISITE", "RESTORE_PROVIDER_CREDITS"),
            Triple("AUTHORIZATION", "PREREQUISITE", "REVIEW_CURRENT_EXECUTION_AUTHORITY"),
            Triple("EXECUTION_INTERRUPTED", "PREREQUISITE", "REVIEW_CANCELLATION_AND_LIMITS"),
            Triple("TRANSPORT", "TEMPORARY", "RETRY_ORIGINAL_STAGE_WITHIN_BUDGET"),
            Triple("INFERENCE_ADMISSION", "PREREQUISITE", "REVIEW_SELECTED_MODEL_CAPACITY"),
            Triple("EXECUTION_CONTRACT", "PREREQUISITE", "REVIEW_BOUND_EXECUTION_CONTRACT"),
            Triple("INPUT_CONTRACT", "PERMANENT", "REVIEW_REJECTED_STAGE_INPUTS"),
            Triple("UNCLASSIFIED", "PREREQUISITE", "REVIEW_RETAINED_EVIDENCE")
        )
        for ((category, condition, action) in cases) {
            val typed = classification(category, condition, action)
            val report = blocked("ENGINEERING_STEP_FAILED", typed)
            val decision = GitHubEffectiveRecovery.resolve(report)
            assertFalse(category, decision.continueWork || decision.verificationOnly)
            assertEquals(JsonPrimitive(false), decision.json()["request_replay_allowed"])
            val cause = requireNotNull(GitHubCausalFailure.capture(report))
            assertEquals(typed, cause["failure_classification"])
            assertEquals(cause, GitHubCausalFailure.retained(cause))
            assertTrue(requireNotNull(ExecutionRecoveryGuidance.gateway("ENGINEERING_STEP_FAILED", report["blocked_reason"] as JsonObject)).explanation.isNotBlank())
        }
    }

    @Test fun gatewayWaitPayloadRetainsItsErrorCodeWithoutTurningRetryableObservationIntoAuthority() {
        for ((category, code, action) in listOf(
            Triple("TRANSPORT", "ENGINEERING_TRANSPORT_RETRY_WAIT", "RETRY_ORIGINAL_STAGE_WITHIN_BUDGET"),
            Triple("PROVIDER_QUOTA", "ENGINEERING_RATE_LIMIT_WAIT", "WAIT_FOR_PROVIDER_CAPACITY")
        )) {
            for (retryable in listOf(true, false)) {
                // The host records error_code in wait outputs and copies that
                // shape into blocked_reason when accepted recovery limits expire.
                val output = buildJsonObject {
                    put("error_type", "TimeoutError")
                    put("error_code", code)
                    put("retryable", retryable)
                    put("failure_classification", classification(category, "TEMPORARY", action))
                }
                for (report in listOf(
                    JsonObject(output + ("recovery_action" to JsonPrimitive("RESUME_UNFINISHED_WORK"))),
                    buildJsonObject {
                        put("state", "NEEDS_INPUT")
                        put("blocked_reason", output)
                        put("recovery_action", "RESUME_UNFINISHED_WORK")
                    }
                )) {
                    val cause = requireNotNull(GitHubCausalFailure.capture(report))
                    assertEquals(JsonPrimitive(code), cause["code"])
                    assertEquals(cause, GitHubCausalFailure.retained(cause))
                    assertEquals(JsonPrimitive(false), cause["retryable"])
                    assertEquals(JsonPrimitive(false), cause["resume_allowed"])
                    assertFalse(GitHubEffectiveRecovery.resolve(report).continueWork)
                }
            }
        }
    }

    @Test fun classificationCannotSupplyArbitraryCommandsOrOverrideItsClosedContract() {
        val typed = classification("TRANSPORT", "TEMPORARY", "RETRY_ORIGINAL_STAGE_WITHIN_BUDGET")
        val privateFields = JsonObject(typed + mapOf("message" to JsonPrimitive("private path and command"), "command" to JsonPrimitive("execute-private-command")))
        assertEquals(typed, GitHubCausalFailure.gatewayClassification(privateFields))
        val cause = requireNotNull(GitHubCausalFailure.capture(blocked("ENGINEERING_STEP_FAILED", privateFields)))
        assertFalse(cause.toString().contains("private"))
        for ((key, value) in listOf(
            "schema_version" to JsonPrimitive("1"),
            "category" to JsonPrimitive("UNSUPPORTED_CATEGORY"),
            "condition" to JsonPrimitive("PERMANENT"),
            "recovery_action" to JsonPrimitive("EXECUTE_PRIVATE_COMMAND"),
            "authorizes_retry" to JsonPrimitive(true),
            "authorizes_retry" to JsonPrimitive("false"),
            "requires_original_criterion_verification" to JsonPrimitive(false)
        )) {
            val malformed = JsonObject(typed + (key to value))
            assertNull(key, GitHubCausalFailure.gatewayClassification(malformed))
            val report = blocked("ENGINEERING_STEP_FAILED", malformed)
            val decision = GitHubEffectiveRecovery.resolve(report)
            assertEquals("REVIEW_RETAINED_EVIDENCE", decision.action)
            assertFalse(decision.continueWork || decision.verificationOnly)
            val advice = requireNotNull(ExecutionRecoveryGuidance.gateway("ENGINEERING_STEP_FAILED", report["blocked_reason"] as JsonObject))
            assertFalse(advice.explanation.contains("EXECUTE_PRIVATE_COMMAND"))
            assertNull(GitHubCausalFailure.retained(JsonObject(cause + ("failure_classification" to malformed))))
        }
    }

    @Test fun uncertainMutationWinsOverStorageRepairAndAnInvalidRetryClaim() {
        val mutation = classification("MUTATION_OUTCOME", "UNKNOWN", "RECONCILE_REMOTE_OUTCOME")
        for (typed in listOf(mutation, JsonObject(mutation + ("authorizes_retry" to JsonPrimitive(true))))) {
            val report = blocked("ENGINEERING_DURABLE_STORAGE_UNAVAILABLE", typed)
            assertEquals(GitHubEffectiveRecovery.Kind.RECONCILE_REMOTE_OUTCOME, GitHubEffectiveRecovery.resolve(report).kind)
            val cause = requireNotNull(GitHubCausalFailure.capture(report))
            assertEquals(JsonPrimitive(true), cause["requires_reconciliation"])
            val explanation = GitHubFailurePresentation.explain("ENGINEERING_DURABLE_STORAGE_UNAVAILABLE", report["blocked_reason"] as JsonObject, false, false)
            assertTrue(explanation.text().contains("uncertain writes must not be repeated"))
            assertFalse(explanation.text().contains("Restore Gateway storage"))
        }
    }

    @Test fun typedUnknownOutcomeWinsOverMalformedOrNonmutationClassification() {
        for (code in listOf("EXECUTION_OPERATION_UNKNOWN_OUTCOME", "UNKNOWN_WRITE_RESULT", "GATEWAY_OUTCOME_UNKNOWN", "TOOL_OUTCOME_UNKNOWN", "GATEWAY_TOOL_OUTCOME_UNKNOWN", "REMOTE_OUTCOME_UNKNOWN", "RECONCILIATION_REQUIRED", "GATEWAY_ADMISSION_UNCONFIRMED", "PROVIDER_WAIT_OUTCOME_UNKNOWN", "DISPATCH_OUTCOME_UNKNOWN")) {
            for (typed in listOf(JsonObject(emptyMap()), classification("TRANSPORT", "TEMPORARY", "RETRY_ORIGINAL_STAGE_WITHIN_BUDGET"))) {
                val report = blocked(code, typed)
                val reason = report["blocked_reason"] as JsonObject
                assertEquals(ExecutionRecoveryGuidance.Action.RECONCILE_ORIGINAL, ExecutionRecoveryGuidance.gateway(code, reason)?.action)
                assertEquals(ExecutionRecoveryGuidance.Action.RECONCILE_ORIGINAL, ExecutionRecoveryGuidance.from(code, failureDetails = reason)?.action)
                assertEquals(GitHubEffectiveRecovery.Kind.RECONCILE_REMOTE_OUTCOME, GitHubEffectiveRecovery.resolve(report).kind)
                val cause = requireNotNull(GitHubCausalFailure.capture(report))
                assertEquals(JsonPrimitive(true), cause["requires_reconciliation"])
                assertEquals(JsonPrimitive(false), cause["resume_allowed"])
                assertEquals(cause, GitHubCausalFailure.retained(cause))
                val explanation = GitHubFailurePresentation.explain(code, reason, false, false)
                assertTrue(explanation.text().contains("uncertain writes must not be repeated"))
                assertFalse(explanation.text().contains("provider capacity"))
            }
        }
    }

    @Test fun staleHistoricalClassificationCannotChangeTheCurrentFailureOrCompletedTask() {
        val stale = classification("DURABLE_STORAGE", "PREREQUISITE", "RESTORE_DURABLE_STORAGE")
        val current = buildJsonObject {
            put("failure_classification", stale)
            put("last_failure", stale)
            put("original_failure", buildJsonObject { put("code", "SAVED_PAGE_BODY_UNAVAILABLE") })
        }
        assertNull(GitHubCausalFailure.capture(current)?.get("failure_classification"))
        assertFalse(GitHubEffectiveRecovery.resolve(current).action == "RESTORE_DURABLE_STORAGE")
        val completed = buildJsonObject {
            put("last_failure", stale)
            put("completion_verified", true)
            put("response_delivered", true)
            put("task_outcome", "COMPLETED")
        }
        assertEquals(GitHubEffectiveRecovery.Kind.NONE, GitHubEffectiveRecovery.resolve(completed).kind)
    }
}
