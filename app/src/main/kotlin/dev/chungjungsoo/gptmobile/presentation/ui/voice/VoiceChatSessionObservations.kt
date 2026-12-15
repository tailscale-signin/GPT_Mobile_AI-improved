package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelState
import dev.chungjungsoo.gptmobile.data.voice.VoiceState
import dev.chungjungsoo.gptmobile.data.voice.VoiceTurnAdmission
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModel

/** Keep the original State handles: suspended screen callbacks must read live values. */
internal class VoiceChatSessionObservations(
    val backend: State<VoiceBackendSettings>,
    val loaded: State<Boolean>,
    val roomReady: State<Boolean>,
    val admission: State<VoiceTurnAdmission?>,
    val saveError: State<String?>,
    val features: State<AppFeatureSettings>,
    val messages: State<ChatViewModel.GroupedMessages>,
    val runs: State<Map<String, AgentRun>>,
    val stoppedRuns: State<Set<String>>,
    val toolEvents: State<Map<String, List<ToolEvent>>>,
    val profiles: State<List<PlatformV2>>,
    val activeProfiles: State<List<String>>,
    val room: State<ChatRoomV2>,
    val chatModels: State<Map<String, String>>,
    val speakingNotification: State<VoicePlaybackNotice?>,
    val savedPreferences: State<VoicePreferences?>,
    val setupPlans: State<Map<VoiceSetupPreset, VoiceSetupPlan>?>,
    val approvals: State<List<dev.chungjungsoo.gptmobile.data.permissions.ToolApproval>>,
    val inputs: State<List<dev.chungjungsoo.gptmobile.data.agent.tool.McpInputRequest>>,
    val consent: State<ChatViewModel.FreeToolConsentRequest?>
)

/** Collection stays under the same composition and LifecycleOwner as the voice screen. */
@Composable
internal fun rememberVoiceChatSessionObservations(
    model: ChatViewModel,
    voiceSettings: VoicePreferencesViewModel,
    backendOwner: VoiceBackendViewModel,
    runtimeOwner: VoiceRuntimeViewModel
): VoiceChatSessionObservations = VoiceChatSessionObservations(
    backend = backendOwner.state.collectAsStateWithLifecycle(),
    loaded = model.isLoaded.collectAsStateWithLifecycle(),
    roomReady = model.voiceRoomReady.collectAsStateWithLifecycle(),
    admission = model.voiceAdmission.collectAsStateWithLifecycle(),
    saveError = voiceSettings.saveError.collectAsStateWithLifecycle(),
    features = model.featureSettings.collectAsStateWithLifecycle(),
    messages = model.groupedMessages.collectAsStateWithLifecycle(),
    runs = model.agentRunsById.collectAsStateWithLifecycle(),
    stoppedRuns = model.stoppedVoiceRuns.collectAsStateWithLifecycle(),
    toolEvents = model.toolEventsByRun.collectAsStateWithLifecycle(),
    profiles = model.platformsInApp.collectAsStateWithLifecycle(),
    activeProfiles = model.activePlatformUids.collectAsStateWithLifecycle(),
    room = model.chatRoom.collectAsStateWithLifecycle(),
    chatModels = model.chatPlatformModels.collectAsStateWithLifecycle(),
    speakingNotification = runtimeOwner.background.notification.collectAsStateWithLifecycle(),
    savedPreferences = voiceSettings.preferences.collectAsStateWithLifecycle(),
    setupPlans = voiceSettings.setupPlans.collectAsStateWithLifecycle(),
    approvals = model.pendingToolApprovals.collectAsStateWithLifecycle(emptyList()),
    inputs = model.pendingMcpInput.collectAsStateWithLifecycle(),
    consent = model.pendingFreeToolConsent.collectAsStateWithLifecycle()
)

internal class VoiceChatRuntimeObservations(
    val recognitionEvidence: State<Map<String, String>>,
    val playbackHasMeter: State<Boolean>,
    val kokoroModel: State<LocalVoiceModelState>,
    val state: State<VoiceState>
)

@Composable
internal fun rememberVoiceChatRuntimeObservations(runtime: VoiceRuntime, stores: VoiceModelStores): VoiceChatRuntimeObservations = VoiceChatRuntimeObservations(
    recognitionEvidence = runtime.recognition.executionEvidence.collectAsStateWithLifecycle(),
    playbackHasMeter = runtime.audio.playbackHasMeter.collectAsStateWithLifecycle(),
    kokoroModel = stores.kokoro.state.collectAsStateWithLifecycle(),
    state = runtime.session.presentationStates.collectAsStateWithLifecycle()
)
