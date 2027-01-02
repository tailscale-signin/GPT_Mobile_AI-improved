package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.catalog.McpPresetCatalog
import dev.chungjungsoo.gptmobile.data.model.SearchSafeSearch
import java.time.Clock
import java.time.LocalDate
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Adapts the discovered schema, not the model-facing namespaced tool name. */
internal class WebSearchEngineAdapter private constructor(
    private val name: String,
    private val schema: JsonObject,
    private val properties: JsonObject,
    private val queryKey: String,
    private val querySchema: JsonObject,
    private val configuredSafeSearch: String?,
    private val nativeSafeSearchModes: Set<String>?
) {
    private val searxng = name == "searxng_web_search"
    private val freeSearch = name in setOf("search", "free_search__search") && listOf("engines", "freshness", "use_cache", "max_age_hours").all { it in properties }
    val approximateRecency: Boolean get() = searxng || freeSearch
    private val brave = name in setOf("brave_web_search", "brave_search", "brave_news_search", "news_search")
    private val countKey = COUNT_KEYS.firstOrNull { it in properties }
    val supportsRecency = listOf("recencyDays", "startPublishedDate", "start_date", "tbs").any { it in properties } ||
        (brave && "freshness" in properties) ||
        (searxng && "time_range" in properties) ||
        freeSearch

    fun supportsRecencyFor(days: Int): Boolean = supportsRecency && (!freeSearch || days <= 365)

    /** Only map published provider fields with a compatible discovered type. */
    fun safeSearchParameters(mode: SearchSafeSearch): JsonObject {
        val native = nativeSafeSearchModes
        if (native != null) {
            if (configuredSafeSearch != mode.name) throw SafeSearchPolicyChanged()
            if (mode == SearchSafeSearch.STRICT && mode.name !in native) throw SafeSearchUnsupported()
            return JsonObject(emptyMap()) // Native transport applies the saved policy itself.
        }
        val values = listOf("safesearch", "safe_search", "safeSearch").mapNotNull { key ->
            val field = properties[key] as? JsonObject ?: return@mapNotNull null
            val value = when {
                searxng && field.acceptsType("integer") -> JsonPrimitive(mode.ordinal)
                field.acceptsType("string") -> JsonPrimitive(mode.name.lowercase(java.util.Locale.ROOT))
                else -> return@mapNotNull null
            }
            val allowed = field["enum"] as? JsonArray
            if (allowed != null && value !in allowed) null else key to value
        }.firstOrNull()
        if (values != null) return JsonObject(mapOf(values))
        // Boolean moderation is useful, but has no documented strict level.
        if (mode == SearchSafeSearch.STRICT) throw SafeSearchUnsupported()
        val booleanKey = when {
            name == "firecrawl_search" -> "safe"
            name.contains("exa") -> "moderation"
            name.contains("tavily") -> "safe_search"
            else -> null
        }
        return if (booleanKey != null && (properties[booleanKey] as? JsonObject)?.acceptsType("boolean") == true) {
            JsonObject(mapOf(booleanKey to JsonPrimitive(mode != SearchSafeSearch.OFF)))
        } else {
            JsonObject(emptyMap())
        }
    }

    fun safeSearchStatus(mode: SearchSafeSearch): String {
        val native = nativeSafeSearchModes
        if (native != null) {
            return when {
                configuredSafeSearch != mode.name -> "policy_changed"
                mode.name in native -> "applied_by_native_provider"
                else -> "unsupported_by_provider"
            }
        }
        return try {
            if (safeSearchParameters(mode).isNotEmpty()) "applied_to_provider_request" else "unsupported_by_provider"
        } catch (_: SafeSearchUnsupported) {
            "unsupported_by_provider"
        }
    }

    fun effectiveCount(requested: Int): Int {
        val field = countKey?.let { properties[it] as? JsonObject }
        val minimum = (field?.get("minimum") as? JsonPrimitive)?.intOrNull ?: 1
        val maximum = (field?.get("maximum") as? JsonPrimitive)?.intOrNull ?: requested
        return requested.coerceIn(minimum, maximum).coerceAtMost(100)
    }

    /** One extra page can fill duplicate slots; never invent unsupported pagination fields. */
    fun nextPage(request: JsonObject, clock: Clock, safeSearch: SearchSafeSearch = SearchSafeSearch.MODERATE, effort: IntelligenceEffort? = null): JsonObject? {
        val key = listOf("pageno", "page", "start", "offset").firstOrNull {
            (properties[it] as? JsonObject)?.let { field -> field.acceptsType("integer") || (searxng && it == "pageno" && field.acceptsType("number")) } == true
        } ?: return null
        val count = effectiveCount((request["maxResults"] as? JsonPrimitive)?.intOrNull ?: 10)
        val value = when (key) {
            "page", "pageno" -> 2
            "offset" -> if (brave) 1 else count
            else -> count
        }
        val field = properties[key] as JsonObject
        val maximum = (field["maximum"] as? JsonPrimitive)?.intOrNull ?: Int.MAX_VALUE
        if (value > maximum) return null
        // Re-evaluate mode compatibility with the complete second-page request.
        val mapped = JsonObject(arguments(request, clock, safeSearch) + (key to JsonPrimitive(value)))
        return JsonObject(mapped + WebSearchEffortParameters.resolve(name, properties, request, mapped, effort, safeSearch))
    }

    fun arguments(request: JsonObject, clock: Clock, safeSearch: SearchSafeSearch = SearchSafeSearch.MODERATE, effort: IntelligenceEffort? = null): JsonObject {
        val query = (request.getValue("query") as JsonPrimitive).content.trim()
        val maxLength = (querySchema["maxLength"] as? JsonPrimitive)?.intOrNull
        require(maxLength == null || query.length <= maxLength) { "Search query exceeds this provider's $maxLength character limit." }
        fun domains(key: String) = (request[key] as? JsonArray).orEmpty().map { (it as JsonPrimitive).content.trim() }
        val includes = domains("includeDomains")
        val excludes = domains("excludeDomains")
        val searchQuery = if (brave) braveSearchQuery(query, includes, excludes) else query
        val count = (request["maxResults"] as? JsonPrimitive)?.intOrNull ?: 10
        val days = (request["recencyDays"] as? JsonPrimitive)?.intOrNull
        val mapped = buildJsonObject {
            safeSearchParameters(safeSearch).forEach { (key, value) -> put(key, value) }
            put(queryKey, queryValue(searchQuery, querySchema))
            countKey?.let { key ->
                put(key, effectiveCount(count))
            }
            for ((aliases, values) in listOf(INCLUDE_KEYS to includes, EXCLUDE_KEYS to excludes)) {
                aliases.firstOrNull { it in properties }?.let { key ->
                    if (values.isNotEmpty()) put(key, JsonArray(values.map(::JsonPrimitive)))
                }
            }
            if (days != null) {
                val start = LocalDate.now(clock).minusDays(days.toLong())
                when {
                    searxng && "time_range" in properties -> {
                        val range = when {
                            days <= 1 -> "day"
                            days <= 31 -> "month"
                            else -> "year"
                        }
                        val allowed = (properties["time_range"] as? JsonObject)?.get("enum") as? JsonArray
                        if (allowed == null || JsonPrimitive(range) in allowed) put("time_range", range)
                    }
                    freeSearch && days <= 365 -> put(
                        "freshness",
                        when {
                            days <= 1 -> "day"
                            days <= 7 -> "week"
                            days <= 31 -> "month"
                            else -> "year"
                        }
                    )
                    "recencyDays" in properties -> put("recencyDays", days)
                    brave && "freshness" in properties -> put("freshness", braveSearchFreshness(days, clock))
                    "startPublishedDate" in properties -> put("startPublishedDate", "${start}T00:00:00Z")
                    "start_date" in properties -> put("start_date", start.toString())
                    "tbs" in properties -> put("tbs", "qdr:d${days.coerceAtLeast(1)}")
                }
            }
            if (searxng) {
                for ((key, value) in listOf("response_format" to "json", "result_detail" to "full")) {
                    val field = properties[key] as? JsonObject ?: continue
                    val allowed = field["enum"] as? JsonArray
                    if (field.acceptsType("string") && (allowed == null || JsonPrimitive(value) in allowed)) put(key, value)
                }
                if ((properties["pageno"] as? JsonObject)?.let { it.acceptsType("integer") || it.acceptsType("number") } == true) put("pageno", 1)
            }
            if (freeSearch) {
                // Preserve the health-aware keyless pool; do not force browser engines.
                put("format", "json")
                put("use_cache", true)
                put("max_age_hours", 0.25)
            }
            if (brave && name !in setOf("news_search", "brave_news_search") && "result_filter" in properties) {
                val field = properties["result_filter"] as? JsonObject ?: JsonObject(emptyMap())
                put("result_filter", if (field.acceptsType("array")) JsonArray(listOf(JsonPrimitive("web"))) else JsonPrimitive("web"))
            }
            if (name == "firecrawl_search" && "sources" in properties) {
                val items = (properties["sources"] as? JsonObject)?.get("items") as? JsonObject
                val source = if (items?.acceptsType("string") == true) JsonPrimitive("web") else buildJsonObject { put("type", "web") }
                put("sources", JsonArray(listOf(source)))
            }
            // Bright Data's older schemas require engine; newer ones default to Google.
            if (name == "search_engine" && "engine" in properties) put("engine", "google")
        }
        val complete = JsonObject(
            mapped + requiredKeys(schema).filterNot { it in mapped }.associateWith { key ->
                requireNotNull((properties[key] as? JsonObject)?.get("default"))
            }
        )
        return JsonObject(complete + WebSearchEffortParameters.resolve(name, properties, request, complete, effort, safeSearch))
    }

    companion object {
        private val marketplaceNames by lazy { McpPresetCatalog.presets.flatMap { it.webSearchToolNames }.toSet() }
        private val aliases = setOf("brave_search", "brave_news_search", "news_search", "bing_search", "google_search", "tavily-search", "exa_search", "duckduckgo_search", "multi_search", "web_search_multi", "multi_web_search", "search_engine_batch")
        private val COUNT_KEYS = listOf("maxResults", "max_results", "numResults", "num_results", "count", "limit", "num")
        private val INCLUDE_KEYS = listOf("includeDomains", "include_domains")
        private val EXCLUDE_KEYS = listOf("excludeDomains", "exclude_domains")

        fun forFilterPolicy(realToolName: String, definition: AgentToolDefinition): WebSearchEngineAdapter? {
            val name = realToolName.lowercase()
            if (name == "search" &&
                !isNamedWebSearch(name, definition.description) &&
                listOf("engines", "freshness", "use_cache", "max_age_hours").any { it !in (definition.inputSchema["properties"] as? JsonObject).orEmpty() }
            ) {
                return null
            }
            if (name.startsWith("amazon_") || name.startsWith("web_data_amazon_")) return null
            if (isCrawlerTool(name)) return null
            if (name in setOf("multi_search", "search_engine_batch") &&
                !Regex("(?i)web|internet|search engine").containsMatchIn(definition.description)
            ) {
                return null
            }
            if (name !in marketplaceNames && name !in aliases && !isNamedWebSearch(name, definition.description)) return null
            return WebSearchEngineAdapter(name, definition.inputSchema, (definition.inputSchema["properties"] as? JsonObject).orEmpty().let(::JsonObject), "query", JsonObject(emptyMap()), definition.searchSafeSearchPolicy, definition.nativeSearchSafeSearchModes)
        }

        fun forTool(realToolName: String, definition: AgentToolDefinition): WebSearchEngineAdapter? {
            val safety = forFilterPolicy(realToolName, definition) ?: return null
            val name = safety.name
            val schema = definition.inputSchema
            val properties = schema["properties"] as? JsonObject ?: return null
            // The native research job accepts a ranking query alongside URL seeds.
            // Only its own Gateway can authorize a seedless job. Keep that explicit
            // operation out of text-search fan-out, even when its help mentions Web search.
            if (name == "web_research" && "seeds" in properties && "jobId" in properties) return null
            val queryKeys = if (name == "deep_search_exa") listOf("objective") else listOf("query", "q", "search_query", "searchQuery", "queries", "searches", "search_query_batch")
            val queryKey = queryKeys.firstOrNull { it in properties && it in requiredKeys(schema) } ?: queryKeys.firstOrNull { it in properties } ?: return null
            val querySchema = properties[queryKey] as? JsonObject ?: return null
            // Verify query and required parameter shapes before hiding the original tool.
            if (runCatching { queryValue("search", querySchema) }.isFailure) return null
            val countKey = COUNT_KEYS.firstOrNull { it in properties }
            val requiredSupported = requiredKeys(schema).all { key ->
                key == queryKey ||
                    key == countKey ||
                    (key == "engine" && name == "search_engine" && (properties[key] as? JsonObject)?.allowsGoogle() == true) ||
                    (properties[key] as? JsonObject)?.containsKey("default") == true
            }
            return if (requiredSupported) WebSearchEngineAdapter(name, schema, properties, queryKey, querySchema, definition.searchSafeSearchPolicy, definition.nativeSearchSafeSearchModes) else null
        }

        private fun requiredKeys(schema: JsonObject): List<String> = (schema["required"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

        private fun JsonObject.allowsGoogle(): Boolean = (this["enum"] as? JsonArray)?.contains(JsonPrimitive("google")) != false

        private fun JsonObject.acceptsType(type: String): Boolean {
            val declared = this["type"]
            if (declared == JsonPrimitive(type) || (declared is JsonArray && JsonPrimitive(type) in declared)) return true
            return listOf("anyOf", "oneOf").any { key ->
                (this[key] as? JsonArray).orEmpty().any { (it as? JsonObject)?.acceptsType(type) == true }
            }
        }

        private fun queryValue(query: String, field: JsonObject): JsonElement {
            // Prefer a single string for union schemas such as Jina's string | string[].
            if (field.isEmpty() || field.acceptsType("string")) return JsonPrimitive(query)
            val array = if (field["type"] == JsonPrimitive("array")) {
                field
            } else {
                listOf("anyOf", "oneOf").flatMap { (field[it] as? JsonArray).orEmpty() }
                    .filterIsInstance<JsonObject>().firstOrNull { it["type"] == JsonPrimitive("array") }
            }
            val item = array?.get("items") as? JsonObject ?: error("Unsupported search query schema")
            if (item.acceptsType("string")) return JsonArray(listOf(JsonPrimitive(query)))
            val properties = item["properties"] as? JsonObject ?: error("Unsupported batch query schema")
            require((properties["query"] as? JsonObject)?.acceptsType("string") == true)
            val engine = properties["engine"] as? JsonObject
            require(engine == null || engine.allowsGoogle())
            val value = buildJsonObject {
                put("query", query)
                if (engine != null) put("engine", "google")
                requiredKeys(item).filterNot { it == "query" || (it == "engine" && engine != null) }.forEach { key ->
                    put(key, requireNotNull((properties[key] as? JsonObject)?.get("default")))
                }
            }
            return JsonArray(listOf(value))
        }
    }
}

internal class SafeSearchUnsupported : IllegalArgumentException("Strict SafeSearch is unavailable for this provider. Select a compatible search engine or explicitly change the saved SafeSearch setting.")

internal class SafeSearchPolicyChanged : IllegalArgumentException("The search filter policy changed. Resolve the authorized search tools again before retrying.")

/** Remote schemas cannot claim that app-owned native transport enforces their filters. */
internal fun remoteSearchSchema(schema: JsonObject): JsonObject = JsonObject(schema.filterKeys { !it.startsWith("x-gptmobile-safe-search-") })

internal fun ResolvedAgentTool.isWebSearchEngine(): Boolean = WebSearchEngineAdapter.forTool(realToolName, tool.definition) != null
