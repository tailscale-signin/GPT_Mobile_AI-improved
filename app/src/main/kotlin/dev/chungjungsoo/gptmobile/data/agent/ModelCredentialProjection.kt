package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Final result boundary for cloud, local and recovered tool responses. Never mutate dispatch arguments. */
internal object ModelCredentialProjection {
    private const val MASK = "[REDACTED_CREDENTIAL]"
    private const val MAX_DEPTH = 48
    private const val FIELD = """(?:cookie|set[-_]?cookie|x[-_]?auth[-_]?token|x[-_]?gateway[-_]?management|(?:proxy[-_]?)?authorization|(?:x[-_]?)?api[-_]?key|password|passwd|(?:client[-_]?)?secret|private[-_]?key|(?:aws[-_]?)?secret[-_]?access[-_]?key|(?:aws[-_]?)?session[-_]?token|(?:oauth|installation|app|user|bearer)[-_]?token|(?:openai|anthropic|google|gemini|groq|openrouter|azure[-_]?openai)[-_]?api[-_]?key|github[-_]?app[-_]?private[-_]?key|(?:github[-_]?personal[-_]?access|github|gh|access|refresh|id|auth|personal[-_]?access)[-_]?token|token|x-amz-(?:credential|signature|security-token)|x-goog-(?:credential|signature)|sig)"""
    private val field = Regex(FIELD, RegexOption.IGNORE_CASE)
    private val assignment = Regex("""(?:^|[^\w-]|(?<![\w-])--?)$FIELD["']?\s*[:=]\s*(?=\S)""", RegexOption.IGNORE_CASE)

    // GitHub Actions and GitHubCiLogSanitizer replace a credential before this boundary sees it.
    // Accept only a complete line whose entire value is the mask. A partial mask, a value on
    // the next line, or any other text on that line must still be inspected and withheld.
    private const val LOG_TIME = """(?:\uFEFF?[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\.[0-9]{1,9})?Z[ \t]+)?"""
    private val maskedAssignmentLine = Regex("""$LOG_TIME[ \t]*["']?$FIELD["']?[ \t]*[:=][ \t]*(["']?)\*{3,}\1[ \t]*,?[ \t]*\r?""", RegexOption.IGNORE_CASE)

    // Every actions/checkout job prints this exact command with its header already masked.
    private val maskedCheckoutHeader = Regex("""$LOG_TIME\[command]\S*git(?:\.exe)?"? config --(?:local|global) http\.https://[A-Za-z0-9.-]+/\.extraheader AUTHORIZATION: (?:basic )?\*{3,}[ \t]*\r?""")
    private val credential = Regex(
        """gh[pousr]_[\w.-]+|github_pat_[\w]+|\bbearer[ \t]+[a-z0-9._~+/=-]+|\bbasic[ \t]+[a-z0-9+/]{12,}={0,2}|https?://[^\s/@]+@|\b(?:sk-|gsk_|nvapi-)[a-z0-9_-]{32,}|AIza[0-9A-Za-z_-]{35}|AKIA[0-9A-Z]{16}|GOCSPX-[A-Za-z0-9_-]{20,}""",
        RegexOption.IGNORE_CASE
    )

    fun document(value: JsonObject): JsonObject = project(value) as? JsonObject ?: JsonObject(mapOf("withheld" to JsonPrimitive(MASK)))

    fun project(value: JsonElement): JsonElement = visit(value, 0)

    fun text(value: String): String = inspect(value, 0)

    private fun visit(value: JsonElement, depth: Int): JsonElement {
        if (depth > MAX_DEPTH) return JsonPrimitive(MASK)
        return when (value) {
            is JsonObject -> {
                val header = value.any { (key, item) ->
                    (key.equals("name", true) || key.equals("key", true) || key.equals("header", true)) &&
                        item is JsonPrimitive &&
                        field.matches(item.content.trim())
                }
                var changed: MutableMap<String, JsonElement>? = null
                for ((key, child) in value) {
                    // Never merge distinct keys by replacing them with a common placeholder.
                    if (inspect(key, depth + 1) != key) return JsonPrimitive(MASK)
                    val privateField = field.matches(key.trim()) || (header && (key.equals("value", true) || key.equals("values", true)))
                    val next = if (privateField && child != JsonNull && child != JsonPrimitive("") && !maskOnly(child)) JsonPrimitive(MASK) else visit(child, depth + 1)
                    if (next !== child) {
                        if (changed == null) changed = value.toMutableMap()
                        changed[key] = next
                    }
                }
                changed?.let { JsonObject(it) } ?: value
            }
            is JsonArray -> {
                val pairName = value.firstOrNull() as? JsonPrimitive
                if (value.size == 2 && pairName != null && field.matches(pairName.content.trim())) {
                    return JsonArray(listOf(pairName, JsonPrimitive(MASK)))
                }
                var changed: MutableList<JsonElement>? = null
                for ((index, child) in value.withIndex()) {
                    val next = visit(child, depth + 1)
                    if (next !== child) {
                        if (changed == null) changed = value.toMutableList()
                        changed[index] = next
                    }
                }
                changed?.let { JsonArray(it) } ?: value
            }
            is JsonPrimitive -> {
                if (!value.isString) return value
                val next = inspect(value.content, depth)
                if (next == value.content) value else JsonPrimitive(next)
            }
        }
    }

    private fun maskOnly(value: JsonElement): Boolean = value is JsonPrimitive && value.isString && value.content.length >= 3 && value.content.all { it == '*' }

    private fun inspect(value: String, depth: Int): String {
        if (depth > MAX_DEPTH) return MASK
        val trimmed = value.trim()
        if ((trimmed.startsWith('{') && trimmed.endsWith('}')) || (trimmed.startsWith('[') && trimmed.endsWith(']'))) {
            // Inspect JSON-in-text before serialization. A duplicate key discarded
            // by the parser must never leave the original secret in the wire string.
            val parsed = try {
                Json.parseToJsonElement(trimmed)
            } catch (_: IllegalArgumentException) {
                null
            }
            if (parsed != null) {
                val projected = visit(parsed, depth + 1)
                if (projected !== parsed || sensitive(value) || value.contains("\\u")) return projected.toString()
                return value
            }
        }
        return if (sensitive(value)) MASK else value
    }

    private fun sensitive(value: String): Boolean =
        value.contains("PRIVATE KEY-----") ||
            credential.containsMatchIn(value) ||
            assignment.findAll(value).any { !alreadyMasked(value, it.range) }

    /** The match covers the key, separator and leading space of the value, so a value on a later line cannot qualify. */
    private fun alreadyMasked(value: String, match: IntRange): Boolean {
        // The pattern can consume the preceding newline as its boundary character.
        val key = if (value[match.first] == '\n') match.first + 1 else match.first
        val start = value.lastIndexOf('\n', key - 1) + 1
        val end = value.indexOf('\n', key).let { if (it < 0) value.length else it }
        if (match.last >= end) return false
        val line = value.substring(start, end)
        return maskedAssignmentLine.matches(line) || maskedCheckoutHeader.matches(line)
    }
}
