package dev.chungjungsoo.gptmobile.data.agent

/**
 * Decide the next step for one already scoped, read-only evidence objective.
 * A proposed continuation is still subject to the executor's authority, time and cost checks.
 * Progress and usable evidence are independent. A directory walk can advance with zero files.
 */
internal object EvidenceAcquisitionPolicy {
    enum class Decision { CONTINUE, COMPLETE, PARTIAL, UNAVAILABLE }

    data class Progress(val previous: Int, val observed: Int, val attempts: Int, val maximumAttempts: Int)

    fun decide(
        hasEvidence: Boolean,
        coverageComplete: Boolean,
        progress: Progress? = null
    ): Decision = when {
        coverageComplete && hasEvidence -> Decision.COMPLETE
        !coverageComplete &&
            progress != null &&
            progress.previous >= 0 &&
            progress.observed > progress.previous &&
            progress.attempts in 1 until progress.maximumAttempts -> Decision.CONTINUE
        hasEvidence -> Decision.PARTIAL
        else -> Decision.UNAVAILABLE
    }
}
