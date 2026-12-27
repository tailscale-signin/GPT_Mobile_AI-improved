package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.conversation.ResponseMark
import dev.chungjungsoo.gptmobile.data.conversation.responsePageKey

internal fun sharedHighlightPageKey(page: String, text: String): String =
    responsePageKey("shared-response-v2", page, text)

internal val LocalHighlightPart = staticCompositionLocalOf<Int?> { null }
internal val LocalHighlightStart = staticCompositionLocalOf { 0 }

// Chat and Favourites can mount different Markdown trees for one answer. Persist
// the text-only ordinal and original source position, never the diagnostic ID.
internal fun textPartPageKey(part: Int, page: String, text: String): String =
    responsePageKey("shared-response-v3:$part", page, text)

@Composable
internal fun MarkdownResponsePage(
    address: (Int) -> String,
    text: AnnotatedString,
    style: TextStyle,
    render: @Composable (AnnotatedString, Modifier, (TextLayoutResult) -> Unit) -> Unit
) {
    ResponsePage(address(0), text, style, address(LocalHighlightStart.current), render)
}

/** The modifier belongs directly on the final text, inside any padding and horizontal scroll. */
@Composable
internal fun ResponsePage(
    page: String,
    text: AnnotatedString,
    style: TextStyle,
    sourcePage: String = page,
    render: @Composable (AnnotatedString, Modifier, (TextLayoutResult) -> Unit) -> Unit
) {
    val state = LocalResponseHighlights.current
    val document = LocalResponseDocument.current
    if (state == null || document == null || !state.editing && state.marks.isEmpty()) {
        render(text, Modifier, {})
        return
    }
    val block = LocalHighlightBlock.current
    val part = LocalHighlightPart.current
    val previous = remember(page, text.text) { sharedHighlightPageKey(page, text.text) }
    val pageKey = remember(part, sourcePage, previous) {
        if (part == null) previous else textPartPageKey(part, sourcePage, text.text)
    }
    val legacy = remember(document, page, text.text) { responsePageKey(document, page, text.text) }
    val marks = remember(state.marks, pageKey, previous, legacy, block) {
        state.marks.filter { (it.block == -1 || it.block == block) && (it.matches(pageKey, text.text) || it.matches(previous, text.text) || it.matches(legacy, text.text)) }
    }
    if (marks.isEmpty() && !state.editing) {
        render(text, Modifier, {})
        return
    }
    val background = MaterialTheme.colorScheme.background
    val fills = remember(marks, background) { marks.associateWith { highlightFill(it, background) } }
    val editing = state.editing
    val annotated = remember(text, fills, editing) {
        AnnotatedString.Builder(text).apply {
            fills.forEach { (mark, fill) ->
                addStyle(SpanStyle(color = highlightInk(fill), background = if (editing) fill else Color.Transparent), mark.start, mark.end)
            }
        }.toAnnotatedString()
    }
    if (editing) {
        SelectionEditor(state, annotated, style, pageKey, previous, legacy, marks)
        return
    }
    val overlay = LocalHighlightIsolation.current
    key(state, pageKey, marks) {
        val drawing = remember { HighlightPage(text.text, marks) }
        DisposableEffect(drawing, overlay) {
            state.pages.add(drawing)
            if (!state.readOnly) overlay?.pages?.add(drawing)
            onDispose {
                state.pages.remove(drawing)
                overlay?.pages?.remove(drawing)
            }
        }
        val handler = if (state.readOnly && state.previewTap == null) Modifier else highlightGestures(state, drawing, overlay)
        val ink = Modifier
            .bringIntoViewRequester(drawing.requester)
            .onGloballyPositioned(drawing::position)
            .drawBehind {
                drawing.fragments.forEach {
                    drawRoundRect(fills.getValue(it.mark), it.rect.topLeft, it.rect.size, highlightRadius())
                }
            }
            .then(handler)
        render(annotated, ink, drawing::layout)
    }
}

@Composable
private fun highlightGestures(state: ResponseHighlights, drawing: HighlightPage, overlay: HighlightIsolation?): Modifier {
    val edit = stringResource(R.string.highlighter_edit)
    val labels = drawing.marks.distinctBy { it.color }.map { it.color to stringResource(R.string.highlight_isolate, it.label) }
    val exit = stringResource(R.string.highlight_exit)
    return Modifier.semantics {
        customActions = if (overlay?.color != null) {
            listOf(
                CustomAccessibilityAction(exit) {
                    overlay.exit()
                    true
                }
            )
        } else {
            buildList {
                if (!state.readOnly) {
                    add(
                        CustomAccessibilityAction(edit) {
                            state.open(drawing.marks.first(), showList = true)
                            true
                        }
                    )
                }
                if (overlay != null || state.readOnly) {
                    labels.forEach { (color, label) ->
                        add(
                            CustomAccessibilityAction(label) {
                                if (state.readOnly) state.previewTap?.invoke(color) else overlay?.enter(color)
                                true
                            }
                        )
                    }
                }
            }
        }
    }.pointerInput(state, drawing, overlay) {
        awaitEachGesture {
            val down = awaitFirstDown(pass = PointerEventPass.Initial)
            val mark = drawing.hit(down.position) ?: return@awaitEachGesture
            down.consume()
            val timeout = viewConfiguration.longPressTimeoutMillis
            val held = withTimeoutOrNull(timeout) {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.singleOrNull() ?: return@withTimeoutOrNull false
                    if (change.id != down.id || change.isConsumed || (change.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                        return@withTimeoutOrNull false
                    }
                    if (!change.pressed) {
                        change.consume()
                        if (state.readOnly) {
                            state.previewTap?.invoke(mark.color)
                            return@withTimeoutOrNull false
                        }
                        if (change.uptimeMillis - down.uptimeMillis < timeout && overlay != null) {
                            overlay.enter(mark.color)
                            return@withTimeoutOrNull false
                        }
                        break
                    }
                }
                true
            }
            if (held != false) {
                if (state.readOnly) state.previewTap?.invoke(mark.color) else state.open(mark)
            }
        }
    }
}

@Composable
private fun SelectionEditor(
    state: ResponseHighlights,
    marked: AnnotatedString,
    style: TextStyle,
    pageKey: String,
    previous: String,
    legacy: String,
    marks: List<ResponseMark>
) {
    val block = LocalHighlightBlock.current
    var selection by remember(pageKey) { mutableStateOf(TextRange.Zero) }
    val owner = remember(pageKey) { Any() }
    val focus = LocalFocusManager.current
    var focused by remember(owner) { mutableStateOf(false) }
    var lastRange by remember(owner) { mutableStateOf(TextRange.Zero) }
    val foreground = if (style.color == Color.Unspecified) LocalContentColor.current else style.color
    Column {
        BasicTextField(
            value = TextFieldValue(marked, selection),
            onValueChange = { if (it.text == marked.text) selection = it.selection },
            readOnly = true,
            textStyle = style.copy(color = foreground),
            modifier = Modifier.fillMaxWidth().testTag("response_highlight_editor").onFocusChanged {
                focused = it.isFocused
                if (focused) state.selectionOwner = owner
            }
        )
        // Moving focus to an action can collapse the field selection on pointer
        // down. Keep its range through the click, until another page owns selection.
        val active = if (focused) selection else lastRange
        if (focused) SideEffect { lastRange = active }
        if (state.selectionOwner === owner && !active.collapsed) {
            val range = HighlightSelection(pageKey, legacy, marked.text, active.min, active.max, block, previous)
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                TextButton(
                    enabled = !state.saving,
                    onClick = {
                        // Capture the original offsets before releasing the read-only
                        // field. The dialog must not return focus to a removed field.
                        state.create(range)
                        if (focused && state.sheet != null) focus.clearFocus()
                    }
                ) { Text(stringResource(R.string.response_highlight)) }
                if (marks.any { it.start < active.max && it.end > active.min }) {
                    TextButton(enabled = !state.saving, onClick = { state.commit(range.replace(state.marks, null), 1) }) {
                        Text(stringResource(R.string.response_erase_highlight))
                    }
                }
                TextButton(onClick = { state.editing = false }) { Text(stringResource(R.string.cancel)) }
            }
        }
    }
}
