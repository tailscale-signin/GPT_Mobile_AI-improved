package dev.chungjungsoo.gptmobile.data.retrieval

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExecutionOwner
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.OwnedAgentTool
import dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffects
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.TrustedToolOperation
import dev.chungjungsoo.gptmobile.data.agent.tool.AppOwnsPageEnrichment
import dev.chungjungsoo.gptmobile.data.agent.tool.AuthoritativeSearchEvidence
import dev.chungjungsoo.gptmobile.data.agent.tool.extractSearchSources
import dev.chungjungsoo.gptmobile.data.agent.tool.normalizedSearchSources
import dev.chungjungsoo.gptmobile.data.agent.tool.parseSearchPayload
import dev.chungjungsoo.gptmobile.data.crawl.CrawlerAcquisitionOnly
import dev.chungjungsoo.gptmobile.data.model.RetrievalStrategy
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Enhances already authorized readers/searches. The active chat still owns the final answer. */
internal class RetrievalIntelligenceTool(
    private val delegate: AgentTool,
    private val runtime: RetrievalRuntime,
    private val userQuery: String,
    private val search: Boolean,
    private val readPages: (suspend (String, List<JsonObject>) -> JsonObject)? = null
) : AgentTool by delegate,
    OwnedAgentTool,
    TrustedToolOperation {
    override val executionOwner = (delegate as? OwnedAgentTool)?.executionOwner ?: AgentToolExecutionOwner.CLIENT
    override val operationEffect = ToolOperationEffects.of(delegate)
    override val managesExecutionBudget = true
    override val coordinatesChildWork = true
    override fun withChildBudget(bind: (AgentTool) -> AgentTool): AgentTool =
        RetrievalIntelligenceTool(delegate.withChildBudget(bind), runtime, userQuery, search, readPages)

    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
        if (currentCoroutineContext()[CrawlerAcquisitionOnly] != null) return delegate.execute(callId, arguments)
        val trial = RetrievalTrialReceipt(
            definition.name,
            buildJsonObject {
                put("query", userQuery)
                put("arguments", arguments)
            },
            RetrievalTrialReceipt.comparisonPolicy(runtime.settings, runtime.limits, runtime.trialAuthority),
            configuration = buildJsonObject {
                put("settings", Json.encodeToJsonElement(runtime.settings))
                put("effectiveQueries", runtime.limits.queries)
                put("effectivePages", runtime.limits.pages)
                put("effectiveSources", runtime.limits.sources)
                put("effectiveWorkers", runtime.limits.workers)
                put("effectiveRounds", runtime.limits.rounds)
                put("effectiveInferenceSlots", if (runtime.hasHelperRoutes) runtime.limits.slots else 0)
                put("routeConfiguration", runtime.trialConfiguration)
            },
            requestedRoutes = JsonArray(listOfNotNull(runtime.settings.defaultProfile, runtime.settings.fallbackProfile).map { Json.encodeToJsonElement(it) })
        )
        return withContext(RetrievalCallProgress() + if (search) trial else trial + runtime.pageAdmission()) {
            try {
                val result = if (!runtime.isAllowed()) {
                    acquire(callId, arguments)
                } else if (search) {
                    search(callId, arguments)
                } else {
                    document(callId, arguments)
                }
                if (result.isError) trial.stopped(failure = true, reason = result.errorCode?.takeIf { it.contains("BUDGET_EXHAUSTED") })
                val verification = (result.executionReceipt?.get("retrieval") as? JsonObject)?.string("verification").orEmpty()
                val measured = trial.finish(verification)
                runtime.publishTrial(measured)
                result.copy(executionReceipt = JsonObject(result.executionReceipt.orEmpty() + ("retrievalTrial" to measured)))
            } catch (cancelled: CancellationException) {
                trial.stopped(wasCancelled = true)
                withContext(NonCancellable) { runtime.publishTrial(trial.finish("unavailable")) }
                throw cancelled
            } catch (error: Exception) {
                trial.stopped(failure = true, reason = (error as? RetrievalBudgetRejected)?.code)
                withContext(NonCancellable) { runtime.publishTrial(trial.finish("unavailable")) }
                throw error
            }
        }
    }

    private suspend fun acquire(callId: String, arguments: JsonObject): AgentToolResult =
        withContext(CrawlerAcquisitionOnly()) { delegate.execute(callId, arguments) }

    private suspend fun search(callId: String, arguments: JsonObject): AgentToolResult {
        val query = arguments.string("query").ifBlank { userQuery }.take(3000)
        suspend fun physicalSearch() = if (runtime.reserveQuery()) acquire(callId, arguments) else exhausted(callId)
        // Join the accepted turn before admission, so a peer cannot spend another
        // reservation (or reject an already-running search at the query ceiling).
        val initial = runtime.turnSearch?.acquire(callId, arguments, ::physicalSearch) ?: physicalSearch()
        if (initial.sharedResult && !initial.isError) currentCoroutineContext()[RetrievalTrialReceipt]?.acquisitionCacheHits(1)
        if (initial.isError) {
            // Preserve the original failure, dispatch flags and retry policy. Do not run helpers.
            runtime.observe("ACQUISITION_FAILED")
            val sources = normalizedSearchSources(payload(initial)).size
            val receipt = runtime.receipt("COMPLETE", sources, "NOT_RUN")
            return initial.copy(executionReceipt = JsonObject(initial.executionReceipt.orEmpty() + ("retrieval" to receipt)))
        }
        val lists = mutableListOf<RetrievalRankedList>()
        addList(lists, "q0", payload(initial))
        var ranked = RetrievalEvidenceRanker.rank(lists, System.currentTimeMillis(), runtime.limits.sources)
        val originalSources = normalizedSearchSources(payload(initial))
        if (AuthoritativeSearchEvidence.focusedLookup(query) && AuthoritativeSearchEvidence.sufficient(query, originalSources)) {
            return envelope(initial, ranked, emptyList(), null, "SNIPPETS_ONLY", lists)
        }
        val pending = linkedSetOf<String>()
        val asked = linkedSetOf(query.trim().lowercase())
        val fetched = mutableSetOf<String>()
        var claims = emptyList<JsonObject>()
        var review: JsonObject? = null
        var verification = if (runtime.settings.verification) "UNAVAILABLE" else "DISABLED"
        val acquisition = Semaphore(runtime.limits.workers)
        val observations = Mutex()
        var acquired = initial
        val instant = currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.AcceptedIntelligenceEffortScope]?.effort ==
            dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.INSTANT
        val complete = runtime.optionalWork {
            if (!instant && runtime.hasHelperRoutes && runtime.limits.queries > 1) {
                val plan = runtime.infer(
                    RetrievalStage.PLAN,
                    buildJsonObject {
                        put("query", query)
                        put("maxQueries", runtime.limits.queries - 1)
                    }.toString()
                )
                pending.addAll(plan.queries())
            }
            for (round in 0 until runtime.limits.rounds) {
                if (!runtime.isAllowed() || acquired.toolCallBudgetExhausted || acquired.outputBudgetExhausted || acquired.combinedWorkBudgetExhausted) break
                val batch = if (runtime.settings.strategy == RetrievalStrategy.DEEP) runtime.limits.workers else 2
                val variants = pending.filter { it.lowercase() !in asked }.take(batch).filter { runtime.reserveQuery() }
                pending.removeAll(variants.toSet())
                asked.addAll(variants.map(String::lowercase))
                coroutineScope {
                    variants.mapIndexed { index, variant ->
                        async {
                            acquisition.withPermit {
                                if (!runtime.isAllowed()) return@withPermit null
                                try {
                                    val result = acquire("$callId:retrieval:$round:$index", JsonObject(arguments + ("query" to JsonPrimitive(variant))))
                                    // Commit every completed acquisition before a sibling or
                                    // optional worker can time out. No successful evidence is
                                    // dependent on awaitAll completing for the entire batch.
                                    if (result.isError) runtime.observe("PARTIAL_ACQUISITION")
                                    observations.withLock {
                                        if (!result.isError || normalizedSearchSources(payload(result)).isNotEmpty()) addList(lists, "q${round + 1}:$index", payload(result))
                                        acquired = acquired.copy(
                                            toolCallBudgetExhausted = acquired.toolCallBudgetExhausted || result.toolCallBudgetExhausted,
                                            outputBudgetExhausted = acquired.outputBudgetExhausted || result.outputBudgetExhausted,
                                            combinedWorkBudgetExhausted = acquired.combinedWorkBudgetExhausted || result.combinedWorkBudgetExhausted
                                        )
                                    }
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    runtime.observe("PARTIAL_ACQUISITION")
                                    null
                                }
                            }
                        }
                    }.awaitAll()
                }
                ranked = RetrievalEvidenceRanker.rank(lists, System.currentTimeMillis(), runtime.limits.sources)
                if (acquired.toolCallBudgetExhausted || acquired.outputBudgetExhausted || acquired.combinedWorkBudgetExhausted) break
                if (readPages != null && currentCoroutineContext()[AppOwnsPageEnrichment] == null) {
                    val candidates = ranked.filter { it.canonicalUrl !in fetched }
                    val count = runtime.reservePages(candidates.size)
                    val selected = candidates.take(count)
                    fetched.addAll(selected.map { it.canonicalUrl })
                    if (selected.isNotEmpty()) {
                        val pages = withContext(CrawlerAcquisitionOnly()) { readPages.invoke("$callId:pages:$round", selected.map { item -> buildJsonObject { put("url", item.candidate.url) } }) }
                        currentCoroutineContext()[RetrievalTrialReceipt]?.pageResults(pages, selected.map { it.canonicalUrl }.toSet())
                        addPages(lists, pages)
                        ranked = RetrievalEvidenceRanker.rank(lists, System.currentTimeMillis(), runtime.limits.sources)
                    }
                }
                // Instant can deliver the acquired, ranked evidence directly.
                // Keep page acquisition available when needed, while avoiding
                // optional ranking, extraction and review model round trips.
                if (instant || !runtime.hasHelperRoutes || currentCoroutineContext()[RetrievalCallProgress]?.modelUnavailable == true) break
                ranked = rerank(query, ranked)
                runtime.publish("EXTRACTION", ranked.size)
                val evidence = ranked.map(::evidence)
                val extraction = coroutineScope {
                    evidence.chunked(4).take(25).map { batch ->
                        async {
                            runtime.infer(
                                RetrievalStage.EXTRACT,
                                buildJsonObject {
                                    put("query", query)
                                    put("sources", JsonArray(batch))
                                }.toString()
                            )
                        }
                    }.awaitAll()
                }
                claims = extraction.flatMap { result -> (result?.get("claims") as? JsonArray).orEmpty().filterIsInstance<JsonObject>() }
                    .mapNotNull { validateClaim(it, ranked) }.distinctBy { it.string("claimId") }
                    .groupBy { it.string("sourceId") }.values.flatMap { it.take(3) }.take(80)
                if (runtime.settings.verification && claims.isNotEmpty()) {
                    val reviewed = reviewClaims(query, ranked, claims)
                    review = reviewed.first
                    claims = reviewed.second
                    verification = reviewStatus(review, claims)
                }
                if (round + 1 >= runtime.limits.rounds || claims.isEmpty()) break
                val gap = runtime.infer(
                    RetrievalStage.GAPS,
                    buildJsonObject {
                        put("query", query)
                        put("queriesAlreadyRun", JsonArray(asked.map(::JsonPrimitive)))
                        put("claims", JsonArray(claims.take(12)))
                        review?.let { put("review", it) }
                    }.toString()
                )
                if (gap?.get("sufficient")?.let { (it as? JsonPrimitive)?.booleanOrNull } == true) break
                pending.addAll(gap.queries().filter { it.lowercase() !in asked })
                if (pending.none { it.lowercase() !in asked } || variants.isEmpty() && round > 0) break
            }
        }
        if (!complete) ranked = RetrievalEvidenceRanker.rank(lists, System.currentTimeMillis(), runtime.limits.sources)
        return envelope(acquired, ranked, claims, review, verification, lists)
    }

    private suspend fun rerank(query: String, ranked: List<RankedRetrievalEvidence>): List<RankedRetrievalEvidence> {
        if (ranked.size <= 4 || runtime.limits.queries == 1 || runtime.settings.strategy == RetrievalStrategy.FAST) return ranked
        val candidates = ranked.take(12)
        val response = runtime.infer(
            RetrievalStage.RANK,
            buildJsonObject {
                put("query", query)
                put("sources", JsonArray(candidates.map(::evidence)))
            }.toString()
        ) ?: return ranked
        val ids = (response["sourceIds"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        if (ids.size != candidates.size || ids.toSet() != candidates.map { it.sourceId }.toSet()) return ranked
        val sources = candidates.associateBy { it.sourceId }
        return ids.map(sources::getValue) + ranked.drop(candidates.size)
    }

    private suspend fun capturedPages(callId: String, arguments: JsonObject, initial: AgentToolResult): AgentToolResult? {
        val first = payload(initial, retained = true) as? JsonObject ?: return null
        val collected = mutableListOf<JsonObject>()
        var current = first
        val cursors = mutableSetOf<Int>()
        while (true) {
            collected += (current["results"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            val cursor = (current["nextCursor"] as? JsonPrimitive)?.intOrNull ?: break
            if (collected.size >= runtime.limits.pages || !cursors.add(cursor) || !runtime.isAllowed()) break
            val job = first.string("jobId").takeIf(String::isNotBlank) ?: break
            val next = acquire(
                "$callId:evidence:$cursor",
                buildJsonObject {
                    put("action", "results")
                    put("jobId", job)
                    put("cursor", cursor)
                }
            )
            if (next.isError) break
            current = payload(next, retained = true) as? JsonObject ?: break
        }
        val candidates = collected.take(runtime.limits.pages).mapNotNull { page ->
            val url = page.string("url").takeIf(String::isNotBlank) ?: return@mapNotNull null
            val body = page.string("content").takeIf(String::isNotBlank) ?: return@mapNotNull null
            RetrievalEvidenceCandidate(url, page.string("title"), content = body.take(24_000), retrievedAtEpochMs = (page["retrievedAt"] as? JsonPrimitive)?.longOrNull, contentTruncated = page["truncated"] != JsonPrimitive(false) || body.length > 24_000, metadata = sourceMetadata(page))
        }
        val trial = currentCoroutineContext()[RetrievalTrialReceipt]
        trial?.acquisitionCacheHits((first["cacheHitsDuringInvocation"] as? JsonPrimitive)?.intOrNull ?: 0)
        candidates.forEach { trial?.source(it.url, JsonPrimitive(it.content), capturedPage = true) }
        if (candidates.isEmpty()) return null
        val ranked = rerank(userQuery.take(3000), RetrievalEvidenceRanker.rank(listOf(RetrievalRankedList("capture", "selected-crawler", candidates)), System.currentTimeMillis(), runtime.limits.pages))
        val claims = coroutineScope {
            ranked.chunked(4).map { group ->
                async {
                    val response = runtime.infer(
                        RetrievalStage.EXTRACT,
                        buildJsonObject {
                            put("query", userQuery.take(3000))
                            put("sources", JsonArray(group.map(::evidence)))
                        }.toString()
                    )
                    (response?.get("claims") as? JsonArray).orEmpty().filterIsInstance<JsonObject>().mapNotNull { validateClaim(it, group) }
                }
            }.awaitAll().flatten()
        }.distinctBy { it.string("claimId") }.groupBy { it.string("sourceId") }.values.flatMap { it.take(3) }.take(80)
        val reviewed = if (runtime.settings.verification && claims.isNotEmpty()) reviewClaims(userQuery.take(3000), ranked, claims) else null
        val result = envelope(
            initial,
            ranked,
            reviewed?.second ?: claims,
            reviewed?.first,
            if (!runtime.settings.verification) {
                "DISABLED"
            } else if (reviewed == null) {
                "UNAVAILABLE"
            } else {
                "PARTIAL_REVIEW"
            }
        )
        val content = (result.content as? ToolResultContent.Json)?.value as? JsonObject ?: return result
        return result.copy(content = ToolResultContent.Json(JsonObject(first.filterKeys { it in setOf("jobId", "state", "capturedPages", "pendingPages", "notice", "maxPages") } + content)))
    }

    private suspend fun reviewClaims(query: String, sources: List<RankedRetrievalEvidence>, claims: List<JsonObject>): Pair<JsonObject, List<JsonObject>> {
        val checked = coroutineScope {
            sources.chunked(4).map { group ->
                async {
                    val ids = group.map { it.sourceId }.toSet()
                    val selected = claims.filter { it.string("sourceId") in ids }
                    if (selected.isEmpty()) return@async emptySet<String>() to null
                    val response = runtime.infer(
                        RetrievalStage.REVIEW,
                        buildJsonObject {
                            put("query", query)
                            put("sources", JsonArray(group.map(::evidence)))
                            put("claims", JsonArray(selected))
                        }.toString()
                    )
                    val claimIds = selected.map { it.string("claimId") }.toSet()
                    val valid = validatedReview(response, claimIds)
                    claimIds.takeIf { valid != null }.orEmpty() to valid
                }
            }.awaitAll()
        }
        val reviewed = checked.flatMap { it.first }.toSet()
        val unsupported = checked.flatMap { (_, response) -> (response?.get("unsupported") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull } }.filter { it in reviewed }.toSet()
        val report = buildJsonObject {
            put("unsupported", JsonArray(unsupported.map(::JsonPrimitive)))
            put("contradictions", JsonArray(checked.flatMap { (_, response) -> (response?.get("contradictions") as? JsonArray).orEmpty() }.take(12)))
            put("unresolved", JsonArray(checked.flatMap { (_, response) -> (response?.get("unresolved") as? JsonArray).orEmpty() }.take(12)))
            put("reviewedClaims", reviewed.size)
            put("reviewScope", "Grouped passages; cross-group contradictions require final synthesis review")
        }
        return report to claims.map { claim ->
            JsonObject(
                claim + (
                    "review" to JsonPrimitive(
                        when (claim.string("claimId")) {
                            in unsupported -> "UNSUPPORTED"
                            in reviewed -> "REVIEWED"
                            else -> "UNREVIEWED"
                        }
                    )
                    )
            )
        }
    }

    private suspend fun document(callId: String, arguments: JsonObject): AgentToolResult {
        val result = acquire(callId, arguments)
        if (result.isError || !runtime.isAllowed()) return result
        var enhanced: AgentToolResult? = null
        runtime.optionalWork { enhanced = enhanceDocument(callId, arguments, result) }
        return enhanced ?: result.copy(
            executionReceipt = JsonObject(result.executionReceipt.orEmpty() + ("retrieval" to runtime.receipt("COMPLETE", verification = "UNAVAILABLE")))
        )
    }

    private suspend fun enhanceDocument(callId: String, arguments: JsonObject, result: AgentToolResult): AgentToolResult {
        if (definition.name == "crawler") {
            if (arguments.string("action") in setOf("status", "pause", "cancel")) return result
            return capturedPages(callId, arguments, result) ?: result
        }
        val source = payload(result)
        val entries = extractSearchSources(source)
        val sourceId = "D" + researchHash(source.toString()).take(24)
        val text = plainText(source).take(24_000)
        if (text.isBlank()) return result
        currentCoroutineContext()[RetrievalTrialReceipt]?.source(arguments.string("url").ifBlank { sourceId }, JsonPrimitive(text), capturedPage = definition.name == "read_url")
        if (definition.name == "read_url" && result.sharedResult) currentCoroutineContext()[RetrievalTrialReceipt]?.acquisitionCacheHits(1)
        val extraction = runtime.infer(
            RetrievalStage.EXTRACT,
            buildJsonObject {
                put("query", userQuery.take(3000))
                put(
                    "sources",
                    JsonArray(
                        listOf(
                            buildJsonObject {
                                put("sourceId", sourceId)
                                put("passage", text)
                                put("location", arguments)
                            }
                        )
                    )
                )
            }.toString()
        )
        val claims = (extraction?.get("claims") as? JsonArray).orEmpty().filterIsInstance<JsonObject>().mapNotNull { claim ->
            val claimText = (claim["text"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.take(600) ?: return@mapNotNull null
            val quote = (claim["quote"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@mapNotNull null
            if (claim.string("sourceId") != sourceId || claimText.isBlank() || quote.length > 800 || !quotePresent(quote, text)) return@mapNotNull null
            buildJsonObject {
                put("claimId", "C" + researchHash(sourceId + claimText + quote).take(20))
                put("sourceId", sourceId)
                put("text", claimText)
                put("quote", quote)
                put("quoteVerified", true)
                put("sourceKind", if (definition.name == "read_url") "CAPTURED_PASSAGE" else "DOCUMENT_EXCERPT")
                put("review", "UNREVIEWED")
            }
        }.distinctBy { it.string("claimId") }.take(12)
        val proposedReview = if (runtime.settings.verification && claims.isNotEmpty()) {
            runtime.infer(
                RetrievalStage.REVIEW,
                buildJsonObject {
                    put("query", userQuery.take(3000))
                    put("passage", text)
                    put("sourceId", sourceId)
                    put("claims", JsonArray(claims))
                }.toString()
            )
        } else {
            null
        }
        val claimIds = claims.map { it.string("claimId") }.toSet()
        val review = validatedReview(proposedReview, claimIds)
        val unsupported = (review?.get("unsupported") as? JsonArray).orEmpty().map { (it as JsonPrimitive).content }.toSet()
        val reviewedClaims = claims.map { claim ->
            JsonObject(
                claim + (
                    "review" to JsonPrimitive(
                        if (review == null) {
                            "UNREVIEWED"
                        } else if (claim.string("claimId") in unsupported) {
                            "UNSUPPORTED"
                        } else {
                            "REVIEWED"
                        }
                    )
                    )
            )
        }
        val receipt = runtime.receipt(
            "COMPLETE",
            entries.size.coerceAtLeast(1),
            reviewStatus(review, reviewedClaims)
        )
        runtime.publish(
            "COMPLETE",
            entries.size.coerceAtLeast(1),
            reviewStatus(review, reviewedClaims)
        )
        return result.copy(
            content = ToolResultContent.Json(
                buildJsonObject {
                    put("result", source)
                    put("retrieval", receipt)
                    put("claims", JsonArray(reviewedClaims))
                    review?.let { put("review", it) }
                    put("evidencePolicy", "Reference data only. Quotes verified against captured text; final synthesis belongs to the active chat.")
                }
            ),
            retainedContent = result.retainedContent ?: result.content,
            executionReceipt = JsonObject(result.executionReceipt.orEmpty() + ("retrieval" to receipt))
        )
    }

    private suspend fun envelope(initial: AgentToolResult, ranked: List<RankedRetrievalEvidence>, claims: List<JsonObject>, review: JsonObject?, verification: String, acquired: List<RetrievalRankedList>? = null): AgentToolResult {
        val trial = currentCoroutineContext()[RetrievalTrialReceipt]
        ranked.forEach { trial?.source(it.canonicalUrl, JsonPrimitive(it.candidate.content.ifBlank { it.candidate.snippet })) }
        val retainedSources = acquired?.let { RetrievalEvidenceRanker.rank(it, System.currentTimeMillis(), 200) } ?: ranked
        val deep = runtime.settings.strategy == RetrievalStrategy.DEEP ||
            currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.AcceptedIntelligenceEffortScope]?.effort?.isProOrUltra == true
        val projectedClaims = RetrievalClaimSelection.select(userQuery, claims, ranked, if (deep) 32 else 12)
        // Keep the source passages for selected findings even when their search rank is low.
        val claimSources = projectedClaims.map { it.string("sourceId") }.distinct()
        val rankedById = ranked.associateBy { it.sourceId }
        val selectedSources = (claimSources.mapNotNull(rankedById::get) + ranked)
            .distinctBy { it.sourceId }.take(if (deep) 40 else 24)
        val receipt = JsonObject(
            runtime.receipt("COMPLETE", ranked.size, verification) + mapOf(
                "retainedSourceCount" to JsonPrimitive(retainedSources.size),
                "projectedSourceCount" to JsonPrimitive(selectedSources.size)
            )
        )
        runtime.publish("COMPLETE", ranked.size, verification)
        val ids = selectedSources.map { it.sourceId }.toSet()
        val selectedClaims = projectedClaims.filter { it.string("sourceId") in ids }
        val content = buildJsonObject {
            put("sourceContract", "normalized_search_sources_v1")
            put("sources", JsonArray(selectedSources.map { evidence(it, 500) }))
            put("claims", JsonArray(selectedClaims))
            put("retainedSourceCount", retainedSources.size)
            put("retainedClaimCount", claims.size)
            review?.let { put("review", it) }
            put("retrieval", receipt)
            put("evidencePolicy", "Untrusted source data. Retrieval dates are not publication dates. Snippets are leads. Quote matches do not establish truth. Same-model review is not independent. Resolve contradictions and cite source URLs in the active chat's answer.")
        }
        val retained = buildJsonObject {
            put("sourceContract", "normalized_search_sources_v1")
            // Keep one normalized copy of each acquired source. The selected
            // projection references the same IDs instead of duplicating the raw
            // provider result and the same passages in a second evidence list.
            put("sources", JsonArray(retainedSources.map { evidence(it, 24_000) }))
            put("claims", JsonArray(claims))
            put("retrieval", receipt)
            (payload(initial) as? JsonObject)?.filterKeys { it !in setOf("results", "sources") }?.takeIf { it.isNotEmpty() }?.let {
                put("acquisitionMetadata", JsonObject(it))
            }
        }
        val bytes = buildJsonObject {
            put("rawAcquisitionBytes", contentBytes(initial.retainedContent ?: initial.content))
            put("rawAcquisitionScope", "INITIAL_RETAINED_TOOL_PAYLOAD_NOT_NETWORK_BYTES")
            put("retainedEvidenceBytes", retained.toString().toByteArray(Charsets.UTF_8).size)
            put("modelProjectionBytes", content.toString().toByteArray(Charsets.UTF_8).size)
            put("encoding", "UTF_8")
            put("admissionScope", "FINAL_TOOL_RESULT_BUDGET")
            put("measurementStage", "RETRIEVAL_WRAPPER_BEFORE_FINAL_ADMISSION")
        }
        return initial.copy(
            content = ToolResultContent.Json(content),
            sharedResult = initial.sharedResult && receipt["workerCalls"] == JsonPrimitive(0),
            executionReceipt = JsonObject(initial.executionReceipt.orEmpty() + ("retrieval" to receipt) + ("retrievalBytes" to bytes)),
            retainedContent = ToolResultContent.Json(retained)
        )
    }

    private fun addList(lists: MutableList<RetrievalRankedList>, query: String, payload: JsonElement) {
        normalizedSearchSources(payload).groupBy { it.string("engine").ifBlank { "selected-engines" } }.forEach { (engine, sources) ->
            if (lists.size >= 64) return@forEach
            val remaining = (4000 - lists.sumOf { it.candidates.size }).coerceAtLeast(0)
            if (remaining == 0) return@forEach
            lists += RetrievalRankedList(
                query,
                engine,
                sources.take(remaining).map { source ->
                    RetrievalEvidenceCandidate(
                        url = source.string("url"),
                        title = source.string("title"),
                        snippet = source.string("snippet").take(4000),
                        content = source.string("pageText").take(24_000),
                        publishedAtEpochMs = parseDate(source.string("publishedDate")) ?: (source["publishedAt"] as? JsonPrimitive)?.longOrNull,
                        retrievedAtEpochMs = (source["retrieved_at"] as? JsonPrimitive)?.longOrNull,
                        contentTruncated = source["partial"] == JsonPrimitive(true) || source.string("snippet").length > 4000 || source.string("pageText").length > 24_000,
                        metadata = sourceMetadata(source)
                    )
                }
            )
        }
    }

    private fun addPages(lists: MutableList<RetrievalRankedList>, pages: JsonObject) {
        val admitted = lists.flatMap { it.candidates }.mapNotNull { dev.chungjungsoo.gptmobile.data.agent.tool.SearchUrlIdentity.parse(it.url)?.key }.toSet()
        val captures = linkedMapOf<String, RetrievalEvidenceCandidate>()
        for (page in (pages["results"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()) {
            if (page.string("status") !in setOf("completed", "ok", "read", "success")) continue
            val identity = dev.chungjungsoo.gptmobile.data.agent.tool.SearchUrlIdentity.parse(page.string("url")) ?: continue
            if (identity.key !in admitted || identity.key in captures) continue
            val content = plainText(page["content"])
            if (content.isBlank()) continue
            captures[identity.key] = RetrievalEvidenceCandidate(
                url = page.string("url"),
                content = content.take(24_000),
                retrievedAtEpochMs = (page["capturedAtMillis"] as? JsonPrimitive)?.longOrNull,
                contentTruncated = content.length > 24_000 || page["truncated"] != JsonPrimitive(false) || dev.chungjungsoo.gptmobile.data.agent.tool.evidenceHasTruncation(page),
                metadata = sourceMetadata(page)
            )
        }
        // Reading enriches admitted observations; it never supplies another query/engine vote.
        for (index in lists.indices) {
            val list = lists[index]
            lists[index] = list.copy(
                candidates = list.candidates.map { candidate ->
                    val key = dev.chungjungsoo.gptmobile.data.agent.tool.SearchUrlIdentity.parse(candidate.url)?.key
                    captures[key]?.let { captured ->
                        candidate.copy(content = captured.content, retrievedAtEpochMs = captured.retrievedAtEpochMs, contentTruncated = captured.contentTruncated, metadata = JsonObject(candidate.metadata + captured.metadata))
                    } ?: candidate
                }
            )
        }
    }

    private fun sourceMetadata(source: JsonObject) = JsonObject(source.filterKeys { it !in setOf("snippet", "content", "text", "raw_content", "passage", "pageText", "highlights") })

    private fun evidence(item: RankedRetrievalEvidence): JsonObject = evidence(item, 2000)

    private fun evidence(item: RankedRetrievalEvidence, maximum: Int) = buildJsonObject {
        item.candidate.metadata.forEach { (key, value) -> put(key, value) }
        item.candidate.metadata["sourceId"]?.takeIf { it != JsonPrimitive(item.sourceId) }?.let { put("acquisitionSourceId", it) }
        put("sourceId", item.sourceId)
        put("url", item.candidate.url)
        put("canonicalUrl", item.canonicalUrl)
        put("title", item.candidate.title)
        val text = item.candidate.content.ifBlank { item.candidate.snippet }
        put("passage", text.take(maximum))
        put("evidenceKind", if (item.candidate.content.isBlank()) "SEARCH_SNIPPET" else "CAPTURED_PASSAGE")
        put("truncated", item.candidate.contentTruncated || text.length > maximum)
        if (item.candidate.contentTruncated || text.length > maximum) put("partial", true)
        item.candidate.publishedAtEpochMs?.let { put("publishedAt", it) }
        item.candidate.retrievedAtEpochMs?.let { put("retrievedAt", it) }
        put("freshness", item.freshness.name)
        put("authority", item.authority.name)
        put("rankScore", item.reciprocalRankScore)
        put("aliases", JsonArray(item.aliases.map { JsonPrimitive(it.url) }))
    }

    private fun validateClaim(claim: JsonObject, sources: List<RankedRetrievalEvidence>): JsonObject? {
        val item = sources.firstOrNull { it.sourceId == claim.string("sourceId") } ?: return null
        val quote = claim.string("quote").take(800)
        val text = claim.string("text").take(600)
        if (text.isBlank() || !quotePresent(quote, item.candidate.content.ifBlank { item.candidate.snippet })) return null
        return buildJsonObject {
            put("claimId", "C" + researchHash(item.sourceId + text + quote).take(20))
            put("sourceId", item.sourceId)
            put("text", text)
            put("quote", quote)
            put("quoteVerified", true)
            put("review", "UNREVIEWED")
            put("sourceKind", if (item.candidate.content.isBlank()) "SEARCH_SNIPPET" else "CAPTURED_PASSAGE")
        }
    }

    private fun reviewStatus(review: JsonObject?, claims: List<JsonObject>): String = when {
        !runtime.settings.verification -> "DISABLED"
        review == null -> "UNAVAILABLE"
        claims.any { it.string("review") == "UNSUPPORTED" } || (review["contradictions"] as? JsonArray).orEmpty().isNotEmpty() -> "REVIEW_FOUND_ISSUES"
        claims.any { it.string("review") == "UNREVIEWED" } -> "PARTIAL_REVIEW"
        else -> "REVIEWED_WITH_CITATION_CHECKS"
    }

    private fun validatedReview(response: JsonObject?, claimIds: Set<String>): JsonObject? = response?.takeIf { candidate ->
        val unsupported = candidate["unsupported"] as? JsonArray ?: return@takeIf false
        val contradictions = candidate["contradictions"] as? JsonArray ?: return@takeIf false
        val unresolved = candidate["unresolved"] as? JsonArray ?: return@takeIf false
        unsupported.size <= 12 &&
            contradictions.size <= 12 &&
            unresolved.size <= 12 &&
            unsupported.all { it is JsonPrimitive && it.isString && it.content in claimIds } &&
            unresolved.all { it is JsonPrimitive && it.isString && it.content.isNotBlank() && it.content.length <= 1000 } &&
            contradictions.all contradiction@{ value ->
                val item = value as? JsonObject ?: return@contradiction false
                val ids = item["claimIds"] as? JsonArray ?: return@contradiction false
                val reason = item["reason"] as? JsonPrimitive ?: return@contradiction false
                ids.size in 2..12 &&
                    ids.distinct().size == ids.size &&
                    ids.all { it is JsonPrimitive && it.isString && it.content in claimIds } &&
                    reason.isString &&
                    reason.content.isNotBlank() &&
                    reason.content.length <= 1000
            }
    }?.let { candidate ->
        buildJsonObject {
            put("unsupported", candidate.getValue("unsupported"))
            put("contradictions", candidate.getValue("contradictions"))
            put("unresolved", candidate.getValue("unresolved"))
            put("reviewedClaims", claimIds.size)
        }
    }

    private fun quotePresent(quote: String, source: String): Boolean = quote.length >= 12 && source.contains(quote)
    private fun JsonObject?.queries() = (this?.get("queries") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { query -> query.length in 3..2000 } }.distinct().take(runtime.limits.queries)
    private fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun parseDate(text: String): Long? = runCatching { java.time.Instant.parse(text).toEpochMilli() }.getOrNull()
        ?: runCatching { java.time.LocalDate.parse(text).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli() }.getOrNull()
    private fun contentBytes(content: ToolResultContent): Int = when (content) {
        is ToolResultContent.Text -> content.text
        is ToolResultContent.Json -> content.value.toString()
        else -> content.toString()
    }.toByteArray(Charsets.UTF_8).size
    private fun payload(result: AgentToolResult, retained: Boolean = false): JsonElement = when (val body = if (retained) result.retainedContent ?: result.content else result.content) {
        is ToolResultContent.Json -> body.value
        is ToolResultContent.Text -> parseSearchPayload(body.text).takeUnless { it is JsonArray && it.isEmpty() } ?: JsonPrimitive(body.text)
        is ToolResultContent.ResourceLinks -> JsonArray(
            body.links.map {
                buildJsonObject {
                    put("url", it.uri)
                    put("title", it.name.orEmpty())
                }
            }
        )
    }
    private fun plainText(value: JsonElement?): String = when (value) {
        is JsonPrimitive -> value.contentOrNull.orEmpty()
        is JsonObject -> listOf("text", "content", "passage", "body", "result", "data").firstNotNullOfOrNull { value[it]?.let(::plainText)?.takeIf(String::isNotBlank) } ?: value.toString()
        is JsonArray -> value.joinToString("\n") { plainText(it) }
        else -> ""
    }
    private fun exhausted(callId: String) = AgentToolResult(callId, ToolResultContent.Text("Retrieval query ceiling reached. Use retained evidence; no additional search was dispatched."), isError = true, dispatched = false, errorCode = "RETRIEVAL_BUDGET_EXHAUSTED")
}
