package dev.chungjungsoo.gptmobile.presentation.ui.voice

import dev.chungjungsoo.gptmobile.data.voice.KokoroVoice
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStatus
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeKokoroBucket
import dev.chungjungsoo.gptmobile.data.voice.PocketPortugal
import dev.chungjungsoo.gptmobile.data.voice.SpeechLanguage
import dev.chungjungsoo.gptmobile.data.voice.UnavailableVoicePhraseEngineFactory
import dev.chungjungsoo.gptmobile.data.voice.VoiceLanguageOutput
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoicePhraseEngineFactory
import dev.chungjungsoo.gptmobile.data.voice.VoicePortuguesePlayback
import dev.chungjungsoo.gptmobile.data.voice.VoicePortugueseProfile
import dev.chungjungsoo.gptmobile.data.voice.VoiceReplyLanguages
import dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechBackend
import dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationPair
import dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationTarget
import kotlinx.coroutines.CancellationException

private val textOnlyVoiceFactory = UnavailableVoicePhraseEngineFactory("The selected reply language has no compatible local voice.")

internal data class VoiceTranslationPlayback(val target: VoiceTranslationTarget, val factory: VoicePhraseEngineFactory?)

/** Null metadata keeps a known Portuguese legacy reply readable without inventing a saved voice. */
internal data class VoicePortuguesePlaybackOutput(val accepted: VoicePortuguesePlayback?, val factory: VoicePhraseEngineFactory?)

/** These are the settings captured when the multilingual factory is created. */
internal data class VoiceTranslationFactorySettings(
    val rate: Float,
    val bucket: MediaPipeKokoroBucket,
    val incrementalInput: Boolean,
    val portugueseProfile: VoicePortugueseProfile = VoicePortugueseProfile()
)

internal fun voiceTranslationFactoryKey(target: VoiceTranslationTarget): String {
    val base = "${target.targetLanguage}:${target.voiceId}"
    if (target.targetLanguage != "pt-PT") return base
    val profile = target.portugueseProfile.normalized()
    return "$base:${profile.region.name}:${profile.island.name}:${profile.accentStrength.toBits()}"
}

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
    return cache[voiceTranslationFactoryKey(preparation)]
}

/** The shared PCM player needs a legacy token; the dedicated Portuguese factory owns the actual speaker. */
internal fun portuguesePlaybackToken(voice: KokoroVoice?, factory: VoicePhraseEngineFactory): KokoroVoice? =
    voice ?: KokoroVoice.HEART.takeIf { factory.selectedBackend in setOf(VoiceSpeechBackend.PORTUGUESE_CPU, VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU) }

/** Preparing an engine is not an intentional mute. Observe fresh replies while
 * the backend rebuilds, but do not consume their playback ownership until it is ready.
 */
internal data class VoicePlaybackAdmission(
    val foreground: Boolean,
    val backendLoaded: Boolean,
    val autoplayAllowed: Boolean
) {
    val observeAutoplay: Boolean get() = foreground && autoplayAllowed
    val canDeliver: Boolean get() = foreground && backendLoaded
}

/** Text translation must not depend on a successful local audio preparation.
 * Preserve the accepted language and voice for an explicit later replay.
 */
internal suspend fun prepareTranslationVoiceOrText(
    target: VoiceTranslationTarget,
    spokenReplies: Boolean,
    cached: VoicePhraseEngineFactory?,
    prepare: suspend () -> VoicePhraseEngineFactory
): VoicePhraseEngineFactory? {
    if (!spokenReplies || !target.canSpeak) return null
    return try {
        cached?.takeIf { it.isReady() } ?: prepare().takeIf { it.isReady() }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}

internal fun translationVoiceRecoveryNotice(target: VoiceTranslationTarget, spokenReplies: Boolean, factory: VoicePhraseEngineFactory?): String? {
    if (!spokenReplies || !target.canSpeak || factory != null) return null
    val pack = if (target.targetLanguage == "pt-PT" && target.voiceId != PocketPortugal.VOICE) "Portuguese voices" else "Pocket Multilingual voices"
    return "Translation is available as text. Install or repair $pack in Language settings, then replay the translation."
}

/** Only an exactly captured spoken voice may be replayed after installation. */
internal fun portugueseReplayAvailable(accepted: VoicePortuguesePlayback?, status: LocalVoiceModelStatus?): Boolean =
    accepted?.canSpeak == true && status == LocalVoiceModelStatus.READY

/** Portuguese has a small separately verified pack. A delayed UI status must not veto the
 * owning reply's actual store check; the factory verifies files off the main thread.
 */
internal fun shouldPrepareSpokenTranslation(target: VoiceTranslationTarget, cachedModelReady: Boolean): Boolean =
    target.canSpeak && (target.targetLanguage == "pt-PT" || cachedModelReady)

internal fun portuguesePackNotice(language: String, output: VoiceLanguageOutput, status: LocalVoiceModelStatus?): String? {
    if (VoiceReplyLanguages.canonicalLanguage(language) != "pt-PT" || output != VoiceLanguageOutput.SPOKEN) return null
    return when (status) {
        LocalVoiceModelStatus.READY -> null
        LocalVoiceModelStatus.CHECKING -> "Checking the Portuguese voice pack. Replies may remain text until verification finishes."
        LocalVoiceModelStatus.DOWNLOADING -> "Portuguese voices are downloading. Install the complete pack before playing speech."
        LocalVoiceModelStatus.FAILED -> "Portuguese speech is unavailable. Open Language settings and retry Portuguese voices."
        else -> "Download Portuguese voices in Language settings to hear European or Azorean Portuguese replies."
    }
}

/** An accepted output survives presentation restoration until its owner is explicitly cleared. */
internal fun selectVoicePlayback(
    ordinaryFactory: VoicePhraseEngineFactory,
    ordinaryProfile: SpeechLanguage,
    retainedTranslation: VoiceTranslationPlayback?,
    requestedLanguage: String = ordinaryProfile.tag,
    requestedOutput: VoiceLanguageOutput = VoiceLanguageOutput.defaultForLanguage(requestedLanguage),
    retainedPortuguese: VoicePortuguesePlaybackOutput? = null
): VoicePlaybackSelection {
    if (retainedTranslation == null && retainedPortuguese != null) {
        val accepted = retainedPortuguese.accepted
        val profile = VoiceReplyLanguages.profile("pt-PT") ?: ordinaryProfile
        val valid = accepted?.validated(VoiceResponsePolicy.forLanguage("pt-PT", portugueseProfile = accepted.profile))
        val canSpeak = valid?.canSpeak == true && retainedPortuguese.factory != null && valid.voiceId in profile.voices
        return VoicePlaybackSelection(retainedPortuguese.factory?.takeIf { canSpeak } ?: textOnlyVoiceFactory, profile, requireLocalOutput = true, canSpeak = canSpeak)
    }
    val target = retainedTranslation?.target
    val ordinaryPortuguese = target == null && VoiceReplyLanguages.canonicalLanguage(requestedLanguage) == "pt-PT"
    val profile = if (target == null) {
        if (voiceReplyCanSpeak(requestedLanguage, requestedOutput, ordinaryProfile)) ordinaryProfile else VoiceReplyLanguages.profile(requestedLanguage) ?: ordinaryProfile
    } else {
        VoiceReplyLanguages.forVoice(target.voiceId) ?: VoiceReplyLanguages.profile(target.targetLanguage) ?: ordinaryProfile
    }
    val canSpeak = if (target == null) {
        voiceReplyCanSpeak(requestedLanguage, requestedOutput, ordinaryProfile) &&
            (!ordinaryPortuguese || ordinaryFactory.selectedBackend in setOf(VoiceSpeechBackend.PORTUGUESE_CPU, VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU) && ordinaryFactory.isReady())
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
        requireLocalOutput = retainedTranslation != null || ordinaryPortuguese || !canSpeak,
        canSpeak = canSpeak
    )
}
