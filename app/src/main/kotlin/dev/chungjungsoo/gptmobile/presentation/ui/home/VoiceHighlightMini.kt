package dev.chungjungsoo.gptmobile.presentation.ui.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chungjungsoo.gptmobile.data.workspace.VoiceHighlightBrief
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceHighlightPlaybackState

@Composable
internal fun VoiceHighlightMini(
    brief: VoiceHighlightBrief,
    state: VoiceHighlightPlaybackState,
    captions: Boolean,
    onCaptions: () -> Unit,
    onToggle: () -> Unit,
    onSeek: (Float) -> Unit,
    onLearnMore: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val entry = remember { Animatable(0f) }
    val dismiss by rememberUpdatedState(onDismiss)
    var swipe by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) { entry.animateTo(1f, tween(420)) }
    val shape = RoundedCornerShape(25.dp)
    BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = AbsoluteAlignment.BottomRight) {
        Box(
            Modifier.fillMaxSize().graphicsLayer { alpha = entry.value }
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(.52f), Color.Black.copy(.6f))))
                .clickable(remember { MutableInteractionSource() }, indication = null, onClickLabel = "Dismiss voice highlight", role = Role.Button, onClick = onDismiss)
        )
        val bottom = (maxHeight - 460.dp).coerceIn(12.dp, 133.dp)
        Column(
            Modifier.padding(start = 14.dp, top = 16.dp, end = 14.dp, bottom = bottom)
                .widthIn(max = 340.dp).fillMaxWidth()
                .graphicsLayer {
                    transformOrigin = TransformOrigin(.92f, .72f)
                    translationX = swipe + 29.dp.toPx() * (1f - entry.value)
                    scaleX = .8f + .2f * entry.value
                    scaleY = scaleX
                    alpha = entry.value
                }
                .shadow(18.dp, shape)
                .background(Brush.linearGradient(listOf(colors.primaryContainer, colors.surfaceContainer, colors.secondaryContainer)), shape)
                .border(1.dp, colors.primary.copy(.6f), shape).clip(shape)
                .testTag("voice.highlight.mini")
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragCancel = { swipe = 0f },
                        onDragEnd = {
                            if (swipe >= 48.dp.toPx()) dismiss()
                            swipe = 0f
                        }
                    ) { change, drag ->
                        change.consume()
                        swipe = (swipe + drag).coerceAtLeast(0f)
                    }
                }
                .verticalScroll(rememberScrollState())
                .padding(start = 19.dp, end = 17.dp, top = 6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                VoiceHighlightLogo(Modifier.size(26.dp))
                Text(
                    "Nexus AI",
                    modifier = Modifier.weight(1f).padding(start = 9.dp),
                    color = colors.primary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
                IconButton(onClick = onDismiss, modifier = Modifier.testTag("voice.highlight.close")) {
                    Icon(Icons.Rounded.Close, "Dismiss voice highlight", Modifier.size(20.dp), tint = colors.onSurface)
                }
            }
            Text(
                brief.title,
                color = colors.onSurface,
                fontSize = 22.sp,
                lineHeight = 26.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-.7).sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(9.dp))
            VoiceHighlightControls(brief.teaser, brief.clipSeconds, state, captions, onToggle, onSeek)
            HorizontalDivider(Modifier.padding(top = 12.dp), color = colors.onSurface.copy(.18f))
            FlowRow(
                Modifier.fillMaxWidth().heightIn(min = 52.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                itemVerticalAlignment = Alignment.CenterVertically
            ) {
                CaptionButton(captions, onCaptions, label = true)
                Row(
                    Modifier.heightIn(min = 48.dp).testTag("voice.highlight.more")
                        .clickable(role = Role.Button, onClick = onLearnMore).padding(start = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Learn more", color = colors.primary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(18.dp), tint = colors.primary)
                }
            }
        }
    }
}

@Composable
private fun CaptionButton(captions: Boolean, onClick: () -> Unit, label: Boolean) {
    val tint = if (captions) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).testTag("voice.highlight.cc")
            .semantics {
                contentDescription = if (captions) "Hide captions" else "Show captions"
                selected = captions
            }.clickable(role = Role.Button, onClick = onClick),
        horizontalArrangement = Arrangement.spacedBy(6.dp, if (label) Alignment.Start else Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("CC", Modifier.border(1.5.dp, tint, RoundedCornerShape(5.dp)).padding(horizontal = 4.dp, vertical = 1.dp), color = tint, fontWeight = FontWeight.Bold, fontSize = 10.sp, lineHeight = 13.sp)
        if (label) Text("Captions", fontSize = 12.sp, color = tint)
    }
}

private fun elapsed(ms: Long): String {
    val seconds = ms.coerceAtLeast(0L) / 1000
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}

@Composable
internal fun VoiceHighlightControls(
    transcript: String,
    seconds: Int,
    state: VoiceHighlightPlaybackState,
    captions: Boolean,
    onToggle: () -> Unit,
    onSeek: (Float) -> Unit,
    onCaptions: (() -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    val duration = state.durationMs.takeIf { it > 0 } ?: (seconds * 1000L)
    val action = when {
        state.preparing -> "Preparing audio"
        state.busy -> "Voice Chat in use"
        state.complete -> "Replay"
        state.playing -> "Pause"
        else -> "Play"
    }
    // Keep a usable scrub target. Let the timer and captions wrap before crowding it out.
    FlowRow(Modifier.fillMaxWidth(), itemVerticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        IconButton(
            onClick = onToggle,
            enabled = !state.busy && !state.preparing,
            modifier = Modifier.size(48.dp).testTag("voice.highlight.toggle").semantics { contentDescription = action }
        ) {
            Box(Modifier.size(42.dp).background(colors.primary, CircleShape), contentAlignment = Alignment.Center) {
                if (state.preparing) {
                    CircularProgressIndicator(Modifier.size(20.dp), color = colors.onPrimary, strokeWidth = 2.dp)
                } else {
                    val icon = when {
                        state.complete -> Icons.Rounded.Replay
                        state.playing -> Icons.Rounded.Pause
                        else -> Icons.Rounded.PlayArrow
                    }
                    Icon(icon, null, Modifier.size(23.dp), tint = colors.onPrimary)
                }
            }
        }
        VoiceHighlightWaveform(transcript, state, onSeek, Modifier.weight(1f).widthIn(min = 80.dp))
        Text(
            "${elapsed(state.positionMs)} / ${elapsed(duration)}",
            color = colors.onSurface,
            fontSize = 11.sp,
            lineHeight = 15.sp,
            letterSpacing = (-.2).sp
        )
        if (onCaptions != null) CaptionButton(captions, onCaptions, label = false)
    }
    val error = state.error ?: if (state.busy) "Finish Voice Chat to play this highlight." else null
    if (error != null) Text(error, color = colors.onSurface, fontSize = 13.sp, lineHeight = 18.sp)
    AnimatedVisibility(captions || error != null) {
        val caption = buildAnnotatedString {
            append(transcript)
            state.word?.takeIf { !it.isEmpty() && it.first >= 0 && it.last < length }?.let {
                addStyle(SpanStyle(background = colors.primary, color = colors.onPrimary), it.first, it.last + 1)
            }
        }
        Text(
            caption,
            Modifier.padding(top = 8.dp).testTag("voice.highlight.captions"),
            color = colors.onSurface,
            fontSize = 14.sp,
            lineHeight = 21.sp
        )
    }
}

@Composable
private fun VoiceHighlightWaveform(
    transcript: String,
    state: VoiceHighlightPlaybackState,
    onSeek: (Float) -> Unit,
    modifier: Modifier
) {
    val tint = MaterialTheme.colorScheme.primary
    val inactive = MaterialTheme.colorScheme.onSurface.copy(.37f)
    val seek by rememberUpdatedState(onSeek)
    val enabled = state.durationMs > 0 && !state.busy && !state.preparing
    var scrub by remember(transcript, enabled) { mutableFloatStateOf(-1f) }
    val progress = if (scrub >= 0) scrub else state.progress.coerceIn(0f, 1f)
    // Streaming synthesis has no samples ahead of the playhead. Give each word a stable visual beat.
    val beats = remember(transcript) {
        val words = transcript.split(Regex("\\s+"))
        FloatArray(41) { index ->
            val word = words[index * words.size / 41]
            (word.length * .11f + (index % 3) * .1f).coerceIn(.08f, 1f)
        }
    }
    Canvas(
        modifier.height(48.dp).testTag("voice.highlight.seek")
            .semantics {
                contentDescription = "Voice highlight position"
                progressBarRangeInfo = ProgressBarRangeInfo(progress, 0f..1f)
                if (enabled) {
                    setProgress {
                        if (!it.isFinite()) return@setProgress false
                        seek(it.coerceIn(0f, 1f))
                        true
                    }
                } else {
                    disabled()
                }
            }
            .pointerInput(transcript, enabled) {
                if (enabled) detectTapGestures { seek((it.x / size.width).coerceIn(0f, 1f)) }
            }
            .pointerInput(transcript, enabled) {
                if (enabled) {
                    detectHorizontalDragGestures(
                        onDragCancel = { scrub = -1f },
                        onDragEnd = {
                            if (scrub >= 0f) seek(scrub)
                            scrub = -1f
                        }
                    ) { change, _ ->
                        change.consume()
                        scrub = (change.position.x / size.width).coerceIn(0f, 1f)
                    }
                }
            }
    ) {
        val count = (size.width / 4.dp.toPx()).toInt().coerceIn(1, beats.size)
        val pitch = size.width / count
        repeat(count) { i ->
            val x = (i + .5f) * pitch
            val amplitude = if (i == (progress * count).toInt() && state.playing && scrub < 0f) state.level else null
            val height = 2.dp.toPx() + 12.dp.toPx() * (amplitude ?: beats[i * beats.size / count])
            drawLine(
                if (i + .5f <= progress * count) tint else inactive,
                Offset(x, center.y - height),
                Offset(x, center.y + height),
                strokeWidth = minOf(pitch * .64f, 3.dp.toPx()),
                cap = StrokeCap.Round
            )
        }
    }
}
