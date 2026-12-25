package dev.chungjungsoo.gptmobile.data.crawl

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal fun crawlerPolicyUrlFixture(): JsonObject = buildJsonObject {
    put("type", "string")
    put("\$comment", CrawlerRemotePolicy.DECLARATION_PREFIX + crawlerPolicyFixture().toString())
}

/** Test adapters explicitly implement the complete-policy and remote-receipt contracts. */
internal fun crawlerPolicyFixture(url: String? = null, finalUrl: String? = url): JsonObject = buildJsonObject {
    put("version", 1)
    put("userAgent", CrawlPolicy.USER_AGENT)
    put("robots", "RFC9309_COMPLETE_V1")
    put("publicDestinations", true)
    put("redirectsWithinScope", true)
    put("sourceCooldown", true)
    if (url != null && finalUrl != null) {
        put("requestedUrl", url)
        put("resolvedUrl", finalUrl)
        put("allowedHosts", JsonArray(listOf(JsonPrimitive(java.net.URI(url).host))))
        put("checkedUrls", JsonArray(listOf(url, finalUrl).distinct().map(::JsonPrimitive)))
    }
}

internal suspend fun crawlerFixtureResult(url: String, result: AgentToolResult): AgentToolResult {
    if (result.isError) return result
    val metadata = currentCoroutineContext()[CrawlerRobotsRequest]
    val text = result.content as? ToolResultContent.Text
    if (metadata != null && text != null) {
        metadata.capture(text.text.toByteArray(Charsets.UTF_8), complete = true)
        return result.copy(content = ToolResultContent.Text("Robots policy read."))
    }
    val payload = (result.content as? ToolResultContent.Json)?.value as? JsonObject ?: return result
    val finalUrl = (payload["url"] as? JsonPrimitive)?.content ?: url
    return result.copy(content = ToolResultContent.Json(JsonObject(payload + mapOf("url" to JsonPrimitive(finalUrl), CrawlerRemotePolicy.RECEIPT_KEY to crawlerPolicyFixture(url, finalUrl)))))
}
