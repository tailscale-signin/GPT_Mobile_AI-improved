package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.conversation.ResponseMark
import kotlin.math.roundToInt

internal data class HighlightMenuPosition(
    val top: Int,
    val bottom: Int,
    val reversed: Boolean,
    val handleGap: Int,
    val edge: Int,
    // The selection handles hang below the text, so the palette can sit closer above it.
    val aboveGap: Int = handleGap
) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val maxX = (windowSize.width - popupContentSize.width - edge).coerceAtLeast(0)
        val maxY = (windowSize.height - popupContentSize.height - edge).coerceAtLeast(0)
        val below = anchorBounds.top + bottom + handleGap
        val above = anchorBounds.top + top - popupContentSize.height - aboveGap
        val y = when {
            above >= edge -> above
            below <= maxY -> below
            // A tall selection may fill the viewport. Leave the moving end free.
            anchorBounds.top + (if (reversed) top else bottom) > windowSize.height / 2 -> edge
            else -> maxY
        }
        return IntOffset(
            (anchorBounds.center.x - popupContentSize.width / 2).coerceIn(minOf(edge, maxX), maxX),
            y.coerceIn(minOf(edge, maxY), maxY)
        )
    }
}

// Use the window edge while scrolling between taps. The first word may be far off screen.
private object ExtendHintPosition : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize) =
        IntOffset((windowSize.width - popupContentSize.width) / 2, (windowSize.height - popupContentSize.height).coerceAtLeast(0))
}

@Composable
internal fun HighlightExtendHint(state: ResponseHighlights, stroke: HighlightStroke) {
    fun cancel() {
        if (state.selectionOwner === stroke && state.editing && !state.saving) {
            state.selectionOwner = stroke.copy(extending = false)
        }
    }
    BackHandler(onBack = ::cancel)
    WithoutResponseSelection {
        Popup(popupPositionProvider = ExtendHintPosition) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shadowElevation = 8.dp,
                modifier = Modifier.padding(8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp)) {
                    Text(stringResource(R.string.highlighter_extend_hint), Modifier.weight(1f, fill = false))
                    IconButton(onClick = ::cancel, modifier = Modifier.testTag("highlight_extend_cancel")) {
                        Icon(Icons.Rounded.Close, stringResource(R.string.cancel))
                    }
                }
            }
        }
    }
}

/** Anchor to the selection, never to the end of a potentially very long paragraph. */
@Composable
internal fun HighlightQuickActions(
    top: Float,
    bottom: Float,
    reversed: Boolean,
    ranges: List<HighlightSelection>,
    expand: () -> Unit,
    extend: () -> Unit,
    state: ResponseHighlights,
    owner: Any,
    clearFocus: () -> Unit
) {
    if (!top.isFinite() || !bottom.isFinite()) return
    val density = LocalDensity.current
    val position = remember(top, bottom, reversed, density) {
        HighlightMenuPosition(
            top = top.roundToInt(),
            bottom = bottom.roundToInt(),
            reversed = reversed,
            handleGap = with(density) { 32.dp.roundToPx() },
            edge = with(density) { 8.dp.roundToPx() },
            aboveGap = with(density) { 12.dp.roundToPx() }
        )
    }
    WithoutResponseSelection {
        Popup(popupPositionProvider = position) {
            HighlightPalette(ranges, expand, extend, state, owner, clearFocus)
        }
    }
}

@Composable
private fun HighlightPalette(
    ranges: List<HighlightSelection>,
    expand: () -> Unit,
    extend: () -> Unit,
    state: ResponseHighlights,
    owner: Any,
    clearFocus: () -> Unit
) {
    val overlaps = state.marks.filter { mark ->
        ranges.any { range -> range.overlaps(mark) }
    }
    val current = ranges.sharedInk(overlaps)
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
    val sentence = action(expand)
    val extendPassage = action(extend)
    val pin = action { state.keepOpen = !state.keepOpen }
    val close = action { state.editing = false }
    val options = action {
        state.create(ranges)
        if (state.sheet != null) clearFocus()
    }
    key(owner) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shadowElevation = 8.dp,
            modifier = Modifier.testTag("highlight_quick_actions")
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f, fill = false).horizontalScroll(rememberScrollState())) {
                        choices.forEach { pen ->
                            val colour = Color(pen.argb)
                            val displayName = if (names.getValue(pen.name.lowercase()) > 1) "#${colour.highlightHex()} · ${pen.name}" else pen.name
                            val label = stringResource(R.string.highlighter_quick_apply, displayName)
                            val chosen = current?.color == pen.argb
                            val applyInk = action {
                                val opacity = current?.opacity ?: 100
                                val name = current?.takeIf { chosen }?.label ?: pen.name
                                val first = ranges.first()
                                val ink = ResponseMark(first.key, first.start, first.end, pen.argb, name, opacity, first.block, current?.invert == true)
                                state.apply(ranges.replacePassage(state.marks, ink), 0)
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
                    val invertInk = action {
                        val first = ranges.first()
                        val ink = current ?: ResponseMark(first.key, first.start, first.end, block = first.block)
                        state.apply(ranges.replacePassage(state.marks, ink.copy(invert = !ink.invert)), 0)
                    }
                    IconButton(
                        onClick = { invertInk() },
                        enabled = active,
                        modifier = Modifier.size(44.dp).semantics { contentDescription = "Invert selected text colour" }
                    ) {
                        Text(if (current?.invert == true) "◑" else "◐", style = MaterialTheme.typography.titleLarge)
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
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)) {
                    FilledTonalButton(
                        enabled = active,
                        modifier = Modifier.semantics { onClick(action = options) },
                        onClick = { options() }
                    ) {
                        Icon(Icons.Rounded.Tune, stringResource(R.string.highlighter_options), Modifier.size(18.dp))
                        Text(stringResource(R.string.response_highlight), Modifier.padding(start = 6.dp), maxLines = 1)
                    }
                    TextButton(
                        enabled = active,
                        modifier = Modifier.testTag("highlight_sentence").semantics { onClick(action = sentence) },
                        onClick = { sentence() }
                    ) {
                        Text(stringResource(R.string.highlighter_sentence), maxLines = 1)
                    }
                    TextButton(
                        enabled = active,
                        modifier = Modifier.testTag("highlight_extend").semantics { onClick(action = extendPassage) },
                        onClick = { extendPassage() }
                    ) {
                        Text(stringResource(R.string.highlighter_extend), maxLines = 1)
                    }
                    if (overlaps.isNotEmpty()) {
                        val erase = action {
                            state.apply(ranges.replacePassage(state.marks, null), overlaps.size)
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
    WithoutResponseSelection {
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
}
