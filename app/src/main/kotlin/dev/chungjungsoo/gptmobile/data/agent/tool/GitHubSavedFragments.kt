package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Pack adjacent text from one saved value without changing its UTF-16 offsets or cursor. */
internal object GitHubSavedFragments {
    private val textKeys = setOf("pointer", "value", "offset", "total_characters")
    private val sourceKeys = setOf("kind", "value", "offset", "total_characters", "sha256")

    /** Set on joined log lines. The block covers every saved record from `pointer` to this one. */
    const val LAST_POINTER = "last_pointer"
    private val logPointer = Regex("(.*/excerpts)/(0|[1-9][0-9]{0,8})")
    private val logLineKeys = setOf("line", "start_line", "end_line", "start_offset", "source_start_character", "source_end_character", "text")
    private val logBlockKeys = setOf("start_line", "end_line", "source_start_character", "source_end_character", "text")

    /**
     * Whole consecutive lines of a CI log. One saved record per line spent four fifths of each page on line
     * numbers and offsets, all of which follow from the first line and the text.
     */
    private class LogBlock(val parent: String, val first: Int, val last: Int, val startLine: Int, val endLine: Int, val start: Int, val end: Int, val text: String)

    private fun logBlock(fragment: JsonObject): LogBlock? {
        val value = fragment["value"] as? JsonObject ?: return null
        val joined = LAST_POINTER in fragment
        if (fragment.keys != if (joined) setOf("pointer", "value", LAST_POINTER) else setOf("pointer", "value")) return null
        if (value.keys != if (joined) logBlockKeys else logLineKeys) return null
        fun number(key: String) = (value[key] as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.intOrNull
        fun pointer(key: String) = (fragment[key] as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content?.let(logPointer::matchEntire)
        val text = (value["text"] as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content ?: return null
        val from = pointer("pointer") ?: return null
        val to = if (joined) pointer(LAST_POINTER) ?: return null else from
        val startLine = number("start_line") ?: return null
        val endLine = number("end_line") ?: return null
        val start = number("source_start_character") ?: return null
        val end = number("source_end_character") ?: return null
        val first = from.groupValues[2].toInt()
        val last = to.groupValues[2].toInt()
        if (from.groupValues[1] != to.groupValues[1] || startLine < 1 || start < 0 || end - start != text.length) return null
        if (last - first != endLine - startLine || endLine - startLine != text.count { it == '\n' }) return null
        if (!joined && (number("line") != startLine || number("start_offset") != 0)) return null
        return LogBlock(from.groupValues[1], first, last, startLine, endLine, start, end, text)
    }

    private fun joinLogLines(previous: JsonObject, next: JsonObject): JsonObject? {
        val following = logBlock(next)?.takeIf { it.first == it.last } ?: return null
        val block = logBlock(previous) ?: return null
        // A line break is one character. Any other gap or overlap keeps separate records with their own offsets.
        if (block.parent != following.parent || block.last + 1 != following.first || block.endLine + 1 != following.startLine || block.end + 1 != following.start) return null
        return buildJsonObject {
            put("pointer", "${block.parent}/${block.first}")
            put(LAST_POINTER, "${block.parent}/${following.last}")
            put(
                "value",
                buildJsonObject {
                    put("start_line", block.startLine)
                    put("end_line", following.endLine)
                    put("source_start_character", block.start)
                    put("source_end_character", following.end)
                    put("text", block.text + "\n" + following.text)
                }
            )
        }
    }

    /** The exact saved records behind one page record. A damaged block yields nothing. */
    fun records(fragment: JsonObject): List<JsonObject> {
        if (LAST_POINTER !in fragment) return listOf(fragment)
        val block = logBlock(fragment) ?: return emptyList()
        var start = block.start
        return block.text.split('\n').mapIndexed { index, text ->
            buildJsonObject {
                put("pointer", "${block.parent}/${block.first + index}")
                put(
                    "value",
                    buildJsonObject {
                        for (key in listOf("line", "start_line", "end_line")) put(key, block.startLine + index)
                        put("start_offset", 0)
                        put("source_start_character", start)
                        put("source_end_character", start + text.length)
                        put("text", text)
                    }
                )
            }.also { start += text.length + 1 }
        }
    }

    fun combine(previous: JsonObject?, next: JsonObject): JsonObject? {
        if (previous == null) return null
        joinLogLines(previous, next)?.let { return it }
        if (previous.keys != next.keys) return null
        val source = previous.keys == sourceKeys
        if (!source && previous.keys != textKeys) return null
        val identity = if (source) "kind" else "pointer"
        val pointer = previous[identity] as? JsonPrimitive ?: return null
        if (!pointer.isString || pointer != next[identity]) return null
        val first = previous["value"] as? JsonPrimitive ?: return null
        val second = next["value"] as? JsonPrimitive ?: return null
        if (!first.isString || !second.isString) return null
        val start = (previous["offset"] as? JsonPrimitive)?.intOrNull ?: return null
        val following = (next["offset"] as? JsonPrimitive)?.intOrNull ?: return null
        val total = (previous["total_characters"] as? JsonPrimitive)?.intOrNull ?: return null
        if (start < 0 ||
            total < 0 ||
            previous["total_characters"] != next["total_characters"] ||
            start.toLong() + first.content.length != following.toLong() ||
            following.toLong() + second.content.length > total.toLong()
        ) {
            return null
        }
        val value = first.content + second.content
        // A digest covers the text it is delivered with. One digest per page replaces one per 48 characters.
        val digest = if (source) mapOf("sha256" to JsonPrimitive(GitHubRepositoryStateStore.digest(value))) else emptyMap()
        return JsonObject(previous + ("value" to JsonPrimitive(value)) + digest)
    }
}
