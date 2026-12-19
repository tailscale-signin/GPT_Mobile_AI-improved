package dev.chungjungsoo.gptmobile.presentation.ui.benchmark

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.NewChatType
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatInputBox
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatProfileDock
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatStartupBackdrop
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatStartupContent
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatStartupProfileFlight
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatStartupProfileToken
import dev.chungjungsoo.gptmobile.presentation.ui.chat.IntelligenceEffortControls
import dev.chungjungsoo.gptmobile.presentation.ui.chat.startupExitProgress

/**
 * Rendering-only benchmark with synthetic acceptance from the real composer's Send callback.
 * No ViewModel, provider, repository, tools or inference runs. Completion measures UI frames,
 * not production admission, model latency, first-token time or a successful conversation.
 */
@Composable
internal fun StartupChatBenchmarkFixture() {
    val profiles = remember {
        listOf(
            PlatformV2(uid = "startup-local", name = "Benchmark local profile", compatibleType = ClientType.LLAMA, model = "rendering-fixture"),
            PlatformV2(uid = "startup-cloud", name = "Benchmark cloud profile", model = "rendering-fixture")
        )
    }
    val modes = remember { listOf(NewChatType.SINGLE, NewChatType.MULTI_CHAT, NewChatType.COMBINED, NewChatType.GITHUB, NewChatType.RESEARCH) }
    var mode by remember { mutableStateOf(NewChatType.SINGLE) }
    var selectedUids by remember { mutableStateOf(listOf("startup-local")) }
    var accepted by remember { mutableStateOf(false) }
    var source by remember { mutableStateOf<Rect?>(null) }
    var frozenSource by remember { mutableStateOf<Rect?>(null) }
    var destination by remember { mutableStateOf<Rect?>(null) }
    var rootOrigin by remember { mutableStateOf(Offset.Zero) }
    var effort by remember { mutableStateOf<IntelligenceEffort?>(IntelligenceEffort.INSTANT) }
    val input = rememberTextFieldState("Measure the startup rendering transition.")
    val progress = startupExitProgress(startupVisible = !accepted, animate = true)
    val profileName = profiles.first { it.uid == selectedUids.first() }.name
    val canSend = !accepted && mode.isCountValid(selectedUids.size)
    val hasFlight = frozenSource?.isEmpty == false && destination?.isEmpty == false

    Box(
        Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }
            .onGloballyPositioned { rootOrigin = it.positionInRoot() }
            .testTag(if (accepted && progress >= 1f) "startup_benchmark_complete" else "startup_benchmark_ready")
    ) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 56.dp), contentAlignment = Alignment.CenterStart) {
                ChatStartupProfileToken(
                    profileName,
                    mode,
                    Modifier.fillMaxWidth().onGloballyPositioned { destination = it.boundsInRoot() }
                        .graphicsLayer { alpha = if (!accepted || hasFlight && progress < 1f) 0f else progress }
                )
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (progress < 1f) ChatStartupBackdrop(mode, Modifier.fillMaxSize().graphicsLayer { alpha = 1f - progress })
                if (progress < 0.65f) {
                    ChatStartupContent(
                        mode = mode,
                        modes = modes,
                        profiles = profiles,
                        selectedProfileUids = selectedUids,
                        onModeSelected = { mode = it },
                        onProfileSelected = { uid ->
                            selectedUids = when {
                                mode in setOf(NewChatType.SINGLE, NewChatType.GITHUB) -> listOf(uid)
                                uid in selectedUids && selectedUids.size > 1 -> selectedUids - uid
                                uid !in selectedUids -> selectedUids + uid
                                else -> selectedUids
                            }
                        },
                        onManageProfiles = {},
                        modifier = Modifier.fillMaxSize().graphicsLayer { alpha = (1f - progress / 0.65f).coerceIn(0f, 1f) }
                            .then(if (accepted) Modifier.clearAndSetSemantics { } else Modifier),
                        enabled = !accepted,
                        profileModifier = Modifier.onGloballyPositioned { if (!accepted) source = it.boundsInRoot() }
                            .graphicsLayer { alpha = if (accepted && hasFlight) 0f else 1f }
                    )
                }
                if (accepted) {
                    Text(
                        "Synthetic accepted turn · rendering only",
                        modifier = Modifier.align(Alignment.TopStart).padding(24.dp).graphicsLayer { alpha = progress },
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
            // One mounted production composer and the dock's reserved footprint across acceptance.
            ChatInputBox(
                inputState = input,
                sendButtonEnabled = canSend,
                composerActions = { leading, trailing ->
                    IntelligenceEffortControls(effort, { effort = it }, leadingActions = leading, trailingActions = trailing)
                },
                onSendButtonClick = {
                    if (canSend) {
                        frozenSource = source?.takeUnless { it.isEmpty }
                        accepted = true
                    }
                }
            )
            if (selectedUids.size > 1) {
                ChatProfileDock(
                    profileUids = selectedUids,
                    names = profiles.associate { it.uid to it.name },
                    selectedUid = null,
                    pausedUids = emptySet(),
                    generatingUids = emptySet(),
                    combined = mode == NewChatType.COMBINED,
                    combinedGenerating = false,
                    onSelect = {},
                    onPause = null,
                    modifier = Modifier.graphicsLayer {
                        alpha = progress
                        translationY = (1f - progress) * 24.dp.toPx()
                    }
                        .then(if (!accepted) Modifier.clearAndSetSemantics { } else Modifier),
                    enabled = accepted
                )
            }
        }
        ChatStartupProfileFlight(profileName, mode, frozenSource, destination, rootOrigin, progress)
    }
}
