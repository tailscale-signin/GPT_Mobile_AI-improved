package dev.chungjungsoo.gptmobile.data.github

internal object GitHubCiRerunPolicy {
    enum class Decision {
        DISPATCH_FAILED_JOBS,
        NO_ELIGIBLE_FAILURES,
        RUN_ACTIVE,
        STATE_UNAVAILABLE,
        EXACT_SCOPE_CHANGED
    }

    private val activeStates = setOf("queued", "in_progress", "pending", "requested", "waiting")
    private val eligibleConclusions = setOf("failure", "cancelled", "timed_out", "action_required", "startup_failure", "stale")

    data class Job(
        val id: Long?,
        val runId: Long?,
        val head: String?,
        val attempt: Int?,
        val status: String?,
        val conclusion: String?
    )

    /** A selected job can never fall back to the wider failed-jobs endpoint. */
    fun eligibleJob(
        job: Job,
        jobId: Long,
        runId: Long,
        head: String,
        attempt: Int
    ): Boolean = jobId > 0 &&
        runId > 0 &&
        job.id == jobId &&
        job.runId == runId &&
        job.conclusion in setOf("failure", "timed_out") &&
        admit(head, attempt, job.head, job.attempt, job.status, job.conclusion) == Decision.DISPATCH_FAILED_JOBS

    fun failedJobPath(runId: Long, jobId: Long?): String {
        require(runId > 0)
        if (jobId == null) return "/runs/$runId/rerun-failed-jobs"
        require(jobId > 0)
        return "/jobs/$jobId/rerun"
    }

    fun admit(
        expectedHead: String,
        expectedAttempt: Int,
        observedHead: String?,
        observedAttempt: Int?,
        status: String?,
        conclusion: String?
    ): Decision {
        if (!expectedHead.matches(Regex("[a-fA-F0-9]{40}")) ||
            expectedAttempt <= 0 ||
            !expectedHead.equals(observedHead, ignoreCase = true) ||
            expectedAttempt != observedAttempt
        ) {
            return Decision.EXACT_SCOPE_CHANGED
        }
        if (status in activeStates) return Decision.RUN_ACTIVE
        if (status != "completed") return Decision.STATE_UNAVAILABLE
        return if (conclusion in eligibleConclusions) Decision.DISPATCH_FAILED_JOBS else Decision.NO_ELIGIBLE_FAILURES
    }
}
