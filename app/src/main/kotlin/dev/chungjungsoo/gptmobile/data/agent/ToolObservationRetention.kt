package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Private run-scoped review observes execution receipts before any delivery or replay compaction. */
internal class ToolReceiptObserver(val observe: suspend (ProviderEvent.ToolCall, AgentToolResult) -> Unit) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<ToolReceiptObserver>
}

/** Bound all three representations before they enter replay, trace persistence, or a UI event. */
internal object ToolObservationRetention {
    internal const val TEXT_EXCERPT_MARKER = "\n[Observation excerpt; remaining content omitted.]\n"
    private const val OMITTED = "[omitted]"
    private const val CUT = " [cut]"

    /** The longest state, identifier or link that is dropped whole instead of being cut. */
    private const val MAX_ATOMIC_CHARACTERS = 2048
    private const val MAX_TEXT_SCAN_CHARACTERS = 256 * 1024
    private const val MAX_STRUCTURED_TEXT_DEPTH = 64
    private const val MAX_STRUCTURAL_SEPARATORS = 16 * 1024

    /** Bounded lexical preflight; the JSON parser still validates syntax. */
    internal fun structuredTextCanBeParsed(text: String): Boolean {
        if (text.length > MAX_TEXT_SCAN_CHARACTERS) return false
        var depth = 0
        var separators = 0
        var quoted = false
        var escaped = false
        for (character in text) {
            if (quoted) {
                if (escaped) {
                    escaped = false
                } else if (character == '\\') {
                    escaped = true
                } else if (character == '"') {
                    quoted = false
                }
            } else {
                when (character) {
                    '"' -> quoted = true
                    '{', '[' -> {
                        if (++depth > MAX_STRUCTURED_TEXT_DEPTH || ++separators > MAX_STRUCTURAL_SEPARATORS) return false
                    }
                    '}', ']' -> if (--depth < 0) return false
                    ',', ':' -> if (++separators > MAX_STRUCTURAL_SEPARATORS) return false
                }
            }
        }
        return depth == 0 && !quoted
    }

    private fun unparsedStructuredText(text: String, budget: Int): ToolResultContent {
        // Raw prefix is explicitly an unparsed excerpt, never a native record.
        // Reserve for JSON quoting (up to six bytes per source byte).
        val prefix = truncateUtf8(text, ((budget - 112) / 6).coerceAtLeast(0))
        return ToolResultContent.Json(
            kotlinx.serialization.json.buildJsonObject {
                put("observationTruncated", JsonPrimitive(true))
                put("structuredTextUnparsed", JsonPrimitive(true))
                put("evidence_complete", JsonPrimitive(false))
                put("excerpt", JsonPrimitive(prefix))
            }
        )
    }

    fun bound(result: AgentToolResult, maxBytes: Int = 64 * 1024): AgentToolResult = result.copy(
        content = content(result.content, maxBytes),
        retainedContent = result.retainedContent?.let { content(it, maxBytes) },
        traceContent = result.traceContent?.let { content(it, minOf(maxBytes, 8000)) }
    )

    fun content(value: ToolResultContent, maxBytes: Int): ToolResultContent {
        val budget = maxBytes.coerceIn(0, 256 * 1024)
        return when (value) {
            is ToolResultContent.Text -> {
                if (budget < 128) return ToolResultContent.Text(truncateUtf8(value.text, budget))
                if (value.text.length <= budget / 4 || value.text.length <= budget && ReplayUtf8.byteCount(value.text) <= budget) return value
                // JSON transported as text must stay parseable after retention. Never
                // append an excerpt footer inside a serialized object or array.
                // A transport may return a huge JSON string instead of a typed tree.
                // Never hydrate an unbounded tree just to produce an observation.
                val scan = value.text.take(MAX_TEXT_SCAN_CHARACTERS)
                val structured = if (scan.firstOrNull { !it.isWhitespace() } in setOf('{', '[')) {
                    if (!structuredTextCanBeParsed(value.text)) {
                        return unparsedStructuredText(value.text, budget)
                    }
                    runCatching { kotlinx.serialization.json.Json.parseToJsonElement(value.text) }.getOrNull()
                } else {
                    null
                }
                if (structured is JsonObject || structured is JsonArray) return content(ToolResultContent.Json(structured), budget)
                var referenceBytes = budget / 2 - 64
                val references = Regex("https?://[^\\s<>\\\"]{1,2048}(?=[\\s<>\\\"]|$)").findAll(scan).filter { scan.length == value.text.length || it.range.last < scan.lastIndex }.take(32).map { it.value }.distinct().filter {
                    val bytes = ReplayUtf8.byteCount(it).toInt() + 1
                    if (bytes <= referenceBytes) {
                        referenceBytes -= bytes
                        true
                    } else {
                        false
                    }
                }.joinToString("\n")
                val footer = TEXT_EXCERPT_MARKER + references
                ToolResultContent.Text(truncateUtf8(value.text, budget - ReplayUtf8.byteCount(footer).toInt()) + footer)
            }
            is ToolResultContent.ResourceLinks -> {
                var remaining = budget
                val kept = value.links.asSequence().take(32).filter { it.uri.length <= 2048 }.map { it.copy(name = it.name?.take(256)) }.takeWhile {
                    remaining -= (it.uri.length + it.name.orEmpty().length) * 6 + 64
                    remaining >= 0
                }.toList()
                ToolResultContent.ResourceLinks(kept)
            }
            is ToolResultContent.Json -> {
                if (budget < 128) return ToolResultContent.Text("[Observation omitted]".take(budget))
                if (boundedJsonBytes(value.value, budget) <= budget) return value
                var remaining = budget / 4
                fun shrink(element: JsonElement, depth: Int): JsonElement {
                    if (remaining <= 8 || depth > 16) return JsonPrimitive(OMITTED)
                    remaining -= 8
                    return when (element) {
                        is JsonPrimitive -> {
                            val safe = truncateUtf8(element.content, (remaining.coerceAtLeast(0) / 6).coerceAtMost(4096))
                            remaining -= safe.length * 6
                            when {
                                safe == element.content -> element

                                // The first letters of a state, an identifier, a link or a number read as another valid value.
                                !element.isString || element.content.length <= MAX_ATOMIC_CHARACTERS && element.content.none(Char::isWhitespace) -> {
                                    remaining += safe.length * 6 - OMITTED.length
                                    JsonPrimitive(OMITTED)
                                }

                                else -> {
                                    remaining -= CUT.length
                                    JsonPrimitive(safe + CUT)
                                }
                            }
                        }
                        is JsonArray -> JsonArray(element.asSequence().take(64).takeWhile { remaining > 16 }.map { shrink(it, depth + 1) }.toList())
                        is JsonObject -> {
                            val fields = linkedMapOf<String, JsonElement>()
                            for ((key, child) in element) {
                                if (remaining <= 16 || fields.size >= 64) break
                                val safeKey = key.take(128)
                                remaining -= safeKey.length * 6 + 4
                                fields[safeKey] = shrink(child, depth + 1)
                            }
                            JsonObject(fields)
                        }
                    }
                }
                val shrunk = shrink(value.value, 0)
                ToolResultContent.Json(
                    kotlinx.serialization.json.buildJsonObject {
                        put("observationTruncated", JsonPrimitive(true))
                        put("excerpt", shrunk)
                    }
                )
            }
        }
    }
}
