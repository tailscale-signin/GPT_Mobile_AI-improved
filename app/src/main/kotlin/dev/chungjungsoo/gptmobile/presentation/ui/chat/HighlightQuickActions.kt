package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isFinite
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.conversation.ResponseMark
import java.text.BreakIterator
import kotlin.math.roundToInt

// Read-only fields normally place a collapsed caret on a short tap. In highlighter
// mode select the touched word instead. Native long press, handles and scrolling
// keep their normal gesture ownership.
internal fun Modifier.selectHighlightWord(layout: () -> TextLayoutResult?, select: (TextRange) -> Unit): Modifier =
    pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Final).changes.singleOrNull() ?: break
                if (change.id != down.id ||
                    change.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis ||
                    (change.position - down.position).getDistance() > viewConfiguration.touchSlop
                ) {
                    break
                }
                if (!change.pressed) {
                    layout()?.wordAt(down.position)?.let(select)
                    break
                }
            }
        }
    }

private fun TextLayoutResult.wordAt(position: Offset): TextRange? {
    val text = layoutInput.text.text
    val end = highlightLayoutEnd()
    if (end == 0 || !position.isFinite) return null
    val caret = getOffsetForPosition(position)
    if (caret !in 0..end) return null
    // A trailing-edge tap returns the next caret. Step back a whole character,
    // since the last UTF-16 unit of an emoji may have no bounds of its own.
    val characters = BreakIterator.getCharacterInstance().apply { setText(text) }
    val offset = listOf(caret, characters.preceding(caret)).firstOrNull {
        it in 0 until end && !text[it].isWhitespace() && position in getBoundingBox(it)
    } ?: return null
    val word = getWordBoundary(offset)
    if (offset in word) return word.takeIf { it.max <= end }
    val next = characters.following(offset)
    return if (next > offset && next <= end) TextRange(offset, next) else null
}

private data class HighlightMenuPosition(val top: Int, val bottom: Int, val handleGap: Int, val edge: Int) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val maxX = (windowSize.width - popupContentSize.width - edge).coerceAtLeast(0)
        val maxY = (windowSize.height - popupContentSize.height - edge).coerceAtLeast(0)
        val below = anchorBounds.top + bottom + handleGap
        val above = anchorBounds.top + top - popupContentSize.height - handleGap
        val y = when {
            below <= maxY -> below
            above >= edge -> above
            // A tall selection may fill the viewport. Leave the moving end free.
            anchorBounds.top + bottom > windowSize.height / 2 -> edge
            else -> maxY
        }
        return IntOffset(
            (anchorBounds.center.x - popupContentSize.width / 2).coerceIn(minOf(edge, maxX), maxX),
            y.coerceIn(minOf(edge, maxY), maxY)
        )
    }
}

/** Anchor to the selection, never to the end of a potentially very long paragraph. */
@Composable
internal fun HighlightQuickActions(
    top: Float,
    bottom: Float,
    range: HighlightSelection,
    marks: List<ResponseMark>,
    state: ResponseHighlights,
    owner: Any,
    clearFocus: () -> Unit
) {
    val density = LocalDensity.current
    val position = remember(top, bottom, density) {
        HighlightMenuPosition(
            top = top.roundToInt(),
            bottom = bottom.roundToInt(),
            handleGap = with(density) { 32.dp.roundToPx() },
            edge = with(density) { 8.dp.roundToPx() }
        )
    }
    Popup(popupPositionProvider = position) {
        // Keep the window while dragging, but detach the previous buttons and their gestures.
        HighlightPalette(range, marks, state, owner, clearFocus)
    }
}

@Composable
private fun HighlightPalette(
    range: HighlightSelection,
    marks: List<ResponseMark>,
    state: ResponseHighlights,
    owner: Any,
    clearFocus: () -> Unit
) {
    val overlaps = marks.filter { it.start < range.end && it.end > range.start }
    val current = range.coveringMark(marks)
    // Keep the selected custom colour in reach even on a narrow screen.
    val selectedCustom = current?.takeIf { mark -> highlightPens.none { it.argb == mark.color } }
    val recent = state.marks.lastOrNull { mark ->
        mark.color != selectedCustom?.color && highlightPens.none { it.argb == mark.color }
    }
    val choices = remember(selectedCustom, recent) {
        buildList {
            selectedCustom?.let { add(HighlightPen(it.label, it.color)) }
            addAll(highlightPens)
            recent?.let { add(HighlightPen(it.label, it.color)) }
        }
    }
    val names = remember(choices) { choices.groupingBy { it.name.lowercase() }.eachCount() }
    fun currentSelection() = state.selectionOwner === owner && state.editing && state.sheet == null && !state.saving
    val active = currentSelection()
    // A service may still hold a click after the popup has moved or closed. Dispatch
    // directly through the same guard as touch, without invoking a detached button.
    val attached = remember(owner, state.marks) { mutableStateOf(true) }
    DisposableEffect(attached) { onDispose { attached.value = false } }
    fun action(run: () -> Unit): () -> Boolean = {
        val allowed = attached.value && currentSelection()
        if (allowed) run()
        allowed
    }
    val pin = action { state.keepOpen = !state.keepOpen }
    val close = action { state.editing = false }
    val options = action {
        state.create(range)
        if (state.sheet != null) clearFocus()
    }
    key(owner) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shadowElevation = 8.dp,
            modifier = Modifier.testTag("highlight_quick_actions")
        ) {
            Column(Modifier.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f, fill = false).horizontalScroll(rememberScrollState())) {
                        choices.forEach { pen ->
                            val colour = Color(pen.argb)
                            val displayName = if (names.getValue(pen.name.lowercase()) > 1) "#${colour.highlightHex()} · ${pen.name}" else pen.name
                            val label = stringResource(R.string.highlighter_quick_apply, displayName)
                            val chosen = current?.color == pen.argb
                            val applyInk = action {
                                val opacity = current?.opacity ?: recent?.takeIf { it.color == pen.argb }?.opacity ?: overlaps.firstOrNull()?.opacity ?: 48
                                val name = current?.takeIf { chosen }?.label ?: pen.name
                                val ink = ResponseMark(range.key, range.start, range.end, pen.argb, name, opacity, range.block)
                                state.commit(range.replace(state.marks, ink), 0)
                                clearFocus()
                            }
                            IconButton(
                                enabled = active,
                                modifier = Modifier.size(48.dp).testTag("highlight_quick_${colour.highlightHex()}")
                                    .semantics {
                                        contentDescription = label
                                        selected = chosen
                                        onClick(action = applyInk)
                                    },
                                onClick = { applyInk() }
                            ) {
                                Box(
                                    Modifier.size(32.dp).border(
                                        if (chosen) 2.dp else 1.dp,
                                        if (chosen) MaterialTheme.colorScheme.onSurface else colour.copy(alpha = .52f),
                                        CircleShape
                                    ).padding(4.dp).background(colour, CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (chosen) Icon(Icons.Rounded.Check, null, Modifier.size(16.dp), tint = highlightInk(colour))
                                }
                            }
                        }
                    }
                    FilledTonalIconToggleButton(
                        checked = state.keepOpen,
                        onCheckedChange = { pin() },
                        enabled = active,
                        modifier = Modifier.size(48.dp).semantics { onClick(action = pin) }
                    ) {
                        Icon(Icons.Rounded.PushPin, stringResource(R.string.highlighter_keep_open), Modifier.size(19.dp))
                    }
                }
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    FilledTonalButton(
                        enabled = active,
                        modifier = Modifier.semantics { onClick(action = options) },
                        onClick = { options() }
                    ) {
                        Icon(Icons.Rounded.Tune, stringResource(R.string.highlighter_options), Modifier.size(18.dp))
                        Text(stringResource(R.string.response_highlight), Modifier.padding(start = 6.dp), maxLines = 1)
                    }
                    if (overlaps.isNotEmpty()) {
                        val erase = action {
                            state.commit(range.replace(state.marks, null), overlaps.size)
                            clearFocus()
                        }
                        TextButton(
                            enabled = active,
                            modifier = Modifier.semantics { onClick(action = erase) },
                            onClick = { erase() }
                        ) {
                            val label = if (overlaps.size > 1) {
                                stringResource(R.string.highlighter_erase_count, overlaps.size)
                            } else {
                                stringResource(R.string.response_erase_highlight)
                            }
                            Text(label, color = MaterialTheme.colorScheme.error, maxLines = 1)
                        }
                    }
                    IconButton(
                        enabled = active,
                        modifier = Modifier.semantics { onClick(action = close) },
                        onClick = { close() }
                    ) {
                        Icon(Icons.Rounded.Close, stringResource(R.string.cancel))
                    }
                }
            }
        }
    }
}

@Composable
internal fun HighlightIsolationPicker(title: String, colours: List<ResponseMark>, onPick: (Int) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            LazyColumn(Modifier.testTag("highlight_isolation_colours")) {
                items(colours, key = { it.color }) { mark ->
                    val colour = Color(mark.color)
                    TextButton(onClick = { onPick(mark.color) }, modifier = Modifier.fillMaxWidth()) {
                        Box(Modifier.size(20.dp).background(colour, CircleShape))
                        Text("${mark.label} · #${colour.highlightHex()}", Modifier.weight(1f).padding(start = 12.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}
