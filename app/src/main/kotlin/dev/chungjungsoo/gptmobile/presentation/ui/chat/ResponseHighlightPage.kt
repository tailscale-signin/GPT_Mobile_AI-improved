package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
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

private data class PageKeys(val current: String, val previous: String, val legacy: String) {
    fun matches(mark: ResponseMark, text: String, block: Int) =
        (mark.block == -1 || mark.block == block) &&
            (mark.matches(current, text) || mark.matches(previous, text) || mark.matches(legacy, text))
}

@Composable
private fun rememberPageKeys(document: String, page: String, sourcePage: String, text: String): PageKeys {
    val part = LocalHighlightPart.current
    return remember(document, page, sourcePage, text, part) {
        val previous = sharedHighlightPageKey(page, text)
        val current = if (part == null) previous else textPartPageKey(part, sourcePage, text)
        PageKeys(current, previous, responsePageKey(document, page, text))
    }
}

/** A saved mark inside a collapsed visual source needs a layout before it can be revealed. */
@Composable
internal fun rememberHighlightSourceExpanded(code: String, offset: Int): MutableState<Boolean> {
    val state = LocalResponseHighlights.current
    val document = LocalResponseDocument.current
    val block = LocalHighlightBlock.current
    val expanded = remember(state, code, offset, block) { mutableStateOf(false) }
    if (state == null || document == null || state.readOnly || state.marks.isEmpty()) return expanded
    val keys = rememberPageKeys(document, "code:$offset", "code:${LocalHighlightStart.current + offset}", code)
    val marked = remember(keys, block, state.marks) { state.marks.any { keys.matches(it, code, block) } }
    val requested = state.requestedMarks.any { keys.matches(it, code, block) }
    // Preserve manual collapse until the user explicitly jumps to the source.
    if (marked) LaunchedEffect(keys, requested) { expanded.value = true }
    return expanded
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
    val prose = rememberQuietStarsProse(page)
    if (state == null || document == null || !state.editing && state.marks.isEmpty()) {
        render(text, prose?.modifier ?: Modifier) { prose?.measure(it) }
        return
    }
    val block = LocalHighlightBlock.current
    val keys = rememberPageKeys(document, page, sourcePage, text.text)
    val (pageKey, previous, legacy) = keys
    val marks = remember(state.marks, keys, block) {
        state.marks.filter { keys.matches(it, text.text, block) }
    }
    if (marks.isEmpty() && !state.editing) {
        render(text, prose?.modifier ?: Modifier) { prose?.measure(it) }
        return
    }
    val background = MaterialTheme.colorScheme.background
    val fills = remember(marks, background) { marks.associateWith { highlightFill(it, background) } }
    val editing = state.editing
    val originalInk = if (style.color == Color.Unspecified) LocalContentColor.current else style.color
    val annotated = remember(text, fills, originalInk) {
        AnnotatedString.Builder(text).apply {
            fills.keys.forEach { mark ->
                val ink = if (mark.invert) Color(1f - originalInk.red, 1f - originalInk.green, 1f - originalInk.blue, originalInk.alpha) else Color.Unspecified
                addStyle(SpanStyle(color = ink, background = Color.Transparent), mark.start, mark.end)
            }
        }.toAnnotatedString()
    }
    if (editing) {
        key(state, pageKey, block) {
            SelectionEditor(state, annotated, style, pageKey, previous, legacy, page.startsWith("prose:") || page.startsWith("fallback:"), fills)
        }
        return
    }
    val overlay = LocalHighlightIsolation.current
    key(state, pageKey, marks) {
        val drawing = remember { HighlightPage(text.text, marks) }
        DisposableEffect(drawing, overlay) {
            state.pages.add(drawing)
            if (!state.readOnly) overlay?.pages?.add(drawing)
            onDispose {
                drawing.detach()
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
        render(annotated, ink.then(prose?.modifier ?: Modifier)) {
            drawing.layout(it)
            prose?.measure(it)
        }
    }
}

@Composable
private fun highlightGestures(state: ResponseHighlights, drawing: HighlightPage, overlay: HighlightIsolation?): Modifier {
    val edit = stringResource(R.string.highlighter_edit)
    // Previews open the whole reply. In the reader match the isolation mask's
    // clip, without rebuilding accessibility actions for every pixel of a scroll.
    val colours by remember(drawing) {
        derivedStateOf {
            if (state.readOnly) {
                drawing.marks.distinctBy { it.color }
            } else {
                drawing.fragments.asSequence().filter(drawing::isVisible)
                    .map { it.mark }.distinctBy { it.color }.toList()
            }
        }
    }
    // Android has a finite number of custom actions per node. A list also
    // distinguishes identically named colours without dropping any of them.
    val usePicker = colours.size > highlightPens.size || colours.distinctBy { it.label.lowercase() }.size != colours.size
    val labels = if (usePicker) emptyList() else colours.map { it.color to stringResource(R.string.highlight_isolate, it.label) }
    val pickerTitle = stringResource(R.string.highlight_isolate_picker)
    var choosing by remember(drawing, colours) { mutableStateOf(false) }

    // A previously obtained gesture or accessibility action can arrive after
    // the page was replaced, the user scrolled or another action took over.
    fun available() = overlay?.color == null && !state.editing && !state.saving && state.sheet == null && drawing in state.pages
    fun isolate(color: Int): Boolean {
        choosing = false
        if (!available() || colours.none { it.color == color }) return false
        if (state.readOnly) {
            val open = state.previewTap ?: return false
            open(color)
        } else {
            val host = overlay ?: return false
            state.cancelJump()
            host.enter(color, state.owner)
        }
        return true
    }
    if (choosing) HighlightIsolationPicker(pickerTitle, colours, { isolate(it) }, { choosing = false })
    val exit = stringResource(R.string.highlight_exit)
    return Modifier.semantics {
        val active = overlay?.session
        customActions = if (active != null) {
            listOf(CustomAccessibilityAction(exit) { overlay.exit(active) })
        } else {
            buildList {
                if (!state.readOnly) {
                    add(
                        CustomAccessibilityAction(edit) {
                            if (!available()) return@CustomAccessibilityAction false
                            state.open(drawing.marks.first(), showList = true)
                            true
                        }
                    )
                }
                if (overlay != null || state.readOnly) {
                    if (usePicker) {
                        add(
                            CustomAccessibilityAction(pickerTitle) {
                                if (!available() || colours.isEmpty()) return@CustomAccessibilityAction false
                                choosing = true
                                true
                            }
                        )
                    } else {
                        labels.forEach { (color, label) -> add(CustomAccessibilityAction(label) { isolate(color) }) }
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
                        if (state.readOnly || change.uptimeMillis - down.uptimeMillis < timeout && overlay != null) {
                            isolate(mark.color)
                            return@withTimeoutOrNull false
                        }
                        break
                    }
                }
                true
            }
            if (held != false && available()) {
                if (state.readOnly) isolate(mark.color) else state.open(mark)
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
    prose: Boolean,
    fills: Map<ResponseMark, Color>
) {
    val block = LocalHighlightBlock.current
    val document = LocalHighlightViewport.current
    val field = remember(document, pageKey, legacy, previous, block) {
        HighlightField(HighlightSelection(pageKey, legacy, marked.text, 0, marked.length, block, previous), prose)
    }
    var selection by remember(pageKey) { mutableStateOf(TextRange.Zero) }
    // Each non-empty selection owns its palette and any save still in flight.
    var owner by remember(pageKey) { mutableStateOf(Any()) }
    val focus = LocalFocusManager.current
    var focused by remember(pageKey) { mutableStateOf(false) }
    var lastRange by remember(pageKey) { mutableStateOf(TextRange.Zero) }
    val foreground = if (style.color == Color.Unspecified) LocalContentColor.current else style.color
    // Paint saved ink below the selection layer so a new selection stays visible
    // when it crosses an existing mark, even at full opacity.
    val layout = field.layout
    val fragments = remember(layout, fills) {
        if (layout == null || fills.isEmpty()) emptyList() else highlightFragments(layout, fills.keys.toList())
    }
    fun acceptsNativeSelection(): Boolean {
        val current = state.selectionOwner as? HighlightStroke ?: return true
        return !current.moving && !current.extending
    }
    fun select(value: TextRange) {
        if (!value.collapsed) {
            if (value != selection || state.selectionOwner !== owner) owner = Any()
            lastRange = value
        }
        selection = value
        state.selectionOwner = owner
    }
    DisposableEffect(state, field) {
        document?.fields?.add(field)
        onDispose {
            field.placement = null
            field.layout = null
            document?.fields?.remove(field)
            val stroke = state.selectionOwner as? HighlightStroke
            if (state.selectionOwner === owner || stroke?.ranges?.containsKey(field) == true) state.selectionOwner = null
        }
    }
    val stroke = state.selectionOwner as? HighlightStroke
    val preview = stroke?.selection(field)
    Box {
        BasicTextField(
            value = TextFieldValue(marked, preview ?: if (stroke != null) TextRange.Zero else selection),
            onValueChange = {
                if (it.text == marked.text && acceptsNativeSelection()) {
                    if (focused) select(it.selection) else selection = it.selection
                }
            },
            readOnly = true,
            textStyle = style.copy(color = foreground),
            onTextLayout = {
                field.layout = it.takeIf { result -> result.layoutInput.text.text == marked.text }
            },
            modifier = Modifier.fillMaxWidth().testTag("response_highlight_editor")
                .onFocusChanged {
                    focused = it.isFocused
                    if (focused && acceptsNativeSelection()) state.selectionOwner = owner
                }
                .selectHighlightText(state, document, field, ::select)
                .onGloballyPositioned { field.placement = it.highlightPlacement() }
                .drawBehind {
                    fragments.forEach {
                        drawRoundRect(fills.getValue(it.mark), it.rect.topLeft, it.rect.size, highlightRadius())
                    }
                }
        )
        // Moving focus to an action can collapse the field selection on pointer
        // down. Keep its range through the click, until another page owns selection.
        val active = preview ?: if (focused) selection else lastRange
        if (state.selectionOwner !== owner && (!selection.collapsed || !lastRange.collapsed)) {
            SideEffect {
                selection = TextRange.Zero
                lastRange = TextRange.Zero
            }
        } else if (focused && stroke == null) {
            SideEffect { lastRange = active }
        }
        if (stroke != null && (stroke.moving || preview == null)) return@Box
        val actionOwner = stroke ?: owner
        if (state.selectionOwner !== actionOwner || active.collapsed || state.sheet != null) return@Box
        if (stroke?.extending == true) {
            if (stroke.target === field) HighlightExtendHint(state, stroke)
            return@Box
        }
        val selected = stroke?.ranges ?: mapOf(field to field.page.copy(start = active.min, end = active.max))
        val anchor = (if (stroke == null) highlightMenuAnchor(selected, active.reversed) else stroke.menuAnchor) ?: return@Box
        if (anchor.field !== field) return@Box
        val ranges = selected.values.toList()
        val expand = {
            if (stroke != null) {
                state.selectionOwner = stroke.copy(ranges = stroke.ranges.mapValues { it.value.sentences() })
            } else {
                val expanded = ranges.single().sentences()
                select(if (active.reversed) TextRange(expanded.end, expanded.start) else TextRange(expanded.start, expanded.end))
            }
        }
        val extend = {
            state.selectionOwner = HighlightStroke(selected, field, active.reversed, moving = false, extending = true)
        }
        HighlightQuickActions(anchor.top, anchor.bottom, active.reversed, ranges, expand, extend, state, actionOwner) {
            if (focused) {
                // Clearing focus may synchronously collapse the native selection before
                // onFocusChanged runs. That callback must not replace the stroke being saved.
                focused = false
                focus.clearFocus()
            }
        }
    }
}

internal data class HighlightMenuAnchor(val field: HighlightField, val top: Float, val bottom: Float)

/** Keep a single palette next to the visible passage, even after its moving end scrolls away. */
internal fun highlightMenuAnchor(ranges: Map<HighlightField, HighlightSelection>, reversed: Boolean): HighlightMenuAnchor? {
    var first: HighlightMenuAnchor? = null
    var last: HighlightMenuAnchor? = null
    for ((field, range) in ranges) {
        val placement = field.placement?.takeIf { it.coordinates.isAttached } ?: return null
        val clip = placement.clip.translate(-placement.origin)
        if (clip.isEmpty) continue
        val measured = field.layout ?: return null
        // Native selection can arrive before layout or between two UTF-16 units.
        if (measured.layoutInput.text.text != range.text ||
            range.end > measured.highlightLayoutEnd() ||
            !ResponseMark(range.key, range.start, range.end).matches(range.key, range.text)
        ) {
            return null
        }
        val top = measured.getBoundingBox(range.start).top
        val bottom = measured.getBoundingBox(range.end - 1).bottom
        if (!top.isFinite() || !bottom.isFinite() || bottom <= clip.top || top >= clip.bottom) continue
        // Check actual glyphs in panned code and mixed-direction text. Only scan visible lines.
        val start = maxOf(range.start, measured.getLineStart(measured.getLineForVerticalPosition(clip.top)))
        val end = minOf(range.end, measured.getLineEnd(measured.getLineForVerticalPosition(clip.bottom)))
        if ((start until end).none { measured.highlightGlyph(it)?.overlaps(clip) == true }) continue
        last = HighlightMenuAnchor(field, placement.origin.y + top, placement.origin.y + bottom)
        if (first == null) first = last
    }
    val start = first ?: return null
    val end = last ?: return null
    val field = if (reversed) start.field else end.field
    val origin = field.placement?.origin?.y ?: return null
    return HighlightMenuAnchor(field, start.top - origin, end.bottom - origin)
}
