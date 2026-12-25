package dev.chungjungsoo.gptmobile.data.crawl

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Web Fetch and managed crawling reuse the same captured source within the same permission scope. */
internal class CachedPageReader(private val store: CrawlStore, private val scope: CrawlScope, private val delegate: AgentTool, private val caching: Boolean = true, private val allowed: suspend () -> Boolean) : AgentTool {
    override val definition = delegate.definition
    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
        check(allowed()) { "Crawler evidence permission changed" }
        // Domain/document options and malformed arguments must go through the reader's own validation.
        // In particular a cached response cannot skip an explicit include/exclude-domain restriction.
        if (arguments.keys.any { it !in setOf("url", "includeLinks") } ||
            (arguments["url"] as? JsonPrimitive)?.isString != true ||
            ("includeLinks" in arguments && arguments["includeLinks"] !in setOf(JsonPrimitive(true), JsonPrimitive(false)))
        ) {
            return readAllowed(callId, arguments)
        }
        val url = runCatching { CrawlPolicy.url((arguments["url"] as? JsonPrimitive)?.content.orEmpty()) }.getOrNull()
            ?: return readAllowed(callId, arguments)
        val reuse = caching && dev.chungjungsoo.gptmobile.data.agent.researchCaptureCachingAllowed()
        val cached = if (reuse) store.cached(scope, url, engineIds = setOf("native")) else null
        if (cached != null && !cached.truncated) {
            check(allowed()) { "Crawler evidence permission changed" }
            return AgentToolResult(
                callId,
                ToolResultContent.Json(
                    buildJsonObject {
                        put("citationMetadata", cached.metadata)
                        put("title", cached.title)
                        put("url", cached.finalUrl)
                        put("content", cached.content)
                        put("sourceId", cached.sourceId)
                        put("contentHash", cached.contentHash)
                        put("retrievedAt", cached.retrievedAt)
                        cached.httpCache?.let { put("httpCache", it) }
                        put("truncated", false)
                        put("reader", cached.engine)
                        put("links", JsonArray(cached.links.map(::JsonPrimitive)))
                    }
                ),
                false,
                sharedResult = true,
                dispatched = false
            )
        }
        val result = readAllowed(callId, JsonObject(arguments + ("includeLinks" to JsonPrimitive(true))))
        if (result.isError) return result
        val parsed = (result.retainedContent ?: result.content) as? ToolResultContent.Json ?: return result
        val payload = parsed.value as? JsonObject ?: return result
        val content = (payload["content"] as? JsonPrimitive)?.content ?: return result
        if (content.toByteArray().size > 256_000) return result
        val page = CrawlPage(url, (payload["url"] as? JsonPrimitive)?.content ?: url, content = content, links = (payload["links"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }, engine = "native", truncated = payload["truncated"] == JsonPrimitive(true), metadata = payload["citationMetadata"] as? JsonObject ?: JsonObject(emptyMap()), retrievedAt = (payload["retrievedAt"] as? JsonPrimitive)?.content?.toLongOrNull() ?: System.currentTimeMillis(), httpCache = payload["httpCache"] as? JsonObject)
        val id = crawlHash("${scope.evidenceScope}:fetch:$url")
        store.update(id) { it ?: CrawlJob(id, scope, listOf("native"), "quick", 1, 0, setOf(java.net.URI(url).host), emptyList()) }
        store.commitPage(id, page) { it.copy(state = "COMPLETED", pageIds = listOf(page.sourceId), visited = setOf(url), readerAttempts = it.readerAttempts + 1, retainedBytes = page.content.toByteArray(Charsets.UTF_8).size.toLong()) }
        return result
    }

    private suspend fun readAllowed(callId: String, arguments: JsonObject): AgentToolResult {
        val result = delegate.execute(callId, arguments)
        check(allowed()) { "Crawler evidence permission changed" }
        return result
    }
}
