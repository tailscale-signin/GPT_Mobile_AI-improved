package dev.chungjungsoo.gptmobile.data.agent

/**
 * Decides when a merge may start without asking. A model that no longer exists cannot answer later, so
 * waiting for a tap only delays the finished replies. Every other failure can still turn into a reply and
 * stays the person's decision.
 */
internal object CombinedCollectionPolicy {
    /** [busy] is true while the attempt can still produce a reply, for example during a retry. */
    data class Failure(val attemptId: String?, val category: String, val busy: Boolean = false)

    /** The provider answered that the model is gone. A retry gives the same answer until the profile changes. */
    private val gone = setOf("MODEL_UNAVAILABLE", "ENDPOINT_RETIRED")

    /** One reply needs no merge, so at least two complete replies must be there. */
    private const val MINIMUM_REPLIES = 2

    /** The failed attempts that need no decision. The result is empty while any other failure is open. */
    fun withoutUserDecision(failures: List<Failure>, completeReplies: Int, request: String): Set<String> {
        if (failures.isEmpty() || completeReplies < MINIMUM_REPLIES) return emptySet()
        if (CombinedRequestScope.requestsExplicitParticipants(request)) return emptySet()
        if (failures.any { it.category !in gone || it.attemptId == null || it.busy }) return emptySet()
        return failures.mapNotNullTo(linkedSetOf()) { it.attemptId }
    }

    /** Shown with the answer. Null when nothing was left out. */
    fun notice(requested: CombinedRequestedPolicy, included: Set<String>, deferred: Set<String>, leftOutAttempts: Int): String? {
        if (leftOutAttempts == 0) return null
        val models = requested.participantUids.filter { it !in included && it !in deferred }
            .mapNotNull { uid -> requested.requestedModels[uid]?.takeIf(String::isNotBlank)?.substringAfterLast('/') }
        if (models.isEmpty()) return null
        return "This answer uses ${included.size} replies. No reply came from: ${models.joinToString(", ")}. Open those replies to see why."
    }
}
