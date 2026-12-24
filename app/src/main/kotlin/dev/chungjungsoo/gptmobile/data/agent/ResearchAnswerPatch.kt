package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Apply bounded, exact replacements to the candidate that the reviewer checked. */
internal object ResearchAnswerPatch {
    // A sentence with several long source links can pass 1,200 characters on its own.
    private const val MAXIMUM_PASSAGE = 2_400

    private data class Replacement(val before: String, val after: String)

    // A model can wrap the object in one Markdown fence or a sentence. Neither changes its content.
    private fun body(response: String): String {
        val text = response.trim()
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        return if (start <= 0 || end < start) text else text.substring(start, end + 1)
    }

    private fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    /** Why a correction cannot be used, or null when its shape is valid. */
    fun rejection(response: String): IntelligenceWorkflowSession.AdvisoryRejection? {
        if (response.length > 8_000) return IntelligenceWorkflowSession.AdvisoryRejection.TEXT_LENGTH_INVALID
        val parsed = runCatching { Json.parseToJsonElement(body(response)) }.getOrNull() ?: return IntelligenceWorkflowSession.AdvisoryRejection.JSON_INVALID
        val packet = parsed as? JsonObject ?: return IntelligenceWorkflowSession.AdvisoryRejection.OBJECT_REQUIRED
        if ("replacements" !in packet || (packet.keys - setOf("candidateDigest", "replacements")).isNotEmpty()) return IntelligenceWorkflowSession.AdvisoryRejection.FIELDS_INVALID
        val rows = packet["replacements"] as? JsonArray ?: return IntelligenceWorkflowSession.AdvisoryRejection.FIELD_TYPE_INVALID
        if (rows.size !in 1..4) return IntelligenceWorkflowSession.AdvisoryRejection.ITEM_COUNT_INVALID
        for (item in rows) {
            val row = item as? JsonObject ?: return IntelligenceWorkflowSession.AdvisoryRejection.FIELD_TYPE_INVALID
            if (row.keys != setOf("before", "after")) return IntelligenceWorkflowSession.AdvisoryRejection.FIELDS_INVALID
            val before = row.string("before") ?: return IntelligenceWorkflowSession.AdvisoryRejection.FIELD_TYPE_INVALID
            val after = row.string("after") ?: return IntelligenceWorkflowSession.AdvisoryRejection.FIELD_TYPE_INVALID
            if (before.isBlank()) return IntelligenceWorkflowSession.AdvisoryRejection.TEXT_BLANK
            if (before.length > MAXIMUM_PASSAGE || after.length > MAXIMUM_PASSAGE || after == before) return IntelligenceWorkflowSession.AdvisoryRejection.TEXT_LENGTH_INVALID
        }
        return null
    }

    /**
     * The caller already binds a correction to one candidate, and every passage must occur exactly once in it.
     * A digest that the model copied wrongly cannot select other text, so it is not a reason to drop the edit.
     */
    private fun parse(response: String): List<Replacement>? {
        if (rejection(response) != null) return null
        val rows = (Json.parseToJsonElement(body(response)) as JsonObject).getValue("replacements") as JsonArray
        return rows.map { item -> (item as JsonObject).let { Replacement(it.string("before").orEmpty(), it.string("after").orEmpty()) } }
    }

    fun validEnvelope(response: String): Boolean = rejection(response) == null

    fun apply(candidate: String, candidateDigest: String, response: String): String? {
        if (IntelligenceExecutionPolicy.digest(candidate) != candidateDigest) return null
        val replacements = parse(response) ?: return null
        val edits = mutableListOf<Triple<Int, Int, String>>()
        for ((before, after) in replacements) {
            val start = candidate.indexOf(before)
            if (start < 0 || candidate.indexOf(before, start + 1) >= 0) return null
            val end = start + before.length
            if (edits.any { start < it.second && end > it.first }) return null
            edits += Triple(start, end, after)
        }
        val result = StringBuilder(candidate)
        edits.sortedByDescending { it.first }.forEach { (start, end, replacement) -> result.replace(start, end, replacement) }
        return result.toString().takeIf { it.isNotBlank() && it != candidate }
    }

    /** Call only after applying the same response successfully. */
    fun describe(response: String): String? = parse(response)?.joinToString("\n\n") { (before, after) ->
        if (after.isBlank()) "Remove:\n> $before" else "Replace:\n> $before\n\nWith:\n> $after"
    }

    const val INSTRUCTION = "Return only JSON with candidateDigest copied from the packet and replacements, an array of 1 to 4 objects with exact before and after strings. Replace only the passages identified by the review. Each before string must occur exactly once in the candidate, with no overlapping edits. Preserve citations and supported claims. An empty after string deletes a passage. Do not invent evidence or facts. If a correction cannot be supported, qualify the claim."
}
