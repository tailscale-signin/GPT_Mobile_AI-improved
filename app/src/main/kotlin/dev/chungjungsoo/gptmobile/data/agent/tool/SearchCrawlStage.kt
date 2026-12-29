package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.ReplayJsonBytes
import dev.chungjungsoo.gptmobile.data.agent.ReplayUtf8
import dev.chungjungsoo.gptmobile.data.agent.ResearchReaderHealth
import dev.chungjungsoo.gptmobile.data.agent.ToolOutcome
import dev.chungjungsoo.gptmobile.data.crawl.CrawlHttpCache
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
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
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** One turn-wide cache and page allowance; readers are alternatives, not duplicate jobs. */
internal class SearchCrawlStage(
    private val crawlers: List<ResolvedAgentTool>,
    private val maxPages: Int,
    private val stillEnabled: () -> Boolean = { true },
    acquisitionWorkers: Int = 2,
    private val caching: Boolean = true,
    pageLimitCeiling: Int = 20,
    maxRetainedBytes: Int = 8 * 1024 * 1024,
    private val nowMillis: () -> Long = System::currentTimeMillis
) {
    val operationEffect: dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect =
        if (crawlers.all { it.operationEffect == dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect.READ_ONLY }) dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect.READ_ONLY else dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect.UNKNOWN

    private data class CapturedPage(val page: JsonObject, val reader: ResolvedAgentTool, val retrievedAt: Long, val httpCache: JsonObject?, val cacheEligible: Boolean) {
        fun fresh(now: Long): Boolean = cacheEligible && CrawlHttpCache.reusable(retrievedAt, httpCache, now)
    }

    // Distinct connections can expose the same operation name. Bind health to the actual lane.
    private val healthByReader = List(minOf(4, crawlers.size)) { ResearchReaderHealth(nowMillis) }

    @Volatile private var acquisitionClosed = false
    private val deniedPages = ConcurrentHashMap.newKeySet<String>()
    private val cache = ConcurrentHashMap<String, CapturedPage>()
    private val locks = Array(64) { Mutex() }
    private val attemptedPages = AtomicInteger()
    private val dnsDeferred = AtomicInteger()
    private val reusedPages = AtomicInteger()
    private val retainedBytes = AtomicInteger()
    private val retainedLimit = maxRetainedBytes.coerceIn(0, 32 * 1024 * 1024)
    private val pageLimit = maxPages.coerceIn(0, pageLimitCeiling.coerceIn(0, 200))
    private val workers = acquisitionWorkers.coerceIn(1, 32)
    private val permits = Semaphore(workers)

    suspend fun execute(callId: String, sources: List<JsonObject>, query: String = ""): JsonObject = coroutineScope {
        val context = kotlinx.coroutines.currentCoroutineContext()
        val effort = context[AdaptiveWebSearch]
        val callerDeadline = context[dev.chungjungsoo.gptmobile.data.retrieval.RetrievalDeadline]
        // A links-only turn can read its exact seeds without acquiring new search results.
        val allowed = effort == null ||
            effort.pagesAllowed &&
            (effort.searchAllowed || !effort.rules.allowedLinks.isNullOrEmpty())
        val effectivePages = if (allowed) minOf(pageLimit, effort?.pages ?: pageLimit) else 0
        val effectiveWorkers = minOf(workers, effort?.parallelism ?: workers, effectivePages)
        val urls = rankPageCandidates(query, sources).mapNotNull { (it["url"] as? JsonPrimitive)?.contentOrNull }
            .mapNotNull { runCatching { dev.chungjungsoo.gptmobile.data.crawl.CrawlPolicy.url(it) }.getOrNull() }
            .distinctBy(::canonicalSearchUrl)
            .filter { effort?.rules?.acceptsLink(it) != false }
            .filterNot { canonicalSearchUrl(it) in deniedPages }
            .take(effectivePages)
        val acquisitionOnly = context[dev.chungjungsoo.gptmobile.data.crawl.CrawlerAcquisitionOnly] != null
        // Bare readers receive only the URL. Reuse their complete capture across query variants,
        // but never substitute a passage or managed finding selected for a different question.
        val passage = context[PassageSelection]
        val processingKey = when {
            passage != null -> "passage:$acquisitionOnly:" + dev.chungjungsoo.gptmobile.data.crawl.crawlHash(passage.question + "\n" + query.take(4000))
            acquisitionOnly -> "acquisition-only"
            crawlers.none { it.connectionUid == null && it.realToolName == "crawler" } -> "url-only"
            else -> "crawler:" + dev.chungjungsoo.gptmobile.data.crawl.crawlHash(query.take(4000))
        }
        val pending = AtomicInteger()
        val captured = arrayOfNulls<JsonObject>(urls.size)
        val sufficient = AtomicBoolean(false)
        val contract = if (
            effort != null &&
            effort.effort == dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.ULTRA &&
            query.isNotBlank() &&
            AuthoritativeSearchEvidence.focusedLookup(query)
        ) {
            SearchEvidenceContract.resolve(query, effort, sources)
        } else {
            null
        }
        fun record(index: Int, page: JsonObject?) = synchronized(captured) {
            captured[index] = page
            if (
                contract != null &&
                page != null &&
                page["status"] == JsonPrimitive("completed") &&
                page["truncated"] != JsonPrimitive(true)
            ) {
                val bodies = captured.filterNotNull().filter {
                    it["status"] == JsonPrimitive("completed") && it["truncated"] != JsonPrimitive(true)
                }.associateBy { canonicalSearchUrl((it["url"] as? JsonPrimitive)?.contentOrNull.orEmpty()) }
                val enriched = sources.map { source ->
                    val url = canonicalSearchUrl((source["url"] as? JsonPrimitive)?.contentOrNull.orEmpty())
                    val body = bodies[url]?.get("content")
                    if (body == null) source else JsonObject(source + ("pageText" to body))
                }
                if (contract.acquisitionReady(enriched) && !contract.shouldExpandSearch(enriched, false, false)) sufficient.set(true)
            }
        }
        List(minOf(effectiveWorkers, urls.size)) {
            async {
                while (true) {
                    if (sufficient.get()) break
                    val index = pending.getAndIncrement()
                    if (index >= urls.size) break
                    val url = urls[index]
                    val pageKey = canonicalSearchUrl(url)
                    val key = "$pageKey:$processingKey"
                    val result = locks[(pageKey.hashCode() and Int.MAX_VALUE) % locks.size].withLock {
                        if (pageKey in deniedPages) return@withLock null
                        if (!allowed || !stillEnabled()) return@withLock null
                        if (caching) {
                            cache[key]?.let { saved ->
                                val reusable = reusable(saved.reader)
                                if (reusable && saved.fresh(nowMillis()) && stillEnabled()) {
                                    reusedPages.incrementAndGet()
                                    return@withLock JsonObject(saved.page + ("reusedResult" to JsonPrimitive(true)))
                                }
                                cache.remove(key, saved)
                            }
                        }
                        // Overlapping search topics share the turn's width in addition to the reader limit.
                        suspend fun capture(): JsonObject? = permits.withPermit {
                            // Do not spend a page slot on a native-only route
                            // that the shared DNS gate cannot currently admit.
                            // Other configured readers remain eligible.
                            if (sufficient.get() || acquisitionClosed || !allowed || !stillEnabled() || (effort != null && effort.usedPages >= effort.pages)) return@withPermit null
                            if (crawlers.isNotEmpty() && crawlers.all { it.connectionUid == null && it.realToolName == "read_url" } && !nativeDnsAvailable(url)) {
                                dnsDeferred.incrementAndGet()
                                return@withPermit null
                            }
                            // Queueing behind another topic can consume the remaining caller allowance.
                            if (callerDeadline?.optionalMillis() == 0L || effort?.remainingAcquisitionMillis(start = false) == 0L) return@withPermit null
                            if (!reservePage()) return@withPermit null
                            val page = read("$callId:crawl:$index", url, query, acquisitionOnly)
                            if (!stillEnabled()) return@withPermit null
                            if (page != null) {
                                val bytes = ReplayJsonBytes.countUpTo(page.page, retainedLimit).toInt()
                                if (!reserveBytes(bytes)) return@withPermit failed(url, "The shared page evidence byte allowance was reached.")
                                if (caching && page.fresh(nowMillis()) && (page.reader.connectionUid == null || page.reader.canReuseResult != null)) cache[key] = page
                                page.page
                            } else {
                                failed(url, "No enabled reader returned usable page evidence.", pageKey in deniedPages)
                            }
                        }
                        if (effort == null) capture() else effort.pagePermits.withPermit { capture() }
                    }
                    record(index, result)
                }
            }
        }.awaitAll()
        val pages = if (allowed && stillEnabled()) captured.filterNotNull() else emptyList()
        buildJsonObject {
            put("owner", "search")
            put("requestedPages", urls.size)
            put("attemptedPages", attemptedPages.get())
            put("completedPages", pages.count { it["status"] == JsonPrimitive("completed") })
            put("effectivePageLimit", effectivePages)
            put("acquisitionWorkers", effectiveWorkers)
            effort?.let { put("intelligenceEffort", it.effort.name) }
            put("cacheHits", reusedPages.get())
            put("dnsDeferredPages", dnsDeferred.get())
            put("retainedBytes", retainedBytes.get())
            put("stoppedWhenEvidenceReady", sufficient.get())
            put("results", JsonArray(pages))
            if (crawlers.isEmpty()) {
                put("notice", "No selected crawler is available for this profile.")
            } else if (dnsDeferred.get() > 0) {
                put("notice", "Some native page reads were deferred during DNS recovery. Retain the search previews and use available sources.")
            }
        }
    }

    private fun reservePage(): Boolean {
        while (true) {
            val used = attemptedPages.get()
            if (used >= pageLimit) return false
            if (attemptedPages.compareAndSet(used, used + 1)) return true
        }
    }

    private suspend fun reusable(reader: ResolvedAgentTool): Boolean = try {
        reader.canReuseResult?.invoke() ?: (reader.connectionUid == null)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    private fun reserveBytes(bytes: Int): Boolean {
        while (true) {
            val used = retainedBytes.get()
            if (bytes > retainedLimit - used) return false
            if (retainedBytes.compareAndSet(used, used + bytes)) return true
        }
    }

    private suspend fun read(callId: String, url: String, query: String, acquisitionOnly: Boolean): CapturedPage? {
        val pageKey = canonicalSearchUrl(url)
        if (pageKey in deniedPages) return null
        val context = kotlinx.coroutines.currentCoroutineContext()
        val effort = context[AdaptiveWebSearch]
        val callerDeadline = context[dev.chungjungsoo.gptmobile.data.retrieval.RetrievalDeadline]
        val deadline = (effort?.timeoutMillis ?: 30_000L).coerceIn(1L, 30_000L)
        // Divide the page deadline across alternatives so a stalled reader cannot
        // consume the entire allowance before a healthy reader gets a chance.
        val candidates = crawlers.take(4)
        val attemptDeadline = (deadline / candidates.size.coerceAtLeast(1)).coerceAtLeast(1L)
        for ((index, reader) in candidates.withIndex()) {
            if (acquisitionClosed || !stillEnabled()) break
            val readerHealth = healthByReader[index]
            if (!readerHealth.available(reader.modelToolName, url)) continue
            if (reader.connectionUid == null && reader.realToolName == "read_url" && !nativeDnsAvailable(url)) continue
            if (reader.canReuseResult != null && !reusable(reader)) continue
            val baseArguments = crawlerArguments(reader.tool.definition, url) ?: continue
            val managed = reader.connectionUid == null && reader.realToolName == "crawler"
            val arguments = if (managed) JsonObject(baseArguments + ("query" to JsonPrimitive(query.take(4000)))) else baseArguments
            // The native reader reserves after validating the URL. Each external reader is a separate attempt.
            val native = reader.connectionUid == null && reader.realToolName in setOf("read_url", "crawler")
            if (callerDeadline?.optionalMillis() == 0L) break
            if (!native && (effort?.reservePage() == false || !dev.chungjungsoo.gptmobile.data.retrieval.RetrievalPageAdmission.reserve())) {
                acquisitionClosed = true
                break
            }
            val remaining = minOf(attemptDeadline, effort?.remainingAcquisitionMillis() ?: attemptDeadline, callerDeadline?.optionalMillis() ?: attemptDeadline)
            if (remaining <= 0) break
            val result = try {
                withTimeoutOrNull(remaining) { reader.tool.execute(callId + ":" + reader.modelToolName, arguments) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (result == null) {
                readerHealth.record(reader.modelToolName, url, ToolOutcome.FAILED, pageFailure = true)
                continue
            }
            if (result.researchBudgetSpent() || result.researchRequiresReconciliation()) {
                acquisitionClosed = true
                if (result.isError || result.researchRequiresReconciliation()) break
            }
            if (result.isError) {
                val outcome = researchReaderOutcome(result, "")
                readerHealth.record(
                    reader.modelToolName,
                    url,
                    outcome,
                    billingFailure = researchReaderBillingFailure(result),
                    pageFailure = outcome != ToolOutcome.RATE_LIMITED
                )
                if (outcome == ToolOutcome.BLOCKED) {
                    deniedPages += pageKey
                    break
                }
                continue
            }
            if (reader.canReuseResult != null && !reusable(reader)) continue
            // The semantic owner receives raw captures; dedicated crawler responses retain compact, cited findings.
            val retained = if (managed && !acquisitionOnly) result.content else result.retainedContent ?: result.content
            val payload = retained.researchPayload()
            val text = researchPageBody(retained)
            val outcome = researchReaderOutcome(result, text)
            readerHealth.record(
                reader.modelToolName,
                url,
                if (outcome == ToolOutcome.AUTH_FAILED) ToolOutcome.BLOCKED else outcome,
                pageFailure = true
            )
            // A readable login wall is also a target-site denial. Do not route
            // the same page through another provider after it requests access.
            if (outcome == ToolOutcome.AUTH_FAILED || outcome == ToolOutcome.BLOCKED) {
                deniedPages += pageKey
                break
            }
            if (outcome != ToolOutcome.SUCCESS) continue
            val envelope = payload as? JsonObject
            val rows = envelope?.get("results") as? JsonArray
            val source = if (envelope?.containsKey("results") == true) rows?.singleOrNull() as? JsonObject else envelope
            val policy = source?.get("httpCache") as? JsonObject
            val retrievedAt = when {
                source?.containsKey("retrievedAt") == true -> (source["retrievedAt"] as? JsonPrimitive)?.longOrNull ?: 0L
                policy?.containsKey("validatedAt") == true -> (policy["validatedAt"] as? JsonPrimitive)?.doubleOrNull
                    ?.takeIf { it.isFinite() && it > 0 && it < Long.MAX_VALUE / 1000.0 }?.let { (it * 1000).toLong() } ?: 0L
                result.sharedResult || managed -> 0L
                else -> nowMillis()
            }
            val cacheEligible = !evidenceHasTruncation(payload) &&
                (envelope?.containsKey("results") != true || source != null) &&
                (source?.get("httpCache") == null || source["httpCache"] == JsonNull || policy != null)
            return CapturedPage(
                buildJsonObject {
                    put("url", url)
                    put("crawler", reader.realToolName)
                    put("status", "completed")
                    put("content", text)
                    if (retrievedAt > 0) put("retrievedAt", retrievedAt)
                    policy?.let { put("httpCache", it) }
                    if (managed && !acquisitionOnly) put("crawlerEvidence", payload)
                    put("reusedResult", result.sharedResult)
                    put("retainedBytes", ReplayUtf8.byteCount(text))
                    put("truncated", evidenceHasTruncation(payload))
                    put("evidenceOutcome", if (evidenceHasTruncation(payload)) SearchEvidenceOutcome.PARTIAL.name else SearchEvidenceOutcome.SUCCESS.name)
                    if ((payload as? JsonObject)?.get("truncated") == JsonPrimitive(false) && evidenceHasTruncation(payload)) put("truncationInconsistent", true)
                },
                reader,
                retrievedAt,
                policy,
                cacheEligible
            )
        }
        return null
    }

    private fun nativeDnsAvailable(url: String): Boolean {
        val host = runCatching { java.net.URI(url).host }.getOrNull() ?: return false
        return dev.chungjungsoo.gptmobile.data.research.academic.ResearchConnectivityGate.shared.available(host)
    }

    private fun failed(url: String, reason: String, denied: Boolean = false): JsonObject = buildJsonObject {
        if (denied) put("failureCode", "SOURCE_ACCESS_BLOCKED")
        put("url", url)
        put("status", "failed")
        put("content", reason)
    }
}

/** Prefer excerpts and titles that cover the requested subject before spending a page read.
 * Keep original order on ties and retain unmatched leads for broad research.
 */
internal fun rankPageCandidates(query: String, sources: List<JsonObject>): List<JsonObject> {
    val words = Regex("[\\p{L}\\p{N}]+")
    val stop = setOf("the", "is", "are", "was", "were", "a", "an", "of", "to", "in", "for", "and", "what", "who", "when", "why", "how", "about", "does", "please")
    val terms = words.findAll(query.lowercase()).map { it.value }.filter { it !in stop }.toSet()
    if (terms.isEmpty()) return sources
    fun fields(source: JsonObject, vararg keys: String) = keys.mapNotNull { (source[it] as? JsonPrimitive)?.contentOrNull }.joinToString(" ").lowercase()
    fun score(source: JsonObject): Int {
        val title = words.findAll(fields(source, "title")).map { it.value }.toSet()
        val excerpt = words.findAll(fields(source, "snippet", "description", "content")).map { it.value }.toSet()
        return terms.count { it in title } * 3 + terms.count { it in excerpt }
    }
    return sources.sortedByDescending(::score)
}
