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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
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
    val caret = getOffsetForPosition(position)
    // A trailing-edge tap returns the next caret. Step back a whole character,
    // since the last UTF-16 unit of an emoji may have no bounds of its own.
    val characters = BreakIterator.getCharacterInstance().apply { setText(text) }
    val offset = listOf(caret, characters.preceding(caret)).firstOrNull {
        it in text.indices && !text[it].isWhitespace() && position in getBoundingBox(it)
    } ?: return null
    val word = getWordBoundary(offset)
    return if (offset in word) word else TextRange(offset, characters.following(offset))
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
    layout: TextLayoutResult,
    range: HighlightSelection,
    marks: List<ResponseMark>,
    state: ResponseHighlights,
    clearFocus: () -> Unit
) {
    val density = LocalDensity.current
    val position = remember(layout, range, density) {
        HighlightMenuPosition(
            top = layout.getBoundingBox(range.start).top.roundToInt(),
            bottom = layout.getBoundingBox(range.end - 1).bottom.roundToInt(),
            handleGap = with(density) { 32.dp.roundToPx() },
            edge = with(density) { 8.dp.roundToPx() }
        )
    }
    val matching = marks.firstOrNull { it.start < range.end && it.end > range.start }
    // A custom ink already present in this answer can be reused without opening
    // settings. Nothing is copied to another reply or a device preference.
    val custom = state.marks.lastOrNull { mark -> highlightPens.none { it.argb == mark.color } }
    val active = !state.saving
    Popup(popupPositionProvider = position) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shadowElevation = 8.dp,
            modifier = Modifier.testTag("highlight_quick_actions")
        ) {
            Column(Modifier.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    val choices = if (custom == null) highlightPens else highlightPens + HighlightPen(custom.label, custom.color)
                    choices.forEach { pen ->
                        val label = stringResource(R.string.highlighter_quick_apply, pen.name)
                        val colour = Color(pen.argb)
                        IconButton(
                            enabled = active,
                            modifier = Modifier.size(48.dp).testTag("highlight_quick_${colour.highlightHex()}")
                                .semantics { contentDescription = label },
                            onClick = {
                                val opacity = custom?.takeIf { it.color == pen.argb }?.opacity ?: matching?.opacity ?: 48
                                val ink = ResponseMark(range.key, range.start, range.end, pen.argb, pen.name, opacity, range.block)
                                state.commit(range.replace(state.marks, ink), 0)
                                clearFocus()
                            }
                        ) {
                            Box(
                                Modifier.size(32.dp).border(1.dp, colour.copy(alpha = .52f), CircleShape)
                                    .padding(4.dp).background(colour, CircleShape)
                            )
                        }
                    }
                }
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    FilledTonalButton(
                        enabled = active,
                        onClick = {
                            state.create(range)
                            if (state.sheet != null) clearFocus()
                        }
                    ) {
                        Icon(Icons.Rounded.Tune, stringResource(R.string.highlighter_options), Modifier.size(18.dp))
                        Text(stringResource(R.string.response_highlight), Modifier.padding(start = 6.dp), maxLines = 1)
                    }
                    if (matching != null) {
                        TextButton(
                            enabled = active,
                            onClick = {
                                state.commit(range.replace(state.marks, null), 1)
                                clearFocus()
                            }
                        ) { Text(stringResource(R.string.response_erase_highlight), color = MaterialTheme.colorScheme.error, maxLines = 1) }
                    }
                    IconButton(enabled = active, onClick = { state.editing = false }) {
                        Icon(Icons.Rounded.Close, stringResource(R.string.cancel))
                    }
                }
            }
        }
    }
}
