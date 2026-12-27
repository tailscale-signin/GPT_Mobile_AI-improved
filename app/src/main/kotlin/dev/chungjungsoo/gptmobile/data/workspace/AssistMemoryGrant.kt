package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort

/** A prepared request must not survive a disconnect/reconnect or a change of destination. */
internal class AssistMemoryGrant(
    val preferences: AssistPreferences,
    private val sharingRevision: Long,
    private val privacyRevision: Long
) {
    fun matches(live: AssistMemoryGrant?): Boolean = live != null &&
        sharingRevision == live.sharingRevision &&
        privacyRevision == live.privacyRevision &&
        sameSharing(preferences, live.preferences)

    companion object {
        fun sameSharing(before: AssistPreferences, after: AssistPreferences): Boolean =
            before.profile == after.profile &&
                before.profileModel == after.profileModel &&
                before.profileRevision == after.profileRevision &&
                before.gatewayMemory == after.gatewayMemory &&
                before.cloudMemory == after.cloudMemory

        fun effort(assistant: IntelligenceEffort?, requested: IntelligenceEffort?, ultraEnabled: Boolean): IntelligenceEffort =
            (assistant ?: requested ?: IntelligenceEffort.BALANCED).availableWhen(ultraEnabled)
    }
}
