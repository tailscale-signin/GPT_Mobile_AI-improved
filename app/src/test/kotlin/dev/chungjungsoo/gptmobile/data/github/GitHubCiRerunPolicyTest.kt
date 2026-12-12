package dev.chungjungsoo.gptmobile.data.github

import org.junit.Assert.assertEquals
import org.junit.Test

class GitHubCiRerunPolicyTest {
    private data class ScopeCase(val expectedHead: String, val expectedAttempt: Int, val observedHead: String?, val observedAttempt: Int?)

    private val head = "a".repeat(40)

    @Test fun exactCompletedFailureSelectsOnlyTheFailedJobMutation() {
        for (conclusion in listOf("failure", "cancelled", "timed_out", "action_required", "startup_failure", "stale")) {
            assertEquals(
                GitHubCiRerunPolicy.Decision.DISPATCH_FAILED_JOBS,
                GitHubCiRerunPolicy.admit(head, 3, head, 3, "completed", conclusion)
            )
        }
    }

    @Test fun successfulNeutralAndSkippedAttemptsDoNotDispatch() {
        for (conclusion in listOf("success", "neutral", "skipped", null)) {
            assertEquals(
                GitHubCiRerunPolicy.Decision.NO_ELIGIBLE_FAILURES,
                GitHubCiRerunPolicy.admit(head, 3, head, 3, "completed", conclusion)
            )
        }
    }

    @Test fun activeAttemptsWaitWithoutMutation() {
        for (status in listOf("queued", "in_progress", "pending", "requested", "waiting")) {
            assertEquals(
                GitHubCiRerunPolicy.Decision.RUN_ACTIVE,
                GitHubCiRerunPolicy.admit(head, 3, head, 3, status, null)
            )
        }
    }

    @Test fun revisionAndAttemptChangesCannotBorrowEligibility() {
        val other = "b".repeat(40)
        for ((expectedHead, expectedAttempt, observedHead, observedAttempt) in listOf(
            ScopeCase(head, 3, other, 3),
            ScopeCase(head, 3, head, 2),
            ScopeCase("invalid", 3, "invalid", 3),
            ScopeCase(head, 0, head, 0)
        )) {
            assertEquals(
                GitHubCiRerunPolicy.Decision.EXACT_SCOPE_CHANGED,
                GitHubCiRerunPolicy.admit(expectedHead, expectedAttempt, observedHead, observedAttempt, "completed", "failure")
            )
        }
    }

    @Test fun unknownStatesDoNotDispatch() {
        for (status in listOf("", "unknown", null)) {
            assertEquals(
                GitHubCiRerunPolicy.Decision.STATE_UNAVAILABLE,
                GitHubCiRerunPolicy.admit(head, 3, head, 3, status, "failure")
            )
        }
    }
}
