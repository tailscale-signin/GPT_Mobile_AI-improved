package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.voice.KokoroModelVariant
import dev.chungjungsoo.gptmobile.data.voice.KokoroOutput
import dev.chungjungsoo.gptmobile.data.voice.KokoroVoice
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStatus
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeKokoroBucket
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechEngine
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechVoices
import dev.chungjungsoo.gptmobile.data.voice.PocketPortugal
import dev.chungjungsoo.gptmobile.data.voice.SpeechLanguages
import dev.chungjungsoo.gptmobile.data.voice.VoiceCpuSchedulingPolicy
import dev.chungjungsoo.gptmobile.data.voice.VoiceLanguageOutput
import dev.chungjungsoo.gptmobile.data.voice.VoiceMessageIdentity
import dev.chungjungsoo.gptmobile.data.voice.VoiceMicrophoneAction
import dev.chungjungsoo.gptmobile.data.voice.VoicePauseDuration
import dev.chungjungsoo.gptmobile.data.voice.VoicePerformanceMode
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoicePhraseEngineFactory
import dev.chungjungsoo.gptmobile.data.voice.VoicePortuguesePlayback
import dev.chungjungsoo.gptmobile.data.voice.VoicePortugueseProfile
import dev.chungjungsoo.gptmobile.data.voice.VoicePortugueseRegion
import dev.chungjungsoo.gptmobile.data.voice.VoicePronunciationLocales
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionBackend
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionCompute
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionConfiguration
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionModel
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecoveryAction
import dev.chungjungsoo.gptmobile.data.voice.VoiceReplyLanguages
import dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechBackend
import dev.chungjungsoo.gptmobile.data.voice.VoiceState
import dev.chungjungsoo.gptmobile.data.voice.VoiceSynthesisPreferences
import dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationPair
import dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationPlaybackSelection
import dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationTarget
import dev.chungjungsoo.gptmobile.data.voice.microphoneAction
import dev.chungjungsoo.gptmobile.data.voice.selectTranslationPlayback
import dev.chungjungsoo.gptmobile.data.voice.shouldCheckpointDraft
import dev.chungjungsoo.gptmobile.presentation.common.FadingDropdownMenu as DropdownMenu
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModel
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ephemeralQuestions
import dev.chungjungsoo.gptmobile.presentation.ui.chat.rememberReplyQuestionEdits
import dev.chungjungsoo.gptmobile.presentation.ui.chat.resolvePlatformModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

@Composable
internal fun VoiceChatButton(onClick: (Offset) -> Unit) {
    var origin by remember { mutableStateOf(Offset.Unspecified) }
    FloatingActionButton(
        onClick = { onClick(origin) },
        modifier = Modifier.size(60.dp).onGloballyPositioned { origin = it.localToRoot(Offset(it.size.width / 2f, it.size.height / 2f)) }.testTag("home_voice_chat_icon"),
        shape = CircleShape,
        containerColor = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.primary
    ) { Icon(Icons.Rounded.GraphicEq, "Voice chat", Modifier.size(30.dp)) }
}

@Composable
internal fun VoiceChatScreen(
    onEnd: () -> Unit,
    model: ChatViewModel = hiltViewModel(),
    voiceSettings: VoicePreferencesViewModel = hiltViewModel(),
    entry: VoiceChatEntry = VoiceChatEntry.NEW,
    onNavigateToLocalModels: () -> Unit = {},
    onReviewEvidenceAccess: () -> Unit = {},
    onProfileSettings: (String) -> Unit = {},
    onOpenConversation: (Int, Boolean) -> Unit = { _, _ -> },
    bottomInteractionContent: (@Composable () -> Unit)? = null,
    presentation: VoiceRoomPresentationViewModel = hiltViewModel()
) {
    val room by model.chatRoom.collectAsStateWithLifecycle()
    dev.chungjungsoo.gptmobile.presentation.common.PrivateConversationScreenProtection(room.id, room.privacyModeLocked || room.privacyModeEnabled)
    LaunchedEffect(room.id, room.createdAt, room.isTemporary) {
        presentation.rememberVoiceRoom(room.voiceIdentity())
    }
    val roomError by model.roomLoadError.collectAsStateWithLifecycle()
    if (roomError != null) {
        BackHandler(onBack = onEnd)
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Conversation unavailable", style = MaterialTheme.typography.headlineSmall)
            Text(roomError.orEmpty(), Modifier.padding(vertical = 16.dp), textAlign = TextAlign.Center)
            Button(onClick = onEnd, modifier = Modifier.testTag("voice_missing_room_back")) { Text("Back to chats") }
        }
        return
    }
    val modelStores by voiceSettings.modelStores.collectAsStateWithLifecycle()
    val stores = modelStores
    if (stores == null) {
        BackHandler(onBack = onEnd)
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }
    // Resolve the same navigation/activity owners outside the large session composition.
    val runtimeOwner: VoiceRuntimeViewModel = hiltViewModel()
    val backendOwner: VoiceBackendViewModel = hiltViewModel()
    val benchmarkOwner: VoiceSpeechBenchmarkViewModel = hiltViewModel(LocalActivity.current as? ViewModelStoreOwner ?: checkNotNull(LocalViewModelStoreOwner.current))
    VoiceChatSessionScreen(
        onEnd,
        model,
        voiceSettings,
        stores,
        entry,
        VoiceChatDestinations(onNavigateToLocalModels, onReviewEvidenceAccess, onProfileSettings, onOpenConversation),
        bottomInteractionContent,
        runtimeOwner,
        backendOwner,
        benchmarkOwner
    )
}

/** Saveable State handles stay shared by the screen's effects and action callbacks. */
internal class VoiceChatSessionSavedState(
    val listeningEntry: VoiceListeningEntry,
    val retainedMessageId: MutableIntState,
    val retainedRunId: MutableState<String>,
    val retainedRevision: MutableIntState,
    val retainedFence: MutableState<Long?>,
    val chatView: MutableState<Boolean>,
    val retainedTranscript: MutableState<String>,
    val retainedTranslationSource: MutableState<String?>,
    val retainedReply: MutableState<String>,
    val retainedReview: MutableState<Boolean>,
    val retainedSubmittedRequestId: MutableState<String?>,
    val retainedMuted: MutableState<Boolean>,
    val listenAfterPermission: MutableState<Boolean>,
    val permissionRequestInFlight: MutableState<Boolean>,
    val captions: MutableState<Boolean>,
    val quickReplies: MutableState<Boolean>,
    val translationTextSize: MutableIntState,
    val bilingualTranslation: MutableState<Boolean>,
    val settingsOpen: MutableState<Boolean>,
    val draft: MutableState<String>,
    val language: MutableState<String>,
    val recognitionBackend: MutableState<VoiceRecognitionBackend>,
    val recognitionModel: MutableState<VoiceRecognitionModel>,
    val recognitionCompute: MutableState<VoiceRecognitionCompute>,
    val recognitionComputeAutomatic: MutableState<Boolean>,
    val recognitionThreads: MutableIntState,
    val kokoroVoice: MutableState<KokoroVoice?>,
    val kokoroThreads: MutableIntState,
    val editBeforeSend: MutableState<Boolean>,
    val spokenReplies: MutableState<Boolean>,
    val buttonSounds: MutableState<Boolean>,
    val rate: MutableFloatState,
    val pause: MutableState<VoicePauseDuration>,
    val performance: MutableState<VoicePerformanceMode>,
    val speakWhileGenerating: MutableState<Boolean>,
    val kokoroBucket: MutableState<MediaPipeKokoroBucket>,
    val incrementalSpeech: MutableState<Boolean>,
    val nativeModelVariant: MutableState<KokoroModelVariant>,
    val preferencesInitialized: MutableState<Boolean>
)

@Composable
private fun rememberVoiceChatSessionState(initialChatView: Boolean, stores: VoiceModelStores): VoiceChatSessionSavedState = VoiceChatSessionSavedState(
    listeningEntry = rememberSaveable(saver = Saver<VoiceListeningEntry, Boolean>(save = { it.consumed }, restore = { VoiceListeningEntry(it) })) {
        VoiceListeningEntry()
    },
    retainedMessageId = rememberSaveable { mutableIntStateOf(0) },
    retainedRunId = rememberSaveable { mutableStateOf("") },
    retainedRevision = rememberSaveable { mutableIntStateOf(-1) },
    retainedFence = rememberSaveable { mutableStateOf<Long?>(null) },
    chatView = rememberSaveable { mutableStateOf(initialChatView) },
    retainedTranscript = rememberSaveable { mutableStateOf("") },
    retainedTranslationSource = rememberSaveable { mutableStateOf<String?>(null) },
    retainedReply = rememberSaveable { mutableStateOf("") },
    retainedReview = rememberSaveable { mutableStateOf(false) },
    retainedSubmittedRequestId = rememberSaveable { mutableStateOf<String?>(null) },
    retainedMuted = rememberSaveable { mutableStateOf(false) },
    listenAfterPermission = rememberSaveable { mutableStateOf(false) },
    permissionRequestInFlight = rememberSaveable { mutableStateOf(false) },
    captions = rememberSaveable { mutableStateOf(true) },
    quickReplies = rememberSaveable { mutableStateOf(true) },
    translationTextSize = rememberSaveable { mutableIntStateOf(36) },
    bilingualTranslation = rememberSaveable { mutableStateOf(true) },
    settingsOpen = rememberSaveable { mutableStateOf(false) },
    draft = rememberSaveable { mutableStateOf("") },
    language = rememberSaveable { mutableStateOf(SpeechLanguages.recognitionDefault()) },
    recognitionBackend = rememberSaveable { mutableStateOf(VoiceRecognitionBackend.LOCAL_MOONSHINE) },
    recognitionModel = rememberSaveable { mutableStateOf(VoiceRecognitionModel.DEFAULT) },
    recognitionCompute = rememberSaveable { mutableStateOf(VoiceRecognitionCompute.CPU) },
    recognitionComputeAutomatic = rememberSaveable { mutableStateOf(true) },
    recognitionThreads = rememberSaveable { mutableIntStateOf(0) },
    kokoroVoice = rememberSaveable { mutableStateOf<KokoroVoice?>(null) },
    kokoroThreads = rememberSaveable { mutableIntStateOf(VoiceCpuSchedulingPolicy.AUTO) },
    editBeforeSend = rememberSaveable { mutableStateOf(false) },
    spokenReplies = rememberSaveable { mutableStateOf(true) },
    buttonSounds = rememberSaveable { mutableStateOf(true) },
    rate = rememberSaveable { androidx.compose.runtime.mutableFloatStateOf(STANDARD_SPEECH_RATE) },
    pause = rememberSaveable { mutableStateOf(VoicePauseDuration.NATURAL) },
    performance = rememberSaveable { mutableStateOf(VoicePerformanceMode.AUTO) },
    speakWhileGenerating = rememberSaveable { mutableStateOf(true) },
    kokoroBucket = rememberSaveable { mutableStateOf(MediaPipeKokoroBucket.AUTO) },
    incrementalSpeech = rememberSaveable { mutableStateOf(true) },
    nativeModelVariant = rememberSaveable { mutableStateOf(stores.kokoroVariant) },
    preferencesInitialized = rememberSaveable { mutableStateOf(false) }
)

internal class VoiceChatSessionTransientState(
    val feedback: VoiceButtonFeedback,
    val profilePreflightReady: MutableState<Boolean>,
    val profilePreflightError: MutableState<String?>,
    val playbackPrimed: MutableState<Boolean>,
    val playbackTick: MutableIntState,
    val translationReplayGeneration: MutableIntState,
    val preferencesApplied: MutableState<Boolean>,
    val permission: MutableState<Boolean>,
    val synthesis: MutableState<VoiceSynthesisPreferences>,
    val replyLanguage: MutableState<String>,
    val replyOutput: MutableState<VoiceLanguageOutput>,
    val portugueseProfile: MutableState<VoicePortugueseProfile>,
    val translationMode: MutableState<Boolean>,
    val translationPair: MutableState<VoiceTranslationPair>,
    val translationSetupNotice: MutableState<String?>,
    val translationFactories: MutableState<VoiceTranslationFactoryCache>,
    val modelChangeRunning: MutableState<Boolean>,
    val modelChangeError: MutableState<String?>,
    val tuning: MutableState<VoiceTuningPreferences>,
    val route: MutableState<String>,
    val routeOpen: MutableState<Boolean>,
    val remaining: MutableIntState
)

@Composable
private fun rememberVoiceChatTransientState(
    context: Context,
    model: ChatViewModel,
    roomId: Int,
    privateRoom: Boolean,
    selectedProfile: PlatformV2?,
    runtime: VoiceRuntime
): VoiceChatSessionTransientState {
    val profilePreflightReady = remember(model, roomId, privateRoom, selectedProfile) { mutableStateOf(false) }
    val profilePreflightError = remember(model, roomId, privateRoom, selectedProfile) { mutableStateOf<String?>(null) }
    val playbackPrimed = remember(runtime) { mutableStateOf(runtime.playback.initialized) }
    val playbackTick = remember(runtime) { mutableIntStateOf(0) }
    val translationReplayGeneration = remember(runtime) { mutableIntStateOf(0) }
    val preferencesApplied = remember(runtime) { mutableStateOf(false) }
    val permission = remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) }
    val synthesis = remember { mutableStateOf(VoiceSynthesisPreferences()) }
    val replyLanguage = remember { mutableStateOf(SpeechLanguages.default.tag) }
    val replyOutput = remember { mutableStateOf(VoiceLanguageOutput.SPOKEN) }
    val portugueseProfile = remember { mutableStateOf(VoicePortugueseProfile()) }
    val translationMode = remember { mutableStateOf(false) }
    val translationPair = remember { mutableStateOf(VoiceTranslationPair()) }
    val translationSetupNotice = remember { mutableStateOf<String?>(null) }
    val translationFactories = remember(runtime) { mutableStateOf(VoiceTranslationFactoryCache()) }
    val feedback = remember(context) { VoiceButtonFeedback(context.applicationContext) }
    val modelChangeRunning = remember { mutableStateOf(false) }
    val modelChangeError = remember { mutableStateOf<String?>(null) }
    val tuning = remember { mutableStateOf(VoiceTuningPreferences()) }
    val route = remember { mutableStateOf(runtime.system.routeName()) }
    val routeOpen = remember { mutableStateOf(false) }
    val remaining = remember { mutableIntStateOf(0) }
    return VoiceChatSessionTransientState(
        feedback = feedback,
        profilePreflightReady = profilePreflightReady,
        profilePreflightError = profilePreflightError,
        playbackPrimed = playbackPrimed,
        playbackTick = playbackTick,
        translationReplayGeneration = translationReplayGeneration,
        preferencesApplied = preferencesApplied,
        permission = permission,
        synthesis = synthesis,
        replyLanguage = replyLanguage,
        replyOutput = replyOutput,
        portugueseProfile = portugueseProfile,
        translationMode = translationMode,
        translationPair = translationPair,
        translationSetupNotice = translationSetupNotice,
        translationFactories = translationFactories,
        modelChangeRunning = modelChangeRunning,
        modelChangeError = modelChangeError,
        tuning = tuning,
        route = route,
        routeOpen = routeOpen,
        remaining = remaining
    )
}

@Composable
private fun VoiceChatSessionScreen(
    onEnd: () -> Unit,
    model: ChatViewModel,
    voiceSettings: VoicePreferencesViewModel,
    stores: VoiceModelStores,
    entry: VoiceChatEntry,
    destinations: VoiceChatDestinations,
    bottomInteractionContent: (@Composable () -> Unit)?,
    runtimeOwner: VoiceRuntimeViewModel,
    backendOwner: VoiceBackendViewModel,
    benchmarkOwner: VoiceSpeechBenchmarkViewModel
) {
    val context = LocalContext.current
    val settingsScope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleObservation = lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val lifecycleState by lifecycleObservation
    val observations = rememberVoiceChatSessionObservations(model, voiceSettings, backendOwner, runtimeOwner)
    val backend by observations.backend
    // A canceled worker can outlive both its settings subtree and its navigation owner.
    val benchmarkOwnership = VoiceSpeechBenchmarkViewModel.audioOwnership
    val benchmarkLease by benchmarkOwnership.collectAsStateWithLifecycle()
    val benchmarkRunning = benchmarkLease != null
    val loaded by observations.loaded
    val roomReady by observations.roomReady
    val admission by observations.admission
    val saveError by observations.saveError
    val features by observations.features
    val chatTools by model.chatToolConfig.collectAsStateWithLifecycle()
    val messages by observations.messages
    val profiles by observations.profiles
    val activeProfiles by observations.activeProfiles
    val room by observations.room
    val chatModels by observations.chatModels
    val savedState = rememberVoiceChatSessionState(entry == VoiceChatEntry.TRANSCRIPT, stores)
    val listeningEntry = savedState.listeningEntry
    var retainedMessageId by savedState.retainedMessageId
    var retainedRunId by savedState.retainedRunId
    var retainedRevision by savedState.retainedRevision
    fun retainMessage(identity: VoiceMessageIdentity) {
        retainedMessageId = identity.messageId
        retainedRunId = identity.runId
        retainedRevision = identity.revision
        savedState.retainedFence.value = model.agentRunsById.value[identity.runId]?.ownershipFence
    }
    fun playbackReceiptOwner(identity: VoiceMessageIdentity): dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackOwner? =
        model.groupedMessages.value.assistantMessages.asSequence().flatten()
            .firstOrNull { it.id == identity.messageId && it.chatId == room.id }
            ?.let { dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackReceipts.owner(it, identity) }
    var chatView by savedState.chatView
    val selectedProfile = activeProfiles.singleOrNull()?.let { uid -> profiles.singleOrNull { it.uid == uid && it.enabled } }
        ?.let { resolvePlatformModel(it, chatModels) }
    val approvals by observations.approvals
    val inputs by observations.inputs
    val consent by observations.consent
    val retainedTranscript by savedState.retainedTranscript
    val retainedTranslationSource by savedState.retainedTranslationSource
    val retainedReply by savedState.retainedReply
    val retainedReview by savedState.retainedReview
    val retainedSubmittedRequestId by savedState.retainedSubmittedRequestId
    val retainedMuted by savedState.retainedMuted
    val speakingNotification by observations.speakingNotification
    val runtime = remember(model, stores, runtimeOwner) {
        runtimeOwner.acquire(model, stores) { session ->
            session.restore(retainedTranscript, retainedReply, retainedReview, pending = false, pendingRequestId = retainedSubmittedRequestId, translationSource = retainedTranslationSource)
            if (retainedMuted) session.mute()
        }
    }
    val transientState = rememberVoiceChatTransientState(context, model, room.id, room.privacyModeLocked || room.privacyModeEnabled, selectedProfile, runtime)
    var profilePreflightReady by transientState.profilePreflightReady
    var profilePreflightError by transientState.profilePreflightError
    val systemAudio = runtime.system
    val localRecognition = runtime.recognition
    val runtimeObservations = rememberVoiceChatRuntimeObservations(runtime, stores)
    val recognitionEvidence by runtimeObservations.recognitionEvidence
    val kokoroOutput = runtime.kokoro
    val audio = runtime.audio
    val playbackHasMeter by runtimeObservations.playbackHasMeter
    val session = runtime.session
    SideEffect { session.holdAudio(benchmarkOwnership.value != null) }
    val tuningConfiguration = runtime.tuningConfiguration
    val playback = runtime.playback
    var playbackPrimed by transientState.playbackPrimed
    var translationReplayGeneration by transientState.translationReplayGeneration
    var activeMessage by runtime.activeMessage
    var manualMessage by runtime.manualMessage
    var refreshMutedBaseline by runtime.refreshMutedBaseline
    val voiceReady = loaded && roomReady && backend.loaded && playbackPrimed && selectedProfile != null && profilePreflightReady
    val kokoroModel by runtimeObservations.kokoroModel
    val state by runtimeObservations.state
    VoiceRetainedSessionStateEffect(savedState, state)
    val enabled = features.isToolPluginEnabled(ToolPluginId.VOICE_CHAT)
    val setupPlans by observations.setupPlans
    var preferencesApplied by transientState.preferencesApplied
    val enabledForCallbacks = rememberUpdatedState(enabled && loaded && roomReady && backend.loaded)
    val currentEnabled by enabledForCallbacks
    val readinessForCallbacks = rememberUpdatedState(preferencesApplied)
    val currentReadyForNewWork by readinessForCallbacks
    var permission by transientState.permission
    var listenAfterPermission by savedState.listenAfterPermission
    var permissionRequestInFlight by savedState.permissionRequestInFlight
    fun cancelListeningIntent() {
        translationReplayGeneration++
        listeningEntry.cancel()
        listenAfterPermission = false
        session.stopAutomaticListening()
    }
    var captions by savedState.captions
    var quickReplies by savedState.quickReplies
    var translationTextSize by savedState.translationTextSize
    var bilingualTranslation by savedState.bilingualTranslation
    var settingsOpen by savedState.settingsOpen
    var draft by savedState.draft
    var language by savedState.language
    var recognitionBackend by savedState.recognitionBackend
    var recognitionModel by savedState.recognitionModel
    var recognitionCompute by savedState.recognitionCompute
    var recognitionComputeAutomatic by savedState.recognitionComputeAutomatic
    var recognitionThreads by savedState.recognitionThreads
    val recognitionConfiguration = VoiceRecognitionConfiguration(recognitionModel, recognitionCompute, recognitionThreads, recognitionComputeAutomatic).supported()
    val recognitionStore = remember(stores, recognitionConfiguration) { stores.recognition.store(recognitionConfiguration) }
    val localModelObservation = recognitionStore.state.collectAsStateWithLifecycle()
    val localModel by localModelObservation
    LaunchedEffect(recognitionStore) { recognitionStore.refresh(forceVerification = false) }
    var synthesis by transientState.synthesis
    var replyLanguage by transientState.replyLanguage
    var replyOutput by transientState.replyOutput
    var portugueseProfile by transientState.portugueseProfile
    fun activeSpeechProfile() = backend.synthesisProfile(synthesis)
    fun ordinaryCanSpeak() = voiceReplyCanSpeak(replyLanguage, replyOutput, activeSpeechProfile())
    fun replyAvailabilityNotice() = if (replyLanguage == "pt-PT" && backend.backend == VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU) {
        if (replyOutput == VoiceLanguageOutput.SPOKEN && !backend.translationModelReady("pt-PT", PocketPortugal.VOICE)) "Download Pocket Multilingual voices in Language settings to hear Tugão." else null
    } else {
        portuguesePackNotice(replyLanguage, replyOutput, backend.portugueseModel?.status)
            ?: voiceReplyAvailabilityNotice(replyLanguage, replyOutput, activeSpeechProfile())
    }
    var translationMode by transientState.translationMode
    var translationPair by transientState.translationPair
    val portugueseSettingsVoice = portugueseSettingsVoiceId(translationMode, translationPair, backendOwner.selectedPortugueseVoiceId())
    val portugueseSettingsModel = backend.portugueseModelForVoice(portugueseSettingsVoice)
    val portugueseReplayPackReady = portugueseReplayPackAvailable(backend.portugueseModels, backend.portugueseModel)
    var translationSetupNotice by transientState.translationSetupNotice
    var translationFactories by transientState.translationFactories
    var translationOutput by runtime.translationOutput
    var portugueseOutput by runtime.portugueseOutput
    val translationModel = backend.streamingModels[MediaPipeSpeechEngine.POCKET_MULTILINGUAL]
    val portuguesePlaybackNeeded = replyLanguage == "pt-PT" ||
        "pt-PT" in listOf(translationPair.baseLanguage, translationPair.translationLanguage) ||
        messages.userMessages.any { message -> message.timeline.any { it.voiceResponsePolicy?.targetLanguageTag == "pt-PT" } }
    LaunchedEffect(preferencesApplied, portuguesePlaybackNeeded) {
        if (preferencesApplied && portuguesePlaybackNeeded) {
            backendOwner.refreshPortugueseModel()
        }
    }
    val translationRecognitionConfiguration = if (recognitionBackend == VoiceRecognitionBackend.LOCAL_MOONSHINE && recognitionModel == VoiceRecognitionModel.NEMOTRON_3_5 && !recognitionComputeAutomatic) {
        recognitionConfiguration
    } else {
        setupPlans?.get(VoiceSetupPreset.MULTILINGUAL)?.recognition
    }
    val translationRecognitionStore = remember(stores, translationRecognitionConfiguration) { translationRecognitionConfiguration?.let(stores.recognition::store) }
    val translationRecognitionModel = translationRecognitionStore?.state?.collectAsStateWithLifecycle()?.value
    LaunchedEffect(translationRecognitionStore, translationMode) {
        if (translationMode) translationRecognitionStore?.refresh(forceVerification = false)
    }
    fun outputSelection() = selectVoicePlayback(backend.factory, activeSpeechProfile(), translationOutput, replyLanguage, replyOutput, portugueseOutput)
    fun outputSpeechProfile() = outputSelection().profile
    fun acceptedPortugueseSettings(policy: VoiceResponsePolicy): VoicePortuguesePlayback? {
        val target = translationOutput?.target?.takeIf { translationMode }
        return if (target != null) {
            VoicePortuguesePlayback.capture(policy, target.voiceId, target.output, target.portugueseProfile, target.sourceLanguage)
        } else if (!translationMode) {
            VoicePortuguesePlayback.capture(policy, if (backend.backend == VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU) PocketPortugal.VOICE else backendOwner.selectedPortugueseVoiceId(), replyOutput, portugueseProfile)
        } else {
            null
        }
    }
    fun captureLanguage() = if (translationMode) translationPair.sourceLanguage ?: translationPair.baseLanguage else language
    fun captureLanguages() = if (translationMode && translationPair.sourceLanguage == null && !translationPair.requiresExplicitSource) listOf(translationPair.baseLanguage, translationPair.translationLanguage) else emptyList()
    fun captureBackend() = if (translationMode) {
        if (translationPair.requiresExplicitSource && translationPair.sourceLanguage == null) {
            recognitionBackend
        } else {
            SpeechLanguages.translationRecognitionBackend(translationPair.sourceLanguage, recognitionBackend, recognitionModel, captureLanguages())
        }
    } else {
        SpeechLanguages.recognitionBackend(language, recognitionBackend, recognitionModel)
    }
    val translationPreparationFactory = selectTranslationPreparationFactory(
        translationMode,
        translationPair,
        translationFactories,
        translationOutput,
        state.phase,
        activeMessage != null || manualMessage || state.awaitingReply
    )
    val selectedOutputFactory = translationPreparationFactory ?: outputSelection().factory
    VoiceOutputConfigurationEffect(preferencesApplied, kokoroOutput, selectedOutputFactory)
    var kokoroVoice by savedState.kokoroVoice
    var kokoroThreads by savedState.kokoroThreads
    var editBeforeSend by savedState.editBeforeSend
    var spokenReplies by savedState.spokenReplies
    var buttonSounds by savedState.buttonSounds
    val feedback = transientState.feedback
    VoiceChatFeedbackEffects(runtime, savedState, transientState)
    var rate by savedState.rate
    var pause by savedState.pause
    var performance by savedState.performance
    var speakWhileGenerating by savedState.speakWhileGenerating
    var kokoroBucket by savedState.kokoroBucket
    var incrementalSpeech by savedState.incrementalSpeech
    var nativeModelVariant by savedState.nativeModelVariant
    var modelChangeRunning by transientState.modelChangeRunning
    var modelChangeError by transientState.modelChangeError
    var tuning by transientState.tuning
    VoiceChatProfilePreflightEffect(model, observations, selectedProfile, lifecycleObservation, enabled, savedState, transientState)
    VoiceChatRestorePreferencesEffect(
        model = model,
        backendOwner = backendOwner,
        runtime = runtime,
        observations = observations,
        savedState = savedState,
        transientState = transientState,
        captureBackend = ::captureBackend,
        captureLanguage = ::captureLanguage,
        captureLanguages = ::captureLanguages,
        outputSelection = ::outputSelection,
        acceptedPortugueseSettings = ::acceptedPortugueseSettings
    )
    val recognitionReady = if (translationMode && translationPair.requiresExplicitSource && translationPair.sourceLanguage == null) {
        false
    } else if (captureBackend() == VoiceRecognitionBackend.LOCAL_MOONSHINE) {
        localModel.status == LocalVoiceModelStatus.READY &&
            if (captureLanguages().isEmpty()) {
                recognitionModel.supportsLanguage(captureLanguage())
            } else {
                recognitionModel.supportsAutomaticLanguages(captureLanguages())
            }
    } else {
        remember(context, lifecycleState) { android.speech.SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }
    }
    fun applyAudioConfiguration() {
        val onlineAllowed = false
        // A setup click can change the selected model before Compose recomposes this screen.
        val captureConfiguration = VoiceRecognitionConfiguration(recognitionModel, recognitionCompute, recognitionThreads, recognitionComputeAutomatic).supported()
        if (
            audio.recognitionBackend != captureBackend() ||
            localRecognition.configuration != captureConfiguration ||
            localRecognition.languageTag != captureLanguage() ||
            localRecognition.automaticLanguages != captureLanguages() ||
            systemAudio.languageTag != captureLanguage() ||
            systemAudio.translationLanguages != captureLanguages() ||
            systemAudio.allowOnlineSpeech != onlineAllowed
        ) {
            session.recognitionConfigurationChanged()
        }
        val output = outputSelection()
        audio.synthesisSupported = output.canSpeak && (translationOutput != null || portugueseOutput != null || backend.backend.forSynthesis(synthesis) == backend.backend)
        audio.requireLocalOutput = output.requireLocalOutput
        // A missing voice silences this reply through beginMessage(readAloud=false).
        // It must not cancel the accepted turn or the user's continuous-listening intent.
        if (!manualMessage && session.states.value.speaker != (spokenReplies && output.canSpeak) && (spokenReplies && output.canSpeak || !session.states.value.awaitingReply)) session.speaker()
        audio.recognitionBackend = captureBackend()
        localRecognition.configure(captureConfiguration)
        localRecognition.languageTag = captureLanguage()
        localRecognition.automaticLanguages = captureLanguages()
        systemAudio.translationLanguages = captureLanguages()
        systemAudio.translationListening = translationMode
        tuningConfiguration.apply(tuning, outputSpeechProfile().dictionaryLanguage, java.util.Locale.forLanguageTag(captureLanguage()).language)
        audio.translationSensitivity = translationMode
        audio.listeningStyle = if (translationMode) dev.chungjungsoo.gptmobile.data.voice.VoiceListeningStyle.THOUGHTFUL else tuning.listeningStyle
        systemAudio.synthesisLanguageTag = outputSpeechProfile().tag
        model.voiceReplyPolicy = translationOutput?.target?.responsePolicy?.takeIf { translationMode }
            ?: VoiceResponsePolicy.forLanguage(replyLanguage, translationMode, portugueseProfile)
        model.voicePortuguesePlayback = acceptedPortugueseSettings(model.voiceReplyPolicy)
        systemAudio.languageTag = captureLanguage()
        systemAudio.allowOnlineSpeech = onlineAllowed
        systemAudio.speechRate = translationPair.rateFor(translationOutput?.target?.targetLanguage, rate)
        audio.kokoroVoice = if (translationOutput != null && output.canSpeak) kokoroVoice ?: KokoroVoice.HEART else portuguesePlaybackToken(kokoroVoice, output.factory)
        kokoroOutput?.configureThreads(kokoroThreads)
        kokoroOutput?.configurePacing(pause, performance)
        kokoroOutput?.configureCaptionAlignment(captions)
        session.performanceMode = performance
        session.speakWhileGenerating = speakWhileGenerating
        session.preferNaturalSpeechPhrases = output.factory.selectedBackend == VoiceSpeechBackend.PORTUGUESE_CPU
        // Never send a dictated fragment separately from its typed context.
        runtime.separateDraft = chatView || translationMode
        session.editBeforeSend = editBeforeSend || chatView && !translationMode
        session.translationOnly = translationMode
    }
    fun translationFactorySettings() = VoiceTranslationFactorySettings(rate, kokoroBucket, incrementalSpeech, portugueseProfile)
    fun changeSpeechSettings(nextRate: Float = rate, nextBucket: MediaPipeKokoroBucket = kokoroBucket, nextIncremental: Boolean = incrementalSpeech) {
        audio.stop()
        val next = VoiceTranslationFactorySettings(nextRate, nextBucket, nextIncremental, portugueseProfile)
        val previous = translationFactorySettings()
        translationOutput = translationPlaybackAfterSettingsChange(translationOutput, previous, next)
        if (previous != next) portugueseOutput = null
        translationFactories = translationFactories.afterSettingsChange(previous, next)
        rate = next.rate
        kokoroBucket = next.bucket
        incrementalSpeech = next.incrementalInput
        backendOwner.configureSpeech(kokoroVoice, rate, kokoroBucket, incrementalSpeech, nativeModelVariant, synthesis)
    }
    fun translationVoiceKey(target: VoiceTranslationTarget) = voiceTranslationFactoryKey(target)
    fun applyTranslationOutput(target: VoiceTranslationTarget, factory: VoicePhraseEngineFactory?) {
        portugueseOutput = null
        translationOutput = VoiceTranslationPlayback(target, factory)
        translationSetupNotice = translationVoiceRecoveryNotice(target, spokenReplies, factory)
        // Configure the destination before any translated phrase can open an audio stream.
        val output = outputSelection()
        audio.kokoroVoice = kokoroVoice ?: KokoroVoice.HEART.takeIf { output.canSpeak }
        kokoroOutput?.configureEngine(output.factory)
        val canSpeak = output.canSpeak
        session.preferNaturalSpeechPhrases = output.factory.selectedBackend == VoiceSpeechBackend.PORTUGUESE_CPU
        if (!canSpeak) kokoroOutput?.cancelPrewarm()
        audio.synthesisSupported = canSpeak
        if (session.states.value.speaker != (spokenReplies && canSpeak) && (spokenReplies && canSpeak || !session.states.value.awaitingReply)) session.speaker()
        // A different system voice cannot fulfill this turn's selected language/voice pair.
        audio.requireLocalOutput = true
        systemAudio.speechRate = translationPair.rateFor(target.targetLanguage, rate)
        systemAudio.synthesisLanguageTag = target.targetLanguage
        VoiceReplyLanguages.forVoice(target.voiceId)?.let { tuningConfiguration.apply(tuning, it.dictionaryLanguage, java.util.Locale.forLanguageTag(target.sourceLanguage).language) }
    }
    fun applyPortugueseOutput(accepted: VoicePortuguesePlayback?, factory: VoicePhraseEngineFactory?) {
        translationOutput = null
        portugueseOutput = VoicePortuguesePlaybackOutput(accepted, factory)
        applyAudioConfiguration()
        kokoroOutput?.configureEngine(outputSelection().factory)
    }
    fun acceptedPortuguesePlayback(identity: VoiceMessageIdentity): VoicePortuguesePlayback? {
        val run = model.agentRunsById.value[identity.runId] ?: return null
        if (run.chatId != room.id || run.assistantMessageId != identity.messageId) return null
        val source = model.groupedMessages.value.userMessages.firstOrNull { it.id == run.userMessageId && it.chatId == run.chatId } ?: return null
        val notice = source.timeline.lastOrNull { it.voiceResponsePolicy != null } ?: return null
        return notice.voicePortuguesePlayback?.validated(notice.voiceResponsePolicy)
    }
    fun acceptedVoicePolicy(identity: VoiceMessageIdentity): VoiceResponsePolicy? {
        if (identity.runId.isBlank()) return VoiceResponsePolicy.CONVERSATIONAL
        val run = model.agentRunsById.value[identity.runId] ?: return null
        if (run.chatId != room.id || run.assistantMessageId != identity.messageId) return null
        val source = model.groupedMessages.value.userMessages.firstOrNull { it.id == run.userMessageId && it.chatId == run.chatId } ?: return null
        return source.timeline.lastOrNull { it.voiceResponsePolicy != null }?.voiceResponsePolicy ?: VoiceResponsePolicy.CONVERSATIONAL
    }
    val translationPlaybackNeeded = translationMode ||
        translationOutput != null ||
        messages.userMessages.any { message ->
            message.timeline.any { it.voiceResponsePolicy?.translationOnly == true }
        }
    VoiceChatTranslationPreparationEffects(backendOwner, observations, savedState, transientState, translationPlaybackNeeded)
    VoiceChatDraftPreparationEffect(
        model = model,
        runtimeOwner = runtimeOwner,
        backendOwner = backendOwner,
        runtime = runtime,
        settingsScope = settingsScope,
        savedState = savedState,
        transientState = transientState,
        applyTranslationOutput = ::applyTranslationOutput,
        acceptedPortugueseSettings = ::acceptedPortugueseSettings,
        applyAudioConfiguration = ::applyAudioConfiguration
    )
    SideEffect {
        if (preferencesApplied) applyAudioConfiguration()
    }
    LaunchedEffect(preferencesApplied, kokoroVoice, rate, kokoroBucket, incrementalSpeech, nativeModelVariant, synthesis) {
        if (preferencesApplied) backendOwner.configureSpeech(kokoroVoice, rate, kokoroBucket, incrementalSpeech, nativeModelVariant, synthesis)
    }
    var route by transientState.route
    var routeOpen by transientState.routeOpen
    var remaining by transientState.remaining
    VoiceChatRouteAndRetryEffects(runtime, runtimeObservations, savedState, transientState, lifecycleObservation)
    val voiceScreenActive = enabled && lifecycleState == Lifecycle.State.RESUMED && !settingsOpen && !routeOpen && !benchmarkRunning
    val foregroundVoice = voiceScreenActive && roomReady
    val automaticListeningReady = foregroundVoice && voiceReady && preferencesApplied && recognitionReady && approvals.isEmpty() && inputs.isEmpty() && consent == null
    SideEffect {
        session.automaticListeningAvailable = {
            val allowContinuation = if (translationMode) translationPair.handsFree && translationPair.sourceLanguage == null && !translationPair.requiresExplicitSource else !chatView
            allowContinuation && automaticListeningReady && !runtimeOwner.background.playingElsewhere(runtime)
        }
        if (chatView || translationMode || settingsOpen || routeOpen) listeningEntry.cancel()
    }
    VoiceChatReadinessEffects(model, voiceSettings, runtimeOwner, runtime, observations, runtimeObservations, selectedProfile, foregroundVoice, savedState, transientState)
    VoiceChatSpeechPreparationEffects(
        runtime = runtime,
        observations = observations,
        runtimeObservations = runtimeObservations,
        localModelObservation = localModelObservation,
        voiceScreenActive = voiceScreenActive,
        enabled = enabled,
        selectedProfile = selectedProfile,
        voiceReady = voiceReady,
        recognitionReady = recognitionReady,
        recognitionConfiguration = recognitionConfiguration,
        translationPreparationFactory = translationPreparationFactory,
        selectedOutputFactory = selectedOutputFactory,
        savedState = savedState,
        transientState = transientState,
        outputSelection = ::outputSelection,
        captureLanguage = ::captureLanguage,
        captureLanguages = ::captureLanguages,
        captureBackend = ::captureBackend
    )
    val permissionRequest = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permissionRequestInFlight = false
        permission = granted
        session.access(currentEnabled, granted, lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED), readyForNewWork = currentReadyForNewWork)
        if (!granted) {
            listenAfterPermission = false
            session.permissionDenied()
        }
    }
    fun listen() {
        translationReplayGeneration++
        listeningEntry.cancel()
        session.holdAudio(benchmarkOwnership.value != null)
        if (benchmarkOwnership.value != null || !enabled || !voiceReady || !preferencesApplied || !recognitionReady && !state.hasDraft) return
        if (runtimeOwner.background.playingElsewhere(runtime)) {
            runtimeOwner.background.stopCurrent()
        }
        portugueseOutput = null
        if (!translationMode) translationOutput = null
        applyAudioConfiguration()
        permission = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        session.access(currentEnabled, permission, lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED), readyForNewWork = currentReadyForNewWork)
        if (permission) {
            session.listenForConversation()
            if (translationMode && (!translationPair.handsFree || translationPair.sourceLanguage != null) || chatView && !translationMode) {
                session.stopAutomaticListening()
            }
        } else {
            listenAfterPermission = true
            permissionRequestInFlight = true
            permissionRequest.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    fun savePreferences() {
        voiceSettings.save((voiceSettings.preferences.value ?: VoicePreferences()).copy(language = language, recognitionBackend = recognitionBackend, recognitionModel = recognitionModel, recognitionCompute = recognitionCompute, recognitionComputeAutomatic = recognitionComputeAutomatic, recognitionThreads = recognitionThreads, synthesis = synthesis, replyLanguage = replyLanguage, replyOutput = replyOutput, replyLanguageExplicit = true, portugueseProfile = portugueseProfile, translationMode = translationMode, translationPair = translationPair, captions = captions, quickReplies = quickReplies, translationTextSize = translationTextSize, bilingualTranslation = bilingualTranslation, review = editBeforeSend, rate = rate, kokoroVoice = kokoroVoice, spokenReplies = if (translationMode) voiceSettings.preferences.value?.spokenReplies ?: true else spokenReplies, kokoroThreads = kokoroThreads, buttonSounds = buttonSounds, pause = pause, performance = performance, speakWhileGenerating = speakWhileGenerating, kokoroBucket = kokoroBucket, incrementalSpeech = incrementalSpeech, nativeModelVariant = nativeModelVariant, tuning = tuning))
    }
    fun useLocalTranslationRecognition() {
        if (!preferencesApplied || !translationMode) return
        val selectedConfiguration = translationRecognitionConfiguration ?: return
        val reviewing = session.state.phase == VoicePhase.REVIEWING && session.state.hasDraft
        cancelListeningIntent()
        session.recognitionConfigurationChanged()
        val owner = session.playbackPreparationOwner() ?: return
        val ticket = translationReplayGeneration
        settingsScope.launch {
            completeVoiceRecognitionSelection(
                resolve = { selectedConfiguration.compute },
                current = {
                    ticket == translationReplayGeneration &&
                        session.ownsPlaybackPreparation(owner) &&
                        translationMode &&
                        lifecycle.currentState == Lifecycle.State.RESUMED &&
                        benchmarkOwnership.value == null
                }
            ) { selectedCompute ->
                recognitionBackend = VoiceRecognitionBackend.LOCAL_MOONSHINE
                recognitionModel = VoiceRecognitionModel.NEMOTRON_3_5
                recognitionCompute = selectedCompute
                recognitionComputeAutomatic = selectedConfiguration.automaticCompute
                applyAudioConfiguration()
                savePreferences()
                if (translationRecognitionModel?.status != LocalVoiceModelStatus.READY) {
                    voiceSettings.installRecognitionModel(selectedConfiguration)
                }
                if (reviewing) session.resume()
            }
        }
    }
    fun changeSynthesis(selected: VoiceSynthesisPreferences) {
        if (synthesis == selected) return
        audio.stop()
        synthesis = selected
        kokoroVoice = selected.nativeVoice(kokoroVoice)
        applyAudioConfiguration()
        backendOwner.configureSpeech(kokoroVoice, rate, synthesis = selected)
        savePreferences()
    }
    fun changeReplyLanguage(tag: String) {
        val selected = VoiceReplyLanguages.canonicalLanguage(tag) ?: return
        val reviewing = session.state.phase == VoicePhase.REVIEWING && session.state.hasDraft
        cancelListeningIntent()
        session.pause("reply_language_changed")
        replyLanguage = selected
        replyOutput = VoiceLanguageOutput.defaultForLanguage(selected)
        translationOutput = null
        portugueseOutput = null
        backend.selectReplyLanguage(selected, synthesis, backendOwner::selectStreamingVoice, ::changeSynthesis, backendOwner::selectBackend)
        applyAudioConfiguration()
        if (reviewing) session.resume()
        savePreferences()
    }
    fun changePortugueseProfile(selected: VoicePortugueseProfile) {
        val reviewing = session.state.phase == VoicePhase.REVIEWING && session.state.hasDraft
        cancelListeningIntent()
        session.pause("portuguese_region_changed")
        portugueseProfile = selected.normalized()
        backendOwner.configurePortuguese(portugueseProfile)
        translationFactories = translationFactories.afterSettingsChange(translationFactorySettings().copy(portugueseProfile = translationPair.portugueseProfile), translationFactorySettings())
        tuning = tuning.copy(pronunciationLocales = tuning.pronunciationLocales + ("pt" to if (portugueseProfile.region == VoicePortugueseRegion.AZORES) VoicePronunciationLocales.AZORES else "pt-PT"))
        translationPair = translationPair.copy(portugueseProfile = portugueseProfile).normalized()
        translationOutput = null
        portugueseOutput = null
        applyAudioConfiguration()
        if (reviewing) session.resume()
        savePreferences()
    }
    fun previewSpeech(selected: KokoroVoice, report: (String?) -> Unit) {
        cancelListeningIntent()
        audio.stop()
        translationOutput = null
        portugueseOutput = null
        backendOwner.configureSpeech(selected, rate, synthesis = synthesis)
        val selectedBackend = backendOwner.state.value
        if (!selectedBackend.loaded) {
            report("Speech settings are updating. Try the preview again shortly.")
        } else if (kokoroOutput == null) {
            report("Speech playback is unavailable on this device.")
        } else {
            report(null)
            kokoroOutput.configureEngine(selectedBackend.factory)
            playKokoroPreview(kokoroOutput, selected, ::applyAudioConfiguration, selectedBackend.synthesisProfile(synthesis).preview) { message, _ -> report(message) }
        }
    }
    fun setSpokenReplies(value: Boolean) {
        if (translationMode) translationPair = translationPair.copy(readAloud = value)
        spokenReplies = value
        if (!value) session.revokeTextOnlyContinuation()
        if (session.states.value.speaker != (value && outputSelection().canSpeak)) session.speaker()
        savePreferences()
    }
    fun end() {
        cancelListeningIntent()
        if (preferencesApplied) savePreferences()
        session.close()
        model.cancelActiveRuns()
        onEnd()
    }
    fun leaveTranscript() {
        cancelListeningIntent()
        if (preferencesApplied) savePreferences()
        if (room.isTemporary || session.playbackTransport.value.paused || !runtimeOwner.background.owns(runtime)) session.close()
        model.leaveConversation(onEnd)
    }
    fun pauseCapture() {
        cancelListeningIntent()
        if (state.phase in setOf(VoicePhase.STARTING, VoicePhase.LISTENING, VoicePhase.FINALIZING)) session.pause("transcript_opened")
    }
    fun selectAudioRoute(id: Int) {
        cancelListeningIntent()
        session.pause("audio_route_changed")
        audio.changeRoute({ systemAudio.selectRoute(id) }) { selected ->
            if (selected) {
                route = systemAudio.routeName()
            } else {
                session.fail(
                    "The audio route is unavailable or microphone cleanup is still finishing. Try selecting it again.",
                    "VOICE_AUDIO_ROUTE_FAILED",
                    reportFailure = false
                )
            }
        }
    }
    fun openChat() {
        if (preferencesApplied) savePreferences()
        // A draft checkpointed by the voice-only surface is already in the editor.
        val checkpointed = session.state.hasDraft && session.state.transcript == model.question.text.toString()
        runtime.separateDraft = true
        pauseCapture()
        if (checkpointed && session.state.submittedDraftRequestId == null) session.discardDraft()
        chatView = true
    }
    val reviewStudio = rememberUpdatedState<(String) -> Boolean> { prompt ->
        val review = !translationMode && preferencesApplied && model.prepareSpokenStudio(prompt)
        if (review) openChat()
        review
    }
    androidx.compose.runtime.DisposableEffect(session, model) {
        val handler: (String) -> Boolean = { reviewStudio.value(it) }
        session.reviewStudio = handler
        onDispose { if (session.reviewStudio === handler) session.reviewStudio = null }
    }
    fun closeSettings() {
        cancelListeningIntent()
        benchmarkOwner.cancel()
        audio.stop()
        savePreferences()
        settingsOpen = false
    }
    fun goBack() {
        if (settingsOpen) {
            closeSettings()
        } else if (entry.shouldEndOnBack(chatView, runtimeOwner.background.owns(runtime))) {
            end()
        } else {
            leaveTranscript()
        }
    }
    BackHandler(onBack = ::goBack)
    VoiceChatForegroundEffects(
        model = model,
        runtimeOwner = runtimeOwner,
        benchmarkOwner = benchmarkOwner,
        runtime = runtime,
        observations = observations,
        runtimeObservations = runtimeObservations,
        savedState = savedState,
        transientState = transientState,
        lifecycle = lifecycle,
        lifecycleObservation = lifecycleObservation,
        enabledForCallbacks = enabledForCallbacks,
        readinessForCallbacks = readinessForCallbacks,
        voiceReady = voiceReady,
        recognitionReady = recognitionReady,
        benchmarkRunning = benchmarkRunning,
        entry = entry,
        automaticListeningReady = automaticListeningReady && !translationMode,
        listen = ::listen,
        cancelListeningIntent = ::cancelListeningIntent
    )
    VoiceChatReplyPlaybackEffect(
        model = model,
        runtimeOwner = runtimeOwner,
        backendOwner = backendOwner,
        runtime = runtime,
        observations = observations,
        runtimeObservations = runtimeObservations,
        savedState = savedState,
        transientState = transientState,
        lifecycle = lifecycle,
        lifecycleObservation = lifecycleObservation,
        selectedProfile = selectedProfile,
        foregroundVoice = foregroundVoice,
        voiceReady = voiceReady,
        enabledForCallbacks = enabledForCallbacks,
        benchmarkRunning = benchmarkRunning,
        ordinaryCanSpeak = ::ordinaryCanSpeak,
        outputSelection = ::outputSelection,
        applyAudioConfiguration = ::applyAudioConfiguration,
        applyTranslationOutput = ::applyTranslationOutput,
        applyPortugueseOutput = ::applyPortugueseOutput,
        acceptedVoicePolicy = ::acceptedVoicePolicy,
        acceptedPortuguesePlayback = ::acceptedPortuguesePlayback,
        playbackReceiptOwner = ::playbackReceiptOwner,
        retainMessage = ::retainMessage
    )
    val waitingApproval = approvals.isNotEmpty() || inputs.isNotEmpty() || consent != null
    val profileName = profiles.firstOrNull { it.uid in activeProfiles }?.let { it.name.ifBlank { it.model } } ?: "Your AI profile"
    val status = voiceChatSessionStatus(
        enabled,
        state,
        profilePreflightError != null,
        voiceReady,
        preferencesApplied,
        waitingApproval,
        recognitionReady,
        translationMode,
        remaining,
        admission?.stage
    )
    fun stopMessage() {
        translationReplayGeneration++
        session.stopSpeaking()
        activeMessage = null
    }
    fun toggleMicrophone() {
        session.holdAudio(benchmarkOwnership.value != null)
        if (benchmarkOwnership.value != null) return
        when (session.state.microphoneAction) {
            VoiceMicrophoneAction.LISTEN -> listen()
            VoiceMicrophoneAction.FINISH_CAPTURE -> session.finishListening()
            VoiceMicrophoneAction.STOP -> {
                translationReplayGeneration++
                cancelListeningIntent()
                session.stopVoiceOwner(manualMessage, playback.active?.identity?.runId, model::discardVoiceProposal, model::stopVoiceTurn)
                playback.finish()
                activeMessage = null
                manualMessage = false
                session.stopTurn()
                if (buttonSounds) feedback.stop()
            }
        }
    }
    fun readResponse(identity: VoiceMessageIdentity, text: String, includeDetails: Boolean = false) {
        session.holdAudio(benchmarkOwnership.value != null)
        if (benchmarkOwnership.value != null || text.isBlank() || !preferencesApplied) return
        pauseCapture()
        session.access(currentEnabled, permission, lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED), readyForNewWork = currentReadyForNewWork)
        fun begin() {
            if (session.beginMessage(identity.key, manual = true, diagnosticRunId = identity.runId.ifBlank { identity.key }, includeDetails = includeDetails, playbackOwner = playbackReceiptOwner(identity))) {
                playback.manual(identity)
                manualMessage = true
                activeMessage = identity
                retainMessage(identity)
                session.reply(identity.key, text)
            }
        }
        val acceptedPolicy = acceptedVoicePolicy(identity)
        val selection = selectTranslationPlayback(acceptedPolicy, translationPair, translationOutput?.target, acceptedPortuguesePlayback(identity))
        if (selection == VoiceTranslationPlaybackSelection.MissingPolicy) {
            session.fail("The saved reply's language is still unavailable. Wait for the conversation to finish loading before replaying.", reportFailure = false)
            return
        }
        if (selection == VoiceTranslationPlaybackSelection.IncompatiblePair) {
            session.fail("This saved reply uses a language outside the selected translation pair. Select its language in Translation languages before replaying.", reportFailure = false)
            return
        }
        if (selection is VoiceTranslationPlaybackSelection.Translated) {
            val target = selection.target
            if (!target.canSpeak) {
                session.fail("This translation was saved as text-only or without a known voice. Choose spoken output for future ${voiceReplyLanguageLabel(target.targetLanguage, target.portugueseProfile)} translations.", reportFailure = false)
                return
            }
            session.pause("translation_replay_preparing")
            val owner = session.playbackPreparationOwner() ?: return
            val ticket = ++translationReplayGeneration
            settingsScope.launch {
                try {
                    val factory = translationOutput?.takeIf { it.target == target }?.factory?.takeIf { it.isReady() }
                        ?: translationFactories[translationVoiceKey(target)]?.takeIf { it.isReady() }
                        ?: backendOwner.translationFactory(target.targetLanguage, target.voiceId, target.portugueseProfile, translationPair.rateFor(target.targetLanguage, rate))
                    currentCoroutineContext().ensureActive()
                    if (ticket != translationReplayGeneration || !session.ownsPlaybackPreparation(owner) || lifecycle.currentState != Lifecycle.State.RESUMED || settingsOpen || routeOpen || benchmarkOwnership.value != null) return@launch
                    applyTranslationOutput(target, factory)
                    begin()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (ticket == translationReplayGeneration && session.ownsPlaybackPreparation(owner)) {
                        session.fail("Install the voice pack for this language in Language settings to replay this translation.", reportFailure = false)
                    }
                }
            }
        } else if (acceptedPolicy?.targetLanguageTag == "pt-PT") {
            val accepted = acceptedPortuguesePlayback(identity)
            if (accepted == null || !accepted.canSpeak) {
                session.fail("This reply was saved without a spoken Portuguese voice. Its original text-only or unknown voice choice is preserved.", reportFailure = false)
                return
            }
            session.pause("portuguese_replay_preparing")
            val owner = session.playbackPreparationOwner() ?: return
            val ticket = ++translationReplayGeneration
            settingsScope.launch {
                try {
                    val factory = portugueseOutput?.takeIf { it.accepted == accepted }?.factory?.takeIf { it.isReady() }
                        ?: backendOwner.translationFactory("pt-PT", accepted.voiceId, accepted.profile)
                    currentCoroutineContext().ensureActive()
                    if (ticket != translationReplayGeneration || !session.ownsPlaybackPreparation(owner) || lifecycle.currentState != Lifecycle.State.RESUMED || settingsOpen || routeOpen || benchmarkOwnership.value != null) return@launch
                    applyPortugueseOutput(accepted, factory)
                    begin()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (ticket == translationReplayGeneration && session.ownsPlaybackPreparation(owner)) {
                        session.fail("Install the Portuguese (Portugal) voice pack in Language settings to replay this reply.", reportFailure = false)
                    }
                }
            }
        } else {
            val savedLanguage = acceptedPolicy?.targetLanguageTag ?: replyLanguage
            if (!ordinaryCanSpeak() || !voiceReplyCanSpeak(savedLanguage, VoiceLanguageOutput.SPOKEN, activeSpeechProfile())) {
                session.fail("This reply is text-only with the selected voice. Choose a compatible voice for ${voiceReplyLanguageLabel(savedLanguage, portugueseProfile)} before replaying.", reportFailure = false)
                return
            }
            translationReplayGeneration++
            translationOutput = null
            portugueseOutput = null
            applyAudioConfiguration()
            kokoroOutput?.configureEngine(backend.factory)
            begin()
        }
    }
    val latestRead = rememberUpdatedState<(dev.chungjungsoo.gptmobile.data.database.entity.MessageV2, String) -> Unit> { message, text ->
        readResponse(message.voiceIdentity(), text)
    }
    val latestReadDetails = rememberUpdatedState<(dev.chungjungsoo.gptmobile.data.database.entity.MessageV2, String) -> Unit> { message, text ->
        readResponse(message.voiceIdentity(), text, includeDetails = true)
    }
    // On a fresh navigation entry the service can still own the original runtime for this room.
    val serviceReply = speakingNotification?.takeIf { it.roomId == room.id && it.message != null && !runtimeOwner.background.owns(runtime) }
    val latestStop = rememberUpdatedState(::stopMessage)
    val latestPauseCapture = rememberUpdatedState(::pauseCapture)
    val outputAvailable = !benchmarkRunning &&
        enabled &&
        preferencesApplied &&
        loaded &&
        roomReady &&
        (ordinaryCanSpeak() && backend.speechModelReady(kokoroModel) || translationPlaybackNeeded && translationModel?.status == LocalVoiceModelStatus.READY || portuguesePlaybackNeeded && (portugueseReplayPackReady || backend.pocketPortugalModel?.status == LocalVoiceModelStatus.READY))
    // Keep the answer with its turn while settings, the transcript or the voice surface is showing.
    val questionEdits = rememberReplyQuestionEdits(messages.userMessages.lastOrNull(), voice = true, ephemeral = room.ephemeralQuestions())
    val transcriptReady = !translationMode && state.canAnswerTranscriptQuestion()
    // Meter ticks do not replace controls or invalidate every transcript message.
    val messageControls = remember(activeMessage, state.phase, outputAvailable, serviceReply, questionEdits, transcriptReady, session) {
        VoiceMessageControls(
            active = serviceReply?.message ?: activeMessage,
            phase = serviceReply?.phase ?: state.phase,
            available = outputAvailable,
            read = { message, text -> latestRead.value(message, text) },
            stop = { if (serviceReply != null) runtimeOwner.background.stop(serviceReply.token) else latestStop.value() },
            pauseCapture = { latestPauseCapture.value() },
            readDetails = { message, text -> latestReadDetails.value(message, text) },
            questionEdits = questionEdits,
            canAnswerQuestion = { transcriptReady && session.states.value.canAnswerTranscriptQuestion() }
        )
    }
    fun changeAssistantCaptions(value: Boolean) {
        captions = value
        kokoroOutput?.configureCaptionAlignment(value)
        savePreferences()
    }

    fun changeTranslationMode(value: Boolean) {
        if (value == translationMode) return
        if (value) {
            runtime.parkedComposer = model.question.text.toString().takeIf { it.isNotBlank() }
        } else {
            runtime.parkedComposer?.let { original ->
                model.question.edit { replace(0, length, original) }
            }
            runtime.parkedComposer = null
        }
        cancelListeningIntent()
        runtime.separateDraft = true
        session.switchTranslationDraft(value)
        translationMode = value
        spokenReplies = if (value) translationPair.readAloud ?: spokenReplies else voiceSettings.preferences.value?.spokenReplies ?: true
        translationOutput = null
        portugueseOutput = null
        translationSetupNotice = null
        if (!value) kokoroOutput?.configureEngine(outputSelection().factory)
        applyAudioConfiguration()
        if (session.state.hasDraft && session.state.phase == VoicePhase.PAUSED) session.resume()
        savePreferences()
    }

    fun changeTranslationPair(selected: VoiceTranslationPair) {
        val reviewing = session.state.phase == VoicePhase.REVIEWING && session.state.hasDraft
        cancelListeningIntent()
        session.pause("translation_pair_changed")
        translationPair = selected.copy(portugueseProfile = portugueseProfile).normalized()
        translationFactories = translationFactories.cleared()
        translationOutput = null
        portugueseOutput = null
        translationSetupNotice = null
        applyAudioConfiguration()
        if (reviewing) session.resume()
        savePreferences()
    }

    VoiceHealthObservation(session.performanceHistory, sampleMemory = settingsOpen)
    val translationState = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val translationDraft = if (room.isTemporary || room.privacyModeLocked || room.privacyModeEnabled) {
        remember(room.id) { mutableStateOf("") }
    } else {
        rememberSaveable(room.id) { mutableStateOf("") }
    }
    if (translationMode && preferencesApplied && !settingsOpen && !routeOpen) {
        translationState.SaveableStateProvider(room.id) {
            VoiceTranslationRoom(
                model = model,
                engine = session,
                state = state,
                controls = messageControls,
                pair = translationPair,
                change = ::changeTranslationPair,
                composer = translationDraft,
                captionEnabled = captions,
                bilingual = bilingualTranslation,
                spoken = spokenReplies,
                changeSpoken = ::setSpokenReplies,
                displaySize = translationTextSize,
                resize = {
                    translationTextSize = it
                    savePreferences()
                },
                ready = foregroundVoice && voiceReady && !waitingApproval,
                recognitionReady = recognitionReady,
                speechReady = { tag ->
                    translationPair.targetFor(tag)?.let { it.canSpeak && backend.translationModelReady(tag, it.voiceId) } == true
                },
                status = status,
                notice = translationSetupNotice ?: profilePreflightError ?: saveError,
                microphone = ::toggleMicrophone,
                settings = {
                    cancelListeningIntent()
                    session.pause("settings_opened")
                    settingsOpen = true
                },
                close = { changeTranslationMode(false) },
                interactions = bottomInteractionContent
            )
        }
        return
    }
    VoiceChatSessionPresentation(
        settingsOpen = settingsOpen,
        chatView = chatView,
        routeOpen = routeOpen,
        settings = {
            VoiceSettingsScreen(
                state = VoiceSettingsUiState(
                    profiles = profiles,
                    activeProfiles = activeProfiles,
                    session = state,
                    saveError = saveError,
                    localModel = localModel,
                    language = language,
                    recognitionBackend = recognitionBackend,
                    recognitionConfiguration = recognitionConfiguration,
                    recognitionComputeAutomatic = recognitionComputeAutomatic,
                    recognitionAutomaticReady = setupPlans != null,
                    recognitionEvidence = recognitionEvidence,
                    synthesis = synthesis,
                    kokoroVoice = kokoroVoice,
                    editBeforeSend = editBeforeSend,
                    captions = captions,
                    quickReplies = quickReplies,
                    translationTextSize = translationTextSize,
                    bilingualTranslation = bilingualTranslation,
                    spokenReplies = spokenReplies,
                    buttonSounds = buttonSounds,
                    kokoroModel = kokoroModel,
                    kokoroThreads = kokoroThreads,
                    rate = rate,
                    pause = pause,
                    performance = performance,
                    speakWhileGenerating = speakWhileGenerating,
                    kokoroBucket = kokoroBucket,
                    incrementalSpeech = incrementalSpeech,
                    nativeModelVariant = nativeModelVariant,
                    modelChangeRunning = modelChangeRunning,
                    modelChangeError = modelChangeError,
                    benchmarkRunning = benchmarkRunning,
                    speechBackend = backend.backend
                ),
                actions = VoiceSettingsActions(
                    done = ::closeSettings,
                    selectProfile = { uid ->
                        cancelListeningIntent()
                        session.pause("profile_changed")
                        model.selectVoiceProfile(uid) { changed -> if (changed) closeSettings() }
                    },
                    installLocalModel = { voiceSettings.installRecognitionModel(recognitionConfiguration) },
                    cancelLocalModelInstall = {
                        cancelListeningIntent()
                        voiceSettings.cancelRecognitionModelInstall(recognitionConfiguration)
                    },
                    removeLocalModel = {
                        session.pause("model_removed")
                        val retiring = recognitionConfiguration
                        localRecognition.releaseWarmModel { voiceSettings.removeRecognitionModel(retiring) }
                    },
                    changeLanguage = { tag, selected ->
                        session.recognitionConfigurationChanged()
                        language = tag
                        recognitionBackend = selected
                        savePreferences()
                    },
                    selectRecognitionModel = { selected ->
                        val selectedCompute = voiceAutomaticRecognitionCompute(selected, setupPlans?.get(VoiceSetupPreset.MULTILINGUAL))
                        if (selected != recognitionModel && selectedCompute != null) {
                            session.recognitionConfigurationChanged()
                            recognitionModel = selected
                            recognitionCompute = selectedCompute
                            recognitionComputeAutomatic = true
                            recognitionBackend = VoiceRecognitionBackend.LOCAL_MOONSHINE
                            savePreferences()
                        }
                    },
                    selectRecognitionCompute = { selected ->
                        session.recognitionConfigurationChanged()
                        recognitionCompute = selected
                        recognitionComputeAutomatic = false
                        savePreferences()
                    },
                    selectAutomaticRecognitionCompute = {
                        val selectedCompute = voiceAutomaticRecognitionCompute(recognitionModel, setupPlans?.get(VoiceSetupPreset.MULTILINGUAL))
                        if (selectedCompute != null && (!recognitionComputeAutomatic || recognitionCompute != selectedCompute)) {
                            session.recognitionConfigurationChanged()
                            recognitionCompute = selectedCompute
                            recognitionComputeAutomatic = true
                            savePreferences()
                        }
                    },
                    selectRecognitionThreads = { selected ->
                        session.recognitionConfigurationChanged()
                        recognitionThreads = selected
                        savePreferences()
                    },
                    changeReview = {
                        editBeforeSend = it
                        savePreferences()
                    },
                    changeCaptions = ::changeAssistantCaptions,
                    changeQuickReplies = {
                        quickReplies = it
                        savePreferences()
                    },
                    changeTranslationTextSize = {
                        translationTextSize = it
                        savePreferences()
                    },
                    changeBilingualTranslation = {
                        bilingualTranslation = it
                        savePreferences()
                    },
                    changeSpokenReplies = ::setSpokenReplies,
                    changeButtonSounds = {
                        buttonSounds = it
                        savePreferences()
                    },
                    selectKokoroThreads = {
                        audio.stop()
                        kokoroThreads = it
                        kokoroOutput?.configureThreads(it)
                        savePreferences()
                    },
                    installKokoroModel = voiceSettings::installKokoroModel,
                    cancelKokoroInstall = voiceSettings::cancelKokoroInstall,
                    removeKokoroModel = {
                        audio.stop()
                        kokoroOutput?.releaseWarmModel()
                        voiceSettings.removeKokoroModel()
                    },
                    selectNativeModelVariant = { selected ->
                        if (selected != nativeModelVariant && !modelChangeRunning) {
                            modelChangeRunning = true
                            modelChangeError = null
                            settingsScope.launch {
                                try {
                                    audio.stop()
                                    if (runtimeOwner.retireForModelChange()) {
                                        nativeModelVariant = selected
                                        backendOwner.configureSpeech(kokoroVoice, rate, kokoroBucket, incrementalSpeech, selected)
                                        savePreferences()
                                        voiceSettings.selectKokoroVariant(selected)
                                    } else {
                                        modelChangeError = "The previous speech engine has not retired. Wait and retry, or restart the app before changing models."
                                    }
                                } finally {
                                    modelChangeRunning = false
                                }
                            }
                        }
                    },
                    previewKokoro = ::previewSpeech,
                    changeRate = {
                        changeSpeechSettings(nextRate = it)
                        savePreferences()
                    },
                    changePause = {
                        pause = it
                        savePreferences()
                    },
                    changePerformance = {
                        performance = it
                        savePreferences()
                    },
                    useConversationalFast = {
                        changeSpeechSettings(nextRate = 1.25f)
                        pause = VoicePauseDuration.SHORT
                        performance = VoicePerformanceMode.FAST
                        speakWhileGenerating = true
                        savePreferences()
                    },
                    useNaturalSpeech = {
                        changeSpeechSettings(nextRate = STANDARD_SPEECH_RATE)
                        pause = VoicePauseDuration.NATURAL
                        performance = VoicePerformanceMode.AUTO
                        speakWhileGenerating = true
                        savePreferences()
                    },
                    changeSpeakWhileGenerating = {
                        speakWhileGenerating = it
                        savePreferences()
                    },
                    changeKokoroBucket = {
                        changeSpeechSettings(nextBucket = it)
                        savePreferences()
                    },
                    changeIncrementalSpeech = {
                        changeSpeechSettings(nextIncremental = it)
                        savePreferences()
                    }
                ),
                voiceContent = {
                    if (backend.backend.usesKokoroVoices) {
                        SynthesisLanguageChoices(synthesis, backend.backend.usesKokoroVoices, enabled = !session.state.awaitingReply, change = ::changeSynthesis)
                    } else {
                        val engine = backend.backend.streamingEngine()
                        val voices = if (backend.backend == VoiceSpeechBackend.PORTUGUESE_CPU) {
                            dev.chungjungsoo.gptmobile.data.voice.PortugueseSpeechCatalog.choices
                        } else if (backend.backend.isCompiledPocket) {
                            dev.chungjungsoo.gptmobile.data.voice.PocketCompiledSpeechCatalog.VOICES.map { it to it.replaceFirstChar(Char::uppercaseChar) }
                        } else {
                            engine?.let(dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechVoices::choices).orEmpty()
                        }
                        if (voices.isNotEmpty()) {
                            VoiceChoice("Speaking voice", backend.streamingVoiceId ?: voices.first().first, voices, {
                                audio.stop()
                                portugueseOutput = null
                                translationOutput = null
                                selectSpeakingVoice(it, translationMode, backendOwner::selectStreamingVoice) { selectedLanguage ->
                                    if (replyLanguage != selectedLanguage) {
                                        replyLanguage = selectedLanguage
                                        savePreferences()
                                    }
                                }
                            }, enabled = backend.loaded && !session.state.awaitingReply)
                            if (backend.streamingVoiceId == PocketPortugal.VOICE && backend.pocketPortugalModel?.status != LocalVoiceModelStatus.READY) {
                                TranslationVoicePack(backend.pocketPortugalModel, backendOwner::installPocketPortugal, backendOwner::cancelPocketPortugal, portugal = true)
                            }
                        }
                    }
                    val routes = systemAudio.routes()
                    val selectedRoute = routes.firstOrNull { it.second == route }?.first?.toString()
                    val routeChoices = routes.map { it.first.toString() to it.second }
                    VoiceChoice("Audio output", selectedRoute ?: "current", if (selectedRoute == null) listOf("current" to route) + routeChoices else routeChoices, { selected ->
                        selected.toIntOrNull()?.let(::selectAudioRoute)
                    }, enabled = routes.isNotEmpty())
                    var previewError by remember(backend.backend, backend.streamingVoiceId) { mutableStateOf<String?>(null) }
                    TextButton(onClick = { previewSpeech(kokoroVoice ?: KokoroVoice.HEART) { previewError = it } }, enabled = backend.loaded && !session.state.awaitingReply) { Text("Preview voice") }
                    previewError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                },
                languageContent = {
                    VoiceReplyLanguageSettings(
                        selected = replyLanguage,
                        profiles = backend.replyLanguageProfiles(synthesis),
                        select = ::changeReplyLanguage,
                        translationMode = translationMode,
                        changeTranslationMode = ::changeTranslationMode,
                        translationPair = translationPair,
                        changeTranslationPair = ::changeTranslationPair,
                        portugueseProfile = portugueseProfile,
                        changePortugueseProfile = ::changePortugueseProfile,
                        translationSetup = {
                            translationSetupNotice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                            VoiceTranslationRecognitionSetup(
                                translationRecognitionModel,
                                recognitionBackend,
                                recognitionConfiguration,
                                ::useLocalTranslationRecognition,
                                {
                                    cancelListeningIntent()
                                    translationRecognitionConfiguration?.let(voiceSettings::cancelRecognitionModelInstall)
                                },
                                targetConfiguration = translationRecognitionConfiguration
                            )
                            TranslationVoicePack(translationModel, backendOwner::installTranslationModel, backendOwner::cancelTranslationModel)
                            if (backend.backend.streamingEngine() !in setOf(MediaPipeSpeechEngine.POCKET, MediaPipeSpeechEngine.POCKET_MULTILINGUAL)) {
                                PocketForcedAlignmentModelCard(
                                    backend.pocketForcedAlignmentModel,
                                    backend.loaded && !backend.removingPocketForcedAlignment && !state.awaitingReply,
                                    backendOwner::installPocketForcedAlignmentModel,
                                    backendOwner::cancelPocketForcedAlignmentModel,
                                    {
                                        audio.stop()
                                        kokoroOutput?.releaseWarmModel()
                                        backendOwner.removePocketForcedAlignmentModel()
                                    }
                                )
                            }
                        },
                        portugueseSetup = {
                            if (!translationMode) {
                                VoiceChoice("Portuguese output", replyOutput.name, VoiceLanguageOutput.entries.map { it.name to if (it == VoiceLanguageOutput.SPOKEN) "Spoken" else "Text only" }, {
                                    session.pause("portuguese_output_changed")
                                    replyOutput = VoiceLanguageOutput.valueOf(it)
                                    translationOutput = null
                                    portugueseOutput = null
                                    if (replyOutput == VoiceLanguageOutput.SPOKEN) backend.selectReplyLanguage("pt-PT", synthesis, backendOwner::selectStreamingVoice, {}, backendOwner::selectBackend)
                                    applyAudioConfiguration()
                                    savePreferences()
                                })
                            }
                            if (!translationMode && backend.backend == VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU || translationMode && listOf(translationPair.baseVoiceId, translationPair.translationVoiceId).contains(PocketPortugal.VOICE)) {
                                TranslationVoicePack(backend.pocketPortugalModel, backendOwner::installPocketPortugal, backendOwner::cancelPocketPortugal, portugal = true)
                            } else {
                                PortugueseSpeechModelCard(
                                    portugueseSettingsModel,
                                    backend.loaded && !backend.removingPortugueseModel && !state.awaitingReply,
                                    { backendOwner.installPortugueseVoiceModel(portugueseSettingsVoice) },
                                    backendOwner::cancelPortugueseModel,
                                    {
                                        audio.stop()
                                        kokoroOutput?.releaseWarmModel()
                                        backendOwner.removePortugueseVoiceModel(portugueseSettingsVoice)
                                    }
                                )
                            }
                            SoproAuditionCard(
                                enabled = backend.loaded &&
                                    !benchmarkRunning &&
                                    !state.awaitingReply &&
                                    state.phase !in setOf(VoicePhase.STARTING, VoicePhase.LISTENING, VoicePhase.FINALIZING, VoicePhase.PREPARING, VoicePhase.SPEAKING)
                            )
                        }
                    )
                    if (!translationMode) {
                        replyAvailabilityNotice()?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("voice_reply_availability"))
                        }
                    }
                },
                engineContent = {
                    VoiceSpeechBackendSettings(
                        value = backend,
                        selectBackend = {
                            audio.stop()
                            kokoroOutput?.releaseWarmModel()
                            backendOwner.selectBackend(it)
                            if (it == VoiceSpeechBackend.PORTUGUESE_CPU) {
                                replyLanguage = "pt-PT"
                                replyOutput = VoiceLanguageOutput.SPOKEN
                                translationOutput = null
                                portugueseOutput = null
                                savePreferences()
                            }
                        },
                        selectGateway = backendOwner::selectGateway,
                        recheckBackend = backendOwner::recheckBackend,
                        enabled = !benchmarkRunning && state.phase !in setOf(VoicePhase.STARTING, VoicePhase.LISTENING, VoicePhase.FINALIZING, VoicePhase.PREPARING, VoicePhase.SPEAKING)
                    )
                    if (backend.backend == VoiceSpeechBackend.PORTUGUESE_CPU) {
                        PortugueseSpeechModelCard(
                            backend.portugueseModel,
                            backend.loaded && !backend.removingPortugueseModel && !benchmarkRunning && !state.awaitingReply,
                            backendOwner::installPortugueseModel,
                            backendOwner::cancelPortugueseModel,
                            {
                                audio.stop()
                                kokoroOutput?.releaseWarmModel()
                                backendOwner.removePortugueseModel()
                            }
                        )
                    }
                    backend.backend.streamingEngine()?.let { engine ->
                        var streamingPreviewError by remember(engine) { mutableStateOf<String?>(null) }
                        StreamingVoiceModelCard(
                            engine = engine,
                            state = backend.streamingModels[engine],
                            standardPack = backend.streamingModels[MediaPipeSpeechEngine.KOKORO],
                            preparingNpuBase = backend.preparingNpuBase,
                            npuBaseError = backend.npuBaseError,
                            voiceId = backend.streamingVoiceId,
                            selectVoice = backendOwner::selectStreamingVoice,
                            showVoiceSelection = false,
                            enabled = backend.loaded && !benchmarkRunning && !state.awaitingReply && state.phase !in setOf(VoicePhase.STARTING, VoicePhase.LISTENING, VoicePhase.FINALIZING, VoicePhase.PREPARING, VoicePhase.SPEAKING),
                            install = backendOwner::installStreamingModel,
                            importCompiled = backendOwner::importSm8750Model,
                            cancel = backendOwner::cancelStreamingInstall,
                            remove = {
                                audio.stop()
                                kokoroOutput?.releaseWarmModel()
                                backendOwner.removeStreamingModel()
                            },
                            preview = {
                                previewSpeech(kokoroVoice ?: KokoroVoice.HEART) { streamingPreviewError = it }
                            },
                            previewError = streamingPreviewError
                        )
                        if (engine in setOf(MediaPipeSpeechEngine.POCKET, MediaPipeSpeechEngine.POCKET_MULTILINGUAL)) {
                            PocketForcedAlignmentModelCard(
                                state = backend.pocketForcedAlignmentModel,
                                enabled = backend.loaded && !backend.removingPocketForcedAlignment && !benchmarkRunning && !state.awaitingReply && state.phase !in setOf(VoicePhase.STARTING, VoicePhase.LISTENING, VoicePhase.FINALIZING, VoicePhase.PREPARING, VoicePhase.SPEAKING),
                                install = backendOwner::installPocketForcedAlignmentModel,
                                cancel = backendOwner::cancelPocketForcedAlignmentModel,
                                remove = {
                                    audio.stop()
                                    kokoroOutput?.releaseWarmModel()
                                    backendOwner.removePocketForcedAlignmentModel()
                                }
                            )
                        }
                    }
                    if (backend.backend.isCompiledPocket) {
                        var pocketPreviewError by remember(backend.backend) { mutableStateOf<String?>(null) }
                        PocketCompiledModelCard(
                            state = backend.compiledPocketModel,
                            captionState = backend.pocketCaptionModel,
                            forcedCaptionState = backend.pocketForcedAlignmentModel,
                            voiceId = backend.streamingVoiceId,
                            selectVoice = backendOwner::selectStreamingVoice,
                            showVoiceSelection = false,
                            enabled = backend.loaded && !backend.removingCompiledPocket && !benchmarkRunning && !state.awaitingReply && state.phase !in setOf(VoicePhase.STARTING, VoicePhase.LISTENING, VoicePhase.FINALIZING, VoicePhase.PREPARING, VoicePhase.SPEAKING),
                            install = backendOwner::installStreamingModel,
                            cancel = backendOwner::cancelStreamingInstall,
                            remove = {
                                audio.stop()
                                kokoroOutput?.releaseWarmModel()
                                backendOwner.removeStreamingModel()
                            },
                            preview = { previewSpeech(kokoroVoice ?: KokoroVoice.HEART) { pocketPreviewError = it } },
                            previewError = pocketPreviewError
                        )
                    }
                },
                benchmarkContent = {
                    VoiceSpeechBenchmarkSettings(
                        voice = kokoroVoice,
                        streamingKokoroVoice = backend.streamingVoiceId ?: synthesis.voiceId,
                        threads = kokoroThreads,
                        speechRate = rate,
                        enabled = !benchmarkRunning && !state.awaitingReply && state.phase !in setOf(VoicePhase.STARTING, VoicePhase.LISTENING, VoicePhase.FINALIZING, VoicePhase.PREPARING, VoicePhase.SPEAKING),
                        beforeStart = {
                            session.holdAudio(true)
                            session.pause("speech_benchmark_started")
                            awaitVoiceBenchmarkRetirement(
                                { completed -> localRecognition.releaseWarmModel(completed) },
                                { completed -> if (kokoroOutput == null) completed() else kokoroOutput.releaseWarmModel(completed) }
                            )
                        },
                        captionOffsetMs = tuning.captionOffsetMs,
                        viewModel = benchmarkOwner,
                        performance = { session.performanceHistory.snapshots.value },
                        feedback = { kokoroOutput?.synthesisFeedback?.value },
                        gateway = backend.factory.takeIf { backend.backend == VoiceSpeechBackend.GATEWAY_CUDA && it.selectedBackend == VoiceSpeechBackend.GATEWAY_CUDA }
                    )
                },
                tuningContent = { tab ->
                    if (!benchmarkRunning) {
                        VoiceTuningSettings(
                            tuning,
                            {
                                tuning = it
                                savePreferences()
                            },
                            session.performanceHistory,
                            kokoroOutput?.synthesisFeedback,
                            adjustCaptionOffset = { milliseconds ->
                                kokoroOutput?.calibrateCaptionOffset(milliseconds)
                                tuning = tuning.copy(captionOffsetMs = milliseconds)
                                savePreferences()
                            },
                            language = VoiceReplyLanguages.profile(replyLanguage) ?: activeSpeechProfile(),
                            tab = tab
                        )
                    }
                }
            )
        },
        transcript = {
            VoiceTranscriptScreen(
                model = model,
                engine = session,
                canRecord = voiceReady && preferencesApplied && recognitionReady && !waitingApproval && !benchmarkRunning,
                enterDictation = {
                    messageControls.stop()
                    listen()
                },
                translate = { changeTranslationMode(true) },
                profileName = profileName,
                status = status,
                session = state,
                captions = captions,
                controls = messageControls,
                spokenReplies = spokenReplies,
                changeSpokenReplies = ::setSpokenReplies,
                showVoice = {
                    if (session.playbackTransport.value.paused) stopMessage()
                    pauseCapture()
                    chatView = false
                },
                microphone = {
                    if (serviceReply != null) {
                        runtimeOwner.background.stop(serviceReply.token)
                        serviceReply.message?.runId?.let(model::stopVoiceTurn)
                    } else {
                        toggleMicrophone()
                    }
                },
                settings = {
                    cancelListeningIntent()
                    session.pause("settings_opened")
                    settingsOpen = true
                },
                end = ::leaveTranscript,
                destinations = destinations,
                bottomInteractionContent = bottomInteractionContent,
                captionCursor = session.captionCursors
            )
        },
        conversation = {
            VoiceConversationScreen(
                roomId = room.id,
                state = VoiceConversationUiState(
                    profileName = profileName,
                    profiles = profiles.filter { it.enabled },
                    selectedProfileId = selectedProfile?.uid,
                    captions = captions,
                    responseAnimation = features.responseAnimation,
                    quickReplies = quickReplies && retainedRunId != ASSISTANT_SPEECH_PREFIX,
                    photoGroups = if (foregroundVoice && voiceReady && !translationMode && !waitingApproval && retainedRunId != ASSISTANT_SPEECH_PREFIX) {
                        rememberVoicePhotoGroups(observations, savedState, state.reply)
                    } else {
                        emptyList()
                    },
                    clarification = if (foregroundVoice && voiceReady && preferencesApplied && !waitingApproval && !translationMode && retainedRunId != ASSISTANT_SPEECH_PREFIX) {
                        rememberVoiceClarification(model, observations, savedState, session, state, questionEdits)
                    } else {
                        null
                    },
                    replyEffort = chatTools.intelligenceEffort?.availableWhen(features.ultraIntelligenceEnabled),
                    translationTextSize = translationTextSize,
                    bilingualTranslation = bilingualTranslation,
                    session = state,
                    status = status,
                    remaining = remaining,
                    localModel = localModel,
                    language = captureLanguage(),
                    recognitionReady = recognitionReady,
                    recognitionBackend = captureBackend(),
                    replyLanguage = replyLanguage,
                    portugueseProfile = portugueseProfile,
                    textOnlyReply = !outputSelection().canSpeak || translationMode && (!spokenReplies || translationSetupNotice != null) || retainedRunId == ASSISTANT_SPEECH_PREFIX && (!spokenReplies || !backend.speechModelReady(kokoroModel)),
                    portugueseReplayReady = acceptedPortuguesePlayback(VoiceMessageIdentity(retainedMessageId, retainedRunId, retainedRevision))?.let { accepted ->
                        accepted.canSpeak && backend.translationModelReady("pt-PT", accepted.voiceId)
                    } == true ||
                        translationOutput?.target?.let { target ->
                            target.canSpeak && backend.translationModelReady(target.targetLanguage, target.voiceId)
                        } == true,
                    replyAvailabilityNotice = if (translationMode) translationSetupNotice else replyAvailabilityNotice(),
                    recognitionConfiguration = recognitionConfiguration,
                    replyLanguageProfiles = backend.replyLanguageProfiles(synthesis),
                    translationMode = translationMode,
                    translationPair = translationPair,
                    translationModel = translationModel,
                    pocketPortugalModel = backend.pocketPortugalModel,
                    portugueseModel = portugueseSettingsModel,
                    portugueseModelEnabled = backend.loaded && !backend.removingPortugueseModel && !benchmarkRunning,
                    portugueseSetupRequired = if (!spokenReplies) {
                        false
                    } else if (translationMode) {
                        val baseSpoken = translationPair.baseLanguage == "pt-PT" && translationPair.baseVoiceId != PocketPortugal.VOICE && translationPair.baseOutput == VoiceLanguageOutput.SPOKEN
                        val translationSpoken = translationPair.translationLanguage == "pt-PT" &&
                            translationPair.translationVoiceId != PocketPortugal.VOICE &&
                            translationPair.translationOutput == VoiceLanguageOutput.SPOKEN
                        baseSpoken || translationSpoken
                    } else {
                        replyLanguage == "pt-PT" && replyOutput == VoiceLanguageOutput.SPOKEN && backend.backend != VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU
                    },
                    translationRecognitionModel = translationRecognitionModel,
                    translationRecognitionConfiguration = translationRecognitionConfiguration,
                    forcedAlignmentModel = backend.pocketForcedAlignmentModel,
                    forcedAlignmentEnabled = backend.loaded && !backend.removingPocketForcedAlignment && !benchmarkRunning,
                    translationSetupNotice = translationSetupNotice,
                    enabled = enabled,
                    voiceReady = voiceReady,
                    profileError = profilePreflightError,
                    preferencesApplied = preferencesApplied,
                    waitingApproval = waitingApproval,
                    draft = draft,
                    outputLevel = kokoroOutput?.outputLevel.takeIf { playbackHasMeter },
                    inputLevel = session.inputLevels,
                    captionCursor = session.captionCursors,
                    handsFreeInterruption = tuning.handsFreeInterruption,
                    interruptionState = audio.interruptionState
                ),
                actions = VoiceConversationActions(
                    selectProfile = { uid ->
                        cancelListeningIntent()
                        session.pause("profile_changed")
                        model.selectVoiceProfile(uid) {}
                    },
                    openSettings = {
                        cancelListeningIntent()
                        val currentState = session.states.value
                        val currentAdmission = model.voiceAdmission.value
                        if (!runtime.separateDraft && currentState.shouldCheckpointDraft(currentAdmission?.requestId, currentAdmission?.stage)) model.checkpointVoiceDraft(currentState.transcript)
                        session.pause("settings_opened")
                        settingsOpen = true
                    },
                    showSettings = {
                        cancelListeningIntent()
                        settingsOpen = true
                    },
                    installLocalModel = { voiceSettings.installRecognitionModel(recognitionConfiguration) },
                    cancelLocalModelInstall = {
                        cancelListeningIntent()
                        voiceSettings.cancelRecognitionModelInstall(recognitionConfiguration)
                    },
                    changeDraft = {
                        draft = it.take(8000)
                        session.editDraft(draft)
                    },
                    sendDraft = { session.sendDraft(draft) },
                    sendFollowUp = { reply, prompt -> session.sendFollowUp(reply, prompt) },
                    listen = { listen() },
                    recordAgain = {
                        session.discardDraft()
                        listen()
                    },
                    repair = { action ->
                        cancelListeningIntent()
                        session.pause("repair_settings_opened")
                        if (action == VoiceRecoveryAction.LOCAL_MODEL) settingsOpen = true else openVoiceRepairSettings(context, action)
                    },
                    openVoiceConfiguration = {
                        cancelListeningIntent()
                        session.pause("settings_opened")
                        settingsOpen = true
                    },
                    replay = {
                        if (retainedRunId == ASSISTANT_SPEECH_PREFIX) {
                            if (model.allowsVoiceAssistant(room.id) && !translationMode && !runtimeOwner.background.playingElsewhere(runtime)) {
                                cancelListeningIntent()
                                val key = "${ASSISTANT_SPEECH_PREFIX}replay"
                                if (session.beginMessage(key, manual = true)) session.reply(key, state.reply)
                            }
                        } else {
                            readResponse(VoiceMessageIdentity(retainedMessageId, retainedRunId, retainedRevision), state.reply)
                        }
                    },
                    openChat = ::openChat,
                    toggleMicrophone = ::toggleMicrophone,
                    changeReplyLanguage = ::changeReplyLanguage,
                    changeCaptions = ::changeAssistantCaptions,
                    changePortugueseProfile = ::changePortugueseProfile,
                    changeTranslationMode = ::changeTranslationMode,
                    end = ::goBack,
                    changeTranslationPair = ::changeTranslationPair,
                    installTranslationModel = backendOwner::installTranslationModel,
                    cancelTranslationModel = backendOwner::cancelTranslationModel,
                    installPocketPortugal = backendOwner::installPocketPortugal,
                    cancelPocketPortugal = backendOwner::cancelPocketPortugal,
                    installPortugueseModel = { backendOwner.installPortugueseVoiceModel(portugueseSettingsVoice) },
                    cancelPortugueseModel = backendOwner::cancelPortugueseModel,
                    removePortugueseModel = {
                        audio.stop()
                        kokoroOutput?.releaseWarmModel()
                        backendOwner.removePortugueseVoiceModel(portugueseSettingsVoice)
                    },
                    useLocalTranslationRecognition = ::useLocalTranslationRecognition,
                    cancelTranslationRecognition = {
                        cancelListeningIntent()
                        translationRecognitionConfiguration?.let(voiceSettings::cancelRecognitionModelInstall)
                    },
                    installForcedAlignment = backendOwner::installPocketForcedAlignmentModel,
                    cancelForcedAlignment = backendOwner::cancelPocketForcedAlignmentModel,
                    removeForcedAlignment = {
                        audio.stop()
                        kokoroOutput?.releaseWarmModel()
                        backendOwner.removePocketForcedAlignmentModel()
                    }
                )
            )
        },
        audioRoute = {
            VoiceRouteDialog(
                route = route,
                routes = systemAudio.routes(),
                speaker = spokenReplies,
                dismiss = { routeOpen = false },
                selectRoute = { id ->
                    selectAudioRoute(id)
                    routeOpen = false
                },
                toggleSpokenReplies = { setSpokenReplies(!spokenReplies) }
            )
        }
    )
}

@Composable
private fun VoiceRetainedSessionStateEffect(savedState: VoiceChatSessionSavedState, state: VoiceState) {
    SideEffect {
        if (state.phase != VoicePhase.CLOSED) {
            val local = savedState.retainedRunId.value == ASSISTANT_SPEECH_PREFIX
            val answered = local &&
                state.replyComplete &&
                !state.hasDraft &&
                state.phase !in setOf(VoicePhase.STARTING, VoicePhase.LISTENING, VoicePhase.FINALIZING)
            savedState.retainedTranscript.value = if (answered) "" else state.transcript
            if (answered) savedState.draft.value = ""
            savedState.retainedTranslationSource.value = state.translationPrompt?.text
            savedState.retainedReply.value = if (local) "" else state.reply
            savedState.retainedReview.value = state.hasDraft
            savedState.retainedSubmittedRequestId.value = state.submittedDraftRequestId
            savedState.retainedMuted.value = state.muted
        }
    }
}

@Composable
private fun VoiceChatSessionPresentation(
    settingsOpen: Boolean,
    chatView: Boolean,
    routeOpen: Boolean,
    settings: @Composable () -> Unit,
    transcript: @Composable () -> Unit,
    conversation: @Composable () -> Unit,
    audioRoute: @Composable () -> Unit
) {
    if (settingsOpen) {
        settings()
    } else if (chatView) {
        transcript()
    } else {
        conversation()
    }
    if (routeOpen) audioRoute()
}

internal fun playKokoroPreview(output: KokoroOutput, voice: KokoroVoice, configure: () -> Unit = {}, text: String = SpeechLanguages.default.preview, error: (String, Boolean) -> Unit) {
    // A settings click can precede Compose's next SideEffect. Apply its rate before the
    // deferred output is initialized or compared with an SDK task's immutable rate.
    configure()
    // Settings previews do not belong to the previous conversation reply.
    output.bindDiagnostics(null)
    output.bindReply("")
    output.speak(text, voice, {}, error)
}

@Composable
internal fun VoiceChoice(
    label: String,
    selected: String,
    options: List<Pair<String, String>>,
    onSelect: (String) -> Unit,
    enabled: Boolean = true
) {
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Box {
            OutlinedButton(onClick = { expanded = true }, enabled = enabled && options.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
                Text(options.firstOrNull { it.first == selected }?.second ?: "Select $label", Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Rounded.ArrowDropDown, null)
            }
            DropdownMenu(expanded && enabled, onDismissRequest = { expanded = false }, modifier = Modifier.heightIn(max = 320.dp)) {
                options.forEach { (key, name) ->
                    DropdownMenuItem(text = { Text(name) }, onClick = {
                        expanded = false
                        onSelect(key)
                    })
                }
            }
        }
    }
}

@Composable
internal fun VoiceSettingSwitch(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = change), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface)
        Switch(checked, onCheckedChange = null)
    }
}

@Composable
private fun VoiceRouteDialog(
    route: String,
    routes: List<Pair<Int, String>>,
    speaker: Boolean,
    dismiss: () -> Unit,
    selectRoute: (Int) -> Unit,
    toggleSpokenReplies: () -> Unit
) {
    val context = LocalContext.current
    dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Audio output", color = MaterialTheme.colorScheme.onSurface) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(route, color = MaterialTheme.colorScheme.onSurfaceVariant)
                routes.forEach { (id, name) ->
                    TextButton(onClick = { selectRoute(id) }) { Text(name) }
                }
                TextButton(onClick = toggleSpokenReplies) { Text(if (speaker) "Turn spoken replies off" else "Turn spoken replies on") }
                TextButton(onClick = { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_SOUND_SETTINGS)) }) { Text("Android sound settings") }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("Done") } }
    )
}
