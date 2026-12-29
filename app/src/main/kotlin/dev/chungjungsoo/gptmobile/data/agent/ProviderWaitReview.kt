package dev.chungjungsoo.gptmobile.data.agent

/** Render a refused or uncertain wait. Scheduling and replay authority remain with the wait store. */
internal object ProviderWaitReview {
    fun guidance(category: String?, reason: String?): String {
        val cause = if (category == "DNS_RESOLUTION_FAILED") "DNS could not resolve the service address. " else ""
        val action = when (reason) {
            "REMOTE_OUTCOME_UNKNOWN", "GATEWAY_COMMAND_PRESENT", "REMOTE_JOB_PRESENT" ->
                "Check the original remote operation and its saved receipts before continuing. Do not submit it again."
            "PERSISTENCE_OUTCOME_UNKNOWN" ->
                "The app could not confirm whether a resume was scheduled. Check the saved task and pending work before starting another request."
            "INITIAL_OUTPUT_PRESENT" ->
                "Earlier output or tool activity prevented an automatic restart. Check the connection and review the completed steps before continuing. Verify any uncertain changes first."
            "AUTHORITY_CHANGED", "AUTHORITY_UNAVAILABLE", "ROUTE_MISMATCH", "OWNER_CHANGED" ->
                "Check the original account, connection and permissions before continuing the saved work."
            "CHECKPOINT_CHANGED", "CONTINUATION_PREFIX_CHANGED" ->
                "Review the changed checkpoint and match it to the saved conversation before continuing."
            "DEADLINE_EXPIRED", "RETRY_LIMIT_REACHED" ->
                "The task reached its time or retry limit. Review the remaining work and its limits before continuing."
            else -> "Review the saved steps and confirm any uncertain results before continuing."
        }
        return cause + action
    }
}
