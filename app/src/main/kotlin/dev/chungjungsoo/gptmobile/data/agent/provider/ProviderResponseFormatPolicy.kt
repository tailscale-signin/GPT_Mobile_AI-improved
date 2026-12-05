package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.model.ClientType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** JSON Schema types describe the answer, not the provider's response-format selector. */
internal object ProviderResponseFormatPolicy {
    fun chatCompletions(clientType: ClientType, schemaJson: String?, strict: Boolean = false): JsonObject? {
        if (schemaJson == null || clientType !in setOf(ClientType.LLAMA, ClientType.OPENROUTER)) return null
        val schema = Json.parseToJsonElement(schemaJson).jsonObject
        // Existing GitHub contracts already include a named, strict provider envelope.
        if ((schema["type"] as? JsonPrimitive)?.content in setOf("text", "json_object", "json_schema")) return schema
        return if (clientType == ClientType.LLAMA) {
            buildJsonObject {
                put("type", "json_object")
                put("schema", schema)
            }
        } else {
            // A generic object asks only for valid JSON. Wrapping it as json_schema
            // makes providers such as Azure reject the request before inference
            // because that dialect requires declared properties. JSON mode preserves
            // this contract; the benchmark still validates the exact returned value.
            if (schema.size == 1 && schema["type"] == JsonPrimitive("object")) {
                return buildJsonObject { put("type", "json_object") }
            }
            buildJsonObject {
                put("type", "json_schema")
                put(
                    "json_schema",
                    buildJsonObject {
                        put("name", "final_response")
                        // A raw schema need not meet the provider's narrower strict subset.
                        if (strict) put("strict", true)
                        put("schema", schema)
                    }
                )
            }
        }
    }

    /** Responses uses text.format, not the Chat Completions response_format envelope. */
    fun openAIResponses(schemaJson: String?, strict: Boolean = false): JsonObject? {
        val input = schemaJson?.let { Json.parseToJsonElement(it).jsonObject } ?: return null
        val format = input.responseFormat()
        val adapted = when (format.selector()) {
            "text" -> format
            "json_object" -> {
                val schema = format.optionalSchema()
                if (schema == null) format else responsesSchema(schema, strict = false)
            }
            "json_schema" -> {
                val envelope = (format["json_schema"] as? JsonObject) ?: JsonObject(format.filterKeys { it != "type" })
                require(envelope["schema"] is JsonObject) { "The named response format requires an object schema." }
                buildJsonObject {
                    put("type", "json_schema")
                    if ("name" !in envelope) put("name", "final_response")
                    envelope.forEach { (key, value) -> put(key, value) }
                }
            }
            else -> if (format.isBareObject()) {
                buildJsonObject { put("type", "json_object") }
            } else {
                responsesSchema(format, strict)
            }
        }
        return buildJsonObject { put("format", adapted) }
    }

    /** Anthropic output_config carries the unchanged schema inside its own format object. */
    fun anthropic(schemaJson: String?): JsonObject? {
        val schema = nativeSchema(schemaJson) ?: return null
        return buildJsonObject {
            put(
                "format",
                buildJsonObject {
                    put("type", "json_schema")
                    put("schema", schema)
                }
            )
        }
    }

    /** Gemini responseJsonSchema takes the schema itself, with responseMimeType set by the caller. */
    fun google(schemaJson: String?): JsonObject? = nativeSchema(schemaJson)

    private fun responsesSchema(schema: JsonObject, strict: Boolean): JsonObject = buildJsonObject {
        put("type", "json_schema")
        put("name", "final_response")
        if (strict) put("strict", true)
        put("schema", schema)
    }

    private fun nativeSchema(schemaJson: String?): JsonObject? {
        val format = schemaJson?.let { Json.parseToJsonElement(it).jsonObject.responseFormat() } ?: return null
        val schema = when (format.selector()) {
            "text" -> return null
            "json_object" -> format.optionalSchema() ?: return null
            "json_schema" -> {
                val envelope = (format["json_schema"] as? JsonObject) ?: format
                requireNotNull(envelope["schema"] as? JsonObject) { "The named response format requires an object schema." }
            }
            else -> format
        }
        return schema.takeUnless { it.isBareObject() }
    }

    private fun JsonObject.responseFormat(): JsonObject =
        (get("format") as? JsonObject)?.takeIf { size == 1 && it.selector() in setOf("text", "json_object", "json_schema") } ?: this

    private fun JsonObject.selector(): String? = (get("type") as? JsonPrimitive)?.content

    private fun JsonObject.optionalSchema(): JsonObject? = get("schema")?.let {
        requireNotNull(it as? JsonObject) { "The response format schema must be an object." }
    }

    private fun JsonObject.isBareObject(): Boolean = size == 1 && get("type") == JsonPrimitive("object")
}
