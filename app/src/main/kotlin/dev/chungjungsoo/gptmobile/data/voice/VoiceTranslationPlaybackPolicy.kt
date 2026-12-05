package dev.chungjungsoo.gptmobile.data.voice

internal sealed interface VoiceTranslationPlaybackSelection {
    data object MissingPolicy : VoiceTranslationPlaybackSelection
    data object Ordinary : VoiceTranslationPlaybackSelection
    data object IncompatiblePair : VoiceTranslationPlaybackSelection
    data class Translated(val target: VoiceTranslationTarget) : VoiceTranslationPlaybackSelection
}

/**
 * An accepted reply owns its language independently of the mode used for future captures.
 * Null means the owning request metadata is unavailable; known ordinary replies use their
 * explicit ordinary policy. Supply a retained target only from the owning playback request.
 */
internal fun selectTranslationPlayback(
    policy: VoiceResponsePolicy?,
    pair: VoiceTranslationPair,
    retainedTarget: VoiceTranslationTarget? = null,
    portuguesePlayback: VoicePortuguesePlayback? = null
): VoiceTranslationPlaybackSelection {
    if (policy == null) return VoiceTranslationPlaybackSelection.MissingPolicy
    if (!policy.translationOnly) return VoiceTranslationPlaybackSelection.Ordinary
    val acceptedLanguage = VoiceTranslationPair.canonicalLanguage(policy.targetLanguageTag)
    val retained = retainedTarget?.validated()?.takeIf { target ->
        acceptedLanguage != null &&
            target.targetLanguage == acceptedLanguage &&
            acceptedLanguage != "pt-PT" &&
            (acceptedLanguage != "pt-PT" || target.portugueseProfile.region == policy.portugueseProfile?.region)
    }
    val target = portuguesePlayback?.translationTarget(policy) ?: retained ?: translationPlaybackTarget(policy, pair)
    return if (target == null) VoiceTranslationPlaybackSelection.IncompatiblePair else VoiceTranslationPlaybackSelection.Translated(target)
}

/** Replay follows the accepted translation destination, never the last detected speaker. */
internal fun translationPlaybackTarget(policy: VoiceResponsePolicy?, pair: VoiceTranslationPair): VoiceTranslationTarget? {
    if (policy?.translationOnly != true) return null
    val selected = pair.validated() ?: return null
    val language = VoiceTranslationPair.canonicalLanguage(policy.targetLanguageTag) ?: return null
    val target = selected.targetFor(language) ?: return null
    // A persisted policy may outlive in-memory target metadata. Restore its region, never the user's newer region.
    return if (language == "pt-PT") {
        // Legacy requests have no accepted voice/island/strength. Keep that absence explicit.
        target.copy(voiceId = "", output = VoiceLanguageOutput.TEXT_ONLY, portugueseProfile = (policy.portugueseProfile ?: VoicePortugueseProfile()).copy(accentStrength = 0f))
    } else {
        target
    }
}
