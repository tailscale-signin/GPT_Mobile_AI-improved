package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Apply bounded, exact replacements to the candidate that the reviewer checked. */
internal object ResearchAnswerPatch {
    private data class Replacement(val before: String, val after: String)

    private fun parse(response: String, digest: String): List<Replacement>? {
        if (response.length > 8_000) return null
        val packet = runCatching { Json.parseToJsonElement(response) as? JsonObject }.getOrNull() ?: return null
        fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        if (packet.keys != setOf("candidateDigest", "replacements") || packet.string("candidateDigest") != digest) return null
        val rows = packet["replacements"] as? JsonArray ?: return null
        if (rows.size !in 1..4) return null
        return rows.map { item ->
            val row = item as? JsonObject ?: return null
            if (row.keys != setOf("before", "after")) return null
            val before = row.string("before")?.takeIf { it.isNotBlank() && it.length <= 1200 } ?: return null
            val after = row.string("after")?.takeIf { it.length <= 1200 && it != before } ?: return null
            Replacement(before, after)
        }
    }

    fun validEnvelope(response: String, digest: String): Boolean = parse(response, digest) != null

    fun apply(candidate: String, candidateDigest: String, response: String): String? {
        if (IntelligenceExecutionPolicy.digest(candidate) != candidateDigest) return null
        val replacements = parse(response, candidateDigest) ?: return null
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
    fun describe(response: String, digest: String): String? = parse(response, digest)?.joinToString("\n\n") { (before, after) ->
        if (after.isBlank()) "Remove:\n> $before" else "Replace:\n> $before\n\nWith:\n> $after"
    }

    const val INSTRUCTION = "Return only JSON with candidateDigest copied from the packet and replacements, an array of 1 to 4 objects with exact before and after strings. Replace only the passages identified by the review. Each before string must occur exactly once in the candidate, with no overlapping edits. Preserve citations and supported claims. An empty after string deletes a passage. Do not invent evidence or facts. If a correction cannot be supported, qualify the claim."
}
