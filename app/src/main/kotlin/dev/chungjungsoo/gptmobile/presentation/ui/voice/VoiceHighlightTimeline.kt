package dev.chungjungsoo.gptmobile.presentation.ui.voice

import kotlin.math.roundToLong

internal data class VoiceHighlightPlaybackState(
    val playing: Boolean = false,
    val preparing: Boolean = false,
    val busy: Boolean = false,
    val progress: Float = 0f,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val word: IntRange? = null,
    val error: String? = null,
    val complete: Boolean = false,
    val level: Float? = null,
    val estimatedDuration: Boolean = true
)

/** The displayed text stays unchanged when only a suffix is resynthesized after a seek. */
internal class VoiceHighlightTimeline(val text: String) {
    private val words = Regex("""\S+""").findAll(text).map { it.range }.toList()
    private val measured = mutableMapOf<Int, LongRange>()
    private var start = 0
    private var originMs = 0L
    private var renderedEndMs: Long? = null
    private var chunk = -1
    private var chunkStart = 0
    private var chunkEnd = 0
    val suffix: String get() = text.substring(start)
    var state = VoiceHighlightPlaybackState(durationMs = estimate(1f))
        private set

    private fun estimate(rate: Float): Long {
        val speed = rate.takeIf { it.isFinite() }?.coerceIn(.5f, 2f) ?: 1f
        // Use the same lead-in and word rate as the pre-generated alert until the PCM total is known.
        return ((words.size / 2.55 + 0.4) / speed).roundToLong().coerceAtLeast(1) * 1_000
    }

    fun prepare(rate: Float) {
        val duration = if (state.estimatedDuration && start == 0) estimate(rate) else state.durationMs
        state = state.copy(playing = false, preparing = true, complete = false, durationMs = duration, error = null)
    }

    fun started() {
        state = state.copy(playing = true, preparing = false)
    }

    /** Null duration means the synthesis worker is still producing audio. Progress never implies completion. */
    fun observe(elapsedMs: Long, durationMs: Long?, level: Float?) {
        if (!state.playing) return
        val position = maxOf(state.positionMs, originMs + elapsedMs.coerceAtLeast(0))
        if (durationMs != null && durationMs > 0) renderedEndMs = originMs + durationMs
        val duration = maxOf(position, renderedEndMs ?: state.durationMs)
        state = state.copy(
            positionMs = position,
            durationMs = duration,
            estimatedDuration = renderedEndMs == null || originMs != 0L,
            progress = (position.toFloat() / duration).coerceIn(0f, .99f),
            level = level?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
        )
    }

    /** Native engine offsets refer to a display segment. Android TTS can split the same text into chunks. */
    fun caption(index: Int, segment: String, range: IntRange?, startMs: Long? = null, endMs: Long? = null) {
        if (index < chunk) return
        if (range == null ||
            range.isEmpty() ||
            range.first < 0 ||
            range.last >= segment.length ||
            segment[range.first].isLowSurrogate() ||
            segment[range.last].isHighSurrogate()
        ) {
            state = state.copy(word = null)
            return
        }
        if (index != chunk) {
            val found = text.indexOf(segment, maxOf(start, chunkEnd))
            if (found < 0) return
            chunkStart = found
            chunkEnd = found + segment.length
            chunk = index
        }
        if (text.startsWith(segment, chunkStart)) {
            val word = (chunkStart + range.first)..(chunkStart + range.last)
            if (startMs != null && endMs != null && startMs >= 0 && endMs > startMs) {
                measured[word.first] = (originMs + startMs) until (originMs + endMs)
            }
            state = state.copy(word = word)
        }
    }

    /** Retain a retry point after interruption, including when the new output has not started yet. */
    fun pause() {
        if (state.playing) reposition() else state = state.copy(preparing = false)
    }

    /** Resume at the currently spoken word, or the nearest word when a route has no word timing. */
    fun reposition(fraction: Float? = null) {
        val requested = fraction?.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: state.progress
        val index = (requested * words.size).toInt().coerceIn(0, words.lastIndex.coerceAtLeast(0))
        val target = if (fraction == null) state.positionMs else (requested * state.durationMs).toLong()
        val observed = measured.entries.lastOrNull { target in it.value }?.key
        start = when {
            requested == 0f -> 0
            fraction == null && state.word != null -> checkNotNull(state.word).first
            observed != null -> observed
            else -> words.getOrNull(index)?.first ?: 0
        }
        // Seeking restarts at a word boundary, never in the middle of a phoneme.
        originMs = measured[start]?.first?.takeIf { requested > 0f && requested < 1f && it <= target } ?: target
        renderedEndMs = null
        measured.keys.removeAll { it >= start }
        chunk = -1
        chunkEnd = start
        state = state.copy(
            playing = false,
            preparing = false,
            progress = if (requested == 1f) 1f else (originMs.toFloat() / state.durationMs).coerceIn(0f, .99f),
            positionMs = originMs,
            complete = requested == 1f,
            word = state.word.takeIf { fraction == null },
            error = null,
            level = null
        )
    }

    fun finish() {
        // Completion can arrive between clock ticks. Keep the measured suffix end, even if
        // the part before a seek was an estimate. A fast Android TTS callback may have no ticks.
        val total = maxOf(state.positionMs, renderedEndMs ?: state.positionMs.takeIf { it > originMs } ?: state.durationMs)
        state = state.copy(playing = false, preparing = false, complete = true, positionMs = total, durationMs = total, progress = 1f, level = null)
    }
}
