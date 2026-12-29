package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.readiness.ReadinessHints
import dev.chungjungsoo.gptmobile.data.voice.KokoroVoice
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelState
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStatus
import dev.chungjungsoo.gptmobile.data.voice.VoiceAdmissionStage
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoicePhraseEngineFactory
import dev.chungjungsoo.gptmobile.data.voice.VoicePreparation
import dev.chungjungsoo.gptmobile.data.voice.VoicePreparationPolicy
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionBackend
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionConfiguration
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechBackend
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Separate Compose bytecode; the original effect keys and live state handles retain ownership. */
@Composable
internal fun VoiceChatProfilePreflightEffect(
    model: ChatViewModel,
    observations: VoiceChatSessionObservations,
    selectedProfile: PlatformV2?,
    lifecycleObservation: State<Lifecycle.State>,
    enabled: Boolean,
    savedState: VoiceChatSessionSavedState,
    transientState: VoiceChatSessionTransientState
) {
    val room by observations.room
    val roomReady by observations.roomReady
    val lifecycleState by lifecycleObservation
    val settingsOpen by savedState.settingsOpen
    var profilePreflightReady by transientState.profilePreflightReady
    var profilePreflightError by transientState.profilePreflightError
    LaunchedEffect(model, enabled, roomReady, room.id, room.privacyModeLocked || room.privacyModeEnabled, selectedProfile, lifecycleState, settingsOpen) {
        profilePreflightReady = false
        profilePreflightError = null
        val profile = selectedProfile ?: return@LaunchedEffect
        if (!enabled || !roomReady || settingsOpen || lifecycleState != Lifecycle.State.RESUMED) return@LaunchedEffect
        try {
            // This checks the same retained account/policy used at dispatch. A
            // changed selection cancels the old check before it can open capture.
            model.preflightVoiceProfile(profile)
            currentCoroutineContext().ensureActive()
            profilePreflightReady = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: IllegalStateException) {
            currentCoroutineContext().ensureActive()
            profilePreflightError = failure.message?.removePrefix("POLICY_RESTRICTED:")?.trim()
                ?: "This AI profile needs attention. Choose another profile or review its settings in chat."
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            profilePreflightError = "Could not check this AI profile. Open chat to review its connection, or choose another profile."
        }
    }
}

@Composable
internal fun VoiceChatReadinessEffects(
    model: ChatViewModel,
    voiceSettings: VoicePreferencesViewModel,
    runtimeOwner: VoiceRuntimeViewModel,
    runtime: VoiceRuntime,
    observations: VoiceChatSessionObservations,
    runtimeObservations: VoiceChatRuntimeObservations,
    selectedProfile: PlatformV2?,
    foregroundVoice: Boolean,
    savedState: VoiceChatSessionSavedState,
    transientState: VoiceChatSessionTransientState
) {
    val session = runtime.session
    val room by observations.room
    val features by observations.features
    val loaded by observations.loaded
    val state by runtimeObservations.state
    val chatView by savedState.chatView
    val performance by savedState.performance
    val speakWhileGenerating by savedState.speakWhileGenerating
    val profilePreflightReady by transientState.profilePreflightReady
    val translationMode by transientState.translationMode
    val installOnVoiceLaunch = foregroundVoice && loaded && room.id > 0 && !chatView
    LaunchedEffect(voiceSettings, installOnVoiceLaunch) {
        if (installOnVoiceLaunch) voiceSettings.onVoiceLaunch()
    }
    val prepareProfile = foregroundVoice && room.id > 0 && !chatView && profilePreflightReady && features.readiness.enabled && !state.awaitingReply
    val networkEpoch by ReadinessHints.networkEpoch.collectAsStateWithLifecycle()
    val readinessEpoch by dev.chungjungsoo.gptmobile.data.readiness.ReadinessInvalidation.changes.collectAsStateWithLifecycle()
    val chatTools by model.chatToolConfig.collectAsStateWithLifecycle()
    val prepareListening = foregroundVoice && profilePreflightReady && features.readiness.enabled && !chatView && !translationMode && !room.privacyModeLocked && !room.privacyModeEnabled && !room.isTemporary
    LaunchedEffect(prepareListening, session, selectedProfile, room.id, chatTools, features.readiness, features.remoteMcpConnections, networkEpoch, readinessEpoch) {
        val profile = selectedProfile ?: return@LaunchedEffect
        if (prepareListening) {
            model.prepareListeningSession(session.states, profile, chatTools, features.remoteMcpConnections && runtimeOwner.canPrepareRemoteCatalogues(features.readiness))
        }
    }
    LaunchedEffect(prepareProfile, selectedProfile, features.readiness, room.id, room.privacyModeLocked || room.privacyModeEnabled, networkEpoch) {
        val profile = selectedProfile ?: return@LaunchedEffect
        if (prepareProfile) runtimeOwner.prepareProfile(profile, features.readiness, room.id, room.privacyModeLocked || room.privacyModeEnabled)
    }
    LaunchedEffect(session, state.reply, state.awaitingReply, performance, speakWhileGenerating, foregroundVoice) {
        if (!foregroundVoice) return@LaunchedEffect
        session.awaitSpeechFlush()
    }
}

@Composable
internal fun VoiceChatSpeechPreparationEffects(
    runtime: VoiceRuntime,
    observations: VoiceChatSessionObservations,
    runtimeObservations: VoiceChatRuntimeObservations,
    localModelObservation: State<LocalVoiceModelState>,
    voiceScreenActive: Boolean,
    enabled: Boolean,
    selectedProfile: PlatformV2?,
    voiceReady: Boolean,
    recognitionReady: Boolean,
    recognitionConfiguration: VoiceRecognitionConfiguration,
    translationPreparationFactory: VoicePhraseEngineFactory?,
    selectedOutputFactory: VoicePhraseEngineFactory,
    savedState: VoiceChatSessionSavedState,
    transientState: VoiceChatSessionTransientState,
    outputSelection: () -> VoicePlaybackSelection,
    captureLanguage: () -> String,
    captureLanguages: () -> List<String>,
    captureBackend: () -> VoiceRecognitionBackend
) {
    val session = runtime.session
    val kokoroOutput = runtime.kokoro
    val localRecognition = runtime.recognition
    val benchmarkOwnership = VoiceSpeechBenchmarkViewModel.audioOwnership
    val backend by observations.backend
    val admission by observations.admission
    val loaded by observations.loaded
    val roomReady by observations.roomReady
    val state by runtimeObservations.state
    val kokoroModel by runtimeObservations.kokoroModel
    val localModel by localModelObservation
    val translationOutput by runtime.translationOutput
    val portugueseOutput by runtime.portugueseOutput
    val preferencesApplied by transientState.preferencesApplied
    val translationMode by transientState.translationMode
    val synthesis by transientState.synthesis
    val spokenReplies by savedState.spokenReplies
    val chatView by savedState.chatView
    val kokoroVoice by savedState.kokoroVoice
    val rate by savedState.rate
    val kokoroThreads by savedState.kokoroThreads
    val performance by savedState.performance
    val preparingTranslation = translationOutput != null || portugueseOutput != null || translationPreparationFactory != null
    val localSpeech = preparingTranslation || backend.backend != VoiceSpeechBackend.GATEWAY_CUDA
    val prepareSpeech = voiceScreenActive &&
        preferencesApplied &&
        spokenReplies &&
        (translationPreparationFactory != null || outputSelection().canSpeak) &&
        backend.loaded &&
        (if (translationMode && translationOutput == null) translationPreparationFactory != null else true) &&
        selectedOutputFactory.isReady() &&
        (!selectedOutputFactory.requiresKokoroAssets || kokoroModel?.status == LocalVoiceModelStatus.READY) &&
        (preparingTranslation || backend.backend.forSynthesis(synthesis) == backend.backend) &&
        (localSpeech || voiceReady) &&
        (!chatView || state.awaitingReply)
    val preparation = if (prepareSpeech) {
        VoicePreparationPolicy.stage(
            state.phase,
            state.awaitingReply,
            state.hasDraft,
            localSpeech,
            admission?.stage == VoiceAdmissionStage.ACCEPTED,
            openingMicrophone = captureBackend() == VoiceRecognitionBackend.LOCAL_MOONSHINE && !state.muted && (recognitionReady || localModel.status == LocalVoiceModelStatus.CHECKING),
            turnReady = roomReady && selectedProfile != null
        )
    } else {
        VoicePreparation.NONE
    }
    // STARTING may cancel an earlier output as the microphone takes ownership. Re-arm the
    // asset stage there, then queue native preparation once capture owns the exclusive gate.
    LaunchedEffect(kokoroOutput, preparation, state.phase, kokoroVoice, rate, kokoroThreads, performance, selectedOutputFactory, enabled, loaded, roomReady, synthesis) {
        val voice = portuguesePlaybackToken(kokoroVoice, selectedOutputFactory) ?: KokoroVoice.HEART.takeIf { preparingTranslation }
        if (preparation != VoicePreparation.NONE && voice != null && benchmarkOwnership.value == null) {
            kokoroOutput?.prewarm(voice, assetsOnly = preparation == VoicePreparation.ASSETS)
        } else {
            kokoroOutput?.cancelPrewarm()
            if (!enabled || !roomReady || !outputSelection().canSpeak && translationPreparationFactory == null || translationOutput == null && portugueseOutput == null && !translationMode && backend.backend.forSynthesis(synthesis) != backend.backend) kokoroOutput?.releaseWarmModel()
        }
    }
    LaunchedEffect(localRecognition, recognitionConfiguration, captureLanguage(), captureLanguages(), recognitionReady, preferencesApplied, voiceScreenActive, state.phase, captureBackend()) {
        if (voiceScreenActive &&
            preferencesApplied &&
            recognitionReady &&
            captureBackend() == VoiceRecognitionBackend.LOCAL_MOONSHINE &&
            benchmarkOwnership.value == null &&
            state.phase in setOf(VoicePhase.PAUSED, VoicePhase.REVIEWING, VoicePhase.THINKING)
        ) {
            localRecognition.prewarm()
        }
    }
}
