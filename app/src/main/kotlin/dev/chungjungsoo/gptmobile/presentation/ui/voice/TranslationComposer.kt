package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.voice.VoiceMicrophoneAction
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoiceSession
import dev.chungjungsoo.gptmobile.data.voice.VoiceState
import dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationPair
import dev.chungjungsoo.gptmobile.data.voice.microphoneAction

@Composable
internal fun TranslationComposer(
    pair: VoiceTranslationPair,
    change: (VoiceTranslationPair) -> Unit,
    twoMics: Boolean,
    state: VoiceState,
    engine: VoiceSession,
    ready: Boolean,
    recognitionReady: Boolean,
    status: String,
    text: String,
    setText: (String) -> Unit,
    microphone: () -> Unit,
    settings: () -> Unit
) {
    val action = state.microphoneAction
    val reviewing = state.hasDraft && state.submittedDraftRequestId == null
    val capturing = action == VoiceMicrophoneAction.FINISH_CAPTURE || state.phase == VoicePhase.FINALIZING
    val canWrite = !capturing && action == VoiceMicrophoneAction.LISTEN && state.submittedDraftRequestId == null
    val typingAhead = !reviewing && !capturing && !canWrite
    val focus = LocalFocusManager.current
    var pendingMic by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(pendingMic, pair, ready, recognitionReady) {
        val tag = pendingMic ?: return@LaunchedEffect
        pendingMic = null
        if (pair.sourceLanguage == tag && canWrite && ready) {
            if (recognitionReady) microphone() else settings()
        }
    }
    fun start(tag: String) {
        focus.clearFocus()
        if (pair.sourceLanguage != tag) change(pair.copy(sourceLanguage = tag))
        pendingMic = tag
    }
    fun submit() {
        focus.clearFocus()
        engine.stopAutomaticListening()
        if (engine.stageTranslation(text)) {
            engine.sendDraft(text)
            error = null
            setText("")
        } else {
            error = "Translation is not ready. Your text is still here."
        }
    }
    val field = if (reviewing || capturing) state.transcript else text
    val needsSide = pair.requiresExplicitSource && pair.sourceLanguage == null
    val colors = MaterialTheme.colorScheme
    val issue = error ?: state.notice ?: if (!ready || capturing || state.phase == VoicePhase.THINKING || state.phase == VoicePhase.ERROR) status else null
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (issue != null) {
            Text(issue, Modifier.fillMaxWidth().padding(horizontal = 8.dp), color = colors.primary, style = MaterialTheme.typography.labelLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        if (reviewing && canWrite) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Review before translating", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                TextButton(onClick = { engine.discardDraft() }) { Text("Discard") }
            }
        }
        if (twoMics && canWrite && !reviewing && text.isBlank()) {
            Text("Tap a mic to speak", Modifier.fillMaxWidth(), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf(pair.baseLanguage, pair.translationLanguage).forEachIndexed { index, tag ->
                    val primary = index == 0
                    Surface(
                        onClick = { start(tag) },
                        enabled = ready,
                        color = if (primary) colors.primary else colors.secondary,
                        contentColor = if (primary) colors.onPrimary else colors.onSecondary,
                        shape = RoundedCornerShape(24.dp),
                        modifier = Modifier.weight(1f).testTag("translation_mic_$tag")
                    ) {
                        Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(Icons.Rounded.Mic, null)
                            Text(languageName(tag, pair.requiresExplicitSource), style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
                        }
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(
                value = field,
                onValueChange = {
                    error = null
                    if (reviewing) {
                        if (state.phase == VoicePhase.PAUSED || state.phase == VoicePhase.ERROR) engine.resume()
                        engine.editDraft(it.take(8000))
                    } else {
                        setText(it.take(8000))
                    }
                    if (it.isNotBlank()) engine.stopAutomaticListening()
                },
                readOnly = !canWrite && !typingAhead,
                modifier = Modifier.weight(1f).testTag("translation_input"),
                shape = RoundedCornerShape(26.dp),
                maxLines = 4,
                placeholder = { Text("Type to translate", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                trailingIcon = if (field.isNotBlank() && canWrite) {
                    {
                        IconButton(
                            onClick = {
                                if (reviewing) {
                                    engine.stopAutomaticListening()
                                    if (engine.stageTranslation(field)) {
                                        engine.sendDraft(field)
                                        focus.clearFocus()
                                    }
                                } else {
                                    submit()
                                }
                            },
                            enabled = ready && !needsSide,
                            modifier = Modifier.testTag("translation_send")
                        ) { Icon(Icons.AutoMirrored.Rounded.Send, "Translate", tint = colors.primary) }
                    }
                } else {
                    null
                }
            )
            if (!canWrite || !twoMics && field.isBlank() && !reviewing) {
                if (action == VoiceMicrophoneAction.LISTEN) {
                    FilledIconButton(onClick = {
                        focus.clearFocus()
                        if (recognitionReady) microphone() else settings()
                    }, enabled = ready, modifier = Modifier.size(50.dp).testTag("translation_mic")) {
                        Icon(Icons.Rounded.Mic, if (recognitionReady) "Speak" else "Set up recognition")
                    }
                } else {
                    VoiceMicrophoneButton(action, microphone, Modifier.size(50.dp), listening = state.phase == VoicePhase.LISTENING)
                }
            }
        }
    }
}
