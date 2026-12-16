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
