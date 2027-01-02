package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolCapability
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import java.net.URI
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** Applied at the dispatch boundary, independently of provider tool-calling support. */
internal class AdaptiveWebSearch(
    val effort: IntelligenceEffort,
    val dispatches: Int,
    val pages: Int,
    val sources: Int,
    val timeoutMillis: Long,
    val searchAllowed: Boolean = true,
    val acquisitionTimeoutMillis: Long = timeoutMillis,
    val pagesAllowed: Boolean = searchAllowed,
    val rules: WebTurnRules = WebTurnRules(),
    private val nanoTime: () -> Long = System::nanoTime
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<AdaptiveWebSearch> {
        fun forEffort(
            effort: IntelligenceEffort?,
            searchAllowed: Boolean = true,
            answerDetail: dev.chungjungsoo.gptmobile.data.agent.ResponseDetail? = null,
            pagesAllowed: Boolean = searchAllowed,
            rules: WebTurnRules = WebTurnRules()
        ): AdaptiveWebSearch? = effort?.let {
            val budget = if (rules.conserve && it.rank > IntelligenceEffort.FAST.rank) IntelligenceEffort.FAST.budget else it.budget
            AdaptiveWebSearch(it, budget.searches, budget.pages, budget.results, budget.searchMillis, searchAllowed, acquisitionTimeoutMillis = budget.acquisitionMillis, pagesAllowed = pagesAllowed, rules = rules)
                .apply { this.answerDetail = answerDetail }
        }
    }

    /** The accepted answer length. It shapes the final text and never reduces acquisition. */
    @Volatile var answerDetail: dev.chungjungsoo.gptmobile.data.agent.ResponseDetail? = null
        private set

    @Volatile var temperatureObservation: CurrentTemperature.Observation? = null

    val parallelism = minOf(effort.budget.parallelism, if (rules.conserve) 2 else Int.MAX_VALUE)
    val enginePermits = kotlinx.coroutines.sync.Semaphore(parallelism)

    // Only the admitted page-read scheduler may use the second Instant slot.
    // Search engines and other effort levels retain their existing concurrency.
    val pageParallelism = if (effort == IntelligenceEffort.INSTANT && !rules.conserve) 2 else parallelism
    val pagePermits = kotlinx.coroutines.sync.Semaphore(pageParallelism)

    /** One overlapping backup for a slow Instant search; it still spends the search allowance. */
    val backupPermits = kotlinx.coroutines.sync.Semaphore(1)

    @Volatile private var acceptedContext: Int? = null

    @Volatile private var acceptedOutput: Int? = null

    @Volatile private var acceptedTools: Int? = null

    @Volatile private var serializedOutput: Int? = null

    @Volatile private var requestedEffort: IntelligenceEffort? = null

    @Volatile private var sentReasoning: Boolean? = null

    @Volatile private var acknowledged: String? = null

    fun accepted(context: Int, output: Int, tools: Int) {
        acceptedContext = context
        acceptedOutput = output
        acceptedTools = tools
    }

    fun configured(output: Int?, requested: IntelligenceEffort?, sent: Boolean?) {
        serializedOutput = output
        acknowledged = null
        observedControl(requested, sent)
    }

    // Streaming adapters deliver control evidence after the output envelope.
    fun observedControl(requested: IntelligenceEffort?, sent: Boolean?) {
        requestedEffort = requested
        sentReasoning = sent
    }

    fun acknowledged(value: String?) {
        if (value in setOf("none", "minimal", "low", "medium", "high", "xhigh", "max", "ultra")) acknowledged = value
    }

    private val queries = AtomicInteger()
    private val evaluations = AtomicInteger()
    private val preflightSkips = AtomicInteger()
    private val transports = AtomicInteger()
    private val unknown = AtomicInteger()
    fun query() {
        queries.incrementAndGet()
    }
    fun evaluated() {
        evaluations.incrementAndGet()
    }
    fun skipped() {
        preflightSkips.incrementAndGet()
    }
    fun transport() {
        transports.incrementAndGet()
    }
    fun uncertain() {
        unknown.incrementAndGet()
    }
    fun releaseUnused() {
        check(engineAttempts.decrementAndGet() >= 0)
    }
    private val engineAttempts = AtomicInteger()
    private val pageAttempts = AtomicInteger()
    private val reusedEvidence = AtomicInteger()
    val startedNanos = nanoTime()
    private var acquisitionStartedNanos: Long? = null

    /** Cache and preparation time do not start the one physical acquisition clock. */
    @Synchronized
    fun remainingAcquisitionMillis(start: Boolean = true): Long {
        val now = nanoTime()
        val allowance = acquisitionTimeoutMillis.coerceIn(0, 300_000)
        val acquiredAt = acquisitionStartedNanos ?: if (start) {
            now.also { acquisitionStartedNanos = it }
        } else {
            return allowance
        }
        val elapsed = (now - acquiredAt).coerceAtLeast(0)
        return (allowance * 1_000_000L - elapsed).coerceAtLeast(0) / 1_000_000L
    }

    val usedSearches: Int get() = engineAttempts.get()
    val usedPages: Int get() = pageAttempts.get()
    val cacheHits: Int get() = reusedEvidence.get()
    val answeredFromCache = AtomicBoolean(false)
    private val avoidedEngineAttempts = AtomicInteger()

    @Volatile private var effectiveEngineLimit: Int? = null

    @Volatile private var effectivePageLimit: Int? = null

    @Volatile private var sourceHealth: List<dev.chungjungsoo.gptmobile.data.diagnostics.SearchSourceHealth> = emptyList()

    @Volatile private var blockedSearchUntil = 0L
    val searchCoolingDown: Boolean get() = blockedSearchUntil > System.currentTimeMillis()

    /** A single full search and a parallel topic wave have the same evidence boundary:
     * one challenged sibling cannot pause a search facade that returned useful results. */
    fun observedSearch(result: AgentToolResult, payload: JsonObject?) =
        observedSearchWave(listOf(result to payload))

    @Synchronized
    fun observedSearchWave(results: List<Pair<AgentToolResult, JsonObject?>>) {
        if (results.isEmpty()) return
        val now = System.currentTimeMillis()
        val deadlines = results.map { (result, _) ->
            if (result.errorCode in setOf("CHALLENGE", "PROVIDER_COOLDOWN", "RATE_LIMITED") &&
                SearchAllowanceFinalization.pauseAggregate(listOf(result))
            ) {
                (result.executionReceipt?.get("cooldownUntil") as? JsonPrimitive)?.content?.toLongOrNull()?.takeIf { it > now }
            } else {
                null
            }
        }
        if (deadlines.all { it == null } &&
            results.all { (result, _) -> result.errorCode == "PROVIDER_COOLDOWN" && result.executionReceipt?.get("cooldownUntil") == null } &&
            SearchAllowanceFinalization.pauseAggregate(results.map { it.first })
        ) {
            // A preflight refusal may omit the upstream expiry. Suppress repeat
            // recovery only in this accepted turn, without inventing a retry date.
            blockedSearchUntil = Long.MAX_VALUE
        } else if (deadlines.all { it != null }) {
            blockedSearchUntil = deadlines.filterNotNull().minOrNull() ?: 0L
        } else if (results.any { (result, _) -> !result.isError && result.dispatched && !result.sharedResult }) {
            // A real success disproves a facade-wide pause; a cached reply does not.
            blockedSearchUntil = 0L
        }
        val health = mutableListOf<dev.chungjungsoo.gptmobile.data.diagnostics.SearchSourceHealth>()
        results.forEachIndexed { index, (_, payload) ->
            health += sourceHealthFor(payload, deadlines[index], health.size).orEmpty()
        }
        if (results.any { (_, payload) -> payload?.get("engines") is kotlinx.serialization.json.JsonArray }) {
            sourceHealth = health.take(32)
        }
    }

    fun observedSources(payload: JsonObject?, aggregateCooldown: Long? = null) {
        sourceHealthFor(payload, aggregateCooldown, 0)?.let { sourceHealth = it }
    }

    private fun sourceHealthFor(payload: JsonObject?, aggregateCooldown: Long?, offset: Int): List<dev.chungjungsoo.gptmobile.data.diagnostics.SearchSourceHealth>? {
        val engines = payload?.get("engines") as? kotlinx.serialization.json.JsonArray ?: return null
        val outcomes = setOf("success", "superseded", "partial_success", "empty", "challenge", "timeout", "dns_failed", "unavailable", "cooldown", "rate_limited", "authentication_failed", "denied", "access_blocked", "budget_exhausted", "effort_exhausted", "policy_skipped", "malformed_response", "failed", "unstructured", "invalid_request", "empty_budget", "duplicate")
        return engines.take((32 - offset).coerceAtLeast(0)).filterIsInstance<JsonObject>().mapIndexed { index, engine ->
            val outcome = (engine["outcome"] as? JsonPrimitive)?.content?.takeIf { it in outcomes } ?: "unknown"
            val metadata = engine["providerMetadata"] as? JsonObject
            val until = (metadata?.get("cooldownUntil") as? JsonPrimitive)?.content?.toLongOrNull()?.takeIf { it > 0 }
            val retryAt = until ?: aggregateCooldown?.takeIf { engines.size == 1 && outcome in setOf("challenge", "cooldown", "rate_limited") }
            dev.chungjungsoo.gptmobile.data.diagnostics.SearchSourceHealth(offset + index, outcome, engine["dispatched"] == JsonPrimitive(true), retryAt)
        }
    }

    @Volatile private var recovery: dev.chungjungsoo.gptmobile.data.diagnostics.SearchRecoveryReceipt? = null
    fun observedRecovery(receipt: dev.chungjungsoo.gptmobile.data.diagnostics.SearchRecoveryReceipt) {
        recovery = receipt
    }

    @Volatile private var evidence: dev.chungjungsoo.gptmobile.data.diagnostics.SearchEvidenceReceipt? = null
    val avoidedSearches: Int get() = avoidedEngineAttempts.get()

    @Synchronized
    fun plannedEngines(limit: Int) {
        effectiveEngineLimit = maxOf(effectiveEngineLimit ?: 0, usedSearches + limit.coerceIn(0, dispatches)).coerceAtMost(dispatches)
    }

    @Synchronized
    fun plannedPages(limit: Int) {
        effectivePageLimit = maxOf(effectivePageLimit ?: 0, usedPages + limit.coerceIn(0, pages)).coerceAtMost(pages)
    }
    fun observedEvidence(receipt: dev.chungjungsoo.gptmobile.data.diagnostics.SearchEvidenceReceipt) {
        evidence = receipt
    }
    fun reused(previousDispatches: Int = 0) {
        reusedEvidence.incrementAndGet()
        avoidedEngineAttempts.addAndGet(previousDispatches.coerceIn(0, dispatches))
    }
    private val firstSourceMillis = java.util.concurrent.atomic.AtomicLong(-1)
    private var candidatesSeen = 0
    private var duplicatesSeen = 0
    private var engineErrors = 0
    private var evidenceBytes = 0L
    private val publishers = mutableSetOf<String>()

    fun firstUsefulSource() {
        firstSourceMillis.compareAndSet(-1, (nanoTime() - startedNanos).coerceAtLeast(0L) / 1_000_000L)
    }

    /** Only counts are exported. Hosts, text and URLs stay out of the benchmark. */
    @Synchronized
    fun measureSearch(candidates: Int, duplicates: Int, errors: Int, rows: List<JsonObject>, publisher: (JsonObject) -> String?) {
        candidatesSeen += candidates
        duplicatesSeen += duplicates.coerceIn(0, candidates)
        engineErrors += errors
        rows.forEach { row ->
            if (publishers.size < 1000) publisher(row)?.let(publishers::add)
            evidenceBytes += row.toString().toByteArray(Charsets.UTF_8).size
        }
    }

    @Synchronized
    fun receipt() = dev.chungjungsoo.gptmobile.data.diagnostics.SearchEffortReceipt(
        effort,
        searchAllowed,
        dispatches,
        pages,
        usedSearches,
        usedPages,
        cacheHits,
        avoidedSearches,
        answeredFromCache.get(),
        effectiveEngineLimit?.let { maxOf(it, usedSearches).coerceAtMost(dispatches) },
        effectivePageLimit?.let { maxOf(it, usedPages).coerceAtMost(pages) },
        evidence,
        queries.get(),
        evaluations.get(),
        transports.get(),
        preflightSkips.get(),
        unknown.get(),
        sources,
        effort.budget.context,
        effort.budget.output,
        timeoutMillis,
        acceptedContext,
        acceptedOutput,
        acceptedTools,
        serializedOutput,
        requestedEffort,
        sentReasoning,
        acknowledged,
        recovery,
        sourceHealth,
        acquisitionTimeoutMillis,
        firstSourceMillis.get().takeIf { it >= 0 },
        candidatesSeen,
        duplicatesSeen,
        publishers.size,
        evidenceBytes,
        engineErrors,
        rules.conserve
    )
    fun reserveSearch(): Boolean = searchAllowed && remainingAcquisitionMillis() > 0 && reserve(engineAttempts, dispatches)
    fun reservePage(): Boolean = pagesAllowed && remainingAcquisitionMillis() > 0 && reserve(pageAttempts, pages)

    private fun reserve(count: AtomicInteger, limit: Int): Boolean {
        while (true) {
            val used = count.get()
            if (used >= limit) return false
            if (count.compareAndSet(used, used + 1)) return true
        }
    }

    val instant: Boolean get() = effort == IntelligenceEffort.INSTANT
    val sequential: Boolean get() = instant || effort == IntelligenceEffort.FAST
}

/** The aggregate reserves one child attempt. A native engine can make additional HTTP requests. */
internal class ReservedSearchAttempt private constructor(
    private val owner: AdaptiveWebSearch
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ReservedSearchAttempt> {
        fun reserve(policy: AdaptiveWebSearch): ReservedSearchAttempt? =
            if (policy.reserveSearch()) ReservedSearchAttempt(policy) else null
    }

    private val available = AtomicBoolean(true)

    fun claim(policy: AdaptiveWebSearch): Boolean {
        if (owner !== policy || !policy.searchAllowed || !available.compareAndSet(true, false)) return false
        owner.transport()
        return true
    }

    /** Only an explicit pre-dispatch refusal can return an unused permit. A native
     * transport claim, opaque timeout or cancellation can never be refunded. */
    fun finish(dispatched: Boolean?) {
        if (!available.compareAndSet(true, false)) return
        when (dispatched) {
            false -> {
                owner.skipped()
                owner.releaseUnused()
            }
            true -> owner.transport()
            null -> owner.uncertain()
        }
    }
}

internal suspend fun admitSearchTransport(): Boolean {
    val context = currentCoroutineContext()
    val reservation = context[ReservedSearchAttempt]
    val policy = context[AdaptiveWebSearch] ?: return reservation == null
    if (!policy.searchAllowed || policy.remainingAcquisitionMillis() <= 0 || context[dev.chungjungsoo.gptmobile.data.retrieval.RetrievalDeadline]?.optionalMillis() == 0L) return false
    if (reservation?.claim(policy) == true) return true
    if (!policy.reserveSearch()) return false
    if (reservation == null) policy.evaluated()
    policy.transport()
    return true
}

/** Stop requesting a depleted acquisition lane after its local precheck rejects work. */
internal object SearchAllowanceFinalization {
    private val pageCodes = setOf("PAGE_EFFORT_EXHAUSTED", "RETRIEVAL_PAGE_BUDGET_EXHAUSTED")
    private val budgetCodes = pageCodes + "SEARCH_EFFORT_EXHAUSTED"

    // A search can spend its last physical request while returning useful evidence.
    // Remove only exhausted tools before the next proposal. Keep independently funded
    // readers, unrelated tools and the original receipts available to the answer writer.
    fun spentTools(tools: Map<String, AgentTool>, policy: AdaptiveWebSearch?): Set<String> {
        val deadlineSpent = policy?.remainingAcquisitionMillis(start = false) == 0L
        val searchesSpent = policy != null && (deadlineSpent || policy.usedSearches >= policy.dispatches)
        val pagesSpent = policy != null && (deadlineSpent || policy.usedPages >= policy.pages)
        return tools.filterValues { tool ->
            val capabilities = tool.definition.capabilities
            val search = AgentToolCapability.WEB_SEARCH in capabilities
            val reader = AgentToolCapability.PAGE_READER in capabilities
            when {
                tool.ordinaryResultAllowanceSpent -> true
                search && !reader && tool.definition.name == "web_search" && policy?.searchCoolingDown == true -> true
                search && reader -> searchesSpent && pagesSpent
                search -> searchesSpent
                reader -> pagesSpent
                else -> false
            }
        }.keys
    }

    // The shared page allowance is reserved inside the reader, where the effort policy cannot see it.
    // One refusal settles it for this answer, so asking again only spends another model round.
    fun refusedReaders(results: List<Pair<String, AgentToolResult>>, tools: Map<String, AgentTool>): Set<String> = results.filter { (name, result) ->
        result.isError &&
            !result.dispatched &&
            result.errorCode in pageCodes &&
            tools[name]?.definition?.capabilities.orEmpty().let { AgentToolCapability.PAGE_READER in it && AgentToolCapability.WEB_SEARCH !in it }
    }.mapTo(linkedSetOf()) { it.first }

    // A new query cannot reopen a provider cooldown or replenish an effort budget.
    // Withdraw the search facade for this response only when every engine
    // returned a challenge or a local refusal. Keep unaffected siblings live.
    fun pauseAggregate(results: List<AgentToolResult>): Boolean = results.isNotEmpty() && results.all(::allEnginesRejected)

    private fun allEnginesRejected(result: AgentToolResult): Boolean {
        if (!result.isError || result.sharedResult) return false
        val refusedByProvider = result.errorCode in setOf("CHALLENGE", "RATE_LIMITED")
        if (result.dispatched != refusedByProvider) return false
        val receipt = result.executionReceipt ?: return false
        val count = (receipt["providerCount"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return false
        val rejected = when (result.errorCode) {
            "CHALLENGE", "PROVIDER_COOLDOWN", "RATE_LIMITED" -> 0
            "SEARCH_EFFORT_EXHAUSTED" -> count
            else -> return false
        }
        return count > 0 &&
            receipt["schema"] == JsonPrimitive("gptmobile.search-operation.v1") &&
            receipt["callId"] == JsonPrimitive(result.callId) &&
            receipt["provider"] == JsonPrimitive("selected_search_engines") &&
            receipt["phase"] == JsonPrimitive("SEARCH_AGGREGATION") &&
            receipt["state"] == JsonPrimitive(if (refusedByProvider) "FAILED" else "PRECHECK_REJECTED") &&
            receipt["errorCode"] == JsonPrimitive(result.errorCode) &&
            receipt["attemptCount"] == JsonPrimitive(count) &&
            receipt["budgetRejectedAttemptCount"] == JsonPrimitive(rejected) &&
            receipt["completedProviders"] == JsonPrimitive(0) &&
            receipt["dispatchedAttemptCount"] == JsonPrimitive(if (refusedByProvider) count else 0) &&
            receipt["returnedSources"] == JsonPrimitive(0) &&
            receipt["requires_reconciliation"]?.let { it != JsonPrimitive(false) } != true &&
            receipt["dispatched"]?.let { it != JsonPrimitive(result.dispatched) } != true
    }

    fun shouldFinalize(previousCodes: Collection<String?>, current: List<AgentToolResult>): Boolean {
        if (current.isEmpty() || current.any { !it.isError || it.dispatched || it.errorCode !in budgetCodes }) return false
        val currentCodes = current.map { it.errorCode }
        val codes = previousCodes + currentCodes
        // A rejected search cannot be made useful by an unused page allowance.
        // Give the answer writer the retained evidence immediately. A page-only
        // rejection can still be followed by an available search.
        return "SEARCH_EFFORT_EXHAUSTED" in currentCodes ||
            "SEARCH_EFFORT_EXHAUSTED" in codes &&
            codes.any { it in pageCodes }
    }
}

/** App-assisted retrieval checks snippet sufficiency before opening any pages itself. */
internal class AppOwnsPageEnrichment : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<AppOwnsPageEnrichment>
}

internal class OfficialDiscovery(val domains: Set<String>) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<OfficialDiscovery>
}

internal object AuthoritativeSearchEvidence {
    private data class SourceFamily(val terms: Regex, val domains: Set<String>)

    private val families = listOf(
        SourceFamily(Regex("\\b(?:dead|alive|die|dies|died|passed away|obituary)\\b"), setOf("apnews.com", "reuters.com")),
        SourceFamily(Regex("\\b(?:weather|forecast|temperature)\\b"), setOf("weather.gc.ca", "weather.gov", "metoffice.gov.uk")),
        SourceFamily(Regex("\\b(?:medical|medicine|vaccine|drug|treatment|health)\\b"), setOf("canada.ca", "fda.gov", "who.int", "pubmed.ncbi.nlm.nih.gov")),
        SourceFamily(Regex("\\b(?:government|statistics|census|population)\\b"), setOf("canada.ca", "statcan.gc.ca", "census.gov", "data.gov")),
        SourceFamily(Regex("\\b(?:release notes|documentation|software|github|api)\\b"), setOf("github.com", "developer.android.com", "learn.microsoft.com", "docs.python.org", "developer.mozilla.org")),
        SourceFamily(Regex("\\b(?:financial|filing|stock|exchange)\\b"), setOf("sec.gov", "sedarplus.ca", "tsx.com", "nasdaq.com")),
        SourceFamily(Regex("\\b(?:research|study|science|paper|doi)\\b"), setOf("pubmed.ncbi.nlm.nih.gov", "crossref.org", "nature.com", "science.org")),
        SourceFamily(Regex("\\b(?:sports|score|nhl|nba|nfl|mlb|fifa)\\b"), setOf("nhl.com", "nba.com", "nfl.com", "mlb.com", "fifa.com"))
    )
    private val organizations = listOf(
        SourceFamily(Regex("\\b(?:wwe|hulk hogan|wrestlemania)\\b"), setOf("wwe.com")),
        SourceFamily(Regex("\\b(?:asus|rog phone)\\b"), setOf("asus.com")),
        SourceFamily(Regex("\\b(?:iphone|ipad|macbook|apple watch)\\b"), setOf("apple.com")),
        SourceFamily(Regex("\\b(?:galaxy|samsung)\\b"), setOf("samsung.com")),
        SourceFamily(Regex("\\b(?:geforce|nvidia|cuda)\\b"), setOf("nvidia.com")),
        SourceFamily(Regex("\\b(?:pixel phone|google pixel)\\b"), setOf("support.google.com", "store.google.com")),
        SourceFamily(Regex("\\b(?:android sdk|jetpack compose)\\b"), setOf("developer.android.com"))
    )
    private val excludedWords = setOf("the", "and", "did", "has", "was", "are", "still", "search", "online", "latest", "current", "today", "official", "source", "sources", "dead", "alive", "die", "dies", "died", "death", "passed", "away")
    private val words = Regex("[\\p{L}\\p{N}]{3,}")
    private val lifeStatus = families.first().terms
    private val statusQuestion = Regex("""(?i)^(?:(?:is|was|has|did)\s+)(.+?)\s+(?:still alive|dead|alive|die|died|passed away)\??$""")
    private val statusDispute = Regex(
        """\b(?:den(?:y|ies|ied|ial)|retract(?:s|ed|ion)?|unconfirmed|not (?:yet )?(?:confirmed|true|verified)|false (?:report|claim)|disput(?:e|es|ed)|recant(?:s|ed)?)\b""",
        RegexOption.IGNORE_CASE
    )

    private fun supportsStatus(query: String, title: String, snippet: String): Boolean {
        val name = statusQuestion.matchEntire(query)?.groupValues?.get(1) ?: return false
        val subject = Regex.escape(name)
        val statusVerb = if (query.startsWith("was ", ignoreCase = true)) "was" else "is"
        val clause = Regex("""\b$subject\s+(?:$statusVerb\s+(?:still\s+)?(?:alive|dead)|(?:has\s+)?(?:died|passed away)|dies|passes away)\b""")
        val uncertainty = Regex("""\b(?:if|whether|hoax|rumou?r|unconfirmed|hypothetical|fictional)\b|\?""")
        // Do not manufacture a subject/predicate by joining independently returned fields.
        return !uncertainty.containsMatchIn("$title $snippet") &&
            !statusDispute.containsMatchIn("$title $snippet") &&
            !PassageSelection.hasRevision("$title $snippet") &&
            listOf(title, snippet).any(clause::containsMatchIn)
    }

    private fun text(source: JsonObject, key: String) = (source[key] as? JsonPrimitive)?.content.orEmpty()
    private fun host(source: JsonObject): String? {
        val uri = runCatching { URI(text(source, "url")) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.userInfo != null) return null
        return uri.host?.lowercase(Locale.ROOT)
    }

    private fun matchingDomains(query: String, groups: List<SourceFamily>) =
        groups.filter { it.terms.containsMatchIn(query) }.flatMap { it.domains }.toSet()

    private val focusedQuestion = Regex("""(?i)^(?:(?:current|latest) (?:weather|score|price)(?: (?:in|for|of) [\p{L}\p{M}\p{N} ’'-]{1,80})?)\??$""")
    fun focusedLookup(query: String): Boolean {
        val normalized = query.trim()
        return dev.chungjungsoo.gptmobile.data.agent.DirectFactRoute.city(normalized) != null || statusQuestion.matches(normalized) || focusedQuestion.matches(normalized)
    }

    private val lengthLimit = Regex("""(?i)\b(?:(?:in|with|using|only|just) (?:only |just )?(?:an?|one|two|three|[123]|a single) (?:short )?(?:sentences?|lines?|words?)|(?:one|single)[- ](?:sentence|line|word)|(?:just|only) (?:(?:say|answer) )?yes or no|yes or no only)\b""")

    fun explicitLengthLimit(query: String): Boolean = lengthLimit.containsMatchIn(query)

    /** High and above look past the first sufficient result for background, unless the
     * request is a live reading or conversion, or asks for a short answer itself. */
    fun contextual(effort: IntelligenceEffort?, query: String): Boolean =
        effort != null &&
            effort != IntelligenceEffort.INSTANT &&
            effort != IntelligenceEffort.FAST &&
            dev.chungjungsoo.gptmobile.data.agent.DirectFactRoute.tool(query.trim()) == null &&
            !focusedQuestion.matches(query.trim()) &&
            !explicitLengthLimit(query) &&
            dev.chungjungsoo.gptmobile.data.agent.ResponseDetail.from(query) != dev.chungjungsoo.gptmobile.data.agent.ResponseDetail.CONCISE

    fun hasPrimaryDomain(query: String): Boolean = organizations.any { it.terms.containsMatchIn(query.lowercase(Locale.ROOT)) }

    fun preferredDomains(query: String): Set<String> {
        val normalized = query.lowercase(Locale.ROOT)
        return matchingDomains(normalized, organizations) + matchingDomains(normalized, families)
    }

    private fun matches(host: String?, domains: Set<String>): Boolean =
        host != null && domains.any { host == it || host.endsWith(".$it") }

    fun discoveredDomains(query: String, sources: List<JsonObject>): Set<String> {
        val allowed = preferredDomains(query)
        return sources.mapNotNull { source -> allowed.firstOrNull { matches(host(source), setOf(it)) } }.take(3).toSet()
    }

    private val weatherQuery = Regex("""\b(?:weather|temperature|forecast)\b""")
    private val weatherReading = Regex("""(?:[-−+]?\d+(?:\.\d+)?\s*(?:°\s*[cf]?\b|degrees\b)|\b(?:currently|tonight|today|forecast)\b.{0,36}\b(?:sunny|cloudy|rain(?:ing)?|snow(?:ing)?|clear|showers)\b)""")
    private val priceQuery = Regex("""\bprices?\b""")
    private val priceReading = Regex("""(?:\p{Sc}\s*\d|\b(?:cad|usd|eur|gbp)\s*\d|\d[\d.,]*\s*(?:dollars?|euros?|pounds?|cad|usd|eur|gbp)\b)""")
    private val scoreQuery = Regex("""\bscores?\b""")
    private val scoreReading = Regex("""\b\d{1,3}\s*[-–:]\s*\d{1,3}\b""")

    private fun hasRequestedReading(query: String, source: String): Boolean =
        (!weatherQuery.containsMatchIn(query) || weatherReading.containsMatchIn(source)) &&
            (!priceQuery.containsMatchIn(query) || priceReading.containsMatchIn(source)) &&
            (!scoreQuery.containsMatchIn(query) || scoreReading.containsMatchIn(source))

    fun sufficient(query: String, sources: List<JsonObject>): Boolean {
        val city = dev.chungjungsoo.gptmobile.data.agent.DirectFactRoute.city(query)
        if (city != null) {
            val cityName = Regex("""(?i)(?<![\p{L}\p{N}])${Regex.escape(city)}(?![\p{L}\p{N}])""")
            val current = Regex("""(?i)\b(?:current(?:ly)?|now|observed)\b""")
            val outdated = Regex("""(?i)\b(?:forecast|yesterday|tomorrow|historical|record high|record low)\b""")
            val degrees = Regex("""(?i)(?<!\d)[+−-]?\d{1,3}(?:[.,]\d+)?\s*°\s*[cf]\b""")
            return sources.any { source ->
                val snippet = text(source, "snippet")
                if (host(source) == "api.open-meteo.com") {
                    CurrentTemperature.matchesTitle(city, text(source, "title")) && degrees.containsMatchIn(snippet)
                } else {
                    // A public weather bulletin can end discovery but never manufactures
                    // a direct structured observation from a search snippet.
                    matches(host(source), preferredDomains(query)) &&
                        cityName.containsMatchIn(snippet) &&
                        current.containsMatchIn(snippet) &&
                        degrees.containsMatchIn(snippet) &&
                        !outdated.containsMatchIn(snippet)
                }
            }
        }
        val normalized = query.lowercase(Locale.ROOT)
        val subject = words.findAll(normalized).map { it.value }.filterNot { it in excludedWords }.toSet()
        if (subject.isEmpty() || conflicts(query, sources)) return false
        return sources.any { source ->
            val snippet = text(source, "snippet")
            val text = (text(source, "title") + " " + snippet).lowercase(Locale.ROOT)
            val tokens = words.findAll(text).map { it.value }.toSet()
            matches(host(source), preferredDomains(normalized)) &&
                snippet.length >= 32 &&
                tokens.containsAll(subject) &&
                hasRequestedReading(normalized, text) &&
                (!lifeStatus.containsMatchIn(normalized) || supportsStatus(normalized, text(source, "title").lowercase(Locale.ROOT), snippet.lowercase(Locale.ROOT)))
        }
    }

    private val explicitDeath = Regex("\\b(?:has died|died|dies|is dead|passed away|passes away)\\b", RegexOption.IGNORE_CASE)
    private val affirmativeDeath = Regex("\\b(?:has died|died|dies|is dead|passed away|passes away|death of)\\b", RegexOption.IGNORE_CASE)
    private val affirmativeLife = Regex("\\b(?:is (?:still )?alive|is not dead|death hoax|false death report)\\b", RegexOption.IGNORE_CASE)
    private val verificationRequest = Regex("\\b(?:verify|cross.check|corroborate|fact.check|conflicting|independent sources)\\b", RegexOption.IGNORE_CASE)

    fun conflicts(query: String, sources: List<JsonObject>): Boolean {
        if (!lifeStatus.containsMatchIn(query.lowercase(Locale.ROOT))) return false
        val name = words.findAll(query.lowercase(Locale.ROOT)).map { it.value }.filterNot { it in excludedWords }.toSet()
        val relevant = sources.flatMap { listOf(text(it, "title"), text(it, "snippet"), text(it, "pageText")) }
            .filter { passage -> name.isNotEmpty() && name.all { passage.contains(it, ignoreCase = true) } }
        // Mixed assertions in one passage remain ambiguous; a generic mention
        // of "death of" in a correction alone is not an affirmative assertion.
        if (relevant.any { statusDispute.containsMatchIn(it) || PassageSelection.hasRevision(it) } && relevant.any { explicitDeath.containsMatchIn(it) }) return true
        return relevant.any { affirmativeLife.containsMatchIn(it) } &&
            relevant.any {
                explicitDeath.containsMatchIn(it) ||
                    (affirmativeDeath.containsMatchIn(it) && !affirmativeLife.containsMatchIn(it))
            }
    }

    fun verificationRequested(query: String): Boolean = verificationRequest.containsMatchIn(query)

    /** Evidence may be reused as input to synthesis without asserting that it verifies the answer.
     * For topics outside the curated publisher families, require two distinct relevant
     * publishers with substantive passages. The normal review contract still applies.
     */
    fun reusable(query: String, sources: List<JsonObject>): Boolean {
        if (!cacheable(sources)) return false
        if (sufficient(query, sources)) return true
        if (preferredDomains(query).isNotEmpty() || conflicts(query, sources)) return false
        val terms = words.findAll(query.lowercase(Locale.ROOT)).map { it.value }
            .filterNot { it in excludedWords || it in setOf("what", "when", "where", "which", "how", "why", "about", "please", "explain", "find", "information", "for", "from", "with") }
            .toSet()
        if (terms.size < 2) return false
        val publishers = sources.filter { source ->
            val passage = text(source, "snippet").ifBlank { text(source, "pageText") }
            val tokens = words.findAll((text(source, "title") + " " + passage).lowercase(Locale.ROOT)).map { it.value }.toSet()
            host(source) != null && passage.length >= 64 && tokens.containsAll(terms)
        }.mapNotNull { SearchEvidenceContract.publisher(it) }.distinct()
        return publishers.size >= 2
    }

    // A third-party expiry or validator cannot be reproduced by our snapshot.
    // Decline reuse whenever the response asks the client to enforce one.
    fun cacheable(sources: List<JsonObject>): Boolean = sources.all { source ->
        val capture = source["pageCapture"] as? JsonObject
        listOfNotNull(source, source["headers"] as? JsonObject, capture, capture?.get("headers") as? JsonObject).all { fields ->
            fields.none { (key, value) ->
                when (key.lowercase(Locale.ROOT).replace("-", "").replace("_", "")) {
                    "cachecontrol", "expires", "pragma", "setcookie", "vary" -> true
                    "httpcache" -> value is JsonObject
                    "cacheable", "allowcache" -> (value as? JsonPrimitive)?.content != "true"
                    "nostore", "nocache" -> (value as? JsonPrimitive)?.content != "false"
                    else -> false
                }
            }
        }
    }

    fun freshnessMillis(query: String): Long = when {
        Regex("""(?i)\b(?:commit|branch|pull request|github|dosage|treatment|medical advice|legal advice|portfolio)\b""").containsMatchIn(query) -> 0L
        Regex("\\b(?:weather|temp|temperature|prices?|scores?|live|stocks?)\\b", RegexOption.IGNORE_CASE).containsMatchIn(query) -> 15_000L
        Regex("""(?i)\b(?:news|breaking|headlines)\b""").containsMatchIn(query) -> 60_000L
        lifeStatus.containsMatchIn(query.lowercase(Locale.ROOT)) -> 300_000L
        else -> 30_000L
    }

    /** Never promote a search headline or publication timestamp to an event.
     * Only emit application-formatted fields, never arbitrary page prose. */
    fun provisionalStatus(query: String, pages: List<JsonObject>): String? {
        val subject = statusQuestion.matchEntire(query.trim())?.groupValues?.get(1) ?: return null
        val clause = Regex(
            """^\Q$subject\E (?:has died|died|dies|passed away|has passed away|is dead)\b""",
            RegexOption.IGNORE_CASE
        )
        val dated = Regex(
            """^\Q$subject\E (?:died|passed away) on ([A-Za-z]+ \d{1,2}, \d{4})(?=[., ]|$)""",
            RegexOption.IGNORE_CASE
        )
        val reports = mutableListOf<JsonObject>()
        val seen = mutableSetOf<Set<String>>()
        val dates = mutableMapOf<String, java.time.LocalDate>()
        val formatter = java.time.format.DateTimeFormatter.ofPattern("MMMM d, uuuu", Locale.US)
            .withResolverStyle(java.time.format.ResolverStyle.STRICT)
        if (conflicts(query, pages)) return null
        for (source in pages.take(100)) {
            val body = text(source, "pageText").take(4000)
            val sentences = PassageSelection.sentences(body).filter { clause.containsMatchIn(it) }.toList()
            if (sentences.isEmpty()) continue
            val url = text(source, "url")
            for (sentence in sentences) {
                val value = dated.find(sentence)?.groupValues?.get(1) ?: continue
                val date = runCatching { java.time.LocalDate.parse(value, formatter) }.getOrNull() ?: return null
                if (date.isAfter(java.time.LocalDate.now(java.time.ZoneOffset.UTC)) || dates.values.any { it != date }) return null
                dates[url] = date
            }
            val report = JsonObject(source + ("snippet" to JsonPrimitive(body)))
            if (!sufficient(query, listOf(report)) || !seen.add(PassageSelection.words(sentences.first()))) continue
            reports += report
        }
        val lead = corroboratedStatus(query, reports) ?: return null
        val urls = lead.split(' ').filter { it.startsWith("https://") }
        if (urls.size != 2 || !urls.all { it in dates }) return lead
        return lead.replaceFirst("has died. ", "died on ${formatter.format(dates.getValue(urls.first()))}. ")
    }

    /** Direct replay needs a full event date in two independent snippet accounts.
     * Headline and publication dates never establish when the event happened.
     * Other reusable previews still go to the writer instead of becoming a dated verdict. */
    fun datedCachedStatus(query: String, sources: List<JsonObject>, today: java.time.LocalDate = java.time.LocalDate.now(java.time.ZoneOffset.UTC)): String? {
        if (sources.size > 100 || !cacheable(sources) || corroboratedStatus(query, sources) == null) return null
        val subject = statusQuestion.matchEntire(query.trim())?.groupValues?.get(1) ?: return null
        val dated = Regex(
            """^\Q$subject\E (?:died|passed away) on ([A-Za-z]+ \d{1,2}, \d{4})(?=[., ]|$)""",
            RegexOption.IGNORE_CASE
        )
        val formatter = java.time.format.DateTimeFormatterBuilder().parseCaseInsensitive()
            .appendPattern("MMMM d, uuuu").toFormatter(Locale.US)
            .withResolverStyle(java.time.format.ResolverStyle.STRICT)
        val dates = mutableMapOf<String, java.time.LocalDate>()
        val reports = mutableListOf<JsonObject>()
        val seen = mutableSetOf<Set<String>>()
        for (source in sources) {
            val sentences = PassageSelection.sentences(text(source, "snippet").take(4000))
                .filter { dated.containsMatchIn(it) }.toList()
            if (sentences.isEmpty()) continue
            val url = text(source, "url")
            for (sentence in sentences) {
                val value = requireNotNull(dated.find(sentence)).groupValues[1]
                val date = runCatching { java.time.LocalDate.parse(value, formatter) }.getOrNull() ?: return null
                if (date.isAfter(today) || dates.values.any { it != date }) return null
                dates[url] = date
            }
            // Different publisher URLs carrying the same account are not corroboration.
            if (sufficient(query, listOf(source)) && seen.add(PassageSelection.words(sentences.first()))) reports += source
        }
        val answer = corroboratedStatus(query, reports) ?: return null
        val urls = answer.split(' ').filter { it.startsWith("https://") }
        if (urls.size != 2 || !urls.all { it in dates }) return null
        return answer.replaceFirst("has died. ", "died on ${formatter.format(dates.getValue(urls.first()))}. ")
    }

    /** Only an unambiguous affirmative headline corroborated by a second publisher is replayable. */
    fun corroboratedStatus(query: String, sources: List<JsonObject>): String? {
        val canonical = Regex("""(?i)^Did ([\p{L}][\p{L} ’'-]{1,90}) die\??$""").matchEntire(query.trim())
        if (canonical != null) return corroboratedStatus("Is ${canonical.groupValues[1]} dead?", sources)
        val subject = Regex("^Is ([\\p{L}][\\p{L} ’'-]{1,90}) (dead|alive)\\??$", RegexOption.IGNORE_CASE)
            .matchEntire(query.trim()) ?: return null
        // A non-preferred publisher cannot establish a cached answer, but its
        // subject-relevant contradiction must still prevent automatic replay.
        if (conflicts(query, sources)) return null
        val name = subject.groupValues[1]
        val headline = Regex("^${Regex.escape(name)} (?:has died|dies|died|is dead|passes away|has passed away)(?: at (?:age )?\\d{1,3})?[.!]?$", RegexOption.IGNORE_CASE)
        val normalized = query.lowercase(Locale.ROOT)
        val publishers = mutableMapOf<String, String>()
        for (source in sources) {
            // Never replay an automatic answer from a declared syndication.
            if (listOf("originalUrl", "syndicatedFrom", "canonicalUrl").any { key ->
                    text(source, key).isNotBlank() && text(source, key) != text(source, "url")
                }
            ) {
                continue
            }
            val domain = preferredDomains(normalized).firstOrNull { matches(host(source), setOf(it)) } ?: continue
            val title = text(source, "title").trim()
            val snippet = text(source, "snippet")
            if (Regex("\\b(?:alive|hoax|rumou?r|false|denies|not|retracted|unconfirmed)\\b", RegexOption.IGNORE_CASE).containsMatchIn("$title $snippet")) return null
            if (headline.matches(title) &&
                sufficient(query, listOf(source)) &&
                (domain in setOf("apnews.com", "reuters.com") || matches(host(source), matchingDomains(normalized, organizations)))
            ) {
                publishers[domain] = text(source, "url")
            }
        }
        if (publishers.size < 2) return null
        val response = if (subject.groupValues[2].equals("dead", true)) "Yes" else "No"
        return "$response. $name has died. " + publishers.values.take(2).joinToString(" ")
    }

    fun prioritize(query: String, sources: List<JsonObject>): List<JsonObject> {
        val normalized = query.lowercase(Locale.ROOT)
        val official = matchingDomains(normalized, organizations)
        val preferred = preferredDomains(normalized)
        return sources.sortedWith(
            compareByDescending<JsonObject> { sufficient(normalized, listOf(it)) }
                .thenByDescending { matches(host(it), official) }.thenByDescending { matches(host(it), preferred) }
        )
    }
}

/** Immutable turn restrictions, independent of provider authorization. */
internal data class WebTurnRules(
    val forceSearch: Boolean = false,
    val publicQuery: String? = null,
    val allowedLinks: Set<String>? = null,
    val include: List<String> = emptyList(),
    val exclude: List<String> = emptyList(),
    val language: String = "",
    val firstDate: java.time.LocalDate? = null,
    val lastDate: java.time.LocalDate? = null,
    val zone: java.time.ZoneId = java.time.ZoneOffset.UTC,
    val includeUndated: Boolean = true,
    val avoid: List<String> = emptyList(),
    val conserve: Boolean = false
) {
    val custom: Boolean get() = forceSearch ||
        publicQuery != null ||
        allowedLinks != null ||
        include.isNotEmpty() ||
        exclude.isNotEmpty() ||
        language.isNotBlank() ||
        firstDate != null ||
        lastDate != null ||
        !includeUndated ||
        avoid.isNotEmpty() ||
        conserve

    fun acceptsDate(value: String?): Boolean {
        if (firstDate == null && lastDate == null && includeUndated) return true
        val raw = value?.trim()?.takeIf { it.length in 10..64 } ?: return includeUndated
        val day = runCatching {
            if (raw.length == 10) java.time.LocalDate.parse(raw) else java.time.Instant.parse(raw).atZone(zone).toLocalDate()
        }.getOrNull() ?: return includeUndated
        return (firstDate == null || day >= firstDate) && (lastDate == null || day <= lastDate)
    }

    fun acceptsLink(url: String, robots: Boolean = false): Boolean {
        if (include.isEmpty() && exclude.isEmpty() && allowedLinks == null) return true
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val host = uri.host?.trimEnd('.') ?: return false
        fun matches(filter: String) = host.equals(filter, true) || host.endsWith(".$filter", true)
        if ((include.isNotEmpty() && include.none(::matches)) || exclude.any(::matches)) return false
        if (allowedLinks == null) return true
        return allowedLinks.any { link ->
            val seed = runCatching { URI(link.substringBefore('#')) }.getOrNull() ?: return@any false
            seed.scheme.equals(uri.scheme, true) &&
                seed.host.equals(host, true) &&
                seed.port == uri.port &&
                (
                    robots &&
                        uri.rawPath == "/robots.txt" &&
                        uri.rawQuery == null ||
                        seed.rawPath.orEmpty().ifEmpty { "/" } == uri.rawPath.orEmpty().ifEmpty { "/" } &&
                        seed.rawQuery == uri.rawQuery
                    )
        }
    }
}
