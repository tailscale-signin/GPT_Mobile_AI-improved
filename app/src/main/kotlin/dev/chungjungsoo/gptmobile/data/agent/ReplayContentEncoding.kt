package dev.chungjungsoo.gptmobile.data.agent

import java.security.MessageDigest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Compact JSON identity and excerpts without a second, body-sized serialized string. */
internal object ReplayContentEncoding {
    private const val CHUNK_CHARACTERS = 4096

    data class Observation(val bytes: Long, val characters: Long, val sha256: String, val maximumChunkCharacters: Int) {
        val tokens: Int get() = ((bytes + 2) / 3).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    fun observe(content: ToolResultContent): Observation {
        val digest = MessageDigest.getInstance("SHA-256")
        var bytes = 0L
        var characters = 0L
        var maximumChunkCharacters = 0
        chunks(content) { chunk ->
            characters += chunk.length
            maximumChunkCharacters = maxOf(maximumChunkCharacters, chunk.length)
            ReplayUtf8.forEachEncodedChunk(chunk) { encoded ->
                bytes += encoded.size
                digest.update(encoded)
            }
        }
        return Observation(bytes, characters, digest.digest().joinToString("") { "%02x".format(it) }, maximumChunkCharacters)
    }

    /** Size-only preflight does not build a digest or retain an optional rendered body. */
    fun bytes(content: ToolResultContent): Long = when (content) {
        is ToolResultContent.Text -> ReplayUtf8.byteCount(content.text)
        is ToolResultContent.Json -> ReplayJsonBytes.countUpTo(content.value, Int.MAX_VALUE)
        is ToolResultContent.ResourceLinks -> ReplayJsonBytes.countUpTo(links(content), Int.MAX_VALUE)
    }

    fun fitsCharacters(content: ToolResultContent, limit: Int): Boolean = when (content) {
        is ToolResultContent.Text -> content.text.length <= limit
        is ToolResultContent.Json -> ReplayJsonBytes.countCharactersUpTo(content.value, limit) <= limit
        is ToolResultContent.ResourceLinks -> ReplayJsonBytes.countCharactersUpTo(links(content), limit) <= limit
    }

    /** A preview is display-only. It never substitutes for an exact saved page or a source digest. */
    fun preview(value: JsonElement, maxCharacters: Int): String {
        if (maxCharacters <= 0) return ""
        val result = StringBuilder(maxCharacters.coerceIn(0, CHUNK_CHARACTERS))
        try {
            chunks(ToolResultContent.Json(value)) { chunk ->
                val remaining = (maxCharacters - result.length).coerceAtLeast(0)
                if (remaining > 0) result.append(chunk, 0, minOf(remaining, chunk.length))
                if (chunk.length >= remaining) throw PreviewComplete
            }
        } catch (_: PreviewComplete) {
            // Stop visiting an omitted subtree as soon as the bounded preview is filled.
        }
        if (result.lastOrNull()?.isHighSurrogate() == true) result.setLength(result.length - 1)
        return result.toString()
    }

    /** The same leading/trailing excerpt as a full render, with bounded temporary storage. */
    fun excerpt(content: ToolResultContent, maxCharacters: Int, marker: String): String {
        if (content is ToolResultContent.Text && content.text.length <= maxCharacters) return content.text
        val available = (maxCharacters - marker.length).coerceAtLeast(64)
        val headLimit = available * 2 / 3
        val tailLimit = available - headLimit
        val head = StringBuilder(headLimit)
        val tail = CharArray(tailLimit)
        var complete: StringBuilder? = StringBuilder(maxCharacters.coerceIn(0, CHUNK_CHARACTERS))
        var total = 0L
        var nextTail = 0
        chunks(content) { chunk ->
            complete = complete?.let { if (it.length.toLong() + chunk.length <= maxCharacters) it.append(chunk) else null }
            for (char in chunk) {
                if (head.length < headLimit) head.append(char)
                tail[nextTail] = char
                nextTail = (nextTail + 1) % tailLimit
                total++
            }
        }
        complete?.let { return it.toString() }
        val ending = buildString(minOf(total, tailLimit.toLong()).toInt()) {
            val count = minOf(total, tailLimit.toLong()).toInt()
            val start = if (total < tailLimit) 0 else nextTail
            repeat(count) { append(tail[(start + it) % tailLimit]) }
        }
        return head.toString() + marker + ending
    }

    private object PreviewComplete : RuntimeException(null, null, false, false)

    private fun links(content: ToolResultContent.ResourceLinks) = JsonArray(content.links.map { JsonPrimitive(it.uri) })

    /** Matches JsonElement's compact serializer, including escapes and malformed UTF-16 handling. */
    private fun chunks(content: ToolResultContent, consume: (String) -> Unit) {
        val buffer = StringBuilder(CHUNK_CHARACTERS + 2)
        fun append(char: Char) {
            // Keep valid surrogate pairs in the same encoding chunk.
            if (buffer.length >= CHUNK_CHARACTERS && !(buffer.last().isHighSurrogate() && char.isLowSurrogate())) {
                consume(buffer.toString())
                buffer.setLength(0)
            }
            buffer.append(char)
        }
        fun string(value: String, quoted: Boolean) {
            if (quoted) append('"')
            for (char in value) {
                val escape = if (!quoted) {
                    null
                } else {
                    when (char) {
                        '"' -> "\\\""
                        '\\' -> "\\\\"
                        '\b' -> "\\b"
                        '\t' -> "\\t"
                        '\n' -> "\\n"
                        '\u000C' -> "\\f"
                        '\r' -> "\\r"
                        else -> null
                    }
                }
                when {
                    escape != null -> escape.forEach(::append)
                    quoted && char.code < 32 -> {
                        "\\u00".forEach(::append)
                        append("0123456789abcdef"[char.code ushr 4])
                        append("0123456789abcdef"[char.code and 15])
                    }
                    else -> append(char)
                }
            }
            if (quoted) append('"')
        }
        fun json(value: JsonElement) {
            when (value) {
                is JsonPrimitive -> string(value.content, value.isString)
                is JsonObject -> {
                    append('{')
                    var first = true
                    for ((key, child) in value) {
                        if (!first) append(',')
                        first = false
                        string(key, true)
                        append(':')
                        json(child)
                    }
                    append('}')
                }
                is JsonArray -> {
                    append('[')
                    var first = true
                    for (child in value) {
                        if (!first) append(',')
                        first = false
                        json(child)
                    }
                    append(']')
                }
            }
        }
        when (content) {
            is ToolResultContent.Text -> string(content.text, false)
            is ToolResultContent.Json -> json(content.value)
            is ToolResultContent.ResourceLinks -> json(links(content))
        }
        if (buffer.isNotEmpty()) consume(buffer.toString())
    }
}
