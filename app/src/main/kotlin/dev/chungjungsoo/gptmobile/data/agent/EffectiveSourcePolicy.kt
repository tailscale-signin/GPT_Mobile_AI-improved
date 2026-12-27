package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** A redacted effective-policy projection. It cannot authorize acquisition or expose connection secrets. */
internal object EffectiveSourcePolicy {
    private val acquisitionFields = setOf("enabled", "strategy", "acquisitionWorkers", "inferenceSlots", "maxPages", "cloudBudgetMicros", "caching", "verification", "deterministicOnly", "allowCloudProcessing", "persistentJobs", "sharedBudgets", "adaptiveEarlyStopping", "interactivePriority", "gatewayFirst", "schemaVersion")
    private val booleanFields = setOf("enabled", "caching", "verification", "deterministicOnly", "allowCloudProcessing", "persistentJobs", "sharedBudgets", "adaptiveEarlyStopping", "interactivePriority", "gatewayFirst", "crawlerNative", "crawlerJina", "includePageLinks", "crawlersEnabled", "crawlerSelectionInitialized", "allToolsAllowed", "remoteToolsAllowed", "searchServiceEnabled", "searchProfileSelected", "crawlerServiceEnabled", "crawlerProfileSelected", "chatAllowAllByDefault")

    private fun fields(value: JsonObject, allowed: Set<String>): JsonObject = JsonObject(
        value.filter { (key, field) ->
            key in allowed &&
                field is JsonPrimitive &&
                when (key) {
                    in booleanFields -> !field.isString && field.booleanOrNull != null
                    "searchResultOrder" -> field.isString && dev.chungjungsoo.gptmobile.data.model.SearchResultOrder.entries.any { it.name == field.content }
                    "searchSafeSearch" -> field.isString && field.content in setOf("OFF", "MODERATE", "STRICT")
                    "strategy" -> field.isString && field.content in setOf("FAST", "ADAPTIVE", "DEEP")
                    else -> !field.isString && field.longOrNull?.let { it in 0..Int.MAX_VALUE.toLong() } == true
                }
        }
    )

    private fun retrieval(value: JsonObject): JsonObject = buildJsonObject {
        fields(value, acquisitionFields).forEach { (key, field) -> put(key, field) }
        for (key in listOf("defaultProfile", "fallbackProfile")) {
            val selected = value[key] as? JsonObject
            val mode = (selected?.get("mode") as? JsonPrimitive)?.content?.takeIf { it in setOf("GATEWAY", "ACTIVE_CHAT", "DEVICE_LOCAL", "SAVED_PROFILE") }
            put(
                key,
                buildJsonObject {
                    put("configured", selected != null)
                    mode?.let { put("mode", it) }
                    put("savedProfileSelected", selected?.get("profileUid") is JsonPrimitive && selected["profileUid"] != JsonNull)
                }
            )
        }
        put("savedCrawlerProfileSelected", value["defaultProfileUid"] is JsonPrimitive && value["defaultProfileUid"] != JsonNull)
        put("savedCrawlerFallbackSelected", value["fallbackProfileUid"] is JsonPrimitive && value["fallbackProfileUid"] != JsonNull)
    }

    fun transportAuthorization(profileToolsAllowed: Boolean, profileRemoteToolsAllowed: Boolean, chatToolsDisabled: Boolean, translationOnly: Boolean): JsonObject = buildJsonObject {
        val toolsAllowed = profileToolsAllowed && !chatToolsDisabled && !translationOnly
        put("allToolsAllowed", toolsAllowed)
        put("remoteToolsAllowed", toolsAllowed && profileRemoteToolsAllowed)
    }

    fun capture(
        runId: String,
        routeKind: String,
        search: JsonObject,
        crawler: JsonObject,
        crawlerEffective: JsonObject,
        profile: JsonObject?,
        authorization: JsonObject,
        searchConfigured: Boolean,
        crawlerConfigured: Boolean,
        toolNames: Collection<String>,
        effectiveCalls: Int?,
        effectiveResultBytes: Int?
    ): JsonObject = buildJsonObject {
        put("schema", "gptmobile.effective-source-policy.v1")
        put("run_id", runId)
        put("route_kind", routeKind.takeIf { it.matches(Regex("[A-Z_]{1,40}")) } ?: "UNKNOWN")
        put(
            "search",
            buildJsonObject {
                fields(search, setOf("timeoutSeconds", "maxOutputCharacters", "searchResults", "searchTotalResults", "searchResultOrder", "searchSafeSearch", "searchDefaultsVersion")).forEach { (key, value) -> put(key, value) }
                put("settings_origin", if (searchConfigured) "SERVICE_OVERRIDE" else "APPLICATION_DEFAULT")
                (search["retrievalIntelligence"] as? JsonObject)?.let { put("retrieval", retrieval(it)) }
            }
        )
        put(
            "crawler",
            buildJsonObject {
                fields(crawler, setOf("timeoutSeconds", "maxOutputCharacters", "crawlerNative", "crawlerJina", "crawlerMaxPages", "crawlerMaxDepth", "includePageLinks")).forEach { (key, value) -> put(key, value) }
                put("settings_origin", if (crawlerConfigured) "SERVICE_OVERRIDE" else "APPLICATION_DEFAULT")
                put("profile_origin", if (profile == null) "APPLICATION_DEFAULT" else "PROFILE_OVERRIDE")
                profile?.let { put("profile", fields(it, setOf("crawlersEnabled", "maxCrawlPages", "crawlerSettingsVersion", "crawlerSelectionInitialized"))) }
                put("effective_intelligence", retrieval(crawlerEffective))
            }
        )
        put("authorization", fields(authorization, setOf("allToolsAllowed", "remoteToolsAllowed", "searchServiceEnabled", "searchProfileSelected", "crawlerServiceEnabled", "crawlerProfileSelected", "chatAllowAllByDefault")))
        put("fallback_authorization", "CURRENT_SELECTED_AUTHORIZED_SOURCE_SET")
        put("discovery_grants_permission", false)
        put("source_tool_names", JsonArray(toolNames.filter { it.matches(Regex("[A-Za-z0-9_.:-]{1,128}")) }.distinct().sorted().take(64).map(::JsonPrimitive)))
        put("source_tool_names_truncated", toolNames.size > 64)
        put(
            "execution",
            buildJsonObject {
                put("effective_tool_calls", effectiveCalls?.takeIf { it in 0 until Int.MAX_VALUE }?.let(::JsonPrimitive) ?: JsonNull)
                put("tool_call_limit_kind", if (effectiveCalls == null || effectiveCalls == Int.MAX_VALUE) "UNLIMITED" else "FINITE")
                put("effective_result_bytes", effectiveResultBytes?.takeIf { it in 0 until Int.MAX_VALUE }?.let(::JsonPrimitive) ?: JsonNull)
                put(
                    "byte_limit_kind",
                    if (effectiveResultBytes == null) {
                        "NOT_MEASURED"
                    } else if (effectiveResultBytes == Int.MAX_VALUE) {
                        "UNLIMITED"
                    } else {
                        "FINITE"
                    }
                )
            }
        )
    }
}
