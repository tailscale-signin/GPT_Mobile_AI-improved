package dev.chungjungsoo.gptmobile.presentation.ui.voice

import dev.chungjungsoo.gptmobile.data.voice.SpeechLanguage
import dev.chungjungsoo.gptmobile.data.voice.VoiceAzoresIsland
import dev.chungjungsoo.gptmobile.data.voice.VoiceLanguageOutput
import dev.chungjungsoo.gptmobile.data.voice.VoicePortugueseProfile
import dev.chungjungsoo.gptmobile.data.voice.VoicePortugueseRegion
import dev.chungjungsoo.gptmobile.data.voice.VoiceReplyLanguages
import java.util.Locale

/** A speaker selection owns the ordinary reply language. Translation directions own their own voices. */
internal fun selectSpeakingVoice(voiceId: String, translationMode: Boolean, selectVoice: (String) -> Unit, selectLanguage: (String) -> Unit) {
    selectVoice(voiceId)
    if (!translationMode) VoiceReplyLanguages.forVoice(voiceId)?.let { selectLanguage(it.tag) }
}

/** Requested text language never grants permission to substitute a different Portuguese voice. */
internal fun voiceReplyCanSpeak(language: String, output: VoiceLanguageOutput, actualVoice: SpeechLanguage): Boolean {
    if (output != VoiceLanguageOutput.SPOKEN || actualVoice.voices.isEmpty()) return false
    val requested = VoiceReplyLanguages.canonicalLanguage(language) ?: return false
    val actual = VoiceReplyLanguages.canonicalLanguage(actualVoice.tag) ?: return false
    if (requested == actual) return true
    val family = Locale.forLanguageTag(requested).language
    return family != "pt" && family == Locale.forLanguageTag(actual).language
}

internal fun voiceReplyLanguageLabel(language: String, portuguese: VoicePortugueseProfile): String {
    if (VoiceReplyLanguages.canonicalLanguage(language) != "pt-PT" || portuguese.region != VoicePortugueseRegion.AZORES) {
        return Locale.forLanguageTag(language).displayName
    }
    return if (portuguese.island == VoiceAzoresIsland.UNSPECIFIED) {
        "Portuguese · Azores"
    } else {
        "Portuguese · Azores · ${portuguese.island.label}"
    }
}

internal fun voiceReplyAvailabilityNotice(language: String, output: VoiceLanguageOutput, actualVoice: SpeechLanguage): String? =
    if (voiceReplyCanSpeak(language, output, actualVoice)) {
        null
    } else if (output == VoiceLanguageOutput.TEXT_ONLY) {
        "Text-only replies are selected. Choose spoken replies to enable speech."
    } else if (VoiceReplyLanguages.canonicalLanguage(language) == "pt-PT") {
        "Text-only replies. No compatible Portuguese (Portugal) speaking voice is installed."
    } else {
        "Text-only replies. Select a voice that supports the reply language to enable speech."
    }
