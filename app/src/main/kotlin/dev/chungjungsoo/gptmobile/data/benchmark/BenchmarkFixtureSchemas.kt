package dev.chungjungsoo.gptmobile.data.benchmark

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Owned fixture contracts are explicit; historical manifests retain their original bytes. */
internal object BenchmarkFixtureSchemas {
    const val LEGACY_BASIC_JSON = "{\"type\":\"object\"}"
    val basicJson = """{"type":"object","properties":{"status":{"type":"string"},"count":{"type":"integer"},"items":{"type":"array","items":{"type":"string"}}},"required":["status","count","items"],"additionalProperties":false}"""
    val expectedBasicJson = """{"status":"ready","count":3,"items":["red","green","blue"]}"""

    /** Full diagnostics retain their distinct shapes, including nested, empty and nullable values. */
    private val jsonCases = mapOf(
        "json" to basicJson,
        "json-0" to """{"type":"object","properties":{"status":{"type":"string"},"count":{"type":"integer"}},"required":["status","count"],"additionalProperties":false}""",
        "json-1" to """{"type":"object","properties":{"items":{"type":"array","items":{"type":"object","properties":{"id":{"type":"integer"},"active":{"type":"boolean"}},"required":["id","active"],"additionalProperties":false}},"next":{"type":["string","null"]}},"required":["items","next"],"additionalProperties":false}""",
        "json-2" to """{"type":"object","properties":{"text":{"type":"string"},"path":{"type":"string"}},"required":["text","path"],"additionalProperties":false}""",
        "json-3" to """{"type":"object","properties":{"integer":{"type":"integer"},"decimal":{"type":"number"},"flag":{"type":"boolean"},"empty":{"type":"array","items":{"type":"string"}}},"required":["integer","decimal","flag","empty"],"additionalProperties":false}""",
        "json-4" to """{"type":"object","properties":{"outer":{"type":"object","properties":{"inner":{"type":"array","items":{"type":"integer"}}},"required":["inner"],"additionalProperties":false},"unit":{"type":"string"}},"required":["outer","unit"],"additionalProperties":false}""",
        "json-5" to """{"type":"object","properties":{"exact":{"type":"string"},"optional":{"type":["string","null"]}},"required":["exact","optional"],"additionalProperties":false}"""
    )

    fun jsonForCase(id: String): String = requireNotNull(jsonCases[id]) { "FIXTURE_INVALID: No owned JSON response contract exists for this fixture." }
}

/** Validate only the small raw-schema vocabulary owned by the benchmark, before any request. */
internal fun benchmarkFixtureSchemaIssue(test: BenchmarkCase): String? {
    val structured = test.category == "json" || test.id.startsWith("intelligence-batch-") || test.responseSchemaJson != null
    if (!structured) return null
    val expected = test.expected ?: BenchmarkFixtureSchemas.expectedBasicJson.takeIf { test.category == "json" }
    if (expected != null && runCatching { Json.parseToJsonElement(expected) as? JsonObject }.getOrNull() == null) {
        return "FIXTURE_INVALID: Expected JSON is not a valid object; no model request was sent."
    }
    val raw = test.responseSchemaJson ?: return null
    if (raw.length > 65_536) return "FIXTURE_INVALID: Response schema exceeds the fixture size limit; no model request was sent."
    val schema = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
        ?: return "FIXTURE_INVALID: Response schema is not a valid object; no model request was sent."
    if (schema["type"] != JsonPrimitive("object")) return "FIXTURE_INVALID: Response schema must describe an object; no model request was sent."
    ownedFixtureSchemaIssue(schema, 0)?.let { return "FIXTURE_INVALID: $it; no model request was sent." }
    if (expected != null && !benchmarkJsonMatchesSchema(expected, raw)) {
        return "FIXTURE_INVALID: Expected JSON does not satisfy its response schema; no model request was sent."
    }
    return null
}

private fun ownedFixtureSchemaIssue(schema: JsonObject, depth: Int): String? {
    if (depth > 16) return "Response schema exceeds the fixture nesting limit"
    val type = when (val declared = schema["type"]) {
        is JsonPrimitive -> declared.takeIf { it.isString }?.content
        is JsonArray -> {
            val types = declared.map { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content }
            if (types.size != 2 || types.any { it == null } || types.distinct().size != types.size || "null" !in types) return "Response schema has an invalid nullable type"
            types.single { it != "null" }.takeIf { it in setOf("string", "integer", "number", "boolean") }
                ?: return "Response schema has an unsupported nullable type"
        }
        else -> null
    }
    val permitted = setOf("type", "description", "title", "enum") + when (type) {
        "object" -> setOf("properties", "required", "additionalProperties")
        "array" -> setOf("items")
        else -> emptySet()
    }
    if (schema.keys.any { it !in permitted }) return "Response schema uses an unsupported fixture keyword for its declared type"
    if (listOf("description", "title").any { key -> key in schema && (schema[key] as? JsonPrimitive)?.isString != true }) {
        return "Response schema has an invalid text annotation"
    }
    if ("enum" in schema) {
        val values = schema["enum"] as? JsonArray ?: return "Response schema has an invalid enumeration"
        if (values.isEmpty() || values.distinct().size != values.size || type !in setOf("string", "integer", "number", "boolean", "null")) {
            return "Response schema has an invalid scalar enumeration"
        }
        // Every alternative can become a readiness canary, not just the scored expected value.
        val allowedTypes = when (val declared = schema["type"]) {
            is JsonArray -> declared.filterIsInstance<JsonPrimitive>().map { it.content }.toSet()
            else -> setOf(type)
        }
        if (values.any { value -> allowedTypes.none { enumType -> matchesOwnedEnumType(value, enumType) } }) {
            return "Response schema enumeration contains a value outside its declared type"
        }
    }
    when (type) {
        "object" -> {
            val properties = schema["properties"] as? JsonObject ?: return "Object response schema is missing properties"
            val required = schema["required"] as? JsonArray ?: return "Object response schema is missing required fields"
            val keys = required.map { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content }
            if (keys.any { it == null } || keys.distinct().size != keys.size || keys.toSet() != properties.keys) return "Object response schema must require every declared property exactly once"
            if (schema["additionalProperties"] != JsonPrimitive(false)) return "Object response schema must reject additional properties"
            for (child in properties.values) {
                val nested = child as? JsonObject ?: return "A response property has no schema object"
                ownedFixtureSchemaIssue(nested, depth + 1)?.let { return it }
            }
        }
        "array" -> {
            val items = schema["items"] as? JsonObject ?: return "Array response schema is missing its item schema"
            ownedFixtureSchemaIssue(items, depth + 1)?.let { return it }
        }
        "string", "integer", "number", "boolean", "null" -> Unit
        else -> return "Response schema has an unsupported or missing type"
    }
    return null
}

private fun matchesOwnedEnumType(value: JsonElement, type: String?): Boolean {
    if (value == JsonNull) return type == "null"
    val primitive = value as? JsonPrimitive ?: return false
    if (primitive.isString) return type == "string"
    return when (type) {
        "boolean" -> primitive.content in setOf("true", "false")
        "integer" -> primitive.content.toLongOrNull() != null
        "number" -> primitive.content.toDoubleOrNull()?.isFinite() == true
        else -> false
    }
}

/** Construct a qualification value exclusively from the public schema, independently of scored cases. */
internal fun benchmarkSchemaCanary(schema: String, index: Int): String {
    require(schema.length <= 65_536 && index in 0..2)
    val root = Json.parseToJsonElement(schema) as JsonObject
    require(ownedFixtureSchemaIssue(root, 0) == null) { "Invalid owned response schema" }
    fun example(node: JsonObject, depth: Int): JsonElement {
        require(depth <= 16)
        (node["enum"] as? JsonArray)?.let { return it[index % it.size] }
        val type = when (val declared = node["type"]) {
            is JsonPrimitive -> declared.content
            is JsonArray -> declared.filterIsInstance<JsonPrimitive>().first { it.content != "null" }.content
            else -> error("Missing fixture schema type")
        }
        return when (type) {
            "object" -> JsonObject((node["properties"] as? JsonObject).orEmpty().mapValues { example(it.value as JsonObject, depth + 1) })
            "array" -> JsonArray(listOf(example(node.getValue("items") as JsonObject, depth + 1)))
            "string" -> JsonPrimitive("canary-$index")
            "integer" -> JsonPrimitive(8041 + index)
            "number" -> JsonPrimitive(30.25 + index)
            "boolean" -> JsonPrimitive(index % 2 == 0)
            "null" -> JsonNull
            else -> error("Unsupported fixture schema type")
        }
    }
    return example(root, 0).toString()
}
