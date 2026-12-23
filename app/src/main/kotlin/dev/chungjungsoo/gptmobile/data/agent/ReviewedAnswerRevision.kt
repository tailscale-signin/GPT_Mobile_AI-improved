package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage

/**
 * Hands one checked correction from the review owner to the answer publication owner.
 * Its presence means a supported draft may be shown before the optional check ends,
 * because the publication owner can replace that draft instead of appending to it.
 */
internal class ReviewedAnswerRevision {
    data class Revision(val draftDigest: String, val text: String, val lineage: OutputLineage)

    private var pending: Revision? = null

    @Synchronized
    fun offer(draft: String, text: String, lineage: OutputLineage) {
        pending = Revision(IntelligenceExecutionPolicy.digest(draft), text, lineage)
    }

    /** Consumed once. The caller must still match the digest against its published draft. */
    @Synchronized
    fun take(): Revision? = pending.also { pending = null }

    @Synchronized
    fun clear() {
        pending = null
    }

    companion object {
        /** Constrained formats, health decisions and speech keep the single checked publication. */
        fun eligible(request: String, spoken: Boolean): Boolean = !spoken &&
            !SafetyCriticalIntent.needsEvidence(request) &&
            unrestrictedIntelligenceProse(request)
    }
}
