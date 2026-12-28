package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.voice.KokoroModelVariant
import dev.chungjungsoo.gptmobile.data.voice.KokoroVoice
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeKokoroBucket
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechVoices
import dev.chungjungsoo.gptmobile.data.voice.SpeechLanguages
import dev.chungjungsoo.gptmobile.data.voice.VoiceCpuSchedulingPolicy
import dev.chungjungsoo.gptmobile.data.voice.VoiceLanguageIdentity
import dev.chungjungsoo.gptmobile.data.voice.VoiceLanguageOutput
import dev.chungjungsoo.gptmobile.data.voice.VoicePauseDuration
import dev.chungjungsoo.gptmobile.data.voice.VoicePerformanceMode
import dev.chungjungsoo.gptmobile.data.voice.VoicePortugueseProfile
import dev.chungjungsoo.gptmobile.data.voice.VoicePreferenceWriter
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionBackend
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionCompute
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionConfiguration
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionDefaults
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionModel
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechBackend
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechVolume
import dev.chungjungsoo.gptmobile.data.voice.VoiceSynthesisPreferences
import dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationPair
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One application-owned writer; navigation cannot cancel a queued settings change. */
@Singleton
internal class VoicePreferenceStore internal constructor(
    private val open: () -> SharedPreferences,
    private val scope: CoroutineScope,
    private val legacyReplyLanguage: () -> String? = { null },
    private val hasSavedBackend: () -> Boolean = { false },
    private val resolveRecognitionCompute: suspend (VoiceRecognitionModel) -> VoiceRecognitionCompute = { VoiceRecognitionCompute.CPU }
) {
    @Inject constructor(@ApplicationContext context: Context) : this(
        { context.getSharedPreferences("voice_presentation", Context.MODE_PRIVATE) },
        CoroutineScope(SupervisorJob() + Dispatchers.IO),
        { legacyStreamingReplyLanguage(context.getSharedPreferences("voice_speech_backend", Context.MODE_PRIVATE).all) },
        { context.getSharedPreferences("voice_speech_backend", Context.MODE_PRIVATE).all.isNotEmpty() },
        { VoiceRecognitionDefaults.compute(context, it) }
    )

    private val mutable = MutableStateFlow<VoicePreferences?>(null)
    val preferences = mutable.asStateFlow()
    private val error = MutableStateFlow<String?>(null)
    val saveError = error.asStateFlow()
    private val updates = Any()
    private val writes = Mutex()
    private val writer = VoicePreferenceWriter<VoicePreferences>(scope) { value -> persist(value) }

    private suspend fun persist(value: VoicePreferences): Boolean = writes.withLock {
        if (mutable.value != value) return@withLock false
        try {
            check(
                open().edit()
                    .putString("voice_intro_page", value.introduction.page.name)
                    .putBoolean("voice_intro_completed", value.introduction.completed)
                    .putString("voice_setup_selection", value.setupSelection.name)
                    .putString("voice_setup_operation", value.setupOperationId)
                    .putString("voice_setup_plan", value.setupInstallPlan)
                    .putBoolean("voice_setup_forced_alignment", value.setupForcedAlignment)
                    .putString("synthesis_language", value.synthesis.profile.tag)
                    .putString("reply_language", value.replyLanguage)
                    .putBoolean("reply_language_explicit", value.replyLanguageExplicit)
                    .putString("reply_output", value.replyOutput.name)
                    .putString("portuguese_region", value.portugueseProfile.region.name)
                    .putString("portuguese_island", value.portugueseProfile.island.name)
                    .putFloat("portuguese_accent_strength", value.portugueseProfile.accentStrength)
                    .putBoolean("translation_mode", value.translationMode)
                    .putString("translation_base_language", value.translationPair.baseLanguage)
                    .putString("translation_target_language", value.translationPair.translationLanguage)
                    .putString("translation_base_voice", value.translationPair.baseVoiceId)
                    .putString("translation_target_voice", value.translationPair.translationVoiceId)
                    .putString("translation_source_language", value.translationPair.sourceLanguage)
                    .putString("translation_base_output", value.translationPair.baseOutput.name)
                    .putString("translation_target_output", value.translationPair.translationOutput.name)
                    .putFloat("translation_base_rate", value.translationPair.baseRate ?: 0f)
                    .putFloat("translation_target_rate", value.translationPair.translationRate ?: 0f)
                    .putBoolean("translation_setup_complete", value.translationPair.setupComplete)
                    .putBoolean("translation_hands_free", value.translationPair.handsFree)
                    .apply {
                        val readAloud = value.translationPair.readAloud
                        if (readAloud == null) remove("translation_read_aloud") else putBoolean("translation_read_aloud", readAloud)
                    }
                    .putStringSet("synthesis_voices", value.synthesis.voices.map { (tag, voice) -> "$tag=$voice" }.toSet())
                    .putString("language", value.language).putBoolean("online", value.online)
                    .putBoolean("captions", value.captions).putBoolean("review", value.review)
                    .putBoolean("quick_replies", value.quickReplies).putInt("translation_text_size", value.translationTextSize)
                    .putBoolean("bilingual_translation", value.bilingualTranslation)
                    .putBoolean("automatic", value.automatic).putFloat("rate", value.rate)
                    .putString("voice", value.voice).putString("recognition_backend", value.recognitionBackend.name)
                    .putString("recognition_model", value.recognitionModel.id).putString("recognition_compute", value.recognitionCompute.name)
                    .putBoolean("recognition_compute_automatic", value.recognitionComputeAutomatic)
                    .putInt("recognition_threads", value.recognitionThreads)
                    .putString("kokoro_voice", value.kokoroVoice?.name).putBoolean("spoken_replies", value.spokenReplies)
                    .putInt("native_cpu_thread_choice", value.kokoroThreads).putInt("kokoro_threads", VoiceCpuSchedulingPolicy.initial(value.kokoroThreads)).putBoolean("button_sounds", value.buttonSounds)
                    .putString("pause_duration", value.pause.name).putString("performance_mode", value.performance.name)
                    .putBoolean("speak_while_generating", value.speakWhileGenerating)
                    .putString("litert_kokoro_bucket", value.kokoroBucket.name)
                    .putBoolean("incremental_speech_input", value.incrementalSpeech)
                    .putString("native_kokoro_model_variant", value.nativeModelVariant.name)
                    .putString("listening_style", value.tuning.listeningStyle.name)
                    .putInt("capture_batch_ms", value.tuning.captureBatchMs)
                    .putBoolean("hands_free_interruption", value.tuning.handsFreeInterruption)
                    .putBoolean("spoken_acknowledgments", value.tuning.spokenAcknowledgments)
                    .putFloat("speech_volume", value.tuning.speechVolume)
                    .putString("pronunciation_overrides", org.json.JSONObject(value.tuning.pronunciation).toString())
                    .putString("localized_pronunciations", org.json.JSONObject(value.tuning.localizedPronunciations).toString())
                    .putString("pronunciation_locales", org.json.JSONObject(value.tuning.pronunciationLocales).toString())
                    .putInt("caption_offset_ms", value.tuning.captionOffsetMs).commit()
            )
            if (mutable.value == value) error.value = null
            mutable.value == value
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (mutable.value == value) error.value = "Voice settings could not be saved. Your current session keeps them; try saving again."
            false
        }
    }

    init {
        scope.launch {
            val loaded = try {
                val saved = open().all
                val legacy = if ("reply_language" !in saved || saved["reply_language_explicit"] == false || saved.keys.none { it in TRANSLATION_PAIR_KEYS }) runCatching(legacyReplyLanguage).getOrNull() else null
                val automatic = VoiceRecognitionDefaults.isAutomatic(saved["recognition_compute"], saved["recognition_compute_automatic"])
                val backendSaved = saved.isEmpty() && runCatching(hasSavedBackend).getOrDefault(false)
                val pendingSetup = voiceSetupOperationId(saved["voice_setup_operation"], VoiceSetupSelection.restore(saved, backendSaved)) != null
                val compute = if (automatic && !pendingSetup) resolvedCompute(VoiceRecognitionModel.fromSaved(saved["recognition_model"] as? String)) else VoiceRecognitionCompute.CPU
                val restored = readVoicePreferences(saved, legacy, backendSaved, compute)
                if (saved.isEmpty() && !backendSaved && !dev.chungjungsoo.gptmobile.RuntimePlugin.VOICE.bundled) {
                    VoiceRuntimeChoices.select(restored, dev.chungjungsoo.gptmobile.RuntimePlugin.VOICE.companionInstalled)
                } else {
                    restored
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error.value = "Saved Voice settings could not be read. Safe defaults are in use."
                VoicePreferences()
            }
            mutable.compareAndSet(null, loaded)
        }
    }

    fun save(value: VoicePreferences) {
        val normalized = normalized(value)
        synchronized(updates) {
            mutable.value = normalized
            writer.save(normalized)
        }
    }

    /** Recheck readiness without replacing a choice made while the runtime probe was in flight. */
    suspend fun refreshRecognitionDefault(): VoicePreferences? {
        val before = mutable.value ?: return null
        if (!before.recognitionComputeAutomatic || before.setupOperationId != null) return before
        val compute = resolvedCompute(before.recognitionModel)
        val next = before.copy(recognitionCompute = VoiceRecognitionConfiguration(before.recognitionModel, compute, before.recognitionThreads).supported().compute)
        return synchronized(updates) {
            if (next != before && mutable.compareAndSet(before, next)) {
                // A changed effective processor must not make an earlier queued user
                // save obsolete without persisting its other settings. Keep publication
                // and enqueue ordered with newer saves; disk I/O stays in the writer.
                writer.save(next)
                next
            } else {
                mutable.value
            }
        }
    }

    private suspend fun resolvedCompute(model: VoiceRecognitionModel): VoiceRecognitionCompute = try {
        resolveRecognitionCompute(model)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        VoiceRecognitionCompute.CPU
    }

    /** A preset may advance its journal only after this exact snapshot reaches disk. */
    suspend fun saveConfirmed(value: VoicePreferences, expected: VoicePreferences): Boolean {
        val normalized = normalized(value)
        if (!scope.isActive || !mutable.compareAndSet(expected, normalized)) return false
        val operation = scope.async {
            val saved = persist(normalized)
            if (!saved) mutable.compareAndSet(normalized, expected)
            saved
        }
        operation.invokeOnCompletion { failure -> if (failure != null) mutable.compareAndSet(normalized, expected) }
        return operation.await()
    }

    private fun normalized(value: VoicePreferences): VoicePreferences = value.copy(
        language = VoiceLanguageIdentity.recognition(value.language),
        replyLanguage = VoiceLanguageIdentity.reply(value.replyLanguage) ?: "en-US",
        portugueseProfile = value.portugueseProfile.normalized(),
        kokoroThreads = VoiceCpuSchedulingPolicy.choice(value.kokoroThreads),
        translationPair = value.translationPair.copy(portugueseProfile = value.portugueseProfile.normalized()).normalized(),
        rate = value.rate.takeIf(Float::isFinite)?.coerceIn(.5f, 2f) ?: STANDARD_SPEECH_RATE,
        tuning = value.tuning.copy(speechVolume = VoiceSpeechVolume.normalize(value.tuning.speechVolume)).normalizedPronunciationLocales(),
        setupInstallPlan = voiceSetupPlanIdentity(value.setupInstallPlan),
        setupOperationId = voiceSetupOperationId(value.setupOperationId, value.setupSelection)
    )
}

/** Recover each malformed field independently; never infer permission from an invalid value. */
internal fun readVoicePreferences(
    saved: Map<String, *>,
    legacyReplyLanguage: String? = null,
    hasSavedBackend: Boolean = false,
    defaultRecognitionCompute: VoiceRecognitionCompute = VoiceRecognitionCompute.CPU
): VoicePreferences {
    val defaults = VoicePreferences()
    val legacyVoice = KokoroVoice.fromSaved(saved["kokoro_voice"] as? String)
    val language = (saved["language"] as? String)?.takeIf { it.length <= 64 && java.util.Locale.forLanguageTag(it).language.isNotBlank() }?.let(VoiceLanguageIdentity::recognition) ?: defaults.language
    val synthesis = VoiceSynthesisPreferences.restore(saved["synthesis_language"] as? String, saved["synthesis_voices"] as? Set<*>, legacyVoice?.streamingVoiceId, defaultTag = language)
    val tuning = readVoiceTuningPreferences(saved)
    val legacyPronunciation = (saved["pronunciation_locales"] as? String)?.takeIf { it.length <= 2_048 }?.let {
        runCatching { org.json.JSONObject(it).opt("pt") as? String }.getOrNull()
    }
    val legacyAzoresReply = listOf(saved["reply_language"], saved["language"], saved["synthesis_language"]).any { VoiceLanguageIdentity.isLegacyAzores(it as? String) } ||
        VoiceLanguageIdentity.isLegacyAzores(legacyPronunciation)
    val legacyAzoresPair = listOf(saved["translation_base_language"], saved["translation_target_language"]).any { VoiceLanguageIdentity.isLegacyAzores(it as? String) }
    val portugueseProfile = VoicePortugueseProfile.restore(saved["portuguese_region"], saved["portuguese_island"], legacyAzoresReply || legacyAzoresPair, saved["portuguese_accent_strength"])
    val savedReply = (saved["reply_language"] as? String)?.takeIf { VoiceLanguageIdentity.reply(it) != null }
    val explicitReply = legacyAzoresReply || savedReply != null && saved["reply_language_explicit"] != false
    val requestedReply = if (explicitReply) savedReply ?: "pt-PT" else legacyReplyLanguage ?: savedReply ?: saved["synthesis_language"] as? String ?: language
    val replyLanguage = VoiceLanguageIdentity.reply(requestedReply) ?: defaults.replyLanguage
    val setupSelection = VoiceSetupSelection.restore(saved, hasSavedBackend)
    val setupOperation = voiceSetupOperationId(saved["voice_setup_operation"], setupSelection)
    val automaticCompute = VoiceRecognitionDefaults.isAutomatic(saved["recognition_compute"], saved["recognition_compute_automatic"])
    val recognition = VoiceRecognitionConfiguration(
        VoiceRecognitionModel.fromSaved(saved["recognition_model"] as? String),
        if (automaticCompute && setupOperation == null) defaultRecognitionCompute else VoiceRecognitionCompute.fromSaved(saved["recognition_compute"] as? String),
        (saved["recognition_threads"] as? Int)?.takeIf { it in 0..8 } ?: defaults.recognitionThreads
    ).supported()
    val hasTranslationPair = saved.keys.any { it in TRANSLATION_PAIR_KEYS }
    val legacyTarget = legacyReplyLanguage ?: saved["synthesis_language"] as? String
    val supportedLegacyTarget = VoiceTranslationPair.canonicalLanguage(legacyTarget)
    val pair = VoiceTranslationPair(
        baseLanguage = saved["translation_base_language"] as? String ?: defaults.translationPair.baseLanguage,
        translationLanguage = saved["translation_target_language"] as? String
            ?: supportedLegacyTarget?.takeIf { !hasTranslationPair && it != defaults.translationPair.baseLanguage }
            ?: defaults.translationPair.translationLanguage,
        baseVoiceId = saved["translation_base_voice"] as? String ?: defaults.translationPair.baseVoiceId,
        translationVoiceId = saved["translation_target_voice"] as? String ?: defaults.translationPair.translationVoiceId,
        sourceLanguage = saved["translation_source_language"] as? String,
        baseRate = saved["translation_base_rate"] as? Float,
        translationRate = saved["translation_target_rate"] as? Float,
        setupComplete = saved["translation_setup_complete"] == true,
        handsFree = saved["translation_hands_free"] == true,
        readAloud = saved["translation_read_aloud"] as? Boolean,
        portugueseProfile = portugueseProfile
    ).let { pair ->
        pair.copy(
            baseOutput = VoiceLanguageOutput.restore(saved["translation_base_output"], pair.baseLanguage),
            translationOutput = VoiceLanguageOutput.restore(saved["translation_target_output"], pair.translationLanguage)
        )
    }.normalized()
    // Preserve an unsupported legacy reply language in synthesis. Do not silently
    // turn an existing translation into a different language when upgrading it.
    val unsupportedLegacyTranslation = !hasTranslationPair && legacyTarget != null && supportedLegacyTarget == null
    val translationMode = saved["translation_mode"] == true && !unsupportedLegacyTranslation
    val requestedRecognition = VoiceRecognitionBackend.fromSaved(saved["recognition_backend"] as? String)
    return VoicePreferences(
        introduction = VoiceIntroductionProgress.restore(saved, setupSelection != VoiceSetupSelection.REQUIRED),
        setupSelection = setupSelection,
        setupOperationId = setupOperation,
        setupInstallPlan = voiceSetupPlanIdentity(saved["voice_setup_plan"]),
        setupForcedAlignment = setupSelection.preset != null && saved["voice_setup_forced_alignment"] == true,
        language = language,
        synthesis = synthesis,
        replyLanguage = replyLanguage,
        replyLanguageExplicit = explicitReply,
        replyOutput = VoiceLanguageOutput.restore(saved["reply_output"], replyLanguage),
        portugueseProfile = portugueseProfile,
        translationMode = translationMode,
        translationPair = pair,
        translationSetupNotice = if (saved["translation_mode"] == true && unsupportedLegacyTranslation) {
            "Your previous translation language is not available in Pocket Multilingual. Choose two supported languages to turn translation on. Your ordinary reply language is unchanged."
        } else {
            null
        },
        online = saved["online"] as? Boolean ?: defaults.online,
        captions = saved["captions"] as? Boolean ?: defaults.captions,
        quickReplies = saved["quick_replies"] as? Boolean ?: defaults.quickReplies,
        translationTextSize = (saved["translation_text_size"] as? Int)?.takeIf { it in setOf(22, 28, 36, 48) } ?: defaults.translationTextSize,
        bilingualTranslation = saved["bilingual_translation"] as? Boolean ?: defaults.bilingualTranslation,
        review = saved["review"] as? Boolean ?: defaults.review,
        automatic = saved["automatic"] as? Boolean ?: defaults.automatic,
        rate = (saved["rate"] as? Float)?.takeIf { it.isFinite() }?.coerceIn(.5f, 2f) ?: defaults.rate,
        voice = (saved["voice"] as? String).orEmpty(),
        // Translation owns a separate source language. Preserve this preference
        // while its effective capture route checks the pair's explicit source.
        recognitionBackend = if (translationMode) requestedRecognition else SpeechLanguages.recognitionBackend(language, requestedRecognition, recognition.model),
        recognitionModel = recognition.model,
        recognitionCompute = recognition.compute,
        recognitionComputeAutomatic = automaticCompute,
        recognitionThreads = recognition.threads,
        kokoroVoice = synthesis.voices[synthesis.language]?.let(KokoroVoice::fromStreamingId) ?: legacyVoice,
        spokenReplies = saved["spoken_replies"] as? Boolean ?: defaults.spokenReplies,
        kokoroThreads = (saved["native_cpu_thread_choice"] as? Int)?.let(VoiceCpuSchedulingPolicy::choice)
            ?: (saved["kokoro_threads"] as? Int)?.takeUnless { it == 2 && saved["performance_mode"] == VoicePerformanceMode.AUTO.name }
                ?.let(VoiceCpuSchedulingPolicy::forDevice) ?: defaults.kokoroThreads,
        buttonSounds = saved["button_sounds"] as? Boolean ?: defaults.buttonSounds,
        pause = VoicePauseDuration.entries.firstOrNull { it.name == saved["pause_duration"] } ?: defaults.pause,
        performance = VoicePerformanceMode.entries.firstOrNull { it.name == saved["performance_mode"] } ?: defaults.performance,
        speakWhileGenerating = saved["speak_while_generating"] as? Boolean ?: defaults.speakWhileGenerating,
        kokoroBucket = MediaPipeKokoroBucket.entries.firstOrNull { it.name == saved["litert_kokoro_bucket"] } ?: defaults.kokoroBucket,
        incrementalSpeech = saved["incremental_speech_input"] as? Boolean ?: defaults.incrementalSpeech,
        nativeModelVariant = KokoroModelVariant.entries.firstOrNull { it.name == saved["native_kokoro_model_variant"] } ?: if (saved.isEmpty()) KokoroModelVariant.ORIGINAL_FP32 else defaults.nativeModelVariant,
        tuning = tuning
    )
}

private val TRANSLATION_PAIR_KEYS = setOf(
    "translation_base_language",
    "translation_target_language",
    "translation_base_voice",
    "translation_target_voice",
    "translation_source_language",
    "translation_base_output",
    "translation_target_output"
)

internal fun legacyStreamingReplyLanguage(saved: Map<String, *>): String? {
    val backend = VoiceSpeechBackend.entries.firstOrNull { it.name == saved["backend"] } ?: return null
    if (backend.isCompiledPocket) return "en-US"
    val engine = backend.streamingEngine()?.takeUnless { it.isKokoro } ?: return null
    val voice = MediaPipeSpeechVoices.selected(engine, MediaPipeSpeechVoices.restore(saved["streaming_voices"] as? Set<*>)[engine.name])
    return MediaPipeSpeechVoices.profile(engine, voice)?.tag
}
