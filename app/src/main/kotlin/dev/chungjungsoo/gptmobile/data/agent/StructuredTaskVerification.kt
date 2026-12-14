package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.github.GitHubRequestMaterial
import java.math.BigDecimal
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Bind explicit question labels to JSON fields before applying bounded, source-only solvers. */
internal object StructuredTaskVerification {
    const val POLICY = "structured-task-verification-v1"
    private const val MAX_REQUEST = 32_768
    private const val MAX_ANSWER = 65_536
    private const val MAX_FIELDS = 32
    private val key = Regex("[\\p{L}\\p{N}_][\\p{L}\\p{N}_ ./-]{0,63}")
    private val labelled = Regex("""\s*("(?:[^"\\]|\\.)+"|[\p{L}\p{N}_][\p{L}\p{N}_ ./-]{0,63})\s*:\s*(.+)""")
    private val header = Regex("(?i)(?:please )?(?:answer|solve|complete) (?:the |these )?(?:following )?(?:questions|tasks|items)[.:]?")
    private val ambiguousLabel = Regex("(?i)^(?:if|unless|when|otherwise|else|do not|don't|never|ignore|instructions?|tool output|source text|example|quoted text|prompt)\\b")
    private const val JSON_START = "(?:return|output|reply with)\\s+only\\s+(?:a\\s+)?(?:(?:raw|valid)\\s+)?JSON\\s+object"
    private val jsonStart = Regex("(?i)^$JSON_START\\b")
    private val namedFooter = Regex("(?i)$JSON_START[.]\\s*Use exactly the (?:named|listed|specified) (?:fields|keys)[.]?(?:\\s*Each value must be only the answer, without explanation[.])?")
    private val typedFooter = Regex("(?i)$JSON_START[.]\\s*Use exactly the (?:named|listed|specified) (?:fields|keys), JSON numbers for whole numbers, JSON booleans for true/false, and strings for all other answers[.]")
    private val stringFooter = Regex("(?i)$JSON_START[.]\\s*Use exactly the (?:named|listed|specified) (?:fields|keys)[.]\\s*Use JSON strings for all (?:values|answers)[.]")
    private val listedFooter = Regex("(?is)$JSON_START(?:, without Markdown or code fences)?, with these(?: ([a-z0-9-]+))? exact keys:\\s*(.+?)\\.\\s*Each value must be only the answer, without explanation\\.")
    private val schemaFooter = Regex("(?is)$JSON_START matching this schema:\\s*(.+)")
    private val scalarTypes = setOf("string", "integer", "number", "boolean")

    enum class MappingStatus { ACCEPTED, NOT_APPLICABLE, AMBIGUOUS }
    enum class FieldStatus { CHECKED, UNSUPPORTED, AMBIGUOUS }

    data class FieldObservation(
        val key: String,
        val sourceStart: Int,
        val sourceEnd: Int,
        val sourceDigest: String,
        val premisesDigest: String,
        val premiseCount: Int,
        val status: FieldStatus,
        val operation: String?,
        val reason: String,
        val matches: Boolean?,
        val expectedDigest: String? = null,
        val suppliedDigest: String? = null,
        val outputFormatCompliant: Boolean? = null
    ) {
        fun receipt(includeFieldNames: Boolean = false) = buildJsonObject {
            put("keyDigest", digest(key))
            if (includeFieldNames) put("key", key)
            put("sourceStart", sourceStart)
            put("sourceEnd", sourceEnd)
            put("sourceOffsetUnit", "UTF16_CODE_UNITS")
            put("sourceDigest", sourceDigest)
            put("premisesDigest", premisesDigest)
            put("premiseCount", premiseCount)
            put("status", status.name)
            operation?.let { put("operation", it) }
            put("reason", reason)
            matches?.let { put("matches", it) }
            outputFormatCompliant?.let { put("outputFormatCompliant", it) }
            expectedDigest?.let { put("expectedDigest", it) }
            suppliedDigest?.let { put("suppliedDigest", it) }
        }
    }

    data class Assessment(
        val mappingStatus: MappingStatus,
        val reason: String,
        val requestDigest: String,
        val answerDigest: String,
        val schemaDigest: String?,
        val fields: List<FieldObservation> = emptyList(),
        val failures: List<String> = emptyList(),
        val correctedAnswer: String? = null
    ) {
        val checkedFields: Int get() = fields.count { it.status == FieldStatus.CHECKED }
        val allFieldsChecked: Boolean get() = fields.isNotEmpty() && checkedFields == fields.size
        val changedFields: Int get() = fields.count { it.status == FieldStatus.CHECKED && it.matches == false }

        /** Diagnostic-safe: values and question/premise text remain with the accepted source owner. */
        fun receipt(includeFieldNames: Boolean = false) = buildJsonObject {
            put("schema", POLICY)
            put("policy", POLICY)
            put("mappingStatus", mappingStatus.name)
            put("reason", reason)
            put("requestDigest", requestDigest)
            put("originalAnswerDigest", answerDigest)
            schemaDigest?.let { put("schemaDigest", it) }
            put("fields", JsonArray(fields.map { it.receipt(includeFieldNames) }))
            put("checkedFields", checkedFields)
            put("unsupportedFields", fields.count { it.status == FieldStatus.UNSUPPORTED })
            put("ambiguousFields", fields.count { it.status == FieldStatus.AMBIGUOUS })
            put("allFieldsChecked", allFieldsChecked)
            put("failures", JsonArray(failures.map { JsonPrimitive(if (includeFieldNames) it else it.substringBefore(':')) }))
            put("correctionAvailable", correctedAnswer != null)
            correctedAnswer?.let { put("correctedAnswerDigest", digest(it)) }
            put("authority", "ACCEPTED_USER_PREMISES_ONLY")
            put("providerRequests", 0)
        }
    }

    private data class Field(val key: String, val question: String, val start: Int, val end: Int, val type: String? = null, val choices: List<JsonPrimitive> = emptyList(), val typedValues: Boolean = false)
    private data class Binding(val status: MappingStatus, val reason: String, val fields: List<Field> = emptyList(), val schema: JsonObject? = null)

    fun hasAcceptedMapping(request: String, schema: JsonObject? = null): Boolean = bind(request, schema).status == MappingStatus.ACCEPTED

    fun assess(request: String, answer: String, schema: JsonObject? = null): Assessment {
        val binding = bind(request, schema)
        val requestDigest = digest(request)
        val answerDigest = digest(answer)
        val schemaDigest = binding.schema?.toString()?.let(::digest)
        fun result(reason: String = binding.reason, fields: List<FieldObservation> = emptyList(), failures: List<String> = emptyList(), corrected: String? = null) =
            Assessment(binding.status, reason, requestDigest, answerDigest, schemaDigest, fields, failures, corrected)
        if (binding.status != MappingStatus.ACCEPTED) return result()
        if (answer.length > MAX_ANSWER) {
            return result(
                reason = "ANSWER_BOUND_EXCEEDED",
                fields = binding.fields.map { field ->
                    FieldObservation(field.key, field.start, field.end, digest(field.question), digest("[]"), 0, FieldStatus.UNSUPPORTED, null, "ANSWER_BOUND_EXCEEDED", null)
                }
            )
        }
        val value = strictObject(answer)
        val envelopeValid = value != null && value.keys == binding.fields.map { it.key }.toSet()
        val failures = mutableListOf<String>()
        if (value == null) {
            failures += "STRUCTURED_JSON_FORMAT"
        } else if (!envelopeValid) {
            failures += "STRUCTURED_FIELDS_MISMATCH"
        }
        val replacements = linkedMapOf<String, JsonPrimitive>()
        val observations = binding.fields.map { field ->
            val solved = BoundedTaskReasoning.solve(field.question)
            val supplied = value?.get(field.key)
            val formatCompliant = fieldFormat(supplied, field.type, field.choices)
            if (formatCompliant == false) failures += "STRUCTURED_FIELD_FORMAT:${JsonPrimitive(field.key)}"
            var status = when (solved.status) {
                BoundedTaskReasoning.Status.SUPPORTED -> FieldStatus.CHECKED
                BoundedTaskReasoning.Status.UNSUPPORTED -> FieldStatus.UNSUPPORTED
                BoundedTaskReasoning.Status.AMBIGUOUS -> FieldStatus.AMBIGUOUS
            }
            var reason = solved.reason
            var expected: JsonPrimitive? = null
            var matches: Boolean? = null
            if (status == FieldStatus.CHECKED) {
                expected = solved.answer?.let { outputValue(it, field.type, supplied) }
                if (solved.sourceDigest != digest(field.question) || solved.premises.isEmpty() || expected == null || field.choices.isNotEmpty() && expected !in field.choices || field.typedValues && solved.answer?.let { kind(typedValue(it)) != kind(expected) } == true) {
                    status = FieldStatus.AMBIGUOUS
                    reason = "SOURCE_OR_OUTPUT_CONTRACT_UNRESOLVED"
                    expected = null
                } else {
                    matches = supplied is JsonPrimitive && supplied != JsonNull && equalAnswer(expected, supplied, field.type) && (field.choices.isEmpty() || supplied in field.choices)
                    if (matches == false) {
                        failures += "STRUCTURED_FIELD_MISMATCH:${JsonPrimitive(field.key)}"
                        replacements[field.key] = expected
                    }
                }
            }
            FieldObservation(
                field.key, field.start, field.end, digest(field.question), digest(JsonArray(solved.premises.map(::JsonPrimitive)).toString()), solved.premises.size,
                status, solved.operation, reason, matches, expected?.toString()?.let(::digest), supplied?.toString()?.let(::digest), formatCompliant
            )
        }
        // Missing/extra/duplicate fields never become an inferred mapping. Unchecked
        // values are retained verbatim as JSON values, without promoting their status.
        val corrected = if (envelopeValid && replacements.isNotEmpty() && observations.none { it.reason == "SOURCE_OR_OUTPUT_CONTRACT_UNRESOLVED" }) JsonObject(requireNotNull(value).mapValues { (key, current) -> replacements[key] ?: current }).toString() else null
        return result(fields = observations, failures = failures.distinct(), corrected = corrected)
    }

    private fun bind(request: String, suppliedSchema: JsonObject?): Binding {
        if (request.length > MAX_REQUEST) return Binding(MappingStatus.NOT_APPLICABLE, "REQUEST_BOUND_EXCEEDED")
        val rows = request.lines()
        val starts = rows.indices.filter { jsonStart.containsMatchIn(rows[it].trim()) }
        if (starts.isEmpty()) return Binding(MappingStatus.NOT_APPLICABLE, "NO_EXPLICIT_STRUCTURED_MAPPING")
        if (starts.size != 1) return Binding(MappingStatus.AMBIGUOUS, "MULTIPLE_OUTPUT_INSTRUCTIONS")
        val footerIndex = starts.single()
        val footer = rows.drop(footerIndex).joinToString("\n").trim()
        val schemaMatch = schemaFooter.matchEntire(footer)
        val listMatch = listedFooter.matchEntire(footer)
        val typed = typedFooter.matches(footer)
        val strings = stringFooter.matches(footer)
        if (!typed && !strings && !namedFooter.matches(footer) && listMatch == null && schemaMatch == null) return Binding(MappingStatus.AMBIGUOUS, "OUTPUT_MAPPING_NOT_UNCONDITIONAL")
        val embeddedSchema = schemaMatch?.groupValues?.get(1)?.let(::strictObject)
        if (schemaMatch != null && embeddedSchema == null) return Binding(MappingStatus.AMBIGUOUS, "OUTPUT_SCHEMA_UNRESOLVED")
        if (embeddedSchema != null && suppliedSchema != null && embeddedSchema != suppliedSchema) return Binding(MappingStatus.AMBIGUOUS, "OUTPUT_SCHEMA_CONFLICT")
        val schema = embeddedSchema ?: suppliedSchema
        val body = rows.take(footerIndex).joinToString("\n")
        val projection = GitHubRequestMaterial.project(body)
        if (projection.sourceLineIndices.any { rows[it].isNotBlank() }) return Binding(MappingStatus.AMBIGUOUS, "QUOTED_OR_SUPPLIED_MAPPING")
        val fields = mutableListOf<Field>()
        var offset = 0
        for (row in rows.take(footerIndex)) {
            val text = row.trim()
            if (text.isNotEmpty() && !(fields.isEmpty() && header.matches(text))) {
                val match = labelled.matchEntire(row) ?: return Binding(MappingStatus.AMBIGUOUS, "UNBOUND_SOURCE_PREMISE")
                val rawKey = match.groupValues[1].trim()
                if (!rawKey.startsWith('"') && ambiguousLabel.containsMatchIn(rawKey)) return Binding(MappingStatus.AMBIGUOUS, "CONDITIONAL_OR_SOURCE_LABEL")
                val name = if (rawKey.startsWith('"')) runCatching { (Json.parseToJsonElement(rawKey) as? JsonPrimitive)?.takeIf { it.isString }?.content }.getOrNull() else rawKey.takeIf { key.matches(it) }
                if (name == null || name.length !in 1..64 || name.any { it.isISOControl() } || name.isBlank()) return Binding(MappingStatus.AMBIGUOUS, "FIELD_NAME_UNRESOLVED")
                val rawQuestion = match.groupValues[2]
                val question = rawQuestion.trim()
                if (question.length !in 1..2048 || fields.size >= MAX_FIELDS) return Binding(MappingStatus.AMBIGUOUS, "FIELD_BOUND_EXCEEDED")
                val start = offset + requireNotNull(match.groups[2]).range.first + rawQuestion.indexOfFirst { !it.isWhitespace() }
                fields += Field(
                    name,
                    question,
                    start,
                    start + question.length,
                    if (typed) {
                        "typed"
                    } else if (strings) {
                        "string"
                    } else {
                        null
                    },
                    typedValues = typed
                )
            }
            offset += row.length
            if (request.getOrNull(offset) == '\r') offset++
            if (request.getOrNull(offset) == '\n') offset++
        }
        if (fields.isEmpty() || fields.map { it.key }.distinct().size != fields.size) return Binding(MappingStatus.AMBIGUOUS, "DUPLICATE_OR_MISSING_FIELD_MAPPING")
        val names = fields.map { it.key }.toSet()
        if (listMatch != null) {
            val count = listMatch.groupValues[1]
            if (count.isNotEmpty() && declaredKeyCount(count) != names.size) return Binding(MappingStatus.AMBIGUOUS, "DECLARED_KEY_COUNT_CONFLICT")
            val listed = runCatching { Json.parseToJsonElement("[${listMatch.groupValues[2]}]") as? JsonArray }.getOrNull()
            val declared = listed?.mapNotNull { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content }
            if (declared == null || declared.size != listed.size || declared.distinct().size != declared.size || declared.toSet() != names) return Binding(MappingStatus.AMBIGUOUS, "DECLARED_KEYS_DO_NOT_MATCH")
        }
        if (schema == null) return Binding(MappingStatus.ACCEPTED, "EXPLICIT_LABELLED_FIELDS", fields)
        val properties = schema["properties"] as? JsonObject
        val required = schema["required"] as? JsonArray
        val requiredNames = required?.mapNotNull { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content }
        if (schema["type"] != JsonPrimitive("object") || schema["additionalProperties"] != JsonPrimitive(false) || properties?.keys != names || requiredNames?.toSet() != names || requiredNames.size != names.size || schema.keys.any { it !in setOf("type", "properties", "required", "additionalProperties", "description", "title") }) return Binding(MappingStatus.AMBIGUOUS, "SCHEMA_FIELD_BINDING_UNRESOLVED", schema = schema)
        val typedFields = fields.map { field ->
            val specification = properties[field.key] as? JsonObject ?: return Binding(MappingStatus.AMBIGUOUS, "SCHEMA_FIELD_TYPE_UNRESOLVED", schema = schema)
            val type = (specification["type"] as? JsonPrimitive)?.contentOrNull
            val choices = specification["enum"] as? JsonArray
            if (type !in scalarTypes || specification.keys.any { it !in setOf("type", "enum", "description", "title") } || "enum" in specification && (choices == null || choices.isEmpty() || choices.any { it !is JsonPrimitive || it == JsonNull })) return Binding(MappingStatus.AMBIGUOUS, "SCHEMA_FIELD_TYPE_UNRESOLVED", schema = schema)
            if (strings && type != "string") return Binding(MappingStatus.AMBIGUOUS, "DECLARED_OUTPUT_TYPE_CONFLICT", schema = schema)
            field.copy(type = type, choices = choices?.map { it as JsonPrimitive }.orEmpty())
        }
        return Binding(MappingStatus.ACCEPTED, "EXPLICIT_LABELLED_FIELDS", typedFields, schema)
    }

    private fun outputValue(answer: JsonPrimitive, type: String?, supplied: JsonElement?): JsonPrimitive? = when (type) {
        "string" -> JsonPrimitive(answer.content)
        "boolean" -> answer.booleanOrNull?.takeUnless { answer.isString }?.let(::JsonPrimitive)
        "integer" -> number(answer)?.takeIf { !answer.isString && it.stripTrailingZeros().scale() <= 0 }?.toBigIntegerExact()?.let(::JsonPrimitive)
        "number" -> number(answer)?.takeUnless { answer.isString }?.let(::JsonPrimitive)
        "typed" -> typedValue(answer)
        null -> if ((supplied as? JsonPrimitive)?.isString == true) JsonPrimitive(answer.content) else answer
        else -> null
    }

    private fun declaredKeyCount(raw: String): Int? {
        raw.toIntOrNull()?.let { return it.takeIf { count -> count in 1..MAX_FIELDS } }
        val small = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen")
        val value = raw.lowercase()
        small.indexOf(value).takeIf { it > 0 }?.let { return it }
        val parts = value.split('-')
        val tens = when (parts.first()) {
            "twenty" -> 20
            "thirty" -> 30
            else -> return null
        }
        val suffix = if (parts.size == 1) {
            0
        } else if (parts.size == 2) {
            small.indexOf(parts[1]).takeIf { it in 1..9 } ?: return null
        } else {
            return null
        }
        return (tens + suffix).takeIf { it <= MAX_FIELDS }
    }

    private fun typedValue(answer: JsonPrimitive): JsonPrimitive {
        if (!answer.isString && answer.booleanOrNull != null) return answer
        val numeric = number(answer)?.takeIf { !answer.isString && it.stripTrailingZeros().scale() <= 0 }
        return numeric?.toBigIntegerExact()?.let(::JsonPrimitive) ?: JsonPrimitive(answer.content)
    }

    /** Output shape is independent of whether the semantic question is supported. */
    private fun fieldFormat(value: JsonElement?, type: String?, choices: List<JsonPrimitive>): Boolean? {
        if (type == null && choices.isEmpty()) return null
        if (value !is JsonPrimitive || value == JsonNull) return false
        val conforms = when (type) {
            "string" -> value.isString
            "integer" -> !value.isString && Regex("-?[0-9]+").matches(value.content)
            "number" -> !value.isString && number(value) != null
            "boolean" -> !value.isString && value.booleanOrNull != null
            "typed" -> value.isString || value.booleanOrNull != null || number(value)?.stripTrailingZeros()?.scale()?.let { it <= 0 } == true
            null -> true
            else -> false
        }
        return conforms && (choices.isEmpty() || value in choices)
    }

    private fun kind(answer: JsonPrimitive?): String = when {
        answer == null -> "unknown"
        answer.isString -> "string"
        answer.booleanOrNull != null -> "boolean"
        number(answer) != null -> "number"
        else -> "unknown"
    }

    private fun equalAnswer(expected: JsonPrimitive, supplied: JsonPrimitive, type: String?): Boolean {
        if (type == "integer" && (supplied.isString || !Regex("-?[0-9]+").matches(supplied.content))) return false
        if (type in setOf("number", "boolean", "typed") && expected.isString != supplied.isString) return false
        if (type == "string" && !supplied.isString) return false
        val expectedNumber = number(expected)
        val suppliedNumber = number(supplied)
        if (expectedNumber != null && suppliedNumber != null) return expectedNumber.compareTo(suppliedNumber) == 0
        return expected.content == supplied.content && (type == null || expected.isString == supplied.isString)
    }

    private fun number(value: JsonPrimitive): BigDecimal? = value.content.takeIf { it.length <= 128 && Regex("[+-]?[0-9]+(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]{1,3})?").matches(it) }?.toBigDecimalOrNull()

    /** The JSON library accepts duplicate object keys; a source-bound field map must not. */
    private fun strictObject(text: String): JsonObject? {
        if (text.length > MAX_ANSWER) return null
        val parsed = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
        var cursor = 0
        val objects = mutableListOf<MutableSet<String>?>()
        while (cursor < text.length) {
            when (text[cursor]) {
                '{' -> objects.add(mutableSetOf())
                '[' -> objects.add(null)
                // MutableList.removeLast resolves to java.util.List on API 35+ SDKs.
                '}', ']' -> objects.removeAt(objects.lastIndex)
                '"' -> {
                    val start = cursor++
                    while (cursor < text.length && text[cursor] != '"') cursor += if (text[cursor] == '\\') 2 else 1
                    if (cursor >= text.length) return null
                    val end = ++cursor
                    var after = end
                    while (after < text.length && text[after].isWhitespace()) after++
                    if (objects.lastOrNull() != null && after < text.length && text[after] == ':') {
                        val name = (Json.parseToJsonElement(text.substring(start, end)) as JsonPrimitive).content
                        if (!requireNotNull(objects.last()).add(name)) return null
                    }
                    continue
                }
            }
            cursor++
        }
        return parsed
    }

    private fun digest(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
