package dev.chungjungsoo.gptmobile.data.voice

import java.util.Locale

/** Spelling dictionaries, not claims that a synthesis model can change its trained accent. */
internal object VoicePronunciationLocales {
    /** An app dictionary scope, deliberately separate from a BCP-47 recognition or voice locale. */
    const val AZORES = "pt-PT@azores"

    private val regional = mapOf(
        "fr" to listOf("fr" to "French · shared", "fr-FR" to "French · France", "fr-CA" to "French · Canada"),
        "pt" to listOf("pt" to "Portuguese · shared", "pt-BR" to "Portuguese · Brazil", "pt-PT" to "Portuguese · Portugal", AZORES to "Portuguese · Azores")
    )

    fun canonical(tag: String): String = if (VoiceLanguageIdentity.isLegacyAzores(tag)) AZORES else tag

    fun languageTag(tag: String): String = if (canonical(tag) == AZORES) "pt-PT" else tag

    fun base(tag: String): String = Locale.forLanguageTag(languageTag(tag)).language

    fun choices(tag: String): List<Pair<String, String>> = regional[base(tag)] ?: listOf(base(tag) to Locale.forLanguageTag(tag).displayName)

    fun valid(tag: String): Boolean = tag == base(tag) && tag in setOf("en", "es", "it", "hi", "zh", "ja", "de", "nl") || regional.values.any { choices -> choices.any { it.first == canonical(tag) } }

    fun selected(language: String, selections: Map<String, String>): String {
        val base = base(language)
        return selections[base]?.let(::canonical)?.takeIf { candidate -> choices(language).any { it.first == candidate } } ?: base
    }
}
