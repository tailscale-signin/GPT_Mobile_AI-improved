package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.model.NewChatType
import dev.chungjungsoo.gptmobile.data.model.availableNewChatTypes

@Stable
internal class StartupProfileGeometry {
    var source by mutableStateOf<Rect?>(null)
    var destination by mutableStateOf<Rect?>(null)
    var origin by mutableStateOf(Offset.Zero)
}

internal data class ChatStartupExperience(
    val destination: Boolean,
    val visible: Boolean,
    val interactive: Boolean,
    val canSubmit: Boolean,
    val privacyLocked: Boolean,
    val transition: State<Float>,
    val selection: StartupChatSelection,
    val profiles: List<PlatformV2>,
    val modes: List<NewChatType>,
    val github: GitHubConversationContext?,
    val profileLabel: String,
    val animate: Boolean,
    val geometry: StartupProfileGeometry,
    val onOpenBatch: (() -> Unit)?,
    val batchAllowed: Boolean
) {
    val progress: Float
        get() = transition.value

    val hasProfileFlight: Boolean
        get() = geometry.source?.isEmpty == false && geometry.destination?.isEmpty == false

    val rootModifier: Modifier
        get() = Modifier.onGloballyPositioned { geometry.origin = it.positionInRoot() }

    val toolbarProfileModifier: Modifier
        get() = Modifier.onGloballyPositioned { geometry.destination = it.boundsInRoot() }
            .graphicsLayer { alpha = if (visible || hasProfileFlight && progress < 1f) 0f else progress }
            .then(if (progress < 1f) Modifier.clearAndSetSemantics { } else Modifier)
}

/** Narrow subscriptions keep startup animation bookkeeping outside the transcript renderer. */
@Composable
internal fun rememberChatStartupExperience(model: ChatViewModel, onOpenBatch: (() -> Unit)?): ChatStartupExperience {
    val selection by model.startupSelection.collectAsStateWithLifecycle()
    val accepted by model.startupFirstTurnAccepted.collectAsStateWithLifecycle()
    val profiles by model.platformsInApp.collectAsStateWithLifecycle()
    val features by model.featureSettings.collectAsStateWithLifecycle()
    val tools by model.chatToolConfig.collectAsStateWithLifecycle()
    val preparing by model.sendPreparation.collectAsStateWithLifecycle()
    val loading by model.loadingStates.collectAsStateWithLifecycle()
    val activeProfiles by model.activePlatformUids.collectAsStateWithLifecycle()
    val modes = remember(features) { availableNewChatTypes(features) }
    val visible = model.startupDestination && !accepted
    val interactive = visible && StartupChatSelectionPolicy.canEdit(selection.ready, accepted, preparing.isNotEmpty(), loading.any { it == ChatViewModel.LoadingState.Loading }, selection.updating)
    if (visible) androidx.activity.compose.ReportDrawnWhen { interactive }
    val localAvailable = dev.chungjungsoo.gptmobile.presentation.ui.localmodel.rememberLocalEngineAvailable()
    val enabledProfiles = remember(profiles, localAvailable) {
        profiles.filter { it.enabled && (localAvailable || it.compatibleType != dev.chungjungsoo.gptmobile.data.model.ClientType.LITERT_LM) }
    }
    val blocker = remember(model, visible, selection, enabledProfiles, features, tools) {
        if (visible) model.startupSelectionBlocker(selection, enabledProfiles.associateBy { it.uid }, features, tools) else null
    }
    val room by model.chatRoom.collectAsStateWithLifecycle()
    val privacyLocked = room.id > 0 && (room.privacyModeLocked || room.privacyModeEnabled)
    val displayedProfiles = if (visible) selection.profileUids else activeProfiles
    val primary = profiles.firstOrNull { it.uid == displayedProfiles.firstOrNull() }
    return ChatStartupExperience(
        destination = model.startupDestination,
        visible = visible,
        interactive = interactive,
        canSubmit = StartupChatSelectionPolicy.canSubmit(selection, blocker),
        privacyLocked = privacyLocked,
        transition = rememberStartupExitProgress(visible, features.responseAnimation),
        selection = if (blocker == null || selection.notice != null) selection else selection.copy(notice = blocker),
        profiles = enabledProfiles,
        modes = modes,
        github = tools.github,
        profileLabel = (primary?.name ?: "AI profile") + if (displayedProfiles.size > 1) " +${displayedProfiles.size - 1}" else "",
        animate = features.responseAnimation,
        geometry = remember(model) { StartupProfileGeometry() },
        onOpenBatch = onOpenBatch.takeIf { model.startupDestination && features.openRouterBatchProcessing },
        // Batch opens an independent workspace without transferring the new chat draft.
        batchAllowed = interactive && !privacyLocked
    )
}

@Composable
internal fun ChatStartupBackground(state: ChatStartupExperience) {
    if (state.destination && state.progress < 1f) {
        ChatStartupBackdrop(state.selection.mode, Modifier.fillMaxSize().graphicsLayer { alpha = 1f - state.progress }, state.animate)
    }
}

@Composable
internal fun ChatStartupFlight(state: ChatStartupExperience) {
    if (state.destination) {
        ChatStartupProfileFlight(state.profileLabel, state.selection.mode, state.geometry.source, state.geometry.destination, state.geometry.origin, state.progress)
    }
}

/** Reserve the existing control's bounds while isolating per-frame work from the transcript. */
@Composable
internal fun ChatStartupControlReveal(state: ChatStartupExperience, slide: Boolean = false, content: @Composable (enabled: Boolean) -> Unit) {
    val enabled = state.progress >= 1f
    Box(
        Modifier.graphicsLayer {
            alpha = state.progress
            if (slide) translationY = (1f - state.progress) * 24.dp.toPx()
        }.then(if (!enabled) Modifier.clearAndSetSemantics { } else Modifier)
    ) { content(enabled) }
}

/** Lives with the composer, outside the scrolling mode and profile picker. */
@Composable
internal fun ComposerPrivacyControl(selected: Boolean, enabled: Boolean, locked: Boolean, onChanged: (Boolean) -> Unit) {
    var optionsOpen by rememberSaveable { mutableStateOf(false) }
    dev.chungjungsoo.gptmobile.presentation.common.NewChatPrivacyControl(
        selected = selected,
        enabled = enabled,
        locked = locked,
        onChanged = onChanged,
        tag = "new_chat_privacy_mode",
        onSettings = { optionsOpen = true }
    )
    if (optionsOpen) {
        dev.chungjungsoo.gptmobile.presentation.common.NewChatPrivacyOptions { optionsOpen = false }
    }
}

@Composable
internal fun ChatStartupOverlay(
    state: ChatStartupExperience,
    model: ChatViewModel,
    onManageProfiles: () -> Unit,
    onManageConnections: () -> Unit,
    modifier: Modifier = Modifier
) {
    var githubSheet by rememberSaveable { mutableStateOf(false) }
    if (state.destination && state.progress < 0.65f) {
        Box(
            modifier.graphicsLayer { alpha = (1f - state.progress / 0.65f).coerceIn(0f, 1f) }
                .then(if (!state.visible) Modifier.clearAndSetSemantics { } else Modifier),
            contentAlignment = Alignment.Center
        ) {
            if (!state.selection.ready) {
                CircularProgressIndicator()
            } else {
                ChatStartupContent(
                    welcome = rememberAssistChatWelcome(state, model),
                    mode = state.selection.mode,
                    modes = state.modes,
                    profiles = state.profiles,
                    selectedProfileUids = state.selection.profileUids,
                    onModeSelected = model::chooseStartupMode,
                    onOpenBatch = state.onOpenBatch,
                    batchAllowed = state.batchAllowed,
                    researchAllowed = !state.selection.privacySelected && !state.privacyLocked,
                    onProfileSelected = model::selectStartupProfile,
                    onManageProfiles = onManageProfiles,
                    modifier = Modifier.fillMaxSize(),
                    enabled = state.interactive,
                    savingSelection = state.visible && state.selection.updating,
                    onRemoveUnavailable = model::removeUnavailableStartupProfiles,
                    animate = state.animate,
                    notice = state.selection.notice,
                    onConfigureMode = if ((!state.selection.privacySelected || StartupChatSelectionPolicy.privateWorkflowBlocker(state.selection.mode) == null) &&
                        state.selection.mode in state.modes &&
                        state.selection.mode.isCountValid(state.selection.profileUids.size) &&
                        state.selection.profileUids.all { uid -> state.profiles.any { it.uid == uid } }
                    ) {
                        if (state.selection.mode == NewChatType.GITHUB) ({ githubSheet = true }) else model::openChatModelDialog
                    } else {
                        null
                    },
                    configurationLabel = when (state.selection.mode) {
                        NewChatType.GITHUB -> state.github?.let { "${it.owner}/${it.repo} · ${it.ref}" } ?: "Choose repository"
                        NewChatType.RESEARCH -> "Research options"
                        NewChatType.COMBINED -> "Combined options"
                        else -> "Chat options"
                    },
                    configurationContent = {
                        if (!state.selection.privacySelected && state.selection.mode == NewChatType.GITHUB && state.github != null) {
                            TextButton(onClick = model::openChatModelDialog, enabled = state.interactive) { Text("Chat options") }
                        }
                    },
                    profileModifier = Modifier.onGloballyPositioned { if (state.visible) state.geometry.source = it.boundsInRoot() }
                        .graphicsLayer { alpha = if (state.progress > 0f && state.hasProfileFlight) 0f else 1f }
                )
            }
        }
    }
    if (githubSheet && state.visible && !state.selection.privacySelected && state.selection.mode == NewChatType.GITHUB) {
        state.selection.profileUids.singleOrNull()?.let { profileUid ->
            ChatStartupGitHubSheet(
                profileUid = profileUid,
                selectedContext = state.github,
                onSelected = {
                    model.bindStartupGitHub(it)
                    githubSheet = false
                },
                onDismiss = { githubSheet = false },
                onManageConnections = onManageConnections
            )
        }
    }
}
