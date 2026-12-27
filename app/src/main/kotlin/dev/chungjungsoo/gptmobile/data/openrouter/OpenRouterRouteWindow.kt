package dev.chungjungsoo.gptmobile.data.openrouter

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** Size advertised across *all* current hosts of one exact model, including possible failovers. */
internal object OpenRouterRouteWindow {
    private val modelId = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,99}/[A-Za-z0-9][A-Za-z0-9._-]{0,159}")

    fun supported(endpoint: String?, model: String): Boolean =
        (endpoint.isNullOrBlank() || endpoint.trim().trimEnd('/') == "https://openrouter.ai/api/v1") &&
            model.matches(modelId) &&
            model !in setOf("openrouter/auto", "openrouter/free")

    fun floor(model: String, response: JsonObject): Int? {
        if (!supported(null, model)) return null
        val data = response["data"] as? JsonObject ?: return null
        if (data["id"] != JsonPrimitive(model)) return null
        val rows = data["endpoints"] as? JsonArray ?: return null
        if (rows.isEmpty()) return null
        var floor = Int.MAX_VALUE
        for (element in rows) {
            val row = element as? JsonObject ?: return null
            val context = positive(row["context_length"] as? JsonPrimitive) ?: return null
            val prompt = when (val value = row["max_prompt_tokens"]) {
                null, JsonNull -> context
                else -> positive(value as? JsonPrimitive) ?: return null
            }
            floor = minOf(floor, context, prompt)
        }
        return floor
    }

    private fun positive(value: JsonPrimitive?): Int? =
        value?.takeUnless { it.isString }?.intOrNull?.takeIf { it in 1 until Int.MAX_VALUE }
}
