package dev.chungjungsoo.gptmobile.data.privacy

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * Combined prompts and local tool receipts carry conversation text inside JSON strings. There a line
 * break is written "\n", so a value at the start of a line looks like part of the word "n555-0100", and
 * a pattern that reads to the next space can swallow the document's own punctuation. This view decodes
 * every string onto a line of its own and maps each detection back to the original characters.
 */
internal class PrivateStructuredText private constructor(
    val text: String,
    private val starts: IntArray,
    private val ends: IntArray,
    private val pieces: List<Piece>
) {
    private class Piece(val first: Int, val last: Int, val content: Boolean)

    /** Punctuation between strings is never private. A detection that crosses it keeps only its content. */
    fun original(detected: IntRange): List<IntRange> {
        var low = pieces.binarySearchBy(detected.first) { it.first }.let { if (it >= 0) it else -it - 2 }.coerceAtLeast(0)
        return buildList {
            while (low < pieces.size && pieces[low].first <= detected.last) {
                val piece = pieces[low++]
                val first = maxOf(piece.first, detected.first)
                val last = minOf(piece.last, detected.last)
                val whole = first == detected.first && last == detected.last
                if (first <= last && (piece.content || whole)) add(starts[first] until ends[last])
            }
        }
    }

    private class Source(val text: String, val starts: IntArray, val ends: IntArray)

    private class Builder {
        private val text = StringBuilder()
        private var starts = IntArray(1024)
        private var ends = IntArray(1024)
        private val pieces = mutableListOf<Piece>()
        private var pieceStart = 0

        fun append(character: Char, start: Int, end: Int) {
            if (text.length == starts.size) {
                starts = starts.copyOf(starts.size * 2)
                ends = ends.copyOf(ends.size * 2)
            }
            starts[text.length] = start
            ends[text.length] = end
            text.append(character)
        }

        fun closePiece(content: Boolean) {
            if (text.length > pieceStart) pieces += Piece(pieceStart, text.length - 1, content)
            pieceStart = text.length
        }

        fun build() = PrivateStructuredText(text.toString(), starts.copyOf(text.length), ends.copyOf(text.length), pieces)
    }

    /** Failed attempts are bounded, so source code full of braces cannot make this quadratic. */
    private class Budget(var characters: Long)

    companion object {
        private const val MAX_NESTING = 4

        /** Null when the input holds no JSON document. Ordinary prose keeps its direct inspection. */
        fun of(input: String): PrivateStructuredText? {
            if ('"' !in input) return null
            val builder = Builder()
            val identity = Source(input, IntArray(input.length) { it }, IntArray(input.length) { it + 1 })
            val found = append(identity, builder, Budget(input.length * 8L + 4096), 0)
            return if (found) builder.build() else null
        }

        private fun append(source: Source, builder: Builder, budget: Budget, depth: Int): Boolean {
            var found = false
            var at = 0
            while (at < source.text.length) {
                val end = if (depth < MAX_NESTING) documentEnd(source.text, at, budget) else -1
                if (end < 0) {
                    builder.append(source.text[at], source.starts[at], source.ends[at])
                    at++
                } else {
                    found = true
                    builder.closePiece(content = true)
                    appendDocument(source, at, end, builder, budget, depth)
                    at = end
                }
            }
            builder.closePiece(content = true)
            return found
        }

        private fun appendDocument(source: Source, from: Int, until: Int, builder: Builder, budget: Budget, depth: Int) {
            var at = from
            while (at < until) {
                if (source.text[at] != '"') {
                    builder.append(source.text[at], source.starts[at], source.ends[at])
                    at++
                    continue
                }
                builder.append('\n', source.starts[at], source.ends[at])
                builder.closePiece(content = false)
                val decoded = decode(source, at + 1)
                append(decoded, builder, budget, depth + 1)
                at = decodedEnd(source.text, at + 1)
                builder.append('\n', source.starts[at], source.ends[at])
                at++
            }
            builder.closePiece(content = false)
        }

        private fun decodedEnd(text: String, from: Int): Int {
            var at = from
            while (text[at] != '"') at += if (text[at] == '\\') 2 else 1
            return at
        }

        private fun decode(source: Source, from: Int): Source {
            val until = decodedEnd(source.text, from)
            val text = StringBuilder(until - from)
            val starts = IntArray(until - from)
            val ends = IntArray(until - from)
            var at = from
            while (at < until) {
                val escaped = source.text[at] == '\\'
                val length = if (!escaped) {
                    1
                } else if (source.text[at + 1] == 'u') {
                    6
                } else {
                    2
                }
                starts[text.length] = source.starts[at]
                ends[text.length] = source.ends[at + length - 1]
                text.append(
                    if (!escaped) {
                        source.text[at]
                    } else {
                        when (val code = source.text[at + 1]) {
                            'n' -> '\n'
                            'r' -> '\r'
                            't' -> '\t'
                            'b' -> '\b'
                            'f' -> '\u000c'
                            'u' -> source.text.substring(at + 2, at + 6).toInt(16).toChar()
                            else -> code
                        }
                    }
                )
                at += length
            }
            return Source(text.toString(), starts.copyOf(text.length), ends.copyOf(text.length))
        }

        /** The exclusive end of a complete JSON object or array that starts here and holds a string, or -1. */
        private fun documentEnd(text: String, from: Int, budget: Budget): Int {
            if (text[from] != '{' && text[from] != '[') return -1
            var next = from + 1
            while (next < text.length && text[next].isWhitespace()) next++
            if (next == text.length || text[from] == '{' && text[next] != '"') return -1
            var depth = 0
            var strings = false
            var at = from
            while (at < text.length) {
                if (--budget.characters < 0) return -1
                when (text[at]) {
                    '"' -> {
                        strings = true
                        at++
                        while (at < text.length && text[at] != '"') at += if (text[at] == '\\') 2 else 1
                        if (at >= text.length) return -1
                    }
                    '{', '[' -> depth++
                    '}', ']' -> if (--depth == 0) return if (strings && valid(text.substring(from, at + 1))) at + 1 else -1
                }
                at++
            }
            return -1
        }

        private fun valid(document: String): Boolean = try {
            Json.parseToJsonElement(document)
            true
        } catch (_: SerializationException) {
            false
        }
    }
}
