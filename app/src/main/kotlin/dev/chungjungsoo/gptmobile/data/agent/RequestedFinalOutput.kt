package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Accepted user format, independent of any model answer or evaluation key. */
internal data class RequestedFinalOutput(
    val kind: String,
    val field: String? = null,
    val minimumWords: Int? = null,
    val maximumWords: Int? = null,
    val schema: JsonObject? = null
) {
    fun json() = buildJsonObject {
        put("schema", "requested-final-output-v1")
        put("kind", kind)
        field?.let { put("field", it) }
        minimumWords?.let { put("minimum_words", it) }
        maximumWords?.let { put("maximum_words", it) }
        schema?.let { put("json_schema", it) }
    }

    fun failure(answer: String): String? {
        val trimmed = answer.trim()
        if (kind == "FREE_FORM") return null
        if (trimmed.isEmpty()) return "FINAL_OUTPUT_EMPTY"
        return when (kind) {
            "EXACT_FIELD" -> "FINAL_OUTPUT_SCALAR_FORMAT".takeUnless { publicScalar(trimmed) != null }
            "JSON_OBJECT" -> {
                val value = runCatching { Json.parseToJsonElement(trimmed) as? JsonObject }.getOrNull()
                when {
                    value == null -> "FINAL_OUTPUT_JSON_FORMAT"
                    schema != null && ToolArgumentValidator.errors(value, schema).isNotEmpty() -> "FINAL_OUTPUT_JSON_SCHEMA"
                    else -> null
                }
            }
            "MARKDOWN_TABLE" -> {
                val rows = trimmed.lines()
                val width = rows.firstOrNull()?.split('|')?.size
                val separator = rows.getOrNull(1)?.trim()?.trim('|')?.split('|')
                "FINAL_OUTPUT_TABLE_FORMAT".takeUnless {
                    rows.size >= 3 &&
                        width != null &&
                        width >= 3 &&
                        rows.all { it.startsWith('|') && it.endsWith('|') && it.split('|').size == width } &&
                        separator?.all { it.trim().matches(Regex(":?-{3,}:?")) } == true
                }
            }
            "CONSTRAINED_PROSE" -> {
                val words = Regex("[\\p{L}\\p{N}]+(?:['’-][\\p{L}\\p{N}]+)*").findAll(trimmed).count()
                "FINAL_OUTPUT_WORD_RANGE".takeUnless { words >= (minimumWords ?: 0) && words <= (maximumWords ?: Int.MAX_VALUE) }
            }
            else -> "FINAL_OUTPUT_CONTRACT_UNRESOLVED"
        }
    }

    companion object {
        private val fieldInstruction = Regex(
            """(?i)(?:(?:return|output|reply with|finish by returning)\s+only|reply\s+only\s+with)\s+(?:the\s+)?(?:value\s+of\s+(?:field\s+)?)?`?([A-Z_][A-Z0-9_]{0,63})`?(?:\s+from\s+(?:the\s+)?(?:final\s+)?(?:verified\s+)?(?:receipt|evidence|tool result))?(?=[,.!;\n]|\s+no other|$)"""
        )
        private val jsonInstruction = Regex("(?i)\\b(?:return|output|reply with)\\s+(?:only\\s+)?(?:(?:a|one)\\s+)?(?:(?:valid|raw)\\s+)?JSON(?:\\s+object)?\\s*(?:only\\b|[,.!]|matching this schema:|$)")
        private val scalarInstruction = Regex("""(?i)(?:^|[.!?\n]\s*)(?:return|output|reply with)\s+only\s+(?:the\s+)?(?:confirmation|verification)\s+code\s+from\s+(?:the\s+)?(?:final\s+)?(?:verified\s+)?(?:receipt|evidence|tool result)[.!]?\s*$""")
        private val conditionalReceiptCode = Regex(
            """(?i)\b(?:return|output|reply with)\s+only\s+(?:the\s+)?(?:confirmation|verification)\s+code\s+from\s+(?:the\s+)?(?:final\s+)?(?:verified\s+)?(?:receipt|evidence|tool result)\b"""
        )
        private val tableInstruction = Regex("(?i)\\b(?:return|output|reply with)\\s+only\\s+(?:a\\s+)?(?:Markdown\\s+)?table\\b")
        private val wordRange = Regex("(?i)\\b(?:write|return|output|answer in|in)\\s+(?:a\\s+)?(?:prose\\s+(?:answer\\s+)?)?([0-9]{1,4})\\s*(?:[-–]|to)\\s*([0-9]{1,4})\\s*words\\b")
        private val scalar = Regex("[A-Za-z0-9][A-Za-z0-9._:/+@-]{0,255}")

        fun fromRequest(request: String): RequestedFinalOutput {
            if (request.length > 65_536) return RequestedFinalOutput("UNRESOLVED")
            val (acceptedText, instructions) = acceptedInstructions(request)
            fun affirmative(match: MatchResult): Boolean = affirmative(instructions, match)
            val fields = fieldInstruction.findAll(instructions).filter(::affirmative).filter {
                Regex("(?i)value\\s+of|from\\s+(?:the\\s+)?(?:final\\s+)?(?:verified\\s+)?(?:receipt|evidence|tool result)").containsMatchIn(it.value)
            }.map { it.groupValues[1] }.distinct().toList()
            val json = jsonInstruction.findAll(instructions).any(::affirmative)
            val table = tableInstruction.findAll(instructions).any(::affirmative)
            val range = wordRange.findAll(instructions).firstOrNull(::affirmative)?.groupValues?.drop(1)?.map { it.toInt() }
            if (fields.size > 1 || listOf(fields.isNotEmpty(), json, table, range != null).count { it } > 1) return RequestedFinalOutput("UNRESOLVED")
            if (fields.size == 1) return RequestedFinalOutput("EXACT_FIELD", field = fields.single())
            if (json) {
                val schemaMarker = Regex("(?i)matching this schema:").find(instructions)
                val schemaText = schemaMarker?.let { acceptedText.substring(it.range.last + 1).trim() }.orEmpty()
                val schema = schemaText.takeIf { it.isNotEmpty() }?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
                if (schemaText.isNotEmpty() && schema == null) return RequestedFinalOutput("UNRESOLVED")
                return RequestedFinalOutput("JSON_OBJECT", schema = schema)
            }
            if (table) return RequestedFinalOutput("MARKDOWN_TABLE")
            if (range != null) return if (range[0] in 1..range[1] && range[1] <= 10_000) RequestedFinalOutput("CONSTRAINED_PROSE", minimumWords = range[0], maximumWords = range[1]) else RequestedFinalOutput("UNRESOLVED")
            return RequestedFinalOutput("FREE_FORM")
        }

        /** Advisory format protection only; it names no receipt field and cannot establish factual support. */
        fun scalarCodeRequested(request: String): Boolean {
            if (request.length > 65_536) return false
            val instructions = acceptedInstructions(request).second
            return scalarInstruction.findAll(instructions).any { affirmative(instructions, it) }
        }

        /** A conditional request can allow a prose limitation even when a verified code must stand alone. */
        fun asksForReceiptCode(request: String): Boolean {
            if (request.length > 65_536) return false
            val instructions = acceptedInstructions(request).second
            return conditionalReceiptCode.findAll(instructions).any { affirmative(instructions, it) }
        }

        private fun affirmative(instructions: String, match: MatchResult): Boolean =
            !Regex("(?i)(?:do not|don't|don’t|never|must not|should not|avoid|not)\\s+$").containsMatchIn(instructions.take(match.range.first))

        private fun acceptedInstructions(request: String): Pair<String, String> {
            val material = dev.chungjungsoo.gptmobile.data.github.GitHubRequestMaterial.project(request)
            var acceptedText = material.lines.joinToString("\n")
            val materialHeader = Regex("(?im)^\\s*(?:analy[sz]e|review|explain|summari[sz]e|inspect|evaluate)\\b[^\\n]{0,256}\\b(?:prompt|example|repository text|tool output|source text)\\b[^\\n]*:").find(acceptedText)
            if (materialHeader != null) {
                // Unformatted supplied text has no reliable closing boundary. Decline its
                // possible directives; an explicit format before the source header survives.
                acceptedText = acceptedText.take(materialHeader.range.first)
            }
            acceptedText = acceptedText.replace(Regex("(?i)((?:value\\s+of(?:\\s+field)?|field)\\s+)`([A-Za-z_][A-Za-z0-9_]{0,63})`")) { it.groupValues[1] + it.groupValues[2] }
            return acceptedText to dev.chungjungsoo.gptmobile.data.github.GitHubRequestMaterial.prose(acceptedText)
        }

        fun fromJson(value: JsonObject?): RequestedFinalOutput? {
            if (value?.get("schema") != JsonPrimitive("requested-final-output-v1")) return null
            val kind = (value["kind"] as? JsonPrimitive)?.contentOrNull ?: return null
            if (kind !in setOf("FREE_FORM", "EXACT_FIELD", "JSON_OBJECT", "MARKDOWN_TABLE", "CONSTRAINED_PROSE")) return RequestedFinalOutput("UNRESOLVED")
            val field = (value["field"] as? JsonPrimitive)?.contentOrNull
            if (kind == "EXACT_FIELD" && field?.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,63}")) != true) return RequestedFinalOutput("UNRESOLVED")
            val minimum = (value["minimum_words"] as? JsonPrimitive)?.intOrNull
            val maximum = (value["maximum_words"] as? JsonPrimitive)?.intOrNull
            if (kind == "CONSTRAINED_PROSE" && (minimum == null || maximum == null || minimum !in 1..maximum || maximum > 10_000)) return RequestedFinalOutput("UNRESOLVED")
            if ("json_schema" in value && value["json_schema"] !is JsonObject) return RequestedFinalOutput("UNRESOLVED")
            return RequestedFinalOutput(kind, field, minimum, maximum, value["json_schema"] as? JsonObject)
        }

        fun publicScalar(value: String): String? = value.takeIf { scalar.matches(it) }

        /** Only an explicitly named top-level field; repository prose is never an instruction. */
        fun publicValues(field: String, value: kotlinx.serialization.json.JsonElement): List<String> {
            if (!field.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,63}"))) return emptyList()
            if (value is JsonObject) return listOfNotNull((value[field] as? JsonPrimitive)?.contentOrNull?.let(::publicScalar))
            val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return emptyList()
            if (text.length > 65_536) return emptyList()
            val parsed = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            if (parsed != null) return publicValues(field, parsed)
            return Regex("(?:^|[;:\\n]\\s*)" + Regex.escape(field) + "=([^;\\s]+)(?=[;\\s]|$)").findAll(text).mapNotNull { publicScalar(it.groupValues[1]) }.toList()
        }
    }
}
