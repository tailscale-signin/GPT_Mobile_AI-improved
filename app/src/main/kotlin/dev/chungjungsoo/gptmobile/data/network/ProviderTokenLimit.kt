package dev.chungjungsoo.gptmobile.data.network

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * A provider can answer HTTP 413 because the prompt and the reserved answer together exceed its limit.
 *
 * The body then carries a rate-limit code, although waiting cannot help. The two numbers in it tell how much
 * the request has to shrink. Nothing was generated, so a request with a smaller answer can follow at once.
 */
internal data class ProviderTokenLimit(val limit: Long, val requested: Long) {
    /** The largest answer that still fits, or null when the prompt itself is too large or the rest is too short to help. */
    fun answerTokens(reserved: Int?): Int? {
        if (reserved == null) return null
        val fitting = reserved - (requested - limit) - MARGIN
        return fitting.takeIf { it in MINIMUM_ANSWER until reserved }?.toInt()
    }

    companion object {
        private const val MARGIN = 128
        private const val MINIMUM_ANSWER = 1_024L
        private val numbers = Regex("""(?i)\btokens? per (?:minute|request)\b[^.\n]{0,40}?\blimit[: ]+([\d,]{1,12})[,;]?\s+requested[: ]+([\d,]{1,12})""")

        fun parse(status: Int, body: String): ProviderTokenLimit? {
            if (status != 413) return null
            val root = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
            val message = ((root["error"] as? JsonObject ?: root)["message"] as? JsonPrimitive)?.contentOrNull?.take(4_096) ?: return null
            val match = numbers.find(message) ?: return null
            fun count(index: Int) = match.groupValues[index].replace(",", "").toLongOrNull()?.takeIf { it in 1..Int.MAX_VALUE }
            val limit = count(1) ?: return null
            val requested = count(2) ?: return null
            return ProviderTokenLimit(limit, requested).takeIf { requested > limit }
        }
    }
}
