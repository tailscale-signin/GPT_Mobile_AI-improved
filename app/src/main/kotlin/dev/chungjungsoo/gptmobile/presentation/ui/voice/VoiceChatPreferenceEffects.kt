package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechEngine
import dev.chungjungsoo.gptmobile.data.voice.VoiceDraftPreparation
import dev.chungjungsoo.gptmobile.data.voice.VoiceLanguageOutput
import dev.chungjungsoo.gptmobile.data.voice.VoicePhraseEngineFactory
import dev.chungjungsoo.gptmobile.data.voice.VoicePortuguesePlayback
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionBackend
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionConfiguration
import dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechBackend
import dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationLanguageStatus
import dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationTarget
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Settings restoration stays keyed to the saved preferences and the acquired runtime. */
@Composable
internal fun VoiceChatRestorePreferencesEffect(
    model: ChatViewModel,
    backendOwner: VoiceBackendViewModel,
    runtime: VoiceRuntime,
    observations: VoiceChatSessionObservations,
    savedState: VoiceChatSessionSavedState,
    transientState: VoiceChatSessionTransientState,
    captureBackend: () -> VoiceRecognitionBackend,
    captureLanguage: () -> String,
    captureLanguages: () -> List<String>,
    outputSelection: () -> VoicePlaybackSelection,
    acceptedPortugueseSettings: (VoiceResponsePolicy) -> VoicePortuguesePlayback?
) {
    val savedPreferences by observations.savedPreferences
    val backend by observations.backend
    var tuning by transientState.tuning
    var synthesis by transientState.synthesis
    var replyLanguage by transientState.replyLanguage
    var replyOutput by transientState.replyOutput
    var portugueseProfile by transientState.portugueseProfile
    var translationMode by transientState.translationMode
    var translationPair by transientState.translationPair
    var translationSetupNotice by transientState.translationSetupNotice
    var preferencesApplied by transientState.preferencesApplied
    var preferencesInitialized by savedState.preferencesInitialized
    var language by savedState.language
    var recognitionBackend by savedState.recognitionBackend
    var recognitionModel by savedState.recognitionModel
    var recognitionCompute by savedState.recognitionCompute
    var recognitionComputeAutomatic by savedState.recognitionComputeAutomatic
    var recognitionThreads by savedState.recognitionThreads
    var captions by savedState.captions
    var editBeforeSend by savedState.editBeforeSend
    var spokenReplies by savedState.spokenReplies
    var buttonSounds by savedState.buttonSounds
    var rate by savedState.rate
    var pause by savedState.pause
    var performance by savedState.performance
    var speakWhileGenerating by savedState.speakWhileGenerating
    var kokoroBucket by savedState.kokoroBucket
    var incrementalSpeech by savedState.incrementalSpeech
    var nativeModelVariant by savedState.nativeModelVariant
    var kokoroVoice by savedState.kokoroVoice
    var kokoroThreads by savedState.kokoroThreads
    val translationOutput by runtime.translationOutput
    val audio = runtime.audio
    val localRecognition = runtime.recognition
    val systemAudio = runtime.system
    val tuningConfiguration = runtime.tuningConfiguration
    val kokoroOutput = runtime.kokoro
    val session = runtime.session
    fun outputSpeechProfile() = outputSelection().profile
    LaunchedEffect(savedPreferences, runtime, backend.loaded) {
        val saved = savedPreferences ?: return@LaunchedEffect
        if (!preferencesApplied && backend.loaded) {
            tuning = saved.tuning
            synthesis = saved.synthesis
            replyLanguage = if (saved.replyLanguageExplicit) saved.replyLanguage else backend.synthesisProfile(saved.synthesis).tag
            replyOutput = if (saved.replyLanguageExplicit) saved.replyOutput else VoiceLanguageOutput.defaultForLanguage(replyLanguage)
            portugueseProfile = saved.portugueseProfile
            backendOwner.configurePortuguese(portugueseProfile)
            if (replyLanguage == "pt-PT" && replyOutput == VoiceLanguageOutput.SPOKEN) {
                backend.selectReplyLanguage(replyLanguage, synthesis, backendOwner::selectStreamingVoice, {}, backendOwner::selectBackend)
            }
            translationMode = saved.translationMode
            translationPair = saved.translationPair.copy(portugueseProfile = portugueseProfile).normalized()
            translationSetupNotice = saved.translationSetupNotice
            if (!preferencesInitialized) {
                language = saved.language
                recognitionBackend = saved.recognitionBackend
                recognitionModel = saved.recognitionModel
                recognitionCompute = saved.recognitionCompute
                recognitionComputeAutomatic = saved.recognitionComputeAutomatic
                recognitionThreads = saved.recognitionThreads
                captions = saved.captions
                savedState.quickReplies.value = saved.quickReplies
                savedState.translationTextSize.intValue = saved.translationTextSize
                savedState.bilingualTranslation.value = saved.bilingualTranslation
                editBeforeSend = saved.review
                spokenReplies = if (translationMode) translationPair.readAloud ?: saved.spokenReplies else saved.spokenReplies
                buttonSounds = saved.buttonSounds
                rate = saved.rate
                pause = saved.pause
                performance = saved.performance
                speakWhileGenerating = saved.speakWhileGenerating
                kokoroBucket = saved.kokoroBucket
                incrementalSpeech = saved.incrementalSpeech
                nativeModelVariant = saved.nativeModelVariant
                kokoroVoice = synthesis.nativeVoice(saved.kokoroVoice)
                kokoroThreads = saved.kokoroThreads
                preferencesInitialized = true
            }
            audio.recognitionBackend = captureBackend()
            audio.requireLocalOutput = outputSelection().requireLocalOutput
            localRecognition.configure(VoiceRecognitionConfiguration(recognitionModel, recognitionCompute, recognitionThreads, recognitionComputeAutomatic).supported())
            localRecognition.languageTag = captureLanguage()
            localRecognition.automaticLanguages = captureLanguages()
            systemAudio.translationLanguages = captureLanguages()
            tuningConfiguration.apply(tuning, outputSpeechProfile().dictionaryLanguage, java.util.Locale.forLanguageTag(captureLanguage()).language)
            audio.kokoroVoice = portuguesePlaybackToken(kokoroVoice, outputSelection().factory)
            kokoroOutput?.configureThreads(kokoroThreads)
            kokoroOutput?.configurePacing(pause, performance)
            kokoroOutput?.configureCaptionAlignment(captions)
            session.performanceMode = performance
            session.speakWhileGenerating = speakWhileGenerating
            session.preferNaturalSpeechPhrases = outputSelection().factory.selectedBackend == VoiceSpeechBackend.PORTUGUESE_CPU
            if (session.states.value.speaker != (spokenReplies && outputSelection().canSpeak) && (spokenReplies && outputSelection().canSpeak || !session.states.value.awaitingReply)) session.speaker()
            // Configure before permitting the first listen, including after restoring the screen.
            systemAudio.synthesisLanguageTag = outputSpeechProfile().tag
            model.voiceReplyPolicy = translationOutput?.target?.responsePolicy?.takeIf { translationMode }
                ?: VoiceResponsePolicy.forLanguage(replyLanguage, translationMode, portugueseProfile)
            model.voicePortuguesePlayback = acceptedPortugueseSettings(model.voiceReplyPolicy)
            systemAudio.languageTag = captureLanguage()
            systemAudio.allowOnlineSpeech = false
            systemAudio.speechRate = rate
            session.editBeforeSend = editBeforeSend
            session.translationOnly = translationMode
            preferencesApplied = true
        }
    }
}

@Composable
internal fun VoiceChatTranslationPreparationEffects(
    backendOwner: VoiceBackendViewModel,
    observations: VoiceChatSessionObservations,
    savedState: VoiceChatSessionSavedState,
    transientState: VoiceChatSessionTransientState,
    translationPlaybackNeeded: Boolean
) {
    val backend by observations.backend
    val preferencesApplied by transientState.preferencesApplied
    val translationPair by transientState.translationPair
    var translationFactories by transientState.translationFactories
    val portugueseProfile by transientState.portugueseProfile
    val rate by savedState.rate
    val kokoroBucket by savedState.kokoroBucket
    val incrementalSpeech by savedState.incrementalSpeech
    val spokenReplies by savedState.spokenReplies
    val portugueseModelStatuses = backend.portugueseModels.mapValues { it.value.status }
    val translationModel = backend.streamingModels[MediaPipeSpeechEngine.POCKET_MULTILINGUAL]
    fun translationFactorySettings() = VoiceTranslationFactorySettings(rate, kokoroBucket, incrementalSpeech, portugueseProfile)
    fun translationVoiceKey(target: VoiceTranslationTarget) = voiceTranslationFactoryKey(target)
    LaunchedEffect(preferencesApplied, translationPlaybackNeeded) {
        if (preferencesApplied && translationPlaybackNeeded) backendOwner.refreshTranslationModel()
    }
    LaunchedEffect(preferencesApplied, translationPlaybackNeeded, translationPair, translationModel?.status, backend.portugueseModel?.status, portugueseModelStatuses, backend.pocketPortugalModel?.status, translationFactorySettings(), translationFactories.generation) {
        translationFactories = translationFactories.cleared()
        val pair = translationPair.validated() ?: return@LaunchedEffect
        if (!preferencesApplied || !translationPlaybackNeeded) return@LaunchedEffect
        val request = translationFactories.preparation(translationFactorySettings(), pair)
        try {
            val targets = listOfNotNull(pair.targetFor(pair.baseLanguage), pair.targetFor(pair.translationLanguage)).filter { it.canSpeak && backend.translationModelReady(it.targetLanguage, it.voiceId) }
            val prepared = buildMap {
                for (target in targets) {
                    val factory = prepareTranslationVoiceOrText(target, spokenReplies, null) {
                        backendOwner.translationFactory(target.targetLanguage, target.voiceId, target.portugueseProfile, translationPair.rateFor(target.targetLanguage, savedState.rate.floatValue))
                    }
                    if (factory != null) put(translationVoiceKey(target), factory)
                }
            }
            currentCoroutineContext().ensureActive()
            translationFactories = translationFactories.publish(request, translationFactorySettings(), translationPair.validated(), prepared)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Submission retains the utterance and shows the actionable model-install error.
        }
    }
}

@Composable
internal fun VoiceChatDraftPreparationEffect(
    model: ChatViewModel,
    runtimeOwner: VoiceRuntimeViewModel,
    backendOwner: VoiceBackendViewModel,
    runtime: VoiceRuntime,
    settingsScope: CoroutineScope,
    savedState: VoiceChatSessionSavedState,
    transientState: VoiceChatSessionTransientState,
    applyTranslationOutput: (VoiceTranslationTarget, VoicePhraseEngineFactory?) -> Unit,
    acceptedPortugueseSettings: (VoiceResponsePolicy) -> VoicePortuguesePlayback?,
    applyAudioConfiguration: () -> Unit
) {
    val session = runtime.session
    val translationMode by transientState.translationMode
    val preferencesApplied by transientState.preferencesApplied
    val translationPair by transientState.translationPair
    val translationFactories by transientState.translationFactories
    val spokenReplies by savedState.spokenReplies
    var translationOutput by runtime.translationOutput
    var portugueseOutput by runtime.portugueseOutput
    fun translationVoiceKey(target: VoiceTranslationTarget) = voiceTranslationFactoryKey(target)
    SideEffect {
        session.prepareDraft = if (translationMode && preferencesApplied) {
            { text, complete ->
                val pair = translationPair.validated()
                if (pair == null) {
                    complete(VoiceDraftPreparation(rejection = "Choose two different languages in Translation languages, then send your saved words."))
                } else if (pair.requiresExplicitSource && pair.sourceLanguage == null) {
                    complete(VoiceDraftPreparation(rejection = "Choose which Portuguese variety you are speaking in Translation languages, then send your saved words."))
                } else {
                    settingsScope.launch {
                        try {
                            val recognizedLanguage = if (pair.sourceLanguage == null) {
                                session.recognizedLanguageFor(text, listOf(pair.baseLanguage, pair.translationLanguage))
                            } else {
                                null
                            }
                            val detected = if (pair.sourceLanguage == null && recognizedLanguage == null) {
                                runtimeOwner.detectTranslationLanguage(text, listOf(pair.baseLanguage, pair.translationLanguage))
                            } else {
                                null
                            }
                            val target = pair.resolve(pair.sourceLanguage ?: recognizedLanguage ?: detected?.languageTag?.takeIf { detected.status == VoiceTranslationLanguageStatus.DETECTED })
                            if (target == null) {
                                complete(VoiceDraftPreparation(rejection = "The spoken language is unclear. Choose the spoken language in Translation languages, then send your saved words."))
                            } else {
                                val factory = prepareTranslationVoiceOrText(target, spokenReplies, translationFactories[translationVoiceKey(target)]) {
                                    backendOwner.translationFactory(target.targetLanguage, target.voiceId, target.portugueseProfile, translationPair.rateFor(target.targetLanguage, savedState.rate.floatValue))
                                }
                                currentCoroutineContext().ensureActive()
                                complete(
                                    VoiceDraftPreparation(commit = {
                                        applyTranslationOutput(target, factory)
                                        model.voiceReplyPolicy = target.responsePolicy
                                        model.voicePortuguesePlayback = acceptedPortugueseSettings(target.responsePolicy)
                                    })
                                )
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            complete(VoiceDraftPreparation(rejection = "Could not resolve the translation direction. Choose the spoken language in Translation languages, then send your saved words."))
                        }
                    }
                }
            }
        } else if (preferencesApplied) {
            { _, complete ->
                complete(
                    VoiceDraftPreparation(commit = {
                        translationOutput = null
                        portugueseOutput = null
                        applyAudioConfiguration()
                    })
                )
            }
        } else {
            null
        }
    }
    DisposableEffect(session) { onDispose { session.prepareDraft = null } }
}
