package dev.chungjungsoo.gptmobile.data.context

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * A bounded capacity replan may omit schema annotations, never validation keywords or property names.
 * Tool descriptions, calls/results, user/source text and system/authorization instructions stay exact.
 */
internal object ToolSchemaDocumentation {
    private val annotations = setOf("description", "title", "examples", "\$comment")
    private val schemaMaps = setOf("properties", "patternProperties", "\$defs", "definitions", "dependentSchemas")
    private val schemaValues = setOf("items", "additionalItems", "additionalProperties", "unevaluatedItems", "unevaluatedProperties", "contains", "propertyNames", "not", "if", "then", "else", "contentSchema")
    private val schemaArrays = setOf("allOf", "anyOf", "oneOf", "prefixItems")

    fun compact(schema: JsonObject): JsonObject = JsonObject(
        schema.filterKeys { it !in annotations }.mapValues { (key, value) ->
            when {
                key in schemaMaps && value is JsonObject -> JsonObject(value.mapValues { (_, child) -> schemaValue(child) })
                key in schemaValues -> schemaValue(value)
                key in schemaArrays && value is JsonArray -> JsonArray(value.map(::schemaValue))
                key == "dependencies" && value is JsonObject -> JsonObject(value.mapValues { (_, child) -> if (child is JsonObject) compact(child) else child })
                else -> value
            }
        }
    )

    private fun schemaValue(value: JsonElement): JsonElement = when (value) {
        is JsonObject -> compact(value)
        is JsonArray -> JsonArray(value.map(::schemaValue))
        else -> value
    }

    fun wire(root: JsonObject): JsonObject {
        val tools = root["tools"] as? JsonArray ?: return root
        fun declaration(tool: JsonObject): JsonObject = JsonObject(
            tool.mapValues { (key, value) ->
                if (key in setOf("parameters", "parametersJsonSchema", "input_schema") && value is JsonObject) compact(value) else value
            }
        )
        val compacted = JsonArray(
            tools.map { entry ->
                val tool = entry as? JsonObject ?: return@map entry
                when {
                    tool["function"] is JsonObject -> JsonObject(tool + ("function" to declaration(tool.getValue("function") as JsonObject)))
                    tool["functionDeclarations"] is JsonArray -> JsonObject(
                        tool + ("functionDeclarations" to JsonArray((tool.getValue("functionDeclarations") as JsonArray).map { if (it is JsonObject) declaration(it) else it }))
                    )
                    else -> declaration(tool)
                }
            }
        )
        return if (compacted == tools) root else JsonObject(root + ("tools" to compacted))
    }
}
