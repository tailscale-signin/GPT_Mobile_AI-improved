package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.isFinite
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import java.text.BreakIterator
import kotlin.math.abs
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// A document can have a different field for every Markdown paragraph. Keep only mounted
// fields, and never allow a stroke to spill into a different document or reply.
internal val LocalHighlightViewport = staticCompositionLocalOf<HighlightViewport?> { null }

internal class HighlightViewport {
    val fields = mutableSetOf<HighlightField>()
    val requester = BringIntoViewRequester()
    var coordinates: LayoutCoordinates? = null

    fun owns(field: HighlightField): Boolean {
        val host = coordinates?.takeIf { it.isAttached } ?: return false
        val child = field.placement?.coordinates?.takeIf { it.isAttached } ?: return false
        return field in fields && field.layout != null && host.findRootCoordinates() === child.findRootCoordinates()
    }

    // Request a small strip just outside the visible text. The scrollable parent
    // handles its own direction and bounds, even in a reversed chat list.
    fun edgeStrip(pointer: Offset, edge: Float): Rect? {
        val layout = coordinates ?: return null
        val bounds = layout.highlightPlacement() ?: return null
        val origin = bounds.origin
        val clip = bounds.clip.translate(-origin)
        if (clip.isEmpty || !pointer.isFinite) return null
        val local = pointer - origin
        val threshold = minOf(edge, clip.height / 4)
        val top = when {
            local.y <= clip.top + threshold && clip.top > 1f -> maxOf(0f, clip.top - edge * 2)
            local.y >= clip.bottom - threshold && clip.bottom < layout.size.height - 1f ->
                minOf(layout.size.height.toFloat(), clip.bottom + edge * 2) - 1f
            else -> return null
        }
        return Rect(clip.center.x, top, clip.center.x + 1f, top + 1f)
    }
}

internal class HighlightField(val page: HighlightSelection, val prose: Boolean) {
    var placement by mutableStateOf<HighlightPlacement?>(null)
    var layout by mutableStateOf<TextLayoutResult?>(null)
    private val characters: BreakIterator by lazy { BreakIterator.getCharacterInstance().apply { setText(page.text) } }

    fun wordAt(point: Offset): TextRange? {
        val measured = layout ?: return null
        val text = page.text
        val end = measured.highlightLayoutEnd()
        if (end == 0 || !point.isFinite) return null
        val caret = measured.getOffsetForPosition(point)
        if (caret !in 0..end) return null
        // At the join between text directions the closest caret can be the
        // opposite end of the whole run. Check the visual line only on a miss.
        fun hit(index: Int) = index in 0 until end && point in measured.getBoundingBox(index)
        val index = if (hit(caret)) {
            caret
        } else {
            characters.preceding(caret).takeIf(::hit) ?: run {
                val line = measured.getLineForVerticalPosition(point.y)
                if (point.x < measured.getLineLeft(line) || point.x >= measured.getLineRight(line)) return null
                val start = measured.getLineStart(line)
                val limit = minOf(end, measured.getLineEnd(line))
                (start until limit).firstOrNull(::hit) ?: return null
            }
        }
        if (text[index].isWhitespace()) return null
        return wordRange(index, measured.getWordBoundary(index), end)
    }

    // Android may treat both words and the *entire* emoji between them as a single word.
    // Respect the platform's linguistic boundaries, then stop at the nearest symbol cluster.
    fun wordRange(index: Int, word: TextRange, end: Int): TextRange? {
        if (index !in 0 until end || end > page.text.length) return null
        val first = if (characters.isBoundary(index)) index else characters.preceding(index)
        val next = characters.following(index)
        if (first < 0 || next <= index || next > end) return null
        val touched = TextRange(first, next)
        if (index !in word || word.max > end || word.min < 0 || symbolAt(first, next)) return touched
        var start = first
        var stop = next
        while (start > word.min) {
            val previous = characters.preceding(start)
            if (previous < word.min || symbolAt(previous, start)) break
            start = previous
        }
        while (stop < word.max) {
            val following = characters.following(stop)
            if (following <= stop || following > word.max || symbolAt(stop, following)) break
            stop = following
        }
        return TextRange(start, stop)
    }

    private fun symbolAt(start: Int, end: Int): Boolean =
        Character.getType(page.text.codePointAt(start)) == Character.OTHER_SYMBOL.toInt() ||
            page.text[end - 1] == '\u20E3' ||
            page.text[end - 1] == '\uFE0F'

    fun endpoint(point: Offset): TextRange? {
        val measured = layout ?: return null
        if (!point.isFinite || measured.lineCount == 0) return null
        if (point.y < 0f) return TextRange.Zero
        if (point.y >= measured.size.height) return TextRange(measured.highlightLayoutEnd())
        wordAt(point)?.let { return it }
        // Outside the ink, stop at the visual line's edge. A soft wrap may give
        // the first caret of the next line, and a hard wrap may include a newline.
        val line = measured.getLineForVerticalPosition(point.y)
        val start = measured.getLineStart(line)
        val end = measured.getLineEnd(line, visibleEnd = true).coerceAtLeast(start)
        val offset = measured.getOffsetForPosition(point).coerceIn(start, end)
        return TextRange(if (characters.isBoundary(offset)) offset else characters.preceding(offset).coerceAtLeast(start))
    }
}

internal data class HighlightStroke(
    val ranges: Map<HighlightField, HighlightSelection>,
    val target: HighlightField,
    val reversed: Boolean,
    val moving: Boolean,
    val extending: Boolean = false
) {
    // Share the same visibility calculation across all participating fields.
    private val menu by lazy { derivedStateOf { highlightMenuAnchor(ranges, reversed) } }
    val menuAnchor: HighlightMenuAnchor? get() = menu.value

    /** A second tap can grow either end without changing the original source offsets. */
    fun extendTo(viewport: HighlightViewport?, destination: HighlightField, word: TextRange): HighlightStroke? {
        if (!extending || ranges.isEmpty() || word.collapsed || word.max > destination.page.text.length) return null
        if (viewport != null && (!viewport.owns(destination) || ranges.keys.any { !viewport.owns(it) })) return null
        val first = ranges.keys.first()
        val last = ranges.keys.last()
        val fields = if (first === destination && last === first) {
            listOf(first)
        } else {
            if (!destination.prose || viewport == null) return null
            viewport.fields.filter {
                it.prose && it.page.block == destination.page.block && viewport.owns(it)
            }.sortedBy { it.placement?.origin?.y }
        }
        if (destination !in fields || !fields.containsAll(ranges.keys)) return null
        val index = fields.indexOf(destination)
        val before = index < fields.indexOf(first) || destination === first && word.min < ranges.getValue(first).start
        val after = index > fields.indexOf(last) || destination === last && word.max > ranges.getValue(last).end
        if (!before && !after) return copy(extending = false)
        val source = if (before) last else first
        val anchor = ranges.getValue(source)
        return highlightStroke(fields, source, TextRange(anchor.start, anchor.end), destination, word, moving = false)
    }

    fun selection(field: HighlightField): TextRange? = ranges[field]?.let {
        if (reversed) TextRange(it.end, it.start) else TextRange(it.start, it.end)
    }
}

/** The initial word stays fixed when reversing direction, including across paragraph gaps. */
internal fun highlightStroke(
    fields: List<HighlightField>,
    source: HighlightField,
    anchor: TextRange,
    target: HighlightField,
    endpoint: TextRange,
    moving: Boolean
): HighlightStroke {
    val from = fields.indexOf(source)
    val to = fields.indexOf(target)
    val reversed = to < from || to == from && endpoint.min < anchor.min
    val ranges = buildMap {
        for (i in minOf(from, to)..maxOf(from, to)) {
            val field = fields[i]
            val text = field.page.text
            var start = when {
                i == to && reversed -> endpoint.min
                i == from && !reversed -> anchor.min
                else -> 0
            }
            var end = when {
                i == to && !reversed -> endpoint.max
                i == from && reversed -> anchor.max
                else -> text.length
            }
            if (from == to) {
                start = minOf(start, anchor.min)
                end = maxOf(end, anchor.max)
            }
            while (start < end && text[start].isWhitespace()) start++
            while (end > start && text[end - 1].isWhitespace()) end--
            if (start < end) put(field, field.page.copy(start = start, end = end))
        }
    }
    return HighlightStroke(ranges, if (reversed) ranges.keys.first() else ranges.keys.last(), reversed, moving)
}

private fun HighlightField.strokeAt(
    viewport: HighlightViewport?,
    anchor: TextRange,
    pointer: Offset,
    moving: Boolean
): HighlightStroke? {
    val origin = placement?.origin ?: return null
    val height = layout?.size?.height ?: return null
    if (!pointer.isFinite) return null
    val clip = viewport?.let { it.coordinates?.highlightPlacement()?.clip ?: return null }
    val point = if (clip != null && clip.height >= 1f) {
        pointer.copy(y = pointer.y.coerceIn(clip.top, clip.bottom - 1f))
    } else {
        pointer
    }
    // Most moves stay in the original field. Only inspect other paragraphs once
    // the finger leaves it, and exclude pages beyond the current finger position.
    if (viewport == null || !prose || point.y >= origin.y && point.y < origin.y + height) {
        val end = endpoint(point - origin) ?: return null
        return highlightStroke(listOf(this), this, anchor, this, end, moving)
    }
    val upwards = point.y < origin.y
    val crossed = viewport.fields.filter { other ->
        if (!viewport.owns(other)) return@filter false
        val top = other.placement?.origin?.y ?: return@filter false
        val bottom = top + (other.layout?.size?.height ?: return@filter false)
        other.prose &&
            other.page.block == page.block &&
            (if (upwards) top <= origin.y && bottom >= point.y else top >= origin.y && top <= point.y)
    }.sortedBy { it.placement?.origin?.y }
    if (this !in crossed) return null
    val target = if (upwards) crossed.first() else crossed.last()
    val end = target.endpoint(point - (target.placement?.origin ?: return null)) ?: return null
    return highlightStroke(crossed, this, anchor, target, end, moving)
}

internal fun Modifier.selectHighlightText(
    state: ResponseHighlights,
    viewport: HighlightViewport?,
    field: HighlightField,
    select: (TextRange) -> Unit
): Modifier = pointerInput(field) {
    val edge = 20.dp.toPx()
    coroutineScope {
        awaitEachGesture {
            val down = awaitFirstDown(pass = PointerEventPass.Initial)
            fun active() = state.editing && state.sheet == null && (viewport == null || viewport.owns(field))
            if (!active()) return@awaitEachGesture
            val extension = (state.selectionOwner as? HighlightStroke)?.takeIf { it.extending }
            if (down.type == PointerType.Mouse && extension == null) return@awaitEachGesture
            val anchor = field.wordAt(down.position) ?: return@awaitEachGesture
            var stroke: HighlightStroke? = null
            var scroll: Job? = null
            var pointer = Offset.Zero

            fun update(moving: Boolean): Boolean {
                if (!active() || stroke != null && state.selectionOwner !== stroke) return false
                val next = field.strokeAt(viewport, anchor, pointer, moving) ?: return false
                if (next != stroke) {
                    stroke = next
                    state.selectionOwner = next
                }
                if (!moving && next.ranges.size == 1) next.selection(field)?.let(select)
                return true
            }
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.singleOrNull() ?: break
                    if (change.id != down.id || change.isConsumed || !active()) break
                    if (stroke == null) {
                        val elapsed = change.uptimeMillis - down.uptimeMillis
                        val delta = change.position - down.position
                        if (delta.getDistance() <= viewConfiguration.touchSlop) {
                            if (change.pressed) continue
                            if (extension != null) {
                                // Keep the anchor on a stray tap in a different block, table or code field.
                                change.consume()
                                if (state.selectionOwner === extension) {
                                    extension.extendTo(viewport, field, anchor)?.let { state.selectionOwner = it }
                                }
                                break
                            }
                            // Let the field focus and handle its native caret first.
                            awaitPointerEvent(PointerEventPass.Final)
                            if (active() && elapsed < viewConfiguration.longPressTimeoutMillis) select(anchor)
                            break
                        }
                        // Between taps even a slow swipe is navigation.
                        if (extension != null) break
                        // A quick vertical swipe scrolls. On wide code and tables allow
                        // horizontal panning too. Pausing briefly first starts a stroke.
                        val clipped = (field.placement?.clip?.width ?: 0f) + 1f < size.width
                        if (down.type == PointerType.Touch && elapsed < 150 && (abs(delta.y) > abs(delta.x) || clipped)) break
                    }
                    pointer = (field.placement?.origin ?: break) + change.position
                    if (!update(change.pressed)) break
                    change.consume()
                    if (!change.pressed) break
                    if (viewport != null && viewport.edgeStrip(pointer, edge) != null) {
                        if (scroll?.isActive != true) {
                            scroll = launch {
                                delay(220)
                                while (active() && state.selectionOwner === stroke) {
                                    val strip = viewport.edgeStrip(pointer, edge) ?: break
                                    val before = field.placement?.origin
                                    viewport.requester.bringIntoView(strip)
                                    if (field.placement?.origin == before || !update(true)) break
                                    delay(60)
                                }
                            }
                        }
                    } else {
                        scroll?.cancel()
                    }
                }
            } finally {
                scroll?.cancel()
                if (stroke?.moving == true && state.selectionOwner === stroke) state.selectionOwner = null
            }
        }
    }
}

/** Sentence iterators include inter-sentence spacing. Keep punctuation but omit that spacing. */
internal fun HighlightSelection.sentences(): HighlightSelection {
    if (start !in 0 until end || end > text.length) return this
    val boundaries = BreakIterator.getSentenceInstance().also { it.setText(text) }
    var left = boundaries.preceding(start + 1).coerceAtLeast(0)
    var right = boundaries.following(end - 1).takeIf { it != BreakIterator.DONE } ?: text.length
    while (left < right && text[left].isWhitespace()) left++
    while (right > left && text[right - 1].isWhitespace()) right--
    return if (left < right) copy(start = left, end = right) else this
}
