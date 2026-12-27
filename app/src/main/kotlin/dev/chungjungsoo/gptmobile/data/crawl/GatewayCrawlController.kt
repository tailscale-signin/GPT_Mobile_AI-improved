package dev.chungjungsoo.gptmobile.data.crawl

import dev.chungjungsoo.gptmobile.data.agent.ResearchAcquisitionContext
import dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayWebFilters
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayWebSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Owns remote jobs from before the first POST. A lost acknowledgement can only lead to a status read. */
internal class GatewayCrawlController(
    private val store: CrawlStore,
    private val scope: CrawlScope,
    val plan: GatewayCrawlPlan,
    private val searchAllowed: Boolean,
    private val allowed: suspend () -> Boolean,
    private val onCheckpoint: (CrawlJob) -> Unit = {},
    private val webFilters: GatewayWebFilters? = null,
    private val connect: suspend () -> GatewayWebSession?
) {
    suspend fun session(): GatewayWebSession? {
        check(scope.persistent && allowed()) { "Crawler permission changed." }
        return connect()
    }

    suspend fun requireAllowed() = check(allowed()) { "Crawler permission changed." }

    suspend fun start(args: JsonObject, callId: String, single: Boolean, dispatched: () -> Unit): CrawlJob? {
        // Research owns separate physical and byte reservations through its single-page adapter.
        if (currentCoroutineContext()[ResearchAcquisitionContext] != null) return null
        val active = currentCoroutineContext()[AdaptiveWebSearch]
        check(active?.pagesAllowed != false && webFilters?.allowRead != false) { "Page reads are disabled for this turn." }
        val id = crawlHash("gateway-crawl:v1:${scope.evidenceScope}:${scope.turnId}:$callId:$args")
        store.read(id)?.let { return action(it, "status") }
        val seeds = if (single) {
            listOf(CrawlPolicy.url(args.crawlString("url")))
        } else {
            (args["seeds"] as? JsonArray).orEmpty().map { CrawlPolicy.url((it as JsonPrimitive).content) }.distinct()
        }
        val discovery = searchAllowed &&
            active?.searchAllowed != false &&
            active?.rules?.allowedLinks == null &&
            webFilters?.allowSearch != false &&
            webFilters?.allowedLinks == null
        require(seeds.isNotEmpty() || discovery) { "Provide public URLs or allow web search for this request." }
        require(seeds.all { active?.rules?.acceptsLink(it) != false }) { "Use links permitted for this message." }
        seeds.forEach { CrawlerOriginCooldown.requireAvailable(it) }
        val remote = session() ?: return null
        val deep = !single && args.crawlString("mode") == "deep" && active?.rules?.allowedLinks == null
        val filters = webFilters?.negotiated(remote.filterCapabilities, seeded = seeds.isNotEmpty())
        val limits = plan.bounded(webFilters?.maxPages ?: plan.pages, plan.depth, webFilters?.maxWorkers?.coerceIn(1, 8) ?: plan.workers).bounded(
            if (single) 1 else args.crawlInt("maxPages") ?: plan.pages,
            if (deep && webFilters?.allowedLinks == null) args.crawlInt("maxDepth") ?: plan.depth else 0
        ).negotiated(remote.supportsUltra)
        val question = if (seeds.isEmpty()) (webFilters?.queryOverride ?: args.crawlString("query")).trim() else ""
        val request = limits.request(
            id,
            seeds,
            question,
            discovery && remote.searchConfigured,
            webFilters = filters
        )
        val job = CrawlJob(
            id, scope, listOf("gateway"), limits.level, limits.pages, limits.depth,
            seeds.map { java.net.URI(it).host }.toSet(), emptyList(),
            state = "RUNNING", query = question,
            gateway = GatewayCrawlProgress(remote.owner, limits.level, limits.sources),
            notice = "Starting on Gateway…"
        )
        var current = locked(id) {
            store.read(id)?.let { saved ->
                check(saved.gateway?.owner == remote.owner) { "Restore the original Gateway owner to continue." }
                return@locked saved
            }
            check(allowed())
            store.update(id) { job }
            runCatching { onCheckpoint(job) }
            dispatched()
            sync(job, remote, request)
        }
        // Keep short reads useful in the current turn. A longer run continues on the PC.
        for (attempt in 0 until 8) {
            if (current.state != "RUNNING") break
            delay(if (attempt == 0) 350L else 1_000L)
            current = locked(id) {
                val saved = requireNotNull(store.read(id))
                if (saved.state == "RUNNING") sync(saved, remote, requireNotNull(saved.gateway).command(id, "status")) else saved
            }
        }
        return current
    }

    suspend fun action(original: CrawlJob, action: String): CrawlJob = locked(original.id) {
        val job = requireNotNull(store.read(original.id))
        require(job.scope.evidenceScope == scope.evidenceScope && allowed())
        if (job.state in TERMINAL) return@locked job
        val owner = requireNotNull(job.gateway)
        val remote = requireNotNull(session()) { "Reconnect the original Gateway to update this job." }
        check(remote.owner == owner.owner) { "Restore the original Gateway owner to continue." }
        val command = owner.command(job.id, if (action == "results") "status" else action)
        // A detached caller cannot tell whether the host received resume. Persist a pollable
        // state before transmission. Reconnecting workers only request status by the original ID.
        val pending = if (action == "resume" && job.state != "RUNNING") {
            check(allowed())
            store.update(job.id) { requireNotNull(it).copy(state = "RUNNING", notice = "Checking resume status on Gateway…") }
                .also { runCatching { onCheckpoint(it) } }
        } else {
            job
        }
        sync(pending, remote, command)
    }

    private suspend fun sync(job: CrawlJob, remote: GatewayWebSession, request: JsonObject): CrawlJob {
        val previous = requireNotNull(job.gateway)
        check(previous.owner == remote.owner) { "Restore the original Gateway owner to continue." }
        try {
            check(allowed())
            val status = remote.execute(request)
            if ("rootRunId" in status) require(status.crawlString("rootRunId") == job.id)
            if ("level" in status) require(status.crawlString("level") == previous.level)
            val progress = previous.observe(status, job.maxPages)
            val state = status.crawlString("state").uppercase()
            require(state in TERMINAL || state in setOf("RUNNING", "PAUSED", "INTERRUPTED"))
            val ids = (status["evidenceIds"] as? JsonArray).orEmpty().map { (it as JsonPrimitive).content }
            require(ids.size in progress.uniqueSources..job.maxPages && ids.take(job.pageIds.size) == job.pageIds && ids.distinct().size == ids.size)
            if (progress.receipts.isNotEmpty()) require(progress.receipts.keys == ids.toSet())
            // A later result window may fail or be cancelled. Keep the verified acknowledgement
            // and counters without marking the job complete before its evidence is durable.
            if (job.pageIds.size < ids.size && progress != previous) {
                check(allowed())
                store.update(job.id) { requireNotNull(it).copy(gateway = progress, readerAttempts = progress.attemptedPages) }
            }
            var cursor = job.pageIds.size
            while (cursor < ids.size) {
                check(allowed())
                val window = remote.execute(progress.command(job.id, "results", cursor))
                require(window.crawlString("jobId") == progress.jobId)
                val pages = requireNotNull(window["results"] as? JsonArray)
                require(pages.isNotEmpty())
                for (row in pages) {
                    if (cursor == ids.size) break
                    val page = gatewayCapture(row as JsonObject)
                    require(page.sourceId == ids[cursor])
                    progress.receipts[page.sourceId]?.let { require(it.crawlString("contentHash") == page.contentHash) }
                    check(allowed())
                    store.commitPage(job.id, page) { saved ->
                        check(saved.pageIds.size == cursor)
                        saved.copy(
                            pageIds = saved.pageIds + page.sourceId,
                            partialSourceIds = if (page.truncated) saved.partialSourceIds + page.sourceId else saved.partialSourceIds,
                            retainedBytes = saved.retainedBytes + page.content.toByteArray().size
                        )
                    }
                    cursor++
                }
                if (cursor < ids.size) require(window.crawlInt("nextCursor") == cursor)
            }
            val failures = (status["failures"] as? JsonArray).orEmpty().take(100).map { row ->
                row as JsonObject
                CrawlFailure(row.crawlString("url").take(8192), "Gateway", row.crawlString("code").take(96))
            }
            check(allowed())
            val updated = store.update(job.id) { saved ->
                requireNotNull(saved)
                saved.copy(
                    gateway = progress,
                    cacheHits = progress.receipts.values.count { it["cacheHit"] == JsonPrimitive(true) },
                    failures = failures,
                    readerAttempts = progress.attemptedPages,
                    state = if (state == "COMPLETED" && (ids.isEmpty() || saved.partialSourceIds.isNotEmpty())) "PARTIAL" else state,
                    notice = when (state) {
                        "RUNNING" -> "Gateway is reading sources. Refresh to see the latest results."
                        "INTERRUPTED" -> "Gateway was interrupted. Resume to continue from saved pages."
                        else ->
                            "Gateway · ${progress.uniqueSources} unique sources · ${progress.physicalRequests} web requests" +
                                " · ${progress.downloadedBytes} bytes · ${progress.retryCount} retries" +
                                (if (progress.providerCostUnknown) " · search cost unknown" else " · search reserved ${progress.providerReservedMicrousd} µUSD") +
                                " · reader reserved ${progress.readerReservedMicrousd} µUSD" +
                                progress.benchmark?.let { stats ->
                                    " · ${stats.distinctHosts} hosts · ${stats.duplicateCount} duplicates · ${stats.errors} errors" +
                                        stats.firstUsefulMs?.let { " · first result $it ms" }.orEmpty() + " · total ${stats.elapsedMs} ms"
                                }.orEmpty()
                    }
                )
            }
            // Per-job serialization and the durable terminal state prevent duplicate notifications.
            if (updated.state != job.state && (updated.state in TERMINAL || updated.state == "RUNNING")) {
                runCatching { onCheckpoint(updated) }
            }
            return updated
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Never retry a write on another provider or re-submit a job whose first response was lost.
            check(allowed())
            return store.update(job.id) {
                requireNotNull(it).copy(state = "INTERRUPTED", notice = "Gateway progress unconfirmed. Refresh this job to check its status.")
            }
        }
    }

    companion object {
        private val TERMINAL = setOf("COMPLETED", "CANCELLED", "PARTIAL")
        private val locks = Array(64) { Mutex() }
        private suspend fun locked(id: String, work: suspend () -> CrawlJob): CrawlJob =
            locks[(id.hashCode() and Int.MAX_VALUE) % locks.size].withLock { work() }
    }
}
