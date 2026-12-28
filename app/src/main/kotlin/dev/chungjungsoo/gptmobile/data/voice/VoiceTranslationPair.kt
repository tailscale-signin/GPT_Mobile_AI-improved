package dev.chungjungsoo.gptmobile.data.voice

import kotlinx.serialization.Serializable

/** Saved text languages are preferences; only a validated pair can resolve an accepted turn. */
@Serializable
internal data class VoiceTranslationPair(
    val baseLanguage: String = "en-US",
    val translationLanguage: String = "fr-FR",
    val baseVoiceId: String = "azelma",
    val translationVoiceId: String = "estelle",
    val sourceLanguage: String? = null,
    val baseOutput: VoiceLanguageOutput = VoiceLanguageOutput.defaultForLanguage(baseLanguage),
    val translationOutput: VoiceLanguageOutput = VoiceLanguageOutput.defaultForLanguage(translationLanguage),
    val portugueseProfile: VoicePortugueseProfile = VoicePortugueseProfile(),
    val baseRate: Float? = null,
    val translationRate: Float? = null,
    val setupComplete: Boolean = false,
    val handsFree: Boolean = false,
    val readAloud: Boolean? = null
) {
    fun rateFor(language: String?, fallback: Float): Float = when (language) {
        baseLanguage -> validRate(baseRate)
        translationLanguage -> validRate(translationRate)
        else -> null
    } ?: fallback

    private fun validRate(rate: Float?): Float? = rate?.takeIf { it.isFinite() && it in 0.5f..2f }

    fun swapped(): VoiceTranslationPair = copy(
        baseLanguage = translationLanguage,
        translationLanguage = baseLanguage,
        baseVoiceId = translationVoiceId,
        translationVoiceId = baseVoiceId,
        baseOutput = translationOutput,
        translationOutput = baseOutput,
        baseRate = translationRate,
        translationRate = baseRate,
        sourceLanguage = when (sourceLanguage) {
            baseLanguage -> translationLanguage
            translationLanguage -> baseLanguage
            else -> null
        }
    )

    fun withLanguage(first: Boolean, tag: String): VoiceTranslationPair {
        val language = canonicalLanguage(tag) ?: return this
        if (language == (if (first) baseLanguage else translationLanguage)) return this
        if (language == (if (first) translationLanguage else baseLanguage)) return swapped()
        val output = VoiceLanguageOutput.defaultForLanguage(language)
        val result = if (first) {
            copy(baseLanguage = language, baseOutput = output, baseVoiceId = "", baseRate = null)
        } else {
            copy(translationLanguage = language, translationOutput = output, translationVoiceId = "", translationRate = null)
        }
        return result.copy(sourceLanguage = null).normalized()
    }

    /** A language detector identifies Portuguese, not whether the speaker uses a Portuguese regional variety. */
    val requiresExplicitSource: Boolean
        get() = VoiceLanguageIdentity.locale(baseLanguage)?.language == VoiceLanguageIdentity.locale(translationLanguage)?.language

    fun validated(): VoiceTranslationPair? {
        val base = canonicalLanguage(baseLanguage) ?: return null
        val translation = canonicalLanguage(translationLanguage)?.takeUnless { it == base } ?: return null
        val baseVoice = validatedVoice(base, baseVoiceId, baseOutput) ?: return null
        val translationVoice = validatedVoice(translation, translationVoiceId, translationOutput) ?: return null
        val source = sourceLanguage?.let { languageSide(it, base, translation) ?: return null }
        return copy(baseLanguage = base, translationLanguage = translation, baseVoiceId = baseVoice, translationVoiceId = translationVoice, sourceLanguage = source, portugueseProfile = normalizedPortugueseProfile(), baseRate = validRate(baseRate), translationRate = validRate(translationRate))
    }

    /** Restore each output independently. An unavailable Portuguese voice becomes text-only, never Brazilian speech. */
    fun normalized(): VoiceTranslationPair {
        val savedBase = canonicalLanguage(baseLanguage)
        val savedTranslation = canonicalLanguage(translationLanguage)
        val base = savedBase ?: if (savedTranslation == "en-US") "fr-FR" else "en-US"
        val translation = savedTranslation?.takeUnless { it == base } ?: if (base == "fr-FR") "en-US" else "fr-FR"
        val firstOutput = normalizedOutput(base, baseOutput)
        val secondOutput = normalizedOutput(translation, translationOutput)
        val baseVoice = normalizedVoice(base, baseVoiceId, firstOutput)
        val translationVoice = normalizedVoice(translation, translationVoiceId, secondOutput)
        val source = sourceLanguage?.let { languageSide(it, savedBase, savedTranslation) }
            ?.takeIf { it == base || it == translation }
        return copy(baseLanguage = base, translationLanguage = translation, baseVoiceId = baseVoice, translationVoiceId = translationVoice, sourceLanguage = source, baseOutput = firstOutput, translationOutput = secondOutput, portugueseProfile = normalizedPortugueseProfile(), baseRate = validRate(baseRate), translationRate = validRate(translationRate))
    }

    /** An explicit source is the user's choice. Auto accepts only a distinguishable language from this pair. */
    fun resolve(detectedLanguage: String?): VoiceTranslationTarget? {
        val pair = validated() ?: return null
        val source = pair.sourceLanguage ?: run {
            if (pair.requiresExplicitSource) return null
            languageSide(detectedLanguage, pair.baseLanguage, pair.translationLanguage) ?: return null
        }
        return pair.targetFor(if (source == pair.baseLanguage) pair.translationLanguage else pair.baseLanguage)
    }

    /** Freeze destination, exact output choice and regional metadata for one accepted turn or replay. */
    fun targetFor(language: String): VoiceTranslationTarget? {
        val pair = validated() ?: return null
        return when (canonicalLanguage(language)) {
            pair.baseLanguage -> VoiceTranslationTarget(pair.translationLanguage, pair.baseLanguage, pair.baseVoiceId, pair.baseOutput, pair.portugueseProfile)
            pair.translationLanguage -> VoiceTranslationTarget(pair.baseLanguage, pair.translationLanguage, pair.translationVoiceId, pair.translationOutput, pair.portugueseProfile)
            else -> null
        }
    }

    private fun normalizedPortugueseProfile(): VoicePortugueseProfile =
        if (VoiceLanguageIdentity.isLegacyAzores(baseLanguage) || VoiceLanguageIdentity.isLegacyAzores(translationLanguage)) {
            portugueseProfile.copy(region = VoicePortugueseRegion.AZORES).normalized()
        } else {
            portugueseProfile.normalized()
        }

    companion object {
        private val profiles get() = VoiceReplyLanguages.translationProfiles

        fun canonicalLanguage(tag: String?): String? = VoiceLanguageIdentity.translation(tag)

        private fun languageSide(tag: String?, base: String?, translation: String?): String? {
            val locale = VoiceLanguageIdentity.locale(tag) ?: return null
            if (locale.language == "pt" && locale.country.isEmpty()) {
                return listOfNotNull(base, translation).filter { VoiceLanguageIdentity.locale(it)?.language == "pt" }.distinct().singleOrNull()
            }
            return canonicalLanguage(tag)?.takeIf { it == base || it == translation }
        }

        private fun profile(tag: String): SpeechLanguage? = profiles.firstOrNull { it.tag == tag }

        internal fun validatedVoice(tag: String, voice: String, output: VoiceLanguageOutput): String? = when (output) {
            VoiceLanguageOutput.TEXT_ONLY -> voice.trim().takeIf(String::isEmpty)
            VoiceLanguageOutput.SPOKEN -> voice.trim().takeIf { it in profile(tag)?.voices.orEmpty() }
        }

        private fun normalizedOutput(tag: String, output: VoiceLanguageOutput): VoiceLanguageOutput =
            if (profile(tag)?.voices.isNullOrEmpty()) VoiceLanguageOutput.TEXT_ONLY else output

        private fun normalizedVoice(tag: String, voice: String, output: VoiceLanguageOutput): String =
            if (output == VoiceLanguageOutput.TEXT_ONLY) {
                ""
            } else {
                voice.trim().takeIf { it in profile(tag)?.voices.orEmpty() }
                    ?: if (tag == "en-US") "azelma" else profile(tag)?.voices?.firstOrNull().orEmpty()
            }
    }
}

/** One draft's resolved direction, output and regional preference survive later settings changes. */
@Serializable
internal data class VoiceTranslationTarget(
    val sourceLanguage: String,
    val targetLanguage: String,
    val voiceId: String,
    val output: VoiceLanguageOutput = VoiceLanguageOutput.defaultForLanguage(targetLanguage),
    val portugueseProfile: VoicePortugueseProfile = VoicePortugueseProfile()
) {
    val canSpeak: Boolean get() = output == VoiceLanguageOutput.SPOKEN
    val responsePolicy: VoiceResponsePolicy get() = VoiceResponsePolicy.forLanguage(targetLanguage, translate = true, portugueseProfile = portugueseProfile)

    fun validated(): VoiceTranslationTarget? {
        val source = VoiceTranslationPair.canonicalLanguage(sourceLanguage)?.takeIf { it == sourceLanguage } ?: return null
        val target = VoiceTranslationPair.canonicalLanguage(targetLanguage)?.takeIf { it == targetLanguage && it != source } ?: return null
        val voice = VoiceTranslationPair.validatedVoice(target, voiceId, output) ?: return null
        return copy(voiceId = voice, portugueseProfile = portugueseProfile.normalized())
    }
}
