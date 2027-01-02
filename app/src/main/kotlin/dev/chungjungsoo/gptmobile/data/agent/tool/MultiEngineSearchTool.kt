package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExecutionOwner
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ApprovedReadOnlyAgentTool
import dev.chungjungsoo.gptmobile.data.agent.OwnedAgentTool
import dev.chungjungsoo.gptmobile.data.agent.PreparableAgentTool
import dev.chungjungsoo.gptmobile.data.agent.ToolExecutionBudget
import dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.TrustedToolOperation
import dev.chungjungsoo.gptmobile.data.agent.combinedOutputBudgetScope
import dev.chungjungsoo.gptmobile.data.research.SearchPerformanceLearning
import dev.chungjungsoo.gptmobile.data.research.SearchPerformanceOutcome
import java.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Children retain their bound authorization/budget wrappers. The legacy parallel argument no longer selects sequential execution. */
@Suppress("UNUSED_PARAMETER")
class MultiEngineSearchTool(
    engines: List<ResolvedAgentTool>,
    private val clock: Clock = Clock.systemUTC(),
    parallel: Boolean = true,
    deduplicate: Boolean = true,
    private val afterSearch: (suspend (String, List<JsonObject>) -> JsonObject)? = null,
    private val canExecute: () -> Boolean = { true },
    private val remainingBytes: () -> Int = { Int.MAX_VALUE },
    private val engineTimeoutMillis: Long = 8_000L,
    private val searchTimeoutMillis: Long = 12_000L,
    private val policy: SearchMergePolicy = SearchMergePolicy(dedupeUrls = deduplicate),
    private val ownerRoute: String = "client",
    private val configurationRevision: suspend () -> String = { "" },
    private val nanoTime: () -> Long = System::nanoTime,
    private val budgetSnapshot: (() -> ToolExecutionBudget.Snapshot)? = null,
    private val afterSearchReadOnly: Boolean = false,
    private val afterSearchEffect: ToolOperationEffect = if (afterSearchReadOnly) ToolOperationEffect.READ_ONLY else ToolOperationEffect.UNKNOWN
) : AgentTool,
    ApprovedReadOnlyAgentTool,
    TrustedToolOperation {
    private companion object {
        val foregroundHealth = java.util.concurrent.ConcurrentHashMap<String, SearchRoutingPolicy.Performance>()
        val foregroundCooldowns = java.util.concurrent.ConcurrentHashMap<String, SearchRoutingPolicy.Performance>()
    }

    private val enginePermits = Semaphore(3)
    private val selected = engines.distinctBy { it.selectionId() }.toList()
    private val safeSearch = policy.safeSearch ?: selected.mapNotNull { engine ->
        val mode = engine.tool.definition.searchSafeSearchPolicy
        dev.chungjungsoo.gptmobile.data.model.SearchSafeSearch.entries.firstOrNull { it.name == mode }
    }.maxByOrNull { it.ordinal } ?: dev.chungjungsoo.gptmobile.data.model.SearchSafeSearch.MODERATE

    // The typed resolver effect is independent of sharing. A legacy callback
    // approval supplies only the default; an explicit typed effect takes precedence.
    override val operationEffect: ToolOperationEffect =
        if (selected.isNotEmpty() && selected.all { it.operationEffect == ToolOperationEffect.READ_ONLY } && (afterSearch == null || afterSearchEffect == ToolOperationEffect.READ_ONLY)) ToolOperationEffect.READ_ONLY else ToolOperationEffect.UNKNOWN
    override val approvedReadOnly: Boolean = operationEffect == ToolOperationEffect.READ_ONLY
    init {
        require(engineTimeoutMillis > 0L && searchTimeoutMillis > 0L)
        require(selected.map { it.tool.executionOwner() }.distinct().size <= 1) { "Search engines must have one execution owner." }
    }

    private val emptyStreaks = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>()
    private val emptyPausedUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val blockedUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()
    override val managesExecutionBudget = true
    override val coordinatesChildWork = true
    override val hasIndependentSourceAllowance get() = selected.any { it.tool.hasIndependentSourceAllowance }
    override val ordinaryResultAllowanceSpent get() = selected.isNotEmpty() && selected.all { it.tool.ordinaryResultAllowanceSpent }
    override val definition = AgentToolDefinition(
        "web_search",
        "Search selected compatible engines within shared permissions and budgets. Keep source attribution. maxResults limits each engine (1–10). totalResults limits merged results (1–100). Saved limits and intelligence may reduce either count. Slow or failed engines do not discard sibling evidence.",
        capabilities = setOf(dev.chungjungsoo.gptmobile.data.agent.AgentToolCapability.WEB_SEARCH),
        searchSafeSearchPolicy = safeSearch.name,
        inputSchema = buildJsonObject {
            put("type", "object")
            put(
                "properties",
                buildJsonObject {
                    put("query", buildJsonObject { put("type", "string") })
                    for ((name, maximum) in listOf("maxResults" to 10, "totalResults" to 100)) {
                        put(
                            name,
                            buildJsonObject {
                                put("type", "integer")
                                put("minimum", 1)
                                put("maximum", maximum)
                            }
                        )
                    }
                    for (name in listOf("includeDomains", "excludeDomains")) {
                        put(
                            name,
                            buildJsonObject {
                                put("type", "array")
                                put("items", buildJsonObject { put("type", "string") })
                            }
                        )
                    }
                    if (selected.any { WebSearchEngineAdapter.forTool(it.realToolName, it.tool.definition)?.supportsRecency == true }) {
                        put(
                            "recencyDays",
                            buildJsonObject {
                                put("type", "integer")
                                put("minimum", 0)
                            }
                        )
                    }
                }
            )
            put("required", JsonArray(listOf(JsonPrimitive("query"))))
            put("additionalProperties", false)
        }
    )

    private val resultCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, AgentToolResult>>()
    private val retainedEngines = java.util.concurrent.ConcurrentHashMap<String, Map<Int, Pair<Long, Response>>>()
    private val queryLocks = Array(32) { Mutex() }

    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
        val context = currentCoroutineContext()
        val effort = context[AdaptiveWebSearch]
        if (effort?.searchAllowed == false) {
            return AgentToolResult(callId, ToolResultContent.Text("This request requires an offline answer."), true, errorCode = "PERMISSION_DENIED", dispatched = false)
        }
        effort?.query()
        val rules = effort?.rules
        if (rules?.custom == true) {
            // Never reuse results across different reviewed queries, dates or provider choices.
            val scoped = arguments.toMutableMap()
            rules.publicQuery?.let { scoped["query"] = JsonPrimitive(it) }
            if (rules.include.isNotEmpty() || rules.exclude.isNotEmpty()) {
                scoped.remove("includeDomains")
                scoped.remove("excludeDomains")
                if (rules.include.isNotEmpty()) scoped["includeDomains"] = JsonArray(rules.include.map(::JsonPrimitive))
                if (rules.exclude.isNotEmpty()) scoped["excludeDomains"] = JsonArray(rules.exclude.map(::JsonPrimitive))
            }
            return search(callId, JsonObject(scoped), effort = effort)
        }
        // Only normalize outer whitespace. Quoted phrases, operators and all filters stay distinct.
        val query = (arguments["query"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val normalized = if (query != null && query != query.trim()) {
            JsonObject(arguments + ("query" to JsonPrimitive(query.trim())))
        } else {
            arguments
        }
        val ttl = minOf(30_000L, AuthoritativeSearchEvidence.freshnessMillis(query.orEmpty().trim()))
        val appEnrichment = context[AppOwnsPageEnrichment] != null
        val questionSpecific = afterSearch != null && !appEnrichment && context[PassageSelection] != null
        if (ttl == 0L || questionSpecific || !policy.reuseIdenticalRequests || !dev.chungjungsoo.gptmobile.data.agent.researchCaptureCachingAllowed()) return search(callId, normalized, effort = effort)
        val discovery = JsonArray(context[OfficialDiscovery]?.domains.orEmpty().sorted().map(::JsonPrimitive))
        val revision = configurationRevision()
        val key = "$ownerRoute|${selected.joinToString { it.selectionId() }}|$policy|${effort?.effort}|${effort?.pagesAllowed}|$appEnrichment|$discovery|$revision|${JsonObject(normalized.toSortedMap())}"
        return queryLocks[(key.hashCode() and Int.MAX_VALUE) % queryLocks.size].withLock {
            val reusable = selected.all { it.canReuseResult?.invoke() ?: (it.tool !is PreparableAgentTool) } && configurationRevision() == revision
            val now = clock.millis()
            if (reusable) {
                resultCache[key]?.takeIf { now - it.first in 0 until ttl }?.let {
                    effort?.reused((it.second.executionReceipt?.get("dispatchedAttemptCount") as? JsonPrimitive)?.intOrNull ?: 0)
                    return@withLock it.second.copy(
                        callId = callId,
                        dispatched = false,
                        sharedResult = true,
                        executionReceipt = buildJsonObject {
                            put("schema", "gptmobile.retained-search.v1")
                            put("call_id", callId)
                            put("retained_call_id", it.second.callId)
                            put("dispatched", false)
                            put("dispatchedAttemptCount", 0)
                        }
                    )
                }
            } else {
                resultCache.clear()
                retainedEngines.clear()
            }
            val retained = if (reusable) retainedEngines[key].orEmpty().filterValues { now - it.first in 0 until ttl } else emptyMap()
            val result = search(callId, normalized, retained.mapValues { it.value.second }, effort) { initial ->
                if (reusable &&
                    initial.none { it.needsReconciliation } &&
                    initial.any { it.outcome in setOf("timeout", "dns_failed", "unavailable", "cooldown", "rate_limited", "challenge") }
                ) {
                    val checkedAt = clock.millis()
                    val successes = initial.mapIndexedNotNull { index, response ->
                        if (response.outcome != "success" || !AuthoritativeSearchEvidence.cacheable(resultSources(response.result)) || response.needsReconciliation || response.budgetSpent) return@mapIndexedNotNull null
                        index to (retained[index] ?: (checkedAt to response))
                    }.toMap()
                    if (successes.isNotEmpty()) {
                        retainedEngines.entries.removeIf { entry -> entry.value.values.none { checkedAt - it.first in 0..30_000L } }
                        if (retainedEngines.size >= 16 && !retainedEngines.containsKey(key)) retainedEngines.keys.firstOrNull()?.let(retainedEngines::remove)
                        retainedEngines[key] = successes
                    }
                }
            }
            val reconciliation = SearchFailureRecovery.requiresReconciliation(result)
            if (reconciliation) {
                resultCache.remove(key)
                retainedEngines.remove(key)
            }
            val partial = (((result.content as? ToolResultContent.Json)?.value as? JsonObject)?.get("merge") as? JsonObject)?.get("partial") == JsonPrimitive(true)
            if (reusable &&
                (retained.isEmpty() || result.dispatched) &&
                AuthoritativeSearchEvidence.cacheable(resultSources(result)) &&
                !partial &&
                !result.isError &&
                !reconciliation &&
                !result.outputBudgetExhausted &&
                !result.toolCallBudgetExhausted &&
                !result.combinedWorkBudgetExhausted
            ) {
                resultCache.entries.removeIf { now - it.value.first > 30_000L }
                if (resultCache.size >= 32) resultCache.keys.firstOrNull()?.let(resultCache::remove)
                resultCache[key] = clock.millis() to result
                retainedEngines.remove(key)
            }
            result
        }
    }

    private data class Response(val result: AgentToolResult, val outcome: String, val effectiveCount: Int, val approvedRead: Boolean = false) {
        // Only an observed, retryable read response is eligible for one
        // gateway-error retry. Never interpret text or an arbitrary status as authority.
        fun transientServerRead(): Boolean {
            val receipt = result.executionReceipt ?: return false
            return result.dispatched &&
                !result.sharedResult &&
                result.isError &&
                result.errorCode in setOf("SOURCE_SERVER_ERROR", "UNAVAILABLE") &&
                outcome in setOf("failed", "unavailable") &&
                receipt["schema"] == JsonPrimitive("gptmobile.search-operation.v1") &&
                receipt["callId"] == JsonPrimitive(result.callId) &&
                receipt["phase"] == JsonPrimitive("PROVIDER_RESPONSE") &&
                receipt["state"] == JsonPrimitive("FAILED") &&
                receipt["requestSent"] == JsonPrimitive(true) &&
                receipt["errorCode"] == JsonPrimitive(result.errorCode) &&
                receipt["retryable"] == JsonPrimitive(true) &&
                receipt["mutation_state"] == JsonPrimitive("NOT_APPLICABLE_READ_ONLY") &&
                receipt["httpStatus"] in setOf(JsonPrimitive(502), JsonPrimitive(503), JsonPrimitive(504)) &&
                receipt["cooldownUntil"] == null &&
                !SearchFailureRecovery.blocked(result)
        }

        val needsReconciliation: Boolean get() = SearchFailureRecovery.requiresReconciliation(result, approvedRead)
        val budgetSpent: Boolean get() = result.outputBudgetExhausted || result.toolCallBudgetExhausted || result.combinedWorkBudgetExhausted
        val authorityInvalidated: Boolean get() = result.errorCode in setOf("PERMISSION_REVOKED", "TOOL_AUTHORITY_CHANGED", "DISPATCH_POLICY_CHANGED", "POLICY_STALE", "PRIVACY_SERVICE_UNVERIFIED") ||
            result.executionReceipt?.containsKey("authority_invalidation_code") == true
    }
    private fun retainedResponse(callId: String, index: Int, saved: Response): Response {
        val retainedId = "$callId:engine:$index"
        return saved.copy(
            result = saved.result.copy(
                callId = retainedId,
                dispatched = false,
                sharedResult = true,
                executionReceipt = buildJsonObject {
                    put("schema", "gptmobile.retained-search.v1")
                    put("call_id", retainedId)
                    put("dispatched", false)
                    put("retained_call_id", saved.result.callId)
                    saved.result.executionReceipt?.let { put("retained_execution_receipt", it) }
                }
            )
        )
    }

    private data class Prepared(val invoke: suspend () -> AgentToolResult, val effectiveCount: Int)

    private suspend fun search(callId: String, arguments: JsonObject, previousEngines: Map<Int, Response> = emptyMap(), effort: AdaptiveWebSearch? = null, onInitial: (List<Response>) -> Unit = {}): AgentToolResult = supervisorScope {
        val revision = configurationRevision()
        val query = (arguments["query"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull.orEmpty().trim()
        val learningAllowed = dev.chungjungsoo.gptmobile.data.research.searchPerformanceRetentionAllowed()
        // Standalone aggregators retain their short-lived service health in a separate lane.
        // Only a live conversation owner can authorize a persistent performance ticket.
        val standalone = currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.research.SearchPerformanceRetention] == null
        suspend fun standaloneHealthAllowed() = standalone &&
            policy.reuseIdenticalRequests &&
            !dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.active() &&
            dev.chungjungsoo.gptmobile.data.agent.researchCaptureCachingAllowed()
        val recentAllowed = learningAllowed || standaloneHealthAllowed()
        val performanceEpoch = SearchPerformanceLearning.epoch()
        val learningMode = effort?.effort?.name ?: "DEFAULT"
        val learningTask = if (arguments["recencyDays"] != null || SearchRoutingPolicy.timeSensitive(query)) "fresh" else "general"
        val learningNetwork = SearchPerformanceLearning.networkIdentity()
        val temperature = dev.chungjungsoo.gptmobile.data.agent.DirectFactRoute.city((arguments["query"] as? JsonPrimitive)?.content.orEmpty()) != null &&
            (arguments["includeDomains"] as? JsonArray).isNullOrEmpty() &&
            (arguments["excludeDomains"] as? JsonArray).isNullOrEmpty()
        fun weatherRoute(index: Int) = temperature && selected[index].connectionUid == null && selected[index].searchPreflight != null
        fun routeKey(index: Int) = if (weatherRoute(index)) "temperature|" else ""
        fun emptyKey(index: Int) = routeKey(index) + "$revision|${selected[index].selectionId()}"
        fun learningKey(index: Int) = routeKey(index) + "$ownerRoute|${selected[index].authorizationIdentity ?: revision}|${selected[index].selectionId()}"
        fun healthKey(index: Int) = "$standalone|$performanceEpoch|${learningKey(index)}|$learningMode|$learningTask|$learningNetwork"
        fun networkCooldownKey(index: Int) = "${learningKey(index)}|network:$learningNetwork"
        fun recentPerformance(index: Int) = if (recentAllowed) SearchRoutingPolicy.recent(foregroundHealth[healthKey(index)], clock.millis()) else null
        fun learnedPerformance(index: Int) = SearchPerformanceLearning.engineEstimate(learningKey(index), learningMode, learningTask, learningAllowed)
        fun predictedLatency(index: Int) = recentPerformance(index)?.latencyMillis ?: learnedPerformance(index)?.takeUnless { it.pooled }?.predictedMillis
        fun observation(index: Int): SearchServiceObservation? {
            val tool = selected[index]
            // A connectionless native adapter is not necessarily DuckDuckGo.
            val key = tool.connectionUid ?: if (tool.realToolName == "web_search" && tool.connectionName == null && tool.searchPreflight != null) {
                "builtin-duckduckgo"
            } else {
                return null
            }
            return SearchServiceHealth.observations.value[key]
        }
        fun blocked(index: Int): String? {
            // Use the same cooldown for planning, queue admission and physical dispatch.
            if ((blockedUntil[emptyKey(index)] ?: 0L) > clock.millis()) return "cooldown"
            val tool = selected[index]
            if (effort?.rules?.avoid?.any { name ->
                    name.equals(tool.selectionId(), true) ||
                        name.equals(tool.connectionName ?: "Built-in search", true) ||
                        name.equals(tool.realToolName, true)
                } == true
            ) {
                return "policy_skipped"
            }
            // The built-in search tool checks DuckDuckGo cooldown again before physical dispatch.
            if (weatherRoute(index) && tool.searchPreflight?.invoke() == "cooldown") return null
            return SearchRoutingPolicy.blocked(
                tool.searchPreflight?.invoke(),
                tool.searchPreflight != null,
                observation(index),
                foregroundCooldowns[learningKey(index)]?.takeIf { it.pausedUntil > clock.millis() }
                    ?: foregroundCooldowns[networkCooldownKey(index)]?.takeIf { it.pausedUntil > clock.millis() }
                    ?: foregroundHealth[healthKey(index)],
                clock.millis()
            )
        }
        fun rank(index: Int): Long = SearchRoutingPolicy.rank(
            blocked(index),
            recentPerformance(index),
            observation(index),
            selected[index].historicalReliability,
            effort?.sequential == true,
            clock.millis(),
            learnedPerformance(index)
        )
        fun invalid(message: String) = AgentToolResult(callId, ToolResultContent.Text(message), true, errorCode = "INVALID_ARGUMENTS", dispatched = false)
        if (query.isEmpty()) return@supervisorScope invalid("A search query is required.")
        fun integer(name: String) = (arguments[name] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
        val maxResults = if (arguments.containsKey("maxResults")) integer("maxResults") else 10
        val totalResults = if (arguments.containsKey("totalResults")) integer("totalResults") else null
        val recencyDays = integer("recencyDays")
        val validDomains = listOf("includeDomains", "excludeDomains").all { name ->
            !arguments.containsKey(name) || (arguments[name] as? JsonArray)?.all { it is JsonPrimitive && it.isString } == true
        }
        if (maxResults == null ||
            maxResults !in 1..10 ||
            (arguments.containsKey("totalResults") && (totalResults == null || totalResults !in 1..100)) ||
            !validDomains ||
            (arguments.containsKey("recencyDays") && (recencyDays == null || recencyDays < 0))
        ) {
            return@supervisorScope invalid("Invalid search filters/count. Use maxResults 1–10, totalResults 1–100, nonnegative recency days, and domain lists.")
        }
        fun domains(name: String) = (arguments[name] as? JsonArray).orEmpty().map { (it as JsonPrimitive).content.trim() }
        val includes = domains("includeDomains")
        val excludes = domains("excludeDomains")
        if (includes.isNotEmpty() && excludes.isNotEmpty()) return@supervisorScope invalid("Use either included or excluded domains.")
        if (!(includes + excludes).all(::isSearchDomain) || (recencyDays != null && runCatching { braveSearchFreshness(recencyDays, clock) }.isFailure)) {
            return@supervisorScope invalid("Use valid host names and a recency within the supported calendar range.")
        }
        // One sufficient engine settles a quick lookup. From High up, a question about a
        // person or event also needs background, so every working engine contributes.
        val focused = temperature ||
            effort?.sequential == true ||
            effort != null &&
            AuthoritativeSearchEvidence.focusedLookup(query) &&
            !AuthoritativeSearchEvidence.contextual(effort.effort, query)
        val order = if (effort == null) {
            selected.indices.toList()
        } else {
            // Keep health and policy authoritative. Prefer a compatible native filter
            // when engines are otherwise tied, without rewriting the user's scope.
            val timeSensitive = recencyDays != null || SearchRoutingPolicy.timeSensitive(query)
            selected.indices.map { index ->
                val engine = selected[index]
                val adapter = WebSearchEngineAdapter.forTool(engine.realToolName, engine.tool.definition)
                val fit = if (timeSensitive && adapter != null && adapter.supportsRecencyFor(recencyDays ?: 1)) {
                    if (adapter.approximateRecency) 1 else 2
                } else {
                    0
                }
                Triple(index, if (weatherRoute(index) && blocked(index) == null) Long.MIN_VALUE else rank(index), fit)
            }.sortedWith(compareBy<Triple<Int, Long, Int>> { it.second }.thenByDescending { it.third }).map { it.first }
        }
        // The effort ledger is shared by the complete plan. Leave a dispatch for later questions.
        val research = currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.ResearchAcquisitionContext]
        val remainingQueries = research?.pendingQueries ?: 1
        val initialSearches = effort?.usedSearches ?: 0
        val researchShare = if (effort != null && remainingQueries > 1) {
            ((effort.dispatches - initialSearches) / remainingQueries).coerceAtLeast(1)
        } else {
            selected.size
        }
        fun remainingShare(): Int = if (remainingQueries > 1 && effort != null) {
            (researchShare - (effort.usedSearches - initialSearches)).coerceAtLeast(0)
        } else {
            Int.MAX_VALUE
        }
        val researchMinimum = if (research != null && effort?.instant != true && operationEffect == ToolOperationEffect.READ_ONLY) {
            minOf(3, researchShare, order.count { blocked(it) == null })
        } else {
            1
        }
        effort?.plannedEngines(minOf(order.count { blocked(it) == null }, (effort.dispatches - effort.usedSearches).coerceAtLeast(0)))
        fun acceptedSources(result: AgentToolResult): List<JsonObject> = resultSources(result).filter { source ->
            matchesSearchDomains((source["url"] as? JsonPrimitive)?.contentOrNull.orEmpty(), includes, excludes) &&
                effort?.rules?.acceptsDate((source["publishedDate"] as? JsonPrimitive)?.contentOrNull) != false
        }
        val contributionLimit = minOf(maxResults, policy.fetchLimitPerEngine)
        val target = minOf(totalResults ?: (selected.size * contributionLimit), effort?.sources ?: Int.MAX_VALUE, policy.totalResultLimit)
        val fetchCount = if (focused) contributionLimit else policy.fetchLimitPerEngine
        val fetchRequest = JsonObject(arguments - "totalResults" + ("maxResults" to JsonPrimitive(fetchCount)))
        val refusedByteObservations = java.util.concurrent.ConcurrentHashMap<String, Int>()
        fun failure(
            id: String,
            outcome: String,
            message: String,
            outputBudget: Boolean = false,
            callBudget: Boolean = false,
            dispatched: Boolean = false,
            effect: ToolOperationEffect = ToolOperationEffect.UNKNOWN,
            code: String = when (outcome) {
                "effort_exhausted" -> "SEARCH_EFFORT_EXHAUSTED"
                "invalid_request" -> "INVALID_ARGUMENTS"
                "budget_exhausted" -> "BUDGET_EXHAUSTED"
                "timeout" -> "TIMEOUT"
                "dns_failed" -> "DNS_FAILED"
                "authentication_failed" -> "AUTH_REQUIRED"
                "cooldown" -> "PROVIDER_COOLDOWN"
                "empty_budget" -> "EMPTY_SEARCH_BUDGET"
                else -> "UNAVAILABLE"
            }
        ) = Response(
            AgentToolResult(
                id,
                ToolResultContent.Text(message),
                true,
                outputBudgetExhausted = outputBudget,
                toolCallBudgetExhausted = callBudget,
                errorCode = code,
                dispatched = dispatched,
                executionReceipt = searchOperationReceipt(id, "selected_search_engine", if (dispatched) "SEARCH_DISPATCH" else "SEARCH_PRECHECK", if (dispatched) null else false, false, code, effect = effect)
            ),
            outcome,
            0
        )
        fun attemptId(index: Int, refill: Boolean, recovery: Boolean = false) = "$callId:engine:$index${if (refill) ":unique" else ""}${if (recovery) ":recovery:1" else ""}"
        suspend fun prepare(index: Int, request: JsonObject, refill: Boolean, recovery: Boolean = false): Prepared {
            val engine = selected[index]
            val id = attemptId(index, refill, recovery)
            val preflight = if (effort == null) null else blocked(index)
            val unavailable = when {
                preflight != null -> failure(id, preflight, "Provider unavailable before dispatch.", code = if (preflight == "authentication_failed") "AUTH_REQUIRED" else "PROVIDER_COOLDOWN")
                effort != null && effort.usedSearches >= effort.dispatches -> failure(id, "effort_exhausted", "Selected intelligence search allowance reached.")
                (emptyPausedUntil[emptyKey(index)] ?: 0L) > clock.millis() -> failure(id, "empty_budget", "Repeated valid empty searches: use retained evidence or another selected engine. This does not establish an outage.")
                (blockedUntil[emptyKey(index)] ?: 0L) > clock.millis() -> failure(id, "cooldown", "Engine cooling down after a provider access or quota failure.")
                else -> {
                    // The receipt must describe the observation that refused this engine,
                    // not a later shared-budget read after another child has consumed work.
                    val snapshot = budgetSnapshot?.invoke()
                    val executable = snapshot?.canExecute ?: canExecute()
                    val remaining = snapshot?.remainingOutputBytes ?: remainingBytes()
                    if (!executable || remaining < 1024) {
                        val lowBytes = remaining < 1024
                        val rejected = failure(id, "budget_exhausted", "Search skipped: insufficient remaining run budget.", outputBudget = lowBytes, callBudget = !lowBytes)
                        if (snapshot != null && lowBytes) refusedByteObservations[id] = snapshot.remainingOutputBytes
                        snapshot?.let { rejected.copy(result = it.attach(rejected.result)) } ?: rejected
                    } else {
                        null
                    }
                }
            }
            if (unavailable != null) return Prepared({ unavailable.result }, 0)
            return try {
                val adapter = requireNotNull(WebSearchEngineAdapter.forTool(engine.realToolName, engine.tool.definition))
                val mapped = if (refill) requireNotNull(adapter.nextPage(request, clock, safeSearch, effort?.effort)) else adapter.arguments(request, clock, safeSearch, effort?.effort)
                val count = adapter.effectiveCount(fetchCount)
                val invoke: suspend () -> AgentToolResult = (engine.tool as? PreparableAgentTool)?.prepareExecution(id, mapped) ?: { engine.tool.execute(id, mapped) }
                Prepared(invoke, count)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (unsupported: SafeSearchUnsupported) {
                Prepared({ failure(id, "policy_unsupported", unsupported.message.orEmpty(), code = "SAFE_SEARCH_UNSUPPORTED").result }, 0)
            } catch (changed: SafeSearchPolicyChanged) {
                Prepared({ failure(id, "policy_changed", changed.message.orEmpty(), code = "TOOL_AUTHORITY_CHANGED").result }, 0)
            } catch (invalid: IllegalArgumentException) {
                Prepared({ dev.chungjungsoo.gptmobile.data.agent.ToolExceptionEvidence.attach(failure(id, "invalid_request", invalid.message ?: "Provider request is invalid.").result, invalid, "search_precheck") }, 0)
            } catch (error: Exception) {
                Prepared({ dev.chungjungsoo.gptmobile.data.agent.ToolExceptionEvidence.attach(failure(id, "failed", "Engine unavailable.").result, error, "search_precheck") }, 0)
            }
        }
        // Serial permission preflight is outside the provider deadline; each reservation still belongs to the bound child.
        val prepared = mutableMapOf<Int, Prepared>()
        val share = currentCoroutineContext()[SearchEngineShare]?.select(order.filter { blocked(it) == null })
        if (!focused) {
            var admitted = 0
            // A failed preflight consumes no physical dispatch. Fill its slot from the
            // remaining authorized engines without expanding this topic's share.
            val admissionOrder = if (share == null) order else order.sortedBy { if (it in share) 0 else 1 }
            val topicLimit = minOf(researchShare, share?.size ?: order.size)
            for (index in admissionOrder) {
                if (share != null && index !in share && blocked(index) != null) continue
                if (index in previousEngines || admitted >= topicLimit || admitted >= (effort?.let { it.dispatches - it.usedSearches } ?: Int.MAX_VALUE)) continue
                val ready = prepare(index, fetchRequest, false)
                prepared[index] = ready
                if (ready.effectiveCount > 0) admitted++
            }
        }
        val enginePermitsForRun = effort?.enginePermits ?: enginePermits
        val started = nanoTime()
        val collectionReserve = if (effort?.instant == true) 200L else 0L
        val engineDurations = java.util.concurrent.ConcurrentHashMap<String, Long>()
        val engineQueueWaits = java.util.concurrent.ConcurrentHashMap<String, Long>()
        val callerDeadline = currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.retrieval.RetrievalDeadline]
        fun remainingMillis() = minOf(
            callerDeadline?.optionalMillis() ?: Long.MAX_VALUE,
            effort?.remainingAcquisitionMillis() ?: Long.MAX_VALUE,
            (minOf(searchTimeoutMillis, effort?.timeoutMillis ?: searchTimeoutMillis) - collectionReserve - (nanoTime() - started) / 1_000_000L).coerceAtLeast(0)
        )
        suspend fun prepareOptional(index: Int, refill: Boolean, recovery: Boolean = false, request: JsonObject = fetchRequest): Prepared? {
            var completed = false
            val ready = withTimeoutOrNull(remainingMillis()) {
                val prepared = if (configurationRevision() != revision || recovery && selected[index].canReuseResult?.invoke() == false) {
                    null
                } else {
                    prepare(index, request, refill, recovery)
                }
                completed = true
                prepared
            }
            if (completed) return ready
            return Prepared(
                { failure(attemptId(index, refill, recovery), "timeout", "Optional search preparation reached the deadline; acquired sources were preserved.").result },
                0
            )
        }
        val attemptedFocused = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()
        suspend fun attempt(index: Int, ready: Prepared, refill: Boolean, recovery: Boolean = false, learningTicket: SearchPerformanceLearning.Ticket? = null, onDispatch: () -> Unit = {}): Response {
            currentCoroutineContext().ensureActive()
            val id = attemptId(index, refill, recovery)
            // Only the serial foreground loop may reserve time for a different engine.
            if (focused) attemptedFocused += index
            val hasBackup = focused &&
                !recovery &&
                effort != null &&
                effort.dispatches - effort.usedSearches > 1 &&
                order.any { it !in attemptedFocused && blocked(it) == null && (emptyPausedUntil[emptyKey(it)] ?: 0L) <= clock.millis() }
            val allowance = SearchAttemptWindow.millis(
                remainingMillis(),
                engineTimeoutMillis,
                hasBackup,
                effort?.instant == true,
                predictedLatency(index)
            )
            val attemptStarted = nanoTime()
            if (allowance <= 0) return failure(id, "timeout", "Search phase deadline reached; other sources remain available.")
            val reservation = if (ready.effectiveCount > 0 && effort != null) {
                ReservedSearchAttempt.reserve(effort)
                    ?: return failure(id, "effort_exhausted", "Selected intelligence search allowance reached.")
            } else {
                null
            }
            var dispatch: Boolean? = null
            val result = try {
                withTimeoutOrNull(allowance) {
                    if (ready.effectiveCount > 0) onDispatch()
                    if (reservation == null) ready.invoke() else withContext(reservation) { ready.invoke() }
                }?.also { dispatch = it.dispatched } ?: return failure(id, "timeout", "Engine timed out; sibling results remain available.", dispatched = ready.effectiveCount > 0, effect = selected[index].operationEffect)
            } catch (_: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                return failure(id, "timeout", "Engine timed out; sibling results remain available.", dispatched = ready.effectiveCount > 0, effect = selected[index].operationEffect)
            } catch (cancelled: CancellationException) {
                dev.chungjungsoo.gptmobile.data.research.recordSearchPerformanceCancellation(learningTicket, (nanoTime() - attemptStarted) / 1_000_000L)
                throw cancelled
            } catch (error: Exception) {
                val health = dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.classify(error)
                val outcome = when (health) {
                    dev.chungjungsoo.gptmobile.data.network.ConnectionHealth.AUTHENTICATION_FAILED -> "authentication_failed"
                    dev.chungjungsoo.gptmobile.data.network.ConnectionHealth.DNS_FAILED -> "dns_failed"
                    dev.chungjungsoo.gptmobile.data.network.ConnectionHealth.CONNECT_TIMEOUT -> "timeout"
                    else -> "failed"
                }
                val transport = SearchTransportFailure.from(error)
                dispatch = transport.requestSent
                val failed = failure(id, outcome, "Engine unavailable ($health); sibling results and retained evidence remain available.", dispatched = transport.requestSent != false, effect = selected[index].operationEffect, code = if (outcome == "authentication_failed") "AUTH_REQUIRED" else transport.code)
                return failed.copy(result = dev.chungjungsoo.gptmobile.data.agent.ToolExceptionEvidence.attach(failed.result, error, "search_execution"))
            } finally {
                reservation?.finish(dispatch)
                engineDurations[id] = ((nanoTime() - attemptStarted) / 1_000_000L).coerceAtLeast(0)
            }
            val text = resultText(result)
            val outcome = when {
                // A dispatched final call can succeed or fail independently of
                // whether there is capacity for another call. Keep both facts.
                result.isError && result.errorCode in setOf("BUDGET_EXHAUSTED", "COMBINED_BUDGET_EXHAUSTED", "RESULT_BYTE_PREFLIGHT") -> "budget_exhausted"
                result.isError && !result.dispatched && (result.outputBudgetExhausted || result.toolCallBudgetExhausted || result.combinedWorkBudgetExhausted) -> "budget_exhausted"
                result.isError && result.errorCode == "SEARCH_EFFORT_EXHAUSTED" -> "effort_exhausted"
                result.isError && result.errorCode == "PROVIDER_COOLDOWN" -> "cooldown"
                result.isError && result.errorCode in setOf("DUPLICATE_ACTION", "DUPLICATE_INVOCATION") -> "duplicate"
                result.isError && result.errorCode in setOf("PERMISSION_DENIED", "PERMISSION_REVOKED") -> "denied"
                result.isError && result.errorCode == "SOURCE_ACCESS_BLOCKED" -> "access_blocked"
                result.isError && result.errorCode == "AUTH_REQUIRED" -> "authentication_failed"
                result.isError && result.errorCode == SearchEvidenceOutcome.RATE_LIMITED.name -> "rate_limited"
                result.isError && (result.errorCode == SearchEvidenceOutcome.CHALLENGE.name || Regex("(?i)captcha|challenge|http[ \t]*202").containsMatchIn(text)) -> "challenge"
                result.isError && result.errorCode == SearchEvidenceOutcome.TIMEOUT.name -> "timeout"
                result.isError && result.errorCode == SearchEvidenceOutcome.PARSE_FAILED.name -> "malformed_response"
                result.isError && result.errorCode in setOf("DNS_FAILED", "DNS_RECOVERY", "DNS_RESOLUTION_FAILED") -> "dns_failed"
                result.isError && result.errorCode in setOf("NETWORK_TIMEOUT", "READ_DEADLINE") -> "timeout"
                result.isError && result.errorCode in setOf("UNAVAILABLE", "CONNECTION_FAILED", "STREAM_INTERRUPTED", "NETWORK_DISCONNECTED", "CONNECTION_ABORTED", "TRANSPORT_EOF", "SERVICE_UNAVAILABLE", "SOURCE_UNAVAILABLE") -> "unavailable"
                result.isError && text.contains("permission", true) -> "denied"
                result.isError && text.startsWith("Repeated valid empty searches") -> "empty_budget"
                result.isError && Regex("(?i)cooling down|cooldown").containsMatchIn(text) -> "cooldown"
                result.isError && Regex("(?i)invalid|exceeds.*limit").containsMatchIn(text) -> "invalid_request"
                result.isError && Regex("(?i)429|rate.?limit|quota|calls are used up").containsMatchIn(text) -> "rate_limited"
                result.isError && Regex("(?i)401|402|403|authenticat|requires an api key|api key required").containsMatchIn(text) -> "authentication_failed"
                result.isError && text.contains("timed out", true) -> "timeout"
                result.isError -> "failed"
                else -> searchEvidenceOutcome(result)
            }
            if (ready.effectiveCount > 0 && result.isError) {
                val serverRetry = (providerPayload(result)?.get("cooldownUntil") as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
                searchCooldownDeadline(outcome, clock.millis(), serverRetry, result.dispatched && !result.sharedResult)?.let { until ->
                    blockedUntil.merge(emptyKey(index), until) { prior, next -> maxOf(prior, next) }
                }
            }
            if (!refill && ready.effectiveCount > 0) {
                val key = emptyKey(index)
                if (outcome == "empty") {
                    if (emptyStreaks.getOrPut(key) { java.util.concurrent.atomic.AtomicInteger() }.incrementAndGet() >= 3) {
                        emptyPausedUntil[key] = clock.millis() + 30_000L
                        emptyStreaks.remove(key)
                    }
                } else if (outcome in setOf("success", "partial_success")) {
                    emptyStreaks.remove(key)
                    emptyPausedUntil.remove(key)
                }
            }
            return Response(if (outcome == "malformed_response") result.copy(isError = true, errorCode = result.errorCode ?: "PARSE_FAILED") else result, outcome, ready.effectiveCount, result.callId == id && selected[index].operationEffect == ToolOperationEffect.READ_ONLY)
        }
        suspend fun queuedAttempt(index: Int, ready: Prepared, refill: Boolean, recovery: Boolean = false, permits: Semaphore = enginePermitsForRun, onDispatch: () -> Unit = {}): Response {
            val queuedAt = nanoTime()
            val id = attemptId(index, refill, recovery)
            val learningTicket = if (ready.effectiveCount > 0) SearchPerformanceLearning.beginEngine(learningKey(index), learningMode, learningTask, learningAllowed)?.takeIf { it.generation == performanceEpoch } else null
            var acquired = false
            try {
                val admitted = withTimeoutOrNull(remainingMillis()) {
                    permits.acquire()
                    acquired = true
                    true
                } == true
                engineQueueWaits[id] = ((nanoTime() - queuedAt) / 1_000_000L).coerceAtLeast(0L)
                if (!admitted) return failure(id, "timeout", "Search queue reached the deadline before dispatch; acquired sources were preserved.")
                effort?.evaluated()
                if (ready.effectiveCount == 0) effort?.skipped()
                if (effort != null && ready.effectiveCount > 0 && blocked(index) != null) {
                    effort.skipped()
                    return failure(id, "cooldown", "Search provider became unavailable in the queue.")
                }
                val response = attempt(index, ready, refill, recovery, learningTicket, onDispatch)
                val sameNetwork = learningNetwork != "offline" && learningNetwork == SearchPerformanceLearning.networkIdentity()
                val physical = ready.effectiveCount > 0 && response.result.dispatched && !response.result.sharedResult
                val payload = if (physical) providerPayload(response.result) else null
                val fresh = physical &&
                    listOf(payload, response.result.executionReceipt).none { metadata ->
                        metadata?.get("cached") == JsonPrimitive(true) || metadata?.get("cacheHit") == JsonPrimitive(true) || metadata?.get("cachedFailure") == JsonPrimitive(true)
                    }
                val canLearn = fresh && learningTicket != null && dev.chungjungsoo.gptmobile.data.research.searchPerformanceRetentionAllowed()
                val canUpdateHealth = canLearn || (recentAllowed && standaloneHealthAllowed())
                val sources = if (fresh) acceptedSources(response.result) else emptyList()
                val quality = if (sources.isEmpty()) 0 else SearchRoutingPolicy.evidenceQuality(query, sources, AuthoritativeSearchEvidence.sufficient(query, sources))
                if (fresh) {
                    if (quality >= 65 && !response.result.isError) effort?.firstUsefulSource()
                    val outcome = if (SearchRoutingPolicy.localNetworkFailure(response.outcome, response.result.errorCode)) {
                        SearchPerformanceOutcome.LOCAL_FAILURE
                    } else {
                        when (response.outcome) {
                            "success", "partial_success" -> if (quality >= 65) SearchPerformanceOutcome.USEFUL else SearchPerformanceOutcome.IRRELEVANT
                            "empty" -> SearchPerformanceOutcome.EMPTY
                            "timeout" -> SearchPerformanceOutcome.TIMEOUT
                            "rate_limited" -> SearchPerformanceOutcome.RATE_LIMITED
                            "challenge", "access_blocked" -> SearchPerformanceOutcome.ACCESS_BLOCKED
                            "failed", "malformed_response", "unavailable" -> SearchPerformanceOutcome.FAILURE
                            // Configuration, local connectivity and denied admission do not rate the engine.
                            else -> SearchPerformanceOutcome.LOCAL_FAILURE
                        }
                    }
                    SearchPerformanceLearning.record(learningTicket, outcome, engineDurations[id] ?: 0L, quality, canLearn)
                }
                // A local DNS or admission failure did not reach this engine.
                // Its own cooldown would veto a permitted bounded recovery.
                if (effort != null &&
                    fresh &&
                    SearchRoutingPolicy.observeForeground(response.outcome, response.result.errorCode, sameNetwork) &&
                    response.outcome in setOf("success", "partial_success", "empty", "timeout", "unavailable", "dns_failed", "failed", "authentication_failed", "rate_limited", "challenge")
                ) {
                    val now = clock.millis()
                    val elapsed = engineDurations[id] ?: 1_500L
                    val success = quality >= 65 && !response.result.isError
                    foregroundHealth.entries.removeIf { now - it.value.observedAt !in 0..300_000L }
                    foregroundCooldowns.entries.removeIf { it.value.pausedUntil <= now }
                    if (foregroundCooldowns.size >= 128) foregroundCooldowns.keys.firstOrNull()?.let(foregroundCooldowns::remove)
                    if (foregroundHealth.size >= 128) foregroundHealth.keys.firstOrNull()?.let(foregroundHealth::remove)
                    foregroundHealth.compute(healthKey(index)) { _, old ->
                        val failures = if (success) 0 else ((old?.failures ?: 0) + 1).coerceAtMost(6)
                        val pause = when (response.outcome) {
                            "authentication_failed" -> if (selected[index].searchPreflight != null) 0L else 300_000L
                            "rate_limited", "challenge" -> 60_000L
                            "timeout" -> if (failures < 2) 0L else 5_000L
                            "unavailable", "failed" -> if (!recovery &&
                                failures == 1 &&
                                policy.recoverTransientReadMembers &&
                                operationEffect == ToolOperationEffect.READ_ONLY &&
                                response.transientServerRead()
                            ) {
                                0L
                            } else {
                                minOf(120_000L, 15_000L shl (failures - 1).coerceAtLeast(0))
                            }
                            else -> 0L
                        }
                        // Reset forgets timing/quality only. Observed provider cooldowns retain their own identity.
                        if (pause > 0L) {
                            val cooldown = SearchRoutingPolicy.Performance(1_500L, now, now + pause, 50, 0, failures)
                            val cooldownKey = if (SearchRoutingPolicy.serviceCooldown(response.outcome)) learningKey(index) else networkCooldownKey(index)
                            foregroundCooldowns.merge(cooldownKey, cooldown) { previous, next -> if (previous.pausedUntil > next.pausedUntil) previous else next }
                        } else if (success) {
                            foregroundCooldowns.remove(learningKey(index))
                            foregroundCooldowns.remove(networkCooldownKey(index))
                        }
                        if (!canUpdateHealth || !sameNetwork || performanceEpoch != SearchPerformanceLearning.epoch()) return@compute old
                        SearchRoutingPolicy.Performance(
                            if (old == null) elapsed else (old.latencyMillis * 3 + elapsed) / 4,
                            now,
                            now + pause,
                            ((old?.reliability ?: 50) * 2 + if (success) 100 else 0) / 3,
                            ((old?.quality ?: quality) * 2 + quality) / 3,
                            failures
                        )
                    }
                }
                return response
            } finally {
                // Cancellation can arrive after acquisition but before the timeout
                // scope returns. Release exactly the permit this attempt acquired.
                if (acquired) permits.release()
            }
        }

        val allowanceExhausted = effort != null && effort.usedSearches >= effort.dispatches
        fun skipped(index: Int) = if (allowanceExhausted) {
            failure("$callId:engine:$index", "effort_exhausted", "Selected intelligence search allowance reached.")
        } else {
            failure("$callId:engine:$index", "policy_skipped", "This engine was outside the search policy for this request.")
        }

        // Each phase below keeps its own suspended state. Packaged Android methods have a hard
        // size limit, and one state machine for the whole search exceeds it after optimization.
        suspend fun focusedAttempts(): List<Response> {
            val responses = MutableList(selected.size, ::skipped)
            // A focused question can finish on the first sufficient source at every
            // level. Failed/empty sources must not collapse Deep/Pro to two attempts.
            val focusLimit = minOf(researchShare, effort?.let { (it.dispatches - it.usedSearches).coerceAtLeast(0) } ?: selected.size)
            var dispatched = 0
            val evidence = mutableListOf<JsonObject>()

            // A list of links alone cannot answer a status question. Leave the
            // remaining selected providers eligible until a passage arrives.
            fun hasPassage(sources: List<JsonObject>) = sources.any { source ->
                (source["snippet"] as? JsonPrimitive)?.contentOrNull?.isNotBlank() == true ||
                    (source["pageText"] as? JsonPrimitive)?.contentOrNull?.isNotBlank() == true
            }
            val discovered = currentCoroutineContext()[OfficialDiscovery]?.domains.orEmpty()
            val handled = mutableSetOf<Int>()
            // Retained siblings were already checked against the current
            // authorization and cache revision. Preserve them even when the
            // new physical-search allowance is exhausted.
            for ((index, saved) in previousEngines) {
                val retained = retainedResponse(callId, index, saved)
                responses[index] = retained
                handled += index
                evidence += acceptedSources(retained.result)
                effort?.reused(if (saved.result.dispatched) 1 else 0)
            }
            // A retained authoritative result can settle a focused lookup within
            // its original freshness window. Explicit corroboration still runs.
            if (handled.size >= researchMinimum &&
                !AuthoritativeSearchEvidence.verificationRequested(query) &&
                AuthoritativeSearchEvidence.sufficient(query, evidence)
            ) {
                return responses
            }
            for (index in order) {
                if (index in handled) continue
                if (dispatched >= focusLimit || remainingMillis() <= 0L || (effort != null && effort.usedSearches >= effort.dispatches)) break
                val domains = if (!temperature && (order.size > 1 || AuthoritativeSearchEvidence.hasPrimaryDomain(query)) && dispatched == 0 && includes.isEmpty() && excludes.isEmpty()) {
                    discovered.ifEmpty { AuthoritativeSearchEvidence.preferredDomains(query) }
                } else {
                    emptySet()
                }
                val targeted = if (domains.isEmpty()) fetchRequest else JsonObject(fetchRequest + ("includeDomains" to JsonArray(domains.map(::JsonPrimitive))))
                val ready = prepare(index, targeted, false)
                fun accepted(response: Response) = if (response.result.isError) {
                    emptyList()
                } else {
                    acceptedSources(response.result)
                }
                fun terminal(response: Response) = response.needsReconciliation || response.budgetSpent || response.authorityInvalidated
                fun record(member: Int, response: Response) {
                    responses[member] = response
                    handled += member
                    if (response.result.dispatched) dispatched++
                    evidence += accepted(response)
                }
                // A failed or empty provider can be replaced within the original
                // deadline. Instant also overlaps one backup when the first is slow.
                val overlap = effort?.instant == true &&
                    (remainingQueries <= 1 || dispatched + 1 < focusLimit) &&
                    ready.effectiveCount > 0 &&
                    !temperature &&
                    !dev.chungjungsoo.gptmobile.data.agent.DirectFactRoute.currency(query) &&
                    selected[index].operationEffect == ToolOperationEffect.READ_ONLY
                if (!overlap) {
                    record(index, queuedAttempt(index, ready, false))
                } else {
                    fun settles(response: Response) = terminal(response) || hasPassage(accepted(response))
                    val first = async { queuedAttempt(index, ready, false) }
                    // After a failure there is no time left to try engines one by one, so the next two start together.
                    val headStart = if (handled.isNotEmpty() && evidence.isEmpty()) 0L else SearchAttemptWindow.backupDelayMillis(predictedLatency(index))
                    val prompt = withTimeoutOrNull(headStart) { first.await() }
                    val backup = if (prompt != null || effort == null || effort.dispatches - effort.usedSearches < 1) {
                        null
                    } else {
                        order.firstOrNull {
                            it != index &&
                                it !in handled &&
                                blocked(it) == null &&
                                (emptyPausedUntil[emptyKey(it)] ?: 0L) <= clock.millis() &&
                                selected[it].operationEffect == ToolOperationEffect.READ_ONLY
                        }
                    }
                    // Permission checks and the shared deadline still apply. A backup
                    // that cannot run is left for the ordinary fallback below.
                    val backupReady = backup?.let { prepareOptional(it, false) }?.takeIf { it.effectiveCount > 0 && !first.isCompleted }
                    if (prompt != null || backup == null || backupReady == null || effort == null) {
                        record(index, prompt ?: first.await())
                    } else {
                        val second = async { queuedAttempt(backup, backupReady, false, permits = effort.backupPermits) }
                        val running = linkedMapOf(index to first, backup to second)
                        while (running.isNotEmpty()) {
                            val (member, response) = select<Pair<Int, Response>> {
                                running.forEach { (id, attempt) -> attempt.onAwait { id to it } }
                            }
                            running.remove(member)
                            record(member, response)
                            if (!settles(response)) continue
                            for ((loser, attempt) in running) {
                                attempt.cancelAndJoin()
                                if (!attempt.isCancelled) {
                                    record(loser, attempt.await())
                                    continue
                                }
                                // The request may already be billed, so keep it counted as sent.
                                val id = attemptId(loser, false)
                                responses[loser] = failure(id, "superseded", "Another provider answered first; this search was stopped.", dispatched = true, effect = ToolOperationEffect.READ_ONLY, code = "SUPERSEDED")
                                handled += loser
                                dispatched++
                                // The cancelled attempt records a censored observation, never a completed latency.
                            }
                            running.clear()
                        }
                    }
                }
                if (handled.any { terminal(responses[it]) }) break
                if (researchMinimum > 1 && handled.count { accepted(responses[it]).isNotEmpty() } < researchMinimum) continue
                if (effort?.instant == true &&
                    hasPassage(evidence) &&
                    !temperature &&
                    !dev.chungjungsoo.gptmobile.data.agent.DirectFactRoute.currency(query) ||
                    AuthoritativeSearchEvidence.sufficient(query, evidence)
                ) {
                    break
                }
            }
            return responses
        }
        suspend fun selectedAttempts(): List<Response> {
            val attempts = order.associateWith { index ->
                async {
                    val saved = previousEngines[index]
                    if (saved != null) {
                        effort?.reused(if (saved.result.dispatched) 1 else 0)
                        retainedResponse(callId, index, saved)
                    } else {
                        prepared[index]?.let { ready -> queuedAttempt(index, ready, false) } ?: skipped(index)
                    }
                }
            }
            val topicSearch = currentCoroutineContext()[SearchEngineShare] != null
            if (effort != null && (topicSearch || AuthoritativeSearchEvidence.focusedLookup(query))) {
                // One source already answers this question, or one page of results already covers this
                // topic. An engine that hangs gets a short extra wait instead of its complete timeout.
                val running = LinkedHashMap(attempts)
                val found = mutableListOf<JsonObject>()
                var contributing = 0
                fun enough() = contributing >= researchMinimum &&
                    (
                        if (topicSearch) {
                            // Count evidence rather than raw links before shortening the
                            // remaining engines' window. Copies and headlines alone
                            // must not cancel an engine that can fill the gap.
                            val evidence = SearchEvidenceContract.substantiveEvidence(query, found)
                            val contract = SearchEvidenceContract.resolve(query, effort, evidence)
                            evidence.size >= maxOf(4, contract.requestedSources) &&
                                evidence.mapNotNull(SearchEvidenceContract::publisher).distinct().size >= contract.requestedPublishers &&
                                ResearchAcquisitionPlan(query).coversObjectives(evidence) &&
                                !AuthoritativeSearchEvidence.conflicts(query, evidence)
                        } else {
                            AuthoritativeSearchEvidence.sufficient(query, found)
                        }
                        )
                while (running.isNotEmpty() && !enough()) {
                    val (index, response) = select<Pair<Int, Response>> {
                        running.forEach { (id, attempt) -> attempt.onAwait { id to it } }
                    }
                    running.remove(index)
                    if (!response.result.isError) {
                        val accepted = acceptedSources(response.result)
                        if (if (topicSearch) SearchEvidenceContract.substantiveEvidence(query, accepted).isNotEmpty() else accepted.isNotEmpty()) contributing++
                        found += accepted
                    }
                }
                val grace = when {
                    topicSearch -> 1_500L
                    effort.effort == dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.PRO -> 4_000L
                    else -> 2_500L
                }
                withTimeoutOrNull(grace) { running.values.awaitAll() }
                for ((index, attempt) in running) {
                    if (!attempt.isCompleted && selected[index].operationEffect == ToolOperationEffect.READ_ONLY) attempt.cancelAndJoin()
                }
            }
            return selected.indices.map { index ->
                val attempt = attempts.getValue(index)
                // The request may already be billed, so keep it counted as sent.
                if (attempt.isCancelled) {
                    failure(attemptId(index, false), "superseded", "Other providers answered first; this search was stopped.", dispatched = true, effect = ToolOperationEffect.READ_ONLY, code = "SUPERSEDED")
                } else {
                    attempt.await()
                }
            }
        }
        val initial = (if (focused) focusedAttempts() else selectedAttempts()).toMutableList()
        val allAttempts = initial.filterNot { it.outcome == "policy_skipped" }.toMutableList()

        // Even a successful sibling can spend the last shared call or result byte.
        // Keep its evidence but do not start optional work on a closed budget.
        fun optionalWorkAvailable(): Boolean {
            if (remainingShare() == 0) return false
            if (allAttempts.any { it.needsReconciliation || it.budgetSpent || it.authorityInvalidated }) return false
            val snapshot = budgetSnapshot?.invoke()
            return (snapshot?.canExecute ?: canExecute()) && (snapshot?.remainingOutputBytes ?: remainingBytes()) >= 1024
        }

        // A parallel batch is sized before the children reach transport. A refused
        // reservation can leave a slot unused. Prefer a fresh, selected read over
        // replaying a failed child, preserving the same filters, time and budget.
        suspend fun replaceUnusedSlots() {
            if (!focused &&
                policy.recoverTransientReadMembers &&
                effort != null &&
                operationEffect == ToolOperationEffect.READ_ONLY &&
                (
                    initial.all { it.result.isError || it.outcome == "empty" } ||
                        researchMinimum > 1 &&
                        initial.none { it.needsReconciliation || it.budgetSpent || it.authorityInvalidated } &&
                        initial.count { !it.result.isError && acceptedSources(it.result).isNotEmpty() } < researchMinimum
                    )
            ) {
                for (index in order) {
                    if (remainingQueries > 1 && initial.count { it.result.dispatched } >= researchShare) break
                    if (initial[index].outcome != "policy_skipped" || blocked(index) != null) continue
                    if (effort.usedSearches >= effort.dispatches || remainingMillis() <= 0 || !optionalWorkAvailable()) break
                    val ready = prepareOptional(index, false) ?: continue
                    if (withTimeoutOrNull(remainingMillis()) { configurationRevision() == revision } != true) break
                    val replacement = queuedAttempt(index, ready, false)
                    initial[index] = replacement
                    allAttempts += replacement
                    if (replacement.needsReconciliation || replacement.budgetSpent || replacement.authorityInvalidated) break
                    if (initial.count { !it.result.isError && acceptedSources(it.result).isNotEmpty() } >= researchMinimum) break
                }
            }
        }
        replaceUnusedSlots()
        val recoveredAttempts = mutableMapOf<Int, Response>()

        // Retry only an admitted read member, within the same deadline and child
        // budget. Successful siblings and the original failed receipt remain.
        suspend fun recoverTransientMembers() {
            val focusedEvidenceReady = focused &&
                AuthoritativeSearchEvidence.sufficient(
                    query,
                    initial.filterNot { it.result.isError }.flatMap { acceptedSources(it.result) }
                )
            if (policy.recoverTransientReadMembers && !focusedEvidenceReady && operationEffect == ToolOperationEffect.READ_ONLY && initial.none { it.needsReconciliation || it.budgetSpent || it.authorityInvalidated }) {
                for (index in order) {
                    val prior = initial[index]
                    if (blocked(index) != null || prior.outcome in setOf("challenge", "cooldown", "rate_limited", "authentication_failed")) continue
                    if (prior.outcome == "policy_skipped" || index in previousEngines || !prior.result.isError) continue
                    val serverRead = prior.transientServerRead()
                    if (serverRead) {
                        if (effort == null || initial.any { !it.result.isError && acceptedSources(it.result).isNotEmpty() }) continue
                    } else if (prior.result.errorCode !in setOf("DNS_FAILED", "DNS_RECOVERY", "CONNECTION_FAILED", "STREAM_INTERRUPTED", "TIMEOUT", "UNAVAILABLE", "READ_DEADLINE", "DNS_RESOLUTION_FAILED", "NETWORK_TIMEOUT", "NETWORK_DISCONNECTED", "CONNECTION_ABORTED", "TRANSPORT_EOF", "SERVICE_UNAVAILABLE")) {
                        continue
                    } else if (prior.result.errorCode == "UNAVAILABLE" && prior.result.executionReceipt?.containsKey("httpStatus") == true) {
                        continue
                    }
                    if (effort != null && effort.usedSearches >= effort.dispatches) break
                    if (SearchFailureRecovery.blocked(prior.result)) continue
                    if (prior.budgetSpent || prior.result.executionReceipt?.get("failed_stage") == JsonPrimitive("search_precheck")) continue
                    if (remainingMillis() <= 0 || !optionalWorkAvailable()) break
                    val retryAt = (providerPayload(prior.result)?.get("cooldownUntil") as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L
                    if (retryAt > clock.millis()) continue
                    val ready = prepareOptional(index, false, recovery = true) ?: continue
                    if (withTimeoutOrNull(remainingMillis()) { configurationRevision() == revision } != true) break
                    val retried = queuedAttempt(index, ready, false, recovery = true)
                    allAttempts += retried
                    recoveredAttempts[index] = prior
                    initial[index] = retried
                    if (retried.needsReconciliation || retried.budgetSpent || retried.authorityInvalidated) break
                }
            }
        }
        recoverTransientMembers()
        // A valid empty read can be a query mismatch. Resume once with the same
        // objective and filters, only after trying unused selected routes.
        suspend fun retryEmptyQuery() {
            if (effort?.rules?.publicQuery != null) return
            if (policy.recoverTransientReadMembers &&
                effort != null &&
                effort.usedSearches < effort.dispatches &&
                operationEffect == ToolOperationEffect.READ_ONLY &&
                recoveredAttempts.isEmpty() &&
                optionalWorkAvailable() &&
                remainingMillis() > 0 &&
                initial.all { it.result.isError || it.outcome == "empty" }
            ) {
                val city = dev.chungjungsoo.gptmobile.data.agent.DirectFactRoute.city(query)
                val alternate = when {
                    city != null -> "$city current local temperature weather conditions"
                    dev.chungjungsoo.gptmobile.data.agent.DirectFactRoute.currency(query) -> "$query current exchange rate"
                    else -> null
                }
                val index = order.firstOrNull { member ->
                    val prior = initial[member]
                    prior.outcome == "empty" &&
                        prior.result.dispatched &&
                        !prior.result.sharedResult &&
                        member !in previousEngines &&
                        blocked(member) == null &&
                        !SearchFailureRecovery.blocked(prior.result)
                }
                if (alternate != null && index != null) {
                    val request = JsonObject(fetchRequest + ("query" to JsonPrimitive(alternate)))
                    val ready = prepareOptional(index, false, recovery = true, request = request)
                    if (ready != null &&
                        ready.effectiveCount > 0 &&
                        withTimeoutOrNull(remainingMillis()) { configurationRevision() == revision } == true
                    ) {
                        val retried = queuedAttempt(index, ready, false, recovery = true)
                        allAttempts += retried
                        recoveredAttempts[index] = initial[index]
                        initial[index] = retried
                    }
                }
            }
        }
        retryEmptyQuery()
        onInitial(initial)
        fun candidates(index: Int, response: Response): List<SearchCandidate> {
            if (response.result.isError) return emptyList()
            return acceptedSources(response.result).asSequence().mapIndexedNotNull { rank, source -> SearchCandidate.create(source, selected[index].selectionId(), index, selected[index].connectionName ?: "Built-in search", rank + 1) }
                .take(response.effectiveCount.coerceAtLeast(0)).toList()
        }
        val buckets = withContext(Dispatchers.Default) {
            initial.mapIndexed { index, response ->
                currentCoroutineContext().ensureActive()
                candidates(index, response)
            }.toMutableList()
        }
        suspend fun merge(): SearchMergeResult = withContext(Dispatchers.Default) {
            val context = currentCoroutineContext()
            SearchResultMerger.merge(buckets, contributionLimit, target, policy) { context.ensureActive() }
        }
        var merged = merge()
        val refillResponses = mutableMapOf<Int, Response>()
        suspend fun refill(found: Int): Boolean {
            if (focused || found >= target || remainingMillis() <= 0 || !optionalWorkAvailable()) return false
            val eligible = selected.indices.filter { index ->
                val response = initial[index]
                !response.result.isError &&
                    index !in previousEngines &&
                    response.effectiveCount > 0 &&
                    resultSources(response.result).size >= response.effectiveCount &&
                    WebSearchEngineAdapter.forTool(selected[index].realToolName, selected[index].tool.definition)?.nextPage(fetchRequest, clock, safeSearch, effort?.effort) != null
            }
            val refillLimit = minOf(remainingShare(), effort?.let { (it.dispatches - it.usedSearches).coerceAtLeast(0) } ?: Int.MAX_VALUE)
            val next = eligible.take(refillLimit).mapNotNull { index -> prepareOptional(index, true)?.let { index to it } }
            next.map { (index, ready) -> async { index to queuedAttempt(index, ready, true) } }.awaitAll().forEach { (index, response) ->
                refillResponses[index] = response
                allAttempts += response
                buckets[index] = buckets[index] + withContext(Dispatchers.Default) { candidates(index, response) }
            }
            return next.isNotEmpty()
        }
        if (refill(merged.sources.size)) merged = merge()
        effort?.measureSearch(
            merged.candidateCount,
            merged.urlDuplicates + merged.contentDuplicates,
            allAttempts.count { it.result.isError && it.outcome !in setOf("superseded", "policy_skipped") },
            merged.retainedSources
        ) { SearchEvidenceContract.publisher(it) }
        val searchDuration = ((nanoTime() - started) / 1_000_000L).coerceAtLeast(0)
        val statuses = buildEngineStatuses(
            initial, previousEngines, recoveredAttempts, refillResponses, buckets,
            merged, fetchCount, recencyDays, engineDurations, engineQueueWaits
        )
        val crawlStarted = nanoTime()
        val allowCrawl = currentCoroutineContext()[AppOwnsPageEnrichment] == null && (effort == null || effort.pagesAllowed && !focused && effort.usedPages < effort.pages)
        val crawl = if (afterSearch != null && allowCrawl && merged.sources.isNotEmpty() && optionalWorkAvailable()) {
            enrichPages(callId, merged.sources, callerDeadline?.optionalMillis())
        } else {
            null
        }
        val crawlDuration = if (crawl == null) 0L else ((nanoTime() - crawlStarted) / 1_000_000L).coerceAtLeast(0)
        val successful = allAttempts.filterNot { it.result.isError }
        val foundCount = successful.sumOf { response ->
            val payload = resultPayload(response.result) as? JsonObject
            val observed = ((payload?.get("metrics") as? JsonObject)?.get("foundCount") as? JsonPrimitive)?.content?.toIntOrNull()
            maxOf(resultSources(response.result).size, observed?.coerceIn(0, 1000) ?: 0)
        }
        val filteredCount = (foundCount - successful.sumOf { acceptedSources(it.result).size }).coerceAtLeast(0)
        fun envelope(sources: List<JsonObject>) = buildJsonObject {
            put(
                "metrics",
                buildJsonObject {
                    put("foundCount", foundCount)
                    put("filteredCount", filteredCount)
                    put("retainedCount", sources.size)
                }
            )
            put("query", query)
            put("schemaVersion", 2)
            put("engines", JsonArray(statuses))
            put("results", JsonArray(sources))
            if (selected.isEmpty()) {
                put("outcome", "no_engines")
                put("notice", "No selected compatible search engines are available.")
            }
            put(
                "merge",
                buildJsonObject {
                    put("policyVersion", policy.version)
                    if (policy.totalResultLimit < 100) put("totalResultLimit", policy.totalResultLimit)
                    if (policy.resultOrder != dev.chungjungsoo.gptmobile.data.model.SearchResultOrder.BALANCED) {
                        put("resultOrder", if (focused) "FOCUSED_LOOKUP" else policy.resultOrder.name)
                    }
                    put("candidateCount", merged.candidateCount)
                    put("urlDuplicates", merged.urlDuplicates)
                    put("contentDuplicates", merged.contentDuplicates)
                    put("shadowContentDuplicates", merged.shadowContentDuplicates)
                    put("contentMode", policy.contentMode.name.lowercase())
                    put("degradedContentChecking", merged.degradedContentChecking)
                    put("returnedCount", sources.size)
                    put("retainedCount", merged.retainedSources.size)
                    put("deliveryLimited", sources.size < merged.retainedSources.size)
                    put("partial", allAttempts.any { it.result.isError && it.outcome != "superseded" || it.outcome in setOf("partial_success", "unstructured") || evidenceHasTruncation(resultPayload(it.result)) || it.budgetSpent })
                    put("searchDurationMs", searchDuration)
                    put("crawlDurationMs", crawlDuration)
                }
            )
            crawl?.let { put("pages", it) }
        }
        val sources = if (focused) AuthoritativeSearchEvidence.prioritize(query, merged.retainedSources).take(target) else merged.sources
        val aggregated = aggregateSearchResult(callId, sources, ::envelope, merged, initial, allAttempts, refusedByteObservations) { index ->
            // Report only deadlines belonging to the selected route. Reuse the
            // same provider identity as admission instead of assigning every
            // connectionless engine DuckDuckGo's service-health record.
            blockedUntil[emptyKey(index)]?.takeIf { it > clock.millis() }
                ?: observation(index)?.retryAt?.takeIf { it > clock.millis() }
        }
        suspend fun retainSettledEvidence() {
            val partialOwner = currentCoroutineContext()[SettledSearchReadEvidence]
            if (partialOwner != null &&
                operationEffect == ToolOperationEffect.READ_ONLY &&
                SearchFailureRecovery.requiresReconciliation(aggregated) &&
                allAttempts.none { SearchFailureRecovery.settledReadEvidenceVeto(it.result) } &&
                !aggregated.outputBudgetExhausted &&
                !aggregated.toolCallBudgetExhausted &&
                !aggregated.combinedWorkBudgetExhausted
            ) {
                val settledBuckets = initial.mapIndexed { index, response ->
                    if (response.needsReconciliation) emptyList() else candidates(index, response)
                }
                val context = currentCoroutineContext()
                val settled = SearchResultMerger.merge(settledBuckets, contributionLimit, target, policy) { context.ensureActive() }.sources
                val delivered = sources.filter { it in settled }
                partialOwner.retain(aggregated, delivered) {
                    // This check consumes the original acquisition deadline; it grants
                    // neither a new dispatch nor a reset of calls, bytes or spend.
                    withTimeoutOrNull(remainingMillis()) {
                        configurationRevision() == revision &&
                            selected.all { engine ->
                                engine.canReuseResult?.invoke() ?: (engine.connectionUid == null && engine.operationEffect == ToolOperationEffect.READ_ONLY)
                            }
                    } == true
                }
            }
        }
        retainSettledEvidence()
        aggregated
    }

    private fun buildEngineStatuses(
        initial: List<Response>,
        previousEngines: Map<Int, Response>,
        recoveredAttempts: Map<Int, Response>,
        refillResponses: Map<Int, Response>,
        buckets: List<List<SearchCandidate>>,
        merged: SearchMergeResult,
        fetchCount: Int,
        recencyDays: Int?,
        engineDurations: Map<String, Long>,
        engineQueueWaits: Map<String, Long>
    ): List<JsonObject> {
        return initial.mapIndexedNotNull { index, response ->
            if (response.outcome == "policy_skipped") return@mapIndexedNotNull null
            buildJsonObject {
                put("engine", selected[index].connectionName ?: "Built-in search")
                providerPayload(response.result)?.get("engines")?.let { put("engines", it) }
                providerPayload(response.result)?.let { payload ->
                    val metadata = listOf("cached", "retrieved_at", "cache_age_seconds", "errors", "benched_engines", "rescued_via", "dated_results", "filter_diagnostics", "httpStatus", "requestSent", "bodyReceived", "observedAt", "cachedFailure", "cooldownUntil", "route", "errorCode", "failurePhase", "retryable", "receipt")
                        .mapNotNull { key -> payload[key]?.let { key to it } }.toMap()
                    if (metadata.isNotEmpty()) put("providerMetadata", JsonObject(metadata))
                }
                put("tool", selected[index].realToolName)
                put("callId", response.result.callId)
                put("dispatched", response.result.dispatched)
                if (index in previousEngines) put("retainedResult", true)
                response.result.errorCode?.let { put("errorCode", it) }
                response.result.executionReceipt?.let { put("receipt", it) }
                recoveredAttempts[index]?.let { prior ->
                    put(
                        "recovery",
                        buildJsonObject {
                            put("originalCallId", prior.result.callId)
                            put("originalDispatched", prior.result.dispatched)
                            prior.result.errorCode?.let { put("originalErrorCode", it) }
                            prior.result.executionReceipt?.let { put("originalReceipt", it) }
                            put("attemptCallId", response.result.callId)
                            put("attemptCount", 2)
                            put("originalDeadlineRetained", true)
                        }
                    )
                }
                put("status", if (response.result.isError) "unavailable" else "completed")
                put("outcome", response.outcome)
                val partial = response.result.outputBudgetExhausted || evidenceHasTruncation(resultPayload(response.result))
                val normalized = evidenceOutcome(response.outcome, buckets[index].isNotEmpty(), partial)
                put("evidenceOutcome", normalized.name)
                put("transportCompleted", response.result.executionReceipt?.get("bodyReceived") ?: providerPayload(response.result)?.get("bodyReceived") ?: kotlinx.serialization.json.JsonNull)
                put("safeSearchRequested", safeSearch.name)
                put(
                    "safeSearchStatus",
                    when {
                        response.result.errorCode == "TOOL_AUTHORITY_CHANGED" -> "policy_changed"
                        response.result.sharedResult || index in previousEngines -> "retained_under_same_policy"
                        !response.result.dispatched -> "not_dispatched"
                        else -> WebSearchEngineAdapter.forTool(selected[index].realToolName, selected[index].tool.definition)?.safeSearchStatus(safeSearch) ?: "unsupported_by_provider"
                    }
                )
                put("parsedSources", buckets[index].size)
                put("partial", normalized == SearchEvidenceOutcome.PARTIAL)
                if (normalized == SearchEvidenceOutcome.AUTH_REQUIRED) put("remedy", "Open Manage connection and reconnect or update the credential.")
                if (normalized == SearchEvidenceOutcome.PARSE_FAILED) put("remedy", "The provider response could not be decoded or normalized into sources.")
                put("results", buckets[index].size)
                put("requestedCount", fetchCount)
                engineDurations[response.result.callId]?.let { put("durationMs", it) }
                engineQueueWaits[response.result.callId]?.let { put("queueWaitMs", it) }
                put("effectiveCount", response.effectiveCount)
                put("uniqueResults", merged.uniqueGroups[index] ?: 0)
                put("contributedResults", merged.contributions[index] ?: 0)
                put("duplicateResults", merged.duplicatesByOwner[index] ?: 0)
                if (response.result.isError || buckets[index].isEmpty()) put("detail", resultText(response.result).take(6000))
                if (recencyDays != null && WebSearchEngineAdapter.forTool(selected[index].realToolName, selected[index].tool.definition)?.supportsRecencyFor(recencyDays) == false) put("unsupportedFilters", JsonArray(listOf(JsonPrimitive("recencyDays"))))
                refillResponses[index]?.let { extra ->
                    put(
                        "refill",
                        buildJsonObject {
                            put("callId", extra.result.callId)
                            put("dispatched", extra.result.dispatched)
                            extra.result.errorCode?.let { put("errorCode", it) }
                            extra.result.executionReceipt?.let { put("receipt", it) }
                            put("outcome", extra.outcome)
                            put("outputBudgetExhausted", extra.result.outputBudgetExhausted)
                            put("toolCallBudgetExhausted", extra.result.toolCallBudgetExhausted)
                        }
                    )
                }
                if (recencyDays != null && WebSearchEngineAdapter.forTool(selected[index].realToolName, selected[index].tool.definition)?.approximateRecency == true) put("recencyFilter", "approximate_upstream_range; publication dates may be unknown")
                put("outputBudgetExhausted", response.result.outputBudgetExhausted)
                put("toolCallBudgetExhausted", response.result.toolCallBudgetExhausted)
            }
        }
    }

    private fun aggregateSearchResult(
        callId: String,
        sources: List<JsonObject>,
        envelope: (List<JsonObject>) -> JsonObject,
        merged: SearchMergeResult,
        initial: List<Response>,
        allAttempts: List<Response>,
        refusedByteObservations: Map<String, Int>,
        routeCooldown: (Int) -> Long?
    ): AgentToolResult {
        val observed = initial.filterNot { it.outcome == "policy_skipped" }
        val failed = observed.all { it.result.isError }
        val retryAt = if (failed) {
            val now = clock.millis()
            val observedDeadlines = initial.mapIndexedNotNull { index, response ->
                if (response.outcome !in setOf("cooldown", "challenge", "rate_limited")) return@mapIndexedNotNull null
                // Retain the original deadline on a local precheck, including
                // providers that expose no separate service-health observation.
                routeCooldown(index)?.takeIf { it > now }
            }
            val reported = allAttempts.mapNotNull { (providerPayload(it.result)?.get("cooldownUntil") as? JsonPrimitive)?.contentOrNull?.toLongOrNull() }
            (observedDeadlines + reported).filter { it > now }.minOrNull()
        } else {
            null
        }
        val notice = if (failed) failureNotice(initial, retryAt) else null
        fun explained(document: JsonObject) = if (notice == null) document else JsonObject(document + ("notice" to JsonPrimitive(notice)))
        val content = ToolResultContent.Json(explained(envelope(sources)))
        val retained = ToolResultContent.Json(explained(envelope(merged.retainedSources)))
        val failureCodes = observed.mapNotNull { it.result.errorCode }.distinct()
        val dispatchedAttempts = allAttempts.count { it.result.dispatched }
        val errorCode = when {
            !failed -> null
            observed.isEmpty() -> "NO_SEARCH_ENGINES"
            failureCodes.size == 1 && observed.all { it.result.errorCode != null } -> failureCodes.single()
            // A local budget stopped these attempts before any source was contacted.
            // Preserve each sibling refusal in the engine list and receipt counts.
            dispatchedAttempts == 0 && observed.any { it.result.errorCode == "COMBINED_BUDGET_EXHAUSTED" && it.result.combinedWorkBudgetExhausted } -> "COMBINED_BUDGET_EXHAUSTED"
            dispatchedAttempts == 0 && observed.any { it.result.errorCode == "BUDGET_EXHAUSTED" && (it.result.outputBudgetExhausted || it.result.toolCallBudgetExhausted) } -> "BUDGET_EXHAUSTED"
            else -> "SEARCH_PROVIDERS_UNAVAILABLE"
        }
        val bytesAvailable = if (errorCode == "BUDGET_EXHAUSTED" && dispatchedAttempts == 0) {
            // One value actually seen by this call's local byte guard, not a sum,
            // a provider-supplied field or a later read of shared allowance.
            allAttempts.mapNotNull { response ->
                refusedByteObservations[response.result.callId]?.takeIf {
                    response.result.isError && response.result.errorCode == "BUDGET_EXHAUSTED" && response.result.outputBudgetExhausted && it in 0..1023
                }
            }.minOrNull()
        } else {
            null
        }
        return AgentToolResult(
            callId, content,
            isError = failed,
            errorCode = errorCode,
            dispatched = dispatchedAttempts > 0,
            executionReceipt = buildJsonObject {
                put("schema", "gptmobile.search-operation.v1")
                put("callId", callId)
                put("provider", "selected_search_engines")
                put("phase", "SEARCH_AGGREGATION")
                put(
                    "state",
                    if (!failed) {
                        "COMPLETED"
                    } else if (dispatchedAttempts == 0) {
                        "PRECHECK_REJECTED"
                    } else {
                        "FAILED"
                    }
                )
                put("providerCount", selected.size)
                put("completedProviders", initial.count { !it.result.isError })
                put("attemptCount", allAttempts.size)
                put("dispatchedAttemptCount", dispatchedAttempts)
                if (failed && errorCode != null) {
                    put("errorCode", errorCode)
                    retryAt?.let { put("cooldownUntil", it) }
                    val causes = observed.map { SearchFailureNotice.Failure(it.result.errorCode, (it.result.executionReceipt?.get("httpStatus") as? JsonPrimitive)?.intOrNull) }
                    if (causes.isNotEmpty()) put("failureCause", SearchFailureNotice.cause(causes))
                    SearchFailureNotice.unexplained(causes)?.let { put("unexplainedCode", it.take(80)) }
                    put(
                        "budgetRejectedAttemptCount",
                        allAttempts.count {
                            !it.result.dispatched && it.result.isError && it.result.errorCode in setOf("BUDGET_EXHAUSTED", "COMBINED_BUDGET_EXHAUSTED", "RESULT_BYTE_PREFLIGHT", "SEARCH_EFFORT_EXHAUSTED")
                        }
                    )
                }
                put("returnedSources", sources.size)
                // Partial sources do not settle an uncertain child operation.
                // Keep its original receipt in the body and its barrier here so
                // durable tool/answer owners cannot mistake aggregation for settlement.
                if (allAttempts.any { it.needsReconciliation }) put("requires_reconciliation", true)
                put("retryable", errorCode != null && searchFailureRetryable(errorCode) && allAttempts.none { SearchFailureRecovery.blocked(it.result) })
                put("childCallIds", JsonArray(allAttempts.map { JsonPrimitive(it.result.callId) }))
                bytesAvailable?.let { put("tool_budget_bytes_available", it) }
            },
            retainedContent = retained.takeUnless { it == content },
            outputBudgetExhausted = allAttempts.any { it.result.outputBudgetExhausted },
            outputBudgetScope = allAttempts.map { it.result }.combinedOutputBudgetScope(),
            toolCallBudgetExhausted = allAttempts.any { it.result.toolCallBudgetExhausted },
            combinedWorkBudgetExhausted = allAttempts.any { it.result.combinedWorkBudgetExhausted },
            toolCallBudgetUsed = allAttempts.mapNotNull { it.result.toolCallBudgetUsed }.maxOrNull(),
            toolCallBudgetLimit = allAttempts.mapNotNull { it.result.toolCallBudgetLimit }.maxOrNull(),
            toolCallBudgetConfigured = allAttempts.mapNotNull { it.result.toolCallBudgetConfigured }.maxOrNull(),
            toolCallBudgetReserved = allAttempts.mapNotNull { it.result.toolCallBudgetReserved }.maxOrNull(),
            toolResultBudgetUsedBytes = allAttempts.mapNotNull { it.result.toolResultBudgetUsedBytes }.maxOrNull(),
            toolResultBudgetLimitBytes = allAttempts.mapNotNull { it.result.toolResultBudgetLimitBytes }.maxOrNull(),
            assistMetadata = allAttempts.flatMap { it.result.assistMetadata }.distinct()
        )
    }

    private fun failureNotice(initial: List<Response>, retryAt: Long?): String? = SearchFailureNotice.text(
        initial.mapIndexedNotNull { index, response ->
            if (response.outcome == "policy_skipped") null else SearchFailureNotice.Attempt(selected[index].connectionName ?: "Built-in search", response.outcome, response.result.errorCode)
        },
        selected.size,
        retryAt
    )

    /** Optional page reads cannot discard search results that were already acquired. */
    private suspend fun enrichPages(callId: String, sources: List<JsonObject>, optionalMillis: Long?): JsonObject? {
        val enrich = afterSearch ?: return null
        return try {
            withTimeoutOrNull(minOf(30_000L, optionalMillis ?: Long.MAX_VALUE)) { enrich.invoke(callId, sources) } ?: crawlUnavailable("Page enrichment timed out; search results were preserved.")
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            crawlUnavailable("Page enrichment timed out; search results were preserved.")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            crawlUnavailable("Page enrichment failed; search results were preserved.")
        }
    }

    private fun crawlUnavailable(message: String) = buildJsonObject {
        put("owner", "search")
        put("status", "unavailable")
        put("notice", message)
    }
    private fun resultText(result: AgentToolResult): String = when (val value = result.content) {
        is ToolResultContent.Text -> value.text
        is ToolResultContent.Json -> value.value.toString()
        is ToolResultContent.ResourceLinks -> value.links.joinToString { it.uri }
    }
    private fun resultPayload(result: AgentToolResult): JsonElement = when (val value = result.retainedContent ?: result.content) {
        is ToolResultContent.Json -> value.value
        is ToolResultContent.Text -> parseSearchPayload(value.text)
        is ToolResultContent.ResourceLinks -> JsonArray(
            value.links.map {
                buildJsonObject {
                    put("url", it.uri)
                    put("title", it.name.orEmpty())
                }
            }
        )
    }
    private fun providerPayload(result: AgentToolResult) = searchProviderPayload(resultPayload(result))
    private fun resultSources(result: AgentToolResult) = extractSearchSources(resultPayload(result))

    private fun searchEvidenceOutcome(result: AgentToolResult): String {
        val sources = resultSources(result)
        if (sources.isNotEmpty()) {
            return if (sources.any { SearchUrlIdentity.parse((it["url"] as? JsonPrimitive)?.contentOrNull.orEmpty()) != null }) {
                if ((providerPayload(result)?.get("errors") as? JsonObject)?.isNotEmpty() == true || evidenceHasTruncation(resultPayload(result))) "partial_success" else "success"
            } else {
                "malformed_response"
            }
        }
        val text = (result.content as? ToolResultContent.Text)?.text?.trim()
        if (text != null && (text.isEmpty() || (text.first() in setOf('{', '[') && runCatching { kotlinx.serialization.json.Json.parseToJsonElement(text) }.isFailure && (resultPayload(result) as? JsonArray)?.isEmpty() == true))) return "malformed_response"
        if (text != null && text.firstOrNull() !in setOf('{', '[')) return "unstructured"
        fun emptyEnvelope(value: JsonElement?, depth: Int = 0): Boolean {
            if (depth > 8) return false
            return when (value) {
                is JsonArray -> value.isEmpty() || value.any { emptyEnvelope(it, depth + 1) }
                is JsonObject -> listOf("results", "sources", "web", "data", "organic", "organic_results", "search_results", "items", "result", "structuredContent").any { emptyEnvelope(value[it], depth + 1) }
                else -> false
            }
        }
        return if (emptyEnvelope(resultPayload(result))) "empty" else "unstructured"
    }
}

private fun AgentTool.executionOwner() = (this as? OwnedAgentTool)?.executionOwner ?: AgentToolExecutionOwner.CLIENT

/** Keep explicit media tools available without assigning them to text research. */
internal fun textSearchEligible(name: String): Boolean =
    name.lowercase().split('_', '-', '.').none { it in setOf("image", "images", "photos", "videos") }

internal fun aggregateWebSearch(
    tools: List<ResolvedAgentTool>,
    parallel: Boolean = true,
    deduplicate: Boolean = true,
    afterSearch: (suspend (String, List<JsonObject>) -> JsonObject)? = null,
    canExecute: () -> Boolean = { true },
    remainingBytes: () -> Int = { Int.MAX_VALUE },
    policy: SearchMergePolicy = SearchMergePolicy(dedupeUrls = deduplicate),
    ownerRoute: String = "client",
    configurationRevision: suspend () -> String = { "" },
    budgetSnapshot: (() -> ToolExecutionBudget.Snapshot)? = null,
    afterSearchReadOnly: Boolean = false,
    afterSearchEffect: ToolOperationEffect = if (afterSearchReadOnly) ToolOperationEffect.READ_ONLY else ToolOperationEffect.UNKNOWN
): List<ResolvedAgentTool> {
    val available = aggregateAmazonTools(tools)
    val engines = available.filter { textSearchEligible(it.realToolName) && it.isWebSearchEngine() && it.tool.executionOwner() == AgentToolExecutionOwner.CLIENT }
    if (engines.isEmpty()) return available
    val selected = MultiEngineSearchTool(engines, parallel = parallel, afterSearch = afterSearch, canExecute = canExecute, remainingBytes = remainingBytes, policy = policy, ownerRoute = ownerRoute, configurationRevision = configurationRevision, budgetSnapshot = budgetSnapshot, afterSearchReadOnly = afterSearchReadOnly, afterSearchEffect = afterSearchEffect)
    val aggregate = MeasuredAgentTool(selected, operationEffect = selected.operationEffect)
    val turnSearch = engines.singleOrNull()?.turnSearch
        ?.takeIf { policy.reuseIdenticalRequests && afterSearch == null && selected.operationEffect == ToolOperationEffect.READ_ONLY }
        ?.scoped(policy, configurationRevision)
    return available.filterNot { it in engines } + ResolvedAgentTool(
        aggregate,
        null,
        "Multi-engine search",
        "web_search",
        "web_search",
        operationEffect = selected.operationEffect,
        turnSearch = turnSearch
    )
}
