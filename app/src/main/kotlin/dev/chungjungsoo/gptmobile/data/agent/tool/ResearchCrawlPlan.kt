package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import java.net.URI
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** A small continuation of an admitted crawler, never a second crawler or a new permission. */
internal object ResearchCrawlPlan {
    data class Request(val arguments: JsonObject, val seeds: List<String>, val objective: String, val pages: Int)

    fun create(task: String, sources: List<JsonObject>, contract: SearchEvidenceContract, policy: AdaptiveWebSearch, schema: JsonObject, remainingCalls: Int?): Request? {
        if (policy.effort != IntelligenceEffort.ULTRA ||
            !policy.pagesAllowed ||
            !policy.searchAllowed ||
            policy.rules.conserve ||
            policy.rules.publicQuery != null ||
            contract.narrowLookup ||
            policy.remainingAcquisitionMillis() <= 0
        ) {
            return null
        }
        val pages = sources.filter { it.text("pageText").isNotBlank() }
        val ranking = ResearchAcquisitionPlan(task)
        val gap = ranking.missingObjective(pages) ?: return null
        val properties = schema["properties"] as? JsonObject ?: return null
        fun property(name: String) = properties[name] as? JsonObject
        fun supports(name: String, value: String) = (property(name)?.get("enum") as? JsonArray)?.contains(JsonPrimitive(value)) == true
        if (!supports("action", "start") || !supports("mode", "deep")) return null
        val pageMaximum = (property("maxPages")?.get("maximum") as? JsonPrimitive)?.intOrNull ?: return null
        val depthMaximum = (property("maxDepth")?.get("maximum") as? JsonPrimitive)?.intOrNull ?: return null
        val seedMaximum = (property("seeds")?.get("maxItems") as? JsonPrimitive)?.intOrNull ?: return null
        val queryMaximum = (property("query")?.get("maxLength") as? JsonPrimitive)?.intOrNull ?: return null
        // Leave one general call for policy/robots. Child calls still reserve their actual budgets.
        val limit = minOf(4, pageMaximum, policy.pages - policy.usedPages, (remainingCalls ?: Int.MAX_VALUE) - 1)
        if (limit < 2 || depthMaximum < 1 || seedMaximum < 1 || queryMaximum < 1 || policy.rules.allowedLinks != null) return null
        // A different URL on an already refused or unreachable origin must not
        // turn this optional crawl into a retry through another reader.
        val failedOrigins = sources.asSequence()
            .filter { it.text("pageText").isBlank() && it["acquisitionPageAttempted"] == JsonPrimitive(true) }
            .mapNotNull { runCatching { readUrlCacheOrigin(URI(it.text("url"))) }.getOrNull() }
            .toSet()
        val unopened = sources.filter { it.text("pageText").isBlank() && it["acquisitionPageAttempted"] != JsonPrimitive(true) }
        val origins = hashSetOf<String>()
        val seeds = ranking.order(unopened, emptyMap()).mapNotNull { index ->
            val url = SearchUrlIdentity.parse(unopened[index].text("url"))?.navigationUrl ?: return@mapNotNull null
            if (!policy.rules.acceptsLink(url)) return@mapNotNull null
            val origin = runCatching { readUrlCacheOrigin(URI(url)) }.getOrNull() ?: return@mapNotNull null
            if (origin in failedOrigins) return@mapNotNull null
            url.takeIf { origins.add(origin) }
        }.take(minOf(2, seedMaximum, limit - 1))
        if (seeds.isEmpty()) return null
        val arguments = buildJsonObject {
            put("action", "start")
            put("mode", "deep")
            put("seeds", JsonArray(seeds.map(::JsonPrimitive)))
            put("query", SearchTopicPlan.query(task, gap).take(minOf(4_000, queryMaximum)))
            put("maxPages", limit)
            put("maxDepth", 1)
        }
        return Request(arguments, seeds, gap, limit)
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
}
