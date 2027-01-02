package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.text.TextLayoutResult
import kotlin.math.round
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal val LocalGhostWriter = compositionLocalOf<GhostWriter?> { null }

// Only a reply observed waiting on this screen may animate its first delivered
// snapshot. Reopening a completed message never creates an arrival.
internal val LocalGhostDelivery = compositionLocalOf<GhostDelivery?> { null }

internal class GhostDelivery {
    var waiting = false
}

@Composable
internal fun rememberGhostDelivery(identity: Any, pending: Boolean, hasText: Boolean): GhostDelivery? {
    val state = remember(identity) { GhostDelivery() }
    SideEffect { if (pending) state.waiting = !hasText }
    return state.takeIf { hasText && !pending && it.waiting }
}

// Lazy lists can dispose a live reply while the reader is in history. Persist
// only a position, never the answer or its mask, across that round trip.
private val clockSaver = Saver<GhostClock, Int>(
    save = { if (it.streaming) it.text.length else null },
    restore = { GhostClock(it) }
)

private class GhostClock(var restored: Int = 0) {
    val frame = mutableLongStateOf(0L)
    var now = 0L
    var lastFrame: Long? = null
    var animation: Job? = null
    var text = ""
    var streaming = false
    var ultra = false
    var reveal = GhostReveal.Empty

    fun tick(time: Long, rate: Long = 1L) {
        lastFrame?.let { now += (time - it).coerceAtLeast(0L) * rate }
        lastFrame = time
        frame.longValue = now
    }
}

internal class GhostWriter(val source: String, val reveal: GhostReveal, val links: List<IntRange>, val ultra: Boolean = false, val now: () -> Long)

/** One clock per live answer. Only the draw pass reads its changing value. */
@Composable
internal fun rememberGhostWriter(
    identity: Any,
    text: String,
    streaming: Boolean,
    enabled: Boolean,
    links: List<IntRange> = emptyList(),
    shownCharacters: Int = 0,
    onStart: (() -> () -> Unit)? = null
): GhostWriter? {
    val scope = key(identity) { rememberCoroutineScope() }
    val scale = scope.coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    val animate = enabled && scale > 0f
    val delivery = LocalGhostDelivery.current
    val clock = rememberSaveable(identity, saver = clockSaver) { GhostClock(shownCharacters).apply { this.streaming = delivery?.waiting == true } }
    val ultra = LocalReplyTint.current == ReplyTint.Ultra || clock.ultra
    // Ultra uses the normal clock so its four-times display plan runs at half its previous speed.
    val rate = androidx.compose.runtime.rememberUpdatedState(1L)
    val reveal = remember(clock, text, streaming, animate, ultra) {
        when {
            !animate || !streaming && !clock.streaming || !text.startsWith(clock.text) -> GhostReveal.Empty
            else -> {
                val plan = if (ultra && clock.reveal == GhostReveal.Empty) GhostReveal.Ultra else clock.reveal
                plan.append(text, maxOf(clock.restored, clock.text.length), clock.now)
            }
        }
    }
    SideEffect {
        clock.ultra = ultra
        // A new child (citation split, details, remounted page) must not
        // replay the delivery after this writer has claimed it.
        if (text.isNotEmpty()) delivery?.waiting = false
        clock.restored = 0
        clock.text = text
        clock.streaming = streaming
        clock.reveal = reveal
        // A burst can replace the plan every display frame. Extend the
        // running loop in place so it never loses a tick between chunks.
        if (reveal == GhostReveal.Empty) {
            clock.animation?.cancel()
            clock.lastFrame = null
        } else if (clock.now < reveal.finishesAt && clock.animation?.isActive != true) {
            clock.animation = scope.launch {
                val finish = onStart?.invoke()
                try {
                    while (clock.now < clock.reveal.finishesAt) withFrameMillis { clock.tick(it, rate.value) }
                    clock.lastFrame = null
                } finally {
                    finish?.invoke()
                }
            }
        }
    }
    if (reveal == GhostReveal.Empty) return null
    return remember(clock, reveal, links, ultra) { GhostWriter(text, reveal, links, ultra) { clock.frame.longValue } }
}

private class GlyphMask {
    private val paint = Paint()
    private var measured: TextLayoutResult? = null
    private var writer: GhostWriter? = null
    private var boxes = emptyList<Pair<Int, Rect>>()
    private var band: Rect? = null
    var layout: TextLayoutResult? = null

    fun draw(scope: ContentDrawScope, active: GhostWriter, start: Int, end: Int, layer: GraphicsLayer?) = with(scope) {
        val result = layout
        if (result == null) {
            drawContent()
            return@with
        }
        if (measured !== result || writer !== active) {
            measured = result
            writer = active
            boxes = glyphBoxes(result, active, start, end)
            band = if (layer == null || boxes.isEmpty()) {
                null
            } else {
                val top = boxes.minOf { it.second.top }
                val bottom = boxes.maxOf { it.second.bottom }
                if ((bottom - top) * 2 < size.height) Rect(0f, top, size.width, bottom) else null
            }
        }
        // A node containing only hidden syntax needs no frame invalidations.
        if (boxes.isEmpty()) {
            drawContent()
            return@with
        }
        val now = active.now()
        if (now >= active.reveal.finishesAt) {
            drawContent()
            return@with
        }
        // Mask the original rendered ink. Keep link colours, highlighted code,
        // selection, accessibility text, line breaks and hit targets unchanged.
        val canvas = drawContext.canvas
        // On long pages only the fading lines need an offscreen buffer.
        // Record once so the two disjoint clips never duplicate draw callbacks.
        val strip = band
        if (layer != null && strip != null) {
            layer.record { scope.drawContent() }
            clipRect(top = strip.top, bottom = strip.bottom, clipOp = ClipOp.Difference) { drawLayer(layer) }
        }
        var edge: Rect? = null
        canvas.saveLayer(strip ?: Rect(0f, 0f, size.width, size.height), paint)
        try {
            if (layer != null && strip != null) {
                canvas.clipRect(strip)
                drawLayer(layer)
            } else {
                drawContent()
            }
            for (i in boxes.indices) {
                val (offset, box) = boxes[i]
                val alpha = active.reveal.alpha(offset, now)
                if (active.ultra && alpha < 1f) {
                    revealInk(box, alpha)
                    if (edge == null && alpha > .05f) edge = box
                } else if (alpha < 1f) {
                    drawRect(Color.Black, box.topLeft, box.size, 1f - alpha, blendMode = BlendMode.DstOut)
                }
            }
        } finally {
            canvas.restore()
        }
        edge?.let {
            val glow = .55f + .4f * kotlin.math.sin(now / 180.0).toFloat()
            replySpark(it.topRight, glow, Color(0xFFFF77CE))
            replySpark(it.centerLeft, 1f - glow, Color(0xFFCC87FF))
        }
    }
}

/** Match from the growing edge. Markdown delimiters are absent from the laid-out
 * string. Never guess across another node or scan a settled paragraph. */
private fun glyphBoxes(result: TextLayoutResult, writer: GhostWriter, start: Int, end: Int): List<Pair<Int, Rect>> {
    val text = result.layoutInput.text.text
    val first = maxOf(start, writer.reveal.first)
    var source = minOf(writer.source.length, end) - 1
    // A newly completed [docs](https://example.org/docs) must not grab the
    // already visible label from the URL. Literal code still paints verbatim.
    val hidden = if (writer.links.isEmpty() || text.length == end - start && writer.source.regionMatches(start, text, 0, text.length)) {
        emptyList()
    } else {
        writer.links.asReversed().asSequence().takeWhile { it.last >= first }.mapNotNull { range ->
            if (range.first >= end || writer.source.getOrNull(range.first) != '[') return@mapNotNull null
            val delimiter = writer.source.indexOf("](", range.first)
            if (delimiter in range) delimiter..range.last else null
        }.toList()
    }
    var nextHidden = 0
    return buildList {
        for (i in text.indices.reversed()) {
            if (source < first) break
            while (source >= first) {
                while (nextHidden < hidden.size && source < hidden[nextHidden].first) nextHidden++
                if (nextHidden < hidden.size && source <= hidden[nextHidden].last) {
                    source = hidden[nextHidden++].first - 1
                } else if (writer.source[source] == text[i]) {
                    break
                } else {
                    source--
                }
            }
            if (source < first) break
            if (!text[i].isWhitespace()) {
                val bounds = result.getBoundingBox(i)
                // Integer edges prevent adjacent masks from leaving hairline gaps.
                val box = Rect(round(bounds.left), round(bounds.top), round(bounds.right), round(bounds.bottom))
                if (!box.isEmpty && lastOrNull()?.second != box) add(source to box)
            }
            source--
        }
    }
}

internal class GhostText(val modifier: Modifier, val layout: (TextLayoutResult) -> Unit)

/** Apply directly to Text, inside any padding or horizontal scrolling. */
@Composable
internal fun rememberGhostText(start: Int, end: Int, writer: GhostWriter? = LocalGhostWriter.current): GhostText {
    val sweep = rememberAnswerTextSweep()
    if (writer == null || end <= writer.reveal.first || start >= writer.reveal.end) {
        return if (sweep === Modifier) NoGhostText else remember(sweep) { GhostText(sweep) {} }
    }
    val mask = remember(start) { GlyphMask() }
    val layer = if (end - start > GHOST_WINDOW) rememberGraphicsLayer() else null
    return remember(mask, writer, start, end, layer, sweep) {
        // Keep frame invalidations inside the active text, away from the list item.
        GhostText(sweep.graphicsLayer().drawWithContent { mask.draw(this, writer, start, end, layer) }) { mask.layout = it }
    }
}

private val NoGhostText = GhostText(Modifier) {}
