package dev.chungjungsoo.gptmobile.presentation.ui.voice

/** Authorization applies to speech only. Permission to fetch a public story does not cover remote narration. */
internal enum class VoiceHighlightRoute {
    DEVICE,
    GATEWAY,
    OFFLINE_ANDROID,
    NONE;

    companion object {
        fun choose(gateway: Boolean, warming: Boolean, callerAllows: Boolean, currentGrant: Boolean, requireLocalOutput: Boolean): VoiceHighlightRoute = when {
            !gateway -> DEVICE
            warming -> NONE
            callerAllows && currentGrant && !requireLocalOutput -> GATEWAY
            requireLocalOutput -> NONE
            else -> OFFLINE_ANDROID
        }
    }
}
