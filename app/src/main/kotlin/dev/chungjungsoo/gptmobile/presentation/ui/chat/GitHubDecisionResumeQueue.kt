package dev.chungjungsoo.gptmobile.presentation.ui.chat

/** A saved answer survives in the decision store; this queue only coordinates its local wake-up. */
internal class GitHubDecisionResumeQueue {
    private val pending = linkedSetOf<String>()
    private val observed = mutableSetOf<String>()

    fun restore(answeredIds: Collection<String>) {
        observed.retainAll(answeredIds.toSet())
        answeredIds.forEach { if (observed.add(it)) pending.add(it) }
        pending.retainAll(answeredIds.toSet())
    }

    fun request(id: String) {
        observed.add(id)
        pending.add(id)
    }

    fun remove(id: String) {
        pending.remove(id)
    }

    /** Busy transitions retain every answer; a failed admission requires an explicit retry. */
    fun next(validIds: Set<String>, busy: Boolean): String? {
        pending.retainAll(validIds)
        if (busy) return null
        val id = pending.firstOrNull() ?: return null
        pending.remove(id)
        return id
    }
}

/** Reply rows can have a different order from the current enabled-profile list. */
internal fun gitHubDecisionReplyIndex(profileUid: String, replyProfileUids: List<String?>): Int =
    replyProfileUids.indexOfFirst { it == profileUid }

/** A retry replacing the reply or a moved source must not inherit another run's wake-up. */
internal fun gitHubDecisionOwnsReply(decisionRun: String?, currentRun: String?, expectedHead: String?, currentHead: String?): Boolean =
    (decisionRun == null || decisionRun == currentRun) && (expectedHead == null || expectedHead.equals(currentHead, ignoreCase = true))

/** A choice emitted by a Continue turn still belongs to that exact run's original root task. */
internal fun gitHubDecisionMatchesHandoff(decisionSource: Int, decisionRun: String?, handoffSource: Int, handoffRun: String, ownerMessage: Int?): Boolean =
    decisionSource == handoffSource || decisionRun == handoffRun && ownerMessage == decisionSource
