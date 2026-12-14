package dev.chungjungsoo.gptmobile.data.crawl

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** A selected remote adapter must declare its enforcement contract before receiving a URL.
 * This is provider assurance, not a claim that the phone observed the provider's sockets.
 */
internal object CrawlerRemotePolicy {
    const val DECLARATION_PREFIX = "GPTMobileCrawlerPolicy/1 "
    const val RECEIPT_KEY = "acquisitionPolicy"

    private fun qualified(value: JsonObject?): Boolean = value != null &&
        value["version"] == JsonPrimitive(1) &&
        value["userAgent"] == JsonPrimitive(CrawlPolicy.USER_AGENT) &&
        value["robots"] == JsonPrimitive("RFC9309_COMPLETE_V1") &&
        value["publicDestinations"] == JsonPrimitive(true) &&
        value["redirectsWithinScope"] == JsonPrimitive(true) &&
        value["sourceCooldown"] == JsonPrimitive(true)

    fun supports(definition: AgentToolDefinition): Boolean {
        // Standard schema annotations survive MCP SDK projection without adding validator keywords.
        val properties = definition.inputSchema["properties"] as? JsonObject
        val parameter = properties?.get("url") as? JsonObject
        val annotation = (parameter?.get("\$comment") as? JsonPrimitive)?.contentOrNull ?: return false
        if (annotation.length > 2048 || !annotation.startsWith(DECLARATION_PREFIX)) return false
        return runCatching { qualified(Json.parseToJsonElement(annotation.removePrefix(DECLARATION_PREFIX)) as? JsonObject) }.getOrDefault(false)
    }

    fun verify(payload: JsonObject?, requested: String, finalUrl: String, hosts: Set<String>): JsonObject {
        val receipt = payload?.get(RECEIPT_KEY) as? JsonObject
        check(qualified(receipt)) { "CRAWLER_POLICY_UNVERIFIED: remote reader did not attest its destination policy" }
        require(receipt != null)
        check((receipt["requestedUrl"] as? JsonPrimitive)?.contentOrNull == requested && (receipt["resolvedUrl"] as? JsonPrimitive)?.contentOrNull == finalUrl) { "CRAWLER_POLICY_UNVERIFIED: receipt belongs to another source" }
        val scopeValues = receipt["allowedHosts"] as? JsonArray
        check(scopeValues != null && scopeValues.all { (it as? JsonPrimitive)?.isString == true }) { "CRAWLER_POLICY_UNVERIFIED: invalid host scope receipt" }
        val scope = scopeValues.map { (it as JsonPrimitive).content }.toSet()
        check(!scope.isNullOrEmpty() && scope.all { it in hosts }) { "CRAWLER_POLICY_UNVERIFIED: remote scope exceeds the accepted hosts" }
        val checkedValues = receipt["checkedUrls"] as? JsonArray
        check(checkedValues != null && checkedValues.all { (it as? JsonPrimitive)?.isString == true }) { "CRAWLER_POLICY_UNVERIFIED: invalid redirect receipt" }
        val redirects = checkedValues.map { (it as JsonPrimitive).content }
        check(!redirects.isNullOrEmpty() && redirects.size <= 6 && redirects.first() == requested && redirects.last() == finalUrl && redirects.all { CrawlPolicy.inScope(it, hosts) != null }) { "CRAWLER_POLICY_UNVERIFIED: incomplete or out-of-scope redirect receipt" }
        return JsonObject(receipt + ("assurance" to JsonPrimitive("REMOTE_PROVIDER_ATTESTED")))
    }
}
