package dev.chungjungsoo.gptmobile.data.voice

import java.util.IllformedLocaleException
import java.util.Locale

/** Requested text languages are independent of whichever acoustic voices are installed. */
internal object VoiceLanguageIdentity {
    val replyTags = listOf("en-US", "en-GB", "es-ES", "fr-FR", "it-IT", "pt-BR", "pt-PT", "hi", "zh", "ja", "de-DE", "nl-NL")
    val translationTags = listOf("en-US", "fr-FR", "de-DE", "es-ES", "it-IT", "pt-BR", "pt-PT", "nl-NL")

    fun isLegacyAzores(tag: String?): Boolean = tag?.trim()?.equals(VoicePortugueseProfile.LEGACY_AZORES_TAG, ignoreCase = true) == true

    fun locale(tag: String?): Locale? {
        val value = tag?.trim()?.takeIf { it.isNotEmpty() && it.length <= 63 } ?: return null
        return try {
            Locale.Builder().setLanguageTag(if (isLegacyAzores(value)) "pt-PT" else value).build()
                .takeUnless { it.language.isBlank() || it.language == "und" }
        } catch (_: IllformedLocaleException) {
            null
        }
    }

    fun reply(tag: String?): String? {
        val locale = locale(tag) ?: return null
        return when (locale.language) {
            "en" -> if (locale.country == "GB") "en-GB" else "en-US"
            "es" -> "es-ES"
            "fr" -> "fr-FR"
            "it" -> "it-IT"
            // A bare pt preserves the app's existing choice. An explicit Portugal locale never becomes Brazil.
            "pt" -> when (locale.country) {
                "PT" -> "pt-PT"
                "BR", "" -> "pt-BR"
                else -> null
            }
            "hi", "zh", "ja" -> locale.language
            "de" -> "de-DE"
            "nl" -> "nl-NL"
            else -> null
        }
    }

    fun translation(tag: String?): String? = reply(tag)?.let { canonical ->
        if (canonical == "en-GB") "en-US" else canonical.takeIf { it in translationTags }
    }

    /** The deprecated app dictionary tag is not sent to a recognizer as a separate language. */
    fun recognition(tag: String): String = if (isLegacyAzores(tag)) "pt-PT" else tag
}

/** Catalog availability and installation readiness are checked independently. */
internal object VoiceReplyLanguages {
    private val portugal get() = PortugueseSpeechCatalog.profile.copy(voices = PocketPortugal.profile.voices + PortugueseSpeechCatalog.VOICES)

    val translationProfiles: List<SpeechLanguage>
        get() = MediaPipeSpeechVoices.profiles(MediaPipeSpeechEngine.POCKET_MULTILINGUAL).map { if (it.tag == "pt-PT") portugal else it }

    fun canonicalLanguage(tag: String?): String? = VoiceLanguageIdentity.reply(tag)

    fun forVoice(voiceId: String): SpeechLanguage? =
        portugal.takeIf { voiceId in it.voices } ?: MediaPipeSpeechVoices.forVoice(voiceId)

    fun voiceLabel(voiceId: String): String = if (voiceId == PocketPortugal.VOICE) {
        "Tugão · Pocket"
    } else {
        PortugueseSpeechCatalog.choices.firstOrNull { it.first == voiceId }?.second
            ?: voiceId.replaceFirstChar(Char::uppercaseChar)
    }

    fun profile(tag: String?): SpeechLanguage? {
        val canonical = canonicalLanguage(tag) ?: return null
        if (canonical == "pt-PT") return portugal
        val profile = translationProfiles.firstOrNull { it.tag == canonical }
            ?: SpeechLanguages.forLocale(canonical) ?: return null
        return profile.copy(tag = canonical)
    }
}
