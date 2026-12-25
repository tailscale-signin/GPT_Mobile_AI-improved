package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Canonical syntax or selected-target binding does not establish a successful semantic repair. */
internal object ToolArgumentNormalization {
    enum class Kind { SCHEMA_CANONICALIZATION, REPOSITORY_BINDING }

    /** Only canonical scalar spellings with one declared meaning. No inferred names, IDs or defaults. */
    fun declaredScalars(arguments: JsonObject, definition: AgentToolDefinition): JsonObject {
        if (!definition.normalizeMcpScalars) return arguments
        val schema = definition.contractSchema
        val properties = schema["properties"] as? JsonObject ?: return arguments
        val simple = setOf("type", "title", "description", "default", "enum", "minimum", "maximum")
        if (schema.keys.any { it in setOf("anyOf", "oneOf", "allOf", "if", "not", "dependentSchemas", "$" + "ref") }) return arguments
        val corrected = arguments.toMutableMap()
        for ((field, value) in arguments) {
            val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
            val rule = properties[field] as? JsonObject ?: continue
            if (rule.keys.any { it !in simple }) continue
            val scalar = when (rule["type"]) {
                JsonPrimitive("boolean") -> text.toBooleanStrictOrNull()?.let(::JsonPrimitive)
                JsonPrimitive("integer") -> text.toLongOrNull()?.takeIf { it.toString() == text }?.let(::JsonPrimitive)
                else -> null
            }
            if (scalar != null) corrected[field] = scalar
        }
        if (corrected == arguments) return arguments
        return JsonObject(corrected).takeIf { ToolArgumentValidator.errors(it, schema).isEmpty() } ?: arguments
    }

    fun retain(result: AgentToolResult, arguments: JsonObject, kind: Kind): AgentToolResult {
        val receipt = result.executionReceipt.orEmpty()
        // The inner executor owns any later correction and its outcome evidence.
        if (receipt["corrected_arguments"] is JsonObject || receipt["canonical_arguments"] is JsonObject) return result
        return result.copy(
            executionReceipt = JsonObject(
                receipt + buildJsonObject {
                    put("canonical_arguments", arguments)
                    put(
                        "argument_normalization",
                        buildJsonObject {
                            put("call_id", result.callId)
                            put("kind", kind.name)
                            put("status", "APPLIED_BEFORE_DISPATCH")
                            put("semantic_repair", false)
                            put("dispatched", result.dispatched)
                            put("outcome", if (result.isError) "FAILED" else "SUCCEEDED")
                        }
                    )
                }
            )
        )
    }
}
