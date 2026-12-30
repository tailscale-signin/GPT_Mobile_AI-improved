package dev.chungjungsoo.gptmobile.presentation.ui.chat

import java.text.BreakIterator
import java.util.Locale

// At normal rates each letter gets a distinct start. Compress only the pending starts
// during bursts so a fast model never leaves seconds of text waiting to be read.
private const val STEP_MS = 23L
private const val FADE_MS = 176L
private const val LEAD_MS = 215L
internal const val GHOST_WINDOW = 128

/** Times are in display-clock milliseconds. The indices are UTF-16 offsets into the
 * actual text, with the same time for every code unit in a grapheme cluster. */
internal class GhostReveal private constructor(val first: Int, private val starts: LongArray, private val fade: Long = FADE_MS) {
    val end = first + starts.size
    val finishesAt = (starts.lastOrNull() ?: -fade) + fade

    fun alpha(offset: Int, now: Long): Float {
        if (offset !in first until end) return 1f
        val t = ((now - starts[offset - first]) / fade.toFloat()).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    fun append(text: String, previousLength: Int, now: Long): GhostReveal {
        if (text.length <= previousLength) return if (text.length == previousLength) this else Empty
        var unsettled = first
        while (unsettled < end && now - starts[unsettled - first] >= fade) unsettled++
        val from = maxOf(text.length - GHOST_WINDOW, if (unsettled < end) unsettled else previousLength)
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        // One small suffix, even for a huge response. Leave the first partial cluster
        // opaque at the window boundary, and never make an already visible base vanish.
        val contextStart = (from - 32).coerceAtLeast(0)
        iterator.setText(text.substring(contextStart))
        var index = if (from == 0) 0 else iterator.following(from - contextStart - 1) + contextStart
        val initial = index
        val times = LongArray(text.length - initial)

        var last = now - STEP_MS
        while (index < text.length) {
            val next = iterator.next().let { if (it == BreakIterator.DONE) text.length else it + contextStart }
            val time = when {
                index < previousLength && index in first until end -> starts[index - first]
                // Indentation, line breaks and word spacing have no ink.
                // Give the next visible cluster the very next start.
                text[index].isWhitespace() -> last
                index < previousLength -> now - fade
                else -> maxOf(now, last + STEP_MS)
            }
            times.fill(time, index - initial, next - initial)
            last = time
            index = next
        }
        if (last - now > LEAD_MS) {
            // Keep all started fades on their original trajectory. Pending letters
            // may start earlier, never later, even under continuous token pressure.
            val horizon = last - now
            for (i in times.indices) {
                if (times[i] > now) times[i] = now + (times[i] - now) * LEAD_MS / horizon
            }
        }
        return GhostReveal(initial, times, fade)
    }

    fun updatePreview(previous: String, text: String, now: Long): GhostReveal =
        if (text.startsWith(previous)) append(text, previous.length, now) else Ultra.append(text, 0, now)

    companion object {
        // Ultra advances the display clock four times faster. Keep the color trail visible for 440 real milliseconds.
        val Ultra = GhostReveal(0, LongArray(0), 440L * 4L)
        val Empty = GhostReveal(0, LongArray(0))
    }
}
