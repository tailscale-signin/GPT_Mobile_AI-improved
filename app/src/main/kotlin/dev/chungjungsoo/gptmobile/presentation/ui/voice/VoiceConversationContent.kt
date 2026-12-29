package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.photos.PhotoGroup
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelState
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStatus
import dev.chungjungsoo.gptmobile.data.voice.SpeechLanguage
import dev.chungjungsoo.gptmobile.data.voice.SpeechLanguages
import dev.chungjungsoo.gptmobile.data.voice.VoiceInterruptionStatus
import dev.chungjungsoo.gptmobile.data.voice.VoiceMicrophoneAction
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoicePortugueseProfile
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionBackend
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionCompute
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionConfiguration
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionModel
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionTranscript
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecoveryAction
import dev.chungjungsoo.gptmobile.data.voice.VoiceState
import dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationPair
import dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationPrompt
import dev.chungjungsoo.gptmobile.data.voice.microphoneAction
import dev.chungjungsoo.gptmobile.presentation.common.FadingDropdownMenu as DropdownMenu
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingMotionEnabled
import dev.chungjungsoo.gptmobile.presentation.ui.chat.FreePhotoGallery
import dev.chungjungsoo.gptmobile.presentation.ui.chat.GhostWriter
import dev.chungjungsoo.gptmobile.presentation.ui.chat.LocalGhostDelivery
import dev.chungjungsoo.gptmobile.presentation.ui.chat.rememberGhostDelivery
import dev.chungjungsoo.gptmobile.presentation.ui.chat.rememberGhostText
import dev.chungjungsoo.gptmobile.presentation.ui.chat.rememberGhostWriter

internal data class VoiceConversationUiState(
    val profileName: String,
    val profiles: List<PlatformV2>,
    val selectedProfileId: String?,
    val captions: Boolean,
    val session: VoiceState,
    val status: String,
    val remaining: Int,
    val localModel: LocalVoiceModelState,
    val language: String,
    val recognitionReady: Boolean,
    val enabled: Boolean,
    val voiceReady: Boolean,
    val profileError: String?,
    val preferencesApplied: Boolean,
    val waitingApproval: Boolean,
    val draft: String,
    val outputLevel: kotlinx.coroutines.flow.StateFlow<Float?>? = null,
    val inputLevel: kotlinx.coroutines.flow.StateFlow<dev.chungjungsoo.gptmobile.data.voice.VoiceInputLevel>? = null,
    val captionCursor: kotlinx.coroutines.flow.StateFlow<dev.chungjungsoo.gptmobile.data.voice.VoiceCaptionCursor>? = null,
    val handsFreeInterruption: Boolean = false,
    val interruptionState: kotlinx.coroutines.flow.StateFlow<VoiceInterruptionStatus>? = null,
    val recognitionBackend: VoiceRecognitionBackend = SpeechLanguages.recognitionBackend(language),
    val recognitionConfiguration: VoiceRecognitionConfiguration = VoiceRecognitionConfiguration(),
    val replyLanguage: String = SpeechLanguages.default.tag,
    val portugueseProfile: VoicePortugueseProfile = VoicePortugueseProfile(),
    val textOnlyReply: Boolean = false,
    val replyAvailabilityNotice: String? = null,
    val translationMode: Boolean = false,
    val replyLanguageProfiles: List<SpeechLanguage> = SpeechLanguages.synthesis,
    val translationPair: VoiceTranslationPair = VoiceTranslationPair(),
    val translationModel: LocalVoiceModelState? = null,
    val pocketPortugalModel: LocalVoiceModelState? = null,
    val translationSetupNotice: String? = null,
    val translationRecognitionModel: LocalVoiceModelState? = null,
    val translationRecognitionConfiguration: VoiceRecognitionConfiguration? = VoiceRecognitionConfiguration(VoiceRecognitionModel.NEMOTRON_3_5, VoiceRecognitionCompute.CPU),
    val forcedAlignmentModel: LocalVoiceModelState? = null,
    val forcedAlignmentEnabled: Boolean = true,
    val portugueseModel: LocalVoiceModelState? = null,
    val portugueseModelEnabled: Boolean = true,
    val portugueseReplayReady: Boolean = false,
    val quickReplies: Boolean = true,
    val translationTextSize: Int = 36,
    val bilingualTranslation: Boolean = true,
    val portugueseSetupRequired: Boolean = false,
    val responseAnimation: Boolean = true,
    val replyEffort: dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort? = null,
    val clarification: VoiceClarification? = null,
    val photoGroups: List<PhotoGroup> = emptyList()
)

internal class VoiceConversationActions(
    val selectProfile: (String) -> Unit,
    val openSettings: () -> Unit,
    val showSettings: () -> Unit,
    val installLocalModel: () -> Unit,
    val cancelLocalModelInstall: () -> Unit,
    val changeDraft: (String) -> Unit,
    val sendDraft: () -> Unit,
    val listen: () -> Unit,
    val recordAgain: () -> Unit,
    val repair: (VoiceRecoveryAction) -> Unit,
    val openVoiceConfiguration: () -> Unit,
    val replay: () -> Unit,
    val openChat: () -> Unit,
    val toggleMicrophone: () -> Unit,
    val changeReplyLanguage: (String) -> Unit,
    val changeTranslationMode: (Boolean) -> Unit,
    val end: () -> Unit,
    val changeTranslationPair: (VoiceTranslationPair) -> Unit = {},
    val changePortugueseProfile: (VoicePortugueseProfile) -> Unit = {},
    val installTranslationModel: () -> Unit = {},
    val cancelTranslationModel: () -> Unit = {},
    val installPocketPortugal: () -> Unit = {},
    val cancelPocketPortugal: () -> Unit = {},
    val useLocalTranslationRecognition: () -> Unit = {},
    val cancelTranslationRecognition: () -> Unit = {},
    val installForcedAlignment: () -> Unit = {},
    val cancelForcedAlignment: () -> Unit = {},
    val removeForcedAlignment: () -> Unit = {},
    val changeCaptions: (Boolean) -> Unit = {},
    val installPortugueseModel: () -> Unit = {},
    val cancelPortugueseModel: () -> Unit = {},
    val removePortugueseModel: () -> Unit = {},
    val sendFollowUp: (String, String) -> Unit = { _, _ -> }
)

@Composable
internal fun VoiceConversationScreen(state: VoiceConversationUiState, actions: VoiceConversationActions, roomId: Int = 0) = key(roomId) {
    val activity by rememberVoiceActivityColorFraction(voiceActivityActive(state.session))
    val colors = voiceActivityColorScheme(MaterialTheme.colorScheme, activity)
    Column(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(
                listOf(colors.background, colors.primary.copy(alpha = .045f).compositeOver(colors.background), colors.background)
            )
        ).safeDrawingPadding()
            .padding(horizontal = 16.dp, vertical = 8.dp).testTag("voice_chat_screen"),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        VoiceConversationHeader(state, actions)
        MaterialTheme(colorScheme = colors) {
            CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                    val density = LocalDensity.current
                    val compact = maxHeight < 420.dp || density.fontScale > 1.3f
                    val typography = MaterialTheme.typography
                    // The scrollable prompt must initially show its label and at least one line of dictation.
                    val firstSourceLine = with(density) { typography.labelMedium.lineHeight.toDp() + typography.bodyLarge.lineHeight.toDp() } + 8.dp
                    val sourceHeight = maxOf(maxHeight * .30f, firstSourceLine.coerceAtMost(maxHeight))
                    val replyHeight = maxHeight * .48f
                    val questionHeight = (maxHeight * .8f).coerceAtMost(480.dp)
                    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                        VoiceTranslationSource(state.session.translationPrompt.takeIf { state.translationMode && state.bilingualTranslation }, state.session.recognitionTranscript, Modifier.widthIn(max = 560.dp).fillMaxWidth().heightIn(max = sourceHeight))
                        VoiceConversationStatus(state, actions, compact, Modifier.weight(1f).fillMaxWidth())
                        val allowReplies = !state.translationMode && !state.waitingApproval && state.session.canOfferFollowUp()
                        if (allowReplies && state.clarification != null) {
                            VoiceClarificationPanel(state.clarification, state.session, questionHeight)
                        } else {
                            if (state.translationMode || state.textOnlyReply) {
                                VoiceTranslationReply(state, compact, Modifier.widthIn(max = 560.dp).fillMaxWidth().heightIn(max = replyHeight), visible = state.captions || state.textOnlyReply)
                            }
                            if (allowReplies && state.quickReplies) {
                                VoiceQuickReplyBar(state.session.reply, actions.sendFollowUp, state.replyEffort)
                            }
                        }
                        state.replyAvailabilityNotice?.let {
                            Text(it, Modifier.widthIn(max = 560.dp).testTag("voice_reply_availability"), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                        }
                    }
                }
            }
        }
        VoiceConversationControls(state, actions)
    }
}

@Composable
private fun VoiceTranslationSource(prompt: VoiceTranslationPrompt?, timing: VoiceRecognitionTranscript?, modifier: Modifier) {
    val latest by rememberUpdatedState(prompt)
    val latestTiming by rememberUpdatedState(timing)
    var timingSnapshot by remember { mutableStateOf<VoiceRecognitionTranscript?>(null) }
    timingSnapshot?.let { VoiceRecognitionTimingsDialog(it) { timingSnapshot = null } }
    val target = remember { MutableTransitionState<Long?>(null) }
    target.targetState = prompt?.captureId
    val transition = rememberTransition(target, label = "Translation source")
    transition.AnimatedContent(
        modifier = modifier,
        contentAlignment = Alignment.TopCenter,
        transitionSpec = { (fadeIn(tween(750)) togetherWith fadeOut(tween(250))).using(null) }
    ) { captureId ->
        if (captureId != null) {
            var lastWords by remember(captureId) { mutableStateOf("") }
            val words = latest?.takeIf { it.captureId == captureId }?.text ?: lastWords
            SideEffect { lastWords = words }
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("You", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(words, Modifier.testTag("voice_translation_source"), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurface)
                val observed = latestTiming?.takeIf { latest?.captureId == captureId && it.text == words && it.timings.isNotEmpty() }
                if (observed != null) TextButton(onClick = { timingSnapshot = observed }) { Text("Timing") }
            }
        }
    }
}

/** Keep one clock for the displayed text across all its lines and layouts. */
@Composable
internal fun rememberVoiceReplyWriter(session: VoiceState, enabled: Boolean, text: String = session.reply): GhostWriter? = rememberGhostWriter(
    identity = session.captionPresentationId,
    text = text,
    streaming = session.awaitingReply && !session.replyComplete,
    enabled = enabled && text.isNotBlank() && LocalReadingMotionEnabled.current && !LocalReadingComfort.current.reduceDecorativeEffects
)

@Composable
private fun VoiceTranslationReply(state: VoiceConversationUiState, compact: Boolean, modifier: Modifier, visible: Boolean = true) {
    val current = state.session
    var previous by remember(state.translationMode, state.selectedProfileId) { mutableStateOf<VoiceState?>(null) }
    if (current.reply.isNotBlank() && (previous?.reply != current.reply || previous?.readingDetails != current.readingDetails)) {
        SideEffect {
            previous = VoiceState(reply = current.reply, readingDetails = current.readingDetails, replyComplete = true, captionPresentationId = current.captionPresentationId)
        }
    }
    val writer = if (state.translationMode) rememberVoiceReplyWriter(current, visible && state.responseAnimation) else null
    // A silent reply can arrive in one snapshot before the caption reader mounts.
    val delivery = if (state.translationMode) null else rememberGhostDelivery(current.captionPresentationId, current.awaitingReply && !current.replyComplete, current.reply.isNotBlank())
    if (!visible) return
    val display = current.takeIf { it.reply.isNotBlank() } ?: previous ?: return
    if (state.translationMode) {
        val showingPrevious = current.reply.isBlank()
        val label = if (showingPrevious) "Previous translation" else "Translation"
        var fullScreen by remember { mutableStateOf(false) }
        if (fullScreen) {
            androidx.compose.ui.window.Dialog(
                onDismissRequest = { fullScreen = false },
                properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
            ) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp)) {
                        TextButton(onClick = { fullScreen = false }) { Text("Close") }
                        if (showingPrevious) Text(label, style = MaterialTheme.typography.labelMedium)
                        if (!showingPrevious && state.bilingualTranslation) {
                            state.session.translationPrompt?.text?.let {
                                Text(it, style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                        val ghost = rememberGhostText(0, display.reply.length, writer)
                        Text(display.reply, ghost.modifier, style = androidx.compose.ui.text.TextStyle(fontSize = state.translationTextSize.sp), onTextLayout = ghost.layout)
                    }
                }
            }
        }
        Column(modifier.verticalScroll(rememberScrollState()).padding(12.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            val ghost = rememberGhostText(0, display.reply.length, writer)
            Text(
                display.reply,
                Modifier.testTag("voice_caption_text").then(ghost.modifier),
                style = androidx.compose.ui.text.TextStyle(fontSize = state.translationTextSize.sp),
                color = MaterialTheme.colorScheme.onSurface,
                onTextLayout = ghost.layout
            )
            TextButton(onClick = { fullScreen = true }) { Text("Full screen") }
        }
    } else {
        CompositionLocalProvider(LocalGhostDelivery provides delivery) {
            VoiceLiveCaptions(display, compact, modifier, state.captionCursor.takeIf { display === current }, replyOnly = true, responseAnimation = state.responseAnimation)
        }
    }
}

@Composable
private fun VoiceConversationHeader(state: VoiceConversationUiState, actions: VoiceConversationActions) {
    Row(Modifier.widthIn(max = 640.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = actions.end) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to chats", tint = MaterialTheme.colorScheme.onSurface) }
        VoiceProfilePicker(state, actions.selectProfile, Modifier.weight(1f))
        IconButton(onClick = actions.openSettings, enabled = state.preferencesApplied) {
            Icon(Icons.Rounded.Settings, "Voice settings", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun VoiceProfilePicker(state: VoiceConversationUiState, select: (String) -> Unit, modifier: Modifier = Modifier) {
    var expanded by remember { mutableStateOf(false) }
    val enabled = state.preferencesApplied && !state.session.awaitingReply && state.profiles.isNotEmpty()
    Box(modifier) {
        Surface(
            onClick = { expanded = true },
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().testTag("voice_profile_picker")
                .semantics { contentDescription = "AI profile: ${state.profileName}" },
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = .2f))
        ) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("VOICE CHAT", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    Text(state.profileName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Icon(Icons.Rounded.ArrowDropDown, null, Modifier.size(20.dp))
            }
        }
        DropdownMenu(expanded && enabled, onDismissRequest = { expanded = false }, modifier = Modifier.widthIn(min = 220.dp, max = 320.dp).heightIn(max = 320.dp)) {
            state.profiles.forEach { profile ->
                DropdownMenuItem(
                    text = { Text(profile.name.ifBlank { profile.model }, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    trailingIcon = { if (profile.uid == state.selectedProfileId) Icon(Icons.Rounded.Check, "Selected", tint = MaterialTheme.colorScheme.primary) },
                    onClick = {
                        expanded = false
                        if (profile.uid != state.selectedProfileId) select(profile.uid)
                    }
                )
            }
        }
    }
}

@Composable
private fun VoiceConversationStatus(state: VoiceConversationUiState, actions: VoiceConversationActions, compact: Boolean, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val landscape = maxWidth >= 600.dp && maxWidth > maxHeight
        val status: @Composable () -> Unit = {
            VoiceStatusChip(state)
            Text(
                voiceListeningHint(state.session, state.handsFreeInterruption),
                Modifier.padding(top = 6.dp, bottom = 10.dp),
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center
            )
            VoiceWave(state.session, Modifier.widthIn(max = 420.dp).fillMaxWidth().height(if (compact) 64.dp else 104.dp).clearAndSetSemantics {}, state.outputLevel, state.inputLevel)
        }
        val content: @Composable () -> Unit = {
            val showingInput = state.session.phase in setOf(VoicePhase.STARTING, VoicePhase.LISTENING, VoicePhase.FINALIZING, VoicePhase.REVIEWING) || state.session.hasDraft
            if (!state.translationMode && state.clarification == null && (showingInput || state.captions && !state.textOnlyReply)) {
                VoiceLiveCaptions(state.session, compact, Modifier.widthIn(max = 560.dp).fillMaxWidth(), state.captionCursor)
            }
            if (state.photoGroups.isNotEmpty() && !state.translationMode && !state.waitingApproval && (!showingInput || state.session.canAnswerTranscriptQuestion())) {
                key(state.session.captionPresentationId) { FreePhotoGallery(state.photoGroups, Modifier.widthIn(max = 560.dp)) }
            }
            VoiceConversationSetup(state, actions)
            VoiceConversationRecovery(state, actions)
        }
        if (landscape) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(.8f).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) { status() }
                Column(Modifier.weight(1.2f).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) { content() }
            }
        } else {
            Column(
                Modifier.widthIn(max = 560.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)
            ) {
                status()
                content()
            }
        }
    }
}

@Composable
private fun VoiceStatusChip(state: VoiceConversationUiState) {
    val colors = MaterialTheme.colorScheme
    val accent = if (state.session.phase == VoicePhase.ERROR) colors.error else colors.primary
    Surface(shape = CircleShape, color = accent.copy(alpha = .08f), border = BorderStroke(1.dp, accent.copy(alpha = .12f))) {
        Row(
            Modifier.padding(horizontal = 18.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(6.dp).background(accent, CircleShape))
            Text(
                state.status,
                Modifier.semantics { if (state.remaining == 0) liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.titleSmall,
                color = accent,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun VoiceConversationSetup(state: VoiceConversationUiState, actions: VoiceConversationActions) {
    state.profileError?.let { reason ->
        Text(reason, Modifier.padding(top = 16.dp).widthIn(max = 360.dp), color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
        TextButton(onClick = actions.openSettings) { Text("Choose another AI profile") }
        TextButton(onClick = actions.openChat) { Text("Review profile in chat") }
    }
    if (state.translationMode && state.translationPair.requiresExplicitSource && state.translationPair.sourceLanguage == null) {
        Text("Choose the spoken Portuguese variety in Translation languages before starting the microphone.", Modifier.testTag("voice_translation_source_required"), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        return
    }
    if (state.translationMode && state.recognitionBackend == VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE) {
        VoiceTranslationRecognitionSetup(
            state.translationRecognitionModel,
            state.recognitionBackend,
            state.recognitionConfiguration,
            actions.useLocalTranslationRecognition,
            actions.cancelTranslationRecognition,
            Modifier.padding(top = 16.dp),
            enabled = state.preferencesApplied,
            targetConfiguration = state.translationRecognitionConfiguration
        )
    }
    if (!state.recognitionReady) {
        Spacer(Modifier.height(16.dp))
        if (state.recognitionBackend == VoiceRecognitionBackend.LOCAL_MOONSHINE) {
            LocalVoiceSetupCard(state.localModel, actions.installLocalModel, actions.cancelLocalModelInstall, {}, model = state.recognitionConfiguration.model, compute = state.recognitionConfiguration.compute)
            if (!state.recognitionConfiguration.model.supportsLanguage(state.language)) {
                TextButton(onClick = actions.showSettings) { Text("Choose a supported recognition language") }
            }
        } else if (!state.translationMode) {
            Text("Android offline recognition is unavailable on this phone. Choose a local model that supports your recognition language.", Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = actions.showSettings) { Text("Choose speech language") }
        }
    }
}

@Composable
private fun VoiceConversationRecovery(state: VoiceConversationUiState, actions: VoiceConversationActions) {
    val interruption = state.interruptionState?.collectAsStateWithLifecycle()?.value
    if (state.handsFreeInterruption && state.session.phase == VoicePhase.SPEAKING && interruption == VoiceInterruptionStatus.UNAVAILABLE) {
        Text("Hands-free interruption needs local speech and echo cancellation on this audio route. Tap Stop to end the reply.", Modifier.testTag("voice_interruption_unavailable"), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
    }
    if (state.session.hasDraft && state.session.phase != VoicePhase.REVIEWING) {
        TextButton(onClick = actions.listen, enabled = state.enabled && state.voiceReady && state.preferencesApplied) { Text("Review captured text") }
    }
    if (state.session.phase == VoicePhase.REVIEWING) {
        OutlinedTextField(state.draft, actions.changeDraft, label = { Text("Heard text · editable") }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp), minLines = 2, maxLines = 20)
        Button(onClick = actions.sendDraft, enabled = state.draft.isNotBlank()) { Text("Send") }
        TextButton(onClick = actions.recordAgain) { Text("Record again") }
    }
    state.session.notice?.let {
        Text(it, Modifier.padding(top = 16.dp).widthIn(max = 360.dp), style = MaterialTheme.typography.bodyMedium, color = if (state.remaining > 0) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
    }
    if (state.portugueseSetupRequired) {
        when (state.portugueseModel?.status) {
            LocalVoiceModelStatus.READY -> Unit
            LocalVoiceModelStatus.CHECKING -> Text("Checking Portuguese voices…", style = MaterialTheme.typography.bodySmall)
            LocalVoiceModelStatus.DOWNLOADING -> {
                Text("Downloading Portuguese voices…", style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = actions.cancelPortugueseModel) { Text("Cancel Portuguese download") }
            }
            else -> {
                TextButton(
                    onClick = actions.installPortugueseModel,
                    enabled = state.portugueseModelEnabled && !state.session.awaitingReply,
                    modifier = Modifier.testTag("voice_portuguese_download_recovery")
                ) {
                    Text(if (state.portugueseModel?.status == LocalVoiceModelStatus.FAILED) "Retry Portuguese voices" else "Download Portuguese voices")
                }
                state.portugueseModel?.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
    state.session.recoveryAction?.let { action ->
        TextButton(onClick = { actions.repair(action) }) { Text(voiceRepairLabel(action)) }
        TextButton(onClick = actions.openVoiceConfiguration) { Text("Change voice configuration") }
        TextButton(onClick = actions.listen, enabled = state.remaining == 0) { Text("Try microphone after repair") }
    }
    if ((!state.textOnlyReply || state.portugueseReplayReady) && state.session.reply.isNotBlank() && state.session.phase in setOf(VoicePhase.PAUSED, VoicePhase.ERROR)) {
        IconButton(onClick = actions.replay, modifier = Modifier.testTag("voice_replay_reply")) {
            Icon(Icons.Rounded.Replay, contentDescription = "Restart reply", modifier = Modifier.size(20.dp))
        }
    }
    if (state.waitingApproval || state.session.phase == VoicePhase.ERROR || !state.enabled || !state.recognitionReady) TextButton(onClick = actions.openChat) { Text("Continue in chat") }
}

private fun voiceListeningHint(state: VoiceState, handsFreeInterruption: Boolean): String = when {
    state.phase == VoicePhase.PREPARING -> "Your reply is getting ready to play"
    state.phase == VoicePhase.SPEAKING -> if (handsFreeInterruption) "Speak to interrupt when echo cancellation is available" else "Tap Stop to end the reply"
    state.phase == VoicePhase.LISTENING -> "Go ahead, I’m listening."
    state.phase == VoicePhase.THINKING -> "Preparing your reply"
    state.muted -> "Tap the microphone when you’re ready to speak"
    else -> "Use the microphone when you are ready"
}

@Composable
private fun VoiceConversationControls(state: VoiceConversationUiState, actions: VoiceConversationActions) {
    var choosingLanguage by rememberSaveable { mutableStateOf(false) }
    val action = state.session.microphoneAction
    val canSelect = state.preferencesApplied && action == VoiceMicrophoneAction.LISTEN
    Column(
        Modifier.fillMaxWidth().padding(top = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(Modifier.size(112.dp), contentAlignment = Alignment.Center) {
            VoiceMicrophoneButton(
                action = action,
                onClick = actions.toggleMicrophone,
                enabled = action != VoiceMicrophoneAction.LISTEN || state.enabled && state.voiceReady && state.preferencesApplied && state.recognitionReady && state.session.phase != VoicePhase.REVIEWING,
                modifier = Modifier.size(88.dp).testTag("voice_microphone_toggle"),
                iconSize = 44.dp,
                listening = state.session.phase == VoicePhase.LISTENING
            )
        }
        Row(Modifier.widthIn(max = 420.dp).fillMaxWidth(), verticalAlignment = Alignment.Top) {
            VoiceControl(
                "Captions",
                Icons.Rounded.ClosedCaption,
                { actions.changeCaptions(!state.captions) },
                Modifier.weight(1f).testTag("voice_captions_toggle").semantics {
                    role = Role.Switch
                    toggleableState = if (state.captions) ToggleableState.On else ToggleableState.Off
                    stateDescription = if (state.captions) "AI captions on" else "AI captions off"
                },
                enabled = state.preferencesApplied,
                active = state.captions
            )
            VoiceControl("Text chat", Icons.Rounded.ChatBubbleOutline, actions.openChat, Modifier.weight(1f))
            val language = if (state.translationMode) {
                val pair = state.translationPair.normalized()
                "${voiceReplyLanguageLabel(pair.baseLanguage, pair.portugueseProfile)} ↔ ${voiceReplyLanguageLabel(pair.translationLanguage, pair.portugueseProfile)}"
            } else {
                voiceReplyLanguageLabel(state.replyLanguage, state.portugueseProfile)
            }
            VoiceControl(
                language,
                Icons.Rounded.Language,
                { choosingLanguage = true },
                Modifier.weight(1f).testTag("voice_reply_language").semantics {
                    contentDescription = if (state.translationMode) "Translation languages: $language" else "Reply language: $language"
                },
                canSelect
            )
        }
    }
    if (choosingLanguage && canSelect) {
        VoiceReplyLanguageDialog(
            state.replyLanguage, state.translationMode, actions.changeTranslationMode, select = {
                actions.changeReplyLanguage(it)
                choosingLanguage = false
            }, dismiss = { choosingLanguage = false }, profiles = state.replyLanguageProfiles,
            translationPair = state.translationPair,
            changeTranslationPair = actions.changeTranslationPair,
            translationModel = state.translationModel,
            pocketPortugalModel = state.pocketPortugalModel,
            installTranslationModel = actions.installTranslationModel,
            cancelTranslationModel = actions.cancelTranslationModel,
            installPocketPortugal = actions.installPocketPortugal,
            cancelPocketPortugal = actions.cancelPocketPortugal,
            translationSetupNotice = state.translationSetupNotice,
            translationRecognitionModel = state.translationRecognitionModel,
            translationRecognitionConfiguration = state.translationRecognitionConfiguration,
            recognitionBackend = state.recognitionBackend,
            recognitionConfiguration = state.recognitionConfiguration,
            useLocalTranslationRecognition = actions.useLocalTranslationRecognition,
            cancelTranslationRecognition = actions.cancelTranslationRecognition,
            forcedAlignmentModel = state.forcedAlignmentModel,
            forcedAlignmentEnabled = state.forcedAlignmentEnabled,
            installForcedAlignment = actions.installForcedAlignment,
            cancelForcedAlignment = actions.cancelForcedAlignment,
            removeForcedAlignment = actions.removeForcedAlignment,
            portugueseProfile = state.portugueseProfile,
            changePortugueseProfile = actions.changePortugueseProfile,
            portugueseModel = state.portugueseModel,
            portugueseModelEnabled = state.portugueseModelEnabled,
            installPortugueseModel = actions.installPortugueseModel,
            cancelPortugueseModel = actions.cancelPortugueseModel,
            removePortugueseModel = actions.removePortugueseModel
        )
    } else if (choosingLanguage) {
        androidx.compose.runtime.LaunchedEffect(Unit) { choosingLanguage = false }
    }
}

@Composable
private fun VoiceControl(label: String, image: ImageVector, click: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, active: Boolean = true) {
    TextButton(onClick = click, enabled = enabled, modifier = modifier, colors = ButtonDefaults.textButtonColors(contentColor = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(image, null, Modifier.size(22.dp))
            Text(label, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}
