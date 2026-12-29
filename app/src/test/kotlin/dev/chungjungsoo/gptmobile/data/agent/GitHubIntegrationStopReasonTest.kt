package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class GitHubIntegrationStopReasonTest {
    private fun stopped(reason: GitHubIntegrationFinalization.Reason, calls: Int = 50, rounds: Int = 50) = requireNotNull(
        GitHubIntegrationFinalization.failure(true, false, "Test all GitHub integration tools.\n[github-integration-scope:v4 catalog=full pagination=bounded]", true, false, reason, rounds, calls, 50, 50)
    )

    @Test fun clippedLongRunKeepsItsMinimumWindowOnlyWithinTheAcceptedDeadline() {
        val policy = GitHubIntegrationFinalization
        assertFalse(policy.inAnswerWindow(59_999, 53_998, 60_000))
        assertEquals(true, policy.inAnswerWindow(59_999, 53_999, 60_000))
        assertEquals(true, policy.inAnswerWindow(4_000, 0, 600_000))
        assertFalse(policy.inAnswerWindow(4_000, 4_000, 600_000))
        assertFalse(policy.inAnswerWindow(4_000, 0, Long.MAX_VALUE))
        assertFalse(policy.inAnswerWindow(4_000, 0, 4_000))
    }

    @Test fun longRunsReserveBoundedAnswerTimeWithoutRenewalOrInventedCompletion() {
        val policy = GitHubIntegrationFinalization
        assertFalse(policy.inAnswerWindow(Long.MAX_VALUE, Long.MAX_VALUE - 1))
        assertFalse(policy.inAnswerWindow(1_000, 999))
        assertFalse(policy.inAnswerWindow(60_000, 53_999))
        assertEquals(true, policy.inAnswerWindow(60_000, 54_000))
        assertFalse(policy.inAnswerWindow(600_000, 539_999))
        assertEquals(true, policy.inAnswerWindow(600_000, 540_000))
        assertFalse(policy.inAnswerWindow(600_000, 600_000))
        val result = stopped(GitHubIntegrationFinalization.Reason.RUN_TIME_RESERVE, calls = 12, rounds = 14)
        assertEquals("PARTIAL", result.taskOutcome)
        assertEquals(JsonPrimitive(true), result.failureDetails?.get("tools_withheld_for_finalization"))
        val timeout = policy.runTimeout(600_000)
        assertEquals("RUN_DEADLINE_REACHED", timeout.errorCode)
        assertEquals("PARTIAL", timeout.taskOutcome)
        assertEquals(JsonPrimitive("task_budget"), timeout.failureDetails?.get("failed_stage"))
        assertEquals(JsonPrimitive(false), timeout.failureDetails?.get("request_replay_allowed"))
        assertNull(timeout.failureDetails?.get("dispatched"))
    }

    @Test fun measuredRoundCostProtectsTheAnswerWithoutExtendingTheTimeout() {
        val policy = GitHubIntegrationFinalization
        assertFalse(policy.inAnswerWindow(120_000, 98_999, previousRoundMillis = 9_000))
        assertEquals(true, policy.inAnswerWindow(120_000, 99_000, previousRoundMillis = 9_000))
        assertFalse(policy.inAnswerWindow(120_000, 95_999, previousRoundMillis = Long.MAX_VALUE))
        assertFalse(policy.inAnswerWindow(120_000, 120_000, previousRoundMillis = 9_000))
        assertFalse(policy.inAnswerWindow(20_000, 19_999, previousRoundMillis = 9_000))
    }

    @Test fun emptyLegacyRemainderCannotHideUnverifiedRequirementsOrAnUncertainOperation() {
        val policy = GitHubIntegrationFinalization
        val failure = stopped(GitHubIntegrationFinalization.Reason.RUN_TIME_RESERVE)
        val flat = JsonObject(mapOf("requirements" to JsonArray(listOf(JsonObject(mapOf("id" to JsonPrimitive("read"))))), "remaining_requirements" to JsonArray(emptyList())))
        val unresolved = JsonObject(flat + ("execution_ledger" to JsonObject(mapOf("unresolved_remote_outcomes" to JsonPrimitive(1)))))
        assertEquals(failure, policy.failureForCheckpoint(failure, unresolved))
        assertEquals(failure, policy.failureForCheckpoint(failure, JsonObject(flat + ("completion_verified" to JsonPrimitive(false)))))
        fun report(state: String): JsonObject {
            val row = JsonObject(mapOf("id" to JsonPrimitive("proof"), "state" to JsonPrimitive(state)))
            val ledger = JsonObject(mapOf("completion_verified" to JsonPrimitive(true), "requirements" to JsonArray(listOf(row))))
            return JsonObject(flat + ("completion_verified" to JsonPrimitive(true)) + ("acceptance_ledger" to ledger))
        }
        assertEquals(failure, policy.failureForCheckpoint(failure, report("BLOCKED")))
        assertNull(policy.failureForCheckpoint(failure, report("PASS")))
    }

    @Test fun toolExhaustionWinsTheNativeLoopTieAndRetainsTheSecondaryBoundary() {
        val failure = stopped(GitHubIntegrationFinalization.Reason.MODEL_TOOL_ROUND_LIMIT)
        assertEquals("TOOL_BUDGET_EXHAUSTED", failure.errorCode)
        assertEquals("PARTIAL", failure.taskOutcome)
        val details = requireNotNull(failure.failureDetails)
        assertEquals(JsonPrimitive("TOOL_CALLS"), details["primary_limiting_resource"])
        assertEquals(JsonPrimitive("TOOL_CALL_LIMIT"), details["stop_reason"])
        assertEquals(JsonArray(listOf(JsonPrimitive("MODEL_TOOL_ROUND_LIMIT"))), details["secondary_stop_reasons"])
        assertEquals(JsonPrimitive(false), details["model_generation_failure_observed"])
        assertEquals(JsonPrimitive("EXECUTION_LOOP_NOT_MODEL_INFERENCE"), details["rounds_scope"])
        assertFalse(failure.message.contains("model returned no"))
    }

    @Test fun aLoopOnlyBoundaryDoesNotInventMissingModelOutput() {
        val failure = stopped(GitHubIntegrationFinalization.Reason.MODEL_TOOL_ROUND_LIMIT, calls = 12)
        assertEquals("GITHUB_EXECUTION_ROUND_LIMIT", failure.errorCode)
        assertEquals(JsonPrimitive("EXECUTION_LOOP_ROUNDS"), failure.failureDetails?.get("primary_limiting_resource"))
    }

    @Test fun stalledWorkWithReceiptsIsPartialButAStallBeforeExecutionIsBlocked() {
        val partial = stopped(GitHubIntegrationFinalization.Reason.NO_PROGRESS, calls = 3, rounds = 4)
        assertEquals("PARTIAL", partial.taskOutcome)
        assertEquals(JsonPrimitive("PARTIAL_WITH_RECEIPTS_AND_CONTINUATIONS"), partial.failureDetails?.get("retained_report_state"))
        assertEquals(JsonPrimitive(3), partial.failureDetails?.get("tool_calls_used"))

        val blocked = stopped(GitHubIntegrationFinalization.Reason.NO_PROGRESS, calls = 0, rounds = 4)
        assertEquals("BLOCKED", blocked.taskOutcome)
    }

    @Test fun repeatedOperationFailuresRetainPartialOutcomeWhenReceiptsExist() {
        val failure = stopped(GitHubIntegrationFinalization.Reason.CONSECUTIVE_OPERATION_FAILURES, calls = 3, rounds = 4)
        assertEquals("PARTIAL", failure.taskOutcome)
        assertEquals(JsonPrimitive("CONSECUTIVE_OPERATION_FAILURES"), failure.failureDetails?.get("stop_reason"))
    }

    @Test fun userStopWinsWhileACompletedCheckpointSupersedesBudgetOnly() {
        val complete = JsonObject(mapOf("requirements" to JsonArray(listOf(JsonObject(mapOf("id" to JsonPrimitive("read"))))), "remaining_requirements" to JsonArray(emptyList())))
        assertNull(GitHubIntegrationFinalization.failureForCheckpoint(stopped(GitHubIntegrationFinalization.Reason.TOOL_CALL_LIMIT), complete))
        val user = stopped(GitHubIntegrationFinalization.Reason.USER_STOP)
        assertEquals(JsonPrimitive("USER_STOP"), user.failureDetails?.get("stop_reason"))
        assertEquals(user, GitHubIntegrationFinalization.failureForCheckpoint(user, complete))
    }
}
