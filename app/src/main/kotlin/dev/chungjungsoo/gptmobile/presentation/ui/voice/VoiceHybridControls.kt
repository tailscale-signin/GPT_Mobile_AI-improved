package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.voice.VoiceMicrophoneAction
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoiceSession
import dev.chungjungsoo.gptmobile.data.voice.VoiceState
import dev.chungjungsoo.gptmobile.data.voice.microphoneAction
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModel
import kotlin.math.abs
import kotlin.math.sin

internal val LocalHybridMicrophone = compositionLocalOf<(@Composable () -> Unit)?> { null }

internal fun dictationInsertion(text: CharSequence, start: Int, end: Int, words: String): String {
    val insertion = words.trim()
    if (insertion.isEmpty()) return ""
    val before = text.getOrNull(start - 1)
    val after = text.getOrNull(end)
    val left = before != null && !before.isWhitespace() && before !in "([{" && insertion.first() !in ".,?!:;)]}"
    val right = after != null && !after.isWhitespace() && after !in ".,?!:;)]}"
    return (if (left) " " else "") + insertion + (if (right) " " else "")
}

@Composable
internal fun HybridMic(state: VoiceState, enabled: Boolean, settings: () -> Unit, microphone: () -> Unit) {
    if (state.microphoneAction == VoiceMicrophoneAction.LISTEN) {
        FilledIconButton(
            onClick = if (enabled) microphone else settings,
            modifier = Modifier.size(48.dp).testTag("voice_transcript_microphone")
        ) { Icon(Icons.Rounded.Mic, if (enabled) "Start listening" else "Set up speech") }
    } else {
        VoiceMicrophoneButton(
            state.microphoneAction,
            microphone,
            Modifier.size(48.dp).testTag("voice_transcript_microphone"),
            stopLabel = "Stop reply",
            listening = state.phase == VoicePhase.LISTENING
        )
    }
}

/** Never mutate the typed draft on a partial result. Accept only the final recognizer output. */
@Composable
internal fun HybridDictation(state: VoiceState, engine: VoiceSession, model: ChatViewModel) {
    var accepting by rememberSaveable { mutableStateOf(false) }
    val capturing = state.phase == VoicePhase.STARTING || state.phase == VoicePhase.LISTENING
    val ready = state.hasDraft && state.submittedDraftRequestId == null && !capturing && state.phase != VoicePhase.FINALIZING
    val editor = model.question
    fun insert() {
        val current = engine.state
        if (!current.hasDraft || current.submittedDraftRequestId != null || current.transcript.isBlank()) return
        editor.edit {
            val from = selection.min
            val to = selection.max
            val replacement = dictationInsertion(editor.text, from, to, current.transcript)
            replace(from, to, replacement)
            selection = TextRange(from + replacement.length)
        }
        engine.discardDraft()
        accepting = false
    }
    androidx.compose.runtime.LaunchedEffect(accepting, ready, state.phase) {
        if (accepting && ready && state.phase == VoicePhase.REVIEWING) insert()
        if (state.phase == VoicePhase.ERROR || state.phase == VoicePhase.PAUSED) accepting = false
    }
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).testTag("voice_dictation"),
        shape = RoundedCornerShape(24.dp),
        color = colors.surfaceContainerHigh
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            val label = when {
                ready -> "Review dictation"
                capturing -> "Listening"
                else -> "Finishing…"
            }
            Text(label, color = colors.primary, style = MaterialTheme.typography.labelLarge)
            val typed = editor.text
            val range = editor.selection
            Text(
                buildAnnotatedString {
                    append(typed.subSequence(range.min.minus(100).coerceAtLeast(0), range.min).toString())
                    withStyle(SpanStyle(color = colors.primary)) {
                        append(dictationInsertion(typed, range.min, range.max, state.transcript))
                    }
                    append(typed.subSequence(range.max, (range.max + 100).coerceAtMost(typed.length)).toString())
                },
                style = MaterialTheme.typography.bodyLarge
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = {
                    accepting = false
                    engine.pause("dictation_cancelled")
                    engine.discardDraft()
                }) { Text("Cancel") }
                TextButton(
                    onClick = {
                        if (ready) {
                            insert()
                        } else {
                            accepting = true
                            engine.finishListening()
                        }
                    },
                    enabled = !accepting && (capturing || ready && state.transcript.isNotBlank()),
                    modifier = Modifier.testTag("voice_dictation_done")
                ) { Text("Done") }
            }
        }
    }
}

@Composable
internal fun VoiceTransport(engine: VoiceSession, state: VoiceState, stop: () -> Unit) {
    val transport by engine.playbackTransport.collectAsStateWithLifecycle()
    val cursor by engine.captionCursors.collectAsStateWithLifecycle()
    val colors = MaterialTheme.colorScheme
    val id = state.captionPresentationId
    var retained by remember(engine, id) { mutableIntStateOf(0) }
    val observed = cursor.takeIf { it.belongsTo(id) }
    val length = (observed?.projectedText ?: state.reply).length.coerceAtLeast(1)
    val position = observed?.let { it.range ?: it.timing?.completedWordRange ?: it.timing?.captionSyncPhraseRange }
    val end = position?.takeIf { !it.isEmpty() && it.last in 0 until length }?.last?.plus(1)
    if (end != null) SideEffect { retained = end }
    val played = ((end ?: retained).toFloat() / length).coerceIn(0f, 1f)
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).testTag("voice_player"),
        shape = RoundedCornerShape(20.dp),
        color = colors.surfaceContainer
    ) {
        Row(Modifier.padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (transport.available) {
                FilledIconButton(onClick = { engine.togglePlaybackPause() }) {
                    if (transport.paused) Icon(Icons.Rounded.PlayArrow, "Resume speech") else Icon(Icons.Rounded.Pause, "Pause speech")
                }
            }
            Canvas(Modifier.weight(1f).height(32.dp).padding(horizontal = 8.dp)) {
                val count = (size.width / 5.dp.toPx()).toInt().coerceIn(1, 96)
                for (index in 0 until count) {
                    val fraction = (index + 0.5f) / count
                    val x = size.width * fraction
                    val amplitude = size.height * (0.065f + 0.34f * abs(sin(index * 1.7f) * sin(index * 0.43f)))
                    drawLine(
                        if (fraction <= played) colors.primary else colors.onSurfaceVariant.copy(alpha = 0.48f),
                        Offset(x, center.y - amplitude),
                        Offset(x, center.y + amplitude),
                        strokeWidth = 2.5.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }
            }
            if (transport.available) {
                TextButton(
                    onClick = {
                        val speeds = listOf(0.75f, 1f, 1.25f, 1.5f)
                        val cycle = speeds.filter { it > transport.speed } + speeds.filter { it < transport.speed }
                        cycle.any(engine::changePlaybackSpeed)
                    },
                    enabled = !transport.paused,
                    modifier = Modifier.semantics { contentDescription = "Playback speed ${transport.speed} times" }
                ) { Text(transport.speed.toString().removeSuffix(".0") + "×") }
            }
            IconButton(onClick = stop) { Icon(Icons.Rounded.Close, "Stop reading") }
        }
    }
}
