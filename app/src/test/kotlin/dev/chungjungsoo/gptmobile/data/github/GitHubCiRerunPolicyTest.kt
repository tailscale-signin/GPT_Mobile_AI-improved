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

    @Test fun selectedJobBindsTheFullAttemptAndOnlyNarrowsTheRerun() {
        val job = GitHubCiRerunPolicy.Job(55, 9, head, 3, "completed", "failure")
        for (conclusion in listOf("failure", "timed_out")) {
            assertEquals(true, GitHubCiRerunPolicy.eligibleJob(job.copy(conclusion = conclusion), 55, 9, head, 3))
        }
        assertEquals("/jobs/55/rerun", GitHubCiRerunPolicy.failedJobPath(9, 55))
        assertEquals("/runs/9/rerun-failed-jobs", GitHubCiRerunPolicy.failedJobPath(9, null))
        assertEquals(true, runCatching { GitHubCiRerunPolicy.failedJobPath(9, 0) }.isFailure)
    }

    @Test fun selectedJobRejectsStaleSuccessfulUnknownOrUnboundObservations() {
        val job = GitHubCiRerunPolicy.Job(55, 9, head, 3, "completed", "failure")
        val rejected = listOf(
            job.copy(id = 56),
            job.copy(runId = 10),
            job.copy(head = "b".repeat(40)),
            job.copy(attempt = null),
            job.copy(attempt = 2),
            job.copy(status = "in_progress"),
            job.copy(conclusion = null),
            job.copy(conclusion = "success"),
            job.copy(conclusion = "cancelled"),
            job.copy(conclusion = "skipped"),
            job.copy(conclusion = "action_required")
        )
        for (observed in rejected) {
            assertEquals(false, GitHubCiRerunPolicy.eligibleJob(observed, 55, 9, head, 3))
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
