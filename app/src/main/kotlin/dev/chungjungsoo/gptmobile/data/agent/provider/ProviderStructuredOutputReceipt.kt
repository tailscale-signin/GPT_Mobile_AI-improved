package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import java.security.MessageDigest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Observe the adapter's serialized format, not the desired benchmark mode. */
internal fun providerStructuredOutputReceipt(schemaJson: String?, contract: String, format: JsonObject?): ProviderEvent.RequestConfigured? {
    if (schemaJson == null) return null
    require(contract in setOf("CHAT_COMPLETIONS", "OPENAI_RESPONSES", "ANTHROPIC_MESSAGES", "GOOGLE_CONTENT"))
    val type = (format?.get("type") as? JsonPrimitive)?.content
    val mode = when {
        format == null -> "PROMPT_ONLY"
        contract == "GOOGLE_CONTENT" && format["responseJsonSchema"] is JsonObject -> "JSON_SCHEMA"
        type == "json_schema" -> {
            val selector = format["json_schema"] as? JsonObject ?: format
            if (selector["strict"] == JsonPrimitive(true)) "JSON_SCHEMA_STRICT" else "JSON_SCHEMA"
        }
        // llama.cpp uses a JSON-object selector with an attached schema.
        type == "json_object" && format["schema"] is JsonObject -> "JSON_SCHEMA"
        type == "json_object" -> "JSON_OBJECT"
        type == "text" -> "TEXT"
        else -> "PROMPT_ONLY"
    }
    return ProviderEvent.RequestConfigured(
        responseFormatMode = mode,
        responseSchemaDigest = structuredOutputDigest(schemaJson),
        responseSchemaContract = contract,
        responseFormatDigest = format?.toString()?.let(::structuredOutputDigest)
    )
}

private fun structuredOutputDigest(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xff) }
