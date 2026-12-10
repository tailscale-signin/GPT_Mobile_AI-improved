package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Bounded compact JSON UTF-8 measurement without rendering the original record. */
internal object ReplayJsonBytes {
    private const val MAX_DEPTH = 128

    /** Returns limit + 1 on overflow or excessive nesting, never a false fit. */
    fun countUpTo(value: JsonElement, limit: Int): Long = count(value, limit, null)

    /** Measure the root object after replacing one field, without copying its map. */
    fun countWithoutRootFieldUpTo(value: JsonObject, field: String, limit: Int): Long =
        count(value, limit, field)

    /** Exact compact JSON UTF-16 length, without constructing a serialized string. */
    fun countCharactersUpTo(value: JsonElement, limit: Int): Long =
        count(value, limit, null, utf8 = false)

    private fun count(value: JsonElement, limit: Int, ignoredRootField: String?, utf8: Boolean = true): Long {
        val cap = limit.coerceAtLeast(0).toLong()
        var bytes = 0L

        fun addString(text: String, quoted: Boolean) {
            if (quoted) bytes += 2
            var index = 0
            while (index < text.length && bytes <= cap) {
                val char = text[index++]
                bytes += when {
                    quoted && (char == '"' || char == '\\' || char in "\b\t\n\u000C\r") -> 2
                    quoted && char.code < 32 -> 6
                    !utf8 -> 1
                    char.code < 128 -> 1
                    char.code < 2048 -> 2
                    char.isHighSurrogate() && index < text.length && text[index].isLowSurrogate() -> {
                        index++
                        4
                    }
                    char.isSurrogate() -> 1
                    else -> 3
                }
            }
        }

        fun visit(element: JsonElement, depth: Int) {
            if (bytes > cap) return
            if (depth > MAX_DEPTH) {
                bytes = cap + 1
                return
            }
            when (element) {
                is JsonPrimitive -> addString(element.content, element.isString)
                is JsonObject -> {
                    bytes += 2
                    var first = true
                    for ((key, child) in element) {
                        if (bytes > cap) break
                        if (depth == 0 && key == ignoredRootField) continue
                        if (!first) bytes++
                        first = false
                        addString(key, true)
                        bytes++
                        visit(child, depth + 1)
                    }
                }
                is JsonArray -> {
                    bytes += 2
                    var first = true
                    for (child in element) {
                        if (bytes > cap) break
                        if (!first) bytes++
                        first = false
                        visit(child, depth + 1)
                    }
                }
            }
        }

        visit(value, 0)
        return bytes.coerceAtMost(cap + 1)
    }
}
