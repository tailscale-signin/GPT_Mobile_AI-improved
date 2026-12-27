package dev.chungjungsoo.gptmobile.presentation.ui.chat

/** Only a current response belonging to the accepted turn can be considered. */
internal data class ResearchWriter(val index: Int, val runId: String, val profileUid: String)

internal sealed interface ResearchDeliveryRetry {
    data class Direct(val writer: ResearchWriter) : ResearchDeliveryRetry
    data object RetrySynthesis : ResearchDeliveryRetry
    data object Combine : ResearchDeliveryRetry
    data object Unavailable : ResearchDeliveryRetry
}

/** A failed direct writer must never enter Combined collection, or select a new provider. */
internal fun researchDeliveryRetry(
    synthesisPresent: Boolean,
    hasSynthesisOwner: Boolean,
    acceptedCombined: Boolean,
    combinedRoom: Boolean,
    failedRunId: String?,
    failedProfileUid: String?,
    writers: List<ResearchWriter>
): ResearchDeliveryRetry {
    if (synthesisPresent) {
        return if (hasSynthesisOwner) ResearchDeliveryRetry.RetrySynthesis else ResearchDeliveryRetry.Unavailable
    }
    if (acceptedCombined) return ResearchDeliveryRetry.Combine
    if (combinedRoom || failedRunId == null && failedProfileUid == null) return ResearchDeliveryRetry.Unavailable
    val writer = writers.singleOrNull {
        (failedRunId == null || it.runId == failedRunId) && (failedProfileUid == null || it.profileUid == failedProfileUid)
    } ?: return ResearchDeliveryRetry.Unavailable
    return ResearchDeliveryRetry.Direct(writer)
}
