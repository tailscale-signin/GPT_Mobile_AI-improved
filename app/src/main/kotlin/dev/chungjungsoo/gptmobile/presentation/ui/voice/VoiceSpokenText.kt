package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.voice.VoiceCaptionCursor
import dev.chungjungsoo.gptmobile.data.voice.VoiceWordCueProvenance
import kotlinx.coroutines.flow.StateFlow

internal enum class SpokenInk { FILL, UNDERLINE, PHRASE, MONOCHROME }

internal fun spokenInk(background: Color, primary: Color): SpokenInk = when {
    background == Color.Black -> SpokenInk.MONOCHROME
    background.luminance() > 0.5f -> SpokenInk.UNDERLINE
    background == Color(0xFF140F21) && primary == Color(0xFFC6A8FF) -> SpokenInk.PHRASE
    else -> SpokenInk.FILL
}

private data class SpokenCue(val word: IntRange?, val phrase: IntRange?, val soft: Boolean)

/** An isolated reader observes the audio clock. Its ticks never recompose the message list. */
@Composable
private fun ObserveSpokenCue(
    text: String,
    cursor: StateFlow<VoiceCaptionCursor>,
    reader: VoiceTranscriptReader?,
    presentationId: Long?,
    speaking: Boolean,
    result: MutableState<SpokenCue?>
) {
    val observation by cursor.collectAsStateWithLifecycle()
    if (presentationId != null && !observation.belongsTo(presentationId)) {
        SideEffect { result.value = null }
        return
    }
    val timing = observation.timing
    // A paused transport can withdraw the device clock. Keep the last accepted
    // position in this presentation only. Replays get a fresh result and hold.
    if (!speaking && timing == null && observation.range == null) return
    val projected = observation.projectedText ?: reader?.session?.value?.reply?.ifBlank { text } ?: text
    val caption = remember(projected) { VoiceCaption(projected, "AI reply", true) }
    val cache = remember(cursor, presentationId) { VoiceCaptionWordCache() }
    val words = remember(caption, cache) { cache.update(caption) }
    val projection = remember(projected, text) { VoiceSpokenProjection(projected, text) }
    val hold = remember(cursor, presentationId) { mutableStateOf(VoiceCaptionHighlightHold()) }
    val next = hold.value.observe(caption, words, observation.range, timing, speaking)
    val segment = observation.range?.takeIf { timing?.cueProvenance == VoiceWordCueProvenance.SYNTHESIS_SEGMENT }
    val phrase = caption.playbackPhrase(timing) ?: segment
    val word = if (phrase == null) projection.range(next.range) else null
    val group = projection.range(phrase ?: timing?.captionSyncPhraseRange?.takeIf { word != null })
    val cue = if (word == null && group == null) null else SpokenCue(word, group, next.estimated || timing?.captionSyncCompleted == true || !speaking)
    SideEffect {
        hold.value = next
        result.value = cue
    }
}

/** Same laid-out glyphs for typed replies, read-aloud replays, and translations. */
@Composable
internal fun VoiceSpokenText(
    text: String,
    cursor: StateFlow<VoiceCaptionCursor>?,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyLarge,
    presentationId: Long? = null,
    speaking: Boolean = true
) {
    val reader = LocalVoiceTranscript.current
    VoiceInlineText(AnnotatedString(text), modifier, style, reader, cursor, presentationId ?: reader?.presentationId, speaking)
}

@Composable
internal fun VoiceInlineText(
    value: AnnotatedString,
    modifier: Modifier,
    style: TextStyle,
    reader: VoiceTranscriptReader?,
    cursor: StateFlow<VoiceCaptionCursor>? = reader?.cursor,
    presentationId: Long? = reader?.presentationId,
    speaking: Boolean = reader?.speaking ?: true,
    onTextLayout: (TextLayoutResult) -> Unit = {}
) {
    val colors = MaterialTheme.colorScheme
    val ink = spokenInk(colors.background, colors.primary)
    var measured by remember { mutableStateOf<TextLayoutResult?>(null) }
    val cue = remember(reader, cursor, presentationId) { mutableStateOf<SpokenCue?>(null) }
    val requester = remember { BringIntoViewRequester() }
    if (cursor != null) {
        ObserveSpokenCue(value.text, cursor, reader, presentationId, speaking, cue)
        if (reader != null && reader.speaking && !reader.detached) {
            FollowSpokenLine(reader, requester, measured, cue)
        }
    }
    val emphasis = if (cursor == null) {
        Modifier
    } else {
        Modifier.bringIntoViewRequester(requester).drawWithContent {
            drawContent()
            val layout = measured ?: return@drawWithContent
            val focus = cue.value ?: return@drawWithContent
            if (layout.layoutInput.text.text == value.text) drawSpokenCue(layout, focus, ink, colors.primary, colors.onSurface)
        }
    }
    Text(value, modifier.then(emphasis), style = style, onTextLayout = {
        measured = it
        onTextLayout(it)
    })
}

@Composable
private fun FollowSpokenLine(reader: VoiceTranscriptReader, requester: BringIntoViewRequester, layout: TextLayoutResult?, focus: State<SpokenCue?>) {
    val list = reader.viewport ?: return
    val cue = focus.value
    val start = (cue?.word ?: cue?.phrase)?.first ?: return
    if (layout == null || start !in layout.layoutInput.text.indices) return
    val line = layout.getLineForOffset(start)
    val top = layout.getLineTop(line)
    val bottom = layout.getLineBottom(line)
    val padding by remember(list) {
        derivedStateOf {
            val info = list.layoutInfo
            Triple(info.beforeContentPadding, info.afterContentPadding, info.viewportSize.height)
        }
    }
    // The LazyColumn extends under the floating composer. Include its measured
    // height in the request and react to keyboard changes even on a held word.
    LaunchedEffect(reader, requester, top, bottom, padding) {
        val (before, after, height) = padding
        val margin = ((height - before - after - (bottom - top)) / 4f).coerceIn(0f, bottom - top)
        if (height > 0 && !reader.detached && reader.speaking) {
            requester.bringIntoView(Rect(0f, top - before - margin, 1f, bottom + after + margin))
        }
    }
}

private fun DrawScope.drawSpokenCue(layout: TextLayoutResult, cue: SpokenCue, ink: SpokenInk, primary: Color, onSurface: Color) {
    val text = layout.layoutInput.text
    fun valid(range: IntRange) = !range.isEmpty() && range.first >= 0 && range.last < text.length
    val word = cue.word?.takeIf(::valid)
    val phrase = cue.phrase?.takeIf(::valid)
    if (phrase != null && (word == null || ink == SpokenInk.PHRASE)) {
        drawPath(layout.getPathForRange(phrase.first, phrase.last + 1), primary.copy(alpha = 0.16f))
    }
    if (word == null) return
    val path = layout.getPathForRange(word.first, word.last + 1)
    // A saved mark or privacy colour keeps its own ink and fill.
    if (text.spanStyles.any { it.start <= word.last && it.end > word.first }) {
        clipPath(path) { drawText(layout, textDecoration = TextDecoration.Underline) }
        return
    }
    val fill = if (ink == SpokenInk.MONOCHROME) Color.White else primary
    val contrast = if (fill.luminance() > 0.179f) Color.Black else Color.White
    when {
        cue.soft -> drawPath(path, fill.copy(alpha = 0.22f))
        ink == SpokenInk.UNDERLINE -> clipPath(path) {
            drawText(layout, color = if (primary.luminance() < 0.17f) primary else onSurface, textDecoration = TextDecoration.Underline)
        }
        ink == SpokenInk.PHRASE -> {
            if (phrase == null) drawPath(path, primary.copy(alpha = 0.18f))
            // Synthetic weight uses exactly the existing advances, even for RTL runs.
            clipPath(path) {
                drawText(layout, color = primary)
                drawText(layout, color = primary, drawStyle = Stroke(width = 0.65.dp.toPx()))
            }
        }
        else -> {
            drawPath(path, fill)
            clipPath(path) { drawText(layout, color = contrast) }
        }
    }
}
