package dev.chungjungsoo.gptmobile.data.agent

/** Decides when a merge can start using the completed, eligible replies. */
internal object CombinedCollectionPolicy {
    /** [busy] is true while the attempt can still produce a reply, for example during a retry. */
    data class Failure(val attemptId: String?, val category: String, val busy: Boolean = false)

    const val CONTENT_FILTERED = "CONTENT_FILTERED"

    private val settledWithoutReply = setOf("MODEL_UNAVAILABLE", "ENDPOINT_RETIRED", CONTENT_FILTERED)

    /** One reply needs no merge, so at least two complete replies must be there. */
    private const val MINIMUM_REPLIES = 2

    /** The failed attempts that need no decision. The result is empty while any other failure is open. */
    fun withoutUserDecision(failures: List<Failure>, completeReplies: Int, request: String): Set<String> {
        if (failures.isEmpty() || completeReplies < MINIMUM_REPLIES) return emptySet()
        if (CombinedRequestScope.requestsExplicitParticipants(request)) return emptySet()
        if (failures.any { it.category !in settledWithoutReply || it.attemptId == null || it.busy }) return emptySet()
        return failures.mapNotNullTo(linkedSetOf()) { it.attemptId }
    }

    /** Shown with the answer. Null when nothing was left out. */
    fun notice(requested: CombinedRequestedPolicy, included: Set<String>, deferred: Set<String>, leftOutAttempts: Int): String? {
        if (leftOutAttempts == 0) return null
        val models = requested.participantUids.filter { it !in included && it !in deferred }
            .mapNotNull { uid -> requested.requestedModels[uid]?.takeIf(String::isNotBlank)?.substringAfterLast('/') }
        if (models.isEmpty()) return null
        return "This answer uses ${included.size} replies. No usable reply from: ${models.joinToString(", ")}. Open those replies to see why."
    }
}
