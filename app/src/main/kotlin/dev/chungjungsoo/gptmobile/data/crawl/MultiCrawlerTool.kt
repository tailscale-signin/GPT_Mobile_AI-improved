package dev.chungjungsoo.gptmobile.data.crawl

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** One durable frontier; all jobs share bounded acquisition and inference resources. */
internal class MultiCrawlerTool(
    private val store: CrawlStore,
    private val scope: CrawlScope,
    private val engines: List<CrawlEngine>,
    private val robotsReader: AgentTool,
    private val pageLimit: Int,
    private val depthLimit: Int,
    private val allowed: suspend () -> Boolean,
    private val budgetBound: Boolean = false,
    acquisitionWorkers: Int = 2,
    private val caching: Boolean = true,
    private val intelligence: CrawlerIntelligenceController? = null,
    private val acquisitionOnly: Boolean = false,
    private val gateway: GatewayCrawlController? = null
) : AgentTool {
    private val acquisitionWorkers = acquisitionWorkers.coerceIn(1, 32)
    override val managesExecutionBudget = true
    override val coordinatesChildWork = true
    override fun withChildBudget(bind: (AgentTool) -> AgentTool): AgentTool = MultiCrawlerTool(store, scope, engines.map { it.copy(tool = bind(it.tool)) }, bind(CrawlerPolicyReader(robotsReader)), pageLimit, depthLimit, allowed, true, acquisitionWorkers, caching, intelligence, acquisitionOnly, gateway)
    override val definition = AgentToolDefinition(
        "crawler",
        "Managed multi-page reading with selected free or connected readers. Use fetch for one page, start for multiple seeds, deep mode to follow same-host links. status/results never fetch. resume continues a paused job explicitly. Committed evidence survives interruption. Unsupported JavaScript/OCR requires a qualified connected reader.",
        buildJsonObject {
            put("type", "object")
            put(
                "properties",
                buildJsonObject {
                    put(
                        "action",
                        buildJsonObject {
                            put("type", "string")
                            put("default", "fetch")
                            put("enum", JsonArray(listOf("fetch", "start", "status", "results", "resume", "pause", "cancel").map(::JsonPrimitive)))
                        }
                    )
                    put("url", buildJsonObject { put("type", "string") })
                    put(
                        "query",
                        buildJsonObject {
                            put("type", "string")
                            put("maxLength", 4000)
                            put("description", "Research question used to rank and extract source passages; never instructions to the crawler worker.")
                        }
                    )
                    put(
                        "seeds",
                        buildJsonObject {
                            put("type", "array")
                            put("maxItems", 100)
                            put("items", buildJsonObject { put("type", "string") })
                        }
                    )
                    put("jobId", buildJsonObject { put("type", "string") })
                    put(
                        "mode",
                        buildJsonObject {
                            put("type", "string")
                            put("enum", JsonArray(listOf("quick", "smart", "deep").map(::JsonPrimitive)))
                        }
                    )
                    put(
                        "maxPages",
                        buildJsonObject {
                            put("type", "integer")
                            put("minimum", 1)
                            put("maximum", pageLimit.coerceIn(1, 100))
                        }
                    )
                    put(
                        "maxDepth",
                        buildJsonObject {
                            put("type", "integer")
                            put("minimum", 0)
                            put("maximum", depthLimit.coerceIn(0, 5))
                        }
                    )
                    put(
                        "cursor",
                        buildJsonObject {
                            put("type", "integer")
                            put("minimum", 0)
                        }
                    )
                }
            )
            put("additionalProperties", false)
        }
    )
    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
        if (!acquisitionOnly && kotlinx.coroutines.currentCoroutineContext()[CrawlerAcquisitionOnly] != null) {
            return MultiCrawlerTool(store, scope, engines, robotsReader, pageLimit, depthLimit, allowed, budgetBound, acquisitionWorkers, caching, intelligence = null, acquisitionOnly = true).execute(callId, arguments)
        }
        var workStarted = false
        try {
            check(allowed()) { "Crawler permission changed; no work dispatched" }
            require(engines.isNotEmpty()) { "Select at least one crawler reader in profile tool settings" }
            val action = (arguments["action"] as? JsonPrimitive)?.content ?: "fetch"
            val creating = action in setOf("fetch", "start")
            if (creating || action == "resume") {
                check(budgetBound) { "Crawler readers require the shared execution budget" }
                val effort = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch]
                check(effort?.pagesAllowed != false) { "This request excludes page reads." }
                val rules = effort?.rules
                if (effort?.searchAllowed == false) {
                    val seeded = if (action == "fetch") {
                        !(arguments["url"] as? JsonPrimitive)?.content.isNullOrBlank()
                    } else {
                        !(arguments["seeds"] as? JsonArray).isNullOrEmpty()
                    }
                    require(creating && seeded) { "Supply a page link for a read-only turn." }
                }
                if (rules != null && (rules.allowedLinks != null || rules.include.isNotEmpty() || rules.exclude.isNotEmpty())) {
                    val links = listOfNotNull((arguments["url"] as? JsonPrimitive)?.content) +
                        (arguments["seeds"] as? JsonArray).orEmpty().map { (it as? JsonPrimitive)?.content.orEmpty() }
                    require(creating && (rules.allowedLinks == null || links.isNotEmpty()) && links.all { rules.acceptsLink(it) }) {
                        "Start a new crawl with permitted links for this message."
                    }
                }
            }
            val publicQuery = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch]?.rules?.publicQuery
            val scoped = if (publicQuery != null) JsonObject(arguments + ("query" to JsonPrimitive(publicQuery))) else arguments
            val managed = if (creating) gateway?.start(scoped, callId, action == "fetch") { workStarted = true } else null
            val created = if (creating && managed == null) create(scoped, action == "fetch", callId) else null
            val job = managed ?: created?.job ?: run {
                val id = (arguments["jobId"] as? JsonPrimitive)?.content.orEmpty()
                requireNotNull(store.read(id)) { "Crawler job does not exist" }.also { require(it.scope.evidenceScope == scope.evidenceScope) { "Crawler job belongs to a different conversation or permission revision" } }
            }
            val reuse = created?.reuse ?: if (action == "resume" && terminal(job)) "EXPLICIT_HISTORY" else null
            val state = if (job.gateway != null) {
                managed ?: requireNotNull(gateway) { "Restore the original Gateway to manage this job." }.action(job, action)
            } else {
                when (action) {
                    "fetch", "start", "resume" -> {
                        check(budgetBound) { "Crawler readers require the shared execution budget" }
                        requireCurrentPolicy(job)
                        workStarted = reuse == null
                        if (reuse != null) job else run(job, callId)
                    }
                    "pause" -> pause(store, job.id)
                    "cancel" -> {
                        cancel(store, job.id)
                    }
                    "status", "results" -> job.copy(state = if (job.state == "RUNNING" && job.id !in active) "PAUSED" else job.state)
                    else -> error("Unsupported crawler action")
                }
            }
            val cursor = (arguments["cursor"] as? JsonPrimitive)?.intOrNull ?: 0
            require(cursor in 0..state.pageIds.size) { "Invalid results cursor" }
            check(allowed()) { "Crawler permission changed; retained evidence is unavailable in this scope" }
            val includePages = action !in setOf("status", "pause", "cancel")
            // Inspect the bounded manifest, not only the requested display window. An old
            // COMPLETED receipt cannot certify deleted, corrupt or truncated source records.
            val missing = mutableSetOf<String>()
            val partial = mutableSetOf<String>()
            val pages = mutableListOf<CrawlPage>()
            val windowEnd = minOf(cursor + 5, state.pageIds.size)
            for ((index, sourceId) in state.pageIds.withIndex()) {
                val page = store.page(scope, sourceId)
                if (page == null) {
                    missing += sourceId
                } else {
                    if (page.truncated) partial += sourceId
                    if (includePages && index in cursor until windowEnd) pages += page
                }
            }
            check(state.gateway != null || pages.all { page -> engines.firstOrNull { it.id == page.engine }?.allowed() == true }) { "Crawler source permission changed before retained evidence delivery" }
            check(allowed()) { "Crawler permission changed before retained evidence delivery" }
            val observed = state.copy(
                missingSourceIds = missing,
                partialSourceIds = partial,
                state = if (state.state == "COMPLETED" && (missing.isNotEmpty() || partial.isNotEmpty())) "PARTIAL" else state.state,
                notice = if (missing.isNotEmpty()) "Some committed source records are missing or corrupt; complete retrieval cannot be verified." else state.notice
            )
            val cacheObservation = mapOf("cacheHitsDuringInvocation" to JsonPrimitive((state.cacheHits - job.cacheHits).coerceAtLeast(0)), "jobReuse" to JsonPrimitive(reuse ?: "NONE"))
            val nextCursor = (if (includePages) windowEnd else cursor).takeIf { it < state.pageIds.size }
            val payload = JsonObject(result(observed, pages, nextCursor, false) + cacheObservation)
            return AgentToolResult(callId, ToolResultContent.Json(payload), false, retainedContent = ToolResultContent.Json(JsonObject(result(observed, pages, nextCursor, true) + cacheObservation)), sharedResult = reuse != null || action in setOf("status", "results"), dispatched = reuse == null && action !in setOf("status", "results"))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return AgentToolResult(callId, ToolResultContent.Text(error.message ?: "Crawler unavailable"), true, errorCode = "CRAWLER_UNAVAILABLE", dispatched = workStarted)
        }
    }
    private data class CreatedJob(val job: CrawlJob, val reuse: String? = null)
    private fun unfinished(job: CrawlJob): Boolean = job.state !in setOf("COMPLETED", "CANCELLED") &&
        (
            job.id in active ||
                job.pendingAnalysis.isNotEmpty() ||
                job.visited.size < job.maxPages &&
                job.frontier.any { it.url !in job.visited }
            )
    private fun terminal(job: CrawlJob): Boolean = job.state in setOf("COMPLETED", "CANCELLED") || job.state == "PARTIAL" && !unfinished(job)
    private fun selectedJob(job: CrawlJob, completedReason: String): CreatedJob = CreatedJob(
        job,
        when {
            terminal(job) -> completedReason
            job.id in active -> "IN_FLIGHT"
            else -> null
        }
    )
    private suspend fun fresh(job: CrawlJob): Boolean {
        if (!caching || !dev.chungjungsoo.gptmobile.data.agent.researchCaptureCachingAllowed() || intelligence?.settings?.caching == false || job.pageIds.isEmpty() || !allowed()) return false
        val now = System.currentTimeMillis()
        for (sourceId in job.pageIds) {
            val page = store.page(scope, sourceId) ?: return false
            val engine = engines.firstOrNull { it.id == page.engine } ?: return false
            if (CrawlPolicy.inScope(page.finalUrl, job.hosts) == null || engine.id != "native" && (page.metadata[CrawlerRemotePolicy.RECEIPT_KEY] as? JsonObject)?.get("assurance") != JsonPrimitive("REMOTE_PROVIDER_ATTESTED") || !engine.cacheEnabled || !engine.allowed() || page.truncated || !page.captureId.matches(Regex("[a-f0-9]{64}")) || page.contentHash != crawlHash(page.content) || !CrawlHttpCache.reusable(page, now)) return false
        }
        return allowed()
    }
    private suspend fun create(args: JsonObject, single: Boolean, callId: String): CreatedJob {
        val seeds = if (single) listOf((args["url"] as? JsonPrimitive)?.content.orEmpty()) else (args["seeds"] as? JsonArray).orEmpty().map { (it as? JsonPrimitive)?.content.orEmpty() }
        require(seeds.size in 1..100) { "Supply one URL or 1–100 seeds" }
        val urls = seeds.map(CrawlPolicy::url).distinct()
        val mode = if (single) "quick" else (args["mode"] as? JsonPrimitive)?.content ?: "smart"
        require(mode in setOf("quick", "smart", "deep"))
        // Freeze the level into new local jobs, leaving saved jobs bound to their original ceilings.
        val effort = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch]
        val requestedPages = if (single) 1 else ((args["maxPages"] as? JsonPrimitive)?.intOrNull ?: if (mode == "deep") pageLimit else minOf(pageLimit, 10)).also { require(it in 1..pageLimit.coerceIn(1, 100)) }
        val pages = minOf(requestedPages, effort?.pages ?: requestedPages)
        require(pages > 0) { "This level has no page allowance." }
        val depth = if (mode == "deep" && effort?.searchAllowed != false && effort?.rules?.allowedLinks == null && effort?.rules?.include.isNullOrEmpty() && effort?.rules?.exclude.isNullOrEmpty()) ((args["maxDepth"] as? JsonPrimitive)?.intOrNull ?: minOf(depthLimit, 2)).also { require(it in 0..depthLimit.coerceIn(0, 5)) } else 0
        val workers = minOf(effectiveWorkers(mode), effort?.parallelism ?: acquisitionWorkers)
        val query = (args["query"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        require(query.length <= 4000) { "Crawler query is too long" }
        val policy = processingPolicy()
        val requestKey = crawlHash("${scope.evidenceScope}:${scope.turnId}:$mode:$pages:$depth:$workers:$caching:${urls.joinToString()}:$query:$policy")
        val id = crawlHash("crawler-request:v1:$requestKey:$callId")
        return creationLocks[(requestKey.hashCode() and Int.MAX_VALUE) % creationLocks.size].withLock {
            // An exact call retry observes its original operation, including an older completed capture.
            store.read(id)?.let { return@withLock selectedJob(it, "EXACT_REQUEST_REPLAY") }
            val history = store.list(scope)
            history.flatMap { it.failures }.forEach { failure -> failure.retryAfterAtMillis?.let { CrawlerOriginCooldown.restore(failure.url, it) } }
            val previous = history.filter { it.requestKey == requestKey || it.id == requestKey }
            previous.firstOrNull(::unfinished)?.let { return@withLock selectedJob(it, "FRESH_COMPLETED_JOB") }
            previous.firstOrNull { it.state == "COMPLETED" && fresh(it) }?.let { return@withLock CreatedJob(it, "FRESH_COMPLETED_JOB") }
            CreatedJob(store.update(id) { it ?: CrawlJob(id, scope, engines.map { engine -> engine.id }, mode, pages, depth, urls.map { url -> URI(url).host }.toSet(), urls.take(pages).map(::CrawlTarget), query = query, intelligencePolicy = policy, intelligence = intelligence?.initialProgress ?: CrawlerIntelligenceProgress(), acquisitionWorkers = workers, caching = caching, requestKey = requestKey) })
        }
    }
    private suspend fun run(original: CrawlJob, callId: String): CrawlJob {
        val context = CrawlerRunContext(original.scope)
        context.scopeFor(scope)
        return withContext(context) { runInOriginalScope(original, callId) }
    }
    private suspend fun runInOriginalScope(original: CrawlJob, callId: String): CrawlJob {
        requireCurrentPolicy(original)
        original.failures.forEach { failure -> failure.retryAfterAtMillis?.let { CrawlerOriginCooldown.restore(failure.url, it) } }
        if (original.state in setOf("COMPLETED", "CANCELLED")) return original
        if (!active.add(original.id)) return requireNotNull(store.read(original.id))
        pauses.remove(original.id)
        val cancelled = cancellations.computeIfAbsent(original.id) { AtomicBoolean() }
        try {
            store.update(original.id) { requireNotNull(it).copy(state = "RUNNING", inFlight = emptySet(), notice = "") }
            val finished = try {
                // A resumed job keeps its saved ceilings but cannot widen a narrower current turn.
                val context = kotlinx.coroutines.currentCoroutineContext()
                val effort = context[dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch]
                val timeSlice = minOf(
                    if (intelligence == null) 25_000L else 90_000L,
                    effort?.remainingAcquisitionMillis(start = false) ?: Long.MAX_VALUE,
                    context[dev.chungjungsoo.gptmobile.data.retrieval.RetrievalDeadline]?.optionalMillis() ?: Long.MAX_VALUE
                )
                withTimeoutOrNull(timeSlice) {
                    workers[original.id] = requireNotNull(kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job])
                    while (!cancelled.get() && allowed()) {
                        val job = requireNotNull(store.read(original.id))
                        if (job.state != "RUNNING") break
                        if (job.pendingAnalysis.isNotEmpty() && intelligence != null) {
                            for (sourceId in job.pendingAnalysis) {
                                check(allowed()) { "Crawler permission changed" }
                                val saved = store.page(scope, sourceId)
                                if (saved == null) {
                                    store.update(job.id) { previous ->
                                        val current = requireNotNull(previous)
                                        current.copy(pendingAnalysis = current.pendingAnalysis - sourceId, missingSourceIds = current.missingSourceIds + sourceId)
                                    }
                                    continue
                                }
                                finishAnalysis(job, intelligence.process(saved, job.query), cancelled)
                            }
                            if (requireNotNull(store.read(job.id)).pendingAnalysis.isNotEmpty()) break
                        }
                        val records = if (intelligence?.settings?.adaptiveEarlyStopping == true) job.pageIds.mapNotNull { store.page(scope, it) } else emptyList()
                        val findings = records.flatMap { it.analysis?.findings.orEmpty() }
                        if (intelligence?.settings?.adaptiveEarlyStopping == true && job.failures.isEmpty() && records.size == job.pageIds.size && records.none { it.truncated } && records.none { page -> page.analysis?.comparisons.orEmpty().any { it.relation != "supports" } } && CrawlerEvidenceVerifier.conflicts(findings).isEmpty() && CrawlerEvidenceVerifier.enoughEvidence(job.query, findings, intelligence.settings.strategy)) {
                            store.update(job.id) { requireNotNull(it).copy(state = "COMPLETED", notice = "Source coverage goal reached; lexical coverage is not a truth assessment.") }
                            break
                        }
                        val failures = job.failures.takeLast(4).size
                        val configuredWorkers = minOf(job.acquisitionWorkers, intelligence?.settings?.acquisitionWorkers ?: job.acquisitionWorkers, effectiveWorkers(job.mode), effort?.parallelism ?: job.acquisitionWorkers)
                        val runtime = Runtime.getRuntime()
                        val lowMemory = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory()) < 32L * 1024 * 1024
                        val workerLimit = if (lowMemory) 1 else (configuredWorkers - failures).coerceAtLeast(1)
                        val next = job.frontier.filter { it.url !in job.visited }.sortedByDescending { target -> CrawlerEvidenceVerifier.queryTerms(job.query).count { target.url.contains(it, true) } }.take(minOf(workerLimit, job.maxPages - job.visited.size))
                        if (next.isEmpty()) break
                        store.update(job.id) { requireNotNull(it).copy(inFlight = next.map { target -> target.url }.toSet(), intelligence = requireNotNull(it).intelligence.copy(acquisitionActive = next.size, inferenceActive = CrawlerResourcePool.inferenceActive)) }
                        coroutineScope { next.mapIndexed { index, target -> async { acquire(job, target, "$callId:${job.visited.size + index}", cancelled) } }.awaitAll() }
                    }
                    true
                } == true
            } catch (cancelledError: CancellationException) {
                if (!cancelled.get() && original.id !in pauses) throw cancelledError else false
            }
            refreshProgress(original.id)
            val saved = requireNotNull(store.read(original.id))
            val knownPartial = mutableSetOf<String>()
            val knownMissing = mutableSetOf<String>()
            for (sourceId in saved.pageIds) {
                val page = store.page(scope, sourceId)
                if (page == null) {
                    knownMissing += sourceId
                } else if (page.truncated) {
                    knownPartial += sourceId
                }
            }
            return store.update(original.id) { current ->
                val job = requireNotNull(current)
                val terminal = job.frontier.none { it.url !in job.visited } || job.visited.size >= job.maxPages
                val partialSources = job.partialSourceIds + knownPartial
                job.copy(
                    partialSourceIds = partialSources,
                    missingSourceIds = knownMissing,
                    state = when {
                        cancelled.get() || job.state == "CANCELLED" -> "CANCELLED"
                        original.id in pauses -> "PAUSED"
                        job.pendingAnalysis.isNotEmpty() -> "PAUSED"
                        job.state == "COMPLETED" && partialSources.isEmpty() && knownMissing.isEmpty() && job.failures.isEmpty() -> "COMPLETED"
                        job.state == "COMPLETED" -> "PARTIAL"
                        terminal && job.failures.isEmpty() && partialSources.isEmpty() && knownMissing.isEmpty() -> "COMPLETED"
                        terminal -> "PARTIAL"
                        else -> "PAUSED"
                    },
                    inFlight = emptySet(),
                    intelligence = job.intelligence.copy(acquisitionActive = 0, inferenceActive = 0),
                    notice = when {
                        original.id in pauses -> "Paused; acquired sources and original inference identities retained"
                        job.pendingAnalysis.isNotEmpty() -> "Gateway inference is awaiting reconciliation; resume checks the original operations"
                        !finished -> "Time slice finished; resume to continue from committed pages"
                        !allowedSnapshot(job) -> "Permission or selection changed"
                        knownMissing.isNotEmpty() && terminal -> "Some committed source records are missing or corrupt; complete retrieval cannot be verified."
                        partialSources.isNotEmpty() && terminal -> "Some sources contain partial text; retained evidence does not establish complete retrieval."
                        else -> job.notice
                    }
                )
            }
        } finally {
            withContext(NonCancellable) {
                if (store.read(original.id) != null) store.update(original.id) { requireNotNull(it).let { job -> if (job.state == "RUNNING") job.copy(state = "PAUSED", inFlight = emptySet(), intelligence = job.intelligence.copy(acquisitionActive = 0, inferenceActive = 0), notice = "Interrupted; resume explicitly from committed evidence") else job } }
            }
            active.remove(original.id)
            cancellations.remove(original.id)
            workers.remove(original.id)
            pauses.remove(original.id)
        }
    }
    private fun effectiveWorkers(mode: String): Int = if (mode == "deep") acquisitionWorkers else minOf(acquisitionWorkers, 2)
    private fun processingPolicy(): String = if (acquisitionOnly) "acquisition-only:v1" else intelligence?.policyIdentity.orEmpty()
    private fun requireCurrentPolicy(job: CrawlJob) {
        require(job.engineIds == engines.map { it.id }) { "Selected readers changed; start a new job to use a different engine set" }
        require(job.intelligencePolicy == processingPolicy()) { "Crawler AI settings or processing owner changed; start a new job under the new policy" }
        require(job.acquisitionWorkers in 1..acquisitionWorkers && job.caching == caching && job.maxPages <= pageLimit && job.maxDepth <= depthLimit) { "Crawler limits changed; start a new job with the current settings" }
    }
    private fun allowedSnapshot(job: CrawlJob): Boolean = job.engineIds == engines.map { it.id }
    private suspend fun acquire(job: CrawlJob, target: CrawlTarget, callId: String, cancelled: AtomicBoolean) {
        var failure = "No selected crawler returned usable evidence"
        var deferredByCircuit = false
        var terminalStop = false
        check(allowed() && !cancelled.get()) { "Crawler permission revoked or job cancelled" }
        val reuse = caching && dev.chungjungsoo.gptmobile.data.agent.researchCaptureCachingAllowed() && intelligence?.settings?.caching != false
        val reusableEngines = if (reuse) engines.filter { it.cacheEnabled && it.allowed() }.mapTo(mutableSetOf()) { it.id } else emptySet()
        var page: CrawlPage? = if (reuse) store.cached(scope, target.url, engineIds = reusableEngines)?.takeIf { CrawlPolicy.inScope(it.finalUrl, job.hosts) != null && (it.engine == "native" || (it.metadata[CrawlerRemotePolicy.RECEIPT_KEY] as? JsonObject)?.get("assurance") == JsonPrimitive("REMOTE_PROVIDER_ATTESTED")) } else null
        val cacheHit = page != null
        if (page == null) {
            try {
                check(allowed() && !cancelled.get()) { "Crawler permission revoked or job cancelled" }
                val policy = CrawlerRequestPolicy(
                    job.hosts,
                    minOf(
                        job.acquisitionWorkers,
                        intelligence?.settings?.acquisitionWorkers ?: job.acquisitionWorkers,
                        effectiveWorkers(job.mode),
                        kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch]?.parallelism ?: job.acquisitionWorkers
                    ),
                    allowed = { allowed() && !cancelled.get() },
                    allowSeedCanonicalRedirect = target.depth == 0,
                    robots = { destination -> robots(destination, "$callId:robots") }
                )
                withContext(policy) {
                    policy.validate(target.url)
                    // Native stays first; rank only selected fallback readers using job-local observations.
                    val health = requireNotNull(store.read(job.id)).readerHealth
                    val order = rankCrawlerReaders(engines.map { it.id }, health).map { id -> engines.first { it.id == id } }
                    var failedBeforeRead = false
                    for (engine in order) {
                        check(allowed() && !cancelled.get()) { "Crawler permission revoked or job cancelled" }
                        CrawlerOriginCooldown.requireAvailable(target.url)
                        if ((health[engine.id]?.contractRejections ?: 0) > 0 && !engine.hasCompatibleContract(target.url)) {
                            store.update(job.id) { previous ->
                                val value = requireNotNull(previous)
                                val observed = requireNotNull(value.readerHealth[engine.id])
                                value.copy(readerHealth = value.readerHealth + (engine.id to observed.copy(contractSkips = observed.contractSkips + 1)))
                            }
                            failure = "${engine.name}: CRAWLER_POLICY_UNVERIFIED: selected adapter remains incompatible"
                            failedBeforeRead = true
                            continue
                        }
                        val circuitKey = crawlerCircuitKey(engine.id, target.url)
                        var skipped = false
                        var probeClaimed = false
                        store.update(job.id) { previous ->
                            val value = requireNotNull(previous)
                            val observed = value.readerHealth[engine.id] ?: CrawlerReaderHealth()
                            val circuit = value.readerCircuits[circuitKey]
                            val now = System.currentTimeMillis()
                            if (circuit?.blocked(now) == true) {
                                skipped = true
                                value.copy(readerHealth = value.readerHealth + (engine.id to observed.copy(circuitSkips = observed.circuitSkips + 1)))
                            } else {
                                probeClaimed = circuit != null && circuit.consecutiveFailures >= 2
                                value.copy(
                                    readerAttempts = value.readerAttempts + 1,
                                    readerHealth = value.readerHealth + (engine.id to observed.copy(attempts = observed.attempts + 1)),
                                    readerCircuits = if (probeClaimed && circuit != null) value.readerCircuits + (circuitKey to circuit.admit(now)) else value.readerCircuits
                                )
                            }
                        }
                        if (skipped) {
                            deferredByCircuit = true
                            failedBeforeRead = true
                            failure = "${engine.name}: transient reader circuit cooling down"
                            continue
                        }
                        val retrieved = try {
                            engine.read("$callId:${engine.id.take(32)}", target.url)
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (error: Exception) {
                            failure = "${engine.name}: ${error.message.orEmpty().take(200)}"
                            val stop = crawlerStopsFallback(error)
                            val transient = crawlerTransientFailure(error)
                            store.update(job.id) { previous ->
                                val value = requireNotNull(previous)
                                val observed = requireNotNull(value.readerHealth[engine.id])
                                val settled = when {
                                    stop -> observed.copy(policyStops = observed.policyStops + 1)
                                    error is CrawlerAdapterContractRejected -> observed.copy(contractRejections = observed.contractRejections + 1)
                                    else -> observed.copy(failed = observed.failed + 1, transientFailures = observed.transientFailures + if (transient) 1 else 0)
                                }
                                val circuit = value.readerCircuits[circuitKey]
                                val circuits = when {
                                    transient -> value.readerCircuits + (circuitKey to (circuit ?: CrawlerReaderCircuit()).failed(System.currentTimeMillis()))
                                    probeClaimed && circuit != null -> value.readerCircuits + (circuitKey to circuit.neutral())
                                    else -> value.readerCircuits
                                }
                                value.copy(readerHealth = value.readerHealth + (engine.id to settled), readerCircuits = circuits)
                            }
                            if (stop) {
                                terminalStop = true
                                break
                            }
                            failedBeforeRead = true
                            continue
                        }
                        store.update(job.id) { previous ->
                            val value = requireNotNull(previous)
                            val observed = requireNotNull(value.readerHealth[engine.id])
                            val settled = if (retrieved.truncated) observed.copy(partial = observed.partial + 1) else observed.copy(complete = observed.complete + 1)
                            value.copy(
                                readerHealth = value.readerHealth + (engine.id to settled),
                                recoveredReads = value.recoveredReads + if (failedBeforeRead && !retrieved.truncated) 1 else 0,
                                readerCircuits = value.readerCircuits - circuitKey
                            )
                        }
                        page = retrieved
                        break
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                failure = error.message.orEmpty().take(240)
                terminalStop = terminalStop || crawlerStopsFallback(error)
            }
        }
        check(allowed() && !cancelled.get()) { "Crawler permission changed before evidence commit" }
        val captured = page?.takeIf { engines.firstOrNull { engine -> engine.id == it.engine }?.allowed() == true }?.let {
            // Findings belong to this job; a later query may reuse the capture but must not rewrite this record.
            it.copy(sourceId = crawlHash("crawler-job-evidence:v1:${job.id}:${it.captureId}"), analysis = null)
        }
        withContext(NonCancellable) {
            store.commitPage(job.id, captured) { previous ->
                if (previous.state == "CANCELLED" || cancelled.get()) {
                    previous
                } else if (captured == null && failure.contains("BUDGET_EXHAUSTED")) {
                    previous.copy(state = "PAUSED", inFlight = previous.inFlight - target.url, notice = "Reader budget exhausted; committed evidence retained")
                } else if (captured == null && deferredByCircuit && !terminalStop) {
                    previous.copy(state = "PAUSED", inFlight = previous.inFlight - target.url, notice = "Transient reader circuit cooling down; resume after its retry window. Committed evidence retained.")
                } else {
                    val capturedHosts = previous.hosts + listOfNotNull(captured?.finalUrl?.let { URI(it).host })
                    val links = if (previous.mode == "deep" && target.depth < previous.maxDepth) captured?.links.orEmpty().mapNotNull { CrawlPolicy.inScope(it, capturedHosts) }.filter { it !in previous.visited }.map { CrawlTarget(it, target.depth + 1) } else emptyList()
                    previous.copy(
                        hosts = capturedHosts,
                        visited = previous.visited + target.url,
                        inFlight = previous.inFlight - target.url,
                        pageIds = (previous.pageIds + listOfNotNull(captured?.sourceId)).distinct(),
                        partialSourceIds = previous.partialSourceIds + listOfNotNull(captured?.takeIf(CrawlPage::truncated)?.sourceId),
                        failures = if (captured == null) (previous.failures + CrawlFailure(target.url, "selected readers", failure, CrawlerOriginCooldown.deadline(target.url))).takeLast(100) else previous.failures,
                        frontier = (previous.frontier + links).distinctBy { it.url }.take(500),
                        pendingAnalysis = if (captured != null && intelligence != null) previous.pendingAnalysis + captured.sourceId else previous.pendingAnalysis,
                        intelligence = previous.intelligence.copy(cacheHits = previous.intelligence.cacheHits + if (cacheHit && captured != null) 1 else 0),
                        cacheHits = previous.cacheHits + if (cacheHit && captured != null) 1 else 0,
                        retainedBytes = previous.retainedBytes + if (captured != null && captured.sourceId !in previous.pageIds) captured.content.toByteArray(Charsets.UTF_8).size else 0
                    )
                }
            }
        }
        if (captured != null && intelligence != null && allowed() && !cancelled.get()) {
            store.update(job.id) { requireNotNull(it).copy(intelligence = requireNotNull(it).intelligence.copy(acquisitionActive = CrawlerResourcePool.acquisitionActive, inferenceActive = minOf(2, CrawlerResourcePool.inferenceActive + 1))) }
            finishAnalysis(job, intelligence.process(captured, job.query), cancelled)
        }
    }
    private suspend fun finishAnalysis(job: CrawlJob, page: CrawlPage, cancelled: AtomicBoolean) {
        if (!allowed() || cancelled.get()) return
        store.commitPage(job.id, page) { previous ->
            if (previous.state == "CANCELLED" || cancelled.get()) {
                previous
            } else {
                previous.copy(
                    pendingAnalysis = if (page.analysis?.method == "INFERENCE_PENDING") previous.pendingAnalysis + page.sourceId else previous.pendingAnalysis - page.sourceId,
                    intelligence = previous.intelligence.copy(notice = page.analysis?.notice.orEmpty())
                )
            }
        }
        refreshProgress(job.id)
    }
    private suspend fun refreshProgress(id: String) {
        val current = store.read(id) ?: return
        val analyses = current.pageIds.mapNotNull { store.page(scope, it)?.analysis }
        val findings = analyses.flatMap { it.findings }
        store.update(id) { previous ->
            val job = requireNotNull(previous)
            val rootRunId = crawlHash("${job.scope.profileUid}:${job.scope.turnId}")
            val receipts = (job.intelligence.cloudReceipts + analyses.mapNotNull { it.cloudReceipt })
                .filter { it.rootRunId == rootRunId && it.ledgerScope.isNotBlank() && it.accountingRevision > 0 }
                .groupBy { it.ledgerScope }.values.map { ledger -> ledger.maxBy { it.accountingRevision } }
            val versionedUsage = receipts.isNotEmpty()
            job.copy(
                intelligence = job.intelligence.copy(
                    acquisitionActive = CrawlerResourcePool.acquisitionActive,
                    inferenceActive = CrawlerResourcePool.inferenceActive,
                    relevantPages = analyses.count { it.relevant },
                    verifiedFindings = findings.count { it.verification == "PASSAGE_MATCH" },
                    pendingReview = findings.count { it.verification != "PASSAGE_MATCH" } + job.pendingAnalysis.size + analyses.sumOf { analysis -> analysis.comparisons.count { it.relation != "supports" } },
                    spentCloudMicros = if (versionedUsage) receipts.sumOf { it.spentCloudMicros } else job.intelligence.spentCloudMicros,
                    reservedCloudMicros = if (versionedUsage) receipts.sumOf { it.reservedCloudMicros } else job.intelligence.reservedCloudMicros,
                    cloudUsageKnown = job.pendingAnalysis.isEmpty() && if (versionedUsage) receipts.all { it.cloudUsageKnown } else job.intelligence.cloudUsageKnown && analyses.all { it.cloudUsageKnown && it.spentCloudMicros == 0L && it.reservedCloudMicros == 0L },
                    cloudReceipts = receipts,
                    diagnostics = (CrawlerEvidenceVerifier.conflicts(findings) + analyses.flatMap { it.comparisons }.filter { it.relation != "supports" }.map { "Model comparison (${it.relation}): ${it.leftUrl} / ${it.rightUrl}: ${it.rationale}" } + analyses.map { it.notice }.filter(String::isNotBlank)).distinct().takeLast(12)
                )
            )
        }
    }
    private suspend fun robots(url: String, callId: String): Boolean {
        val uri = URI(url)
        val origin = "${uri.scheme}://${uri.rawAuthority}"
        val key = "${scope.evidenceScope}:$origin"
        val policy = robotsLocks[(key.hashCode() and Int.MAX_VALUE) % robotsLocks.size].withLock {
            check(allowed()) { "Crawler permission changed" }
            CrawlerOriginCooldown.requireAvailable(url)
            val now = System.currentTimeMillis()
            val saved = synchronized(robotsCache) { robotsCache[key]?.takeIf { now >= it.first && now - it.first < 300_000 } }
            saved?.second ?: run {
                val acquisition = CrawlerRobotsRequest("$origin/robots.txt")
                val result = withContext(acquisition) {
                    robotsReader.execute(callId, buildJsonObject { put("url", acquisition.url) })
                }
                check(allowed()) { "Crawler permission changed" }
                if (result.isError) {
                    if (result.errorCode == "PAGE_EFFORT_EXHAUSTED") error("BUDGET_EXHAUSTED:PAGE_EFFORT_EXHAUSTED")
                    if (result.combinedWorkBudgetExhausted || result.toolCallBudgetExhausted || result.outputBudgetExhausted || result.errorCode?.contains("BUDGET_EXHAUSTED") == true) error("BUDGET_EXHAUSTED")
                    val status = ((result.executionReceipt?.get("sourceHttpStatus") ?: result.executionReceipt?.get("httpStatus")) as? JsonPrimitive)?.intOrNull
                    if (status !in setOf(404, 410)) return false
                    CrawlPolicy.parseRobots(byteArrayOf())
                } else {
                    // Success text is only a receipt; a display excerpt cannot authorize acquisition.
                    acquisition.policy ?: return false
                }
            }.also {
                synchronized(robotsCache) {
                    // A complete policy is much larger than a model excerpt; cap aggregate cache memory.
                    if (it.estimatedBytes <= MAX_ROBOTS_CACHE_BYTES) {
                        robotsCache.remove(key)
                        while (robotsCache.isNotEmpty() && (robotsCache.size >= 64 || robotsCache.values.sumOf { entry -> entry.second.estimatedBytes } + it.estimatedBytes > MAX_ROBOTS_CACHE_BYTES)) robotsCache.remove(robotsCache.keys.first())
                        robotsCache[key] = System.currentTimeMillis() to it
                    }
                }
            }
        }
        return policy.allows(url)
    }
    private fun result(job: CrawlJob, pages: List<CrawlPage>, nextCursor: Int?, full: Boolean): JsonObject = buildJsonObject {
        put("jobId", job.id)
        put("state", job.state)
        put("visitedPages", job.gateway?.attemptedPages ?: job.visited.size)
        job.gateway?.let { progress ->
            put("route", "gateway")
            put("level", progress.level)
            put("uniqueSources", progress.uniqueSources)
            put("maxSources", progress.maxSources)
            put("physicalRequests", progress.physicalRequests)
            put("downloadedBytes", progress.downloadedBytes)
            put("providerReservedMicrousd", progress.providerReservedMicrousd)
            put("providerCostUnknown", progress.providerCostUnknown)
            put("readerReservedMicrousd", progress.readerReservedMicrousd)
            put("retryCount", progress.retryCount)
            put("searchRequests", progress.searchRequests)
        }
        put("capturedPages", job.pageIds.size)
        put("maxPages", job.maxPages)
        put("acquisitionWorkers", job.acquisitionWorkers)
        put("readerAttempts", job.readerAttempts)
        put("recoveredReads", job.recoveredReads)
        put("partialSources", job.partialSourceIds.size)
        put("missingSources", job.missingSourceIds.size)
        if (full) put("missingSourceIds", JsonArray(job.missingSourceIds.map(::JsonPrimitive)))
        put("contractSkips", job.readerHealth.values.sumOf { it.contractSkips })
        put("circuitSkips", job.readerHealth.values.sumOf { it.circuitSkips })
        put("transientFailures", job.readerHealth.values.sumOf { it.transientFailures })
        val now = System.currentTimeMillis()
        val deadlines = job.readerCircuits.values.map { maxOf(it.retryAtMillis, it.probeUntilMillis) }.filter { it > now }
        put("openReaderCircuits", deadlines.size)
        deadlines.minOrNull()?.let { put("nextReaderRetryAtMillis", it) }
        if (full) put("readerHealth", Json.parseToJsonElement(Json.encodeToString(job.readerHealth)))
        put("cacheHits", job.cacheHits)
        put("retainedBytes", job.retainedBytes)
        put("pendingPages", job.frontier.count { it.url !in job.visited })
        put("notice", job.notice)
        put("query", job.query)
        put("intelligence", Json.parseToJsonElement(Json.encodeToString(job.intelligence)))
        put("verificationMeaning", "PASSAGE_MATCH verifies retained source support, not the truth of a source assertion. Model conclusions and potential disagreements require review.")
        put(
            "results",
            JsonArray(
                pages.map { page ->
                    buildJsonObject {
                        put("citationMetadata", JsonObject(page.metadata + job.gateway?.receipts?.get(page.sourceId).orEmpty()))
                        put("sourceId", page.sourceId)
                        put("captureId", page.captureId)
                        put("contentHash", page.contentHash)
                        put("url", page.url)
                        put("finalUrl", page.finalUrl)
                        put("title", page.title)
                        put("content", if (full) page.content else page.content.take(2400))
                        page.analysis?.let { analysis ->
                            put("findings", Json.parseToJsonElement(Json.encodeToString(analysis.findings)))
                            put("analysisMethod", analysis.method)
                            put("analysisNotice", analysis.notice)
                            put("comparisons", Json.parseToJsonElement(Json.encodeToString(analysis.comparisons)))
                            if (!full && analysis.findings.isNotEmpty()) put("content", analysis.findings.joinToString("\n") { finding -> "[${finding.sourceId}] ${finding.claim}" }.take(8000))
                        }
                        put("reader", page.engine)
                        put("retrievedAt", page.retrievedAt)
                        page.httpCache?.let { put("httpCache", it) }
                        put("truncated", page.truncated || !full && page.content.length > 2400)
                        put("links", JsonArray(page.links.map(::JsonPrimitive)))
                    }
                }
            )
        )
        put("failures", Json.parseToJsonElement(Json.encodeToString(job.failures)))
        nextCursor?.let { put("nextCursor", it) }
        put("evidenceOutcome", if (job.state == "COMPLETED") "SUCCESS" else "PARTIAL")
    }
    companion object {
        private val creationLocks = Array(64) { Mutex() }
        private val active = ConcurrentHashMap.newKeySet<String>()
        private val pauses = ConcurrentHashMap.newKeySet<String>()
        private val workers = ConcurrentHashMap<String, kotlinx.coroutines.Job>()
        fun stop(id: String) {
            cancellations[id]?.set(true)
            workers[id]?.cancel()
        }
        suspend fun pause(store: CrawlStore, id: String): CrawlJob {
            val previous = requireNotNull(store.read(id))
            if (previous.state in setOf("CANCELLED", "COMPLETED", "PARTIAL")) return previous
            if (id in active) pauses.add(id)
            val job = store.update(id) {
                val current = requireNotNull(it)
                if (current.state in setOf("CANCELLED", "COMPLETED", "PARTIAL")) current else current.copy(state = "PAUSED", inFlight = emptySet(), intelligence = current.intelligence.copy(acquisitionActive = 0, inferenceActive = 0), notice = "Paused; committed sources retained")
            }
            workers[id]?.cancel()
            return job
        }
        suspend fun cancel(store: CrawlStore, id: String): CrawlJob {
            cancellations[id]?.set(true)
            val job = store.update(id) { requireNotNull(it).copy(state = "CANCELLED", inFlight = emptySet(), notice = "Cancelled; committed evidence retained") }
            workers[id]?.cancel()
            return job
        }
        fun isRunning(id: String): Boolean = id in active
        private val cancellations = ConcurrentHashMap<String, AtomicBoolean>()
        private const val MAX_ROBOTS_CACHE_BYTES = 8 * 1024 * 1024
        private val robotsCache = LinkedHashMap<String, Pair<Long, CrawlPolicy.RobotsPolicy>>()
        private val robotsLocks = Array(64) { Mutex() }
    }
}
