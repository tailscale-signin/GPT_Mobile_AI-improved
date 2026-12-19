package dev.chungjungsoo.gptmobile.data.retrieval

import dev.chungjungsoo.gptmobile.data.research.researchHash
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** One invocation's observed evidence and owned physical receipts, never shared turn-total differences. */
internal class RetrievalTrialReceipt(
    private val scenarioId: String,
    task: JsonObject,
    policy: JsonObject,
    private val now: () -> Instant = Instant::now,
    private val nanoTime: () -> Long = System::nanoTime,
    private val trialId: String = UUID.randomUUID().toString(),
    configuration: JsonObject = policy,
    private val requestedRoutes: JsonArray = JsonArray(emptyList())
) : AbstractCoroutineContextElement(Key) {
    private val startedAt = now()
    private val startedNanos = nanoTime()
    private val taskHash = hash(task)
    private val policyHash = hash(policy)
    private val configurationHash = hash(configuration)
    private val authorityIdentity = policy["authorityIdentity"] ?: JsonNull
    private val sources = linkedMapOf<String, MutableSet<String>>()
    private val pages = linkedSetOf<String>()
    private val attempts = linkedMapOf<String, RetrievalAttemptReservation>()
    private val completedRoutes = linkedSetOf<String>()
    private val usedRoutes = linkedSetOf<String>()
    private val attemptedRoutes = linkedSetOf<String>()
    private val configuredModels = linkedSetOf<String>()
    private val models = linkedSetOf<String>()
    private val runtimes = linkedSetOf<String>()
    private var logicalCalls = 0
    private var completedCalls = 0
    private var unobservedScopes = 0
    private var budgetStop: String? = null
    private var cancelled = false
    private var failed = false
    private var workerCacheHits = 0
    private var acquisitionCacheHits = 0

    @Synchronized fun workerCacheHit() {
        workerCacheHits++
    }

    @Synchronized fun acquisitionCacheHits(count: Int) {
        acquisitionCacheHits += count.coerceIn(0, 500)
    }

    @Synchronized
    fun model(route: String, result: RetrievalModelOutput?, observed: List<RetrievalAttemptReservation>, error: Throwable? = null, configuredModelIdentity: String? = null) {
        require(route in setOf("cloud_multiagent", "gateway_multiagent", "device_multiagent"))
        logicalCalls++
        attemptedRoutes += route
        val admitted = observed.filter { it.status != RetrievalAttemptStatus.NOT_DISPATCHED }
        admitted.forEach { attempts[it.attemptId] = it }
        if (admitted.isNotEmpty() || result != null) usedRoutes += route
        configuredModelIdentity?.takeIf(String::isNotBlank)?.let(configuredModels::add)
        if (observed.isEmpty() && result != null) unobservedScopes++
        if (result != null) {
            completedCalls++
            completedRoutes += route
            result.model.takeIf(String::isNotBlank)?.let(configuredModels::add)
            result.observedModelIdentity?.takeIf(String::isNotBlank)?.let(models::add)
            result.runtimeIdentity?.takeIf(String::isNotBlank)?.let(runtimes::add)
        }
        if (error is RetrievalBudgetRejected) budgetStop = error.code
        if (error is dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptRejected && error.reason.contains("BUDGET")) budgetStop = error.reason
    }

    @Synchronized
    fun source(identity: String, content: JsonElement, capturedPage: Boolean = false) {
        if (identity.isBlank()) return
        if (sources.size >= 500 && identity !in sources) return
        sources.getOrPut(identity) { linkedSetOf() }.also { if (it.size < 8) it += hash(content) }
        if (capturedPage) pages += identity
    }

    /** Only successful returned page evidence counts; attempted reservations are not acquired pages. */
    fun pageResults(value: JsonObject, admittedUrls: Set<String>? = null) {
        (value["results"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().forEach { page ->
            val status = page.text("status")
            val content = (page["content"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }
            val url = dev.chungjungsoo.gptmobile.data.agent.tool.canonicalSearchUrl(page.text("url"))
            if ((admittedUrls == null || url in admittedUrls) && status in setOf("completed", "ok", "read", "success") && content != null) {
                source(url, content, capturedPage = true)
                if (page["reusedResult"] == JsonPrimitive(true)) acquisitionCacheHits(1)
            }
        }
    }

    @Synchronized
    fun stopped(wasCancelled: Boolean = false, failure: Boolean = false, reason: String? = null) {
        cancelled = cancelled || wasCancelled
        failed = failed || failure
        if (reason != null) budgetStop = reason
    }

    @Synchronized
    fun finish(verification: String): JsonObject {
        val rows = attempts.values.toList()
        val metered = unobservedScopes == 0 && rows.all { it.status == RetrievalAttemptStatus.MEASURED }
        val route = when {
            "cloud_multiagent" in usedRoutes -> "cloud_multiagent"
            "gateway_multiagent" in usedRoutes -> "gateway_multiagent"
            "device_multiagent" in usedRoutes -> "device_multiagent"
            else -> "baseline"
        }
        fun total(field: (RetrievalAttemptReservation) -> Long?): JsonElement {
            if (!metered || rows.any { field(it) == null }) return JsonNull
            val sum = runCatching { rows.fold(0L) { value, item -> Math.addExact(value, requireNotNull(field(item))) } }.getOrNull()
            return sum?.let(::JsonPrimitive) ?: JsonNull
        }
        return buildJsonObject {
            put("schemaVersion", 1)
            put("trialId", trialId)
            put("scenarioId", scenarioId)
            put("taskHash", taskHash)
            put("policyHash", policyHash)
            put("policyHashBasis", "EFFECTIVE_RETRIEVAL_POLICY_AND_SOURCE_AUTHORITY")
            put("authorityIdentity", authorityIdentity)
            put("configurationHash", configurationHash)
            put("requestedRoutes", requestedRoutes)
            put("route", route)
            put("routesUsed", JsonArray(usedRoutes.sorted().map(::JsonPrimitive)))
            put("completedHelperRoutes", JsonArray(completedRoutes.sorted().map(::JsonPrimitive)))
            put("attemptedRoutes", JsonArray(attemptedRoutes.sorted().map(::JsonPrimitive)))
            put("routeBasis", "SCOPE_OWNED_ADMITTED_ATTEMPTS_OR_COMPLETED_HELPERS")
            put("sourceIdentity", if (sources.isEmpty()) JsonNull else JsonPrimitive(hash(JsonObject(sources.mapValues { JsonArray(it.value.sorted().map(::JsonPrimitive)) }))))
            put("sourceIdentityBasis", "OBSERVED_RETURNED_EVIDENCE_SNAPSHOT")
            put("observedWorkerCacheHits", workerCacheHits)
            put("observedAcquisitionCacheHits", acquisitionCacheHits)
            put("cacheObservationBasis", "APP_REPORTED_REUSE_ONLY_BACKEND_CACHE_STATE_UNKNOWN")
            put("cachePhase", if (workerCacheHits > 0 || acquisitionCacheHits > 0) "OBSERVED_REUSE" else "UNKNOWN")
            put("modelIdentity", models.singleOrNull()?.let(::JsonPrimitive) ?: JsonNull)
            put("modelIdentityBasis", if (models.isEmpty()) "CONFIGURED_NOT_OBSERVED" else "OBSERVED_RESPONSE_IDENTITY")
            put("runtimeIdentity", runtimes.singleOrNull()?.let(::JsonPrimitive) ?: JsonNull)
            put("modelIdentities", JsonArray(models.sorted().map(::JsonPrimitive)))
            put("configuredModelIdentities", JsonArray(configuredModels.sorted().map(::JsonPrimitive)))
            put("runtimeIdentities", JsonArray(runtimes.sorted().map(::JsonPrimitive)))
            put("startedAtUtc", startedAt.toString())
            put("completedAtUtc", now().coerceAtLeast(startedAt).toString())
            put("wallMillis", (nanoTime() - startedNanos).coerceAtLeast(0) / 1_000_000)
            put("acquiredPages", pages.size)
            put("pageCountBasis", "SUCCESSFUL_RETURNED_PAGE_EVIDENCE_INCLUDING_CACHE")
            put("uniqueSources", sources.size)
            put("workerCalls", rows.size)
            put("workerCallBasis", "SCOPE_OWNED_ADMITTED_PHYSICAL_ATTEMPTS")
            put("logicalHelperCalls", logicalCalls)
            put("successfulHelperCalls", completedCalls)
            put("unobservedPhysicalScopes", unobservedScopes)
            put("physicalAttemptIds", JsonArray(rows.map { JsonPrimitive(it.attemptId) }))
            put("inputTokens", total { it.measuredInputTokens })
            put("outputTokens", total { it.measuredOutputTokens })
            put("cloudCostMicros", total { it.measuredCostMicros })
            put("costScope", "RETRIEVAL_HELPER_INFERENCE_ONLY")
            put("costMeasurementBasis", "SETTLED_USAGE_AT_ADMITTED_QUOTE")
            put("usageScope", "RETRIEVAL_HELPER_INFERENCE_ONLY")
            put("cloudReservedMicros", rows.filter { it.status != RetrievalAttemptStatus.MEASURED }.sumOf { it.reservedCostMicros })
            put("unknownAttempts", rows.count { it.status != RetrievalAttemptStatus.MEASURED })
            put(
                "verification",
                when (verification) {
                    "REVIEWED_WITH_CITATION_CHECKS", "passed" -> "passed"
                    "FAILED", "failed", "REVIEW_FOUND_ISSUES" -> "failed"
                    "DISABLED", "disabled" -> "disabled"
                    else -> "unavailable"
                }
            )
            put("verificationBasis", "WORKFLOW_CITATION_CHECKS_NOT_INDEPENDENT_ANSWER_GRADING")
            put("cancelled", cancelled)
            put("failed", failed)
            put("budgetStop", budgetStop?.let(::JsonPrimitive) ?: JsonNull)
        }
    }

    companion object Key : CoroutineContext.Key<RetrievalTrialReceipt> {
        fun comparisonPolicy(settings: dev.chungjungsoo.gptmobile.data.model.RetrievalIntelligenceSettings, limits: RetrievalLimits, authority: JsonObject?): JsonObject = buildJsonObject {
            put("effectiveQueries", limits.queries)
            put("effectivePages", limits.pages)
            put("effectiveSources", limits.sources)
            put("effectiveWorkers", limits.workers)
            put("effectiveRounds", limits.rounds)
            put("effectiveInferenceSlots", limits.slots)
            put("cloudBudgetMicros", settings.cloudBudgetMicros)
            put("caching", settings.caching)
            put("verification", settings.verification)
            put("cloudBudgetScope", "HELPER_INFERENCE_ONLY")
            put("externalApiCosts", "NOT_INCLUDED")
            put("finalWriterCosts", "NOT_INCLUDED")
            put("strategy", settings.strategy.name)
            put("authorityIdentity", authority?.let { JsonPrimitive(hash(it)) } ?: JsonNull)
        }

        private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
        private fun canonical(value: JsonElement): JsonElement = when (value) {
            is JsonObject -> JsonObject(value.toSortedMap().mapValues { canonical(it.value) })
            is JsonArray -> JsonArray(value.map(::canonical))
            else -> value
        }
        private fun hash(value: JsonElement) = researchHash(canonical(value).toString())
    }
}
