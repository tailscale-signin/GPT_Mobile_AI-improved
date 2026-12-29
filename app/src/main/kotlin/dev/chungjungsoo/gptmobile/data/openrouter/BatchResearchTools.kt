package dev.chungjungsoo.gptmobile.data.openrouter

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ResearchAcquisitionContext
import dev.chungjungsoo.gptmobile.data.agent.ResearchBudget
import dev.chungjungsoo.gptmobile.data.agent.ResearchRunLedger
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.AcademicRunBudget
import dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch
import dev.chungjungsoo.gptmobile.data.agent.tool.AppOwnsPageEnrichment
import dev.chungjungsoo.gptmobile.data.agent.tool.ConfiguredPluginTool
import dev.chungjungsoo.gptmobile.data.agent.tool.DeepResearchTool
import dev.chungjungsoo.gptmobile.data.agent.tool.ReadUrlTool
import dev.chungjungsoo.gptmobile.data.agent.tool.WebSearchProvider
import dev.chungjungsoo.gptmobile.data.agent.tool.WebSearchProviderConfig
import dev.chungjungsoo.gptmobile.data.agent.tool.WebSearchTool
import dev.chungjungsoo.gptmobile.data.agent.tool.WebTurnRules
import dev.chungjungsoo.gptmobile.data.crawl.CrawlEngine
import dev.chungjungsoo.gptmobile.data.crawl.CrawlPolicy
import dev.chungjungsoo.gptmobile.data.crawl.CrawlerRequestPolicy
import dev.chungjungsoo.gptmobile.data.crawl.CrawlerRobotsRequest
import dev.chungjungsoo.gptmobile.data.crawl.sameCrawlerAccessAs
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.PluginExecutionSettings
import dev.chungjungsoo.gptmobile.data.model.ResearchContentScope
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.WebSearchMode
import dev.chungjungsoo.gptmobile.data.model.WebSearchOptions
import dev.chungjungsoo.gptmobile.data.model.academicUnlockReason
import dev.chungjungsoo.gptmobile.data.model.crawlerIntelligenceFor
import dev.chungjungsoo.gptmobile.data.model.deviceLimited
import dev.chungjungsoo.gptmobile.data.model.effectiveResearchPlan
import dev.chungjungsoo.gptmobile.data.model.researchStartBlockReason
import dev.chungjungsoo.gptmobile.data.network.NetworkClient
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.repository.WebTurnBindings
import dev.chungjungsoo.gptmobile.data.research.SourceContentValidator
import dev.chungjungsoo.gptmobile.data.research.UniversalEvidenceMemory
import dev.chungjungsoo.gptmobile.data.research.academic.AcademicNativeClient
import dev.chungjungsoo.gptmobile.data.research.researchDomainAllowed
import dev.chungjungsoo.gptmobile.data.research.researchDomains
import dev.chungjungsoo.gptmobile.data.research.rows
import dev.chungjungsoo.gptmobile.data.research.text
import java.net.URI
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** A connection without an AI profile has only the public, app-wide reader and search grants. */
internal fun batchToolProfile(
    profiles: List<PlatformV2>,
    profileUid: String?,
    connectionUid: String?,
    recent: List<String>
): PlatformV2? {
    if (profileUid != null) return checkNotNull(profiles.singleOrNull { it.uid == profileUid }) { "Research profile is unavailable." }
    require(!connectionUid.isNullOrBlank()) { "Choose a Batch connection." }
    val linked = profiles.filter { it.providerConnectionUid == connectionUid }
    if (linked.isEmpty()) return null
    val enabled = linked.filter { it.enabled }
    return checkNotNull(enabled.singleOrNull() ?: enabled.singleOrNull { it.uid in recent }) {
        "Choose a research profile for this connection."
    }
}

/** Resolve only the built-in public transports. No model-controlled arguments, credentials or remote plugins. */
internal class BatchResearchTools @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val settings: SettingRepository,
    private val network: NetworkClient,
    private val academic: AcademicNativeClient
) {
    suspend fun open(
        profileUid: String?,
        runId: String,
        workers: Int,
        pageLimit: Int,
        selection: MultiSearchResearchSelection? = null,
        connectionUid: String? = null,
        config: ChatMcpToolConfig? = null,
        previous: ResearchRunLedger.State? = null
    ): BatchResearchSession = withContext(Dispatchers.IO) {
        PrivacyModeStore.requireUnprotectedTransport()
        val features = settings.getFeatureSettings()
        val profile = batchToolProfile(settings.fetchPlatformV2s(), profileUid, connectionUid, features.lastChatProfileUids)
        val access = BatchToolAccess(features, profile, config ?: ChatMcpToolConfig(), selection, pageLimit, workers)
        val search = WebSearchTool(
            WebSearchProviderConfig(WebSearchProvider.AUTO, "", "", safeSearch = access.plugin(ToolPluginId.WEB_SEARCH).searchSafeSearch),
            network
        )
        val reader = ReadUrlTool(documentContext = context)
        // The encrypted draft has a pending marker during transport. When workers settle, checkpoint
        // the ledger's reserved upper bounds, including byte/time chunks still ahead of live usage.
        val reserved = AtomicReference<ResearchRunLedger.State?>(previous)
        val ledger = ResearchRunLedger(runId, access.plan.limits) { reserved.set(it) }
        if (previous != null) ledger.restore(previous)
        val budget = ResearchBudget(1, ledger = ledger)
        val paperBudget = AcademicRunBudget(shared = budget, goalDriven = true)
        suspend fun current(): Boolean {
            PrivacyModeStore.requireUnprotectedTransport()
            if (!features.sameCrawlerAccessAs(settings.getFeatureSettings())) return false
            return batchToolProfile(settings.fetchPlatformV2s(), profileUid, connectionUid, features.lastChatProfileUids) == profile
        }

        val filters = access.rules(false)
        val paperOptions = access.plan.settings.copy(
            includeDomains = filters.include.joinToString(","),
            excludeDomains = filters.exclude.joinToString(",")
        )
        fun paper(operation: String) = DeepResearchTool(
            operation,
            academic,
            access.selection,
            paperOptions,
            permitted = { access.papersAllowed(operation) && current() },
            budget = paperBudget,
            runKey = runId,
            peerReviewedOnly = features.researchFeature.peerReviewedOnly,
            targetedCrawl = features.researchFeature.targetedCrawl
        )

        BatchNativeSession(
            access,
            runId,
            budget,
            access.options.deviceLimited(context),
            ConfiguredPluginTool(search, access.plugin(ToolPluginId.WEB_SEARCH)),
            ConfiguredPluginTool(reader, access.plugin(ToolPluginId.READ_URL)),
            ConfiguredPluginTool(paper("search_papers"), access.plugin(ToolPluginId.DEEP_RESEARCH)),
            ConfiguredPluginTool(paper("read_paper"), access.plugin(ToolPluginId.DEEP_RESEARCH)),
            reservedUsage = reserved::get,
            current = ::current
        )
    }
}

internal class BatchToolAccess(
    private val features: AppFeatureSettings,
    private val profile: PlatformV2?,
    private val config: ChatMcpToolConfig,
    reviewed: MultiSearchResearchSelection?,
    pageLimit: Int,
    workers: Int
) {
    private val uid = profile?.uid.orEmpty()
    private val inferredEffort = when {
        pageLimit <= 5 -> IntelligenceEffort.INSTANT
        pageLimit <= 10 -> IntelligenceEffort.FAST
        pageLimit <= 20 -> IntelligenceEffort.BALANCED
        pageLimit <= 40 -> IntelligenceEffort.DEEP
        pageLimit <= 75 -> IntelligenceEffort.PRO
        else -> IntelligenceEffort.ULTRA
    }
    val effort = (reviewed?.effortPreset ?: config.intelligenceEffort ?: inferredEffort).availableWhen(features.ultraIntelligenceEnabled)
    val selection = reviewed ?: MultiSearchResearchSelection().withEffortPreset(effort)
    val plan = effectiveResearchPlan(features, uid, selection)
    private val intelligence = reviewed?.let { it.intelligence ?: features.researchFeature.intelligence }
    private val behavior = features.profileBehavior[uid]
    val options = (config.webSearch ?: behavior?.webSearch ?: WebSearchOptions()).normalized()
    val reads = minOf(pageLimit, intelligence?.pageAttemptLimit ?: pageLimit)
    val parallelism = minOf(workers, intelligence?.acquisitionWorkers ?: workers, if (features.parallelSearch) workers else 1)
    val maxCalls = minOf(config.maxToolCalls ?: Int.MAX_VALUE, profile?.maxToolCalls ?: Int.MAX_VALUE)
    val timeout = minOf(
        (intelligence?.wallDeadlineSeconds ?: plan.settings.activeRunSeconds) * 1000L,
        plan.limits.maxActiveMillis ?: ResearchRunLedger.SAFETY_MILLIS
    )
    private val include = researchDomains(plan.settings.includeDomains)
    private val exclude = researchDomains(plan.settings.excludeDomains)

    init {
        require(pageLimit > 0 && workers > 0)
        check(features.openRouterBatchProcessing && !features.spendBudget.enforced) { "Batch is unavailable under current settings." }
        check(!config.allToolsDisabled && (config.maxTools ?: 1) > 0 && maxCalls > 0)
        check(profile == null || profile.enabled && !profile.disableRemoteTools && !profile.disableAllTools)
        check(config.github == null && config.voiceResponsePolicy == null)
        check(config.research == null || config.research == reviewed)
        if (reviewed != null) {
            check(profile != null)
            val blocker = researchStartBlockReason(reviewed, features, uid, true)
            check(blocker == null) { blocker.orEmpty() }
            check(reviewed.effortPreset != IntelligenceEffort.ULTRA || features.ultraIntelligenceEnabled)
        }
        check(options.validationError() == null) { "Review your source filters." }
        check(options.mode != WebSearchMode.OFF || reviewed?.scope == ResearchContentScope.PAPERS_ONLY) { "Web access is off." }
        check(features.isToolPluginEnabledForProfile(uid, ToolPluginId.WEB_ACCESS) && ToolPluginId.WEB_ACCESS !in config.disabledToolIds)
    }

    fun plugin(id: String) = (features.pluginExecution[id] ?: PluginExecutionSettings()).normalized()

    private fun enabled(id: String) = features.isToolPluginEnabledForProfile(uid, id) && config.isToolEnabled(id)

    fun webAllowed() = selection.scope != ResearchContentScope.PAPERS_ONLY &&
        options.mode != WebSearchMode.LINKS_ONLY &&
        enabled(ToolPluginId.WEB_SEARCH) &&
        options.avoidEngines.none { it.lowercase().removePrefix(":") in setOf("web_search", "auto", "builtin-duckduckgo", "duckduckgo", "duckduckgo html", "duckduckgo lite") }

    fun papersAllowed(operation: String) = profile != null &&
        options.mode != WebSearchMode.LINKS_ONLY &&
        enabled(ToolPluginId.DEEP_RESEARCH) &&
        config.isToolEnabled("deep_research_$operation") &&
        (selection.gatewayConnectionUid == null || selection.allowNativeFallback) &&
        academicUnlockReason(selection, features, uid, true) == null

    val canRead = selection.scope != ResearchContentScope.PAPERS_ONLY && enabled(ToolPluginId.READ_URL)
    val useCrawler = canRead &&
        enabled(ToolPluginId.CRAWLERS) &&
        config.isToolEnabled("crawler") &&
        plugin(ToolPluginId.CRAWLERS).crawlerNative &&
        ":read_url" in behavior?.crawlerToolIds.orEmpty()
    val crawlerLimits = features.crawlerIntelligenceFor(uid)

    fun rules(limited: Boolean): WebTurnRules {
        val links = config.webLinks.joinToString(" ")
        val original = WebTurnBindings.resolve(options, "", limited, links).rules
        val includes = when {
            include.isEmpty() -> original.include
            original.include.isEmpty() -> include
            else -> (include + original.include).distinct().filter { host ->
                include.any { host == it || host.endsWith(".$it") } && original.include.any { host == it || host.endsWith(".$it") }
            }.also { check(it.isNotEmpty()) { "The approved source filters do not overlap." } }
        }
        val excludes = (exclude + original.exclude).distinct()
        check(includes.size <= 20 && excludes.size <= 20) { "Reduce the number of research domains." }
        val recent = plan.settings.recencyDays.takeIf { it > 0 }?.let { LocalDate.now(original.zone).minusDays(it.toLong()) }
        return original.copy(
            include = includes,
            exclude = excludes,
            firstDate = listOfNotNull(original.firstDate, recent).maxOrNull(),
            publicQuery = options.query.takeIf { it.isNotBlank() }
        )
    }

    fun siteAllowed(url: String, rules: WebTurnRules): Boolean =
        rules.acceptsLink(url) && researchDomainAllowed(url, include, exclude)
}

/** Session-local URL bindings keep a paper read on the same identifier as its discovery. */
internal class BatchNativeSession(
    private val access: BatchToolAccess,
    private val runId: String,
    private val budget: ResearchBudget,
    limited: Boolean,
    private val searchTool: AgentTool,
    private val reader: AgentTool,
    private val paperSearch: AgentTool,
    private val paperRead: AgentTool,
    private val reservedUsage: () -> ResearchRunLedger.State? = { null },
    private val current: suspend () -> Boolean
) : BatchResearchSession {
    private val ledger = requireNotNull(budget.ledger)
    private val rules = access.rules(limited)
    private val width = if (limited) minOf(2, access.parallelism) else access.parallelism
    private val permits = Semaphore(width)
    private val policy = AdaptiveWebSearch(
        access.effort,
        ResearchRunLedger.SAFETY_REQUESTS.toInt(),
        access.reads,
        access.reads,
        access.timeout,
        searchAllowed = access.webAllowed(),
        pagesAllowed = access.canRead,
        rules = rules
    )
    private val papersByUrl = ConcurrentHashMap<String, String>()
    private val robotsLocks = Array(16) { Mutex() }
    private val robots = ConcurrentHashMap<String, Pair<Long, CrawlPolicy.RobotsPolicy>>()
    private val calls = AtomicInteger(ledger.snapshot().logical.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    private val reads = AtomicInteger()
    private val crawls = AtomicInteger()
    private val closed = AtomicBoolean()
    private val crawler = CrawlEngine("native", "Batch page reader", reader, allowed = ::allowed, cacheEnabled = false)
    private val started = System.nanoTime() / 1_000_000

    init {
        ledger.beginActive(started)
    }

    private suspend fun allowed() = !closed.get() && current() && ledger.tick(System.nanoTime() / 1_000_000)

    private suspend fun <T : Any> call(block: suspend (String) -> T): T = withContext(Dispatchers.IO) {
        permits.withPermit {
            check(allowed()) { "Batch tool access changed." }
            val index = calls.incrementAndGet()
            check(index <= access.maxCalls && ledger.charge(logical = 1)) { "Research tool limit reached." }
            val left = access.timeout - (System.nanoTime() / 1_000_000 - started)
            val timeout = minOf(left, access.plan.settings.pageTimeoutSeconds * 1000L)
            val result = withTimeoutOrNull(timeout) {
                withContext(policy + AppOwnsPageEnrichment() + ResearchAcquisitionContext(budget) { emptyList() }) {
                    block("batch-$runId-$index")
                }
            }
            check(allowed()) { "Batch tool access changed." }
            checkNotNull(result) { "Research source timed out." }
        }
    }

    override suspend fun search(query: String, papers: Boolean, limit: Int): List<BatchSource> {
        check(if (papers) access.papersAllowed("search_papers") else access.webAllowed()) { "Search is unavailable under the approved settings." }
        val term = rules.publicQuery ?: query.trim()
        require(limit > 0 && term.length in 1..500 && term.none { it.isISOControl() })
        check(!UniversalEvidenceMemory.sensitiveText(term)) { "Use a public search query without private details." }
        return call { id ->
            val args = buildJsonObject {
                put("query", term)
                put("maxResults", minOf(limit, if (papers) 50 else 10))
                if (papers) {
                    put("maxProviderCalls", minOf(width, if (access.effort.isProOrUltra) 5 else 3))
                    rules.firstDate?.let { put("fromYear", it.year) }
                    rules.lastDate?.let { put("toYear", it.year) }
                }
            }
            val payload = (if (papers) paperSearch else searchTool).payload(id, args)
            payload.rows(if (papers) "papers" else "results").asSequence().mapNotNull { row ->
                val url = safeLink(row.text(if (papers) "canonicalUrl" else "url")) ?: return@mapNotNull null
                if (!rules.acceptsDate(row.text(if (papers) "publicationDate" else "publishedDate"))) return@mapNotNull null
                val excerpt = if (papers) {
                    if (row["isRetracted"] == JsonPrimitive(true) || row.text("paperId").isBlank()) return@mapNotNull null
                    if (row.text("openAccessUrl").isNotBlank() && safeLink(row.text("openAccessUrl")) == null) return@mapNotNull null
                    val prior = papersByUrl.putIfAbsent(url, row.text("paperId"))
                    if (prior != null && prior != row.text("paperId")) return@mapNotNull null
                    row.text("abstract").take(1200)
                } else {
                    row.text("snippet").take(768)
                }
                BatchSource(url, row.text("title").take(256), excerpt)
            }.distinctBy { it.url }.take(limit).toList()
        }
    }

    override suspend fun read(url: String): String? {
        val link = safeLink(url) ?: return null
        val identifier = papersByUrl[link]
        if (identifier == null && !access.canRead) return null
        if (identifier != null && !access.papersAllowed("read_paper")) return null
        return call { id ->
            check(reads.incrementAndGet() <= access.reads) { "Research page limit reached." }
            if (identifier == null) {
                val page = readWeb(id, link)
                check(SourceContentValidator.validate(page, url = link).usable)
                page.take(access.plugin(ToolPluginId.READ_URL).maxOutputCharacters)
            } else {
                val payload = paperRead.payload(id, buildJsonObject { put("identifier", identifier) })
                val text = payload.text("text")
                val status = payload.text("retrievalStatus")
                check(status in setOf("read", "partially_read", "abstract_only"))
                check(payload.text("paperId") == identifier)
                check(SourceContentValidator.validate(text, abstractOnly = status == "abstract_only").usable)
                val qualifier = if (status == "abstract_only") "Abstract only. " else ""
                qualifier + text.take(access.plugin(ToolPluginId.DEEP_RESEARCH).maxOutputCharacters)
            }
        }
    }

    private suspend fun readWeb(id: String, url: String): String {
        if (access.useCrawler) check(crawls.incrementAndGet() <= access.crawlerLimits.maxPages) { "Crawler page limit reached." }
        val request = CrawlerRequestPolicy(
            setOf(URI(url).host),
            minOf(width, access.crawlerLimits.acquisitionWorkers),
            allowed = ::allowed,
            allowSeedCanonicalRedirect = true,
            robots = { destination -> robotsAllowed(id, destination) }
        )
        return withContext(request) {
            if (access.useCrawler) {
                val page = crawler.read(id, url)
                check(safeLink(page.finalUrl) != null)
                page.content
            } else {
                // Regular research may read a discovered link with the Page Reader alone.
                val result = reader.payload(id, buildJsonObject { put("url", url) })
                check(safeLink(result.text("url")) != null)
                result.text("content")
            }
        }
    }

    private suspend fun robotsAllowed(id: String, url: String): Boolean {
        val uri = URI(url)
        val origin = uri.scheme + "://" + uri.rawAuthority
        return robotsLocks[(origin.hashCode() and Int.MAX_VALUE) % robotsLocks.size].withLock {
            val now = System.nanoTime() / 1_000_000
            val cached = robots[origin]?.takeIf { now - it.first in 0L until 300_000L }
            if (cached != null) return@withLock cached.second.allows(url)
            val capture = CrawlerRobotsRequest("$origin/robots.txt")
            val result = withContext(capture) { reader.execute("$id-robots", buildJsonObject { put("url", capture.url) }) }
            val parsed = if (result.isError) {
                val status = ((result.executionReceipt?.get("sourceHttpStatus") ?: result.executionReceipt?.get("httpStatus")) as? JsonPrimitive)?.intOrNull
                if (status !in setOf(404, 410)) return@withLock false
                CrawlPolicy.parseRobots(byteArrayOf())
            } else {
                capture.policy ?: return@withLock false
            }
            if (robots.size < 32 && parsed.estimatedBytes <= 64 * 1024) robots[origin] = now to parsed
            parsed.allows(url)
        }
    }

    private suspend fun AgentTool.payload(id: String, args: JsonObject): JsonObject {
        val result = execute(id, args)
        check(!result.isError && !result.toolCallBudgetExhausted && !result.outputBudgetExhausted && !result.combinedWorkBudgetExhausted) {
            "The source did not return an authorized result."
        }
        val payload = (result.retainedContent ?: result.content) as? ToolResultContent.Json
        return payload?.value as? JsonObject ?: error("Unsupported source response.")
    }

    private fun safeLink(raw: String): String? {
        val url = runCatching { CrawlPolicy.url(raw) }.getOrNull() ?: return null
        return url.takeIf { access.siteAllowed(it, rules) && !sensitiveUrl.containsMatchIn(it) }
    }

    override fun usage(): ResearchRunLedger.State {
        ledger.tick(System.nanoTime() / 1_000_000)
        return reservedUsage() ?: ledger.snapshot()
    }

    override fun mayReuse(url: String, papers: Boolean, page: Boolean): Boolean {
        if (closed.get() || safeLink(url) == null) return false
        if (papers) return access.papersAllowed(if (page) "read_paper" else "search_papers")
        return if (page) access.canRead else access.webAllowed()
    }

    override suspend fun close() {
        if (closed.compareAndSet(false, true)) {
            ledger.endActive(System.nanoTime() / 1_000_000)
            papersByUrl.clear()
            robots.clear()
        }
    }

    companion object {
        private val sensitiveUrl = Regex("""(?i)[?&](?:token|auth|authorization|api[_-]?key|access_token|password|sig|signature|x-amz-[^=]+)=""")
    }
}
