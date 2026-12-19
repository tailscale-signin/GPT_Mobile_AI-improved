package dev.chungjungsoo.gptmobile.data.crawl

import dev.chungjungsoo.gptmobile.data.model.CrawlerIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.CrawlerProcessingStrategy
import dev.chungjungsoo.gptmobile.data.model.isPrivateDestination
import dev.chungjungsoo.gptmobile.data.network.NetworkClient
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayCrawlerClient
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayCrawlerTransport
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

@Serializable
internal data class CrawlerAnalysisCheckpoint(
    val evidenceScope: String,
    val chatId: Int,
    val operationId: String,
    val state: String,
    val analysis: CrawlerPageAnalysis? = null,
    val updatedAt: Long = System.currentTimeMillis(),
    val sourceId: String = "",
    val sourceUrl: String = "",
    val rootRunId: String = "",
    val comparisonContext: String = ""
)

/** All semantic roles share one admission, one immutable source, and a durable inference identity. */
internal class CrawlerIntelligenceController(
    private val store: CrawlStore,
    private val scope: CrawlScope,
    val settings: CrawlerIntelligenceSettings,
    private val selection: CrawlerProfileSelection,
    private val gateway: GatewayCrawlerTransport?,
    private val allowed: suspend () -> Boolean,
    private val fallback: CrawlerProfileSelection? = null
) {
    private val slots = Semaphore(settings.inferenceSlots.coerceIn(1, 2))
    val policyIdentity: String = crawlHash(Json.encodeToString(settings) + identity(selection) + identity(fallback))
    val initialProgress: CrawlerIntelligenceProgress get() = CrawlerIntelligenceProgress(settings.strategy, selection.worker?.uid, selection.worker?.name.orEmpty(), notice = selection.reason.orEmpty(), acquisitionLimit = settings.acquisitionWorkers, inferenceLimit = settings.inferenceSlots, cloudBudgetMicros = settings.cloudBudgetMicros)

    suspend fun process(page: CrawlPage, query: String): CrawlPage {
        val scope = kotlinx.coroutines.currentCoroutineContext()[CrawlerRunContext]?.scopeFor(this.scope) ?: this.scope
        check(allowed()) { "Crawler permission changed" }
        val deterministic = CrawlerEvidenceVerifier.deterministic(page, query, settings.verification)
        // An outer retrieval worker owns semantic processing for acquisition-only source calls.
        if (kotlinx.coroutines.currentCoroutineContext()[CrawlerAcquisitionOnly] != null) return page.copy(analysis = deterministic)
        val needsAI = settings.enabled &&
            !settings.deterministicOnly &&
            when (settings.strategy) {
                CrawlerProcessingStrategy.FAST -> deterministic.relevant && page.content.length > 16_000
                CrawlerProcessingStrategy.ADAPTIVE -> !deterministic.relevant || page.content.length > 2400 || CrawlerEvidenceVerifier.queryTerms(query).size > 2
                CrawlerProcessingStrategy.DEEP -> true
            }
        if (!needsAI) return page.copy(analysis = deterministic)
        if (selection.worker == null || selection.gateway == null || gateway == null) return page.copy(analysis = deterministic.copy(notice = selection.reason ?: "Crawler AI is unavailable; retained deterministic passages only."))
        val selected = try {
            val capabilities = gateway.capabilities(config(selection))
            check(capabilities?.supported == true) { "The selected Gateway has not advertised Crawler Intelligence." }
            selection
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            // A capability read cannot submit inference. Only the explicitly saved alternative may be considered.
            fallback?.takeIf { it.worker != null && it.gateway != null && it.reason == null }
                ?: return page.copy(analysis = deterministic.copy(notice = "Gateway capability check unavailable. No AI request or cloud fallback was dispatched."))
        }
        val cacheKey = crawlHash("${scope.evidenceScope}:${crawlHash(query)}:${crawlHash(page.content)}:${identity(selected)}:$policyIdentity")
        return locks.computeIfAbsent(cacheKey) { Mutex() }.withLock {
            check(allowed()) { "Crawler permission changed" }
            val priorSources = store.list(scope).filter { it.scope.turnId == scope.turnId }.flatMap { it.pageIds }.distinct().mapNotNull { store.page(scope, it) }
                .filter { it.analysis?.method == "GATEWAY_SEMANTIC_EXTRACTION" && crawlHash(it.content) != crawlHash(page.content) }
            val comparisonContext = crawlHash(priorSources.map { "${it.sourceId}:${crawlHash(it.content)}" }.sorted().joinToString("|"))
            val saved = store.analysis(cacheKey, scope)
            val retainedComparisons = saved?.analysis?.comparisons.orEmpty().all { comparison -> priorSources.any { source -> source.sourceId == comparison.rightSourceId && crawlHash(source.content) == comparison.rightContentHash && source.content.contains(comparison.rightPassage) } }
            if (settings.caching && CrawlHttpCache.reusable(page) && saved?.state == "COMPLETED" && saved.analysis != null && saved.comparisonContext == comparisonContext && retainedComparisons) {
                val sameResearchRequest = saved.rootRunId == crawlHash("${scope.profileUid}:${scope.turnId}")
                val analysis = saved.analysis.copy(
                    findings = saved.analysis.findings.map { it.copy(sourceId = page.sourceId, sourceUrl = page.finalUrl, retrievedAt = page.retrievedAt) },
                    comparisons = saved.analysis.comparisons.map { it.copy(leftSourceId = page.sourceId, leftUrl = page.finalUrl) },
                    cacheHit = true,
                    inputTokens = 0,
                    outputTokens = 0,
                    spentCloudMicros = if (sameResearchRequest) saved.analysis.spentCloudMicros else 0,
                    reservedCloudMicros = if (sameResearchRequest) saved.analysis.reservedCloudMicros else 0,
                    cloudUsageKnown = if (sameResearchRequest) saved.analysis.cloudUsageKnown else true,
                    cloudReceipt = saved.analysis.cloudReceipt?.takeIf { sameResearchRequest }
                )
                check(analysis.findings.all { CrawlerEvidenceVerifier.validate(page, it) }) { "Cached crawler passages no longer match" }
                check(allowed()) { "Crawler permission changed before cached evidence delivery" }
                return@withLock page.copy(analysis = analysis)
            }
            val operationId = saved?.takeIf { it.state != "COMPLETED" }?.operationId
                ?: crawlHash("${scope.profileUid}:${scope.turnId}:$cacheKey:$comparisonContext:${if (settings.caching && CrawlHttpCache.reusable(page)) "cached" else page.retrievedAt}")
            val checkpoint = CrawlerAnalysisCheckpoint(scope.evidenceScope, scope.chatId, operationId, "DISPATCHING", sourceId = saved?.takeIf { it.state != "COMPLETED" }?.sourceId?.ifBlank { null } ?: page.sourceId, sourceUrl = saved?.takeIf { it.state != "COMPLETED" }?.sourceUrl?.ifBlank { null } ?: page.finalUrl, rootRunId = saved?.takeIf { it.state != "COMPLETED" }?.rootRunId?.ifBlank { null } ?: crawlHash("${scope.profileUid}:${scope.turnId}"), comparisonContext = saved?.takeIf { it.state != "COMPLETED" }?.comparisonContext ?: comparisonContext)
            var dispatchPossible = saved?.state in setOf("DISPATCHING", "UNKNOWN")
            val response = try {
                slots.withPermit {
                    CrawlerResourcePool.infer(settings.inferenceSlots) {
                        check(allowed()) { "Crawler permission changed" }
                        if (saved?.state in setOf("DISPATCHING", "UNKNOWN")) {
                            gateway.observe(config(selected), operationId) ?: error("The original inference result is not yet available")
                        } else {
                            // Commit before transport. A lost response cannot turn a resume into a new paid request.
                            store.saveAnalysis(cacheKey, scope, checkpoint)
                            dispatchPossible = true
                            gateway.infer(config(selected), request(scope, selected, page, query, operationId))
                        }
                    }
                }
            } catch (cancel: CancellationException) {
                if (dispatchPossible) {
                    withContext(NonCancellable) {
                        store.saveAnalysis(cacheKey, scope, checkpoint.copy(state = "UNKNOWN"))
                        runCatching { gateway.cancel(config(selected), operationId) }
                    }
                }
                throw cancel
            } catch (_: Exception) {
                if (dispatchPossible) store.saveAnalysis(cacheKey, scope, checkpoint.copy(state = "UNKNOWN"))
                return@withLock page.copy(analysis = deterministic.copy(method = "INFERENCE_PENDING", cloudUsageKnown = !dispatchPossible, notice = "Original Gateway inference needs reconciliation; no replacement request was sent."))
            }
            check(allowed()) { "Crawler permission changed before evidence delivery" }
            val payload = response["result"] as? JsonObject ?: response
            val receipt = runCatching { accountingReceipt(selected, checkpoint.rootRunId, payload) }.getOrNull()
            val rejection = response["error"] as? JsonObject
            if ((rejection?.get("dispatchState") as? JsonPrimitive)?.contentOrNull == "not_dispatched") {
                val code = (rejection["code"] as? JsonPrimitive)?.contentOrNull.orEmpty().take(80)
                val stopped = deterministic.copy(
                    method = "AI_NOT_DISPATCHED",
                    notice = "Gateway declined AI processing before dispatch: $code. Retained deterministic source passages.",
                    cloudReceipt = receipt,
                    spentCloudMicros = receipt?.spentCloudMicros ?: 0,
                    reservedCloudMicros = receipt?.reservedCloudMicros ?: 0,
                    cloudUsageKnown = receipt?.cloudUsageKnown ?: true
                )
                store.saveAnalysis(cacheKey, scope, checkpoint.copy(state = "COMPLETED", analysis = stopped))
                return@withLock page.copy(analysis = stopped)
            }
            val analysis = try {
                val originalPage = page.copy(sourceId = checkpoint.sourceId, finalUrl = checkpoint.sourceUrl)
                val verified = verify(scope, payload, selected, originalPage, query, operationId, receipt)
                verified.copy(findings = verified.findings.map { it.copy(sourceId = page.sourceId, sourceUrl = page.finalUrl, retrievedAt = page.retrievedAt) }, comparisons = verified.comparisons.map { it.copy(leftSourceId = page.sourceId, leftUrl = page.finalUrl) })
            } catch (_: Exception) {
                store.saveAnalysis(cacheKey, scope, checkpoint.copy(state = "UNKNOWN"))
                return@withLock page.copy(
                    analysis = deterministic.copy(
                        method = "INFERENCE_PENDING",
                        cloudUsageKnown = false,
                        notice = "Gateway evidence did not pass source and operation validation.",
                        cloudReceipt = receipt,
                        spentCloudMicros = receipt?.spentCloudMicros ?: 0,
                        reservedCloudMicros = receipt?.reservedCloudMicros ?: 0
                    )
                )
            }
            store.saveAnalysis(cacheKey, scope, checkpoint.copy(state = "COMPLETED", analysis = analysis))
            page.copy(analysis = analysis)
        }
    }

    private fun request(scope: CrawlScope, selected: CrawlerProfileSelection, page: CrawlPage, query: String, operationId: String): JsonObject = buildJsonObject {
        val worker = requireNotNull(selected.worker)
        put("schemaVersion", 1)
        put("operationId", operationId)
        put("rootRunId", crawlHash("${scope.profileUid}:${scope.turnId}"))
        put("policyFingerprint", scope.revision)
        put("profileUid", worker.uid)
        put("model", worker.model)
        put("expectedRouteKind", if (worker.isPrivateDestination()) "local" else "cloud")
        put("credentialScope", identity(selected))
        put("strategy", settings.strategy.name.lowercase())
        put("query", query)
        put(
            "source",
            buildJsonObject {
                put("url", page.finalUrl)
                put("sourceId", page.sourceId)
                put("contentHash", crawlHash(page.content))
                put("text", page.content)
                put("fetchedAt", page.retrievedAt / 1000.0)
            }
        )
        put("maxInputTokens", 8192)
        put("maxOutputTokens", minOf(worker.maxTokens ?: 1536, 1536).coerceAtLeast(1))
        put("cloudBudgetMicrousd", settings.cloudBudgetMicros)
        put("allowCloud", settings.allowCloudProcessing)
        put("verification", settings.verification)
        put("caching", settings.caching && CrawlHttpCache.reusable(page))
        put("freshnessSeconds", if (settings.caching && CrawlHttpCache.reusable(page)) CrawlHttpCache.freshnessSeconds(page) else 0)
    }

    private fun accountingReceipt(selected: CrawlerProfileSelection, rootRunId: String, response: JsonObject): CrawlerCloudReceipt? {
        val revision = (response["accountingRevision"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 } ?: return null
        val receivedRoot = (response["rootRunId"] as? JsonPrimitive)?.contentOrNull
        require(receivedRoot == null || receivedRoot == rootRunId)
        val spent = requireNotNull((response["spentCloudMicrousd"] as? JsonPrimitive)?.longOrNull)
        val reserved = requireNotNull((response["reservedCloudMicrousd"] as? JsonPrimitive)?.longOrNull)
        require(spent >= 0 && reserved >= 0 && spent <= settings.cloudBudgetMicros && reserved <= settings.cloudBudgetMicros - spent)
        val gateway = requireNotNull(selected.gateway)
        val uri = java.net.URI(gateway.apiUrl)
        val origin = "${uri.scheme.lowercase()}://${uri.host.lowercase()}:${if (uri.port >= 0) {
            uri.port
        } else if (uri.scheme == "https") {
            443
        } else {
            80
        }}"
        val ledgerScope = crawlHash("$origin:${gateway.token.orEmpty()}")
        val status = (response["costStatus"] as? JsonPrimitive)?.contentOrNull
        return CrawlerCloudReceipt(ledgerScope, rootRunId, revision, spent, reserved, reserved == 0L && status !in setOf("usage_unknown", "reserved_unknown", "unknown_charge_retained", "provider_receipt_exceeded_reservation"))
    }

    private suspend fun verify(scope: CrawlScope, response: JsonObject, selected: CrawlerProfileSelection, page: CrawlPage, query: String, operationId: String, receipt: CrawlerCloudReceipt?): CrawlerPageAnalysis {
        val worker = requireNotNull(selected.worker)
        fun text(key: String) = (response[key] as? JsonPrimitive)?.contentOrNull
        require(response["schemaVersion"] == JsonPrimitive(1) && text("operationId") == operationId && text("profileUid") == worker.uid && text("model") == worker.model)
        require(text("sourceId") == page.sourceId && text("contentHash") == crawlHash(page.content))
        require(text("status") !in setOf("UNKNOWN", "RUNNING", "PENDING", "INFERENCE_OUTCOME_UNKNOWN"))
        val findings = (response["claims"] as? JsonArray)?.also { require(it.size <= 32) }?.map { element ->
            val row = requireNotNull(element as? JsonObject)
            fun value(key: String) = (row[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val passage = value("passage")
            val start = requireNotNull((row["startOffset"] as? JsonPrimitive)?.intOrNull)
            val end = requireNotNull((row["endOffset"] as? JsonPrimitive)?.intOrNull)
            require(start >= 0 && end > start)
            val units = value("offsetUnit").ifBlank { "UNICODE_CODE_POINT_V1" }
            val from = if (units == "UNICODE_CODE_POINT_V1") page.content.offsetByCodePoints(0, start) else start.also { require(units == "UTF16_CODE_UNIT_V1") }
            val to = if (units == "UNICODE_CODE_POINT_V1") page.content.offsetByCodePoints(0, end) else end
            val kind = when (value("kind")) {
                "observed", "SOURCE_OBSERVATION" -> "SOURCE_OBSERVATION"
                else -> "MODEL_CONCLUSION"
            }
            CrawlerFinding(
                value("claim"), passage, from, to, page.sourceId, page.finalUrl, crawlHash(page.content), page.retrievedAt, kind,
                if (!settings.verification) {
                    "UNVERIFIED"
                } else if (kind == "SOURCE_OBSERVATION" && value("claim").trim() == passage.trim()) {
                    "PASSAGE_MATCH"
                } else {
                    "SOURCE_SUPPORTED_UNVERIFIED_CONCLUSION"
                },
                worker.model, worker.uid, value("publishedAt").takeIf(String::isNotBlank)
            ).also { require(CrawlerEvidenceVerifier.validate(page, it)) }
        } ?: error("Missing crawler claims")
        val spent = requireNotNull((response["spentCloudMicrousd"] as? JsonPrimitive)?.longOrNull)
        val reserved = requireNotNull((response["reservedCloudMicrousd"] as? JsonPrimitive)?.longOrNull)
        require(spent >= 0 && reserved >= 0 && spent <= settings.cloudBudgetMicros && reserved <= settings.cloudBudgetMicros - spent)
        val comparisons = (response["comparisons"] as? JsonArray).orEmpty().also { require(it.size <= 16) }.map { element ->
            val row = requireNotNull(element as? JsonObject)
            fun value(key: String) = (row[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
            require(value("relation") in setOf("supports", "contradicts", "unresolved"))
            require(value("leftSourceId") == page.sourceId && value("leftContentHash") == crawlHash(page.content) && value("leftUrl") == page.finalUrl)
            require(value("leftPassage").length in 1..4000 && page.content.contains(value("leftPassage")))
            require(value("rightPassage").length in 1..4000 && value("rightSourceId").length in 1..256 && value("rightContentHash").matches(Regex("[a-f0-9]{64}")))
            val retained = store.page(scope, value("rightSourceId"))
            if (retained != null) require(crawlHash(retained.content) == value("rightContentHash") && retained.finalUrl == value("rightUrl") && retained.content.contains(value("rightPassage")))
            CrawlerSourceComparison(value("relation"), value("leftSourceId"), value("rightSourceId"), value("leftContentHash"), value("rightContentHash"), value("leftPassage"), value("rightPassage"), value("leftUrl"), value("rightUrl"), value("rationale").take(1000), if (retained != null) "MODEL_COMPARISON" else "MODEL_COMPARISON_REMOTE_EVIDENCE")
        }
        return CrawlerPageAnalysis(
            queryHash = crawlHash(query), contentHash = crawlHash(page.content), profileIdentity = identity(selected), findings = findings,
            relevant = (response["relevant"] as? JsonPrimitive)?.booleanOrNull ?: findings.isNotEmpty(), method = "GATEWAY_SEMANTIC_EXTRACTION",
            cacheHit = (response["cacheHit"] as? JsonPrimitive)?.booleanOrNull == true,
            inputTokens = (response["inputTokens"] as? JsonPrimitive)?.longOrNull?.takeIf { it >= 0 }, outputTokens = (response["outputTokens"] as? JsonPrimitive)?.longOrNull?.takeIf { it >= 0 },
            spentCloudMicros = spent, reservedCloudMicros = reserved, comparisons = comparisons,
            cloudUsageKnown = receipt?.cloudUsageKnown == true,
            cloudReceipt = receipt
        )
    }

    companion object {
        private val locks = ConcurrentHashMap<String, Mutex>()
        private fun identity(selection: CrawlerProfileSelection?): String = listOf(selection?.worker?.uid, selection?.worker?.model, selection?.worker?.apiUrl, selection?.worker?.providerConnectionUid, selection?.worker?.secretRef, selection?.worker?.token, selection?.gateway?.uid, selection?.gateway?.apiUrl, selection?.gateway?.secretRef, selection?.gateway?.token).joinToString("|").let(::crawlHash)
        private fun config(selection: CrawlerProfileSelection): ProviderRequestConfig = requireNotNull(selection.gateway).let { ProviderRequestConfig(it.apiUrl, it.token, profileUid = it.uid, profileRevision = identity(selection), requestRole = "crawler", allowToolRequests = false, allowReasoning = false) }
        fun create(store: CrawlStore, scope: CrawlScope, settings: CrawlerIntelligenceSettings, profiles: List<dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2>, primary: dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2?, network: NetworkClient, allowed: suspend () -> Boolean): CrawlerIntelligenceController {
            val selected = CrawlerProfileResolver.resolve(settings, profiles, primary)
            val fallback = settings.fallbackProfileUid?.let { CrawlerProfileResolver.resolve(settings.copy(defaultProfileUid = it, fallbackProfileUid = null), profiles, primary) }
            return CrawlerIntelligenceController(store, scope, settings, selected, GatewayCrawlerClient(network), allowed, fallback)
        }
    }
}
