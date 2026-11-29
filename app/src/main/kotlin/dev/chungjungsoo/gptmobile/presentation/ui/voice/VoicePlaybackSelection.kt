package dev.chungjungsoo.gptmobile.presentation.ui.voice

import dev.chungjungsoo.gptmobile.data.voice.MediaPipeKokoroBucket
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechVoices
import dev.chungjungsoo.gptmobile.data.voice.SpeechLanguage
import dev.chungjungsoo.gptmobile.data.voice.UnavailableVoicePhraseEngineFactory
import dev.chungjungsoo.gptmobile.data.voice.VoiceLanguageOutput
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoicePhraseEngineFactory
import dev.chungjungsoo.gptmobile.data.voice.VoiceReplyLanguages
import dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationPair
import dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationTarget

private val textOnlyVoiceFactory = UnavailableVoicePhraseEngineFactory("The selected reply language has no compatible local voice.")

internal data class VoiceTranslationPlayback(val target: VoiceTranslationTarget, val factory: VoicePhraseEngineFactory?)

/** These are the settings captured when the multilingual factory is created. */
internal data class VoiceTranslationFactorySettings(val rate: Float, val bucket: MediaPipeKokoroBucket, val incrementalInput: Boolean)

/** Call only after an explicit settings action has stopped playback, never during preference hydration. */
internal fun translationPlaybackAfterSettingsChange(
    retained: VoiceTranslationPlayback?,
    previous: VoiceTranslationFactorySettings,
    next: VoiceTranslationFactorySettings
): VoiceTranslationPlayback? = retained.takeIf { previous == next }

internal data class VoiceTranslationFactoryPreparation(
    val generation: Int,
    val configuration: VoiceTranslationFactorySettings,
    val pair: VoiceTranslationPair
)

/** A preparation may publish only to the cache generation and settings that requested it. */
internal data class VoiceTranslationFactoryCache(
    val generation: Int = 0,
    val factories: Map<String, VoicePhraseEngineFactory> = emptyMap()
) {
    operator fun get(key: String): VoicePhraseEngineFactory? = factories[key]

    fun cleared(): VoiceTranslationFactoryCache = copy(factories = emptyMap())

    fun afterSettingsChange(previous: VoiceTranslationFactorySettings, next: VoiceTranslationFactorySettings): VoiceTranslationFactoryCache =
        if (previous == next) this else VoiceTranslationFactoryCache(generation + 1)

    fun preparation(configuration: VoiceTranslationFactorySettings, pair: VoiceTranslationPair): VoiceTranslationFactoryPreparation =
        VoiceTranslationFactoryPreparation(generation, configuration, pair)

    fun publish(
        request: VoiceTranslationFactoryPreparation,
        configuration: VoiceTranslationFactorySettings,
        pair: VoiceTranslationPair?,
        prepared: Map<String, VoicePhraseEngineFactory>
    ): VoiceTranslationFactoryCache =
        if (request.generation == generation && request.configuration == configuration && request.pair == pair) copy(factories = prepared) else this
}

internal data class VoicePlaybackSelection(
    val factory: VoicePhraseEngineFactory,
    val profile: SpeechLanguage,
    val requireLocalOutput: Boolean,
    val canSpeak: Boolean = true
)

/**
 * Warm one shared multilingual model while the first utterance is captured. This
 * does not accept a direction or change the reply policy: the draft still resolves
 * its own language and voice. An existing output always keeps its own factory.
 */
internal fun selectTranslationPreparationFactory(
    translationEnabled: Boolean,
    pair: VoiceTranslationPair,
    cache: VoiceTranslationFactoryCache,
    retainedTranslation: VoiceTranslationPlayback?,
    phase: VoicePhase,
    playbackOwned: Boolean
): VoicePhraseEngineFactory? {
    if (!translationEnabled || retainedTranslation != null || playbackOwned) return null
    if (phase !in setOf(VoicePhase.PAUSED, VoicePhase.STARTING, VoicePhase.LISTENING, VoicePhase.FINALIZING, VoicePhase.REVIEWING)) return null
    val selected = pair.validated() ?: return null
    val preparation = selected.resolve(selected.sourceLanguage ?: selected.baseLanguage) ?: return null
    if (!preparation.canSpeak) return null
    return cache["${preparation.targetLanguage}:${preparation.voiceId}"]
}

/** An accepted output survives presentation restoration until its owner is explicitly cleared. */
internal fun selectVoicePlayback(
    ordinaryFactory: VoicePhraseEngineFactory,
    ordinaryProfile: SpeechLanguage,
    retainedTranslation: VoiceTranslationPlayback?,
    requestedLanguage: String = ordinaryProfile.tag,
    requestedOutput: VoiceLanguageOutput = VoiceLanguageOutput.defaultForLanguage(requestedLanguage)
): VoicePlaybackSelection {
    val target = retainedTranslation?.target
    val profile = if (target == null) {
        if (voiceReplyCanSpeak(requestedLanguage, requestedOutput, ordinaryProfile)) ordinaryProfile else VoiceReplyLanguages.profile(requestedLanguage) ?: ordinaryProfile
    } else {
        MediaPipeSpeechVoices.forVoice(target.voiceId) ?: VoiceReplyLanguages.profile(target.targetLanguage) ?: ordinaryProfile
    }
    val canSpeak = if (target == null) {
        voiceReplyCanSpeak(requestedLanguage, requestedOutput, ordinaryProfile)
    } else {
        target.canSpeak && retainedTranslation.factory != null && voiceReplyCanSpeak(target.targetLanguage, target.output, profile)
    }
    return VoicePlaybackSelection(
        factory = if (!canSpeak) {
            textOnlyVoiceFactory
        } else {
            retainedTranslation?.factory ?: ordinaryFactory
        },
        profile = profile,
        requireLocalOutput = retainedTranslation != null || !canSpeak,
        canSpeak = canSpeak
    )
}
