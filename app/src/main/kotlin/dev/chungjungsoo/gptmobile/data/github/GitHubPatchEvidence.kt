package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One patch state drives every compatibility flag; missing source is never a truncated patch. */
internal object GitHubPatchEvidence {
    private enum class State { COMPLETE, TRUNCATED, UNAVAILABLE }

    private const val MAX_LOCATIONS = 16
    private val hunk = Regex("(?m)^@@ -\\d+(?:,\\d+)? \\+\\d+(?:,\\d+)? @@")

    fun present(
        value: JsonElement?,
        maximumBytes: Int,
        unavailableReason: String = "GitHub omitted the patch. Read the pinned before/after blobs for this file."
    ): JsonObject {
        require(maximumBytes >= 0)
        val patch = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
        val excerpt = patch?.let { utf8Prefix(it, maximumBytes) }
        val state = when {
            patch == null -> State.UNAVAILABLE
            excerpt != patch -> State.TRUNCATED
            else -> State.COMPLETE
        }
        return buildJsonObject {
            put("patch_state", state.name)
            put("patch_available", state != State.UNAVAILABLE)
            put("patch_unavailable", state == State.UNAVAILABLE)
            put("patch_truncated", state == State.TRUNCATED)
            put("patch_returned_bytes", excerpt?.encodeToByteArray()?.size ?: 0)
            if (state == State.UNAVAILABLE) {
                put("patch_unavailable_reason", unavailableReason)
            } else {
                put("patch", requireNotNull(excerpt))
            }
        }
    }

    /** Changed line ranges only. They tell a reader where to look and are never proof of the changed text. */
    fun locations(value: JsonElement?): String? = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
        ?.let { patch -> hunk.findAll(patch).take(MAX_LOCATIONS).joinToString("\n") { it.value } }?.takeIf(String::isNotEmpty)

    fun display(evidence: JsonObject): String {
        val patch = (evidence["patch"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        return if (evidence["patch_state"] == JsonPrimitive(State.UNAVAILABLE.name)) {
            (evidence["patch_unavailable_reason"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: "Patch unavailable."
        } else {
            patch?.ifEmpty { "Empty patch." } ?: "Patch unavailable."
        }
    }

    fun utf8Prefix(value: String, bytes: Int): String {
        if (bytes <= 0) return ""
        if (value.length <= bytes / 4 || value.encodeToByteArray().size <= bytes) return value
        var low = 0
        var high = minOf(value.length, bytes)
        while (low < high) {
            val middle = (low + high + 1) / 2
            if (value.substring(0, middle).encodeToByteArray().size <= bytes) low = middle else high = middle - 1
        }
        if (low > 0 && Character.isHighSurrogate(value[low - 1])) low--
        return value.substring(0, low)
    }
}
