package dev.chungjungsoo.gptmobile.data.voice

import kotlinx.serialization.Serializable

/** Regional text preferences and evaluation metadata, never an acoustic accent qualification. */
@Serializable
internal enum class VoicePortugueseRegion { STANDARD, AZORES }

@Serializable
internal enum class VoiceAzoresIsland(val label: String) {
    UNSPECIFIED("Unspecified island"),
    SAO_MIGUEL("São Miguel"),
    TERCEIRA("Terceira"),
    SANTA_MARIA("Santa Maria"),
    GRACIOSA("Graciosa"),
    SAO_JORGE("São Jorge"),
    PICO("Pico"),
    FAIAL("Faial"),
    FLORES("Flores"),
    CORVO("Corvo")
}

@Serializable
internal data class VoicePortugueseProfile(
    val region: VoicePortugueseRegion = VoicePortugueseRegion.STANDARD,
    val island: VoiceAzoresIsland = VoiceAzoresIsland.UNSPECIFIED
) {
    val languageTag: String get() = "pt-PT"
    val regionCode: String? get() = if (region == VoicePortugueseRegion.AZORES) "PT-20" else null

    fun normalized(): VoicePortugueseProfile = if (region == VoicePortugueseRegion.AZORES) this else copy(island = VoiceAzoresIsland.UNSPECIFIED)

    companion object {
        const val LEGACY_AZORES_TAG = "pt-PT-azores"

        fun restore(region: Any?, island: Any?, legacyAzores: Boolean = false): VoicePortugueseProfile {
            val selectedRegion = VoicePortugueseRegion.entries.firstOrNull { it.name == region }
                ?: if (legacyAzores) VoicePortugueseRegion.AZORES else VoicePortugueseRegion.STANDARD
            val selectedIsland = VoiceAzoresIsland.entries.firstOrNull { it.name == island } ?: VoiceAzoresIsland.UNSPECIFIED
            return VoicePortugueseProfile(selectedRegion, selectedIsland).normalized()
        }
    }
}

/** Text-only is an explicit output choice; it never authorizes a different Portuguese voice locale. */
@Serializable
internal enum class VoiceLanguageOutput {
    SPOKEN,
    TEXT_ONLY;

    companion object {
        fun defaultForLanguage(tag: String): VoiceLanguageOutput =
            if (VoiceLanguageIdentity.reply(tag) == "pt-PT") TEXT_ONLY else SPOKEN

        fun restore(saved: Any?, tag: String): VoiceLanguageOutput = entries.firstOrNull { it.name == saved } ?: defaultForLanguage(tag)
    }
}
