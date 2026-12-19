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
    val island: VoiceAzoresIsland = VoiceAzoresIsland.UNSPECIFIED,
    val accentStrength: Float = 1f
) {
    val languageTag: String get() = "pt-PT"
    val regionCode: String? get() = if (region == VoicePortugueseRegion.AZORES) "PT-20" else null

    fun normalized(): VoicePortugueseProfile = copy(
        island = if (region == VoicePortugueseRegion.AZORES) island else VoiceAzoresIsland.UNSPECIFIED,
        accentStrength = accentStrength.takeIf(Float::isFinite)?.coerceIn(0f, 1f) ?: 1f
    )

    companion object {
        const val LEGACY_AZORES_TAG = "pt-PT-azores"

        fun restore(region: Any?, island: Any?, legacyAzores: Boolean = false, accentStrength: Any? = null): VoicePortugueseProfile {
            val selectedRegion = VoicePortugueseRegion.entries.firstOrNull { it.name == region }
                ?: if (legacyAzores) VoicePortugueseRegion.AZORES else VoicePortugueseRegion.STANDARD
            val selectedIsland = VoiceAzoresIsland.entries.firstOrNull { it.name == island } ?: VoiceAzoresIsland.UNSPECIFIED
            return VoicePortugueseProfile(selectedRegion, selectedIsland, (accentStrength as? Number)?.toFloat() ?: 1f).normalized()
        }
    }
}

/** Text-only is an explicit output choice; it never authorizes a different Portuguese voice locale. */
@Serializable
internal enum class VoiceLanguageOutput {
    SPOKEN,
    TEXT_ONLY;

    companion object {
        @Suppress("UNUSED_PARAMETER")
        fun defaultForLanguage(tag: String): VoiceLanguageOutput = SPOKEN

        fun restore(saved: Any?, tag: String): VoiceLanguageOutput = entries.firstOrNull { it.name == saved } ?: defaultForLanguage(tag)
    }
}
