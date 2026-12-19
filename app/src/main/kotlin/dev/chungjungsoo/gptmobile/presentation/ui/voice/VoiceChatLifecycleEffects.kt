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
import dev.chungjungsoo.gptmobile.data.voice.VoiceMicrophoneAction
import dev.chungjungsoo.gptmobile.data.voice.microphoneAction
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModel
import kotlinx.coroutines.delay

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
    initialChatView: Boolean,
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
    LaunchedEffect(session, room.id, loaded, roomReady, initialChatView, automaticListeningReady, chatView, messages, state.phase, speakingNotification?.token) {
        if (!loaded || !roomReady || room.id <= 0) return@LaunchedEffect
        // Read the loaded room's live history, not a possibly older Compose collector snapshot.
        val currentMessages = model.groupedMessages.value
        val newConversation = !initialChatView && currentMessages.userMessages.isEmpty() && currentMessages.assistantMessages.all { it.isEmpty() }
        if (listeningEntry.take(automaticListeningReady && !chatView && !runtimeOwner.background.playingElsewhere(runtime), newConversation, session.states.value)) listen()
    }
    LaunchedEffect(admission) {
        val accepted = admission ?: return@LaunchedEffect
        session.admission(accepted.stage, accepted.reason, accepted.requestId)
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
