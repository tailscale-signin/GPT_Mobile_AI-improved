package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.voice.VoiceMicrophoneAction
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoiceSession
import dev.chungjungsoo.gptmobile.data.voice.VoiceState
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatScreen
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModel

internal data class VoiceChatDestinations(
    val localModels: () -> Unit,
    val evidenceAccess: () -> Unit,
    val profileSettings: (String) -> Unit,
    val conversation: (Int, Boolean) -> Unit
)

/** The full existing transcript and composer, retaining the same voice owner and room. */
@Composable
internal fun VoiceTranscriptScreen(
    model: ChatViewModel,
    engine: VoiceSession,
    translate: () -> Unit,
    canRecord: Boolean,
    enterDictation: () -> Unit,
    profileName: String,
    status: String,
    session: VoiceState,
    captions: Boolean,
    controls: VoiceMessageControls,
    spokenReplies: Boolean,
    changeSpokenReplies: (Boolean) -> Unit,
    showVoice: () -> Unit,
    microphone: () -> Unit,
    settings: () -> Unit,
    end: () -> Unit,
    destinations: VoiceChatDestinations,
    bottomInteractionContent: (@Composable () -> Unit)?,
    captionCursor: kotlinx.coroutines.flow.StateFlow<dev.chungjungsoo.gptmobile.data.voice.VoiceCaptionCursor>? = null
) {
    val capture = session.phase in setOf(VoicePhase.STARTING, VoicePhase.LISTENING, VoicePhase.FINALIZING) ||
        session.hasDraft &&
        session.submittedDraftRequestId == null
    val mic: @Composable () -> Unit = {
        val current = session.copy(phase = controls.phase)
        if (session.hasDraft && session.submittedDraftRequestId == null && current.phase in setOf(VoicePhase.REVIEWING, VoicePhase.PAUSED, VoicePhase.ERROR)) {
            IconButton(onClick = {
                engine.discardDraft()
                microphone()
            }, modifier = Modifier.testTag("voice_dictation_again")) {
                Icon(Icons.Rounded.Refresh, "Record again")
            }
        } else if (controls.phase == VoicePhase.SPEAKING && controls.active != null && session.replyComplete) {
            HybridMic(VoiceState(), canRecord, settings, enterDictation)
        } else {
            HybridMic(current, canRecord, settings, microphone)
        }
    }
    VoiceTranscriptFrame(profileName, spokenReplies, changeSpokenReplies, showVoice, settings, end, translate) {
        VoiceTranscriptFollow(session, controls, if (captions) captionCursor else null) {
            CompositionLocalProvider(LocalVoiceMessageControls provides controls, LocalHybridMicrophone provides mic) {
                ChatScreen(
                    chatViewModel = model,
                    onBackAction = end,
                    showTopBar = false,
                    onNavigateToLocalModels = destinations.localModels,
                    onReviewEvidenceAccess = destinations.evidenceAccess,
                    onProfileSettings = destinations.profileSettings,
                    onOpenConversation = destinations.conversation,
                    bottomInteractionContent = {
                        if (capture) {
                            HybridDictation(session, engine, model)
                        } else if (controls.phase == VoicePhase.SPEAKING || controls.phase == VoicePhase.PREPARING) {
                            if (session.readingDetails || controls.active == null) VoiceTranscriptCaptions(session, captions, captionCursor)
                            VoiceTransport(engine, session, controls.stop)
                        } else if (session.notice != null || session.phase == VoicePhase.ERROR || !canRecord) {
                            TextButton(onClick = settings) { Text(session.notice ?: status, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                        }
                        bottomInteractionContent?.invoke()
                    }
                )
            }
        }
    }
}

/** The caption preference affects the assistant; captured user words remain visible. */
@Composable
internal fun VoiceTranscriptCaptions(
    session: VoiceState,
    assistantCaptions: Boolean,
    captionCursor: kotlinx.coroutines.flow.StateFlow<dev.chungjungsoo.gptmobile.data.voice.VoiceCaptionCursor>? = null
) {
    if (session.phase in setOf(VoicePhase.LISTENING, VoicePhase.FINALIZING) || assistantCaptions && session.phase == VoicePhase.SPEAKING) {
        VoiceLiveCaptions(session, compact = true, modifier = Modifier.fillMaxWidth(), cursor = captionCursor)
    }
}

/** The production transcript shell also supplies content colors when navigation has no Surface. */
@Composable
internal fun VoiceTranscriptFrame(
    profileName: String,
    spokenReplies: Boolean,
    changeSpokenReplies: (Boolean) -> Unit,
    showVoice: () -> Unit,
    settings: () -> Unit,
    end: () -> Unit,
    translate: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onSurface) {
        Column(Modifier.safeDrawingPadding().testTag("voice_chat_transcript")) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                if (maxWidth < 348.dp || LocalDensity.current.fontScale > 1.35f) {
                    VoiceTranscriptToolbar(profileName, spokenReplies, changeSpokenReplies, showVoice, settings, end, translate = translate)
                } else {
                    HybridHeader(profileName, spokenReplies, changeSpokenReplies, showVoice, settings, end, translate)
                }
            }
            Box(Modifier.weight(1f)) { content() }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VoiceTranscriptToolbar(
    profileName: String,
    spokenReplies: Boolean,
    changeSpokenReplies: (Boolean) -> Unit,
    showVoice: () -> Unit,
    settings: () -> Unit,
    end: () -> Unit,
    compact: Boolean = WindowInsets.isImeVisible,
    translate: (() -> Unit)? = null
) {
    // A wrapping toolbar at large font scales can consume the transcript's entire IME viewport.
    // Keep the chat and its focused editor mounted while the toolbar changes size.
    if (compact) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = end, modifier = Modifier.testTag("voice_transcript_back")) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to chats") }
            IconButton(onClick = showVoice, modifier = Modifier.testTag("voice_transcript_show_voice")) { Icon(Icons.Rounded.GraphicEq, "Voice") }
            Text(
                "Auto read",
                modifier = Modifier.weight(1f).testTag("voice_transcript_auto_read_label"),
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            AutoReadSwitch(spokenReplies, changeSpokenReplies)
            IconButton(onClick = settings, modifier = Modifier.testTag("voice_transcript_settings")) { Icon(Icons.Rounded.Settings, "Voice settings") }
        }
        return
    }
    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = end, modifier = Modifier.testTag("voice_transcript_back")) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to chats") }
            Column(Modifier.weight(1f)) {
                Text("VOICE CHAT", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                Text(profileName, modifier = Modifier.testTag("voice_transcript_profile"), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = settings, modifier = Modifier.testTag("voice_transcript_settings")) { Icon(Icons.Rounded.Settings, "Voice settings") }
        }
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = showVoice, modifier = Modifier.testTag("voice_transcript_show_voice")) {
                Icon(Icons.Rounded.GraphicEq, null)
                Text("Voice")
            }
            if (translate != null) IconButton(onClick = translate) { Icon(Icons.Rounded.Translate, "Translate") }
            Text("Chat", modifier = Modifier.align(Alignment.CenterVertically).testTag("voice_transcript_chat"), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Auto read", modifier = Modifier.testTag("voice_transcript_auto_read_label"), style = MaterialTheme.typography.labelMedium)
                AutoReadSwitch(spokenReplies, changeSpokenReplies)
            }
        }
    }
}

@Composable
private fun AutoReadSwitch(spokenReplies: Boolean, changeSpokenReplies: (Boolean) -> Unit) {
    Switch(
        spokenReplies,
        changeSpokenReplies,
        modifier = Modifier.testTag("voice_chat_auto_read").semantics {
            contentDescription = "Speak new AI responses automatically"
        }
    )
}

@Composable
internal fun VoiceTranscriptOutputControls(status: String, action: VoiceMicrophoneAction, microphone: () -> Unit, listening: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(status, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        VoiceMicrophoneButton(action, microphone, Modifier.testTag("voice_transcript_microphone"), compact = true, stopLabel = "Stop reply", listening = listening)
    }
}

@Composable
private fun HybridHeader(
    profileName: String,
    spokenReplies: Boolean,
    changeSpokenReplies: (Boolean) -> Unit,
    showVoice: () -> Unit,
    settings: () -> Unit,
    end: () -> Unit,
    translate: (() -> Unit)?
) {
    var expanded by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = end, modifier = Modifier.testTag("voice_transcript_back")) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to chats")
        }
        Column(Modifier.weight(1f)) {
            Text("Voice chat", style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("voice_transcript_chat"))
            Text(profileName, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("voice_transcript_profile"))
        }
        OutlinedButton(onClick = showVoice, modifier = Modifier.testTag("voice_transcript_show_voice")) {
            Icon(Icons.Rounded.GraphicEq, null)
            Spacer(Modifier.width(6.dp))
            Text("Voice")
        }
        Box {
            IconButton(onClick = { expanded = true }, modifier = Modifier.testTag("voice_transcript_menu")) {
                Icon(Icons.Rounded.MoreVert, "Voice chat options")
            }
            DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                if (translate != null) {
                    DropdownMenuItem(
                        text = { Text("Translate") },
                        leadingIcon = { Icon(Icons.Rounded.Translate, null) },
                        onClick = {
                            expanded = false
                            translate()
                        }
                    )
                }
                DropdownMenuItem(
                    text = { Text("Auto read", Modifier.testTag("voice_transcript_auto_read_label")) },
                    trailingIcon = { AutoReadSwitch(spokenReplies, changeSpokenReplies) },
                    onClick = { changeSpokenReplies(!spokenReplies) }
                )
                DropdownMenuItem(
                    text = { Text("Voice settings") },
                    leadingIcon = { Icon(Icons.Rounded.Settings, null) },
                    onClick = {
                        expanded = false
                        settings()
                    },
                    modifier = Modifier.testTag("voice_transcript_settings")
                )
            }
        }
    }
}
