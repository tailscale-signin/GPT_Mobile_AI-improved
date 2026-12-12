package dev.chungjungsoo.gptmobile.data.voice

/** Split only the expected length failure. Malformed input and cancellation must propagate. */
internal class SoproTextTokenLimit : IllegalArgumentException("SOPRO_TEXT_TOKEN_LIMIT")

internal object SoproTextSegments {
    const val MAX_SEGMENTS = 64

    data class Segment(val start: Int, val end: Int, val text: String, val tokens: IntArray)

    /**
     * Preflight every exact source span before inference. Prefer sentence punctuation,
     * then clause punctuation, then whitespace; never divide a word or surrogate pair.
     * Preserve the complete original text including separators for audit/caption spans.
     */
    fun plan(source: String, checkActive: () -> Unit, encode: (String) -> IntArray): List<Segment> {
        require(source.isNotBlank() && source.toByteArray(Charsets.UTF_8).size <= 16_384) { "SOPRO_INPUT_LIMIT" }
        require(!source.contains("<|") && !source.contains("|>")) { "SOPRO_TEXT_RESERVED_TAG" }
        requireWellFormedUnicode(source)
        val result = ArrayList<Segment>()
        fun split(start: Int, end: Int) {
            checkActive()
            require(result.size < MAX_SEGMENTS) { "SOPRO_SEGMENT_LIMIT" }
            val text = source.substring(start, end)
            require(text.isNotBlank()) { "SOPRO_EMPTY_SEGMENT" }
            val tokens = try {
                encode(text).also { require(it.size in 1..127) { "SOPRO_SEGMENT_TOKEN_CONTRACT" } }
            } catch (_: SoproTextTokenLimit) {
                null
            }
            if (tokens != null) {
                result += Segment(start, end, text, tokens.copyOf())
                return
            }
            val midpoint = start + (end - start) / 2
            // Restrict preferred cuts to the central half, so recursive planning
            // is bounded and cannot degenerate into repeatedly removing one word.
            val low = start + (end - start) / 4
            val high = end - (end - start) / 4
            val cuts = ArrayList<Pair<Int, Int>>()
            var cursor = start
            while (cursor < end) {
                checkActive()
                if (!space(source[cursor])) {
                    cursor++
                    continue
                }
                val run = cursor
                while (cursor < end && space(source[cursor])) cursor++
                if (run == start || cursor >= end) continue
                val previous = source[run - 1]
                val priority = if (cursor in low..high) {
                    when (previous) {
                        '.', '!', '?', '…' -> 0
                        ',', ';', ':', '—' -> 1
                        else -> 2
                    }
                } else {
                    3
                }
                cuts += cursor to priority
            }
            val cut = cuts.minWithOrNull(compareBy<Pair<Int, Int>> { it.second }.thenBy { kotlin.math.abs(it.first - midpoint) })?.first
                ?: throw SoproTextTokenLimit()
            split(start, cut)
            split(cut, end)
        }
        split(0, source.length)
        checkActive()
        check(result.joinToString("") { it.text } == source)
        return result
    }

    /** Same UTF-16 validity check as the playback byte-boundary map, without audio dependencies. */
    fun requireWellFormedUnicode(text: String) {
        var position = 0
        while (position < text.length) {
            val codePoint = text.codePointAt(position)
            require(codePoint !in 0xD800..0xDFFF) { "STREAM_TEXT_INVALID" }
            position += Character.charCount(codePoint)
        }
    }

    private fun space(c: Char) = Character.isWhitespace(c) || Character.isSpaceChar(c) || c == '\u0085'
}
