package dev.chungjungsoo.gptmobile.data.network.gateway

/** Commits a cursor only after the envelope belongs to this job and stream. */
internal class GatewayReplayCursor(
    private val jobId: String,
    afterSequence: Int,
    private val expectedGeneration: String?,
    private val requireJobId: Boolean
) {
    private var lastSequence = afterSequence.coerceAtLeast(0)
    private var activeGeneration: String? = null

    fun accept(progress: GatewayProgress): Boolean {
        val generation = progress.generation
        val sequence = progress.sequence
        val changed = progress.generationChanged == true
        val gap = progress.replayGap == true
        val bound = activeGeneration ?: expectedGeneration
        if (progress.jobId != jobId && (progress.jobId != null || requireJobId || changed || gap)) {
            throw GatewayEventReplayException("Gateway replay belongs to a different job.")
        }
        if (generation != null && !identifier.matches(generation) || bound != null && generation == null) {
            throw GatewayEventReplayException("Missing or invalid Gateway replay generation.")
        }
        if (sequence != null && sequence < 0 || (changed || gap) && (sequence == null || generation == null)) {
            throw GatewayEventReplayException("Invalid Gateway replay cursor.")
        }
        if (changed) {
            // Older servers declare a change on the first frame without naming the old generation.
            // After a generation has been observed, only its explicitly bound replacement can reset it.
            val previous = progress.previousGeneration
            if (generation == bound || previous != null && (!identifier.matches(previous) || previous == generation || bound != null && previous != bound)) {
                throw GatewayEventReplayException("Gateway generation change conflicts with the saved generation.")
            }
            if ((activeGeneration != null || bound == null) && (previous == null || !gap || progress.event != GatewayProgressWire.SNAPSHOT || progress.recovery != GatewayProgressWire.RECOVERY)) {
                throw GatewayEventReplayException("Gateway did not bind the replacement snapshot to the active generation.")
            }
        } else if (bound != null && generation != bound || progress.previousGeneration != null) {
            throw GatewayEventReplayException("Gateway event generation changed without a bound snapshot.")
        }
        if (gap && !changed && progress.event != GatewayProgressWire.SNAPSHOT) {
            throw GatewayEventReplayException("Gateway declared a replay gap outside a snapshot.")
        }
        if (sequence != null && !changed && !gap) {
            if (sequence.toLong() > lastSequence.toLong() + 1) {
                throw GatewayEventReplayException("Gateway event replay skipped an unacknowledged sequence.")
            }
            val terminalAtCursor = sequence == lastSequence &&
                progress.event == GatewayProgressWire.TERMINAL &&
                progress.status?.lowercase() in GatewayProgressWire.terminalStatuses
            if (sequence <= lastSequence && !terminalAtCursor) {
                if (generation != null) activeGeneration = generation
                return false
            }
        }
        if (generation != null) activeGeneration = generation
        if (sequence != null) lastSequence = sequence
        return true
    }

    private companion object {
        val identifier = Regex("[A-Za-z0-9_-]{1,128}")
    }
}

class GatewayEventReplayException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)
