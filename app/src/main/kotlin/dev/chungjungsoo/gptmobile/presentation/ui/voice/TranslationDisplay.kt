package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoiceSession
import dev.chungjungsoo.gptmobile.data.voice.VoiceState

@Composable
internal fun TranslationDisplay(
    line: TranslationLine,
    faceToFace: Boolean,
    size: Int,
    resize: (Int) -> Unit,
    engine: VoiceSession,
    state: VoiceState,
    controls: VoiceMessageControls,
    captions: Boolean,
    close: () -> Unit
) {
    BackHandler(onBack = close)
    var rotated by rememberSaveable(line.answer.id, faceToFace) { mutableStateOf(faceToFace) }
    val active = line.answer.voiceIdentity() == controls.active
    val context = LocalContext.current
    val sizes = listOf(22, 28, 36, 48)
    val style = MaterialTheme.typography.headlineLarge.copy(fontSize = size.sp, lineHeight = (size * 1.25f).sp, fontWeight = FontWeight.SemiBold)
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp).testTag("translation_display")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = close) { Icon(Icons.Rounded.Close, "Close display") }
            Text(languageName(line.target, true), Modifier.weight(1f), textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            IconButton(onClick = { resize(sizes[(sizes.indexOf(size) + 1) % sizes.size]) }) {
                Icon(Icons.Rounded.TextFields, "Change text size")
            }
        }
        Column(
            Modifier.weight(1f).fillMaxWidth().rotate(if (rotated) 180f else 0f).verticalScroll(rememberScrollState()).padding(14.dp),
            verticalArrangement = Arrangement.Center
        ) {
            if (captions) {
                VoiceSpokenText(
                    line.text,
                    engine.captionCursors,
                    Modifier.fillMaxWidth(),
                    style,
                    state.captionPresentationId,
                    speaking = state.phase == VoicePhase.SPEAKING
                )
            } else {
                Text(line.text, style = style)
            }
        }
        if (faceToFace) {
            HorizontalDivider()
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(14.dp),
                verticalArrangement = Arrangement.Center
            ) { Text(line.original, style = style) }
        }
        if (active) VoiceTransport(engine, state, controls.stop)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = {
                context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Translation", line.text))
            }) { Icon(Icons.Rounded.ContentCopy, "Copy translation") }
            if (faceToFace) {
                FilledTonalButton(onClick = close) { Text("Next turn") }
            } else if (!active) {
                FilledIconButton(onClick = { controls.read(line.answer, line.text) }, modifier = Modifier.size(64.dp)) {
                    Icon(Icons.Rounded.PlayArrow, "Replay translation")
                }
            }
            IconButton(onClick = { rotated = !rotated }) { Icon(Icons.Rounded.ScreenRotation, "Rotate translation") }
        }
    }
}
