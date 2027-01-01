package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.model.SearchSafeSearch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** App-owned effort hints. An advertised schema, not an engine brand, admits every field. */
internal object WebSearchEffortParameters {
    fun resolve(
        name: String,
        properties: JsonObject,
        request: JsonObject,
        mapped: JsonObject,
        effort: IntelligenceEffort?,
        safeSearch: SearchSafeSearch
    ): JsonObject {
        if (effort == null) return JsonObject(emptyMap())
        val instant = effort == IntelligenceEffort.INSTANT
        val fast = instant || effort == IntelligenceEffort.FAST
        val query = (request["query"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val fresh = request["recencyDays"] != null || SearchRoutingPolicy.timeSensitive(query)
        return buildJsonObject {
            fun choice(field: String, preferred: List<String>) {
                val schema = properties[field] as? JsonObject ?: return
                if (!schema.accepts("string")) return
                // An enum is the endpoint's supported mode inventory. Do not infer API versions.
                val allowed = (schema["enum"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: return
                preferred.firstOrNull { it in allowed && schema.permitsHint(JsonPrimitive(it)) }?.let { put(field, it) }
            }
            fun bounded(field: String, wanted: Int) {
                val schema = properties[field] as? JsonObject ?: return
                if (!schema.accepts("integer") && !schema.accepts("number")) return
                val minimum = (schema["minimum"] as? JsonPrimitive)?.intOrNull ?: 1
                val maximum = (schema["maximum"] as? JsonPrimitive)?.intOrNull ?: wanted
                if (minimum < 0 || maximum < minimum || minimum > wanted) return
                val value = wanted.coerceIn(minimum, maximum)
                val allowed = schema["enum"] as? JsonArray
                if ((allowed == null || JsonPrimitive(value) in allowed) && schema.permitsHint(JsonPrimitive(value))) put(field, value)
            }
            if (name.contains("tavily")) {
                // Fast Tavily modes do not support its boolean safe-search filter.
                val requiresFilter = safeSearch != SearchSafeSearch.OFF &&
                    (properties["safe_search"] as? JsonObject)?.accepts("boolean") == true
                choice("search_depth", if (fast && !requiresFilter) listOf("fast", "basic") else listOf("basic"))
                bounded(
                    "chunks_per_source",
                    if (instant) {
                        1
                    } else if (fast) {
                        2
                    } else {
                        3
                    }
                )
                val answer = properties["include_answer"] as? JsonObject
                if (answer?.accepts("boolean") == true && answer.permitsHint(JsonPrimitive(false))) put("include_answer", false)
            }
            val routed = name.contains("openrouter")
            if (name.contains("exa") && !routed) {
                // Lite cannot live-fetch or accept the full Exa search parameter surface.
                val contents = mapped["contents"]
                val liteContents = contents == null ||
                    contents is JsonObject &&
                    contents.keys.all { it in setOf("highlights", "text", "snapshotAsOf") }
                val liteCompatible = !fresh && liteContents && mapped.keys.all { it in EXA_LITE_FIELDS }
                choice("type", if (fast && liteCompatible) listOf("lite", "fast", "instant", "auto") else listOf("auto"))
            }
            if (routed) {
                // Never forward direct Exa's `lite` into an older routed adapter.
                choice("mode", if (fast) listOf("fast", "instant", "auto", "basic") else listOf("auto", "basic"))
            }
            if (name.contains("parallel") && !routed) {
                // Turbo has narrower language support; deep modes can hide extra billable work.
                choice("mode", if (fast) listOf("fast", "basic") else listOf("basic"))
            }
            val context = when (effort) {
                IntelligenceEffort.INSTANT -> 2_048
                IntelligenceEffort.FAST -> 4_096
                IntelligenceEffort.MEDIUM -> 8_192
                IntelligenceEffort.BALANCED -> 12_288
                IntelligenceEffort.DEEP -> 16_384
                IntelligenceEffort.PRO -> 24_576
                IntelligenceEffort.ULTRA -> 32_768
            }
            if (name.contains("brave")) {
                bounded("maximum_number_of_tokens", context)
                bounded("maximum_number_of_tokens_per_url", if (fast) 1_024 else 4_096)
            }
        }
    }

    private fun JsonObject.accepts(type: String): Boolean {
        val value = this["type"]
        return value == JsonPrimitive(type) ||
            value is JsonArray &&
            JsonPrimitive(type) in value ||
            listOf("anyOf", "oneOf").any { key ->
                (this[key] as? JsonArray).orEmpty().any { (it as? JsonObject)?.accepts(type) == true }
            }
    }

    /** Optional hints never override a constant or guess how a composed field is constrained. */
    private fun JsonObject.permitsHint(value: JsonPrimitive): Boolean {
        if (keys.any { it !in HINT_FIELDS && !it.startsWith("x-") }) return false
        this["enum"]?.let { if (it !is JsonArray || value !in it) return false }
        this["const"]?.let { if (value != it) return false }
        if (value.isString) {
            val length = value.content.codePointCount(0, value.content.length)
            for (key in listOf("minLength", "maxLength")) {
                val raw = this[key] ?: continue
                val bound = (raw as? JsonPrimitive)?.intOrNull ?: return false
                if (bound < 0 || key == "minLength" && length < bound || key == "maxLength" && length > bound) return false
            }
        } else {
            val number = value.content.toBigDecimalOrNull()
            for (key in listOf("minimum", "maximum")) {
                val raw = this[key] ?: continue
                val bound = (raw as? JsonPrimitive)?.content?.toBigDecimalOrNull() ?: return false
                if (number == null || key == "minimum" && number < bound || key == "maximum" && number > bound) return false
            }
        }
        return true
    }

    private val HINT_FIELDS = setOf(
        "type", "enum", "const", "minimum", "maximum", "minLength", "maxLength",
        "title", "description", "default", "examples", "deprecated", "\$comment"
    )

    private val EXA_LITE_FIELDS = setOf(
        "query", "objective", "userIdentifier", "metadata", "category", "numResults", "contents", "userLocation",
        "includeDomains", "excludeDomains", "startPublishedDate", "endPublishedDate", "moderation", "compliance", "decisions", "type"
    )
}
