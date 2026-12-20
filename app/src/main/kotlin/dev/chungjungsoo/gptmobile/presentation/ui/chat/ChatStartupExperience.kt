package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.model.NewChatType
import dev.chungjungsoo.gptmobile.data.model.availableNewChatTypes
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyProfileEligibility
import dev.chungjungsoo.gptmobile.presentation.common.NewChatPrivacyOptions
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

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
    val privacyChecks: Map<String, PrivacyProfileEligibility.Decision>,
    val recheckPrivacy: () -> Unit,
    val transition: State<Float>,
    val selection: StartupChatSelection,
    val profiles: List<PlatformV2>,
    val modes: List<NewChatType>,
    val github: GitHubConversationContext?,
    val profileLabel: String,
    val animate: Boolean,
    val geometry: StartupProfileGeometry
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
internal fun rememberChatStartupExperience(model: ChatViewModel): ChatStartupExperience {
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
    val enabledProfiles = remember(profiles) { profiles.filter { it.enabled } }
    val blocker = remember(model, visible, selection, enabledProfiles, features, tools) {
        if (visible) model.startupSelectionBlocker(selection, enabledProfiles.associateBy { it.uid }, features, tools) else null
    }
    val room by model.chatRoom.collectAsStateWithLifecycle()
    val models by model.chatPlatformModels.collectAsStateWithLifecycle()
    val focused = LocalWindowInfo.current.isWindowFocused
    val selected = remember(selection.profileUids, enabledProfiles) { enabledProfiles.filter { it.uid in selection.profileUids } }
    val checkRoutes = visible && focused && selection.privacySelected && selection.ready && blocker == null
    var refresh by remember { mutableIntStateOf(0) }
    // Only check selected destinations. No draft text is part of a metadata check.
    var checks by remember(model, selected, models, checkRoutes, refresh) {
        mutableStateOf<Map<String, PrivacyProfileEligibility.Decision>>(emptyMap())
    }
    LaunchedEffect(model, selected, models, checkRoutes, refresh) {
        if (checkRoutes) {
            val slots = Semaphore(4)
            selected.forEach { profile ->
                launch {
                    val result = slots.withPermit { model.verifyStartupProfile(profile) }
                    ensureActive()
                    checks = checks + (profile.uid to result)
                }
            }
        }
    }
    val routesReady = !selection.privacySelected || checkRoutes && selection.profileUids.all { checks[it]?.eligible == true }
    val displayedProfiles = if (accepted) activeProfiles else selection.profileUids
    val primary = profiles.firstOrNull { it.uid == displayedProfiles.firstOrNull() }
    return ChatStartupExperience(
        destination = model.startupDestination,
        visible = visible,
        interactive = visible && StartupChatSelectionPolicy.canEdit(selection.ready, accepted, preparing.isNotEmpty(), loading.any { it == ChatViewModel.LoadingState.Loading }, selection.updating),
        canSubmit = blocker == null && !selection.updating && routesReady,
        privacyLocked = room.id > 0 && (room.privacyModeLocked || room.privacyModeEnabled),
        privacyChecks = checks,
        recheckPrivacy = { refresh++ },
        transition = rememberStartupExitProgress(visible, features.responseAnimation),
        selection = if (blocker == null || selection.notice != null) selection else selection.copy(notice = blocker),
        profiles = enabledProfiles,
        modes = modes,
        github = tools.github,
        profileLabel = (primary?.name ?: "AI profile") + if (displayedProfiles.size > 1) " +${displayedProfiles.size - 1}" else "",
        animate = features.responseAnimation,
        geometry = remember(model) { StartupProfileGeometry() }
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

@Composable
internal fun ChatStartupOverlay(
    state: ChatStartupExperience,
    model: ChatViewModel,
    onManageProfiles: () -> Unit,
    onManageConnections: () -> Unit,
    modifier: Modifier = Modifier
) {
    var githubSheet by rememberSaveable { mutableStateOf(false) }
    var privacyOptions by rememberSaveable { mutableStateOf(false) }
    if (privacyOptions && state.visible) {
        NewChatPrivacyOptions {
            privacyOptions = false
            state.recheckPrivacy()
        }
    }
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
                    mode = state.selection.mode,
                    modes = state.modes,
                    profiles = state.profiles,
                    selectedProfileUids = state.selection.profileUids,
                    privacySelected = state.selection.privacySelected,
                    privacyLocked = state.privacyLocked,
                    onPrivacyChanged = model::setStartupPrivacy,
                    onPrivacySettings = { privacyOptions = true },
                    privacyChecks = state.privacyChecks,
                    onRecheckPrivacy = state.recheckPrivacy,
                    onModeSelected = model::chooseStartupMode,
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
