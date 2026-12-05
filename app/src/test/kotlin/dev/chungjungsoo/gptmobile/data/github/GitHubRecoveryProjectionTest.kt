package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class GitHubRecoveryProjectionTest {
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
