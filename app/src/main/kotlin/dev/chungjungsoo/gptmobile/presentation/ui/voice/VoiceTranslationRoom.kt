package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.voice.VoiceMessageIdentity
import dev.chungjungsoo.gptmobile.data.voice.VoiceMicrophoneAction
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoiceSession
import dev.chungjungsoo.gptmobile.data.voice.VoiceState
import dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationPair
import dev.chungjungsoo.gptmobile.data.voice.microphoneAction
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModel

internal enum class TranslationLayout(val title: String) {
    AUTO("Auto"),
    TWO_MICS("Two mics"),
    FACE_TO_FACE("Face to face"),
    SHOW("Show")
}

@Composable
internal fun VoiceTranslationRoom(
    model: ChatViewModel,
    engine: VoiceSession,
    state: VoiceState,
    controls: VoiceMessageControls,
    pair: VoiceTranslationPair,
    change: (VoiceTranslationPair) -> Unit,
    composer: androidx.compose.runtime.MutableState<String>,
    captionEnabled: Boolean,
    bilingual: Boolean,
    spoken: Boolean,
    changeSpoken: (Boolean) -> Unit,
    displaySize: Int,
    resize: (Int) -> Unit,
    ready: Boolean,
    recognitionReady: Boolean,
    speechReady: (String) -> Boolean,
    status: String,
    notice: String?,
    microphone: () -> Unit,
    settings: () -> Unit,
    close: () -> Unit,
    interactions: (@Composable () -> Unit)?
) {
    val room by model.chatRoom.collectAsStateWithLifecycle()
    val messages by model.groupedMessages.collectAsStateWithLifecycle()
    val colors = MaterialTheme.colorScheme
    BackHandler(onBack = close)
    Surface(Modifier.fillMaxSize(), color = colors.background, contentColor = colors.onSurface) {
        if (!pair.setupComplete) {
            TranslationSetup(pair, change, spoken, changeSpoken, settings, close)
            return@Surface
        }
        val lines = remember(room.id, messages) { translationHistory(room.id, messages) }
        val ephemeral = room.isTemporary || room.privacyModeEnabled || room.privacyModeLocked
        val export = rememberTranslationExport(lines, !ephemeral)
        var layout by rememberSaveable(room.id) { mutableStateOf(if (pair.requiresExplicitSource) TranslationLayout.TWO_MICS else TranslationLayout.AUTO) }
        var showId by rememberSaveable(room.id) { mutableStateOf<Int?>(null) }
        var lastShown by rememberSaveable(room.id) { mutableStateOf<Int?>(null) }
        var text by composer
        var direction by remember { mutableStateOf(false) }
        var expanded by remember { mutableStateOf(false) }
        val latest = lines.lastOrNull()
        var heard by remember(state.captionPresentationId) { mutableStateOf<VoiceMessageIdentity?>(null) }
        if (state.phase == VoicePhase.SPEAKING && controls.active != null) {
            androidx.compose.runtime.SideEffect { heard = controls.active }
        }
        val captionOwner = when {
            !captionEnabled -> null
            state.phase == VoicePhase.SPEAKING -> controls.active
            state.phase == VoicePhase.PAUSED && state.followUpsReady -> heard
            else -> null
        }
        val face = layout == TranslationLayout.FACE_TO_FACE
        val display = showId?.let { id -> lines.firstOrNull { it.answer.id == id } }
            ?: latest?.takeIf { (face || layout == TranslationLayout.SHOW) && lastShown != it.answer.id }
        val available = state.microphoneAction == VoiceMicrophoneAction.LISTEN && state.submittedDraftRequestId == null
        val recording = state.phase in setOf(VoicePhase.STARTING, VoicePhase.LISTENING, VoicePhase.FINALIZING)
        if (display != null && !recording && !state.hasDraft) {
            androidx.compose.runtime.SideEffect { engine.stopAutomaticListening() }
            TranslationDisplay(display, face, displaySize, resize, engine, state, controls, captionOwner == display.answer.voiceIdentity()) {
                showId = null
                lastShown = latest?.answer?.id
            }
            return@Surface
        }
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().testTag("translation_room")) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = close) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Return to voice chat") }
                Text("Translate", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconButton(onClick = { showId = latest?.answer?.id }, enabled = latest != null && !recording && !state.hasDraft) { Icon(Icons.Rounded.Fullscreen, "Show latest translation") }
                Box {
                    IconButton(onClick = { expanded = true }, modifier = Modifier.testTag("translation_menu")) {
                        Icon(Icons.Rounded.MoreVert, "Translation options")
                    }
                    TranslationOptions(
                        expanded, { expanded = false }, layout, pair, available, change,
                        select = { next ->
                            layout = next
                            lastShown = null
                            if (next == TranslationLayout.AUTO && !pair.requiresExplicitSource) change(pair.copy(sourceLanguage = null))
                            if (next != TranslationLayout.AUTO) {
                                engine.stopAutomaticListening()
                                if (pair.handsFree) change(pair.copy(handsFree = false))
                            }
                        },
                        spoken = spoken,
                        changeSpoken = changeSpoken,
                        recognitionReady = recognitionReady,
                        speechReady = speechReady,
                        settings = settings,
                        export = export.takeIf { !ephemeral && lines.isNotEmpty() }
                    )
                }
            }
            TranslationLanguages(pair, change, available)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                Box {
                    TextButton(onClick = { direction = true }, enabled = available, modifier = Modifier.testTag("translation_direction")) {
                        val source = pair.sourceLanguage
                        val label = when {
                            source != null -> "From " + languageName(source, pair.requiresExplicitSource)
                            pair.requiresExplicitSource -> "Choose input language"
                            layout == TranslationLayout.TWO_MICS -> "Two mics"
                            else -> "Auto-detect"
                        }
                        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Icon(Icons.Rounded.ExpandMore, null)
                    }
                    DropdownMenu(direction, onDismissRequest = { direction = false }) {
                        val sources = if (pair.requiresExplicitSource) listOf(pair.baseLanguage, pair.translationLanguage) else listOf(null, pair.baseLanguage, pair.translationLanguage)
                        sources.forEach { tag ->
                            DropdownMenuItem(
                                text = { Text(tag?.let { languageName(it, pair.requiresExplicitSource) } ?: "Auto-detect") },
                                onClick = {
                                    direction = false
                                    change(pair.copy(sourceLanguage = tag))
                                }
                            )
                        }
                    }
                }
            }
            if (notice != null) {
                TextButton(onClick = settings, modifier = Modifier.padding(horizontal = 10.dp)) { Text(notice, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            }
            TranslationTimeline(
                lines, model, state, engine, controls, bilingual, captionOwner, !room.isTemporary,
                canEdit = available && !state.hasDraft && text.isBlank(),
                edit = {
                    text = it.take(8000)
                    direction = true
                    engine.stopAutomaticListening()
                },
                show = { if (!recording && !state.hasDraft) showId = it.answer.id },
                modifier = Modifier.weight(1f).fillMaxWidth()
            )
            if (controls.phase == VoicePhase.SPEAKING || controls.phase == VoicePhase.PREPARING) VoiceTransport(engine, state, controls.stop)
            if (interactions != null) Box(Modifier.heightIn(max = 144.dp).verticalScroll(rememberScrollState())) { interactions() }
            TranslationComposer(
                pair, change, layout == TranslationLayout.TWO_MICS || pair.requiresExplicitSource,
                state, engine, ready, recognitionReady, status, text, { text = it }, microphone, settings
            )
        }
    }
}

@Composable
private fun TranslationOptions(
    expanded: Boolean,
    dismiss: () -> Unit,
    layout: TranslationLayout,
    pair: VoiceTranslationPair,
    available: Boolean,
    change: (VoiceTranslationPair) -> Unit,
    select: (TranslationLayout) -> Unit,
    spoken: Boolean,
    changeSpoken: (Boolean) -> Unit,
    recognitionReady: Boolean,
    speechReady: (String) -> Boolean,
    settings: () -> Unit,
    export: (() -> Unit)?
) {
    DropdownMenu(expanded, onDismissRequest = dismiss) {
        TranslationLayout.entries.forEach { mode ->
            DropdownMenuItem(
                text = { Text(mode.title) },
                trailingIcon = { if (layout == mode) Icon(Icons.Rounded.Check, "Selected") },
                enabled = available && !(mode == TranslationLayout.AUTO && pair.requiresExplicitSource),
                onClick = {
                    dismiss()
                    select(mode)
                }
            )
        }
        HorizontalDivider()
        DropdownMenuItem(
            text = { Text("Read translations aloud") },
            trailingIcon = { Switch(spoken, null) },
            onClick = { changeSpoken(!spoken) }
        )
        if (layout == TranslationLayout.AUTO && pair.sourceLanguage == null && !pair.requiresExplicitSource) {
            DropdownMenuItem(
                text = { Text("Hands-free") },
                trailingIcon = { Switch(pair.handsFree, null) },
                enabled = available,
                onClick = { change(pair.copy(handsFree = !pair.handsFree)) }
            )
        }
        DropdownMenuItem(
            text = { Text("Languages and voices") },
            onClick = {
                dismiss()
                settings()
            }
        )
        if (export != null) {
            DropdownMenuItem(
                text = { Text("Export loaded translations") },
                onClick = {
                    dismiss()
                    export()
                }
            )
        }
        HorizontalDivider()
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(if (recognitionReady) "On-device recognition ready" else "Recognition needs setup", style = MaterialTheme.typography.labelMedium)
            listOf(pair.baseLanguage, pair.translationLanguage).forEach { tag ->
                val status = if (speechReady(tag)) "Voice ready" else "Text only"
                Text(languageName(tag, pair.requiresExplicitSource) + " · " + status, style = MaterialTheme.typography.bodySmall)
            }
            Text("Your AI profile translates the text.", style = MaterialTheme.typography.bodySmall)
        }
    }
}
