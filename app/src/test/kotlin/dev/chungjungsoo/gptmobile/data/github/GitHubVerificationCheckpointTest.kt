package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentRunTerminalDiagnostics
import dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubVerificationCheckpointTest {
    private val criteria = listOf("Repository", "Branch", "Pull requests", "Checks", "Failures", "Reviews", "Next actions")
    private val binding = "accepted-task"
    private val contract = buildJsonObject {
        put("schema", "github.task-contract.v1")
        put("binding", binding)
        put("request_digest", GitHubEvidenceBook.digest("accepted request"))
        put("acceptance_criteria", JsonArray(criteria.map(::JsonPrimitive)))
    }
    private val fault = buildJsonObject {
        put("failure_code", GitHubVerificationFault.CODE)
        put("failed_stage", "verification")
        put("task_outcome", "PARTIAL")
        put("evidence_retention_complete", true)
        put("retryable_without_new_input", false)
        put("resume_allowed", false)
        put("recovery_action", "INSPECT_VERIFICATION_FAILURE")
    }
    private val emptyRead = buildJsonObject {
        put("trusted", true)
        put("success", true)
        put("result", buildJsonObject { put("pull_requests", JsonArray(emptyList())) })
    }

    @Test fun fallbackRestoresEveryAcceptedCriterionWithoutInventingProofOrChangingTheContract() {
        val before = contract.toString()
        val prepared = GitHubVerificationCheckpoint.prepare(fault, contract, binding, emptyMap())
        val rows = prepared.getValue("requirements").jsonArray.map { it.jsonObject }
        assertEquals(criteria, rows.map { (it.getValue("requirement") as JsonPrimitive).content })
        assertEquals(criteria.map(GitHubRequestCompletion::id), rows.map { (it.getValue("id") as JsonPrimitive).content })
        assertTrue(rows.all { it["acceptance_state"] == JsonPrimitive("BLOCKED") })
        assertEquals(prepared["requirements"], prepared["remaining_requirements"])
        assertEquals(JsonPrimitive(false), prepared["completion_verified"])
        assertEquals(contract["request_digest"], prepared["request_digest"])
        assertEquals(before, contract.toString())
        assertFalse(GitHubVerificationCheckpoint.canVerify(prepared))
    }

    @Test fun aNonemptySubsetCannotSilentlyRetireOtherAcceptedObligations() {
        val verified = buildJsonObject {
            put("id", GitHubRequestCompletion.id(criteria.first()))
            put("requirement", criteria.first())
            put("status", "PASS")
            put("acceptance_state", "PASS")
            put("evidence_receipt_ids", JsonArray(listOf(JsonPrimitive("native-proof"))))
        }
        val subset = JsonObject(fault + mapOf("requirements" to JsonArray(listOf(verified)), "completion_verified" to JsonPrimitive(true)))
        val restored = GitHubVerificationCheckpoint.prepare(subset, contract, binding, mapOf("native-proof" to emptyRead))
        val requirements = restored.getValue("requirements").jsonArray
        assertEquals(7, requirements.size)
        assertEquals(verified, requirements.first())
        assertEquals(6, restored.getValue("remaining_requirements").jsonArray.size)
        assertTrue(requirements.drop(1).all { it.jsonObject["acceptance_state"] == JsonPrimitive("BLOCKED") })
        assertEquals(JsonPrimitive(false), restored["completion_verified"])
        val conflicting = JsonObject(subset + ("requirements" to JsonArray(listOf(verified, verified))))
        val repaired = GitHubVerificationCheckpoint.prepare(conflicting, contract, binding, mapOf("native-proof" to emptyRead))
        assertEquals(7, repaired.getValue("requirements").jsonArray.size)
        assertTrue(repaired.getValue("requirements").jsonArray.all { it.jsonObject["acceptance_state"] == JsonPrimitive("BLOCKED") })
    }

    @Test fun malformedOptionalRendererFieldsCannotEraseAnIntactAcceptedContract() {
        val malformed = JsonObject(fault + mapOf("requirements" to JsonPrimitive(42), "remaining_requirements" to JsonPrimitive(true)))
        val prepared = GitHubVerificationCheckpoint.prepare(malformed, JsonObject(contract + ("acceptance_contract" to JsonArray(emptyList()))), binding, emptyMap())
        assertEquals(7, prepared.getValue("requirements").jsonArray.size)
        assertTrue(prepared.getValue("requirements").jsonArray.all { it.jsonObject["acceptance_state"] == JsonPrimitive("BLOCKED") })
    }

    @Test fun aForeignMissingOrMalformedContractCannotAuthorizeVerification() {
        for (accepted in listOf(null, JsonObject(contract + ("binding" to JsonPrimitive("foreign"))), JsonObject(contract + ("request_digest" to JsonPrimitive("not-a-digest"))), JsonObject(contract + ("acceptance_criteria" to JsonArray(emptyList()))))) {
            val prepared = GitHubVerificationCheckpoint.prepare(fault, accepted, binding, mapOf("empty-read" to emptyRead))
            assertFalse(GitHubVerificationCheckpoint.canVerify(prepared))
            assertFalse(GitHubEffectiveRecovery.resolve(prepared).verificationOnly)
        }
    }

    @Test fun successfulEmptyReadIsUsefulButAnEmptyUntrustedFailedOrExcludedStoreIsNot() {
        for ((read, expected) in listOf(
            null to false,
            emptyRead to true,
            JsonObject(emptyRead + ("trusted" to JsonPrimitive(false))) to false,
            JsonObject(emptyRead + ("success" to JsonPrimitive(false))) to false,
            JsonObject(emptyRead + ("verification_eligible" to JsonPrimitive(false))) to false
        )) {
            val prepared = GitHubVerificationCheckpoint.prepare(fault, contract, binding, read?.let { mapOf("empty-read" to it) }.orEmpty())
            val recovery = GitHubEffectiveRecovery.resolve(prepared)
            assertEquals(expected, recovery.verificationOnly)
            assertFalse(recovery.continueWork)
            assertEquals(JsonPrimitive(false), recovery.json()["request_replay_allowed"])
        }
    }

    @Test fun mismatchedTaskOrMalformedNativeInputCannotOfferVerification() {
        val prepared = GitHubVerificationCheckpoint.prepare(fault, contract, binding, mapOf("read" to emptyRead))
        for (changed in listOf(
            JsonObject(prepared + ("binding" to JsonPrimitive("other-task"))),
            JsonObject(prepared + ("request_digest" to JsonPrimitive("b".repeat(64)))),
            JsonObject(prepared + (GitHubVerificationCheckpoint.INPUT_KEY to JsonObject(prepared.getValue(GitHubVerificationCheckpoint.INPUT_KEY).jsonObject + ("eligible_receipt_count" to JsonPrimitive("1")))))
        )) {
            assertFalse(GitHubVerificationCheckpoint.canVerify(changed))
        }
    }

    @Test fun authorityApprovalAndUnknownOutcomeBlockersRemainStrongerThanUsefulSavedInput() {
        val prepared = GitHubVerificationCheckpoint.prepare(fault, contract, binding, mapOf("read" to emptyRead))
        for ((change, expected) in listOf(
            mapOf("task_outcome" to JsonPrimitive("CONFIGURATION_INVALIDATED")) to GitHubEffectiveRecovery.Kind.REFRESH_AUTHORITY,
            mapOf("failure_code" to JsonPrimitive("PERMISSION_REVOKED")) to GitHubEffectiveRecovery.Kind.REFRESH_AUTHORITY,
            mapOf("requires_reconciliation" to JsonPrimitive(true)) to GitHubEffectiveRecovery.Kind.RECONCILE_REMOTE_OUTCOME,
            mapOf("pending_approvals" to JsonArray(listOf(buildJsonObject { put("id", "approval") }))) to GitHubEffectiveRecovery.Kind.REVIEW_APPROVAL,
            mapOf("evidence_retention_complete" to JsonPrimitive(false)) to GitHubEffectiveRecovery.Kind.INSPECT_FAILURE
        )) {
            val recovery = GitHubEffectiveRecovery.resolve(JsonObject(prepared + change))
            assertEquals(expected, recovery.kind)
            assertFalse(recovery.verificationOnly || recovery.continueWork)
            assertEquals(JsonPrimitive(false), recovery.json()["request_replay_allowed"])
        }
    }

    @Test fun aRejectedPlanPreservesItsCapacityPrerequisiteEvenWithUsefulSavedReceipts() {
        val prepared = GitHubVerificationCheckpoint.prepare(fault, contract, binding, mapOf("read" to emptyRead))
        for (rejected in listOf(GitHubAcceptancePublicationEvidence.Extraction.PLAN_INPUT_LIMIT, GitHubAcceptancePublicationEvidence.Extraction.PLAN_LIMIT_CHANGED)) {
            val observed = GitHubAcceptancePublicationEvidence.record(
                GitHubAcceptancePublicationEvidence.Source.PARTIAL_FALLBACK,
                1,
                "unsupported draft",
                rejected,
                1,
                9000,
                8192
            )
            val report = JsonObject(prepared + mapOf("failure_code" to JsonPrimitive("GITHUB_EXTRACTION_UNAVAILABLE"), GitHubAcceptancePublicationEvidence.KEY to observed))
            val decision = GitHubEffectiveRecovery.resolve(report)
            assertEquals("UPDATE_EXTRACTION_INPUT_CAPACITY", decision.action)
            assertFalse(decision.verificationOnly || decision.continueWork)
            assertEquals(JsonPrimitive(false), decision.json()["request_replay_allowed"])
        }
    }

    @Test fun originalCausalIdentitySurvivesGenericAndMissingProviderClassification() {
        val prepared = GitHubVerificationCheckpoint.prepare(fault, contract, binding, emptyMap())
        val cause = requireNotNull(GitHubCausalFailure.capture(prepared))
        assertEquals(cause, GitHubCausalFailure.retained(cause))
        val earlier = buildJsonObject {
            put("code", "GATEWAY_OUTCOME_UNKNOWN")
            put("failed_stage", "tool_dispatch")
            put("requires_reconciliation", true)
        }
        val originalReport = JsonObject(prepared + ("original_failure" to earlier))
        val originalCause = requireNotNull(GitHubCausalFailure.capture(originalReport))
        assertEquals(JsonPrimitive("GATEWAY_OUTCOME_UNKNOWN"), originalCause["code"])
        assertEquals(JsonPrimitive("tool_dispatch"), originalCause["failed_stage"])
        assertEquals(JsonPrimitive("RECONCILE_REMOTE_OUTCOME"), originalCause["recovery_action"])
        val unknownStage = JsonObject(prepared + ("original_failure" to JsonObject(earlier - "failed_stage")))
        assertEquals(JsonPrimitive("stage_not_recorded"), GitHubCausalFailure.capture(unknownStage)?.get("failed_stage"))
        val assessment = GitHubRunAcceptance.Assessment("BLOCKED", "evidence", 7, 0, 0, taskOutcome = "PARTIAL", causalFailure = cause)
        for (failure in listOf(null, ProfileFailureRecord("INCOMPLETE", true))) {
            val terminal = AgentRunTerminalDiagnostics.from(AgentRunStatus.PARTIAL, failure, assessment)
            assertEquals(GitHubVerificationFault.CODE, terminal.reason)
            assertEquals("verification", terminal.stage)
            assertEquals("INSPECT_VERIFICATION_FAILURE", terminal.recoveryAction)
            assertFalse(terminal.retryable)
        }
    }

    @Test fun aNewPermissionFailureCannotBorrowTheOlderVerifiersRecovery() {
        val prepared = GitHubVerificationCheckpoint.prepare(fault, contract, binding, mapOf("read" to emptyRead))
        val assessment = GitHubRunAcceptance.Assessment("BLOCKED", "evidence", 7, 0, 0, causalFailure = GitHubCausalFailure.capture(prepared))
        val terminal = AgentRunTerminalDiagnostics.from(
            AgentRunStatus.BLOCKED,
            ProfileFailureRecord("PERMISSION_REVOKED", false, phase = "provider_admission", recoveryActions = listOf("RESTORE_AUTHORIZED_CONFIGURATION")),
            assessment
        )
        assertEquals("PERMISSION_REVOKED", terminal.reason)
        assertEquals("provider_admission", terminal.stage)
        assertEquals("RESTORE_AUTHORIZED_CONFIGURATION", terminal.recoveryAction)
        assertFalse(terminal.retryable)
    }

    @Test fun unknownOutcomeCannotBeReclassifiedAsAnInternalVerifierFailure() {
        val cause = GitHubCausalFailure.capture(GitHubVerificationCheckpoint.prepare(fault, contract, binding, emptyMap()))
        val terminal = AgentRunTerminalDiagnostics.from(
            AgentRunStatus.PARTIAL,
            null,
            GitHubRunAcceptance.Assessment("UNKNOWN_OUTCOME", "evidence", 7, 0, 1, causalFailure = cause)
        )
        assertEquals("RECONCILIATION_REQUIRED", terminal.reason)
        assertEquals("RECONCILE_TOOL_RECEIPTS", terminal.recoveryAction)
        assertFalse(terminal.retryable)
    }

    @Test fun causalMetadataRejectsMalformedIdentifiersAndReplayAuthority() {
        val cause = requireNotNull(GitHubCausalFailure.capture(fault))
        assertEquals(null, GitHubCausalFailure.retained(JsonObject(cause + ("code" to JsonPrimitive("private arbitrary text")))))
        assertEquals(null, GitHubCausalFailure.retained(JsonObject(cause + ("request_replay_allowed" to JsonPrimitive(true)))))
        assertEquals(null, GitHubCausalFailure.retained(JsonObject(cause + ("retryable" to JsonPrimitive("false")))))
        assertEquals(null, GitHubCausalFailure.capture(JsonObject(fault + ("failure_code" to JsonPrimitive("private raw exception")))))
    }
}
