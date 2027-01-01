package dev.chungjungsoo.gptmobile.data.network.gateway

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Frozen at turn admission. A missing capability never grants a less restrictive search. */
internal data class GatewayWebFilters(
    val safeSearch: String = "MODERATE",
    val includeDomains: List<String> = emptyList(),
    val excludeDomains: List<String> = emptyList(),
    val dateFrom: String? = null,
    val dateTo: String? = null,
    val timeZone: String = "UTC",
    val includeUndated: Boolean = true,
    val language: String? = null,
    val region: String? = null,
    val maxCostMicrousd: Long? = null,
    val allowSearch: Boolean = true,
    val allowRead: Boolean = true,
    val queryOverride: String? = null,
    val maxPages: Int? = null,
    val maxWorkers: Int? = null,
    val allowedLinks: List<String>? = null,
    val forceSearch: Boolean = false,
    val retainPerformance: Boolean = false
) {
    private fun unsupported(detail: String): Nothing = throw GatewayCapabilityDiscoveryException(
        "GATEWAY_WEB_FILTER_UNSUPPORTED: $detail No query was sent."
    )

    private fun compatible(value: JsonElement): Boolean {
        val route = value as? JsonObject ?: return false
        val safe = route["safeSearch"] as? JsonArray ?: return false
        if (safe.any { it !is JsonPrimitive || !it.isString || it.content !in setOf("OFF", "MODERATE", "STRICT") }) return false
        val price = (route["maxCostMicrousd"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
        if ("maxCostMicrousd" in route && (price == null || price < 0)) return false
        fun accepts(key: String, option: String?): Boolean {
            val flag = route[key]
            if (flag != null && flag != JsonPrimitive(true) && flag != JsonPrimitive(false)) return false
            val choices = route[key + "Values"]?.let { it as? JsonArray ?: return false }
            if (choices != null && (flag != JsonPrimitive(true) || choices.any { it !is JsonPrimitive || !it.isString })) return false
            return option == null || flag == JsonPrimitive(true) && (choices == null || JsonPrimitive(option) in choices)
        }
        return JsonPrimitive(safeSearch) in safe &&
            accepts("language", language) &&
            accepts("region", region) &&
            (maxCostMicrousd == null || price != null && price in 0L..maxCostMicrousd)
    }

    fun negotiated(features: Map<String, JsonElement>, seeded: Boolean = false): JsonObject? {
        val hasDates = dateFrom != null || dateTo != null || !includeUndated
        val hasSites = includeDomains.isNotEmpty() || excludeDomains.isNotEmpty()
        val useSearch = allowSearch && !seeded && allowedLinks == null
        val searchChoices = forceSearch || safeSearch != "MODERATE" || language != null || region != null || queryOverride != null || hasDates
        val required = allowedLinks != null ||
            hasSites ||
            maxCostMicrousd != null ||
            !allowRead ||
            !seeded &&
            (!allowSearch || searchChoices || maxPages != null || maxWorkers != null)
        if (maxCostMicrousd != null && maxCostMicrousd < 0) unsupported("Review the spending limit.")
        if (features["web_filters_v1"] != JsonPrimitive(true)) {
            if (required) unsupported("Update the selected Gateway to enforce these web controls.")
            return null
        }
        if (useSearch && (searchChoices || maxCostMicrousd != null || hasSites)) {
            val routes = (features["web_filter_routes_v1"] as? JsonArray).orEmpty()
            if (routes.none(::compatible)) {
                unsupported("No approved Gateway search engine supports the selected filters and spending limit. Check its settings and refresh discovery.")
            }
        }
        if (queryOverride != null && (queryOverride.isBlank() || queryOverride.length > 4000)) unsupported("Review the search terms first.")
        return buildJsonObject {
            put("safeSearch", safeSearch)
            put("allowSearch", useSearch)
            put("allowRead", allowRead)
            if (features["web_performance_v1"] == JsonPrimitive(true)) put("retainPerformance", retainPerformance)
            allowedLinks?.let { put("allowedLinks", JsonArray(it.map(::JsonPrimitive))) }
            if (includeDomains.isNotEmpty()) put("includeDomains", JsonArray(includeDomains.map(::JsonPrimitive)))
            if (excludeDomains.isNotEmpty()) put("excludeDomains", JsonArray(excludeDomains.map(::JsonPrimitive)))
            if (useSearch) {
                if (forceSearch) put("forceSearch", true)
                dateFrom?.let { put("dateFrom", it) }
                dateTo?.let { put("dateTo", it) }
                if (hasDates) {
                    put("timeZone", timeZone)
                    put("includeUndated", includeUndated)
                }
                language?.let { put("language", it) }
                region?.let { put("region", it) }
                queryOverride?.let { put("queryOverride", it.trim()) }
            }
            maxCostMicrousd?.let { put("maxCostMicrousd", it) }
            maxPages?.let { put("maxPages", it) }
            maxWorkers?.let { put("maxWorkers", it.coerceAtMost(8)) }
        }
    }

    override fun toString(): String = "GatewayWebFilters(safeSearch=$safeSearch, allowSearch=$allowSearch, allowRead=$allowRead)"
}
