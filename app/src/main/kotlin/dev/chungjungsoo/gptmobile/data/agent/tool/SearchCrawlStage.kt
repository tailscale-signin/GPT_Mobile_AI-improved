package dev.chungjungsoo.gptmobile.data.agent.tool

import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** One turn-wide cache and page allowance; readers are alternatives, not duplicate jobs. */
internal class SearchCrawlStage(
    private val crawlers: List<ResolvedAgentTool>,
    private val maxPages: Int,
    private val stillEnabled: () -> Boolean = { true }
) {
    val operationEffect: dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect =
        if (crawlers.all { it.operationEffect == dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect.READ_ONLY }) dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect.READ_ONLY else dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect.UNKNOWN

    private val cache = ConcurrentHashMap<String, JsonObject>()
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val attemptedPages = AtomicInteger()
    private val permits = Semaphore(2)

    suspend fun execute(callId: String, sources: List<JsonObject>): JsonObject = coroutineScope {
        val effort = kotlinx.coroutines.currentCoroutineContext()[AdaptiveWebSearch]
        val urls = sources.mapNotNull { (it["url"] as? JsonPrimitive)?.contentOrNull }
            .filter { runCatching { URI(it).let { uri -> uri.scheme in setOf("http", "https") && uri.host != null && uri.userInfo == null } }.getOrDefault(false) }
            .distinctBy(::canonicalSearchUrl).take(minOf(maxPages, effort?.pages ?: maxPages).coerceIn(0, 20))
        val pages = urls.mapIndexed { index, url ->
            async {
                val key = canonicalSearchUrl(url)
                locks.computeIfAbsent(key) { Mutex() }.withLock {
                    cache[key]?.let { return@withLock it }
                    if (!stillEnabled() || effort?.searchAllowed == false || (effort != null && effort.usedPages >= effort.pages) || !reservePage()) return@withLock null
                    val page = permits.withPermit { read("$callId:crawl:$index", url) }
                    cache[key] = page
                    page
                }
            }
        }.awaitAll().filterNotNull()
        buildJsonObject {
            put("owner", "search")
            put("requestedPages", urls.size)
            put("attemptedPages", attemptedPages.get().coerceAtMost(maxPages.coerceAtLeast(0)))
            put("completedPages", pages.count { it["status"] == JsonPrimitive("completed") })
            put("results", JsonArray(pages))
            if (crawlers.isEmpty()) put("notice", "No selected crawler is available for this profile.")
        }
    }

    private fun reservePage(): Boolean {
        val limit = maxPages.coerceIn(0, 20)
        while (true) {
            val used = attemptedPages.get()
            if (used >= limit) return false
            if (attemptedPages.compareAndSet(used, used + 1)) return true
        }
    }

    private suspend fun read(callId: String, url: String): JsonObject {
        for (reader in crawlers) {
            val arguments = crawlerArguments(reader.tool.definition, url) ?: continue
            val effort = kotlinx.coroutines.currentCoroutineContext()[AdaptiveWebSearch]
            // The native reader reserves after validating the URL. Each external reader is a separate attempt.
            val native = reader.connectionUid == null && reader.realToolName == "read_url"
            if (!native && effort?.reservePage() == false) break
            val result = try {
                withTimeoutOrNull(30_000) { reader.tool.execute(callId + ":" + reader.modelToolName, arguments) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            } ?: continue
            if (result.errorCode == "PAGE_EFFORT_EXHAUSTED" || result.combinedWorkBudgetExhausted || result.toolCallBudgetExhausted || result.outputBudgetExhausted) break
            if (result.isError) {
                if (Regex("(?i)HTTP (401|403)|CHALLENGE|CAPTCHA|AUTH_REQUIRED|ROBOTS_DENIED|SOURCE_ACCESS_BLOCKED|unsafe DNS|outside allowed domain").containsMatchIn(result.errorCode.orEmpty() + result.content.toString())) break
                continue
            }
            val retained = result.retainedContent ?: result.content
            val payload = retained.researchPayload()
            val text = pageText(payload).ifBlank { retained.researchText() }
            if (text.isBlank() || looksLikeConsentOrScriptShell(text)) continue
            return buildJsonObject {
                put("url", url)
                put("crawler", reader.realToolName)
                put("status", "completed")
                put("content", text)
                put("retainedBytes", text.toByteArray(Charsets.UTF_8).size)
                put("truncated", evidenceHasTruncation(payload))
                put("evidenceOutcome", if (evidenceHasTruncation(payload)) SearchEvidenceOutcome.PARTIAL.name else SearchEvidenceOutcome.SUCCESS.name)
                if ((payload as? JsonObject)?.get("truncated") == JsonPrimitive(false) && evidenceHasTruncation(payload)) put("truncationInconsistent", true)
            }
        }
        return buildJsonObject {
            put("url", url)
            put("status", "failed")
            put("content", "No enabled reader returned usable page evidence.")
        }
    }
}
