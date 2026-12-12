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
