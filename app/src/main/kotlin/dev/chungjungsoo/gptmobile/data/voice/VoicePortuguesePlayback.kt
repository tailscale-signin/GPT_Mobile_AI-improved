package dev.chungjungsoo.gptmobile.data.voice

import kotlinx.serialization.Serializable

/**
 * Exact accepted speech settings, stored in existing request/timeline JSON rather than live preferences.
 * VoiceResponsePolicy is a legacy text-policy enum: it owns the region, while this receipt owns the
 * speaker, island and pronunciation coverage that the enum has never represented.
 */
@Serializable
data class VoicePortuguesePlayback(
    val voiceId: String,
    val output: String,
    val region: String,
    val island: String,
    val accentStrength: Float,
    val sourceLanguage: String? = null
) {
    internal val profile: VoicePortugueseProfile
        get() = VoicePortugueseProfile.restore(region, island, accentStrength = accentStrength)
    internal val canSpeak: Boolean get() = output == VoiceLanguageOutput.SPOKEN.name

    /** Missing or inconsistent historical metadata stays unknown; never borrow today's accent or voice. */
    internal fun validated(policy: VoiceResponsePolicy?): VoicePortuguesePlayback? {
        if (policy?.targetLanguageTag != "pt-PT") return null
        val selectedRegion = VoicePortugueseRegion.entries.firstOrNull { it.name == region } ?: return null
        val selectedIsland = VoiceAzoresIsland.entries.firstOrNull { it.name == island } ?: return null
        val selectedOutput = VoiceLanguageOutput.entries.firstOrNull { it.name == output } ?: return null
        if (selectedRegion != policy.portugueseProfile?.region || !accentStrength.isFinite() || accentStrength !in 0f..1f) return null
        if (selectedRegion == VoicePortugueseRegion.STANDARD && selectedIsland != VoiceAzoresIsland.UNSPECIFIED) return null
        if (VoiceTranslationPair.validatedVoice("pt-PT", voiceId, selectedOutput) != voiceId) return null
        if (policy.translationOnly) {
            if (sourceLanguage == null || sourceLanguage == "pt-PT" || VoiceTranslationPair.canonicalLanguage(sourceLanguage) != sourceLanguage) return null
        } else if (sourceLanguage != null) {
            return null
        }
        return this
    }

    internal fun translationTarget(policy: VoiceResponsePolicy?): VoiceTranslationTarget? {
        val accepted = validated(policy)?.takeIf { policy?.translationOnly == true } ?: return null
        return VoiceTranslationTarget(
            accepted.sourceLanguage ?: return null,
            "pt-PT",
            accepted.voiceId,
            VoiceLanguageOutput.valueOf(accepted.output),
            accepted.profile
        ).validated()
    }

    companion object {
        internal fun capture(
            policy: VoiceResponsePolicy?,
            voiceId: String,
            output: VoiceLanguageOutput,
            profile: VoicePortugueseProfile,
            sourceLanguage: String? = null
        ): VoicePortuguesePlayback? {
            val normalized = profile.normalized()
            return VoicePortuguesePlayback(
                if (output == VoiceLanguageOutput.TEXT_ONLY) "" else voiceId,
                output.name,
                normalized.region.name,
                normalized.island.name,
                normalized.accentStrength,
                sourceLanguage
            ).validated(policy)
        }
    }
}
