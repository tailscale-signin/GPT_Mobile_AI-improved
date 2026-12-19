package dev.chungjungsoo.gptmobile.data.context

import kotlinx.serialization.Serializable

/** Provenance distinguishes an intentional preference from an older boolean default. */
@Serializable
enum class ReasoningPreferenceOrigin { DEFAULT, USER, LEGACY_PROFILE, LEGACY_LLAMA }

@Serializable
data class ProfileReasoningPreference(
    val mode: ReasoningMode = ReasoningMode.AUTO,
    val origin: ReasoningPreferenceOrigin = ReasoningPreferenceOrigin.DEFAULT
) {
    val title: String
        get() = if (origin == ReasoningPreferenceOrigin.LEGACY_PROFILE && mode == ReasoningMode.OFF) {
            "Follow slider in new chats"
        } else {
            when (mode) {
                ReasoningMode.AUTO -> "Follow slider"
                ReasoningMode.ON -> "Always on"
                ReasoningMode.OFF -> "Always off"
            }
        }

    val explanation: String
        get() = when (mode) {
            ReasoningMode.AUTO -> "Instant–PRO selects the reasoning effort this model supports."
            ReasoningMode.ON -> "Keep reasoning enabled and let Instant–PRO select its supported effort."
            ReasoningMode.OFF -> if (origin == ReasoningPreferenceOrigin.LEGACY_PROFILE) {
                "The older saved setting remains off for earlier turns. New messages follow the slider. Choose Always off to disable reasoning explicitly."
            } else {
                "Reasoning stays off at every effort level. Evidence gathering and checking can still increase."
            }
        }
}

data class ResolvedProfileReasoning(val mode: ReasoningMode, val source: String)

object ProfileReasoningPolicy {
    /** Never reinterpret an existing false value as consent to enable reasoning. */
    fun capture(
        legacyEnabled: Boolean,
        explicit: ProfileReasoningPreference?,
        legacyLlamaMode: ReasoningMode? = null
    ): ProfileReasoningPreference = explicit ?: legacyLlamaMode?.let {
        ProfileReasoningPreference(it, ReasoningPreferenceOrigin.LEGACY_LLAMA)
    } ?: ProfileReasoningPreference(
        if (legacyEnabled) ReasoningMode.AUTO else ReasoningMode.OFF,
        ReasoningPreferenceOrigin.LEGACY_PROFILE
    )

    /** Resolve only fresh slider turns. Frozen retries, explicit settings and
     * legacy local template permissions retain the original selection. */
    fun forSlider(preference: ProfileReasoningPreference, effort: dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort?): ProfileReasoningPreference =
        if (effort != null && preference.origin == ReasoningPreferenceOrigin.LEGACY_PROFILE && preference.mode == ReasoningMode.OFF) {
            preference.copy(mode = ReasoningMode.AUTO)
        } else {
            preference
        }

    /** Admission previews and capability checks use the same permission as final dispatch. */
    fun forRequest(
        legacyEnabled: Boolean,
        explicit: ProfileReasoningPreference?,
        legacyLlamaMode: ReasoningMode? = null,
        conversationOverride: Boolean? = null
    ): ReasoningMode = resolve(
        capture(legacyEnabled, explicit, legacyLlamaMode),
        when (conversationOverride) {
            true -> ReasoningMode.ON
            false -> ReasoningMode.OFF
            null -> null
        },
        allowed = true
    ).mode

    fun resolve(preference: ProfileReasoningPreference, conversation: ReasoningMode?, allowed: Boolean): ResolvedProfileReasoning = when {
        !allowed -> ResolvedProfileReasoning(ReasoningMode.OFF, "REQUEST_RESTRICTION")
        conversation == ReasoningMode.OFF -> ResolvedProfileReasoning(ReasoningMode.OFF, "CONVERSATION_OFF")
        conversation == ReasoningMode.ON -> ResolvedProfileReasoning(ReasoningMode.ON, "CONVERSATION_ON")
        else -> ResolvedProfileReasoning(preference.mode, "PROFILE_${preference.origin.name}")
    }
}
