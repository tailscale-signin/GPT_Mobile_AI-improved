package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.scrollBy
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.verticalScrollAxisRange
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.voice.VoiceCaptionCursor
import dev.chungjungsoo.gptmobile.data.voice.VoiceCaptionTiming
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionTranscript
import dev.chungjungsoo.gptmobile.data.voice.VoiceState
import dev.chungjungsoo.gptmobile.data.voice.VoiceWordCueProvenance
import dev.chungjungsoo.gptmobile.presentation.ui.chat.GhostWriter
import kotlin.math.floor
import kotlinx.coroutines.flow.StateFlow

@Composable
internal fun VoiceLiveCaptions(state: VoiceState, compact: Boolean, modifier: Modifier = Modifier, cursor: StateFlow<VoiceCaptionCursor>? = null) {
    VoiceLiveCaptions(state, compact, modifier, cursor, replyOnly = false)
}

internal fun VoiceState.isSilentReply(replyOnly: Boolean, hasTiming: Boolean): Boolean =
    replyOnly && phase != VoicePhase.SPEAKING && !hasTiming && spokenRange == null && playbackCaption == null

@Composable
internal fun VoiceLiveCaptions(state: VoiceState, compact: Boolean, modifier: Modifier, cursor: StateFlow<VoiceCaptionCursor>?, replyOnly: Boolean, responseAnimation: Boolean = true) {
    val liveCursor = cursor?.collectAsStateWithLifecycle()?.value?.takeIf { it.belongsTo(state.captionPresentationId) }
    val observed = if (liveCursor == null) state else state.copy(spokenRange = liveCursor.range, playbackCaption = liveCursor.projectedText)
    val silent = observed.isSilentReply(replyOnly, liveCursor?.timing != null)
    val caption = remember(observed.phase, observed.transcript, observed.reply, observed.playbackCaption, observed.hasDraft, observed.awaitingReply, observed.readingDetails, observed.replyComplete, replyOnly, silent) {
        val projected = VoiceCaption.from(observed, replyOnly)
        // Only a spoken preview waits at line one for the playback cursor.
        if (silent && projected?.preview == true) projected.copy(preview = false) else projected
    }
    if (caption == null) return
    val writer = if (replyOnly) rememberVoiceReplyWriter(observed, responseAnimation && silent, caption.text) else null
    val speaking = state.phase == VoicePhase.SPEAKING
    // Transport timing may arrive after a readable preview. Only a new presentation
    // replaces the reader, so the first playback ID cannot jump or erase that preview.
    key(caption.speaker, state.captionPresentationId) {
        VoiceCaptionText(
            caption,
            observed.spokenRange,
            speaking,
            compact,
            liveCursor?.timing,
            state.recognitionTranscript?.takeIf { caption.speaker == "You" && it.text == caption.text },
            modifier.testTag("voice_live_captions").padding(horizontal = 12.dp),
            writer,
            silent
        )
    }
}

@Composable
private fun VoiceCaptionText(caption: VoiceCaption, spokenRange: IntRange?, speaking: Boolean, compact: Boolean, timing: VoiceCaptionTiming?, recognition: VoiceRecognitionTranscript?, modifier: Modifier, writer: GhostWriter?, silent: Boolean) {
    val wordCache = remember(caption.speaker) { VoiceCaptionWordCache() }
    val words = remember(caption.text) { wordCache.update(caption) }
    var highlightHold by remember { mutableStateOf(VoiceCaptionHighlightHold()) }
    val nextHighlight = highlightHold.observe(caption, words, spokenRange, timing, speaking)
    if (nextHighlight != highlightHold) SideEffect { highlightHold = nextHighlight }
    val captionSync = nextHighlight.captionSync
    val phrase = if (captionSync) {
        caption.playbackPhrase(timing)?.takeIf { speaking }
    } else {
        spokenRange?.takeIf { speaking && timing?.cueProvenance == VoiceWordCueProvenance.SYNTHESIS_SEGMENT && !it.isEmpty() }
    }
    val active = when {
        speaking && timing?.captionSyncCompleted != true -> nextHighlight.range
        caption.live && caption.speaker == "You" -> recognition?.timings?.lastOrNull()?.range ?: words.lastOrNull()
        else -> null
    }
    var lastSpoken by remember { mutableIntStateOf(-1) }
    val completed = nextHighlight.range?.takeIf { captionSync && timing?.captionSyncCompleted == true }
    val focus = completed ?: if (timing?.requireVerifiedWordTiming == true) phrase ?: active else active ?: phrase
    if ((speaking || completed != null) && focus != null) SideEffect { lastSpoken = focus.first }
    val base = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge
    // Centering a growing silent line shifts the visible prefix even while
    // the new word is transparent. Keep its reading edge through completion.
    val alignment = if (silent) TextAlign.Start else TextAlign.Center
    val focusStyle = base.copy(fontSize = base.fontSize * 2, lineHeight = base.lineHeight * 2, textAlign = alignment)
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val fonts = LocalFontFamilyResolver.current
    val fontStyle = focusStyle.fontStyle ?: FontStyle.Normal
    val synthesis = focusStyle.fontSynthesis ?: FontSynthesis.All
    val normalTypeface by fonts.resolve(focusStyle.fontFamily, focusStyle.fontWeight ?: FontWeight.Normal, fontStyle, synthesis)
    val boldTypeface by fonts.resolve(focusStyle.fontFamily, FontWeight.Bold, fontStyle, synthesis)
    val accent = MaterialTheme.colorScheme.primary
    val ink = MaterialTheme.colorScheme.onSurface
    val accessibleText = remember(caption.text) { AnnotatedString(caption.text) }
    val animate = voiceMotionEnabled()
    var timingSnapshot by remember { mutableStateOf<VoiceRecognitionTranscript?>(null) }
    timingSnapshot?.let { VoiceRecognitionTimingsDialog(it) { timingSnapshot = null } }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val width = constraints.maxWidth.coerceAtLeast(1)
        val layoutCache = remember(caption.speaker, focusStyle, measurer, width, normalTypeface, boldTypeface) { VoiceCaptionLayoutCache() }
        val lines = remember(caption.text, layoutCache) {
            layoutCache.update(caption.text) { tail ->
                val measured = measurer.measure(AnnotatedString(tail), style = focusStyle.copy(fontWeight = FontWeight.Bold), constraints = Constraints(maxWidth = width))
                List(measured.lineCount) { line -> VoiceCaptionLine(measured.getLineStart(line), measured.getLineEnd(line, visibleEnd = true)) }
            }
        }
        val lastLine = lines.lastIndex.coerceAtLeast(0)
        val offset = caption.focusOffset(focus, lastSpoken, speaking, staticTranscript = captionSync)
        val liveLine = lines.lineForOffset(offset.coerceIn(0, caption.text.length))
        val lineHeight = with(density) { base.lineHeight.toPx() }
        val ribbonHeight = lineHeight * (2f * captionLineDisplacement(2f) + captionLineScale(2f))
        val scrollStep = lineHeight * 1.75f
        var reader by remember { mutableStateOf(VoiceCaptionReader()) }
        var returningToLive by remember { mutableStateOf(false) }
        val target = reader.position(liveLine, lastLine)
        val drawnPosition = remember { mutableFloatStateOf(target) }
        val motion = remember(captionSync) { VoiceCaptionMotion(drawnPosition.floatValue, fixedTransition = captionSync) }
        val highlights = remember { VoiceCaptionHighlights() }
        val motionLease = remember(motion) { VoiceCaptionAnimationLease(motion::playing) }
        val frameNanos = remember { mutableLongStateOf(0L) }
        // Draw reply emphasis immediately from the last observed word. Its end marker
        // holds that word through gaps; only a new observation changes the highlight.
        val reply = caption.speaker == "AI reply"
        val phraseEmphasis = phrase?.takeIf { captionSync }
        val replyHighlights by rememberUpdatedState(
            remember(active, phraseEmphasis, completed, nextHighlight.estimated) {
                captionReplyHighlights(active, phraseEmphasis, completed, estimated = nextHighlight.estimated)
            }
        )
        val visibleHighlights = remember(reply, highlights) {
            { if (reply) replyHighlights else highlights.visible(frameNanos.longValue) }
        }
        var previousLines by remember { mutableStateOf(emptyList<VoiceCaptionLine>()) }

        fun move(pixels: Float): Float {
            val before = drawnPosition.floatValue
            val next = (before + pixels / scrollStep).coerceIn(0f, lastLine.toFloat())
            if (next != before) {
                returningToLive = false
                reader = reader.scroll(next, lastLine, resumeAtEnd = !captionSync)
                motion.seek(next, frameNanos.longValue)
                drawnPosition.floatValue = next
            }
            return (next - before) * scrollStep
        }

        val scrolling = rememberScrollableState(::move)
        // Pocket Sync supplies discrete word/phrase ownership. Clock refreshes
        // within the same line must not cancel its in-flight frame animation.
        val highlightOwner = active.takeUnless { reply }
        val motionTiming = timing.takeUnless { captionSync }
        LaunchedEffect(lines, target, highlightOwner, speaking, animate, reader.following, returningToLive, motionTiming, captionSync) {
            var now = withFrameNanos { it }
            val manualMotion = !reader.following || returningToLive
            val playbackMoving = when {
                manualMotion -> true
                caption.speaker == "AI reply" && lastSpoken >= 0 && !speaking -> false
                else -> timing?.playing != false
            }
            if (captionSync) {
                // Audio already selected this line. Its short cosmetic transition
                // neither needs fresh clock ticks nor advances the word cursor.
                motion.playing(true, now)
            } else {
                motionLease.observe(playbackMoving, timing?.observedAtNanos?.takeUnless { manualMotion }, now)
            }
            if (previousLines !== lines) {
                val current = motion.sample(now).position
                val mapped = captionReflowPosition(previousLines, lines, current)
                motion.reanchor(mapped - current)
                reader = reader.reanchor(mapped)
                previousLines = lines
            }
            val wordMs = if (captionSync) 140 else timing?.let { captionWordMotionDurationMs(it.wordStartFrame, it.wordEndFrame, it.frameAt(now), it.sampleRate) } ?: 320
            motion.retarget(reader.position(liveLine, lastLine), now, animate && reader.following, wordMs)
            if (!captionSync && timing != null && reader.following && animate) motion.refreshClock(now, wordMs)
            if (!reply) highlights.update(active, now, now, animate)
            do {
                if (!captionSync) motionLease.frame(now)
                frameNanos.longValue = now
                drawnPosition.floatValue = motion.sample(now).position.coerceIn(0f, lastLine.toFloat())
                if (!motion.moving(now) && !highlights.animating(now)) break
                now = withFrameNanos { it }
            } while (true)
            if (returningToLive) returningToLive = false
        }

        val visible by remember(lines) {
            derivedStateOf {
                val center = floor(drawnPosition.floatValue).toInt()
                (center - 3..center + 3).filter { it in lines.indices }
            }
        }
        Column(Modifier.fillMaxWidth()) {
            SelectionContainer(
                Modifier.fillMaxWidth().clipToBounds()
                    .scrollable(scrolling, Orientation.Vertical, reverseDirection = true)
                    .clearAndSetSemantics {
                        testTag = "voice_caption_text"
                        text = accessibleText
                        if (caption.speaker.isNotEmpty()) stateDescription = caption.speaker
                        verticalScrollAxisRange = ScrollAxisRange(
                            value = { drawnPosition.floatValue * scrollStep },
                            maxValue = { lastLine * scrollStep }
                        )
                        scrollBy { _, y -> move(y) != 0f }
                    }
            ) {
                Box(Modifier.fillMaxWidth().height(with(density) { ribbonHeight.toDp() }).clipToBounds()) {
                    for (index in visible) {
                        val line = lines[index]
                        key(line.start, normalTypeface, boldTypeface) {
                            VoiceCaptionDrawnLine(
                                text = caption.text.substring(line.start, line.end),
                                sourceStart = line.start,
                                style = focusStyle,
                                width = width,
                                measurer = measurer,
                                ink = ink,
                                accent = accent,
                                visibleHighlights = visibleHighlights,
                                writer = writer,
                                modifier = Modifier.align(Alignment.Center).fillMaxWidth()
                                    .height(with(density) { (lineHeight * 2).toDp() })
                                    .graphicsLayer {
                                        val distance = index - drawnPosition.floatValue
                                        val scale = captionLineScale(distance) / 2f
                                        scaleX = scale
                                        scaleY = scale
                                        translationY = captionLineDisplacement(distance) * lineHeight
                                        alpha = captionLineAlpha(distance)
                                    }
                            )
                        }
                    }
                }
            }
            // Reserve a touch-sized footer so entering manual reading never shifts the ribbon.
            Box(Modifier.fillMaxWidth().height(48.dp), contentAlignment = Alignment.Center) {
                if (!reader.following) {
                    TextButton(
                        onClick = {
                            returningToLive = true
                            reader = VoiceCaptionReader()
                        },
                        modifier = Modifier.testTag("voice_caption_return_to_live"),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Text(if (captionSync) "Follow" else "Return to live", color = accent, style = MaterialTheme.typography.labelLarge)
                    }
                } else if (!recognition?.timings.isNullOrEmpty()) {
                    TextButton(onClick = { timingSnapshot = recognition }, modifier = Modifier.testTag("voice_recognition_show_timing")) {
                        Text("Timing", color = accent, style = MaterialTheme.typography.labelLarge)
                    }
                } else if (!captionSync && speaking && timing?.requireVerifiedWordTiming == true && !timing.allowsWordHighlight()) {
                    Text(
                        if (timing.acousticWordTimingSelected) "Waiting for verified word timing" else "Word timing pack unavailable",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
