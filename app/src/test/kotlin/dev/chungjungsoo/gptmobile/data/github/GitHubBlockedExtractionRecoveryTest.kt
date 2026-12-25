package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class GitHubBlockedExtractionRecoveryTest {
    private val actions = mapOf(
        "GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED" to "REVIEW_EXTRACTION_CONTRACT_BEFORE_NEW_ATTEMPT",
        "GITHUB_EXTRACTION_REPAIR_STATE_INVALID" to "INSPECT_SAVED_EXTRACTION_STATE",
        "GITHUB_EXTRACTION_INPUT_LIMIT" to "UPDATE_EXTRACTION_INPUT_CAPACITY"
    )

    private fun report(code: String, originalCode: String? = null): JsonObject = buildJsonObject {
        put("failure_code", code)
        put("retryable_without_new_input", false)
        put("evidence_retention_complete", true)
        put("recovery_action", actions.getValue(code))
        put(
            "verification_failure",
            buildJsonObject {
                put("code", code)
                put("failed_stage", "claim_extraction")
                put("recovery_action", actions.getValue(code))
            }
        )
        originalCode?.let {
            put(
                "original_failure",
                buildJsonObject {
                    put("code", it)
                    put("failed_stage", "claim_extraction")
                    put("recovery_action", "RESUME_SAVED_BATCH_WITH_SCHEMA_VALIDATION")
                }
            )
        }
    }

    @Test fun blockedRepairsKeepTheirConcreteActionWithAndWithoutAnEarlierFailure() {
        for ((code, action) in actions) {
            for (original in listOf(null, "GITHUB_EXTRACTION_INVALID_RESPONSE", "GITHUB_EXTRACTION_FAILED")) {
                val decision = GitHubEffectiveRecovery.resolve(report(code, original))
                assertEquals("$code after $original", GitHubEffectiveRecovery.Kind.INSPECT_FAILURE, decision.kind)
                assertEquals(action, decision.action)
                assertFalse(decision.continueWork)
                assertFalse(decision.verificationOnly)
                assertEquals(JsonPrimitive(false), decision.json()["user_verification_retry_allowed"])
            }
        }
    }

    @Test fun anOlderTopLevelFailureCannotHideARecognizedBlockedVerificationLayer() {
        for ((code, action) in actions) {
            val retained = JsonObject(
                report(code, "GITHUB_EXTRACTION_INVALID_RESPONSE") + mapOf(
                    "failure_code" to JsonPrimitive("GITHUB_EXTRACTION_INVALID_RESPONSE"),
                    "recovery_action" to JsonPrimitive("RESUME_VERIFICATION")
                )
            )
            val decision = GitHubEffectiveRecovery.resolve(retained)
            assertEquals(GitHubEffectiveRecovery.Kind.INSPECT_FAILURE, decision.kind)
            assertEquals(action, decision.action)
            assertFalse(decision.verificationOnly)
        }
    }

    @Test fun staleCooldownCannotReplaceACompletedRepairBlock() {
        for ((code, action) in actions) {
            val retained = JsonObject(report(code) + ("retry_not_before_ms" to JsonPrimitive(5000)))
            val decision = GitHubEffectiveRecovery.resolve(retained)
            assertEquals(GitHubEffectiveRecovery.Kind.INSPECT_FAILURE, decision.kind)
            assertEquals(action, decision.action)
        }
    }

    @Test fun theCurrentBlockedCodeTakesPriorityOverEarlierGenericFailureLabels() {
        val retained = buildJsonObject {
            put("current_failure_code", "GITHUB_EXTRACTION_INPUT_LIMIT")
            put("failure_code", "GITHUB_EXTRACTION_FAILED")
            put("reason_code", "GITHUB_EXTRACTION_INVALID_RESPONSE")
            put("evidence_retention_complete", true)
            put("recovery_action", "RESUME_VERIFICATION")
        }
        val decision = GitHubEffectiveRecovery.resolve(retained)
        assertEquals(GitHubEffectiveRecovery.Kind.INSPECT_FAILURE, decision.kind)
        assertEquals("UPDATE_EXTRACTION_INPUT_CAPACITY", decision.action)
        assertFalse(decision.verificationOnly)
    }

    @Test fun unknownOutcomesChangedAuthorityAndApprovalsKeepHigherPriority() {
        val blocked = report("GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED")
        val cases = listOf(
            buildJsonObject { put("requires_reconciliation", true) } to GitHubEffectiveRecovery.Kind.RECONCILE_REMOTE_OUTCOME,
            buildJsonObject { put("task_outcome", "CONFIGURATION_INVALIDATED") } to GitHubEffectiveRecovery.Kind.REFRESH_AUTHORITY,
            buildJsonObject { put("recovery_action", "WAITING_FOR_APPROVAL") } to GitHubEffectiveRecovery.Kind.REVIEW_APPROVAL
        )
        for ((fields, kind) in cases) assertEquals(kind, GitHubEffectiveRecovery.resolve(JsonObject(blocked + fields)).kind)
    }

    @Test fun durableCompletedDeliverySupersedesAnOlderRepairBlock() {
        val completed = JsonObject(
            report("GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED") + buildJsonObject {
                put("completion_verified", true)
                put("response_delivered", true)
                put("task_outcome", "COMPLETED")
                put("execution_ledger", buildJsonObject { put("requested_task", "VERIFIED_COMPLETE") })
            }
        )
        assertEquals(GitHubEffectiveRecovery.Kind.NONE, GitHubEffectiveRecovery.resolve(completed).kind)
        assertEquals(GitHubEffectiveRecovery.Kind.RECONCILE_REMOTE_OUTCOME, GitHubEffectiveRecovery.resolve(JsonObject(completed + ("requires_reconciliation" to JsonPrimitive(true)))).kind)
    }
}
