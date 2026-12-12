package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.Serializable

/** Frozen observation of unfinished contributors; no remote work is cancelled or replayed. */
@Serializable
data class CombinedCollectionQuorum(
    val includedProfileUids: Set<String>,
    val deferredAttempts: Map<String, String>,
    val requiredReplies: Int
) {
    fun matches(requested: CombinedRequestedPolicy, allToolsDisabled: Boolean, activeUids: Set<String>, included: Set<String>): Boolean =
        enabled(requested, allToolsDisabled) &&
            included == includedProfileUids &&
            included.size >= requiredReplies &&
            requiredReplies == minimum(activeUids.size) &&
            included.intersect(deferredAttempts.keys).isEmpty() &&
            included + deferredAttempts.keys == activeUids &&
            deferredAttempts.isNotEmpty() &&
            deferredAttempts.values.all(String::isNotBlank) &&
            deferredAttempts.values.distinct().size == deferredAttempts.size &&
            activeUids.all { it in requested.participantUids }

    fun instruction(): String = "Collection scope: ${includedProfileUids.size} completed contributor replies were frozen for this answer; ${deferredAttempts.size} accepted replies were still running. Use only the frozen replies. Mention this limited collection scope briefly; do not claim every contributor was included. Later replies remain individually available."

    fun matchesDeferred(profileUid: String, attemptId: String?, status: String?): Boolean =
        attemptId != null && deferredAttempts[profileUid] == attemptId && isPending(status)

    fun notice(): String {
        val pending = if (deferredAttempts.size == 1) "1 other reply was" else "${deferredAttempts.size} other replies were"
        return "This answer uses ${includedProfileUids.size} completed replies. $pending still running when its inputs were saved; later replies remain separately available."
    }

    companion object {
        fun minimum(participants: Int): Int = maxOf(2, participants / 2 + 1)

        fun isPending(status: String?): Boolean = status in setOf("QUEUED", "RUNNING", "WAITING_PROVIDER_LIMIT", "WAITING_MEMORY", "WAITING_REMOTE_JOB")

        fun enabled(requested: CombinedRequestedPolicy, allToolsDisabled: Boolean): Boolean {
            val preferences = CombinedSynthesisPreferences.from(requested.settings)
            return requested.singlePass &&
                allToolsDisabled &&
                requested.acceptedResearch == null &&
                preferences.quorumSynthesis &&
                preferences.sourceDiversity < 100 &&
                !CombinedRequestScope.requestsExplicitParticipants(requested.userPrompt)
        }

        fun capture(
            requested: CombinedRequestedPolicy,
            allToolsDisabled: Boolean,
            activeUids: Set<String>,
            completedUids: Set<String>,
            pendingAttempts: Map<String, String>
        ): CombinedCollectionQuorum? {
            val receipt = CombinedCollectionQuorum(completedUids, pendingAttempts, minimum(activeUids.size))
            return receipt.takeIf { it.matches(requested, allToolsDisabled, activeUids, completedUids) }
        }
    }
}
