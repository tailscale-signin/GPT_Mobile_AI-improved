package dev.chungjungsoo.gptmobile.data.research

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal data class ResearchExtractionSalvage(
    val claims: List<ResearchClaim>,
    val envelopeComplete: Boolean,
    val packetComplete: Boolean,
    val rawDigest: String,
    val rejectedRows: Int
) {
    /** A truncated response cannot acknowledge completion of a source or passage packet. */
    fun json(): JsonObject = buildJsonObject {
        put("packetComplete", packetComplete)
        put("claims", JsonArray(claims.map { it.json() }))
    }
}

/** Recovers complete objects, never invented braces, quotations, facts or completion receipts. */
internal object ResearchStructuredOutput {
    private const val MAX_OUTPUT_BYTES = 96 * 1024
    private const val MAX_CLAIMS = 24

    fun salvageExtraction(
        reply: String,
        source: ResearchSource,
        requireNumericalFacts: Boolean = true,
        allowedQuestionIds: Set<String> = emptySet(),
        packetStart: Int = 0,
        packetEnd: Int = source.passage.length
    ): ResearchExtractionSalvage? {
        if (reply.toByteArray(Charsets.UTF_8).size > MAX_OUTPUT_BYTES || packetStart < 0 || packetEnd > source.passage.length || packetStart > packetEnd) return null
        val body = reply.trim().let {
            if (it.startsWith("```json")) {
                it.removePrefix("```json").removeSuffix("```").trim()
            } else if (it.startsWith("```")) {
                it.removePrefix("```").removeSuffix("```").trim()
            } else {
                it
            }
        }
        if (!body.startsWith('{')) return null
        val parsed = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
        val fullRows = parsed?.get("claims") as? JsonArray
        val recovered = if (fullRows != null) fullRows.toList() else completeClaimObjects(body) ?: return null
        if (recovered.size > MAX_CLAIMS) return null
        val validRows = recovered.mapNotNull { it as? JsonObject }.filter { row ->
            row.text("sourceId") == source.id &&
                row.text("questionId").isNotBlank() &&
                (allowedQuestionIds.isEmpty() || row.text("questionId") in allowedQuestionIds) &&
                listOf("text", "sourceId", "questionId", "quote").all { key -> (row[key] as? JsonPrimitive)?.isString == true }
        }
        val suppliedPassage = source.passage.substring(packetStart, packetEnd)
        val grounded = validatedResearchClaims(validRows, listOf(source), requireNumericalFacts = requireNumericalFacts).filter { it.quote in suppliedPassage }
        val completion = parsed?.get("packetComplete")
        val schemaComplete = parsed != null &&
            fullRows != null &&
            parsed.keys.all { it in setOf("claims", "packetComplete") } &&
            (completion == null || completion is JsonPrimitive && !completion.isString && completion.booleanOrNull != null) &&
            grounded.size == recovered.size
        // A genuine empty extraction is successful negative relevance evidence. An
        // invalid or truncated response with no grounded record is not an empty result.
        if (grounded.isEmpty() && !schemaComplete) return null
        return ResearchExtractionSalvage(
            claims = grounded,
            envelopeComplete = schemaComplete,
            packetComplete = schemaComplete && (completion == null || (completion as JsonPrimitive).booleanOrNull == true),
            rawDigest = researchHash(reply),
            rejectedRows = recovered.size - grounded.size
        )
    }

    private fun completeClaimObjects(body: String): List<JsonObject>? {
        var cursor = 1
        val seen = mutableSetOf<String>()
        while (cursor < body.length) {
            cursor = whitespace(body, cursor)
            if (cursor >= body.length || body[cursor] != '"') return null
            val keyEnd = stringEnd(body, cursor) ?: return null
            val key = (runCatching { Json.parseToJsonElement(body.substring(cursor, keyEnd)) }.getOrNull() as? JsonPrimitive)?.content ?: return null
            if (!seen.add(key) || key !in setOf("packetComplete", "claims")) return null
            cursor = whitespace(body, keyEnd)
            if (cursor >= body.length || body[cursor] != ':') return null
            cursor = whitespace(body, cursor + 1)
            if (key == "claims") return claimRows(body, cursor)
            val end = valueEnd(body, cursor) ?: return null
            val value = runCatching { Json.parseToJsonElement(body.substring(cursor, end)) }.getOrNull()
            if (value !is JsonPrimitive || value.isString || value.booleanOrNull == null) return null
            cursor = whitespace(body, end)
            if (cursor >= body.length || body[cursor] != ',') return null
            cursor++
        }
        return null
    }

    private fun claimRows(body: String, start: Int): List<JsonObject>? {
        if (start >= body.length || body[start] != '[') return null
        val rows = mutableListOf<JsonObject>()
        var cursor = whitespace(body, start + 1)
        while (cursor < body.length && rows.size <= MAX_CLAIMS) {
            if (body[cursor] == ']') break
            if (body[cursor] != '{') break
            val end = valueEnd(body, cursor) ?: break
            val row = runCatching { Json.parseToJsonElement(body.substring(cursor, end)) as? JsonObject }.getOrNull() ?: break
            rows += row
            cursor = whitespace(body, end)
            if (cursor >= body.length || body[cursor] != ',') break
            cursor = whitespace(body, cursor + 1)
        }
        return rows
    }

    private fun whitespace(body: String, start: Int): Int {
        var cursor = start
        while (cursor < body.length && body[cursor] in " \t\r\n") cursor++
        return cursor
    }

    private fun stringEnd(body: String, start: Int): Int? {
        var cursor = start + 1
        while (cursor < body.length) {
            when (body[cursor]) {
                '\\' -> cursor += 2
                '"' -> return cursor + 1
                else -> cursor++
            }
        }
        return null
    }

    private fun valueEnd(body: String, start: Int): Int? {
        if (start >= body.length) return null
        if (body[start] == '"') return stringEnd(body, start)
        if (body[start] !in "{[") {
            var end = start
            while (end < body.length && body[end] !in ",]} \t\r\n") end++
            return end.takeIf { it > start }
        }
        val stack = mutableListOf<Char>()
        var cursor = start
        while (cursor < body.length) {
            when (val token = body[cursor]) {
                '"' -> {
                    cursor = stringEnd(body, cursor) ?: return null
                    continue
                }
                '{', '[' -> {
                    stack += token
                    if (stack.size > 16) return null
                }
                '}', ']' -> {
                    if (stack.isEmpty() || stack.removeAt(stack.lastIndex) != if (token == '}') '{' else '[') return null
                    if (stack.isEmpty()) return cursor + 1
                }
            }
            cursor++
        }
        return null
    }
}
