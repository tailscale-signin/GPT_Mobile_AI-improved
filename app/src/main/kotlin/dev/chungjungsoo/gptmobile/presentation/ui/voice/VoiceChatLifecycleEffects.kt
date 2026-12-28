package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.voice.VoiceAdmissionStage
import dev.chungjungsoo.gptmobile.data.voice.VoiceMicrophoneAction
import dev.chungjungsoo.gptmobile.data.voice.microphoneAction
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/** Recheck the live destination after any suspension or delayed UI event. */
internal fun ChatViewModel.allowsVoiceAssistant(roomId: Int): Boolean =
    activePlatformUids.value.singleOrNull()?.let { assistantAllowed(roomId, it) } == true

/** Navigation and permission effects retain their original keys and shared session ownership. */
@Composable
internal fun VoiceChatForegroundEffects(
    model: ChatViewModel,
    runtimeOwner: VoiceRuntimeViewModel,
    benchmarkOwner: VoiceSpeechBenchmarkViewModel,
    runtime: VoiceRuntime,
    observations: VoiceChatSessionObservations,
    runtimeObservations: VoiceChatRuntimeObservations,
    savedState: VoiceChatSessionSavedState,
    transientState: VoiceChatSessionTransientState,
    lifecycle: Lifecycle,
    lifecycleObservation: State<Lifecycle.State>,
    enabledForCallbacks: State<Boolean>,
    readinessForCallbacks: State<Boolean>,
    voiceReady: Boolean,
    recognitionReady: Boolean,
    benchmarkRunning: Boolean,
    entry: VoiceChatEntry,
    automaticListeningReady: Boolean,
    listen: () -> Unit,
    cancelListeningIntent: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleState by lifecycleObservation
    val currentEnabled by enabledForCallbacks
    val currentReadyForNewWork by readinessForCallbacks
    val benchmarkOwnership = VoiceSpeechBenchmarkViewModel.audioOwnership
    val session = runtime.session
    val kokoroOutput = runtime.kokoro
    val systemAudio = runtime.system
    var refreshMutedBaseline by runtime.refreshMutedBaseline
    var permission by transientState.permission
    val preferencesApplied by transientState.preferencesApplied
    val routeOpen by transientState.routeOpen
    val permissionRequestInFlight by savedState.permissionRequestInFlight
    var listenAfterPermission by savedState.listenAfterPermission
    val settingsOpen by savedState.settingsOpen
    val chatView by savedState.chatView
    val listeningEntry = savedState.listeningEntry
    val room by observations.room
    val loaded by observations.loaded
    val roomReady by observations.roomReady
    val messages by observations.messages
    val admission by observations.admission
    val speakingNotification by observations.speakingNotification
    val state by runtimeObservations.state
    DisposableEffect(lifecycle, session, benchmarkOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    runtimeOwner.resume()
                    permission = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                    session.holdAudio(benchmarkOwnership.value != null)
                    session.access(currentEnabled, permission, true, readyForNewWork = currentReadyForNewWork)
                }
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    model.discardVoiceProposal()
                    session.stopAutomaticListening()
                    if (!permissionRequestInFlight) cancelListeningIntent()
                    if (event == Lifecycle.Event.ON_STOP) benchmarkOwner.cancel()
                    refreshMutedBaseline = true
                    kokoroOutput?.cancelPrewarm()
                    session.access(currentEnabled, permission, false, readyForNewWork = currentReadyForNewWork)
                    systemAudio.releaseRecognition(preservePlayback = session.backgroundPlayback)
                    runtimeOwner.pause(runtime)
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            benchmarkOwner.cancel()
            refreshMutedBaseline = true
            kokoroOutput?.cancelPrewarm()
            session.access(currentEnabled, permission, false, readyForNewWork = currentReadyForNewWork)
            systemAudio.releaseRecognition(preservePlayback = session.backgroundPlayback)
            runtimeOwner.pause(runtime)
        }
    }
    LaunchedEffect(currentEnabled, currentReadyForNewWork, voiceReady, lifecycleState, permission, listenAfterPermission, recognitionReady, settingsOpen, routeOpen, benchmarkRunning) {
        session.holdAudio(benchmarkOwnership.value != null)
        session.access(currentEnabled, permission, lifecycleState == Lifecycle.State.RESUMED, readyForNewWork = currentReadyForNewWork)
        if (listenAfterPermission && permission && lifecycleState == Lifecycle.State.RESUMED && voiceReady && preferencesApplied) {
            listenAfterPermission = false
            if (!settingsOpen && !routeOpen && recognitionReady && session.state.microphoneAction == VoiceMicrophoneAction.LISTEN) listen()
        }
    }
    val assistantEnabled by model.voiceAssistantEnabled.collectAsStateWithLifecycle()
    val assistantReply by model.voiceAssistantReply.collectAsStateWithLifecycle()
    val translationMode by transientState.translationMode
    val spokenReplies by savedState.spokenReplies
    val assistantAllowed = assistantEnabled && !translationMode && !room.isTemporary && !room.privacyModeEnabled && !room.privacyModeLocked
    val activeProfiles by observations.activeProfiles
    // A proposal belongs only to the uninterrupted voice conversation that offered it.
    DisposableEffect(model, room.id, activeProfiles, assistantAllowed, currentEnabled, chatView) {
        onDispose { model.discardVoiceProposal() }
    }
    val assistantOutputReady = spokenReplies && observations.backend.value.speechModelReady(runtimeObservations.kokoroModel.value)
    fun anotherTurnOwnsAudio() = runtime.manualMessage.value ||
        runtime.playback.active != null ||
        runtime.playback.hasPending ||
        model.voiceAdmission.value?.stage in setOf(VoiceAdmissionStage.CHECKING, VoiceAdmissionStage.QUEUED) ||
        model.agentRunsById.value.values.any { it.chatId == room.id && it.status !in AgentRunStatus.terminal }

    fun markLocalReply() {
        // Never reuse a previous model turn's playback receipt, language metadata or run controls.
        savedState.retainedMessageId.intValue = 0
        savedState.retainedRunId.value = ASSISTANT_SPEECH_PREFIX
        savedState.retainedRevision.intValue = -1
    }
    LaunchedEffect(session, room.id, loaded, roomReady, entry, automaticListeningReady, chatView, messages, state.phase, state.followUpsReady, speakingNotification?.token, assistantAllowed) {
        if (!assistantAllowed && session.playingAssistant) {
            listeningEntry.cancel()
            session.stopTurn()
        }
        if (!loaded || !roomReady || room.id <= 0 || entry == VoiceChatEntry.TRANSCRIPT || chatView || !automaticListeningReady || runtimeOwner.background.playingElsewhere(runtime)) return@LaunchedEffect
        // Read the loaded room's live history, not a possibly older Compose collector snapshot.
        val currentMessages = model.groupedMessages.value
        val newConversation = entry == VoiceChatEntry.NEW && currentMessages.userMessages.isEmpty() && currentMessages.assistantMessages.all { it.isEmpty() }
        if (listeningEntry.consumed) {
            if (listeningEntry.takeAfterGreeting(session) && assistantAllowed && model.allowsVoiceAssistant(room.id) && newConversation && permission && !anotherTurnOwnsAudio()) listen()
            return@LaunchedEffect
        }
        val owner = session.automaticPlaybackPreparationOwner() ?: return@LaunchedEffect
        val greeting = if (assistantAllowed && !anotherTurnOwnsAudio()) {
            try {
                model.voiceAssistantGreeting()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
        currentCoroutineContext().ensureActive()
        if (!session.ownsAutomaticPlaybackPreparation(owner) ||
            lifecycle.currentState != Lifecycle.State.RESUMED ||
            model.chatRoom.value.id != room.id ||
            model.groupedMessages.value != currentMessages ||
            listeningEntry.consumed ||
            settingsOpen ||
            routeOpen ||
            chatView ||
            benchmarkOwnership.value != null ||
            !session.automaticListeningAvailable()
        ) {
            return@LaunchedEffect
        }
        val text = greeting?.takeIf { model.allowsVoiceAssistant(room.id) && !translationMode && !anotherTurnOwnsAudio() }
        val start = listeningEntry.open(session, newConversation, text, assistantOutputReady)
        if (session.activeSpeechKey?.startsWith(ASSISTANT_SPEECH_PREFIX) == true) markLocalReply()
        if (start && permission) listen()
    }
    LaunchedEffect(admission, assistantReply, assistantAllowed, activeProfiles, room.id, currentEnabled, preferencesApplied, lifecycleState, settingsOpen, routeOpen, benchmarkRunning) {
        val accepted = admission ?: return@LaunchedEffect
        if (!accepted.isLocalAssistantAnswer) {
            session.admission(accepted.stage, accepted.reason, accepted.requestId)
            return@LaunchedEffect
        }
        // The two flows can reach Compose in either order. Do not release the draft before its answer arrives.
        val local = assistantReply?.takeIf { it.requestId == accepted.requestId }
        if (local == null) {
            // Process death can restore the accepted request ID without an in-memory answer.
            // Release only that draft. Never resubmit the command to find out what happened.
            if (!session.state.awaitingReply && model.voiceAdmission.value == accepted) {
                session.admission(accepted.stage, accepted.reason, accepted.requestId)
            }
            return@LaunchedEffect
        }
        if (model.voiceAdmission.value != accepted || model.voiceAssistantReply.value != local) return@LaunchedEffect
        if (!currentEnabled || !preferencesApplied || lifecycleState != Lifecycle.State.RESUMED || settingsOpen || routeOpen || benchmarkRunning) return@LaunchedEffect
        val allowed = assistantAllowed &&
            model.assistantAllowed(accepted.chatId, accepted.profileUid) &&
            accepted.chatId == room.id &&
            !runtime.manualMessage.value
        val delivered = session.deliverAssistantAnswer(
            accepted,
            local.requestId,
            local.text,
            allowed,
            readAloud = assistantOutputReady && !chatView,
            continueListeningAfterTextOnly = spokenReplies && !assistantOutputReady && !chatView
        )
        if (delivered) markLocalReply() else model.discardVoiceProposal()
        model.consumeVoiceAssistantReply(local.requestId)
    }
}

@Composable
internal fun VoiceChatFeedbackEffects(
    runtime: VoiceRuntime,
    savedState: VoiceChatSessionSavedState,
    transientState: VoiceChatSessionTransientState
) {
    val session = runtime.session
    val feedback = transientState.feedback
    val buttonSounds by savedState.buttonSounds
    LaunchedEffect(feedback, buttonSounds) {
        if (buttonSounds) feedback.prepareStart()
    }
    DisposableEffect(session, feedback) {
        onDispose {
            session.microphoneFeedback = null
            session.automaticListeningAvailable = { false }
            session.stopAutomaticListening()
            feedback.close()
        }
    }
    SideEffect { session.microphoneFeedback = if (buttonSounds) feedback::start else null }
}

@Composable
internal fun VoiceChatRouteAndRetryEffects(
    runtime: VoiceRuntime,
    runtimeObservations: VoiceChatRuntimeObservations,
    savedState: VoiceChatSessionSavedState,
    transientState: VoiceChatSessionTransientState,
    lifecycleObservation: State<Lifecycle.State>
) {
    val audio = runtime.audio
    val session = runtime.session
    val systemAudio = runtime.system
    val lifecycleState by lifecycleObservation
    val state by runtimeObservations.state
    var route by transientState.route
    var remaining by transientState.remaining
    var draft by savedState.draft
    DisposableEffect(audio, session) {
        systemAudio.routeChanged = {
            session.pause("audio_route_changed")
            route = systemAudio.routeName()
        }
        onDispose { systemAudio.routeChanged = null }
    }
    LaunchedEffect(state.retryAtMillis, lifecycleState) {
        while (state.retryAtMillis > 0 && lifecycleState == Lifecycle.State.RESUMED) {
            remaining = ((state.retryAtMillis - System.nanoTime() / 1_000_000 + 999) / 1000).coerceAtLeast(0).toInt()
            session.tick()
            delay(250)
        }
        remaining = 0
    }
    LaunchedEffect(state.transcript) { draft = state.transcript }
}
