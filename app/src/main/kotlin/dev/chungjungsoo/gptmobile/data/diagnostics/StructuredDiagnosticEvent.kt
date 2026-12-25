package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

private const val DIAGNOSTIC_EVENT_SCHEMA = "gptmobile.diagnostic-event.v1"
private const val MAXIMUM_EVENT_CHARACTERS = 6000
private const val MAXIMUM_EVENT_BYTES = 6000
private val diagnosticFieldName = Regex("[A-Za-z_][A-Za-z0-9_]{0,79}")
private val privateDiagnosticField = Regex("(?i)^(?:query|prompt|arguments|result|document|content|text|error_body|authorization|proxy_authorization|cookie|set_cookie|api_?key|access_?token|refresh_?token|password|client_?secret|credential|credentials)$")

/** Values are serialized before they enter the recorder; Boolean and numeric evidence stays typed. */
internal data class StructuredDiagnosticEvent(val name: String, val fields: JsonObject) {
    fun summary(): String = buildString {
        append(name)
        fields.forEach { (key, value) ->
            append(" · ")
            append(key)
            append('=')
            append((value as? JsonPrimitive)?.content ?: value.toString())
        }
    }
}

internal fun parseStructuredDiagnosticEvent(payload: String): StructuredDiagnosticEvent? {
    if (!payload.startsWith('{') || payload.length > MAXIMUM_EVENT_CHARACTERS) return null
    val value = parseDiagnosticJson(payload) as? JsonObject ?: return null
    if (value["schema"] != JsonPrimitive(DIAGNOSTIC_EVENT_SCHEMA)) return null
    val name = (value["event"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.matches(Regex("[A-Za-z][A-Za-z0-9_.:-]{0,127}")) } ?: return null
    val fields = value["fields"] as? JsonObject ?: return null
    return StructuredDiagnosticEvent(name, fields)
}

/**
 * This API accepts diagnostic metadata only. Opaque objects are never stringified,
 * private payload keys are omitted, and the bounded result is always complete JSON.
 */
internal fun structuredDiagnosticEventMessage(eventName: String, fields: Map<String, Any?>): String = DiagnosticProcessingBudget.optional { allowance ->
    var remainingNodes = if (allowance.constrained) 16 else 256
    // Reserve the envelope and omission counters before constructing any fields.
    var remainingBytes = if (allowance.constrained) 768 else 5000
    var omittedFields = 0
    fun primitive(value: JsonPrimitive): JsonPrimitive? {
        val encoded = value.toString() // Input leaves are bounded before this allocation.
        val bytes = diagnosticUtf8Length(encoded, remainingBytes)
        if (bytes < 0) {
            omittedFields++
            return null
        }
        remainingBytes -= bytes
        return value
    }
    fun safeValue(value: Any?, depth: Int): JsonElement? {
        if (depth > 8 || --remainingNodes < 0 || !allowance.node(depth) || remainingBytes < 32) {
            omittedFields++
            return null
        }
        remainingBytes -= 4 // Container separators; conservative for scalar values.
        fun safeObject(values: Map<*, *>): JsonObject = buildJsonObject {
            var visited = 0
            for ((key, child) in values) {
                if (visited++ >= 64 || remainingNodes <= 0 || remainingBytes < 128 || allowance.exhausted) {
                    omittedFields += (values.size - visited + 1).coerceAtLeast(0)
                    break
                }
                val name = key as? String
                if (name == null || name.length > 80 || !diagnosticFieldName.matches(name) || privateDiagnosticField.matches(name)) {
                    omittedFields++
                } else {
                    remainingBytes -= name.length + 4
                    safeValue(child, depth + 1)?.let { put(name, it) }
                }
            }
        }
        fun safeArray(values: Collection<*>): JsonArray {
            val children = ArrayList<JsonElement>(minOf(values.size, 64))
            var visited = 0
            for (child in values) {
                if (visited++ >= 64 || remainingNodes <= 0 || remainingBytes < 128 || allowance.exhausted) {
                    omittedFields += (values.size - visited + 1).coerceAtLeast(0)
                    break
                }
                safeValue(child, depth + 1)?.let(children::add)
            }
            return JsonArray(children)
        }
        return when (value) {
            null, JsonNull -> primitive(JsonNull)
            is JsonObject -> safeObject(value)
            is Map<*, *> -> safeObject(value)
            is JsonArray -> safeArray(value)
            is Collection<*> -> safeArray(value)
            is JsonPrimitive -> if (value.isString) {
                safeValue(value.content, depth + 1)
            } else if (value.content.length <= 128) {
                primitive(diagnosticJsonValue(value) as JsonPrimitive)
            } else {
                null.also { omittedFields++ }
            }
            is Boolean -> primitive(JsonPrimitive(value))
            is Byte, is Short, is Int, is Long -> primitive(JsonPrimitive((value as Number).toLong()))
            is Float -> primitive(value.takeIf(Float::isFinite)?.let(::JsonPrimitive) ?: JsonNull)
            is Double -> primitive(value.takeIf(Double::isFinite)?.let(::JsonPrimitive) ?: JsonNull)
            is Enum<*> -> if (value.name.length <= 128) primitive(JsonPrimitive(value.name)) else null.also { omittedFields++ }
            is String -> {
                if (allowance.constrained || value.length > 512 || diagnosticUtf8Length(value, 1024) < 0) {
                    omittedFields++
                    primitive(JsonPrimitive(DiagnosticProcessingBudget.OMITTED))
                } else {
                    primitive(JsonPrimitive(diagnosticMessageForStorage(value)))
                }
            }
            else -> {
                omittedFields++
                primitive(JsonPrimitive("[unsupported diagnostic type]"))
            }
        }
    }
    val name = if (eventName.length > 128) "UNNAMED_EVENT" else eventName.replace(Regex("[^A-Za-z0-9_.:-]"), "_").let { if (it.firstOrNull()?.isLetter() == true) it else "UNNAMED_EVENT" }
    val safeFields = safeValue(fields, 0) as? JsonObject ?: return@optional DiagnosticProcessingBudget.OMITTED_EVENT
    val encoded = buildJsonObject {
        put("schema", DIAGNOSTIC_EVENT_SCHEMA)
        put("event", name)
        put("fields", JsonObject(safeFields + if (omittedFields > 0) mapOf("_fieldCountOmitted" to JsonPrimitive(omittedFields)) else emptyMap()))
    }.toString()
    if (encoded.length > MAXIMUM_EVENT_CHARACTERS || diagnosticUtf8Length(encoded, MAXIMUM_EVENT_BYTES) < 0) DiagnosticProcessingBudget.OMITTED_EVENT else encoded
} ?: DiagnosticProcessingBudget.OMITTED_EVENT
